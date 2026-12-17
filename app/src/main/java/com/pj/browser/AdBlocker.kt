package com.pj.browser

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import java.nio.ByteBuffer
import java.util.Arrays
import java.util.concurrent.atomic.AtomicInteger

/**
 * Built-in ad blocker with three levels:
 *  - STRONG: ~88,000 known ad / tracker / malware hosts (StevenBlack/hosts, MIT licence, stored as a compact hash table),
 *            ad-looking URLs from third-party servers, hiding of ad boxes, click-jacking overlays and pop-up ads.
 *  - LIGHT ("partly off"): only the short list of well-known ad servers.
 *  - OFF.
 * Any website can also be switched off individually.
 */
object AdBlocker {
    const val OFF = "off"
    const val LIGHT = "light"
    const val STRONG = "strong"

    val mode: String get() = Prefs.adBlockMode
    val enabled: Boolean get() = mode != OFF

    /** Requests / pop-ups / redirects stopped since the app started. */
    val blocked = AtomicInteger(0)

    @Volatile private var big: LongArray? = null

    private val light: HashSet<String> = hashSetOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "google-analytics.com",
        "googletagservices.com",
        "adnxs.com",
        "adsrvr.org",
        "amazon-adsystem.com",
        "taboola.com",
        "outbrain.com",
        "criteo.com",
        "criteo.net",
        "scorecardresearch.com",
        "quantserve.com",
        "moatads.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "casalemedia.com",
        "advertising.com",
        "adform.net",
        "yieldmo.com",
        "smartadserver.com",
        "33across.com",
        "bidswitch.net",
        "mgid.com",
        "popads.net",
        "propellerads.com",
        "exoclick.com",
        "juicyads.com",
        "trafficjunky.com",
        "adcolony.com",
        "applovin.com",
        "revcontent.com",
        "zedo.com",
        "teads.tv",
        "adskeeper.com",
        "onclickads.net",
        "hotjar.com",
        "adsterra.com",
        "adcash.com",
        "clickadu.com",
        "hilltopads.net",
        "popcash.net",
        "richpush.co",
        "a-ads.com",
        "ad-maven.com",
        "admaven.com",
        "adtng.com",
        "trafficfactory.biz",
        "tsyndicate.com",
        "realsrv.com",
        "adsco.re",
        "bidr.io",
        "contextweb.com",
        "lijit.com",
        "sharethrough.com",
        "triplelift.com",
        "indexww.com",
        "sovrn.com",
        "media.net",
        "adblade.com",
        "nativeads.com",
        "content.ad",
        "ligatus.com",
        "zemanta.com",
        "serving-sys.com",
        "flashtalking.com",
        "innovid.com",
        "adition.com",
        "ml314.com",
        "krxd.net",
        "bluekai.com",
        "demdex.net",
        "everesttech.net",
        "omtrdc.net",
        "2o7.net",
        "chartbeat.net",
        "mouseflow.com",
        "crazyegg.com",
        "inmobi.com",
        "mopub.com",
        "vungle.com",
        "ironsrc.com",
        "supersonicads.com",
        "smaato.net",
        "tapjoy.com",
        "startappservice.com",
        "chartboost.com",
        "adfox.ru",
        "mc.yandex.ru",
        "googleads.g.doubleclick.net",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "stats.g.doubleclick.net",
        "adsymptotic.com",
        "rlcdn.com",
        "agkn.com",
        "tapad.com",
        "turn.com",
        "mathtag.com",
        "adsafeprotected.com",
        "doubleverify.com",
        "247realmedia.com",
        "atdmt.com",
        "revjet.com",
        "undertone.com",
        "conversantmedia.com",
        "lkqd.net",
        "spotxchange.com",
        "springserve.com",
        "tremorhub.com",
        "connatix.com",
        "primis.tech",
        "minutemedia-prebid.com",
        "adgrx.com",
        "dianomi.com",
        "yieldlab.net",
        "improvedigital.com",
        "1rx.io",
        "gumgum.com",
        "cpmstar.com"
    )

    /** Never touched by the URL-pattern rules (video and image delivery that merely looks "ad-like"). */
    private val safeHosts = listOf("googlevideo.com", "ytimg.com", "ggpht.com", "dmcdn.net", "gstatic.com", "googleapis.com", "fbcdn.net")

    /** Human-check / security-check services: blocking them makes sites say "browser not secure" or loop on "checking your browser". */
    private val securityHosts = listOf(
        "challenges.cloudflare.com", "hcaptcha.com", "recaptcha.net", "arkoselabs.com", "funcaptcha.com",
        "geetest.com", "captcha-delivery.com", "friendlycaptcha.com", "mtcaptcha.com"
    )

    private fun isSecurityCheck(uri: Uri): Boolean {
        val host = uri.host?.lowercase() ?: return false
        if (securityHosts.any { host == it || host.endsWith(".$it") }) return true
        return (host == "www.google.com" || host == "google.com") && (uri.path ?: "").startsWith("/recaptcha")
    }

    private val pathPatterns = listOf(
        Regex("(^|[/._-])(adserver|adservice|adframe|adsbygoogle|pagead|popunder|popads|doubleclick|googlesyndication|admanager|prebid|adsystem)([/._?&=-]|$)"),
        Regex("/(ads?|banners?|adverts?|advertising|sponsored|popups?)/"),
        Regex("[?&](adunit|ad_slot|adslot|ad_type|adtype|adformat)=")
    )

    private val secondLevel = setOf("co", "com", "org", "net", "gov", "edu", "ac", "or", "ne")

    // ------------------------------------------------------------------ setup

    /** Loads the big host table in the background (the light list works immediately). */
    fun preload(ctx: Context) {
        if (big != null) return
        val app = ctx.applicationContext
        Thread({
            try {
                app.assets.open("adhosts.bin").use { input ->
                    val bytes = input.readBytes()
                    val lb = ByteBuffer.wrap(bytes).asLongBuffer()
                    val arr = LongArray(lb.remaining())
                    lb.get(arr)
                    big = arr
                }
            } catch (_: Exception) {
            }
        }, "adblock-load").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    /** Old versions had a simple on/off switch: carry that choice over once. */
    fun migrate() {
        if (!Prefs.contains("adblock_mode")) Prefs.put("adblock_mode", Prefs.adBlockMode)
    }

    // ------------------------------------------------------------------ matching

    private fun fnv(s: String): Long {
        var h = -3750763034362895579L
        for (i in 0 until s.length) {
            h = h xor s[i].code.toLong()
            h *= 1099511628211L
        }
        return h
    }

    /** Walks up the domain labels (a.b.example.com -> b.example.com -> example.com): O(labels), no scanning. */
    fun hostBlocked(host: String, strong: Boolean): Boolean {
        var h = host.lowercase()
        val table = if (strong) big else null
        while (true) {
            if (light.contains(h)) return true
            if (table != null && Arrays.binarySearch(table, fnv(h)) >= 0) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
            if (h.indexOf('.') < 0) return false
        }
    }

    private fun registrable(host: String): String {
        val p = host.lowercase().split('.')
        if (p.size <= 2) return host.lowercase()
        val last2 = p.takeLast(2)
        return if (last2[1].length == 2 && last2[0] in secondLevel) p.takeLast(3).joinToString(".") else last2.joinToString(".")
    }

    private fun urlBlocked(uri: Uri, pageHost: String): Boolean {
        val host = uri.host ?: return false
        if (safeHosts.any { host == it || host.endsWith(".$it") }) return false
        if (pageHost.isNotEmpty() && registrable(host) == registrable(pageHost)) return false // only third-party requests
        val q = uri.encodedQuery
        val p = (uri.encodedPath ?: "").lowercase() + (if (q != null) "?" + q.lowercase() else "")
        for (r in pathPatterns) if (r.containsMatchIn(p)) return true
        return false
    }

    /** A page resource (script, image, frame...). */
    fun shouldBlock(uri: Uri, pageHost: String): Boolean {
        val m = mode
        if (m == OFF) return false
        if (pageHost.isNotEmpty() && siteAllowed(pageHost)) return false
        val host = uri.host ?: return false
        if (isSecurityCheck(uri)) return false
        val strong = m == STRONG
        if (hostBlocked(host, strong) || (strong && urlBlocked(uri, pageHost))) {
            blocked.incrementAndGet()
            return true
        }
        return false
    }

    /** A page trying to send the whole tab somewhere (ad redirects, pop-ups). */
    fun navigationBlocked(uri: Uri, pageHost: String, userTapped: Boolean): Boolean {
        val m = mode
        if (m == OFF) return false
        if (pageHost.isNotEmpty() && siteAllowed(pageHost)) return false
        val host = uri.host ?: return false
        if (isSecurityCheck(uri)) return false
        val strong = m == STRONG
        val hit = hostBlocked(host, strong) || (strong && !userTapped && urlBlocked(uri, pageHost))
        if (hit) blocked.incrementAndGet()
        return hit
    }

    // ------------------------------------------------------------------ per-site switch

    private var allowRaw = ""
    private var allowSet: Set<String> = emptySet()

    private fun allowed(): Set<String> {
        val raw = Prefs.adAllowRaw
        if (raw != allowRaw) {
            allowRaw = raw
            allowSet = raw.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        }
        return allowSet
    }

    fun siteAllowed(host: String): Boolean {
        val h = host.lowercase()
        return isYoutube(h) || allowed().any { h == it || h.endsWith(".$it") }
    }

    /** YouTube checks its own ad requests (and slows playback down when they fail): it is left alone - ads there are speed-skipped instead. */
    fun isYoutube(host: String): Boolean =
        host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")

    /** True if the request comes from a YouTube player (also one embedded in another website): judged by its Referer. */
    fun fromYoutube(referer: String?): Boolean {
        if (referer.isNullOrEmpty()) return false
        val h = try { Uri.parse(referer).host?.lowercase() } catch (_: Exception) { null } ?: return false
        return isYoutube(h)
    }

    fun allowedSites(): List<String> = allowed().sorted()

    fun allowSite(host: String) {
        val h = registrable(host)
        if (h.isNotEmpty()) Prefs.put("adblock_allow", (allowed() + h).joinToString(","))
    }

    fun blockSiteAgain(host: String) {
        val h = host.lowercase()
        Prefs.put("adblock_allow", allowed().filter { !(h == it || h.endsWith(".$it")) }.joinToString(","))
    }

    // ------------------------------------------------------------------ page script (STRONG only)

    fun cosmeticScript(): String =
        if (mode == STRONG) COSMETIC.replace("%ALLOW%", JSONArray(allowed().toList()).toString()) else ""

    private val COSMETIC: String = """
(function(){
  if(window.__pjAdCss) return; window.__pjAdCss=1;
  var allow=%ALLOW%, h=location.hostname.toLowerCase(), i;
  for(i=0;i<allow.length;i++){ if(h===allow[i]||h.endsWith('.'+allow[i])) return; }
  var skipCss=/(^|\.)(youtube|youtu|dailymotion)\./.test(h+'.');   // their ad skipping needs the ad boxes to stay
  try{
    if(!skipCss){
      var st=document.createElement('style'); st.id='pj-adcss';
      st.textContent='ins.adsbygoogle,.adsbygoogle,[id^="google_ads"],[id^="div-gpt-ad"],[id^="gpt-ad"],iframe[id^="google_ads_iframe"],iframe[src*="doubleclick.net"],iframe[src*="googlesyndication.com"],iframe[src*="adservice"],[data-ad-slot],[data-ad-unit],[data-adunit],[data-google-query-id],div[id^="taboola-"],div[class*="taboola"],[id^="outbrain"],.OUTBRAIN,.ob-widget,.trc_rbox_container,.ad-banner,.ad-container,.ad-wrapper,.ad-slot,.ad-unit,.ad-box,.advert,.advertisement,.adsbox,.ads-banner,.ads-container,.sponsored-ad,.sticky-ad,.popup-ad,.adthrive,.banner-ads,.top-ads,.bottom-ads{display:none!important;visibility:hidden!important;height:0!important;min-height:0!important;margin:0!important;padding:0!important}';
      (document.head||document.documentElement).appendChild(st);
    }
  }catch(e){}
  // transparent full-screen "click catchers" that open pop-ups on the first tap: remove them and swallow that tap
  var isCatcher=function(el){
    try{
      var cs=getComputedStyle(el);
      if(cs.position!=='fixed'&&cs.position!=='absolute') return false;
      var r=el.getBoundingClientRect();
      if(r.width<innerWidth*0.85||r.height<innerHeight*0.85) return false;
      var z=parseInt(cs.zIndex,10)||0, op=parseFloat(cs.opacity), bg=cs.backgroundColor;
      var clear=(op<0.08)||bg==='rgba(0, 0, 0, 0)'||bg==='transparent';
      if(!(clear&&z>=100)) return false;
      if(el.closest('[class*="player"],[id*="player"],[class*="video"],[id*="video"],[class*="modal"],[class*="dialog"],[role="dialog"]')) return false;
      if(el.querySelector('video,input,textarea,select,button,img,canvas,iframe')) return false;
      return true;
    }catch(e){ return false; }
  };
  document.addEventListener('click',function(e){
    var t=e.target;
    if(t&&t.nodeType===1&&t!==document.body&&t!==document.documentElement&&isCatcher(t)){
      e.preventDefault(); e.stopImmediatePropagation(); try{ t.remove(); }catch(x){}
    }
  },true);
  try{
    var oo=window.open;
    window.open=function(){
      try{ if(navigator.userActivation&&!navigator.userActivation.isActive) return null; }catch(e){}
      return oo.apply(window,arguments);
    };
  }catch(e){}
})();
"""
}
