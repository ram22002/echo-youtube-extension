package dev.brahmkshatriya.echo.extension.rust

import java.io.File

/**
 * JNI bridge to `librust_core.so` (Android) / `rust_core.dll` (JVM host tests).
 */
internal object RustCore {
    val isAvailable: Boolean = loadNativeLibrary()

    private fun loadNativeLibrary(): Boolean {
        if (runCatching { System.loadLibrary("rust_core") }.isSuccess) {
            return true
        }
        val libName = System.mapLibraryName("rust_core")
        val candidates = listOf(
            File("rust-core/target/release/$libName"),
            File("../rust-core/target/release/$libName"),
            File("rust-core/target/debug/$libName"),
            File("../rust-core/target/debug/$libName")
        )
        return candidates.any { file ->
            file.isFile && runCatching { System.load(file.absolutePath) }.isSuccess
        }
    }

    @JvmStatic
    external fun parseCookiesJson(cookie: String): String

    @JvmStatic
    external fun mergeCookies(existingCookie: String, setCookieHeaders: Array<String>): String

    @JvmStatic
    external fun generateSapisidHash(sapisid: String, origin: String): String

    @JvmStatic
    external fun generateDynamicAuthHeader(cookie: String, origin: String): String

    @JvmStatic
    external fun hasValidSapisid(cookie: String): Boolean

    @JvmStatic
    external fun requiresStreamToken(clientName: String): Boolean

    @JvmStatic
    external fun requiresSignatureTimestamp(clientName: String): Boolean

    @JvmStatic
    external fun withPoToken(rawUrl: String, token: String?): String

    @JvmStatic
    external fun normalizedPoTokenBaseUrl(raw: String): String?

    @JvmStatic
    external fun redactedStreamUrl(rawUrl: String): String

    @JvmStatic
    external fun upgradeThumbnailUrl(rawUrl: String, highQuality: Boolean): String

    @JvmStatic
    external fun cleanArtistName(name: String): String

    @JvmStatic
    external fun isArtistDelimiter(text: String): Boolean

    @JvmStatic
    external fun isMetadataRun(text: String): Boolean

    @JvmStatic
    external fun shouldSplitArtist(name: String): Boolean

    @JvmStatic
    external fun splitArtistNamesJson(name: String): String

    @JvmStatic
    external fun buildClientContextJson(clientId: String, visitorId: String?): String?

    @JvmStatic
    external fun sortHlsMasterPlaylist(m3u8Content: String): String
}
