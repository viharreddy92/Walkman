package com.example.walkman.data

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Parsing for synced LRC lyrics: `[mm:ss.xx]` line stamps, `[offset:±ms]`. */
object LrcParser {

    private val stamp = Regex("""\[(\d+):(\d{1,2})(?:[.:](\d{1,3}))?\]""")
    private val offsetTag = Regex("""\[offset:\s*([+-]?\d+)\s*]""")

    fun parse(text: String): List<LyricLine> {
        val offset = offsetTag.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val out = mutableListOf<LyricLine>()
        for (rawLine in text.lineSequence()) {
            val matches = stamp.findAll(rawLine).toList()
            if (matches.isEmpty()) continue
            val lyricText = stripInlineStamps(stamp.replace(rawLine, "")).trim()
            for (m in matches) {
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val fracRaw = m.groupValues[3]
                val fracMs = when (fracRaw.length) {
                    0 -> 0L
                    1 -> fracRaw.toLong() * 100
                    2 -> fracRaw.toLong() * 10
                    else -> fracRaw.toLong()
                }
                val start = (min * 60 + sec) * 1000 + fracMs + offset
                out += LyricLine(start.coerceAtLeast(0), lyricText)
            }
        }
        return out.sortedBy { it.startMs }
    }

    /** Word-level `<mm:ss.xx>` stamps inside a line are dropped for line display. */
    private fun stripInlineStamps(s: String): String =
        Regex("""<\d+:\d{1,2}(?:[.:]\d{1,3})?>""").replace(s, "")

    fun fromPlainText(text: String): List<LyricLine> =
        text.lines().filter { it.isNotBlank() }.map { LyricLine(0, it.trim()) }
}

/**
 * Lyrics for a track: YouTube Music's own plain lyrics first (anonymous, so the
 * lookup leaves no account trace), then LRCLib's synced lyrics by title,
 * artist, and duration.
 */
class LyricsRepository(
    private val api: InnerTubeClient,
    private val http: OkHttpClient = api.http,
    private val settings: SettingsStore? = null
) {
    private val cache = mutableMapOf<String, Lyrics>()

    @Synchronized
    fun lyricsFor(track: Track): Lyrics? {
        cache[track.id]?.let { return it }
        // Prefer LRCLib's timed lyrics when the setting is on; YouTube Music
        // only supplies plain text for its lyrics tab.
        val found = if (settings?.preferSyncedLyrics == true) {
            lrclibLyrics(track) ?: youtubeLyrics(track.id)
        } else {
            youtubeLyrics(track.id) ?: lrclibLyrics(track)
        }
        if (found != null) cache[track.id] = found
        return found
    }

    private fun youtubeLyrics(videoId: String): Lyrics? {
        val body = JsonObject()
        body.addProperty("videoId", videoId)
        val next = api.call("next", body, auth = false)
        val browseId = YtmParser.lyricsBrowseId(next) ?: return null
        val browseBody = JsonObject()
        browseBody.addProperty("browseId", browseId)
        val page = api.call("browse", browseBody, auth = false)
        val text = YtmParser.parseLyricsText(page) ?: return null
        val lines = LrcParser.fromPlainText(text)
        return Lyrics(lines, synced = false, source = "YouTube Music").takeIf { it.lines.isNotEmpty() }
    }

    private fun lrclibLyrics(track: Track): Lyrics? {
        val title = cleanTitle(track.title)
        val artist = track.artists.firstOrNull()?.name ?: ""
        val url = "https://lrclib.net/api/get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", title)
            .addQueryParameter("artist_name", artist)
            .apply { track.durationSec?.let { addQueryParameter("duration", it.toString()) } }
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Walkman/0.1 (prototype)")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val json = JsonParser.parseString(resp.body.string()).asJsonObject
            val synced = json.get("syncedLyrics")?.asString?.takeIf { it.isNotBlank() }
            if (synced != null) {
                val lines = LrcParser.parse(synced)
                if (lines.isNotEmpty()) return Lyrics(lines, synced = true, source = "LRCLib")
            }
            val plain = json.get("plainLyrics")?.asString?.takeIf { it.isNotBlank() }
            if (plain != null) {
                return Lyrics(LrcParser.fromPlainText(plain), synced = false, source = "LRCLib")
            }
            return null
        }
    }

    companion object {
        /** Drop a leading "Artist - " and a trailing "(feat. …)" for title lookup. */
        fun cleanTitle(title: String): String {
            var t = title.trim()
            val feat = Regex("""\s*[\(\[]\s*(feat\.|ft\.)[^)\]]*[)\]]\s*$""", RegexOption.IGNORE_CASE)
            t = feat.replace(t, "").trim()
            return t
        }

    }
}
