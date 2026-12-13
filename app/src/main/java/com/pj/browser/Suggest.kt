package com.pj.browser

import android.net.Uri
import android.os.Handler
import android.os.Looper
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Search suggestions while typing, from the search engine the user chose (all of these answer in the OpenSearch format). */
object Suggest {
    private val main = Handler(Looper.getMainLooper())
    private val client = Http.base.newBuilder().callTimeout(4, TimeUnit.SECONDS).build()
    @Volatile private var call: Call? = null

    private fun endpoint(q: String): String {
        val e = Uri.encode(q)
        return when (Prefs.searchEngine) {
            "bing" -> "https://api.bing.com/osjson.aspx?query=$e"
            "ddg" -> "https://duckduckgo.com/ac/?type=list&q=$e"
            "brave" -> "https://search.brave.com/api/suggest?q=$e"
            else -> "https://suggestqueries.google.com/complete/search?client=firefox&q=$e"
        }
    }

    fun cancel() {
        call?.cancel()
        call = null
    }

    /** [cb] is always called on the main thread; nothing is sent in private tabs or when suggestions are switched off. */
    fun fetch(query: String, cb: (List<String>) -> Unit) {
        cancel()
        if (query.isBlank() || !Prefs.searchSuggest || query.length > 80) { cb(emptyList()); return }
        val c = client.newCall(Request.Builder().url(endpoint(query)).header("Accept", "application/json").build())
        call = c
        c.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {}

            override fun onResponse(call: Call, response: Response) {
                val list = try {
                    response.use { r ->
                        val arr = JSONArray(r.body?.string() ?: "[]")
                        val s = arr.getJSONArray(1)
                        (0 until minOf(s.length(), 8)).map { s.getString(it) }
                    }
                } catch (_: Exception) {
                    emptyList()
                }
                main.post { cb(list) }
            }
        })
    }
}
