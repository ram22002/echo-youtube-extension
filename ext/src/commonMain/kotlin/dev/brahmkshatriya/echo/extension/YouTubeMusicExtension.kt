package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.Extension
import dev.brahmkshatriya.echo.dsl.extension
import dev.brahmkshatriya.echo.models.Account
import dev.brahmkshatriya.echo.models.Album
import dev.brahmkshatriya.echo.models.Artist
import dev.brahmkshatriya.echo.models.AuthResult
import dev.brahmkshatriya.echo.models.ChoiceOption
import dev.brahmkshatriya.echo.models.DeepLinkTarget
import dev.brahmkshatriya.echo.models.EchoError
import dev.brahmkshatriya.echo.models.FormField
import dev.brahmkshatriya.echo.models.ImageSource
import dev.brahmkshatriya.echo.models.Lyrics
import dev.brahmkshatriya.echo.models.MediaCardStyle
import dev.brahmkshatriya.echo.models.Playlist
import dev.brahmkshatriya.echo.models.Radio
import dev.brahmkshatriya.echo.models.FeedItem
import dev.brahmkshatriya.echo.models.SectionLayout
import dev.brahmkshatriya.echo.models.StreamMedia
import dev.brahmkshatriya.echo.models.Streamable
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.models.WebProfile
import dev.brahmkshatriya.echo.models.asException
import dev.brahmkshatriya.echo.models.mediaItems
import dev.brahmkshatriya.echo.models.toFeedPage
import dev.brahmkshatriya.echo.models.toImageSource
import dev.brahmkshatriya.echo.models.toSection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Extension("youtube_music")
val youtubeMusic = extension {
    // ── Settings ─────────────────────────────────────────────────────────────
    val highQuality by settings.switch(
        key = "high_quality",
        title = "High Thumbnail Quality",
        default = true,
        summary = "On: original full-res artwork. Off: low-res thumbnails (Data Saver).",
    )
    val enableVideo by settings.switch(
        key = "enable_video",
        title = "Enable Video Streams",
        default = false,
        summary = "Include video qualities in the stream selector.",
    )
    val spoofClientSetting by settings.choice(
        key = "spoof_stream_client",
        title = "Spoof Stream Client",
        options = listOf(ChoiceOption("auto", "Auto (Smart Cascade - Recommended)")) +
            SpoofClient.entries.map { ChoiceOption(it.id, it.displayName) },
        default = "auto",
        summary = "Client profile used when resolving playback streams.",
    )
    val countryCode by settings.text(
        key = "country_code",
        title = "Region (GL)",
        default = "US",
        hint = "US",
        summary = "Two-letter country code for charts and recommendations.",
    )
    val languageCode by settings.text(
        key = "language_code",
        title = "Language (HL)",
        default = "en",
        hint = "en",
        summary = "Two-letter language code for YouTube Music responses.",
    )
    val sendBackToGoogle by settings.switch(
        key = "send_back_to_google",
        title = "Sync Listening History",
        default = true,
        summary = "Report played songs to your YouTube Music history when signed in.",
    )
    val useCaptionsAsLyrics by settings.switch(
        key = "use_captions_as_lyrics",
        title = "Use YouTube Captions as Lyrics",
        default = true,
        summary = "Fall back to synced YouTube video captions (line- or word-synced) when lyrics are missing.",
    )
    val forceOriginalAudio by settings.switch(
        key = "force_original_audio",
        title = "Force Original Audio",
        default = true,
        summary = "Prefer the original audio track over AI-dubbed tracks on multi-language videos.",
    )
    val jioSaavn320 by settings.switch(
        key = "jiosaavn_320",
        title = "JioSaavn 320kbps Streams",
        default = true,
        summary = "Fetch 320kbps AAC from JioSaavn in parallel when title, artist, and duration match.",
    )

    val api = InnertubeClient(
        http = http,
        accounts = accounts,
        storage = storage,
        log = log,
        hl = { languageCode.value.ifBlank { "en" } },
        gl = { countryCode.value.ifBlank { "US" } },
    )

    fun clientOrder(): List<SpoofClient> {
        val selected = SpoofClient.fromId(spoofClientSetting.value)
        return if (selected != null) {
            listOf(selected) + SpoofClient.defaultCascade.filter { it != selected }
        } else {
            SpoofClient.defaultCascade
        }
    }

    val likedTrackIds = mutableSetOf<String>()
    val savedContainerIds = mutableSetOf<String>()
    val followedIds = mutableSetOf<String>()
    var likesHydrated = false
    var followsHydrated = false

    fun collectMediaIds(items: List<FeedItem>): Set<String> {
        val out = mutableSetOf<String>()
        for (item in items) {
            when (item) {
                is FeedItem.Media -> out.add(item.item.id)
                is FeedItem.Section -> item.items.forEach { if (it is FeedItem.Media) out.add(it.item.id) }
                else -> {}
            }
        }
        return out
    }

    suspend fun ensureLikesHydrated() {
        if (likesHydrated || !api.isLoggedIn()) return
        likesHydrated = true
        runCatching {
            val likedResp = api.browse(browseId = "VLLM", requireAuth = true)
            val likedTracks = InnertubeParsers.parsePlaylistHeaderAndTracks(
                likedResp,
                Playlist(id = "VLLM", title = "Liked Music"),
                highQuality.value,
            ).second.items
            likedTrackIds.addAll(likedTracks.map { it.id })
        }.getOrNull()
        runCatching {
            val pls = api.browse(browseId = "FEmusic_liked_playlists", requireAuth = true)
            collectMediaIds(InnertubeParsers.parseFeedPage(pls, highQuality.value).items).forEach { id ->
                savedContainerIds.add(id)
                savedContainerIds.add(id.removePrefix("VL"))
            }
        }.getOrNull()
        runCatching {
            val albums = api.browse(browseId = "FEmusic_liked_albums", requireAuth = true)
            collectMediaIds(InnertubeParsers.parseFeedPage(albums, highQuality.value).items).forEach { id ->
                savedContainerIds.add(id)
                savedContainerIds.add(id.removePrefix("MPLA"))
            }
        }.getOrNull()
        runCatching {
            val podcasts = api.browse(browseId = "FEmusic_library_non_music_audio_list", requireAuth = true)
            collectMediaIds(InnertubeParsers.parseFeedPage(podcasts, highQuality.value).items).forEach { id ->
                savedContainerIds.add(id)
                savedContainerIds.add(id.removePrefix("VL"))
                savedContainerIds.add(id.removePrefix("MPSP"))
            }
        }.getOrNull()
    }

    suspend fun ensureFollowsHydrated() {
        if (followsHydrated || !api.isLoggedIn()) return
        followsHydrated = true
        runCatching {
            val artists = api.browse(browseId = "FEmusic_library_corpus_track_artists", requireAuth = true)
            collectMediaIds(InnertubeParsers.parseFeedPage(artists, highQuality.value).items).forEach { id ->
                followedIds.add(id)
                followedIds.add(id.removePrefix("MPLA"))
            }
        }.getOrNull()
    }

    // ── Auth ─────────────────────────────────────────────────────────────────
    fun buildLoggedInAccount(info: InnertubeClient.AccountInfo?): Account {
        val plan = when (info?.isPremium) {
            true -> "Premium"
            false -> "Free"
            null -> null
        }
        val subtitle = listOfNotNull(plan, info?.handle?.takeIf { it.isNotBlank() })
            .joinToString(" • ")
            .ifBlank { null }
        val extras = info?.isPremium?.let { mapOf("is_premium" to it.toString()) } ?: emptyMap()
        return Account(
            id = "ytm_account",
            name = info?.name ?: "YouTube Music User",
            avatar = info?.avatar?.takeIf { it.isNotBlank() }?.toImageSource(),
            subtitle = subtitle,
            extras = extras,
        )
    }

    auth {
        onAccountChanged { account, secrets ->
            api.setCachedCookie(if (account != null) secrets[CREDENTIAL_COOKIE_KEY] else null)
            api.isPremium = account?.extras?.get("is_premium")?.toBooleanStrictOrNull()
            if (account == null) {
                likedTrackIds.clear()
                savedContainerIds.clear()
                followedIds.clear()
                likesHydrated = false
                followsHydrated = false
            }
        }
        webLogin(
            id = "ytm_web",
            label = "Sign in with Google",
            initialUrl = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F",
        ) {
            profile = WebProfile.Persistent("ytm-session")
            stopUrlPattern = "^https://music\\.youtube\\.com(/|$)"
            captureCookieUrls = listOf(
                "https://music.youtube.com",
                "https://www.youtube.com",
            )
            onComplete { result ->
                val cookieMap = linkedMapOf<String, String>()
                result.cookies.values.flatten().forEach { cookie ->
                    cookieMap[cookie.name] = cookie.value
                }
                val cookieStr = CookieParser.serialize(cookieMap)
                if (!CookieParser.hasValidSapisid(cookieStr)) {
                    throw EchoError.LoginRequired.asException("Could not find SAPISID cookie after login")
                }
                api.setCachedCookie(cookieStr)
                AuthResult(
                    account = buildLoggedInAccount(api.fetchAccountInfo()),
                    secrets = mapOf(CREDENTIAL_COOKIE_KEY to cookieStr),
                )
            }
        }
        formLogin(
            id = "ytm_cookie",
            label = "Sign in with Cookie",
        ) {
            field(
                key = "cookie",
                label = "YouTube Music Cookie header",
                type = FormField.FieldType.Multiline,
                hint = "SAPISID=...; __Secure-3PAPISID=...",
            )
            onSubmit { values ->
                val raw = values["cookie"]?.trim().orEmpty()
                if (!CookieParser.hasValidSapisid(raw)) {
                    throw EchoError.LoginRequired.asException("Cookie must contain SAPISID or __Secure-3PAPISID")
                }
                api.setCachedCookie(raw)
                AuthResult(
                    account = buildLoggedInAccount(api.fetchAccountInfo()),
                    secrets = mapOf(CREDENTIAL_COOKIE_KEY to raw),
                )
            }
        }
    }

    // ── Home ─────────────────────────────────────────────────────────────────
    var cachedInitialHome: kotlinx.serialization.json.JsonObject? = null
    home {
        feed {
            tabs {
                val resp = api.browse(browseId = "FEmusic_home")
                cachedInitialHome = resp
                InnertubeParsers.parseHomeTabs(resp)
            }
            page { tab, cursor ->
                val resp = when {
                    !cursor.isNullOrBlank() -> api.browse(continuation = cursor)
                    tab == null || tab.id == "all" -> {
                        val reused = cachedInitialHome
                        cachedInitialHome = null
                        reused ?: api.browse(browseId = "FEmusic_home")
                    }
                    else -> api.browse(
                        browseId = "FEmusic_home",
                        params = tab.extras["params"],
                    )
                }
                InnertubeParsers.parseFeedPage(resp, highQuality.value)
            }
        }
    }

    // ── Library ──────────────────────────────────────────────────────────────
    library {
        feed {
            tabs(*InnertubeParsers.parseLibraryTabs().toTypedArray())
            page { tab, cursor ->
                val browseId = tab?.extras?.get("browseId") ?: "FEmusic_liked_playlists"
                if (browseId == "FEchannels") {
                    if (!cursor.isNullOrBlank()) return@page emptyList<FeedItem>().toFeedPage()
                    val (subscribedChannels, podcastAuthors) = coroutineScope {
                        val feChannelsJob = async {
                            val all = mutableListOf<Artist>()
                            val seenIds = mutableSetOf<String>()
                            var nextChCursor: String? = null
                            var chPages = 0
                            while (chPages < 5) {
                                val resp = api.postYtm(
                                    endpoint = "browse",
                                    body = buildJsonObject {
                                        if (nextChCursor.isNullOrBlank()) put("browseId", "FEchannels")
                                    },
                                    continuation = nextChCursor,
                                    requireAuth = true,
                                    useWebContext = SpoofClient.WEB,
                                    apiBase = YT_API_BASE,
                                )
                                val parsed = InnertubeParsers.parseChannelsPage(resp, highQuality.value)
                                for (item in parsed.items) {
                                    val ch = (item as? FeedItem.Media)?.item as? Artist ?: continue
                                    if (seenIds.add(ch.id)) all.add(ch)
                                }
                                nextChCursor = parsed.nextCursor
                                if (nextChCursor.isNullOrBlank()) break
                                chPages += 1
                            }
                            all
                        }
                        val podcastShowsJob = async {
                            val shows = mutableListOf<Playlist>()
                            val seenShowIds = mutableSetOf<String>()
                            var nextShowCursor: String? = null
                            var showPages = 0
                            while (showPages < 5) {
                                val resp = if (nextShowCursor == null) {
                                    api.browse(browseId = "FEmusic_library_non_music_audio_list", requireAuth = true)
                                } else {
                                    api.browse(continuation = nextShowCursor, requireAuth = true)
                                }
                                val parsed = InnertubeParsers.parseFeedPage(resp, highQuality.value)
                                for (item in parsed.items) {
                                    val candidates = when (item) {
                                        is FeedItem.Media -> listOf(item.item)
                                        is FeedItem.Section -> item.mediaItems()
                                        else -> emptyList()
                                    }
                                    for (c in candidates) {
                                        if (c is Playlist && seenShowIds.add(c.id)) {
                                            shows.add(c)
                                        }
                                    }
                                }
                                nextShowCursor = parsed.nextCursor
                                if (nextShowCursor.isNullOrBlank()) break
                                showPages += 1
                            }
                            shows.map { show ->
                                async {
                                    if (show.artists.isNotEmpty()) {
                                        show.artists
                                    } else {
                                        runCatching {
                                            val detail = api.browse(browseId = show.id, requireAuth = true)
                                            InnertubeParsers.parsePlaylistHeaderAndTracks(detail, show, highQuality.value)
                                                .first.artists
                                        }.getOrDefault(emptyList())
                                    }
                                }
                            }.awaitAll().flatten()
                        }
                        feChannelsJob.await() to podcastShowsJob.await()
                    }
                    val podcastIds = mutableSetOf<String>()
                    val podcastNames = mutableSetOf<String>()
                    for (author in podcastAuthors) {
                        val cleanId = author.id.removePrefix("MPLA")
                        if (cleanId.startsWith("UC")) podcastIds.add(cleanId)
                        val cleanName = author.name.trim().lowercase()
                        if (cleanName.isNotEmpty()) podcastNames.add(cleanName)
                    }
                    for (ch in subscribedChannels) {
                        followedIds.add(ch.id)
                        followedIds.add(ch.id.removePrefix("MPLA"))
                    }
                    val onlySubscribedPodcasts = subscribedChannels.filter { ch ->
                        ch.id.removePrefix("MPLA") in podcastIds ||
                            ch.name.trim().lowercase() in podcastNames
                    }
                    return@page onlySubscribedPodcasts.map { FeedItem.Media(it) }.toFeedPage()
                }
                val resp = if (!cursor.isNullOrBlank()) {
                    api.browse(continuation = cursor, requireAuth = true)
                } else {
                    api.browse(browseId = browseId, requireAuth = true)
                }
                val page = InnertubeParsers.parseFeedPage(
                    resp,
                    highQuality.value,
                    flattenToVerticalList = browseId == "FEmusic_history",
                    includeSectionHeaders = browseId == "FEmusic_history",
                )
                when (browseId) {
                    "FEmusic_liked_playlists" -> collectMediaIds(page.items).forEach { id ->
                        savedContainerIds.add(id)
                        savedContainerIds.add(id.removePrefix("VL"))
                    }
                    "FEmusic_liked_albums" -> collectMediaIds(page.items).forEach { id ->
                        savedContainerIds.add(id)
                        savedContainerIds.add(id.removePrefix("MPLA"))
                    }
                    "FEmusic_library_non_music_audio_list" -> collectMediaIds(page.items).forEach { id ->
                        savedContainerIds.add(id)
                        savedContainerIds.add(id.removePrefix("VL"))
                        savedContainerIds.add(id.removePrefix("MPSP"))
                    }
                    "FEmusic_library_corpus_track_artists",
                    "FEmusic_library_corpus_artists",
                    -> collectMediaIds(page.items).forEach { id ->
                        followedIds.add(id)
                        followedIds.add(id.removePrefix("MPLA"))
                    }
                }
                page
            }
        }
    }

    // ── Playback History Sync (Tracker) ──────────────────────────────────────
    tracker {
        onTrackChanged { details ->
            if (!sendBackToGoogle.value || details == null) return@onTrackChanged
            api.reportPlaybackStart(details.track.id)
        }
        mark {
            thresholdMs { details ->
                val dur = details.durationMs
                if (dur != null && dur > 0L) (dur / 2L).coerceAtMost(30_000L) else 30_000L
            }
            handle { details ->
                if (!sendBackToGoogle.value) return@handle
                api.reportPlaybackWatchtime(details.track.id, details.positionMs)
            }
        }
    }

    // ── Search ───────────────────────────────────────────────────────────────
    search {
        suggestions {
            load { query ->
                if (query.isBlank()) return@load emptyList()
                val resp = api.searchSuggestions(query)
                InnertubeParsers.parseQuickSearch(resp)
            }
        }
        feed { query ->
            if (query.isNotBlank()) {
                tabs(*InnertubeParsers.parseSearchTabs().toTypedArray())
            }
            page { tab, cursor ->
                if (query.isBlank()) {
                    val resp = if (!cursor.isNullOrBlank()) {
                        api.browse(continuation = cursor)
                    } else {
                        api.browse(browseId = "FEmusic_explore")
                    }
                    val page = InnertubeParsers.parseFeedPage(resp, highQuality.value)
                    if (cursor.isNullOrBlank()) {
                        val (trending, rest) = page.items.partition { item ->
                            val title = when (item) {
                                is FeedItem.Section -> item.title
                                is FeedItem.Header -> item.title
                                else -> ""
                            }
                            title.contains("trending", ignoreCase = true)
                        }
                        if (trending.isNotEmpty()) {
                            return@page page.copy(items = trending + rest)
                        }
                    }
                    return@page page
                }
                val isAllTab = tab == null || tab.id == "all"
                val resp = if (!cursor.isNullOrBlank()) {
                    api.search(query = query, continuation = cursor)
                } else {
                    api.search(query = query, params = tab?.extras?.get("params"))
                }
                InnertubeParsers.parseFeedPage(
                    resp,
                    highQuality.value,
                    flattenToVerticalList = !isAllTab,
                )
            }
        }
    }

    // ── Dynamic Feeds ("See more" / categories) ──────────────────────────────
    feeds {
        feed { ref ->
            page { _, cursor ->
                val resp = if (!cursor.isNullOrBlank()) {
                    api.browse(continuation = cursor)
                } else {
                    api.browse(browseId = ref.id, params = ref.extras["params"])
                }
                InnertubeParsers.parseFeedPage(resp, highQuality.value)
            }
        }
    }

    // ── Tracks & Streams ─────────────────────────────────────────────────────
    val trackCacheTtlMs = 25L * 60L * 1000L
    val trackCacheMaxEntries = 64
    val trackCache = LinkedHashMap<String, Pair<Track, Long>>()
    val inFlightTrackLocks = mutableMapOf<String, Mutex>()

    val artistCoverCacheMaxEntries = 256
    val artistCoverCache = LinkedHashMap<String, dev.brahmkshatriya.echo.models.ImageSource>()

    fun cacheArtistCover(id: String?, name: String?, cover: dev.brahmkshatriya.echo.models.ImageSource?) {
        if (cover == null) return
        fun put(key: String) {
            if (artistCoverCache.size >= artistCoverCacheMaxEntries && key !in artistCoverCache) {
                artistCoverCache.remove(artistCoverCache.keys.first())
            }
            artistCoverCache[key] = cover
        }
        val cleanId = id?.removePrefix("MPLA")?.takeIf { it.startsWith("UC") }
        if (cleanId != null) put(cleanId)
        val cleanName = name?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        if (cleanName != null) put("name:$cleanName")
    }

    fun cachedArtistCover(artist: Artist): dev.brahmkshatriya.echo.models.ImageSource? {
        val cleanId = artist.id.removePrefix("MPLA").takeIf { it.startsWith("UC") }
        if (cleanId != null) artistCoverCache[cleanId]?.let { return it }
        val cleanName = artist.name.trim().lowercase().takeIf { it.isNotBlank() }
        if (cleanName != null) artistCoverCache["name:$cleanName"]?.let { return it }
        return null
    }

    fun getCachedTrack(cacheKey: String, nowMs: Long): Track? {
        val entry = trackCache[cacheKey] ?: return null
        val (cached, expiresAt) = entry
        return if (nowMs < expiresAt) {
            trackCache.remove(cacheKey)
            trackCache[cacheKey] = cached to expiresAt
            cached
        } else {
            trackCache.remove(cacheKey)
            null
        }
    }

    fun putCachedTrack(cacheKey: String, loaded: Track, nowMs: Long) {
        if (trackCache.size >= trackCacheMaxEntries) {
            trackCache.remove(trackCache.keys.first())
        }
        trackCache[cacheKey] = loaded to (nowMs + trackCacheTtlMs)
    }

    suspend fun tryLoadPremiumTrack(videoId: String, fallback: Track): Track? {
        if (!api.isLoggedIn() || api.isPremium != true) return null
        val (jsUrl, sts) = api.ensureWebPlayerConfig() ?: return null
        val playerJson = runCatching {
            api.postPlayer(videoId, SpoofClient.WEB_REMIX, signatureTimestamp = sts)
        }.getOrNull() ?: return null
        val adaptive = playerJson.objOrNull("streamingData")?.arrOrNull("adaptiveFormats") ?: return null
        val premiumInputs = adaptive.mapNotNull { el ->
            val obj = el.objOrNull() ?: return@mapNotNull null
            val itag = obj.intOrNull("itag") ?: return@mapNotNull null
            if (itag != 774 && itag != 141) return@mapNotNull null
            extractCipherInput(obj)
        }
        if (premiumInputs.isEmpty()) return null
        val solved = solveWebViewCipherBatch(webView, jsUrl, premiumInputs, this@extension.log)
        val loaded = InnertubeParsers.parseTrackDetailsAndStreamables(
            playerJson = playerJson,
            fallback = fallback,
            highQuality = highQuality.value,
            enableVideo = enableVideo.value,
            resolvedUrls = solved,
            forceOriginalAudio = forceOriginalAudio.value,
        )
        return loaded.takeIf { t ->
            t.streamables.any { it.id == "itag_774" || it.id == "itag_141" }
        }
    }

    tracks {
        load { partial ->
            val cacheKey = "${partial.id}|${enableVideo.value}|${spoofClientSetting.value}|${forceOriginalAudio.value}|${jioSaavn320.value}"
            val initialNow = kotlin.time.Clock.System.now().toEpochMilliseconds()
            getCachedTrack(cacheKey, initialNow)?.let { return@load it }

            // Single-flight lock so concurrent taps for the same track share one player request.
            val lock = inFlightTrackLocks.getOrPut(cacheKey) { Mutex() }
            try {
                lock.withLock {
                    val nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
                    getCachedTrack(cacheKey, nowMs)?.let { return@withLock it }

                    coroutineScope {
                        val clients = clientOrder()
                        var lastError: Throwable? = null
                        var lastPlayability: PlayabilityStatus? = null
                        val jioDeferred = if (jioSaavn320.value && !enableVideo.value) {
                            async {
                                runCatching {
                                    findJioSaavn320Stream(
                                        http = http,
                                        title = partial.title,
                                        artists = partial.artists.map { it.name },
                                        durationMs = partial.durationMs,
                                    )
                                }.getOrNull()
                            }
                        } else {
                            null
                        }
                    suspend fun finalizeTrack(loaded: Track): Track {
                        val enrichedArtists = loaded.artists.map { artist ->
                            if (artist.cover != null) {
                                cacheArtistCover(artist.id, artist.name, artist.cover)
                                artist
                            } else {
                                val cached = cachedArtistCover(artist)
                                if (cached != null) {
                                    artist.copy(cover = cached)
                                } else {
                                    val cleanId = artist.id.removePrefix("MPLA")
                                    val lazyCover = when {
                                        cleanId.startsWith("UC") -> ImageSource.Custom("artist_id:$cleanId")
                                        artist.name.isNotBlank() -> ImageSource.Custom("artist_name:${artist.name}")
                                        else -> null
                                    }
                                    if (lazyCover != null) artist.copy(cover = lazyCover) else artist
                                }
                            }
                        }
                        val enrichedAlbum = loaded.album?.let { alb ->
                            if (alb.cover != null) {
                                alb
                            } else {
                                val albCover = loaded.cover ?: ImageSource.Custom("album_id:${alb.id}")
                                alb.copy(cover = albCover)
                            }
                        }
                        val jioMatch = jioDeferred?.let {
                            withTimeoutOrNull(1_200L) { it.await() }.also { _ -> it.cancel() }
                        }
                        val validJioStream = jioMatch?.takeIf { m ->
                            val ytDur = loaded.durationMs
                            val jioDur = m.durationMs
                            ytDur == null || ytDur <= 0L || jioDur == null || kotlin.math.abs(jioDur - ytDur) <= 6_000L
                        }?.streamable
                        val mergedStreamables = if (validJioStream != null) {
                            listOf(validJioStream) + loaded.streamables
                        } else {
                            loaded.streamables
                        }
                        val finalTrack = loaded.copy(
                            artists = if (enrichedArtists != loaded.artists) enrichedArtists else loaded.artists,
                            album = enrichedAlbum,
                            streamables = mergedStreamables,
                        )
                        putCachedTrack(cacheKey, finalTrack, nowMs)
                        return finalTrack
                    }
                    val premiumTrack = if (
                        spoofClientSetting.value == "auto" ||
                        spoofClientSetting.value == SpoofClient.WEB_REMIX.id
                    ) {
                        runCatching { tryLoadPremiumTrack(partial.id, partial) }.getOrNull()
                    } else {
                        null
                    }
                    if (premiumTrack != null) {
                        return@coroutineScope finalizeTrack(premiumTrack)
                    }

                    val remaining = if (spoofClientSetting.value == "auto" && clients.size >= 2) {
                        val fastLanes = listOf(SpoofClient.VISIONOS, SpoofClient.ANDROID_VR, SpoofClient.IOS)
                        val raced = coroutineScope {
                            val winner = CompletableDeferred<Track>()
                            val done = CompletableDeferred<Unit>()
                            var pending = fastLanes.size
                            val jobs = fastLanes.map { client ->
                                launch {
                                    val playerJson = runCatching { api.postPlayer(partial.id, client) }
                                        .onFailure { lastError = it }
                                        .getOrNull()
                                    val loaded = playerJson?.let {
                                        val playability = evaluatePlayability(it)
                                        if (playability.issue != null) lastPlayability = playability
                                        InnertubeParsers.parseTrackDetailsAndStreamables(
                                            playerJson = it,
                                            fallback = partial,
                                            highQuality = highQuality.value,
                                            enableVideo = enableVideo.value,
                                            forceOriginalAudio = forceOriginalAudio.value,
                                        ).takeIf { t -> t.streamables.isNotEmpty() }
                                    }
                                    if (loaded != null && winner.complete(loaded)) {
                                        done.complete(Unit)
                                    } else {
                                        pending -= 1
                                        if (pending <= 0) done.complete(Unit)
                                    }
                                }
                            }
                            done.await()
                            jobs.forEach { it.cancel() }
                            if (winner.isCompleted) winner.await() else null
                        }
                            if (raced != null) {
                                return@coroutineScope finalizeTrack(raced)
                            }
                        clients.filterNot { it in fastLanes }
                    } else {
                        clients
                    }

                    for (client in remaining) {
                        val playerJson = runCatching { api.postPlayer(partial.id, client) }
                            .onFailure { lastError = it }
                            .getOrNull() ?: continue
                        val playability = evaluatePlayability(playerJson)
                        if (playability.issue != null) lastPlayability = playability
                        val loaded = InnertubeParsers.parseTrackDetailsAndStreamables(
                            playerJson = playerJson,
                            fallback = partial,
                            highQuality = highQuality.value,
                            enableVideo = enableVideo.value,
                            forceOriginalAudio = forceOriginalAudio.value,
                        )
                        if (loaded.streamables.isNotEmpty()) {
                            return@coroutineScope finalizeTrack(loaded)
                        }
                    }
                    jioDeferred?.cancel()
                    lastPlayability?.takeIf { it.issue != null }?.let {
                        throw it.toException(partial.id)
                    }
                    if (lastError != null) {
                        this@extension.log.warn("All spoof clients failed for ${partial.id}: ${lastError.message}")
                    }
                    throw EchoError.Network(message = "No playable direct/HLS stream found for ${partial.id}").asException()
                    }
                }
            } finally {
                if (!lock.isLocked) inFlightTrackLocks.remove(cacheKey)
            }
        }
        stream { track, streamable ->
            val url = streamable.extras["url"]?.takeIf { it.isNotBlank() }
                ?: throw EchoError.NotSupported.asException("Missing stream URL for ${streamable.id}")
            val isHls = streamable.extras["hls"] == "true"
            val isVideo = streamable.extras["isVideo"] == "true" || streamable.kind == Streamable.Kind.Video
            if (!isHls && !isVideo && shouldUseChunkedRawStream(url, info.platform)) {
                val initialLen = streamable.extras["contentLength"]?.toLongOrNull()
                StreamMedia.Raw(
                    stream = YtmChunkedAudioStream(
                        initialUrl = url,
                        initialContentLength = initialLen,
                        http = http,
                        logger = this@extension.log,
                        onRefresh = {
                            val cacheKey = "${track.id}|${enableVideo.value}|${spoofClientSetting.value}|${forceOriginalAudio.value}|${jioSaavn320.value}"
                            trackCache.remove(cacheKey)
                            runCatching { api.rotateVisitorData() }
                            var refreshed: RefreshedStreamUrl? = null
                            if (streamable.id == "itag_774" || streamable.id == "itag_141") {
                                val prem = runCatching { tryLoadPremiumTrack(track.id, track) }.getOrNull()
                                val match = prem?.streamables?.firstOrNull { it.id == streamable.id }
                                    ?: prem?.streamables?.firstOrNull { it.kind == Streamable.Kind.Audio }
                                val freshUrl = match?.extras?.get("url")?.takeIf { it.isNotBlank() }
                                if (freshUrl != null) {
                                    refreshed = RefreshedStreamUrl(
                                        url = freshUrl,
                                        contentLength = match.extras["contentLength"]?.toLongOrNull(),
                                    )
                                }
                            }
                            if (refreshed == null) {
                                for (client in clientOrder()) {
                                    val playerJson = runCatching { api.postPlayer(track.id, client) }.getOrNull() ?: continue
                                    val parsed = InnertubeParsers.parseTrackDetailsAndStreamables(
                                        playerJson = playerJson,
                                        fallback = track,
                                        highQuality = highQuality.value,
                                        enableVideo = enableVideo.value,
                                        forceOriginalAudio = forceOriginalAudio.value,
                                    )
                                    val match = parsed.streamables.firstOrNull { it.id == streamable.id }
                                        ?: parsed.streamables.firstOrNull { it.kind == Streamable.Kind.Audio }
                                    val freshUrl = match?.extras?.get("url")?.takeIf { it.isNotBlank() }
                                    if (freshUrl != null) {
                                        refreshed = RefreshedStreamUrl(
                                            url = freshUrl,
                                            contentLength = match.extras["contentLength"]?.toLongOrNull(),
                                        )
                                        break
                                    }
                                }
                            }
                            refreshed
                        },
                    ),
                    mimeType = streamable.mimeType ?: "audio/webm",
                )
            } else {
                InnertubeParsers.streamableToMedia(streamable)
                    ?: throw EchoError.NotSupported.asException("Missing stream URL for ${streamable.id}")
            }
        }
        feed { track ->
            page { _, cursor ->
                if (!cursor.isNullOrBlank()) {
                    val resp = api.browse(continuation = cursor)
                    return@page InnertubeParsers.parseFeedPage(resp, highQuality.value)
                }
                val nextResp = api.next(videoId = track.id)
                val relatedId = InnertubeParsers.extractRelatedBrowseId(nextResp)
                if (!relatedId.isNullOrBlank()) {
                    val browseResp = api.browse(browseId = relatedId)
                    val parsed = InnertubeParsers.parseFeedPage(browseResp, highQuality.value)
                    if (parsed.items.isNotEmpty()) return@page parsed
                }
                // Fallback to Up Next queue so the track info page still shows related songs
                val upNext = InnertubeParsers.parseRadioTracks(nextResp, highQuality.value)
                if (upNext.items.isNotEmpty()) {
                    listOf(
                        upNext.items.toSection(
                            id = "up_next_${track.id}",
                            title = "Up Next",
                            style = MediaCardStyle.Row,
                            layout = SectionLayout.Vertical,
                        ),
                    ).toFeedPage()
                } else {
                    emptyList<FeedItem>().toFeedPage()
                }
            }
        }
    }

    // ── Albums ───────────────────────────────────────────────────────────────
    albums {
        load { album ->
            val resp = api.browse(browseId = album.id)
            InnertubeParsers.parseAlbumHeaderAndTracks(resp, album, highQuality.value).first
        }
        suspend fun tryLoadPremiumTrack(videoId: String, fallback: Track): Track? {
        if (!api.isLoggedIn() || api.isPremium != true) return null
        val (jsUrl, sts) = api.ensureWebPlayerConfig() ?: return null
        val playerJson = runCatching {
            api.postPlayer(videoId, SpoofClient.WEB_REMIX, signatureTimestamp = sts)
        }.getOrNull() ?: return null
        val adaptive = playerJson.objOrNull("streamingData")?.arrOrNull("adaptiveFormats") ?: return null
        val premiumInputs = adaptive.mapNotNull { el ->
            val obj = el.objOrNull() ?: return@mapNotNull null
            val itag = obj.intOrNull("itag") ?: return@mapNotNull null
            if (itag != 774 && itag != 141) return@mapNotNull null
            extractCipherInput(obj)
        }
        if (premiumInputs.isEmpty()) return null
        val solved = solveWebViewCipherBatch(webView, jsUrl, premiumInputs, this@extension.log)
        val loaded = InnertubeParsers.parseTrackDetailsAndStreamables(
            playerJson = playerJson,
            fallback = fallback,
            highQuality = highQuality.value,
            enableVideo = enableVideo.value,
            resolvedUrls = solved,
            forceOriginalAudio = forceOriginalAudio.value,
        )
        return loaded.takeIf { t ->
            t.streamables.any { it.id == "itag_774" || it.id == "itag_141" }
        }
    }

    tracks { album, _ ->
            val resp = api.browse(browseId = album.id)
            InnertubeParsers.parseAlbumHeaderAndTracks(resp, album, highQuality.value).second.toFeedPage()
        }
    }

    // ── Artists ──────────────────────────────────────────────────────────────
    suspend fun resolveArtistBrowseId(artist: Artist): String {
        val raw = artist.id.removePrefix("MPLA").trim()
        if (raw.startsWith("UC") || raw.startsWith("MPSP") || raw.startsWith("VL") || raw.startsWith("PL")) {
            return raw
        }
        val query = artist.name.ifBlank { raw }
        if (query.isBlank()) return raw
        val searchResp = runCatching { api.search(query = query) }.getOrNull() ?: return raw
        val items = InnertubeParsers.parseFeedPage(searchResp, highQuality.value).items
        for (item in items) {
            val candidates = when (item) {
                is FeedItem.Media -> listOf(item.item)
                is FeedItem.Section -> item.mediaItems()
                else -> emptyList()
            }
            for (c in candidates) {
                when (c) {
                    is Artist -> if (c.id.startsWith("UC")) return c.id
                    is Playlist -> if (c.id.startsWith("MPSP")) return c.id
                    else -> {}
                }
            }
        }
        return raw
    }

    artists {
        load { artist ->
            val bid = resolveArtistBrowseId(artist)
            if (!bid.startsWith("UC") && !bid.startsWith("MPSP") && !bid.startsWith("VL") && !bid.startsWith("PL")) {
                return@load artist
            }
            val resp = api.browse(browseId = bid)
            if (bid.startsWith("MPSP") || bid.startsWith("VL") || bid.startsWith("PL")) {
                val (show, _) = InnertubeParsers.parsePlaylistHeaderAndTracks(
                    resp,
                    Playlist(id = bid, title = artist.name),
                    highQuality.value,
                )
                artist.copy(
                    id = bid,
                    name = show.title,
                    bio = show.description ?: artist.bio,
                    cover = show.cover ?: artist.cover,
                    background = show.cover ?: artist.background,
                )
            } else {
                InnertubeParsers.parseArtist(resp, artist.copy(id = bid), highQuality.value).also { loaded ->
                    cacheArtistCover(loaded.id, loaded.name, loaded.cover)
                }
            }
        }
        feed { artist ->
            page { _, cursor ->
                if (!cursor.isNullOrBlank()) {
                    val resp = api.browse(continuation = cursor)
                    return@page InnertubeParsers.parseFeedPage(resp, highQuality.value)
                }
                val bid = resolveArtistBrowseId(artist)
                if (!bid.startsWith("UC") && !bid.startsWith("MPSP") && !bid.startsWith("VL") && !bid.startsWith("PL")) {
                    return@page emptyList<FeedItem>().toFeedPage()
                }
                val resp = api.browse(browseId = bid)
                if (bid.startsWith("MPSP") || bid.startsWith("VL") || bid.startsWith("PL")) {
                    val (show, episodes) = InnertubeParsers.parsePlaylistHeaderAndTracks(
                        resp,
                        Playlist(id = bid, title = artist.name),
                        highQuality.value,
                    )
                    if (episodes.items.isNotEmpty()) {
                        listOf(
                            episodes.items.toSection(
                                id = "episodes_$bid",
                                title = show.title,
                                style = MediaCardStyle.Row,
                                layout = SectionLayout.Vertical,
                            ),
                        ).toFeedPage(nextCursor = episodes.nextCursor)
                    } else {
                        InnertubeParsers.parseFeedPage(resp, highQuality.value)
                    }
                } else {
                    InnertubeParsers.parseFeedPage(resp, highQuality.value)
                }
            }
        }
    }

    // ── Playlists & Editing ──────────────────────────────────────────────────
    fun normalizePlaylistBrowseId(rawId: String): String =
        if (rawId.startsWith("VL") || rawId.startsWith("MPSP")) rawId else "VL$rawId"

    playlists {
        load { playlist ->
            val bid = normalizePlaylistBrowseId(playlist.id)
            val resp = api.browse(browseId = bid)
            InnertubeParsers.parsePlaylistHeaderAndTracks(resp, playlist, highQuality.value).first
        }
        suspend fun tryLoadPremiumTrack(videoId: String, fallback: Track): Track? {
        if (!api.isLoggedIn() || api.isPremium != true) return null
        val (jsUrl, sts) = api.ensureWebPlayerConfig() ?: return null
        val playerJson = runCatching {
            api.postPlayer(videoId, SpoofClient.WEB_REMIX, signatureTimestamp = sts)
        }.getOrNull() ?: return null
        val adaptive = playerJson.objOrNull("streamingData")?.arrOrNull("adaptiveFormats") ?: return null
        val premiumInputs = adaptive.mapNotNull { el ->
            val obj = el.objOrNull() ?: return@mapNotNull null
            val itag = obj.intOrNull("itag") ?: return@mapNotNull null
            if (itag != 774 && itag != 141) return@mapNotNull null
            extractCipherInput(obj)
        }
        if (premiumInputs.isEmpty()) return null
        val solved = solveWebViewCipherBatch(webView, jsUrl, premiumInputs, this@extension.log)
        val loaded = InnertubeParsers.parseTrackDetailsAndStreamables(
            playerJson = playerJson,
            fallback = fallback,
            highQuality = highQuality.value,
            enableVideo = enableVideo.value,
            resolvedUrls = solved,
            forceOriginalAudio = forceOriginalAudio.value,
        )
        return loaded.takeIf { t ->
            t.streamables.any { it.id == "itag_774" || it.id == "itag_141" }
        }
    }

    tracks { playlist, cursor ->
            val bid = normalizePlaylistBrowseId(playlist.id)
            val resp = if (!cursor.isNullOrBlank()) {
                api.browse(continuation = cursor)
            } else {
                api.browse(browseId = bid)
            }
            InnertubeParsers.parsePlaylistHeaderAndTracks(resp, playlist, highQuality.value).second
        }
        feed { playlist ->
            page { _, cursor ->
                if (!cursor.isNullOrBlank()) {
                    val resp = api.browse(continuation = cursor)
                    return@page InnertubeParsers.parseFeedPage(resp, highQuality.value)
                }
                val bid = normalizePlaylistBrowseId(playlist.id)
                val initial = api.browse(browseId = bid)
                val relatedToken = InnertubeParsers.extractPlaylistRelatedContinuation(initial)
                if (!relatedToken.isNullOrBlank()) {
                    val contResp = api.browse(continuation = relatedToken)
                    InnertubeParsers.parseFeedPage(contResp, highQuality.value)
                } else {
                    InnertubeParsers.parseFeedPage(initial, highQuality.value)
                }
            }
        }
        editing {
            create { title, description ->
                val resp = api.createPlaylist(title, description)
                val id = resp.strOrNull("playlistId")
                    ?: throw EchoError.Custom("playlist_create", "Missing playlistId").asException()
                Playlist(id = "VL$id", title = title, description = description)
            }
            delete { playlist ->
                api.deletePlaylist(playlist.id)
            }
            editMetadata { playlist, title, description ->
                val actions = buildList {
                    add(buildJsonObject {
                        put("action", "ACTION_SET_PLAYLIST_NAME")
                        put("playlistName", title)
                    })
                    if (description != null) {
                        add(buildJsonObject {
                            put("action", "ACTION_SET_PLAYLIST_DESCRIPTION")
                            put("playlistDescription", description)
                        })
                    }
                }
                api.editPlaylist(playlist.id, actions)
            }
            addTracks { playlist, _, _, newTracks ->
                val actions = newTracks.map { t ->
                    buildJsonObject {
                        put("action", "ACTION_ADD_VIDEO")
                        put("addedVideoId", t.id)
                    }
                }
                api.editPlaylist(playlist.id, actions)
            }
            removeTracks { playlist, existing, indices ->
                val actions = indices.mapNotNull { idx ->
                    val t = existing.getOrNull(idx) ?: return@mapNotNull null
                    buildJsonObject {
                        put("action", "ACTION_REMOVE_VIDEO")
                        put("removedVideoId", t.id)
                    }
                }
                if (actions.isNotEmpty()) api.editPlaylist(playlist.id, actions)
            }
        }
    }

    // ── Radio ────────────────────────────────────────────────────────────────
    radio {
        from { item, _ ->
            when (item) {
                is Track -> Radio(id = "RDAMVM${item.id}", title = "${item.title} Radio")
                is Album -> Radio(id = "RDAMPL${item.id}", title = "${item.title} Radio")
                is Playlist -> Radio(id = "RDAMPL${item.id.removePrefix("VL")}", title = "${item.title} Radio")
                is Artist -> {
                    val bid = item.id.removePrefix("MPLA")
                    val cachedRadioId = item.extras["radioId"]
                    val cachedRadioVid = item.extras["radioVideoId"]
                    val (radioId, radioVid) = if (!cachedRadioId.isNullOrBlank()) {
                        cachedRadioId to cachedRadioVid
                    } else {
                        val resp = api.browse(browseId = bid)
                        val loaded = InnertubeParsers.parseArtist(resp, item.copy(id = bid), highQuality.value)
                        loaded.extras["radioId"] to loaded.extras["radioVideoId"]
                    }
                    if (radioId.isNullOrBlank()) {
                        throw EchoError.NotSupported.asException("Radio unavailable for ${item.name}")
                    }
                    Radio(
                        id = radioId,
                        title = "${item.name} Radio",
                        extras = if (!radioVid.isNullOrBlank()) mapOf("videoId" to radioVid) else emptyMap(),
                    )
                }
                is Radio -> item
                else -> throw EchoError.NotSupported.asException("Cannot start radio from ${item::class.simpleName}")
            }
        }
        suspend fun tryLoadPremiumTrack(videoId: String, fallback: Track): Track? {
        if (!api.isLoggedIn() || api.isPremium != true) return null
        val (jsUrl, sts) = api.ensureWebPlayerConfig() ?: return null
        val playerJson = runCatching {
            api.postPlayer(videoId, SpoofClient.WEB_REMIX, signatureTimestamp = sts)
        }.getOrNull() ?: return null
        val adaptive = playerJson.objOrNull("streamingData")?.arrOrNull("adaptiveFormats") ?: return null
        val premiumInputs = adaptive.mapNotNull { el ->
            val obj = el.objOrNull() ?: return@mapNotNull null
            val itag = obj.intOrNull("itag") ?: return@mapNotNull null
            if (itag != 774 && itag != 141) return@mapNotNull null
            extractCipherInput(obj)
        }
        if (premiumInputs.isEmpty()) return null
        val solved = solveWebViewCipherBatch(webView, jsUrl, premiumInputs, this@extension.log)
        val loaded = InnertubeParsers.parseTrackDetailsAndStreamables(
            playerJson = playerJson,
            fallback = fallback,
            highQuality = highQuality.value,
            enableVideo = enableVideo.value,
            resolvedUrls = solved,
            forceOriginalAudio = forceOriginalAudio.value,
        )
        return loaded.takeIf { t ->
            t.streamables.any { it.id == "itag_774" || it.id == "itag_141" }
        }
    }

    tracks { radio, cursor ->
            val resp = if (!cursor.isNullOrBlank()) {
                api.next(continuation = cursor)
            } else {
                api.next(
                    videoId = radio.extras["videoId"],
                    playlistId = radio.id,
                )
            }
            InnertubeParsers.parseRadioTracks(resp, highQuality.value)
        }
    }

    // ── Lyrics ───────────────────────────────────────────────────────────────
    lyrics {
        forTrack { track, _ ->
            val out = mutableListOf<Lyrics>()
            val ytmLyric = runCatching {
                val nextResp = api.next(videoId = track.id)
                val lyricsId = InnertubeParsers.extractLyricsBrowseId(nextResp) ?: return@runCatching null
                val browseResp = api.browse(browseId = lyricsId)
                val content = InnertubeParsers.parseYtmLyricsContent(browseResp) ?: return@runCatching null
                Lyrics(
                    id = lyricsId,
                    title = track.title,
                    subtitle = "YouTube Music",
                    content = content,
                )
            }.getOrNull()
            if (ytmLyric != null) out.add(ytmLyric)
            // Try Unison (unison.boidu.dev) using YTM videoId for word/line-synced lyrics
            runCatching {
                val unisonResp = api.fetchUnisonLyrics(track.id, track.title, track.artists.firstOrNull()?.name)
                    ?: return@runCatching null
                val content = InnertubeParsers.parseUnisonLyricsContent(unisonResp) ?: return@runCatching null
                Lyrics(
                    id = "unison_${track.id}",
                    title = track.title,
                    subtitle = "Unison",
                    content = content,
                )
            }.getOrNull()?.let { out.add(0, it) }
            // Fall back to synced YouTube captions (line- or word-synced) when no synced lyrics exist
            if (useCaptionsAsLyrics.value && out.none { it.content is Lyrics.Line || it.content is Lyrics.Word }) {
                runCatching {
                    val capTrack = listOf(SpoofClient.ANDROID_VR, SpoofClient.IOS).firstNotNullOfOrNull { client ->
                        runCatching { api.postPlayer(track.id, client) }.getOrNull()
                            ?.let { InnertubeParsers.selectBestCaptionTrack(it, languageCode.value) }
                    } ?: return@runCatching null
                    val body = api.fetchCaptionBody(capTrack.baseUrl) ?: return@runCatching null
                    val content = InnertubeParsers.parseCaptionContent(body, capTrack.autoGenerated)
                        ?: return@runCatching null
                    Lyrics(
                        id = "captions_${track.id}_${capTrack.languageCode}",
                        title = track.title,
                        subtitle = if (capTrack.autoGenerated) "YouTube Auto Captions" else "YouTube Captions",
                        content = content,
                    )
                }.getOrNull()?.let { out.add(it) }
            }
            out.toFeedPage()
        }
        load { lyrics -> lyrics }
    }

    // ── Actions ──────────────────────────────────────────────────────────────
    suspend fun resolveAlbumPlaylistId(album: Album): String {
        album.extras["playlistId"]?.takeIf { it.isNotBlank() }?.let { return it }
        if (album.id.startsWith("OLAK")) return album.id
        val resp = api.browse(browseId = album.id.removePrefix("MPLA"))
        return InnertubeParsers.parseAlbumHeaderAndTracks(resp, album, highQuality.value)
            .first.extras["playlistId"]
            ?: throw EchoError.NotSupported.asException("Could not resolve album playlist ID for ${album.title}")
    }

    actions {
        like {
            check { item ->
                ensureLikesHydrated()
                when (item) {
                    is Track -> item.id in likedTrackIds
                    is Playlist -> item.id in savedContainerIds ||
                        item.id.removePrefix("VL") in savedContainerIds ||
                        item.id.removePrefix("MPSP") in savedContainerIds
                    is Album -> item.id in savedContainerIds || item.id.removePrefix("MPLA") in savedContainerIds
                    else -> false
                }
            }
            set { item, liked ->
                when (item) {
                    is Track -> {
                        api.setLike(item.id, liked)
                        if (liked) likedTrackIds.add(item.id) else likedTrackIds.remove(item.id)
                    }
                    is Playlist -> {
                        api.setPlaylistLike(item.id.removePrefix("VL").removePrefix("MPSP"), liked)
                        if (liked) {
                            savedContainerIds.add(item.id)
                            savedContainerIds.add(item.id.removePrefix("VL"))
                            savedContainerIds.add(item.id.removePrefix("MPSP"))
                        } else {
                            savedContainerIds.remove(item.id)
                            savedContainerIds.remove(item.id.removePrefix("VL"))
                            savedContainerIds.remove(item.id.removePrefix("MPSP"))
                        }
                    }
                    is Album -> {
                        api.setPlaylistLike(resolveAlbumPlaylistId(item), liked)
                        if (liked) {
                            savedContainerIds.add(item.id)
                            savedContainerIds.add(item.id.removePrefix("MPLA"))
                        } else {
                            savedContainerIds.remove(item.id)
                            savedContainerIds.remove(item.id.removePrefix("MPLA"))
                        }
                    }
                    else -> throw EchoError.NotSupported.asException()
                }
            }
        }
        save {
            check { item ->
                ensureLikesHydrated()
                when (item) {
                    is Playlist -> item.id in savedContainerIds ||
                        item.id.removePrefix("VL") in savedContainerIds ||
                        item.id.removePrefix("MPSP") in savedContainerIds
                    is Album -> item.id in savedContainerIds || item.id.removePrefix("MPLA") in savedContainerIds
                    else -> false
                }
            }
            set { item, saved ->
                when (item) {
                    is Playlist -> {
                        api.setPlaylistLike(item.id.removePrefix("VL").removePrefix("MPSP"), saved)
                        if (saved) {
                            savedContainerIds.add(item.id)
                            savedContainerIds.add(item.id.removePrefix("VL"))
                            savedContainerIds.add(item.id.removePrefix("MPSP"))
                        } else {
                            savedContainerIds.remove(item.id)
                            savedContainerIds.remove(item.id.removePrefix("VL"))
                            savedContainerIds.remove(item.id.removePrefix("MPSP"))
                        }
                    }
                    is Album -> {
                        api.setPlaylistLike(resolveAlbumPlaylistId(item), saved)
                        if (saved) {
                            savedContainerIds.add(item.id)
                            savedContainerIds.add(item.id.removePrefix("MPLA"))
                        } else {
                            savedContainerIds.remove(item.id)
                            savedContainerIds.remove(item.id.removePrefix("MPLA"))
                        }
                    }
                    else -> throw EchoError.NotSupported.asException()
                }
            }
        }
        follow {
            check { item ->
                val subId = item.extras["subId"] ?: item.id.removePrefix("MPLA")
                val serverState = item.extras["isSubscribed"]?.toBooleanStrictOrNull()
                if (serverState != null) {
                    if (serverState) {
                        followedIds.add(subId)
                        followedIds.add(item.id.removePrefix("MPLA"))
                    } else {
                        followedIds.remove(subId)
                        followedIds.remove(item.id.removePrefix("MPLA"))
                    }
                    return@check serverState
                }
                ensureFollowsHydrated()
                subId in followedIds || item.id.removePrefix("MPLA") in followedIds
            }
            set { item, following ->
                if (item is Artist) {
                    val subId = item.extras["subId"] ?: item.id.removePrefix("MPLA")
                    api.setSubscribe(subId, following)
                    if (following) {
                        followedIds.add(subId)
                        followedIds.add(item.id.removePrefix("MPLA"))
                    } else {
                        followedIds.remove(subId)
                        followedIds.remove(item.id.removePrefix("MPLA"))
                    }
                } else {
                    throw EchoError.NotSupported.asException()
                }
            }
        }
        share { item ->
            when (item) {
                is Track -> "https://music.youtube.com/watch?v=${item.id}"
                is Album -> "https://music.youtube.com/browse/${item.id}"
                is Artist -> "https://music.youtube.com/channel/${item.id}"
                is Playlist -> "https://music.youtube.com/playlist?list=${item.id.removePrefix("VL")}"
                is Radio -> "https://music.youtube.com/watch?list=${item.id}"
                else -> "https://music.youtube.com/"
            }
        }
    }

    // ── Lazy Custom Images ───────────────────────────────────────────────────
    images {
        load { id ->
            when {
                id.startsWith("album_id:") -> {
                    val bid = id.removePrefix("album_id:")
                    runCatching {
                        val resp = api.browse(browseId = bid)
                        InnertubeParsers.parseAlbumHeaderAndTracks(resp, Album(id = bid, title = ""), highQuality.value)
                            .first.cover
                    }.getOrNull()
                }
                id.startsWith("artist_id:") -> {
                    val bid = id.removePrefix("artist_id:")
                    artistCoverCache[bid]?.let { return@load it }
                    runCatching {
                        val resp = api.browse(browseId = bid)
                        InnertubeParsers.parseArtist(resp, Artist(id = bid, name = ""), highQuality.value).cover
                    }.getOrNull()?.also { cacheArtistCover(bid, null, it) }
                }
                id.startsWith("artist_name:") -> {
                    val name = id.removePrefix("artist_name:")
                    val cacheKey = "name:${name.trim().lowercase()}"
                    artistCoverCache[cacheKey]?.let { return@load it }
                    val artistSearchParams = "EgWKAQIgAWoMEAMQBBAJEAoQBRAREBA="
                    runCatching {
                        val resp = api.search(query = name, params = artistSearchParams)
                        val items = InnertubeParsers.parseFeedPage(resp, highQuality.value).items
                        val match = items.asSequence()
                            .mapNotNull { (it as? FeedItem.Media)?.item as? Artist }
                            .firstOrNull { it.cover != null && it.name.equals(name, ignoreCase = true) }
                            ?: items.asSequence()
                                .mapNotNull { (it as? FeedItem.Media)?.item as? Artist }
                                .firstOrNull { it.cover != null && it.id.startsWith("UC") }
                        match?.cover?.also { cacheArtistCover(match.id, name, it) }
                    }.getOrNull()
                }
                else -> null
            }
        }
    }

    // ── Deep Links ───────────────────────────────────────────────────────────
    links {
        resolve { url ->
            val videoId = Regex("""[?&]v=([A-Za-z0-9_-]{11})""").find(url)?.groupValues?.get(1)
                ?: Regex("""youtu\.be/([A-Za-z0-9_-]{11})""").find(url)?.groupValues?.get(1)
            if (videoId != null) return@resolve DeepLinkTarget.Media(Track(id = videoId, title = videoId))

            val listId = Regex("""[?&]list=([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
            if (listId != null) {
                return@resolve DeepLinkTarget.Media(
                    Playlist(id = if (listId.startsWith("VL")) listId else "VL$listId", title = listId),
                )
            }

            val channelId = Regex("""/channel/(UC[A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
            if (channelId != null) return@resolve DeepLinkTarget.Media(Artist(id = channelId, name = channelId))

            val browseId = Regex("""/browse/([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
            if (browseId != null) {
                return@resolve if (browseId.startsWith("MPREb_")) {
                    DeepLinkTarget.Media(Album(id = browseId, title = browseId))
                } else {
                    DeepLinkTarget.Media(Playlist(id = browseId, title = browseId))
                }
            }
            null
        }
    }
}
