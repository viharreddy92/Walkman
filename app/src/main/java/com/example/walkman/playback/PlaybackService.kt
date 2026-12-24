package com.example.walkman.playback

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.walkman.data.AppServices
import com.example.walkman.data.AudioCache
import com.example.walkman.data.StreamResolver
import com.example.walkman.data.Want
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Background playback: a Media3 session service over ExoPlayer.
 *
 * Catalog tracks enter the playlist as `walkman://stream/<videoId>` items.
 * The data source chain is:
 *
 *   RoutingDataSource
 *     - walkman://stream/<videoId> -> CacheDataSource (keeps played songs on disk,
 *       keyed by video id) -> ResilientDataSource (resolve on open, recover
 *       from 403/truncation) -> DefaultHttpDataSource
 *     - any other URI (downloaded `file://` songs, demo `https://` tracks) ->
 *       DefaultDataSource (FileDataSource for local files, HTTP for the rest)
 *
 * [ResilientDataSource] resolves each track to its stream URL only when it
 * actually plays, so skips never pay to resolve songs that are never heard.
 * [CacheDataSource] serves a previously played song from disk (even offline)
 * without resolving or hitting the network, and writes streams to disk as they
 * play. Played songs kept are capped by count (see [AudioCache.MAX_SONGS]),
 * least recently played evicted first. The cache is bypassed when the
 * "Keep played songs on disk" setting is off; that setting applies from the
 * next playback service start.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private var settingsListener: (() -> Unit)? = null

    // HLS fallback state: once file streams are refused past ~1 MiB here, the
    // rest of the session plays catalog tracks as HLS segments (see
    // HlsFallbackPolicy). Resolution runs on this single thread; player
    // mutations are posted back to the main thread.
    private val hlsPolicy = HlsFallbackPolicy()
    private val hlsExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        AppServices.init(this)

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(StreamResolver.VISIONOS_UA)
            .setDefaultRequestProperties(
                mapOf(
                    "Referer" to "https://www.youtube.com/",
                    "Origin" to "https://www.youtube.com"
                )
            )
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(60_000)

        // Resolves on open and recovers from refused/truncated fetches (second
        // googlevideo host, then a fresh same-itag URL), fetching each attempt
        // with the resolving client's User-Agent. See ResilientDataSource.
        val resolvingFactory = ResilientDataSource.Factory(
            httpForUa = { ua ->
                DefaultHttpDataSource.Factory()
                    .setUserAgent(ua)
                    .setDefaultRequestProperties(
                        mapOf(
                            "Referer" to "https://www.youtube.com/",
                            "Origin" to "https://www.youtube.com"
                        )
                    )
                    .setConnectTimeoutMs(15_000)
                    .setReadTimeoutMs(60_000)
                    .createDataSource()
            },
            resolveStream = { videoId ->
                val want = Want.fromHighQuality(AppServices.settings.highQualityAudio)
                AppServices.repository.resolver.resolve(videoId, want)
            },
            refreshStream = { videoId, itag ->
                AppServices.repository.resolver.refresh(videoId, itag)
            },
            onRefused = { videoId -> onStreamRefused(videoId) }
        )

        // Non-catalog URIs: local downloaded files (file://), demo tracks (https://).
        val plainFactory = DefaultDataSource.Factory(this, httpFactory)

        val cacheKeyFactory = CacheKeyFactory { dataSpec ->
            val uri = dataSpec.uri
            if (uri.scheme == SCHEME && uri.host == HOST) {
                uri.path?.trim('/') ?: uri.toString()
            } else {
                dataSpec.key ?: uri.toString()
            }
        }

        val dataSourceFactory = if (AppServices.settings.audioCache) {
            val ac = AudioCache.get(this)
            ac.cacheEvictor.maxSongs = AppServices.settings.audioCacheSongs
            ac.cacheEvictor.evictDownToCap()
            val cachedFactory = CacheDataSource.Factory()
                .setCache(ac.cache)
                .setCacheKeyFactory(cacheKeyFactory)
                .setUpstreamDataSourceFactory(resolvingFactory)
                // Keep playing if the cache has a hiccup: fall back to the network.
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            RoutingDataSource.Factory(cachedFactory, plainFactory)
        } else {
            // Cache off: catalog tracks still go through the resolver, just not kept.
            RoutingDataSource.Factory(resolvingFactory, plainFactory)
        }

        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this).setDataSourceFactory(dataSourceFactory)
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setSkipSilenceEnabled(AppServices.settings.skipSilence)
            .build()
        exo.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Log.e(
                    "WalkmanPlayback",
                    "playback error for ${exo.currentMediaItem?.mediaId}: ${error.message}",
                    error.cause
                )
                // A catalog file stream that died here (e.g. refused past
                // ~1 MiB) reopens as HLS at the same position, once.
                exo.currentMediaItem?.let { streamVideoId(it) }?.let { onStreamRefused(it) }
            }
        })
        applySettings(exo)
        player = exo
        settingsListener = { applySettings(exo) }
        AppServices.settings.addListener(settingsListener!!)
        session = MediaSession.Builder(this, exo)
            .setCallback(hlsCallback)
            .build()
    }

    /**
     * Once file streams are refused here, playlist items added later open
     * straight as HLS instead of being refused again after a minute.
     */
    private val hlsCallback = object : MediaSession.Callback {
        override fun onAddMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            if (!hlsPolicy.hlsOnly) return Futures.immediateFuture(mediaItems)
            val future = SettableFuture.create<MutableList<MediaItem>>()
            hlsExecutor.execute {
                val out = mediaItems.map { item ->
                    val videoId = streamVideoId(item)
                    if (videoId == null || !hlsPolicy.shouldTransformToHls(isStreamItem = true)) {
                        item
                    } else {
                        hlsItem(item, videoId) ?: item
                    }
                }.toMutableList()
                future.set(out)
            }
            return future
        }
    }

    /** The catalog video id of a `walkman://stream/<id>` item, else null. */
    private fun streamVideoId(item: MediaItem): String? {
        val uri = item.localConfiguration?.uri ?: return null
        if (uri.scheme != SCHEME || uri.host != HOST) return null
        return uri.path?.trim('/')?.takeIf { it.isNotEmpty() }
    }

    /** [item] as its HLS audio playlist, or null when no manifest resolves. */
    private fun hlsItem(item: MediaItem, videoId: String): MediaItem? {
        val hls = try {
            AppServices.repository.resolver.hlsMediaPlaylist(videoId)
        } catch (e: Exception) {
            Log.w(TAG, "HLS resolve for $videoId failed: $e")
            return null
        }
        return item.buildUpon()
            .setUri(hls.mediaPlaylistUrl)
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .build()
    }

    /**
     * A file stream was refused even after fresh URLs: latch HLS for the
     * session and reopen this song as HLS where it stopped. Runs on the
     * loader thread (data source) or main thread (player error); the policy
     * makes it happen at most once per video.
     */
    private fun onStreamRefused(videoId: String) {
        if (!hlsPolicy.onFileRefused(videoId)) return
        Log.w(TAG, "file stream for $videoId refused; reopening as HLS")
        mainHandler.post { scheduleHlsReopen(videoId) }
    }

    private fun scheduleHlsReopen(videoId: String) {
        val p = player ?: return
        val index = (0 until p.mediaItemCount)
            .firstOrNull { streamVideoId(p.getMediaItemAt(it)) == videoId } ?: return
        val original = p.getMediaItemAt(index)
        val position = if (index == p.currentMediaItemIndex) p.currentPosition else 0L
        val wasCurrent = index == p.currentMediaItemIndex
        hlsExecutor.execute {
            val hls = hlsItem(original, videoId) ?: return@execute
            mainHandler.post {
                val player2 = player ?: return@post
                if (index >= player2.mediaItemCount) return@post
                if (streamVideoId(player2.getMediaItemAt(index)) != videoId) return@post
                // A source the player can't build must never take the process down.
                runCatching { player2.replaceMediaItem(index, hls) }
                    .onFailure { Log.e(TAG, "HLS reopen for $videoId failed", it) }
                if (wasCurrent && index == player2.currentMediaItemIndex) {
                    player2.seekTo(index, position)
                    if (player2.playWhenReady) player2.play()
                }
            }
        }
    }

    /** Apply the persisted playback settings now and whenever one changes. */
    private fun applySettings(exo: ExoPlayer) {
        val s = AppServices.settings
        exo.skipSilenceEnabled = s.skipSilence
        // keepPitch: pitch stays 1.0; otherwise pitch follows speed like a record.
        val pitch = if (s.keepPitch) 1.0f else s.playbackSpeed
        exo.playbackParameters = PlaybackParameters(s.playbackSpeed, pitch)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        hlsExecutor.shutdownNow()
        settingsListener?.let { l -> AppServices.settings.removeListener(l) }
        settingsListener = null
        session?.run { player.release(); release() }
        session = null
        player = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WalkmanPlayback"
        const val SCHEME = "walkman"
        const val HOST = "stream"

        fun streamUri(videoId: String): Uri = Uri.parse("$SCHEME://$HOST/$videoId")
    }
}
