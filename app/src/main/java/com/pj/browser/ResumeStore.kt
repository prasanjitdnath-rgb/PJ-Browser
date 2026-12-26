package com.pj.browser

import android.content.Context
import android.content.SharedPreferences

/** Remembers the last playback position of videos / music so they can resume where you stopped. */
object ResumeStore {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.applicationContext.getSharedPreferences("pj_resume", Context.MODE_PRIVATE)
    }

    // parts of a video address that change on every visit (login / expiry tokens, signatures, cache busters)
    private val volatile = setOf(
        "token", "expires", "expire", "exp", "e", "signature", "sig", "s", "hash", "h", "key", "auth", "st", "md5", "t", "ts", "time",
        "timestamp", "policy", "key-pair-id", "hdnts", "hdntl", "validfrom", "validto", "nva", "nvb", "hmac", "sessionid", "session",
        "sid", "rnd", "random", "_", "r", "cb", "cachebust", "ip", "ipbits", "ei", "sparams", "lsig", "expire_at", "k", "x-amz-signature",
        "x-amz-date", "x-amz-expires", "x-amz-security-token", "x-amz-credential", "x-amz-algorithm", "x-amz-signedheaders", "start", "seek"
    )

    /** "https://www.cdn.com/v/a.mp4?id=7&token=XYZ&t=123" -> "cdn.com/v/a.mp4?id=7": the same video always gives the same key. */
    fun norm(key: String): String {
        if (!key.startsWith("http", ignoreCase = true)) return key
        return try {
            val u = android.net.Uri.parse(key)
            val host = (u.host ?: "").lowercase().removePrefix("www.")
            val q = u.queryParameterNames.filter { it.lowercase() !in volatile }.sorted()
                .joinToString("&") { it + "=" + (u.getQueryParameter(it) ?: "") }
            host + (u.path ?: "") + (if (q.isEmpty()) "" else "?$q")
        } catch (_: Exception) { key }
    }

    /** Saved position in milliseconds, or null. */
    fun get(key0: String): Long? {
        val key = norm(key0)
        val v = sp.getString(key, null) ?: sp.getString(key0, null) ?: return null
        return v.split("|").getOrNull(0)?.toLongOrNull()
    }

    fun set(key0: String, posMs: Long, durMs: Long, title: String) {
        val key = norm(key0)
        if (posMs < 5_000 || durMs <= 0) return
        if (durMs - posMs < 10_000) { clear(key); return }
        sp.edit().putString(key, "$posMs|$durMs|${System.currentTimeMillis()}|${title.replace('|', ' ')}").apply()
        trim()
    }

    fun clear(key: String) = sp.edit().remove(norm(key)).remove(key).apply()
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
