package com.pj.browser

import android.webkit.WebView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * Warms the network before it is needed: the addresses of a site (and of the sites its page links to) are looked up in the
 * background, so the first tap on a link or the first request of a new page does not wait for DNS.
 */
object NetBoost {
    private val pool = Executors.newFixedThreadPool(3, ThreadFactory { r -> Thread(r, "net-warm").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } })
    private val warmed = ConcurrentHashMap<String, Long>()

    fun prewarm(host: String?) {
        if (host.isNullOrBlank() || host.contains(' ')) return
        val now = System.currentTimeMillis()
        val last = warmed[host]
        if (last != null && now - last < 120_000) return
        if (warmed.size > 400) warmed.clear()
        warmed[host] = now
        pool.execute { try { DnsManager.lookup(host) } catch (_: Throwable) {} }
    }

    private const val LINK_HOSTS_JS =
        "(function(){var a=document.links,h={},o=[];for(var i=0;i<a.length&&o.length<14;i++){var u=a[i].host;if(u&&!h[u]&&u!==location.host){h[u]=1;o.push(u)}}return o.join(',')})()"

    /** After a page has loaded: look up the sites it links to (max 14), so the next tap is quick. */
    fun prewarmLinks(wv: WebView) {
        wv.evaluateJavascript(LINK_HOSTS_JS) { raw ->
            val s = raw?.trim('"') ?: return@evaluateJavascript
            if (s.isEmpty() || s == "null") return@evaluateJavascript
            s.split(',').forEach { prewarm(it.substringBefore(':')) }
        }
    }
}
