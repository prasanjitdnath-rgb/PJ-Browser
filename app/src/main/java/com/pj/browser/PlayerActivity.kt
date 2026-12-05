package com.pj.browser

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import android.widget.Toast
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.load

/** Built-in viewer/player: video & audio (0.5x-4x, hold-to-speed) and images. */
class PlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private var speed = 1f
    private var held = false
    private var prevSpeed = 1f
    private val handler = Handler(Looper.getMainLooper())
    private var resumeKey: String? = null
    private var resumeTitle = ""
    private val saveTick = object : Runnable {
        override fun run() {
            saveProgress()
            handler.postDelayed(this, 5000)
        }
    }

    private fun saveProgress() {
        val p = player ?: return
        val k = resumeKey ?: return
        if (!Prefs.resume) return
        val dur = p.duration
        if (dur > 60_000) ResumeStore.set(k, p.currentPosition, dur, resumeTitle)
    }

    @SuppressLint("ClickableViewAccessibility")
    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val uri = intent.getStringExtra("uri") ?: run { finish(); return }
        val kind = intent.getStringExtra("kind") ?: "VIDEO"
        val playerView = findViewById<PlayerView>(R.id.playerView)
        val imageView = findViewById<ImageView>(R.id.imageView)
        val chip = findViewById<TextView>(R.id.speedChip)
        val badge = findViewById<TextView>(R.id.holdBadge)

        if (kind == MediaKind.IMAGE.name) {
            playerView.visibility = View.GONE
            chip.visibility = View.GONE
            imageView.visibility = View.VISIBLE
            imageView.load(uri)
            return
        }

        val headers = HashMap<String, String>()
        intent.getStringExtra("referer")?.let { if (it.startsWith("http")) headers["Referer"] = it }
        intent.getStringExtra("cookie")?.let { if (it.isNotBlank()) headers["Cookie"] = it }
        val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers).apply {
            intent.getStringExtra("ua")?.let { setUserAgent(it) }
        }
        val factory = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http))
        val p = ExoPlayer.Builder(this).setMediaSourceFactory(factory).build()
        player = p
        playerView.player = p
        resumeKey = uri
        resumeTitle = intent.getStringExtra("title") ?: Naming.fromUrl(uri)
        val saved = if (Prefs.resume) ResumeStore.get(uri) else null
        if (saved != null && saved > 5_000) {
            p.setMediaItem(MediaItem.fromUri(uri), saved)
            Toast.makeText(this, "Resuming from ${ResumeStore.fmt(saved)}", Toast.LENGTH_SHORT).show()
        } else {
            p.setMediaItem(MediaItem.fromUri(uri))
        }
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) ResumeStore.clear(uri)
            }
        })
        handler.postDelayed(saveTick, 5000)
        p.prepare()
        p.playWhenReady = true
        setSpeed(Prefs.defaultSpeed, chip)

        chip.setOnClickListener { v ->
            val rates = floatArrayOf(0.5f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)
            val pm = PopupMenu(this, v)
            rates.forEachIndexed { i, r -> pm.menu.add(0, i, i, "${Prefs.fmt(r)}x") }
            pm.setOnMenuItemClickListener { setSpeed(rates[it.itemId], chip); true }
            pm.show()
        }

        // Touch and hold the video to play at the "hold speed" (default 3x); release to go back.
        val holdRunnable = Runnable {
            if (Prefs.holdEnabled && player?.isPlaying == true) {
                held = true
                prevSpeed = speed
                p.playbackParameters = PlaybackParameters(Prefs.holdSpeed)
                badge.text = "${Prefs.fmt(Prefs.holdSpeed)}x \u25B6\u25B6"
                badge.visibility = View.VISIBLE
            }
        }
        playerView.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> handler.postDelayed(holdRunnable, 450)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(holdRunnable)
                    if (held) {
                        held = false
                        p.playbackParameters = PlaybackParameters(prevSpeed)
                        badge.visibility = View.GONE
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }
    }

    private fun setSpeed(s: Float, chip: TextView) {
        speed = s
        player?.playbackParameters = PlaybackParameters(s)
        chip.text = "${Prefs.fmt(s)}x"
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        player?.pause()
    }

    override fun onDestroy() {
        saveProgress()
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        super.onDestroy()
    }
}
