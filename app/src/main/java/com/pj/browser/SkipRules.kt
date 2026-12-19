package com.pj.browser

import org.json.JSONArray
import org.json.JSONObject

/**
 * One auto-skip rule: on pages of [site] ("*" = every site) click the button that matches [text], the CSS [selector]
 * or the [image] keyword(s) (comma separated; matched against image / icon src, alt, title, class and background; "skipicon" = the ▶| glyph).
 * The clues are combined and scored, so a rule with several of them is more accurate.
 */
data class SkipRule(val site: String, val text: String, val selector: String, val image: String = "", val enabled: Boolean = true)

object SkipRules {
    @Volatile var version = 0
        private set

    private const val KEY = "skip_rules_json"

    private val defaults = listOf(
        SkipRule(
            "youtube.com", "Skip",
            ".ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-ad-skip-button-container button"
        ),
        SkipRule("dailymotion.com", "Skip", ""),
        SkipRule("*", "Skip ad", "", "skip-ad,skipad,skip_ad")
    )

    /** Always active (not editable): the skip buttons of the common video-ad players (Google IMA, JW Player, Video.js, ...). */
    private val builtin = listOf(
        SkipRule(
            "*", "Skip ad",
            ".videoAdUiSkipButton, .ima-skip-button, .jw-skip, .vjs-skip-button, .adSkip, .ad-skip-button, .skip-ad-button, " +
                "[class*='skip-ad'], [class*='skipAd'], [class*='SkipAd'], [id*='skip-ad'], [id*='skipAd'], [aria-label='Skip ad'], [aria-label='Skip Ads']",
            "skip-ad,skipad,skip_ad"
        )
    )

    fun list(): List<SkipRule> {
        val raw = Prefs.raw.getString(KEY, null) ?: return defaults
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                SkipRule(o.optString("s"), o.optString("t"), o.optString("q"), o.optString("i"), o.optBoolean("e", true))
            }
        } catch (_: Exception) {
            defaults
        }
    }

    fun save(rules: List<SkipRule>) {
        val arr = JSONArray()
        rules.forEach { arr.put(JSONObject().put("s", it.site).put("t", it.text).put("q", it.selector).put("i", it.image).put("e", it.enabled)) }
        Prefs.raw.edit().putString(KEY, arr.toString()).apply()
        version++
    }

    /** Real-tap fallback is only allowed on sites that have their own enabled rule (never the "*" catch-all). */
    fun allowsNativeTap(host: String): Boolean =
        list().any { it.enabled && it.site != "*" && it.site.isNotBlank() && host.contains(it.site.lowercase()) }

    fun reset() {
        Prefs.raw.edit().remove(KEY).apply()
        version++
    }

    /** JSON handed to the page script: [{site,text,sel,on}, ...] */
    fun toJson(): String {
        val arr = JSONArray()
        (list() + builtin).forEach { arr.put(JSONObject().put("site", it.site).put("text", it.text).put("sel", it.selector).put("img", it.image).put("on", it.enabled)) }
        return arr.toString()
    }
}
