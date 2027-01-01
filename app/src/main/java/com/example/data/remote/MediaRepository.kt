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
import androidx.work.OutOfQuotaPolicy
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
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

private sealed interface NativeAttemptOutcome {
    data class Handled(val outcome: DownloadOutcome) : NativeAttemptOutcome
    data class Fallback(val reason: String) : NativeAttemptOutcome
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
    private val activeNativeJobs = ConcurrentHashMap<Long, Job>()
    private val inFlightOutcomes = ConcurrentHashMap<Long, CompletableDeferred<DownloadOutcome>>()
    private val progressListeners = ConcurrentHashMap<Long, (String, Int, String, Boolean) -> Unit>()
    private val lookaheadInFlight = ConcurrentHashMap.newKeySet<String>()
    private val infoCache = MediaInfoCache(context.cacheDir)
    private val innerTubeClient = InnerTubeClient()
    private val rangeDownloader = ParallelRangeDownloader()
    private val autoUpdatedThisSession = AtomicBoolean(false)
    private val jsRuntimeSupported = AtomicBoolean(true)
    private val remoteComponentsSupported = AtomicBoolean(true)

    @Volatile
    private var maxConcurrency = 2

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
            pruneOrphanedCacheDirs()
            infoCache.pruneExpired()
            launch { innerTubeClient.warmUp() }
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

    /**
     * Lightweight background prefetch using native InnerTube ONLY (never spawns yt-dlp Python
     * or downloads media bytes). Used on ACTION_SEND and debounced URL paste.
     */
    suspend fun prefetchYouTubeInfo(url: String): Result<MediaInfo> = withContext(Dispatchers.IO) {
        val normalizedUrl = url.trim()
        val rules = rulesManager.currentRules()
        if (!rules.innertubeEnabled || !MediaUrlParser.isYouTubeUrl(normalizedUrl)) {
            return@withContext Result.failure(UnsupportedOperationException("No aplicable para prefetch nativo."))
        }
        val detectedKind = MediaUrlParser.detectKind(normalizedUrl)
        if (detectedKind == MediaKind.PLAYLIST) {
            val playlistId = MediaUrlParser.extractPlaylistId(normalizedUrl)
                ?: return@withContext Result.failure(IllegalArgumentException("Sin ID de playlist."))
            val startedMs = System.currentTimeMillis()
            return@withContext innerTubeClient.fetchPlaylist(playlistId).map { page ->
                MediaInfo(
                    url = normalizedUrl,
                    title = page.title,
                    channel = page.author,
                    thumbnailUrl = page.entries.firstOrNull()?.thumbnailUrl,
                    durationLabel = "${page.entries.size} ítems",
                    kind = MediaKind.PLAYLIST,
                    availability = Availability.PUBLIC,
                    isPreviewOnly = false,
                    availableResolutions = MediaInfo.DEFAULT_RESOLUTIONS,
                    availableBitrates = MediaInfo.DEFAULT_BITRATES,
                    audioTracks = MediaInfo.DEFAULT_AUDIO_TRACKS,
                    subtitles = MediaInfo.DEFAULT_SUBTITLES,
                    playlistEntries = page.entries,
                    usedNativeEngine = true,
                    resolutionLatencyMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                )
            }
        }
        if (detectedKind == MediaKind.LIVE) {
            return@withContext Result.failure(UnsupportedOperationException("Directo usa respaldo yt-dlp."))
        }
        val videoId = MediaUrlParser.extractVideoId(normalizedUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("Sin ID de video."))
        innerTubeClient.resolvePlayer(videoId, rules).mapCatching { playerResult ->
            if (playerResult.isUnavailable && !playerResult.isMembersOnly) {
                throw IllegalStateException(playerResult.unavailableReason ?: "Video no disponible.")
            }
            if (!playerResult.isMembersOnly && !playerResult.hasDirectStreams) {
                throw IllegalStateException("Sin flujos directos en InnerTube.")
            }
            if (playerResult.hasDirectStreams) {
                val warmUrl = playerResult.streams.firstOrNull { it.isDirect && !it.url.isNullOrBlank() }?.url
                if (warmUrl != null) {
                    repoScope.launch { innerTubeClient.warmCdnHost(warmUrl) }
                }
            }
            InnerTubeParser.toMediaInfo(normalizedUrl, playerResult).copy(
                usedNativeEngine = true,
                resolutionLatencyMs = playerResult.latencyMs
            )
        }
    }

    suspend fun fetchMediaInfo(url: String): Result<MediaInfo> = withContext(Dispatchers.IO) {
        val normalizedUrl = url.trim()
        if (!MediaUrlParser.isValidMediaUrl(normalizedUrl)) {
            return@withContext Result.failure(
                IllegalArgumentException("Pega un enlace HTTP o HTTPS de un sitio compatible.")
            )
        }

        val detectedKind = MediaUrlParser.detectKind(normalizedUrl)
        val rules = rulesManager.currentRules()

        // Fast native InnerTube path for YouTube videos & playlists (300-600 ms vs 5-15 s cold Python)
        if (rules.innertubeEnabled && MediaUrlParser.isYouTubeUrl(normalizedUrl) && detectedKind != MediaKind.LIVE) {
            val nativeAttempt = prefetchYouTubeInfo(normalizedUrl)
            if (nativeAttempt.isSuccess) {
                return@withContext nativeAttempt
            }
            Log.d(TAG, "InnerTube falló o sin flujos directos (${nativeAttempt.exceptionOrNull()?.message}), usando respaldo yt-dlp.")
        }

        if (!ensureEngineReady()) {
            val message = (_engineStatus.value as? EngineStatus.Error)?.message
                ?: "No se pudo inicializar el extractor local."
            return@withContext Result.failure(IllegalStateException(message))
        }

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
            hostOverride?.extractorArgs ?: DownloadRequestBuilder.normalizeClientArg(rules.youtubeClients.firstOrNull())
        } else {
            hostOverride?.extractorArgs
        }
        val fallbackClient = if (isYouTube) {
            rules.youtubeClients
                .map { DownloadRequestBuilder.normalizeClientArg(it) }
                .firstOrNull { it != primaryClient }
                ?: if (primaryClient != null) null else "youtube:player_client=web_embedded,web,tv"
        } else {
            null
        }

        // At most 2 extraction attempts: native default first, then 1 fallback
        val attempts = buildList {
            add(primaryClient)
            if (isYouTube && fallbackClient != primaryClient) {
                add(fallbackClient)
            }
        }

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
                if (jsRuntimeSupported.get() && !qjsPath.isNullOrBlank()) {
                    addOption("--js-runtimes", "quickjs:$qjsPath")
                }
                if (!extractorArgs.isNullOrBlank()) addOption("--extractor-args", extractorArgs)
                if (idx > 0 && remoteComponentsSupported.get() && rules.enableRemoteEjsOnChallenge) {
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
                if (isUnknownOptionError(msg)) {
                    val lower = msg.lowercase(Locale.ROOT)
                    if (lower.contains("remote-components")) remoteComponentsSupported.set(false)
                    if (lower.contains("js-runtimes")) {
                        jsRuntimeSupported.set(false)
                        remoteComponentsSupported.set(false)
                    }
                    continue
                }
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
                DownloadRequestBuilder.normalizeClientArg(rules.youtubeClients.firstOrNull())?.let {
                    addOption("--extractor-args", it)
                }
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

    suspend fun scheduleDownloads(
        taskIds: List<Long>,
        wifiOnly: Boolean,
        settings: AppSettings? = null
    ) {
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
            } else if (settings != null) {
                // Immediate in-process launch cuts WorkManager/JobScheduler startup latency (< 100ms)
                repoScope.launch {
                    executeDownloadTask(taskId, settings)
                }
            }
            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(DownloadWorker.KEY_TASK_ID to taskId))
                .setConstraints(constraints)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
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
        activeNativeJobs.remove(taskId)?.cancel()
        val task = taskDao.getById(taskId)
        val processId = task?.remoteJobId ?: "pulso_task_$taskId"
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        if (task != null && task.parsedStatus in ACTIVE_DOWNLOAD_STATUSES) {
            taskDao.updateCancelledIfActive(taskId)
            File(context.cacheDir, "downloads/$taskId").deleteRecursively()
        }
    }

    private fun triggerLookaheadForNextTasks(currentTaskId: Long) {
        val rules = rulesManager.currentRules()
        if (!rules.innertubeEnabled) return
        val lookaheadLimit = rules.lookaheadCount.coerceIn(1, 5)
        repoScope.launch {
            runCatching {
                val upcoming = taskDao.getQueuedTasks(currentTaskId, lookaheadLimit)
                for (nextTask in upcoming) {
                    if (nextTask.parsedMediaKind == MediaKind.LIVE) continue
                    if (!MediaUrlParser.isYouTubeUrl(nextTask.sourceUrl)) continue
                    val videoId = MediaUrlParser.extractVideoId(nextTask.sourceUrl) ?: continue
                    if (innerTubeClient.cache.getValidPlayer(videoId) != null) continue
                    if (!lookaheadInFlight.add(videoId)) continue
                    try {
                        innerTubeClient.resolvePlayer(videoId, rules)
                    } finally {
                        lookaheadInFlight.remove(videoId)
                    }
                }
            }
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
        progressListeners[taskId] = onProgressUpdate

        val newDeferred = CompletableDeferred<DownloadOutcome>()
        val existing = inFlightOutcomes.putIfAbsent(taskId, newDeferred)
        if (existing != null) {
            // Task is already executing in-process; attach notification listener and await completion
            return@withContext try {
                existing.await()
            } finally {
                progressListeners.remove(taskId, onProgressUpdate)
            }
        }

        setMaxConcurrentDownloads(settings.maxConcurrentDownloads)
        acquireDownloadSlot()
        activeTaskIds.add(taskId)
        val combinedProgress: (String, Int, String, Boolean) -> Unit = { title, pct, text, ind ->
            progressListeners[taskId]?.invoke(title, pct, text, ind)
        }
        try {
            val outcome = processDownloadJobLocked(taskId, settings, combinedProgress)
            newDeferred.complete(outcome)
            outcome
        } catch (cancelled: CancellationException) {
            newDeferred.cancel(cancelled)
            throw cancelled
        } catch (err: Exception) {
            Log.e(TAG, "No se pudo completar la descarga de la tarea $taskId.", err)
            val errMsg = if (isOutOfSpaceError(err)) {
                buildStorageErrorMessage(err)
            } else {
                err.localizedMessage ?: "Error al procesar la descarga."
            }
            taskDao.updateStateIfActive(
                taskId,
                DownloadStatus.FAILED.name,
                0,
                errMsg
            )
            newDeferred.complete(DownloadOutcome.Failed)
            DownloadOutcome.Failed
        } finally {
            inFlightOutcomes.remove(taskId, newDeferred)
            progressListeners.remove(taskId)
            activeTaskIds.remove(taskId)
            clearLiveProgress(taskId)
            releaseDownloadSlot()
            repoScope.launch { pruneOrphanedCacheDirs() }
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

        val rules = rulesManager.currentRules()
        val workDir = File(context.cacheDir, "downloads/$taskId").apply { mkdirs() }
        val isAudio = task.parsedFormat.isAudio
        val isM4aFast = DownloadRequestBuilder.isM4aTask(task)
        val isLiveTask = task.parsedMediaKind == MediaKind.LIVE
        val height = if (!isAudio) {
            task.qualityLabel.filter { it.isDigit() }.toIntOrNull() ?: 720
        } else {
            720
        }

        // Sliding-window lookahead: warm up the next 2-3 queued YouTube tasks while this one runs
        triggerLookaheadForNextTasks(taskId)

        // Native InnerTube + Parallel Range + MediaMuxer/FFmpeg fast path (no Python cold start!)
        var fallbackReason: String? = null
        if (rules.innertubeEnabled && MediaUrlParser.isYouTubeUrl(task.sourceUrl) && !isLiveTask) {
            when (
                val nativeResult = tryNativeDownload(
                    task = task,
                    workDir = workDir,
                    rules = rules,
                    settings = settings,
                    isAudio = isAudio,
                    isM4aFast = isM4aFast,
                    height = height,
                    isLiveTask = isLiveTask,
                    onProgressUpdate = onProgressUpdate
                )
            ) {
                is NativeAttemptOutcome.Handled -> return nativeResult.outcome
                is NativeAttemptOutcome.Fallback -> fallbackReason = nativeResult.reason
            }
        }

        val cachedInfo = infoCache.getValid(task.sourceUrl)
        val reasonSuffix = fallbackReason?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        val prepLabel = if (cachedInfo != null) {
            "Respaldo yt-dlp$reasonSuffix · caché listo…"
        } else {
            "Respaldo yt-dlp$reasonSuffix · preparando…"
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

        val hostOverride = rules.overrideForUrl(task.sourceUrl)
        val bitrate = if (isAudio) {
            task.qualityLabel.filter { it.isDigit() }.toIntOrNull() ?: settings.defaultAudioBitrateKbps
        } else {
            settings.defaultAudioBitrateKbps
        }

        val qjsPath = findQuickJsBinaryPath()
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
                hasProgressiveStreams = cachedInfo?.hasProgressiveStreams ?: false,
                isProtocolKnown = cachedInfo != null,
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
                qjsPath = if (jsRuntimeSupported.get()) qjsPath else null,
                useRemoteComponents = strategy.useQuickJs &&
                    jsRuntimeSupported.get() &&
                    remoteComponentsSupported.get() &&
                    index > 0 &&
                    rules.enableRemoteEjsOnChallenge,
                useAria2c = useAria2cForAttempt,
                forceIpv4 = false
            )

            var lastSavedProgress = -1
            var lastProgressUpdateAt = 0L
            var lastReportedStatus: String? = null
            try {
                val startHint = when {
                    strategy.useCachedInfoJson -> "Respaldo yt-dlp · iniciando desde caché…"
                    index == 0 -> "Respaldo yt-dlp$reasonSuffix · conectando…"
                    else -> "Respaldo yt-dlp · probando alternativa…"
                }
                taskDao.updateStateIfActive(
                    taskId,
                    DownloadStatus.ANALYZING.name,
                    0,
                    errorMessage = null,
                    progressText = startHint
                )
                setLiveProgress(taskId, startHint)
                onProgressUpdate(task.title, 0, startHint, true)

                var sawTransferBytes = false
                YoutubeDL.getInstance().execute(request, processId) { progress, etaSeconds, line ->
                    val pct = progress.toInt().coerceIn(0, 100)
                    val isConverting = line.contains("[ExtractAudio]", ignoreCase = true) ||
                        line.contains("[Merger]", ignoreCase = true) ||
                        line.contains("[EmbedSubtitle]", ignoreCase = true) ||
                        line.contains("[ffmpeg]", ignoreCase = true)
                    val speedEta = DownloadProgressFormatter.format(line, etaSeconds)
                    if (pct > 0 || speedEta != null) sawTransferBytes = true
                    val nextStatus = when {
                        isConverting -> DownloadStatus.CONVERTING.name
                        sawTransferBytes -> DownloadStatus.DOWNLOADING.name
                        else -> DownloadStatus.ANALYZING.name
                    }
                    val now = System.currentTimeMillis()
                    val shouldReport = nextStatus != lastReportedStatus ||
                        (!isConverting && (pct >= lastSavedProgress + 1 || now - lastProgressUpdateAt >= 750))
                    if (shouldReport) {
                        val displayText = if (isConverting) {
                            when {
                                isAudio && isM4aFast -> "Empaquetando M4A sin recodificar…"
                                isAudio -> "Convirtiendo audio a MP3…"
                                line.contains("[EmbedSubtitle]", ignoreCase = true) -> "Incrustando subtítulos…"
                                else -> "Uniendo MP4 (sin recodificar)…"
                            }
                        } else if (speedEta != null) {
                            "Respaldo yt-dlp · $speedEta"
                        } else if (pct > 0) {
                            "Respaldo yt-dlp · $pct%"
                        } else {
                            val stage = DownloadProgressFormatter.formatStage(line) ?: "preparando flujo…"
                            "Respaldo yt-dlp$reasonSuffix · $stage"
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
                        onProgressUpdate(task.title, pct, displayText, isConverting || !sawTransferBytes)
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

                // Remove non-output temp fragments before writing to MediaStore to free internal cache space
                producedFiles.filter { it != outputFile && !isSubtitleFile(it) }.forEach {
                    runCatching { it.delete() }
                }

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
                        remoteComponentsSupported.set(false)
                    } else if (lower.contains("js-runtimes")) {
                        jsRuntimeSupported.set(false)
                        remoteComponentsSupported.set(false)
                    }
                    if (autoUpdatedThisSession.compareAndSet(false, true)) {
                        resetProgressForAttempt(taskId, "Actualizando yt-dlp…")
                        val updateResult = updateEngineBinary(forceNightly = true)
                        if (updateResult.isFailure) {
                            autoUpdatedThisSession.set(false)
                        } else {
                            jsRuntimeSupported.set(true)
                            remoteComponentsSupported.set(true)
                        }
                    }
                    if (index < strategies.lastIndex) {
                        resetProgressForAttempt(taskId, "Probando respaldo único…")
                    }
                    continue
                }

                if (isAria2cError(msg) && !forceDisableAria2c) {
                    forceDisableAria2c = true
                    resetProgressForAttempt(taskId, "Cambiando a descarga directa…")
                    continue
                }

                val isForbidden = isHttp403Error(msg)
                val shouldRetryWithFallback = index < strategies.lastIndex && (
                    strategy.useCachedInfoJson ||
                        isForbidden ||
                        isFormatNotAvailableError(msg) ||
                        isJsChallengeError(msg)
                    )

                if (shouldRetryWithFallback) {
                    forceDisableAria2c = true
                    val hint = if (strategy.useCachedInfoJson) {
                        "Renovando enlace una vez…"
                    } else {
                        "Probando respaldo único…"
                    }
                    resetProgressForAttempt(taskId, hint)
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

    /**
     * Attempts ultra-fast native download via InnerTube + Parallel HTTP Range + MediaMuxer.
     * Returns null when the task should seamlessly fall back to yt-dlp/FFmpeg.
     */
    private suspend fun tryNativeDownload(
        task: DownloadTaskEntity,
        workDir: File,
        rules: ExtractionRules,
        settings: AppSettings,
        isAudio: Boolean,
        isM4aFast: Boolean,
        height: Int,
        isLiveTask: Boolean,
        onProgressUpdate: (title: String, progress: Int, text: String, indeterminate: Boolean) -> Unit
    ): NativeAttemptOutcome {
        val taskId = task.id
        val videoId = MediaUrlParser.extractVideoId(task.sourceUrl)
            ?: return NativeAttemptOutcome.Fallback("sin videoId")
        val includeSubtitles = !isAudio && !task.subtitleLanguage.isNullOrBlank()
        if (includeSubtitles) return NativeAttemptOutcome.Fallback("subtítulos")

        val cached = innerTubeClient.cache.getValidPlayer(videoId)
        val initialLabel = if (cached != null) {
            "Rápido nativo · iniciando al instante…"
        } else {
            "Rápido nativo · resolviendo…"
        }
        taskDao.updateStateIfActive(taskId, DownloadStatus.ANALYZING.name, 0, null, initialLabel)
        setLiveProgress(taskId, initialLabel)
        onProgressUpdate(task.title, 0, initialLabel, true)

        val excludedClients = mutableSetOf<String>()
        for (attempt in 0..1) {
            val latestBefore = taskDao.getById(taskId)
            if (latestBefore == null ||
                latestBefore.parsedStatus == DownloadStatus.CANCELLED ||
                latestBefore.parsedStatus == DownloadStatus.PAUSED
            ) {
                if (latestBefore?.parsedStatus != DownloadStatus.PAUSED) workDir.deleteRecursively()
                return NativeAttemptOutcome.Handled(DownloadOutcome.PausedOrCancelled)
            }

            val bypassCache = attempt > 0
            val resolveResult = innerTubeClient.resolvePlayer(
                videoId = videoId,
                rules = rules,
                bypassCache = bypassCache,
                excludedClients = excludedClients
            )
            val playerResult = resolveResult.getOrElse { err ->
                val shortErr = err.message?.take(36).orEmpty().ifBlank { "error red" }
                return NativeAttemptOutcome.Fallback(shortErr)
            }

            if (playerResult.isMembersOnly) {
                workDir.deleteRecursively()
                taskDao.updateStateIfActive(
                    taskId,
                    DownloadStatus.MEMBERS_ONLY.name,
                    0,
                    "La plataforma requiere una membresía activa para descargar este contenido."
                )
                return NativeAttemptOutcome.Handled(DownloadOutcome.MembersOnly)
            }
            if (playerResult.isUnavailable) {
                return NativeAttemptOutcome.Fallback("no disponible")
            }

            // Route both M4A and MP3 through fast native audio download; MP3 transcodes locally via FFmpeg
            val decision = InnerTubeParser.chooseNativePlan(
                result = playerResult,
                isAudio = isAudio,
                isM4aFast = isM4aFast || isAudio,
                targetHeight = height,
                audioTrackLabel = task.audioTrackLabel,
                includeSubtitles = includeSubtitles,
                isLiveTask = isLiveTask
            )

            val plan = when (decision) {
                is NativeRouteDecision.NativeDirect -> decision.plan
                is NativeRouteDecision.FallbackYtDlp -> {
                    Log.d(TAG, "Delegando tarea $taskId a respaldo yt-dlp: ${decision.reason}")
                    return NativeAttemptOutcome.Fallback(decision.reason)
                }
            }

            val startText = "Rápido nativo (${plan.clientName}) · conectando…"
            taskDao.updateStateIfActive(taskId, DownloadStatus.DOWNLOADING.name, 0, null, startText)
            setLiveProgress(taskId, startText)
            onProgressUpdate(playerResult.title.ifBlank { task.title }, 0, startText, plan.expectedTotalBytes <= 0L)

            var lastDbReportAt = 0L
            var lastDbPct = -1
            val downloadResult = try {
                coroutineScope {
                    val currentJob = coroutineContext[Job]
                    if (currentJob != null) activeNativeJobs[taskId] = currentJob
                    try {
                        rangeDownloader.downloadPlan(
                            plan = plan,
                            workDir = workDir,
                            chunkSizeBytes = rules.rangeChunkSizeBytes,
                            connectionsPerTrack = rules.rangeConnectionsPerTrack,
                            socketTimeoutSeconds = rules.socketTimeoutSeconds,
                            destinationSpaceDir = resolvePublicDownloadsCheckDir(),
                            onProgress = { snapshot ->
                                val statusLine = snapshot.formatStatus("Rápido nativo")
                                setLiveProgress(taskId, statusLine)
                                val now = System.currentTimeMillis()
                                if (snapshot.percent >= 100 ||
                                    snapshot.percent >= lastDbPct + 1 ||
                                    now - lastDbReportAt >= 350L
                                ) {
                                    lastDbReportAt = now
                                    lastDbPct = snapshot.percent
                                    progressUpdates.trySend(
                                        ProgressUpdate.Report(
                                            taskId = taskId,
                                            status = DownloadStatus.DOWNLOADING.name,
                                            progress = snapshot.percent,
                                            progressText = statusLine
                                        )
                                    )
                                }
                                onProgressUpdate(
                                    playerResult.title.ifBlank { task.title },
                                    snapshot.percent,
                                    statusLine,
                                    snapshot.totalBytes <= 0L
                                )
                            }
                        )
                    } finally {
                        activeNativeJobs.remove(taskId)
                    }
                }
            } catch (cancelled: CancellationException) {
                val latest = taskDao.getById(taskId)
                if (latest == null || latest.parsedStatus == DownloadStatus.CANCELLED) {
                    workDir.deleteRecursively()
                }
                return NativeAttemptOutcome.Handled(DownloadOutcome.PausedOrCancelled)
            } catch (forbidden: Http403Exception) {
                innerTubeClient.cache.invalidatePlayer(videoId)
                excludedClients.add(plan.clientName)
                if (attempt == 0) {
                    resetProgressForAttempt(taskId, "Rápido nativo · cambiando cliente…")
                    continue
                }
                Log.w(TAG, "HTTP 403 persistente en descarga nativa ($videoId), pasando a respaldo yt-dlp.")
                workDir.deleteRecursively()
                return NativeAttemptOutcome.Fallback("HTTP 403")
            } catch (storage: InsufficientStorageException) {
                workDir.deleteRecursively()
                taskDao.updateStateIfActive(
                    taskId,
                    DownloadStatus.FAILED.name,
                    0,
                    storage.message ?: "Espacio insuficiente en el dispositivo."
                )
                return NativeAttemptOutcome.Handled(DownloadOutcome.Failed)
            } catch (err: Throwable) {
                if (isOutOfSpaceError(err)) {
                    workDir.deleteRecursively()
                    taskDao.updateStateIfActive(
                        taskId,
                        DownloadStatus.FAILED.name,
                        0,
                        buildStorageErrorMessage(err)
                    )
                    return NativeAttemptOutcome.Handled(DownloadOutcome.Failed)
                }
                val shortErr = err.message?.take(36).orEmpty().ifBlank { "error flujo" }
                Log.w(TAG, "Descarga nativa falló (${err.message}), pasando a respaldo yt-dlp.")
                workDir.deleteRecursively()
                return NativeAttemptOutcome.Fallback(shortErr)
            }

            flushProgressUpdates()
            val latestAfterDl = taskDao.getById(taskId)
            if (latestAfterDl == null ||
                latestAfterDl.parsedStatus == DownloadStatus.CANCELLED ||
                latestAfterDl.parsedStatus == DownloadStatus.PAUSED
            ) {
                if (latestAfterDl?.parsedStatus != DownloadStatus.PAUSED) workDir.deleteRecursively()
                return NativeAttemptOutcome.Handled(DownloadOutcome.PausedOrCancelled)
            }

            val (videoFile, audioFile) = downloadResult
            val baseName = sanitizeFileName(playerResult.title.ifBlank { task.title })

            if (plan.isAudioOnly) {
                val finalOutputFile = audioFile ?: run {
                    workDir.deleteRecursively()
                    return NativeAttemptOutcome.Fallback("audio vacío")
                }
                if (isM4aFast) {
                    saveFileToMediaStore(taskId, finalOutputFile, "$baseName.m4a", "audio/mp4")
                    workDir.deleteRecursively()
                    return NativeAttemptOutcome.Handled(DownloadOutcome.Completed)
                } else {
                    val bitrate = task.qualityLabel.filter { it.isDigit() }.toIntOrNull()
                        ?: settings.defaultAudioBitrateKbps
                    val mp3Label = "Convirtiendo a MP3 ($bitrate kbps)…"
                    taskDao.updateStateIfActive(taskId, DownloadStatus.CONVERTING.name, 96, null, mp3Label)
                    setLiveProgress(taskId, mp3Label)
                    onProgressUpdate(playerResult.title.ifBlank { task.title }, 96, mp3Label, true)

                    val mp3File = File(workDir, "native_audio.mp3")
                    val converted = convertAudioToMp3Native(finalOutputFile, mp3File, bitrate)
                    if (!converted) {
                        workDir.deleteRecursively()
                        return NativeAttemptOutcome.Fallback("MP3")
                    }
                    runCatching { finalOutputFile.delete() }
                    saveFileToMediaStore(taskId, mp3File, "$baseName.mp3", "audio/mpeg")
                    workDir.deleteRecursively()
                    return NativeAttemptOutcome.Handled(DownloadOutcome.Completed)
                }
            } else if (plan.needsMux && videoFile != null && audioFile != null) {
                val muxLabel = "Uniendo MP4 directo en Descargas…"
                taskDao.updateStateIfActive(taskId, DownloadStatus.CONVERTING.name, 98, null, muxLabel)
                setLiveProgress(taskId, muxLabel)
                onProgressUpdate(playerResult.title.ifBlank { task.title }, 98, muxLabel, true)

                val outputName = "$baseName.mp4"
                val mimeType = "video/mp4"

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val pendingUri = createPendingMediaStoreUri(outputName, mimeType)
                    try {
                        val pfd = resolver.openFileDescriptor(pendingUri, "rw")
                            ?: throw IllegalStateException("No se pudo abrir el descriptor de MediaStore.")
                        pfd.use { fd ->
                            NativeMp4Muxer.muxVideoAndAudioToFd(videoFile, audioFile, fd.fileDescriptor)
                        }
                        // Delete raw tracks BEFORE marking completed to drop disk pressure immediately
                        runCatching { videoFile.delete() }
                        runCatching { audioFile.delete() }
                        val finalSize = queryMediaStoreSize(pendingUri).takeIf { it > 0L }
                            ?: plan.expectedTotalBytes.coerceAtLeast(0L)
                        finalizeMediaStoreUri(pendingUri)
                        completeTaskInDb(taskId, pendingUri, mimeType, outputName, finalSize)
                        workDir.deleteRecursively()
                        return NativeAttemptOutcome.Handled(DownloadOutcome.Completed)
                    } catch (muxErr: Throwable) {
                        runCatching { resolver.delete(pendingUri, null, null) }
                        if (isOutOfSpaceError(muxErr)) {
                            workDir.deleteRecursively()
                            taskDao.updateStateIfActive(
                                taskId,
                                DownloadStatus.FAILED.name,
                                0,
                                buildStorageErrorMessage(muxErr)
                            )
                            return NativeAttemptOutcome.Handled(DownloadOutcome.Failed)
                        }
                        Log.w(TAG, "MediaMuxer directo a MediaStore falló (${muxErr.message}), delegando a respaldo yt-dlp.")
                        workDir.deleteRecursively()
                        return NativeAttemptOutcome.Fallback("MediaMuxer")
                    }
                } else {
                    val destFile = createLegacyOutputFile(outputName)
                    val muxResult = runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            java.io.RandomAccessFile(destFile, "rw").use { raf ->
                                NativeMp4Muxer.muxVideoAndAudioToFd(videoFile, audioFile, raf.fd)
                            }
                        } else {
                            NativeMp4Muxer.muxVideoAndAudio(videoFile, audioFile, destFile)
                        }
                    }
                    if (muxResult.isFailure) {
                        runCatching { destFile.delete() }
                        val err = muxResult.exceptionOrNull()
                        if (err != null && isOutOfSpaceError(err)) {
                            workDir.deleteRecursively()
                            taskDao.updateStateIfActive(
                                taskId,
                                DownloadStatus.FAILED.name,
                                0,
                                buildStorageErrorMessage(err)
                            )
                            return NativeAttemptOutcome.Handled(DownloadOutcome.Failed)
                        }
                        Log.w(TAG, "MediaMuxer falló (${err?.message}), delegando a respaldo yt-dlp/FFmpeg.")
                        workDir.deleteRecursively()
                        return NativeAttemptOutcome.Fallback("MediaMuxer")
                    }
                    runCatching { videoFile.delete() }
                    runCatching { audioFile.delete() }
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destFile)
                    completeTaskInDb(taskId, uri, mimeType, outputName, destFile.length())
                    workDir.deleteRecursively()
                    return NativeAttemptOutcome.Handled(DownloadOutcome.Completed)
                }
            } else {
                val finalOutputFile = videoFile ?: run {
                    workDir.deleteRecursively()
                    return NativeAttemptOutcome.Fallback("video vacío")
                }
                saveFileToMediaStore(taskId, finalOutputFile, "$baseName.mp4", "video/mp4")
                workDir.deleteRecursively()
                return NativeAttemptOutcome.Handled(DownloadOutcome.Completed)
            }
        }
        workDir.deleteRecursively()
        return NativeAttemptOutcome.Fallback("reintentos agotados")
    }

    suspend fun getTempCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        val downloadsDir = File(context.cacheDir, "downloads")
        val dlBytes = if (downloadsDir.exists()) dirSizeBytes(downloadsDir) else 0L
        val infoBytes = dirSizeBytes(File(context.cacheDir, "info_cache"))
        dlBytes + infoBytes
    }

    suspend fun clearTempCache(): Long = withContext(Dispatchers.IO) {
        val before = getTempCacheSizeBytes()
        pruneOrphanedCacheDirs(forceIncludePaused = false)
        infoCache.clearAll()
        val after = getTempCacheSizeBytes()
        (before - after).coerceAtLeast(0L)
    }

    private suspend fun pruneOrphanedCacheDirs(forceIncludePaused: Boolean = false) {
        runCatching {
            val downloadsDir = File(context.cacheDir, "downloads")
            if (!downloadsDir.exists()) return
            val keepIds = if (forceIncludePaused) {
                taskDao.getActiveTaskIds().toSet()
            } else {
                taskDao.getActiveOrPausedTaskIds().toSet()
            }
            downloadsDir.listFiles()?.forEach { child ->
                val id = child.name.toLongOrNull()
                if (id == null || (id !in keepIds && !activeTaskIds.contains(id))) {
                    child.deleteRecursively()
                }
            }
        }
    }

    private fun dirSizeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { dirSizeBytes(it) } ?: 0L
    }

    private fun resolvePublicDownloadsCheckDir(): File {
        return runCatching {
            val publicDl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (publicDl != null && publicDl.exists()) publicDl
            else context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        }.getOrElse { context.filesDir }
    }

    private fun isOutOfSpaceError(err: Throwable): Boolean {
        var current: Throwable? = err
        while (current != null) {
            if (current is InsufficientStorageException) return true
            val msg = current.message.orEmpty().lowercase(Locale.ROOT)
            if (msg.contains("enospc") ||
                msg.contains("no space left") ||
                msg.contains("espacio insuficiente") ||
                msg.contains("disk full")
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun buildStorageErrorMessage(err: Throwable): String {
        val availMb = runCatching {
            val dlDir = resolvePublicDownloadsCheckDir()
            android.os.StatFs(dlDir.absolutePath).availableBytes / (1024L * 1024L)
        }.getOrNull()
        val base = err.message?.takeIf { it.contains("disponibles", ignoreCase = true) }
        return base ?: if (availMb != null) {
            "Espacio insuficiente al guardar en Descargas ($availMb MB libres)."
        } else {
            "Espacio insuficiente en el almacenamiento del dispositivo."
        }
    }

    private fun findQuickJsBinaryPath(): String? {
        val libDir = context.applicationInfo.nativeLibraryDir ?: return null
        val candidate = File(libDir, "libqjs.so")
        return candidate.takeIf { it.exists() }?.absolutePath
    }

    private fun convertAudioToMp3Native(
        inputAudio: File,
        outputMp3: File,
        bitrateKbps: Int
    ): Boolean {
        return runCatching {
            FFmpeg.getInstance().init(context)
            val libDir = context.applicationInfo.nativeLibraryDir ?: return false
            val ffmpegBin = File(libDir, "libffmpeg.so")
            if (!ffmpegBin.exists()) return false
            val ffmpegUsrLib = File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
            val ldPath = listOf(libDir, ffmpegUsrLib.absolutePath)
                .filter { it.isNotBlank() }
                .joinToString(":")

            val safeBitrate = bitrateKbps.coerceIn(64, 320)
            val process = ProcessBuilder(
                ffmpegBin.absolutePath,
                "-y",
                "-i",
                inputAudio.absolutePath,
                "-vn",
                "-c:a",
                "libmp3lame",
                "-b:a",
                "${safeBitrate}k",
                outputMp3.absolutePath
            ).apply {
                redirectErrorStream(true)
                environment()["LD_LIBRARY_PATH"] = ldPath
            }.start()

            process.inputStream.bufferedReader().use { reader ->
                while (reader.readLine() != null) { /* drain output */ }
            }
            val exitCode = process.waitFor()
            exitCode == 0 && outputMp3.exists() && outputMp3.length() > 0L
        }.getOrDefault(false)
    }

    private suspend fun saveFileToMediaStore(
        taskId: Long,
        sourceFile: File,
        fileName: String,
        mimeType: String
    ) {
        val fileSize = sourceFile.length()
        val savedUri = try {
            writeFileToStorage(sourceFile, fileName, mimeType)
        } finally {
            runCatching { sourceFile.delete() }
        }
        completeTaskInDb(taskId, savedUri, mimeType, fileName, fileSize)
    }

    private suspend fun completeTaskInDb(
        taskId: Long,
        savedUri: Uri,
        mimeType: String,
        fileName: String,
        fileSize: Long
    ) {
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

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun createPendingMediaStoreUri(fileName: String, mimeType: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/PulsoMedia")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        return resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("No se pudo crear el archivo en Descargas/PulsoMedia")
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun finalizeMediaStoreUri(uri: Uri) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.IS_PENDING, 0)
        }
        context.contentResolver.update(uri, values, null, null)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun queryMediaStoreSize(uri: Uri): Long {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            } ?: 0L
        }.getOrDefault(0L)
    }

    private fun createLegacyOutputFile(fileName: String): File {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val dir = File(baseDir, "PulsoMedia")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, fileName)
    }

    private fun writeFileToStorage(
        sourceFile: File,
        fileName: String,
        mimeType: String
    ): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val savedUri = createPendingMediaStoreUri(fileName, mimeType)
            try {
                resolver.openOutputStream(savedUri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out, bufferSize = 256 * 1024) }
                } ?: throw IllegalStateException("No se pudo escribir el archivo en Descargas")
                finalizeMediaStoreUri(savedUri)
                return savedUri
            } catch (e: Throwable) {
                runCatching { resolver.delete(savedUri, null, null) }
                throw e
            }
        } else {
            val dest = createLegacyOutputFile(fileName)
            FileOutputStream(dest).use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out, bufferSize = 128 * 1024) }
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
        activeNativeJobs.remove(taskId)?.cancel()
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
            activeNativeJobs.remove(taskId)?.cancel()
            val processId = task.remoteJobId ?: "pulso_task_$taskId"
            WorkManager.getInstance(context).cancelUniqueWork(DownloadWorker.uniqueWorkName(taskId))
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        }
    }

    suspend fun resumeTask(taskId: Long): Boolean = taskDao.resumePaused(taskId) > 0

    suspend fun deleteTask(taskId: Long) {
        clearLiveProgress(taskId)
        activeNativeJobs.remove(taskId)?.cancel()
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
