package com.pj.browser

import android.content.Context
import android.net.Uri
import android.text.TextUtils
import android.util.Base64

/** Builds the PJ Browser start page with the user's editable shortcuts. */
object HomePage {
    private val palette = listOf("#5C6BC0", "#26A69A", "#EF6C00", "#8E24AA", "#3949AB", "#00897B", "#D81B60")

    private val brand = mapOf(
        "google" to "#4285F4", "bing" to "#00809D", "youtube" to "#FF0000", "dailymotion" to "#0066DC",
        "facebook" to "#1877F2", "instagram" to "#E1306C", "x" to "#111111", "whatsapp" to "#25D366",
        "wikipedia" to "#636466", "reddit" to "#FF4500", "amazon" to "#FF9900", "flipkart" to "#2874F0"
    )

    private fun colorFor(host: String): String {
        val key = host.removePrefix("www.").removePrefix("m.").removePrefix("web.").substringBefore('.')
        return brand[key] ?: palette[(host.hashCode() and 0x7fffffff) % palette.size]
    }

    fun render(ctx: Context): String {
        val template = ctx.assets.open("home.html").bufferedReader().use { it.readText() }
        val sb = StringBuilder()
        for (s in ShortcutStore.list(ctx)) {
            val host = Uri.parse(s.url).host ?: s.url
            val name = TextUtils.htmlEncode(s.name.ifBlank { host })
            val href = TextUtils.htmlEncode(s.url)
            val icon = Favicons.file(ctx, host)
            val inner = when {
                icon != null -> {
                    val b64 = Base64.encodeToString(icon.readBytes(), Base64.NO_WRAP)
                    "<span style=\"background-image:url(data:image/png;base64,$b64)\"></span>"
                }
                s.emoji.isNotEmpty() -> "<span>${s.emoji}</span>"
                else -> {
                    val c = colorFor(host)
                    val letter = TextUtils.htmlEncode(host.removePrefix("www.").take(1).uppercase())
                    "<span><i class=\"ltr\" style=\"color:$c\">$letter</i></span>"
                }
            }
            sb.append("    <a href=\"$href\">$inner$name</a>\n")
        }
        sb.append("    <a href=\"pj://addshortcut\"><span>\uFF0B</span>Add</a>\n")
        var html = template.replace(Regex("<!--TILES-->[\\s\\S]*?<!--/TILES-->"), Regex.escapeReplacement(sb.toString()))
        html = if (NewsFeed.enabled()) {
            html.replace("__NEWS_TITLE__", TextUtils.htmlEncode(NewsFeed.title()))
                .replace("__NEWS_AUTO__", NewsFeed.autoLoad().toString())
                .replace("__NEWS_AD__", org.json.JSONObject.quote(NewsFeed.adCode()).replace("</", "<\\/"))
        } else html.replace(Regex("<!--NEWS-->[\\s\\S]*?<!--/NEWS-->"), "")
        return html
    }
}
