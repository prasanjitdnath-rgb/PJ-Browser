package com.pj.browser

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.text.TextUtils
import android.webkit.WebViewClient

/** Builds the animated "can't load this page" screen shown instead of the browser's plain error text. */
object ErrorPage {

    private class Info(val title: String, val text: String, val code: String, val icon: String)

    fun isOnline(ctx: Context): Boolean {
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun describe(ctx: Context, code: Int, desc: String): Info {
        if (!isOnline(ctx)) {
            return Info("You\u2019re offline", "Check your Wi\u2011Fi or mobile data, then try again. This page reloads by itself when the connection is back.", "ERR_INTERNET_DISCONNECTED", "wifi")
        }
        return when (code) {
            WebViewClient.ERROR_HOST_LOOKUP ->
                Info("Can\u2019t find this site", "The address may be misspelled, or the server could not be found.", "ERR_NAME_NOT_RESOLVED", "search")
            WebViewClient.ERROR_CONNECT, WebViewClient.ERROR_IO ->
                Info("Connection failed", "The site refused or dropped the connection. It may be down for a moment.", "ERR_CONNECTION_FAILED", "plug")
            WebViewClient.ERROR_TIMEOUT ->
                Info("Taking too long to respond", "The site did not answer in time. Your connection may be slow.", "ERR_TIMED_OUT", "clock")
            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE ->
                Info("Secure connection failed", "This site\u2019s security certificate could not be verified, so the page was not opened.", "ERR_SSL_PROTOCOL_ERROR", "lock")
            WebViewClient.ERROR_REDIRECT_LOOP, WebViewClient.ERROR_TOO_MANY_REQUESTS ->
                Info("Too many redirects", "The page keeps sending you in circles. Clearing cookies for this site can help.", "ERR_TOO_MANY_REDIRECTS", "loop")
            WebViewClient.ERROR_BAD_URL, WebViewClient.ERROR_UNSUPPORTED_SCHEME ->
                Info("This address isn\u2019t valid", "Check the web address for typing mistakes.", "ERR_INVALID_URL", "search")
            else ->
                Info("Can\u2019t reach this page", if (desc.isBlank()) "Something went wrong while loading the page." else desc, "ERR_UNKNOWN ($code)", "plug")
        }
    }

    private fun iconSvg(kind: String): String = when (kind) {
        "wifi" -> """<path class="draw" d="M5 12.5a10 10 0 0 1 14 0M8.5 16a5 5 0 0 1 7 0"/><circle class="dot" cx="12" cy="19.3" r="1.3"/><path class="draw d2" d="M4 4l16 16"/>"""
        "search" -> """<circle class="draw" cx="10.5" cy="10.5" r="6"/><path class="draw d2" d="M15 15l5 5"/><path class="draw d3" d="M8 8.2l5 4.6M13 8.2l-5 4.6"/>"""
        "clock" -> """<circle class="draw" cx="12" cy="12" r="8.5"/><path class="draw d2" d="M12 7v5.2l3.4 2"/>"""
        "lock" -> """<rect class="draw" x="5.5" y="10.5" width="13" height="9.5" rx="2"/><path class="draw d2" d="M8.5 10.5V8a3.5 3.5 0 0 1 7 0v2.5"/><path class="draw d3" d="M4 4l16 16"/>"""
        "loop" -> """<path class="draw" d="M19 8a7.5 7.5 0 0 0-13-1.5M5 16a7.5 7.5 0 0 0 13 1.5"/><path class="draw d2" d="M19.5 3.5V8H15M4.5 20.5V16H9"/>"""
        else -> """<path class="draw" d="M9 3v4M15 3v4M7 7h10v4a5 5 0 0 1-10 0z"/><path class="draw d2" d="M12 16v5"/><path class="draw d3" d="M4 4l16 16"/>"""
    }

    fun render(ctx: Context, failingUrl: String, code: Int, desc: String): String {
        val i = describe(ctx, code, desc)
        val host = Uri.parse(failingUrl).host ?: failingUrl
        val enc = TextUtils.htmlEncode(Uri.encode(failingUrl))
        val h = TextUtils.htmlEncode(host)
        return """<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>${TextUtils.htmlEncode(i.title)}</title>
<style>
:root{--bg1:#f4f8ff;--bg2:#dfeafc;--fg:#10224a;--mut:#5b6b8c;--card:rgba(255,255,255,.72);--acc:#1e6fe8;--acc2:#18b6f0;--ring:rgba(30,111,232,.28)}
@media (prefers-color-scheme:dark){:root{--bg1:#0a1330;--bg2:#10224f;--fg:#f2f6ff;--mut:#9fb0d4;--card:rgba(255,255,255,.07);--acc:#4d9bff;--acc2:#27d3ff;--ring:rgba(77,155,255,.35)}}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
html,body{height:100%;margin:0}
body{font-family:system-ui,-apple-system,Roboto,sans-serif;color:var(--fg);overflow:hidden;
  background:linear-gradient(160deg,var(--bg1),var(--bg2));display:flex;align-items:center;justify-content:center;
  animation:fade .5s ease both}
.blob{position:fixed;border-radius:50%;filter:blur(46px);opacity:.55;z-index:0;animation:drift 14s ease-in-out infinite alternate}
.b1{width:260px;height:260px;background:var(--acc);top:-70px;left:-60px}
.b2{width:220px;height:220px;background:var(--acc2);bottom:-60px;right:-50px;animation-delay:-6s}
main{position:relative;z-index:1;width:88%;max-width:420px;text-align:center;padding:30px 22px 26px;border-radius:28px;
  background:var(--card);backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);
  box-shadow:0 20px 50px rgba(10,30,80,.18);animation:rise .7s cubic-bezier(.2,.9,.25,1) both}
.stage{position:relative;width:132px;height:132px;margin:0 auto 18px;animation:float 3.6s ease-in-out infinite}
.pulse{position:absolute;inset:0;border-radius:50%;border:2px solid var(--ring);animation:ping 2.6s cubic-bezier(.2,.6,.3,1) infinite}
.pulse.p2{animation-delay:.85s}.pulse.p3{animation-delay:1.7s}
.disc{position:absolute;inset:18px;border-radius:50%;background:linear-gradient(145deg,var(--acc),var(--acc2));
  box-shadow:0 10px 26px var(--ring);display:flex;align-items:center;justify-content:center;animation:pop .8s cubic-bezier(.3,1.5,.5,1) both .15s}
svg{width:46px;height:46px;fill:none;stroke:#fff;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}
.draw{stroke-dasharray:60;stroke-dashoffset:60;animation:draw 1s ease forwards .55s}
.d2{animation-delay:.85s}.d3{animation-delay:1.1s}
.dot{fill:#fff;stroke:none;opacity:0;animation:fade .4s ease forwards 1.1s}
h1{font-size:22px;margin:4px 0 8px;animation:rise .6s ease both .3s}
p{margin:0 auto 6px;color:var(--mut);font-size:14.5px;line-height:1.5;max-width:330px;animation:rise .6s ease both .4s}
.site{display:inline-block;margin:10px 0 4px;padding:6px 12px;border-radius:999px;font-size:12.5px;color:var(--fg);
  background:rgba(120,140,190,.16);max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;animation:rise .6s ease both .5s}
.code{font-size:11.5px;letter-spacing:.6px;color:var(--mut);opacity:.8;margin:2px 0 18px;animation:fade .8s ease both .7s}
.row{display:flex;gap:10px;justify-content:center;flex-wrap:wrap;animation:rise .6s ease both .6s}
a.btn{display:inline-flex;align-items:center;justify-content:center;gap:8px;min-width:120px;padding:13px 20px;border-radius:16px;
  font-size:15px;font-weight:600;text-decoration:none;color:var(--fg);background:rgba(120,140,190,.18);
  transition:transform .15s ease,box-shadow .2s ease}
a.btn:active{transform:scale(.94)}
a.main-btn{color:#fff;background:linear-gradient(135deg,var(--acc),var(--acc2));box-shadow:0 8px 20px var(--ring)}
.spin{display:none;width:16px;height:16px;border:2.5px solid rgba(255,255,255,.5);border-top-color:#fff;border-radius:50%;animation:rot .7s linear infinite}
.loading .spin{display:inline-block}
.tip{margin-top:16px;font-size:12px;color:var(--mut);opacity:.85;animation:fade .8s ease both .9s}
@keyframes fade{from{opacity:0}to{opacity:1}}
@keyframes rise{from{opacity:0;transform:translateY(18px)}to{opacity:1;transform:none}}
@keyframes pop{from{opacity:0;transform:scale(.4)}to{opacity:1;transform:scale(1)}}
@keyframes draw{to{stroke-dashoffset:0}}
@keyframes float{0%,100%{transform:translateY(0)}50%{transform:translateY(-8px)}}
@keyframes ping{0%{transform:scale(.62);opacity:.9}100%{transform:scale(1.35);opacity:0}}
@keyframes drift{from{transform:translate(0,0) scale(1)}to{transform:translate(40px,30px) scale(1.18)}}
@keyframes rot{to{transform:rotate(360deg)}}
@media (prefers-reduced-motion:reduce){*{animation-duration:.01s!important;animation-delay:0s!important}}
</style></head>
<body>
<div class="blob b1"></div><div class="blob b2"></div>
<main>
  <div class="stage"><span class="pulse"></span><span class="pulse p2"></span><span class="pulse p3"></span>
    <div class="disc"><svg viewBox="0 0 24 24">${iconSvg(i.icon)}</svg></div></div>
  <h1>${TextUtils.htmlEncode(i.title)}</h1>
  <p>${TextUtils.htmlEncode(i.text)}</p>
  <div class="site">$h</div>
  <div class="code">${TextUtils.htmlEncode(i.code)}</div>
  <div class="row" id="row">
    <a class="btn main-btn" id="retry" href="pj://retry?u=$enc"><i class="spin"></i><span>Try again</span></a>
    <a class="btn" href="pj://back">Go back</a>
    <a class="btn" href="pj://home">Home</a>
  </div>
  <div class="tip">Still stuck? Press <b>Back twice quickly</b> to leave this page.</div>
</main>
<script>
(function(){
  var r=document.getElementById('retry');
  r.addEventListener('click',function(){r.classList.add('loading');setTimeout(function(){r.classList.remove('loading')},6000);});
  window.addEventListener('online',function(){r.classList.add('loading');setTimeout(function(){location.href=r.href;},600);});
})();
</script>
</body></html>"""
    }
}
