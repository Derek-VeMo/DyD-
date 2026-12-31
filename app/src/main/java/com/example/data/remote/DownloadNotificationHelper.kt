package com.example.data.remote

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.MainActivity

class DownloadNotificationHelper(private val context: Context) {

    companion object {
        private const val CHANNEL_PROGRESS_ID = "pulso_downloads_progress"
        private const val CHANNEL_RESULT_ID = "pulso_downloads_result"
        private const val BASE_NOTIFICATION_ID = 4100
    }

    init {
        createChannels()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val progressChannel = NotificationChannel(
            CHANNEL_PROGRESS_ID,
            "Progreso de descargas",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Muestra el avance, velocidad y tiempo restante de tus descargas."
            setShowBadge(false)
        }

        val resultChannel = NotificationChannel(
            CHANNEL_RESULT_ID,
            "Descargas completadas",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Avisa cuando un video o audio termina o si ocurre un error."
        }

        manager.createNotificationChannel(progressChannel)
        manager.createNotificationChannel(resultChannel)
    }

    private fun notificationIdFor(taskId: Long): Int = BASE_NOTIFICATION_ID + (taskId.toInt() and 0xFFFF)

    private fun canNotify(): Boolean = runCatching {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }.getOrDefault(false)

    private fun openAppPendingIntent(taskId: Long): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            notificationIdFor(taskId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun showProgress(
        taskId: Long,
        title: String,
        statusText: String,
        progressPct: Int,
        indeterminate: Boolean
    ) {
        if (!canNotify()) return
        val notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title.take(60))
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, progressPct.coerceIn(0, 100), indeterminate)
            .setContentIntent(openAppPendingIntent(taskId))
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationIdFor(taskId), notification)
        }
    }

    fun showCompleted(
        taskId: Long,
        title: String,
        subtitle: String,
        localUri: String,
        mimeType: String
    ) {
        if (!canNotify()) return
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(localUri), mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val contentIntent = runCatching {
            PendingIntent.getActivity(
                context,
                notificationIdFor(taskId) + 100000,
                viewIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }.getOrElse { openAppPendingIntent(taskId) }

        val notification = NotificationCompat.Builder(context, CHANNEL_RESULT_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Descarga completa")
            .setContentText("$title • $subtitle")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$title\n$subtitle"))
            .setAutoCancel(true)
            .setOngoing(false)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(contentIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationIdFor(taskId), notification)
        }
    }

    fun showFailed(
        taskId: Long,
        title: String,
        errorMessage: String
    ) {
        if (!canNotify()) return
        val notification = NotificationCompat.Builder(context, CHANNEL_RESULT_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Error al descargar")
            .setContentText("$title — $errorMessage")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$title\n$errorMessage"))
            .setAutoCancel(true)
            .setOngoing(false)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openAppPendingIntent(taskId))
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationIdFor(taskId), notification)
        }
    }

    fun cancel(taskId: Long) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(notificationIdFor(taskId))
        }
    }
}
