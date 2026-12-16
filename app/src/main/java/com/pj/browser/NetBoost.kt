package com.pj.browser

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.webkit.WebView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * Warms the network before it is needed: the addresses of a site (and of the sites its page links to) are looked up in the
 * background, so the first tap on a link or the first request of a new page does not wait for DNS.
 *
 * Also knows whether the connection is slow (weak signal / 2G-3G / Data Saver, or the last pages took very long): then
 * the browser loads text first, pictures last, does not pre-load videos and does not spend data on pre-fetching links.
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

    /** After a page has loaded: look up the sites it links to (max 14), so the next tap is quick. Skipped on a slow connection (saves data). */
    fun prewarmLinks(wv: WebView) {
        if (isSlow(wv.context)) return
        wv.evaluateJavascript(LINK_HOSTS_JS) { raw ->
            val s = raw?.trim('"') ?: return@evaluateJavascript
            if (s.isEmpty() || s == "null") return@evaluateJavascript
            s.split(',').forEach { prewarm(it.substringBefore(':')) }
        }
    }

    // ---------------------------------------------------------------- slow connection detection

    private val recentLoads = ArrayDeque<Long>()      // how long the last pages took (ms)
    private var startedAt = 0L
    @Volatile private var cachedAt = 0L
    @Volatile private var cachedSlow = false

    fun pageStarted() { startedAt = SystemClock.elapsedRealtime() }

    /** A page finished: remember how long it took (pages that took very long show that the connection is slow). */
    fun pageFinished() {
        if (startedAt == 0L) return
        val ms = SystemClock.elapsedRealtime() - startedAt
        startedAt = 0L
        synchronized(recentLoads) {
            recentLoads.addLast(ms)
            while (recentLoads.size > 4) recentLoads.removeFirst()
        }
        cachedAt = 0L
    }

    /** True on a slow or saving-data connection (and Browser Settings > "Slow-internet boost" is on). */
    fun isSlow(ctx: Context): Boolean {
        if (!Prefs.slowBoost) return false
        val now = SystemClock.elapsedRealtime()
        if (now - cachedAt < 4_000) return cachedSlow
        var slow = false
        try {
            val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (cm != null && caps != null) {
                val kbps = caps.linkDownstreamBandwidthKbps
                if (kbps in 1..2_500) slow = true
                if (!slow && Build.VERSION.SDK_INT >= 24 && cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED).not()) slow = true
            }
        } catch (_: Throwable) {}
        if (!slow) {
            synchronized(recentLoads) {
                // the last three pages each needed more than 7 seconds
                if (recentLoads.size >= 3 && recentLoads.toList().takeLast(3).all { it > 7_000 }) slow = true
            }
        }
        cachedSlow = slow
        cachedAt = now
        return slow
    }

    /** Page script for slow connections: videos / audio do not pre-load, iframes and pictures load only when scrolled to. */
    const val SLOW_JS =
        "(function(){if(window.__pjSlow)return;window.__pjSlow=1;" +
        "var f=function(n){try{if(n.tagName==='VIDEO'||n.tagName==='AUDIO'){if(n.paused&&!n.autoplay)n.preload='none'}" +
        "else if(n.tagName==='IMG'){if(!n.hasAttribute('decoding'))n.decoding='async'}}catch(e){}};" +
        "document.querySelectorAll('video,audio,img').forEach(f);" +
        "new MutationObserver(function(m){m.forEach(function(r){r.addedNodes.forEach(function(n){if(n.nodeType===1){f(n);if(n.querySelectorAll)n.querySelectorAll('video,audio,img').forEach(f)}})})})" +
        ".observe(document.documentElement,{childList:true,subtree:true})})()"
}
