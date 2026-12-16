package com.pj.browser

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.preference.PreferenceManager

/** Central access to Browser Settings (SharedPreferences backing the Settings screen). */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = PreferenceManager.getDefaultSharedPreferences(ctx.applicationContext)
    }

    val raw: SharedPreferences get() = sp
    fun bool(key: String, def: Boolean) = sp.getBoolean(key, def)
    fun str(key: String, def: String) = sp.getString(key, def) ?: def
    fun put(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()
    fun put(key: String, value: String) = sp.edit().putString(key, value).apply()
    fun contains(key: String) = sp.contains(key)

    // search / home
    val searchEngine: String get() = str("search_engine", "bing")
    val home: String
        get() {
            val h = str("homepage", "").trim()
            return when {
                h.isEmpty() -> MainActivity.HOME
                h.contains("://") -> h
                else -> "https://$h"
            }
        }

    fun searchUrl(query: String): String {
        val tpl = when (searchEngine) {
            "google" -> "https://www.google.com/search?q=%s"
            "ddg" -> "https://duckduckgo.com/?q=%s"
            "yahoo" -> "https://search.yahoo.com/search?p=%s"
            "brave" -> "https://search.brave.com/search?q=%s"
            "yandex" -> "https://yandex.com/search/?text=%s"
            "ecosia" -> "https://www.ecosia.org/search?q=%s"
            "startpage" -> "https://www.startpage.com/do/search?q=%s"
            "custom" -> str("search_custom", "").trim().ifEmpty { "https://www.bing.com/search?q=%s" }
            else -> "https://www.bing.com/search?q=%s"
        }
        val enc = Uri.encode(query)
        return if (tpl.contains("%s")) tpl.replace("%s", enc) else tpl + enc
    }

    // privacy
    val adBlock: Boolean get() = bool("adblock", true)
    val blockThirdPartyCookies: Boolean get() = bool("block_3p_cookies", false)
    val clearOnExit: Boolean get() = bool("clear_on_exit", false)
    val javascript: Boolean get() = bool("javascript", true)

    // display
    val fullscreen: Boolean get() = bool("fullscreen", false)
    val desktopDefault: Boolean get() = bool("desktop_default", false)
    val darkWeb: Boolean get() = bool("dark_web", false)
    val textSize: Int get() = str("text_size", "100").toIntOrNull() ?: 100

    // media
    val bgPlay: Boolean get() = bool("bg_play", false)
    val fastLoad: Boolean get() = bool("fast_load", true)
    val pageImages: Boolean get() = bool("page_images", true)
    val mediaImages: Boolean get() = bool("media_images", true)
    val mediaOnlyWorking: Boolean get() = bool("media_only_working", true)
    val usePjPlayer: Boolean get() = bool("use_pj_player", false)   // web full-screen -> PJ Player (off unless the user turns it on)
    val continueWebPos: Boolean get() = bool("pj_continue_web", false) // open PJ Player at the web page's position instead of 0:00
    val pjPlayButton: Boolean get() = bool("pj_play_btn", true)        // floating play button
    val pjFloatButton: Boolean get() = bool("pj_float_btn", true)      // floating-video (mini player) button

    // ad blocker: off / light (partly off) / strong; old on-off switch is migrated
    val adBlockMode: String get() {
        val m = str("adblock_mode", "")
        return if (m == "off" || m == "light" || m == "strong") m else if (bool("adblock", true)) "strong" else "off"
    }
    val adAllowRaw: String get() = str("adblock_allow", "")
    val autoAudio: Boolean get() = bool("auto_audio", true)
    val autoSkip: Boolean get() = bool("auto_skip", true)

    val restoreSession: Boolean get() = bool("restore_session", true)
    val searchSuggest: Boolean get() = bool("search_suggest", true)
    val slowBoost: Boolean get() = bool("slow_boost", true)           // adapt page loading to a slow connection
    val inPageMini: Boolean get() = bool("in_page_mini", true)        // in-page player floats as a mini window when the page is scrolled away
    val inPagePlayer: Boolean get() = bool("in_page_player", false)   // replace the website's player with PJ Player inside the page

    // password manager
    val savePasswords: Boolean get() = bool("save_passwords", true)
    val authFill: Boolean get() = bool("auth_fill", true)

    // live HLS recording stops when the stream ends (safety limit: 3 hours)
    val liveRecordMinutes: Int get() = 180

    // live dubbing (built-in player)
    val dubDuck: Float get() = (str("dub_duck", "20").toIntOrNull() ?: 20).coerceIn(0, 100) / 100f
    val resume: Boolean get() = bool("resume_playback", true)
    val holdEnabled: Boolean get() = bool("hold_speed_enabled", true)
    val holdSpeed: Float get() = str("hold_speed", "3").toFloatOrNull() ?: 3f
    val defaultSpeed: Float get() = str("default_speed", "1").toFloatOrNull() ?: 1f
    val connections: Int get() = (str("connections", "8").toIntOrNull() ?: 8).coerceIn(1, 32)
    val maxParallel: Int get() = (str("max_parallel", "3").toIntOrNull() ?: 3).coerceIn(1, 8)

    // network
    val dnsEnabled: Boolean get() = bool("dns_enabled", false)
    val dnsServer: String
        get() {
            val v = str("dns_server", "8.8.8.8")
            return if (v == "custom") str("dns_custom", "").trim() else v
        }
    val proxyEnabled: Boolean get() = bool("proxy_enabled", false)
    val proxyType: String get() = str("proxy_type", "http")
    val proxyHost: String get() = str("proxy_host", "").trim()
    val proxyPort: Int get() = str("proxy_port", "").trim().toIntOrNull() ?: 0

    fun fmt(f: Float): String = if (f % 1f == 0f) f.toInt().toString() else f.toString()
}
