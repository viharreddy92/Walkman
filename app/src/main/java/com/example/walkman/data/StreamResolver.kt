package com.example.walkman.data

import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The player's `playabilityStatus` when a video will not play. */
class RefusedException(val status: String, val reason: String) :
    IOException("$status: $reason")

/** Which audio a stream is picked for. */
enum class Want {
    /** Best available: Opus (itag 251) when present, else AAC. */
    PLAY,
    /** AAC only (itag 140/139). */
    AAC,
    /** Opus only (itag 251). */
    OPUS;

    companion object {
        /** What the playback quality setting asks for. */
        fun fromHighQuality(highQuality: Boolean): Want = if (highQuality) PLAY else AAC
    }
}

/** A resolved, directly playable audio stream. */
data class ResolvedStream(
    val url: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val opus: Boolean,
    val itag: Int,
    val bitrateBps: Long?,
    val loudnessDb: Float?,
    /** Unix seconds after which the URL stops working. */
    val expiresAtSec: Long?,
    /** User-Agent of the client that resolved this URL; fetch with the same one. */
    val userAgent: String = StreamResolver.VISIONOS_UA
) {
    val extension: String get() = if (opus) "webm" else "m4a"
}

/**
 * The itag 234 AAC audio as an HLS media playlist: the fallback for when
 * progressive file URLs are refused past ~1 MiB without a PO token. Segment
 * URLs are not gated that way. [userAgent] is the resolving client's, for
 * fetching the playlist and its segments.
 */
data class ResolvedHls(
    val mediaPlaylistUrl: String,
    val durationMs: Long,
    val userAgent: String = StreamResolver.VISIONOS_UA
)

/**
 * How many fresh-URL refreshes one fetch may make before giving up
 * (ytm-rs `MAX_REFRESHES` in `stream.rs`).
 */
class RefreshBudget(val maxRefreshes: Int = StreamResolver.MAX_REFRESHES) {
    var used: Int = 0
        private set

    fun tryConsume(): Boolean = if (used < maxRefreshes) { used++; true } else false
}

/**
 * Resolves a video id to a playable audio URL with the plain (unciphered)
 * InnerTube player clients: visionOS first, iOS Producer as the fallback for
 * songs visionOS refuses (Made for Kids). Results are cached until the URL's
 * own expiry.
 */
class StreamResolver(
    private val api: InnerTubeClient,
    private val http: OkHttpClient = api.http
) {
    private data class CacheEntry(val stream: ResolvedStream, val cachedAtMs: Long)

    private val cache = mutableMapOf<String, CacheEntry>()
    private val lastVisionAttemptMs = mutableMapOf<String, Long>()

    @Synchronized
    fun resolve(videoId: String, want: Want = Want.PLAY): ResolvedStream {
        val now = System.currentTimeMillis()
        val altKey = "$videoId#alt"
        // A resolve asked again almost immediately means the last URL was
        // refused by its googlevideo host (403/reset at fetch time, which the
        // playability check cannot see). Switch to the independent iOS
        // Producer client for its differently-signed URLs.
        val recentVision = (now - (lastVisionAttemptMs[videoId] ?: 0L)) in 0 until MIN_REUSE_MS
        if (recentVision) {
            cache[altKey]?.let { entry ->
                if (isUsable(entry, now)) return entry.stream
                cache.remove(altKey)
            }
            Log.i(TAG, "visionOS stream for $videoId rejected at fetch; trying iOS Producer")
            val alt = pickAudio(playerCall(videoId, IOS_PRODUCER), videoId, Want.AAC, IOS_PRODUCER_UA)
            cache[altKey] = CacheEntry(alt, now)
            return alt
        }
        cache[videoId]?.let { entry ->
            if (isUsable(entry, now)) return entry.stream
            cache.remove(videoId)
        }
        lastVisionAttemptMs[videoId] = now
        val stream = try {
            visionPick(videoId, want)
        } catch (e: RefusedException) {
            Log.i(TAG, "visionOS refused $videoId (${e.status}); trying iOS Producer")
            pickAudio(playerCall(videoId, IOS_PRODUCER), videoId, Want.AAC, IOS_PRODUCER_UA)
        }
        cache[videoId] = CacheEntry(stream, System.currentTimeMillis())
        return stream
    }

    /**
     * visionOS pick, retrying once with a fresh visitorData on a non-refusal
     * failure: a stale or flagged visitor id is the usual cause (ytm-rs
     * `visionos_stream` does the same). A refusal still propagates so the
     * caller can fall back to iOS Producer.
     */
    private fun visionPick(videoId: String, want: Want): ResolvedStream {
        return try {
            pickAudio(playerCall(videoId, VISIONOS), videoId, want, VISIONOS_UA)
        } catch (e: RefusedException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "visionOS player for $videoId failed ($e); retrying with fresh visitorData")
            pickAudio(playerCall(videoId, VISIONOS, freshVisitor = true), videoId, want, VISIONOS_UA)
        }
    }

    /**
     * A freshly resolved URL for the same audio format ([itag]) as [stream],
     * bypassing the caches, for resuming a fetch googlevideo refused (403)
     * partway through. Null when neither client will give that itag: the
     * caller must not splice a different codec into a half-fetched file.
     */
    @Synchronized
    fun refresh(videoId: String, itag: Int): ResolvedStream? {
        try {
            streamAtItag(playerCall(videoId, VISIONOS), itag, VISIONOS_UA)?.let { return it }
        } catch (e: RefusedException) {
            Log.i(TAG, "refresh: visionOS refused $videoId (${e.status}); trying iOS Producer")
        } catch (e: Exception) {
            Log.i(TAG, "refresh: visionOS failed for $videoId ($e); trying iOS Producer")
        }
        return try {
            streamAtItag(playerCall(videoId, IOS_PRODUCER), itag, IOS_PRODUCER_UA)
        } catch (e: Exception) {
            Log.i(TAG, "refresh: iOS Producer failed for $videoId ($e)")
            null
        }
    }

    /**
     * The itag 234 AAC audio of [videoId] as an HLS media playlist, from the
     * same visionOS player response that names the file URLs. This is the
     * fallback for when those file URLs are refused past ~1 MiB: segment
     * requests are not gated the way ranges on the file are. iOS Producer is
     * the fallback when visionOS will not give a manifest.
     */
    @Synchronized
    fun hlsMediaPlaylist(videoId: String): ResolvedHls {
        try {
            return hlsFrom(videoId, VISIONOS, VISIONOS_UA)
        } catch (e: Exception) {
            Log.i(TAG, "visionOS HLS for $videoId failed ($e); trying iOS Producer")
            return hlsFrom(videoId, IOS_PRODUCER, IOS_PRODUCER_UA)
        }
    }

    private fun hlsFrom(videoId: String, client: PlayerClient, ua: String): ResolvedHls {
        val resp = playerCall(videoId, client)
        val masterUrl = YtmParser.str(resp, "streamingData", "hlsManifestUrl")
            ?: throw IOException("no HLS manifest in ${client.name} player response for $videoId")
        val formats = YtmParser.arr(resp, "streamingData", "adaptiveFormats")
        val aac = audioFormat(formats, 140)
        val trackId = aac?.getAsJsonObject("audioTrack")?.get("id")?.asString
        val master = http.newCall(
            Request.Builder().url(masterUrl).header("User-Agent", ua).build()
        ).execute().use { resp2 ->
            val text = resp2.body.string()
            if (!resp2.isSuccessful) throw ApiException(resp2.code, "hls master")
            text
        }
        val mediaUrl = hlsAudioMediaUrl(master, masterUrl, trackId)
            ?: throw IOException("no AAC audio (234) in HLS manifest for $videoId")
        val durationMs = aac?.get("approxDurationMs")?.asString?.toLongOrNull() ?: 0L
        Log.i(TAG, "${client.name} HLS media playlist for $videoId")
        return ResolvedHls(mediaUrl, durationMs, ua)
    }

    private fun isUsable(entry: CacheEntry, nowMs: Long): Boolean {
        val expires = entry.stream.expiresAtSec
        val stillValid = expires == null || nowMs / 1000 < expires - 300
        return stillValid && nowMs - entry.cachedAtMs < CACHE_MS
    }

    private fun playerCall(videoId: String, client: PlayerClient, freshVisitor: Boolean = false): JsonObject {
        val visitor = if (freshVisitor) api.ensureIdentity(forceFresh = true).visitorData else api.visitorData()
        val clientObj = JsonObject()
        clientObj.addProperty("clientName", client.name)
        clientObj.addProperty("clientVersion", client.version)
        clientObj.addProperty("deviceMake", "Apple")
        clientObj.addProperty("deviceModel", client.model)
        clientObj.addProperty("userAgent", client.ua)
        clientObj.addProperty("osName", client.os)
        clientObj.addProperty("osVersion", client.osVersion)
        clientObj.addProperty("hl", "en")
        clientObj.addProperty("gl", "US")
        clientObj.addProperty("visitorData", visitor)
        val context = JsonObject(); context.add("client", clientObj)
        val body = JsonObject()
        body.add("context", context)
        body.addProperty("videoId", videoId)
        body.addProperty("contentCheckOk", true)
        body.addProperty("racyCheckOk", true)

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", client.ua)
            .header("X-YouTube-Client-Name", client.id)
            .header("X-YouTube-Client-Version", client.version)
            .header("X-Goog-Visitor-Id", visitor)
            .header("Origin", "https://www.youtube.com")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body.string() ?: throw IOException("empty player response")
            if (!resp.isSuccessful) throw ApiException(resp.code, "player")
            val json = JsonParser.parseString(text).asJsonObject
            val status = YtmParser.str(json, "playabilityStatus", "status")
            if (status != "OK") {
                throw RefusedException(
                    status ?: "UNPLAYABLE",
                    YtmParser.str(json, "playabilityStatus", "reason") ?: "no reason given"
                )
            }
            return json
        }
    }

    companion object {
        private const val TAG = "StreamResolver"
        private val CACHE_MS = TimeUnit.HOURS.toMillis(3)
        private val MIN_REUSE_MS = TimeUnit.SECONDS.toMillis(15)

        const val VISIONOS_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        const val IOS_PRODUCER_UA = "com.google.ios.youtubeproducer/0.147.945 " +
            "(iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"

        private data class PlayerClient(
            val name: String, val id: String, val version: String,
            val ua: String, val model: String, val os: String, val osVersion: String
        )

        private val VISIONOS = PlayerClient(
            "VISIONOS", "101", "1.02", VISIONOS_UA, "RealityDevice17,1", "visionOS", "26.5.23O471"
        )
        private val IOS_PRODUCER = PlayerClient(
            "IOS_PRODUCER", "92", "0.147.945", IOS_PRODUCER_UA, "iPhone16,2", "iPhone", "18.3.2.22D82"
        )

        fun pickAudio(
            resp: JsonObject,
            videoId: String,
            want: Want,
            userAgent: String = VISIONOS_UA
        ): ResolvedStream {
            val formats = YtmParser.arr(resp, "streamingData", "adaptiveFormats")
            val itags = if (want == Want.AAC) listOf(140, 139) else listOf(251, 140, 139)
            for (itag in itags) {
                val format = audioFormat(formats, itag.toLong()) ?: continue
                buildStream(resp, format, itag, userAgent)?.let { return it }
            }
            throw IOException("no audio stream in player response for $videoId")
        }

        /** The stream at exactly [itag] in this response, or null when absent/unusable. */
        fun streamAtItag(resp: JsonObject, itag: Int, userAgent: String = VISIONOS_UA): ResolvedStream? {
            val formats = YtmParser.arr(resp, "streamingData", "adaptiveFormats")
            val format = audioFormat(formats, itag.toLong()) ?: return null
            return buildStream(resp, format, itag, userAgent)
        }

        private fun buildStream(resp: JsonObject, format: JsonObject, itag: Int, userAgent: String): ResolvedStream? {
            val url = format.get("url")?.asString ?: return null
            val size = format.get("contentLength")?.asString?.toLongOrNull() ?: return null
            return ResolvedStream(
                url = url,
                sizeBytes = size,
                durationMs = format.get("approxDurationMs")?.asString?.toLongOrNull() ?: 0L,
                opus = itag == 251,
                itag = itag,
                bitrateBps = bitrateOf(format),
                loudnessDb = loudnessOf(resp, format),
                expiresAtSec = expireOf(url),
                userAgent = userAgent
            )
        }

        /**
         * The same googlevideo URL on the second host YouTube names for it
         * (ytm-rs `stream::second_host`): `mn` lists the host's cluster and a
         * second one, `fvip` which server of that second one. Null for any
         * other URL, and for one already on the second host.
         */
        fun secondHost(url: String): String? {
            val host = url.substringAfter("://", "").substringBefore('/').substringBefore(':').substringBefore('?')
            if (host.isEmpty() || !host.endsWith(".googlevideo.com")) return null
            fun param(name: String): String? {
                val query = url.substringAfter('?', "")
                for (pair in query.split('&')) {
                    if (pair.startsWith("$name=")) return pair.substringAfter('=')
                }
                val parts = url.substringBefore('?').split('/')
                val idx = parts.indexOf(name)
                return if (idx >= 0 && idx + 1 < parts.size) parts[idx + 1] else null
            }
            val mn = param("mn")?.replace("%2C", ",")?.replace("%2c", ",") ?: return null
            val cluster = mn.split(',').getOrNull(1) ?: return null
            val server = param("fvip") ?: return null
            if (!cluster.startsWith("sn-") || cluster.isEmpty() ||
                !cluster.all { it.isLetterOrDigit() || it == '-' } ||
                server.isEmpty() || !server.all { it.isDigit() }
            ) return null
            val next = "rr$server---$cluster.googlevideo.com"
            if (next == host) return null
            val at = url.indexOf("//$host")
            if (at < 0) return null
            return url.substring(0, at + 2) + next + url.substring(at + 2 + host.length)
        }

        const val MAX_REFRESHES = 2

        /**
         * Where a refused fetch goes next: the second googlevideo host when
         * the URL names one (free, no budget spent), else a freshly resolved
         * URL while [budget] lasts, else null (give up).
         */
        fun nextUrlOnRefusal(currentUrl: String, budget: RefreshBudget, refreshed: () -> String?): String? {
            secondHost(currentUrl)?.let { return it }
            if (!budget.tryConsume()) return null
            return refreshed()
        }

        /**
         * The media playlist URL of the itag 234 AAC audio rendition in an HLS
         * master playlist: the `#EXT-X-MEDIA` line with `TYPE=AUDIO` and
         * `GROUP-ID="234"`, preferring the rendition whose
         * `YT-EXT-AUDIO-CONTENT-ID` matches [trackId] (the 140 format's audio
         * track, so dubs keep the original language). Relative URIs resolve
         * against [masterUrl]. Null when the manifest has no 234 rendition.
         */
        fun hlsAudioMediaUrl(masterText: String, masterUrl: String, trackId: String?): String? {
            fun uriOf(line: String): String? {
                val at = line.indexOf("URI=\"")
                if (at < 0) return null
                val end = line.indexOf('"', at + 5)
                return if (end > at + 5) line.substring(at + 5, end) else null
            }
            val renditions = masterText.lineSequence()
                .filter { it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO") && it.contains("GROUP-ID=\"234\"") }
                .mapNotNull { line -> uriOf(line)?.let { it to line } }
                .toList()
            val line = trackId?.let { id ->
                renditions.firstOrNull { (_, l) -> l.contains("YT-EXT-AUDIO-CONTENT-ID=\"$id\"") }
            } ?: renditions.firstOrNull() ?: return null
            return resolveAgainst(line.first, masterUrl)
        }

        private fun resolveAgainst(uri: String, base: String): String {
            if (uri.contains("://")) return uri
            val schemeHost = base.substringBefore("://").let { scheme ->
                scheme + "://" + base.substringAfter("://").substringBefore('/')
            }
            if (uri.startsWith("/")) return schemeHost + uri
            val dir = base.substringBeforeLast('/', schemeHost)
            return "$dir/$uri"
        }

        fun bitrateOf(format: JsonObject): Long? =
            (format.get("averageBitrate")?.asLong ?: format.get("bitrate")?.asLong)
                ?.takeIf { it > 0 }

        fun loudnessOf(resp: JsonObject, format: JsonObject): Float? {
            format.get("loudnessDb")?.asFloat?.let { return it }
            val audio = YtmParser.obj(resp, "playerConfig", "audioConfig") ?: return null
            val track = audio.get("trackAbsoluteLoudnessLkfs")?.asDouble
                ?: audio.get("perceptualLoudnessDb")?.asDouble ?: return null
            val target = audio.get("loudnessTargetLkfs")?.asDouble ?: -14.0
            return (track - target).toFloat()
        }

        fun expireOf(url: String): Long? {
            val query = url.substringAfter('?', "")
            for (pair in query.split('&')) {
                if (pair.startsWith("expire=")) return pair.substringAfter('=').toLongOrNull()
            }
            return null
        }

        /**
         * The format for [itag] in the video's original language: dubbed tracks
         * list first, so prefer the one tagged original, then the default.
         */
        fun audioFormat(formats: JsonArray, itag: Long): JsonObject? {
            val same = formats.mapNotNull { it as? JsonObject }
                .filter { it.get("itag")?.asLong == itag }
            if (same.isEmpty()) return null
            same.firstOrNull { f -> f.get("xtags")?.asString?.let { isOriginalTag(it) } == true }?.let { return it }
            same.firstOrNull { f ->
                f.getAsJsonObject("audioTrack")?.get("audioIsDefault")?.asBoolean == true
            }?.let { return it }
            return same.first()
        }

        /** `xtags` marks the original audio track with `acont=original`. */
        fun isOriginalTag(xtags: String): Boolean {
            val needle = byteArrayOf(0x05) + "acont".toByteArray(Charsets.UTF_8) +
                byteArrayOf(0x12, 0x08) + "original".toByteArray(Charsets.UTF_8)
            val decoded = try {
                java.util.Base64.getUrlDecoder().decode(xtags.trimEnd('='))
            } catch (e: Exception) {
                return false
            }
            if (decoded.size < needle.size) return false
            for (i in 0..decoded.size - needle.size) {
                var match = true
                for (j in needle.indices) if (decoded[i + j] != needle[j]) { match = false; break }
                if (match) return true
            }
            return false
        }
    }
}
