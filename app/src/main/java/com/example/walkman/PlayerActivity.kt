package com.example.walkman

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.SeekBar
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.walkman.data.AppServices
import com.example.walkman.data.Lyrics
import com.example.walkman.data.QueueStore
import com.example.walkman.data.Track
import com.example.walkman.databinding.ActivityPlayerBinding
import com.example.walkman.databinding.ItemLyricBinding
import com.example.walkman.databinding.ItemQueueRowBinding
import com.example.walkman.playback.PlaybackService
import com.example.walkman.playback.PlayerStarter
import com.example.walkman.ui.ArtShape
import com.example.walkman.ui.ArtworkLoader
import com.google.common.util.concurrent.MoreExecutors

class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_ARTIST = "extra_artist"
        const val EXTRA_INDEX = "extra_index"

        /**
         * Album art inset as a fraction of the disc side. Kept small so the art fills
         * the disc, leaving only a thin vinyl rim: the grooves and spindle draw over it.
         */
        private const val ART_INSET = 0.045f
        /** Amber ring inset as a fraction of the disc side (right at the art's edge). */
        private const val RING_INSET = 0.040f
    }

    private lateinit var binding: ActivityPlayerBinding
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val handler = Handler(Looper.getMainLooper())
    private var tick: Runnable? = null
    private var userSeeking = false

    private var lyrics: Lyrics? = null
    private var lyricsForId: String? = null
    private var activeLine = -1
    private var seedingRadio = false
    private var vinylSpin: ObjectAnimator? = null

    private val lyricsAdapter = LyricsAdapter()

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            onTrackChanged()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) seedRadio()
            syncPlayButton()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncPlayButton()
            syncVinylSpin(isPlaying)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppServices.init(this)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (AppServices.settings.keepScreenOn) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        binding.title.text = intent.getStringExtra(EXTRA_TITLE) ?: QueueStore.current()?.title
        binding.artist.text = intent.getStringExtra(EXTRA_ARTIST) ?: QueueStore.current()?.artistLine
        QueueStore.current()?.thumbUrl(1024)?.let {
            ArtworkLoader.loadInto(binding.art, it)
        }
        ArtShape.clipCircle(binding.art)
        binding.vinyl.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                layoutVinylLabel()
            }
        }
        binding.seekBar.thumb = ContextCompat.getDrawable(this, R.drawable.seekbar_thumb)
        refreshDownloadLabel()
        binding.btnPlay.setImageResource(R.drawable.ic_walkman_play)

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val duration = controller?.duration ?: 0
                    if (duration > 0) {
                        binding.position.text = formatMs(duration * progress / 1000L)
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) { userSeeking = true }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                userSeeking = false
                val c = controller ?: return
                val duration = c.duration
                if (duration > 0) c.seekTo(duration * (seekBar?.progress ?: 0) / 1000L)
            }
        })

        binding.btnPlay.setOnClickListener { toggle() }
        binding.btnPrev.setOnClickListener { controller?.seekToPreviousMediaItem() }
        binding.btnNext.setOnClickListener { controller?.seekToNextMediaItem() }
        binding.btnClose.setOnClickListener { finish() }
        binding.btnLyrics.setOnClickListener { toggleLyrics() }
        binding.vinyl.setOnClickListener {
            if (binding.lyricsList.visibility != View.VISIBLE) toggleLyrics()
        }
        binding.btnDownload.setOnClickListener { startDownload() }
        binding.btnQueue.setOnClickListener { showQueue() }
        binding.btnShuffle.setOnClickListener { toggleShuffle() }
        binding.btnRepeat.setOnClickListener { cycleRepeat() }
        binding.btnFavorite.setOnClickListener {
            val nowFav = !favoriteState
            favoriteState = nowFav
            binding.btnFavorite.alpha = if (nowFav) 1f else 0.55f
        }

        binding.lyricsList.layoutManager = LinearLayoutManager(this)
        binding.lyricsList.adapter = lyricsAdapter

        val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture?.addListener({
            controller = controllerFuture?.get()
            controller?.addListener(playerListener)
            onTrackChanged()
            syncVinylSpin(controller?.isPlaying == true)
            startLoop()
        }, MoreExecutors.directExecutor())
    }

    private var favoriteState = false

    /**
     * The album art and its amber ring are inset proportionally to the disc side,
     * so the art fills the disc at any size and the disc fills the full square.
     */
    private fun layoutVinylLabel() {
        val side = minOf(binding.vinyl.width, binding.vinyl.height)
        if (side <= 0) return
        val artMargin = (side * ART_INSET).toInt()
        val ringMargin = (side * RING_INSET).toInt()
        binding.art.setMargin(artMargin)
        binding.artRing.setMargin(ringMargin)
    }

    private fun View.setMargin(px: Int) {
        (layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.leftMargin = px
            it.topMargin = px
            it.rightMargin = px
            it.bottomMargin = px
            requestLayout()
        }
    }

    /** Slow vinyl rotation while music plays, paused in place otherwise. */
    private fun syncVinylSpin(playing: Boolean) {
        if (vinylSpin == null) {
            vinylSpin = ObjectAnimator.ofFloat(binding.vinyl, View.ROTATION, 0f, 360f).apply {
                duration = 20000L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
            }
        }
        val anim = vinylSpin ?: return
        val effectivePlaying = playing && binding.discArea.visibility == View.VISIBLE
        if (effectivePlaying) {
            if (!anim.isStarted) anim.start() else anim.resume()
        } else {
            anim.pause()
        }
    }

    private fun currentTrack(): Track? {
        val c = controller
        val index = c?.currentMediaItemIndex ?: QueueStore.index
        QueueStore.syncIndex(index)
        return QueueStore.current()
    }

    private fun onTrackChanged() {
        val track = currentTrack()
        val meta = controller?.currentMediaItem?.mediaMetadata
        binding.title.text = meta?.title?.toString() ?: track?.title ?: ""
        binding.artist.text = meta?.artist?.toString() ?: track?.artistLine ?: ""
        val art = meta?.artworkUri?.toString() ?: track?.thumbUrl(1024)
        ArtworkLoader.loadInto(binding.art, art)
        refreshDownloadLabel()
        if (binding.lyricsList.visibility == View.VISIBLE) {
            lyrics = null
            lyricsForId = null
            loadLyrics()
        }
        syncPlayButton()
    }

    private fun syncPlayButton() {
        val c = controller ?: return
        val playing = c.isPlaying
        binding.btnPlay.setImageResource(
            if (playing) R.drawable.ic_walkman_pause else R.drawable.ic_walkman_play
        )
        binding.btnPlay.contentDescription =
            getString(if (playing) R.string.cd_pause else R.string.cd_play)

        val amber = ContextCompat.getColor(this, R.color.walkman_amber)
        val muted = ContextCompat.getColor(this, R.color.walkman_muted)

        binding.btnShuffle.setColorFilter(
            if (c.shuffleModeEnabled) amber else muted
        )
        binding.btnShuffle.alpha = if (c.shuffleModeEnabled) 1f else 0.6f
        binding.btnShuffleState.text =
            if (c.shuffleModeEnabled) "Shuffle on" else "Shuffle off"

        when (c.repeatMode) {
            Player.REPEAT_MODE_ONE -> {
                binding.btnRepeat.setImageResource(R.drawable.ic_walkman_repeat_one)
                binding.btnRepeat.setColorFilter(amber)
                binding.btnRepeat.alpha = 1f
            }
            Player.REPEAT_MODE_ALL -> {
                binding.btnRepeat.setImageResource(R.drawable.ic_walkman_repeat)
                binding.btnRepeat.setColorFilter(amber)
                binding.btnRepeat.alpha = 1f
            }
            else -> {
                binding.btnRepeat.setImageResource(R.drawable.ic_walkman_repeat)
                binding.btnRepeat.setColorFilter(muted)
                binding.btnRepeat.alpha = 0.6f
            }
        }
    }

    private fun toggle() {
        val c = controller ?: return
        if (c.isPlaying) {
            c.pause()
        } else {
            if (c.currentMediaItem == null) {
                val track = QueueStore.current() ?: return
                PlayerStarter.playQueue(c, QueueStore.tracks, QueueStore.index)
                return
            }
            c.play()
        }
        syncPlayButton()
    }

    private fun toggleShuffle() {
        val c = controller ?: return
        c.shuffleModeEnabled = !c.shuffleModeEnabled
        syncPlayButton()
    }

    private fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        syncPlayButton()
    }

    /** Queue ran out: seed song radio from the track that just ended, when Autoplay is on. */
    private fun seedRadio() {
        if (!AppServices.settings.autoplay) return
        val c = controller ?: return
        if (seedingRadio) return
        val track = currentTrack() ?: return
        if (track.directUrl != null) return
        seedingRadio = true
        val appendAt = c.mediaItemCount
        AppServices.repository.radio(track.id) { tracks, error ->
            seedingRadio = false
            if (error != null || tracks.isNullOrEmpty()) return@radio
            PlayerStarter.append(c, tracks)
            QueueStore.appendTracks(tracks)
            if (c.mediaItemCount > appendAt) {
                c.seekTo(appendAt, 0L)
                c.play()
            }
        }
    }

    // -- lyrics --------------------------------------------------------------

    /** Lyrics take the spinning disc's place; tap Lyrics (or the disc) to swap back. */
    private fun toggleLyrics() {
        val showing = binding.lyricsList.visibility == View.VISIBLE
        binding.lyricsList.visibility = if (showing) View.GONE else View.VISIBLE
        binding.discArea.visibility = if (showing) View.VISIBLE else View.GONE
        syncVinylSpin(controller?.isPlaying == true)
        if (!showing) loadLyrics()
    }

    private fun loadLyrics() {
        val track = currentTrack() ?: return
        if (lyricsForId == track.id && lyrics != null) {
            lyricsAdapter.submit(lyrics!!)
            return
        }
        lyricsAdapter.setStatus("Loading lyrics…")
        AppServices.repository.lyrics(track) { result, error ->
            if (currentTrack()?.id != track.id) return@lyrics
            lyrics = result
            lyricsForId = track.id
            activeLine = -1
            when {
                error != null -> lyricsAdapter.setStatus("Lyrics unavailable (${error.message})")
                result == null -> lyricsAdapter.setStatus("No lyrics for this song.")
                else -> {
                    lyricsAdapter.submit(result)
                    binding.btnLyricsLabel.text = if (result.synced) "Synced" else "Plain"
                    if (binding.lyricsList.visibility == View.VISIBLE) {
                        highlightLyric(controller?.currentPosition ?: 0L)
                    }
                }
            }
        }
    }

    // -- downloads -------------------------------------------------------------

    private fun refreshDownloadLabel() {
        val track = QueueStore.current()
        val saved = track != null && AppServices.repository.downloads.isDownloaded(track.id)
        binding.btnDownloadLabel.text = if (saved) "Saved" else "Download"
        binding.btnDownload.isEnabled = track?.directUrl == null
        binding.btnDownload.alpha = if (track?.directUrl == null) 1f else 0.4f
    }

    private fun startDownload() {
        val track = currentTrack() ?: return
        if (track.directUrl != null) return
        if (AppServices.repository.downloads.isDownloaded(track.id)) {
            AppServices.repository.downloads.delete(track.id)
            refreshDownloadLabel()
            return
        }
        binding.btnDownload.isEnabled = false
        AppServices.repository.download(track, onProgress = { p ->
            binding.btnDownloadLabel.text = "Downloading ${(p * 100).toInt()}%"
        }) { _, error ->
            binding.btnDownload.isEnabled = true
            if (error != null) binding.btnDownloadLabel.text = "Retry"
            else refreshDownloadLabel()
        }
    }

    // -- queue dialog ------------------------------------------------------------

    private fun showQueue() {
        val c = controller ?: return
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@PlayerActivity)
            val adapter = QueueAdapter(
                tracks = QueueStore.tracks.toMutableList(),
                onTap = { pos ->
                    c.seekTo(pos, 0L)
                    c.play()
                },
                onMove = { from, to ->
                    c.moveMediaItem(from, to)
                    val reordered = QueueStore.tracks.toMutableList()
                    if (from in reordered.indices && to in reordered.indices) {
                        val moved = reordered.removeAt(from)
                        reordered.add(to, moved)
                        QueueStore.set(reordered, c.currentMediaItemIndex)
                    }
                }
            )
            this.adapter = adapter
            val helper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
                override fun getMovementFlags(
                    recyclerView: RecyclerView, vh: RecyclerView.ViewHolder
                ): Int = makeMovementFlags(
                    ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
                )

                override fun onMove(
                    rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
                ): Boolean {
                    val from = vh.bindingAdapterPosition
                    val to = target.bindingAdapterPosition
                    adapter.move(from, to)
                    return true
                }

                override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) = Unit

                override fun isLongPressDragEnabled(): Boolean = true
            })
            helper.attachToRecyclerView(this)
        }
        AlertDialog.Builder(this)
            .setTitle("Queue — long-press a row and drag to reorder")
            .setView(list)
            .setNegativeButton("Close", null)
            .show()
    }

    // -- progress loop -------------------------------------------------------------

    private fun startLoop() {
        tick = object : Runnable {
            override fun run() {
                val c = controller
                if (c != null) {
                    val duration = c.duration
                    val position = c.currentPosition
                    if (duration > 0 && !userSeeking) {
                        binding.seekBar.progress = (position * 1000 / duration).toInt()
                    }
                    binding.position.text = formatMs(position)
                    binding.duration.text = if (duration > 0) formatMs(duration) else "0:00"
                    syncPlayButton()
                    highlightLyric(position)
                }
                handler.postDelayed(this, 500)
            }
        }
        handler.post(tick!!)
    }

    private fun highlightLyric(positionMs: Long) {
        val l = lyrics ?: return
        if (!l.synced || binding.lyricsList.visibility != View.VISIBLE) return
        var active = -1
        for ((i, line) in l.lines.withIndex()) {
            if (line.startMs <= positionMs) active = i else break
        }
        if (active != activeLine) {
            val prev = activeLine
            activeLine = active
            if (prev in l.lines.indices) lyricsAdapter.notifyItemChanged(prev)
            if (active in l.lines.indices) {
                lyricsAdapter.notifyItemChanged(active)
                binding.lyricsList.smoothScrollToPosition(active)
            }
        }
    }

    private fun formatMs(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0) / 1000).toInt()
        val m = totalSec / 60
        val s = totalSec % 60
        return if (m >= 60) "%d:%02d:%02d".format(m / 60, m % 60, s) else "%d:%02d".format(m, s)
    }

    override fun onDestroy() {
        tick?.let { handler.removeCallbacks(it) }
        vinylSpin?.cancel()
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    inner class LyricsAdapter : RecyclerView.Adapter<LyricsAdapter.Holder>() {
        private var lines: List<com.example.walkman.data.LyricLine> = emptyList()
        private var status: String? = null

        inner class Holder(val binding: ItemLyricBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(ItemLyricBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            if (status != null) {
                holder.binding.lyricLineText.text = status
                return
            }
            val line = lines[position]
            holder.binding.lyricLineText.text = line.text.ifBlank { "♪" }
            val isActive = position == activeLine
            holder.binding.lyricLineText.setTypeface(null, if (isActive) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            holder.binding.lyricLineText.setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_SP, if (isActive) 19f else 15f
            )
            holder.binding.lyricLineText.setTextColor(
                ContextCompat.getColor(
                    holder.binding.root.context,
                    if (isActive) R.color.walkman_amber else R.color.walkman_muted
                )
            )
            holder.binding.root.setOnClickListener {
                if (lyrics?.synced == true) controller?.seekTo(line.startMs)
            }
        }

        override fun getItemCount(): Int = if (status != null) 1 else lines.size

        fun submit(result: Lyrics) {
            status = null
            lines = result.lines
            notifyDataSetChanged()
        }

        fun setStatus(text: String) {
            status = text
            lines = emptyList()
            notifyDataSetChanged()
        }
    }

    inner class QueueAdapter(
        private val tracks: MutableList<Track>,
        private val onTap: (Int) -> Unit,
        private val onMove: (Int, Int) -> Unit
    ) : RecyclerView.Adapter<QueueAdapter.Holder>() {

        inner class Holder(val binding: ItemQueueRowBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(ItemQueueRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val track = tracks[position]
            holder.binding.title.text = track.title
            holder.binding.subtitle.text = track.artistLine
            val playing = position == (controller?.currentMediaItemIndex ?: -1)
            holder.binding.title.setTypeface(null, if (playing) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            if (playing) {
                holder.binding.title.setTextColor(
                    ContextCompat.getColor(holder.binding.root.context, R.color.walkman_amber)
                )
            }
            holder.binding.root.setOnClickListener { onTap(holder.bindingAdapterPosition) }
        }

        override fun getItemCount(): Int = tracks.size

        fun move(from: Int, to: Int) {
            if (from !in tracks.indices || to !in tracks.indices || from == to) return
            val moved = tracks.removeAt(from)
            tracks.add(to, moved)
            notifyItemMoved(from, to)
            onMove(from, to)
        }
    }
}
