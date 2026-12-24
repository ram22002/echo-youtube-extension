package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.extension.rust.RustCore
import dev.brahmkshatriya.echo.extension.streaming.SpoofClient
import dev.brahmkshatriya.echo.extension.streaming.redactedStreamUrl
import dev.brahmkshatriya.echo.extension.utils.ArtistUtils
import dev.brahmkshatriya.echo.extension.utils.CookieParser
import dev.toastbits.ytmkt.model.external.ThumbnailProvider
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RustCoreIntegrationTest {

    @Test
    fun `rust native library is loaded via jni`() {
        assertTrue(
            "Expected rust_core native library to load for Kotlin/JNI integration tests",
            RustCore.isAvailable
        )
    }

    @Test
    fun `cookie parser and sapisidhash round-trip through jni`() {
        val cookie = "SAPISID=test_sapisid; SID=abc; SAPISID=updated_sapisid"
        val parsed = CookieParser.parse(cookie)
        assertEquals("updated_sapisid", parsed["SAPISID"])
        assertEquals("abc", parsed["SID"])

        val merged = CookieParser.mergeCookies(
            "SAPISID=old; SID=123",
            listOf("__Secure-1PSIDTS=ts_val; Path=/; Secure")
        )
        assertEquals("SAPISID=old; SID=123; __Secure-1PSIDTS=ts_val", merged)

        assertTrue(CookieParser.hasValidSapisid(merged))
        assertFalse(CookieParser.hasValidSapisid("SID=only"))

        val auth = CookieParser.generateDynamicAuthHeader(parsed, "https://music.youtube.com")
        assertTrue(auth.startsWith("SAPISIDHASH "))
        assertTrue(auth.contains("_"))
    }

    @Test
    fun `redacted stream url strips sensitive query parameters via jni`() {
        val url = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=251&pot=secret&sig=abc"
        assertEquals(
            "https://rr1---sn-abc.googlevideo.com/videoplayback",
            url.redactedStreamUrl()
        )
        assertEquals("<unparsable>", "not a url".redactedStreamUrl())
    }

    @Test
    fun `thumbnail url upgrades when high quality is enabled via jni`() {
        val low = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w1200-h1200-l90-rj",
            low.upgradeThumbnailUrl(ThumbnailProvider.Quality.HIGH)
        )
        assertEquals(low, low.upgradeThumbnailUrl(ThumbnailProvider.Quality.LOW))
    }

    @Test
    fun `artist utils and spoof client context round-trip through jni`() {
        assertFalse(ArtistUtils.shouldSplitArtist("Earth, Wind & Fire"))
        assertTrue(ArtistUtils.shouldSplitArtist("The Kid LAROI & Justin Bieber"))
        assertEquals(
            listOf("The Kid LAROI", "Justin Bieber"),
            ArtistUtils.splitArtistNames("The Kid LAROI & Justin Bieber")
        )
        assertTrue(ArtistUtils.isMetadataRun("2024"))
        assertTrue(ArtistUtils.isDelimiter("feat."))

        val ctx = SpoofClient.VISIONOS.buildClientContext("VIS_TEST")
        val client = ctx["client"]!!.jsonObject
        assertEquals("VISIONOS", client["clientName"]!!.jsonPrimitive.content)
        assertEquals("VIS_TEST", client["visitorData"]!!.jsonPrimitive.content)
    }

    @Test
    fun `hls master playlist sorting round-trips through jni`() {
        val input = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1000,RESOLUTION=256x144
            144.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000,RESOLUTION=1280x720
            720.m3u8
        """.trimIndent()
        val out = dev.brahmkshatriya.echo.extension.streaming.sortHlsMasterPlaylist(input)
        val urls = out.lines().filter { it.isNotEmpty() && !it.startsWith("#") }
        assertEquals(listOf("720.m3u8", "144.m3u8"), urls)
    }
}
