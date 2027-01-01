package com.pj.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Browsing History and Bookmarks pages (same professional layout, different data). */
class LibraryActivity : AppCompatActivity() {
    companion object {
        const val MODE = "mode"
        const val HISTORY = "history"
        const val BOOKMARKS = "bookmarks"
        const val RESULT_URL = "url"
        const val RESULT_HOW = "how" // load | tab | private
    }

    private lateinit var store: UrlStore
    private lateinit var adapter: EntryAdapter
    private lateinit var search: EditText
    private lateinit var empty: TextView
    private var isHistory = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_library)
        Anim.pressAll(findViewById(android.R.id.content))
        isHistory = intent.getStringExtra(MODE) != BOOKMARKS
        store = UrlStore(this, if (isHistory) "history" else "bookmarks", if (isHistory) 2000 else 5000)

        findViewById<TextView>(R.id.title).text = if (isHistory) "History" else "Bookmarks"
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnClose).setOnClickListener { finish() }
        search = findViewById(R.id.search)
        search.hint = if (isHistory) "Search history" else "Search your bookmarks"
        empty = findViewById(R.id.empty)
        empty.text = if (isHistory) "No browsing history yet" else "No bookmarks yet.\nOpen a page and tap the star in the menu."

        val del = findViewById<TextView>(R.id.btnDeleteData)
        if (isHistory) {
            del.visibility = View.VISIBLE
            del.setOnClickListener { confirmDeleteData() }
        }

        adapter = EntryAdapter(
            actionIcon = if (isHistory) R.drawable.ic_cancel else R.drawable.ic_more_vert,
            showTime = isHistory,
            onOpen = { open(it, "load") },
            onAction = { e, anchor ->
                if (isHistory) { store.remove(e.url); refresh() } else bookmarkMenu(e, anchor)
            }
        )
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { refresh() }
            override fun afterTextChanged(s: Editable?) {}
        })
        refresh()
    }

    private fun refresh() {
        val q = search.text.toString().trim().lowercase()
        val entries = store.list().filter { q.isEmpty() || it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
        val rows = ArrayList<Row>()
        if (isHistory) {
            var last = ""
            for (e in entries) {
                val label = EntryAdapter.dayLabel(e.time)
                if (label != last) { rows.add(Row.Header(label)); last = label }
                rows.add(Row.Item(e))
            }
        } else {
            entries.forEach { rows.add(Row.Item(it)) }
        }
        adapter.submit(rows)
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun open(e: Entry, how: String) {
        setResult(Activity.RESULT_OK, Intent().putExtra(RESULT_URL, e.url).putExtra(RESULT_HOW, how))
        finish()
    }

    private fun bookmarkMenu(e: Entry, anchor: View) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 0, "Edit")
        pm.menu.add(0, 2, 1, "Copy link")
        pm.menu.add(0, 3, 2, "Delete")
        pm.menu.add(0, 4, 3, "Open in new tab")
        pm.menu.add(0, 5, 4, "Open in private tab")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> edit(e)
                2 -> {
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", e.url))
                    Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
                }
                3 -> { store.remove(e.url); refresh() }
                4 -> open(e, "tab")
                5 -> open(e, "private")
            }
            true
        }
        pm.show()
    }

    private fun edit(e: Entry) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val name = EditText(this).apply { setText(e.title); hint = "Name"; setSingleLine() }
        val url = EditText(this).apply { setText(e.url); hint = "URL"; setSingleLine() }
        box.addView(name); box.addView(url)
        AlertDialog.Builder(this).setTitle("Edit bookmark").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val u = url.text.toString().trim()
                if (u.isNotEmpty()) { store.update(e.url, name.text.toString().trim(), u); refresh() }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmDeleteData() {
        AlertDialog.Builder(this).setTitle("Delete browsing data?")
            .setMessage("History, cookies, cache and site data will be removed.")
            .setPositiveButton("Delete") { _, _ ->
                store.clear()
                CookieManager.getInstance().removeAllCookies(null)
                WebStorage.getInstance().deleteAllData()
                Favicons.clear(this)
                Prefs.put("pending_clear", true)
                refresh()
                Toast.makeText(this, "Browsing data deleted", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null).show()
    }
}
