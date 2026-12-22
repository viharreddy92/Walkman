package com.example.walkman.playback

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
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
            }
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
            }
        })
        applySettings(exo)
        player = exo
        settingsListener = { applySettings(exo) }
        AppServices.settings.addListener(settingsListener!!)
        session = MediaSession.Builder(this, exo).build()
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
        settingsListener?.let { l -> AppServices.settings.removeListener(l) }
        settingsListener = null
        session?.run { player.release(); release() }
        session = null
        player = null
        super.onDestroy()
    }

    companion object {
        const val SCHEME = "walkman"
        const val HOST = "stream"

        fun streamUri(videoId: String): Uri = Uri.parse("$SCHEME://$HOST/$videoId")
    }
}
