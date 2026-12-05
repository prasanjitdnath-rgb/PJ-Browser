package com.pj.browser

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load

/** Professional media rows: thumbnail / type icon, name, format pill, file size, preview + download buttons. */
class MediaAdapter(
    private var items: List<SniffedMedia>,
    private val onPlay: (SniffedMedia) -> Unit,
    private val onDownload: (SniffedMedia) -> Unit
) : RecyclerView.Adapter<MediaAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val icon: ImageView = v.findViewById(R.id.kindIcon)
        val name: TextView = v.findViewById(R.id.name)
        val pill: TextView = v.findViewById(R.id.formatPill)
        val size: TextView = v.findViewById(R.id.sizeText)
        val host: TextView = v.findViewById(R.id.hostText)
        val play: ImageButton = v.findViewById(R.id.btnPlay)
        val dl: ImageButton = v.findViewById(R.id.btnDownload)
    }

    fun submit(list: List<SniffedMedia>) {
        items = list
        notifyDataSetChanged()
    }

    fun notifyInfo(url: String) {
        val i = items.indexOfFirst { it.url == url }
        if (i >= 0) notifyItemChanged(i)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_media, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val m = items[position]
        h.name.text = m.name
        h.host.text = Uri.parse(m.url).host ?: ""
        h.pill.text = formatLabel(m)

        val info = MediaInfo.cached(m.url)
        h.size.text = when {
            info == null -> "Checking size\u2026"
            info.live -> "Live stream"
            info.size > 0 -> (if (info.approx) "~" else "") + Naming.fmtBytes(info.size) +
                (if (info.durationSec > 0) "  \u2022  ${duration(info.durationSec)}" else "")
            info.durationSec > 0 -> duration(info.durationSec)
            else -> "Size unknown"
        }

        if (m.kind == MediaKind.IMAGE) {
            h.thumb.visibility = View.VISIBLE
            h.icon.visibility = View.GONE
            h.thumb.load(m.url) { crossfade(true) }
            h.play.setImageResource(R.drawable.ic_visibility)
        } else {
            h.thumb.setImageDrawable(null)
            h.thumb.visibility = View.GONE
            h.icon.visibility = View.VISIBLE
            h.icon.setImageResource(if (m.kind == MediaKind.VIDEO) R.drawable.ic_movie else R.drawable.ic_music)
            h.play.setImageResource(R.drawable.ic_play)
        }
        h.play.setOnClickListener { onPlay(m) }
        h.dl.setOnClickListener { onDownload(m) }
    }

    private fun formatLabel(m: SniffedMedia): String {
        val path = m.url.substringBefore('#').substringBefore('?').lowercase()
        val ext = path.substringAfterLast('.', "")
        return when {
            ext == "m3u8" -> "HLS"
            ext.length in 2..5 -> ext.uppercase()
            else -> when (m.kind) { MediaKind.VIDEO -> "VIDEO"; MediaKind.AUDIO -> "AUDIO"; MediaKind.IMAGE -> "IMAGE"; else -> "FILE" }
        }
    }

    private fun duration(sec: Int): String =
        if (sec >= 3600) String.format("%d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60)
        else String.format("%d:%02d", sec / 60, sec % 60)
}
