package com.example.walkman.data

/** App-side shapes for YouTube Music content, parsed by [YtmParser]. */
data class Thumb(val url: String, val width: Int = 0, val height: Int = 0)

data class Link(val name: String, val id: String? = null)

data class Track(
    val id: String,
    val title: String,
    val artists: List<Link> = emptyList(),
    val album: Link? = null,
    /** Seconds; null until playback or a list row reports it. */
    val durationSec: Int? = null,
    /** Play count as the row shows it, e.g. "417M plays"; null when not shown. */
    val plays: String? = null,
    val thumbs: List<Thumb> = emptyList(),
    val explicit: Boolean = false,
    /** Direct playable URL for local/demo tracks; null for catalog tracks. */
    val directUrl: String? = null
) {
    val artistLine: String get() = artists.joinToString(", ") { it.name }

    fun firstArtistId(): String? = artists.firstOrNull { it.id != null }?.id

    /** Smallest thumbnail whose square crop is at least [minPx], else the largest. */
    fun thumbUrl(minPx: Int): String? {
        if (thumbs.isEmpty()) return null
        fun side(t: Thumb): Int = squareCropSide(t.width, t.height) ?: t.width
        val picked = thumbs.filter { side(it) >= minPx }.minByOrNull { side(it) }
            ?: thumbs.maxByOrNull { side(it) }
        return picked?.url?.let { sized(it, minPx) }
    }
}

/** Side of the centered square a wide thumbnail shows, or null when it already is square. */
fun squareCropSide(w: Int, h: Int): Int? {
    if (h <= 0 || w <= 0) return null
    val ratio = w.toFloat() / h
    return when {
        ratio > 1.6f -> h
        ratio > 1.2f -> (h * 0.75f).toInt().coerceAtLeast(1)
        else -> null
    }
}

/**
 * Ask Google's image CDN for a [px] square. Images that originally asked for a square
 * crop (`-p` / `-c`) keep that crop; others keep their frame.
 */
fun sized(url: String, px: Int): String {
    if (!url.contains("googleusercontent.com") && !url.contains("ggpht.com")) return url
    val i = url.lastIndexOf('=')
    if (i < 0) return url
    val crop = squareCropRequested(url.substring(i + 1))
    return "${url.substring(0, i)}=w$px-h$px${if (crop) "-p" else ""}-l90-rj"
}

private fun squareCropRequested(opts: String): Boolean {
    val parts = opts.split('-')
    if (!parts.any { it == "p" || it == "c" }) return false
    fun num(prefix: Char): Int? = parts.firstOrNull { it.startsWith(prefix) }
        ?.substring(1)?.toIntOrNull()
    val hasSquareSize = parts.any { it.startsWith("s") && it.substring(1).toIntOrNull() != null }
    val w = num('w'); val h = num('h')
    return hasSquareSize || (w != null && w == h)
}

fun ytimgMax(url: String): String? {
    val id = url.substringAfter("i.ytimg.com/vi/", "").substringBefore('/').substringBefore('?')
    if (id.isEmpty() || !url.contains("i.ytimg.com/vi/")) return null
    return "https://i.ytimg.com/vi/$id/maxresdefault.jpg"
}

/** What a card or search row opens. */
sealed interface Target {
    data class Song(val track: Track) : Target
    data class Album(val id: String) : Target
    data class Playlist(val id: String) : Target
    data class Artist(val id: String) : Target
}

data class Card(
    val title: String,
    val subtitle: String,
    val thumbs: List<Thumb>,
    val target: Target,
    val round: Boolean = false
) {
    fun thumbUrl(minPx: Int): String? {
        val probe = Track(id = "", title = title, thumbs = thumbs)
        return probe.thumbUrl(minPx)
    }
}

data class Shelf(
    val title: String,
    val tracks: List<Track> = emptyList(),
    val cards: List<Card> = emptyList(),
    /** The small strapline above the title, e.g. "CLASSICS FROM EVERY DECADE". */
    val subtitle: String? = null
) {
    val isSongs: Boolean get() = cards.isEmpty()
}

/**
 * A mood/genre chip above the home feed. [params] is the browse `params` that opens
 * that feed (null for the Podcasts chip, which needs no params).
 */
data class HomeChip(
    val title: String,
    val params: String?,
    val selected: Boolean = false
)

/**
 * One home request's answer: the shelves, the mood chips and the token for the next
 * page of shelves (null when there are no more).
 */
data class HomePage(
    val shelves: List<Shelf> = emptyList(),
    val chips: List<HomeChip> = emptyList(),
    val continuation: String? = null
)

/** A browsed album, playlist, artist, or similar page. */
data class CollectionPage(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val thumbs: List<Thumb> = emptyList(),
    val tracks: List<Track> = emptyList()
)

data class LyricLine(val startMs: Long, val text: String)

data class Lyrics(val lines: List<LyricLine>, val synced: Boolean, val source: String)
