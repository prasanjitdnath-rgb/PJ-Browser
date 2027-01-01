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
        val icon: ImageView = v.findViewById(R.id.icon)
        val title: TextView = v.findViewById(R.id.title)
        val close: ImageButton = v.findViewById(R.id.close)
        val thumb: ImageView = v.findViewById(R.id.thumb)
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
        h.title.text = t.title.ifBlank { "New tab" }
        h.thumb.setImageBitmap(t.thumb)
        val file = android.net.Uri.parse(t.url).host?.let { Favicons.file(h.icon.context, it) }
        val bmp = file?.let { android.graphics.BitmapFactory.decodeFile(it.path) }
        if (bmp != null) h.icon.setImageBitmap(bmp) else h.icon.setImageResource(R.drawable.ic_desktop)
        val active = t === current()
        h.card.setCardBackgroundColor(if (active) 0xFFA8C7FA.toInt() else 0xFF36383F.toInt())
        val fg = if (active) 0xFF0B2A5B.toInt() else 0xFFE3E5EC.toInt()
        h.title.setTextColor(fg)
        h.close.setColorFilter(fg)
    }
}
