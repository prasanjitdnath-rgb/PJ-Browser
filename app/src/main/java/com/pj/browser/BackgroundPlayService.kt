package com.pj.browser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.app.NotificationCompat.MediaStyle
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Snapshot of the media playing in the current tab (read from the page). */
data class PlayState(
    val playing: Boolean,
    val posMs: Long,
    val durMs: Long,
    val rate: Float,
    val title: String,
    val artist: String,
    val art: String,
    val hasNext: Boolean,
    val hasPrev: Boolean,
    val hasMedia: Boolean
)

/** Hooks between the foreground service and the browser tabs (set by MainActivity). */
object BgPlay {
    @Volatile var pauseAll: (() -> Unit)? = null
    @Volatile var toggle: (() -> Unit)? = null
    @Volatile var query: (((PlayState?) -> Unit) -> Unit)? = null
    @Volatile var command: ((String, Double) -> Unit)? = null // "next" | "prev" | "seek"
}

/**
 * Keeps web audio/video alive while the app is minimised or the screen is locked and shows a
 * media notification / lock-screen card with artwork, a live progress bar (position + duration),
 * Previous, Play/Pause, Next and Stop.
 */
class BackgroundPlayService : Service() {
    companion object {
        const val CHANNEL = "pj_background_play"
        const val NOTIF_ID = 1002
        const val ACTION_TOGGLE = "com.pj.browser.TOGGLE_PLAY"
        const val ACTION_NEXT = "com.pj.browser.NEXT"
        const val ACTION_PREV = "com.pj.browser.PREV"
        const val ACTION_STOP = "com.pj.browser.STOP_PLAY"
        private const val CUSTOM_STOP = "pj_stop"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val http: OkHttpClient by lazy {
        Http.base.newBuilder().dns(DnsManager.okDns).proxySelector(UserProxy.selector)
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    }
    private lateinit var nm: NotificationManager
    private lateinit var session: MediaSessionCompat

    private var playing = false
    private var everPlayed = false
    private var title = ""
    private var artist = ""
    private var posMs = 0L
    private var durMs = 0L
    private var rate = 1f
    private var artUrl = ""
    private var artBmp: Bitmap? = null
    private var logoBmp: Bitmap? = null
    private var tick = 0
    private var startedAt = 0L
    private var idleSince = 0L
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    private val poll = object : Runnable {
        override fun run() {
            val q = BgPlay.query
            if (q == null) onState(null) else q { st -> onState(st) }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Background play", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        }
        startedAt = System.currentTimeMillis()
        logoBmp = try { assets.open("logo.png").use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PJBrowser:background").apply { acquire(4 * 60 * 60 * 1000L) }
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PJBrowser:background").apply { acquire() }
        } catch (_: Exception) {
        }

        session = MediaSessionCompat(this, "PJBrowser").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { if (!playing) BgPlay.toggle?.invoke(); refreshSoon() }
                override fun onPause() { if (playing) BgPlay.toggle?.invoke(); refreshSoon() }
                override fun onSkipToNext() { BgPlay.command?.invoke("next", 0.0); refreshSoon() }
                override fun onSkipToPrevious() { BgPlay.command?.invoke("prev", 0.0); refreshSoon() }
                override fun onSeekTo(pos: Long) { BgPlay.command?.invoke("seek", pos / 1000.0); refreshSoon() }
                override fun onStop() { doStop() }
                override fun onCustomAction(action: String?, extras: Bundle?) { if (action == CUSTOM_STOP) doStop() }
            })
            isActive = true
        }
        updateSession()
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        handler.postDelayed(poll, 500)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> { BgPlay.toggle?.invoke(); refreshSoon() }
            ACTION_NEXT -> { BgPlay.command?.invoke("next", 0.0); refreshSoon() }
            ACTION_PREV -> { BgPlay.command?.invoke("prev", 0.0); refreshSoon() }
            ACTION_STOP -> doStop()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        io.shutdownNow()
        try { session.release() } catch (_: Exception) {}
        try { if (wake?.isHeld == true) wake?.release() } catch (_: Exception) {}
        try { if (wifi?.isHeld == true) wifi?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun refreshSoon() {
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, 400)
    }

    private fun doStop() {
        BgPlay.pauseAll?.invoke()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun onState(st: PlayState?) {
        val now = System.currentTimeMillis()
        val isPlaying = st?.playing == true
        if (isPlaying) { everPlayed = true; idleSince = 0L } else if (idleSince == 0L) idleSince = now

        val idleMs = if (idleSince == 0L) 0 else now - idleSince
        if (!isPlaying && ((!everPlayed && now - startedAt > 8_000) || (everPlayed && idleMs > 10 * 60_000))) {
            doStop()
            return
        }
        if (st == null || !st.hasMedia) return

        val changed = st.playing != playing || st.title != title || st.artist != artist ||
            (st.durMs > 0 && st.durMs != durMs)
        playing = st.playing
        posMs = st.posMs
        durMs = if (st.durMs > 0) st.durMs else 0
        rate = if (st.rate > 0) st.rate else 1f
        if (st.title.isNotBlank()) title = st.title
        artist = st.artist
        if (st.art != artUrl) loadArt(st.art)

        updateSession() // position every second -> live progress on the lock screen / media card
        tick++
        if (changed || (Build.VERSION.SDK_INT < 33 && playing && tick % 2 == 0)) {
            nm.notify(NOTIF_ID, buildNotification())
        }
    }

    private fun loadArt(url: String) {
        artUrl = url
        artBmp = null
        if (!url.startsWith("http")) return
        io.execute {
            val bmp = try {
                http.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()).execute().use { r ->
                    if (!r.isSuccessful) null else r.body?.bytes()?.let { decode(it) }
                }
            } catch (_: Exception) {
                null
            }
            handler.post {
                if (artUrl == url && bmp != null) {
                    artBmp = bmp
                    updateSession()
                    nm.notify(NOTIF_ID, buildNotification())
                }
            }
        }
    }

    private fun decode(b: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        var s = 1
        while (o.outWidth / s > 1024 || o.outHeight / s > 1024) s *= 2
        return BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })
    }

    private fun updateSession() {
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_SEEK_TO
                )
                .addCustomAction(CUSTOM_STOP, "Stop", R.drawable.ic_close)
                .setState(
                    if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                    posMs, if (playing) rate else 0f
                ).build()
        )
        val art = artBmp ?: logoBmp
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title.ifBlank { "PJ Browser" })
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist.ifBlank { "PJ Browser" })
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, if (durMs > 0) durMs else -1L)
                .apply {
                    if (art != null) {
                        putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
                        putBitmap(MediaMetadataCompat.METADATA_KEY_ART, art)
                    }
                }
                .build()
        )
    }

    private fun service(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, BackgroundPlayService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun buildNotification(): android.app.Notification {
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title.ifBlank { "PJ Browser" })
            .setContentText(artist.ifBlank { if (playing) "Playing" else "Paused" })
            .setLargeIcon(artBmp ?: logoBmp)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .addAction(android.R.drawable.ic_media_previous, "Previous", service(ACTION_PREV, 4))
            .addAction(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pause" else "Play", service(ACTION_TOGGLE, 2)
            )
            .addAction(android.R.drawable.ic_media_next, "Next", service(ACTION_NEXT, 5))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", service(ACTION_STOP, 3))
            .setStyle(MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
        if (Build.VERSION.SDK_INT < 33 && durMs > 0) {
            b.setProgress((durMs / 1000).toInt(), (posMs / 1000).toInt(), false)
        }
        return b.build()
    }
}
