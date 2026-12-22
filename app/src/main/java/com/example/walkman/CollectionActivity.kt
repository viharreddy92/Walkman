package com.example.walkman

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.walkman.data.AppServices
import com.example.walkman.data.CollectionPage
import com.example.walkman.data.QueueStore
import com.example.walkman.data.Track
import com.example.walkman.databinding.ActivityCollectionBinding
import com.example.walkman.playback.PlaybackService
import com.example.walkman.playback.PlayerStarter
import com.example.walkman.ui.ArtworkLoader
import com.google.common.util.concurrent.MoreExecutors

/** An album, playlist, or artist page: header plus its track list. */
class CollectionActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "extra_id"
        const val EXTRA_KIND = "extra_kind"
        const val EXTRA_TITLE = "extra_title"
    }

    private lateinit var binding: ActivityCollectionBinding
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var tracks: List<Track> = emptyList()
    private var pendingPlay: Pair<List<Track>, Int>? = null

    private val adapter = TrackAdapter { index -> playAt(index) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppServices.init(this)
        binding = ActivityCollectionBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val id = intent.getStringExtra(EXTRA_ID) ?: ""
        val kind = intent.getStringExtra(EXTRA_KIND) ?: "album"
        binding.title.text = intent.getStringExtra(EXTRA_TITLE) ?: ""
        binding.btnBack.setOnClickListener { finish() }
        binding.trackList.layoutManager = LinearLayoutManager(this)
        binding.trackList.adapter = adapter
        binding.status.text = "Loading…"

        val done: (CollectionPage?, Throwable?) -> Unit = done@{ page, error ->
            if (error != null || page == null) {
                binding.status.text = "Couldn't load: ${error?.message ?: "empty page"}"
                return@done
            }
            if (page.title.isNotBlank()) binding.title.text = page.title
            binding.subtitle.text = page.subtitle
            val art = page.thumbs.firstOrNull()?.url
            ArtworkLoader.loadInto(binding.art, art?.let {
                com.example.walkman.data.sized(it, 512)
            })
            tracks = page.tracks
            adapter.submit(tracks)
            binding.status.text = if (tracks.isEmpty()) "No songs listed." else "${tracks.size} songs"
        }
        // A playlist's browse id is "VL" plus its list id; albums and artists
        // browse by their own ids as-is.
        val browseId = if (kind == "playlist" && !id.startsWith("VL") && !id.startsWith("MPSP")) {
            "VL$id"
        } else {
            id
        }
        when (kind) {
            "artist" -> AppServices.repository.artist(id, done)
            else -> AppServices.repository.collection(browseId, done)
        }

        val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture?.addListener({
            controller = controllerFuture?.get()
            pendingPlay?.let { (list, index) ->
                pendingPlay = null
                PlayerStarter.playQueue(controller!!, list, index)
            }
        }, MoreExecutors.directExecutor())
    }

    private fun playAt(index: Int) {
        if (index !in tracks.indices) return
        QueueStore.set(tracks, index)
        val c = controller
        if (c == null) pendingPlay = tracks to index
        else PlayerStarter.playQueue(c, tracks, index)
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_TITLE, tracks[index].title)
            putExtra(PlayerActivity.EXTRA_ARTIST, tracks[index].artistLine)
            putExtra(PlayerActivity.EXTRA_INDEX, index)
        })
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }
}
