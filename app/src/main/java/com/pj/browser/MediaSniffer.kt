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
        .replace("%SKIPRULES%", if (includeRules) SkipRules.toJson() else "[]") +
        STEALTH + EXTRA.replace("%EMBED%", Prefs.inPagePlayer.toString()) + (if (Prefs.savePasswords) PASS else "") + AdBlocker.cosmeticScript()


    /** Android WebView has no window.chrome (every real Chrome has): bot / security checks use that to refuse "unsafe browsers". */
    private val STEALTH: String = """
(function(){ try{
  if(!window.chrome){
    Object.defineProperty(window,'chrome',{value:{app:{isInstalled:false},runtime:{},loadTimes:function(){return {};},csi:function(){return {};}},configurable:true,writable:true});
  }
}catch(e){} })();
"""

    /** All frames: animated loading thumbnail (instead of the grey default poster) + video info for full-screen handling. */
    private val EXTRA: String = """
(function(){
  if(window.__pjX) return; window.__pjX=1;
  try{
    var svg="data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 64 64'%3E%3Ccircle cx='32' cy='32' r='24' fill='none' stroke='%23ffffff' stroke-opacity='.18' stroke-width='5'/%3E%3Cpath d='M32 8a24 24 0 0 1 24 24' fill='none' stroke='%23ffffff' stroke-width='5' stroke-linecap='round'%3E%3CanimateTransform attributeName='transform' type='rotate' from='0 32 32' to='360 32 32' dur='0.9s' repeatCount='indefinite'/%3E%3C/path%3E%3Cpath d='M27 23l15 9-15 9z' fill='%23ffffff' fill-opacity='.9'/%3E%3C/svg%3E";
    var st=document.createElement('style'); st.id='pj-vload';
    st.textContent='video[data-pj-load]{background-color:#0d1730!important;background-image:url("'+svg+'"),linear-gradient(110deg,#0d1730 20%,#1c3a73 40%,#2c5bb4 50%,#1c3a73 60%,#0d1730 80%)!important;background-repeat:no-repeat!important;background-size:72px 72px,300% 100%!important;background-position:center,100% 0!important;animation:pjShimmer 1.7s linear infinite!important}@keyframes pjShimmer{from{background-position:center,100% 0}to{background-position:center,0% 0}}';
    var io=null;
    try{ io=new IntersectionObserver(function(es){ es.forEach(function(en){ en.target.__pjVis=en.isIntersecting; refresh(en.target); }); },{threshold:0.01}); }catch(e){}
    function refresh(v){
      try{
        var on=(v.readyState<2)&&!v.error&&(v.__pjVis!==false);
        if(on) v.setAttribute('data-pj-load',''); else v.removeAttribute('data-pj-load');
      }catch(e){}
    }
    function watch(v){ if(v.__pjW) return; v.__pjW=1; if(io) io.observe(v); refresh(v); }
    function scan(n){
      try{
        if(n.tagName==='VIDEO') watch(n);
        if(n.querySelectorAll){ var l=n.querySelectorAll('video'); for(var i=0;i<l.length;i++) watch(l[i]); }
      }catch(e){}
    }
    ['loadstart','loadeddata','canplay','playing','emptied','error','abort'].forEach(function(n){
      document.addEventListener(n,function(e){ if(e.target&&e.target.tagName==='VIDEO'){ watch(e.target); refresh(e.target); } },true);
    });
    var queue=[], qt=0;
    var mo=new MutationObserver(function(ms){
      for(var i=0;i<ms.length;i++){ var a=ms[i].addedNodes; for(var j=0;j<a.length;j++) if(a[j].nodeType===1) queue.push(a[j]); }
      if(!qt&&queue.length){ qt=requestAnimationFrame(function(){ qt=0; var q=queue; queue=[]; for(var k=0;k<q.length;k++) scan(q[k]); }); }
    });
    var go=function(){
      (document.head||document.documentElement).appendChild(st);
      scan(document);
      try{ mo.observe(document.documentElement,{childList:true,subtree:true}); }catch(e){}
    };
    if(document.documentElement) go(); else document.addEventListener('DOMContentLoaded',go);
  }catch(e){}
  try{
    var last=0;
    var pick=function(){
      var fe=document.fullscreenElement||document.webkitFullscreenElement, v=null;
      if(fe){ v=(fe.tagName==='VIDEO')?fe:(fe.querySelector?fe.querySelector('video'):null); }
      if(!v){ var m=document.getElementsByTagName('video'); for(var i=0;i<m.length;i++){ if(!m[i].paused&&!m[i].ended&&m[i].readyState>1){ v=m[i]; break; } } }
      return v;
    };
    var send=function(force){
      if(!window.PJMedia) return;
      var v=pick(); if(!v) return;
      var n=Date.now(); if(!force&&n-last<1000) return; last=n;
      try{ PJMedia.postMessage(JSON.stringify({t:'vinfo',src:v.currentSrc||v.src||'',pos:v.currentTime||0,w:v.videoWidth||0,h:v.videoHeight||0,
        live:(v.duration===Infinity),ref:location.href,title:document.title,fs:!!(document.fullscreenElement||document.webkitFullscreenElement)})); }catch(e){}
    };
    document.addEventListener('timeupdate',function(e){ if(e.target&&e.target.tagName==='VIDEO') send(false); },true);
    ['playing','loadedmetadata','resize','fullscreenchange','webkitfullscreenchange'].forEach(function(n){
      document.addEventListener(n,function(){ send(true); },true);
    });
  }catch(e){}
  // ---- optional: report where the playing video is so PJ Player can be drawn over it (page scrolling is followed)
  try{
    var EMBED=%EMBED%;
    if(EMBED){
      var emb={v:null,child:null,hidden:false,raf:0,cur:null,wraps:[]};
      // the layers around the video that belong to the site's player (skin, controls, ad / poster overlays) have about the video's size
      var wrapsOf=function(v){
        var out=[]; try{
          var r=v.getBoundingClientRect(), p=v.parentElement;
          for(var d=0;p&&d<6&&p!==document.body&&p!==document.documentElement;d++,p=p.parentElement){
            var q=p.getBoundingClientRect();
            if(q.width>=r.width*0.9&&q.width<=r.width*1.2+8&&q.height>=r.height*0.9&&q.height<=r.height*1.35+8) out.push(p); else break;
          }
        }catch(e){}
        return out;
      };
      var hideEl=function(el,on){
        if(on){ el.style.setProperty('visibility','hidden','important'); } else { el.style.removeProperty('visibility'); }
      };
      var apply=function(on){
        try{
          if(emb.v){
            if(on){
              emb.v.pause(); emb.wraps=wrapsOf(emb.v);
              hideEl(emb.v,true); for(var i=0;i<emb.wraps.length;i++) hideEl(emb.wraps[i],true);
              emb.hidden=true;
            } else {
              hideEl(emb.v,false); for(var j=0;j<emb.wraps.length;j++) hideEl(emb.wraps[j],false);
              emb.wraps=[]; emb.hidden=false;
            }
          } else if(emb.child){ emb.child.postMessage({__pjEmbed:1,on:on},'*'); }
        }catch(e){}
      };
      // while PJ Player is on top, the site cannot start its own player again
      try{
        var origPlay=HTMLMediaElement.prototype.play;
        HTMLMediaElement.prototype.play=function(){
          if(emb.hidden&&this===emb.v){ try{ this.pause(); }catch(x){} return Promise.resolve(); }
          return origPlay.apply(this,arguments);
        };
      }catch(e){}
      window.__pjEmbedApply=apply;
      var up2=function(m){
        if(window.top===window){
          if(!window.PJMedia) return;
          var vv=window.visualViewport, ox=vv?vv.offsetLeft:0, oy=vv?vv.offsetTop:0, o=m.o;
          PJMedia.postMessage(JSON.stringify({t:'vrect',x:o.x-ox,y:o.y-oy,w:o.w,h:o.h,vw:vv?vv.width:o.vw,vh:vv?vv.height:o.vh,moving:!!m.moving,i:m.i}));
        } else { try{ window.parent.postMessage({__pjRect:1,o:m.o,i:m.i,moving:!!m.moving},'*'); }catch(e){} }
      };
      window.addEventListener('message',function(ev){
        var d=ev.data; if(!d||typeof d!=='object') return;
        if(d.__pjRect===1){
          var fs=document.getElementsByTagName('iframe'), f=null;
          for(var i=0;i<fs.length;i++){ if(fs[i].contentWindow===ev.source){ f=fs[i]; break; } }
          if(!f) return;
          emb.child=ev.source;
          var r=f.getBoundingClientRect(), sx=r.width/(d.o.vw||r.width), sy=r.height/(d.o.vh||r.height);
          up2({o:{x:r.left+d.o.x*sx,y:r.top+d.o.y*sy,w:d.o.w*sx,h:d.o.h*sy,vw:innerWidth,vh:innerHeight},i:d.i,moving:d.moving});
        } else if(d.__pjEmbed===1){ apply(!!d.on); }
        else if(d.__pjRefresh===1){ var vv=emb.cur||emb.v; if(vv&&document.contains(vv)) setTimeout(function(){ report(vv,false); },60); }
      });
      // Native side asks "where is the video now?" (after full screen, rotation, or to bring the page back to the video)
      window.__pjEmbedRefresh=function(reveal){
        try{
          var v=emb.cur||emb.v;
          if(v&&document.contains(v)){
            if(reveal){ try{ v.scrollIntoView({block:'center',inline:'nearest'}); }catch(e){} }
            setTimeout(function(){ report(v,false); }, reveal?180:40);
          } else if(emb.child){
            var fs=document.getElementsByTagName('iframe');
            for(var i=0;i<fs.length;i++){ if(fs[i].contentWindow===emb.child){ if(reveal){ try{ fs[i].scrollIntoView({block:'center'}); }catch(e){} } break; } }
            setTimeout(function(){ try{ emb.child.postMessage({__pjRefresh:1},'*'); }catch(e){} }, reveal?180:40);
          }
        }catch(e){}
      };
      // back / forward restores the page from the browser's memory: its video must not stay hidden
      window.addEventListener('pageshow',function(e){ if(e.persisted&&emb.hidden) apply(false); });
      // thumbnail / hover previews (short looping or muted auto-playing clips, clips inside a link) are not "the video of the page"
      var isPreview=function(v){
        try{
          var d=v.duration, r=v.getBoundingClientRect();
          if(v.loop) return true;
          if(v.muted&&(v.autoplay||v.hasAttribute('autoplay'))&&!v.controls) return true;
          if(isFinite(d)&&d>0&&d<8) return true;
          if(v.closest&&v.closest('a[href]')) return true;
          if(r.width<220||r.height<124) return true;
        }catch(e){}
        return false;
      };
      var report=function(v,moving){
        if(!v||v.videoWidth<2) return;
        if(!emb.hidden&&isPreview(v)) return;
        var r=v.getBoundingClientRect(); if(r.width<180||r.height<100) return;
        emb.v=v;
        up2({o:{x:r.left,y:r.top,w:r.width,h:r.height,vw:innerWidth,vh:innerHeight},
             i:{src:v.currentSrc||v.src||'',pos:v.currentTime||0,live:(v.duration===Infinity),paused:!!v.paused,ref:location.href,title:document.title},moving:moving});
      };
      document.addEventListener('playing',function(e){
        var t=e.target; if(!t||t.tagName!=='VIDEO') return;
        if(emb.hidden&&t===emb.v){ try{ t.pause(); }catch(x){} return; }   // the page tried to restart its own player
        if(!emb.hidden){ emb.cur=t; report(t,false); }
      },true);
      // replace the site's player as soon as its video is known (not only after the first play), and keep looking for a while
      document.addEventListener('loadedmetadata',function(e){
        var t=e.target; if(!t||t.tagName!=='VIDEO'||emb.hidden) return;
        emb.cur=t; report(t,false);
      },true);
      var lastWp=0;
      document.addEventListener('timeupdate',function(e){
        var v=e.target; if(!v||v.tagName!=='VIDEO'||v.paused||!(v.currentTime>0)) return;
        var n=Date.now(); if(n-lastWp<2500) return; lastWp=n;
        try{ if(window.PJMedia) PJMedia.postMessage(JSON.stringify({t:'wp',pos:v.currentTime})); }catch(x){}
      },true);
      var tries=0;
      var look=setInterval(function(){
        if(++tries>45){ clearInterval(look); return; }
        if(emb.hidden) return;
        var m=document.getElementsByTagName('video'), best=null, ba=0;
        for(var i=0;i<m.length;i++){
          var v=m[i]; if(v.videoWidth<2) continue;
          var r=v.getBoundingClientRect(), a=r.width*r.height;
          if(r.width>=180&&r.height>=100&&a>ba&&!isPreview(v)){ best=v; ba=a; }
        }
        if(best){ emb.cur=best; report(best,false); }
      },1500);
      var settle=0;
      var onScroll=function(){
        if(emb.cur&&!emb.raf) emb.raf=requestAnimationFrame(function(){ emb.raf=0; if(emb.cur&&document.contains(emb.cur)) report(emb.cur,true); });
        clearTimeout(settle); settle=setTimeout(function(){ if(emb.cur&&document.contains(emb.cur)) report(emb.cur,false); },170);
      };
      window.addEventListener('scroll',onScroll,true); window.addEventListener('resize',onScroll);
    }
  }catch(e){}
})();
"""

    /** Top frame only: sees login / change-password forms and reports them (the native side decides what to do). */
    private val PASS: String = """
(function(){
  if(window.top!==window||window.__pjPass) return; window.__pjPass=1;
  var post=function(o){ try{ if(window.PJPass) PJPass.postMessage(JSON.stringify(o)); }catch(e){} };
  var vis=function(e){ try{ var r=e.getBoundingClientRect(); if(r.width<2||r.height<2) return false; var cs=getComputedStyle(e); return cs.visibility!=='hidden'&&cs.display!=='none'; }catch(x){ return false; } };
  var pws=function(root){ var a=root.querySelectorAll('input[type=password]'), o=[]; for(var i=0;i<a.length;i++) if(vis(a[i])) o.push(a[i]); return o; };
  var userOf=function(pw,root){
    var scope=(root&&root.querySelectorAll)?root:document;
    var c=scope.querySelectorAll('input:not([type]),input[type=text],input[type=email],input[type=tel],input[type=url]'), best=null;
    for(var i=0;i<c.length;i++){ var x=c[i]; if(x.disabled||!vis(x)) continue; if(x.compareDocumentPosition(pw)&4) best=x; }
    return best;
  };
  var ac=function(e,v){ return (e.getAttribute('autocomplete')||'').indexOf(v)>=0; };
  var collect=function(root){
    var f=pws(root); if(!f.length) return null;
    var nw=null, cur=null, i;
    for(i=0;i<f.length;i++){ if(ac(f[i],'new-password')){ if(!nw) nw=f[i]; } else if(!cur) cur=f[i]; }
    var change=false, pass='', old='';
    if(f.length===1){ pass=f[0].value; }
    else if(nw){ change=!!cur; pass=nw.value; old=cur?cur.value:''; }
    else if(f.length===2){ pass=f[0].value; }
    else { change=true; old=f[0].value; pass=f[1].value; if(f[2].value!==pass) return null; }
    if(!pass) return null;
    var u=userOf(f[0],root), user=u?u.value:'';
    if(!user){ try{ user=sessionStorage.getItem('pj_lu')||''; }catch(e){} }
    return {t:'cred',user:user,pass:pass,old:old,change:change};
  };
  var lastSig='', lastAt=0;
  var fire=function(root){
    var c=collect(root); if(!c) return;
    var sig=c.user+'\n'+c.pass+'\n'+c.old, n=Date.now();
    if(sig===lastSig&&n-lastAt<1500) return;
    lastSig=sig; lastAt=n; post(c);
  };
  var rootOf=function(el){
    var r=el.form||(el.closest?el.closest('form'):null); if(r) return r;
    var p=el; for(var i=0;i<7&&p;i++){ p=p.parentElement; if(p&&pws(p).length) return p; }
    return document;
  };
  document.addEventListener('submit',function(e){ fire(e.target); },true);
  document.addEventListener('click',function(e){
    var b=e.target&&e.target.closest?e.target.closest('button,input[type=submit],input[type=button],a,[role=button]'):null; if(!b) return;
    var r=rootOf(b); if(r&&pws(r).length) fire(r);
  },true);
  document.addEventListener('keydown',function(e){ if(e.key==='Enter'&&e.target&&e.target.type==='password') fire(rootOf(e.target)); },true);
  document.addEventListener('input',function(e){
    var t=e.target;
    if(t&&t.tagName==='INPUT'&&/^(text|email|tel|url|)${'$'}/.test(t.type||'')&&t.value&&t.value.length<120){ try{ sessionStorage.setItem('pj_lu',t.value); }catch(x){} }
  },true);
  var had=false, tmr=0;
  var check=function(){
    tmr=0;
    var list=pws(document), has=list.length>0;
    if(has&&!had){ var u=false; try{ u=!!userOf(list[0],document); }catch(e){} post({t:'form',user:u}); }
    had=has;
  };
  var sched=function(){ if(!tmr) tmr=setTimeout(check,400); };
  var go=function(){
    try{ new MutationObserver(sched).observe(document.documentElement,{childList:true,subtree:true}); }catch(e){}
    sched(); setTimeout(sched,1500); setTimeout(sched,4000);
  };
  if(document.documentElement) go(); else document.addEventListener('DOMContentLoaded',go);
  window.addEventListener('load',sched);
})();
"""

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
      var ytHost=/(^|\.)(youtube|youtu)\./.test(host+'.');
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
      // Smart matching: every candidate collects points from several independent clues and is clicked only when the
      // total is convincing:  text/aria-label +3, CSS selector +3, image/icon +2, clickable +1, sits over the video +1.
      var SKIPICON=/l8\.5[-,]?6.*v12.*h2V6/i;   // the material "skip next" glyph (triangle + bar)
      var addC=function(map,el,pts,why){
        if(!el) return;
        var o=map.get(el); if(!o){ o={s:0,w:{}}; map.set(el,o); }
        if(!o.w[why]){ o.w[why]=1; o.s+=pts; }
      };
      var isClick=function(e){ var t=e.tagName; return t==='BUTTON'||t==='A'||t==='INPUT'||(e.getAttribute&&(e.getAttribute('role')==='button'||e.hasAttribute('tabindex')||e.hasAttribute('onclick'))); };
      var overVideo=function(e){
        try{
          var v=document.querySelector('video'); if(!v) return false;
          var vr=v.getBoundingClientRect(), r=e.getBoundingClientRect();
          var cx=r.left+r.width/2, cy=r.top+r.height/2;
          return cx>vr.left&&cx<vr.right&&cy>vr.top+vr.height*0.35&&cy<vr.bottom&&r.width<vr.width*0.6;
        }catch(x){ return false; }
      };
      var findText=function(root,wants,map){
        var q; try{ q=root.querySelectorAll(CAND); }catch(ex){ return; }
        for(var i=0;i<q.length;i++){
          var n=q[i], tg=n.tagName;
          if((tg==='SPAN'||tg==='DIV') && n.firstElementChild) continue;
          var raw=n.textContent||'', lab=(n.getAttribute&&(n.getAttribute('aria-label')||n.getAttribute('title')))||'';
          if(raw.length>24 && lab.length>24) continue;
          var t=raw.length<=24?nrm(raw):'', a=lab.length<=24?nrm(lab):'';
          for(var k=0;k<wants.length;k++){
            if(okText(t,wants[k])||okText(a,wants[k])){ addC(map,clickable(n),3,'text'); break; }
          }
        }
      };
      // images, icons and background pictures: matched by keyword in src / alt / title / class / style, or by the skip-icon shape
      var findImg=function(root,keys,icon,map){
        var q; try{ q=root.querySelectorAll('img,svg,[style*="background"]'); }catch(ex){ return; }
        var n=Math.min(q.length,400);
        for(var i=0;i<n;i++){
          var e=q[i];
          var r=e.getBoundingClientRect(); if(r.width<4||r.height<4||r.width>160||r.height>160) continue;
          var blob=((e.getAttribute('src')||'')+' '+(e.getAttribute('alt')||'')+' '+(e.getAttribute('title')||'')+' '+(e.getAttribute('aria-label')||'')+' '+(typeof e.className==='string'?e.className:'')+' '+(e.getAttribute('style')||'')).toLowerCase();
          var hit=false;
          for(var k=0;k<keys.length;k++){ if(keys[k]!=='skipicon'&&blob.indexOf(keys[k])>=0){ hit=true; break; } }
          if(!hit&&icon&&e.tagName.toLowerCase()==='svg'){
            var ps=e.querySelectorAll('path');
            for(var j=0;j<ps.length&&j<6;j++){ if(SKIPICON.test(ps[j].getAttribute('d')||'')){ hit=true; break; } }
          }
          if(hit&&vis(e)) addC(map,clickable(e),2,'img');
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
      var up=function(cx,cy,strong){
        if(window.top===window){
          var vv=window.visualViewport, ox=vv?vv.offsetLeft:0, oy=vv?vv.offsetTop:0, vw=vv?vv.width:innerWidth, vh=vv?vv.height:innerHeight;
          if(window.PJMedia&&vw>0&&vh>0) PJMedia.postMessage(JSON.stringify({t:'tap',fx:(cx-ox)/vw,fy:(cy-oy)/vh,s:strong?1:0}));
        } else {
          try{ window.parent.postMessage({__pjTap:1,fx:cx/innerWidth,fy:cy/innerHeight,s:strong?1:0},'*'); }catch(ex){}
        }
      };
      window.addEventListener('message',function(ev){
        var d=ev.data; if(!d||typeof d!=='object'||d.__pjTap!==1) return;
        var fs=document.getElementsByTagName('iframe');
        for(var i=0;i<fs.length;i++){ if(fs[i].contentWindow===ev.source){
          var r=fs[i].getBoundingClientRect(); up(r.left+d.fx*r.width, r.top+d.fy*r.height, d.s===1); break; } }
      });
      var nativeTap=function(e,strong){
        var r=e.getBoundingClientRect(), cx=r.left+r.width/2, cy=r.top+r.height/2;
        var rt=(e.getRootNode&&e.getRootNode().elementFromPoint)?e.getRootNode():document;
        var hit=rt.elementFromPoint(cx,cy);
        if(!hit||!(hit===e||e.contains(hit)||hit.contains(e))) return;   // never tap something else
        up(cx,cy,strong);
      };
      var tick=function(){
        tickN++;
        var vid=!!document.querySelector('video');
        var rules=window.__pjSkipRules||[], wants=[], sels=[], imgs=[], icon=false;
        if(vid||ytHost||/(^|\.)dailymotion\./.test(host+'.')) wants.push('skip');
        for(var i=0;i<rules.length;i++){
          var r=rules[i]; if(r.on===false) continue;
          var site=(r.site||'*').toLowerCase();
          if(site!=='*' && host.indexOf(site)<0) continue;
          if(site==='*' && !vid) continue;
          if(r.sel) sels.push(r.sel);
          var w=nrm(r.text); if(w && wants.indexOf(w)<0) wants.push(w);
          if(r.img){ r.img.toLowerCase().split(/[,|]/).forEach(function(k){ k=k.trim(); if(k){ if(k==='skipicon') icon=true; else if(imgs.indexOf(k)<0) imgs.push(k); } }); }
        }
        if(!wants.length&&!sels.length&&!imgs.length&&!icon) return false;
        if(!ytHost&&tickN%20===1){
          shadows=[]; var all=document.querySelectorAll('*');
          for(var a=0;a<all.length&&shadows.length<60;a++){ if(all[a].shadowRoot) shadows.push(all[a].shadowRoot); }
        }
        var roots=[document].concat(shadows), map=new Map();
        for(var ri=0;ri<roots.length;ri++){
          for(var s=0;s<sels.length;s++){
            try{ var q=roots[ri].querySelectorAll(sels[s]); for(var k=0;k<q.length;k++) addC(map,q[k],3,'css'); }catch(ex){}
          }
          if(wants.length&&(!ytHost||tickN%4===0)) findText(roots[ri],wants,map);
          if((imgs.length||icon)&&tickN%3===0) findImg(roots[ri],imgs,icon,map);
        }
        var list=[];
        map.forEach(function(o,el){
          if(!vis(el)) return;
          var sc=o.s+(isClick(el)?1:0);
          var near=overVideo(el);
          if(near) sc+=1;
          if(o.w.img&&!o.w.text&&!o.w.css&&!near) return;   // an icon alone is not enough: it must sit over the video
          if(sc>=3) list.push({el:el,sc:sc});
        });
        list.sort(function(a,b){ return b.sc-a.sc; });
        var now=Date.now();
        if(!list.length){ if(now-lastSeen>2500) tries=0; return false; }
        lastSeen=now;
        if(now-lastHit<800||tries>12) return true;
        lastHit=now; tries++;
        var e=list[0].el;
        press(e);
        // still on screen after a few tries -> the site ignores fake clicks, so send a real tap
        // (an exact ad-player skip selector is trusted on every site, a text / icon match only on sites with their own rule)
        if(tries>=2 && now-lastNative>1200){ lastNative=now; nativeTap(e, !!(map.get(e)&&map.get(e).w&&map.get(e).w.css)); }
        return true;
      };
      // The scan walks the whole page, so it must not run all the time: not in a hidden tab, and less and less often while nothing
      // skippable shows up (it speeds up again at once when a skip button is found or a video starts).
      var idleTicks=0, lastGate=0;
      var gate=function(force){
        if(document.hidden) return;
        var n=Date.now();
        var gap=force?0:(idleTicks>40?2500:idleTicks>12?1200:450);
        if(n-lastGate<gap) return;
        lastGate=n;
        if(tick()) idleTicks=0; else idleTicks++;
      };
      document.addEventListener('play',function(){ idleTicks=0; },true);
      // YouTube ad master plan (the ad stays visible, nothing is hidden):
      //  1 mute  2 play as fast as the downloaded data allows  3 click "Skip" the moment it appears  4 no Skip button -> it just finishes quickly
      //  5 give sound + speed back and make sure the video resumes
      // The speed follows the buffer (never faster than the data on the phone) and the ad is never seeked: jumping ahead
      // forced new downloads and left the next video "stuck" for half a minute on slow connections.
      // Only real ads are touched (short clips) - a long video is never sped up, muted or seeked.
      if(host.indexOf('youtube.')>=0){
        var adVid=null, adPrev=null;
        var restore=function(){
          var v=adVid; if(!v) return;
          var r=adPrev.r; if(!r||r>=8) r=window.__pjRate||1;
          try{ v.muted=adPrev.m; v.playbackRate=r; }catch(e){}
          var was=adPrev.playing;
          adVid=null; adPrev=null;
          if(was){ [700,2200].forEach(function(ms){ setTimeout(function(){ try{ if(v.paused&&!v.ended&&!document.querySelector('.html5-video-player.ad-showing')) v.play().catch(function(){}); }catch(e){} },ms); }); }
        };
        window.__pjAdCheck=function(){
          try{
            var pl=document.querySelector('.html5-video-player.ad-showing,.html5-video-player.ad-interrupting');
            var v=pl?(pl.querySelector('video.html5-main-video')||pl.querySelector('video')):null;
            var d=v?v.duration:0;
            var isAd=!!v&&(!isFinite(d)||d<=0||d<=420);   // ads are short; a 12-minute video is never an ad
            if(isAd){
              if(!adVid||adVid!==v){ adVid=v; adPrev={m:v.muted,r:v.playbackRate,playing:!v.paused}; }
              v.muted=true;
              var ct=v.currentTime||0, ahead=0;
              try{ var br=v.buffered; for(var bi=0;bi<br.length;bi++){ if(ct>=br.start(bi)-0.1&&ct<=br.end(bi)+0.1){ ahead=br.end(bi)-ct; break; } } }catch(e){}
              var rate=1;
              if(isFinite(d)&&d>0){
                if(ahead>=d-ct-0.3||ahead>10) rate=16; else if(ahead>5) rate=8; else if(ahead>2.5) rate=4;
              }
              if(v.playbackRate!==rate) v.playbackRate=rate;
              tick();
            } else {
              if(adVid) restore();
              // safety net: nothing but ads may stay fast-forwarded
              var all=document.querySelectorAll('.html5-video-player video');
              for(var i=0;i<all.length;i++){ if(all[i].playbackRate>=3&&!(all[i].duration<=420)) all[i].playbackRate=window.__pjRate||1; }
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
            gate();
          }catch(ex){}
        },true);
      });
      setInterval(function(){ try{ gate(); }catch(ex){} },450);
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

