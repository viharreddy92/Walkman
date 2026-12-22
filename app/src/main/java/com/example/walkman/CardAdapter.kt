package com.example.walkman

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.walkman.data.Card
import com.example.walkman.databinding.ItemTrackRowBinding
import com.example.walkman.ui.ArtworkLoader

/** Vertical rows for album / artist / playlist search results. */
class CardAdapter(
    private var items: List<Card> = emptyList(),
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<CardAdapter.Holder>() {

    inner class Holder(val binding: ItemTrackRowBinding) : RecyclerView.ViewHolder(binding.root) {
        init {
            binding.root.setOnClickListener { onClick(bindingAdapterPosition) }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemTrackRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val card = items[position]
        holder.binding.title.text = card.title
        holder.binding.subtitle.text = card.subtitle
        holder.binding.duration.visibility = android.view.View.GONE
        ArtworkLoader.loadInto(holder.binding.art, card.thumbUrl(120))
    }

    override fun getItemCount(): Int = items.size

    fun submit(newItems: List<Card>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun itemAt(position: Int): Card? = items.getOrNull(position)
}

/** Horizontal home cards (albums, artists, playlists) in the quick-pick tile. */
class CardQuickPickAdapter(
    private var items: List<Card> = emptyList(),
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<CardQuickPickAdapter.Holder>() {

    inner class Holder(val binding: com.example.walkman.databinding.ItemQuickPickBinding) :
        RecyclerView.ViewHolder(binding.root) {
        init {
            binding.root.setOnClickListener { onClick(bindingAdapterPosition) }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(
        com.example.walkman.databinding.ItemQuickPickBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val card = items[position]
        holder.binding.title.text = card.title
        holder.binding.artist.text = card.subtitle
        ArtworkLoader.loadInto(holder.binding.art, card.thumbUrl(226))
    }

    override fun getItemCount(): Int = items.size

    fun submit(newItems: List<Card>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun itemAt(position: Int): Card? = items.getOrNull(position)
}
