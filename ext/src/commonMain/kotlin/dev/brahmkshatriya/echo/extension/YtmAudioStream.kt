package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.dsl.EchoLogger
import dev.brahmkshatriya.echo.models.ByteChunkReader
import dev.brahmkshatriya.echo.models.EchoError
import dev.brahmkshatriya.echo.models.PlatformKind
import dev.brahmkshatriya.echo.models.SeekableByteStream
import dev.brahmkshatriya.echo.models.asException
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock

internal enum class PlayabilityIssue {
    LOGIN_REQUIRED,
    AGE_RESTRICTED,
    REGION_BLOCKED,
    BOT_CHECK,
    UNAVAILABLE,
    GENERIC,
}

internal data class PlayabilityStatus(
    val status: String?,
    val reason: String?,
    val issue: PlayabilityIssue?,
)

internal fun evaluatePlayability(playerJson: JsonObject): PlayabilityStatus {
    val ps = playerJson.objOrNull("playabilityStatus")
    val status = ps?.strOrNull("status")
    val reason = ps?.strOrNull("reason")?.takeIf { it.isNotBlank() }
    if (status == null || status == "OK") return PlayabilityStatus(status, reason, null)
    val r = reason?.lowercase().orEmpty()
    val issue = when {
        r.contains("bot") || r.contains("captcha") || r.contains("unusual") ||
            r.contains("automated") || r.contains("confirm you") || r.contains("sign in to confirm") ->
            PlayabilityIssue.BOT_CHECK
        r.contains("age-restricted") || r.contains("age restricted") || r.contains("age verify") ||
            r.contains("age-verified") || r.contains("age check") || r.contains("mature content") ||
            r.contains("inappropriate content") ->
            PlayabilityIssue.AGE_RESTRICTED
        r.contains("country") || r.contains("region") || r.contains("geo") ||
            r.contains("licensed") || r.contains("not available in your") ->
            PlayabilityIssue.REGION_BLOCKED
        r.contains("private") || r.contains("removed") || r.contains("deleted") ||
            r.contains("unavailable") || r.contains("broken") ->
            PlayabilityIssue.UNAVAILABLE
        status == "LOGIN_REQUIRED" -> PlayabilityIssue.LOGIN_REQUIRED
        status == "AGE_VERIFIED" || status == "AGE_CHECK_REQUIRED" -> PlayabilityIssue.AGE_RESTRICTED
        status == "UNPLAYABLE" -> PlayabilityIssue.UNAVAILABLE
        else -> PlayabilityIssue.GENERIC
    }
    return PlayabilityStatus(status, reason, issue)
}

internal fun PlayabilityStatus.toException(videoId: String): Exception {
    val why = listOfNotNull(status, reason).filter { it.isNotBlank() }.joinToString(": ")
    return when (issue) {
        PlayabilityIssue.LOGIN_REQUIRED -> EchoError.LoginRequired.asException(
            "Sign in to YouTube Music to play this track" +
                (why.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""),
        )
        PlayabilityIssue.AGE_RESTRICTED -> EchoError.Custom(
            "age_restricted",
            "Age-restricted and unavailable" + (why.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""),
        ).asException()
        PlayabilityIssue.REGION_BLOCKED -> EchoError.Custom(
            "region_blocked",
            "Not available in your region" + (why.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""),
        ).asException()
        PlayabilityIssue.BOT_CHECK -> EchoError.Custom(
            "bot_check",
            "YouTube requested a bot check" +
                (why.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "") +
                ". Try again later or sign in.",
        ).asException()
        PlayabilityIssue.UNAVAILABLE -> EchoError.Custom(
            "unavailable",
            "Track unavailable on YouTube Music" + (why.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""),
        ).asException()
        PlayabilityIssue.GENERIC, null -> EchoError.Network(
            message = "No playable stream for $videoId" +
                (why.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""),
        ).asException()
    }
}

internal fun isGoogleVideoUrl(url: String): Boolean {
    val host = url.substringAfter("://", "")
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringBefore(':')
        .lowercase()
    return host == "googlevideo.com" || host.endsWith(".googlevideo.com")
}

internal fun shouldUseChunkedRawStream(url: String, platform: PlatformKind): Boolean =
    platform != PlatformKind.Web && isGoogleVideoUrl(url)

internal data class RefreshedStreamUrl(
    val url: String,
    val contentLength: Long? = null,
)

/**
 * Pull-based [SeekableByteStream] fetching bounded byte-range windows from `googlevideo.com`
 * to avoid unranged progressive throttling (~34 KB/s), enable instant seeking, and auto-refresh
 * expired (HTTP 403/410) or dropped URLs mid-playback.
 */
internal class YtmChunkedAudioStream(
    initialUrl: String,
    initialContentLength: Long?,
    private val http: HttpClient,
    private val onRefresh: (suspend () -> RefreshedStreamUrl?)? = null,
    private val logger: EchoLogger? = null,
) : SeekableByteStream {

    private var currentUrl: String = initialUrl
    private var knownContentLength: Long? = initialContentLength?.takeIf { it > 0L }

    override val contentLength: Long?
        get() = knownContentLength

    override val seekable: Boolean = true

    override suspend fun open(offset: Long, length: Long?): ByteChunkReader {
        val safeOffset = offset.coerceAtLeast(0L)
        val total = knownContentLength
        if (length == 0L || (total != null && safeOffset >= total)) {
            return EmptyReader
        }
        val bounded = when {
            length != null && total != null -> minOf(length, (total - safeOffset).coerceAtLeast(0L))
            length != null -> length.coerceAtLeast(0L)
            total != null -> (total - safeOffset).coerceAtLeast(0L)
            else -> null
        }
        return ChunkedReader(safeOffset, bounded)
    }

    private object EmptyReader : ByteChunkReader {
        override suspend fun read(maxBytes: Int): ByteArray? = null
        override suspend fun close() {}
    }

    private inner class ChunkedReader(
        startOffset: Long,
        initialRemaining: Long?,
    ) : ByteChunkReader {
        private var currentOffset: Long = startOffset
        private var remaining: Long? = initialRemaining
        private var buffer: ByteArray = ByteArray(0)
        private var bufferPos: Int = 0
        private var bufferEnd: Int = 0
        private var chunksFetched: Int = 0
        private var closed: Boolean = false

        override suspend fun read(maxBytes: Int): ByteArray? {
            if (closed) return null
            val want = maxBytes.coerceAtLeast(1)
            val rem = remaining
            if (rem != null && rem <= 0L) return null
            if (bufferPos >= bufferEnd && !fillBuffer()) return null

            val avail = bufferEnd - bufferPos
            if (avail <= 0) return null
            val clamped = rem?.let { minOf(want.toLong(), it).toInt() } ?: want
            val count = minOf(avail, clamped)
            if (count <= 0) return null

            val chunk = buffer.copyOfRange(bufferPos, bufferPos + count)
            bufferPos += count
            currentOffset += count.toLong()
            if (rem != null) remaining = rem - count.toLong()
            return chunk
        }

        override suspend fun close() {
            closed = true
            buffer = ByteArray(0)
            bufferPos = 0
            bufferEnd = 0
        }

        private suspend fun fillBuffer(): Boolean {
            val rem = remaining
            if (rem != null && rem <= 0L) return false
            val total = knownContentLength
            if (total != null && currentOffset >= total) return false

            val window = if (chunksFetched == 0) INITIAL_WINDOW_BYTES else DEFAULT_WINDOW_BYTES
            val desired = rem?.let { minOf(it, window.toLong()) } ?: window.toLong()
            var rangeEnd = currentOffset + desired - 1L
            if (total != null) rangeEnd = minOf(rangeEnd, total - 1L)
            if (rangeEnd < currentOffset) return false

            val rangeHeader = "bytes=$currentOffset-$rangeEnd"
            val startedAtMs = Clock.System.now().toEpochMilliseconds()
            var refreshAttempts = 0
            var networkRetries = 0
            var lastStatus = -1
            var lastError: Throwable? = null

            while (true) {
                val resp = try {
                    val r = http.get(currentUrl) {
                        header(HttpHeaders.Range, rangeHeader)
                        header(HttpHeaders.AcceptEncoding, "identity")
                        header(HttpHeaders.Origin, "https://music.youtube.com")
                        header("Referer", "https://music.youtube.com/")
                        timeout {
                            connectTimeoutMillis = RANGE_CONNECT_TIMEOUT_MS
                            socketTimeoutMillis = RANGE_SOCKET_TIMEOUT_MS
                        }
                    }
                    val status = r.status.value
                    val bytes = if (status == 200 || status == 206) r.bodyAsBytes() else ByteArray(0)
                    if (status == 206 && bytes.isEmpty()) {
                        lastError = EchoError.Network(206, "Empty 206 for $rangeHeader").asException()
                        null
                    } else {
                        Triple(status, bytes, r.headers[HttpHeaders.ContentRange])
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    lastError = t
                    null
                }

                if (resp == null) {
                    val elapsed = Clock.System.now().toEpochMilliseconds() - startedAtMs
                    if (networkRetries < MAX_NETWORK_RETRIES && elapsed < RETRY_TIME_BUDGET_MS) {
                        networkRetries++
                        delay(RETRY_BACKOFF_BASE_MS * networkRetries)
                        continue
                    }
                    if (refreshAttempts < MAX_REFRESH_RETRIES && elapsed < REFRESH_TIME_BUDGET_MS && tryRefresh()) {
                        refreshAttempts++
                        networkRetries = 0
                        continue
                    }
                    break
                }

                val (status, bytes, contentRange) = resp
                when (status) {
                    206 -> {
                        parseContentRangeTotal(contentRange)?.let { knownContentLength = it }
                        val clampedEnd = rem?.let { minOf(bytes.size.toLong(), it).toInt() } ?: bytes.size
                        buffer = bytes
                        bufferPos = 0
                        bufferEnd = clampedEnd
                        chunksFetched++
                        return bufferPos < bufferEnd
                    }
                    200 -> {
                        knownContentLength = bytes.size.toLong()
                        if (currentOffset >= bytes.size.toLong()) return false
                        val start = currentOffset.toInt()
                        val avail = bytes.size - start
                        val count = rem?.let { minOf(avail.toLong(), it).toInt() } ?: avail
                        buffer = bytes
                        bufferPos = start
                        bufferEnd = start + count
                        chunksFetched++
                        return bufferPos < bufferEnd
                    }
                    403, 410, 416 -> {
                        lastStatus = status
                        if (refreshAttempts < MAX_REFRESH_RETRIES && tryRefresh()) {
                            refreshAttempts++
                            logger?.warn("YTM chunk HTTP $status for $rangeHeader; refreshed URL (#$refreshAttempts)")
                            continue
                        }
                        break
                    }
                    else -> {
                        lastStatus = status
                        break
                    }
                }
            }

            val msg = "YouTube audio range request $rangeHeader failed" +
                if (lastStatus > 0) " (HTTP $lastStatus)" else ""
            throw EchoError.Network(
                statusCode = lastStatus.takeIf { it > 0 },
                message = msg,
            ).asException(msg, cause = lastError)
        }

        private suspend fun tryRefresh(): Boolean {
            val refresh = onRefresh ?: return false
            val fresh = try {
                refresh.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                return false
            }
            if (fresh == null || fresh.url.isBlank()) return false
            currentUrl = fresh.url
            fresh.contentLength?.takeIf { it > 0L }?.let { knownContentLength = it }
            return true
        }
    }

    companion object {
        private const val INITIAL_WINDOW_BYTES = 64 * 1024
        private const val DEFAULT_WINDOW_BYTES = 512 * 1024
        private const val MAX_NETWORK_RETRIES = 3
        private const val MAX_REFRESH_RETRIES = 3
        private const val RETRY_BACKOFF_BASE_MS = 200L
        private const val RETRY_TIME_BUDGET_MS = 30_000L
        private const val REFRESH_TIME_BUDGET_MS = 120_000L
        private const val RANGE_CONNECT_TIMEOUT_MS = 20_000L
        private const val RANGE_SOCKET_TIMEOUT_MS = 45_000L

        internal fun parseContentRangeTotal(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val idx = header.lastIndexOf('/')
            if (idx < 0 || idx + 1 >= header.length) return null
            return header.substring(idx + 1).trim().toLongOrNull()?.takeIf { it > 0L }
        }
    }
}
