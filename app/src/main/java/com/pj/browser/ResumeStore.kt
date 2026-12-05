package com.pj.browser

import android.content.Context
import android.content.SharedPreferences

/** Remembers the last playback position of videos / music so they can resume where you stopped. */
object ResumeStore {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.applicationContext.getSharedPreferences("pj_resume", Context.MODE_PRIVATE)
    }

    /** Saved position in milliseconds, or null. */
    fun get(key: String): Long? {
        val v = sp.getString(key, null) ?: return null
        return v.split("|").getOrNull(0)?.toLongOrNull()
    }

    fun set(key: String, posMs: Long, durMs: Long, title: String) {
        if (posMs < 5_000 || durMs <= 0) return
        if (durMs - posMs < 10_000) { clear(key); return }
        sp.edit().putString(key, "$posMs|$durMs|${System.currentTimeMillis()}|${title.replace('|', ' ')}").apply()
        trim()
    }

    fun clear(key: String) = sp.edit().remove(key).apply()
    fun clearAll() = sp.edit().clear().apply()

    private fun trim() {
        val all = sp.all
        if (all.size <= 400) return
        val oldest = all.entries
            .mapNotNull { e -> (e.value as? String)?.split("|")?.getOrNull(2)?.toLongOrNull()?.let { e.key to it } }
            .sortedBy { it.second }
            .take(60)
        val ed = sp.edit()
        oldest.forEach { ed.remove(it.first) }
        ed.apply()
    }

    fun fmt(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format("%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        else String.format("%d:%02d", s / 60, s % 60)
    }
}
