package com.example.walkman.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.gson.JsonObject
import java.util.concurrent.Executors

enum class SearchFilter(val params: String) {
    SONGS("EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D"),
    ALBUMS("EgWKAQIYAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D"),
    ARTISTS("EgWKAQIgAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D"),
    PLAYLISTS("EgeKAQQoADgBahIQAxAEEAkQDhAKEAUQERAQEBU%3D"),
    /** Playlists made by YouTube Music's listeners (ytm-rs: `Filter::Community`). */
    COMMUNITY("EgeKAQQoAEABahIQAxAEEAkQDhAKEAUQERAQEBU%3D")
}

/**
 * The app's data facade over the InnerTube client and parser. Calls block on
 * a background thread; results arrive on the main thread through callbacks.
 */
class YtmRepository(
    private val api: InnerTubeClient,
    val resolver: StreamResolver,
    val lyricsRepo: LyricsRepository,
    val downloads: DownloadsRepository
) {
    private val io = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())

    val signedIn: Boolean get() = api.signedIn

    fun <T> async(block: () -> T, callback: (T?, Throwable?) -> Unit) {
        io.execute {
            val value = runCatching(block)
            main.post {
                value.fold(
                    onSuccess = { callback(it, null) },
                    onFailure = { callback(null, it) }
                )
            }
        }
    }

    private fun browse(body: JsonObject, auth: Boolean): JsonObject {
        // Once per process, check the stored session is still recognised and
        // pick up the account's visitor id / account slot before asking signed in.
        if (auth) api.ensureSessionValidated()
        return api.call("browse", body, auth)
    }

    /**
     * The home feed: shelves, mood chips and the next page's token. [params] opens a
     * mood chip's feed instead of the default one (null for the default feed).
     */
    fun home(params: String? = null, callback: (HomePage?, Throwable?) -> Unit) = async({
        val body = JsonObject(); body.addProperty("browseId", "FEmusic_home")
        if (!params.isNullOrBlank()) body.addProperty("params", params)
        val root = browse(body, auth = signedIn)
        YtmParser.parseHomePage(root)
    }, callback)

    /** The next page of home shelves after [continuation]. */
    fun homeMore(continuation: String, callback: (HomePage?, Throwable?) -> Unit) = async({
        val body = JsonObject(); body.addProperty("continuation", continuation)
        YtmParser.parseHomePage(browse(body, auth = signedIn))
    }, callback)

    fun searchSongs(query: String, callback: (List<Track>?, Throwable?) -> Unit) = async({
        val body = JsonObject()
        body.addProperty("query", query)
        body.addProperty("params", SearchFilter.SONGS.params)
        YtmParser.parseSearchTracks(api.call("search", body, auth = signedIn))
    }, callback)

    fun searchCards(query: String, filter: SearchFilter, callback: (List<Card>?, Throwable?) -> Unit) =
        async({
            val body = JsonObject()
            body.addProperty("query", query)
            body.addProperty("params", filter.params)
            YtmParser.parseSearchCards(api.call("search", body, auth = signedIn))
        }, callback)

    /**
     * An album or playlist page. Signed in when a session exists: YouTube answers an
     * anonymous request for one of your own playlists with an empty page (no tracks,
     * no title), while a signed-in request returns the playlist's songs.
     */
    fun collection(id: String, callback: (CollectionPage?, Throwable?) -> Unit) = async({
        val body = JsonObject(); body.addProperty("browseId", id)
        YtmParser.parseCollection(browse(body, auth = signedIn), id)
    }, callback)

    fun artist(id: String, callback: (CollectionPage?, Throwable?) -> Unit) = async({
        val body = JsonObject(); body.addProperty("browseId", id)
        YtmParser.parseArtist(browse(body, auth = signedIn), id)
    }, callback)

    /** Song radio seeded from [videoId] (autoplay), up to [limit] tracks. */
    fun radio(videoId: String, limit: Int = 25, callback: (List<Track>?, Throwable?) -> Unit) =
        async({
            val body = JsonObject()
            body.addProperty("playlistId", "RDAMVM$videoId")
            body.addProperty("params", "wAEB8gECeAE%3D")
            body.addProperty("enablePersistentPlaylistPanel", true)
            body.addProperty("isAudioOnly", true)
            body.addProperty("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
            val (tracks, _) = YtmParser.parsePanel(api.call("next", body, auth = signedIn))
            tracks.filter { it.id != videoId }.take(limit)
        }, callback)

    fun lyrics(track: Track, callback: (Lyrics?, Throwable?) -> Unit) =
        async({ lyricsRepo.lyricsFor(track) }, callback)

    fun download(track: Track, onProgress: (Float) -> Unit, callback: (java.io.File?, Throwable?) -> Unit) {
        io.execute {
            // Progress arrives on the IO thread; callers touch views, so hop to main.
            val mainProgress: (Float) -> Unit = { p -> main.post { onProgress(p) } }
            val result = runCatching { downloads.download(track, mainProgress) }
            result.onFailure {
                android.util.Log.e("WalkmanDownload", "download failed for ${track.id}: $it")
            }
            main.post {
                result.fold(
                    onSuccess = { callback(it, null) },
                    onFailure = { callback(null, it) }
                )
            }
        }
    }
}

/** Process-wide service holder, initialized from any entry point. */
object AppServices {
    lateinit var store: SessionStore
        private set
    lateinit var api: InnerTubeClient
        private set
    lateinit var repository: YtmRepository
        private set
    lateinit var settings: SettingsStore
        private set

    @Synchronized
    fun init(context: Context) {
        if (::repository.isInitialized) return
        val ctx = context.applicationContext
        settings = SettingsStore(ctx)
        store = SessionStore(ctx)
        api = InnerTubeClient(store, settings)
        val resolver = StreamResolver(api)
        repository = YtmRepository(
            api = api,
            resolver = resolver,
            lyricsRepo = LyricsRepository(api, settings = settings),
            downloads = DownloadsRepository(ctx, resolver)
        )
    }
}

/** The queue the player screens show, shared between activities. */
object QueueStore {
    var tracks: List<Track> = emptyList()
        private set
    var index: Int = 0
        private set

    fun set(tracks: List<Track>, index: Int) {
        this.tracks = tracks
        this.index = if (tracks.isEmpty()) 0 else index.coerceIn(0, tracks.size - 1)
    }

    fun trackAt(i: Int): Track? = tracks.getOrNull(i)
    fun current(): Track? = trackAt(index)
    fun syncIndex(i: Int) { if (i in tracks.indices) index = i }

    fun appendTracks(newTracks: List<Track>) {
        val known = tracks.map { it.id }.toSet()
        set(tracks + newTracks.filter { it.id !in known }, index)
    }

    fun insertAt(position: Int, track: Track) {
        val at = position.coerceIn(0, tracks.size)
        val copy = tracks.toMutableList()
        copy.add(at, track)
        set(copy, index)
    }
}
