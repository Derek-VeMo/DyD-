package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.remote.DownloadOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_TASK_ID = "task_id"
        const val TAG_DOWNLOAD = "pulso_download"
        private const val CHANNEL_ID = "download_progress"
        private const val NOTIFICATION_BASE_ID = 4200
        private const val TAG = "DownloadWorker"

        fun uniqueWorkName(taskId: Long): String = "pulso_dl_$taskId"
    }

    private val notificationManager by lazy {
        applicationContext.getSystemService(NotificationManager::class.java)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        createNotificationChannel()
        val taskId = inputData.getLong(KEY_TASK_ID, 0L)
        return createForegroundInfo(
            notificationId = NOTIFICATION_BASE_ID + (taskId % 1000).toInt(),
            title = "Iniciando descarga…",
            progress = 0,
            indeterminate = true,
            contentText = "Conectando…"
        )
    }

    override suspend fun doWork(): Result {
        val taskId = inputData.getLong(KEY_TASK_ID, -1L)
        if (taskId <= 0L) return Result.failure()

        val app = applicationContext as? PulsoApp ?: return Result.failure()
        val repository = app.container.mediaRepository
        val settings = app.container.settingsDataStore.settingsFlow.first()

        val task = repository.getTaskById(taskId) ?: return Result.success()
        if (!repository.isTaskActionable(task.parsedStatus)) {
            return Result.success()
        }

        createNotificationChannel()
        val notificationId = NOTIFICATION_BASE_ID + (taskId % 1000).toInt()
        var lastNotifiedAt = 0L
        var lastNotifiedPct = -2
        var lastNotifiedText = ""

        runCatching {
            setForeground(
                createForegroundInfo(
                    notificationId = notificationId,
                    title = task.title,
                    progress = 0,
                    indeterminate = true,
                    contentText = "Preparando descarga…"
                )
            )
        }.onFailure { err ->
            Log.w(TAG, "No se pudo promover DownloadWorker a primer plano: ${err.message}")
        }

        return try {
            val outcome = repository.executeDownloadTask(
                taskId = taskId,
                settings = settings,
                onProgressUpdate = { title, pct, text, indeterminate ->
                    val now = System.currentTimeMillis()
                    if (pct != lastNotifiedPct || text != lastNotifiedText || now - lastNotifiedAt >= 900L) {
                        lastNotifiedAt = now
                        lastNotifiedPct = pct
                        lastNotifiedText = text
                        runCatching {
                            notificationManager.notify(
                                notificationId,
                                buildNotification(
                                    title = title,
                                    progress = pct,
                                    indeterminate = indeterminate,
                                    contentText = text
                                )
                            )
                        }
                    }
                }
            )

            when (outcome) {
                DownloadOutcome.RetryLater -> {
                    if (runAttemptCount < 3) Result.retry() else Result.success()
                }
                DownloadOutcome.Completed,
                DownloadOutcome.Failed,
                DownloadOutcome.MembersOnly,
                DownloadOutcome.PausedOrCancelled -> Result.success()
            }
        } catch (cancelled: CancellationException) {
            repository.onWorkerCancelled(taskId)
            throw cancelled
        } catch (err: Exception) {
            Log.e(TAG, "Error inesperado en DownloadWorker para tarea $taskId", err)
            if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }

    private fun createForegroundInfo(
        notificationId: Int,
        title: String,
        progress: Int,
        indeterminate: Boolean,
        contentText: String
    ): ForegroundInfo {
        val notification = buildNotification(title, progress, indeterminate, contentText)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    private fun buildNotification(
        title: String,
        progress: Int,
        indeterminate: Boolean,
        contentText: String
    ): Notification {
        val cancelIntent = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val openAppIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title.ifBlank { "Descarga en curso" })
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(contentIntent)
            .setProgress(100, progress.coerceIn(0, 100), indeterminate)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancelar",
                cancelIntent
            )
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Descargas",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Progreso en vivo, velocidad y cancelación de descargas en segundo plano."
        }
        notificationManager.createNotificationChannel(channel)
    }
}
