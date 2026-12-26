package com.pj.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.media.AudioManager
import android.os.Process
import android.provider.Settings
import android.net.TrafficStats
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * PJ Player drawn right on top of the website's own video (the page's player is paused and hidden by the page script).
 *
 * Three looks, one player:
 *  - in the page (small): play in the middle, ... menu, seek bar, floating window / download / full screen buttons
 *  - full screen, landscape: back + title + clock, lock, rocket with live network speed, 1.0X / floating window / download / rotate
 *  - full screen, portrait (vertical videos): same, with floating window + download stacked at the right
 * plus the floating mini window (play / pause, back to the page, close) that appears when the page is scrolled away.
 */
@OptIn(UnstableApi::class)
class InPagePlayer(
    private val act: Activity,
    private val root: ViewGroup,
    val tab: Tab,
    private val url: String,
    startMs: Long,
    private val referer: String?,
    /** restoreWeb = show the site's own player again; byUser = the user closed it (do not put it back automatically) */
    private val onClosed: (restoreWeb: Boolean, byUser: Boolean) -> Unit,
    /** "Open in full player" (the separate PlayerActivity with every extra) */
    private val onFullscreen: (positionMs: Long) -> Unit,
    /** true = this player went full screen (system bars should hide), false = it came back into the page */
    private val onFullChanged: (Boolean) -> Unit,
    /** asks the page where its video is now (reveal = scroll the page so that the video is on screen) */
    private val onNeedRect: (reveal: Boolean) -> Unit,
    /** false = the website's video was paused when PJ Player took over (it waits for a tap on play) */
    private val autoPlay: Boolean = true
) {
    private val dp = act.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private val accent = 0xFFFFA03A.toInt()

    private val frame = FrameLayout(act).apply { setBackgroundColor(Color.BLACK) }
    private val view = PlayerView(act)
    private var player: ExoPlayer? = null
    private var released = false

    // controls
    private val controls = FrameLayout(act)
    private lateinit var topBar: LinearLayout
    private lateinit var btnBack: ImageButton
    private lateinit var titleView: TextView
    private lateinit var clockView: TextView
    private lateinit var btnMore: ImageButton
    private lateinit var btnBoost: ImageButton
    private lateinit var btnLock: ImageButton
    private lateinit var boostBox: LinearLayout
    private lateinit var netText: TextView
    private lateinit var btnPlay: ImageButton
    private lateinit var seek: SeekBar
    private lateinit var tCur: TextView
    private lateinit var tDur: TextView
    private lateinit var sideCol: LinearLayout
    private lateinit var bottomRow: LinearLayout
    private lateinit var btnSpeed: TextView
    private lateinit var btnMini: ImageButton
    private lateinit var btnDl: ImageButton
    private lateinit var btnFs: ImageButton
    private lateinit var bottomBox: LinearLayout
    private lateinit var fx: TextView

    // floating mini window
    private lateinit var miniBar: LinearLayout
    private lateinit var miniPlay: ImageButton
    private lateinit var miniDrag: View

    private var speed = Prefs.defaultSpeed
    private var held = false
    private var manualQuality = false
    private var selectedH = 0
    private var dragging = false
    private var locked = false
    private var lastRx = -1L

    /** true while the player floats as a small window; [userMini] = the user asked for it (stays until "back to the page"). */
    private var mini = false
    private var userMini = false
    private var autoMiniAllowed = true

    /** true while the player covers the whole screen */
    var isFull = false
        private set
    private var fullLandscape = true
    private var lastRect: FloatArray? = null
    private var savedRect: FloatArray? = null
    private var savedLp: FrameLayout.LayoutParams? = null

    // swipe gestures: 1 = brightness (left half), 2 = volume (right half), 3 = seek (sideways)
    private var gMode = 0
    private var gStart = 0f
    private var gSeek = -1L
    private val startBrightness = act.window.attributes.screenBrightness

    private fun currentBrightness(): Float {
        val b = act.window.attributes.screenBrightness
        if (b >= 0f) return b
        return try { Settings.System.getInt(act.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f } catch (_: Exception) { 0.5f }
    }

    private val hideControls = Runnable { hideNow() }

    private val hideFx = Runnable { fx.visibility = View.GONE }
    private val clockFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    private var saveTick = 0

    /** Remember playback position: written every ~5 s while playing, so nothing is lost when the app is closed or killed. */
    private fun saveProgress() {
        val p = player ?: return
        if (!Prefs.resume || tab.incognito) return
        val dur = p.duration
        if (dur > 60_000) ResumeStore.set(url, p.currentPosition, dur, tab.title)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            val p = player
            if (p != null) {
                if (p.isPlaying && ++saveTick % 10 == 0) saveProgress()
                val dur = durationMs()
                if (!dragging && controls.visibility == View.VISIBLE) {
                    tCur.text = fmtTime(p.currentPosition)
                    tDur.text = fmtTime(dur)
                    seek.progress = if (dur > 0) (p.currentPosition * 1000 / dur).toInt() else 0
                    seek.secondaryProgress = if (dur > 0) (p.bufferedPosition * 1000 / dur).toInt() else 0
                    if (isFull) {
                        val bat = try { (act.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) } catch (_: Exception) { -1 }
                        clockView.text = (if (bat in 0..100) "$bat%   " else "") + clockFmt.format(Date())
                        netText.text = netSpeed()
                    }
                }
            }
            frame.postDelayed(this, 500)
        }
    }

    private val rootLayout = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or2, ob ->
        if (r - l != or2 - ol || b - t != ob - ot) clampMini()
    }

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            Toast.makeText(act, "Couldn't play it here - using the page's own player", Toast.LENGTH_SHORT).show()
            close(true)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            refreshPlayIcons()
            if (isPlaying) scheduleHide() else { frame.removeCallbacks(hideControls); if (!locked && !mini) showControls(false) }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) { showControls(false); refreshPlayIcons() }
        }

        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) { updateQualityChip() }
        override fun onTracksChanged(tracks: Tracks) = updateQualityChip()
    }

    private lateinit var sourceFactory: DefaultMediaSourceFactory
    private lateinit var mediaItem: MediaItem

    /** Rocket = Boost: the player reads far ahead (up to 5 minutes) so a weak or bursty connection does not stall the video. */
    private var boost = false

    private fun buildPlayer(boostOn: Boolean): ExoPlayer {
        val lc = DefaultLoadControl.Builder()
            .setBufferDurationsMs(if (boostOn) 50_000 else 15_000, if (boostOn) 300_000 else 45_000, if (boostOn) 2_500 else 1_500, if (boostOn) 5_000 else 3_500)
            .setPrioritizeTimeOverSizeThresholds(true)
            .apply { if (boostOn) setTargetBufferBytes(256 * 1024 * 1024) }
            .build()
        return ExoPlayer.Builder(act)
            .setMediaSourceFactory(sourceFactory)
            .setLoadControl(lc)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build().also { p ->
                p.addListener(playerListener)
                // never drop the resolution on its own: always the best picture the video has, until the user picks a lower one
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setForceHighestSupportedBitrate(true)
                    .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                    .setMaxVideoBitrate(Int.MAX_VALUE)
                    .clearViewportSizeConstraints()
                    .build()
            }
    }

    private fun toggleBoost() {
        val old = player ?: return
        boost = !boost
        val pos = old.currentPosition
        val play = old.playWhenReady
        val params = old.trackSelectionParameters
        old.removeListener(playerListener)
        val np = buildPlayer(boost)
        np.trackSelectionParameters = params
        np.setMediaItem(mediaItem, pos)
        np.prepare()
        np.playWhenReady = play
        np.playbackParameters = PlaybackParameters(speed)
        player = np
        view.player = np
        old.release()
        btnBoost.imageTintList = ColorStateList.valueOf(if (boost) accent else Color.WHITE)
        bubble(if (boost) "Boost ON - buffering far ahead  (${netSpeed()})" else "Boost off", 1600)
    }

    init {
        val headers = HashMap<String, String>()
        if (!referer.isNullOrEmpty() && referer.startsWith("http")) {
            headers["Referer"] = referer
            try { Uri.parse(referer).let { if (it.scheme != null && it.host != null) headers["Origin"] = it.scheme + "://" + it.authority } } catch (_: Exception) {}
        }
        try { CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it } } catch (_: Exception) {}
        val client = Http.base.newBuilder().dns(DnsManager.okDns).build()
        val ok = OkHttpDataSource.Factory(client).setDefaultRequestProperties(headers).setUserAgent(tab.webView.settings.userAgentString)
        sourceFactory = DefaultMediaSourceFactory(DefaultDataSource.Factory(act, ok))
        mediaItem = MediaItem.Builder().setUri(url).apply {
            if (url.substringBefore('?').lowercase().endsWith(".m3u8") || url.contains(".m3u8", true)) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        val p = buildPlayer(false)
        // 1. where the site's own player was (when told to), 2. where the user stopped last time (Remember playback position)
        val saved = if (startMs <= 3000 && Prefs.resume && !tab.incognito) ResumeStore.get(url) else null
        val begin = if (startMs > 3000) startMs else (saved ?: 0L)
        if (begin > 5000) p.setMediaItem(mediaItem, begin) else p.setMediaItem(mediaItem)
        if (saved != null && saved > 5000 && startMs <= 3000) frame.post { bubble("Continuing from ${fmtTime(saved)}", 2600) }
        p.prepare()
        p.playWhenReady = autoPlay
        p.playbackParameters = PlaybackParameters(speed)
        player = p

        view.player = p
        view.useController = false
        view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        frame.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // touch layer (under the controls): tap, double tap, hold
        val touch = View(act)
        frame.addView(touch, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        buildGestures(touch)
        frame.addView(controls, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        buildControls()
        buildMiniLayer()

        // follow rotation while full screen (portrait <-> landscape arrangement of the buttons)
        frame.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or2, ob ->
            if (isFull && (r - l != or2 - ol || b - t != ob - ot)) applyLayout()
        }
        root.addOnLayoutChangeListener(rootLayout)
        applyLayout()
        refreshPlayIcons()

        frame.visibility = View.INVISIBLE
        root.addView(frame, 1, FrameLayout.LayoutParams(10, 10, Gravity.TOP or Gravity.START))
        frame.post(tick)
        scheduleHide()
    }

    // ------------------------------------------------------------------ building the controls

    private fun icon(res: Int, desc: String, size: Int = 44, pad: Int = 10, onClick: (View) -> Unit): ImageButton = ImageButton(act).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        background = null
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(px(pad), px(pad), px(pad), px(pad))
        contentDescription = desc
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
        setOnClickListener { onClick(it); scheduleHide() }
    }

    private fun gradient(top: Boolean) = GradientDrawable(
        if (top) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.BOTTOM_TOP,
        intArrayOf(0xB3000000.toInt(), 0x00000000)
    )

    private fun buildControls() {
        // ---- top: [back] title ... clock [...]
        topBar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = gradient(true)
            setPadding(px(6), px(6), px(6), px(14))
        }
        btnBack = icon(R.drawable.ic_arrow_back, "Back", 44, 11) { exitFull() }
        titleView = TextView(act).apply {
            text = tab.title
            setTextColor(Color.WHITE); textSize = 17f; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(px(6), 0, px(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        clockView = TextView(act).apply { setTextColor(Color.WHITE); textSize = 14f; setPadding(px(6), 0, px(6), 0) }
        btnMore = icon(R.drawable.ic_more_vert, "More", 44, 10) { showMoreMenu(it) }
        val spacer = View(act).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        topBar.addView(btnBack); topBar.addView(titleView); topBar.addView(spacer); topBar.addView(clockView); topBar.addView(btnMore)
        controls.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // ---- left: lock
        btnLock = icon(R.drawable.ic_lock_open, "Lock controls", 48, 11) { toggleLock() }
        controls.addView(btnLock, FrameLayout.LayoutParams(px(48), px(48), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = px(14) })

        // ---- right: rocket + network speed
        boostBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        btnBoost = icon(R.drawable.ic_rocket, "Boost buffering", 48, 10) { toggleBoost() }
        boostBox.addView(btnBoost)
        netText = TextView(act).apply { setTextColor(Color.WHITE); textSize = 13f; gravity = Gravity.CENTER; text = "0 Kb/s" }
        boostBox.addView(netText)
        controls.addView(boostBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = px(12) })

        // ---- centre: big play / pause triangle
        btnPlay = icon(R.drawable.ic_play, "Play or pause", 72, 14) { togglePlay() }
        controls.addView(btnPlay, FrameLayout.LayoutParams(px(72), px(72), Gravity.CENTER))

        // ---- bottom: seek row + action row (and in portrait full screen a column above the seek bar)
        bottomBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = gradient(false)
            setPadding(px(14), px(26), px(14), px(8))
        }
        sideCol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        bottomBox.addView(sideCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val seekRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tCur = TextView(act).apply { setTextColor(Color.WHITE); textSize = 14f; text = "0:00" }
        tDur = TextView(act).apply { setTextColor(Color.WHITE); textSize = 14f; text = "0:00" }
        seek = SeekBar(act).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(0x66FFFFFF)
            secondaryProgressTintList = ColorStateList.valueOf(0x99FFFFFF.toInt())
            setPadding(px(14), 0, px(14), 0)
            layoutParams = LinearLayout.LayoutParams(0, px(34), 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) tCur.text = fmtTime(durationMs() * p / 1000L)
                }
                override fun onStartTrackingTouch(s: SeekBar) { dragging = true; frame.removeCallbacks(hideControls) }
                override fun onStopTrackingTouch(s: SeekBar) {
                    dragging = false
                    player?.seekTo(durationMs() * s.progress / 1000L)
                    scheduleHide()
                }
            })
        }
        seekRow.addView(tCur); seekRow.addView(seek); seekRow.addView(tDur)
        bottomBox.addView(seekRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        bottomRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        bottomBox.addView(bottomRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        btnSpeed = TextView(act).apply {
            text = Prefs.fmt(speed) + "X"
            setTextColor(Color.WHITE); textSize = 16f; setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(px(10), 0, px(10), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40))
            setOnClickListener { showSpeedMenu(it); scheduleHide() }
        }
        btnMini = icon(R.drawable.ic_pip, "Floating mini window", 46, 10) { goMini() }
        btnDl = icon(R.drawable.ic_download, "Download", 46, 10) { download() }
        btnFs = icon(R.drawable.ic_fullscreen, "Full screen", 46, 10) { if (isFull) rotateFull() else enterFull() }
        controls.addView(bottomBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        // small text bubble for "+10 s", speed, ...
        fx = TextView(act).apply {
            setTextColor(Color.WHITE); textSize = 15f; setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply { cornerRadius = px(18).toFloat(); setColor(0xB3000000.toInt()) }
            setPadding(px(14), px(7), px(14), px(7)); visibility = View.GONE
        }
        frame.addView(fx, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = px(70) })
    }

    /** Arranges the buttons for the current look (in the page / full landscape / full portrait). */
    private fun applyLayout() {
        val portraitFull = isFull && frame.height > frame.width
        val small = !isFull
        btnBack.visibility = if (isFull) View.VISIBLE else View.GONE
        titleView.visibility = if (isFull) View.VISIBLE else View.INVISIBLE
        clockView.visibility = if (isFull) View.VISIBLE else View.GONE
        btnLock.visibility = if (isFull) View.VISIBLE else View.GONE
        netText.visibility = if (isFull) View.VISIBLE else View.GONE
        boostBox.visibility = if (mini) View.GONE else View.VISIBLE
        // small icons while the video plays inside the page, normal size in full screen
        val bp = if (small) 46 else 64
        btnPlay.layoutParams = (btnPlay.layoutParams as FrameLayout.LayoutParams).apply { width = px(bp); height = px(bp) }
        btnPlay.setPadding(px(if (small) 9 else 13), px(if (small) 9 else 13), px(if (small) 9 else 13), px(if (small) 9 else 13))
        fun resize(b: ImageButton, size: Int, pad: Int) {
            b.layoutParams = b.layoutParams.apply { width = px(size); height = px(size) }
            b.setPadding(px(pad), px(pad), px(pad), px(pad))
        }
        val bs = if (small) 36 else 40
        val bpad = if (small) 8 else 9
        resize(btnMini, bs, bpad); resize(btnDl, bs, bpad); resize(btnFs, bs, bpad)
        resize(btnMore, if (small) 36 else 40, if (small) 8 else 9)
        resize(btnBoost, if (small) 36 else 42, if (small) 8 else 9)
        tCur.textSize = if (small) 12f else 13f
        tDur.textSize = if (small) 12f else 13f
        seek.layoutParams = seek.layoutParams.apply { height = px(if (small) 28 else 30) }
        seek.setPadding(px(if (small) 10 else 14), 0, px(if (small) 10 else 14), 0)
        topBar.setPadding(px(if (isFull && !portraitFull) 24 else 4), px(if (portraitFull) 34 else 4), px(if (isFull && !portraitFull) 24 else 4), px(if (small) 8 else 14))
        bottomBox.setPadding(px(if (isFull && !portraitFull) 28 else if (small) 8 else 14), px(if (small) 16 else 26), px(if (isFull && !portraitFull) 28 else if (small) 8 else 14), px(if (isFull) 14 else 4))
        // the buttons
        for (v in listOf<View>(btnSpeed, btnMini, btnDl, btnFs)) (v.parent as? ViewGroup)?.removeView(v)
        btnFs.setImageResource(if (isFull) R.drawable.ic_screen_rotation else R.drawable.ic_fullscreen)
        btnFs.contentDescription = if (isFull) "Rotate" else "Full screen"
        if (portraitFull) {
            sideCol.addView(btnMini); sideCol.addView(btnDl)
            bottomRow.addView(btnSpeed); bottomRow.addView(btnFs)
        } else {
            if (isFull) bottomRow.addView(btnSpeed)
            bottomRow.addView(btnMini); bottomRow.addView(btnDl); bottomRow.addView(btnFs)
        }
        sideCol.visibility = if (portraitFull) View.VISIBLE else View.GONE
        updateQualityChip()
    }

    /** Floating mini window: a drag surface and three buttons (play / pause, back to the page, close). */
    private fun buildMiniLayer() {
        miniDrag = View(act).apply { visibility = View.GONE }
        frame.addView(miniDrag, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        miniBar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; visibility = View.GONE }
        fun round(res: Int, desc: String, size: Int, onClick: () -> Unit) = ImageButton(act).apply {
            setImageResource(res); imageTintList = ColorStateList.valueOf(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(px(size / 4 + 1), px(size / 4 + 1), px(size / 4 + 1), px(size / 4 + 1))
            contentDescription = desc
            layoutParams = LinearLayout.LayoutParams(px(size), px(size)).apply { marginStart = px(5) }
            setOnClickListener { onClick() }
        }
        miniPlay = round(R.drawable.ic_pause, "Play or pause", 40) { togglePlay() }
        miniBar.addView(round(R.drawable.ic_fullscreen, "Back to where it came from", 34) { expandMini() })
        miniBar.addView(miniPlay)
        miniBar.addView(round(R.drawable.ic_close, "Close", 34) { close(true) })
        frame.addView(miniBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(6) })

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
                MotionEvent.ACTION_UP -> if (!moved) togglePlay()
            }
            true
        }
    }

    // ------------------------------------------------------------------ gestures + auto-hide

    /** Double tap = +/-10 s (middle = play / pause), touch and hold = fast speed, single tap = show / hide the controls. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun buildGestures(touch: View) {
        val gd = GestureDetector(act, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (controls.visibility == View.VISIBLE) hideNow() else showControls(true)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val p = player ?: return true
                val w = touch.width.coerceAtLeast(1)
                when {
                    e.x < w * 0.35f -> { p.seekTo((p.currentPosition - 10_000).coerceAtLeast(0)); bubble("\u25C0\u25C0  10 s") }
                    e.x > w * 0.65f -> {
                        val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                        p.seekTo((p.currentPosition + 10_000).coerceAtMost(dur)); bubble("10 s  \u25B6\u25B6")
                    }
                    else -> togglePlay()
                }
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (e1 == null || locked || mini || held) return false
                val w = touch.width.coerceAtLeast(1)
                val h = touch.height.coerceAtLeast(1)
                if (gMode == 0) {
                    val ax = abs(e2.x - e1.x); val ay = abs(e2.y - e1.y)
                    if (maxOf(ax, ay) < px(10)) return true
                    gMode = if (ax > ay) 3 else if (e1.x < w / 2f) 1 else 2
                    when (gMode) {
                        1 -> gStart = currentBrightness()
                        2 -> { val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager; gStart = am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() }
                        3 -> gStart = (player?.currentPosition ?: 0L).toFloat()
                    }
                    hideNow()
                }
                when (gMode) {
                    1 -> {
                        val b = (gStart + (e1.y - e2.y) / h * 1.15f).coerceIn(0.02f, 1f)
                        act.window.attributes = act.window.attributes.apply { screenBrightness = b }
                        bubble("Brightness  ${(b * 100).toInt()}%", 0)
                    }
                    2 -> {
                        val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val v = (gStart + (e1.y - e2.y) / h * max * 1.2f).toInt().coerceIn(0, max)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                        bubble("Volume  ${if (max > 0) v * 100 / max else 0}%", 0)
                    }
                    3 -> {
                        // every small step of the finger = 2 seconds back / forward
                        val steps = ((e2.x - e1.x) / px(14)).toInt()
                        val dur = durationMs().takeIf { it > 0 } ?: Long.MAX_VALUE
                        gSeek = (gStart.toLong() + steps * 2000L).coerceIn(0L, dur)
                        val d = (gSeek - gStart.toLong()) / 1000
                        bubble((if (d >= 0) "+${d}s" else "${d}s") + "   (" + fmtTime(gSeek) + ")", 0)
                    }
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                val p = player ?: return
                if (!locked && Prefs.holdEnabled && p.isPlaying) {
                    held = true
                    p.playbackParameters = PlaybackParameters(Prefs.holdSpeed)
                    bubble("${Prefs.fmt(Prefs.holdSpeed)}x \u25B6\u25B6", 0)
                }
            }
        })
        touch.setOnTouchListener { _, e ->
            gd.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (gMode == 3 && gSeek >= 0 && e.actionMasked == MotionEvent.ACTION_UP) player?.seekTo(gSeek)
                if (gMode != 0) fx.postDelayed(hideFx, 600)
                gMode = 0; gSeek = -1L
                if (held) { held = false; player?.playbackParameters = PlaybackParameters(speed); fx.visibility = View.GONE }
            }
            true
        }
    }

    private fun scheduleHide() {
        frame.removeCallbacks(hideControls)
        if (player?.isPlaying == true && !dragging) frame.postDelayed(hideControls, 3200)
    }

    private fun hideNow() {
        if (dragging) return
        controls.visibility = View.GONE
    }

    private fun showControls(autoHide: Boolean) {
        if (mini) return
        controls.visibility = View.VISIBLE
        applyLockState()
        if (autoHide) scheduleHide()
    }

    private fun toggleLock() {
        locked = !locked
        btnLock.setImageResource(if (locked) R.drawable.ic_lock else R.drawable.ic_lock_open)
        applyLockState()
        bubble(if (locked) "Controls locked" else "Controls unlocked")
    }

    /** While locked only the lock button stays (so nothing can be touched by accident). */
    private fun applyLockState() {
        val v = if (locked) View.GONE else View.VISIBLE
        topBar.visibility = v; boostBox.visibility = if (mini) View.GONE else v
        btnPlay.visibility = v; bottomBox.visibility = v
        btnLock.visibility = if (isFull) View.VISIBLE else View.GONE
    }

    private fun bubble(t: String, hideAfterMs: Long = 800) {
        fx.text = t
        fx.visibility = View.VISIBLE
        fx.removeCallbacks(hideFx)
        if (hideAfterMs > 0) fx.postDelayed(hideFx, hideAfterMs)
    }

    // ------------------------------------------------------------------ progress, clock, network speed

    private fun durationMs(): Long = player?.duration?.takeIf { it > 0 } ?: 0L

    private fun fmtTime(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%d:%02d", m, sec)
    }

    /** Download speed of this app in the last half second, as "Kb/s" or "Mb/s". */
    private fun netSpeed(): String {
        val rx = TrafficStats.getUidRxBytes(Process.myUid())
        if (rx == TrafficStats.UNSUPPORTED.toLong() || rx < 0) return "- Kb/s"
        val prev = lastRx
        lastRx = rx
        if (prev < 0) return "0 Kb/s"
        val kbps = (rx - prev) * 8L * 2L / 1000L // bits per second / 1000
        return if (kbps >= 1000) String.format(Locale.US, "%.1f Mb/s", kbps / 1000f) else "$kbps Kb/s"
    }

    private fun refreshPlayIcons() {
        val playing = player?.isPlaying == true
        if (::btnPlay.isInitialized) btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        if (::miniPlay.isInitialized) miniPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else { if (p.playbackState == Player.STATE_ENDED) p.seekTo(0); p.play() }
    }

    // ------------------------------------------------------------------ menus: speed / quality / audio / subtitles / download

    private fun setSpeed(s: Float) {
        speed = s
        player?.playbackParameters = PlaybackParameters(s)
        btnSpeed.text = Prefs.fmt(s) + "X"
    }

    private fun showSpeedMenu(v: View) {
        val rates = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)
        val pm = PopupMenu(act, v)
        rates.forEachIndexed { i, r -> pm.menu.add(0, i, i, (if (r == speed) "\u2713 " else "") + "${Prefs.fmt(r)}x") }
        pm.setOnMenuItemClickListener { setSpeed(rates[it.itemId]); bubble("Speed ${Prefs.fmt(rates[it.itemId])}x"); true }
        pm.show()
    }

    private fun showMoreMenu(v: View) {
        val pm = PopupMenu(act, v)
        pm.menu.add(0, 1, 1, "Quality")
        pm.menu.add(0, 2, 2, "Audio track")
        pm.menu.add(0, 3, 3, "Subtitles")
        pm.menu.add(0, 4, 4, "Playback speed")
        pm.menu.add(0, 5, 5, "Copy video link")
        pm.menu.add(0, 6, 6, "Open in full player")
        pm.menu.add(0, 7, 7, "Close PJ Player (use the site's player)")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> showQualityMenu(v)
                2 -> showTrackMenu(v, C.TRACK_TYPE_AUDIO, "No other audio track")
                3 -> showTrackMenu(v, C.TRACK_TYPE_TEXT, "This video has no subtitles")
                4 -> showSpeedMenu(v)
                5 -> {
                    (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("video", url))
                    bubble("Link copied")
                }
                6 -> { val pos = player?.currentPosition ?: 0L; exitFullQuiet(); onFullscreen(pos) }
                7 -> close(true)
            }
            true
        }
        pm.show()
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
        val byHeight = videoOptions().groupBy { it.height }.toSortedMap(compareByDescending { it })
        if (byHeight.size <= 1) { bubble("This video has only one quality"); return }
        val pm = PopupMenu(act, v)
        val actions = HashMap<Int, () -> Unit>()
        var id = 0
        fun add(title: String, a: () -> Unit) { id++; pm.menu.add(0, id, id, title); actions[id] = a }
        add((if (!manualQuality) "\u2713 " else "") + "Highest (auto)" + (player?.videoFormat?.height?.takeIf { it > 0 && !manualQuality }?.let { " (${it}p)" } ?: "")) { setQuality(null) }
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
        bubble(if (o == null) "Quality: highest" else "Quality: ${qLabel(o.height)}")
    }

    private fun updateQualityChip() { /* the quality is shown in the ... menu */ }

    private fun showTrackMenu(v: View, type: Int, none: String) {
        val p = player ?: return
        val pm = PopupMenu(act, v)
        val acts = ArrayList<() -> Unit>()
        if (type == C.TRACK_TYPE_TEXT) {
            val off = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
            pm.menu.add(0, acts.size, acts.size, (if (off) "\u2713 " else "") + "Off")
            acts.add { p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build() }
        }
        p.currentTracks.groups.filter { it.type == type && it.isSupported }.forEach { g ->
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val lang = f.language?.takeIf { it != "und" }?.let { Locale(it).displayLanguage }
                val label = (f.label ?: lang ?: "Track ${acts.size + 1}") + if (g.isTrackSelected(i)) "  \u2713" else ""
                pm.menu.add(0, acts.size, acts.size, label)
                acts.add {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                }
            }
        }
        if (acts.size < (if (type == C.TRACK_TYPE_TEXT) 2 else 2)) { bubble(none); return }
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

    // ------------------------------------------------------------------ mini window <-> page / full screen

    /** true when the mini window was opened from full screen (its expand button then goes back to full screen) */
    private var miniFromFull = false
    private var pendingMini = false
    private var miniW = 0
    private var miniH = 0

    private fun goMini() {
        userMini = true
        if (isFull) {
            // leave full screen first; the screen turns back (portrait / landscape) and only then the mini window is placed
            miniFromFull = true
            pendingMini = true
            exitFullQuiet(requestRect = false)
            frame.postDelayed({ pendingMini = false; if (!released) setMini(true) }, 450)
        } else {
            miniFromFull = false
            setMini(true)
        }
    }

    /** The mini window's expand button: back to full screen if it came from there, otherwise back into the page (scrolled to the video). */
    private fun expandMini() {
        userMini = false
        autoMiniAllowed = false
        val toFull = miniFromFull
        miniFromFull = false
        setMini(false)
        if (toFull) frame.post { enterFull() } else {
            onNeedRect(true)
            // if the page cannot tell where its video is, use the last known spot
            frame.postDelayed({
                val r = lastRect
                if (!released && !mini && !isFull && frame.visibility != View.VISIBLE && r != null) place(r[0], r[1], r[2], r[3], r[4], r[5])
            }, 900)
        }
    }

    private fun clampMini() {
        if (!mini || released || isFull) return
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        lp.width = miniW; lp.height = miniH
        lp.leftMargin = lp.leftMargin.coerceIn(0, maxOf(0, root.width - miniW))
        lp.topMargin = lp.topMargin.coerceIn(0, maxOf(0, root.height - miniH))
        frame.layoutParams = lp
    }

    // ------------------------------------------------------------------ full screen

    fun enterFull() {
        if (released || isFull) return
        if (mini) setMini(false)
        if (docked) setDocked(false)
        savedLp = FrameLayout.LayoutParams(frame.layoutParams as FrameLayout.LayoutParams)
        savedRect = lastRect
        isFull = true
        val vs = player?.videoSize
        fullLandscape = vs == null || vs.width == 0 || vs.width >= vs.height
        act.requestedOrientation = if (fullLandscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT; lp.height = ViewGroup.LayoutParams.MATCH_PARENT
        lp.leftMargin = 0; lp.topMargin = 0
        frame.layoutParams = lp
        frame.elevation = px(12).toFloat()
        frame.visibility = View.VISIBLE
        onFullChanged(true)
        applyLayout()
        showControls(true)
    }

    /** Portrait <-> landscape (the rotate button in full screen). */
    private fun rotateFull() {
        fullLandscape = !fullLandscape
        act.requestedOrientation = if (fullLandscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }

    private fun exitFullQuiet(requestRect: Boolean = true) {
        if (!isFull) return
        isFull = false
        locked = false
        btnLock.setImageResource(R.drawable.ic_lock_open)
        act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        frame.elevation = 0f
        onFullChanged(false)
        applyLayout()
        applyLockState()
        // straight back to the spot it had in the page (not the stale rectangle of the rotated screen) ...
        val r = savedRect
        if (r != null) { lastRect = r; if (!pendingMini) place(r[0], r[1], r[2], r[3], r[4], r[5]) }
        else savedLp?.let { frame.layoutParams = it; frame.visibility = View.VISIBLE }
        showControls(true)
        // ... and let the page confirm it after the screen has turned back
        if (requestRect) {
            onNeedRect(false)
            frame.postDelayed({ if (!released && !isFull) onNeedRect(false) }, 450)
        }
    }

    fun exitFull() { exitFullQuiet() }

    // ------------------------------------------------------------------ position / mini window

    /** Puts the player exactly over the page's video (pixels, relative to the root layout). [clip] = the visible web area. */
    fun place(x: Float, y: Float, w: Float, h: Float, clipTop: Float, clipBottom: Float) {
        if (released || w < 40 || h < 40) return
        if (isFull || pendingMini) return
        lastRect = floatArrayOf(x, y, w, h, clipTop, clipBottom)
        val visible = (minOf(y + h, clipBottom) - maxOf(y, clipTop)) / h
        if (mini) {
            // the page scrolled back to the video: the mini window goes home on its own (unless the user asked for it)
            if (!userMini && visible >= 0.6f) setMini(false) else return
        } else if (docked) {
            // pinned at the top while the page scrolls under it (like a frozen header row); back in place when the page returns to the video
            if (visible >= 0.6f) setDocked(false) else { dockLayout(x, w, h, clipTop); return }
        } else if (visible < 0.6f && autoMiniAllowed && Prefs.inPageMini) {
            setDocked(true)
            dockLayout(x, w, h, clipTop)
            return
        }
        if (visible >= 0.6f) autoMiniAllowed = true
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        lp.width = w.toInt(); lp.height = h.toInt(); lp.leftMargin = x.toInt(); lp.topMargin = y.toInt()
        frame.layoutParams = lp
        // mostly scrolled out of view (mini window off): keep playing the sound but do not draw over the toolbar
        frame.visibility = if (visible >= 0.6f) View.VISIBLE else View.INVISIBLE
    }

    /** true while the video is pinned at the top of the page area because the page was scrolled away from it */
    private var docked = false

    private fun setDocked(on: Boolean) {
        if (released || docked == on) return
        docked = on
        frame.elevation = if (on) px(8).toFloat() else 0f
        if (on) frame.visibility = View.VISIBLE
    }

    private fun dockLayout(x: Float, w: Float, h: Float, clipTop: Float) {
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        val dw = minOf(w.toInt(), root.width)
        lp.width = dw
        lp.height = minOf(h.toInt(), (root.height * 0.36f).toInt()).coerceAtLeast(px(120))
        lp.leftMargin = x.toInt().coerceIn(0, maxOf(0, root.width - dw))
        lp.topMargin = clipTop.toInt()
        frame.layoutParams = lp
        frame.visibility = View.VISIBLE
    }

    private fun setMini(on: Boolean) {
        if (released || mini == on) return
        mini = on
        if (on) {
            docked = false
            val lp = frame.layoutParams as FrameLayout.LayoutParams
            val vs = player?.videoSize
            val ratio = if (vs != null && vs.width > 0 && vs.height > 0) (vs.width.toFloat() / vs.height).coerceIn(0.5f, 2.4f) else 16f / 9f
            var w: Int; var h: Int
            if (ratio >= 1f) { w = minOf(px(230), (root.width * 0.62f).toInt()); h = (w / ratio).toInt() }
            else { h = minOf(px(220), (root.height * 0.38f).toInt()); w = (h * ratio).toInt() }
            if (w < px(140)) { w = px(140); h = (w / ratio).toInt() }
            miniW = w; miniH = h
            lp.width = w; lp.height = h
            lp.leftMargin = (root.width - w - px(10)).coerceAtLeast(0)
            lp.topMargin = (root.height - h - px(120)).coerceAtLeast(0)
            frame.layoutParams = lp
            controls.visibility = View.GONE
            fx.visibility = View.GONE
            miniDrag.visibility = View.VISIBLE
            miniBar.visibility = View.VISIBLE
            refreshPlayIcons()
            frame.elevation = px(10).toFloat()
            frame.visibility = View.VISIBLE
        } else {
            miniDrag.visibility = View.GONE
            miniBar.visibility = View.GONE
            frame.elevation = 0f
            frame.visibility = View.INVISIBLE // the next position report from the page puts it back over the video
            controls.visibility = View.VISIBLE
            applyLockState()
            scheduleHide()
        }
        applyLayout()
    }

    fun hideForMove() {
        if (!released && !mini && !isFull && !docked) frame.visibility = View.INVISIBLE
    }

    fun position(): Long = player?.currentPosition ?: 0L

    /** The app went to the background / the screen turned off: stop the picture (sound only continues with Background play). */
    fun onHostPause() {
        saveProgress()
        if (!Prefs.bgPlay) player?.pause()
    }

    /** [restoreWeb] = give the video back to the page (its player is shown again, paused). */
    fun close(restoreWeb: Boolean, byUser: Boolean = true) {
        if (released) return
        if (isFull) exitFullQuiet()
        released = true
        try { act.window.attributes = act.window.attributes.apply { screenBrightness = startBrightness } } catch (_: Exception) {}
        try {
            player?.let { p ->
                val dur = p.duration
                if (Prefs.resume && !tab.incognito && dur > 60_000) ResumeStore.set(url, p.currentPosition, dur, tab.title)
            }
        } catch (_: Exception) {}
        try { frame.removeCallbacks(tick); frame.removeCallbacks(hideControls); fx.removeCallbacks(hideFx); view.player = null; player?.release() } catch (_: Exception) {}
        player = null
        try { root.removeOnLayoutChangeListener(rootLayout) } catch (_: Exception) {}
        root.removeView(frame)
        onClosed(restoreWeb, byUser)
    }
}
