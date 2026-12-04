package com.pj.browser

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.launch

class DownloadsActivity : AppCompatActivity() {

    private val adapter = DownloadAdapter(
        onToggle = { t ->
            if (t.state == DlState.RUNNING || t.state == DlState.QUEUED) DownloadEngine.pause(t.id)
            else DownloadEngine.resume(t.id)
        },
        onRemove = { t -> DownloadEngine.remove(t.id, deleteFile = false) },
        onOpen = { t -> open(t) },
        onLong = { t -> showOptions(t) }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_downloads)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "Downloads"

        val list = findViewById<RecyclerView>(R.id.list)
        val empty = findViewById<TextView>(R.id.empty)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DownloadEngine.tasks.collect { tasks ->
                    adapter.submitList(tasks.reversed())
                    empty.visibility = if (tasks.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Clear finished").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> DownloadEngine.clearFinished()
            android.R.id.home -> finish()
        }
        return true
    }

    private fun open(t: DownloadTask) {
        val uri = t.savedUri ?: return
        if (t.state != DlState.DONE) return
        if (t.kind != MediaKind.OTHER) {
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .putExtra("uri", uri).putExtra("kind", t.kind.name).putExtra("title", t.fileName)
            )
        } else {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(Uri.parse(uri), Naming.mimeFor(t.fileName, null, t.kind))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
            } catch (e: Exception) {
                Toast.makeText(this, "No app can open this file. Find it in Downloads/PJ Browser.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showOptions(t: DownloadTask) {
        val options = arrayOf("Remove from list", "Delete file too", "Copy link")
        AlertDialog.Builder(this).setTitle(t.fileName).setItems(options) { _, i ->
            when (i) {
                0 -> DownloadEngine.remove(t.id, false)
                1 -> DownloadEngine.remove(t.id, true)
                2 -> {
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("link", t.url))
                    Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
                }
            }
        }.show()
    }
}
