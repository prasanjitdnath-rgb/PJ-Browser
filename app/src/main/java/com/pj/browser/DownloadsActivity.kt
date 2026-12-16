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
        Anim.pressAll(findViewById(android.R.id.content))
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
                DownloadEngine.tasks.collect { all ->
                    val tasks = all.filter { !it.temp }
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
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        labels.add("Remove from list"); actions.add { DownloadEngine.remove(t.id, false) }
        labels.add("Delete file too"); actions.add { DownloadEngine.remove(t.id, true) }
        if (t.state == DlState.DONE && t.kind == MediaKind.VIDEO && t.savedUri != null) {
            labels.add("Extract audio (M4A / MP3)")
            actions.add {
                DownloadEngine.enqueue(t.savedUri, t.fileName, MediaKind.AUDIO, null, null, null, audioOnly = true)
                Toast.makeText(this, "Extracting audio\u2026", Toast.LENGTH_SHORT).show()
            }
        }
        labels.add("Copy link")
        actions.add {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", t.url))
            Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
        }
        AlertDialog.Builder(this).setTitle(t.fileName)
            .setItems(labels.toTypedArray()) { _, i -> actions[i]() }
            .show()
    }
}
