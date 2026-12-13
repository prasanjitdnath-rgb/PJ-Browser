package com.pj.browser

import android.app.Activity
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** What the address-bar overlay needs from the browser. */
interface OmniHost {
    val activity: Activity
    fun pageUrl(): String
    fun pageTitle(): String
    fun isIncognito(): Boolean
    fun navigate(text: String)
    fun newTab(textOrUrl: String?)
    fun history(): List<Entry>
    fun bookmarks(): List<Entry>
    fun copy(text: String)
    fun share(text: String)
}

/**
 * Chrome-style address bar: tapping the bar opens a big search field with the current page (share / copy / edit)
 * and, while typing, address and search suggestions. It closes after the address is used, when you tap outside or press Back.
 */
class Omnibox(private val host: OmniHost, root: ViewGroup) {
    private class Row(val kind: Int, val text: String, val sub: String?, val url: String?) // 0 search, 1 go to address, 2 history, 3 bookmark

    private val act = host.activity
    private val ui = Handler(Looper.getMainLooper())
    private val view: View = LayoutInflater.from(act).inflate(R.layout.omni_overlay, root, false)
    private val edit: EditText = view.findViewById(R.id.omniEdit)
    private val clear: ImageButton = view.findViewById(R.id.omniClear)
    private val page: View = view.findViewById(R.id.omniPage)
    private val list: RecyclerView = view.findViewById(R.id.omniList)

    private var rows: List<Row> = emptyList()
    private var remote: List<String> = emptyList()
    private var histCache: List<Entry> = emptyList()
    private var bookCache: List<Entry> = emptyList()
    private var suppress = false
    private val remoteRun = Runnable { fetchRemote() }

    val isOpen: Boolean get() = view.visibility == View.VISIBLE

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_omni, parent, false)) {}

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
            val r = rows[pos]
            val v = h.itemView
            v.findViewById<ImageView>(R.id.oIcon).setImageResource(
                when (r.kind) { 1 -> R.drawable.ic_globe; 2 -> R.drawable.ic_history; 3 -> R.drawable.ic_star; else -> R.drawable.ic_search }
            )
            v.findViewById<TextView>(R.id.oText).text = r.text
            val sub = v.findViewById<TextView>(R.id.oSub)
            sub.visibility = if (r.sub.isNullOrEmpty()) View.GONE else View.VISIBLE
            sub.text = r.sub
            v.setOnClickListener {
                val go = r.url ?: r.text
                close()
                host.navigate(go)
            }
            v.findViewById<View>(R.id.oFill).setOnClickListener {
                edit.setText(r.url ?: r.text)
                edit.setSelection(edit.text.length)
            }
        }
    }

    init {
        root.addView(view, 1)
        list.layoutManager = LinearLayoutManager(act)
        list.adapter = adapter
        view.setOnClickListener { close() } // tap outside = back to the normal bar
        view.findViewById<View>(R.id.omniColumn).isClickable = false

        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!suppress) onTyped(s?.toString() ?: "")
            }
        })
        edit.setOnEditorActionListener { _, id, e ->
            if (id == EditorInfo.IME_ACTION_GO || id == EditorInfo.IME_ACTION_DONE || (e != null && e.keyCode == android.view.KeyEvent.KEYCODE_ENTER)) {
                val t = edit.text.toString()
                if (t.isNotBlank()) { close(); host.navigate(t) }
                true
            } else false
        }
        clear.setOnClickListener { edit.setText("") }
        view.findViewById<View>(R.id.omniPlus).setOnClickListener {
            val t = edit.text.toString()
            close()
            host.newTab(t.ifBlank { null })
        }
        view.findViewById<View>(R.id.omniShare).setOnClickListener { host.share(host.pageUrl()); close() }
        view.findViewById<View>(R.id.omniCopy).setOnClickListener { host.copy(host.pageUrl()); close() }
        view.findViewById<View>(R.id.omniEditUrl).setOnClickListener {
            edit.setText(host.pageUrl())
            edit.selectAll()
        }
    }

    fun open() {
        if (isOpen) return
        suppress = true
        edit.setText("")
        suppress = false
        remote = emptyList()
        histCache = host.history()
        bookCache = host.bookmarks()
        val url = host.pageUrl()
        val showPage = url.isNotEmpty() && !url.startsWith("file:") && !url.startsWith("about:") && !url.startsWith("pj:")
        page.visibility = if (showPage) View.VISIBLE else View.GONE
        if (showPage) {
            view.findViewById<TextView>(R.id.omniPageTitle).text = host.pageTitle().ifBlank { Uri.parse(url).host ?: url }
            view.findViewById<TextView>(R.id.omniPageUrl).text = url.removePrefix("https://").removePrefix("http://").trimEnd('/')
            val fav = view.findViewById<ImageView>(R.id.omniFav)
            val f = Favicons.file(act, Uri.parse(url).host)
            val bm = f?.let { try { BitmapFactory.decodeFile(it.path) } catch (_: Throwable) { null } }
            if (bm != null) { fav.setPadding(0, 0, 0, 0); fav.setImageBitmap(bm) }
            else { fav.setPadding(12, 12, 12, 12); fav.setImageResource(R.drawable.ic_globe) }
        }
        rows = emptyList()
        adapter.notifyDataSetChanged()
        list.visibility = View.GONE
        clear.visibility = View.GONE
        Anim.fadeIn(view, 180, 0.98f)
        edit.requestFocus()
        edit.post { (act.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT) }
    }

    fun close() {
        if (!isOpen) return
        ui.removeCallbacks(remoteRun)
        Suggest.cancel()
        (act.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(edit.windowToken, 0)
        edit.clearFocus()
        Anim.fadeOut(view, 140)
    }

    // ------------------------------------------------------------------ suggestions

    private fun looksLikeUrl(t: String) =
        Regex("^(https?://|www\\.)", RegexOption.IGNORE_CASE).containsMatchIn(t) || (!t.contains(' ') && t.contains('.') && !t.endsWith("."))

    private fun onTyped(text: String) {
        clear.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        ui.removeCallbacks(remoteRun)
        if (text.isBlank()) {
            Suggest.cancel()
            remote = emptyList()
            page.visibility = if (host.pageUrl().isNotEmpty() && !host.pageUrl().startsWith("file:")) View.VISIBLE else View.GONE
            list.visibility = View.GONE
            return
        }
        page.visibility = View.GONE
        rebuild(text)
        if (!host.isIncognito() && !text.startsWith("http")) ui.postDelayed(remoteRun, 150)
    }

    private fun fetchRemote() {
        val t = edit.text.toString()
        if (t.isBlank()) return
        Suggest.fetch(t) { l ->
            if (isOpen && edit.text.toString() == t) { remote = l; rebuild(t) }
        }
    }

    private fun rebuild(text: String) {
        val q = text.trim()
        val out = ArrayList<Row>()
        out.add(if (looksLikeUrl(q)) Row(1, q, "Go to this address", q) else Row(0, q, null, null))
        val lower = q.lowercase()
        val seen = HashSet<String>()
        // addresses you already know (bookmarks first, then history)
        val local = ArrayList<Row>()
        bookCache.forEach { e ->
            if (local.size < 3 && (e.url.lowercase().contains(lower) || e.title.lowercase().contains(lower)) && seen.add(e.url))
                local.add(Row(3, e.title.ifBlank { e.url }, e.url.removePrefix("https://").removePrefix("http://").trimEnd('/'), e.url))
        }
        histCache.forEach { e ->
            if (local.size < 4 && (e.url.lowercase().contains(lower) || e.title.lowercase().contains(lower)) && seen.add(e.url))
                local.add(Row(2, e.title.ifBlank { e.url }, e.url.removePrefix("https://").removePrefix("http://").trimEnd('/'), e.url))
        }
        out.addAll(local)
        remote.forEach { s -> if (!s.equals(q, true)) out.add(Row(0, s, null, null)) }
        rows = out
        adapter.notifyDataSetChanged()
        list.visibility = View.VISIBLE
    }
}
