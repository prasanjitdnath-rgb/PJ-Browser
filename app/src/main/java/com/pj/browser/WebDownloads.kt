package com.pj.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Downloads that are not plain http(s) links: files a page builds itself (blob: addresses), data: addresses,
 * and files that a site opens in a pop-up / timer after its "please wait" page.
 */
object WebDownloads {
    private val main = Handler(Looper.getMainLooper())
    private class Blob(var name: String, var mime: String, val file: File)
    private val blobs = HashMap<String, Blob>()

    private val FILE_EXT = setOf(
        "zip", "rar", "7z", "gz", "tar", "bz2", "xz", "apk", "xapk", "aab", "exe", "msi", "dmg", "iso", "img", "jar", "deb",
        "pdf", "epub", "mobi", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "txt", "json", "xml", "js", "css", "torrent",
        "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "mp4", "mkv", "avi", "mov", "webm", "m4v", "3gp", "ts", "ttf", "otf"
    )

    /** "https://x.com/files/app.zip?id=3" looks like a file (by its ending). */
    fun looksLikeFile(url: String): Boolean {
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        val ext = path.substringAfterLast('.', "")
        return ext.isNotEmpty() && ext.length <= 5 && ext in FILE_EXT && !path.endsWith("/")
    }

    private fun toast(ctx: Context, t: String) = main.post { Toast.makeText(ctx, t, Toast.LENGTH_LONG).show() }

    private fun fixName(name: String, mime: String): String {
        if (name.substringAfterLast('.', "").let { it.isNotEmpty() && it != "bin" }) return name
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime.substringBefore(';').trim()) ?: return name
        return name.substringBeforeLast('.') + "." + ext
    }

    private fun finish(ctx: Context, file: File, name: String, mime: String) {
        try {
            val kind = Naming.kindFromMime(mime, name)
            Storage.save(ctx.applicationContext, file, name, mime, kind)
            toast(ctx, "Saved: $name")
        } catch (e: Exception) {
            toast(ctx, "Could not save the file")
        } finally {
            try { file.delete() } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------- data: addresses

    fun saveData(ctx: Context, url: String, cd: String?, mimeHint: String?) {
        Bg.io.execute {
            try {
                val head = url.substringAfter("data:").substringBefore(',')
                val payload = url.substringAfter(',')
                val mime = head.substringBefore(';').ifBlank { mimeHint ?: "application/octet-stream" }
                val bytes = if (head.contains(";base64")) Base64.decode(payload, Base64.DEFAULT) else java.net.URLDecoder.decode(payload, "UTF-8").toByteArray()
                val name = fixName(Naming.sanitize(URLUtil.guessFileName(url, cd, mime)), mime)
                val f = File(ctx.cacheDir, "data_${System.nanoTime()}")
                f.writeBytes(bytes)
                finish(ctx, f, name, mime)
            } catch (_: Exception) {
                toast(ctx, "Could not save the file")
            }
        }
    }

    // ---------------------------------------------------------------- blob: addresses (the page created the file in memory)

    private const val BLOB_JS = """
(async function(u,id){
  var send=function(o){ try{ PJMedia.postMessage(JSON.stringify(o)); }catch(e){} };
  try{
    var r=await fetch(u); var b=await r.blob(); var size=b.size, CH=393216, off=0, i=0;
    if(size===0){ send({t:'bchunk',id:id,i:0,last:true,mime:b.type,data:''}); return; }
    while(off<size){
      var part=b.slice(off,Math.min(off+CH,size)); off+=CH;
      var data=await new Promise(function(res,rej){ var fr=new FileReader(); fr.onload=function(){ res(String(fr.result).split(',')[1]||''); }; fr.onerror=rej; fr.readAsDataURL(part); });
      send({t:'bchunk',id:id,i:i++,last:off>=size,mime:b.type,data:data});
    }
  }catch(e){ send({t:'bfail',id:id}); }
})(%URL%,'%ID%');
"""

    fun startBlob(ctx: Context, tab: Tab, url: String, cd: String?, mime: String?) {
        val id = java.lang.Long.toString(System.nanoTime(), 36)
        val m = mime?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val name = Naming.sanitize(URLUtil.guessFileName(url, cd, m))
        synchronized(blobs) { blobs[id] = Blob(name, m, File(ctx.cacheDir, "blob_$id")) }
        Toast.makeText(ctx, "Saving $name ...", Toast.LENGTH_SHORT).show()
        tab.webView.evaluateJavascript(BLOB_JS.replace("%URL%", JSONObject.quote(url)).replace("%ID%", id), null)
    }

    /** One piece (about 300 KB) of a blob file, sent by the page. */
    fun onChunk(ctx: Context, d: JSONObject) {
        val id = d.optString("id")
        val b = synchronized(blobs) { blobs[id] } ?: return
        val mime = d.optString("mime")
        val last = d.optBoolean("last")
        val data = d.optString("data")
        Bg.io.execute {
            try {
                if (mime.isNotBlank()) { b.mime = mime; b.name = fixName(b.name, mime) }
                FileOutputStream(b.file, true).use { o -> if (data.isNotEmpty()) o.write(Base64.decode(data, Base64.DEFAULT)) }
                if (last) {
                    synchronized(blobs) { blobs.remove(id) }
                    finish(ctx, b.file, b.name, b.mime)
                }
            } catch (_: Exception) {
                synchronized(blobs) { blobs.remove(id) }
                try { b.file.delete() } catch (_: Exception) {}
                toast(ctx, "Download failed")
            }
        }
    }

    fun onFail(ctx: Context, d: JSONObject) {
        val b = synchronized(blobs) { blobs.remove(d.optString("id")) }
        try { b?.file?.delete() } catch (_: Exception) {}
        toast(ctx, "This file cannot be saved from here")
    }
}
