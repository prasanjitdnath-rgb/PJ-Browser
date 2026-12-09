package com.pj.browser

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.TimeUnit

/**
 * Best-effort helpers that read the PUBLIC stream information a site already gives to its own
 * embedded player (Dailymotion, Vimeo) or places in the page source (Facebook, Instagram public
 * videos). No logins, DRM or signature ciphers are bypassed: private, protected or encrypted
 * videos are simply not found. YouTube is intentionally not supported.
 */
object SiteExtractors {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    private val client: OkHttpClient by lazy {
        Http.base.newBuilder()
            .dns(DnsManager.okDns)
            .proxySelector(UserProxy.selector)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    fun needsHtml(host: String): Boolean =
        host.endsWith("facebook.com") || host == "fb.watch" || host.endsWith("instagram.com")

    fun isYouTube(host: String): Boolean =
        host.endsWith("youtube.com") || host == "youtu.be" || host.endsWith("youtube-nocookie.com")

    suspend fun extract(pageUrl: String, pageTitle: String, html: String?): List<SniffedMedia> =
        withContext(Dispatchers.IO) {
            val host = Uri.parse(pageUrl).host?.lowercase() ?: return@withContext emptyList()
            try {
                when {
                    host.endsWith("dailymotion.com") || host == "dai.ly" -> dailymotion(pageUrl, pageTitle)
                    host.endsWith("vimeo.com") -> vimeo(pageUrl, pageTitle)
                    host.endsWith("facebook.com") || host == "fb.watch" -> pageSource(html, pageUrl, pageTitle, facebookKeys)
                    host.endsWith("instagram.com") -> pageSource(html, pageUrl, pageTitle, instagramKeys)
                    else -> emptyList()
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

    private fun getJson(url: String, referer: String): JSONObject? {
        val req = Request.Builder().url(url).header("User-Agent", UA).header("Referer", referer).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            return JSONObject(r.body?.string() ?: return null)
        }
    }

    private fun dailymotion(pageUrl: String, pageTitle: String): List<SniffedMedia> {
        val id = Regex("(?:video/|embed/video/|dai\\.ly/)([A-Za-z0-9]+)").find(pageUrl)?.groupValues?.get(1)
            ?: return emptyList()
        val j = getJson("https://www.dailymotion.com/player/metadata/video/$id", "https://www.dailymotion.com/")
            ?: return emptyList()
        val title = Naming.sanitize(j.optString("title", pageTitle).ifBlank { pageTitle })
        val q = j.optJSONObject("qualities") ?: return emptyList()
        val out = ArrayList<SniffedMedia>()

        var m3u8: String? = null
        q.optJSONArray("auto")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString("type").contains("mpegURL", true)) m3u8 = o.optString("url")
            }
        }
        m3u8?.let { master ->
            out.add(SniffedMedia(master, MediaKind.VIDEO, "$title (best).ts", pageUrl))
            for (h in listOf(1080, 720, 480, 380, 240)) {
                if (q.has(h.toString())) out.add(SniffedMedia("$master#pjq=$h", MediaKind.VIDEO, "$title ${h}p.ts", pageUrl))
            }
        }
        // progressive MP4 files, when the site offers them
        for (key in q.keys()) {
            if (key == "auto") continue
            val arr = q.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString("type").contains("mp4", true)) {
                    out.add(SniffedMedia(o.optString("url"), MediaKind.VIDEO, "$title ${key}p.mp4", pageUrl))
                }
            }
        }
        return out
    }

    private fun vimeo(pageUrl: String, pageTitle: String): List<SniffedMedia> {
        val id = Regex("vimeo\\.com/(?:.*/)?(\\d+)").find(pageUrl)?.groupValues?.get(1) ?: return emptyList()
        val j = getJson("https://player.vimeo.com/video/$id/config", "https://vimeo.com/") ?: return emptyList()
        val title = Naming.sanitize(j.optJSONObject("video")?.optString("title")?.ifBlank { null } ?: pageTitle)
        val files = j.optJSONObject("request")?.optJSONObject("files") ?: return emptyList()
        val out = ArrayList<SniffedMedia>()
        files.optJSONArray("progressive")?.let { arr ->
            val list = (0 until arr.length()).map { arr.getJSONObject(it) }.sortedByDescending { it.optInt("height") }
            list.forEach { o ->
                out.add(SniffedMedia(o.optString("url"), MediaKind.VIDEO, "$title ${o.optString("quality")}.mp4", pageUrl))
            }
        }
        if (out.isEmpty()) {
            val cdns = files.optJSONObject("hls")?.optJSONObject("cdns")
            val first = cdns?.keys()?.asSequence()?.firstOrNull()?.let { cdns.optJSONObject(it)?.optString("url") }
            if (!first.isNullOrBlank()) out.add(SniffedMedia(first, MediaKind.VIDEO, "$title.ts", pageUrl))
        }
        return out
    }

    private val facebookKeys =
        Regex("\"(playable_url_quality_hd|playable_url|browser_native_hd_url|browser_native_sd_url|hd_src|sd_src)\"\\s*:\\s*\"(https:[^\"]+)\"")
    private val instagramKeys = Regex("\"(video_url|contentUrl)\"\\s*:\\s*\"(https:[^\"]+)\"")

    private fun unescape(s: String): String =
        try { (JSONTokener("\"$s\"").nextValue() as? String) ?: s } catch (_: Exception) { s.replace("\\/", "/") }

    private fun pageSource(html: String?, pageUrl: String, pageTitle: String, re: Regex): List<SniffedMedia> {
        val h = html ?: return emptyList()
        val title = Naming.sanitize(pageTitle.ifBlank { "video" })
        val seen = LinkedHashSet<String>()
        val out = ArrayList<SniffedMedia>()
        for (m in re.findAll(h)) {
            val url = unescape(m.groupValues[2])
            if (!url.startsWith("http") || !seen.add(url)) continue
            val label = if (m.groupValues[1].contains("hd", true)) "HD" else "SD"
            out.add(SniffedMedia(url, MediaKind.VIDEO, "$title $label.mp4", pageUrl))
            if (out.size >= 8) break
        }
        return out
    }
}
