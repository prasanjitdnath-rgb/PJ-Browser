package com.pj.browser

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/**
 * Live dubbing (phase 1): listens to the built-in player's audio through [DubTap], cuts it into 3-8 s pieces at
 * pauses, sends each piece to a Whisper-compatible speech-to-text API, translates the text to Hindi / Bengali
 * (ML Kit on-device, or the cloud chat model) and speaks it with Android text-to-speech while the original sound is
 * turned down. [target] is "hi" or "bn".
 *
 * The recogniser sits behind [transcribe] so an offline engine can be plugged in later (phase 3).
 */
class Dubber(
    private val ctx: Context,
    private val tap: DubTap,
    private val setVolume: (Float) -> Unit, // always called on the main thread
    private val info: (String) -> Unit,     // always called on the main thread
    val target: String
) {
    private class Raw(val data: ByteArray, val rate: Int, val ch: Int)
    private class Stt(val text: String, val lang: String, val noSpeech: Double)
    private class DubError(msg: String) : Exception(msg)

    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    private val rawQ = LinkedBlockingQueue<Raw>()
    private val chunkQ = LinkedBlockingQueue<ByteArray>()
    private val translators = HashMap<String, Translator>()
    private val packReady = HashSet<String>()

    @Volatile private var running = false
    @Volatile private var clearReq = false
    @Volatile private var gen = 0

    private var tts: TextToSpeech? = null
    @Volatile private var ttsOk = false
    private val queued = AtomicInteger(0)
    private var ducked = false
    private var idle = 0

    private val langName get() = if (target == "bn") "Bengali" else "Hindi"

    // ------------------------------------------------------------------ lifecycle

    fun start() {
        if (running) return
        running = true
        tap.sink = { d, r, c -> if (rawQ.size < 400) rawQ.offer(Raw(d, r, c)) }
        Thread({ audioLoop() }, "dub-audio").apply { isDaemon = true; start() }
        Thread({ netLoop() }, "dub-net").apply { isDaemon = true; start() }
        initTts()
        main.postDelayed(watcher, 250)
    }

    /** Seek / pause: forget everything that was queued so old speech never plays over a new scene. */
    fun flush() {
        gen++
        clearReq = true
        rawQ.clear()
        chunkQ.clear()
        queued.set(0)
        main.post { try { tts?.stop() } catch (_: Exception) {} }
    }

    fun release() {
        running = false
        tap.sink = null
        rawQ.clear()
        chunkQ.clear()
        main.removeCallbacks(watcher)
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null
        synchronized(translators) {
            translators.values.forEach { try { it.close() } catch (_: Exception) {} }
            translators.clear()
        }
        if (ducked) { ducked = false; setVolume(1f) }
    }

    private var lastWarn = ""
    private var lastWarnAt = 0L
    private fun warn(m: String) {
        val now = System.currentTimeMillis()
        if (m == lastWarn && now - lastWarnAt < 20_000) return
        lastWarn = m
        lastWarnAt = now
        main.post { if (running) info(m) }
    }

    // ------------------------------------------------------------------ 1. audio -> 16 kHz mono chunks

    private fun audioLoop() {
        val minCut = 16000 * 3
        val maxCut = 16000 * 8
        val buf = ShortArray(maxCut + 16000)
        var n = 0
        var lastRate = 0
        var lastCh = 0
        var step = 3.0
        var acc = 0.0
        var cnt = 0
        var pos = 0.0
        var last = 0.0
        while (running) {
            val r = try { rawQ.poll(300, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { return } ?: continue
            if (clearReq) { clearReq = false; n = 0; acc = 0.0; cnt = 0; pos = 0.0 }
            if (r.rate <= 0 || r.ch <= 0) continue
            if (r.rate != lastRate || r.ch != lastCh) {
                lastRate = r.rate; lastCh = r.ch
                step = r.rate / 16000.0
                acc = 0.0; cnt = 0; pos = 0.0
            }
            val frames = r.data.size / (2 * r.ch)
            var i = 0
            for (f in 0 until frames) {
                var sum = 0
                for (c in 0 until r.ch) {
                    val lo = r.data[i].toInt() and 0xFF
                    val hi = r.data[i + 1].toInt()
                    sum += (hi shl 8) or lo
                    i += 2
                }
                acc += sum.toDouble() / r.ch
                cnt++
                pos += 1.0
                while (pos >= step) {
                    pos -= step
                    if (cnt > 0) { last = acc / cnt; acc = 0.0; cnt = 0 }
                    if (n < buf.size) buf[n++] = last.toInt().toShort()
                }
            }
            if (n >= minCut && (n >= maxCut || tailSilent(buf, n))) {
                emit(buf, n)
                n = 0
            }
        }
    }

    private fun tailSilent(b: ShortArray, n: Int): Boolean {
        val w = 5600 // 0.35 s
        if (n < w) return false
        var s = 0.0
        for (i in n - w until n) { val v = b[i].toDouble(); s += v * v }
        return sqrt(s / w) < 350
    }

    private fun emit(b: ShortArray, n: Int) {
        var s = 0.0
        for (i in 0 until n) { val v = b[i].toDouble(); s += v * v }
        if (sqrt(s / n) < 200) return // silence - don't waste an API call
        while (chunkQ.size >= 3) chunkQ.poll() // stay "live": drop the oldest if we are falling behind
        chunkQ.offer(wav16k(b, n))
    }

    private fun wav16k(b: ShortArray, n: Int): ByteArray {
        val dataLen = n * 2
        val out = ByteArray(44 + dataLen)
        fun w32(o: Int, v: Int) { out[o] = v.toByte(); out[o + 1] = (v shr 8).toByte(); out[o + 2] = (v shr 16).toByte(); out[o + 3] = (v shr 24).toByte() }
        fun w16(o: Int, v: Int) { out[o] = v.toByte(); out[o + 1] = (v shr 8).toByte() }
        fun tag(o: Int, t: String) { for (k in t.indices) out[o + k] = t[k].code.toByte() }
        tag(0, "RIFF"); w32(4, 36 + dataLen); tag(8, "WAVE"); tag(12, "fmt ")
        w32(16, 16); w16(20, 1); w16(22, 1); w32(24, 16000); w32(28, 32000); w16(32, 2); w16(34, 16)
        tag(36, "data"); w32(40, dataLen)
        var o = 44
        for (i in 0 until n) { val v = b[i].toInt(); out[o++] = v.toByte(); out[o++] = (v shr 8).toByte() }
        return out
    }

    // ------------------------------------------------------------------ 2. chunk -> text -> translation -> speech

    private fun netLoop() {
        while (running) {
            val wav = try { chunkQ.poll(300, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { return } ?: continue
            val g = gen
            try {
                handle(wav, g)
            } catch (e: Exception) {
                warn("Dub: " + (e.message ?: e.javaClass.simpleName))
            }
        }
    }

    private fun handle(wav: ByteArray, g: Int) {
        val stt = transcribe(wav)
        if (g != gen) return
        if (stt.text.isBlank() || stt.noSpeech > 0.6 || looksLikeHallucination(stt.text)) return
        val srcTag = languageTag(stt.lang)
        if (srcTag == target) return // already speaking the target language - leave the original audio alone
        val out = translate(stt.text, srcTag, stt.lang)
        if (g != gen || out.isBlank()) return
        speak(out)
    }

    /** Speech-to-text. Replace / extend this for an offline recogniser later. */
    private fun transcribe(wav: ByteArray): Stt {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "chunk.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", Prefs.dubSttModel)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")
            .build()
        val req = Request.Builder()
            .url(Prefs.dubUrl + "/audio/transcriptions")
            .header("Authorization", "Bearer " + Prefs.dubKey)
            .post(body)
            .build()
        http.newCall(req).execute().use { resp ->
            val s = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw DubError(httpMessage(resp.code, s))
            val j = JSONObject(s)
            var ns = 0.0
            val seg = j.optJSONArray("segments")
            if (seg != null && seg.length() > 0) {
                var t = 0.0
                for (i in 0 until seg.length()) t += seg.getJSONObject(i).optDouble("no_speech_prob", 0.0)
                ns = t / seg.length()
            }
            return Stt(j.optString("text", "").trim(), j.optString("language", "").trim(), ns)
        }
    }

    private fun translate(text: String, src: String?, srcName: String): String {
        if (Prefs.dubTranslate == "mlkit" && src != null) {
            try {
                return mlkit(text, src)
            } catch (e: Exception) {
                if (Prefs.dubChatModel.isBlank()) throw e
                warn("On-device translation failed - using cloud")
            }
        }
        return cloudTranslate(text, srcName)
    }

    private fun mlkit(text: String, src: String): String {
        val from: String = TranslateLanguage.fromLanguageTag(src) ?: throw DubError("language not supported offline")
        val to = if (target == "bn") TranslateLanguage.BENGALI else TranslateLanguage.HINDI
        val key = "$from>$to"
        val tr = synchronized(translators) {
            translators.getOrPut(key) {
                Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build())
            }
        }
        if (!packReady.contains(key)) {
            warn("Downloading translation language pack (one time)...")
            Tasks.await(tr.downloadModelIfNeeded(DownloadConditions.Builder().build()), 240, TimeUnit.SECONDS)
            packReady.add(key)
        }
        return Tasks.await(tr.translate(text), 30, TimeUnit.SECONDS)
    }

    private fun cloudTranslate(text: String, srcName: String): String {
        val sys = "You are a professional dubbing translator. Translate the user's text" +
            (if (srcName.isNotBlank()) " from $srcName" else "") +
            " into natural spoken $langName, written in the native script. " +
            "Keep it concise so it can be spoken in about the same time. Output ONLY the translation."
        val body = JSONObject()
            .put("model", Prefs.dubChatModel)
            .put("temperature", 0.2)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", sys))
                .put(JSONObject().put("role", "user").put("content", text)))
        val req = Request.Builder()
            .url(Prefs.dubUrl + "/chat/completions")
            .header("Authorization", "Bearer " + Prefs.dubKey)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            val s = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw DubError(httpMessage(resp.code, s))
            return JSONObject(s).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content", "").trim()
        }
    }

    private fun httpMessage(code: Int, body: String): String {
        val detail = try { JSONObject(body).optJSONObject("error")?.optString("message", "") ?: "" } catch (_: Exception) { "" }
        val base = when (code) {
            401, 403 -> "API key rejected (HTTP $code)"
            404 -> "API address or model not found (HTTP 404)"
            429 -> "rate limit reached - check your plan"
            else -> "server error (HTTP $code)"
        }
        return if (detail.isNotBlank() && code != 401 && code != 403) base + ": " + detail.take(80) else base
    }

    private fun looksLikeHallucination(t: String): Boolean {
        val s = t.lowercase().trim()
        if (s.length < 2) return true
        if (s.length > 70) return false
        return listOf("thanks for watching", "thank you for watching", "please subscribe", "subtitles by", "amara.org")
            .any { s.contains(it) }
    }

    private fun languageTag(name: String): String? {
        val n = name.lowercase().trim()
        if (n.isEmpty()) return null
        return LANGS[n] ?: if (n.length == 2) n else null
    }

    // ------------------------------------------------------------------ 3. speak + duck the original sound

    private fun initTts() {
        main.post {
            if (!running) return@post
            tts = TextToSpeech(ctx) { status ->
                val t = tts
                if (status != TextToSpeech.SUCCESS || t == null) {
                    warn("Dub: text-to-speech engine is not available")
                    return@TextToSpeech
                }
                val locales = if (target == "bn") listOf(Locale("bn", "IN"), Locale("bn", "BD")) else listOf(Locale("hi", "IN"))
                var ok = false
                for (l in locales) {
                    val r = t.setLanguage(l)
                    if (r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED) { ok = true; break }
                }
                if (!ok) {
                    warn("Dub: no $langName voice - install it in Android Settings > Text-to-speech")
                    return@TextToSpeech
                }
                t.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                ttsOk = true
            }
        }
    }

    private fun speak(text: String) {
        main.post {
            val t = tts
            if (!running || t == null || !ttsOk) return@post
            val backlog = queued.get()
            t.setSpeechRate(if (backlog >= 1) 1.35f else 1.0f) // running behind -> talk a little faster
            val mode = if (backlog >= 3) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            if (mode == TextToSpeech.QUEUE_FLUSH) queued.set(0)
            queued.incrementAndGet()
            t.speak(text, mode, null, "pj" + System.nanoTime())
        }
    }

    /** Every 250 ms: lower the original sound while the dub is talking, restore it afterwards. */
    private val watcher = object : Runnable {
        override fun run() {
            if (!running) return
            val speaking = try { tts?.isSpeaking == true } catch (_: Exception) { false }
            if (speaking) {
                idle = 0
                if (!ducked) { ducked = true; setVolume(Prefs.dubDuck) }
            } else {
                idle++
                if (idle >= 2) {
                    queued.set(0)
                    if (ducked) { ducked = false; setVolume(1f) }
                }
            }
            main.postDelayed(this, 250)
        }
    }

    companion object {
        /** Whisper language names -> ISO tags. */
        private val LANGS = mapOf(
            "english" to "en", "hindi" to "hi", "bengali" to "bn", "bangla" to "bn", "spanish" to "es",
            "french" to "fr", "german" to "de", "italian" to "it", "portuguese" to "pt", "russian" to "ru",
            "japanese" to "ja", "korean" to "ko", "chinese" to "zh", "mandarin" to "zh", "cantonese" to "zh",
            "arabic" to "ar", "turkish" to "tr", "tamil" to "ta", "telugu" to "te", "urdu" to "ur",
            "marathi" to "mr", "gujarati" to "gu", "kannada" to "kn", "malayalam" to "ml", "punjabi" to "pa",
            "nepali" to "ne", "thai" to "th", "vietnamese" to "vi", "indonesian" to "id", "malay" to "ms",
            "dutch" to "nl", "polish" to "pl", "ukrainian" to "uk", "persian" to "fa", "greek" to "el",
            "hebrew" to "he", "swedish" to "sv", "norwegian" to "no", "danish" to "da", "finnish" to "fi",
            "czech" to "cs", "romanian" to "ro", "hungarian" to "hu", "bulgarian" to "bg", "swahili" to "sw",
            "afrikaans" to "af", "filipino" to "tl", "tagalog" to "tl"
        )
    }
}
