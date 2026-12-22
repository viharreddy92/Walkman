package com.example.walkman.data

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * Songs saved on the device: the stream bytes as served, in the app's files
 * dir, indexed by video id. A downloaded song plays from its file, so it
 * works offline and needs no stream resolution.
 */
class DownloadsRepository(
    context: Context,
    private val resolver: StreamResolver,
    private val http: OkHttpClient = downloadClient()
) {

    companion object {
        const val CHUNK: Long = 1024L * 1024

        /** Downloads can crawl while a stream throttles; give them room. */
        fun downloadClient(): OkHttpClient = InnerTubeClient.defaultClient().newBuilder()
            .readTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(600, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
    private val appContext: Context = context.applicationContext
    private val dir: File = File(appContext.filesDir, "downloads").apply { mkdirs() }
    private val prefs = appContext
        .getSharedPreferences("walkman-downloads", Context.MODE_PRIVATE)

    private fun index(): JSONObject =
        runCatching { JSONObject(prefs.getString("index", "{}") ?: "{}") }.getOrDefault(JSONObject())

    private fun saveIndex(index: JSONObject) {
        prefs.edit().putString("index", index.toString()).apply()
    }

    fun fileFor(videoId: String): File? {
        val name = fileNameOf(index().opt(videoId))
        if (name.isEmpty()) return null
        val file = File(dir, name)
        return file.takeIf { it.exists() && it.length() > 0 }
    }

    fun isDownloaded(videoId: String): Boolean = fileFor(videoId) != null

    /** The saved metadata (title, artist, album, duration) for a downloaded track, if any. */
    fun trackFor(videoId: String): Track? {
        val entry = index().optJSONObject(videoId) ?: return null
        if (fileFor(videoId) == null) return null
        return Track(
            id = videoId,
            title = entry.optString("title").ifEmpty { videoId },
            artists = entry.optString("artist").takeIf { it.isNotBlank() }
                ?.let { listOf(Link(it)) } ?: emptyList(),
            album = entry.optString("album").takeIf { it.isNotBlank() }?.let { Link(it) },
            durationSec = entry.optInt("duration").takeIf { it > 0 },
            thumbs = entry.optString("thumb").takeIf { it.isNotBlank() }
                ?.let { listOf(Thumb(it)) } ?: emptyList()
        )
    }

    /** Every downloaded track, newest download last. */
    fun allTracks(): List<Track> {
        val out = mutableListOf<Track>()
        val keys = index().keys()
        while (keys.hasNext()) {
            val id = keys.next()
            trackFor(id)?.let { out += it }
        }
        return out
    }

    private fun fileNameOf(value: Any?): String = when (value) {
        null -> ""
        is String -> value
        is JSONObject -> value.optString("file")
        else -> ""
    }

    /**
     * Download [track]'s best stream to disk. [onProgress] receives 0..1.
     * Returns the saved file.
     */
    fun download(track: Track, onProgress: (Float) -> Unit = {}): File {
        fileFor(track.id)?.let { return it }
        val want = if (AppServices.settings.preferOpusDownloads) Want.PLAY else Want.AAC
        val stream = resolver.resolve(track.id, want)
        val safeId = track.id.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val target = File(dir, "$safeId.${stream.extension}")
        val tmp = File(dir, "$safeId.${stream.extension}.part")
        try {
            downloadRanged(track.id, stream, tmp, onProgress)
            if (stream.sizeBytes > 0 && tmp.length() != stream.sizeBytes) {
                throw java.io.IOException("short download: ${tmp.length()} of ${stream.sizeBytes} bytes")
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        if (target.exists()) target.delete()
        tmp.renameTo(target)
        // Downloads come first: a cached streaming copy of this song is no longer
        // needed now that the downloaded file is here (ytm-rs does the same).
        runCatching { dropCachedCopy(track.id) }
        val index = index()
        val entry = JSONObject()
        entry.put("file", target.name)
        entry.put("title", track.title)
        entry.put("artist", track.artistLine)
        entry.put("album", track.album?.name ?: "")
        entry.put("duration", track.durationSec ?: 0)
        entry.put("thumb", track.thumbUrl(240) ?: "")
        index.put(track.id, entry)
        saveIndex(index)
        return target
    }

    /**
     * Plain GETs of a stream URL get reset partway through; range requests
     * (the same shape playback uses) do not. Fetch in 1 MiB ranges, retrying
     * each range a few times on its own. A 403/410 refusal moves to the
     * second googlevideo host, then to a freshly resolved same-itag URL
     * (budgeted, like playback), instead of retrying the dead URL.
     */
    private fun downloadRanged(videoId: String, stream: ResolvedStream, tmp: File, onProgress: (Float) -> Unit) {
        val total = stream.sizeBytes
        var url = stream.url
        var userAgent = stream.userAgent
        val budget = RefreshBudget()
        java.io.RandomAccessFile(tmp, "rw").use { raf ->
            if (total <= 0) {
                // Unknown size: one plain GET.
                val req = baseRequest(url, userAgent).build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw ApiException(resp.code, "download")
                    resp.body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            raf.write(buf, 0, n)
                        }
                    }
                }
                return
            }
            var start = 0L
            var fullFile = false
            while (start < total && !fullFile) {
                val end = minOf(start + CHUNK - 1, total - 1)
                val expected = end - start + 1
                var written = 0L
                var lastError: Exception? = null
                var attempt = 0
                while (attempt < 3) {
                    attempt++
                    try {
                        raf.seek(start)
                        val req = baseRequest(url, userAgent)
                            .header("Range", "bytes=$start-$end")
                            .build()
                        http.newCall(req).execute().use { resp ->
                            val ok = resp.code == 206 || (resp.code == 200 && start == 0L)
                            if (!ok) throw ApiException(resp.code, "download range")
                            val buf = ByteArray(64 * 1024)
                            resp.body.byteStream().use { input ->
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    raf.write(buf, 0, n)
                                    written += n
                                }
                            }
                        }
                        if (written < expected) {
                            throw java.io.IOException("range $start-$end gave $written of $expected bytes")
                        }
                        // A 200 answer to the first range gave the whole file.
                        if (start == 0L && written >= total) fullFile = true
                        lastError = null
                        break
                    } catch (e: Exception) {
                        lastError = e
                        written = 0L
                        if (e is ApiException && (e.status == 403 || e.status == 410)) {
                            var refreshed: ResolvedStream? = null
                            val next = StreamResolver.nextUrlOnRefusal(url, budget) {
                                refreshed = resolver.refresh(videoId, stream.itag)
                                refreshed?.url
                            }
                            if (next != null) {
                                url = next
                                refreshed?.let { userAgent = it.userAgent }
                                attempt-- // recovery does not spend a retry
                                continue
                            }
                        }
                        if (attempt < 3) Thread.sleep(500L * attempt)
                    }
                }
                lastError?.let { throw it }
                start = if (fullFile) total else end + 1
                onProgress((start.toFloat() / total).coerceIn(0f, 1f))
            }
        }
    }

    private fun dropCachedCopy(videoId: String) {
        if (!AppServices.settings.audioCache) return
        AudioCache.get(appContext).remove(videoId)
    }

    private fun baseRequest(url: String, userAgent: String = StreamResolver.VISIONOS_UA) = Request.Builder()
        .url(url)
        .header("User-Agent", userAgent)
        .header("Referer", "https://www.youtube.com/")
        .get()

    fun delete(videoId: String) {
        fileFor(videoId)?.delete()
        val index = index()
        index.remove(videoId)
        saveIndex(index)
    }
}
