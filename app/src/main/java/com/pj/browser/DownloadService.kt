package com.pj.browser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Foreground service that keeps downloads alive in the background and shows progress notifications. */
class DownloadService : Service() {
    companion object {
        const val CHANNEL = "pj_downloads"
        const val NOTIF_ID = 1001
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val seenActive = HashSet<Long>()
    private val finished = HashSet<Long>()
    private lateinit var nm: NotificationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        }
        ServiceCompat.startForeground(
            this, NOTIF_ID, progressNotification(0, 0, true),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        scope.launch { DownloadEngine.tasks.collect { onTasks(it) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun onTasks(list: List<DownloadTask>) {
        val active = list.filter { it.state == DlState.RUNNING || it.state == DlState.QUEUED }
        active.forEach { seenActive.add(it.id) }

        list.filter { !it.temp && (it.state == DlState.DONE || it.state == DlState.FAILED) && it.id in seenActive && finished.add(it.id) }
            .forEach { notifyResult(it) }

        if (active.isEmpty()) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val withTotal = active.filter { it.state == DlState.RUNNING && it.total > 0 }
        val pct = if (withTotal.isNotEmpty()) withTotal.map { it.downloaded * 100 / it.total }.average().toInt() else 0
        nm.notify(NOTIF_ID, progressNotification(active.size, pct, withTotal.isEmpty()))
    }

    private fun openDownloads(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, DownloadsActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun progressNotification(count: Int, pct: Int, indeterminate: Boolean) =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("PJ Browser - $count download(s)")
            .setContentText(if (indeterminate) "Starting..." else "$pct%")
            .setProgress(100, pct, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openDownloads())
            .build()

    private fun notifyResult(t: DownloadTask) {
        val ok = t.state == DlState.DONE
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setContentTitle(if (ok) "Download complete" else "Download failed")
            .setContentText(if (ok) t.fileName else "${t.fileName}: ${t.error ?: "error"}")
            .setAutoCancel(true)
            .setContentIntent(openDownloads())
            .build()
        nm.notify(2000 + (t.id % 100000).toInt(), n)
    }
}
