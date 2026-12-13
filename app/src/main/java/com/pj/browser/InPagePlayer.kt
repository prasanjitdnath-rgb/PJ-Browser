package com.pj.browser

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

/**
 * PJ Player drawn right on top of the website's own video, in the same page: the page's player is paused and hidden
 * (by the page script) and this player takes its place and follows it while the page scrolls.
 */
@OptIn(UnstableApi::class)
class InPagePlayer(
    private val act: Activity,
    private val root: ViewGroup,
    val tab: Tab,
    private val url: String,
    startMs: Long,
    private val referer: String?,
    private val onClosed: (restoreWeb: Boolean) -> Unit,
    private val onFullscreen: (positionMs: Long) -> Unit
) {
    private val frame = FrameLayout(act).apply { setBackgroundColor(Color.BLACK) }
    private val view = PlayerView(act)
    private var player: ExoPlayer? = null
    private var released = false

    init {
        val headers = HashMap<String, String>()
        if (!referer.isNullOrEmpty() && referer.startsWith("http")) {
            headers["Referer"] = referer
            try { Uri.parse(referer).let { if (it.scheme != null && it.host != null) headers["Origin"] = it.scheme + "://" + it.authority } } catch (_: Exception) {}
        }
        try { CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it } } catch (_: Exception) {}
        val client = Http.base.newBuilder().dns(DnsManager.okDns).build()
        val ok = OkHttpDataSource.Factory(client).setDefaultRequestProperties(headers).setUserAgent(tab.webView.settings.userAgentString)
        val p = ExoPlayer.Builder(act)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(act, ok)))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 45_000, 1_500, 3_500).build())
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        val item = MediaItem.Builder().setUri(url).apply {
            if (url.substringBefore('?').lowercase().endsWith(".m3u8") || url.contains(".m3u8", true)) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        if (startMs > 3000) p.setMediaItem(item, startMs) else p.setMediaItem(item)
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(act, "Couldn't play it here - using the page's own player", Toast.LENGTH_SHORT).show()
                close(true)
            }
        })
        p.prepare()
        p.playWhenReady = true
        player = p
        view.player = p
        view.useController = true
        view.controllerShowTimeoutMs = 2500
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        view.setFullscreenButtonClickListener { onFullscreen(player?.currentPosition ?: 0L) }
        frame.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val dp = act.resources.displayMetrics.density
        frame.addView(ImageButton(act).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
            setPadding((6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt())
            contentDescription = "Back to the page's player"
            setOnClickListener { close(true) }
        }, FrameLayout.LayoutParams((34 * dp).toInt(), (34 * dp).toInt(), Gravity.TOP or Gravity.END).apply { setMargins(0, (6 * dp).toInt(), (6 * dp).toInt(), 0) })
        frame.visibility = View.INVISIBLE
        root.addView(frame, 1, FrameLayout.LayoutParams(10, 10, Gravity.TOP or Gravity.START))
    }

    /** Puts the player exactly over the page's video (pixels, relative to the root layout). [clip] = the visible web area. */
    fun place(x: Float, y: Float, w: Float, h: Float, clipTop: Float, clipBottom: Float) {
        if (released || w < 40 || h < 40) return
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        lp.width = w.toInt(); lp.height = h.toInt(); lp.leftMargin = x.toInt(); lp.topMargin = y.toInt()
        frame.layoutParams = lp
        // mostly scrolled out of view: keep playing the sound but do not draw over the toolbar
        val visible = (minOf(y + h, clipBottom) - maxOf(y, clipTop)) / h
        frame.visibility = if (visible >= 0.6f) View.VISIBLE else View.INVISIBLE
    }

    fun hideForMove() {
        if (!released) frame.visibility = View.INVISIBLE
    }

    fun position(): Long = player?.currentPosition ?: 0L

    /** [restoreWeb] = give the video back to the page (its player is shown again, paused). */
    fun close(restoreWeb: Boolean) {
        if (released) return
        released = true
        try { view.player = null; player?.release() } catch (_: Exception) {}
        player = null
        root.removeView(frame)
        onClosed(restoreWeb)
    }
}
