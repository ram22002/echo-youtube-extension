package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.dsl.EchoAccounts
import dev.brahmkshatriya.echo.dsl.EchoLogger
import dev.brahmkshatriya.echo.dsl.EchoStorage
import dev.brahmkshatriya.echo.dsl.readJson
import dev.brahmkshatriya.echo.dsl.writeJson
import dev.brahmkshatriya.echo.models.EchoError
import dev.brahmkshatriya.echo.models.asException
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

import kotlin.random.Random
import kotlin.time.Clock

internal const val YTM_ORIGIN = "https://music.youtube.com"
internal const val YTM_API_BASE = "https://music.youtube.com/youtubei/v1"
internal const val YT_API_BASE = "https://www.youtube.com/youtubei/v1"
internal const val CREDENTIAL_COOKIE_KEY = "ytm_cookie"

internal class InnertubeClient(
    private val http: HttpClient,
    private val accounts: EchoAccounts,
    private val storage: EchoStorage,
    private val log: EchoLogger,
    private val hl: () -> String = { "en" },
    private val gl: () -> String = { "US" },
) {
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private var cachedVisitorData: String? = null
    private var cachedCookie: String? = null
    private var cachedWebJsUrl: String? = null
    private var cachedSts: Int? = null
    var isPremium: Boolean? = null

    fun setCachedCookie(cookie: String?) {
        cachedCookie = cookie?.takeIf { it.isNotBlank() }
        if (cachedCookie == null) isPremium = null
    }

    suspend fun getCookie(): String? {
        if (cachedCookie != null) return cachedCookie
        cachedCookie = accounts.getSecret(CREDENTIAL_COOKIE_KEY)?.takeIf { it.isNotBlank() }
        return cachedCookie
    }

    suspend fun isLoggedIn(): Boolean {
        val cookie = getCookie() ?: return false
        return CookieParser.hasValidSapisid(cookie)
    }

    suspend fun ensureVisitorData(): String? {
        if (!cachedVisitorData.isNullOrBlank()) return cachedVisitorData
        val obj = runCatching {
            postYtm("visitor_id", buildJsonObject {}, requireAuth = false)
        }.getOrNull()
        cachedVisitorData = obj
            ?.objOrNull("responseContext")
            ?.strOrNull("visitorData")
            ?.takeIf { it.isNotBlank() }
        return cachedVisitorData
    }

    suspend fun rotateVisitorData(): String? {
        cachedVisitorData = null
        return ensureVisitorData()
    }

    suspend fun postYtm(
        endpoint: String,
        body: JsonObject,
        continuation: String? = null,
        requireAuth: Boolean = false,
        useWebContext: SpoofClient = SpoofClient.WEB_REMIX,
        apiBase: String = YTM_API_BASE,
    ): JsonObject {
        val cookie = getCookie()
        if (requireAuth && (cookie == null || !CookieParser.hasValidSapisid(cookie))) {
            throw EchoError.LoginRequired.asException("Sign in to YouTube Music to access this feature")
        }
        val visitor = cachedVisitorData
        val payload = buildJsonObject {
            put("context", useWebContext.buildClientContext(visitor, hl(), gl()))
            for ((k, v) in body) {
                put(k, v)
            }
        }
        val url = buildString {
            append(apiBase)
            append('/')
            append(endpoint)
            append("?prettyPrint=false")
            if (!continuation.isNullOrBlank()) {
                append("&continuation=")
                append(continuation.encodeURLParameter())
                append("&ctoken=")
                append(continuation.encodeURLParameter())
            }
        }

        val response = http.post(url) {
            contentType(ContentType.Application.Json)
            header("User-Agent", useWebContext.userAgent)
            header("Origin", useWebContext.origin)
            header("Referer", "${useWebContext.origin}/")
            header("X-YouTube-Client-Name", useWebContext.clientNumber)
            header("X-YouTube-Client-Version", useWebContext.clientVersion)
            header("X-Origin", useWebContext.origin)
            if (!visitor.isNullOrBlank()) {
                header("X-Goog-Visitor-Id", visitor)
            }
            if (cookie != null && CookieParser.hasValidSapisid(cookie)) {
                header("Cookie", cookie)
                CookieParser.generateDynamicAuthHeader(cookie, useWebContext.origin)?.let {
                    header("Authorization", it)
                }
                header("X-Goog-AuthUser", "0")
            }
            setBody(payload.toString())
        }

        val status = response.status.value
        val text = response.bodyAsText()
        if (status == 401 || status == 403) {
            if (requireAuth) throw EchoError.LoginRequired.asException("YouTube Music auth expired ($status)")
            throw EchoError.Network(status, "YouTube Music HTTP $status").asException()
        }
        if (status == 429) {
            throw EchoError.RateLimited().asException()
        }
        if (status !in 200..299) {
            throw EchoError.Network(status, "YouTube Music HTTP $status").asException()
        }

        val parsed = runCatching {
            json.parseToJsonElement(text).jsonObject
        }.getOrElse {
            throw EchoError.Custom("invalid_json", "Invalid JSON from $endpoint: ${it.message}").asException()
        }

        // Refresh visitor data opportunistically
        parsed.objOrNull("responseContext")?.strOrNull("visitorData")?.takeIf { it.isNotBlank() }?.let {
            cachedVisitorData = it
        }
        return parsed
    }

    suspend fun ensureWebPlayerConfig(): Pair<String, Int>? {
        val existingJs = cachedWebJsUrl
        val existingSts = cachedSts
        if (existingJs != null && existingSts != null) return existingJs to existingSts

        val html = runCatching {
            val cookie = getCookie()
            val resp = http.get("https://music.youtube.com/") {
                header("User-Agent", SpoofClient.WEB_REMIX.userAgent)
                if (!cookie.isNullOrBlank()) header("Cookie", cookie)
            }
            if (resp.status.value in 200..299) resp.bodyAsText() else null
        }.getOrNull() ?: return null

        val jsUrl = Regex(""""(?:PLAYER_JS_URL|jsUrl)"\s*:\s*"([^"]+)"""")
            .find(html)?.groupValues?.get(1)?.replace("\\/", "/")
            ?: return null
        val sts = Regex(""""STS"\s*:\s*(\d+)""")
            .find(html)?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        if (isPremium == null && isLoggedIn()) {
            Regex(""""IS_SUBSCRIBER"\s*:\s*(true|false)""").find(html)?.groupValues?.get(1)
                ?.toBooleanStrictOrNull()?.let { isPremium = it }
        }
        cachedWebJsUrl = jsUrl
        cachedSts = sts
        return jsUrl to sts
    }

    suspend fun postPlayer(
        videoId: String,
        client: SpoofClient,
        signatureTimestamp: Int? = null,
    ): JsonObject {
        val cookie = if (client.isWebClient) getCookie() else null
        val visitor = cachedVisitorData
        val payload = buildJsonObject {
            put("context", client.buildClientContext(visitor, hl(), gl()))
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            if (signatureTimestamp != null) {
                putJsonObject("playbackContext") {
                    putJsonObject("contentPlaybackContext") {
                        put("signatureTimestamp", signatureTimestamp)
                    }
                }
            }
        }
        val base = if (client == SpoofClient.WEB_REMIX) YTM_API_BASE else YT_API_BASE
        val url = "$base/player?prettyPrint=false"
        val response = http.post(url) {
            contentType(ContentType.Application.Json)
            header("User-Agent", client.userAgent)
            header("Origin", client.origin)
            header("Referer", "${client.origin}/watch?v=$videoId")
            header("X-YouTube-Client-Name", client.clientNumber)
            header("X-YouTube-Client-Version", client.clientVersion)
            if (!visitor.isNullOrBlank()) {
                header("X-Goog-Visitor-Id", visitor)
            }
            if (cookie != null && CookieParser.hasValidSapisid(cookie) && client.isWebClient) {
                header("Cookie", cookie)
                CookieParser.generateDynamicAuthHeader(cookie, client.origin)?.let {
                    header("Authorization", it)
                }
                header("X-Goog-AuthUser", "0")
            }
            setBody(payload.toString())
        }
        val text = response.bodyAsText()
        if (response.status.value !in 200..299) {
            log.warn("player($videoId) via ${client.id} returned HTTP ${response.status.value}")
            throw EchoError.Network(response.status.value, "player HTTP ${response.status.value}").asException()
        }
        val parsed = json.parseToJsonElement(text).jsonObject
        parsed.objOrNull("responseContext")?.strOrNull("visitorData")?.takeIf { it.isNotBlank() }?.let {
            cachedVisitorData = it
        }
        return parsed
    }

    suspend fun browse(
        browseId: String? = null,
        params: String? = null,
        continuation: String? = null,
        requireAuth: Boolean = false,
    ): JsonObject = postYtm(
        endpoint = "browse",
        body = buildJsonObject {
            if (!browseId.isNullOrBlank()) put("browseId", browseId)
            if (!params.isNullOrBlank()) put("params", params)
        },
        continuation = continuation,
        requireAuth = requireAuth,
    )

    suspend fun search(
        query: String,
        params: String? = null,
        continuation: String? = null,
    ): JsonObject = postYtm(
        endpoint = "search",
        body = buildJsonObject {
            if (continuation.isNullOrBlank()) {
                put("query", query)
                if (!params.isNullOrBlank()) put("params", params)
            }
        },
        continuation = continuation,
    )

    suspend fun searchSuggestions(query: String): JsonObject = postYtm(
        endpoint = "music/get_search_suggestions",
        body = buildJsonObject { put("input", query) },
    )

    suspend fun next(
        videoId: String? = null,
        playlistId: String? = null,
        continuation: String? = null,
    ): JsonObject = postYtm(
        endpoint = "next",
        body = buildJsonObject {
            if (!videoId.isNullOrBlank()) put("videoId", videoId)
            if (!playlistId.isNullOrBlank()) put("playlistId", playlistId)
            put("isAudioOnly", true)
            put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
        },
        continuation = continuation,
    )

    suspend fun setLike(videoId: String, liked: Boolean) {
        val path = if (liked) "like/like" else "like/removelike"
        postYtm(
            endpoint = path,
            body = buildJsonObject {
                put("target", buildJsonObject { put("videoId", videoId) })
            },
            requireAuth = true,
        )
    }

    suspend fun setPlaylistLike(playlistId: String, liked: Boolean) {
        val path = if (liked) "like/like" else "like/removelike"
        postYtm(
            endpoint = path,
            body = buildJsonObject {
                put("target", buildJsonObject { put("playlistId", playlistId) })
            },
            requireAuth = true,
        )
    }

    suspend fun setSubscribe(channelId: String, subscribe: Boolean) {
        val path = if (subscribe) "subscription/subscribe" else "subscription/unsubscribe"
        postYtm(
            endpoint = path,
            body = buildJsonObject {
                put("channelIds", kotlinx.serialization.json.buildJsonArray {
                    add(JsonPrimitive(channelId))
                })
            },
            requireAuth = true,
        )
    }

    suspend fun createPlaylist(title: String, description: String?): JsonObject = postYtm(
        endpoint = "playlist/create",
        body = buildJsonObject {
            put("title", title)
            if (!description.isNullOrBlank()) put("description", description)
            put("privacyStatus", "PRIVATE")
        },
        requireAuth = true,
    )

    suspend fun deletePlaylist(playlistId: String) {
        postYtm(
            endpoint = "playlist/delete",
            body = buildJsonObject { put("playlistId", playlistId.removePrefix("VL")) },
            requireAuth = true,
        )
    }

    suspend fun editPlaylist(playlistId: String, actions: List<JsonObject>) {
        postYtm(
            endpoint = "browse/edit_playlist",
            body = buildJsonObject {
                put("playlistId", playlistId.removePrefix("VL"))
                put("actions", kotlinx.serialization.json.buildJsonArray {
                    actions.forEach { add(it) }
                })
            },
            requireAuth = true,
        )
    }

    @Serializable
    private data class PlaybackTrackingSession(
        val videoId: String,
        val cpn: String,
        val playbackUrl: String?,
        val atrUrl: String? = null,
        val watchtimeUrl: String?,
    )

    private var activeTracking: PlaybackTrackingSession? = null

    private fun generateCpn(): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
        return buildString(16) { repeat(16) { append(chars[Random.nextInt(chars.length)]) } }
    }

    private fun normalizeTrackingUrl(rawUrl: String?, fexp: String?): String? {
        val url = rawUrl?.replace("https://s.youtube.com", YTM_ORIGIN) ?: return null
        return if (fexp != null && !url.contains("fexp=")) {
            if ('?' in url) "$url&fexp=$fexp" else "$url?fexp=$fexp"
        } else {
            url
        }
    }

    private suspend fun sendTrackingPing(baseUrl: String, params: Map<String, String>, usePost: Boolean = false) {
        val cookie = getCookie()?.takeIf { CookieParser.hasValidSapisid(it) } ?: return
        val eventTime = Clock.System.now().toEpochMilliseconds().toString()
        val url = buildString {
            append(baseUrl)
            var sep = if ('?' in baseUrl) '&' else '?'
            for ((k, v) in params) {
                append(sep).append(k).append('=').append(v.encodeURLParameter())
                sep = '&'
            }
        }
        val result = runCatching {
            val configure: io.ktor.client.request.HttpRequestBuilder.() -> Unit = {
                header("User-Agent", SpoofClient.WEB_REMIX.userAgent)
                header("Origin", YTM_ORIGIN)
                header("Referer", "$YTM_ORIGIN/")
                header("X-YouTube-Client-Name", SpoofClient.WEB_REMIX.clientNumber)
                header("X-YouTube-Client-Version", SpoofClient.WEB_REMIX.clientVersion)
                header("X-Goog-Event-Time", eventTime)
                header("X-Goog-Request-Time", eventTime)
                header("Cookie", cookie)
                CookieParser.generateDynamicAuthHeader(cookie, YTM_ORIGIN)?.let {
                    header("Authorization", it)
                }
                header("X-Goog-AuthUser", "0")
            }
            if (usePost) http.post(url, configure) else http.get(url, configure)
        }
        if (result.isFailure) {
            log.debug("Tracking ping failed: ${result.exceptionOrNull()?.message}")
        }
    }

    suspend fun reportPlaybackStart(videoId: String) {
        if (!isLoggedIn() || videoId.isBlank()) return
        val cpn = generateCpn()
        val signatureTimestamp = (Clock.System.now().toEpochMilliseconds() / 86_400_000L).toInt()
        val playerResp = runCatching {
            postYtm(
                endpoint = "player",
                body = buildJsonObject {
                    put("videoId", videoId)
                    put("cpn", cpn)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                    put("playbackContext", buildJsonObject {
                        put("contentPlaybackContext", buildJsonObject {
                            put("html5Preference", "HTML5_PREF_WANTS")
                            put("signatureTimestamp", signatureTimestamp)
                        })
                    })
                },
                requireAuth = true,
            )
        }.getOrNull() ?: return
        val tracking = playerResp.objOrNull("playbackTracking") ?: return
        val fexp = playerResp.objOrNull("streamingData")
            ?.strOrNull("serverAbrStreamingUrl")
            ?.let { Regex("fexp=([^&]+)").find(it)?.groupValues?.get(1) }
        val playbackUrl = normalizeTrackingUrl(tracking.objOrNull("videostatsPlaybackUrl")?.strOrNull("baseUrl"), fexp)
        val atrUrl = normalizeTrackingUrl(tracking.objOrNull("atrUrl")?.strOrNull("baseUrl"), fexp)
        val watchtimeUrl = normalizeTrackingUrl(tracking.objOrNull("videostatsWatchtimeUrl")?.strOrNull("baseUrl"), fexp)
        val session = PlaybackTrackingSession(videoId, cpn, playbackUrl, atrUrl, watchtimeUrl)
        activeTracking = session
        runCatching { storage.cache.writeJson("active_tracking.json", session) }.getOrNull()
        playbackUrl?.let {
            sendTrackingPing(it, mapOf("ver" to "2", "c" to "WEB_REMIX", "cpn" to cpn))
        }
    }

    suspend fun reportPlaybackWatchtime(videoId: String, positionMs: Long) {
        if (!isLoggedIn() || videoId.isBlank()) return
        var session = activeTracking?.takeIf { it.videoId == videoId }
            ?: runCatching { storage.cache.readJson<PlaybackTrackingSession>("active_tracking.json") }
                .getOrNull()?.takeIf { it.videoId == videoId }
        if (session == null) {
            reportPlaybackStart(videoId)
            session = activeTracking?.takeIf { it.videoId == videoId } ?: return
        }
        val watchtimeUrl = session.watchtimeUrl ?: return
        session.atrUrl?.let { atr ->
            sendTrackingPing(atr, mapOf("cpn" to session.cpn), usePost = true)
        }
        val et = (positionMs / 1000.0).coerceAtLeast(1.0).toString()
        sendTrackingPing(
            watchtimeUrl,
            mapOf("ver" to "2", "c" to "WEB_REMIX", "cpn" to session.cpn, "st" to "0", "et" to et),
        )
    }

    data class AccountInfo(
        val name: String,
        val avatar: String,
        val handle: String?,
        val isPremium: Boolean?,
    )

    suspend fun fetchAccountInfo(): AccountInfo? {
        val resp = runCatching {
            postYtm("account/account_menu", buildJsonObject {}, requireAuth = true)
        }.getOrNull() ?: return null
        val header = resp.arrOrNull("actions")
            ?.firstOrNull()
            ?.objOrNull()
            ?.objOrNull("openPopupAction")
            ?.objOrNull("popup")
            ?.objOrNull("multiPageMenuRenderer")
            ?.objOrNull("header")
            ?.objOrNull("activeAccountHeaderRenderer")
            ?: return null
        val name = header.objOrNull("accountName")?.joinedRuns() ?: "YouTube Music User"
        val avatar = header.objOrNull("accountPhoto")?.bestThumbnailUrl(highQuality = true).orEmpty()
        val handle = header.objOrNull("channelHandle")?.joinedRuns()
            ?: header.objOrNull("email")?.joinedRuns()

        var hasUpgradePrompt = false
        var hasPaidMembership = false
        fun walkMenu(el: kotlinx.serialization.json.JsonElement) {
            when (el) {
                is JsonObject -> {
                    when (el.strOrNull("browseId")) {
                        "SPunlimited" -> hasUpgradePrompt = true
                        "FEmusic_paid_memberships", "SPaccount_overview" -> hasPaidMembership = true
                    }
                    el.values.forEach(::walkMenu)
                }
                is kotlinx.serialization.json.JsonArray -> el.forEach(::walkMenu)
                else -> {}
            }
        }
        walkMenu(resp)
        val isPremium = when {
            hasUpgradePrompt -> false
            hasPaidMembership -> true
            else -> null
        }
        this.isPremium = isPremium
        return AccountInfo(name = name, avatar = avatar, handle = handle, isPremium = isPremium)
    }

    suspend fun fetchUnisonLyrics(
        videoId: String,
        title: String,
        artist: String?,
    ): JsonObject? = runCatching {
        val url = buildString {
            append("https://unison.boidu.dev/lyrics?v=")
            append(videoId.encodeURLParameter())
            if (title.isNotBlank()) {
                append("&song=")
                append(title.encodeURLParameter())
            }
            if (!artist.isNullOrBlank()) {
                append("&artist=")
                append(artist.encodeURLParameter())
            }
        }
        val resp = http.get(url) { header("User-Agent", "Echo/2.0") }
        if (resp.status.value !in 200..299) return@runCatching null
        json.parseToJsonElement(resp.bodyAsText()).jsonObject
    }.getOrNull()

    suspend fun fetchCaptionBody(baseUrl: String): JsonObject? = runCatching {
        val url = when {
            Regex("""[?&]fmt=""").containsMatchIn(baseUrl) ->
                baseUrl.replace(Regex("""([?&]fmt=)[^&]*"""), "$1json3")
            '?' in baseUrl -> "$baseUrl&fmt=json3"
            else -> "$baseUrl?fmt=json3"
        }
        val resp = http.get(url) { header("User-Agent", SpoofClient.WEB.userAgent) }
        if (resp.status.value !in 200..299) return@runCatching null
        json.parseToJsonElement(resp.bodyAsText()).jsonObject
    }.getOrNull()
}
