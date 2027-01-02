package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.models.Album
import dev.brahmkshatriya.echo.models.Artist
import dev.brahmkshatriya.echo.models.CardColor
import dev.brahmkshatriya.echo.models.FeedPage
import dev.brahmkshatriya.echo.models.FeedRef
import dev.brahmkshatriya.echo.models.ImageSource
import dev.brahmkshatriya.echo.models.ItemAction
import dev.brahmkshatriya.echo.models.Lyrics
import dev.brahmkshatriya.echo.models.MediaCardStyle
import dev.brahmkshatriya.echo.models.MediaItem
import dev.brahmkshatriya.echo.models.PartialDate
import dev.brahmkshatriya.echo.models.Playlist
import dev.brahmkshatriya.echo.models.QuickSearchItem
import dev.brahmkshatriya.echo.models.Radio
import dev.brahmkshatriya.echo.models.FeedItem
import dev.brahmkshatriya.echo.models.SectionLayout
import dev.brahmkshatriya.echo.models.StreamMedia
import dev.brahmkshatriya.echo.models.Streamable
import dev.brahmkshatriya.echo.models.Tab
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.models.toFeedItem
import dev.brahmkshatriya.echo.models.toFeedPage
import dev.brahmkshatriya.echo.models.toImageSource
import dev.brahmkshatriya.echo.models.toSection
import dev.brahmkshatriya.echo.models.toStreamMedia
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

// ── Safe JSON navigation helpers ──────────────────────────────────────────────

internal fun JsonElement?.objOrNull(): JsonObject? = this as? JsonObject
internal fun JsonObject.objOrNull(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.arrOrNull(key: String): JsonArray? = this[key] as? JsonArray
internal fun JsonObject.strOrNull(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.intOrNull(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.longOrNull(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

internal fun JsonObject.joinedRuns(): String? {
    val simple = strOrNull("simpleText")
    if (!simple.isNullOrBlank()) return simple
    val runs = arrOrNull("runs") ?: return null
    val text = buildString {
        for (el in runs) {
            el.objOrNull()?.strOrNull("text")?.let { append(it) }
        }
    }
    return text.takeIf { it.isNotBlank() }
}

internal fun JsonObject.bestThumbnailUrl(highQuality: Boolean, maxSize: Int = 544): String? {
    fun JsonObject.extractThumbArray(): JsonArray? =
        objOrNull("musicThumbnailRenderer")?.objOrNull("thumbnail")?.arrOrNull("thumbnails")
            ?: objOrNull("croppedSquareThumbnailRenderer")?.objOrNull("thumbnail")?.arrOrNull("thumbnails")
            ?: objOrNull("musicAnimatedThumbnailRenderer")?.objOrNull("backupRenderer")
                ?.objOrNull("musicThumbnailRenderer")?.objOrNull("thumbnail")?.arrOrNull("thumbnails")
            ?: arrOrNull("thumbnails")

    val thumbs = extractThumbArray()
        ?: objOrNull("thumbnail")?.extractThumbArray()
        ?: objOrNull("thumbnailRenderer")?.extractThumbArray()
        ?: objOrNull("foregroundThumbnail")?.extractThumbArray()
        ?: return null
    val chosen = if (highQuality) {
        thumbs.maxByOrNull { it.objOrNull()?.intOrNull("width") ?: 0 }
    } else {
        thumbs.firstOrNull()
    }
    val url = chosen?.objOrNull()?.strOrNull("url") ?: return null
    return normalizeThumbUrl(url, highQuality, maxSize)
}

internal fun normalizeThumbUrl(raw: String, highQuality: Boolean, maxSize: Int = 544): String {
    val url = if (raw.startsWith("//")) "https:$raw" else raw
    if (highQuality && "googleusercontent.com" in url) {
        val eqIdx = url.lastIndexOf('=')
        if (eqIdx > url.lastIndexOf('/')) {
            val suffix = url.substring(eqIdx + 1)
            val currentWidth = Regex("""w(\d+)""").find(suffix)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            // Never downgrade high-res wide artist banners (e.g. w2880-h1200-p-l90-rj)
            if (currentWidth < maxSize) {
                return url.substring(0, eqIdx) + "=w$maxSize-h$maxSize-l90-rj"
            }
        }
    }
    if (highQuality && "i.ytimg.com/vi/" in url) {
        return url
            .replace("/mqdefault.jpg", "/sddefault.jpg")
            .replace("/hqdefault.jpg", "/sddefault.jpg")
            .replace("/default.jpg", "/sddefault.jpg")
    }
    return url
}

private fun ImageSource.upscale(highQuality: Boolean, maxSize: Int = 1200): ImageSource =
    if (this is ImageSource.Url && highQuality) {
        copy(url = normalizeThumbUrl(url, highQuality = true, maxSize = maxSize))
    } else {
        this
    }

internal fun parseDurationMs(text: String?): Long? {
    if (text.isNullOrBlank()) return null
    val parts = text.trim().split(':').mapNotNull { it.toLongOrNull() }
    return when (parts.size) {
        2 -> (parts[0] * 60 + parts[1]) * 1000L
        3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000L
        else -> null
    }
}

internal fun extractContinuation(obj: JsonObject?): String? {
    if (obj == null) return null
    obj.arrOrNull("continuations")
        ?.firstOrNull()
        ?.objOrNull()
        ?.objOrNull("nextContinuationData")
        ?.strOrNull("continuation")
        ?.let { return it }
    obj.arrOrNull("contents")?.lastOrNull()?.objOrNull()
        ?.objOrNull("continuationItemRenderer")
        ?.objOrNull("continuationEndpoint")
        ?.objOrNull("continuationCommand")
        ?.strOrNull("token")
        ?.let { return it }
    return null
}

// ── Parsers for YouTube Music Innertube responses ─────────────────────────────

internal object InnertubeParsers {

    private val trackActions = setOf(ItemAction.Play, ItemAction.Radio, ItemAction.Like, ItemAction.Share)
    private val containerActions = setOf(ItemAction.Play, ItemAction.Radio, ItemAction.Save, ItemAction.Share)
    private val artistActions = setOf(ItemAction.Radio, ItemAction.Follow, ItemAction.Share)

    fun parseSearchTabs(): List<Tab> = listOf(
        Tab("all", "All"),
        Tab("songs", "Songs", mapOf("params" to "EgWKAQIIAWoMEAMQBBAJEAoQBRAREBA=")),
        Tab("videos", "Videos", mapOf("params" to "EgWKAQIQAWoMEAMQBBAJEAoQBRAREBA=")),
        Tab("albums", "Albums", mapOf("params" to "EgWKAQIYAWoMEAMQBBAJEAoQBRAREBA=")),
        Tab("artists", "Artists", mapOf("params" to "EgWKAQIgAWoMEAMQBBAJEAoQBRAREBA=")),
        Tab("playlists", "Playlists", mapOf("params" to "EgeKAQQoAEABagoQAxAEEAkQChAF")),
    )

    fun parseLibraryTabs(): List<Tab> = listOf(
        Tab("playlists", "Playlists", mapOf("browseId" to "FEmusic_liked_playlists")),
        Tab("songs", "Songs", mapOf("browseId" to "FEmusic_liked_videos")),
        Tab("albums", "Albums", mapOf("browseId" to "FEmusic_liked_albums")),
        Tab("artists", "Artists", mapOf("browseId" to "FEmusic_library_corpus_track_artists")),
        Tab("subscriptions", "Subscriptions", mapOf("browseId" to "FEmusic_library_corpus_artists")),
        Tab("channels", "Channels", mapOf("browseId" to "FEchannels")),
        Tab("podcasts", "Podcasts", mapOf("browseId" to "FEmusic_library_non_music_audio_list")),
        Tab("history", "History", mapOf("browseId" to "FEmusic_history")),
    )

    fun parseChannelsPage(response: JsonObject, highQuality: Boolean): FeedPage<FeedItem> {
        val artists = mutableListOf<Artist>()
        val seen = mutableSetOf<String>()
        var nextCursor: String? = null

        fun walk(el: JsonElement?) {
            when (el) {
                is JsonObject -> {
                    val ch = el.objOrNull("channelRenderer") ?: el.objOrNull("gridChannelRenderer")
                    if (ch != null) {
                        val id = ch.strOrNull("channelId")
                        val name = ch.objOrNull("title")?.let { it.strOrNull("simpleText") ?: it.joinedRuns() }
                        if (!id.isNullOrBlank() && !name.isNullOrBlank() && seen.add(id)) {
                            val sub = ch.objOrNull("subscriberCountText")
                                ?.let { it.strOrNull("simpleText") ?: it.joinedRuns() }
                            val cover = ch.bestThumbnailUrl(highQuality, maxSize = 544)?.toImageSource()
                            artists.add(
                                Artist(
                                    id = id,
                                    name = name,
                                    subtitle = sub,
                                    cover = cover,
                                    actions = artistActions,
                                    extras = mapOf("subId" to id, "isSubscribed" to "true"),
                                ),
                            )
                        }
                    }
                    if (nextCursor == null) {
                        el.objOrNull("continuationItemRenderer")
                            ?.objOrNull("continuationEndpoint")
                            ?.objOrNull("continuationCommand")
                            ?.strOrNull("token")
                            ?.let { nextCursor = it }
                    }
                    el.values.forEach(::walk)
                }
                is JsonArray -> el.forEach(::walk)
                else -> {}
            }
        }
        walk(response)
        val items = artists.map { FeedItem.Media(it) }
        return items.toFeedPage(nextCursor = nextCursor)
    }

    fun parseQuickSearch(response: JsonObject): List<QuickSearchItem> {
        val out = mutableListOf<QuickSearchItem>()
        val contents = response.arrOrNull("contents") ?: return out
        for (sectionEl in contents) {
            val items = sectionEl.objOrNull()
                ?.objOrNull("searchSuggestionsSectionRenderer")
                ?.arrOrNull("contents")
                ?: continue
            for (itemEl in items) {
                val renderer = itemEl.objOrNull()
                    ?.objOrNull("searchSuggestionRenderer")
                    ?: continue
                val query = renderer.objOrNull("navigationEndpoint")
                    ?.objOrNull("searchEndpoint")
                    ?.strOrNull("query")
                    ?: renderer.objOrNull("suggestion")?.joinedRuns()
                    ?: continue
                out.add(QuickSearchItem.Query(query = query))
            }
        }
        return out
    }

    fun parseHomeTabs(response: JsonObject): List<Tab> {
        val tabs = mutableListOf<Tab>()
        val sectionList = response.objOrNull("contents")
            ?.objOrNull("singleColumnBrowseResultsRenderer")
            ?.arrOrNull("tabs")
            ?.firstOrNull()?.objOrNull()
            ?.objOrNull("tabRenderer")
            ?.objOrNull("content")
            ?.objOrNull("sectionListRenderer")
            ?: return emptyList()
        val chipTabs = mutableListOf<Tab>()
        sectionList.objOrNull("header")
            ?.objOrNull("chipCloudRenderer")
            ?.arrOrNull("chips")
            ?.forEachIndexed { idx, chipEl ->
                val chip = chipEl.objOrNull()?.objOrNull("chipCloudChipRenderer") ?: return@forEachIndexed
                val label = chip.objOrNull("text")?.joinedRuns() ?: return@forEachIndexed
                val params = chip.objOrNull("navigationEndpoint")
                    ?.objOrNull("browseEndpoint")
                    ?.strOrNull("params")
                val extras = if (params != null) mapOf("params" to params) else emptyMap()
                chipTabs.add(Tab(id = params ?: "chip_$idx", title = label, extras = extras))
            }
        if (chipTabs.isNotEmpty()) {
            tabs.add(Tab(id = "all", title = "All"))
            tabs.addAll(chipTabs)
        }
        return tabs
    }

    fun parseFeedPage(
        response: JsonObject,
        highQuality: Boolean,
        flattenToVerticalList: Boolean = false,
        includeSectionHeaders: Boolean = false,
    ): FeedPage<FeedItem> {
        val items = mutableListOf<FeedItem>()
        var nextCursor: String? = null

        // Handle continuation responses directly
        val contContents = response.objOrNull("continuationContents")
        if (contContents != null) {
            val sectionListCont = contContents.objOrNull("sectionListContinuation")
            if (sectionListCont != null) {
                parseSections(sectionListCont.arrOrNull("contents"), highQuality, items, flattenToVerticalList, includeSectionHeaders)
                nextCursor = extractContinuation(sectionListCont)
                return items.toFeedPage(nextCursor = nextCursor)
            }
            val shelfCont = contContents.objOrNull("musicShelfContinuation")
            if (shelfCont != null) {
                val media = parseShelfItems(shelfCont.arrOrNull("contents"), highQuality)
                media.forEach { items.add(FeedItem.Media(it)) }
                nextCursor = extractContinuation(shelfCont)
                return items.toFeedPage(nextCursor = nextCursor)
            }
            val gridCont = contContents.objOrNull("gridContinuation")
            if (gridCont != null) {
                val media = parseShelfItems(gridCont.arrOrNull("items"), highQuality)
                media.forEach { items.add(FeedItem.Media(it)) }
                nextCursor = extractContinuation(gridCont)
                return items.toFeedPage(nextCursor = nextCursor)
            }
        }

        val singleColTabs = response.objOrNull("contents")
            ?.objOrNull("singleColumnBrowseResultsRenderer")
            ?.arrOrNull("tabs")
        val tabbedSearchTabs = response.objOrNull("contents")
            ?.objOrNull("tabbedSearchResultsRenderer")
            ?.arrOrNull("tabs")
        val rootTabs = singleColTabs ?: tabbedSearchTabs

        if (rootTabs != null) {
            for (tabEl in rootTabs) {
                val tabRenderer = tabEl.objOrNull()?.objOrNull("tabRenderer") ?: continue
                val sectionList = tabRenderer.objOrNull("content")
                    ?.objOrNull("sectionListRenderer")
                    ?: continue

                parseSections(sectionList.arrOrNull("contents"), highQuality, items, flattenToVerticalList, includeSectionHeaders)
                if (nextCursor == null) nextCursor = extractContinuation(sectionList)
            }
        } else {
            // Related / sub-feed browse responses return sectionListRenderer directly under contents
            response.objOrNull("contents")?.objOrNull("sectionListRenderer")?.let { sectionList ->
                parseSections(sectionList.arrOrNull("contents"), highQuality, items, flattenToVerticalList, includeSectionHeaders)
                nextCursor = extractContinuation(sectionList)
            }
        }

        return items.toFeedPage(nextCursor = nextCursor)
    }

    private fun parseSections(
        contents: JsonArray?,
        highQuality: Boolean,
        out: MutableList<FeedItem>,
        flattenToVerticalList: Boolean = false,
        includeSectionHeaders: Boolean = false,
    ) {
        if (contents == null) return
        for ((idx, el) in contents.withIndex()) {
            val obj = el.objOrNull() ?: continue

            obj.objOrNull("musicCarouselShelfRenderer")?.let { shelf ->
                val header = shelf.objOrNull("header")
                    ?.objOrNull("musicCarouselShelfBasicHeaderRenderer")
                val title = header?.objOrNull("title")?.joinedRuns()
                val subtitle = header?.objOrNull("strapline")?.joinedRuns()
                val moreBrowse = header?.objOrNull("moreContentButton")
                    ?.objOrNull("buttonRenderer")
                    ?.objOrNull("navigationEndpoint")
                    ?.objOrNull("browseEndpoint")
                val moreRef = moreBrowse?.strOrNull("browseId")?.let { bid ->
                    val params = moreBrowse.strOrNull("params")
                    FeedRef(
                        id = bid,
                        title = title,
                        extras = if (params != null) mapOf("params" to params) else emptyMap(),
                    )
                }
                val rawContents = shelf.arrOrNull("contents")
                val categories = parseNavButtonCategories(rawContents)
                if (categories.isNotEmpty()) {
                    out.add(
                        categories.toSection(
                            id = "cats_${idx}_${title.orEmpty()}",
                            title = title.orEmpty(),
                            subtitle = subtitle,
                            layout = SectionLayout.Horizontal(),
                            more = moreRef,
                        ),
                    )
                } else {
                    val items = parseShelfItems(rawContents, highQuality)
                    if (items.isNotEmpty()) {
                        val isListCarousel = rawContents?.any {
                            val o = it.objOrNull()
                            o?.objOrNull("musicResponsiveListItemRenderer") != null ||
                                o?.objOrNull("musicMultiRowListItemRenderer") != null
                        } == true
                        val allTracks = items.filterIsInstance<Track>()
                        if (isListCarousel && allTracks.size == items.size && !title.isNullOrBlank()) {
                            out.add(
                                allTracks.toSection(
                                    id = "tracks_${idx}_$title",
                                    title = title,
                                    subtitle = subtitle,
                                    style = MediaCardStyle.Row,
                                    layout = SectionLayout.Horizontal(rows = 4),
                                    more = moreRef,
                                ),
                            )
                        } else {
                            out.add(
                                items.toSection(
                                    id = "carousel_${idx}_${title.orEmpty()}",
                                    title = title.orEmpty(),
                                    subtitle = subtitle,
                                    more = moreRef,
                                ),
                            )
                        }
                    }
                }
            }

            obj.objOrNull("musicShelfRenderer")?.let { shelf ->
                val title = shelf.objOrNull("title")?.joinedRuns()
                val subtitle = shelf.objOrNull("subtitle")?.joinedRuns()
                val moreBrowse = shelf.objOrNull("bottomEndpoint")?.objOrNull("browseEndpoint")
                val moreRef = moreBrowse?.strOrNull("browseId")?.let { bid ->
                    val params = moreBrowse.strOrNull("params")
                    FeedRef(
                        id = bid,
                        title = title,
                        extras = if (params != null) mapOf("params" to params) else emptyMap(),
                    )
                }
                val items = parseShelfItems(shelf.arrOrNull("contents"), highQuality)
                if (items.isNotEmpty()) {
                    if (flattenToVerticalList) {
                        if (includeSectionHeaders && !title.isNullOrBlank()) {
                            out.add(FeedItem.Header(id = "hdr_${idx}_$title", title = title))
                        }
                        items.forEach { out.add(FeedItem.Media(it)) }
                    } else {
                        val allTracks = items.filterIsInstance<Track>()
                        if (allTracks.size == items.size && title != null) {
                            out.add(
                                allTracks.toSection(
                                    id = "tracks_${idx}_$title",
                                    title = title,
                                    subtitle = subtitle,
                                    style = MediaCardStyle.Row,
                                    layout = SectionLayout.Vertical,
                                    more = moreRef,
                                ),
                            )
                        } else if (title != null) {
                            out.add(
                                items.toSection(
                                    id = "shelf_${idx}_$title",
                                    title = title,
                                    subtitle = subtitle,
                                    more = moreRef,
                                ),
                            )
                        } else {
                            items.forEach { out.add(FeedItem.Media(it)) }
                        }
                    }
                }
            }

            obj.objOrNull("musicPlaylistShelfRenderer")?.let { shelf ->
                val items = parseShelfItems(shelf.arrOrNull("contents"), highQuality)
                if (items.isNotEmpty()) {
                    items.forEach { out.add(FeedItem.Media(it)) }
                }
            }

            obj.objOrNull("gridRenderer")?.let { grid ->
                val title = grid.objOrNull("header")
                    ?.objOrNull("gridHeaderRenderer")
                    ?.objOrNull("title")
                    ?.joinedRuns()
                val rawItems = grid.arrOrNull("items")
                val categories = parseNavButtonCategories(rawItems)
                if (categories.isNotEmpty()) {
                    out.add(
                        categories.toSection(
                            id = "grid_cats_${idx}_${title.orEmpty()}",
                            title = title.orEmpty(),
                            layout = SectionLayout.Grid,
                        ),
                    )
                } else {
                    val items = parseShelfItems(rawItems, highQuality)
                    if (items.isNotEmpty()) {
                        if (title != null) {
                            out.add(
                                items.toSection(
                                    id = "grid_${idx}_$title",
                                    title = title,
                                    layout = SectionLayout.Grid,
                                ),
                            )
                        } else {
                            items.forEach { out.add(FeedItem.Media(it)) }
                        }
                    }
                }
            }

            obj.objOrNull("musicDescriptionShelfRenderer")?.let { desc ->
                val header = desc.objOrNull("header")?.joinedRuns().orEmpty().ifBlank { "About" }
                val body = desc.objOrNull("description")?.joinedRuns()
                if (!body.isNullOrBlank()) {
                    out.add(
                        FeedItem.Header(
                            id = "desc_${idx}_$header",
                            title = header,
                            subtitle = body,
                        ),
                    )
                }
            }

            obj.objOrNull("musicCardShelfRenderer")?.let { card ->
                val title = card.objOrNull("title")?.joinedRuns()
                val subtitleObj = card.objOrNull("subtitle")
                val subtitle = subtitleObj?.joinedRuns()
                val meta = parseSubtitleMeta(subtitleObj?.arrOrNull("runs"), subtitle)
                val cover = card.bestThumbnailUrl(highQuality)?.toImageSource()
                val nav = card.objOrNull("title")
                    ?.arrOrNull("runs")?.firstOrNull()?.objOrNull()
                    ?.objOrNull("navigationEndpoint")
                val topItem = parseNavEndpointAsMedia(nav, title, cover, subtitle, artists = meta.artists)
                if (topItem != null) out.add(FeedItem.Media(topItem))
                val subItems = parseShelfItems(card.arrOrNull("contents"), highQuality)
                if (subItems.isNotEmpty()) {
                    out.add(
                        FeedItem.Section(
                            id = "card_${idx}_${title.orEmpty()}",
                            title = card.objOrNull("header")
                                ?.objOrNull("musicCardShelfHeaderBasicRenderer")
                                ?.objOrNull("title")?.joinedRuns() ?: "More results",
                            items = subItems.map(MediaItem::toFeedItem),
                        ),
                    )
                }
            }

            // Search "All" tab wraps individual results (and nested shelves) inside itemSectionRenderer
            obj.objOrNull("itemSectionRenderer")?.arrOrNull("contents")?.let { inner ->
                val directMedia = parseShelfItems(inner, highQuality)
                if (directMedia.isNotEmpty()) {
                    directMedia.forEach { out.add(FeedItem.Media(it)) }
                } else {
                    parseSections(inner, highQuality, out, flattenToVerticalList, includeSectionHeaders)
                }
            }
        }
    }

    private fun parseNavButtonCategories(arr: JsonArray?): List<FeedItem.Category> {
        if (arr == null) return emptyList()
        val out = mutableListOf<FeedItem.Category>()
        for ((idx, el) in arr.withIndex()) {
            val btn = el.objOrNull()?.objOrNull("musicNavigationButtonRenderer") ?: continue
            val text = btn.objOrNull("buttonText")?.joinedRuns() ?: continue
            val browse = btn.objOrNull("clickCommand")?.objOrNull("browseEndpoint") ?: continue
            val bid = browse.strOrNull("browseId") ?: continue
            val params = browse.strOrNull("params")
            val stripe = btn.objOrNull("solid")?.longOrNull("leftStripeColor")
            val hexColor = stripe?.let {
                val rgb = (it and 0xFFFFFFL).toInt()
                "#" + rgb.toString(16).padStart(6, '0').uppercase()
            }
            out.add(
                FeedItem.Category(
                    id = params ?: "${bid}_$idx",
                    title = text,
                    backgroundColor = hexColor?.let { CardColor.Custom(it) } ?: CardColor.None,
                    feed = FeedRef(
                        id = bid,
                        title = text,
                        extras = if (params != null) mapOf("params" to params) else emptyMap(),
                    ),
                ),
            )
        }
        return out
    }

    private fun parseShelfItems(arr: JsonArray?, highQuality: Boolean): List<MediaItem> {
        if (arr == null) return emptyList()
        val out = mutableListOf<MediaItem>()
        for (el in arr) {
            val obj = el.objOrNull() ?: continue
            obj.objOrNull("musicResponsiveListItemRenderer")?.let { r ->
                parseResponsiveItem(r, highQuality)?.let { out.add(it) }
            }
            obj.objOrNull("musicTwoRowItemRenderer")?.let { r ->
                parseTwoRowItem(r, highQuality)?.let { out.add(it) }
            }
            obj.objOrNull("musicMultiRowListItemRenderer")?.let { r ->
                parseMultiRowItem(r, highQuality)?.let { out.add(it) }
            }
        }
        return out
    }

    private fun parseMultiRowItem(r: JsonObject, highQuality: Boolean): MediaItem? {
        val title = r.objOrNull("title")?.joinedRuns() ?: return null
        val showTitle = r.objOrNull("secondTitle")?.joinedRuns()
        val metaSub = r.objOrNull("subtitle")?.joinedRuns()
        val subtitle = listOfNotNull(showTitle, metaSub).joinToString(" • ").ifBlank { null }
        val description = r.objOrNull("description")?.joinedRuns()
        val cover = r.bestThumbnailUrl(highQuality)?.toImageSource()
        val videoId = r.objOrNull("onTap")?.objOrNull("watchEndpoint")?.strOrNull("videoId")
            ?: r.objOrNull("overlay")
                ?.objOrNull("musicItemThumbnailOverlayRenderer")
                ?.objOrNull("content")
                ?.objOrNull("musicPlayButtonRenderer")
                ?.objOrNull("playNavigationEndpoint")
                ?.objOrNull("watchEndpoint")
                ?.strOrNull("videoId")
        val showBrowseId = r.objOrNull("secondTitle")
            ?.arrOrNull("runs")?.firstOrNull()?.objOrNull()
            ?.objOrNull("navigationEndpoint")?.objOrNull("browseEndpoint")
            ?.strOrNull("browseId")
        val isPodcastShowId = showBrowseId?.startsWith("MPSP") == true
        val showAlbum = if (!showBrowseId.isNullOrBlank() && !showTitle.isNullOrBlank() && !isPodcastShowId) {
            Album(id = showBrowseId, title = showTitle)
        } else null
        val showArtists = if (!showTitle.isNullOrBlank() && !nonArtistSubtitleTokens.matches(showTitle)) {
            listOf(Artist(id = showBrowseId ?: showTitle, name = showTitle))
        } else emptyList()

        if (!videoId.isNullOrBlank()) {
            return Track(
                id = videoId,
                title = title,
                type = Track.Type.Podcast,
                subtitle = subtitle,
                description = description,
                cover = cover,
                artists = showArtists,
                album = showAlbum,
                actions = trackActions,
            )
        }
        val nav = r.objOrNull("onTap") ?: r.objOrNull("navigationEndpoint")
        return parseNavEndpointAsMedia(nav, title, cover, subtitle)
    }

    private data class SubtitleMeta(
        val artists: List<Artist>,
        val album: Album?,
        val durationMs: Long?,
    )

    private val nonArtistSubtitleTokens = Regex(
        """(?i)^\s*(song|video|album|playlist|single|ep|podcast|podcasts|episode|episodes|live|explicit|\d+(\.\d+)?[kmb]?\s*(plays?|views?|monthly\s+audience|subscribers?|episodes?)|\d{1,2}:\d{2}(:\d{2})?|\d{4}|(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\s+\d{1,2}(,\s*\d{4})?|\d{1,2}\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*(\s+\d{4})?|\d+\s+(sec|second|min|minute|hr|hour|day|week|month|year)s?\s+ago|today|yesterday|(\d+\s*(hr|h)\s*)?\d+\s*(min|m|sec|s))\s*$""",
    )

    private fun parseSubtitleMeta(runs: JsonArray?, subtitle: String? = null): SubtitleMeta {
        val artists = mutableListOf<Artist>()
        var album: Album? = null
        var durationMs: Long? = null
        runs?.forEach { runEl ->
            val run = runEl.objOrNull() ?: return@forEach
            val text = run.strOrNull("text")?.trim() ?: return@forEach
            if (text.isEmpty() || text == "•" || text == "," || text == "&") return@forEach
            val browse = run.objOrNull("navigationEndpoint")?.objOrNull("browseEndpoint")
            val bid = browse?.strOrNull("browseId")
            val pageType = browse?.objOrNull("browseEndpointContextSupportedConfigs")
                ?.objOrNull("browseEndpointContextMusicConfig")
                ?.strOrNull("pageType")
            when {
                bid != null && (pageType == "MUSIC_PAGE_TYPE_ARTIST" || pageType == "MUSIC_PAGE_TYPE_USER_CHANNEL") ->
                    artists.add(Artist(id = bid, name = text))
                bid != null && pageType == "MUSIC_PAGE_TYPE_ALBUM" ->
                    album = Album(id = bid, title = text)
                durationMs == null && ':' in text ->
                    durationMs = parseDurationMs(text)
            }
        }
        // Home/two-row cards often omit browseEndpoint links on artist names (e.g. "Bintu Pabra • 4.1M plays")
        if (artists.isEmpty() && !subtitle.isNullOrBlank()) {
            val parts = subtitle.split('•').map { it.trim() }.filter { it.isNotEmpty() }
            val candidate = parts.firstOrNull { !nonArtistSubtitleTokens.matches(it) }
            if (!candidate.isNullOrBlank()) {
                candidate.split(Regex("""\s*[,&]\s*"""))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !nonArtistSubtitleTokens.matches(it) }
                    .forEach { name -> artists.add(Artist(id = name, name = name)) }
            }
        }
        return SubtitleMeta(artists, album, durationMs)
    }

    private fun cleanAuthorName(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val withoutTopic = trimmed.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()
        if (withoutTopic.isEmpty() || withoutTopic.equals("Release", ignoreCase = true) ||
            withoutTopic.equals("Various Artists", ignoreCase = true)
        ) return null
        return withoutTopic
    }

    private val viewCountToken = Regex(
        """(?i)^\d+(\.\d+)?[kmb]?\s*(plays?|views?|monthly\s+audience|subscribers?)$""",
    )

    private fun stripViewCounts(subtitle: String?): String? {
        if (subtitle.isNullOrBlank()) return subtitle
        val filtered = subtitle.split('•')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !viewCountToken.matches(it) }
        return filtered.joinToString(" • ").ifBlank { null }
    }

    private fun parseResponsiveItem(r: JsonObject, highQuality: Boolean): MediaItem? {
        val flexCols = r.arrOrNull("flexColumns") ?: return null
        val titleCol = flexCols.getOrNull(0)?.objOrNull()
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
        val title = titleCol?.joinedRuns() ?: return null
        val subtitleRuns = flexCols.getOrNull(1)?.objOrNull()
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
            ?.arrOrNull("runs")
        val subtitle = stripViewCounts(
            flexCols.getOrNull(1)?.objOrNull()
                ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
                ?.objOrNull("text")
                ?.joinedRuns(),
        )
        val cover = r.bestThumbnailUrl(highQuality)?.toImageSource()
        val isExplicit = r.arrOrNull("badges")?.any { badge ->
            badge.objOrNull()
                ?.objOrNull("musicInlineBadgeRenderer")
                ?.objOrNull("icon")
                ?.strOrNull("iconType") == "MUSIC_EXPLICIT_BADGE"
        } == true

        val videoId = r.objOrNull("playlistItemData")?.strOrNull("videoId")
            ?: r.objOrNull("overlay")
                ?.objOrNull("musicItemThumbnailOverlayRenderer")
                ?.objOrNull("content")
                ?.objOrNull("musicPlayButtonRenderer")
                ?.objOrNull("playNavigationEndpoint")
                ?.objOrNull("watchEndpoint")
                ?.strOrNull("videoId")

        val meta = parseSubtitleMeta(subtitleRuns, subtitle)
        val artists = meta.artists
        val album = meta.album
        var durationMs = meta.durationMs
        // Fallback duration from fixedColumns
        if (durationMs == null) {
            r.arrOrNull("fixedColumns")?.firstOrNull()?.objOrNull()
                ?.objOrNull("musicResponsiveListItemFixedColumnRenderer")
                ?.objOrNull("text")?.joinedRuns()
                ?.let { durationMs = parseDurationMs(it) }
        }

        if (!videoId.isNullOrBlank()) {
            return Track(
                id = videoId,
                title = title,
                subtitle = subtitle,
                cover = cover,
                artists = artists,
                album = album,
                durationMs = durationMs,
                isExplicit = isExplicit,
                actions = trackActions,
            )
        }

        val nav = r.objOrNull("navigationEndpoint")
            ?: titleCol.arrOrNull("runs")?.firstOrNull()?.objOrNull()?.objOrNull("navigationEndpoint")
        return parseNavEndpointAsMedia(nav, title, cover, subtitle, isExplicit, artists)
    }

    private fun parseTwoRowItem(r: JsonObject, highQuality: Boolean): MediaItem? {
        val title = r.objOrNull("title")?.joinedRuns() ?: return null
        val subtitleObj = r.objOrNull("subtitle")
        val rawSubtitle = subtitleObj?.joinedRuns()
        val subtitle = stripViewCounts(rawSubtitle)
        val meta = parseSubtitleMeta(subtitleObj?.arrOrNull("runs"), rawSubtitle)
        val cover = r.bestThumbnailUrl(highQuality)?.toImageSource()
        val nav = r.objOrNull("navigationEndpoint")
        val isExplicit = r.arrOrNull("subtitleBadges")?.any { badge ->
            badge.objOrNull()
                ?.objOrNull("musicInlineBadgeRenderer")
                ?.objOrNull("icon")
                ?.strOrNull("iconType") == "MUSIC_EXPLICIT_BADGE"
        } == true
        return parseNavEndpointAsMedia(nav, title, cover, subtitle, isExplicit, meta.artists)
    }

    private fun parseNavEndpointAsMedia(
        nav: JsonObject?,
        title: String?,
        cover: ImageSource?,
        subtitle: String?,
        isExplicit: Boolean = false,
        artists: List<Artist> = emptyList(),
    ): MediaItem? {
        if (nav == null || title.isNullOrBlank()) return null
        nav.objOrNull("watchEndpoint")?.strOrNull("videoId")?.let { vid ->
            return Track(
                id = vid,
                title = title,
                subtitle = subtitle,
                cover = cover,
                artists = artists,
                isExplicit = isExplicit,
                actions = trackActions,
            )
        }
        val browse = nav.objOrNull("browseEndpoint") ?: return null
        val bid = browse.strOrNull("browseId") ?: return null
        val pageType = browse.objOrNull("browseEndpointContextSupportedConfigs")
            ?.objOrNull("browseEndpointContextMusicConfig")
            ?.strOrNull("pageType")
        return when (pageType) {
            "MUSIC_PAGE_TYPE_ALBUM", "MUSIC_PAGE_TYPE_LIBRARY_ALBUM" -> Album(
                id = bid.removePrefix("MPLA"),
                title = title,
                subtitle = subtitle,
                cover = cover,
                isExplicit = isExplicit,
                actions = containerActions,
            )
            "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL", "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" -> Artist(
                id = bid.removePrefix("MPLA"),
                name = title,
                subtitle = subtitle,
                cover = cover,
                actions = artistActions,
            )
            "MUSIC_PAGE_TYPE_PLAYLIST", "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE" -> Playlist(
                id = bid,
                title = title,
                subtitle = subtitle,
                cover = cover,
                actions = containerActions,
            )
            else -> when {
                bid.startsWith("MPREb_") -> Album(id = bid, title = title, subtitle = subtitle, cover = cover, actions = containerActions)
                bid.startsWith("UC") -> Artist(id = bid, name = title, subtitle = subtitle, cover = cover, actions = artistActions)
                bid.startsWith("MPLAUC") -> Artist(id = bid.removePrefix("MPLA"), name = title, subtitle = subtitle, cover = cover, actions = artistActions)
                bid.startsWith("VL") || bid.startsWith("PL") || bid.startsWith("OLAK") || bid.startsWith("MPSP") ->
                    Playlist(id = bid, title = title, subtitle = subtitle, cover = cover, actions = containerActions)
                else -> null
            }
        }
    }

    // ── Track & Stream parsing ────────────────────────────────────────────────

    fun parseTrackDetailsAndStreamables(
        playerJson: JsonObject,
        fallback: Track,
        highQuality: Boolean,
        enableVideo: Boolean,
        resolvedUrls: Map<Int, String> = emptyMap(),
        forceOriginalAudio: Boolean = true,
    ): Track {
        val details = playerJson.objOrNull("videoDetails")
        val streaming = playerJson.objOrNull("streamingData")
        val streamables = mutableListOf<Streamable>()

        val adaptive = streaming?.arrOrNull("adaptiveFormats").orEmpty()
        val progressive = streaming?.arrOrNull("formats").orEmpty()

        // Find best audio-only stream so adaptive video-only streams can be merged with audio
        val audioCandidates = adaptive
            .mapNotNull { it.objOrNull() }
            .filter { f ->
                val itag = f.intOrNull("itag")
                (f.strOrNull("url") ?: itag?.let { id -> resolvedUrls[id] }) != null &&
                    f.strOrNull("mimeType")?.startsWith("audio/") == true
            }
        val bestAudio = audioCandidates
            .maxByOrNull { f -> f.intOrNull("averageBitrate") ?: f.intOrNull("bitrate") ?: 0 }
        val bestAudioUrl = bestAudio?.let { f ->
            f.strOrNull("url") ?: f.intOrNull("itag")?.let { resolvedUrls[it] }
        }
        val bestAudioMime = bestAudio?.strOrNull("mimeType")?.substringBefore(';')?.trim()
        val bestAudioLength = bestAudio?.strOrNull("contentLength")?.takeIf { it.toLongOrNull() != null }

        val adaptiveSet = adaptive.toSet()
        // When Force Original Audio is on, sort original audio tracks (.4 / "original") ahead of
        // AI-dubbed tracks so deduplication by itag always keeps the original artist audio.
        val orderedAdaptive = if (forceOriginalAudio) {
            adaptive.sortedByDescending { el ->
                val track = el.objOrNull()?.objOrNull("audioTrack") ?: return@sortedByDescending 0
                val trackId = track.strOrNull("id").orEmpty()
                val name = track.strOrNull("displayName").orEmpty()
                when {
                    trackId.endsWith(".4") || name.contains("original", ignoreCase = true) -> 2
                    track["audioIsDefault"]?.toString() == "true" -> 1
                    else -> 0
                }
            }
        } else {
            adaptive
        }
        for (el in orderedAdaptive + progressive) {
            val f = el.objOrNull() ?: continue
            val itag = f.intOrNull("itag") ?: continue
            val mimeRaw = f.strOrNull("mimeType") ?: continue
            val url = f.strOrNull("url") ?: resolvedUrls[itag] ?: continue
            val isAudio = mimeRaw.startsWith("audio/")
            if (!isAudio && !enableVideo) continue
            val isAdaptiveVideoOnly = !isAudio && el in adaptiveSet
            if (isAdaptiveVideoOnly && bestAudioUrl == null) continue
            val bitrate = f.intOrNull("averageBitrate") ?: f.intOrNull("bitrate") ?: 0
            val mime = mimeRaw.substringBefore(';').trim()
            val codec = mimeRaw.substringAfter("codecs=", "").trim('"', ' ').ifBlank { null }
            val label = if (isAudio) {
                val kbps = bitrate / 1000
                val fmt = when {
                    "webm" in mime -> "Opus"
                    "mp4" in mime -> "AAC"
                    else -> mime.substringAfter('/')
                }
                if (kbps > 0) "$fmt ${kbps}k" else fmt
            } else {
                val qLabel = f.strOrNull("qualityLabel") ?: "Video"
                "Video $qLabel"
            }
            val id = "itag_$itag"
            if (streamables.any { it.id == id }) continue
            streamables.add(
                Streamable(
                    id = id,
                    kind = if (isAudio) Streamable.Kind.Audio else Streamable.Kind.Video,
                    quality = if (isAudio) bitrate else (f.intOrNull("height") ?: 0),
                    label = label,
                    mimeType = mime,
                    bitrate = bitrate.takeIf { it > 0 },
                    sampleRate = f.strOrNull("audioSampleRate")?.toIntOrNull(),
                    extras = buildMap {
                        put("url", url)
                        put("itag", itag.toString())
                        put("isVideo", (!isAudio).toString())
                        f.strOrNull("contentLength")?.takeIf { it.toLongOrNull() != null }?.let {
                            put("contentLength", it)
                        }
                        if (codec != null) put("codec", codec)
                        if (isAdaptiveVideoOnly && bestAudioUrl != null) {
                            put("audioUrl", bestAudioUrl)
                            if (bestAudioMime != null) put("audioMime", bestAudioMime)
                            if (bestAudioLength != null) put("audioContentLength", bestAudioLength)
                        }
                    },
                ),
            )
        }

        // HLS manifest fallback only when no direct adaptive audio stream exists
        if (audioCandidates.isEmpty()) {
            streaming?.strOrNull("hlsManifestUrl")?.takeIf { it.isNotBlank() }?.let { hlsUrl ->
                streamables.add(
                    Streamable(
                        id = "hls_auto",
                        kind = Streamable.Kind.Audio,
                        quality = 160_000,
                        label = "HLS Auto",
                        mimeType = "application/x-mpegURL",
                        extras = mapOf("url" to hlsUrl, "hls" to "true"),
                    ),
                )
            }
        }

        val sorted = streamables.sortedByDescending {
            val isPreferredKind = if (enableVideo) {
                it.kind == Streamable.Kind.Video
            } else {
                it.kind == Streamable.Kind.Audio
            }
            val codecBonus = if (it.kind == Streamable.Kind.Video) {
                val codec = it.extras["codec"].orEmpty()
                when {
                    "avc1" in codec -> 2
                    "vp9" in codec -> 1
                    else -> 0
                }
            } else {
                0
            }
            (if (isPreferredKind) 10_000_000 else 0) + it.quality * 10 + codecBonus
        }

        val durationMs = details?.strOrNull("lengthSeconds")?.toLongOrNull()?.times(1000L)
            ?: fallback.durationMs
        val title = fallback.title.takeIf { it.isNotBlank() && it != fallback.id }
            ?: details?.strOrNull("title")
            ?: fallback.title
        val author = details?.strOrNull("author")
        val channelId = details?.strOrNull("channelId")
        val cover = fallback.cover?.upscale(highQuality, 1200)
            ?: details?.objOrNull("thumbnail")?.bestThumbnailUrl(highQuality, maxSize = 1200)?.toImageSource()
        val artists = fallback.artists.ifEmpty {
            parseSubtitleMeta(null, fallback.subtitle).artists.ifEmpty {
                cleanAuthorName(author)?.let { clean ->
                    listOf(Artist(id = channelId ?: clean, name = clean))
                } ?: emptyList()
            }
        }

        val description = details?.strOrNull("shortDescription")?.takeIf { it.isNotBlank() }
            ?: fallback.description
        val releaseDate = playerJson.objOrNull("microformat")
            ?.objOrNull("playerMicroformatRenderer")
            ?.let { it.strOrNull("publishDate") ?: it.strOrNull("uploadDate") }
            ?.let(::parseIsoDate)
            ?: fallback.releaseDate

        return fallback.copy(
            title = title,
            description = description,
            cover = cover,
            artists = artists,
            durationMs = durationMs,
            plays = details?.strOrNull("viewCount")?.toLongOrNull() ?: fallback.plays,
            releaseDate = releaseDate,
            streamables = sorted,
            actions = trackActions,
        )
    }

    private fun parseIsoDate(raw: String): PartialDate? {
        val parts = raw.substringBefore('T').split('-')
        val year = parts.getOrNull(0)?.toIntOrNull()?.takeIf { it in 1900..2100 } ?: return null
        val month = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..12 }
        val day = if (month != null) parts.getOrNull(2)?.toIntOrNull()?.takeIf { it in 1..31 } else null
        return PartialDate(year = year, month = month, day = day)
    }

    fun streamableToMedia(streamable: Streamable): StreamMedia? {
        val url = streamable.extras["url"]?.takeIf { it.isNotBlank() } ?: return null
        val isHls = streamable.extras["hls"] == "true"
        val isVideo = streamable.extras["isVideo"] == "true" || streamable.kind == Streamable.Kind.Video
        val videoOrAudio = url.toStreamMedia(
            format = if (isHls) StreamMedia.Http.Format.Hls else StreamMedia.Http.Format.Auto,
            mimeType = streamable.mimeType,
            isVideo = isVideo,
        )
        val pairedAudioUrl = streamable.extras["audioUrl"]?.takeIf { it.isNotBlank() }
        return if (isVideo && pairedAudioUrl != null) {
            StreamMedia.Merged(
                audio = pairedAudioUrl.toStreamMedia(mimeType = streamable.extras["audioMime"]),
                video = videoOrAudio,
            )
        } else {
            videoOrAudio
        }
    }

    // ── Album / Artist / Playlist / Radio parsing ─────────────────────────────

    fun parseAlbumHeaderAndTracks(
        response: JsonObject,
        fallback: Album,
        highQuality: Boolean,
    ): Pair<Album, List<Track>> {
        val header = response.objOrNull("contents")
            ?.objOrNull("twoColumnBrowseResultsRenderer")
            ?.arrOrNull("tabs")?.firstOrNull()?.objOrNull()
            ?.objOrNull("tabRenderer")?.objOrNull("content")
            ?.objOrNull("sectionListRenderer")?.arrOrNull("contents")?.firstOrNull()?.objOrNull()
            ?.objOrNull("musicResponsiveHeaderRenderer")
            ?: response.objOrNull("header")?.objOrNull("musicDetailHeaderRenderer")

        val title = header?.objOrNull("title")?.joinedRuns() ?: fallback.title
        val subtitle = header?.objOrNull("subtitle")?.joinedRuns() ?: fallback.subtitle
        val desc = header?.objOrNull("description")
            ?.objOrNull("musicDescriptionShelfRenderer")
            ?.objOrNull("description")?.joinedRuns() ?: fallback.description
        val cover = header?.bestThumbnailUrl(highQuality, maxSize = 1200)?.toImageSource()
            ?: fallback.cover?.upscale(highQuality, 1200)
        val year = header?.objOrNull("subtitle")?.arrOrNull("runs")
            ?.mapNotNull { it.objOrNull()?.strOrNull("text")?.trim()?.toIntOrNull() }
            ?.firstOrNull { it in 1900..2100 }
        val playPlaylistId = header?.arrOrNull("buttons")
            ?.firstNotNullOfOrNull { el ->
                el.objOrNull()?.objOrNull("musicPlayButtonRenderer")
                    ?.objOrNull("playNavigationEndpoint")
                    ?.objOrNull("watchPlaylistEndpoint")
                    ?.strOrNull("playlistId")
            }
        val albumExtras = if (!playPlaylistId.isNullOrBlank()) {
            fallback.extras + ("playlistId" to playPlaylistId)
        } else {
            fallback.extras
        }
        val album = fallback.copy(
            title = title,
            subtitle = subtitle,
            description = desc,
            cover = cover,
            releaseDate = year?.let { PartialDate(it) } ?: fallback.releaseDate,
            actions = containerActions,
            extras = albumExtras,
        )
        val tracks = extractTracksFromBrowse(response, highQuality, album)
        return album.copy(trackCount = tracks.size.toLong().takeIf { it > 0 }) to tracks
    }

    fun parsePlaylistHeaderAndTracks(
        response: JsonObject,
        fallback: Playlist,
        highQuality: Boolean,
    ): Pair<Playlist, FeedPage<Track>> {
        val header = response.objOrNull("contents")
            ?.objOrNull("twoColumnBrowseResultsRenderer")
            ?.arrOrNull("tabs")?.firstOrNull()?.objOrNull()
            ?.objOrNull("tabRenderer")?.objOrNull("content")
            ?.objOrNull("sectionListRenderer")?.arrOrNull("contents")?.firstOrNull()?.objOrNull()
            ?.let { it.objOrNull("musicResponsiveHeaderRenderer") ?: it.objOrNull("musicEditablePlaylistDetailHeaderRenderer")?.objOrNull("header")?.objOrNull("musicResponsiveHeaderRenderer") }
            ?: response.objOrNull("header")?.objOrNull("musicDetailHeaderRenderer")

        val title = header?.objOrNull("title")?.joinedRuns() ?: fallback.title
        val subtitle = header?.objOrNull("subtitle")?.joinedRuns() ?: fallback.subtitle
        val cover = header?.bestThumbnailUrl(highQuality, maxSize = 1200)?.toImageSource()
            ?: fallback.cover?.upscale(highQuality, 1200)
        val strapRun = header?.objOrNull("straplineTextOne")?.arrOrNull("runs")?.firstOrNull()?.objOrNull()
        val strapName = strapRun?.strOrNull("text")?.trim()?.takeIf { it.isNotEmpty() }
        val strapId = strapRun?.objOrNull("navigationEndpoint")?.objOrNull("browseEndpoint")?.strOrNull("browseId")
        val headerAuthor = strapName?.let { Artist(id = strapId ?: it, name = it, cover = cover, actions = artistActions) }
        val playlist = fallback.copy(
            title = title,
            subtitle = subtitle,
            cover = cover,
            artists = headerAuthor?.let { listOf(it) } ?: fallback.artists,
            actions = containerActions,
        )
        val tracks = extractTracksFromBrowse(response, highQuality, null).map { track ->
            if (track.type == Track.Type.Podcast && track.artists.isEmpty() && headerAuthor != null) {
                track.copy(artists = listOf(headerAuthor))
            } else track
        }
        val cont = response.objOrNull("contents")
            ?.objOrNull("twoColumnBrowseResultsRenderer")
            ?.objOrNull("secondaryContents")
            ?.objOrNull("sectionListRenderer")
            ?.arrOrNull("contents")?.firstOrNull()?.objOrNull()
            ?.objOrNull("musicPlaylistShelfRenderer")
            ?.let { extractContinuation(it) }
            ?: response.objOrNull("continuationContents")
                ?.objOrNull("musicPlaylistShelfContinuation")
                ?.let { extractContinuation(it) }
        return playlist to tracks.toFeedPage(nextCursor = cont)
    }

    fun extractPlaylistRelatedContinuation(response: JsonObject): String? {
        val sec = response.objOrNull("contents")
            ?.objOrNull("twoColumnBrowseResultsRenderer")
            ?.objOrNull("secondaryContents")
            ?.objOrNull("sectionListRenderer")
            ?: return null
        return extractContinuation(sec)
    }

    fun parseArtist(
        response: JsonObject,
        fallback: Artist,
        highQuality: Boolean,
    ): Artist {
        val header = response.objOrNull("header")
            ?.let { it.objOrNull("musicImmersiveHeaderRenderer") ?: it.objOrNull("musicVisualHeaderRenderer") }
            ?: return fallback
        val name = header.objOrNull("title")?.joinedRuns() ?: fallback.name
        val bio = header.objOrNull("description")?.joinedRuns() ?: fallback.bio
        val banner = header.bestThumbnailUrl(highQuality, maxSize = 1200)?.toImageSource()
        // Keep the crisp square avatar from Search/Home/Library for the circular cover;
        // musicImmersiveHeaderRenderer.thumbnail is a wide 2.4:1 banner (2880x1200) that zooms in inside a circle.
        val cover = fallback.cover?.upscale(highQuality, 1200) ?: banner
        val background = banner ?: fallback.background
        val playWatch = header.objOrNull("playButton")
            ?.objOrNull("buttonRenderer")
            ?.objOrNull("navigationEndpoint")
            ?.objOrNull("watchEndpoint")
        val radioId = header.objOrNull("startRadioButton")
            ?.objOrNull("buttonRenderer")
            ?.objOrNull("navigationEndpoint")
            ?.objOrNull("watchPlaylistEndpoint")
            ?.strOrNull("playlistId")
            ?: playWatch?.strOrNull("playlistId")
        val radioVideoId = playWatch?.strOrNull("videoId")
        val subBtn = header.objOrNull("subscriptionButton")?.objOrNull("subscribeButtonRenderer")
        val subChannelId = subBtn?.strOrNull("channelId")
        val isSubscribed = subBtn?.strOrNull("subscribed")?.toBooleanStrictOrNull()
        val extras = buildMap {
            putAll(fallback.extras)
            if (!radioId.isNullOrBlank()) put("radioId", radioId)
            if (!radioVideoId.isNullOrBlank()) put("radioVideoId", radioVideoId)
            if (!subChannelId.isNullOrBlank()) put("subId", subChannelId)
            if (isSubscribed != null) put("isSubscribed", isSubscribed.toString())
        }
        return fallback.copy(
            name = name,
            bio = bio,
            cover = cover,
            background = background,
            actions = artistActions,
            extras = extras,
        )
    }

    fun parseRadioTracks(
        response: JsonObject,
        highQuality: Boolean,
    ): FeedPage<Track> {
        val queue = response.objOrNull("contents")
            ?.objOrNull("singleColumnMusicWatchNextResultsRenderer")
            ?.objOrNull("tabbedRenderer")
            ?.objOrNull("watchNextTabbedResultsRenderer")
            ?.arrOrNull("tabs")?.firstOrNull()?.objOrNull()
            ?.objOrNull("tabRenderer")?.objOrNull("content")
            ?.objOrNull("musicQueueRenderer")
            ?.objOrNull("content")
            ?.objOrNull("playlistPanelRenderer")
            ?: response.objOrNull("continuationContents")?.objOrNull("playlistPanelContinuation")
            ?: return emptyList<Track>().toFeedPage()

        val tracks = queue.arrOrNull("contents").orEmpty().mapNotNull { el ->
            val r = el.objOrNull()?.objOrNull("playlistPanelVideoRenderer") ?: return@mapNotNull null
            val vid = r.strOrNull("videoId") ?: return@mapNotNull null
            val title = r.objOrNull("title")?.joinedRuns() ?: return@mapNotNull null
            val bylineObj = r.objOrNull("longBylineText") ?: r.objOrNull("shortBylineText")
            val subtitle = r.objOrNull("shortBylineText")?.joinedRuns()
            val meta = parseSubtitleMeta(bylineObj?.arrOrNull("runs"), subtitle)
            val cover = r.bestThumbnailUrl(highQuality)?.toImageSource()
            val dur = parseDurationMs(r.objOrNull("lengthText")?.joinedRuns())
            Track(
                id = vid,
                title = title,
                subtitle = subtitle,
                cover = cover,
                artists = meta.artists,
                album = meta.album,
                durationMs = dur,
                actions = trackActions,
            )
        }
        return tracks.toFeedPage(nextCursor = extractContinuation(queue))
    }

    private fun extractWatchNextTabBrowseId(nextResponse: JsonObject, tabTitle: String): String? {
        val tabs = nextResponse.objOrNull("contents")
            ?.objOrNull("singleColumnMusicWatchNextResultsRenderer")
            ?.objOrNull("tabbedRenderer")
            ?.objOrNull("watchNextTabbedResultsRenderer")
            ?.arrOrNull("tabs")
            ?: return null
        val target = tabTitle.lowercase()
        for (tabEl in tabs) {
            val tab = tabEl.objOrNull()?.objOrNull("tabRenderer") ?: continue
            val title = tab.strOrNull("title")?.lowercase() ?: continue
            if (title == target) {
                return tab.objOrNull("endpoint")
                    ?.objOrNull("browseEndpoint")
                    ?.strOrNull("browseId")
            }
        }
        return null
    }

    fun extractLyricsBrowseId(nextResponse: JsonObject): String? =
        extractWatchNextTabBrowseId(nextResponse, "lyrics")

    fun extractRelatedBrowseId(nextResponse: JsonObject): String? =
        extractWatchNextTabBrowseId(nextResponse, "related")

    fun parseYtmLyricsText(browseResponse: JsonObject): String? {
        val sections = browseResponse.objOrNull("contents")
            ?.objOrNull("sectionListRenderer")
            ?.arrOrNull("contents")
            ?: return null
        for (el in sections) {
            val text = el.objOrNull()
                ?.objOrNull("musicDescriptionShelfRenderer")
                ?.objOrNull("description")
                ?.joinedRuns()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    fun parseYtmSyncedLyrics(browseResponse: JsonObject): Lyrics.Line? {
        fun findTimedLyricsData(el: JsonElement?): JsonArray? = when (el) {
            is JsonObject -> el.arrOrNull("timedLyricsData") ?: el.values.firstNotNullOfOrNull(::findTimedLyricsData)
            is JsonArray -> el.firstNotNullOfOrNull(::findTimedLyricsData)
            else -> null
        }
        val data = findTimedLyricsData(browseResponse) ?: return null
        val lines = data.mapNotNull { el ->
            val obj = el.objOrNull() ?: return@mapNotNull null
            val text = obj.strOrNull("lyricLine")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val cue = obj.objOrNull("cueRange") ?: return@mapNotNull null
            val startMs = cue.longOrNull("startTimeMilliseconds") ?: return@mapNotNull null
            val endMs = cue.longOrNull("endTimeMilliseconds") ?: return@mapNotNull null
            Lyrics.LineLyric(startMs = startMs, endMs = endMs.coerceAtLeast(startMs), text = text)
        }
        return if (lines.isNotEmpty()) Lyrics.Line(lines) else null
    }

    fun parseYtmLyricsContent(browseResponse: JsonObject): Lyrics.Content? =
        parseYtmSyncedLyrics(browseResponse)
            ?: parseYtmLyricsText(browseResponse)?.let { Lyrics.Simple(it) }

    data class CaptionTrack(
        val languageCode: String,
        val autoGenerated: Boolean,
        val baseUrl: String,
    )

    fun selectBestCaptionTrack(playerResponse: JsonObject, hl: String): CaptionTrack? {
        val raw = playerResponse.objOrNull("captions")
            ?.objOrNull("playerCaptionsTracklistRenderer")
            ?.arrOrNull("captionTracks")
            ?: return null
        val tracks = raw.mapNotNull { el ->
            val obj = el.objOrNull() ?: return@mapNotNull null
            val url = obj.strOrNull("baseUrl")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            CaptionTrack(
                languageCode = obj.strOrNull("languageCode").orEmpty(),
                autoGenerated = obj.strOrNull("kind") == "asr",
                baseUrl = url,
            )
        }
        if (tracks.isEmpty()) return null
        val lang = hl.substringBefore('-').lowercase()
        fun langMatches(code: String) =
            code.lowercase() == lang || code.lowercase().startsWith("$lang-")
        return tracks.firstOrNull { !it.autoGenerated && langMatches(it.languageCode) }
            ?: tracks.firstOrNull { !it.autoGenerated && it.languageCode.equals("en", ignoreCase = true) }
            ?: tracks.firstOrNull { it.autoGenerated && langMatches(it.languageCode) }
            ?: tracks.firstOrNull { it.autoGenerated && it.languageCode.equals("en", ignoreCase = true) }
            ?: tracks.firstOrNull { !it.autoGenerated }
            ?: tracks.first()
    }

    private val captionTagRegex = Regex("""^\[[^\]]*\]$""")

    private fun String.isCaptionMarker(): Boolean {
        val t = trim()
        return captionTagRegex.matches(t) || (t.isNotEmpty() && t.all { it == '♪' })
    }

    fun parseCaptionContent(body: JsonObject, autoGenerated: Boolean): Lyrics.Content? {
        val events = body.arrOrNull("events")?.mapNotNull { it.objOrNull() }.orEmpty()
        if (autoGenerated) {
            val wordLines = events.mapIndexedNotNull { index, event ->
                val segs = event.arrOrNull("segs") ?: return@mapIndexedNotNull null
                val startMs = event.longOrNull("tStartMs") ?: return@mapIndexedNotNull null
                val rawEndMs = startMs + (event.longOrNull("dDurationMs") ?: 0L).coerceAtLeast(0L)
                val nextStartMs = events.getOrNull(index + 1)?.longOrNull("tStartMs")
                val endMs = if (nextStartMs != null && nextStartMs > startMs) minOf(rawEndMs, nextStartMs) else rawEndMs
                val timed = segs.mapNotNull { sub ->
                    val obj = sub.objOrNull() ?: return@mapNotNull null
                    val text = obj.strOrNull("utf8")
                        ?.takeIf { it.isNotBlank() && !it.isCaptionMarker() } ?: return@mapNotNull null
                    text to startMs + (obj.longOrNull("tOffsetMs") ?: 0L)
                }
                if (timed.isEmpty()) return@mapIndexedNotNull null
                val tokens = timed.mapIndexed { i, (text, tokenStart) ->
                    val nextBound = if (i + 1 < timed.size) timed[i + 1].second else endMs
                    Lyrics.TimedToken(
                        text = text,
                        startMs = tokenStart,
                        endMs = minOf(nextBound, endMs).coerceAtLeast(tokenStart),
                    )
                }
                Lyrics.WordsLyric(startMs = startMs, endMs = endMs.coerceAtLeast(startMs), tokens = tokens)
            }
            return if (wordLines.isEmpty()) null else Lyrics.Word(wordLines)
        }
        val lines = events.mapIndexedNotNull { index, event ->
            val segs = event.arrOrNull("segs") ?: return@mapIndexedNotNull null
            val startMs = event.longOrNull("tStartMs") ?: return@mapIndexedNotNull null
            val text = segs.joinToString("") { it.objOrNull()?.strOrNull("utf8").orEmpty() }.trim()
            if (text.isEmpty() || text.isCaptionMarker()) return@mapIndexedNotNull null
            val rawEndMs = startMs + (event.longOrNull("dDurationMs") ?: 3_000L).coerceAtLeast(100L)
            val nextStartMs = events.getOrNull(index + 1)?.longOrNull("tStartMs")
            val endMs = if (nextStartMs != null && nextStartMs > startMs) minOf(rawEndMs, nextStartMs) else rawEndMs
            Lyrics.LineLyric(startMs = startMs, endMs = endMs.coerceAtLeast(startMs), text = text)
        }
        return if (lines.isEmpty()) null else Lyrics.Line(lines)
    }

    fun parseUnisonLyricsContent(root: JsonObject): Lyrics.Content? {
        val data = root.objOrNull("data") ?: return null
        val format = data.strOrNull("format")?.lowercase().orEmpty()
        val raw = data.strOrNull("lyrics")?.takeIf { it.isNotBlank() } ?: return null
        return when (format) {
            "ttml" -> parseUnisonTtml(raw)
            "lrc" -> parseUnisonLrc(raw)
            else -> Lyrics.Simple(raw)
        }
    }

    private fun parseTtmlTimeMs(raw: String): Long? {
        val v = raw.trim()
        if (v.isEmpty() || v == "indefinite") return null
        if (v.endsWith("ms")) return v.dropLast(2).toDoubleOrNull()?.toLong()
        if (v.endsWith("s")) return v.dropLast(1).toDoubleOrNull()?.let { (it * 1000).toLong() }
        if (v.endsWith("m")) return v.dropLast(1).toDoubleOrNull()?.let { (it * 60_000).toLong() }
        if (v.endsWith("h")) return v.dropLast(1).toDoubleOrNull()?.let { (it * 3_600_000).toLong() }
        val parts = v.split(":")
        return when (parts.size) {
            2 -> (parts[0].toLongOrNull() ?: return null) * 60_000 +
                ((parts[1].toDoubleOrNull() ?: return null) * 1000).toLong()
            3 -> (parts[0].toLongOrNull() ?: return null) * 3_600_000 +
                (parts[1].toLongOrNull() ?: return null) * 60_000 +
                ((parts[2].toDoubleOrNull() ?: return null) * 1000).toLong()
            else -> null
        }
    }

    private fun parseUnisonTtml(xml: String): Lyrics.Content? {
        val pRegex = Regex("""<(?:[A-Za-z0-9_-]+:)?p\b([^>]*)>([\s\S]*?)</(?:[A-Za-z0-9_-]+:)?p>""", RegexOption.IGNORE_CASE)
        val spanRegex = Regex("""<(?:[A-Za-z0-9_-]+:)?span\b([^>]*)>([\s\S]*?)</(?:[A-Za-z0-9_-]+:)?span>""", RegexOption.IGNORE_CASE)
        val attrRegex = Regex("""([A-Za-z0-9_:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
        val tagRegex = Regex("""<[^>]+>""")

        fun attrs(raw: String): Map<String, String> = buildMap {
            for (m in attrRegex.findAll(raw)) {
                val k = m.groupValues[1].substringAfter(':')
                val v = m.groupValues[2].ifEmpty { m.groupValues[3] }
                put(k, v)
            }
        }
        fun clean(s: String): String = tagRegex.replace(s, "")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
            .replace(Regex("""\s+"""), " ").trim()

        data class ParsedP(val start: Long, val end: Long, val text: String, val tokens: List<Lyrics.TimedToken>)
        val items = mutableListOf<ParsedP>()
        for (pm in pRegex.findAll(xml)) {
            val pa = attrs(pm.groupValues[1])
            val start = pa["begin"]?.let(::parseTtmlTimeMs) ?: continue
            val body = pm.groupValues[2]
            val text = clean(body)
            if (text.isEmpty()) continue
            val spanMatches = spanRegex.findAll(body).toList()
            val tokens = spanMatches.mapIndexedNotNull { idx, sm ->
                val sa = attrs(sm.groupValues[1])
                val ws = sa["begin"]?.let(::parseTtmlTimeMs) ?: return@mapIndexedNotNull null
                val we = sa["end"]?.let(::parseTtmlTimeMs)
                    ?: sa["dur"]?.let(::parseTtmlTimeMs)?.let { ws + it }
                    ?: ws
                val wt = clean(sm.groupValues[2])
                if (wt.isEmpty()) return@mapIndexedNotNull null
                val nextStart = spanMatches.getOrNull(idx + 1)?.range?.first
                val hasSpace = (nextStart != null && sm.groupValues[2].lastOrNull()?.isWhitespace() == true) ||
                    (nextStart != null && nextStart > sm.range.last + 1 && body.substring(sm.range.last + 1, nextStart).any { it.isWhitespace() })
                Lyrics.TimedToken(
                    text = if (hasSpace) "$wt " else wt,
                    startMs = ws,
                    endMs = maxOf(we, ws + 1),
                )
            }.sortedBy { it.startMs }
            val end = pa["end"]?.let(::parseTtmlTimeMs)
                ?: pa["dur"]?.let(::parseTtmlTimeMs)?.let { start + it }
                ?: tokens.lastOrNull()?.endMs
                ?: (start + 4_000L)
            items += ParsedP(start, maxOf(end, start + 1), text, tokens)
        }
        if (items.isEmpty()) return null
        val sorted = items.sortedBy { it.start }
        return if (sorted.any { it.tokens.size > 1 }) {
            Lyrics.Word(sorted.map { Lyrics.WordsLyric(it.start, it.end, it.tokens) })
        } else {
            Lyrics.Line(sorted.map { Lyrics.LineLyric(it.start, it.end, it.text) })
        }
    }

    private fun parseUnisonLrc(lrc: String): Lyrics.Content? {
        val stampRegex = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
        val inlineRegex = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
        fun toMs(m: MatchResult): Long? {
            val min = m.groupValues[1].toLongOrNull() ?: return null
            val sec = m.groupValues[2].toLongOrNull() ?: return null
            val f = m.groupValues[3]
            val ms = when (f.length) {
                0 -> 0L
                1 -> (f.toLongOrNull() ?: 0L) * 100L
                2 -> (f.toLongOrNull() ?: 0L) * 10L
                else -> f.take(3).toLongOrNull() ?: 0L
            }
            return min * 60_000L + sec * 1_000L + ms
        }
        data class LrcRow(val start: Long, val text: String, val tokens: List<Lyrics.TimedToken>)
        val rows = mutableListOf<LrcRow>()
        for (raw in lrc.lineSequence()) {
            val stamps = stampRegex.findAll(raw).mapNotNull(::toMs).toList()
            if (stamps.isEmpty()) continue
            val content = stampRegex.replace(raw, "").trim()
            if (content.isEmpty()) continue
            val inlines = inlineRegex.findAll(content).toList()
            val plain = inlineRegex.replace(content, "").trim()
            val tokens = if (inlines.isNotEmpty()) {
                inlines.mapIndexedNotNull { i, m ->
                    val ws = toMs(m) ?: return@mapIndexedNotNull null
                    val from = m.range.last + 1
                    val to = inlines.getOrNull(i + 1)?.range?.first ?: content.length
                    if (to <= from) return@mapIndexedNotNull null
                    val we = inlines.getOrNull(i + 1)?.let(::toMs) ?: (ws + 1)
                    Lyrics.TimedToken(text = content.substring(from, to), startMs = ws, endMs = maxOf(we, ws + 1))
                }
            } else {
                emptyList()
            }
            for (s in stamps) rows += LrcRow(s, plain.ifEmpty { content }, tokens)
        }
        if (rows.isEmpty()) {
            val plainText = lrc.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
            return plainText.takeIf { it.isNotEmpty() }?.let { Lyrics.Simple(it) }
        }
        val sorted = rows.sortedBy { it.start }
        return if (sorted.any { it.tokens.size > 1 }) {
            Lyrics.Word(sorted.mapIndexed { i, r ->
                val end = sorted.getOrNull(i + 1)?.start ?: (r.start + 5_000L)
                Lyrics.WordsLyric(r.start, maxOf(end, r.start + 1), r.tokens)
            })
        } else {
            Lyrics.Line(sorted.mapIndexed { i, r ->
                val end = sorted.getOrNull(i + 1)?.start ?: (r.start + 5_000L)
                Lyrics.LineLyric(r.start, maxOf(end, r.start + 1), r.text)
            })
        }
    }

    private fun extractTracksFromBrowse(
        response: JsonObject,
        highQuality: Boolean,
        parentAlbum: Album?,
    ): List<Track> {
        val sections = response.objOrNull("contents")
            ?.objOrNull("twoColumnBrowseResultsRenderer")
            ?.objOrNull("secondaryContents")
            ?.objOrNull("sectionListRenderer")
            ?.arrOrNull("contents")
            ?: response.objOrNull("contents")
                ?.objOrNull("singleColumnBrowseResultsRenderer")
                ?.arrOrNull("tabs")?.firstOrNull()?.objOrNull()
                ?.objOrNull("tabRenderer")?.objOrNull("content")
                ?.objOrNull("sectionListRenderer")?.arrOrNull("contents")
            ?: response.objOrNull("continuationContents")
                ?.objOrNull("musicPlaylistShelfContinuation")
                ?.arrOrNull("contents")
                ?.let { arr -> return parseShelfItems(arr, highQuality).filterIsInstance<Track>() }
            ?: return emptyList()

        val out = mutableListOf<Track>()
        for (el in sections) {
            val obj = el.objOrNull() ?: continue
            val listArr = obj.objOrNull("musicShelfRenderer")?.arrOrNull("contents")
                ?: obj.objOrNull("musicPlaylistShelfRenderer")?.arrOrNull("contents")
                ?: continue
            for (item in parseShelfItems(listArr, highQuality)) {
                if (item is Track) {
                    out.add(
                        if (parentAlbum != null && item.album == null) {
                            item.copy(album = parentAlbum, cover = item.cover ?: parentAlbum.cover)
                        } else item,
                    )
                }
            }
        }
        return out
    }
}
