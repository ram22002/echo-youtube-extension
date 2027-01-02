package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.dsl.EchoLogger
import dev.brahmkshatriya.echo.dsl.EchoWebView
import dev.brahmkshatriya.echo.models.ByteChunkReader
import dev.brahmkshatriya.echo.models.EchoError
import dev.brahmkshatriya.echo.models.PlatformKind
import dev.brahmkshatriya.echo.models.SeekableByteStream
import dev.brahmkshatriya.echo.models.WebProfile
import dev.brahmkshatriya.echo.models.WebViewTask
import dev.brahmkshatriya.echo.models.asException
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.decodeURLQueryComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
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

internal data class CipherInput(
    val itag: Int,
    val url: String,
    val sp: String = "",
    val s: String = "",
)

internal fun extractCipherInput(formatObj: JsonObject): CipherInput? {
    val itag = formatObj.intOrNull("itag") ?: return null
    formatObj.strOrNull("url")?.takeIf { it.isNotBlank() }?.let { directUrl ->
        return CipherInput(itag = itag, url = directUrl)
    }
    val raw = formatObj.strOrNull("signatureCipher")?.takeIf { it.isNotBlank() }
        ?: formatObj.strOrNull("cipher")?.takeIf { it.isNotBlank() }
        ?: return null
    var url = ""
    var sp = "sig"
    var s = ""
    for (part in raw.split('&')) {
        val eq = part.indexOf('=')
        if (eq <= 0) continue
        val k = part.substring(0, eq)
        val v = part.substring(eq + 1).decodeURLQueryComponent()
        when (k) {
            "url" -> url = v
            "sp" -> if (v.isNotBlank()) sp = v
            "s" -> s = v
        }
    }
    return if (url.isNotBlank()) CipherInput(itag = itag, url = url, sp = sp, s = s) else null
}

internal suspend fun solveWebViewCipherBatch(
    webView: EchoWebView,
    jsUrl: String,
    inputs: List<CipherInput>,
    logger: EchoLogger? = null,
): Map<Int, String> {
    if (inputs.isEmpty()) return emptyMap()
    val jsPath = jsUrl.indexOf("/s/player/").let { if (it >= 0) jsUrl.substring(it) else jsUrl }
    val inputsJson = buildJsonArray {
        for (item in inputs) {
            add(buildJsonObject {
                put("u", item.url)
                put("sp", item.sp)
                put("s", item.s)
            })
        }
    }.toString()
    val encodedPath = JsonPrimitive(jsPath).toString()
    val script = """
(function(){
  if (window.__echoYtmSolved) return;
  window.__echoYtmSolved = true;
  var sent = false;
  function send(obj){
    if (sent) return; sent = true;
    try { window.__echoYtmResult = obj; } catch(e){}
    try { window.webviewKmp.postMessage(JSON.stringify(obj)); } catch(e){}
  }
  var timer = setTimeout(function(){ send({error:"js_timeout"}); }, 12000);
  (async function(){
    try {
      var resp = await fetch($encodedPath, {credentials:"omit"});
      if (!resp.ok) { send({error:"fetch_"+resp.status}); return; }
      var js = await resp.text();
      var m = js.match(/([a-zA-Z0-9_\u0024]+)=function\(([a-zA-Z0-9_\u0024]+),([a-zA-Z0-9_\u0024]+)="",([a-zA-Z0-9_\u0024]+)=""\)\{\2=new\s+[a-zA-Z0-9_.\u0024]+\(\2,!0\);\2\.set\("alr","yes"\)/);
      if (!m) { send({error:"no_url_builder"}); return; }
      var tailIdx = js.lastIndexOf("})(_yt_player)");
      if (tailIdx < 0) { send({error:"no_iife_end"}); return; }
      var patched = js.slice(0, tailIdx) + ";g.__echo_wg=" + m[1] + ";" + js.slice(tailIdx);
      (0, eval)(patched);
      var wg = window._yt_player && window._yt_player.__echo_wg;
      if (typeof wg !== "function") { send({error:"wg_not_fn"}); return; }
      var inputs = $inputsJson, out = [], urlMethod = null;
      for (var i = 0; i < inputs.length; i++) {
        var it = inputs[i];
        try {
          var obj = wg(it.u, it.sp || "", it.s || "");
          if (!urlMethod && obj) {
            var keys = Object.getOwnPropertyNames(Object.getPrototypeOf(obj));
            for (var j = 0; j < keys.length; j++) {
              if (keys[j] === "constructor") continue;
              try {
                var v = obj[keys[j]]();
                if (typeof v === "string" && v.indexOf("https://") === 0) { urlMethod = keys[j]; break; }
              } catch(_){}
            }
          }
          var solved = (urlMethod && obj && typeof obj[urlMethod] === "function") ? obj[urlMethod]() : null;
          out.push(typeof solved === "string" && solved.indexOf("https://") === 0 ? solved : null);
        } catch(_) { out.push(null); }
      }
      send({urls: out});
    } catch(err) { send({error: String(err && err.message ? err.message : err)}); }
    finally { clearTimeout(timer); }
  })();
})();
    """.trimIndent()

    val result = try {
        webView.run(
            WebViewTask(
                url = "https://music.youtube.com/robots.txt",
                userAgent = SpoofClient.WEB_REMIX.userAgent,
                profile = WebProfile.Persistent("ytm-js-solver"),
                interactive = false,
                userScripts = listOf(script),
                awaitPostMessage = true,
                evaluateJsOnStop = "(function(){ return window.__echoYtmResult || null; })()",
            ),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger?.warn("WebView JS cipher solver failed: ${e.message}")
        return emptyMap()
    }

    val json = Json { ignoreUnknownKeys = true }
    fun parseObj(raw: String?): JsonObject? {
        val t = raw?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        val el = runCatching { json.parseToJsonElement(t) }.getOrNull() ?: return null
        if (el is JsonObject) return el
        val inner = (el as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { json.parseToJsonElement(inner) as? JsonObject }.getOrNull()
    }

    val payload = parseObj(result.jsResult) ?: result.messages.lastOrNull()?.let(::parseObj) ?: return emptyMap()
    payload.strOrNull("error")?.let {
        logger?.warn("WebView JS cipher solver error: $it")
        return emptyMap()
    }
    val urls = payload["urls"] as? JsonArray ?: return emptyMap()
    val resolved = linkedMapOf<Int, String>()
    for (i in inputs.indices) {
        val u = (urls.getOrNull(i) as? JsonPrimitive)?.contentOrNull?.takeIf { it.startsWith("https://") }
        if (u != null) resolved[inputs[i].itag] = u
    }
    return resolved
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
