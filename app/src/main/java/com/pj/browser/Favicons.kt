package com.pj.browser

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream

/** Stores small site icons (from WebView) so History / Bookmarks can show them. */
object Favicons {
    private fun dir(ctx: Context) = File(ctx.filesDir, "favicons").apply { mkdirs() }
    private fun name(host: String) = host.lowercase().removePrefix("www.").replace(Regex("[^a-z0-9.-]"), "_") + ".png"

    fun save(ctx: Context, host: String?, icon: Bitmap?) {
        if (host.isNullOrBlank() || icon == null) return
        val f = File(dir(ctx), name(host))
        if (f.exists()) return
        val scaled = try { Bitmap.createScaledBitmap(icon, 64, 64, true) } catch (_: Exception) { return }
        Bg.io.execute {
            try {
                FileOutputStream(f).use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } catch (_: Exception) {
            }
        }
    }

    fun file(ctx: Context, host: String?): File? {
        if (host.isNullOrBlank()) return null
        val f = File(dir(ctx), name(host))
        return if (f.exists()) f else null
    }

    fun clear(ctx: Context) {
        dir(ctx).listFiles()?.forEach { it.delete() }
    }
}
