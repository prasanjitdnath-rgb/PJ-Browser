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
    var mediaPage: String = ""
    var muted = false
    var group = ""
    var title: String = "New tab"
    var url: String = ""
    var desktop: Boolean = false
    var loading: Boolean = false
    var thumb: Bitmap? = null
    var scriptHandler: ScriptHandler? = null
    var scriptSig: Int = 0
    var coreSig: Int = 0
    var keepAlive: Boolean = false
    var paused: Boolean = false
    var opener: Tab? = null                 // set for pop-up windows (e.g. Google sign-in)
    val gesture = HashSet<String>()         // pages the user opened on purpose (typed / tapped)
    var gsiCookies: Boolean = false
    var embedClosedFor: String = ""        // page on which the user sent the in-page PJ Player back to the site's own player
    var pendingRestore: SavedTab? = null   // restored tab that has not been opened yet (loads when first shown)
    @Volatile var pageHost: String = ""    // host of the page being shown (for third-party ad checks)
    var slowScripted: Boolean = false      // the slow-connection page script was already injected into this page
    var chipSeen: Int = 0                  // number of playable videos the PJ Player button was last shown for
    var webPos: Double = 0.0                // last playback position (seconds) any frame of the page reported while playing
    var webPosAt: Long = 0L
    var vinfo: VInfo? = null               // last playing <video> reported by any frame of this tab
    var pendingCred: PendingCred? = null   // login just typed, waiting to see if it worked
    var fillShown: String = ""             // page for which the "fill saved login" bar was already shown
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
    val speedBps: Long = 0,
    val audioOnly: Boolean = false,
    val note: String? = null,
    /** Temporary copy made only so the built-in player can play a stream the site does not allow to stream: kept in the app cache, never listed in Downloads, deleted when the player closes. */
    val temp: Boolean = false
)

/** Shared single-thread executor for small background jobs (history, favicons). */
object Bg {
    val io: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()
}

/** What a page's playing video looks like (reported by the injected script, from any frame). */
class VInfo(
    val src: String, val pos: Double, val w: Int, val h: Int, val live: Boolean,
    val ref: String, val title: String, val fs: Boolean, val at: Long
)
