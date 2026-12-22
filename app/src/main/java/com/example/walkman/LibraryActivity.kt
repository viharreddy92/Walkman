package com.example.walkman

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.walkman.data.AppServices
import com.example.walkman.data.Card
import com.example.walkman.data.LibraryApi
import com.example.walkman.data.QueueStore
import com.example.walkman.data.Target
import com.example.walkman.data.Track
import com.example.walkman.databinding.ActivityLibraryBinding
import com.example.walkman.playback.PlaybackService
import com.example.walkman.playback.PlayerStarter
import com.google.common.util.concurrent.MoreExecutors

/**
 * The Library tab: the signed-in account's YouTube Music library by tab, plus
 * the songs downloaded on this device (which work signed out and offline).
 *
 * Mirrors `tmp/ytm-rs`'s `LibTab` (ui/mod.rs) and `library()` page (ui/pages.rs):
 * Liked songs (Liked Music `LM`), Songs (FEmusic_liked_videos), Playlists, Albums,
 * Artists (FEmusic_library_corpus_artists), History (FEmusic_history), Uploads
 * (FEmusic_library_privately_owned_tracks) and Downloads.
 */
class LibraryActivity : AppCompatActivity() {

    enum class Tab(val labelRes: Int, val needsSignIn: Boolean = true) {
        All(R.string.tab_all),
        Playlists(R.string.tab_playlists),
        Songs(R.string.tab_songs),
        Liked(R.string.tab_liked),
        Albums(R.string.tab_albums),
        Artists(R.string.tab_artists),
        History(R.string.tab_history),
        Uploads(R.string.tab_uploads),
        Downloads(R.string.tab_downloads, needsSignIn = false)
    }

    private lateinit var binding: ActivityLibraryBinding
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingPlay: Pair<List<Track>, Int>? = null

    private val trackAdapter = TrackAdapter { index -> playTrack(index) }
    private val cardAdapter = CardAdapter { index -> openCard(index) }

    private var shownTracks: List<Track> = emptyList()
    private var shownCards: List<Card> = emptyList()
    private var tab: Tab = Tab.All
    private var loadToken = 0

    private val tabViews = mutableMapOf<Tab, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppServices.init(this)
        binding = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnRefresh.setOnClickListener { load() }
        binding.libraryList.layoutManager = LinearLayoutManager(this)
        binding.btnLibrarySignIn.setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
        }
        buildTabs()

        val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture?.addListener({
            controller = controllerFuture?.get()
            pendingPlay?.let { (tracks, index) ->
                pendingPlay = null
                PlayerStarter.playQueue(controller!!, tracks, index)
            }
        }, MoreExecutors.directExecutor())

        load()
    }

    private fun buildTabs() {
        binding.libraryTabs.removeAllViews()
        tabViews.clear()
        for (t in Tab.entries) {
            val tv = TextView(this).apply {
                text = getString(t.labelRes)
                textSize = 13f
                setPadding(dp(16), 0, dp(16), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)
                ).apply { marginEnd = dp(8) }
                gravity = android.view.Gravity.CENTER
                background = ContextCompat.getDrawable(context, R.drawable.bg_chip)
                setOnClickListener { selectTab(t) }
            }
            tabViews[t] = tv
            binding.libraryTabs.addView(tv)
        }
        refreshTabs()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun refreshTabs() {
        val amber = ContextCompat.getColor(this, R.color.walkman_chip_selected_text)
        val light = ContextCompat.getColor(this, R.color.textMain)
        for ((t, view) in tabViews) {
            view.isSelected = t == tab
            view.setTextColor(if (t == tab) amber else light)
        }
    }

    private fun selectTab(t: Tab) {
        if (t == tab) {
            load()
            return
        }
        tab = t
        refreshTabs()
        load()
    }

    private fun showEmpty(message: String, showSignIn: Boolean) {
        binding.libraryEmpty.visibility = View.VISIBLE
        binding.libraryList.visibility = View.GONE
        binding.libraryEmptyText.text = message
        binding.btnLibrarySignIn.visibility = if (showSignIn) View.VISIBLE else View.GONE
    }

    private fun showList() {
        binding.libraryEmpty.visibility = View.GONE
        binding.libraryList.visibility = View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        // Coming back from the sign-in screen: reload the tab with the new session.
        val signedInNow = AppServices.repository.signedIn
        if (signedInNow != signedInWhenLoaded) load()
    }

    private var signedInWhenLoaded = false

    private fun load() {
        val token = ++loadToken
        val signedIn = AppServices.repository.signedIn
        signedInWhenLoaded = signedIn
        binding.libraryStatus.text = ""
        if (tab.needsSignIn && !signedIn) {
            shownTracks = emptyList()
            shownCards = emptyList()
            binding.libraryList.adapter = null
            showEmpty(getString(R.string.library_empty_signed_out), showSignIn = true)
            return
        }
        showList()
        binding.libraryStatus.text = "Loading…"
        when (tab) {
            Tab.All -> loadTracks(token) { libraryAll() }
            Tab.Songs -> loadTracks(token) { LibraryApi.savedSongs(AppServices.api) }
            Tab.Liked -> loadTracks(token) { LibraryApi.likedSongs(AppServices.api) }
            Tab.History -> loadTracks(token) { LibraryApi.history(AppServices.api) }
            Tab.Uploads -> loadTracks(token) { LibraryApi.uploads(AppServices.api) }
            Tab.Downloads -> loadTracks(token) { AppServices.repository.downloads.allTracks() }
            Tab.Playlists -> loadCards(token) { LibraryApi.playlists(AppServices.api) }
            Tab.Albums -> loadCards(token) { LibraryApi.albums(AppServices.api) }
            Tab.Artists -> loadCards(token) { LibraryApi.artists(AppServices.api) }
        }
    }

    /** "All": liked songs first, then saved songs, deduplicated by video id. */
    private fun libraryAll(): List<Track> {
        val liked = runCatching { LibraryApi.likedSongs(AppServices.api) }.getOrDefault(emptyList())
        val songs = runCatching { LibraryApi.savedSongs(AppServices.api) }.getOrDefault(emptyList())
        val seen = LinkedHashMap<String, Track>()
        for (t in liked + songs) seen.putIfAbsent(t.id, t)
        return seen.values.toList()
    }

    private fun loadTracks(token: Int, block: () -> List<Track>) {
        AppServices.repository.async(block) { tracks, error ->
            if (token != loadToken) return@async
            if (error != null) {
                shownTracks = emptyList()
                binding.libraryList.adapter = null
                binding.libraryStatus.text = "Could not load: ${error.message}"
                showEmpty(getString(R.string.library_empty), showSignIn = false)
                return@async
            }
            val list = filterExplicit(tracks ?: emptyList())
            shownTracks = list
            shownCards = emptyList()
            binding.libraryList.adapter = trackAdapter
            trackAdapter.submit(list)
            binding.libraryStatus.text = when {
                list.isEmpty() -> getString(R.string.library_empty)
                tab == Tab.Downloads -> "${list.size} downloaded"
                else -> "${list.size} songs"
            }
            if (list.isEmpty()) {
                showEmpty(
                    if (tab == Tab.Downloads) getString(R.string.library_no_downloads)
                    else getString(R.string.library_empty),
                    showSignIn = false
                )
            } else {
                showList()
            }
        }
    }

    private fun loadCards(token: Int, block: () -> List<Card>) {
        AppServices.repository.async(block) { cards, error ->
            if (token != loadToken) return@async
            if (error != null) {
                shownCards = emptyList()
                binding.libraryList.adapter = null
                binding.libraryStatus.text = "Could not load: ${error.message}"
                showEmpty(getString(R.string.library_empty), showSignIn = false)
                return@async
            }
            val list = cards ?: emptyList()
            shownCards = list
            shownTracks = emptyList()
            binding.libraryList.adapter = cardAdapter
            cardAdapter.submit(list)
            binding.libraryStatus.text = if (list.isEmpty()) getString(R.string.library_empty) else "${list.size}"
            if (list.isEmpty()) showEmpty(getString(R.string.library_empty), false) else showList()
        }
    }

    private fun filterExplicit(tracks: List<Track>): List<Track> =
        if (AppServices.settings.hideExplicit) tracks.filterNot { it.explicit } else tracks

    private fun playTrack(index: Int) {
        val tracks = shownTracks
        if (index !in tracks.indices) return
        QueueStore.set(tracks, index)
        val c = controller
        if (c == null) {
            pendingPlay = tracks to index
        } else {
            PlayerStarter.playQueue(c, tracks, index)
        }
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_TITLE, tracks[index].title)
            putExtra(PlayerActivity.EXTRA_ARTIST, tracks[index].artistLine)
            putExtra(PlayerActivity.EXTRA_INDEX, index)
        })
    }

    private fun openCard(index: Int) {
        val card = shownCards.getOrNull(index) ?: return
        when (val target = card.target) {
            is Target.Song -> {
                QueueStore.set(listOf(target.track), 0)
                controller?.let { PlayerStarter.playQueue(it, listOf(target.track), 0) }
                startActivity(Intent(this, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_TITLE, target.track.title)
                    putExtra(PlayerActivity.EXTRA_ARTIST, target.track.artistLine)
                    putExtra(PlayerActivity.EXTRA_INDEX, 0)
                })
            }
            is Target.Album -> openCollection(target.id, "album", card.title)
            is Target.Playlist -> openCollection(target.id, "playlist", card.title)
            is Target.Artist -> openCollection(target.id, "artist", card.title)
        }
    }

    private fun openCollection(id: String, kind: String, title: String) {
        startActivity(Intent(this, CollectionActivity::class.java).apply {
            putExtra(CollectionActivity.EXTRA_ID, id)
            putExtra(CollectionActivity.EXTRA_KIND, kind)
            putExtra(CollectionActivity.EXTRA_TITLE, title)
        })
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }
}
