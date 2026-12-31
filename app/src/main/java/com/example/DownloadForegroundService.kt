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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.data.model.DownloadStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val ACTIVE_DOWNLOAD_STATUSES = setOf(
    DownloadStatus.QUEUED,
    DownloadStatus.ANALYZING,
    DownloadStatus.DOWNLOADING,
    DownloadStatus.CONVERTING
)

class DownloadForegroundService : Service() {
    companion object {
        const val EXTRA_TASK_IDS = "com.example.extra.DOWNLOAD_TASK_IDS"
        private const val CHANNEL_ID = "download_progress"
        private const val NOTIFICATION_ID = 42
        private const val TAG = "DownloadService"

        fun start(context: Context, taskIds: List<Long>) {
            if (taskIds.isEmpty()) return
            val intent = Intent(context, DownloadForegroundService::class.java)
                .putExtra(EXTRA_TASK_IDS, taskIds.toLongArray())
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val trackedTaskIds = mutableSetOf<Long>()
    private val startedTaskIds = mutableSetOf<Long>()
    private var latestStartId = 0
    private var monitorStarted = false

    private val repository by lazy { (application as PulsoApp).container.mediaRepository }
    private val settingsDataStore by lazy { (application as PulsoApp).container.settingsDataStore }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = buildNotification()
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
        synchronized(trackedTaskIds) {
            latestStartId = startId
            incomingIds.forEach {
                trackedTaskIds.add(it)
                startedTaskIds.remove(it)
            }
        }

        serviceScope.launch {
            try {
                val settings = settingsDataStore.settingsFlow.first()
                repository.setMaxConcurrentDownloads(settings.maxConcurrentDownloads)
                if (intent == null) {
                    val recoverableIds = repository.recoverableDownloadTaskIds()
                    synchronized(trackedTaskIds) {
                        trackedTaskIds.addAll(recoverableIds)
                    }
                }

                val pendingIds = synchronized(trackedTaskIds) {
                    trackedTaskIds.filter { startedTaskIds.add(it) }
                }
                pendingIds.forEach { repository.processDownloadJob(it, settings) }

                val shouldMonitor = synchronized(trackedTaskIds) {
                    if (monitorStarted) false else {
                        monitorStarted = true
                        true
                    }
                }
                if (shouldMonitor) monitorUntilFinished()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e(TAG, "No se pudo mantener la descarga en segundo plano.", error)
                stopSelf(startId)
            }
        }
        return START_STICKY
    }

    private suspend fun monitorUntilFinished() {
        while (true) {
            var completedStartId = 0
            repository.tasksFlow.first { tasks ->
                synchronized(trackedTaskIds) {
                    val hasUnscheduledTasks = trackedTaskIds.any { it !in startedTaskIds }
                    val statuses = tasks.associate { it.id to it.parsedStatus }
                    val allFinished = trackedTaskIds.all { taskId ->
                        val status = statuses[taskId]
                        status == null || status !in ACTIVE_DOWNLOAD_STATUSES
                    }
                    if (!hasUnscheduledTasks && allFinished) {
                        completedStartId = latestStartId
                        true
                    } else {
                        false
                    }
                }
            }

            if (stopSelfResult(completedStartId)) return

            val settings = settingsDataStore.settingsFlow.first()
            val pendingIds = synchronized(trackedTaskIds) {
                trackedTaskIds.filter { startedTaskIds.add(it) }
            }
            pendingIds.forEach { repository.processDownloadJob(it, settings) }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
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
            description = "Estado de las descargas que continúan en segundo plano."
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Descargas en curso")
            .setContentText("La descarga continúa en segundo plano.")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()

}
