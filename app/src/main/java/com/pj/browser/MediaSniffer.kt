package com.pj.browser

object MediaSniffer {
    private val video = setOf("mp4", "webm", "mkv", "mov", "m4v", "3gp", "avi", "flv", "m3u8")
    private val audio = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "weba")
    private val image = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "avif", "svg")

    /** Classify a URL (or file name) by its extension. Returns null when it is not media. */
    fun classify(url: String): MediaKind? {
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        val ext = path.substringAfterLast('.', "")
        return when (ext) {
            in video -> MediaKind.VIDEO
            in audio -> MediaKind.AUDIO
            in image -> MediaKind.IMAGE
            else -> null
        }
    }

    fun nameFor(url: String, kind: MediaKind, pageTitle: String): String {
        val isStream = url.substringBefore('?').lowercase().endsWith(".m3u8")
        if (isStream) {
            val base = Naming.sanitize(pageTitle.ifBlank { "video" })
            return "$base.ts"
        }
        return Naming.ensureExtension(
            Naming.fromUrl(url),
            when (kind) { MediaKind.VIDEO -> "video/mp4"; MediaKind.AUDIO -> "audio/mpeg"; MediaKind.IMAGE -> "image/jpeg"; else -> null }
        )
    }
}

object AdBlocker {
    @Volatile var enabled: Boolean = true

    private val hosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "google-analytics.com", "adnxs.com", "adsrvr.org", "amazon-adsystem.com", "taboola.com",
        "outbrain.com", "criteo.com", "criteo.net", "scorecardresearch.com", "quantserve.com",
        "moatads.com", "pubmatic.com", "rubiconproject.com", "openx.net", "casalemedia.com",
        "advertising.com", "adform.net", "yieldmo.com", "smartadserver.com", "33across.com",
        "bidswitch.net", "mgid.com", "popads.net", "propellerads.com", "exoclick.com",
        "juicyads.com", "trafficjunky.com", "adcolony.com", "applovin.com", "revcontent.com",
        "zedo.com", "teads.tv", "adskeeper.com", "onclickads.net", "hotjar.com", "adsterra.com"
    )

    fun isBlocked(host: String): Boolean {
        val h = host.lowercase()
        return hosts.any { h == it || h.endsWith(".$it") }
    }
}

object Scripts {
    /** Scans the DOM for media sources. Returns a JSON string. */
    val SCAN: String = """
(function(){
  var out=[], seen={};
  function add(u,k){
    if(!u) return;
    try{ u=new URL(u, document.baseURI).href; }catch(e){ return; }
    if(u.indexOf('http')!==0 || seen[u]) return;
    seen[u]=1; out.push({url:u,kind:k});
  }
  document.querySelectorAll('video').forEach(function(v){
    add(v.currentSrc||v.src,'VIDEO');
    v.querySelectorAll('source').forEach(function(s){ add(s.src,'VIDEO'); });
  });
  document.querySelectorAll('audio').forEach(function(a){
    add(a.currentSrc||a.src,'AUDIO');
    a.querySelectorAll('source').forEach(function(s){ add(s.src,'AUDIO'); });
  });
  document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],meta[property="og:video:secure_url"]').forEach(function(m){ add(m.content,'VIDEO'); });
  document.querySelectorAll('img').forEach(function(i){
    if((i.naturalWidth||0)>=120 && (i.naturalHeight||0)>=120) add(i.currentSrc||i.src,'IMAGE');
  });
  document.querySelectorAll('meta[property="og:image"]').forEach(function(m){ add(m.content,'IMAGE'); });
  document.querySelectorAll('a[href]').forEach(function(a){
    if(/\.(mp4|webm|mkv|mov|m4v|mp3|m4a|aac|ogg|opus|wav|flac|m3u8|jpe?g|png|gif|webp)(\?|#|${'$'})/i.test(a.href)) add(a.href,'AUTO');
  });
  return JSON.stringify(out);
})()
"""
}

