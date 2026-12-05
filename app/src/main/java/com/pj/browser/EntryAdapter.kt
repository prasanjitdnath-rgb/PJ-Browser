package com.pj.browser

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

sealed interface Row {
    data class Header(val text: String) : Row
    data class Item(val entry: Entry) : Row
}

/** Chrome-style list for History and Bookmarks: favicon tile, title, site, trailing action. */
class EntryAdapter(
    private val actionIcon: Int,
    private val showTime: Boolean,
    private val onOpen: (Entry) -> Unit,
    private val onAction: (Entry, View) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var rows: List<Row> = emptyList()

    fun submit(list: List<Row>) {
        rows = list
        notifyDataSetChanged()
    }

    class HeaderVH(v: View) : RecyclerView.ViewHolder(v)
    class ItemVH(v: View) : RecyclerView.ViewHolder(v) {
        val favicon: ImageView = v.findViewById(R.id.favicon)
        val letter: TextView = v.findViewById(R.id.letter)
        val title: TextView = v.findViewById(R.id.title)
        val sub: TextView = v.findViewById(R.id.sub)
        val action: ImageButton = v.findViewById(R.id.action)
    }

    override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1
    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return if (viewType == 0) HeaderVH(inf.inflate(R.layout.item_header, parent, false))
        else ItemVH(inf.inflate(R.layout.item_entry, parent, false))
    }

    override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
        when (val r = rows[position]) {
            is Row.Header -> (h.itemView as TextView).text = r.text
            is Row.Item -> bind(h as ItemVH, r.entry)
        }
    }

    private val palette = intArrayOf(0xFF5C6BC0.toInt(), 0xFF26A69A.toInt(), 0xFFEF6C00.toInt(), 0xFF8E24AA.toInt(), 0xFF3949AB.toInt(), 0xFF00897B.toInt(), 0xFFD81B60.toInt())

    private fun bind(h: ItemVH, e: Entry) {
        val host = Uri.parse(e.url).host ?: e.url
        h.title.text = e.title.ifBlank { host }
        h.sub.text = if (showTime && e.time > 0) host + "  \u2022  " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(e.time)) else host

        val icon = Favicons.file(h.itemView.context, host)
        if (icon != null) {
            h.favicon.visibility = View.VISIBLE
            h.letter.visibility = View.GONE
            h.favicon.load(icon)
        } else {
            h.favicon.setImageDrawable(null)
            h.favicon.visibility = View.GONE
            h.letter.visibility = View.VISIBLE
            h.letter.text = host.removePrefix("www.").firstOrNull()?.uppercase() ?: "?"
            h.letter.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette[(host.hashCode() and 0x7fffffff) % palette.size])
            }
        }
        h.action.setImageResource(actionIcon)
        h.itemView.setOnClickListener { onOpen(e) }
        h.action.setOnClickListener { onAction(e, it) }
    }

    companion object {
        fun dayLabel(t: Long): String {
            if (t <= 0) return "Earlier"
            val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            val day = 24L * 60 * 60 * 1000
            val d = Date(t)
            return when {
                t >= today -> "Today - " + SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(d)
                t >= today - day -> "Yesterday - " + SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(d)
                else -> SimpleDateFormat("EEE, d MMM yyyy", Locale.getDefault()).format(d)
            }
        }
    }
}
