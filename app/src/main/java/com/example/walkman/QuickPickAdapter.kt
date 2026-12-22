package com.example.walkman

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.walkman.data.Track
import com.example.walkman.databinding.ItemQuickPickBinding
import com.example.walkman.ui.ArtworkLoader

/** Horizontal home rows: cover art, title, artist. */
class QuickPickAdapter(
    private var items: List<Track> = emptyList(),
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<QuickPickAdapter.Holder>() {

    inner class Holder(val binding: ItemQuickPickBinding) : RecyclerView.ViewHolder(binding.root) {
        init {
            binding.root.setOnClickListener { onClick(bindingAdapterPosition) }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemQuickPickBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val track = items[position]
        holder.binding.title.text = track.title
        holder.binding.artist.text = track.artistLine
        ArtworkLoader.loadInto(holder.binding.art, track.thumbUrl(226))
    }

    override fun getItemCount(): Int = items.size

    fun submit(newItems: List<Track>) {
        items = newItems
        notifyDataSetChanged()
    }
}

/** Vertical full-width rows for search results and collection track lists. */
class TrackAdapter(
    private var items: List<Track> = emptyList(),
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<TrackAdapter.Holder>() {

    inner class Holder(val binding: com.example.walkman.databinding.ItemTrackRowBinding) :
        RecyclerView.ViewHolder(binding.root) {
        init {
            binding.root.setOnClickListener { onClick(bindingAdapterPosition) }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(
        com.example.walkman.databinding.ItemTrackRowBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val track = items[position]
        holder.binding.title.text = track.title
        holder.binding.subtitle.text = track.artistLine.ifBlank { track.album?.name ?: "" }
        val dur = track.durationSec
        holder.binding.duration.visibility = if (dur != null) View.VISIBLE else View.GONE
        if (dur != null) holder.binding.duration.text = formatDuration(dur)
        ArtworkLoader.loadInto(holder.binding.art, track.thumbUrl(120))
        com.example.walkman.ui.ArtShape.clipRounded(holder.binding.art, 10f)
    }

    override fun getItemCount(): Int = items.size

    fun submit(newItems: List<Track>) {
        items = newItems
        notifyDataSetChanged()
    }

    companion object {
        fun formatDuration(sec: Int): String {
            val m = sec / 60
            val s = sec % 60
            return if (m >= 60) "%d:%02d:%02d".format(m / 60, m % 60, s) else "%d:%02d".format(m, s)
        }
    }
}
