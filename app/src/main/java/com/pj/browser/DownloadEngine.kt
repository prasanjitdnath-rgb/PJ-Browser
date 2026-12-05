package com.pj.browser

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Download manager: parallel queue, pause/resume (HTTP Range), plain HLS (.m3u8) downloads,
 * persistence across app restarts. Encrypted/DRM streams are intentionally not supported.
 */
object DownloadEngine {
    private lateinit var app: Context
    private val lock = Any()
    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val calls = ConcurrentHashMap<Long, Call>()
    private val idGen = AtomicLong(System.currentTimeMillis())

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .dns(DnsManager.okDns)
            .proxySelector(UserProxy.selector)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    fun init(context: Context) {
        app = context.applicationContext
        load()
    }

    // ---------- public API ----------

    fun enqueue(
        url: String, name: String?, kind: MediaKind,
        referer: String?, userAgent: String?, cookie: String?
    ): Long {
        synchronized(lock) {
            _tasks.value.firstOrNull {
                it.url == url && (it.state == DlState.QUEUED || it.state == DlState.RUNNING || it.state == DlState.PAUSED)
            }?.let { return it.id }
        }
        val hls = url.substringBefore('?').lowercase().endsWith(".m3u8")
        var fileName = Naming.sanitize(name ?: Naming.fromUrl(url))
        if (hls && !fileName.lowercase().endsWith(".ts") && !fileName.lowercase().endsWith(".mp4")) {
            fileName = fileName.substringBeforeLast('.', fileName) + ".ts"
        }
        val task = DownloadTask(
            id = idGen.incrementAndGet(), url = url, fileName = fileName, kind = kind,
            referer = referer, userAgent = userAgent, cookie = cookie, isHls = hls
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
        calls[id]?.cancel()
        jobs[id]?.cancel()
    }

    fun resume(id: Long) {
        val t = get(id) ?: return
        if (t.state != DlState.PAUSED && t.state != DlState.FAILED) return
        setState(id, DlState.QUEUED)
        schedule()
    }

    fun remove(id: Long, deleteFile: Boolean) {
        val t = get(id) ?: return
        calls[id]?.cancel()
        jobs[id]?.cancel()
        partFile(id).delete()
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

    // ---------- internals ----------

    private fun get(id: Long): DownloadTask? = _tasks.value.firstOrNull { it.id == id }

    private fun update(id: Long, f: (DownloadTask) -> DownloadTask) {
        synchronized(lock) { _tasks.value = _tasks.value.map { if (it.id == id) f(it) else it } }
    }

    private fun setState(id: Long, state: DlState, error: String? = null) {
        update(id) { it.copy(state = state, error = error) }
        persist()
    }

    private fun partFile(id: Long): File =
        File(app.filesDir, "parts").apply { mkdirs() }.let { File(it, "$id.part") }

    private fun schedule() {
        var started = false
        synchronized(lock) {
            var running = _tasks.value.count { it.state == DlState.RUNNING }
            for (t in _tasks.value.filter { it.state == DlState.QUEUED }) {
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
        update(id) { it.copy(state = DlState.RUNNING, error = null) }
        jobs[id] = scope.launch {
            try {
                val t = get(id) ?: return@launch
                if (t.isHls) runHls(t) else runHttp(t)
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

    private fun request(t: DownloadTask, url: String, range: Long = 0): Request =
        Request.Builder().url(url).apply {
            t.userAgent?.let { header("User-Agent", it) }
            t.referer?.let { if (it.startsWith("http")) header("Referer", it) }
            t.cookie?.let { if (it.isNotBlank()) header("Cookie", it) }
            if (range > 0) header("Range", "bytes=$range-")
        }.build()

    private suspend fun runHttp(t: DownloadTask) {
        val part = partFile(t.id)
        var offset = if (part.exists()) part.length() else 0L
        val call = client.newCall(request(t, t.url, offset))
        calls[t.id] = call
        call.execute().use { resp ->
            if (resp.code == 416) {
                part.delete()
                update(t.id) { it.copy(downloaded = 0) }
                throw IOException("Server rejected resume - tap retry to restart")
            }
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Empty response")
            val ctype = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
            if (t.kind != MediaKind.OTHER && ctype == "text/html") {
                throw IOException("Server returned a web page instead of a file")
            }
            val append = resp.code == 206 && offset > 0
            if (!append) offset = 0
            val total = if (body.contentLength() >= 0) body.contentLength() + offset else -1L
            val name = Naming.ensureExtension(Naming.fromContentDisposition(resp.header("Content-Disposition")) ?: t.fileName, ctype)
            update(t.id) { it.copy(total = total, downloaded = offset, fileName = name) }

            var done = offset
            var lastUi = 0L
            body.byteStream().use { input ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastUi > 300) {
                            lastUi = now
                            update(t.id) { it.copy(downloaded = done) }
                        }
                    }
                }
            }
            complete(t.id, part, name, ctype)
        }
    }

    private suspend fun runHls(t: DownloadTask) {
        val part = partFile(t.id)
        part.delete()
        var playlistUrl = t.url
        var text = fetchText(t, playlistUrl)

        if (text.contains("#EXT-X-STREAM-INF")) {
            val lines = text.lines()
            var best: String? = null
            var bestBw = -1L
            for (i in lines.indices) {
                if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
                val bw = Regex("BANDWIDTH=(\\d+)").find(lines[i])?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim()
                if (uri != null && bw > bestBw) { bestBw = bw; best = uri }
            }
            playlistUrl = resolve(playlistUrl, best ?: throw IOException("No stream variants found"))
            text = fetchText(t, playlistUrl)
        }

        if (Regex("#EXT-X-KEY:.*METHOD=(?!NONE)").containsMatchIn(text)) {
            throw IOException("Encrypted (DRM) streams are not supported")
        }
        if (!text.contains("#EXT-X-ENDLIST")) throw IOException("Live streams are not supported")

        val mapUri = Regex("#EXT-X-MAP:.*URI=\"([^\"]+)\"").find(text)?.groupValues?.get(1)
        val segments = text.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { resolve(playlistUrl, it) }
        if (segments.isEmpty()) throw IOException("Playlist has no segments")

        val ext = if (mapUri != null) "mp4" else "ts"
        val name = t.fileName.substringBeforeLast('.', t.fileName) + "." + ext
        update(t.id) { it.copy(total = segments.size.toLong(), downloaded = 0, fileName = name) }

        FileOutputStream(part).use { out ->
            if (mapUri != null) copyUrl(t, resolve(playlistUrl, mapUri), out)
            segments.forEachIndexed { i, seg ->
                currentCoroutineContext().ensureActive()
                copyUrl(t, seg, out)
                update(t.id) { it.copy(downloaded = (i + 1).toLong()) }
            }
        }
        complete(t.id, part, name, if (ext == "mp4") "video/mp4" else "video/mp2t")
    }

    private fun resolve(base: String, rel: String): String =
        base.toHttpUrlOrNull()?.resolve(rel)?.toString() ?: rel

    private fun fetchText(t: DownloadTask, url: String): String {
        val call = client.newCall(request(t, url))
        calls[t.id] = call
        call.execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return r.body?.string() ?: throw IOException("Empty playlist")
        }
    }

    private fun copyUrl(t: DownloadTask, url: String, out: OutputStream) {
        val call = client.newCall(request(t, url))
        calls[t.id] = call
        call.execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body?.byteStream()?.use { it.copyTo(out) } ?: throw IOException("Empty segment")
        }
    }

    private fun complete(id: Long, part: File, name: String, ctype: String?) {
        val t = get(id) ?: return
        val size = part.length()
        val mime = Naming.mimeFor(name, ctype, t.kind)
        val uri = Storage.save(app, part, name, mime, t.kind)
        part.delete()
        update(id) {
            it.copy(state = DlState.DONE, savedUri = uri, fileName = name, total = size, downloaded = size, isHls = false, error = null)
        }
        persist()
    }

    // ---------- persistence ----------

    private fun persist() {
        val arr = JSONArray()
        _tasks.value.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id); put("url", t.url); put("name", t.fileName); put("kind", t.kind.name)
                put("ref", t.referer ?: ""); put("ua", t.userAgent ?: ""); put("cookie", t.cookie ?: "")
                put("state", t.state.name); put("total", t.total); put("done", t.downloaded)
                put("err", t.error ?: ""); put("uri", t.savedUri ?: ""); put("hls", t.isHls)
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
                        savedUri = o.optString("uri").ifEmpty { null }, isHls = o.optBoolean("hls", false)
                    )
                )
            }
            _tasks.value = list
            list.maxOfOrNull { it.id }?.let { if (it > idGen.get()) idGen.set(it) }
        } catch (_: Exception) {
        }
    }
}
