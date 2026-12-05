package com.pj.browser

import android.content.Context
import android.net.Uri
import android.text.TextUtils
import android.util.Base64

/** Builds the PJ Browser start page with the user's editable shortcuts. */
object HomePage {
    private val palette = listOf("#5C6BC0", "#26A69A", "#EF6C00", "#8E24AA", "#3949AB", "#00897B", "#D81B60")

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
                    val c = palette[(host.hashCode() and 0x7fffffff) % palette.size]
                    val letter = TextUtils.htmlEncode(host.removePrefix("www.").take(1).uppercase())
                    "<span><i class=\"ltr\" style=\"color:$c\">$letter</i></span>"
                }
            }
            sb.append("    <a href=\"$href\">$inner$name</a>\n")
        }
        sb.append("    <a href=\"pj://addshortcut\"><span>\uFF0B</span>Add</a>\n")
        return template.replace(Regex("<!--TILES-->[\\s\\S]*?<!--/TILES-->"), Regex.escapeReplacement(sb.toString()))
    }
}
