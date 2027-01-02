package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.models.Streamable
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs

private val jioJson = Json { ignoreUnknownKeys = true }
private val variantTags = listOf("remix", "lofi", "slowed", "reverb", "mashup", "cover", "instrumental", "karaoke", "unplugged", "8d", "live", "acoustic")

internal data class JioSaavnMatch(
    val streamable: Streamable,
    val durationMs: Long?,
)

internal suspend fun findJioSaavn320Stream(
    http: HttpClient,
    title: String,
    artists: List<String>,
    durationMs: Long?,
): JioSaavnMatch? {
    val cleanTitle = cleanSearchTerm(title)
    if (cleanTitle.isBlank()) return null
    val cleanArtists = artists
        .flatMap { it.split(",", "&", " and ", " x ", " X ", "×") }
        .map { it.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim() }
        .filter { it.isNotBlank() && !it.equals("Various Artists", ignoreCase = true) }

    val artistQuery = cleanArtists.take(2).joinToString(" ")
    val query = if (artistQuery.isNotBlank()) "$cleanTitle $artistQuery" else cleanTitle
    val url = "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=web6dot0&q=${query.encodeURLParameter()}&p=1&n=8"
    val resp = http.get(url) { header("User-Agent", "Mozilla/5.0") }
    if (resp.status.value !in 200..299) return null
    val root = jioJson.parseToJsonElement(resp.bodyAsText()).jsonObject
    val results = root["results"]?.jsonArray ?: return null

    val normTargetTitle = normalizeMeta(cleanTitle)
    val rawTitleLower = title.lowercase()
    val normArtists = cleanArtists.map(::normalizeMeta).filter { it.length >= 2 }

    var bestScore = Int.MIN_VALUE
    var bestMatch: JioSaavnMatch? = null

    for (el in results) {
        val obj = el.objOrNull() ?: continue
        val more = obj.objOrNull("more_info") ?: continue
        val encUrl = more.strOrNull("encrypted_media_url")?.takeIf { it.isNotBlank() } ?: continue

        val rawCandTitle = decodeHtml(obj.strOrNull("title").orEmpty())
        val candLower = rawCandTitle.lowercase()
        // Reject remix/lofi/slowed/cover/mashup unless the YTM title itself asks for it
        if (variantTags.any { tag -> tag in candLower && tag !in rawTitleLower }) continue

        val candTitle = normalizeMeta(cleanSearchTerm(rawCandTitle))
        if (candTitle.isEmpty()) continue
        val titleScore = when {
            candTitle == normTargetTitle -> 100
            normTargetTitle.length >= 4 && (candTitle.contains(normTargetTitle) || normTargetTitle.contains(candTitle)) -> 40
            else -> continue
        }

        val candDurMs = more.strOrNull("duration")?.toLongOrNull()?.times(1000L)
            ?: more.longOrNull("duration")?.times(1000L)
        if (durationMs != null && durationMs > 0L) {
            if (candDurMs == null || abs(candDurMs - durationMs) > 6_000L) continue
        }

        val subRaw = decodeHtml(obj.strOrNull("subtitle").orEmpty())
        val subNorm = normalizeMeta(subRaw)
        val primaryMap = more.objOrNull("artistMap")?.arrOrNull("primary_artists")
            ?.mapNotNull { it.objOrNull()?.strOrNull("name")?.let { n -> normalizeMeta(decodeHtml(n)) } }
            .orEmpty()
        var artistHits = 0
        if (normArtists.isNotEmpty()) {
            artistHits = normArtists.count { a ->
                subNorm.contains(a) || primaryMap.any { it.contains(a) || a.contains(it) }
            }
            if (artistHits == 0) continue
        }

        val is320 = more.strOrNull("320kbps") == "true"
        val durScore = if (durationMs != null && durationMs > 0L && candDurMs != null) {
            (60 - (abs(candDurMs - durationMs) / 100L).toInt()).coerceAtLeast(0)
        } else {
            0
        }
        val score = titleScore + durScore + (artistHits * 25) + (if (is320) 20 else 0)
        if (score <= bestScore) continue

        val decrypted = decryptJioSaavnUrl(encUrl) ?: continue
        val finalUrl = decrypted
            .replace("http://", "https://")
            .let { if (is320) it.replace("_96.mp4", "_320.mp4") else it.replace("_96.mp4", "_160.mp4") }
        val kbps = if (is320) 320_000 else 160_000
        bestScore = score
        bestMatch = JioSaavnMatch(
            streamable = Streamable(
                id = "jiosaavn_${if (is320) 320 else 160}",
                kind = Streamable.Kind.Audio,
                quality = kbps,
                label = if (is320) "JioSaavn 320k" else "JioSaavn 160k",
                mimeType = "audio/mp4",
                bitrate = kbps,
                extras = mapOf("url" to finalUrl),
            ),
            durationMs = candDurMs,
        )
    }
    return bestMatch
}

private fun decodeHtml(s: String): String = s
    .replace("&amp;", "&")
    .replace("&quot;", "\"")
    .replace("&#039;", "'")
    .replace("&#39;", "'")
    .replace("&apos;", "'")
    .replace("&lt;", "<")
    .replace("&gt;", ">")

private fun cleanSearchTerm(raw: String): String = decodeHtml(raw)
    .replace(Regex("""\s*[\(\[](?:official|lyric|lyrics|audio|video|hd|4k|feat\.?|ft\.?|from\s+)[^\)\]]*[\)\]]""", RegexOption.IGNORE_CASE), "")
    .replace(Regex("""\s*-\s*(?:Topic|Official.*)$""", RegexOption.IGNORE_CASE), "")
    .replace(Regex("""\s+"""), " ")
    .trim()

private fun normalizeMeta(raw: String): String = buildString(raw.length) {
    for (ch in raw.lowercase()) {
        if (ch.isLetterOrDigit()) append(ch)
    }
}

@OptIn(ExperimentalEncodingApi::class)
internal fun decryptJioSaavnUrl(encryptedBase64: String): String? {
    val input = runCatching { Base64.decode(encryptedBase64.trim()) }.getOrNull() ?: return null
    if (input.isEmpty() || input.size % 8 != 0) return null
    val subKeys = desKeySchedule("38346591".encodeToByteArray())
    val out = ByteArray(input.size)
    var offset = 0
    while (offset < input.size) {
        desDecryptBlock(input, offset, out, offset, subKeys)
        offset += 8
    }
    val pad = out.last().toInt() and 0xFF
    val len = if (pad in 1..8 && (out.size - pad until out.size).all { (out[it].toInt() and 0xFF) == pad }) {
        out.size - pad
    } else {
        out.size
    }
    return out.decodeToString(0, len).takeIf { it.startsWith("http") }
}

// ── Minimal pure-Kotlin DES-ECB (for JioSaavn encrypted_media_url) ────────────

private val IP = intArrayOf(
    58, 50, 42, 34, 26, 18, 10, 2, 60, 52, 44, 36, 28, 20, 12, 4,
    62, 54, 46, 38, 30, 22, 14, 6, 64, 56, 48, 40, 32, 24, 16, 8,
    57, 49, 41, 33, 25, 17, 9, 1, 59, 51, 43, 35, 27, 19, 11, 3,
    61, 53, 45, 37, 29, 21, 13, 5, 63, 55, 47, 39, 31, 23, 15, 7,
)
private val FP = intArrayOf(
    40, 8, 48, 16, 56, 24, 64, 32, 39, 7, 47, 15, 55, 23, 63, 31,
    38, 6, 46, 14, 54, 22, 62, 30, 37, 5, 45, 13, 53, 21, 61, 29,
    36, 4, 44, 12, 52, 20, 60, 28, 35, 3, 43, 11, 51, 19, 59, 27,
    34, 2, 42, 10, 50, 18, 58, 26, 33, 1, 41, 9, 49, 17, 57, 25,
)
private val E = intArrayOf(
    32, 1, 2, 3, 4, 5, 4, 5, 6, 7, 8, 9, 8, 9, 10, 11, 12, 13, 12, 13, 14, 15, 16, 17,
    16, 17, 18, 19, 20, 21, 20, 21, 22, 23, 24, 25, 24, 25, 26, 27, 28, 29, 28, 29, 30, 31, 32, 1,
)
private val P = intArrayOf(
    16, 7, 20, 21, 29, 12, 28, 17, 1, 15, 23, 26, 5, 18, 31, 10,
    2, 8, 24, 14, 32, 27, 3, 9, 19, 13, 30, 6, 22, 11, 4, 25,
)
private val PC1 = intArrayOf(
    57, 49, 41, 33, 25, 17, 9, 1, 58, 50, 42, 34, 26, 18, 10, 2, 59, 51, 43, 35, 27, 19, 11, 3, 60, 52, 44, 36,
    63, 55, 47, 39, 31, 23, 15, 7, 62, 54, 46, 38, 30, 22, 14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 28, 20, 12, 4,
)
private val PC2 = intArrayOf(
    14, 17, 11, 24, 1, 5, 3, 28, 15, 6, 21, 10, 23, 19, 12, 4, 26, 8, 16, 7, 27, 20, 13, 2,
    41, 52, 31, 37, 47, 55, 30, 40, 51, 45, 33, 48, 44, 49, 39, 56, 34, 53, 46, 42, 50, 36, 29, 32,
)
private val SHIFTS = intArrayOf(1, 1, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1)
private val SBOX = arrayOf(
    intArrayOf(14,4,13,1,2,15,11,8,3,10,6,12,5,9,0,7, 0,15,7,4,14,2,13,1,10,6,12,11,9,5,3,8, 4,1,14,8,13,6,2,11,15,12,9,7,3,10,5,0, 15,12,8,2,4,9,1,7,5,11,3,14,10,0,6,13),
    intArrayOf(15,1,8,14,6,11,3,4,9,7,2,13,12,0,5,10, 3,13,4,7,15,2,8,14,12,0,1,10,6,9,11,5, 0,14,7,11,10,4,13,1,5,8,12,6,9,3,2,15, 13,8,10,1,3,15,4,2,11,6,7,12,0,5,14,9),
    intArrayOf(10,0,9,14,6,3,15,5,1,13,12,7,11,4,2,8, 13,7,0,9,3,4,6,10,2,8,5,14,12,11,15,1, 13,6,4,9,8,15,3,0,11,1,2,12,5,10,14,7, 1,10,13,0,6,9,8,7,4,15,14,3,11,5,2,12),
    intArrayOf(7,13,14,3,0,6,9,10,1,2,8,5,11,12,4,15, 13,8,11,5,6,15,0,3,4,7,2,12,1,10,14,9, 10,6,9,0,12,11,7,13,15,1,3,14,5,2,8,4, 3,15,0,6,10,1,13,8,9,4,5,11,12,7,2,14),
    intArrayOf(2,12,4,1,7,10,11,6,8,5,3,15,13,0,14,9, 14,11,2,12,4,7,13,1,5,0,15,10,3,9,8,6, 4,2,1,11,10,13,7,8,15,9,12,5,6,3,0,14, 11,8,12,7,1,14,2,13,6,15,0,9,10,4,5,3),
    intArrayOf(12,1,10,15,9,2,6,8,0,13,3,4,14,7,5,11, 10,15,4,2,7,12,9,5,6,1,13,14,0,11,3,8, 9,14,15,5,2,8,12,3,7,0,4,10,1,13,11,6, 4,3,2,12,9,5,15,10,11,14,1,7,6,0,8,13),
    intArrayOf(4,11,2,14,15,0,8,13,3,12,9,7,5,10,6,1, 13,0,11,7,4,9,1,10,14,3,5,12,2,15,8,6, 1,4,11,13,12,3,7,14,10,15,6,8,0,5,9,2, 6,11,13,8,1,4,10,7,9,5,0,15,14,2,3,12),
    intArrayOf(13,2,8,4,6,15,11,1,10,9,3,14,5,0,12,7, 1,15,13,8,10,3,7,4,12,5,6,11,0,14,9,2, 7,11,4,1,9,12,14,2,0,6,10,13,15,3,5,8, 2,1,14,7,4,10,8,13,15,12,9,0,3,5,6,11),
)

private fun permute(src: Long, table: IntArray, srcBits: Int): Long {
    var out = 0L
    for (pos in table) {
        val bit = (src ushr (srcBits - pos)) and 1L
        out = (out shl 1) or bit
    }
    return out
}

private fun desKeySchedule(keyBytes: ByteArray): LongArray {
    var key = 0L
    for (i in 0 until 8) key = (key shl 8) or (keyBytes[i].toLong() and 0xFFL)
    val k56 = permute(key, PC1, 64)
    var c = (k56 ushr 28) and 0xFFFFFFFL
    var d = k56 and 0xFFFFFFFL
    val sub = LongArray(16)
    for (r in 0 until 16) {
        val s = SHIFTS[r]
        c = ((c shl s) or (c ushr (28 - s))) and 0xFFFFFFFL
        d = ((d shl s) or (d ushr (28 - s))) and 0xFFFFFFFL
        sub[r] = permute((c shl 28) or d, PC2, 56)
    }
    return sub
}

private fun desDecryptBlock(src: ByteArray, srcOff: Int, dst: ByteArray, dstOff: Int, subKeys: LongArray) {
    var block = 0L
    for (i in 0 until 8) block = (block shl 8) or (src[srcOff + i].toLong() and 0xFFL)
    val ip = permute(block, IP, 64)
    var l = (ip ushr 32) and 0xFFFFFFFFL
    var r = ip and 0xFFFFFFFFL
    for (round in 15 downTo 0) {
        val er = permute(r, E, 32) xor subKeys[round]
        var sOut = 0L
        for (box in 0 until 8) {
            val six = ((er ushr (42 - box * 6)) and 0x3FL).toInt()
            val row = ((six and 0x20) ushr 4) or (six and 0x01)
            val col = (six ushr 1) and 0x0F
            sOut = (sOut shl 4) or SBOX[box][row * 16 + col].toLong()
        }
        val f = permute(sOut, P, 32)
        val nextR = l xor f
        l = r
        r = nextR
    }
    val preFinal = (r shl 32) or l
    val out = permute(preFinal, FP, 64)
    for (i in 0 until 8) {
        dst[dstOff + i] = ((out ushr (56 - i * 8)) and 0xFFL).toByte()
    }
}
