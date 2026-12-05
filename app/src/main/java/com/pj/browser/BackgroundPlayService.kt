package com.pj.browser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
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

/** Hooks between the foreground service and the browser tabs (set by MainActivity). */
object BgPlay {
    @Volatile var pauseAll: (() -> Unit)? = null
    @Volatile var toggle: (() -> Unit)? = null
    @Volatile var query: (((Boolean, String) -> Unit) -> Unit)? = null
}

/**
 * Keeps web audio/video alive while the app is minimised or the screen is locked and shows a
 * media notification (also on the lock screen) with Play/Pause and Stop buttons.
 */
class BackgroundPlayService : Service() {
    companion object {
        const val CHANNEL = "pj_background_play"
        const val NOTIF_ID = 1002
        const val ACTION_TOGGLE = "com.pj.browser.TOGGLE_PLAY"
        const val ACTION_STOP = "com.pj.browser.STOP_PLAY"
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var nm: NotificationManager
    private lateinit var session: MediaSessionCompat
    private var playing = false
    private var everPlayed = false
    private var title = ""
    private var startedAt = 0L
    private var idleSince = 0L
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    private val poll = object : Runnable {
        override fun run() {
            val q = BgPlay.query
            if (q == null) onState(false, title) else q { p, t -> onState(p, t) }
            handler.postDelayed(this, 1500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Background play", NotificationManager.IMPORTANCE_LOW))
        }
        startedAt = System.currentTimeMillis()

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
                override fun onStop() { doStop() }
            })
            isActive = true
        }
        updateSession()
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        handler.postDelayed(poll, 600)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> { BgPlay.toggle?.invoke(); refreshSoon() }
            ACTION_STOP -> doStop()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { session.release() } catch (_: Exception) {}
        try { if (wake?.isHeld == true) wake?.release() } catch (_: Exception) {}
        try { if (wifi?.isHeld == true) wifi?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun refreshSoon() {
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, 500)
    }

    private fun doStop() {
        BgPlay.pauseAll?.invoke()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun onState(isPlaying: Boolean, pageTitle: String) {
        val now = System.currentTimeMillis()
        if (isPlaying) { everPlayed = true; idleSince = 0L } else if (idleSince == 0L) idleSince = now

        val idleMs = if (idleSince == 0L) 0 else now - idleSince
        if (!isPlaying && ((!everPlayed && now - startedAt > 8_000) || (everPlayed && idleMs > 10 * 60_000))) {
            doStop()
            return
        }
        if (isPlaying != playing || (pageTitle.isNotBlank() && pageTitle != title)) {
            playing = isPlaying
            if (pageTitle.isNotBlank()) title = pageTitle
            updateSession()
            nm.notify(NOTIF_ID, buildNotification())
        }
    }

    private fun updateSession() {
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP
                )
                .setState(
                    if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                    PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f
                ).build()
        )
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title.ifBlank { "PJ Browser" })
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "PJ Browser")
                .build()
        )
    }

    private fun service(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, BackgroundPlayService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_media_play)
        .setContentTitle(title.ifBlank { "PJ Browser" })
        .setContentText(if (playing) "Playing" else "Paused")
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        .addAction(
            if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
            if (playing) "Pause" else "Play", service(ACTION_TOGGLE, 2)
        )
        .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", service(ACTION_STOP, 3))
        .setStyle(MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1))
        .build()
}
