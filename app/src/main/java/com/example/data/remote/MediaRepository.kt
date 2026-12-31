package com.example.data.remote

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.DownloadWorker
import com.example.data.local.DownloadTaskDao
import com.example.data.local.DownloadTaskEntity
import com.example.data.model.AppSettings
import com.example.data.model.Availability
import com.example.data.model.DownloadFormat
import com.example.data.model.DownloadStatus
import com.example.data.model.EngineStatus
import com.example.data.model.ExtractionRulesStatus
import com.example.data.model.MediaInfo
import com.example.data.model.MediaKind
import com.example.data.model.PlaylistEntry
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDL.UpdateChannel
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

sealed class DownloadOutcome {
    data object Completed : DownloadOutcome()
    data object PausedOrCancelled : DownloadOutcome()
    data object MembersOnly : DownloadOutcome()
    data object RetryLater : DownloadOutcome()
    data object Failed : DownloadOutcome()
}

class MediaRepository(
    private val context: Context,
    private val taskDao: DownloadTaskDao,
    val rulesManager: ExtractionRulesManager = ExtractionRulesManager(context)
) {
    private companion object {
        const val TAG = "MediaRepository"
        val ACTIVE_DOWNLOAD_STATUSES = setOf(
            DownloadStatus.QUEUED,
            DownloadStatus.ANALYZING,
            DownloadStatus.DOWNLOADING,
            DownloadStatus.CONVERTING
        )
    }

    private sealed interface ProgressUpdate {
        data class Report(
            val taskId: Long,
            val status: String,
            val progress: Int,
            val progressText: String?
        ) : ProgressUpdate

        data class Reset(
            val taskId: Long,
            val progressText: String,
            val completed: CompletableDeferred<Unit>
        ) : ProgressUpdate

        data class Barrier(val completed: CompletableDeferred<Unit>) : ProgressUpdate
    }

    private val initMutex = Mutex()
    private val updateMutex = Mutex()
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val progressUpdates = Channel<ProgressUpdate>(Channel.UNLIMITED)
    private val activeTaskIds = ConcurrentHashMap.newKeySet<Long>()
    private val infoCache = MediaInfoCache(context.cacheDir)
    private val autoUpdatedThisSession = AtomicBoolean(false)

    @Volatile
    private var maxConcurrency = 1

    private val slotMutex = Mutex()
    private var activeSlots = 0
    private val slotWaiters = ArrayDeque<CompletableDeferred<Unit>>()

    @Volatile
    private var aria2cAvailable = false

    private val _engineStatus = MutableStateFlow<EngineStatus>(EngineStatus.Initializing)
    val engineStatus: StateFlow<EngineStatus> = _engineStatus.asStateFlow()

    val rulesStatus: StateFlow<ExtractionRulesStatus> = rulesManager.status

    private val _liveProgressInfo = MutableStateFlow<Map<Long, String>>(emptyMap())
    val liveProgressInfo: StateFlow<Map<Long, String>> = _liveProgressInfo.asStateFlow()

    val tasksFlow: Flow<List<DownloadTaskEntity>> = taskDao.observeAll()

    init {
        repoScope.launch {
            for (update in progressUpdates) {
                when (update) {
                    is ProgressUpdate.Report -> {
                        try {
                            taskDao.updateProgressIfActive(
                                id = update.taskId,
                                status = update.status,
                                progress = update.progress,
                                progressText = update.progressText
                            )
                        } catch (err: Exception) {
                            Log.e(TAG, "No se pudo guardar el progreso de la tarea ${update.taskId}.", err)
                        }
                    }
                    is ProgressUpdate.Reset -> {
                        try {
                            taskDao.resetProgressForAttempt(update.taskId, update.progressText)
                            update.completed.complete(Unit)
                        } catch (err: Exception) {
                            update.completed.completeExceptionally(err)
                            Log.e(TAG, "No se pudo reiniciar el progreso de la tarea ${update.taskId}.", err)
                        }
                    }
                    is ProgressUpdate.Barrier -> update.completed.complete(Unit)
                }
            }
        }
        repoScope.launch {
            infoCache.pruneExpired()
            ensureEngineReady()
        }
    }

    suspend fun ensureEngineReady(): Boolean = withContext(Dispatchers.IO) {
        if (_engineStatus.value is EngineStatus.Ready) return@withContext true
        initMutex.withLock {
            if (_engineStatus.value is EngineStatus.Ready) return@withContext true
            _engineStatus.value = EngineStatus.Initializing
            runCatching {
                YoutubeDL.getInstance().init(context)
                FFmpeg.getInstance().init(context)
                aria2cAvailable = runCatching {
                    Aria2c.getInstance().init(context)
                    true
                }.getOrDefault(false)
                val version = runCatching { YoutubeDL.getInstance().version(context) }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: "integrado"
                _engineStatus.value = EngineStatus.Ready(version)
                true
            }.getOrElse { err ->
                _engineStatus.value = EngineStatus.Error(
                    err.localizedMessage ?: "No se pudo inicializar el motor local."
                )
                false
            }
        }
    }

    suspend fun updateEngineBinary(forceNightly: Boolean = true): Result<String> = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            val ready = ensureEngineReady()
            if (!ready) {
                return@withContext Result.failure(IllegalStateException("El motor local no está inicializado."))
            }
            val result = runCatching {
                val primaryChannel = if (forceNightly) UpdateChannel.NIGHTLY else UpdateChannel.STABLE
                YoutubeDL.getInstance().updateYoutubeDL(context, primaryChannel)
            }.recoverCatching {
                YoutubeDL.getInstance().updateYoutubeDL(context, UpdateChannel.STABLE)
            }
            result.map { status ->
                val version = runCatching { YoutubeDL.getInstance().version(context) }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: "actualizado"
                _engineStatus.value = EngineStatus.Ready(version)
                clearYtDlpCache()
                when (status) {
                    YoutubeDL.UpdateStatus.DONE -> "Motor actualizado a yt-dlp $version"
                    YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Motor ya al día ($version)"
                    else -> "Motor listo ($version)"
                }
            }
        }
    }

    suspend fun refreshExtractionRules(repoInput: String, token: String): Result<ExtractionRulesStatus> {
        return rulesManager.refreshFromGitHub(repoInput, token)
    }

    private fun clearYtDlpCache() {
        runCatching {
            val cacheReq = YoutubeDLRequest(emptyList()).apply {
                addOption("--rm-cache-dir")
            }
            YoutubeDL.getInstance().execute(cacheReq)
        }
    }

    suspend fun fetchMediaInfo(url: String): Result<MediaInfo> = withContext(Dispatchers.IO) {
        val normalizedUrl = url.trim()
        if (!MediaUrlParser.isValidMediaUrl(normalizedUrl)) {
            return@withContext Result.failure(
                IllegalArgumentException("Pega un enlace HTTP o HTTPS de un sitio compatible.")
            )
        }

        if (!ensureEngineReady()) {
            val message = (_engineStatus.value as? EngineStatus.Error)?.message
                ?: "No se pudo inicializar el extractor local."
            return@withContext Result.failure(IllegalStateException(message))
        }

        val detectedKind = MediaUrlParser.detectKind(normalizedUrl)
        try {
            val mediaInfo = if (detectedKind == MediaKind.PLAYLIST) {
                extractPlaylistFast(normalizedUrl)
            } else {
                extractVideoInfoFast(normalizedUrl, detectedKind)
            }
            Result.success(mediaInfo)
        } catch (err: Throwable) {
            if (err is CancellationException) throw err
            val message = err.localizedMessage ?: err.message.orEmpty()
            when {
                isStrictMembersOnlyError(message) -> Result.success(
                    membersOnlyMediaInfo(normalizedUrl, detectedKind)
                )
                DownloadNetworkDiagnostics.isDnsResolutionError(message) -> Result.failure(
                    IllegalStateException(DownloadNetworkDiagnostics.message(hasValidatedInternet()), err)
                )
                isPrivateOrUnavailableError(message) -> Result.failure(
                    IllegalStateException("Este video es privado o no está disponible.", err)
                )
                isUnsupportedUrlError(message) -> Result.failure(
                    IllegalArgumentException("Este sitio todavía no es compatible con el extractor integrado.", err)
                )
                isJsChallengeError(message) -> Result.failure(
                    IllegalStateException(
                        "El sitio no pudo verificar el reproductor. Actualiza yt-dlp o las reglas desde Ajustes.",
                        err
                    )
                )
                else -> Result.failure(err)
            }
        }
    }

    private fun extractVideoInfoFast(url: String, detectedKind: MediaKind): MediaInfo {
        val rules = rulesManager.currentRules()
        val hostOverride = rules.overrideForUrl(url)
        val isYouTube = MediaUrlParser.isYouTubeUrl(url)
        val qjsPath = findQuickJsBinaryPath()
        val primaryClient = if (isYouTube) {
            hostOverride?.extractorArgs ?: "youtube:player_client=${rules.youtubeClients.firstOrNull() ?: "android,web"}"
        } else {
            hostOverride?.extractorArgs
        }

        val attempts = buildList {
            add(primaryClient)
            if (isYouTube && rules.youtubeClients.size > 1) {
                add("youtube:player_client=${rules.youtubeClients[1]}")
            }
            if (isYouTube) add(null)
        }.distinct()

        var lastError: Throwable? = null
        for ((idx, extractorArgs) in attempts.withIndex()) {
            val request = YoutubeDLRequest(url).apply {
                addOption("--dump-single-json")
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--skip-download")
                addOption("--socket-timeout", rules.socketTimeoutSeconds.toString())
                addOption("--retries", "1")
                if (rules.noCheckCertificates) addOption("--no-check-certificates")
                hostOverride?.userAgent?.let { addOption("--user-agent", it) }
                hostOverride?.referer?.let { addOption("--referer", it) }
                if (!qjsPath.isNullOrBlank()) addOption("--js-runtimes", "quickjs:$qjsPath")
                if (!extractorArgs.isNullOrBlank()) addOption("--extractor-args", extractorArgs)
                if (idx > 0 && rules.enableRemoteEjsOnChallenge) {
                    addOption("--remote-components", "ejs:github")
                }
            }
            try {
                val response = YoutubeDL.getInstance().execute(request)
                val rawJson = response.out.trim()
                val parsed = YtDlpMediaInfoParser.parse(url, rawJson, detectedKind)
                // Cache the resolved info JSON so the subsequent download starts immediately without re-extracting
                infoCache.put(
                    url = url,
                    rawJson = rawJson,
                    hasFragmentedStreams = parsed.hasFragmentedStreams,
                    hasProgressiveStreams = parsed.hasProgressiveStreams
                )
                return parsed
            } catch (err: Throwable) {
                if (err is CancellationException) throw err
                lastError = err
                val msg = err.localizedMessage ?: err.message.orEmpty()
                if (isStrictMembersOnlyError(msg) || isPrivateOrUnavailableError(msg) || isUnsupportedUrlError(msg)) {
                    throw err
                }
                if (DownloadNetworkDiagnostics.isDnsResolutionError(msg)) {
                    throw err
                }
            }
        }
        throw lastError ?: IllegalStateException("No se pudo extraer la información del enlace.")
    }

    private fun membersOnlyMediaInfo(url: String, kind: MediaKind): MediaInfo {
        return MediaInfo(
            url = url,
            title = "Contenido solo para miembros",
            channel = Uri.parse(url).host ?: "Fuente de video",
            thumbnailUrl = MediaUrlParser.thumbnailUrlForVideo(url),
            durationLabel = if (kind == MediaKind.LIVE) "EN VIVO" else "--:--",
            kind = kind,
            availability = Availability.MEMBERS_ONLY,
            isPreviewOnly = true,
            availableResolutions = emptyList(),
            audioTracks = emptyList(),
            subtitles = emptyList(),
            membersOnlyReason = "La plataforma requiere una cuenta o membresía autorizada para acceder a este contenido."
        )
    }

    private fun extractPlaylistFast(url: String): MediaInfo {
        val rules = rulesManager.currentRules()
        val request = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--flat-playlist")
            addOption("--no-warnings")
            addOption("--skip-download")
            addOption("--socket-timeout", rules.socketTimeoutSeconds.toString())
            addOption("--retries", "1")
            if (MediaUrlParser.isYouTubeUrl(url)) {
                val client = rules.youtubeClients.firstOrNull() ?: "android,web"
                addOption("--extractor-args", "youtube:player_client=$client")
            }
        }

        val response = YoutubeDL.getInstance().execute(request)
        val json = JSONObject(response.out.trim())
        val entriesArray = json.optJSONArray("entries")
        val entries = mutableListOf<PlaylistEntry>()
        if (entriesArray != null) {
            val limit = minOf(entriesArray.length(), 150)
            for (i in 0 until limit) {
                val item = entriesArray.optJSONObject(i) ?: continue
                val id = item.optString("id").ifBlank { "item_$i" }
                val rawItemUrl = item.optString("webpage_url").ifBlank { item.optString("url") }
                val itemUrl = if (rawItemUrl.startsWith("http")) {
                    rawItemUrl
                } else if (MediaUrlParser.isYouTubeUrl(url)) {
                    "https://www.youtube.com/watch?v=$id"
                } else {
                    continue
                }
                val availRaw = item.optString("availability").lowercase(Locale.ROOT)
                val availability = if (availRaw == "subscriber_only" || availRaw == "premium_only") {
                    Availability.MEMBERS_ONLY
                } else {
                    Availability.PUBLIC
                }
                entries.add(
                    PlaylistEntry(
                        id = id,
                        url = itemUrl,
                        title = item.optString("title").ifBlank { "Video de la lista" },
                        channel = item.optString("uploader").ifBlank {
                            item.optString("channel").ifBlank { "YouTube" }
                        },
                        durationLabel = formatDuration(item.optLong("duration", 0L), false),
                        thumbnailUrl = if (id.length == 11) {
                            "https://i.ytimg.com/vi/$id/hqdefault.jpg"
                        } else {
                            null
                        },
                        availability = availability
                    )
                )
            }
        }

        if (entries.isEmpty()) {
            throw IllegalStateException("No se encontraron videos descargables en esta lista.")
        }

        return MediaInfo(
            url = url,
            title = json.optString("title").ifBlank { "Lista de reproducción" },
            channel = json.optString("uploader").ifBlank {
                json.optString("channel").ifBlank { "YouTube" }
            },
            thumbnailUrl = entries.firstOrNull()?.thumbnailUrl,
            durationLabel = "${entries.size} ítems",
            kind = MediaKind.PLAYLIST,
            availability = Availability.PUBLIC,
            isPreviewOnly = false,
            availableResolutions = MediaInfo.DEFAULT_RESOLUTIONS,
            availableBitrates = MediaInfo.DEFAULT_BITRATES,
            audioTracks = MediaInfo.DEFAULT_AUDIO_TRACKS,
            subtitles = MediaInfo.DEFAULT_SUBTITLES,
            playlistEntries = entries
        )
    }

    suspend fun getTaskById(taskId: Long): DownloadTaskEntity? = taskDao.getById(taskId)

    fun isTaskActionable(status: DownloadStatus): Boolean = status in ACTIVE_DOWNLOAD_STATUSES

    suspend fun enqueueTask(task: DownloadTaskEntity): Long = taskDao.insert(task)

    suspend fun enqueueTasks(tasks: List<DownloadTaskEntity>): List<Long> = taskDao.insertAll(tasks)

    fun setMaxConcurrentDownloads(limit: Int) {
        maxConcurrency = limit.coerceIn(1, 3)
        repoScope.launch { notifySlotWaiters() }
    }

    suspend fun scheduleDownloads(taskIds: List<Long>, wifiOnly: Boolean) {
        if (taskIds.isEmpty()) return
        val workManager = WorkManager.getInstance(context)
        val waitingForWifi = wifiOnly && !hasUnmeteredNetwork()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()

        for (taskId in taskIds) {
            if (waitingForWifi) {
                taskDao.updateStateIfActive(
                    id = taskId,
                    status = DownloadStatus.QUEUED.name,
                    progress = 0,
                    errorMessage = null,
                    progressText = "Esperando Wi-Fi…"
                )
                setLiveProgress(taskId, "Esperando Wi-Fi…")
            }
            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(DownloadWorker.KEY_TASK_ID to taskId))
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .addTag(DownloadWorker.TAG_DOWNLOAD)
                .build()
            workManager.enqueueUniqueWork(
                DownloadWorker.uniqueWorkName(taskId),
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    suspend fun reschedulePendingForNetworkPolicy(wifiOnly: Boolean) {
        val activeIds = taskDao.getActiveTaskIds()
        if (activeIds.isEmpty()) return
        // Only reschedule tasks not actively downloading right now when switching constraints
        val queuedIds = activeIds.filterNot { activeTaskIds.contains(it) }
        if (queuedIds.isNotEmpty()) {
            scheduleDownloads(queuedIds, wifiOnly)
        }
    }

    suspend fun onWorkerCancelled(taskId: Long) {
        clearLiveProgress(taskId)
        val task = taskDao.getById(taskId)
        val processId = task?.remoteJobId ?: "pulso_task_$taskId"
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        if (task != null && task.parsedStatus in ACTIVE_DOWNLOAD_STATUSES) {
            taskDao.updateCancelledIfActive(taskId)
            File(context.cacheDir, "downloads/$taskId").deleteRecursively()
        }
    }

    private suspend fun acquireDownloadSlot() {
        val waiter = slotMutex.withLock {
            if (activeSlots < maxConcurrency) {
                activeSlots++
                return
            }
            CompletableDeferred<Unit>().also { slotWaiters.addLast(it) }
        }
        waiter.await()
    }

    private suspend fun releaseDownloadSlot() {
        slotMutex.withLock {
            activeSlots = (activeSlots - 1).coerceAtLeast(0)
            dispatchWaitersLocked()
        }
    }

    private suspend fun notifySlotWaiters() {
        slotMutex.withLock {
            dispatchWaitersLocked()
        }
    }

    private fun dispatchWaitersLocked() {
        while (activeSlots < maxConcurrency && slotWaiters.isNotEmpty()) {
            val next = slotWaiters.removeFirst()
            activeSlots++
            if (!next.complete(Unit)) {
                activeSlots = (activeSlots - 1).coerceAtLeast(0)
            }
        }
    }

    private fun setLiveProgress(taskId: Long, text: String) {
        _liveProgressInfo.update { current ->
            if (current[taskId] == text) current else current + (taskId to text)
        }
    }

    private fun clearLiveProgress(taskId: Long) {
        _liveProgressInfo.update { current ->
            if (taskId !in current) current else current - taskId
        }
    }

    private suspend fun flushProgressUpdates() {
        val completed = CompletableDeferred<Unit>()
        progressUpdates.send(ProgressUpdate.Barrier(completed))
        completed.await()
    }

    private suspend fun resetProgressForAttempt(taskId: Long, message: String) {
        setLiveProgress(taskId, message)
        val completed = CompletableDeferred<Unit>()
        progressUpdates.send(ProgressUpdate.Reset(taskId, message, completed))
        completed.await()
    }

    private fun hasValidatedInternet(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        return cm.getNetworkCapabilities(network)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun hasUnmeteredNetwork(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    suspend fun executeDownloadTask(
        taskId: Long,
        settings: AppSettings,
        onProgressUpdate: (title: String, progress: Int, text: String, indeterminate: Boolean) -> Unit = { _, _, _, _ -> }
    ): DownloadOutcome = withContext(Dispatchers.IO) {
        setMaxConcurrentDownloads(settings.maxConcurrentDownloads)
        acquireDownloadSlot()
        activeTaskIds.add(taskId)
        try {
            processDownloadJobLocked(taskId, settings, onProgressUpdate)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            Log.e(TAG, "No se pudo completar la descarga de la tarea $taskId.", err)
            taskDao.updateStateIfActive(
                taskId,
                DownloadStatus.FAILED.name,
                0,
                err.localizedMessage ?: "Error al procesar la descarga."
            )
            DownloadOutcome.Failed
        } finally {
            activeTaskIds.remove(taskId)
            clearLiveProgress(taskId)
            releaseDownloadSlot()
        }
    }

    private suspend fun processDownloadJobLocked(
        taskId: Long,
        settings: AppSettings,
        onProgressUpdate: (title: String, progress: Int, text: String, indeterminate: Boolean) -> Unit
    ): DownloadOutcome {
        val task = taskDao.getById(taskId) ?: return DownloadOutcome.PausedOrCancelled
        if (task.parsedStatus == DownloadStatus.MEMBERS_ONLY ||
            task.parsedStatus == DownloadStatus.CANCELLED ||
            task.parsedStatus == DownloadStatus.PAUSED
        ) {
            return DownloadOutcome.PausedOrCancelled
        }

        if (settings.wifiOnly && !hasUnmeteredNetwork()) {
            taskDao.updateStateIfActive(
                id = taskId,
                status = DownloadStatus.QUEUED.name,
                progress = 0,
                errorMessage = null,
                progressText = "Esperando Wi-Fi…"
            )
            setLiveProgress(taskId, "Esperando Wi-Fi…")
            onProgressUpdate(task.title, 0, "Esperando Wi-Fi…", true)
            return DownloadOutcome.RetryLater
        }

        val cachedInfo = infoCache.getValid(task.sourceUrl)
        val prepLabel = if (cachedInfo != null) {
            "Iniciando al instante (caché listo)…"
        } else {
            "Preparando extracción…"
        }
        taskDao.updateStateIfActive(taskId, DownloadStatus.ANALYZING.name, 0, null, prepLabel)
        setLiveProgress(taskId, prepLabel)
        onProgressUpdate(task.title, 0, prepLabel, true)

        val ready = ensureEngineReady()
        if (!ready) {
            val err = (_engineStatus.value as? EngineStatus.Error)?.message
                ?: "No se pudo inicializar el motor integrado."
            taskDao.updateStateIfActive(taskId, DownloadStatus.FAILED.name, 0, err)
            return DownloadOutcome.Failed
        }

        val processId = "pulso_task_$taskId"
        taskDao.updateRemoteJobId(taskId, processId)

        val workDir = File(context.cacheDir, "downloads/$taskId").apply { mkdirs() }
        val rules = rulesManager.currentRules()
        val hostOverride = rules.overrideForUrl(task.sourceUrl)

        val isAudio = task.parsedFormat.isAudio
        val isM4aFast = DownloadRequestBuilder.isM4aTask(task)
        val bitrate = if (isAudio) {
            task.qualityLabel.filter { it.isDigit() }.toIntOrNull() ?: settings.defaultAudioBitrateKbps
        } else {
            settings.defaultAudioBitrateKbps
        }
        val height = if (!isAudio) {
            task.qualityLabel.filter { it.isDigit() }.toIntOrNull() ?: 720
        } else {
            720
        }

        val qjsPath = findQuickJsBinaryPath()
        val isLiveTask = task.parsedMediaKind == MediaKind.LIVE
        var disableJsRuntimeFlags = false
        var disableRemoteComponents = true
        var forceDisableAria2c = false
        var dnsRetryCount = 0

        val strategies = DownloadRequestBuilder.buildStrategies(
            isYouTube = MediaUrlParser.isYouTubeUrl(task.sourceUrl),
            rules = rules,
            hostOverride = hostOverride,
            hasCachedInfo = cachedInfo != null
        )

        var lastError: String? = null

        for ((index, strategy) in strategies.withIndex()) {
            val latestBeforeAttempt = taskDao.getById(taskId)
            if (latestBeforeAttempt == null ||
                latestBeforeAttempt.parsedStatus == DownloadStatus.CANCELLED ||
                latestBeforeAttempt.parsedStatus == DownloadStatus.PAUSED
            ) {
                if (latestBeforeAttempt?.parsedStatus != DownloadStatus.PAUSED) workDir.deleteRecursively()
                return DownloadOutcome.PausedOrCancelled
            }

            val useAria2cForAttempt = DownloadRequestBuilder.shouldUseAria2c(
                rules = rules,
                hostOverride = hostOverride,
                aria2cAvailable = aria2cAvailable,
                isLiveTask = isLiveTask,
                hasFragmentedStreams = cachedInfo?.hasFragmentedStreams ?: false,
                hasProgressiveStreams = cachedInfo?.hasProgressiveStreams ?: true,
                forceDisabled = forceDisableAria2c,
                strategyAllowsAria2c = strategy.allowAria2c
            )

            val request = DownloadRequestBuilder.build(
                task = task,
                workDir = workDir,
                isAudio = isAudio,
                isM4aFast = isM4aFast,
                bitrate = bitrate,
                height = height,
                strategy = strategy,
                rules = rules,
                hostOverride = hostOverride,
                cachedInfoFile = cachedInfo?.infoJsonFile,
                qjsPath = if (disableJsRuntimeFlags) null else qjsPath,
                useRemoteComponents = strategy.useQuickJs &&
                    !disableJsRuntimeFlags &&
                    !disableRemoteComponents &&
                    rules.enableRemoteEjsOnChallenge,
                useAria2c = useAria2cForAttempt,
                forceIpv4 = index > 1
            )

            var lastSavedProgress = -1
            var lastProgressUpdateAt = 0L
            var lastReportedStatus: String? = null
            try {
                val startHint = when {
                    strategy.useCachedInfoJson && useAria2cForAttempt -> "Descarga segmentada (aria2c)…"
                    strategy.useCachedInfoJson -> "Descarga por fragmentos paralelos…"
                    else -> latestBeforeAttempt.progressText ?: "Descargando…"
                }
                taskDao.updateStateIfActive(
                    taskId,
                    DownloadStatus.DOWNLOADING.name,
                    0,
                    errorMessage = null,
                    progressText = startHint
                )
                setLiveProgress(taskId, startHint)
                onProgressUpdate(task.title, 0, startHint, true)

                YoutubeDL.getInstance().execute(request, processId) { progress, etaSeconds, line ->
                    val pct = progress.toInt().coerceIn(0, 100)
                    val isConverting = line.contains("[ExtractAudio]", ignoreCase = true) ||
                        line.contains("[Merger]", ignoreCase = true) ||
                        line.contains("[EmbedSubtitle]", ignoreCase = true) ||
                        line.contains("[ffmpeg]", ignoreCase = true)
                    val nextStatus = if (isConverting) DownloadStatus.CONVERTING.name else DownloadStatus.DOWNLOADING.name
                    val now = System.currentTimeMillis()
                    val shouldReport = nextStatus != lastReportedStatus ||
                        (!isConverting && (pct >= lastSavedProgress + 1 || now - lastProgressUpdateAt >= 900))
                    if (shouldReport) {
                        val displayText = if (isConverting) {
                            when {
                                isAudio && isM4aFast -> "Empaquetando M4A sin recodificar…"
                                isAudio -> "Convirtiendo audio a MP3…"
                                line.contains("[EmbedSubtitle]", ignoreCase = true) -> "Incrustando subtítulos…"
                                else -> "Uniendo video y audio (sin recodificar)…"
                            }
                        } else {
                            DownloadProgressFormatter.format(line, etaSeconds) ?: "Descargando… $pct%"
                        }
                        setLiveProgress(taskId, displayText)
                        progressUpdates.trySend(
                            ProgressUpdate.Report(
                                taskId = taskId,
                                status = nextStatus,
                                progress = pct,
                                progressText = displayText
                            )
                        )
                        onProgressUpdate(task.title, pct, displayText, isConverting)
                        lastSavedProgress = maxOf(lastSavedProgress, pct)
                        lastProgressUpdateAt = now
                        lastReportedStatus = nextStatus
                    }
                }

                flushProgressUpdates()
                val latestAfter = taskDao.getById(taskId)
                if (latestAfter == null ||
                    latestAfter.parsedStatus == DownloadStatus.CANCELLED ||
                    latestAfter.parsedStatus == DownloadStatus.PAUSED
                ) {
                    if (latestAfter?.parsedStatus != DownloadStatus.PAUSED) workDir.deleteRecursively()
                    return DownloadOutcome.PausedOrCancelled
                }

                val producedFiles = workDir.listFiles()?.filter { it.isFile }.orEmpty()
                if (producedFiles.isEmpty()) {
                    lastError = "No se generó ningún archivo de salida."
                    if (strategy.useCachedInfoJson) infoCache.invalidate(task.sourceUrl)
                    if (index < strategies.lastIndex) {
                        resetProgressForAttempt(taskId, "Reintentando con otro formato…")
                    }
                    continue
                }

                val targetExt = when {
                    isM4aFast -> "m4a"
                    isAudio -> "mp3"
                    else -> "mp4"
                }
                val outputFile = producedFiles.firstOrNull { it.extension.equals(targetExt, ignoreCase = true) }
                    ?: producedFiles.filterNot { isSubtitleFile(it) }.maxByOrNull { it.length() }
                    ?: producedFiles.first()

                val mime = MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(outputFile.extension.lowercase(Locale.ROOT))
                    ?: when {
                        outputFile.extension.equals("m4a", ignoreCase = true) -> "audio/mp4"
                        isAudio -> "audio/mpeg"
                        else -> "video/mp4"
                    }

                saveFileToMediaStore(taskId, outputFile, sanitizeFileName(outputFile.name), mime)

                if (!isAudio && !task.subtitleLanguage.isNullOrBlank() && !task.embedSubtitles) {
                    producedFiles.filter { isSubtitleFile(it) && it != outputFile }.forEach { subFile ->
                        runCatching {
                            val subMime = MimeTypeMap.getSingleton()
                                .getMimeTypeFromExtension(subFile.extension.lowercase(Locale.ROOT))
                                ?: "application/x-subrip"
                            writeFileToStorage(subFile, sanitizeFileName(subFile.name), subMime)
                        }
                    }
                }

                workDir.deleteRecursively()
                return DownloadOutcome.Completed
            } catch (err: Throwable) {
                if (err is CancellationException) throw err
                flushProgressUpdates()
                val latestOnErr = taskDao.getById(taskId)
                if (latestOnErr == null ||
                    latestOnErr.parsedStatus == DownloadStatus.CANCELLED ||
                    latestOnErr.parsedStatus == DownloadStatus.PAUSED
                ) {
                    if (latestOnErr?.parsedStatus != DownloadStatus.PAUSED) workDir.deleteRecursively()
                    return DownloadOutcome.PausedOrCancelled
                }

                val msg = err.localizedMessage ?: err.message ?: "Error al procesar la descarga."
                lastError = msg

                if (strategy.useCachedInfoJson) {
                    infoCache.invalidate(task.sourceUrl)
                }

                if (isStrictMembersOnlyError(msg)) {
                    workDir.deleteRecursively()
                    taskDao.updateStateIfActive(
                        taskId,
                        DownloadStatus.MEMBERS_ONLY.name,
                        0,
                        "La plataforma requiere una membresía activa para descargar este contenido."
                    )
                    return DownloadOutcome.MembersOnly
                }

                if (isPrivateOrUnavailableError(msg)) {
                    workDir.deleteRecursively()
                    taskDao.updateStateIfActive(
                        taskId,
                        DownloadStatus.FAILED.name,
                        0,
                        "Este video es privado o no está disponible."
                    )
                    return DownloadOutcome.Failed
                }

                if (DownloadNetworkDiagnostics.isDnsResolutionError(msg)) {
                    if (dnsRetryCount >= 2 || index >= strategies.lastIndex) {
                        workDir.deleteRecursively()
                        taskDao.updateStateIfActive(
                            taskId,
                            DownloadStatus.QUEUED.name,
                            0,
                            DownloadNetworkDiagnostics.message(hasValidatedInternet()),
                            "Reintentando automáticamente al recuperar red…"
                        )
                        return DownloadOutcome.RetryLater
                    }
                    forceDisableAria2c = true
                    dnsRetryCount++
                    resetProgressForAttempt(taskId, "Reintentando conexión DNS · intento $dnsRetryCount/2")
                    delay(500L * dnsRetryCount)
                    continue
                }

                if (isUnknownOptionError(msg)) {
                    val lower = msg.lowercase(Locale.ROOT)
                    if (lower.contains("remote-components")) {
                        disableRemoteComponents = true
                    } else if (lower.contains("js-runtimes")) {
                        disableJsRuntimeFlags = true
                        disableRemoteComponents = true
                    }
                    if (autoUpdatedThisSession.compareAndSet(false, true)) {
                        resetProgressForAttempt(taskId, "Actualizando el extractor…")
                        val updateResult = updateEngineBinary(forceNightly = true)
                        if (updateResult.isFailure) {
                            autoUpdatedThisSession.set(false)
                        } else {
                            disableJsRuntimeFlags = false
                            disableRemoteComponents = false
                        }
                    }
                    if (index < strategies.lastIndex) {
                        resetProgressForAttempt(taskId, "Reintentando con otro cliente…")
                    }
                    continue
                }

                if (isAria2cError(msg) && !forceDisableAria2c) {
                    forceDisableAria2c = true
                    resetProgressForAttempt(taskId, "Cambiando a fragmentos nativos…")
                    continue
                }

                val isForbidden = isHttp403Error(msg)
                val shouldRetryWithFallback = strategy.useCachedInfoJson ||
                    isForbidden ||
                    isFormatNotAvailableError(msg) ||
                    isJsChallengeError(msg)

                if (shouldRetryWithFallback) {
                    if (isForbidden && !strategy.useCachedInfoJson) {
                        clearYtDlpCache()
                        forceDisableAria2c = true
                    }
                    if ((isJsChallengeError(msg) || isForbidden) && rules.enableRemoteEjsOnChallenge) {
                        disableRemoteComponents = false
                    }
                    if (index < strategies.lastIndex) {
                        val hint = if (strategy.useCachedInfoJson) {
                            "Renovando enlace del video…"
                        } else {
                            "Reintentando con otro cliente…"
                        }
                        resetProgressForAttempt(taskId, hint)
                    }
                    continue
                }

                break
            }
        }

        workDir.deleteRecursively()
        val finalMsg = when {
            lastError != null && DownloadNetworkDiagnostics.isDnsResolutionError(lastError) ->
                DownloadNetworkDiagnostics.message(hasValidatedInternet())
            lastError != null && isHttp403Error(lastError) ->
                "El servidor devolvió HTTP 403. Actualiza yt-dlp o las reglas en Ajustes e inténtalo de nuevo."
            lastError != null && isFormatNotAvailableError(lastError) ->
                "No se encontró un formato compatible para este video. Actualiza yt-dlp e inténtalo de nuevo."
            lastError != null && isJsChallengeError(lastError) ->
                "No se pudo resolver la verificación del reproductor. Actualiza yt-dlp o las reglas en Ajustes."
            else -> (lastError ?: "No se pudo completar la descarga.").take(220)
        }
        taskDao.updateStateIfActive(taskId, DownloadStatus.FAILED.name, 0, finalMsg)
        return DownloadOutcome.Failed
    }

    private fun findQuickJsBinaryPath(): String? {
        val libDir = context.applicationInfo.nativeLibraryDir ?: return null
        val candidate = File(libDir, "libqjs.so")
        return candidate.takeIf { it.exists() }?.absolutePath
    }

    private suspend fun saveFileToMediaStore(
        taskId: Long,
        sourceFile: File,
        fileName: String,
        mimeType: String
    ) {
        val fileSize = sourceFile.length()
        val savedUri = writeFileToStorage(sourceFile, fileName, mimeType)

        val completed = taskDao.markCompletedIfActive(
            id = taskId,
            status = DownloadStatus.COMPLETED.name,
            localUri = savedUri.toString(),
            mimeType = mimeType,
            fileName = fileName,
            sizeBytes = fileSize
        )
        if (completed == 0) {
            runCatching { context.contentResolver.delete(savedUri, null, null) }
            runCatching { if (savedUri.scheme == "file") File(savedUri.path.orEmpty()).delete() }
        }
    }

    private fun writeFileToStorage(
        sourceFile: File,
        fileName: String,
        mimeType: String
    ): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/PulsoMedia")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val savedUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("No se pudo crear el archivo en Descargas/PulsoMedia")
            try {
                resolver.openOutputStream(savedUri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out, bufferSize = 256 * 1024) }
                } ?: throw IllegalStateException("No se pudo escribir el archivo en Descargas")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(savedUri, values, null, null)
                return savedUri
            } catch (e: Throwable) {
                runCatching { resolver.delete(savedUri, null, null) }
                throw e
            }
        } else {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            val dir = File(baseDir, "PulsoMedia")
            if (!dir.exists()) dir.mkdirs()
            val dest = File(dir, fileName)
            FileOutputStream(dest).use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out, bufferSize = 64 * 1024) }
            }
            return FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                dest
            )
        }
    }

    private fun isSubtitleFile(file: File): Boolean {
        val ext = file.extension.lowercase(Locale.ROOT)
        return ext == "srt" || ext == "vtt" || ext == "ass" || ext == "ttml"
    }

    suspend fun cancelTask(taskId: Long) {
        clearLiveProgress(taskId)
        val task = taskDao.getById(taskId)
        val processId = task?.remoteJobId ?: "pulso_task_$taskId"
        taskDao.updateCancelledIfActive(taskId)
        WorkManager.getInstance(context).cancelUniqueWork(DownloadWorker.uniqueWorkName(taskId))
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        File(context.cacheDir, "downloads/$taskId").deleteRecursively()
    }

    suspend fun pauseTask(taskId: Long) {
        clearLiveProgress(taskId)
        val task = taskDao.getById(taskId) ?: return
        if (taskDao.updatePausedIfActive(taskId) > 0) {
            val processId = task.remoteJobId ?: "pulso_task_$taskId"
            WorkManager.getInstance(context).cancelUniqueWork(DownloadWorker.uniqueWorkName(taskId))
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        }
    }

    suspend fun resumeTask(taskId: Long): Boolean = taskDao.resumePaused(taskId) > 0

    suspend fun deleteTask(taskId: Long) {
        clearLiveProgress(taskId)
        val task = taskDao.getById(taskId)
        val processId = task?.remoteJobId ?: "pulso_task_$taskId"
        taskDao.updateCancelledIfActive(taskId)
        WorkManager.getInstance(context).cancelUniqueWork(DownloadWorker.uniqueWorkName(taskId))
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        File(context.cacheDir, "downloads/$taskId").deleteRecursively()
        taskDao.deleteById(taskId)
    }

    suspend fun resetForRetry(taskId: Long): Boolean {
        if (activeTaskIds.contains(taskId)) return false
        return taskDao.resetForRetry(taskId) > 0
    }

    private fun isHttp403Error(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("http error 403") ||
            lowered.contains("403 forbidden") ||
            lowered.contains("error 403") ||
            lowered.contains("status 403") ||
            lowered.contains("forbidden")
    }

    private fun isFormatNotAvailableError(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("requested format is not available") ||
            lowered.contains("no video formats found") ||
            lowered.contains("only images are available")
    }

    private fun isUnknownOptionError(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("no such option") ||
            lowered.contains("unrecognized arguments")
    }

    private fun isUnsupportedUrlError(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("unsupported url") ||
            lowered.contains("no suitable extractor") ||
            lowered.contains("no matching extractor")
    }

    private fun isAria2cError(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("aria2c") ||
            lowered.contains("external downloader") ||
            lowered.contains("libaria2c")
    }

    private fun isJsChallengeError(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("n challenge") ||
            lowered.contains("signature solving failed") ||
            lowered.contains("javascript runtime") ||
            lowered.contains("js runtime") ||
            lowered.contains("ejs")
    }

    private fun isStrictMembersOnlyError(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("members-only") ||
            lowered.contains("members only") ||
            lowered.contains("join this channel") ||
            lowered.contains("channel's members") ||
            lowered.contains("available to members")
    }

    private fun isPrivateOrUnavailableError(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("private video") || lowered.contains("video unavailable")
    }

    private fun formatDuration(seconds: Long, isLive: Boolean): String {
        if (isLive) return "EN VIVO"
        if (seconds <= 0L) return "--:--"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    private fun sanitizeFileName(raw: String): String {
        return raw.replace(Regex("""[\\/:*?"<>|]"""), "_").take(120).ifBlank { "pulso_media" }
    }
}
