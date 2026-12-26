package com.pj.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Parcel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One tab as it was when the browser was closed. */
class SavedTab(val url: String, val title: String, val desktop: Boolean, val state: Bundle?, val thumb: Bitmap?)

class SavedSession(val tabs: List<SavedTab>, val current: Int)

/**
 * Remembers the open tabs (address, title, desktop mode, picture and the full back / forward history of every tab)
 * and which one was active, so the browser can continue exactly where it was left - like Chrome.
 * Private (incognito) tabs are never saved.
 */
object SessionStore {
    private const val MAX_TABS = 30

    private fun dir(ctx: Context) = File(ctx.filesDir, "session").apply { mkdirs() }

    private val lastThumbs = HashMap<Int, Int>()   // identity of the last written picture per tab slot (no picture is kept alive)

    private class Item(val url: String, val title: String, val desktop: Boolean, val state: ByteArray?, val thumb: Bitmap?)

    /** Call on the main thread (WebView state must be read there); the files are written in the background. */
    fun save(ctx: Context, tabs: List<Tab>, current: Tab?) {
        val app = ctx.applicationContext
        val normal = tabs.filter { !it.incognito }.takeLast(MAX_TABS)
        val items = normal.map { t ->
            var bytes: ByteArray? = null
            try {
                val b = Bundle()
                if (t.webView.saveState(b) != null) {
                    val p = Parcel.obtain()
                    try { p.writeBundle(b); bytes = p.marshall() } finally { p.recycle() }
                }
            } catch (_: Throwable) {
            }
            // a tab that was never opened (still waiting to be restored) keeps its old saved data
            if (bytes == null) bytes = t.pendingRestore?.let { encode(it.state) }
            Item(t.url, t.title, t.desktop, bytes, t.thumb)
        }
        val cur = normal.indexOf(current).let { if (it < 0) (normal.size - 1).coerceAtLeast(0) else it }
        Bg.io.execute {
            try {
                val d = dir(app)
                val keep = HashSet<String>()
                val arr = JSONArray()
                items.forEachIndexed { i, it ->
                    val sName = "tab_$i.bin"
                    val tName = "thumb_$i.jpg"
                    if (it.state != null) { File(d, sName).writeBytes(it.state); keep.add(sName) }
                    it.thumb?.let { bm ->
                        // the picture is only compressed again when it really is a new one
                        val f = File(d, tName)
                        if (lastThumbs[i] == System.identityHashCode(bm) && f.exists()) keep.add(tName)
                        else try { f.outputStream().use { o -> bm.compress(Bitmap.CompressFormat.JPEG, 55, o) }; keep.add(tName); lastThumbs[i] = System.identityHashCode(bm) } catch (_: Throwable) {}
                    }
                    arr.put(JSONObject().put("u", it.url).put("t", it.title).put("d", it.desktop)
                        .put("s", if (it.state != null) sName else "").put("i", if (keep.contains(tName)) tName else ""))
                }
                val tmp = File(d, "session.tmp")
                tmp.writeText(JSONObject().put("tabs", arr).put("cur", cur).toString())
                tmp.renameTo(File(d, "session.json"))
                keep.add("session.json")
                d.listFiles()?.forEach { f -> if (f.name !in keep) f.delete() }
            } catch (_: Throwable) {
            }
        }
    }

    fun load(ctx: Context): SavedSession? {
        return try {
            val d = dir(ctx)
            val f = File(d, "session.json")
            if (!f.exists()) return null
            val j = JSONObject(f.readText())
            val arr = j.getJSONArray("tabs")
            val tabs = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val sFile = o.optString("s")
                val tFile = o.optString("i")
                SavedTab(
                    o.optString("u"), o.optString("t", "New tab"), o.optBoolean("d"),
                    if (sFile.isNotEmpty()) decode(ctx, File(d, sFile).takeIf { it.exists() }?.readBytes()) else null,
                    if (tFile.isNotEmpty()) File(d, tFile).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) } else null
                )
            }
            if (tabs.isEmpty()) null else SavedSession(tabs, j.optInt("cur", 0).coerceIn(0, tabs.size - 1))
        } catch (_: Throwable) {
            null
        }
    }

    fun clear(ctx: Context) {
        Bg.io.execute { try { dir(ctx).listFiles()?.forEach { it.delete() } } catch (_: Throwable) {} }
    }

    private fun encode(b: Bundle?): ByteArray? {
        if (b == null) return null
        val p = Parcel.obtain()
        return try { p.writeBundle(b); p.marshall() } catch (_: Throwable) { null } finally { p.recycle() }
    }

    private fun decode(ctx: Context, bytes: ByteArray?): Bundle? {
        if (bytes == null) return null
        val p = Parcel.obtain()
        return try {
            p.unmarshall(bytes, 0, bytes.size)
            p.setDataPosition(0)
            p.readBundle(ctx.classLoader)
        } catch (_: Throwable) {
            null
        } finally {
            p.recycle()
        }
    }
}
