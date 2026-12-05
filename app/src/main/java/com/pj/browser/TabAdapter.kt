package com.pj.browser

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView

/** Grid card adapter for the multi-tab view. */
class TabAdapter(
    private val tabs: () -> List<Tab>,
    private val current: () -> Tab?,
    private val onSelect: (Tab) -> Unit,
    private val onClose: (Tab) -> Unit
) : RecyclerView.Adapter<TabAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val card: MaterialCardView = v.findViewById(R.id.card)
        val title: TextView = v.findViewById(R.id.title)
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val close: ImageButton = v.findViewById(R.id.close)
        val badge: TextView = v.findViewById(R.id.badgePrivate)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val vh = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_tab, parent, false))
        fun tab(): Tab? = vh.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { tabs().getOrNull(it) }
        vh.card.setOnClickListener { tab()?.let(onSelect) }
        vh.close.setOnClickListener { tab()?.let(onClose) }
        return vh
    }

    override fun getItemCount() = tabs().size

    override fun onBindViewHolder(h: VH, position: Int) {
        val t = tabs()[position]
        h.title.text = t.title.ifBlank { t.url.ifBlank { "New tab" } }
        h.thumb.setImageBitmap(t.thumb)
        h.badge.visibility = if (t.incognito) View.VISIBLE else View.GONE
        val dp = h.itemView.resources.displayMetrics.density
        h.card.strokeWidth = if (t === current()) (3 * dp).toInt() else 0
    }
}
