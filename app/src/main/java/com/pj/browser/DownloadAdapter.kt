package com.pj.browser

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load

class DownloadAdapter(
    private val onToggle: (DownloadTask) -> Unit,
    private val onRemove: (DownloadTask) -> Unit,
    private val onOpen: (DownloadTask) -> Unit,
    private val onLong: (DownloadTask) -> Unit
) : ListAdapter<DownloadTask, DownloadAdapter.VH>(Diff) {

    object Diff : DiffUtil.ItemCallback<DownloadTask>() {
        override fun areItemsTheSame(a: DownloadTask, b: DownloadTask) = a.id == b.id
        override fun areContentsTheSame(a: DownloadTask, b: DownloadTask) = a == b
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val icon: TextView = v.findViewById(R.id.kindIcon)
        val name: TextView = v.findViewById(R.id.name)
        val status: TextView = v.findViewById(R.id.status)
        val bar: ProgressBar = v.findViewById(R.id.bar)
        val toggle: TextView = v.findViewById(R.id.btnToggle)
        val remove: TextView = v.findViewById(R.id.btnRemove)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val vh = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_download, parent, false))
        fun item(): DownloadTask? = vh.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { getItem(it) }
        vh.itemView.setOnClickListener { item()?.let(onOpen) }
        vh.itemView.setOnLongClickListener { item()?.let(onLong); true }
        vh.toggle.setOnClickListener { item()?.let(onToggle) }
        vh.remove.setOnClickListener { item()?.let(onRemove) }
        return vh
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val t = getItem(position)
        h.name.text = t.fileName
        h.status.text = statusText(t)

        if (t.kind == MediaKind.IMAGE && t.state == DlState.DONE && t.savedUri != null) {
            h.thumb.visibility = View.VISIBLE; h.icon.visibility = View.GONE
            h.thumb.load(Uri.parse(t.savedUri)) { crossfade(true); placeholder(R.drawable.bg_thumb_ph); error(R.drawable.bg_thumb_ph) }
        } else {
            h.thumb.setImageDrawable(null)
            h.thumb.visibility = View.GONE; h.icon.visibility = View.VISIBLE
            h.icon.text = when (t.kind) {
                MediaKind.VIDEO -> "\uD83C\uDFAC"; MediaKind.AUDIO -> "\uD83C\uDFB5"
                MediaKind.IMAGE -> "\uD83D\uDDBC"; MediaKind.OTHER -> "\uD83D\uDCC4"
            }
        }

        val active = t.state == DlState.RUNNING || t.state == DlState.QUEUED || t.state == DlState.PAUSED
        h.bar.visibility = if (active) View.VISIBLE else View.GONE
        if (t.total > 0) {
            h.bar.isIndeterminate = false
            h.bar.progress = (t.downloaded * 100 / t.total).toInt().coerceIn(0, 100)
        } else {
            h.bar.isIndeterminate = t.state == DlState.RUNNING
        }

        when (t.state) {
            DlState.RUNNING, DlState.QUEUED -> { h.toggle.visibility = View.VISIBLE; h.toggle.text = "\u23F8" }
            DlState.PAUSED, DlState.FAILED -> { h.toggle.visibility = View.VISIBLE; h.toggle.text = "\u25B6" }
            else -> h.toggle.visibility = View.GONE
        }
        h.remove.text = "\u2715"
    }

    private fun statusText(t: DownloadTask): String {
        val pct = if (t.total > 0) (t.downloaded * 100 / t.total).toInt() else -1
        val size = when {
            t.isHls -> if (t.total > 0) "${t.downloaded}/${t.total} segments" else ""
            t.total > 0 -> "${Naming.fmtBytes(t.downloaded)} / ${Naming.fmtBytes(t.total)}"
            else -> Naming.fmtBytes(t.downloaded)
        }
        return when (t.state) {
            DlState.QUEUED -> "Queued"
            DlState.RUNNING -> if (t.note != null) "${t.note} ${if (pct >= 0) "$pct%" else ""}".trim() else {
                val eta = if (t.speedBps > 0 && t.total > 0 && !t.isHls) " \u2022 ETA " + Naming.fmtEta((t.total - t.downloaded) / t.speedBps) else ""
                val speed = if (t.speedBps > 0) " \u2022 " + Naming.fmtSpeed(t.speedBps) else ""
                listOf(if (pct >= 0) "$pct%" else "...", size).filter { it.isNotEmpty() }.joinToString(" \u2022 ") + speed + eta
            }
            DlState.PAUSED -> "Paused \u2022 " + (if (pct >= 0) "$pct%" else size)
            DlState.DONE -> "Saved \u2022 ${Naming.fmtBytes(t.total.coerceAtLeast(0))}"
            DlState.FAILED -> "Failed: ${t.error ?: "unknown error"} (tap \u25B6 to retry)"
            DlState.CANCELED -> "Canceled"
        }
    }
}
