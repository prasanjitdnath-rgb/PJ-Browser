package com.pj.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Download manager with an IDM-style acceleration engine:
 *  - the file is split into several segments downloaded in parallel over separate connections
 *    using HTTP Range requests (multi-part / multi-threaded);
 *  - dynamic segmentation: whenever a connection finishes, it takes over half of the largest
 *    segment that is still running, so every connection stays busy until the very end;
 *  - connections are pooled and reused (keep-alive / HTTP/2) by one shared HTTP client;
 *  - segment positions are saved, so pause / resume (even after an app restart) continues exactly
 *    where each segment stopped;
 *  - servers without Range support fall back to a single stream; HLS (.m3u8) downloads fetch
 *    several segments at once.
 * Encrypted / DRM streams are intentionally not supported.
 */
object DownloadEngine {
    private const val MIN_MULTI = 1L * 1024 * 1024
    private const val MIN_SEG = 1L * 1024 * 1024
    private const val MIN_SPLIT = 512L * 1024

    private class Seg(val start: Long, @Volatile var end: Long, @Volatile var pos: Long) {
        @Volatile var active = false
        fun remaining(): Long = maxOf(0L, end - pos + 1)
    }

    private class Probe(val total: Long, val rangeOk: Boolean, val ctype: String?, val cdName: String?)

    private lateinit var app: Context
    private val lock = Any()
    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val calls = ConcurrentHashMap<Long, MutableSet<Call>>()
    private val idGen = AtomicLong(System.currentTimeMillis())

    private val client: OkHttpClient by lazy {
        Http.base.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .dns(DnsManager.okDns)
            .proxySelector(UserProxy.selector)
            .connectionPool(ConnectionPool(32, 5, TimeUnit.MINUTES))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private const val TEMP_DIR = "pj_temp"

    fun init(context: Context) {
        app = context.applicationContext
        load()
        purgeTemp()
    }

    /** Removes leftovers of temporary play-only copies (e.g. the app was closed while a video was still playing). */
    fun purgeTemp() {
        try { File(app.cacheDir, TEMP_DIR).deleteRecursively() } catch (_: Exception) {}
    }

    // ---------- public API ----------

    fun enqueue(
        url: String, name: String?, kind: MediaKind,
        referer: String?, userAgent: String?, cookie: String?, audioOnly: Boolean = false, temp: Boolean = false
    ): Long {
        synchronized(lock) {
            _tasks.value.firstOrNull {
                it.url == url && it.audioOnly == audioOnly && it.temp == temp && (it.state == DlState.QUEUED || it.state == DlState.RUNNING || it.state == DlState.PAUSED)
            }?.let { return it.id }
        }
        val local = url.startsWith("content:") || url.startsWith("file:")
        val hls = !local && url.substringBefore('#').substringBefore('?').lowercase().endsWith(".m3u8")
        var fileName = Naming.sanitize(name ?: Naming.fromUrl(url))
        if (hls && !fileName.lowercase().endsWith(".ts") && !fileName.lowercase().endsWith(".mp4")) {
            fileName = fileName.substringBeforeLast('.', fileName) + ".ts"
        }
        val task = DownloadTask(
            id = idGen.incrementAndGet(), url = url, fileName = fileName, kind = kind,
            referer = referer, userAgent = userAgent, cookie = cookie, isHls = hls, audioOnly = audioOnly, temp = temp
        )
        synchronized(lock) { _tasks.value = _tasks.value + task }
        persist()
        schedule()
        return task.id
    }

    fun pause(id: Long) {
        val t = get(id) ?: return
        if (t.state != DlState.RUNNING && t.state != DlState.QUEUED) return
        setState(id, DlState.PAUSED)
        jobs[id]?.cancel()
        cancelCalls(id)
    }

    fun resume(id: Long) {
        val t = get(id) ?: return
        if (t.state != DlState.PAUSED && t.state != DlState.FAILED) return
        setState(id, DlState.QUEUED)
        schedule()
    }

    fun remove(id: Long, deleteFile: Boolean) {
        val t = get(id) ?: return
        jobs[id]?.cancel()
        cancelCalls(id)
        partFile(id).delete()
        metaFile(id).delete()
        if (deleteFile && t.savedUri != null) Storage.delete(app, t.savedUri)
        synchronized(lock) { _tasks.value = _tasks.value.filter { it.id != id } }
        persist()
        schedule()
    }

    fun clearFinished() {
        synchronized(lock) {
            _tasks.value = _tasks.value.filter {
                it.state != DlState.DONE && it.state != DlState.FAILED && it.state != DlState.CANCELED
            }
        }
        persist()
    }

    /** Latest task (any state) for a URL, or null. */
    fun taskFor(url: String, audioOnly: Boolean = false): DownloadTask? =
        _tasks.value.lastOrNull { it.url == url && it.audioOnly == audioOnly && !it.temp }

    // ---------- internals ----------

    private fun get(id: Long): DownloadTask? = _tasks.value.firstOrNull { it.id == id }

    private fun update(id: Long, f: (DownloadTask) -> DownloadTask) {
        synchronized(lock) { _tasks.value = _tasks.value.map { if (it.id == id) f(it) else it } }
    }

    private fun setState(id: Long, state: DlState, error: String? = null) {
        update(id) { it.copy(state = state, error = error, speedBps = 0, note = null) }
        persist()
    }

    private fun partFile(id: Long): File =
        File(app.filesDir, "parts").apply { mkdirs() }.let { File(it, "$id.part") }

    private fun metaFile(id: Long): File =
        File(app.filesDir, "parts").apply { mkdirs() }.let { File(it, "$id.meta") }

    private fun track(id: Long, call: Call) {
        calls.getOrPut(id) { Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>()) }.add(call)
    }

    private fun untrack(id: Long, call: Call) {
        calls[id]?.remove(call)
    }

    private fun cancelCalls(id: Long) {
        calls[id]?.forEach { it.cancel() }
    }

    private fun schedule() {
        var started = false
        synchronized(lock) {
            var running = _tasks.value.count { it.state == DlState.RUNNING }
            for (t in _tasks.value.filter { it.state == DlState.QUEUED }.sortedByDescending { it.temp }) { // a copy the player is waiting for goes first
                if (running >= Prefs.maxParallel) break
                running++
                start(t.id)
                started = true
            }
        }
        if (started) ensureService()
    }

    private fun ensureService() {
        try {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        } catch (_: Exception) {
            // App is in the background and Android refused to start the service; downloads still run.
        }
    }

    private fun start(id: Long) {
        update(id) { it.copy(state = DlState.RUNNING, error = null, speedBps = 0, note = null) }
        jobs[id] = scope.launch {
            try {
                val t = get(id) ?: return@launch
                when {
                    t.url.startsWith("content:") || t.url.startsWith("file:") -> runLocalAudio(t)
                    t.isHls -> runHls(t)
                    else -> runHttp(t)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (get(id)?.state == DlState.RUNNING) {
                    setState(id, DlState.FAILED, e.message ?: e.javaClass.simpleName)
                }
            } finally {
                jobs.remove(id)
                calls.remove(id)
                schedule()
            }
        }
    }

    private fun request(t: DownloadTask, url: String, rangeFrom: Long = -1, rangeTo: Long = -1): Request =
        Request.Builder().url(url).apply {
            t.userAgent?.let { header("User-Agent", it) }
            t.referer?.let { if (it.startsWith("http")) header("Referer", it) }
            t.cookie?.let { if (it.isNotBlank()) header("Cookie", it) }
            header("Accept-Encoding", "identity") // keeps byte ranges exact
            if (rangeFrom >= 0) header("Range", if (rangeTo >= 0) "bytes=$rangeFrom-$rangeTo" else "bytes=$rangeFrom-")
        }.build()

    // ---------- HTTP: probe, then multi-connection or single stream ----------

    private fun probe(t: DownloadTask): Probe {
        val call = client.newCall(request(t, t.url, 0, 0))
        track(t.id, call)
        return try {
            call.execute().use { r ->
                val ctype = r.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
                val cd = Naming.fromContentDisposition(r.header("Content-Disposition"))
                when {
                    r.code == 206 -> {
                        val total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L
                        Probe(total, total > 0, ctype, cd)
                    }
                    r.isSuccessful -> Probe(r.body?.contentLength() ?: -1L, false, ctype, cd)
                    else -> throw IOException("HTTP ${r.code}")
                }
            }
        } finally {
            untrack(t.id, call)
        }
    }

    private suspend fun runHttp(t: DownloadTask) {
        val part = partFile(t.id)
        val pr = probe(t)
        if (t.kind != MediaKind.OTHER && pr.ctype == "text/html") {
            throw IOException("Server returned a web page instead of a file")
        }
        val name = Naming.ensureExtension(pr.cdName ?: t.fileName, pr.ctype)
        update(t.id) { it.copy(fileName = name, total = pr.total) }

        val conns = Prefs.connections
        if (pr.rangeOk && pr.total >= MIN_MULTI && conns > 1) runMulti(t, part, pr.total, conns)
        else runSingle(t, part, pr)
        finish(t.id, part, name, pr.ctype)
    }

    private suspend fun runSingle(t: DownloadTask, part: File, pr: Probe) {
        metaFile(t.id).delete()
        var offset = if (pr.rangeOk && part.exists()) part.length() else 0L
        if (pr.total in 1..offset) offset = 0
        if (offset == 0L) part.delete()
        val call = client.newCall(request(t, t.url, if (offset > 0) offset else -1))
        track(t.id, call)
        try {
            call.execute().use { resp ->
                if (resp.code == 416) {
                    part.delete()
                    throw IOException("Server rejected resume - tap retry to restart")
                }
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("Empty response")
                val append = resp.code == 206 && offset > 0
                if (!append) offset = 0
                val total = if (body.contentLength() >= 0) body.contentLength() + offset else -1L
                update(t.id) { it.copy(total = total, downloaded = offset) }

                var done = offset
                var lastUi = System.nanoTime()
                var lastDone = done
                var ema = 0.0
                body.byteStream().use { input ->
                    FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val now = System.nanoTime()
                            if (now - lastUi > 300_000_000L) {
                                val inst = (done - lastDone) * 1e9 / (now - lastUi)
                                ema = if (ema == 0.0) inst else ema * 0.7 + inst * 0.3
                                lastUi = now
                                lastDone = done
                                update(t.id) { it.copy(downloaded = done, speedBps = ema.toLong()) }
                            }
                        }
                    }
                }
            }
        } finally {
            untrack(t.id, call)
        }
    }

    /** IDM-style: N parallel range connections + dynamic re-splitting of the largest running segment. */
    private suspend fun runMulti(t: DownloadTask, part: File, total: Long, conns: Int) {
        val metaFile = metaFile(t.id)
        val segs = ArrayList<Seg>()
        val saved = loadMeta(metaFile, total)
        if (saved != null && part.exists() && part.length() == total) {
            saved.forEach { segs.add(Seg(it[0], it[1], it[2])) }
        } else {
            part.delete()
            RandomAccessFile(part, "rw").use { it.setLength(total) }
            val n = minOf(conns.toLong(), maxOf(1L, total / MIN_SEG)).toInt().coerceAtLeast(1)
            val size = total / n
            for (i in 0 until n) {
                val s = i * size
                val e = if (i == n - 1) total - 1 else s + size - 1
                segs.add(Seg(s, e, s))
            }
        }

        fun doneBytes(): Long = synchronized(segs) { total - segs.sumOf { it.remaining() } }

        fun saveMeta() {
            val json = synchronized(segs) {
                val arr = JSONArray()
                segs.forEach { arr.put(JSONArray().put(it.start).put(it.end).put(it.pos)) }
                JSONObject().put("total", total).put("segs", arr).toString()
            }
            metaFile.writeText(json)
        }

        /** An idle segment, or half of the largest running one. */
        fun next(): Seg? = synchronized(segs) {
            val idle = segs.firstOrNull { !it.active && it.remaining() > 0 }
            if (idle != null) {
                idle.active = true
                idle
            } else {
                val victim = segs.filter { it.active }.maxByOrNull { it.remaining() }
                if (victim == null || victim.remaining() < MIN_SPLIT * 2) null
                else {
                    val mid = victim.pos + victim.remaining() / 2
                    val ns = Seg(mid, victim.end, mid)
                    ns.active = true
                    victim.end = mid - 1
                    segs.add(ns)
                    ns
                }
            }
        }

        update(t.id) { it.copy(total = total, downloaded = doneBytes()) }
        val raf = RandomAccessFile(part, "rw")
        val ch = raf.channel

        suspend fun downloadSeg(s: Seg) {
            var attempts = 0
            while (s.pos <= s.end) {
                currentCoroutineContext().ensureActive()
                val call = client.newCall(request(t, t.url, s.pos, s.end))
                track(t.id, call)
                try {
                    call.execute().use { r ->
                        if (r.code != 206) throw IOException("Server stopped honouring ranges (HTTP ${r.code})")
                        val body = r.body ?: throw IOException("Empty response")
                        val buf = ByteArray(64 * 1024)
                        body.byteStream().use { input ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val limit = s.end
                                if (s.pos > limit) break
                                val want = minOf(buf.size.toLong(), limit - s.pos + 1).toInt()
                                val n = input.read(buf, 0, want)
                                if (n < 0) break
                                ch.write(ByteBuffer.wrap(buf, 0, n), s.pos)
                                s.pos += n
                            }
                        }
                    }
                    if (s.pos <= s.end) throw IOException("Connection closed early")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    if (get(t.id)?.state != DlState.RUNNING) throw CancellationException("stopped")
                    if (++attempts > 4) throw e
                    delay(600L * attempts)
                } finally {
                    untrack(t.id, call)
                }
            }
        }

        suspend fun worker() {
            while (true) {
                val s = next() ?: break
                try {
                    downloadSeg(s)
                } finally {
                    s.active = false
                }
            }
        }

        try {
            coroutineScope {
                val ticker = launch {
                    var lastDone = doneBytes()
                    var lastT = System.nanoTime()
                    var metaT = lastT
                    var ema = 0.0
                    while (true) {
                        delay(300)
                        val now = System.nanoTime()
                        val done = doneBytes()
                        val inst = (done - lastDone) * 1e9 / (now - lastT)
                        ema = if (ema == 0.0) inst else ema * 0.7 + inst * 0.3
                        lastDone = done
                        lastT = now
                        update(t.id) { it.copy(downloaded = done, speedBps = ema.toLong()) }
                        if (now - metaT > 2_000_000_000L) { saveMeta(); metaT = now }
                    }
                }
                // if the server refuses extra connections, the ones that work finish the file
                var failure: IOException? = null
                supervisorScope {
                    (1..conns).map { launch { try { worker() } catch (e: IOException) { failure = e } } }.joinAll()
                }
                if (doneBytes() < total) {
                    if (failure != null) delay(2000)
                    worker()
                }
                ticker.cancel()
            }
        } finally {
            try { saveMeta() } catch (_: Exception) {}
            try { raf.close() } catch (_: Exception) {}
        }
        if (doneBytes() < total) throw IOException("Download incomplete")
        update(t.id) { it.copy(downloaded = total) }
        metaFile.delete()
    }

    private fun loadMeta(f: File, total: Long): List<LongArray>? {
        return try {
            if (!f.exists()) return null
            val o = JSONObject(f.readText())
            if (o.getLong("total") != total) return null
            val arr = o.getJSONArray("segs")
            (0 until arr.length()).map { val a = arr.getJSONArray(it); longArrayOf(a.getLong(0), a.getLong(1), a.getLong(2)) }
        } catch (_: Exception) {
            null
        }
    }

    // ---------- HLS ----------

    private class HlsKey(val uri: String, val iv: ByteArray?)
    private class HlsSeg(val url: String, val seq: Long, val dur: Double, val key: HlsKey?)
    private class HlsPlaylist(val segs: List<HlsSeg>, val ended: Boolean, val map: String?, val target: Double)

    private fun hexToBytes(h: String): ByteArray = ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun parseHlsMedia(text: String, base: String): HlsPlaylist {
        var seq = 0L
        var target = 6.0
        var ended = false
        var map: String? = null
        var key: HlsKey? = null
        var dur = 0.0
        val out = ArrayList<HlsSeg>()
        for (raw in text.lines()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> seq = l.substringAfter(':').trim().toLongOrNull() ?: 0L
                l.startsWith("#EXT-X-TARGETDURATION:") -> target = l.substringAfter(':').trim().toDoubleOrNull() ?: 6.0
                l.startsWith("#EXT-X-ENDLIST") -> ended = true
                l.startsWith("#EXT-X-MAP:") -> map = Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1)
                l.startsWith("#EXT-X-KEY:") -> {
                    val method = Regex("METHOD=([A-Z0-9-]+)").find(l)?.groupValues?.get(1) ?: "NONE"
                    key = when (method) {
                        "NONE" -> null
                        "AES-128" -> {
                            val uri = Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1)
                                ?: throw IOException("Encrypted stream without a key address")
                            val iv = Regex("IV=0[xX]([0-9a-fA-F]+)").find(l)?.groupValues?.get(1)?.let { hexToBytes(it.padStart(32, '0')) }
                            HlsKey(resolve(base, uri), iv)
                        }
                        else -> throw IOException("Protected (DRM) streams are not supported")
                    }
                }
                l.startsWith("#EXTINF:") -> dur = l.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                l.isNotEmpty() && !l.startsWith("#") -> {
                    out.add(HlsSeg(resolve(base, l), seq + out.size, dur, key))
                    dur = 0.0
                }
            }
        }
        return HlsPlaylist(out, ended, map, target)
    }

    /** One segment, decrypted when the playlist uses plain AES-128 (the key address is part of the playlist). */
    private fun fetchSeg(t: DownloadTask, seg: HlsSeg, keys: MutableMap<String, ByteArray>): ByteArray {
        val data = fetchBytes(t, seg.url)
        val k = seg.key ?: return data
        val key = synchronized(keys) { keys[k.uri] } ?: fetchBytes(t, k.uri).also {
            if (it.size != 16) throw IOException("Unexpected key size")
            synchronized(keys) { keys[k.uri] = it }
        }
        val iv = k.iv ?: ByteArray(16).also { var v = seg.seq; for (i in 15 downTo 8) { it[i] = (v and 0xFF).toByte(); v = v shr 8 } }
        val c = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv))
        return c.doFinal(data)
    }

    private suspend fun runHls(t: DownloadTask) {
        val part = partFile(t.id)
        part.delete()
        var playlistUrl = t.url
        var text = fetchText(t, playlistUrl)

        if (text.contains("#EXT-X-STREAM-INF")) {
            val v = Hls.pick(text, Hls.heightHint(t.url)) ?: throw IOException("No stream variants found")
            playlistUrl = resolve(playlistUrl, v.uri)
            text = fetchText(t, playlistUrl)
        }

        var pl = parseHlsMedia(text, playlistUrl)
        if (pl.segs.isEmpty() && pl.ended) throw IOException("Playlist has no segments")
        val live = !pl.ended
        val capSec = Prefs.liveRecordMinutes * 60.0

        val ext = if (pl.map != null) "mp4" else "ts"
        val name = t.fileName.substringBeforeLast('.', t.fileName) + "." + ext
        update(t.id) {
            it.copy(
                total = if (live) capSec.toLong() else pl.segs.size.toLong(), downloaded = 0, fileName = name,
                note = if (live) "Recording live stream\u2026" else null
            )
        }

        val keys = HashMap<String, ByteArray>()
        var bytes = 0L
        var lastBytes = 0L
        var lastT = System.nanoTime()
        var ema = 0.0
        var lastSeq = -1L
        var recorded = 0.0
        var done = 0
        var failures = 0
        FileOutputStream(part).use { out ->
            pl.map?.let { m ->
                val init = fetchBytes(t, resolve(playlistUrl, m))
                out.write(init)
                bytes += init.size
            }
            while (true) {
                currentCoroutineContext().ensureActive()
                val fresh = pl.segs.filter { it.seq > lastSeq }
                for (batch in fresh.chunked(Prefs.connections.coerceIn(2, 8))) {
                    currentCoroutineContext().ensureActive()
                    val datas = coroutineScope {
                        batch.map { seg ->
                            async {
                                try {
                                    fetchSeg(t, seg, keys)
                                } catch (e: IOException) {
                                    if (live) null else throw e // a live segment that already expired is simply skipped
                                }
                            }
                        }.awaitAll()
                    }
                    batch.forEachIndexed { i, seg ->
                        datas[i]?.let { out.write(it); bytes += it.size }
                        recorded += seg.dur
                        lastSeq = seg.seq
                    }
                    done += batch.size
                    val now = System.nanoTime()
                    val inst = (bytes - lastBytes) * 1e9 / (now - lastT)
                    ema = if (ema == 0.0) inst else ema * 0.6 + inst * 0.4
                    lastBytes = bytes
                    lastT = now
                    val shown = if (live) recorded.toLong().coerceAtMost(capSec.toLong()) else done.toLong()
                    update(t.id) { it.copy(downloaded = shown, speedBps = ema.toLong()) }
                }
                if (pl.ended || !live) break
                if (recorded >= capSec) break
                kotlinx.coroutines.delay((pl.target * 500).toLong().coerceIn(1000L, 5000L))
                try {
                    text = fetchText(t, playlistUrl)
                    pl = parseHlsMedia(text, playlistUrl)
                    failures = 0
                } catch (e: IOException) {
                    // the stream may simply have ended - keep what we have
                    if (++failures > 6) { if (bytes > 0) break else throw e }
                }
            }
        }
        if (bytes == 0L) throw IOException("Nothing was recorded")
        finish(t.id, part, name, if (ext == "mp4") "video/mp4" else "video/mp2t")
    }

    private fun resolve(base: String, rel: String): String =
        base.toHttpUrlOrNull()?.resolve(rel)?.toString() ?: rel

    private fun fetchText(t: DownloadTask, url: String): String {
        val call = client.newCall(request(t, url))
        track(t.id, call)
        return try {
            call.execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                r.body?.string() ?: throw IOException("Empty playlist")
            }
        } finally {
            untrack(t.id, call)
        }
    }

    private fun fetchBytes(t: DownloadTask, url: String): ByteArray {
        val call = client.newCall(request(t, url))
        track(t.id, call)
        return try {
            call.execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                r.body?.bytes() ?: throw IOException("Empty segment")
            }
        } finally {
            untrack(t.id, call)
        }
    }

    /** Normal finish, or audio extraction / audio-only detection. */
    private suspend fun finish(id: Long, part: File, name: String, ctype: String?) {
        val t = get(id) ?: return
        if (t.audioOnly) {
            extractAndSave(t, part, name)
            return
        }
        if (t.kind == MediaKind.VIDEO && Prefs.autoAudio && AudioTools.isAudioOnly(part)) {
            // e.g. an .mp4 link that only contains an audio stream: keep it as music (M4A)
            val ext = name.substringAfterLast('.', "").lowercase()
            val base = Naming.sanitize(name.substringBeforeLast('.', name))
            if (ext in setOf("mp4", "m4v", "mov", "3gp", "m4a")) {
                complete(id, part, "$base.m4a", "audio/mp4", MediaKind.AUDIO, "audio/mp4")
            } else {
                update(id) { it.copy(note = "Converting to audio\u2026", total = 100, downloaded = 0, speedBps = 0) }
                val res = withContext(Dispatchers.IO) {
                    AudioTools.fromFile(part, File(app.cacheDir, "audio")) { pos, dur -> reportExtract(id, pos, dur) }
                }
                part.delete()
                complete(id, res.file, "$base.${res.ext}", res.mime, MediaKind.AUDIO, res.mime)
            }
            return
        }
        complete(id, part, name, ctype)
    }

    private fun reportExtract(id: Long, pos: Long, dur: Long) {
        if (dur > 0) update(id) { it.copy(downloaded = (pos * 100 / dur).coerceIn(0, 100)) }
    }

    private suspend fun extractAndSave(t: DownloadTask, src: File, name: String) {
        update(t.id) { it.copy(note = "Extracting audio\u2026", total = 100, downloaded = 0, speedBps = 0, isHls = false) }
        val res = withContext(Dispatchers.IO) {
            AudioTools.fromFile(src, File(app.cacheDir, "audio")) { pos, dur -> reportExtract(t.id, pos, dur) }
        }
        src.delete()
        val base = Naming.sanitize(name.substringBeforeLast('.', name))
        complete(t.id, res.file, "$base.${res.ext}", res.mime, MediaKind.AUDIO, res.mime)
    }

    /** Audio extraction from a video that is already on the phone (content:// or file://). */
    private suspend fun runLocalAudio(t: DownloadTask) {
        update(t.id) { it.copy(note = "Extracting audio\u2026", total = 100, downloaded = 0, speedBps = 0, isHls = false) }
        val res = withContext(Dispatchers.IO) {
            AudioTools.fromUri(app, Uri.parse(t.url), File(app.cacheDir, "audio")) { pos, dur -> reportExtract(t.id, pos, dur) }
        }
        val base = Naming.sanitize(t.fileName.substringBeforeLast('.', t.fileName))
        complete(t.id, res.file, "$base.${res.ext}", res.mime, MediaKind.AUDIO, res.mime)
    }

    private fun complete(
        id: Long, part: File, name: String, ctype: String?,
        kindOverride: MediaKind? = null, mimeOverride: String? = null
    ) {
        val t = get(id) ?: return
        val kind = kindOverride ?: t.kind
        val size = part.length()
        val mime = mimeOverride ?: Naming.mimeFor(name, ctype, kind)
        val uri = if (t.temp) {
            // only for playing: keep it in the app cache (not in Movies / Downloads); the player removes it when it closes
            val dir = File(app.cacheDir, TEMP_DIR).apply { mkdirs() }
            val f = File(dir, "${id}_" + Naming.sanitize(name))
            if (!part.renameTo(f)) part.copyTo(f, true)
            Uri.fromFile(f).toString()
        } else Storage.save(app, part, name, mime, kind)
        part.delete()
        metaFile(id).delete()
        update(id) {
            it.copy(
                state = DlState.DONE, savedUri = uri, fileName = name, kind = kind, total = size, downloaded = size,
                isHls = false, error = null, speedBps = 0, note = null
            )
        }
        persist()
    }

    // ---------- persistence ----------

    private fun persist() {
        val arr = JSONArray()
        _tasks.value.filter { !it.temp }.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id); put("url", t.url); put("name", t.fileName); put("kind", t.kind.name)
                put("ref", t.referer ?: ""); put("ua", t.userAgent ?: ""); put("cookie", t.cookie ?: "")
                put("state", t.state.name); put("total", t.total); put("done", t.downloaded)
                put("err", t.error ?: ""); put("uri", t.savedUri ?: ""); put("hls", t.isHls); put("audio", t.audioOnly)
            })
        }
        app.getSharedPreferences("pj_downloads", Context.MODE_PRIVATE).edit().putString("tasks", arr.toString()).apply()
    }

    private fun load() {
        val raw = app.getSharedPreferences("pj_downloads", Context.MODE_PRIVATE).getString("tasks", null) ?: return
        try {
            val arr = JSONArray(raw)
            val list = ArrayList<DownloadTask>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                var state = DlState.valueOf(o.getString("state"))
                if (state == DlState.RUNNING || state == DlState.QUEUED) state = DlState.PAUSED
                list.add(
                    DownloadTask(
                        id = o.getLong("id"), url = o.getString("url"), fileName = o.getString("name"),
                        kind = MediaKind.valueOf(o.getString("kind")),
                        referer = o.optString("ref").ifEmpty { null },
                        userAgent = o.optString("ua").ifEmpty { null },
                        cookie = o.optString("cookie").ifEmpty { null },
                        state = state, total = o.optLong("total", -1), downloaded = o.optLong("done", 0),
                        error = o.optString("err").ifEmpty { null },
                        savedUri = o.optString("uri").ifEmpty { null }, isHls = o.optBoolean("hls", false),
                        audioOnly = o.optBoolean("audio", false)
                    )
                )
            }
            _tasks.value = list
            list.maxOfOrNull { it.id }?.let { if (it > idGen.get()) idGen.set(it) }
        } catch (_: Exception) {
        }
    }
}
