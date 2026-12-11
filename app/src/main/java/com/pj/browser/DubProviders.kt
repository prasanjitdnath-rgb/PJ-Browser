package com.pj.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The kinds of speech-to-speech (STS) streaming services PJ Player can talk to. */
enum class StsType(val label: String, val defaultModel: String, val modelHint: String) {
    OPENAI_TRANSLATE("OpenAI Realtime Translation", "gpt-realtime-translate", "gpt-realtime-translate"),
    OPENAI_REALTIME("OpenAI-style Realtime (voice model)", "gpt-realtime-2.1", "gpt-realtime-2.1  (also xAI / Azure style servers: set the address)"),
    GEMINI_LIVE("Google Gemini Live", "gemini-4-live", "gemini-4-live  (or gemini-3.8-live)");

    /** Languages the service can speak. OpenAI's dedicated translator has a fixed list (no Bengali); the others follow instructions. */
    fun supports(lang: String): Boolean = when (this) {
        OPENAI_TRANSLATE -> lang in setOf("es", "pt", "fr", "ja", "ru", "zh", "de", "ko", "hi", "id", "vi", "it", "en")
        else -> true
    }
}

class StsProvider(
    val id: String,
    var name: String,
    var type: StsType,
    var apiKey: String,
    var model: String,
    var url: String,     // optional: replaces the default server address
    var voice: String,   // optional (OpenAI-style voice models)
    var enabled: Boolean
)

/**
 * The user's list of speech-to-speech providers. Order = priority (first is tried first, the next ones take over
 * when it fails). API keys are stored encrypted with the Android Keystore key.
 */
object DubProviders {
    private const val KEY = "dub_providers"

    fun list(): MutableList<StsProvider> {
        val raw = Prefs.raw.getString(KEY, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                val id = o.optString("id")
                val key = Vault.unseal(o.optString("k"), "sts:$id") ?: ""
                StsProvider(
                    id, o.optString("n"), StsType.values().firstOrNull { t -> t.name == o.optString("t") } ?: StsType.OPENAI_REALTIME,
                    key, o.optString("m"), o.optString("u"), o.optString("v"), o.optBoolean("e", true)
                )
            }.toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun save(list: List<StsProvider>) {
        val arr = JSONArray()
        for (p in list) {
            val sealed = try { if (p.apiKey.isEmpty()) "" else Vault.seal(p.apiKey, "sts:${p.id}") } catch (_: Exception) { "" }
            arr.put(JSONObject().put("id", p.id).put("n", p.name).put("t", p.type.name).put("k", sealed)
                .put("m", p.model).put("u", p.url).put("v", p.voice).put("e", p.enabled))
        }
        Prefs.raw.edit().putString(KEY, arr.toString()).apply()
    }

    fun newProvider(type: StsType) = StsProvider(UUID.randomUUID().toString(), type.label, type, "", type.defaultModel, "", "", true)

    /** Providers that can be used now for [lang], in priority order. */
    fun active(lang: String): List<StsProvider> = list().filter { it.enabled && it.apiKey.isNotBlank() && it.type.supports(lang) }

    fun hasAny(): Boolean = list().any { it.enabled && it.apiKey.isNotBlank() }
}


/** Builds the Gemini Live WebSocket address from whatever the user typed (nothing, a host, a half address, a full address). */
object GeminiUrl {
    private const val HOST = "generativelanguage.googleapis.com"

    /** [version] is "v1beta" (standard) or "v1alpha" (tried when the first answers 404). */
    fun build(raw: String, version: String): String {
        var u = raw.trim().substringBefore('?').trimEnd('/')
        if (u.isEmpty()) return std(HOST, version)
        u = u.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
        if (!u.startsWith("ws://") && !u.startsWith("wss://")) u = "wss://" + u.removePrefix("//")
        val rest = u.substringAfter("://")
        val host = rest.substringBefore('/')
        val path = rest.substringAfter('/', "")
        return if (path.contains("BidiGenerateContent")) {
            // a complete address: only swap the API version when we are retrying with another one
            val swapped = path.replace(Regex("\\.v1(alpha|beta)?\\."), ".$version.")
            u.substringBefore("://") + "://" + host + "/" + swapped
        } else {
            std(host, version) // "wss://generativelanguage.googleapis.com", ".../ws", ".../ws/..." and similar half addresses
        }
    }

    private fun std(host: String, version: String) =
        "wss://$host/ws/google.ai.generativelanguage.$version.GenerativeService.BidiGenerateContent"
}
