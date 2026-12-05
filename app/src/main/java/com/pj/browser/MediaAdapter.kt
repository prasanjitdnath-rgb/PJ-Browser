package com.pj.browser

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load

/**
 * Media rows with live download state: Download -> (progress + speed, Pause) -> Resume ->
 * Done (green check) + Play/View.
 */
class MediaAdapter(
    private var items: List<SniffedMedia>,
    private val onPlay: (SniffedMedia, DownloadTask?) -> Unit,
    private val onAction: (SniffedMedia, DownloadTask?) -> Unit
) : RecyclerView.Adapter<MediaAdapter.VH>() {

    private var tasks: Map<String, DownloadTask> = emptyMap()

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val icon: ImageView = v.findViewById(R.id.kindIcon)
        val name: TextView = v.findViewById(R.id.name)
        val pill: TextView = v.findViewById(R.id.formatPill)
        val size: TextView = v.findViewById(R.id.sizeText)
        val host: TextView = v.findViewById(R.id.hostText)
        val progress: ProgressBar = v.findViewById(R.id.dlProgress)
        val play: ImageButton = v.findViewById(R.id.btnPlay)
        val dl: ImageButton = v.findViewById(R.id.btnDownload)
    }

    fun submit(list: List<SniffedMedia>) {
        items = list
        notifyDataSetChanged()
    }

    fun submitTasks(list: List<DownloadTask>) {
        tasks = list.associateBy { it.url }
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount, "state")
    }

    fun notifyInfo(url: String) {
        val i = items.indexOfFirst { it.url == url }
        if (i >= 0) notifyItemChanged(i, "state")
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_media, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) onBindViewHolder(h, position) else bindState(h, items[position])
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val m = items[position]
        h.name.text = m.name
        h.host.text = Uri.parse(m.url).host ?: ""
        h.pill.text = formatLabel(m)
        if (m.kind == MediaKind.IMAGE) {
            h.thumb.visibility = View.VISIBLE
            h.icon.visibility = View.GONE
            h.thumb.load(m.url) { crossfade(true) }
        } else {
            h.thumb.setImageDrawable(null)
            h.thumb.visibility = View.GONE
            h.icon.visibility = View.VISIBLE
            h.icon.setImageResource(if (m.kind == MediaKind.VIDEO) R.drawable.ic_movie else R.drawable.ic_music)
        }
        bindState(h, m)
    }

    private fun bindState(h: VH, m: SniffedMedia) {
        val t = tasks[m.url]
        val info = MediaInfo.cached(m.url)
        val state = t?.state

        // size / progress text
        h.size.text = when (state) {
            DlState.RUNNING -> {
                val k = t!!
                val pct = if (k.total > 0) " \u2022 ${(k.downloaded * 100 / k.total).toInt()}%" else ""
                val sz = when {
                    k.isHls -> ""
                    k.total > 0 -> "${Naming.fmtBytes(k.downloaded)} / ${Naming.fmtBytes(k.total)}"
                    else -> Naming.fmtBytes(k.downloaded)
                }
                val speed = if (k.speedBps > 0) "  \u2022  " + Naming.fmtSpeed(k.speedBps) else ""
                (if (sz.isEmpty()) "Downloading" else sz) + pct + speed
            }
            DlState.QUEUED -> "Waiting\u2026"
            DlState.PAUSED -> "Paused" + if (t!!.total > 0) " \u2022 ${(t.downloaded * 100 / t.total).toInt()}%" else ""
            DlState.DONE -> "Saved \u2022 ${Naming.fmtBytes(t!!.total.coerceAtLeast(0))}"
            DlState.FAILED -> "Failed \u2022 tap \u21BB to retry"
            else -> when {
                info == null -> "Checking size\u2026"
                info.live -> "Live stream"
                info.size > 0 -> (if (info.approx) "~" else "") + Naming.fmtBytes(info.size) +
                    (if (info.durationSec > 0) "  \u2022  ${duration(info.durationSec)}" else "")
                info.durationSec > 0 -> duration(info.durationSec)
                else -> "Size unknown"
            }
        }

        // progress bar
        val active = state == DlState.RUNNING || state == DlState.QUEUED || state == DlState.PAUSED
        h.progress.visibility = if (active) View.VISIBLE else View.GONE
        if (active) {
            if (t != null && t.total > 0) {
                h.progress.isIndeterminate = false
                h.progress.progress = (t.downloaded * 100 / t.total).toInt().coerceIn(0, 100)
            } else {
                h.progress.isIndeterminate = state == DlState.RUNNING
            }
        }

        // buttons
        when (state) {
            DlState.RUNNING, DlState.QUEUED -> { h.dl.setBackgroundResource(R.drawable.bg_circle_blue); h.dl.setImageResource(R.drawable.ic_pause); h.dl.contentDescription = "Pause" }
            DlState.PAUSED -> { h.dl.setBackgroundResource(R.drawable.bg_circle_blue); h.dl.setImageResource(R.drawable.ic_play); h.dl.contentDescription = "Resume" }
            DlState.FAILED -> { h.dl.setBackgroundResource(R.drawable.bg_circle_blue); h.dl.setImageResource(R.drawable.ic_refresh); h.dl.contentDescription = "Retry" }
            DlState.DONE -> { h.dl.setBackgroundResource(R.drawable.bg_circle_green); h.dl.setImageResource(R.drawable.ic_check_circle); h.dl.contentDescription = "Done" }
            else -> { h.dl.setBackgroundResource(R.drawable.bg_circle_blue); h.dl.setImageResource(R.drawable.ic_download); h.dl.contentDescription = "Download" }
        }
        h.play.setImageResource(if (m.kind == MediaKind.IMAGE) R.drawable.ic_visibility else R.drawable.ic_play)
        h.play.contentDescription = if (state == DlState.DONE) (if (m.kind == MediaKind.IMAGE) "View" else "Play") else "Preview"
        h.play.setOnClickListener { onPlay(m, t) }
        h.dl.setOnClickListener { onAction(m, t) }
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
