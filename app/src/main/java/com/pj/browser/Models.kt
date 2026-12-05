package com.pj.browser

import android.graphics.Bitmap
import android.webkit.WebView
import androidx.webkit.ScriptHandler

enum class MediaKind { VIDEO, AUDIO, IMAGE, OTHER }

enum class DlState { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELED }

data class SniffedMedia(
    val url: String,
    val kind: MediaKind,
    val name: String,
    val pageUrl: String
)

class Tab(val webView: WebView, val incognito: Boolean) {
    var title: String = "New tab"
    var url: String = ""
    var desktop: Boolean = false
    var loading: Boolean = false
    var thumb: Bitmap? = null
    var scriptHandler: ScriptHandler? = null
    var scriptSig: Int = 0
    val media = LinkedHashMap<String, SniffedMedia>()
}

data class DownloadTask(
    val id: Long,
    val url: String,
    val fileName: String,
    val kind: MediaKind,
    val referer: String?,
    val userAgent: String?,
    val cookie: String?,
    val state: DlState = DlState.QUEUED,
    val total: Long = -1,
    val downloaded: Long = 0,
    val error: String? = null,
    val savedUri: String? = null,
    val isHls: Boolean = false,
    val speedBps: Long = 0
)
