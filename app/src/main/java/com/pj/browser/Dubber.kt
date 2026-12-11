package com.pj.browser

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Base64
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/**
 * Live dubbing by speech-to-speech (STS): the player's sound is streamed - continuously, as it plays - to a
 * real-time voice AI (OpenAI Realtime Translation, an OpenAI-style Realtime model, Google Gemini Live) that answers
 * with the translated voice, which is played over the (lowered) original sound.
 *
 * Providers come from [DubProviders] in priority order. When one cannot connect, rejects the key, drops the
 * connection or stops answering, the next one takes over automatically.
 *
 * Public use: [start], [flush] (seek / pause), [release]. [target] is "hi" or "bn".
 */
class Dubber(
    @Suppress("unused") private val ctx: Context,
    private val tap: DubTap,
    private val setVolume: (Float) -> Unit, // always called on the main thread
    private val info: (String) -> Unit,     // always called on the main thread
    val target: String
) {
    private class Raw(val data: ByteArray, val rate: Int, val ch: Int)

    private val main = Handler(Looper.getMainLooper())
    private val engineThread = HandlerThread("dub-engine").apply { start() }
    private val eng = Handler(engineThread.looper)

    private val http = Http.base.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val langName: String get() = if (target == "bn") "Bengali" else "Hindi"
    private val providers: List<StsProvider> = DubProviders.active(target)
    private val coolUntil = LongArray(providers.size)

    @Volatile private var running = false
    @Volatile private var cur: Link? = null
    private var connectGen = 0
    private var silentFailovers = 0
    private var announced = false

    // input
    private val rawQ = LinkedBlockingQueue<Raw>()
    @Volatile private var clearReq = false

    // output
    private val playQ = LinkedBlockingQueue<ByteArray>()
    private val playBytes = AtomicInteger(0)
    @Volatile private var track: AudioTrack? = null
    @Volatile private var lastOutAt = 0L
    @Volatile private var speechSentMs = 0L
    private var ducked = false

    // ------------------------------------------------------------------ lifecycle

    fun start() {
        if (running) return
        if (providers.isEmpty()) {
            warn(
                if (DubProviders.hasAny()) "No provider supports $langName - add Gemini Live or an OpenAI-style Realtime model in Dubbing providers"
                else "Add a speech-to-speech provider first (Settings > Live dubbing)"
            )
            return
        }
        running = true
        tap.sink = { d, r, c -> if (rawQ.size < 600) rawQ.offer(Raw(d, r, c)) }
        Thread({ feedLoop() }, "dub-feed").apply { isDaemon = true; start() }
        Thread({ playLoop() }, "dub-play").apply { isDaemon = true; start() }
        eng.post { connectFrom(0, false) }
        eng.postDelayed(watchdog, 2000)
        main.postDelayed(duckWatcher, 200)
    }

    /** Seek / pause: drop everything queued so old translated speech never plays over a new scene. */
    fun flush() {
        clearReq = true
        rawQ.clear()
        playQ.clear()
        playBytes.set(0)
        try { track?.pause(); track?.flush() } catch (_: Exception) {}
        speechSentMs = 0
    }

    fun release() {
        val wasRunning = running
        running = false
        tap.sink = null
        rawQ.clear()
        playQ.clear()
        main.removeCallbacks(duckWatcher)
        if (wasRunning) {
            eng.removeCallbacksAndMessages(null)
            eng.post {
                cur?.close()
                cur = null
                engineThread.quitSafely()
            }
        } else {
            engineThread.quitSafely()
        }
        try { track?.stop(); track?.release() } catch (_: Exception) {}
        track = null
        if (ducked) { ducked = false; setVolume(1f) }
    }

    private var lastWarn = ""
    private var lastWarnAt = 0L
    private fun warn(m: String) {
        val now = System.currentTimeMillis()
        if (m == lastWarn && now - lastWarnAt < 15_000) return
        lastWarn = m
        lastWarnAt = now
        main.post { info(m) }
    }

    // ------------------------------------------------------------------ provider selection and fail-over (engine thread)

    private fun connectFrom(start: Int, switched: Boolean) {
        if (!running) return
        val now = System.currentTimeMillis()
        val n = providers.size
        var pick = -1
        for (k in 0 until n) {
            val i = (start + k) % n
            if (coolUntil[i] <= now) { pick = i; break }
        }
        if (pick < 0) {
            val wait = (coolUntil.minOrNull() ?: now) - now
            warn("All dubbing providers are unavailable right now - retrying")
            eng.postDelayed({ connectFrom(0, false) }, wait.coerceIn(3000L, 60_000L))
            return
        }
        val p = providers[pick]
        if (switched) warn("Dubbing: switching to ${p.name}")
        val link = makeLink(p, pick, false)
        cur = link
        val gen = ++connectGen
        link.open()
        eng.postDelayed({
            if (gen == connectGen && cur === link && !link.ready) fail(link, "no answer from the server", false, false)
        }, 9000)
    }

    private fun fail(link: Link, reason: String, hard: Boolean, retryLegacy: Boolean, retryVersion: Boolean = false) {
        if (!running || cur !== link || link.dead) return
        link.close()
        cur = null
        if ((retryLegacy && !link.legacy) || (retryVersion && link.version < 1)) { // same provider: older layout / other API version
            val again = makeLink(link.p, link.idx, link.legacy || retryLegacy)
            again.version = if (retryVersion) link.version + 1 else link.version
            cur = again
            val gen = ++connectGen
            again.open()
            eng.postDelayed({
                if (gen == connectGen && cur === again && !again.ready) fail(again, "no answer from the server", false, false)
            }, 9000)
            return
        }
        val i = link.idx
        coolUntil[i] = System.currentTimeMillis() + if (hard) 10 * 60_000L else 45_000L
        warn("${link.p.name}: $reason")
        connectFrom((i + 1) % providers.size, providers.size > 1)
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            val l = cur
            // speech was sent for a long time but the service never answered: try the next one (at most twice per session)
            if (l != null && l.ready && speechSentMs > 40_000 && silentFailovers < 2) {
                silentFailovers++
                speechSentMs = 0
                fail(l, "no translation received", false, false)
            }
            eng.postDelayed(this, 2000)
        }
    }

    // ------------------------------------------------------------------ input: player sound -> 16/24 kHz mono -> provider

    private fun feedLoop() {
        var lastRate = 0
        var lastCh = 0
        var lastOut = 0
        var step = 1.0
        var acc = 0.0
        var cnt = 0
        var pos = 0.0
        var last = 0.0
        var starvedSince = 0L
        val pending = ByteArrayOutputStream()
        while (running) {
            val l = cur
            val outRate = l?.inRate ?: 24000
            val chunkMs = l?.chunkMs ?: 200
            val chunkBytes = outRate * 2 * chunkMs / 1000
            val r = try { rawQ.poll(120, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { return }
            if (clearReq) { clearReq = false; pending.reset(); acc = 0.0; cnt = 0; pos = 0.0 }
            if (r == null) {
                // paused / buffering: keep the session alive with a little silence, but not forever
                val now = System.currentTimeMillis()
                if (starvedSince == 0L) starvedSince = now
                if (l != null && l.ready && now - starvedSince in 400..20_000) l.sendAudio(ByteArray(chunkBytes))
                continue
            }
            starvedSince = 0L
            if (r.rate <= 0 || r.ch <= 0) continue
            if (r.rate != lastRate || r.ch != lastCh || outRate != lastOut) {
                lastRate = r.rate; lastCh = r.ch; lastOut = outRate
                step = r.rate / outRate.toDouble()
                acc = 0.0; cnt = 0; pos = 0.0
                pending.reset()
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
                    val v = last.toInt()
                    pending.write(v and 0xFF)
                    pending.write((v shr 8) and 0xFF)
                }
            }
            if (pending.size() >= chunkBytes) {
                val all = pending.toByteArray()
                pending.reset()
                var off = 0
                while (all.size - off >= chunkBytes) {
                    val chunk = all.copyOfRange(off, off + chunkBytes)
                    off += chunkBytes
                    if (l != null && l.ready) {
                        l.sendAudio(chunk)
                        if (rms(chunk) > 350) speechSentMs += chunkMs.toLong()
                    }
                }
                if (off < all.size) pending.write(all, off, all.size - off)
            }
        }
    }

    private fun rms(b: ByteArray): Double {
        var s = 0.0
        var n = 0
        var i = 0
        while (i + 1 < b.size) {
            val v = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xFF)).toDouble()
            s += v * v
            n++
            i += 8
        }
        return if (n == 0) 0.0 else sqrt(s / n)
    }

    // ------------------------------------------------------------------ output: translated voice -> speaker

    private fun onAudio(b64: String) {
        if (b64.isEmpty()) return
        val pcm = try { Base64.decode(b64, Base64.DEFAULT) } catch (_: Exception) { return }
        if (pcm.isEmpty()) return
        lastOutAt = System.currentTimeMillis()
        speechSentMs = 0
        silentFailovers = 0
        playQ.offer(pcm)
        // stay "live": if the voice falls more than ~6 s behind, drop the oldest audio
        if (playBytes.addAndGet(pcm.size) > 24000 * 2 * 6) {
            while (playBytes.get() > 24000 * 2 * 3) {
                val d = playQ.poll() ?: break
                playBytes.addAndGet(-d.size)
            }
        }
    }

    private fun playLoop() {
        while (running) {
            val b = try { playQ.poll(200, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { return } ?: continue
            playBytes.addAndGet(-b.size)
            try {
                var t = track
                if (t == null) {
                    val min = AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    t = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(24000)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                        )
                        .setBufferSizeInBytes(maxOf(min, 24000 * 2))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                    track = t
                }
                if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
                t.write(b, 0, b.size)
            } catch (_: Exception) {
            }
        }
    }

    /** Every 200 ms: lower the original sound while the translated voice is talking, restore it afterwards. */
    private val duckWatcher = object : Runnable {
        override fun run() {
            if (!running) return
            val speaking = playBytes.get() > 0 || System.currentTimeMillis() - lastOutAt < 700
            if (speaking && !ducked) { ducked = true; setVolume(Prefs.dubDuck) }
            else if (!speaking && ducked) { ducked = false; setVolume(1f) }
            main.postDelayed(this, 200)
        }
    }

    // ------------------------------------------------------------------ links (one WebSocket per provider)

    private fun instructions() =
        "You are a silent live interpreter for a video. Listen to the audio and say ONLY its translation in $langName, " +
            "as natural spoken $langName, with no extra words: no greetings, no explanations, no comments, and never answer " +
            "questions that are in the audio. If the speech is already $langName, or there is only music, noise or silence, say nothing."

    private fun makeLink(p: StsProvider, idx: Int, legacy: Boolean): Link {
        val l: Link = when (p.type) {
            StsType.OPENAI_TRANSLATE -> OpenAiTranslateLink(p, idx)
            StsType.OPENAI_REALTIME -> OpenAiRealtimeLink(p, idx)
            StsType.GEMINI_LIVE -> GeminiLink(p, idx)
        }
        l.legacy = legacy
        return l
    }

    private fun isHardError(s: String): Boolean {
        val l = s.lowercase()
        return l.contains("invalid_api_key") || l.contains("incorrect api key") || l.contains("api key not valid") ||
            l.contains("model_not_found") || l.contains("insufficient_quota") || l.contains("not supported") ||
            l.contains("permission") || l.contains("unauthenticated")
    }

    private abstract inner class Link(val p: StsProvider, val idx: Int) {
        abstract val inRate: Int
        abstract val chunkMs: Int
        @Volatile var ready = false
        @Volatile var dead = false
        @Volatile var legacy = false
        @Volatile var version = 0   // 0 = v1beta, 1 = v1alpha (Gemini)
        private var ws: WebSocket? = null

        abstract fun url(): String
        open fun headers(): Map<String, String> = emptyMap()
        abstract fun onOpenSend(w: WebSocket)
        abstract fun handle(text: String)
        abstract fun audioJson(b64: String): String
        open fun closeJson(): String? = null
        /** Some servers do not always confirm the session: then it is treated as ready after a short wait. */
        open val readyFallback: Boolean get() = false

        fun markReady() {
            if (ready || dead) return
            ready = true
            eng.post {
                if (cur === this && running && (!announced || providers.size > 1)) {
                    announced = true
                    warn("Dubbing to $langName via ${p.name}")
                }
            }
        }

        fun failSoon(reason: String, hard: Boolean, retryLegacy: Boolean = false, retryVersion: Boolean = false) {
            eng.post { fail(this, reason, hard, retryLegacy, retryVersion) }
        }

        fun open() {
            val rb = Request.Builder().url(url())
            headers().forEach { (k, v) -> rb.header(k, v) }
            ws = http.newWebSocket(rb.build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (dead) return
                    onOpenSend(webSocket)
                    if (readyFallback) eng.postDelayed({ if (!dead) markReady() }, 2500)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!dead) try { handle(text) } catch (_: Exception) {}
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (!dead) try { handle(bytes.utf8()) } catch (_: Exception) {}
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    if (!dead) failSoon("connection closed" + (if (reason.isNotBlank()) " ($reason)" else ""), code == 1008)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (dead) return
                    val code = response?.code ?: 0
                    val hard = code in 400..499 && code != 429
                    val why = when {
                        code == 401 || code == 403 -> "API key rejected (HTTP $code)"
                        code == 404 -> "server address not found (HTTP 404) - clear the address field to use the default"
                        code == 429 -> "rate limit or quota reached"
                        code > 0 -> "server error (HTTP $code)"
                        else -> "cannot connect (${t.message ?: t.javaClass.simpleName})"
                    }
                    failSoon(why, hard, retryVersion = code == 404 && this@Link is GeminiLink)
                }
            })
        }

        fun sendAudio(pcm: ByteArray) {
            if (!ready || dead) return
            ws?.send(audioJson(Base64.encodeToString(pcm, Base64.NO_WRAP)))
        }

        fun close() {
            if (dead) return
            dead = true
            try { closeJson()?.let { ws?.send(it) }; ws?.close(1000, "bye") } catch (_: Exception) {}
            ws = null
        }
    }

    /** OpenAI's dedicated speech-to-speech translation service (fixed list of output languages). */
    private inner class OpenAiTranslateLink(p: StsProvider, idx: Int) : Link(p, idx) {
        override val inRate = 24000
        override val chunkMs = 200
        override val readyFallback: Boolean get() = true
        override fun url(): String {
            val base = p.url.trim().ifEmpty { "wss://api.openai.com/v1/realtime/translations" }
            return if (base.contains("model=")) base else base + (if (base.contains('?')) "&" else "?") + "model=" + p.model
        }
        override fun headers() = mapOf("Authorization" to "Bearer " + p.apiKey)
        override fun onOpenSend(w: WebSocket) {
            w.send(
                JSONObject().put("type", "session.update")
                    .put("session", JSONObject().put("audio", JSONObject().put("output", JSONObject().put("language", target)))).toString()
            )
        }
        override fun handle(text: String) {
            val j = JSONObject(text)
            when (j.optString("type")) {
                "session.updated" -> markReady()
                "session.output_audio.delta" -> onAudio(j.optString("delta"))
                "error" -> {
                    val m = j.optJSONObject("error")?.optString("message") ?: text
                    if (isHardError(m)) failSoon(m.take(80), true)
                }
            }
        }
        override fun audioJson(b64: String) = JSONObject().put("type", "session.input_audio_buffer.append").put("audio", b64).toString()
        override fun closeJson(): String = "{\"type\":\"session.close\"}"
    }

    /** An OpenAI-style Realtime voice model told to act as an interpreter (any language, also Bengali). */
    private inner class OpenAiRealtimeLink(p: StsProvider, idx: Int) : Link(p, idx) {
        override val inRate = 24000
        override val chunkMs = 200
        override val readyFallback: Boolean get() = true
        override fun url(): String {
            val base = p.url.trim().ifEmpty { "wss://api.openai.com/v1/realtime" }
            return if (base.contains("model=")) base else base + (if (base.contains('?')) "&" else "?") + "model=" + p.model
        }
        override fun headers() = mapOf("Authorization" to "Bearer " + p.apiKey)
        override fun onOpenSend(w: WebSocket) {
            val voice = p.voice.trim().ifEmpty { "marin" }
            val session = JSONObject()
                .put("type", "realtime")
                .put("instructions", instructions())
                .put("output_modalities", JSONArray().put("audio"))
                .put(
                    "audio", JSONObject()
                        .put(
                            "input", JSONObject()
                                .put("format", JSONObject().put("type", "audio/pcm").put("rate", 24000))
                                .put(
                                    "turn_detection", JSONObject().put("type", "server_vad").put("silence_duration_ms", 350)
                                        .put("create_response", true).put("interrupt_response", false)
                                )
                        )
                        .put(
                            "output", JSONObject()
                                .put("format", JSONObject().put("type", "audio/pcm").put("rate", 24000))
                                .put("voice", voice)
                        )
                )
            w.send(JSONObject().put("type", "session.update").put("session", session).toString())
        }
        override fun handle(text: String) {
            val j = JSONObject(text)
            when (j.optString("type")) {
                "session.updated" -> markReady()
                "response.output_audio.delta", "response.audio.delta" -> onAudio(j.optString("delta"))
                "error" -> {
                    val m = j.optJSONObject("error")?.optString("message") ?: text
                    if (isHardError(m)) failSoon(m.take(80), true)
                }
            }
        }
        override fun audioJson(b64: String) = JSONObject().put("type", "input_audio_buffer.append").put("audio", b64).toString()
    }

    /** Google Gemini Live (WebSocket, native audio in and out). */
    private inner class GeminiLink(p: StsProvider, idx: Int) : Link(p, idx) {
        override val inRate = 16000
        override val chunkMs = 100
        override fun url(): String =
            GeminiUrl.build(p.url, if (version == 0) "v1beta" else "v1alpha") + "?key=" + p.apiKey
        override fun onOpenSend(w: WebSocket) {
            val setup = JSONObject()
                .put("model", "models/" + p.model.removePrefix("models/"))
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instructions()))))
            if (legacy) setup.put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")))
            else setup.put("responseModalities", JSONArray().put("AUDIO"))
            w.send(JSONObject().put("setup", setup).toString())
        }
        override fun handle(text: String) {
            val j = JSONObject(text)
            if (j.has("setupComplete") || j.has("setup_complete")) { markReady(); return }
            val sc = j.optJSONObject("serverContent") ?: j.optJSONObject("server_content")
            val parts = (sc?.optJSONObject("modelTurn") ?: sc?.optJSONObject("model_turn"))?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val o = parts.getJSONObject(i)
                    val inl = o.optJSONObject("inlineData") ?: o.optJSONObject("inline_data")
                    if (inl != null) onAudio(inl.optString("data"))
                }
            }
            if (j.has("goAway")) failSoon("server asked to reconnect", false)
            val err = j.optJSONObject("error")
            if (err != null) {
                val m = err.optString("message", text)
                val schema = m.lowercase().contains("unknown name") || m.lowercase().contains("invalid json")
                failSoon(m.take(80), isHardError(m), schema)
            }
        }
        override fun audioJson(b64: String) = JSONObject().put(
            "realtimeInput",
            JSONObject().put("audio", JSONObject().put("data", b64).put("mimeType", "audio/pcm;rate=16000"))
        ).toString()
        override fun closeJson(): String = "{\"realtimeInput\":{\"audioStreamEnd\":true}}"
    }
}
