package com.pj.browser

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/** One shared disk cache for PJ Player (plain video / audio files): seeking back and replaying never downloads twice. */
@OptIn(UnstableApi::class)
object PlayerCache {
    @Volatile private var cache: SimpleCache? = null

    fun get(ctx: Context): SimpleCache? {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            return try {
                val dir = File(ctx.applicationContext.cacheDir, "pjplayer")
                SimpleCache(dir, LeastRecentlyUsedCacheEvictor(300L * 1024 * 1024), StandaloneDatabaseProvider(ctx.applicationContext)).also { cache = it }
            } catch (_: Throwable) {
                null // a second process / locked folder: just play without the cache
            }
        }
    }
}
