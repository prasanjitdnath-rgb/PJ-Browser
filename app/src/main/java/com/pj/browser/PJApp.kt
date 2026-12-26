package com.pj.browser

import android.app.Application

class PJApp : Application() {
    /** The app gets slower when its cache folders pile up: leftovers are removed, and an oversized video cache is emptied. */
    private fun trimCaches() {
        Bg.io.execute {
            try {
                val c = cacheDir
                java.io.File(c, "pj_temp").deleteRecursively()
                val size = c.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                if (size > 600L * 1024 * 1024) java.io.File(c, "pjplayer").deleteRecursively()   // not opened yet at this point
                c.listFiles { f -> f.isFile && (f.name.startsWith("blob_") || f.name.startsWith("data_")) }?.forEach { it.delete() }
            } catch (_: Throwable) {}
        }
    }

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        ResumeStore.init(this)
        DownloadEngine.init(this)
        AdBlocker.migrate()
        AdBlocker.preload(this)
        trimCaches()
    }
}
