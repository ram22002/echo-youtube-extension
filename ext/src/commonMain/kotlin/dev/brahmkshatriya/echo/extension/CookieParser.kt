package dev.brahmkshatriya.echo.extension

import kotlin.time.Clock

internal object CookieParser {
    fun parse(cookie: String): Map<String, String> =
        cookie.split(';')
            .mapNotNull { raw ->
                val part = raw.trim()
                val idx = part.indexOf('=')
                if (idx <= 0) null
                else part.substring(0, idx).trim() to part.substring(idx + 1).trim()
            }
            .toMap()

    fun serialize(cookieMap: Map<String, String>): String =
        cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }

    fun getSapisid(cookieMap: Map<String, String>): String? =
        cookieMap["SAPISID"]?.takeIf { it.isNotEmpty() }
            ?: cookieMap["__Secure-3PAPISID"]?.takeIf { it.isNotEmpty() }
            ?: cookieMap["__Secure-1PAPISID"]?.takeIf { it.isNotEmpty() }

    fun hasValidSapisid(cookie: String): Boolean = getSapisid(parse(cookie)) != null

    fun generateSapisidHash(sapisid: String, origin: String = "https://music.youtube.com"): String {
        val ts = Clock.System.now().toEpochMilliseconds() / 1000L
        val hash = Sha1.hex("$ts $sapisid $origin")
        return "SAPISIDHASH ${ts}_$hash"
    }

    fun generateDynamicAuthHeader(
        cookie: String,
        origin: String = "https://music.youtube.com",
    ): String? {
        val sapisid = getSapisid(parse(cookie)) ?: return null
        return generateSapisidHash(sapisid, origin)
    }
}
