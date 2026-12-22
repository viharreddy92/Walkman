package com.example.walkman

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.walkman.data.Card
import com.example.walkman.data.Shelf
import com.example.walkman.data.Track
import com.example.walkman.databinding.ItemFeedCardBinding
import com.example.walkman.databinding.ItemFeedCardRowBinding
import com.example.walkman.databinding.ItemFeedHeaderBinding
import com.example.walkman.databinding.ItemFeedSongBinding
import com.example.walkman.ui.ArtShape
import com.example.walkman.ui.ArtworkLoader

/**
 * The home feed: every shelf from the browse response, flattened into one
 * grid list — a header, then either a two-column grid of song rows or one
 * horizontal card row, like the desktop client's stacked shelves.
 */
class FeedAdapter(
    private val onSongClick: (List<Track>, Int) -> Unit,
    private val onSongLongClick: (Track, View) -> Unit,
    private val onCardClick: (Card) -> Unit,
    private val onCardLongClick: (Card, View) -> Boolean,
    private val onShelfMenu: (Shelf, View) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed interface FeedItem {
        fun span(): Int = 1
        data class Header(val shelf: Shelf) : FeedItem { override fun span() = 2 }
        data class Song(val track: Track, val queue: List<Track>, val index: Int) : FeedItem
        data class CardRow(val shelf: Shelf) : FeedItem { override fun span() = 2 }
    }

    private var items: List<FeedItem> = emptyList()
    private val shelves = mutableListOf<Shelf>()

    fun spanSize(position: Int): Int = items.getOrNull(position)?.span() ?: 1

    /** Replaces the whole feed with [shelves]. */
    fun submit(shelves: List<Shelf>) {
        this.shelves.clear()
        this.shelves.addAll(shelves)
        items = flatten(this.shelves)
        notifyDataSetChanged()
    }

    /** Adds the next page's shelves at the end, without redrawing what is there. */
    fun append(shelves: List<Shelf>) {
        val before = items.size
        this.shelves.addAll(shelves)
        items = flatten(this.shelves)
        notifyItemRangeInserted(before, items.size - before)
    }

    /** How many shelves are shown (for the next-page check). */
    fun shelfCount(): Int = shelves.size

    private fun flatten(shelves: List<Shelf>): List<FeedItem> {
        val out = mutableListOf<FeedItem>()
        for (shelf in shelves) {
            if (shelf.tracks.isNotEmpty()) {
                out += FeedItem.Header(shelf)
                shelf.tracks.forEachIndexed { i, track ->
                    out += FeedItem.Song(track, shelf.tracks, i)
                }
            } else if (shelf.cards.isNotEmpty()) {
                out += FeedItem.Header(shelf)
                out += FeedItem.CardRow(shelf)
            }
        }
        return out
    }

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is FeedItem.Header -> VIEW_HEADER
        is FeedItem.Song -> VIEW_SONG
        is FeedItem.CardRow -> VIEW_CARD_ROW
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_HEADER -> HeaderHolder(ItemFeedHeaderBinding.inflate(inflater, parent, false))
            VIEW_CARD_ROW -> CardRowHolder(ItemFeedCardRowBinding.inflate(inflater, parent, false))
            else -> SongHolder(ItemFeedSongBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is FeedItem.Header -> (holder as HeaderHolder).bind(item.shelf)
            is FeedItem.Song -> (holder as SongHolder).bind(item)
            is FeedItem.CardRow -> (holder as CardRowHolder).bind(item.shelf)
        }
    }

    inner class HeaderHolder(val binding: ItemFeedHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(shelf: Shelf) {
            binding.title.text = shelf.title
            val sub = shelf.subtitle
            binding.subtitle.visibility = if (sub.isNullOrBlank()) View.GONE else View.VISIBLE
            binding.subtitle.text = sub ?: ""
            binding.btnOverflow.setOnClickListener { onShelfMenu(shelf, it) }
        }
    }

    inner class SongHolder(val binding: ItemFeedSongBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(item: FeedItem.Song) {
            val track = item.track
            binding.title.text = track.title
            val parts = listOfNotNull(
                track.artistLine.takeIf { it.isNotBlank() },
                track.plays
            )
            binding.subtitle.text = if (parts.isEmpty()) {
                track.album?.name ?: ""
            } else {
                parts.joinToString(" • ")
            }
            ArtworkLoader.loadInto(binding.art, track.thumbUrl(120))
            ArtShape.clipRounded(binding.art, 10f)
            binding.root.setOnClickListener { onSongClick(item.queue, item.index) }
            binding.root.setOnLongClickListener {
                onSongLongClick(track, it)
                true
            }
        }
    }

    inner class CardRowHolder(val binding: ItemFeedCardRowBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(shelf: Shelf) {
            val inner = binding.cardRow
            if (inner.layoutManager == null) {
                inner.layoutManager =
                    LinearLayoutManager(inner.context, LinearLayoutManager.HORIZONTAL, false)
            }
            inner.adapter = FeedCardAdapter(shelf.cards, onCardClick, onCardLongClick)
        }
    }

    companion object {
        private const val VIEW_HEADER = 0
        private const val VIEW_SONG = 1
        private const val VIEW_CARD_ROW = 2
    }
}

/** Big tiles inside a feed card row (albums, playlists, artists, mixes). */
class FeedCardAdapter(
    private val items: List<Card>,
    private val onClick: (Card) -> Unit,
    private val onLongClick: (Card, View) -> Boolean
) : RecyclerView.Adapter<FeedCardAdapter.Holder>() {

    inner class Holder(val binding: ItemFeedCardBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemFeedCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val card = items[position]
        holder.binding.title.text = card.title
        holder.binding.subtitle.text = card.subtitle
        if (card.round) {
            ArtShape.clipCircle(holder.binding.art)
        } else {
            ArtShape.clipRounded(holder.binding.art, 10f)
        }
        ArtworkLoader.loadInto(holder.binding.art, card.thumbUrl(300))
        holder.binding.root.setOnClickListener { onClick(card) }
        holder.binding.root.setOnLongClickListener { onLongClick(card, it) }
    }

    override fun getItemCount(): Int = items.size
}
