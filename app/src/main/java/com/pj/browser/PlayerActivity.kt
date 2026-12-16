package com.pj.browser

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import com.google.android.material.snackbar.Snackbar
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Tracks
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.load
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Built-in player (MX-Player style): full screen, double-tap +/-10 s, swipe for seek / brightness /
 * volume, pinch to zoom, hold for fast speed, speed menu, subtitles (embedded + file), audio tracks,
 * screen size modes, rotation, controls lock, repeat, picture-in-picture, resume position.
 */
class PlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private val dubTap = DubTap()
    private var dubber: Dubber? = null
    private lateinit var btnDub: ImageButton
    private val handler = Handler(Looper.getMainLooper())

    private var speed = 1f
    private var held = false
    private var prevSpeed = 1f
    private var locked = false
    private var controlsOn = true
    private var resizeIdx = 0
    private var rotMode = 0
    private var userRotated = false
    private var retries = 0
    private var typeTries = 0
    private lateinit var qualityChip: TextView
    private var manualQuality = false
    private var selectedH = 0
    private var renderHeight: Int? = null
    private var pipOnStart = false
    private var musicVisual: MusicVisualizerView? = null
    private var srcUri: String = ""
    private var errorBox: View? = null
    private var errorText: TextView? = null
    private var repeatOne = false
    private var seeking = false
    private var inPip = false
    private var tickCount = 0

    private var resumeKey: String? = null
    private var resumeTitle = ""
    private var currentUri = ""

    // gesture state
    private var scrollMode = 0 // 0 none, 1 seek, 2 brightness, 3 volume
    private var seekBase = 0L
    private var seekTarget = -1L
    private var brightness = -1f
    private var volF = 0f
    private var pinch = 1f
    private var downX = 0f
    private var downY = 0f

    private lateinit var playerView: PlayerView
    private lateinit var controlsRoot: View
    private lateinit var touchLayer: View
    private lateinit var feedback: TextView
    private lateinit var holdBadge: TextView
    private lateinit var btnPlay: ImageButton
    private lateinit var btnRepeat: ImageButton
    private lateinit var btnUnlock: ImageButton
    private lateinit var seek: SeekBar
    private lateinit var tvPos: TextView
    private lateinit var tvDur: TextView
    private lateinit var speedChip: TextView
    private lateinit var audio: AudioManager

    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_FILL, AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    )
    private val resizeNames = arrayOf("Fit to screen", "Stretch", "Zoom / crop")

    /** Play / pause button shown inside the floating (picture-in-picture) window. */
    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_PIP_TOGGLE) togglePlay()
        }
    }

    private val subPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addSubtitle(uri)
    }

    private val hideControls = Runnable { if (player?.isPlaying == true && !seeking) setControls(false) }
    private val hideFx = Runnable { feedback.visibility = View.GONE }
    private val holdRunnable = Runnable {
        val p = player ?: return@Runnable
        if (!locked && Prefs.holdEnabled && p.isPlaying && scrollMode == 0) {
            held = true
            prevSpeed = speed
            p.playbackParameters = PlaybackParameters(Prefs.holdSpeed)
            holdBadge.text = "${Prefs.fmt(Prefs.holdSpeed)}x \u25B6\u25B6"
            holdBadge.visibility = View.VISIBLE
        }
    }
    private val ticker = object : Runnable {
        override fun run() {
            updateProgress()
            if (++tickCount % 10 == 0) saveProgress()
            handler.postDelayed(this, 500)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        Anim.pressAll(findViewById(android.R.id.content))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ContextCompat.registerReceiver(this, pipReceiver, IntentFilter(ACTION_PIP_TOGGLE), ContextCompat.RECEIVER_NOT_EXPORTED)
        setupFullscreen()
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        val uri = intent.getStringExtra("uri") ?: intent.dataString ?: run { finish(); return }
        srcUri = uri
        val kind = intent.getStringExtra("kind") ?: "VIDEO"
        currentUri = uri
        resumeKey = uri
        resumeTitle = intent.getStringExtra("title") ?: Naming.fromUrl(uri)

        playerView = findViewById(R.id.playerView)
        controlsRoot = findViewById(R.id.controlsRoot)
        touchLayer = findViewById(R.id.touchLayer)
        feedback = findViewById(R.id.feedback)
        holdBadge = findViewById(R.id.holdBadge)
        btnPlay = findViewById(R.id.btnPlay)
        btnRepeat = findViewById(R.id.btnRepeat)
        btnUnlock = findViewById(R.id.btnUnlock)
        seek = findViewById(R.id.seek)
        tvPos = findViewById(R.id.tvPos)
        tvDur = findViewById(R.id.tvDur)
        speedChip = findViewById(R.id.speedChip)
        findViewById<TextView>(R.id.title).text = resumeTitle
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        if (kind == MediaKind.IMAGE.name) {
            playerView.visibility = View.GONE
            controlsRoot.visibility = View.GONE
            touchLayer.visibility = View.GONE
            findViewById<ImageView>(R.id.imageView).apply { visibility = View.VISIBLE; load(uri) }
            return
        }
        musicVisual = findViewById<MusicVisualizerView>(R.id.musicVisual).also {
            it.levelSource = { dubTap.level }
            it.playingSource = { player?.isPlaying == true }
        }
        pipOnStart = intent.getBooleanExtra("pip", false)
        typeTries = if (looksHls(uri)) 1 else 0
        if (kind == MediaKind.AUDIO.name) musicVisual?.visibility = View.VISIBLE

        // ---- ExoPlayer
        val headers = HashMap<String, String>()
        intent.getStringExtra("referer")?.let {
            if (it.startsWith("http")) {
                headers["Referer"] = it
                // many video servers also check that the request "comes from" the page's origin
                try { Uri.parse(it).let { u -> if (u.scheme != null && u.host != null) headers["Origin"] = u.scheme + "://" + u.authority } } catch (_: Exception) {}
            }
        }
        intent.getStringExtra("cookie")?.let { if (it.isNotBlank()) headers["Cookie"] = it }
        // Fast, steady network stack: OkHttp (HTTP/2, shared connections, the app's DNS), a disk cache for plain files and
        // a bigger, more careful buffer so playback does not stall.
        val client = Http.base.newBuilder()
            .dns(DnsManager.okDns)
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)      // http -> https redirects are common on video hosts
            .build()
        val ok = OkHttpDataSource.Factory(client)
            .setDefaultRequestProperties(headers)
            .apply { intent.getStringExtra("ua")?.let { setUserAgent(it) } }
        val upstream: DataSource.Factory = DefaultDataSource.Factory(this, ok)
        val cache = if (uri.startsWith("http") && mimeFor(uri) == null) PlayerCache.get(this) else null // never cache live playlists
        val dataSource: DataSource.Factory = if (cache != null)
            CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        else upstream
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(25_000, 60_000, 1_500, 4_000)   // start quickly, keep up to a minute buffered, resume after 4 s
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(20_000, true)
            .build()
        val selector = DefaultTrackSelector(this, AdaptiveTrackSelection.Factory(15_000, 10_000, 25_000, 0.7f)) // switch down early, up carefully
        val factory = DefaultMediaSourceFactory(dataSource)
        val p = ExoPlayer.Builder(this)
            .setRenderersFactory(DubRenderersFactory(this, dubTap))
            .setMediaSourceFactory(factory)
            .setLoadControl(loadControl)
            .setTrackSelector(selector)
            .setBandwidthMeter(DefaultBandwidthMeter.getSingletonInstance(this))
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player = p
        playerView.player = p
        playerView.useController = false

        val start = intent.getLongExtra("start", -1L)
        val saved = if (start >= 0) start else if (Prefs.resume) ResumeStore.get(uri) else null
        // already downloaded with Media Download? then play that copy (always works, no streaming restrictions)
        val localCopy = DownloadEngine.taskFor(uri)?.takeIf { it.state == DlState.DONE && !it.savedUri.isNullOrEmpty() && readable(it.savedUri!!) }
        val playUri = localCopy?.savedUri ?: uri
        if (localCopy != null) Toast.makeText(this, "Playing your downloaded copy", Toast.LENGTH_SHORT).show()
        if (saved != null && saved > 5_000) {
            p.setMediaItem(buildItem(playUri, null), saved)
            // the video does not start at 0:00 on purpose (page position / last watched spot) - one tap to start over
            Snackbar.make(findViewById(android.R.id.content), "Continuing from ${ResumeStore.fmt(saved)}", 7000)
                .setAction("Start over") { player?.seekTo(0); ResumeStore.clear(uri) }
                .show()
        } else {
            p.setMediaItem(buildItem(playUri, null))
        }
        errorBox = findViewById(R.id.errorBox)
        errorText = findViewById(R.id.errorText)
        findViewById<View>(R.id.errorRetry).setOnClickListener { retryNow() }
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) dubber?.flush()
                btnPlay.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
                updatePipActions()
                if (isPlaying) scheduleHide() else { handler.removeCallbacks(hideControls); if (!locked) setControls(true) }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) dubber?.flush()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { ResumeStore.clear(uri); if (!locked) setControls(true) }
                if (state == Player.STATE_READY) {
                    retries = 0
                    errorBox?.visibility = View.GONE
                    if (pipOnStart) { pipOnStart = false; enterPip() }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                updateQualityChip()
                // sound only (music, podcasts, radio): show the animated music visual instead of a black screen
                val audioOnly = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
                musicVisual?.let { if (audioOnly) it.visibility = View.VISIBLE else if (kind != MediaKind.AUDIO.name) it.visibility = View.GONE }
            }

            override fun onPlayerError(error: PlaybackException) = handleError(error)

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                updateQualityChip()
                if (renderHeight != null) setRender(renderHeight)   // keep the chosen render size when the picture size changes
                if (!userRotated && videoSize.width > 0 && videoSize.height > 0) {
                    requestedOrientation = if (videoSize.width >= videoSize.height)
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                }
            }
        })
        p.prepare()
        p.playWhenReady = true
        setSpeed(Prefs.defaultSpeed)

        setupControls()
        setupGestures()
        handler.post(ticker)
        scheduleHide()
    }

    // ------------------------------------------------------------------ full screen

    private fun setupFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.also {
                it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // ------------------------------------------------------------------ controls

    private fun setupControls() {
        btnDub = findViewById(R.id.btnDub)
        btnDub.setOnClickListener { onDubClick(it); scheduleHide() }
        btnPlay.setOnClickListener { togglePlay() }
        findViewById<View>(R.id.btnRew).setOnClickListener { skip(-10_000) }
        findViewById<View>(R.id.btnFwd).setOnClickListener { skip(10_000) }
        findViewById<View>(R.id.btnSubs).setOnClickListener { showTrackDialog(C.TRACK_TYPE_TEXT, "Subtitles") }
        findViewById<View>(R.id.btnAudio).setOnClickListener { showTrackDialog(C.TRACK_TYPE_AUDIO, "Audio track") }
        findViewById<View>(R.id.btnLock).setOnClickListener { setLocked(true) }
        btnUnlock.setOnClickListener { setLocked(false) }
        btnRepeat.setOnClickListener {
            repeatOne = !repeatOne
            player?.repeatMode = if (repeatOne) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            btnRepeat.imageTintList = android.content.res.ColorStateList.valueOf(
                if (repeatOne) getColor(R.color.pj_blue) else android.graphics.Color.WHITE
            )
            fx(if (repeatOne) "Repeat: this video" else "Repeat: off")
            scheduleHide()
        }
        findViewById<View>(R.id.btnAspect).setOnClickListener { setResize((resizeIdx + 1) % resizeModes.size); scheduleHide() }
        findViewById<View>(R.id.btnRotate).setOnClickListener { cycleRotation(); scheduleHide() }
        val pip = findViewById<View>(R.id.btnPip)
        if (Build.VERSION.SDK_INT < 26 || !packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            pip.visibility = View.GONE
        } else {
            pip.setOnClickListener { enterPip() }
        }

        val dl = findViewById<ImageButton>(R.id.btnDownload)
        if (!srcUri.startsWith("http", ignoreCase = true) || intent.getStringExtra("kind") == MediaKind.IMAGE.name) dl.visibility = View.GONE
        else dl.setOnClickListener { downloadCurrent(); scheduleHide() }

        qualityChip = findViewById(R.id.qualityChip)
        qualityChip.setOnClickListener { v -> showQualityMenu(v); scheduleHide() }

        speedChip.setOnClickListener { v ->
            val rates = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)
            val pm = PopupMenu(this, v)
            rates.forEachIndexed { i, r -> pm.menu.add(0, i, i, "${Prefs.fmt(r)}x") }
            pm.setOnMenuItemClickListener { setSpeed(rates[it.itemId]); fx("Speed ${Prefs.fmt(rates[it.itemId])}x"); true }
            pm.show()
        }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) tvPos.text = ResumeStore.fmt(progress * 1000L)
            }

            override fun onStartTrackingTouch(s: SeekBar) {
                seeking = true
                handler.removeCallbacks(hideControls)
            }

            override fun onStopTrackingTouch(s: SeekBar) {
                player?.seekTo(s.progress * 1000L)
                seeking = false
                scheduleHide()
            }
        })
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else {
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
            p.play()
        }
    }

    private fun skip(ms: Long) {
        val p = player ?: return
        val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        p.seekTo((p.currentPosition + ms).coerceIn(0L, dur))
        fx(if (ms < 0) "\u25C0\u25C0  ${-ms / 1000} s" else "${ms / 1000} s  \u25B6\u25B6")
        updateProgress()
    }

    private fun setSpeed(s: Float) {
        speed = s
        player?.playbackParameters = PlaybackParameters(s)
        speedChip.text = "${Prefs.fmt(s)}x"
    }

    private fun setResize(i: Int) {
        resizeIdx = i
        playerView.resizeMode = resizeModes[i]
        fx(resizeNames[i])
    }

    private fun cycleRotation() {
        userRotated = true
        rotMode = (rotMode + 1) % 3
        when (rotMode) {
            0 -> { requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR; fx("Auto-rotate") }
            1 -> { requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE; fx("Landscape") }
            else -> { requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT; fx("Portrait") }
        }
    }

    private fun setLocked(on: Boolean) {
        locked = on
        handler.removeCallbacks(hideControls)
        if (on) {
            setControls(false)
            btnUnlock.visibility = View.VISIBLE
            handler.postDelayed({ if (locked) btnUnlock.visibility = View.GONE }, 2500)
            fx("Controls locked")
        } else {
            btnUnlock.visibility = View.GONE
            setControls(true)
            scheduleHide()
        }
    }

    private fun setControls(on: Boolean) {
        controlsOn = on
        val show = on && !locked && !inPip
        controlsRoot.animate().cancel()
        if (show) {
            if (controlsRoot.visibility != View.VISIBLE) { controlsRoot.alpha = 0f; controlsRoot.visibility = View.VISIBLE }
            controlsRoot.animate().alpha(1f).setDuration(180).start()
        } else if (inPip || controlsRoot.visibility != View.VISIBLE) {
            controlsRoot.alpha = 1f
            controlsRoot.visibility = View.GONE
        } else {
            controlsRoot.animate().alpha(0f).setDuration(160).withEndAction { controlsRoot.visibility = View.GONE; controlsRoot.alpha = 1f }.start()
        }
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideControls)
        handler.postDelayed(hideControls, 3500)
    }

    private fun updateProgress() {
        val p = player ?: return
        val dur = p.duration
        val live = p.isCurrentMediaItemLive
        if (dur > 0 && !seeking) {
            seek.max = (dur / 1000).toInt()
            seek.progress = (p.currentPosition / 1000).toInt()
            seek.secondaryProgress = (p.bufferedPosition / 1000).toInt()
            tvPos.text = ResumeStore.fmt(p.currentPosition)
            if (live) {
                // behind the live edge? show how far, tap to jump to live
                val behind = p.currentLiveOffset
                val atEdge = behind != C.TIME_UNSET && behind < 8_000
                tvDur.text = if (atEdge) "\u25CF LIVE" else "LIVE \u2022 -" + ResumeStore.fmt(if (behind == C.TIME_UNSET) 0 else behind)
                tvDur.setTextColor(if (atEdge) 0xFFFF4D4D.toInt() else 0xFFFFFFFF.toInt())
                tvDur.setOnClickListener { p.seekToDefaultPosition(); p.play() }
            } else {
                tvDur.text = ResumeStore.fmt(dur)
                tvDur.setTextColor(0xFFFFFFFF.toInt())
                tvDur.setOnClickListener(null)
                tvDur.isClickable = false
            }
        } else if (live && !seeking) {
            tvPos.text = "LIVE"
            tvDur.text = ""
        }
    }

    // ------------------------------------------------------------------ video quality (240p ... 1080p, 4K when the video has it)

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
        val pm = PopupMenu(this, v)
        val actions = HashMap<Int, () -> Unit>()
        var id = 0
        fun add(title: String, act: () -> Unit) { id++; pm.menu.add(0, id, id, title); actions[id] = act }
        val tick = "\u2713 "
        add((if (!manualQuality && renderHeight == null) tick else "") + "Auto (best for your connection)") { setQuality(null) }
        for ((h, list) in byHeight) {
            val best = list.maxByOrNull { it.bitrate } ?: continue
            add((if (manualQuality && selectedH == h && renderHeight == null) tick else "") + qLabel(h)) { setQuality(best) }
        }
        if (byHeight.size <= 1) {
            // one fixed resolution: choose how large the picture is drawn (smaller = lighter on the phone, larger = upscaled)
            val src = p.videoFormat?.height?.takeIf { it > 0 } ?: byHeight.keys.firstOrNull() ?: 0
            for (h in listOf(2160, 1440, 1080, 720, 480, 360, 240)) {
                if (h == src || h > maxOf(1080, src)) continue
                add((if (renderHeight == h) tick else "") + qLabel(h) + (if (h < src) "  (downscale)" else "  (upscale)")) { setRender(h) }
            }
            if (renderHeight != null) add("Original size") { setRender(null) }
        }
        pm.setOnMenuItemClickListener { actions[it.itemId]?.invoke(); true }
        pm.show()
    }

    private fun setQuality(o: QOpt?) {
        val p = player ?: return
        setRender(null)
        val b = p.trackSelectionParameters.buildUpon()
        if (o == null) {
            manualQuality = false
            selectedH = 0
            b.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        } else {
            manualQuality = true
            selectedH = o.height
            b.setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, listOf(o.idx)))
        }
        p.trackSelectionParameters = b.build()
        updateQualityChip()
    }

    /** Draws the picture at the given height (null = original): the screen compositor scales it. */
    private fun setRender(h: Int?) {
        renderHeight = h
        val sv = playerView.videoSurfaceView as? android.view.SurfaceView
        if (sv != null) {
            val vs = player?.videoSize
            if (h == null || vs == null || vs.width <= 0 || vs.height <= 0) {
                sv.holder.setSizeFromLayout()
            } else {
                val w = (h * vs.width.toFloat() / vs.height * (if (vs.pixelWidthHeightRatio > 0f) vs.pixelWidthHeightRatio else 1f)).toInt().coerceAtLeast(2)
                sv.holder.setFixedSize(w, h)
            }
        }
        updateQualityChip()
    }

    private fun updateQualityChip() {
        if (!::qualityChip.isInitialized) return
        val cur = player?.videoFormat?.height?.takeIf { it > 0 }
        qualityChip.text = when {
            renderHeight != null -> "${renderHeight}p"
            manualQuality -> "${selectedH}p"
            cur != null -> "Auto ${cur}p"
            else -> "Auto"
        }
    }

    // ------------------------------------------------------------------ source + errors

    private fun looksHls(u: String) = u.substringBefore('?').lowercase().endsWith(".m3u8") || u.contains(".m3u8", ignoreCase = true)

    private fun mimeFor(u: String): String? {
        val l = u.substringBefore('?').lowercase()
        return when {
            looksHls(u) -> MimeTypes.APPLICATION_M3U8
            l.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            l.endsWith(".ism") || l.endsWith(".isml") || l.endsWith("/manifest") -> MimeTypes.APPLICATION_SS
            else -> null
        }
    }

    private fun buildItem(u: String, forceMime: String?): MediaItem {
        val b = MediaItem.Builder().setUri(u)
        (forceMime ?: mimeFor(u))?.let { b.setMimeType(it) }
        return b.build()
    }

    private fun showError(msg: String) {
        errorText?.text = msg
        errorBox?.visibility = View.VISIBLE
        setControls(true)
    }

    private fun retryNow() {
        val p = player ?: return
        errorBox?.visibility = View.GONE
        retries = 0
        dlTaskId = -1L   // a new attempt may stream again and use the download fallback again if needed
        p.seekToDefaultPosition()
        p.prepare()
        p.play()
    }

    /** Quietly retries (also with the other streaming formats); only if that fails a single "Try again" button is shown. */
    private fun handleError(e: PlaybackException) {
        val p = player ?: return
        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition()
            p.prepare()
            return
        }
        val unrecognized = e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
            e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
        val types = arrayOf(MimeTypes.APPLICATION_M3U8, MimeTypes.APPLICATION_MPD, MimeTypes.APPLICATION_SS)
        if (unrecognized && typeTries < types.size) {
            val mime = types[typeTries++]
            p.setMediaItem(buildItem(srcUri, mime))
            p.prepare()
            p.play()
            return
        }
        if (retries < 2) {
            retries++
            handler.postDelayed({ player?.let { it.prepare(); it.play() } }, 1000L * retries)
            return
        }
        if (startDownloadFallback()) return
        showError("Couldn't play this video")
    }

    // ------------------------------------------------------------------ "download it, then play it"

    private fun readable(u: String): Boolean = try {
        val x = Uri.parse(u)
        if (x.scheme == "file") java.io.File(x.path ?: "").exists() else { contentResolver.openAssetFileDescriptor(x, "r")?.close(); true }
    } catch (_: Exception) {
        false
    }

    private var dlTaskId = -1L

    /**
     * Some sites do not allow their video to be streamed outside the page (links tied to the page, cookies, special
     * headers) but Media Download can still fetch it. When streaming fails, download it in the background and play the copy.
     */
    private fun startDownloadFallback(): Boolean {
        if (dlTaskId >= 0 || !srcUri.startsWith("http")) return false
        val kind = try { MediaKind.valueOf(intent.getStringExtra("kind") ?: "VIDEO") } catch (_: Exception) { MediaKind.VIDEO }
        // temp = true: the copy lives only in the app's cache folder (not in Movies / Downloads, not in the Downloads list)
        // and is deleted again as soon as this player closes
        dlTaskId = DownloadEngine.enqueue(
            srcUri, intent.getStringExtra("title"), kind,
            intent.getStringExtra("referer"), intent.getStringExtra("ua"), intent.getStringExtra("cookie"), temp = true
        )
        findViewById<View>(R.id.errorRetry).visibility = View.GONE
        showError("This site does not allow direct streaming.\nLoading it into temporary storage so it can play...")
        handler.postDelayed(dlPoll, 700)
        return true
    }

    private val dlPoll = object : Runnable {
        override fun run() {
            val p = player ?: return
            val t = DownloadEngine.tasks.value.firstOrNull { it.id == dlTaskId } ?: return
            when {
                t.state == DlState.DONE && !t.savedUri.isNullOrEmpty() -> {
                    findViewById<View>(R.id.errorRetry).visibility = View.VISIBLE
                    errorBox?.visibility = View.GONE
                    retries = 0
                    p.setMediaItem(MediaItem.fromUri(Uri.parse(t.savedUri)))
                    p.prepare()
                    p.play()
                    Toast.makeText(this@PlayerActivity, "Playing a temporary copy (removed when you close the player)", Toast.LENGTH_SHORT).show()
                }
                t.state == DlState.FAILED || t.state == DlState.CANCELED || t.note?.contains("live", ignoreCase = true) == true -> {
                    DownloadEngine.remove(t.id, true)
                    findViewById<View>(R.id.errorRetry).visibility = View.VISIBLE
                    showError("Couldn't play this video")
                }
                else -> {
                    val pct = if (t.total > 0) " " + (t.downloaded * 100 / t.total).coerceIn(0, 100) + "%" else ""
                    errorText?.text = "This site does not allow direct streaming.\nLoading it into temporary storage so it can play...$pct"
                    handler.postDelayed(this, 700)
                }
            }
        }
    }

    /** The download button: saves the video / music being played with Media Download (Movies / Music > PJ Browser). */
    private fun downloadCurrent() {
        val kind = try { MediaKind.valueOf(intent.getStringExtra("kind") ?: "VIDEO") } catch (_: Exception) { MediaKind.VIDEO }
        val old = DownloadEngine.taskFor(srcUri)
        when {
            old?.state == DlState.DONE && !old.savedUri.isNullOrEmpty() && readable(old.savedUri!!) ->
                Toast.makeText(this, "Already downloaded", Toast.LENGTH_SHORT).show()
            old != null && (old.state == DlState.RUNNING || old.state == DlState.QUEUED) ->
                Toast.makeText(this, "Already downloading - see Downloads", Toast.LENGTH_SHORT).show()
            else -> {
                DownloadEngine.enqueue(
                    srcUri, resumeTitle.ifBlank { null }, kind,
                    intent.getStringExtra("referer"), intent.getStringExtra("ua"), intent.getStringExtra("cookie")
                )
                Toast.makeText(this, "Download started - see Downloads", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ------------------------------------------------------------------ live dubbing

    private fun onDubClick(v: View) {
        if (!DubProviders.hasAny()) {
            AlertDialog.Builder(this)
                .setTitle("Set up live dubbing")
                .setMessage(
                    "Live dubbing streams this video's sound to a speech-to-speech AI (OpenAI Realtime Translation, Gemini Live...) " +
                        "and plays the translated Hindi or Bengali voice over it.\n\nAdd at least one provider with its API key. " +
                        "While dubbing is on, the sound is sent to that service."
                )
                .setPositiveButton("Add provider") { _, _ -> startActivity(android.content.Intent(this, DubProvidersActivity::class.java)) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val pm = PopupMenu(this, v)
        pm.menu.add(0, 1, 1, "Dub to Hindi")
        pm.menu.add(0, 2, 2, "Dub to Bengali")
        if (dubber != null) pm.menu.add(0, 3, 3, "Turn dubbing off")
        pm.menu.add(0, 4, 4, "Providers & priority...")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> startDub("hi")
                2 -> startDub("bn")
                4 -> startActivity(android.content.Intent(this, DubProvidersActivity::class.java))
                else -> stopDub()
            }
            true
        }
        pm.show()
    }

    private fun startDub(lang: String) {
        if (DubProviders.active(lang).isEmpty()) {
            Toast.makeText(
                this,
                if (lang == "bn") "No provider can speak Bengali yet - add Gemini Live or an OpenAI-style Realtime model" else "Add a speech-to-speech provider first",
                Toast.LENGTH_LONG
            ).show()
            startActivity(android.content.Intent(this, DubProvidersActivity::class.java))
            return
        }
        dubber?.release()
        val d = Dubber(
            applicationContext, dubTap,
            { vol -> player?.volume = vol },
            { msg -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show() },
            lang
        )
        dubber = d
        d.start()
        btnDub.imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.pj_blue))
        fx(if (lang == "bn") "Dubbing to Bengali - first voice in a few seconds" else "Dubbing to Hindi - first voice in a few seconds")
    }

    private fun stopDub() {
        dubber?.release()
        dubber = null
        player?.volume = 1f
        btnDub.imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
        fx("Dubbing off")
    }

    private fun fx(text: String) {
        feedback.text = text
        feedback.visibility = View.VISIBLE
        handler.removeCallbacks(hideFx)
        handler.postDelayed(hideFx, 800)
    }

    // ------------------------------------------------------------------ gestures

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { pinch *= d.scaleFactor; return true }
            override fun onScaleEnd(d: ScaleGestureDetector) {
                if (pinch > 1.15f) setResize(2) else if (pinch < 0.87f) setResize(0)
                pinch = 1f
            }
        })
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) {
                    btnUnlock.visibility = View.VISIBLE
                    handler.postDelayed({ if (locked) btnUnlock.visibility = View.GONE }, 2500)
                } else {
                    setControls(!controlsOn)
                    if (controlsOn) scheduleHide()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked || held) return true
                val w = touchLayer.width
                when {
                    e.x < w * 0.35f -> skip(-10_000)
                    e.x > w * 0.65f -> skip(10_000)
                    else -> togglePlay()
                }
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (locked || held || e1 == null || e2.pointerCount > 1) return true
                if (scrollMode == 0) {
                    if (e1.y > touchLayer.height * 0.9f) return true // leave the system gesture area alone
                    scrollMode = if (abs(e2.x - e1.x) > abs(e2.y - e1.y)) 1 else if (e1.x < touchLayer.width / 2f) 2 else 3
                    val p = player
                    seekBase = p?.currentPosition ?: 0L
                    brightness = window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
                    volF = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                }
                val h = touchLayer.height.toFloat().coerceAtLeast(1f)
                when (scrollMode) {
                    1 -> {
                        val p = player ?: return true
                        val dur = p.duration.takeIf { it > 0 } ?: return true
                        val delta = ((e2.x - e1.x) / touchLayer.width * 90_000f).toLong()
                        seekTarget = (seekBase + delta).coerceIn(0L, dur)
                        val sign = if (delta >= 0) "+" else "-"
                        fx("$sign${abs(delta) / 1000} s   [${ResumeStore.fmt(seekTarget)}]")
                    }
                    2 -> {
                        brightness = (brightness + dy / h * 1.4f).coerceIn(0.02f, 1f)
                        window.attributes = window.attributes.also { it.screenBrightness = brightness }
                        fx("Brightness ${(brightness * 100).roundToInt()}%")
                    }
                    3 -> {
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        volF = (volF + dy / h * max * 1.4f).coerceIn(0f, max.toFloat())
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, volF.roundToInt(), 0)
                        fx("Volume ${(volF / max * 100).roundToInt()}%")
                    }
                }
                return true
            }
        })
        gd.setIsLongpressEnabled(false)

        touchLayer.setOnTouchListener { _, e ->
            if (!locked) scale.onTouchEvent(e)
            if (!scale.isInProgress) gd.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y
                    handler.postDelayed(holdRunnable, 450)
                }
                MotionEvent.ACTION_MOVE -> if (!held && hypot(e.x - downX, e.y - downY) > slop) handler.removeCallbacks(holdRunnable)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(holdRunnable)
                    if (held) {
                        held = false
                        player?.playbackParameters = PlaybackParameters(prevSpeed)
                        holdBadge.visibility = View.GONE
                    }
                    if (scrollMode == 1 && seekTarget >= 0) player?.seekTo(seekTarget)
                    scrollMode = 0
                    seekTarget = -1L
                }
            }
            true
        }
    }

    // ------------------------------------------------------------------ tracks / subtitles

    private fun trackLabel(f: Format, n: Int): String {
        val lang = f.language?.takeIf { it != "und" }?.let { Locale(it).displayLanguage }
        val base = f.label ?: lang ?: "Track $n"
        val ch = if (f.channelCount > 0) "  (${f.channelCount}ch)" else ""
        return base + ch
    }

    private fun showTrackDialog(type: Int, title: String) {
        val p = player ?: return
        val groups = p.currentTracks.groups.filter { it.type == type && it.isSupported }
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        if (type == C.TRACK_TYPE_TEXT) {
            labels.add("Off")
            actions.add { p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build() }
        }
        groups.forEach { g ->
            for (i in 0 until g.length) {
                val label = trackLabel(g.getTrackFormat(i), labels.size + 1) + if (g.isTrackSelected(i)) "  \u2713" else ""
                labels.add(label)
                actions.add {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(type, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        .build()
                }
            }
        }
        if (type == C.TRACK_TYPE_TEXT) {
            labels.add("Load subtitle file\u2026")
            actions.add { subPicker.launch(arrayOf("*/*")) }
        }
        if (labels.isEmpty()) {
            Toast.makeText(this, "No other $title available", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this).setTitle(title)
            .setItems(labels.toTypedArray()) { _, i -> actions[i](); scheduleHide() }
            .show()
    }

    private fun addSubtitle(uri: Uri) {
        val p = player ?: return
        val name = (uri.lastPathSegment ?: "").lowercase()
        val mime = when {
            name.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            name.endsWith(".ass") || name.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            name.endsWith(".ttml") || name.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        val sub = MediaItem.SubtitleConfiguration.Builder(uri)
            .setMimeType(mime).setLanguage("und").setLabel("External subtitle")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val item = MediaItem.Builder().setUri(currentUri).setSubtitleConfigurations(listOf(sub)).build()
        val pos = p.currentPosition
        val play = p.playWhenReady
        p.setMediaItem(item, pos)
        p.prepare()
        p.playWhenReady = play
        Toast.makeText(this, "Subtitle loaded", Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------ picture in picture

    @androidx.annotation.RequiresApi(26)
    private fun pipParams(): PictureInPictureParams {
        val vs = player?.videoSize
        val ratio = if (vs != null && vs.width > 0 && vs.height > 0) (vs.width.toFloat() / vs.height).coerceIn(0.42f, 2.38f) else 16f / 9f
        val playing = player?.isPlaying == true
        val action = RemoteAction(
            Icon.createWithResource(this, if (playing) R.drawable.ic_pip_pause else R.drawable.ic_pip_play),
            if (playing) "Pause" else "Play", if (playing) "Pause" else "Play",
            PendingIntent.getBroadcast(
                this, 0, Intent(ACTION_PIP_TOGGLE).setPackage(packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        return PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 1000).toInt(), 1000)).setActions(listOf(action)).build()
    }

    /** Keeps the play / pause button of the floating window in step with the player. */
    private fun updatePipActions() {
        if (Build.VERSION.SDK_INT < 26 || !inPip) return
        try { setPictureInPictureParams(pipParams()) } catch (_: Exception) {}
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            enterPictureInPictureMode(pipParams())
        } catch (_: Exception) {
            Toast.makeText(this, "Picture-in-picture is not available", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        setControls(!inPip)
        if (inPip) updatePipActions()
    }

    // ------------------------------------------------------------------ resume / lifecycle

    private fun saveProgress() {
        val p = player ?: return
        val k = resumeKey ?: return
        if (!Prefs.resume) return
        val dur = p.duration
        if (dur > 60_000) ResumeStore.set(k, p.currentPosition, dur, resumeTitle)
    }

    override fun finish() {
        player?.let { setResult(RESULT_OK, android.content.Intent().putExtra("pos", it.currentPosition)) }
        super.finish()
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        if (!inPip) player?.pause()
    }

    @OptIn(UnstableApi::class)
    override fun onDestroy() {
        dubber?.release()
        dubber = null
        saveProgress()
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        try { unregisterReceiver(pipReceiver) } catch (_: Exception) {}
        // nothing stays behind: the temporary play-only copy and the streaming cache of this video are removed
        if (dlTaskId >= 0) DownloadEngine.remove(dlTaskId, true)
        if (srcUri.startsWith("http")) {
            val key = srcUri
            Bg.io.execute { try { PlayerCache.get(applicationContext)?.removeResource(key) } catch (_: Throwable) {} }
        }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_PIP_TOGGLE = "com.pj.browser.PIP_TOGGLE"
    }
}
