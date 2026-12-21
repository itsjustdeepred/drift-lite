package com.eddyizm.tempus.lite

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.eddyizm.tempus.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the process alive while [LiteDownloads] still has songs to save: without it Android may freeze or kill the
 * app with the screen off and nothing playing, and the rest of a playlist is never downloaded.
 * It only shows the progress; the queue itself stays in [LiteDownloads].
 */
class LiteDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.fixl_downloads_channel), NotificationManager.IMPORTANCE_LOW))
        if (!foreground()) return
        scope.launch {
            LiteDownloads.items.collect { list ->
                if (list.none { it.active }) {
                    // a retry or the next playlist may follow at once: leave only after a quiet moment
                    delay(1500)
                    if (LiteDownloads.items.value.none { it.active }) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                } else runCatching { manager.notify(ID, notification(list)) }
            }
        }
    }

    // every startForegroundService() must be answered, also when it reaches a service that was about to stop
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int { foreground(); return START_NOT_STICKY }

    private fun foreground(): Boolean = runCatching {
        val n = notification(LiteDownloads.items.value)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
    }.onFailure { Log.w(TAG, "foreground refused", it); stopSelf() }.isSuccess

    // Android stops a data-sync service after its daily allowance: finish cleanly, the queue keeps running while it can
    override fun onTimeout(startId: Int, fgsType: Int) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun notification(list: List<LiteDownloads.Item>): Notification {
        val left = list.count { it.pending }
        val done = list.count { it.state == LiteDownloads.S.DONE }
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(getString(R.string.fixl_downloads_title))
            .setContentText(resources.getQuantityString(R.plurals.fixl_downloads_left, left, left))
            .setProgress(done + left, done, done + left == 0)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .build()
    }

    companion object {
        private const val TAG = "LiteDownloadService"
        private const val CHANNEL = "lite_downloads"
        private const val ID = 4107

        /** Called when songs are queued. Refused starts (app in background) are fine: the queue runs anyway. */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, LiteDownloadService::class.java)) }
                .onFailure { Log.w(TAG, "not started", it) }
        }
    }
}
