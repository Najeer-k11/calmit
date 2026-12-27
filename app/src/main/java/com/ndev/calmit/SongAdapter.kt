package com.ndev.calmit

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.ndev.calmit.databinding.ItemSongBinding
import com.ndev.calmit.databinding.ListHeaderBinding

class SongAdapter(
    private val covers: Covers, private val onPlay: (Song) -> Unit, private val onCut: (Song) -> Unit
) : RecyclerView.Adapter<SongAdapter.Holder>() {

    class Holder(val ui: ItemSongBinding) : RecyclerView.ViewHolder(ui.root)

    private var songs = emptyList<Song>()
    private var currentId = -1L

    @SuppressLint("NotifyDataSetChanged") // the whole list changes while searching
    fun show(songs: List<Song>) {
        this.songs = songs
        notifyDataSetChanged()
    }

    fun setCurrent(id: Long) {
        if (id == currentId) return
        val old = currentId
        currentId = id
        songs.forEachIndexed { i, song -> if (song.id == old || song.id == id) notifyItemChanged(i) }
    }

    override fun getItemCount() = songs.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val holder = Holder(ItemSongBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        holder.ui.cover.clipToOutline = true
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val song = songs[position]
        val ui = holder.ui
        val current = song.id == currentId
        ui.title.text = song.title
        ui.title.setTextColor(if (current) Song.colors(song.id)[1] else ui.root.context.getColor(R.color.text))
        ui.artist.text = song.artist.ifEmpty { ui.root.context.getString(R.string.unknown_artist) }
        ui.length.text = formatTime(song.durationMs)
        covers.show(song, ui.cover)
        ui.root.setOnClickListener { onPlay(song) }
        ui.root.setOnLongClickListener {
            onCut(song)
            true
        }
    }
}

/** The large title that scrolls away with the list. */
class HeaderAdapter : RecyclerView.Adapter<HeaderAdapter.Holder>() {
    class Holder(val ui: ListHeaderBinding) : RecyclerView.ViewHolder(ui.root)

    var count = 0
        set(value) {
            field = value
            notifyItemChanged(0)
        }
    var hidden = false
        set(value) {
            field = value
            notifyItemChanged(0)
        }

    override fun getItemCount() = 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ListHeaderBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.ui.root.alpha = if (hidden) 0f else 1f
        holder.ui.count.text =
            if (count == 0) "" else holder.ui.root.resources.getQuantityString(R.plurals.song_count, count, count)
    }
}
