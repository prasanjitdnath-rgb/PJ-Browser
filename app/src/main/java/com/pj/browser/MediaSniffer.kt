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
        val isStream = url.substringBefore('#').substringBefore('?').lowercase().endsWith(".m3u8")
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
    val enabled: Boolean get() = Prefs.adBlock

    private val hosts: HashSet<String> = hashSetOf(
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

    /** Walks up the domain labels (a.b.example.com -> b.example.com -> example.com): O(labels), no scanning. */
    fun isBlocked(host: String): Boolean {
        var h = host.lowercase()
        while (true) {
            if (hosts.contains(h)) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
            if (h.indexOf('.') < 0) return false
        }
    }
}

object Scripts {

    fun setRate(r: Float): String =
        "(function(r){window.__pjRate=r;document.querySelectorAll('video,audio').forEach(function(v){v.playbackRate=r;});})(${Prefs.fmt(r)})"

    const val IS_PLAYING =
        "(function(){var m=document.querySelectorAll('video,audio');for(var i=0;i<m.length;i++){if(!m[i].paused&&!m[i].ended)return true;}return false;})()"

    val STATE: String = """
(function(){
  var m=document.querySelectorAll('video,audio'), v=null, i;
  for(i=0;i<m.length;i++){ if(!m[i].paused&&!m[i].ended){ v=m[i]; break; } }
  if(!v&&window.__pjLast&&document.contains(window.__pjLast)) v=window.__pjLast;
  if(!v&&m.length) v=m[0];
  var md=null; try{ md=navigator.mediaSession&&navigator.mediaSession.metadata; }catch(e){}
  var art=''; try{ if(md&&md.artwork&&md.artwork.length){ art=md.artwork[md.artwork.length-1].src; } }catch(e){}
  if(!art&&v&&v.poster) art=v.poster;
  if(!art){ var og=document.querySelector('meta[property="og:image"]'); if(og) art=og.content; }
  try{ if(art) art=new URL(art,document.baseURI).href; }catch(e){}
  var h=window.__pjH||{};
  return JSON.stringify({p:!!(v&&!v.paused&&!v.ended),has:!!v,pos:v?v.currentTime:0,
    dur:(v&&isFinite(v.duration))?v.duration:0,rate:v?v.playbackRate:1,
    title:(md&&md.title)||document.title,artist:(md&&md.artist)||'',art:art,next:!!h.nexttrack,prev:!!h.previoustrack});
})()
"""

    const val NEXT =
        "(function(){var h=window.__pjH&&window.__pjH.nexttrack;if(h){try{h({action:'nexttrack'});return;}catch(e){}}var v=window.__pjLast||document.querySelector('video,audio');if(v&&isFinite(v.duration)){v.currentTime=Math.min(v.duration,v.currentTime+10);}})()"

    const val PREV =
        "(function(){var h=window.__pjH&&window.__pjH.previoustrack;if(h){try{h({action:'previoustrack'});return;}catch(e){}}var v=window.__pjLast||document.querySelector('video,audio');if(v){v.currentTime=Math.max(0,v.currentTime-10);}})()"

    fun seek(sec: Double): String =
        "(function(t){var v=window.__pjLast||document.querySelector('video,audio');if(v&&isFinite(t)){v.currentTime=t;}})(" + sec + ")"

    /** First playing / fullscreen video of the page: source, position, size. */
    val VIDEO_SRC: String = """
(function(){
  var v=document.fullscreenElement||document.webkitFullscreenElement;
  if(v&&v.tagName!=='VIDEO'){ v=v.querySelector?v.querySelector('video'):null; }
  if(!v){
    var m=document.querySelectorAll('video');
    for(var i=0;i<m.length;i++){ if(!m[i].paused){ v=m[i]; break; } }
    if(!v&&m.length) v=m[0];
  }
  if(!v) return null;
  var src=v.currentSrc||v.src||'';
  if(!src){ var s=v.querySelector('source'); if(s) src=s.src; }
  return JSON.stringify({src:src,pos:v.currentTime||0,w:v.videoWidth,h:v.videoHeight,title:document.title});
})()
"""

    val VIDEO_SIZE: String = """
(function(){
  var v=document.fullscreenElement||document.webkitFullscreenElement;
  if(v&&v.tagName!=='VIDEO'){ v=v.querySelector?v.querySelector('video'):null; }
  if(!v){ var m=document.querySelectorAll('video'); for(var i=0;i<m.length;i++){ if(!m[i].paused){ v=m[i]; break; } } }
  return v?(v.videoWidth+'x'+v.videoHeight):'0x0';
})()
"""

    const val TOGGLE =
        "(function(){var m=document.querySelectorAll('video,audio');var p=false;for(var i=0;i<m.length;i++){if(!m[i].paused&&!m[i].ended){p=true;m[i].pause();}}if(!p){var t=window.__pjLast||m[0];if(t&&t.play){t.play();}}})()"

    const val PAUSE_ALL = "(function(){document.querySelectorAll('video,audio').forEach(function(m){m.pause();});})()"

    /** Injected into every page: hold-to-speed on videos, default speed, background-play visibility spoof. */
    fun init(includeRules: Boolean = true): String = INIT
        .replace("%HOLD%", Prefs.fmt(Prefs.holdSpeed))
        .replace("%HOLDON%", Prefs.holdEnabled.toString())
        .replace("%BG%", Prefs.bgPlay.toString())
        .replace("%RATE%", Prefs.fmt(Prefs.defaultSpeed))
        .replace("%RESUME%", Prefs.resume.toString())
        .replace("%FAST%", Prefs.fastLoad.toString())
        .replace("%SKIPON%", Prefs.autoSkip.toString())
        .replace("%SKIPRULES%", if (includeRules) SkipRules.toJson() else "[]")

    private val INIT: String = """
(function(){
  if(window.__pjInit) return; window.__pjInit=true;
  var HOLD=%HOLD%, HOLDON=%HOLDON%, BG=%BG%, RESUME=%RESUME%, FAST=%FAST%, SKIPON=%SKIPON%;
  window.__pjSkipRules=%SKIPRULES%;
  window.__pjRate=%RATE%;
  try{
    if(navigator.mediaSession && !window.__pjMS){
      window.__pjMS=true; window.__pjH={};
      var __o=navigator.mediaSession.setActionHandler.bind(navigator.mediaSession);
      navigator.mediaSession.setActionHandler=function(a,h){ window.__pjH[a]=h; return __o(a,h); };
    }
  }catch(e){}
  var held=null, prev=1, timer=null, badge=null, sx=0, sy=0, justHeld=false;
  if(BG){ try{
    document.hasFocus=function(){return true;};
    Object.defineProperty(document,'hidden',{get:function(){return false;},configurable:true});
    Object.defineProperty(document,'webkitHidden',{get:function(){return false;},configurable:true});
    Object.defineProperty(document,'visibilityState',{get:function(){return 'visible';},configurable:true});
    ['visibilitychange','webkitvisibilitychange','pagehide','freeze'].forEach(function(n){
      document.addEventListener(n,function(e){e.stopImmediatePropagation();},true);
      window.addEventListener(n,function(e){e.stopImmediatePropagation();},true);
    });
  }catch(e){} }
  document.addEventListener('play',function(e){
    var v=e.target; window.__pjLast=v;
    if(v && v.playbackRate!==undefined && window.__pjRate!==1 && !held){ v.playbackRate=window.__pjRate; }
  },true);
  function vidAt(x,y){
    var els=document.elementsFromPoint?document.elementsFromPoint(x,y):[];
    for(var i=0;i<els.length;i++){ if(els[i].tagName==='VIDEO') return els[i]; }
    return null;
  }
  function showBadge(t){
    if(!badge){ badge=document.createElement('div');
      badge.style.cssText='position:fixed;top:12%;left:50%;transform:translateX(-50%);z-index:2147483647;background:rgba(0,0,0,.72);color:#fff;font:600 15px sans-serif;padding:6px 14px;border-radius:18px;pointer-events:none'; }
    badge.textContent=t;
    (document.fullscreenElement||document.body||document.documentElement).appendChild(badge);
  }
  function hideBadge(){ if(badge&&badge.parentNode) badge.parentNode.removeChild(badge); }
  function beginHold(v){ if(held||!v) return; held=v; prev=v.playbackRate; v.playbackRate=HOLD; showBadge(HOLD+'x \u25B6\u25B6'); }
  function endHold(){ clearTimeout(timer); if(held){ held.playbackRate=prev; held=null; hideBadge(); justHeld=true; setTimeout(function(){justHeld=false;},350);} }
  window.__pjHoldOn=function(){ if(!HOLDON) return; var vs=document.querySelectorAll('video'); for(var i=0;i<vs.length;i++){ if(!vs[i].paused){ beginHold(vs[i]); break; } } };
  window.__pjHoldOff=endHold;
  if(HOLDON){
    document.addEventListener('touchstart',function(e){
      if(e.touches.length!==1) return;
      var t=e.touches[0]; sx=t.clientX; sy=t.clientY;
      var v=vidAt(sx,sy); if(!v||v.paused) return;
      clearTimeout(timer);
      timer=setTimeout(function(){ beginHold(v); },450);
    },{passive:true,capture:true});
    document.addEventListener('touchmove',function(e){
      if(held) return; var t=e.touches[0];
      if(Math.abs(t.clientX-sx)>12||Math.abs(t.clientY-sy)>12) clearTimeout(timer);
    },{passive:true,capture:true});
    document.addEventListener('touchend',endHold,true);
    document.addEventListener('touchcancel',endHold,true);
    document.addEventListener('click',function(e){ if(justHeld){ e.stopPropagation(); e.preventDefault(); } },true);
    document.addEventListener('contextmenu',function(e){ if(held||justHeld){ e.preventDefault(); } },true);
  }

  if(FAST){
    try{
      var lz=function(n){ if((n.tagName==='IMG'||n.tagName==='IFRAME') && !n.hasAttribute('loading')) n.setAttribute('loading','lazy'); };
      new MutationObserver(function(ms){
        for(var i=0;i<ms.length;i++){ var a=ms[i].addedNodes;
          for(var j=0;j<a.length;j++){ var n=a[j];
            if(n.nodeType===1){ lz(n); if(n.querySelectorAll){ var q=n.querySelectorAll('img,iframe'); for(var k=0;k<q.length;k++) lz(q[k]); } } } }
      }).observe(document.documentElement,{childList:true,subtree:true});
    }catch(e){}
  }
  // anti back-trap: pages that stuff fake history entries before the user has touched anything just replace the entry
  try{
    if(!window.__pjHist && history.pushState && history.replaceState){
      window.__pjHist=1;
      var __ps=history.pushState, __rs=history.replaceState;
      history.pushState=function(){
        try{ if(navigator.userActivation && !navigator.userActivation.hasBeenActive) return __rs.apply(history,arguments); }catch(e){}
        return __ps.apply(history,arguments);
      };
    }
  }catch(e){}
  if(SKIPON){
    try{
      var nrm=function(x){ return (x||'').toLowerCase().replace(/[^\p{L}\p{N} ]/gu,' ').replace(/\s+/g,' ').trim(); };
      var host=location.hostname.toLowerCase();
      var CAND='button,[role=button],a,[tabindex],[class*=skip],[id*=skip],[aria-label*=skip i],[title*=skip i],span,div';
      var shadows=[], tickN=0, tries=0, lastHit=0, lastSeen=0, lastNative=0;
      var vis=function(e){
        if(!e||!e.getBoundingClientRect||e.disabled) return false;
        var r=e.getBoundingClientRect(); if(r.width<4||r.height<4) return false;
        if(r.bottom<0||r.right<0||r.top>innerHeight||r.left>innerWidth) return false;
        var cs=getComputedStyle(e);
        return cs.visibility!=='hidden'&&cs.display!=='none'&&parseFloat(cs.opacity)>0.05;
      };
      var okText=function(t,w){ return t===w||t===w+' ad'||t===w+' ads'||t===w+' advertisement'; };
      var clickable=function(e){ return e.closest?(e.closest('button,a,[role=button]')||e):e; };
      // simplest possible match: any visible element whose text (or aria-label) is "Skip" / "Skip ad(s)"
      var findAll=function(root,wants,out){
        var q; try{ q=root.querySelectorAll(CAND); }catch(ex){ return; }
        for(var i=0;i<q.length;i++){
          var n=q[i], tg=n.tagName;
          if((tg==='SPAN'||tg==='DIV') && n.firstElementChild) continue;
          var raw=n.textContent||'', lab=(n.getAttribute&&(n.getAttribute('aria-label')||n.getAttribute('title')))||'';
          if(raw.length>24 && lab.length>24) continue;
          var t=raw.length<=24?nrm(raw):'', a=lab.length<=24?nrm(lab):'';
          for(var k=0;k<wants.length;k++){
            if(okText(t,wants[k])||okText(a,wants[k])){ var c=clickable(n); if(out.indexOf(c)<0 && vis(c)) out.push(c); break; }
          }
        }
      };
      // synthetic touch + mouse + click sequence at the centre of the button
      var press=function(e){
        var r=e.getBoundingClientRect(), x=r.left+r.width/2, y=r.top+r.height/2;
        var mo={bubbles:true,cancelable:true,composed:true,view:window,clientX:x,clientY:y,screenX:x,screenY:y,button:0,buttons:1};
        var po={bubbles:true,cancelable:true,composed:true,view:window,clientX:x,clientY:y,pointerId:1,pointerType:'touch',isPrimary:true,button:0,buttons:1,width:1,height:1};
        var go=function(type,C,init){ try{ e.dispatchEvent(new C(type,init)); }catch(ex){} };
        var tc=null;
        try{ if(window.Touch&&window.TouchEvent) tc=new Touch({identifier:7,target:e,clientX:x,clientY:y,pageX:x+scrollX,pageY:y+scrollY}); }catch(ex){}
        var te=function(type,on){ if(!tc) return; try{ e.dispatchEvent(new TouchEvent(type,{bubbles:true,cancelable:true,composed:true,touches:on?[tc]:[],targetTouches:on?[tc]:[],changedTouches:[tc]})); }catch(ex){} };
        try{ e.focus(); }catch(ex){}
        if(window.PointerEvent) go('pointerdown',PointerEvent,po);
        te('touchstart',true);
        if(window.PointerEvent) go('pointerup',PointerEvent,po);
        te('touchend',false);
        go('mousedown',MouseEvent,mo); go('mouseup',MouseEvent,mo);
        try{ e.click(); }catch(ex){}
      };
      // viewport point -> top frame -> native app, which sends a real (trusted) screen tap
      var up=function(cx,cy){
        if(window.top===window){
          var vv=window.visualViewport, ox=vv?vv.offsetLeft:0, oy=vv?vv.offsetTop:0, vw=vv?vv.width:innerWidth, vh=vv?vv.height:innerHeight;
          if(window.PJMedia&&vw>0&&vh>0) PJMedia.postMessage(JSON.stringify({t:'tap',fx:(cx-ox)/vw,fy:(cy-oy)/vh}));
        } else {
          try{ window.parent.postMessage({__pjTap:1,fx:cx/innerWidth,fy:cy/innerHeight},'*'); }catch(ex){}
        }
      };
      window.addEventListener('message',function(ev){
        var d=ev.data; if(!d||typeof d!=='object'||d.__pjTap!==1) return;
        var fs=document.getElementsByTagName('iframe');
        for(var i=0;i<fs.length;i++){ if(fs[i].contentWindow===ev.source){
          var r=fs[i].getBoundingClientRect(); up(r.left+d.fx*r.width, r.top+d.fy*r.height); break; } }
      });
      var nativeTap=function(e){
        var r=e.getBoundingClientRect(), cx=r.left+r.width/2, cy=r.top+r.height/2;
        var rt=(e.getRootNode&&e.getRootNode().elementFromPoint)?e.getRootNode():document;
        var hit=rt.elementFromPoint(cx,cy);
        if(!hit||!(hit===e||e.contains(hit)||hit.contains(e))) return;   // never tap something else
        up(cx,cy);
      };
      var tick=function(){
        tickN++;
        var vid=!!document.querySelector('video');
        var rules=window.__pjSkipRules||[], wants=[], sels=[];
        if(vid||/(^|\.)(youtube|youtu|dailymotion)\./.test(host+'.')) wants.push('skip');
        for(var i=0;i<rules.length;i++){
          var r=rules[i]; if(r.on===false) continue;
          var site=(r.site||'*').toLowerCase();
          if(site!=='*' && host.indexOf(site)<0) continue;
          if(site==='*' && !vid) continue;
          if(r.sel) sels.push(r.sel);
          var w=nrm(r.text); if(w && wants.indexOf(w)<0) wants.push(w);
        }
        if(!wants.length&&!sels.length) return;
        if(tickN%10===1){
          shadows=[]; var all=document.querySelectorAll('*');
          for(var a=0;a<all.length&&shadows.length<60;a++){ if(all[a].shadowRoot) shadows.push(all[a].shadowRoot); }
        }
        var roots=[document].concat(shadows), found=[];
        for(var ri=0;ri<roots.length;ri++){
          for(var s=0;s<sels.length;s++){
            try{ var q=roots[ri].querySelectorAll(sels[s]); for(var k=0;k<q.length;k++){ if(vis(q[k])&&found.indexOf(q[k])<0) found.push(q[k]); } }catch(ex){}
          }
          if(wants.length) findAll(roots[ri],wants,found);
        }
        var now=Date.now();
        if(!found.length){ if(now-lastSeen>2500) tries=0; return; }
        lastSeen=now;
        if(now-lastHit<800||tries>12) return;
        lastHit=now; tries++;
        var e=found[0];
        press(e);
        // still on screen after the first try -> the site ignores fake clicks, so send a real tap
        if(tries>=2 && now-lastNative>1200){ lastNative=now; nativeTap(e); }
      };
      // YouTube ad master plan (the ad stays visible, nothing is hidden):
      //  1 mute  2 play at max speed  3 click "Skip" the moment it appears  4 no Skip button -> just finishes fast
      //  5 last resort only if fast playback stalls: jump near the end  6 restore sound + speed afterwards
      if(host.indexOf('youtube.')>=0){
        var adVid=null, adPrev=null, adT0=0, adTry=0, adLastJump=0;
        window.__pjAdCheck=function(){
          try{
            var pl=document.querySelector('.html5-video-player.ad-showing,.html5-video-player.ad-interrupting');
            if(pl){
              var v=pl.querySelector('video.html5-main-video')||pl.querySelector('video');
              if(!v) return;
              var now=Date.now();
              if(!adVid||adVid!==v){ adVid=v; adPrev={m:v.muted,r:v.playbackRate}; adT0=now; adTry=0; adLastJump=0; }
              v.muted=true;
              if(v.playbackRate!==16) v.playbackRate=16;
              tick();
              var d=v.duration;
              if(isFinite(d)&&d>0&&adTry<3&&now-adLastJump>2000&&now-adT0>Math.max(4000,d*100+3000)&&v.currentTime<d-1){
                adTry++; adLastJump=now; v.currentTime=d-0.3;
              }
            } else if(adVid){
              var r=adPrev.r; if(!r||r>=8) r=window.__pjRate||1;
              adVid.muted=adPrev.m; adVid.playbackRate=r; adVid=null; adPrev=null;
            }
          }catch(ex){}
        };
        setInterval(window.__pjAdCheck,250);
      }
      // also react to media events: they keep firing with the screen off / app minimised even if timers get slowed down
      ['timeupdate','playing','loadedmetadata','durationchange'].forEach(function(n){
        document.addEventListener(n,function(){
          try{
            if(window.__pjAdCheck) window.__pjAdCheck();
            var t=Date.now(); if(t-(window.__pjLastTick||0)>400){ window.__pjLastTick=t; tick(); }
          }catch(ex){}
        },true);
      });
      setInterval(function(){ try{ tick(); }catch(ex){} },500);
    }catch(e){}
  }
  function fmtT(s){s=Math.floor(s);var h=Math.floor(s/3600),m=Math.floor(s%3600/60),c=s%60;return (h?h+':'+('0'+m).slice(-2):m)+':'+('0'+c).slice(-2);}
  if(RESUME && window.PJMedia){
    var pend={}, lastSave=0;
    var pkey=function(){ return location.origin+location.pathname+location.search; };
    var isMedia=function(v){ return v && (v.tagName==='VIDEO'||v.tagName==='AUDIO'); };
    PJMedia.onmessage=function(ev){
      try{
        var d=JSON.parse(ev.data);
        if(d.t==='pos'){
          (pend[d.key]||[]).forEach(function(v){
            if(!v.__pjResumed && d.pos>5 && v.duration>0 && d.pos<v.duration-10){
              v.__pjResumed=true; v.currentTime=d.pos; showBadge('Resumed at '+fmtT(d.pos)); setTimeout(hideBadge,2200);
            }
          });
          pend[d.key]=[];
        }
      }catch(x){}
    };
    document.addEventListener('loadedmetadata',function(e){
      var v=e.target; if(!isMedia(v)||!(v.duration>60)||!isFinite(v.duration)) return;
      var k=pkey(); (pend[k]=pend[k]||[]).push(v);
      PJMedia.postMessage(JSON.stringify({t:'get',key:k}));
    },true);
    document.addEventListener('timeupdate',function(e){
      var v=e.target; if(!isMedia(v)||!(v.duration>60)||!isFinite(v.duration)) return;
      var n=Date.now(); if(n-lastSave<4000) return; lastSave=n;
      PJMedia.postMessage(JSON.stringify({t:'set',key:pkey(),pos:v.currentTime,dur:v.duration,title:document.title}));
    },true);
    document.addEventListener('ended',function(e){
      if(isMedia(e.target)) PJMedia.postMessage(JSON.stringify({t:'clear',key:pkey()}));
    },true);
  }
})();
"""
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
  document.querySelectorAll('script[type="application/ld+json"]').forEach(function(sc){
    try{ var d=JSON.parse(sc.textContent); (Array.isArray(d)?d:[d]).forEach(function(o){
      if(o && o['@type']==='VideoObject' && o.contentUrl) add(o.contentUrl,'VIDEO'); }); }catch(e){}
  });
  document.querySelectorAll('meta[name="twitter:player:stream"]').forEach(function(m){ add(m.content,'VIDEO'); });
  try{
    var html=document.documentElement.innerHTML.replace(/\\\//g,'/');
    var re=/https?:\/\/[^"'\\\s<>]+\.(?:m3u8|mp4|webm|mp3|m4a)(?:\?[^"'\\\s<>]*)?/gi, mm, n=0;
    while((mm=re.exec(html))!==null && n<40){ add(mm[0],'AUTO'); n++; }
  }catch(e){}
  return JSON.stringify(out);
})()
"""
}

