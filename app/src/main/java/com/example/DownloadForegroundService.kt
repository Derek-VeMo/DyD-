package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Compatibility bridge forwarding legacy service starts to WorkManager so there is
 * always a single scheduler enforcing Wi-Fi constraints, retries, and live notifications.
 */
class DownloadForegroundService : Service() {
    companion object {
        const val EXTRA_TASK_IDS = "com.example.extra.DOWNLOAD_TASK_IDS"
        private const val CHANNEL_ID = "download_progress"
        private const val NOTIFICATION_ID = 42

        fun start(context: Context, taskIds: List<Long>) {
            if (taskIds.isEmpty()) return
            val intent = Intent(context, DownloadForegroundService::class.java)
                .putExtra(EXTRA_TASK_IDS, taskIds.toLongArray())
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = buildHandoffNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val incomingIds = intent?.getLongArrayExtra(EXTRA_TASK_IDS)?.toList().orEmpty()
        scope.launch {
            val container = (application as PulsoApp).container
            val settings = container.settingsDataStore.settingsFlow.first()
            if (incomingIds.isNotEmpty()) {
                container.mediaRepository.scheduleDownloads(incomingIds, settings.wifiOnly)
            } else {
                container.mediaRepository.reschedulePendingForNetworkPolicy(settings.wifiOnly)
            }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Descargas",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Progreso de las descargas en segundo plano."
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildHandoffNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Programando descargas")
            .setContentText("Enviando tarea al gestor en segundo plano…")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
}
