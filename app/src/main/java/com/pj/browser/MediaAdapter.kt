package com.pj.browser

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load

class MediaAdapter(
    private val items: List<SniffedMedia>,
    private val onPlay: (SniffedMedia) -> Unit,
    private val onDownload: (SniffedMedia) -> Unit
) : RecyclerView.Adapter<MediaAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val icon: TextView = v.findViewById(R.id.kindIcon)
        val name: TextView = v.findViewById(R.id.name)
        val sub: TextView = v.findViewById(R.id.sub)
        val play: TextView = v.findViewById(R.id.btnPlay)
        val dl: TextView = v.findViewById(R.id.btnDownload)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_media, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val m = items[position]
        h.name.text = m.name
        val label = when (m.kind) {
            MediaKind.VIDEO -> if (m.url.substringBefore('?').lowercase().endsWith(".m3u8")) "Video stream" else "Video"
            MediaKind.AUDIO -> "Audio"
            MediaKind.IMAGE -> "Image"
            MediaKind.OTHER -> "File"
        }
        h.sub.text = "$label \u2022 ${Uri.parse(m.url).host ?: ""}"
        if (m.kind == MediaKind.IMAGE) {
            h.thumb.visibility = View.VISIBLE
            h.icon.visibility = View.GONE
            h.thumb.load(m.url) { crossfade(true) }
            h.play.text = "\uD83D\uDC41"
        } else {
            h.thumb.setImageDrawable(null)
            h.thumb.visibility = View.GONE
            h.icon.visibility = View.VISIBLE
            h.icon.text = if (m.kind == MediaKind.VIDEO) "\uD83C\uDFAC" else "\uD83C\uDFB5"
            h.play.text = "\u25B6"
        }
        h.play.setOnClickListener { onPlay(m) }
        h.dl.setOnClickListener { onDownload(m) }
    }
}
