package com.example.walkman.playback

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.example.walkman.data.RefreshBudget
import com.example.walkman.data.ResolvedStream
import com.example.walkman.data.StreamResolver
import java.util.Collections

/**
 * Routes catalog tracks (`walkman://stream/<videoId>`) through the on-disk audio
 * cache, and passes every other URI (downloaded `file://` songs, demo `https://`
 * tracks) straight through to the plain upstream data source.
 *
 * [CacheDataSource] has no per-request "bypass cache" switch, so the choice is
 * made here at [open] time: one source instance handles one load of one track.
 */
@OptIn(UnstableApi::class)
class RoutingDataSource(
    private val cached: DataSource,
    private val plain: DataSource,
    private val useCache: (Uri) -> Boolean = { it.scheme == PlaybackService.SCHEME && it.host == PlaybackService.HOST }
) : DataSource {

    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        cached.addTransferListener(transferListener)
        plain.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val picked = if (useCache(dataSpec.uri)) cached else plain
        active = picked
        return picked.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val picked = active ?: return 0
        return picked.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        active?.responseHeaders ?: Collections.emptyMap()

    override fun close() {
        val picked = active
        active = null
        picked?.close()
    }

    /** Creates a [RoutingDataSource] per load from the two upstream factories. */
    class Factory(
        private val cachedFactory: DataSource.Factory,
        private val plainFactory: DataSource.Factory,
        private val useCache: (Uri) -> Boolean = {
            it.scheme == PlaybackService.SCHEME && it.host == PlaybackService.HOST
        }
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = RoutingDataSource(
            cachedFactory.createDataSource(),
            plainFactory.createDataSource(),
            useCache
        )
    }
}

/**
 * Fetches a catalog stream (`walkman://stream/<videoId>`) directly, resolving
 * the video id on [open] and recovering from a refused or truncated fetch the
 * way ytm-rs's `stream.rs` buffer does:
 *
 * - HTTP 403/410 at open or mid-read: retry on the second googlevideo host
 *   the URL names, else on a freshly resolved URL for the same itag, at most
 *   [StreamResolver.MAX_REFRESHES] times per open.
 * - EOF before the stream's known size (the ~1 MiB cutoff): same recovery,
 *   resuming at the byte already delivered instead of ending playback.
 *
 * Each attempt is a fresh HTTP data source carrying the User-Agent of the
 * client that resolved its URL ([httpForUa]). Replaces the previous
 * ResolvingDataSource, which resolved once and let any refusal fail playback.
 */
@OptIn(UnstableApi::class)
class ResilientDataSource(
    private val httpForUa: (String) -> DataSource,
    private val resolveStream: (videoId: String) -> ResolvedStream,
    private val refreshStream: (videoId: String, itag: Int) -> ResolvedStream?,
    private val onRefused: (String) -> Unit = {}
) : DataSource {

    private var upstream: DataSource? = null
    private var listener: TransferListener? = null
    private var spec: DataSpec? = null
    private var stream: ResolvedStream? = null
    private var currentUrl: String = ""
    private var videoId: String = ""
    private var bytesRead: Long = 0
    private var budget = RefreshBudget()
    private var recoveredOpenLength: Long = C.LENGTH_UNSET.toLong()

    override fun addTransferListener(transferListener: TransferListener) {
        listener = transferListener
        upstream?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        videoId = dataSpec.uri.path?.trim('/') ?: ""
        budget = RefreshBudget()
        bytesRead = 0
        val resolved = resolveStream(videoId)
        stream = resolved
        currentUrl = resolved.url
        Log.d(TAG, "resolved $videoId itag=${resolved.itag} host=${Uri.parse(resolved.url).host}")
        var failure: Exception? = null
        while (true) {
            try {
                return openAttempt(dataSpec, resolvedForCurrent(), currentUrl)
            } catch (e: Exception) {
                if (!isRefusal(e)) throw e
                failure = e
                if (!recover(dataSpec)) break
                return recoveredOpenLength
            }
        }
        throw failure!!
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val dataSpec = spec ?: return 0
        while (true) {
            val ds = upstream ?: return 0
            try {
                val read = ds.read(buffer, offset, length)
                if (read > 0) bytesRead += read
                if (read != -1 || !isPrematureEof(dataSpec)) return read
                Log.w(TAG, "stream for $videoId ended early at $bytesRead bytes; recovering")
            } catch (e: Exception) {
                if (!isRefusal(e)) throw e
                Log.w(TAG, "stream for $videoId refused ($e); recovering at $bytesRead bytes")
            }
            if (!recover(dataSpec)) return -1
        }
    }

    override fun getUri(): Uri? = upstream?.uri ?: spec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        upstream?.responseHeaders ?: Collections.emptyMap()

    override fun close() {
        runCatching { upstream?.close() }
        upstream = null
    }

    private fun resolvedForCurrent(): ResolvedStream = stream ?: throw IllegalStateException("not opened")

    /** Opens a fresh upstream at the URL for [target] at the current read position. */
    private fun openAttempt(dataSpec: DataSpec, target: ResolvedStream, url: String): Long {
        val ds = httpForUa(target.userAgent)
        listener?.let { ds.addTransferListener(it) }
        val remaining: Long = if (dataSpec.length == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong() else dataSpec.length - bytesRead
        val attempt = dataSpec.buildUpon()
            .setUri(Uri.parse(url))
            .setPosition(dataSpec.position + bytesRead)
            .setLength(remaining)
            .build()
        upstream = ds
        return ds.open(attempt)
    }

    /**
     * Moves to the next URL after a refusal: second googlevideo host first,
     * else a fresh same-itag resolve within budget. Reopens upstream at the
     * current position. False when there is nowhere left to go.
     */
    private fun recover(dataSpec: DataSpec): Boolean {
        val current = resolvedForCurrent()
        var refreshed: ResolvedStream? = null
        val nextUrl = StreamResolver.nextUrlOnRefusal(currentUrl, budget) {
            refreshed = refreshStream(videoId, current.itag)
            refreshed?.url
        }
        if (nextUrl == null) {
            // Fresh URLs were refused too (the ~1 MiB PO-token wall): tell the
            // service so it can reopen this song as HLS segments instead.
            onRefused(videoId)
            return false
        }
        val target = refreshed ?: current
        runCatching { upstream?.close() }
        upstream = null
        currentUrl = nextUrl
        stream = target
        return try {
            recoveredOpenLength = openAttempt(dataSpec, target, nextUrl)
            true
        } catch (e: Exception) {
            if (isRefusal(e)) recover(dataSpec) else throw e
        }
    }

    private fun isPrematureEof(dataSpec: DataSpec): Boolean {
        val size = stream?.sizeBytes?.takeIf { it > 0 } ?: return false
        val expectedEnd = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.position + dataSpec.length else size
        return dataSpec.position + bytesRead < expectedEnd
    }

    private fun isRefusal(e: Throwable?): Boolean {
        var t = e
        while (t != null) {
            if (t is HttpDataSource.InvalidResponseCodeException &&
                (t.responseCode == 403 || t.responseCode == 410)
            ) return true
            t = t.cause
        }
        return false
    }

    /** Creates a [ResilientDataSource] per load. */
    class Factory(
        private val httpForUa: (String) -> DataSource,
        private val resolveStream: (videoId: String) -> ResolvedStream,
        private val refreshStream: (videoId: String, itag: Int) -> ResolvedStream?,
        private val onRefused: (String) -> Unit = {}
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ResilientDataSource(httpForUa, resolveStream, refreshStream, onRefused)
    }

    companion object {
        private const val TAG = "ResilientDataSource"
    }
}
