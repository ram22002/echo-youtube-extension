package dev.brahmkshatriya.echo.extension

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Spoof client profiles for YouTube Innertube player requests.
 * Pure Kotlin Multiplatform port of the legacy extension's SpoofClient.
 */
internal enum class SpoofClient(
    val id: String,
    val displayName: String,
    val clientName: String,
    val clientVersion: String,
    val userAgent: String,
    val platform: String? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val androidSdkVersion: Int? = null,
    val origin: String = "https://www.youtube.com",
    val clientNumber: String = "1",
    val isWebClient: Boolean = false,
) {
    VISIONOS(
        id = "visionos",
        displayName = "visionOS (Apple Vision Pro)",
        clientName = "VISIONOS",
        clientVersion = "1.02",
        userAgent = "com.google.visionos.youtube/1.02(RealityDevice14,1; U; CPU visionOS 25_6_0 like Mac OS X; US)",
        platform = "MOBILE",
        deviceMake = "Apple",
        deviceModel = "RealityDevice14,1",
        osName = "visionOS",
        osVersion = "25.6.0.23O471",
        origin = "https://www.youtube.com",
        clientNumber = "101",
    ),
    ANDROID_VR(
        id = "android_vr",
        displayName = "Android VR (Oculus Quest)",
        clientName = "ANDROID_VR",
        clientVersion = "1.62.27",
        userAgent = "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        osName = "Android",
        osVersion = "12L",
        androidSdkVersion = 32,
        origin = "https://www.youtube.com",
        clientNumber = "28",
    ),
    IOS(
        id = "ios",
        displayName = "iOS",
        clientName = "IOS",
        clientVersion = "20.10.4",
        userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        platform = "MOBILE",
        deviceMake = "Apple",
        deviceModel = "iPhone16,2",
        osName = "iOS",
        osVersion = "18.3.2.22D82",
        origin = "https://www.youtube.com",
        clientNumber = "5",
    ),
    TV(
        id = "tv",
        displayName = "Android TV / Smart TV (legacy)",
        clientName = "TVHTML5",
        clientVersion = "7.20230405.08.01",
        userAgent = "Mozilla/5.0 (SMART-TV; LINUX; Tizen 5.0) AppleWebKit/537.36 (KHTML, like Gecko) Version/5.0 TV Safari/537.36",
        platform = "TV",
        origin = "https://www.youtube.com",
        clientNumber = "85",
        isWebClient = true,
    ),
    TV_DOWNGRADED(
        id = "tv_downgraded",
        displayName = "Android TV / Smart TV (5.20260707)",
        clientName = "TVHTML5",
        clientVersion = "5.20260707",
        userAgent = "Mozilla/5.0 (SMART-TV; LINUX; Tizen 5.0) AppleWebKit/537.36 (KHTML, like Gecko) Version/5.0 TV Safari/537.36",
        platform = "TV",
        origin = "https://www.youtube.com",
        clientNumber = "85",
        isWebClient = true,
    ),
    TV_CURRENT(
        id = "tv_current",
        displayName = "Android TV / Smart TV (7.20260707)",
        clientName = "TVHTML5",
        clientVersion = "7.20260707.07.00",
        userAgent = "Mozilla/5.0 (SMART-TV; LINUX; Tizen 5.0) AppleWebKit/537.36 (KHTML, like Gecko) Version/5.0 TV Safari/537.36",
        platform = "TV",
        origin = "https://www.youtube.com",
        clientNumber = "85",
        isWebClient = true,
    ),
    MWEB(
        id = "mweb",
        displayName = "Mobile Web (MWEB)",
        clientName = "MWEB",
        clientVersion = "2.20240901.00.00",
        userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1",
        platform = "MOBILE",
        origin = "https://www.youtube.com",
        clientNumber = "2",
        isWebClient = true,
    ),
    WEB(
        id = "web",
        displayName = "YouTube Web",
        clientName = "WEB",
        clientVersion = "2.20260708.00.00",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Safari/537.36",
        platform = "DESKTOP",
        origin = "https://www.youtube.com",
        clientNumber = "1",
        isWebClient = true,
    ),
    WEB_REMIX(
        id = "web_remix",
        displayName = "YouTube Music Web",
        clientName = "WEB_REMIX",
        clientVersion = "1.20260928.13.00",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Safari/537.36",
        platform = "DESKTOP",
        origin = "https://music.youtube.com",
        clientNumber = "67",
        isWebClient = true,
    ),
    WEB_CREATOR(
        id = "web_creator",
        displayName = "YouTube Web Creator",
        clientName = "WEB_CREATOR",
        clientVersion = "1.20261001.00.00",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Safari/537.36",
        platform = "DESKTOP",
        origin = "https://www.youtube.com",
        clientNumber = "62",
        isWebClient = true,
    ),
    WEB_EMBEDDED(
        id = "web_embedded",
        displayName = "YouTube Embedded",
        clientName = "WEB_EMBEDDED_PLAYER",
        clientVersion = "2.20260708.00.00",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Safari/537.36",
        platform = "DESKTOP",
        origin = "https://www.youtube.com",
        clientNumber = "56",
        isWebClient = true,
    );

    fun buildClientContext(
        visitorId: String? = null,
        hl: String = "en",
        gl: String = "US",
    ): JsonObject = buildJsonObject {
        put("client", buildJsonObject {
            put("clientName", clientName)
            put("clientVersion", clientVersion)
            platform?.let { put("platform", it) }
            deviceMake?.let { put("deviceMake", it) }
            deviceModel?.let { put("deviceModel", it) }
            osName?.let { put("osName", it) }
            osVersion?.let { put("osVersion", it) }
            androidSdkVersion?.let { put("androidSdkVersion", it) }
            put("hl", hl)
            put("gl", gl)
            if (!visitorId.isNullOrBlank()) {
                put("visitorData", visitorId)
            }
        })
    }

    companion object {
        val defaultCascade: List<SpoofClient> = listOf(
            VISIONOS,
            ANDROID_VR,
            IOS,
            TV_CURRENT,
            TV_DOWNGRADED,
            TV,
            MWEB,
            WEB_EMBEDDED,
            WEB_REMIX,
        )

        fun fromId(id: String?): SpoofClient? =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}
