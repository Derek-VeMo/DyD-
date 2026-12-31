package com.example.data.remote

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import com.example.data.local.DownloadTaskDao
import com.example.data.local.DownloadTaskEntity
import com.example.data.model.AppSettings
import com.example.data.model.Availability
import com.example.data.model.DownloadFormat
import com.example.data.model.DownloadStatus
import com.example.data.model.EngineStatus
import com.example.data.model.MediaInfo
import com.example.data.model.MediaKind
import com.example.data.model.PlaylistEntry
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDL.UpdateChannel
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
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
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class MediaRepository(
    private val context: Context,
    private val taskDao: DownloadTaskDao
) {
    private companion object {
        const val TAG = "MediaRepository"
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
    private val shutdownStarted = AtomicBoolean(false)
    private val downloadScheduler = FifoDownloadScheduler<Long, AppSettings>(
        scope = repoScope,
        initialConcurrency = 1,
        worker = { taskId, settings ->
            activeTaskIds.add(taskId)
            try {
                processDownloadJobLocked(taskId, settings)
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
            } finally {
                activeTaskIds.remove(taskId)
            }
        }
    )

    private val autoUpdatedThisSession = AtomicBoolean(false)

    @Volatile
    private var aria2cAvailable = false

    private val _engineStatus = MutableStateFlow<EngineStatus>(EngineStatus.Initializing)
    val engineStatus: StateFlow<EngineStatus> = _engineStatus.asStateFlow()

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
        repoScope.launch { ensureEngineReady() }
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
                        "El sitio no pudo verificar el reproductor. Actualiza yt-dlp desde Ajustes e inténtalo de nuevo.",
                        err
                    )
                )
                else -> Result.failure(err)
            }
        }
    }

    private fun extractVideoInfoFast(url: String, detectedKind: MediaKind): MediaInfo {
        val request = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--skip-download")
            addOption("--socket-timeout", "12")
            addOption("--retries", "1")
            findQuickJsBinaryPath()?.let { addOption("--js-runtimes", "quickjs:$it") }
            if (MediaUrlParser.isYouTubeUrl(url)) {
                addOption("--extractor-args", "youtube:player_client=android,web")
            }
        }
        val response = YoutubeDL.getInstance().execute(request)
        return YtDlpMediaInfoParser.parse(url, response.out.trim(), detectedKind)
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
        val request = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--flat-playlist")
            addOption("--no-warnings")
            addOption("--skip-download")
            addOption("--socket-timeout", "12")
            addOption("--retries", "1")
            if (MediaUrlParser.isYouTubeUrl(url)) {
                addOption("--extractor-args", "youtube:player_client=android,web")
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

    suspend fun enqueueTask(task: DownloadTaskEntity): Long = taskDao.insert(task)

    suspend fun enqueueTasks(tasks: List<DownloadTaskEntity>): List<Long> = taskDao.insertAll(tasks)

    fun setMaxConcurrentDownloads(limit: Int) {
        downloadScheduler.setConcurrency(limit)
    }

    suspend fun processDownloadJob(taskId: Long, settings: AppSettings) {
        if (shutdownStarted.compareAndSet(true, false)) {
            downloadScheduler.resume()
        }
        downloadScheduler.enqueue(taskId, settings)
    }

    private suspend fun flushProgressUpdates() {
        val completed = CompletableDeferred<Unit>()
        progressUpdates.send(ProgressUpdate.Barrier(completed))
        completed.await()
    }

    private suspend fun resetProgressForAttempt(taskId: Long, message: String) {
        val completed = CompletableDeferred<Unit>()
        progressUpdates.send(ProgressUpdate.Reset(taskId, message, completed))
        completed.await()
    }

    private fun hasValidatedInternet(): Boolean {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = connectivityManager.activeNetwork ?: return false
        return connectivityManager.getNetworkCapabilities(network)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private suspend fun processDownloadJobLocked(taskId: Long, settings: AppSettings) = withContext(Dispatchers.IO) {
        val task = taskDao.getById(taskId) ?: return@withContext
        if (task.parsedStatus == DownloadStatus.MEMBERS_ONLY || task.parsedStatus == DownloadStatus.CANCELLED) {
            return@withContext
        }

        taskDao.updateStateIfActive(taskId, DownloadStatus.ANALYZING.name, 0, null)

        val ready = ensureEngineReady()
        if (!ready) {
            val err = (_engineStatus.value as? EngineStatus.Error)?.message
                ?: "No se pudo inicializar el motor integrado."
            taskDao.updateStateIfActive(taskId, DownloadStatus.FAILED.name, 0, err)
            return@withContext
        }

        val processId = "pulso_task_$taskId"
        taskDao.updateRemoteJobId(taskId, processId)

        val workDir = File(context.cacheDir, "downloads/$taskId").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }

        val isAudio = task.parsedFormat == DownloadFormat.AUDIO_MP3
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
        var disableAria2c = !aria2cAvailable || isLiveTask
        var dnsRetryCount = 0

        // Start without remote EJS downloads; enable them only if the first client hits a JS challenge.
        val youtubeStrategies = listOf(
            DownloadStrategy(
                extractorArgs = null,
                useQuickJs = true,
                allowUnconstrainedFormat = false,
                forceMp4Merge = true
            ),
            DownloadStrategy(
                extractorArgs = "youtube:player_client=android,web",
                useQuickJs = true,
                allowUnconstrainedFormat = false,
                forceMp4Merge = true
            ),
            DownloadStrategy(
                extractorArgs = "youtube:player_client=ios,mweb",
                useQuickJs = true,
                allowUnconstrainedFormat = false,
                forceMp4Merge = true
            ),
            DownloadStrategy(
                extractorArgs = "youtube:player_client=tv,web_embedded",
                useQuickJs = true,
                allowUnconstrainedFormat = true,
                forceMp4Merge = true
            ),
            DownloadStrategy(
                extractorArgs = "youtube:player_client=android_vr,android",
                useQuickJs = false,
                allowUnconstrainedFormat = true,
                forceMp4Merge = false
            )
        )
        val genericSiteStrategies = listOf(
            DownloadStrategy(
                extractorArgs = null,
                useQuickJs = true,
                allowUnconstrainedFormat = false,
                forceMp4Merge = false
            ),
            DownloadStrategy(
                extractorArgs = null,
                useQuickJs = true,
                allowUnconstrainedFormat = true,
                forceMp4Merge = false
            ),
            DownloadStrategy(
                extractorArgs = null,
                useQuickJs = false,
                allowUnconstrainedFormat = true,
                forceMp4Merge = false
            )
        )
        val strategies = if (MediaUrlParser.isYouTubeUrl(task.sourceUrl)) {
            youtubeStrategies
        } else {
            genericSiteStrategies
        }

        var lastError: String? = null

        for ((index, strategy) in strategies.withIndex()) {
            val latestBeforeAttempt = taskDao.getById(taskId)
            if (latestBeforeAttempt == null || latestBeforeAttempt.parsedStatus == DownloadStatus.CANCELLED) {
                workDir.deleteRecursively()
                return@withContext
            }

            val useAria2cForAttempt = !disableAria2c && strategy.allowAria2c
            val request = buildDownloadRequest(
                task = task,
                workDir = workDir,
                isAudio = isAudio,
                bitrate = bitrate,
                height = height,
                strategy = strategy,
                qjsPath = if (disableJsRuntimeFlags) null else qjsPath,
                useRemoteComponents = strategy.useQuickJs && !disableJsRuntimeFlags && !disableRemoteComponents,
                useAria2c = useAria2cForAttempt,
                forceIpv4 = index > 0
            )

            var lastSavedProgress = -1
            var lastProgressUpdateAt = 0L
            var lastReportedStatus: String? = null
            try {
                taskDao.updateStateIfActive(
                    taskId,
                    DownloadStatus.DOWNLOADING.name,
                    0,
                    errorMessage = null,
                    progressText = latestBeforeAttempt.progressText
                )

                YoutubeDL.getInstance().execute(request, processId) { progress, etaSeconds, line ->
                    val pct = progress.toInt().coerceIn(0, 100)
                    val isConverting = line.contains("[ExtractAudio]", ignoreCase = true) ||
                        line.contains("[Merger]", ignoreCase = true) ||
                        line.contains("[EmbedSubtitle]", ignoreCase = true) ||
                        line.contains("[ffmpeg]", ignoreCase = true)
                    val nextStatus = if (isConverting) DownloadStatus.CONVERTING.name else DownloadStatus.DOWNLOADING.name
                    val now = System.currentTimeMillis()
                    val shouldReport = nextStatus != lastReportedStatus ||
                        (!isConverting && (pct >= lastSavedProgress + 1 || now - lastProgressUpdateAt >= 1_000))
                    if (shouldReport) {
                        progressUpdates.trySend(
                            ProgressUpdate.Report(
                                taskId = taskId,
                                status = nextStatus,
                                progress = pct,
                                progressText = if (isConverting) null else {
                                    DownloadProgressFormatter.format(line, etaSeconds)
                                }
                            )
                        )
                        lastSavedProgress = maxOf(lastSavedProgress, pct)
                        lastProgressUpdateAt = now
                        lastReportedStatus = nextStatus
                    }
                }

                flushProgressUpdates()
                val latestAfter = taskDao.getById(taskId)
                if (latestAfter == null || latestAfter.parsedStatus == DownloadStatus.CANCELLED) {
                    workDir.deleteRecursively()
                    return@withContext
                }

                val producedFiles = workDir.listFiles()?.filter { it.isFile }.orEmpty()
                if (producedFiles.isEmpty()) {
                    lastError = "No se generó ningún archivo de salida."
                    if (index < strategies.lastIndex) {
                        resetProgressForAttempt(taskId, "Reintentando con otro formato…")
                    }
                    continue
                }

                val targetExt = if (isAudio) "mp3" else "mp4"
                val outputFile = producedFiles.firstOrNull { it.extension.equals(targetExt, ignoreCase = true) }
                    ?: producedFiles.filterNot { isSubtitleFile(it) }.maxByOrNull { it.length() }
                    ?: producedFiles.first()

                val mime = MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(outputFile.extension.lowercase(Locale.ROOT))
                    ?: if (isAudio) "audio/mpeg" else "video/mp4"

                saveFileToMediaStore(taskId, outputFile, sanitizeFileName(outputFile.name), mime)

                // Preserve external subtitle files when embedSubtitles is disabled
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
                return@withContext
            } catch (err: Throwable) {
                if (err is CancellationException) {
                    workDir.deleteRecursively()
                    throw err
                }
                flushProgressUpdates()
                val latestOnErr = taskDao.getById(taskId)
                if (latestOnErr == null || latestOnErr.parsedStatus == DownloadStatus.CANCELLED) {
                    workDir.deleteRecursively()
                    return@withContext
                }

                val msg = err.localizedMessage ?: err.message ?: "Error al procesar la descarga."
                lastError = msg

                if (isStrictMembersOnlyError(msg)) {
                    workDir.deleteRecursively()
                    taskDao.updateStateIfActive(
                        taskId,
                        DownloadStatus.MEMBERS_ONLY.name,
                        0,
                        "YouTube requiere una membresía activa para descargar este contenido."
                    )
                    return@withContext
                }

                if (isPrivateOrUnavailableError(msg)) {
                    workDir.deleteRecursively()
                    taskDao.updateStateIfActive(
                        taskId,
                        DownloadStatus.FAILED.name,
                        0,
                        "Este video es privado o no está disponible."
                    )
                    return@withContext
                }

                if (DownloadNetworkDiagnostics.isDnsResolutionError(msg)) {
                    if (dnsRetryCount >= 2 || index >= strategies.lastIndex) break
                    disableAria2c = true
                    dnsRetryCount++
                    resetProgressForAttempt(taskId, "Reintentando conexión DNS · intento $dnsRetryCount/2")
                    delay(500L * dnsRetryCount)
                    continue
                }

                if (isUnknownOptionError(msg)) {
                    val lower = msg.lowercase(Locale.ROOT)
                    if (lower.contains("remote-components")) {
                        disableRemoteComponents = true
                    } else {
                        disableJsRuntimeFlags = true
                        disableRemoteComponents = true
                    }
                    if (autoUpdatedThisSession.compareAndSet(false, true)) {
                        resetProgressForAttempt(taskId, "Actualizando el extractor…")
                        val updateResult = updateEngineBinary(forceNightly = true)
                        if (updateResult.isFailure) {
                            autoUpdatedThisSession.set(false)
                        } else {
                            // Updated yt-dlp supports modern JS/EJS flags
                            disableJsRuntimeFlags = false
                            disableRemoteComponents = false
                        }
                    }
                    if (index < strategies.lastIndex) {
                        resetProgressForAttempt(taskId, "Reintentando con otro cliente…")
                    }
                    continue
                }

                if (isAria2cError(msg) && !disableAria2c) {
                    disableAria2c = true
                    resetProgressForAttempt(taskId, "Cambiando el método de descarga…")
                    continue
                }

                val isForbidden = isHttp403Error(msg)
                val shouldRetryWithFallback = isForbidden ||
                    isFormatNotAvailableError(msg) ||
                    isJsChallengeError(msg)

                if (shouldRetryWithFallback) {
                    // Only wipe yt-dlp cache on HTTP 403 so player JS stays cached across normal downloads
                    if (isForbidden) {
                        clearYtDlpCache()
                        if (!disableAria2c) {
                            disableAria2c = true
                        }
                    }
                    if (isJsChallengeError(msg) || isForbidden) {
                        disableRemoteComponents = false
                    }
                    if (index < strategies.lastIndex) {
                        resetProgressForAttempt(taskId, "Reintentando con otro cliente…")
                    }
                    // Continue loop to next client/format fallback strategy
                    continue
                }

                // Non-retryable fatal error: stop retrying
                break
            }
        }

        workDir.deleteRecursively()
        val finalMsg = when {
            lastError != null && DownloadNetworkDiagnostics.isDnsResolutionError(lastError) ->
                DownloadNetworkDiagnostics.message(hasValidatedInternet())
            lastError != null && isHttp403Error(lastError) ->
                "YouTube devolvió HTTP 403. Ve a Ajustes → Actualizar yt-dlp e inténtalo de nuevo."
            lastError != null && isFormatNotAvailableError(lastError) ->
                "No se encontró un formato compatible para este video. Ve a Ajustes → Actualizar yt-dlp e inténtalo de nuevo."
            lastError != null && isJsChallengeError(lastError) ->
                "No se pudo resolver la verificación de YouTube. Ve a Ajustes → Actualizar yt-dlp e inténtalo de nuevo."
            else -> (lastError ?: "No se pudo completar la descarga.").take(220)
        }
        taskDao.updateStateIfActive(taskId, DownloadStatus.FAILED.name, 0, finalMsg)
    }

    private data class DownloadStrategy(
        val extractorArgs: String?,
        val useQuickJs: Boolean,
        val allowUnconstrainedFormat: Boolean,
        val forceMp4Merge: Boolean = true,
        val allowAria2c: Boolean = true
    )

    private fun findQuickJsBinaryPath(): String? {
        val libDir = context.applicationInfo.nativeLibraryDir ?: return null
        val candidate = File(libDir, "libqjs.so")
        return candidate.takeIf { it.exists() }?.absolutePath
    }

    private fun buildDownloadRequest(
        task: DownloadTaskEntity,
        workDir: File,
        isAudio: Boolean,
        bitrate: Int,
        height: Int,
        strategy: DownloadStrategy,
        qjsPath: String?,
        useRemoteComponents: Boolean,
        useAria2c: Boolean,
        forceIpv4: Boolean
    ): YoutubeDLRequest = YoutubeDLRequest(task.sourceUrl).apply {
        addOption("-o", "${workDir.absolutePath}/%(title).100s.%(ext)s")
        addOption("--no-playlist")
        addOption("--no-warnings")
        addOption("--no-mtime")
        addOption("--no-check-certificates")
        addOption("--continue")
        addOption("--socket-timeout", "12")
        addOption("--retries", "2")
        addOption("--fragment-retries", "2")

        if (forceIpv4) {
            addOption("--force-ipv4")
        }

        if (useAria2c) {
            addOption("--downloader", "libaria2c.so")
            addOption(
                "--downloader-args",
                "aria2c:--min-split-size=1M --max-connection-per-server=8 --split=8 --max-concurrent-downloads=8 --file-allocation=none --summary-interval=1 --retry-wait=2 --max-tries=5"
            )
        } else {
            // Native chunked parallel fragment settings to avoid YouTube single-stream throttling
            addOption("--concurrent-fragments", "6")
            addOption("--http-chunk-size", "10M")
            addOption("--buffer-size", "64K")
            addOption("--throttled-rate", "100K")
        }

        if (strategy.useQuickJs && !qjsPath.isNullOrBlank()) {
            addOption("--js-runtimes", "quickjs:$qjsPath")
        }
        if (useRemoteComponents) {
            addOption("--remote-components", "ejs:github")
        }

        if (!strategy.extractorArgs.isNullOrBlank()) {
            addOption("--extractor-args", strategy.extractorArgs)
        }

        if (task.liveModeLabel == "DVR") {
            addOption("--live-from-start")
        }

        if (isAudio) {
            if (!strategy.allowUnconstrainedFormat) {
                addOption("-f", "ba[ext=m4a]/ba/bestaudio/b/best")
            }
            addOption("-x")
            addOption("--audio-format", "mp3")
            addOption("--audio-quality", "${bitrate}K")
        } else {
            val trackLang = task.audioTrackLabel.takeIf {
                it.isNotBlank() && !it.equals("Audio original", ignoreCase = true)
            }
            val formatExpr = when {
                !strategy.forceMp4Merge && strategy.allowUnconstrainedFormat -> null
                strategy.allowUnconstrainedFormat -> "bv*+ba/b/best/18"
                trackLang != null ->
                    "bv*[ext=mp4][vcodec^=avc1][height<=$height]+ba[ext=m4a][language^=$trackLang]/bv*[ext=mp4][height<=$height]+ba[ext=m4a][language^=$trackLang]/bv*[height<=$height]+ba[language^=$trackLang]/bv*[ext=mp4][vcodec^=avc1][height<=$height]+ba[ext=m4a]/bv*[height<=$height]+ba/b[height<=$height]/bv*+ba/b/best"
                else ->
                    "bv*[ext=mp4][vcodec^=avc1][height<=$height]+ba[ext=m4a]/bv*[ext=mp4][height<=$height]+ba[ext=m4a]/b[ext=mp4][height<=$height]/bv*[height<=$height]+ba/b[height<=$height]/bv*+ba/b/best"
            }
            if (formatExpr != null) {
                addOption("-f", formatExpr)
            }
            if (strategy.forceMp4Merge) {
                addOption("--merge-output-format", "mp4")
            }

            if (!task.subtitleLanguage.isNullOrBlank()) {
                addOption("--write-subs")
                addOption("--write-auto-subs")
                addOption("--sub-langs", task.subtitleLanguage)
                addOption("--convert-subs", "srt")
                if (task.embedSubtitles) {
                    addOption("--embed-subs")
                }
            }
        }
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
        downloadScheduler.cancelPending(taskId)
        val task = taskDao.getById(taskId)
        val processId = task?.remoteJobId ?: "pulso_task_$taskId"
        taskDao.updateCancelledIfActive(taskId)
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }

    suspend fun deleteTask(taskId: Long) {
        downloadScheduler.cancelPending(taskId)
        val task = taskDao.getById(taskId)
        val processId = task?.remoteJobId ?: "pulso_task_$taskId"
        taskDao.updateCancelledIfActive(taskId)
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        taskDao.deleteById(taskId)
    }

    fun shutdownDownloads() {
        if (!shutdownStarted.compareAndSet(false, true)) return
        val stoppedTasks = downloadScheduler.requestStop()
        downloadScheduler.scheduledTaskKeys().forEach { taskId ->
            runCatching { YoutubeDL.getInstance().destroyProcessById("pulso_task_$taskId") }
        }
        repoScope.launch {
            val taskIds = (stoppedTasks.await() + taskDao.getActiveTaskIds()).distinct()
            taskIds.forEach { taskId ->
                val task = taskDao.getById(taskId)
                val processId = task?.remoteJobId ?: "pulso_task_$taskId"
                taskDao.updateCancelledIfActive(taskId)
                runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            }
        }
    }

    suspend fun resetForRetry(taskId: Long): Boolean {
        if (activeTaskIds.contains(taskId) || downloadScheduler.isScheduled(taskId)) return false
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
