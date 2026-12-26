package com.pj.browser

import android.net.Uri
import android.util.Xml
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class NewsItem(val title: String, val url: String, val source: String, var image: String, val timeMs: Long)

/**
 * "Latest news" on the start page: the country and the kind of news come from Browser Settings.
 * The list (about 60 headlines) is fetched once from public news RSS feeds, kept for 10 minutes, and the start page asks for it
 * 10 headlines at a time while the user scrolls (10 + 10 + 10 ...).
 */
object NewsFeed {
    val PAGE = 10

    /** code -> display name */
    val countries = linkedMapOf(
        "IN" to "India", "US" to "United States", "GB" to "United Kingdom", "CA" to "Canada", "AU" to "Australia",
        "NZ" to "New Zealand", "IE" to "Ireland", "SG" to "Singapore", "MY" to "Malaysia", "PH" to "Philippines",
        "ZA" to "South Africa", "NG" to "Nigeria", "KE" to "Kenya", "PK" to "Pakistan", "BD" to "Bangladesh",
        "LK" to "Sri Lanka", "NP" to "Nepal", "AE" to "United Arab Emirates", "SA" to "Saudi Arabia"
    )

    /** key -> (label, search words, Google topic) */
    val types = linkedMapOf(
        "top" to Triple("Top stories", "latest news", ""),
        "business" to Triple("Business", "business news", "BUSINESS"),
        "stock" to Triple("Stock market", "stock market", ""),
        "politics" to Triple("Politics", "politics", ""),
        "world" to Triple("International", "world news", "WORLD"),
        "tech" to Triple("Technology", "technology news", "TECHNOLOGY"),
        "sports" to Triple("Sports", "sports news", "SPORTS"),
        "entertainment" to Triple("Entertainment", "entertainment news", "ENTERTAINMENT"),
        "science" to Triple("Science", "science news", "SCIENCE"),
        "health" to Triple("Health", "health news", "HEALTH")
    )

    private val bingMarkets = setOf("IN", "US", "GB", "CA", "AU", "NZ", "IE", "SG", "MY", "PH", "ZA")

    fun enabled() = Prefs.bool("news_enabled", true)
    fun country() = Prefs.str("news_country", "IN").takeIf { countries.containsKey(it) } ?: "IN"
    fun type() = Prefs.str("news_type", "top").takeIf { types.containsKey(it) } ?: "top"
    fun adCode() = Prefs.str("news_ad_code", "").trim()
    fun autoLoad() = Prefs.bool("news_autoload", true)

    /** changes when the user changes any news setting (the start page then reloads) */
    fun signature() = "${enabled()}|${country()}|${type()}|${adCode().hashCode()}|${autoLoad()}"

    fun title(): String = "Latest news - " + countries[country()] + " - " + types[type()]!!.first

    private class Cached(val key: String, val at: Long, val items: List<NewsItem>)
    @Volatile private var cache: Cached? = null

    private val client by lazy {
        Http.base.newBuilder().dns(DnsManager.okDns).followRedirects(true)
            .connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
    }

    /** All headlines for the current settings (blocking: call from a background thread). */
    fun load(): List<NewsItem> {
        val cc = country(); val ty = type()
        val key = "$cc|$ty"
        cache?.let { if (it.key == key && System.currentTimeMillis() - it.at < 10 * 60_000 && it.items.isNotEmpty()) return it.items }
        var items = try { fromBing(cc, ty) } catch (_: Exception) { emptyList() }
        if (items.size < 5) items = try { fromGoogle(cc, ty) } catch (_: Exception) { items }
        if (items.isNotEmpty()) cache = Cached(key, System.currentTimeMillis(), items)
        return items.ifEmpty { cache?.takeIf { it.key == key }?.items ?: emptyList() }
    }

    /** Own threads: the shared single background thread (history, favicons) must never wait for the network. */
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(4) { r -> Thread(r, "news").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    fun run(block: () -> Unit) { pool.execute { try { block() } catch (_: Throwable) {} } }

    fun prefetch() { if (enabled()) run { load() } }

    // ---------------------------------------------------------------- thumbnails: the article's own preview picture (og:image)

    private val imgCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"

    private val imgClient by lazy {
        Http.base.newBuilder().dns(DnsManager.okDns).followRedirects(true)
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(6, TimeUnit.SECONDS).build()
    }

    private val ogRe1 = Regex("<meta[^>]+(?:property|name)=[\"'](?:og:image(?::secure_url)?|twitter:image(?::src)?)[\"'][^>]*content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val ogRe2 = Regex("<meta[^>]+content=[\"']([^\"']+)[\"'][^>]*(?:property|name)=[\"'](?:og:image(?::secure_url)?|twitter:image(?::src)?)[\"']", RegexOption.IGNORE_CASE)

    /** Google News links point to a redirect page; this finds the publisher's real address (older links hold it inside, newer ones need Google's lookup). */
    private fun decodeGoogle(link: String): String? {
        val u = Uri.parse(link)
        val segs = u.pathSegments
        if (u.host != "news.google.com" || segs.size < 2 || segs[segs.size - 2] !in setOf("articles", "read")) return null
        val id = segs.last()
        try {
            val bytes = android.util.Base64.decode(id, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
            var d = String(bytes, Charsets.ISO_8859_1)
            if (d.startsWith("\u0008\u0013\"")) d = d.substring(3)
            if (d.endsWith("\u00d2\u0001\u0000")) d = d.dropLast(3)
            if (d.isNotEmpty()) {
                val len = d[0].code and 0xff
                d = if (len >= 0x80) d.substring(minOf(2, d.length), minOf(d.length, len + 1)) else d.substring(1, minOf(d.length, len + 1))
                if (!d.startsWith("AU_yqL") && d.startsWith("http")) return d
            }
        } catch (_: Exception) {}
        return try {
            val page = Request.Builder().url("https://news.google.com/rss/articles/$id?hl=en-US&gl=US&ceid=US:en").header("User-Agent", UA).header("Cookie", "CONSENT=YES+cb").build()
                .let { imgClient.newCall(it).execute().use { r -> r.body?.string() ?: "" } }
            val sg = Regex("data-n-a-sg=\"([^\"]+)\"").find(page)?.groupValues?.get(1) ?: return null
            val ts = Regex("data-n-a-ts=\"([^\"]+)\"").find(page)?.groupValues?.get(1) ?: return null
            val inner = "[\"garturlreq\",[[\"X\",\"X\",[\"X\",\"X\"],null,null,1,1,\"US:en\",null,1,null,null,null,null,null,0,1],\"X\",\"X\",1,[1,1,1],1,1,null,0,0,null,0],\"$id\",$ts,\"$sg\"]"
            val freq = "[[[\"Fbv4je\"," + JSONObject.quote(inner) + ",null,\"generic\"]]]"
            val body = okhttp3.FormBody.Builder().add("f.req", freq).build()
            val req = Request.Builder().url("https://news.google.com/_/DotsSplashUi/data/batchexecute").post(body)
                .header("User-Agent", UA).header("Cookie", "CONSENT=YES+cb").build()
            val text = imgClient.newCall(req).execute().use { r -> r.body?.string() ?: "" }
            val line = text.lines().firstOrNull { it.startsWith("[[") } ?: return null
            val res = JSONArray(JSONArray(line).getJSONArray(0).getString(2))
            res.getString(1).takeIf { it.startsWith("http") }
        } catch (_: Exception) { null }
    }

    /** The preview picture of an article ("" if it has none): only the first 200 KB of the page are read. */
    private fun ogImage(link: String): String {
        imgCache[link]?.let { return it }
        var found = ""
        var definitive = true
        try {
            val pageUrl = decodeGoogle(link) ?: link
            if (!pageUrl.contains("news.google.com")) {
                val req = Request.Builder().url(pageUrl).header("User-Agent", UA).header("Accept", "text/html").build()
                imgClient.newCall(req).execute().use { r ->
                    if (r.isSuccessful) {
                        val html = r.peekBody(200_000).string()
                        val raw = (ogRe1.find(html) ?: ogRe2.find(html))?.groupValues?.get(1)?.replace("&amp;", "&") ?: ""
                        if (raw.isNotBlank()) {
                            found = try { java.net.URL(java.net.URL(r.request.url.toString()), raw).toString() } catch (_: Exception) { raw }
                        }
                    }
                }
            }
        } catch (_: Exception) { definitive = false }   // a time-out is not "no picture": ask again next time
        if (definitive) {
            if (imgCache.size > 300) imgCache.clear()
            imgCache[link] = found
        }
        return found
    }

    /** Looks up the thumbnails of these headlines (by position in the list), a few at a time; [onImage] is called as each one arrives. */
    fun resolveImages(indices: List<Int>, onImage: (Int, String) -> Unit) {
        val all = load()
        for (i in indices.distinct().take(12)) {
            val n = all.getOrNull(i) ?: continue
            if (n.image.isNotBlank()) { onImage(i, n.image); continue }
            run {
                val img = ogImage(n.url)
                if (img.isNotBlank()) { n.image = img; onImage(i, img) }
            }
        }
    }

    /** One page for the start page: {"offset":0,"items":[...],"done":false} */
    fun pageJson(offset: Int): String {
        val all = load()
        val to = minOf(all.size, offset + PAGE)
        val arr = JSONArray()
        for (i in offset until to) {
            val n = all[i]
            arr.put(JSONObject().put("x", i).put("t", n.title).put("u", n.url).put("s", n.source).put("i", n.image).put("a", ago(n.timeMs)))
        }
        return JSONObject().put("offset", offset).put("items", arr).put("done", to >= all.size).put("error", all.isEmpty()).toString()
    }

    private fun ago(ms: Long): String {
        if (ms <= 0) return ""
        val m = (System.currentTimeMillis() - ms) / 60_000
        return when {
            m < 1 -> "just now"
            m < 60 -> "${m}m ago"
            m < 24 * 60 -> "${m / 60}h ago"
            else -> "${m / (24 * 60)}d ago"
        }
    }

    private fun get(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
            .header("Accept", "application/rss+xml, application/xml, text/xml, */*").build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            return r.body?.string() ?: ""
        }
    }

    // ---------------------------------------------------------------- Bing News RSS (has thumbnails)

    private fun fromBing(cc: String, ty: String): List<NewsItem> {
        val (_, words, _) = types[ty]!!
        val q = if (ty == "world") words else words + " " + countries[cc]
        val mkt = if (cc in bingMarkets) "en-$cc" else "en-US"
        val url = "https://www.bing.com/news/search?q=" + Uri.encode(q) + "&format=rss&mkt=$mkt&cc=$cc&setlang=en&count=60&qft=" + Uri.encode("sortbydate=\"1\"")
        return parse(get(url), true)
    }

    // ---------------------------------------------------------------- Google News RSS (fallback, no thumbnails)

    private fun fromGoogle(cc: String, ty: String): List<NewsItem> {
        val (_, words, topic) = types[ty]!!
        val tail = "hl=en-$cc&gl=$cc&ceid=$cc:en"
        val url = when {
            topic.isNotEmpty() -> "https://news.google.com/rss/headlines/section/topic/$topic?$tail"
            ty == "top" -> "https://news.google.com/rss?$tail"
            else -> "https://news.google.com/rss/search?q=" + Uri.encode(words) + "&$tail"
        }
        return parse(get(url), false)
    }

    private val dateFmts = listOf("EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, dd MMM yyyy HH:mm:ss Z")

    private fun parseDate(s: String): Long {
        for (f in dateFmts) try {
            val d = SimpleDateFormat(f, Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }.parse(s.trim())
            if (d != null) return d.time
        } catch (_: Exception) {}
        return 0L
    }

    private fun parse(xml: String, bing: Boolean): List<NewsItem> {
        val out = ArrayList<NewsItem>()
        val seen = HashSet<String>()
        val p = Xml.newPullParser()
        p.setInput(StringReader(xml))
        var inItem = false
        var title = ""; var link = ""; var src = ""; var img = ""; var date = ""
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    val n = p.name
                    if (n == "item") { inItem = true; title = ""; link = ""; src = ""; img = ""; date = "" }
                    else if (inItem) when (n) {
                        "title" -> title = p.nextText().trim()
                        "link" -> link = p.nextText().trim()
                        "pubDate" -> date = p.nextText().trim()
                        "News:Source", "source" -> src = p.nextText().trim()
                        "News:Image" -> img = p.nextText().trim()
                    }
                }
                XmlPullParser.END_TAG -> if (p.name == "item" && inItem) {
                    inItem = false
                    var t = title
                    var s = src
                    if (!bing && s.isEmpty() && t.contains(" - ")) { s = t.substringAfterLast(" - "); t = t.substringBeforeLast(" - ") }
                    else if (!bing && s.isNotEmpty() && t.endsWith(" - $s")) t = t.removeSuffix(" - $s")
                    val real = if (bing) (try { Uri.parse(link).getQueryParameter("url") } catch (_: Exception) { null }) ?: link else link
                    if (t.isNotBlank() && real.startsWith("http") && seen.add(t.lowercase().take(60))) {
                        val image = if (img.startsWith("//")) "https:$img" else img
                        out.add(NewsItem(t, real, s, image.takeIf { it.startsWith("http") } ?: "", parseDate(date)))
                    }
                }
            }
            ev = p.next()
        }
        return out.take(60)
    }
}
