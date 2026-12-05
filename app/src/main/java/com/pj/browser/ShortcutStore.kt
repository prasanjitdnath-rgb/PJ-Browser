package com.pj.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Shortcut(val name: String, val url: String, val emoji: String = "")

/** Home page shortcuts that can be added, edited and deleted. */
object ShortcutStore {
    @Volatile var version = 0
        private set

    private val defaults = listOf(
        Shortcut("Wikipedia", "https://en.wikipedia.org", "\uD83D\uDCDA"),
        Shortcut("Archive", "https://archive.org", "\uD83C\uDFDB\uFE0F"),
        Shortcut("Commons", "https://commons.wikimedia.org", "\uD83D\uDDBC\uFE0F"),
        Shortcut("Jamendo", "https://www.jamendo.com", "\uD83C\uDFB5"),
        Shortcut("Pixabay", "https://pixabay.com", "\uD83D\uDCF7"),
        Shortcut("Pexels", "https://www.pexels.com", "\uD83C\uDFAC"),
        Shortcut("News", "https://news.ycombinator.com", "\uD83D\uDCF0"),
        Shortcut("Bing", "https://www.bing.com", "\uD83D\uDD0E")
    )

    private fun sp(ctx: Context) = ctx.getSharedPreferences("pj_shortcuts", Context.MODE_PRIVATE)

    fun norm(u: String) = u.trim().lowercase().trimEnd('/')

    fun list(ctx: Context): List<Shortcut> {
        val raw = sp(ctx).getString("list", null) ?: return defaults
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Shortcut(o.optString("n"), o.optString("u"), o.optString("e"))
            }
        } catch (_: Exception) {
            defaults
        }
    }

    private fun save(ctx: Context, l: List<Shortcut>) {
        val arr = JSONArray()
        l.forEach { arr.put(JSONObject().put("n", it.name).put("u", it.url).put("e", it.emoji)) }
        sp(ctx).edit().putString("list", arr.toString()).apply()
        version++
    }

    fun find(ctx: Context, url: String): Shortcut? = list(ctx).firstOrNull { norm(it.url) == norm(url) }

    fun add(ctx: Context, name: String, url: String) = save(ctx, list(ctx) + Shortcut(name, url))

    fun update(ctx: Context, old: Shortcut, name: String, url: String) =
        save(ctx, list(ctx).map { if (norm(it.url) == norm(old.url)) Shortcut(name, url, if (url == old.url) old.emoji else "") else it })

    fun remove(ctx: Context, s: Shortcut) = save(ctx, list(ctx).filter { norm(it.url) != norm(s.url) })

    fun reset(ctx: Context) {
        sp(ctx).edit().remove("list").apply()
        version++
    }

    fun normalizeUrl(input: String): String {
        val u = input.trim()
        return if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*").matches(u)) u else "https://$u"
    }
}
