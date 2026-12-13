package com.pj.browser

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import coil.load
import org.json.JSONObject
import org.json.JSONTokener

/** What the browser does for the actions of the long-press menu. */
interface LinkHost {
    val activity: Activity
    fun openTab(url: String, incognito: Boolean, background: Boolean)
    fun copy(text: String)
    fun share(text: String)
    fun downloadLink(url: String)
    fun downloadImage(url: String)
    fun canPlayInPj(url: String): Boolean
    fun playInPj(url: String, floating: Boolean)
}

class Hit(val href: String, val text: String, val img: String, val alt: String, val video: Boolean, val vsrc: String) {
    val hasLink get() = href.startsWith("http")
    val hasImage get() = img.startsWith("http")
}

/**
 * Long-press menu that understands what is under the finger: a link, an image, or both (a video thumbnail is an
 * image inside a link - so you get the link actions first and the image actions after, like Chrome).
 */
object LinkMenu {
    private val HIT_JS = """
(function(fx,fy){
  try{
    var vv=window.visualViewport;
    var x=(vv?vv.offsetLeft:0)+fx*(vv?vv.width:innerWidth), y=(vv?vv.offsetTop:0)+fy*(vv?vv.height:innerHeight);
    var els=document.elementsFromPoint(x,y)||[]; if(!els.length) return null;
    var a=null, vid=null, imgUrl='', alt='';
    for(var i=0;i<els.length;i++){
      var e=els[i];
      if(!a){ var c=e.closest?e.closest('a[href]'):null; if(c&&c.href&&!/^javascript:/i.test(c.href)) a=c; }
      if(!vid&&e.tagName==='VIDEO') vid=e;
      if(!imgUrl){
        if(e.tagName==='IMG'){ imgUrl=e.currentSrc||e.src||''; alt=e.alt||''; }
        else{
          var bg=''; try{ bg=getComputedStyle(e).backgroundImage; }catch(q){}
          var m=bg&&bg.match(/url\(["']?([^"')]+)["']?\)/);
          if(m){ try{ imgUrl=new URL(m[1],document.baseURI).href; }catch(q){} }
        }
      }
    }
    var href=a?a.href:'';
    var text=a?((a.getAttribute('aria-label')||a.title||a.innerText||'')+'').trim().replace(/\s+/g,' ').slice(0,140):'';
    var vidLink=/(youtube\.com\/(watch|shorts|embed|live)|youtu\.be\/|dailymotion\.com\/(video|embed)|vimeo\.com\/\d+|\/videos?\/|\/watch\b|\/reel)/i.test(href)
      || (a?/\b\d{1,2}:\d{2}(:\d{2})?\b/.test(a.innerText||''):false);
    return JSON.stringify({href:href,text:text,img:imgUrl,alt:alt,video:!!vid||vidLink,vsrc:vid?(vid.currentSrc||vid.src||''):''});
  }catch(e){ return null; }
})(%FX%,%FY%)
"""

    fun js(fx: Float, fy: Float): String = HIT_JS.replace("%FX%", fx.toString()).replace("%FY%", fy.toString())

    fun parse(raw: String?): Hit? {
        if (raw == null || raw == "null") return null
        return try {
            val s = JSONTokener(raw).nextValue()
            val j = JSONObject(if (s is String) s else return null)
            Hit(j.optString("href"), j.optString("text"), j.optString("img"), j.optString("alt"), j.optBoolean("video"), j.optString("vsrc"))
        } catch (_: Exception) {
            null
        }
    }

    private fun attr(act: Activity, a: Int): Int {
        val t = act.obtainStyledAttributes(intArrayOf(a))
        return try { t.getColor(0, Color.WHITE) } finally { t.recycle() }
    }

    fun show(host: LinkHost, hit: Hit, pageTitle: String) {
        val act = host.activity
        val dp = act.resources.displayMetrics.density
        val dlg = Dialog(act)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }

        // header: thumbnail + title + address
        val head = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((18 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt(), (14 * dp).toInt())
        }
        if (hit.hasImage) {
            head.addView(ImageView(act).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundResource(R.drawable.bg_thumb_ph)
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams((96 * dp).toInt(), (60 * dp).toInt()).apply { marginEnd = (14 * dp).toInt() }
                load(hit.img) { crossfade(true) }
            })
        }
        val titles = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val shownUrl = if (hit.hasLink) hit.href else if (hit.hasImage) hit.img else hit.vsrc
        titles.addView(TextView(act).apply {
            text = hit.text.ifBlank { hit.alt.ifBlank { pageTitle } }
            textSize = 16f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(attr(act, android.R.attr.textColorPrimary))
        })
        titles.addView(TextView(act).apply {
            text = shownUrl.removePrefix("https://").removePrefix("http://")
            textSize = 13f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(attr(act, android.R.attr.textColorSecondary))
        })
        head.addView(titles)
        box.addView(head)

        fun divider() = box.addView(View(act).apply {
            setBackgroundColor(0x33FFFFFF)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        })

        fun item(label: String, action: () -> Unit) {
            box.addView(TextView(act).apply {
                text = label
                textSize = 17f
                setTextColor(attr(act, android.R.attr.textColorPrimary))
                setPadding((22 * dp).toInt(), (15 * dp).toInt(), (22 * dp).toInt(), (15 * dp).toInt())
                val tv = TypedValue()
                act.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                setBackgroundResource(tv.resourceId)
                setOnClickListener { dlg.dismiss(); action() }
            })
        }

        var any = false
        if (hit.hasLink) {
            divider(); any = true
            item("Open in new tab") { host.openTab(hit.href, false, false) }
            item("Open in background tab") { host.openTab(hit.href, false, true) }
            item("Open in Incognito tab") { host.openTab(hit.href, true, false) }
            item("Copy link address") { host.copy(hit.href) }
            item("Download link") { host.downloadLink(hit.href) }
            item("Share link") { host.share(hit.href) }
            if (hit.video && host.canPlayInPj(hit.href)) {
                item("Play in PJ Player") { host.playInPj(hit.href, false) }
                item("Floating video") { host.playInPj(hit.href, true) }
            }
        } else if (hit.vsrc.startsWith("http")) {
            divider(); any = true
            if (host.canPlayInPj(hit.vsrc)) {
                item("Play in PJ Player") { host.playInPj(hit.vsrc, false) }
                item("Floating video") { host.playInPj(hit.vsrc, true) }
            }
            item("Download video") { host.downloadLink(hit.vsrc) }
            item("Copy video address") { host.copy(hit.vsrc) }
        }
        if (hit.hasImage) {
            divider()
            item("Open image in new tab") { host.openTab(hit.img, false, false) }
            item("Copy image link") { host.copy(hit.img) }
            item("Download image") { host.downloadImage(hit.img) }
            item("Share image link") { host.share(hit.img) }
        } else if (!any) {
            return
        }

        dlg.setContentView(ScrollView(act).apply { addView(box); setBackgroundResource(R.drawable.bg_menu) })
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setLayout((act.resources.displayMetrics.widthPixels * 0.88).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dlg.show()
    }
}
