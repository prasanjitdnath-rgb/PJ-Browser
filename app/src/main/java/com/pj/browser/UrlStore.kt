package com.pj.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Entry(val title: String, val url: String, val time: Long = 0L)

/** Small persistent list of (title, url, time) used for bookmarks and history. */
class UrlStore(ctx: Context, private val key: String, private val max: Int) {
    private val prefs = ctx.getSharedPreferences("pj_stores", Context.MODE_PRIVATE)

    @Synchronized
    fun list(): List<Entry> {
        return try {
            val arr = JSONArray(prefs.getString(key, "[]"))
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Entry(o.optString("t"), o.optString("u"), o.optLong("d", 0L))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun save(l: List<Entry>) {
        val arr = JSONArray()
        l.forEach { arr.put(JSONObject().put("t", it.title).put("u", it.url).put("d", it.time)) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    @Synchronized
    fun add(title: String, url: String) {
        val l = list().filter { it.url != url }.toMutableList()
        l.add(0, Entry(title, url, System.currentTimeMillis()))
        save(l.take(max))
    }

    @Synchronized
    fun update(oldUrl: String, title: String, url: String) =
        save(list().map { if (it.url == oldUrl) it.copy(title = title, url = url) else it })

    @Synchronized
    fun remove(url: String) = save(list().filter { it.url != url })
    @Synchronized
    fun contains(url: String) = list().any { it.url == url }
    @Synchronized
    fun clear() = save(emptyList())
}
