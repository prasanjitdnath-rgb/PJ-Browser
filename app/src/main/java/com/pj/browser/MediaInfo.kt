package com.pj.browser

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Looks up file size (and stream duration) of media links without downloading them. */
object MediaInfo {
    data class Info(
        val size: Long,
        val approx: Boolean = false,
        val durationSec: Int = -1,
        val live: Boolean = false,
        val mime: String? = null,
        val ok: Boolean = true
    )

    private val cache = ConcurrentHashMap<String, Info>()
    private val client: OkHttpClient by lazy {
        Http.base.newBuilder()
            .dns(DnsManager.okDns)
            .proxySelector(UserProxy.selector)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    /** Result if already looked up, otherwise null (still pending). */
    fun cached(url: String): Info? = cache[url]

    suspend fun load(m: SniffedMedia, referer: String?, ua: String?, cookie: String?): Info =
        withContext(Dispatchers.IO) {
            cache[m.url] ?: run {
                val info = try {
                    if (m.url.substringBefore('#').substringBefore('?').lowercase().endsWith(".m3u8")) hls(m.url, referer, ua, cookie)
                    else http(m.url, referer, ua, cookie)
                } catch (_: Exception) {
                    Info(-1, ok = false)
                }
                cache[m.url] = info
                info
            }
        }

    private fun request(url: String, referer: String?, ua: String?, cookie: String?, head: Boolean, range: String? = null): Request =
        Request.Builder().url(url).apply {
            ua?.let { header("User-Agent", it) }
            referer?.takeIf { it.startsWith("http") }?.let { header("Referer", it) }
            cookie?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) }
            range?.let { header("Range", it) }
            if (head) head() else get()
        }.build()

    private fun http(url: String, referer: String?, ua: String?, cookie: String?): Info {
        try {
            client.newCall(request(url, referer, ua, cookie, head = true)).execute().use { r ->
                val len = r.header("Content-Length")?.toLongOrNull() ?: -1L
                if (r.isSuccessful && len > 0) {
                    return Info(len, mime = r.header("Content-Type")?.substringBefore(';')?.trim())
                }
            }
        } catch (_: IOException) {
        }
        client.newCall(request(url, referer, ua, cookie, head = false, range = "bytes=0-0")).execute().use { r ->
            val fromRange = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
            val len = fromRange ?: if (r.code == 200) (r.header("Content-Length")?.toLongOrNull() ?: -1L) else -1L
            return Info(len, mime = r.header("Content-Type")?.substringBefore(';')?.trim(), ok = r.isSuccessful)
        }
    }

    private fun text(url: String, referer: String?, ua: String?, cookie: String?): String =
        client.newCall(request(url, referer, ua, cookie, head = false)).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body?.string() ?: ""
        }

    private fun hls(url: String, referer: String?, ua: String?, cookie: String?): Info {
        var t = text(url, referer, ua, cookie)
        var bandwidth = 0L
        if (t.contains("#EXT-X-STREAM-INF")) {
            val v = Hls.pick(t, Hls.heightHint(url)) ?: throw IOException("No variants")
            bandwidth = v.bandwidth
            val resolved = url.toHttpUrlOrNull()?.resolve(v.uri)?.toString() ?: v.uri
            t = text(resolved, referer, ua, cookie)
        }
        if (!t.contains("#EXT-X-ENDLIST")) return Info(-1, live = true)
        val seconds = Regex("#EXTINF:([0-9.]+)").findAll(t)
            .fold(0.0) { acc, m -> acc + (m.groupValues[1].toDoubleOrNull() ?: 0.0) }.roundToInt()
        val size = if (bandwidth > 0 && seconds > 0) bandwidth / 8 * seconds else -1L
        return Info(size, approx = true, durationSec = if (seconds > 0) seconds else -1)
    }
}
