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
import dev.brahmkshatriya.echo.models.Lyrics
import dev.brahmkshatriya.echo.models.Playlist
import dev.brahmkshatriya.echo.models.Radio
import dev.brahmkshatriya.echo.models.StandardFeedItem
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.models.WebProfile
import dev.brahmkshatriya.echo.models.asException
import dev.brahmkshatriya.echo.models.toFeedPage
import dev.brahmkshatriya.echo.models.toImageSource
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Extension("youtube_music")
val youtubeMusic = extension {
    // ── Settings ─────────────────────────────────────────────────────────────
    val highQuality by settings.switch(
        key = "high_quality",
        title = "High Thumbnail Quality",
        default = true,
        summary = "Use high-resolution thumbnails (uses slightly more data).",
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

    val api = InnertubeClient(
        http = http,
        credentials = credentials,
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

    // ── Auth ─────────────────────────────────────────────────────────────────
    auth {
        onAccountChanged { account ->
            if (account == null) {
                api.setCookie(null)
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
                api.setCookie(cookieStr)
                val (name, avatar) = api.fetchAccountInfo() ?: ("YouTube Music User" to "")
                AuthResult(
                    account = Account(
                        id = "ytm_account",
                        name = name,
                        avatar = avatar.takeIf { it.isNotBlank() }?.toImageSource(),
                    ),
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
                api.setCookie(raw)
                val (name, avatar) = api.fetchAccountInfo() ?: ("YouTube Music User" to "")
                AuthResult(
                    account = Account(
                        id = "ytm_account",
                        name = name,
                        avatar = avatar.takeIf { it.isNotBlank() }?.toImageSource(),
                    ),
                )
            }
        }
    }

    // ── Home ─────────────────────────────────────────────────────────────────
    home {
        feed {
            page { tab, cursor ->
                val resp = if (!cursor.isNullOrBlank()) {
                    api.browse(continuation = cursor)
                } else {
                    api.browse(
                        browseId = "FEmusic_home",
                        params = tab?.extras?.get("params"),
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
                val resp = if (!cursor.isNullOrBlank()) {
                    api.browse(continuation = cursor, requireAuth = true)
                } else {
                    api.browse(browseId = browseId, requireAuth = true)
                }
                InnertubeParsers.parseFeedPage(resp, highQuality.value)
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
            tabs(*InnertubeParsers.parseSearchTabs().toTypedArray())
            page { tab, cursor ->
                if (query.isBlank()) return@page emptyList<dev.brahmkshatriya.echo.models.StandardFeedItem>().toFeedPage()
                val resp = if (!cursor.isNullOrBlank()) {
                    api.search(query = query, continuation = cursor)
                } else {
                    api.search(query = query, params = tab?.extras?.get("params"))
                }
                InnertubeParsers.parseFeedPage(resp, highQuality.value)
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
    tracks {
        load { partial ->
            var lastError: Throwable? = null
            for (client in clientOrder()) {
                val playerJson = runCatching { api.postPlayer(partial.id, client) }
                    .onFailure { lastError = it }
                    .getOrNull() ?: continue
                val loaded = InnertubeParsers.parseTrackDetailsAndStreamables(
                    playerJson = playerJson,
                    fallback = partial,
                    highQuality = highQuality.value,
                    enableVideo = enableVideo.value,
                )
                if (loaded.streamables.isNotEmpty()) {
                    return@load loaded
                }
            }
            if (lastError != null) {
                this@extension.log.warn("All spoof clients failed for ${partial.id}: ${lastError.message}")
            }
            throw EchoError.Network(message = "No playable direct/HLS stream found for ${partial.id}").asException()
        }
        stream { _, streamable ->
            InnertubeParsers.streamableToMedia(streamable)
                ?: throw EchoError.NotSupported.asException("Missing stream URL for ${streamable.id}")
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
                        StandardFeedItem.TrackList(
                            id = "up_next_${track.id}",
                            title = "Up Next",
                            tracks = upNext.items,
                        ),
                    ).toFeedPage()
                } else {
                    emptyList<StandardFeedItem>().toFeedPage()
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
        tracks { album, _ ->
            val resp = api.browse(browseId = album.id)
            InnertubeParsers.parseAlbumHeaderAndTracks(resp, album, highQuality.value).second.toFeedPage()
        }
    }

    // ── Artists ──────────────────────────────────────────────────────────────
    artists {
        load { artist ->
            val resp = api.browse(browseId = artist.id)
            InnertubeParsers.parseArtist(resp, artist, highQuality.value)
        }
        feed { artist ->
            page { _, cursor ->
                val resp = if (!cursor.isNullOrBlank()) {
                    api.browse(continuation = cursor)
                } else {
                    api.browse(browseId = artist.id)
                }
                InnertubeParsers.parseFeedPage(resp, highQuality.value)
            }
        }
    }

    // ── Playlists & Editing ──────────────────────────────────────────────────
    playlists {
        load { playlist ->
            val bid = if (playlist.id.startsWith("VL")) playlist.id else "VL${playlist.id}"
            val resp = api.browse(browseId = bid)
            InnertubeParsers.parsePlaylistHeaderAndTracks(resp, playlist, highQuality.value).first
        }
        tracks { playlist, cursor ->
            val bid = if (playlist.id.startsWith("VL")) playlist.id else "VL${playlist.id}"
            val resp = if (!cursor.isNullOrBlank()) {
                api.browse(continuation = cursor)
            } else {
                api.browse(browseId = bid)
            }
            InnertubeParsers.parsePlaylistHeaderAndTracks(resp, playlist, highQuality.value).second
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
                is Artist -> Radio(id = "RDAT${item.id}", title = "${item.name} Radio")
                is Radio -> item
                else -> throw EchoError.NotSupported.asException("Cannot start radio from ${item::class.simpleName}")
            }
        }
        tracks { radio, cursor ->
            val resp = if (!cursor.isNullOrBlank()) {
                api.next(continuation = cursor)
            } else {
                api.next(playlistId = radio.id)
            }
            InnertubeParsers.parseRadioTracks(resp, highQuality.value)
        }
    }

    // ── Lyrics ───────────────────────────────────────────────────────────────
    lyrics {
        forTrack { track, _ ->
            val out = mutableListOf<Lyrics>()
            runCatching {
                val nextResp = api.next(videoId = track.id)
                val lyricsId = InnertubeParsers.extractLyricsBrowseId(nextResp)
                if (!lyricsId.isNullOrBlank()) {
                    val browseResp = api.browse(browseId = lyricsId)
                    val text = InnertubeParsers.parseYtmLyricsText(browseResp)
                    if (!text.isNullOrBlank()) {
                        out.add(
                            Lyrics(
                                id = lyricsId,
                                title = track.title,
                                subtitle = "YouTube Music",
                                content = Lyrics.Simple(text),
                            ),
                        )
                    }
                }
            }
            // Also try LRCLIB for synced lyrics
            val artistName = track.artists.firstOrNull()?.name
            api.fetchLrcLib(track.title, artistName, track.durationMs)?.let { lrcObj ->
                InnertubeParsers.parseLrcLibContent(lrcObj)?.let { content ->
                    val id = lrcObj.strOrNull("id") ?: track.id
                    out.add(
                        0,
                        Lyrics(
                            id = "lrclib_$id",
                            title = lrcObj.strOrNull("trackName") ?: track.title,
                            subtitle = "LRCLIB",
                            content = content,
                        ),
                    )
                }
            }
            out.toFeedPage()
        }
        load { lyrics -> lyrics }
    }

    // ── Actions ──────────────────────────────────────────────────────────────
    actions {
        like {
            check { false }
            set { item, liked ->
                when (item) {
                    is Track -> api.setLike(item.id, liked)
                    is Playlist -> api.setPlaylistLike(item.id, liked)
                    else -> throw EchoError.NotSupported.asException()
                }
            }
        }
        follow {
            check { false }
            set { item, following ->
                if (item is Artist) api.setSubscribe(item.id, following)
                else throw EchoError.NotSupported.asException()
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
