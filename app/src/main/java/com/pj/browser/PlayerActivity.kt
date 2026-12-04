package com.pj.browser

import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.load

/** Built-in viewer/player for downloaded (or still-remote) video, audio and images. */
class PlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val uri = intent.getStringExtra("uri") ?: run { finish(); return }
        val kind = intent.getStringExtra("kind") ?: "VIDEO"
        val playerView = findViewById<PlayerView>(R.id.playerView)
        val imageView = findViewById<ImageView>(R.id.imageView)

        if (kind == MediaKind.IMAGE.name) {
            playerView.visibility = View.GONE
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
        player = ExoPlayer.Builder(this).setMediaSourceFactory(factory).build().also { p ->
            playerView.player = p
            p.setMediaItem(MediaItem.fromUri(uri))
            p.prepare()
            p.playWhenReady = true
        }
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
