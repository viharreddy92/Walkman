package com.example.walkman.data

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject

/**
 * Turns YouTube Music InnerTube JSON into [Model] shapes.
 *
 * Written for Walkman's own models from the observed response shapes.
 * Every helper tolerates missing keys: YouTube changes fields often, and a
 * missing shelf should degrade to an empty list instead of a crash.
 */
object YtmParser {

    // -- small Gson navigation helpers -------------------------------------

    fun obj(parent: JsonElement?, vararg path: String): JsonObject? {
        var cur: JsonElement? = parent
        for (key in path) {
            val o = cur as? JsonObject ?: return null
            cur = o.get(key) ?: return null
        }
        return cur as? JsonObject
    }

    fun arr(parent: JsonElement?, vararg path: String): JsonArray {
        var cur: JsonElement? = parent
        for (key in path) {
            val o = cur as? JsonObject ?: return JsonArray()
            cur = o.get(key) ?: return JsonArray()
        }
        return cur as? JsonArray ?: JsonArray()
    }

    fun str(parent: JsonElement?, vararg path: String): String? {
        var cur: JsonElement? = parent
        for (key in path) {
            val o = cur as? JsonObject ?: return null
            cur = o.get(key) ?: return null
        }
        return (cur as? com.google.gson.JsonPrimitive)?.takeIf { it.isString }?.asString
    }

    fun runsOf(textNode: JsonElement?): JsonArray = arr(textNode, "runs")

    /** Plain text of a `{runs:[...]}` or `{simpleText:...}` node. */
    fun textOf(node: JsonElement?): String? {
        if (node == null || node is JsonNull) return null
        (node as? JsonObject)?.let { o ->
            o.get("simpleText")?.let { if (it.isJsonPrimitive) return it.asString }
            val runs = o.get("runs") as? JsonArray
            if (runs != null) {
                val out = StringBuilder()
                for (r in runs) out.append((r as? JsonObject)?.get("text")?.asString ?: "")
                return out.toString().ifEmpty { null }
            }
            o.get("content")?.let { if (it.isJsonPrimitive) return it.asString }
        }
        if (node.isJsonPrimitive && node.asJsonPrimitive.isString) return node.asString
        return null
    }

    fun has(node: JsonElement?): Boolean = node != null && node !is JsonNull

    /** First string value stored under [key] anywhere below [node]. */
    fun deepString(node: JsonElement?, key: String): String? {
        when (node) {
            is JsonObject -> {
                node.get(key)?.let { v -> if (v.isJsonPrimitive && v.asString.isNotEmpty()) return v.asString }
                for ((_, v) in node.entrySet()) deepString(v, key)?.let { return it }
            }
            is JsonArray -> for (v in node) deepString(v, key)?.let { return it }
        }
        return null
    }

    /** First object stored under [key] anywhere below [node], depth-first. */
    fun findFirstObject(node: JsonElement?, key: String): JsonObject? {
        when (node) {
            is JsonObject -> {
                node.get(key)?.let { v -> (v as? JsonObject)?.let { return it } }
                for ((_, v) in node.entrySet()) findFirstObject(v, key)?.let { return it }
            }
            is JsonArray -> for (v in node) findFirstObject(v, key)?.let { return it }
        }
        return null
    }

    fun containsText(root: JsonElement?, needle: String): Boolean {
        when (root) {
            is JsonObject -> {
                for ((_, v) in root.entrySet()) if (containsText(v, needle)) return true
            }
            is JsonArray -> for (v in root) if (containsText(v, needle)) return true
            is com.google.gson.JsonPrimitive -> if (root.isString && root.asString == needle) return true
        }
        return false
    }

    // -- navigation endpoints ----------------------------------------------

    private fun navOf(run: JsonObject): JsonObject? = run.get("navigationEndpoint") as? JsonObject

    fun browseIdOf(run: JsonObject): String? = str(navOf(run), "browseEndpoint", "browseId")

    fun pageTypeOf(run: JsonObject): String? {
        val browse = obj(navOf(run), "browseEndpoint") ?: return null
        return str(browse, "browseEndpointContextSupportedConfigs",
            "browseEndpointContextMusicConfig", "pageType")
            ?: deepString(browse, "pageType")
    }

    fun watchIdOf(run: JsonObject): String? = str(navOf(run), "watchEndpoint", "videoId")

    private fun isArtistRun(run: JsonObject): Boolean =
        pageTypeOf(run) == "MUSIC_PAGE_TYPE_ARTIST" ||
            pageTypeOf(run) == "MUSIC_PAGE_TYPE_USER_CHANNEL"

    // -- thumbnails ----------------------------------------------------------

    fun thumbsFromArray(a: JsonArray?): List<Thumb> {
        if (a == null) return emptyList()
        return a.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val url = o.get("url")?.asString ?: return@mapNotNull null
            Thumb(url, o.get("width")?.let { runCatching { it.asInt }.getOrNull() } ?: 0,
                o.get("height")?.let { runCatching { it.asInt }.getOrNull() } ?: 0)
        }
    }

    /** Thumbnails from any of the shapes YouTube Music uses for an item. */
    fun thumbsOf(item: JsonObject?): List<Thumb> {
        if (item == null) return emptyList()
        // Direct list on panel items.
        thumbsFromArray(item.get("thumbnails") as? JsonArray).takeIf { it.isNotEmpty() }?.let { return it }
        // musicThumbnailRenderer.thumbnail.thumbnails
        thumbsFromArray(arr(item, "thumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails"))
            .takeIf { it.isNotEmpty() }?.let { return it }
        thumbsFromArray(arr(item, "thumbnailRenderer", "musicThumbnailRenderer", "thumbnail", "thumbnails"))
            .takeIf { it.isNotEmpty() }?.let { return it }
        thumbsFromArray(arr(item, "thumbnail", "thumbnails")).takeIf { it.isNotEmpty() }?.let { return it }
        // Lockup view models.
        thumbsFromArray(deepSources(item)).takeIf { it.isNotEmpty() }?.let { return it }
        return emptyList()
    }

    private fun deepSources(item: JsonObject): JsonArray? =
        arr(item, "contentImage", "thumbnailViewModel", "image", "sources").takeIf { it.size() > 0 }
            ?: arr(item, "contentImage", "collectionThumbnailViewModel", "primaryThumbnail",
                "thumbnailViewModel", "image", "sources").takeIf { it.size() > 0 }

    // -- durations -----------------------------------------------------------

    fun looksLikeDuration(s: String): Boolean {
        val t = s.trim()
        return t.contains(':') && t.split(':').all { p -> p.isNotEmpty() && p.all { it.isDigit() } }
    }

    fun parseDuration(s: String): Int? {
        var total = 0
        for (part in s.trim().split(':')) {
            val n = part.trim().toIntOrNull() ?: return null
            total = total * 60 + n
        }
        return total
    }

    // -- tracks ----------------------------------------------------------------

    private fun separatorRun(text: String): Boolean {
        val t = text.trim()
        return t == "•" || t == "·" || t == "," || t == "&" || t.isEmpty()
    }

    /**
     * A `musicResponsiveListItemRenderer` row (search results, shelves, playlists).
     * Column 1 leads with the artists, then "• Album • 3:22" style details follow.
     */
    fun listItem(r: JsonObject?): Track? {
        if (r == null) return null
        val cols = arr(r, "flexColumns")
        if (cols.size() == 0) return null
        fun colText(i: Int) = obj(cols[i], "musicResponsiveListItemFlexColumnRenderer", "text")
        val title = textOf(colText(0)) ?: return null
        val id = str(r, "playlistItemData", "videoId")
            ?: runsOf(colText(0)).firstNotNullOfOrNull { (it as? JsonObject)?.let { run -> watchIdOf(run) } }
            ?: return null

        val artists = mutableListOf<Link>()
        var album: Link? = null
        var duration: Int? = null
        var plays: String? = null
        var inArtists = true

        fun isPlaysText(t: String): Boolean {
            val s = t.trim()
            return s.endsWith("plays", ignoreCase = true) && s.any { it.isDigit() }
        }

        for (c in 1 until cols.size()) {
            if (c >= 2) inArtists = false
            for (runEl in runsOf(colText(c))) {
                val run = runEl as? JsonObject ?: continue
                val name = run.get("text")?.asString ?: continue
                val trimmed = name.trim()
                val kind = pageTypeOf(run)
                if (c == 1 && inArtists) {
                    when {
                        trimmed == "•" -> { inArtists = false; continue }
                        separatorRun(name) -> continue
                        trimmed == "Song" || trimmed == "Video" || trimmed == "Episode" -> continue
                        isPlaysText(name) -> { plays = trimmed; inArtists = false; continue }
                        kind == "MUSIC_PAGE_TYPE_ALBUM" -> { album = Link(name, browseIdOf(run)); continue }
                        isArtistRun(run) -> { artists += Link(name, browseIdOf(run)); continue }
                        kind == null && !looksLikeDuration(name) -> { artists += Link(name, null); continue }
                        else -> continue
                    }
                }
                when (kind) {
                    "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL" -> {
                        val link = Link(name, browseIdOf(run))
                        if (artists.none { it.name == name && it.id == link.id }) artists += link
                    }
                    "MUSIC_PAGE_TYPE_ALBUM" -> album = Link(name, browseIdOf(run))
                    else -> when {
                        plays == null && isPlaysText(name) -> plays = trimmed
                        duration == null && looksLikeDuration(name) -> duration = parseDuration(name)
                    }
                }
            }
            inArtists = false
        }

        val fixedCol = (r.get("fixedColumns") as? JsonArray)?.firstOrNull() as? JsonObject
        val fixed = textOf(obj(fixedCol, "musicResponsiveListItemFixedColumnRenderer", "text"))
        if (fixed != null && looksLikeDuration(fixed)) duration = parseDuration(fixed)

        return Track(
            id = id, title = title, artists = artists, album = album,
            durationSec = duration, plays = plays, thumbs = thumbsOf(r),
            explicit = containsText(r.get("badges"), "MUSIC_EXPLICIT_BADGE")
        )
    }

    /** A `playlistPanelVideoRenderer` row (radio / up-next panel). */
    fun panelItem(r: JsonObject?): Track? {
        if (r == null) return null
        val id = r.get("videoId")?.asString ?: return null
        val title = textOf(r.get("title")) ?: return null
        val byline = r.get("longBylineText")
        val artists = mutableListOf<Link>()
        var album: Link? = null
        for (runEl in runsOf(byline)) {
            val run = runEl as? JsonObject ?: continue
            val name = run.get("text")?.asString ?: continue
            if (separatorRun(name) || name.trim() == "•") continue
            when (pageTypeOf(run)) {
                "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL" ->
                    artists += Link(name, browseIdOf(run))
                "MUSIC_PAGE_TYPE_ALBUM" -> album = Link(name, browseIdOf(run))
            }
        }
        if (artists.isEmpty()) {
            runsOf(byline).firstOrNull()?.let { first ->
                (first as? JsonObject)?.get("text")?.asString?.let { artists += Link(it, null) }
            }
        }
        val lenText = textOf(r.get("lengthText"))
        return Track(
            id = id, title = title, artists = artists, album = album,
            durationSec = lenText?.takeIf { looksLikeDuration(it) }?.let { parseDuration(it) },
            thumbs = thumbsOf(r),
            explicit = containsText(r.get("badges"), "MUSIC_EXPLICIT_BADGE")
        )
    }

    fun panelTrackOf(wrapper: JsonObject?): Track? {
        if (wrapper == null) return null
        val wrapped = obj(wrapper, "playlistPanelVideoWrapperRenderer", "primaryRenderer",
            "playlistPanelVideoRenderer")
        return panelItem(wrapped ?: obj(wrapper, "playlistPanelVideoRenderer"))
    }

    // -- cards ---------------------------------------------------------------

    /** What a browse/watch navigation object opens, by page type or id shape. */
    fun targetOfNav(nav: JsonObject?): Target? {
        if (nav == null) return null
        str(nav, "watchEndpoint", "videoId")?.takeIf { it.isNotEmpty() }?.let {
            return Target.Song(Track(id = it, title = ""))
        }
        str(nav, "watchPlaylistEndpoint", "playlistId")?.takeIf { it.isNotEmpty() }?.let {
            return Target.Playlist(it.removePrefix("VL"))
        }
        val browse = obj(nav, "browseEndpoint") ?: return null
        val id = browse.get("browseId")?.asString ?: return null
        val pageType = str(browse, "browseEndpointContextSupportedConfigs",
            "browseEndpointContextMusicConfig", "pageType") ?: deepString(browse, "pageType")
        return when (pageType) {
            "MUSIC_PAGE_TYPE_ALBUM", "MUSIC_PAGE_TYPE_AUDIOBOOK" -> Target.Album(id)
            "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL" -> Target.Artist(id)
            "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" -> Target.Artist(id.removePrefix("MPLA"))
            "MUSIC_PAGE_TYPE_PLAYLIST" -> Target.Playlist(id.removePrefix("VL"))
            else -> when {
                id.startsWith("MPRE") -> Target.Album(id)
                id.startsWith("VL") && pageType == "MUSIC_PAGE_TYPE_PLAYLIST" -> Target.Playlist(id.removePrefix("VL"))
                id.startsWith("UC") -> Target.Artist(id)
                else -> null
            }
        }
    }

    private fun artistLinksOf(textNode: JsonElement?): List<Link> =
        runsOf(textNode).mapNotNull { el ->
            val run = el as? JsonObject ?: return@mapNotNull null
            if (!isArtistRun(run)) return@mapNotNull null
            val name = run.get("text")?.asString ?: return@mapNotNull null
            if (separatorRun(name)) null else Link(name, browseIdOf(run))
        }

    /** A `musicTwoRowItemRenderer` (album / playlist / artist / song card). */
    fun twoRowCard(r: JsonObject?): Card? {
        if (r == null) return null
        val title = textOf(r.get("title")) ?: return null
        val subtitle = textOf(r.get("subtitle")) ?: ""
        val thumbs = thumbsOf(r)
        val nav = r.get("navigationEndpoint") as? JsonObject
        val target = when (val t = targetOfNav(nav)) {
            is Target.Song -> Target.Song(
                t.track.copy(title = title, artists = artistLinksOf(r.get("subtitle")), thumbs = thumbs)
            )
            else -> t
        } ?: return null
        return Card(title, subtitle, thumbs, target, round = target is Target.Artist)
    }

    /** The slice of [content] a command run covers; ranges count UTF-16 units. */
    private fun sliceUtf16(content: String, start: Int, len: Int): String? {
        val sb = StringBuilder()
        var idx = 0
        var i = 0
        while (i < content.length && idx < start + len) {
            val ch = content[i]
            val width = if (ch.isHighSurrogate()) 2 else 1
            if (idx >= start) sb.append(ch)
            idx += width
            i++
        }
        return sb.toString().ifEmpty { null }
    }

    /** A `lockupViewModel` (the newer card form). */
    fun lockupCard(r: JsonObject?): Card? {
        if (r == null) return null
        val meta = obj(r, "metadata", "lockupMetadataViewModel") ?: return null
        val title = obj(meta, "title")?.get("content")?.asString?.takeIf { it.isNotEmpty() } ?: return null
        val tap = obj(r, "rendererContext", "commandContext", "onTap", "innertubeCommand") ?: return null
        val parts = mutableListOf<JsonObject>()
        for (rowEl in arr(meta, "metadata", "contentMetadataViewModel", "metadataRows")) {
            val row = rowEl as? JsonObject ?: continue
            for (p in arr(row, "metadataParts")) (p as? JsonObject)?.let { parts += it }
        }
        val subtitle = parts.mapNotNull { p -> obj(p, "text")?.get("content")?.asString }
            .filter { it.isNotEmpty() }.joinToString(" • ")
        val links = mutableListOf<Link>()
        for (p in parts) {
            val textNode = obj(p, "text") ?: continue
            val content = textNode.get("content")?.asString ?: continue
            for (runEl in arr(textNode, "commandRuns")) {
                val run = runEl as? JsonObject ?: continue
                val be = obj(run, "onTap", "innertubeCommand", "browseEndpoint") ?: continue
                val pt = str(be, "browseEndpointContextSupportedConfigs",
                    "browseEndpointContextMusicConfig", "pageType")
                if (pt != "MUSIC_PAGE_TYPE_ARTIST" && pt != "MUSIC_PAGE_TYPE_USER_CHANNEL") continue
                val name = sliceUtf16(content, run.get("startIndex")?.asInt ?: 0, run.get("length")?.asInt ?: 0)
                    ?: content
                links += Link(name, be.get("browseId")?.asString)
            }
        }
        val thumbs = thumbsOf(r)
        val base = targetOfNav(tap) ?: return null
        val target = when (base) {
            is Target.Song -> Target.Song(
                base.track.copy(title = title, artists = links, thumbs = thumbs,
                    explicit = containsText(r.get("metadata"), "MUSIC_EXPLICIT_BADGE"))
            )
            else -> base
        }
        return Card(title, subtitle, thumbs, target, round = target is Target.Artist)
    }

    /** A search result row that opens a page instead of playing. */
    fun listCard(r: JsonObject?, forced: Target? = null): Card? {
        if (r == null) return null
        val cols = arr(r, "flexColumns")
        if (cols.size() == 0) return null
        fun colText(i: Int) = obj(cols[i], "musicResponsiveListItemFlexColumnRenderer", "text")
        val title = textOf(colText(0)) ?: return null
        var target = forced ?: targetOfNav(r.get("navigationEndpoint") as? JsonObject)
        if (target == null) {
            // Search rows carry the destination on a run in column 1 or 2.
            for (c in 1 until cols.size()) {
                for (runEl in runsOf(colText(c))) {
                    val run = runEl as? JsonObject ?: continue
                    target = targetOfNav(navOf(run))
                    if (target != null) break
                }
                if (target != null) break
            }
        }
        val t = target ?: return null
        val line = if (cols.size() > 1) textOf(colText(1)) ?: "" else ""
        var parts = line.split(" • ").filter { it.isNotEmpty() }
        val firstUnlinked = cols.size() > 1 &&
            (runsOf(colText(1)).firstOrNull() as? JsonObject)?.get("navigationEndpoint") == null
        if (t is Target.Artist && parts.size >= 2 && firstUnlinked) parts = parts.drop(1)
        val subtitle = when (t) {
            is Target.Playlist -> (listOf("Playlist") + parts.filter { it != "Playlist" }).joinToString(" • ")
            is Target.Artist -> if (parts.isEmpty()) "Artist" else parts.joinToString(" • ")
            else -> parts.joinToString(" • ")
        }
        return Card(title, subtitle, thumbsOf(r), t, round = t is Target.Artist)
    }

    // -- shelves and pages ---------------------------------------------------

    fun shelvesOf(contents: JsonArray): List<Shelf> =
        contents.mapNotNull { el -> shelfOf(el as? JsonObject) }

    fun shelfOf(section: JsonObject?): Shelf? {
        if (section == null) return null
        obj(section, "musicGridCarouselShelfViewModel")?.let { grid ->
            val headline = str(grid, "header", "sectionHeaderViewModel", "headline", "content")
            val gridSub = textOf(obj(grid, "header", "sectionHeaderViewModel", "strapline"))
                ?: textOf(obj(grid, "header", "sectionHeaderViewModel", "subtitle"))
            val cards = mutableListOf<Card>()
            for (itemEl in arr(grid, "contents")) {
                val item = itemEl as? JsonObject ?: continue
                lockupCard(obj(item, "lockupViewModel"))?.let { cards += it }
            }
            val title = headline?.takeIf { it.isNotEmpty() }
                ?: if (cards.isNotEmpty()) "Speed dial" else return null
            if (cards.isEmpty()) return null
            return Shelf(title, cards = cards, subtitle = gridSub?.takeIf { it.isNotBlank() })
        }
        val carousel = obj(section, "musicCarouselShelfRenderer") ?: return null
        val header = obj(carousel, "header", "musicCarouselShelfBasicHeaderRenderer")
        val title = textOf(header?.get("title")) ?: return null
        val strapline = textOf(header?.get("strapline"))?.takeIf { it.isNotBlank() }
        val items = arr(carousel, "contents").mapNotNull { it as? JsonObject }
        val songItems = items.filter { obj(it, "musicResponsiveListItemRenderer") != null }
        if (songItems.isNotEmpty()) {
            val tracks = songItems.mapNotNull { listItem(obj(it, "musicResponsiveListItemRenderer")) }
            if (tracks.isNotEmpty()) return Shelf(title, tracks = tracks, subtitle = strapline)
        }
        val cards = items.mapNotNull { twoRowCard(obj(it, "musicTwoRowItemRenderer")) }
        return if (cards.isEmpty()) null else Shelf(title, cards = cards, subtitle = strapline)
    }

    fun browseSections(root: JsonObject?): JsonArray {
        if (root == null) return JsonArray()
        val direct = arr(root, "contents", "singleColumnBrowseResultsRenderer", "tabs")
        if (direct.size() > 0) {
            val first = direct[0] as? JsonObject
            val sections = arr(first, "tabRenderer", "content", "sectionListRenderer", "contents")
            if (sections.size() > 0) return sections
        }
        val twoColumn = arr(root, "contents", "twoColumnBrowseResultsRenderer", "secondaryContents",
            "sectionListRenderer", "contents")
        if (twoColumn.size() > 0) return twoColumn
        // Continuations of a shelf / playlist shelf (FEmusic_liked_videos later pages).
        arr(root, "continuationContents", "musicShelfContinuation", "contents").takeIf { it.size() > 0 }?.let { return it }
        return arr(root, "continuationContents", "musicPlaylistShelfContinuation", "contents")
    }

    /**
     * Library › Songs (`FEmusic_liked_videos`): a musicShelf of song rows, sometimes led by
     * a "Shuffle all" row.
     */
    fun parseLibrarySongs(root: JsonObject): List<Track> {
        val out = mutableListOf<Track>()
        val sections = browseSections(root)
        val shelf = sections.firstOrNull { obj(it as? JsonObject, "musicShelfRenderer") != null }
            ?: sections.firstOrNull()
        for (itemEl in arr(shelf as? JsonObject, "musicShelfRenderer", "contents")) {
            val r = (itemEl as? JsonObject)?.get("musicResponsiveListItemRenderer") as? JsonObject ?: continue
            listItem(r)?.let { out += it }
        }
        if (out.isEmpty()) {
            // Fall back to the generic collection parser (playlist shelf / two-column).
            return collectionTracks(root)
        }
        return out
    }

    /**
     * A library page of cards (saved playlists, saved albums): a gridRenderer or a
     * musicCarouselShelfRenderer of musicTwoRowItemRenderer items, possibly continued.
     */
    fun parseLibraryGrid(root: JsonObject): List<Card> {
        val out = mutableListOf<Card>()
        fun addTwoRowItems(items: JsonArray) {
            for (itemEl in items) {
                val item = itemEl as? JsonObject ?: continue
                twoRowCard(obj(item, "musicTwoRowItemRenderer"))?.let { out += it }
            }
        }
        for (sectionEl in browseSections(root)) {
            val section = sectionEl as? JsonObject ?: continue
            obj(section, "gridRenderer")?.let { grid ->
                addTwoRowItems(arr(grid, "items"))
                if (out.isEmpty()) addTwoRowItems(arr(section, "gridRenderer", "items"))
            }
            obj(section, "musicCarouselShelfRenderer")?.let { shelf ->
                addTwoRowItems(arr(shelf, "contents"))
            }
            obj(section, "musicShelfRenderer")?.let { shelf ->
                addTwoRowItems(arr(shelf, "contents"))
            }
        }
        if (out.isEmpty()) {
            // Continuation answer: continuationContents.sectionListContinuation.contents
            for (itemEl in arr(root, "continuationContents", "sectionListContinuation", "contents")) {
                val section = itemEl as? JsonObject ?: continue
                obj(section, "gridRenderer")?.let { addTwoRowItems(arr(it, "items")) }
            }
        }
        return out
    }

    /** A library page of rows (subscribed artists): musicResponsiveListItemRenderer as cards. */
    fun parseLibraryListCards(root: JsonObject): List<Card> {
        val out = mutableListOf<Card>()
        for (sectionEl in browseSections(root)) {
            val section = sectionEl as? JsonObject ?: continue
            val shelf = obj(section, "musicShelfRenderer") ?: continue
            for (itemEl in arr(shelf, "contents")) {
                val r = obj(itemEl, "musicResponsiveListItemRenderer") ?: continue
                listCard(r)?.let { out += it }
            }
            if (out.isNotEmpty()) break
        }
        return out
    }

    fun parseHome(root: JsonObject): List<Shelf> = shelvesOf(browseSections(root))

    /**
     * A home page: the shelves, the mood chips above them, and the token for the next
     * page of shelves. Handles both the first page (`singleColumnBrowseResultsRenderer`)
     * and a continuation answer (`continuationContents.sectionListContinuation`), the way
     * `tmp/ytm-rs`'s `parse_home_with` / `parse_home_more` do.
     */
    fun parseHomePage(root: JsonObject): HomePage {
        val tabs = arr(root, "contents", "singleColumnBrowseResultsRenderer", "tabs")
        val first = tabs.firstOrNull() as? JsonObject
        val sectionList = obj(first, "tabRenderer", "content", "sectionListRenderer")
        if (sectionList != null) {
            val chips = parseHomeChips(sectionList.get("header") as? JsonObject)
            val shelves = shelvesOf(arr(sectionList, "contents"))
            val next = continuationTokenOf(sectionList)
            return HomePage(shelves, chips, next)
        }
        val continuation = obj(root, "continuationContents", "sectionListContinuation")
        if (continuation != null) {
            val shelves = shelvesOf(arr(continuation, "contents"))
            val next = continuationTokenOf(continuation)
            return HomePage(shelves, emptyList(), next)
        }
        return HomePage()
    }

    /** The next-page token on a section list: `continuations[0].nextContinuationData.continuation`. */
    fun continuationTokenOf(sectionList: JsonObject?): String? {
        val first = arr(sectionList, "continuations").firstOrNull() as? JsonObject ?: return null
        return str(first, "nextContinuationData", "continuation")?.takeIf { it.isNotBlank() }
    }

    /**
     * The mood chips in a home section list's header (`chipCloudRenderer.chips`).
     * Podcasts is left out (Walkman has no podcast support), as ytm-rs does.
     * The selected chip's own endpoint would re-select it, so its params come from
     * `onDeselectedCommand` (tapping it returns to the default feed).
     */
    fun parseHomeChips(header: JsonObject?): List<HomeChip> {
        if (header == null) return emptyList()
        val out = mutableListOf<HomeChip>()
        for (el in arr(header, "chipCloudRenderer", "chips")) {
            val chip = obj(el, "chipCloudChipRenderer") ?: continue
            val title = textOf(chip.get("text")) ?: continue
            if (isPodcastsChip(chip, title)) continue
            val selected = chip.get("isSelected")?.let {
                runCatching { it.asBoolean }.getOrNull()
            } ?: false
            val endpoint = if (selected) obj(chip, "onDeselectedCommand") else obj(chip, "navigationEndpoint")
            val params = str(endpoint, "browseEndpoint", "params")?.takeIf { it.isNotBlank() }
            out += HomeChip(title, params, selected)
        }
        return out
    }

    /** Podcasts chip: by its English title, or by its params (`SgQIDBAD` = chip 12). */
    private fun isPodcastsChip(chip: JsonObject, title: String): Boolean {
        if (title == "Podcasts") return true
        val params = str(chip, "navigationEndpoint", "browseEndpoint", "params") ?: return false
        if (!params.startsWith("ggNC")) return false
        val rest = params.removePrefix("ggNC")
        return rest.chunked(8).any { it == "SgQIDBAD" }
    }

    /** The shelf titled "Quick picks", or the first shelf of song rows. */
    fun quickPicks(shelves: List<Shelf>): List<Track> {
        shelves.firstOrNull { it.title == "Quick picks" && it.isSongs }?.let { return it.tracks }
        return shelves.firstOrNull { it.isSongs }?.tracks ?: emptyList()
    }

    private fun searchRows(root: JsonObject): List<JsonObject> {
        val contents = arr(root, "contents", "tabbedSearchResultsRenderer", "tabs")
        if (contents.size() > 0) {
            val first = contents[0] as? JsonObject
            val sections = arr(first, "tabRenderer", "content", "sectionListRenderer", "contents")
            val rows = mutableListOf<JsonObject>()
            for (s in sections) {
                val shelf = obj(s as? JsonObject, "musicShelfRenderer") ?: continue
                for (item in arr(shelf, "contents")) (item as? JsonObject)?.let { rows += it }
            }
            return rows
        }
        val shelf = obj(root, "continuationContents", "musicShelfContinuation")
        if (shelf != null) {
            return arr(shelf, "contents").mapNotNull { it as? JsonObject }
        }
        return emptyList()
    }

    fun parseSearchTracks(root: JsonObject): List<Track> =
        searchRows(root).mapNotNull { listItem(obj(it, "musicResponsiveListItemRenderer")) }

    fun parseSearchCards(root: JsonObject): List<Card> =
        searchRows(root).mapNotNull { listCard(obj(it, "musicResponsiveListItemRenderer")) }

    /** Tracks from the first song shelf on a browsed page (album/playlist/artist). */
    fun collectionTracks(root: JsonObject): List<Track> {
        val out = mutableListOf<Track>()
        for (sectionEl in browseSections(root)) {
            val section = sectionEl as? JsonObject ?: continue
            // Albums use musicShelfRenderer; playlists use musicPlaylistShelfRenderer.
            val shelf = obj(section, "musicShelfRenderer")
                ?: obj(section, "musicPlaylistShelfRenderer") ?: continue
            for (itemEl in arr(shelf, "contents")) {
                val item = itemEl as? JsonObject ?: continue
                listItem(obj(item, "musicResponsiveListItemRenderer"))?.let { out += it }
            }
            if (out.isNotEmpty()) break
        }
        if (out.isEmpty()) {
            // Carousel-only pages (artist pages): first songs shelf.
            for (shelf in shelvesOf(browseSections(root))) {
                if (shelf.isSongs && shelf.tracks.isNotEmpty()) { out += shelf.tracks; break }
            }
        }
        return out
    }

    fun parseCollection(root: JsonObject, id: String): CollectionPage {
        var title = ""
        var subtitle = ""
        var thumbs: List<Thumb> = emptyList()
        obj(root, "header", "musicHeaderRenderer")?.let { h ->
            title = textOf(h.get("title")) ?: title
            subtitle = textOf(h.get("subtitle")) ?: subtitle
            thumbs = thumbsOf(obj(h, "thumbnail") ?: h)
            if (thumbs.isEmpty()) thumbs = thumbsOf(h)
        }
        if (title.isEmpty()) {
            obj(root, "header", "musicResponsiveHeaderRenderer")?.let { h ->
                title = textOf(h.get("title")) ?: title
                subtitle = textOf(h.get("subtitle")) ?: subtitle
                thumbs = thumbsOf(h)
            }
        }
        // Responsive headers sit under a section-list section on collection
        // pages; take the first one anywhere in the response.
        if (title.isEmpty()) {
            findFirstObject(root, "musicResponsiveHeaderRenderer")?.let { h ->
                title = textOf(h.get("title")) ?: ""
                subtitle = textOf(h.get("subtitle")) ?: ""
                if (thumbs.isEmpty()) thumbs = thumbsOf(h)
            }
        }
        if (title.isEmpty()) {
            findFirstObject(root, "musicHeaderRenderer")?.let { h ->
                title = textOf(h.get("title")) ?: ""
                subtitle = textOf(h.get("subtitle")) ?: ""
                if (thumbs.isEmpty()) thumbs = thumbsOf(h)
            }
        }
        return CollectionPage(id, title, subtitle, thumbs, collectionTracks(root))
    }

    fun parseArtist(root: JsonObject, id: String): CollectionPage = parseCollection(root, id)

    /** Radio/up-next panel tracks plus its continuation token. */
    fun parsePanel(root: JsonObject): Pair<List<Track>, String?> {
        val tabs = arr(root, "contents", "singleColumnMusicWatchNextResultsRenderer",
            "tabbedRenderer", "watchNextTabbedResultsRenderer", "tabs")
        val firstTab = tabs.firstOrNull() as? JsonObject
        val panel = obj(firstTab, "tabRenderer", "content", "musicQueueRenderer", "content",
            "playlistPanelRenderer")
            ?: obj(root, "continuationContents", "playlistPanelContinuation")
            ?: return emptyList<Track>() to null
        val tracks = arr(panel, "contents").mapNotNull { panelTrackOf(it as? JsonObject) }
        val cont = (arr(panel, "continuations").firstOrNull() as? JsonObject)
            ?.let { deepString(it, "continuation") }
        return tracks to cont
    }

    /** The Lyrics tab's browse id (`MPLY…`) in a `next` response, if any. */
    fun lyricsBrowseId(nextRoot: JsonObject): String? {
        val tabs = arr(nextRoot, "contents", "singleColumnMusicWatchNextResultsRenderer",
            "tabbedRenderer", "watchNextTabbedResultsRenderer", "tabs")
        for (tabEl in tabs) {
            val tab = tabEl as? JsonObject ?: continue
            val id = str(tab, "tabRenderer", "endpoint", "browseEndpoint", "browseId") ?: continue
            if (id.startsWith("MPLY")) return id
        }
        return null
    }

    /** Plain lyrics text from a lyrics browse page. */
    fun parseLyricsText(root: JsonObject): String? {
        val out = StringBuilder()
        for (sectionEl in arr(root, "contents", "sectionListRenderer", "contents")) {
            val section = sectionEl as? JsonObject ?: continue
            val desc = obj(section, "musicDescriptionShelfRenderer", "description") ?: continue
            for (runEl in runsOf(desc)) {
                out.append((runEl as? JsonObject)?.get("text")?.asString ?: "")
            }
        }
        return out.toString().takeIf { it.isNotBlank() }
    }
}
