package com.pj.browser

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.widget.PopupMenu
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlin.math.abs

/**
 * PJ Player drawn right on top of the website's own video, in the same page: the page's player is paused and hidden
 * (by the page script) and this player takes its place and follows it while the page scrolls.
 *
 * It has the same controls as the full-screen player (PlayerActivity): quality, speed, subtitles / audio tracks,
 * double-tap +/-10 s, hold for fast speed, download, full screen - and a floating mini window (play / pause, back to the
 * page, close) that appears when the page is scrolled away from the video.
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
    private val dp = act.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    private val frame = FrameLayout(act).apply { setBackgroundColor(Color.BLACK) }
    private val view = PlayerView(act)
    private var player: ExoPlayer? = null
    private var released = false

    // top bar (like the full-screen player) and the floating mini window
    private lateinit var top: LinearLayout
    private lateinit var qualityChip: TextView
    private lateinit var speedChip: TextView
    private lateinit var miniBar: LinearLayout
    private lateinit var miniPlay: ImageButton
    private lateinit var miniDrag: View
    private lateinit var fx: TextView

    private var speed = Prefs.defaultSpeed
    private var held = false
    private var manualQuality = false
    private var selectedH = 0

    /** true while the player floats as a small window; [userMini] = the user asked for it (stays until "back to the page"). */
    private var mini = false
    private var userMini = false
    private var autoMiniAllowed = true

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

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (::miniPlay.isInitialized) miniPlay.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            }

            override fun onTracksChanged(tracks: Tracks) = updateQualityChip()
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) = updateQualityChip()
        })
        p.prepare()
        p.playWhenReady = true
        p.playbackParameters = PlaybackParameters(speed)
        player = p
        view.player = p
        view.useController = true
        view.controllerShowTimeoutMs = 2500
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        view.setShowSubtitleButton(true)
        view.setFullscreenButtonClickListener { onFullscreen(player?.currentPosition ?: 0L) }
        frame.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        buildTopBar()
        buildMiniLayer()
        buildGestures()

        // the top bar shows and hides together with the player's own controls
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { vis ->
            if (!mini && ::top.isInitialized) top.visibility = if (vis == View.VISIBLE) View.VISIBLE else View.GONE
        })

        frame.visibility = View.INVISIBLE
        root.addView(frame, 1, FrameLayout.LayoutParams(10, 10, Gravity.TOP or Gravity.START))
    }

    // ------------------------------------------------------------------ views

    private fun roundBtn(icon: Int, desc: String, size: Int = 36, onClick: () -> Unit) = ImageButton(act).apply {
        setImageResource(icon)
        imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
        scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
        setPadding(px(size / 4 + 1), px(size / 4 + 1), px(size / 4 + 1), px(size / 4 + 1))
        contentDescription = desc
        layoutParams = LinearLayout.LayoutParams(px(size), px(size)).apply { marginStart = px(5) }
        setOnClickListener { onClick() }
    }

    private fun chip(text: String, onClick: (View) -> Unit) = TextView(act).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 12f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = px(16).toFloat(); setColor(0x99000000.toInt()) }
        setPadding(px(10), 0, px(10), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(30)).apply { marginStart = px(5) }
        setOnClickListener { onClick(it) }
    }

    private fun buildTopBar() {
        top = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(px(4), px(6), px(6), px(4))
            visibility = View.GONE
        }
        qualityChip = chip("Auto") { showQualityMenu(it) }
        speedChip = chip(Prefs.fmt(speed) + "x") { v ->
            val rates = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)
            val pm = PopupMenu(act, v)
            rates.forEachIndexed { i, r -> pm.menu.add(0, i, i, "${Prefs.fmt(r)}x") }
            pm.setOnMenuItemClickListener { setSpeed(rates[it.itemId]); toast("Speed ${Prefs.fmt(rates[it.itemId])}x"); true }
            pm.show()
        }
        top.addView(qualityChip)
        top.addView(speedChip)
        top.addView(roundBtn(R.drawable.ic_audiotrack, "Audio track") {}.also { b -> b.setOnClickListener { showAudioMenu(b) } })
        top.addView(roundBtn(R.drawable.ic_download, "Download") { download() })
        top.addView(roundBtn(R.drawable.ic_pip, "Floating mini window") { userMini = true; setMini(true) })
        top.addView(roundBtn(R.drawable.ic_close, "Back to the page's player") { close(true) })
        frame.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        // small text bubble for "+10 s", speed, ...
        fx = TextView(act).apply {
            setTextColor(Color.WHITE); textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = GradientDrawable().apply { cornerRadius = px(18).toFloat(); setColor(0xB3000000.toInt()) }
            setPadding(px(14), px(7), px(14), px(7)); visibility = View.GONE
        }
        frame.addView(fx, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    /** Floating mini window: a drag surface and three buttons (play / pause, back to the page, close). */
    private fun buildMiniLayer() {
        miniDrag = View(act).apply { visibility = View.GONE }
        frame.addView(miniDrag, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        miniBar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        miniPlay = roundBtn(R.drawable.ic_pause, "Play or pause", 40) {
            player?.let { if (it.isPlaying) it.pause() else { if (it.playbackState == Player.STATE_ENDED) it.seekTo(0); it.play() } }
        }
        miniBar.addView(roundBtn(R.drawable.ic_fullscreen, "Back to the page", 34) { userMini = false; autoMiniAllowed = false; setMini(false) })
        miniBar.addView(miniPlay)
        miniBar.addView(roundBtn(R.drawable.ic_close, "Close", 34) { close(true) })
        frame.addView(miniBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(6) })

        // drag the mini window anywhere
        var dx = 0f; var dy = 0f; var sx = 0f; var sy = 0f; var moved = false
        miniDrag.setOnTouchListener { _, e ->
            val lp = frame.layoutParams as FrameLayout.LayoutParams
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = lp.leftMargin.toFloat(); sy = lp.topMargin.toFloat(); moved = false }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(e.rawX - dx) > px(4) || abs(e.rawY - dy) > px(4)) moved = true
                    lp.leftMargin = (sx + e.rawX - dx).toInt().coerceIn(0, maxOf(0, root.width - lp.width))
                    lp.topMargin = (sy + e.rawY - dy).toInt().coerceIn(0, maxOf(0, root.height - lp.height))
                    frame.layoutParams = lp
                }
                MotionEvent.ACTION_UP -> if (!moved) { player?.let { if (it.isPlaying) it.pause() else it.play() } }
            }
            true
        }
    }

    /** Double tap = +/-10 s (middle = play / pause), touch and hold = fast speed, single tap = controls. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun buildGestures() {
        val gd = GestureDetector(act, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (view.isControllerFullyVisible) view.hideController() else view.showController()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val p = player ?: return true
                val w = view.width.coerceAtLeast(1)
                when {
                    e.x < w * 0.35f -> { p.seekTo((p.currentPosition - 10_000).coerceAtLeast(0)); toast("\u25C0\u25C0  10 s") }
                    e.x > w * 0.65f -> {
                        val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                        p.seekTo((p.currentPosition + 10_000).coerceAtMost(dur)); toast("10 s  \u25B6\u25B6")
                    }
                    else -> if (p.isPlaying) p.pause() else p.play()
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                val p = player ?: return
                if (Prefs.holdEnabled && p.isPlaying) {
                    held = true
                    p.playbackParameters = PlaybackParameters(Prefs.holdSpeed)
                    toast("${Prefs.fmt(Prefs.holdSpeed)}x \u25B6\u25B6", 0)
                }
            }
        })
        view.setOnTouchListener { _, e ->
            if (mini) return@setOnTouchListener false
            gd.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (held) { held = false; player?.playbackParameters = PlaybackParameters(speed); fx.visibility = View.GONE }
            }
            true
        }
    }

    private val hideFx = Runnable { fx.visibility = View.GONE }
    private fun toast(t: String, hideAfterMs: Long = 800) {
        fx.text = t
        fx.visibility = View.VISIBLE
        fx.removeCallbacks(hideFx)
        if (hideAfterMs > 0) fx.postDelayed(hideFx, hideAfterMs)
    }

    // ------------------------------------------------------------------ speed / quality / audio / download

    private fun setSpeed(s: Float) {
        speed = s
        player?.playbackParameters = PlaybackParameters(s)
        speedChip.text = Prefs.fmt(s) + "x"
    }

    private class QOpt(val height: Int, val group: Tracks.Group, val idx: Int, val bitrate: Int)

    private fun videoOptions(): List<QOpt> {
        val out = ArrayList<QOpt>()
        val groups = player?.currentTracks?.groups ?: return out
        for (g in groups) {
            if (g.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                if (f.height > 0) out.add(QOpt(f.height, g, i, f.bitrate))
            }
        }
        return out
    }

    private fun qLabel(h: Int) = when {
        h >= 4320 -> "8K (${h}p)"
        h >= 2160 -> "4K (${h}p)"
        h >= 1440 -> "2K (${h}p)"
        else -> "${h}p"
    }

    private fun showQualityMenu(v: View) {
        val p = player ?: return
        val byHeight = videoOptions().groupBy { it.height }.toSortedMap(compareByDescending { it })
        if (byHeight.size <= 1) { toast("This video has only one quality"); return }
        val pm = PopupMenu(act, v)
        val actions = HashMap<Int, () -> Unit>()
        var id = 0
        fun add(title: String, a: () -> Unit) { id++; pm.menu.add(0, id, id, title); actions[id] = a }
        add((if (!manualQuality) "\u2713 " else "") + "Auto (best for your connection)") { setQuality(null) }
        for ((h, list) in byHeight) {
            val best = list.maxByOrNull { it.bitrate } ?: continue
            add((if (manualQuality && selectedH == h) "\u2713 " else "") + qLabel(h)) { setQuality(best) }
        }
        pm.setOnMenuItemClickListener { actions[it.itemId]?.invoke(); true }
        pm.show()
    }

    private fun setQuality(o: QOpt?) {
        val p = player ?: return
        val b = p.trackSelectionParameters.buildUpon()
        if (o == null) { manualQuality = false; selectedH = 0; b.clearOverridesOfType(C.TRACK_TYPE_VIDEO) }
        else { manualQuality = true; selectedH = o.height; b.setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, listOf(o.idx))) }
        p.trackSelectionParameters = b.build()
        updateQualityChip()
    }

    private fun updateQualityChip() {
        if (!::qualityChip.isInitialized) return
        val cur = player?.videoFormat?.height?.takeIf { it > 0 }
        qualityChip.text = when {
            manualQuality -> "${selectedH}p"
            cur != null -> "Auto ${cur}p"
            else -> "Auto"
        }
    }

    private fun showAudioMenu(v: View) {
        val p = player ?: return
        val pm = PopupMenu(act, v)
        val acts = ArrayList<() -> Unit>()
        p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }.forEach { g ->
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val lang = f.language?.takeIf { it != "und" }?.let { java.util.Locale(it).displayLanguage }
                val label = (f.label ?: lang ?: "Track ${acts.size + 1}") + if (g.isTrackSelected(i)) "  \u2713" else ""
                pm.menu.add(0, acts.size, acts.size, label)
                acts.add { p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build() }
            }
        }
        if (acts.size < 2) { toast("No other audio track"); return }
        pm.setOnMenuItemClickListener { acts[it.itemId](); true }
        pm.show()
    }

    /** Saves the video that is playing with Media Download (Movies > PJ Browser). */
    private fun download() {
        val old = DownloadEngine.taskFor(url)
        when {
            old?.state == DlState.DONE -> Toast.makeText(act, "Already downloaded", Toast.LENGTH_SHORT).show()
            old != null && (old.state == DlState.RUNNING || old.state == DlState.QUEUED) ->
                Toast.makeText(act, "Already downloading - see Downloads", Toast.LENGTH_SHORT).show()
            else -> {
                DownloadEngine.enqueue(
                    url, tab.title.ifBlank { null }, MediaKind.VIDEO,
                    referer ?: tab.url, tab.webView.settings.userAgentString,
                    try { CookieManager.getInstance().getCookie(url) } catch (_: Exception) { null }
                )
                Toast.makeText(act, "Download started - see Downloads", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ------------------------------------------------------------------ position / mini window

    /** Puts the player exactly over the page's video (pixels, relative to the root layout). [clip] = the visible web area. */
    fun place(x: Float, y: Float, w: Float, h: Float, clipTop: Float, clipBottom: Float) {
        if (released || w < 40 || h < 40) return
        val visible = (minOf(y + h, clipBottom) - maxOf(y, clipTop)) / h
        if (mini) {
            // the page scrolled back to the video: the mini window goes home on its own (unless the user asked for it)
            if (!userMini && visible >= 0.6f) setMini(false) else return
        } else if (visible < 0.6f && autoMiniAllowed && Prefs.inPageMini) {
            // scrolled away: keep watching in a floating window instead of only hearing the sound
            setMini(true)
            return
        }
        if (visible >= 0.6f) autoMiniAllowed = true
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        lp.width = w.toInt(); lp.height = h.toInt(); lp.leftMargin = x.toInt(); lp.topMargin = y.toInt()
        frame.layoutParams = lp
        // mostly scrolled out of view (mini window off): keep playing the sound but do not draw over the toolbar
        frame.visibility = if (visible >= 0.6f) View.VISIBLE else View.INVISIBLE
    }

    private fun setMini(on: Boolean) {
        if (released || mini == on) return
        mini = on
        if (on) {
            val lp = frame.layoutParams as FrameLayout.LayoutParams
            val w = minOf(px(230), (root.width * 0.62f).toInt())
            val h = (w * 9f / 16f).toInt()
            lp.width = w; lp.height = h
            lp.leftMargin = (root.width - w - px(10)).coerceAtLeast(0)
            lp.topMargin = (root.height - h - px(120)).coerceAtLeast(0)
            frame.layoutParams = lp
            view.useController = false
            view.hideController()
            top.visibility = View.GONE
            fx.visibility = View.GONE
            miniDrag.visibility = View.VISIBLE
            miniBar.visibility = View.VISIBLE
            miniPlay.setImageResource(if (player?.isPlaying == true) R.drawable.ic_pause else R.drawable.ic_play)
            frame.elevation = px(10).toFloat()
            frame.visibility = View.VISIBLE
        } else {
            view.useController = true
            miniDrag.visibility = View.GONE
            miniBar.visibility = View.GONE
            frame.elevation = 0f
            frame.visibility = View.INVISIBLE // the next position report from the page puts it back over the video
        }
    }

    fun hideForMove() {
        if (!released && !mini) frame.visibility = View.INVISIBLE
    }

    fun position(): Long = player?.currentPosition ?: 0L

    /** [restoreWeb] = give the video back to the page (its player is shown again, paused). */
    fun close(restoreWeb: Boolean) {
        if (released) return
        released = true
        try {
            player?.let { p ->
                val dur = p.duration
                if (Prefs.resume && dur > 60_000) ResumeStore.set(url, p.currentPosition, dur, tab.title)
            }
        } catch (_: Exception) {}
        try { fx.removeCallbacks(hideFx); view.player = null; player?.release() } catch (_: Exception) {}
        player = null
        root.removeView(frame)
        onClosed(restoreWeb)
    }
}
