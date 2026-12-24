package com.example.walkman

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.walkman.data.AppServices
import com.example.walkman.data.Card
import com.example.walkman.data.HomeChip
import com.example.walkman.data.HomePage
import com.example.walkman.data.Shelf
import com.example.walkman.data.Link
import com.example.walkman.data.QueueStore
import com.example.walkman.data.SearchFilter
import com.example.walkman.data.Target
import com.example.walkman.data.Track
import com.example.walkman.databinding.ActivityMainBinding
import com.example.walkman.playback.PlaybackService
import com.example.walkman.playback.PlayerStarter
import com.example.walkman.ui.ArtworkLoader
import com.google.common.util.concurrent.MoreExecutors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val progressHandler = Handler(Looper.getMainLooper())
    private var progressTick: Runnable? = null

    private val feedAdapter = FeedAdapter(
        onSongClick = { queue, index -> playQueue(queue, index) },
        onSongLongClick = { track, anchor -> showSongMenu(track, anchor) },
        onCardClick = { card -> openTarget(card) },
        onCardLongClick = { card, anchor -> showCardMenu(card, anchor) },
        onShelfMenu = { shelf, anchor -> showShelfMenu(shelf, anchor) }
    )
    private val trackAdapter = TrackAdapter { index -> playFromResults(index) }
    private val cardAdapter = CardAdapter { index -> openCard(index) }
    private var homeStatusText = ""

    private var homeTracks: List<Track> = demoTracks()
    private var resultTracks: List<Track> = emptyList()
    private var filter: SearchFilter = SearchFilter.SONGS
    private var pendingPlay: Pair<List<Track>, Int>? = null
    /** Sign-in state the home feed was loaded with; reload when it changes. */
    private var signedInWhenLoaded = false
    /** The mood chip whose feed is shown, or null for the default home feed. */
    private var homeChipParams: String? = null
    /** Token for the next page of home shelves, from the last home response. */
    private var homeContinuation: String? = null
    private var loadingMoreHome = false
    /** Incremented per home load so a slow earlier answer can't overwrite a newer one. */
    private var homeLoadToken = 0

    // The search/settings views only exist in the portrait layout, so the
    // generated binding types them nullable; fail loudly if inflated without.
    private val btnSettings: android.widget.ImageButton get() = binding.btnSettings!!
    private val btnSearch: android.widget.ImageButton get() = binding.btnSearch!!
    private val etSearch: android.widget.EditText get() = binding.etSearch!!
    private val searchBarContainer: View get() = binding.searchBarContainer!!
    private val filterSongs: android.widget.TextView get() = binding.filterSongs!!
    private val filterAlbums: android.widget.TextView get() = binding.filterAlbums!!
    private val filterArtists: android.widget.TextView get() = binding.filterArtists!!
    private val filterPlaylists: android.widget.TextView get() = binding.filterPlaylists!!
    private val filterCommunity: android.widget.TextView get() = binding.filterCommunity!!
    private val tvStatus: android.widget.TextView get() = binding.tvStatus!!
    private val homeChips: android.widget.LinearLayout get() = binding.homeChips!!
    private val homeChipsScroll: View get() = binding.homeChipsScroll!!
    private val resultsList: androidx.recyclerview.widget.RecyclerView get() = binding.resultsList!!
    private val homeFeed: androidx.recyclerview.widget.RecyclerView get() = binding.homeFeed!!

    private val controllerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncMini()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY || state == Player.STATE_ENDED) syncMini()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncMini()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppServices.init(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val grid = GridLayoutManager(this, 2)
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = feedAdapter.spanSize(position)
        }
        homeFeed.layoutManager = grid
        homeFeed.adapter = feedAdapter
        feedAdapter.submit(listOf(Shelf("Quick picks", tracks = homeTracks)))

        resultsList.layoutManager = LinearLayoutManager(this)
        resultsList.adapter = trackAdapter

        binding.miniPlayer?.miniPlay?.setOnClickListener { toggle() }
        binding.miniPlayer?.root?.setOnClickListener { openPlayer() }
        btnSettings.setOnClickListener {
            setSearchBarVisible(false)
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        btnSearch.setOnClickListener { runSearch() }
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { runSearch(); true } else false
        }
        filterSongs.setOnClickListener { setFilter(SearchFilter.SONGS) }
        filterAlbums.setOnClickListener { setFilter(SearchFilter.ALBUMS) }
        filterArtists.setOnClickListener { setFilter(SearchFilter.ARTISTS) }
        filterPlaylists.setOnClickListener { setFilter(SearchFilter.PLAYLISTS) }
        filterCommunity.setOnClickListener { setFilter(SearchFilter.COMMUNITY) }

        // Load the next page of home shelves as the end of the feed comes near.
        homeFeed.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                val last = grid.findLastVisibleItemPosition()
                if (last >= feedAdapter.itemCount - 4) loadMoreHome()
            }
        })

        binding.miniPlayer?.miniTitle?.isSelected = true
        binding.miniPlayer?.miniPlay?.setColorFilter(
            androidx.core.content.ContextCompat.getColor(this, R.color.walkman_on_amber)
        )
        binding.navHome?.setOnClickListener {
            setSearchBarVisible(false)
            showFeed()
        }
        binding.navSearch?.setOnClickListener { setSearchBarVisible(true) }
        binding.navLibrary?.setOnClickListener {
            setSearchBarVisible(false)
            startActivity(Intent(this, LibraryActivity::class.java))
        }

        refreshFilterLabels()
        loadHome()

        val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture?.addListener({
            controller = controllerFuture?.get()
            controller?.addListener(controllerListener)
            startProgressLoop()
            syncMini()
            pendingPlay?.let { (tracks, index) ->
                pendingPlay = null
                PlayerStarter.playQueue(controller!!, tracks, index)
            }
        }, MoreExecutors.directExecutor())
    }

    override fun onResume() {
        super.onResume()
        syncMini()
        // Coming back from the sign-in screen: the feed loaded in onCreate was the
        // signed-out one, so fetch the account's feed again.
        val signedInNow = AppServices.repository.signedIn
        if (signedInNow != signedInWhenLoaded) {
            resultsList.visibility = View.GONE
            homeFeed.visibility = View.VISIBLE
            loadHome()
        }
    }

    private fun setFilter(f: SearchFilter) {
        filter = f
        refreshFilterLabels()
        if (etSearch.text.isNotBlank()) runSearch()
    }

    private fun refreshFilterLabels() {
        val amber = androidx.core.content.ContextCompat.getColor(this, R.color.walkman_chip_selected_text)
        val light = androidx.core.content.ContextCompat.getColor(this, R.color.textMain)
        filterSongs.isSelected = filter == SearchFilter.SONGS
        filterAlbums.isSelected = filter == SearchFilter.ALBUMS
        filterArtists.isSelected = filter == SearchFilter.ARTISTS
        filterPlaylists.isSelected = filter == SearchFilter.PLAYLISTS
        filterCommunity.isSelected = filter == SearchFilter.COMMUNITY
        filterSongs.setTextColor(if (filterSongs.isSelected) amber else light)
        filterAlbums.setTextColor(if (filterAlbums.isSelected) amber else light)
        filterArtists.setTextColor(if (filterArtists.isSelected) amber else light)
        filterPlaylists.setTextColor(if (filterPlaylists.isSelected) amber else light)
        filterCommunity.setTextColor(if (filterCommunity.isSelected) amber else light)
    }

    /** Sets the status line; empty hides it so the feed moves up. */
    private fun setStatus(text: String) {
        tvStatus.text = text
        tvStatus.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun loadHome() {
        val signedInForLoad = AppServices.repository.signedIn
        signedInWhenLoaded = signedInForLoad
        setStatus("")
        val params = homeChipParams
        homeContinuation = null
        loadingMoreHome = false
        val token = ++homeLoadToken
        AppServices.repository.home(params) { page, error ->
            if (token != homeLoadToken) return@home
            if (error != null || page == null || page.shelves.isEmpty()) {
                val message = "Couldn't load home (${error?.message ?: "empty"}). Showing demo tracks."
                setStatus(message)
                homeTracks = demoTracks()
                feedAdapter.submit(listOf(Shelf("Quick picks", tracks = homeTracks)))
                homeStatusText = message
                return@home
            }
            // The full feed: every shelf the browse response carries.
            feedAdapter.submit(page.shelves)
            homeContinuation = page.continuation
            renderHomeChips(page.chips)
            val picks = com.example.walkman.data.YtmParser.quickPicks(page.shelves)
            homeTracks = picks.ifEmpty { demoTracks() }
            if (signedInForLoad && AppServices.api.authAnsweredSignedOut) {
                // The cookies are stored but YouTube answered signed out, so
                // this is the generic feed, not the account's. Say so instead
                // of letting it pass for the personal one.
                val message = "You're signed in, but YouTube isn't recognising the session — this is the generic feed. Sign in again in Settings."
                homeStatusText = message
                setStatus(message)
            } else {
                // No status line over the home feed: the feed itself says what it is.
                homeStatusText = ""
                setStatus("")
            }
        }
    }

    /** Draws the mood chips above the feed; tapping one opens its feed, or the default one. */
    private fun renderHomeChips(chips: List<HomeChip>) {
        homeChips.removeAllViews()
        if (chips.isEmpty()) {
            homeChipsScroll.visibility = View.GONE
            return
        }
        homeChipsScroll.visibility = View.VISIBLE
        val density = resources.displayMetrics.density
        val amberText = androidx.core.content.ContextCompat.getColor(this, R.color.walkman_chip_selected_text)
        val light = androidx.core.content.ContextCompat.getColor(this, R.color.textMain)
        for (chip in chips) {
            val tv = android.widget.TextView(this).apply {
                text = chip.title
                textSize = 13f
                setPadding((16 * density).toInt(), 0, (16 * density).toInt(), 0)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    (36 * density).toInt()
                ).apply { marginEnd = (8 * density).toInt() }
                gravity = android.view.Gravity.CENTER
                background = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.bg_chip)
                isSelected = chip.selected
                setTextColor(if (chip.selected) amberText else light)
                setOnClickListener {
                    homeChipParams = if (chip.selected) null else chip.params
                    showFeed()
                    loadHome()
                }
            }
            homeChips.addView(tv)
        }
    }

    /** Loads the next page of home shelves when the user nears the end of the feed. */
    private fun loadMoreHome() {
        val cont = homeContinuation ?: return
        if (loadingMoreHome) return
        loadingMoreHome = true
        val token = homeLoadToken
        AppServices.repository.homeMore(cont) { page, error ->
            loadingMoreHome = false
            if (token != homeLoadToken) return@homeMore
            if (error != null || page == null) return@homeMore
            if (page.shelves.isNotEmpty()) feedAdapter.append(page.shelves)
            homeContinuation = page.continuation
        }
    }

    private fun showResults() {
        homeFeed.visibility = View.GONE
        resultsList.visibility = View.VISIBLE
        // The mood chips belong to the home feed, not to search results.
        homeChipsScroll.visibility = View.GONE
    }

    /** The search field and filter chips belong to the Search tab only. */
    private fun setSearchBarVisible(visible: Boolean) {
        searchBarContainer.visibility = if (visible) View.VISIBLE else View.GONE
        val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        if (visible) {
            etSearch.requestFocus()
            etSearch.post {
                imm?.showSoftInput(etSearch, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            etSearch.clearFocus()
            imm?.hideSoftInputFromWindow(etSearch.windowToken, 0)
        }
    }

    private fun showFeed() {
        resultsList.visibility = View.GONE
        homeFeed.visibility = View.VISIBLE
        homeChipsScroll.visibility = if (homeChips.childCount > 0) View.VISIBLE else View.GONE
        setStatus(homeStatusText)
    }

    private fun runSearch() {
        val q = etSearch.text.toString().trim()
        if (q.isEmpty()) {
            showFeed()
            setStatus("Type to search YouTube Music.")
            return
        }
        setStatus("Searching \"$q\"...")
        if (filter == SearchFilter.SONGS) {
            AppServices.repository.searchSongs(q) { tracks, error ->
                if (error != null) {
                    setStatus("Search failed: ${error.message}")
                    return@searchSongs
                }
                showResults()
                resultTracks = tracks ?: emptyList()
                resultsList.adapter = trackAdapter
                trackAdapter.submit(resultTracks)
                setStatus(if (resultTracks.isEmpty()) "No songs found." else "${resultTracks.size} songs")
            }
        } else {
            AppServices.repository.searchCards(q, filter) { cards, error ->
                if (error != null) {
                    setStatus("Search failed: ${error.message}")
                    return@searchCards
                }
                showResults()
                resultsList.adapter = cardAdapter
                cardAdapter.submit(cards ?: emptyList())
                setStatus(if (cards.isNullOrEmpty()) "No results found." else "${cards.size} results")
            }
        }
    }

    // -- long-press menus and shelf overflow ----------------------------------

    private fun showSongMenu(track: Track, anchor: View) {
        val menu = PopupMenu(this, anchor)
        menuInflater.inflate(R.menu.feed_song_menu, menu.menu)
        val downloads = AppServices.repository.downloads
        menu.menu.findItem(R.id.action_download)?.title =
            if (downloads.isDownloaded(track.id)) "Remove download" else "Download"
        if (track.directUrl != null) menu.menu.findItem(R.id.action_download)?.isVisible = false
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_play_now -> playQueue(listOf(track), 0)
                R.id.action_play_next -> {
                    val c = controller
                    if (c == null) {
                        pendingPlay = listOf(track) to 0
                        QueueStore.set(listOf(track), 0)
                    } else {
                        val at = if (c.mediaItemCount == 0) 0 else c.currentMediaItemIndex + 1
                        PlayerStarter.playNext(c, track)
                        QueueStore.insertAt(at, track)
                    }
                    Toast.makeText(this, "Plays next", Toast.LENGTH_SHORT).show()
                }
                R.id.action_add_queue -> {
                    val c = controller
                    if (c == null) {
                        pendingPlay = listOf(track) to 0
                        QueueStore.set(listOf(track), 0)
                    } else {
                        PlayerStarter.append(c, listOf(track))
                        QueueStore.appendTracks(listOf(track))
                    }
                    Toast.makeText(this, "Added to queue", Toast.LENGTH_SHORT).show()
                }
                R.id.action_start_radio -> {
                    Toast.makeText(this, "Starting radio…", Toast.LENGTH_SHORT).show()
                    AppServices.repository.radio(track.id) { tracks, error ->
                        if (error != null || tracks.isNullOrEmpty()) {
                            Toast.makeText(this, "Radio unavailable", Toast.LENGTH_SHORT).show()
                            return@radio
                        }
                        val c = controller
                        if (c == null) {
                            pendingPlay = listOf(track) + tracks to 0
                            QueueStore.set(listOf(track) + tracks, 0)
                        } else {
                            PlayerStarter.append(c, listOf(track))
                            PlayerStarter.append(c, tracks)
                            QueueStore.appendTracks(listOf(track))
                            QueueStore.appendTracks(tracks)
                        }
                        Toast.makeText(this, "Radio started", Toast.LENGTH_SHORT).show()
                    }
                }
                R.id.action_download -> toggleDownload(track)
            }
            true
        }
        menu.show()
    }

    private fun showCardMenu(card: Card, anchor: View): Boolean {
        val target = card.target
        if (target is Target.Song) {
            showSongMenu(target.track, anchor)
            return true
        }
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, "Open")
        menu.setOnMenuItemClickListener {
            openTarget(card)
            true
        }
        menu.show()
        return true
    }

    private fun showShelfMenu(shelf: Shelf, anchor: View) {
        val menu = PopupMenu(this, anchor)
        if (shelf.tracks.isNotEmpty()) {
            menu.menu.add(0, 1, 0, "Play all")
            menu.menu.add(0, 2, 0, "Shuffle play")
        } else {
            menu.menu.add(0, 3, 0, "Open first")
        }
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> playQueue(shelf.tracks, 0)
                2 -> {
                    controller?.shuffleModeEnabled = true
                    playQueue(shelf.tracks, 0)
                }
                else -> shelf.cards.firstOrNull()?.let { openTarget(it) }
            }
            true
        }
        menu.show()
    }

    private fun toggleDownload(track: Track) {
        val downloads = AppServices.repository.downloads
        if (downloads.isDownloaded(track.id)) {
            downloads.delete(track.id)
            Toast.makeText(this, "Download removed", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Downloading ${track.title}…", Toast.LENGTH_SHORT).show()
        AppServices.repository.download(track, {}) { _, error ->
            Toast.makeText(
                this,
                if (error != null) "Download failed: ${error.message}" else "Downloaded",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun playFromResults(index: Int) {
        if (index in resultTracks.indices) playQueue(resultTracks, index)
    }

    private fun openCard(index: Int) {
        cardAdapter.itemAt(index)?.let { openTarget(it) }
    }

    private fun openTarget(card: com.example.walkman.data.Card) {
        when (val target = card.target) {
            is Target.Song -> playQueue(listOf(target.track), 0)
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

    private fun playQueue(tracks: List<Track>, index: Int) {
        if (tracks.isEmpty()) return
        QueueStore.set(tracks, index)
        val c = controller
        if (c == null) {
            pendingPlay = tracks to index
        } else {
            PlayerStarter.playQueue(c, tracks, index)
        }
        openPlayer()
    }

    private fun toggle() {
        val c = controller ?: return
        if (c.isPlaying) {
            c.pause()
        } else {
            if (c.currentMediaItem == null && homeTracks.isNotEmpty()) {
                playQueue(homeTracks, 0)
                return
            }
            c.play()
        }
        syncMini()
    }

    private fun openPlayer() {
        val track = QueueStore.current() ?: homeTracks.firstOrNull() ?: return
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_TITLE, track.title)
            putExtra(PlayerActivity.EXTRA_ARTIST, track.artistLine)
            putExtra(PlayerActivity.EXTRA_INDEX, QueueStore.index)
        })
    }

    private fun syncMini() {
        val c = controller ?: return
        val meta = c.currentMediaItem?.mediaMetadata
        val fallback = QueueStore.current()
        val mini = binding.miniPlayer ?: return
        // No placeholder bar when nothing is queued: the mini player only
        // appears once a track exists, showing that track's real info.
        val hasTrack = meta != null || fallback != null
        mini.root.visibility = if (hasTrack) View.VISIBLE else View.GONE
        if (!hasTrack) return
        mini.miniTitle.text =
            meta?.title?.toString() ?: fallback?.title ?: "Walkman"
        mini.miniArtist.text =
            meta?.artist?.toString() ?: fallback?.artistLine ?: "Choose a track to start"
        ArtworkLoader.loadInto(
            mini.miniArt,
            meta?.artworkUri?.toString() ?: fallback?.thumbUrl(120)
        )
        mini.miniPlay.setImageResource(
            if (c.isPlaying) R.drawable.ic_walkman_pause else R.drawable.ic_walkman_play
        )
        mini.miniPlay.setColorFilter(
            androidx.core.content.ContextCompat.getColor(this, R.color.walkman_on_amber)
        )
    }

    private fun startProgressLoop() {
        progressTick = object : Runnable {
            override fun run() {
                val c = controller
                if (c != null && c.duration > 0) {
                    binding.miniPlayer?.miniProgress?.progress =
                        (c.currentPosition * 100 / c.duration).toInt()
                }
                progressHandler.postDelayed(this, 500)
            }
        }
        progressHandler.post(progressTick!!)
    }

    override fun onDestroy() {
        progressTick?.let { progressHandler.removeCallbacks(it) }
        controller?.removeListener(controllerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    companion object {
        fun demoTracks(): List<Track> = DemoCatalog.tracks.mapIndexed { i, t ->
            Track(
                id = "demo$i",
                title = t.title,
                artists = listOf(Link(t.artist)),
                directUrl = t.url
            )
        }
    }
}
