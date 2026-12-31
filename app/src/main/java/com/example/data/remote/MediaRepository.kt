package com.example.data.remote

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.example.data.local.DownloadTaskDao
import com.example.data.local.DownloadTaskEntity
import com.example.data.model.AppSettings
import com.example.data.model.AudioTrackOption
import com.example.data.model.Availability
import com.example.data.model.DownloadFormat
import com.example.data.model.DownloadStatus
import com.example.data.model.EngineStatus
import com.example.data.model.MediaInfo
import com.example.data.model.MediaKind
import com.example.data.model.PlaylistEntry
import com.example.data.model.SubtitleOption
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDL.UpdateChannel
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MediaRepository(
    private val context: Context,
    private val taskDao: DownloadTaskDao
) {
    private val initMutex = Mutex()
    private val updateMutex = Mutex()
    private val downloadSlotsMutex = Mutex()
    private val downloadSlotsChanged = MutableStateFlow(0L)
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeTaskIds = ConcurrentHashMap.newKeySet<Long>()
    private var activeDownloadCount = 0
    @Volatile
    private var maxConcurrentDownloads = 1

    private val autoUpdatedThisSession = AtomicBoolean(false)

    @Volatile
    private var aria2cAvailable = false

    private val _engineStatus = MutableStateFlow<EngineStatus>(EngineStatus.Initializing)
    val engineStatus: StateFlow<EngineStatus> = _engineStatus.asStateFlow()

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val oEmbedAdapter = moshi.adapter(OEmbedResponse::class.java)

    val tasksFlow: Flow<List<DownloadTaskEntity>> = taskDao.observeAll()

    init {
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

    suspend fun fetchMediaInfo(url: String, settings: AppSettings): Result<MediaInfo> = withContext(Dispatchers.IO) {
        val normalizedUrl = url.trim()
        if (!YouTubeUrlParser.isValidYouTubeUrl(normalizedUrl)) {
            return@withContext Result.failure(IllegalArgumentException("URL de YouTube no válida"))
        }

        val detectedKind = YouTubeUrlParser.detectKind(normalizedUrl)

        // Playlists need yt-dlp --flat-playlist to enumerate items
        if (detectedKind == MediaKind.PLAYLIST) {
            val ready = ensureEngineReady()
            if (ready) {
                val playlistInfo = runCatching { extractPlaylistFast(normalizedUrl) }.getOrNull()
                if (playlistInfo != null) return@withContext Result.success(playlistInfo)
            }
        }

        // Instant lookup (~250ms) via YouTube oEmbed for videos and lives so the sheet opens immediately
        val oEmbed = fetchOEmbedPreview(normalizedUrl)
        val fallbackTitle = when {
            oEmbed?.title?.isNotBlank() == true -> oEmbed.title
            detectedKind == MediaKind.PLAYLIST -> "Lista de reproducción de YouTube"
            detectedKind == MediaKind.LIVE -> "Transmisión en vivo de YouTube"
            else -> "Video de YouTube"
        }
        val fallbackChannel = oEmbed?.author_name?.takeIf { it.isNotBlank() } ?: "YouTube"
        val fallbackThumb = oEmbed?.thumbnail_url?.takeIf { it.isNotBlank() }
            ?: YouTubeUrlParser.thumbnailUrlForVideo(normalizedUrl)

        Result.success(
            MediaInfo(
                url = normalizedUrl,
                title = fallbackTitle,
                channel = fallbackChannel,
                thumbnailUrl = fallbackThumb,
                durationLabel = when (detectedKind) {
                    MediaKind.LIVE -> "EN VIVO"
                    MediaKind.PLAYLIST -> "LISTA"
                    MediaKind.VIDEO -> "HD / MP3"
                },
                kind = detectedKind,
                availability = Availability.PUBLIC,
                isPreviewOnly = false,
                availableResolutions = MediaInfo.DEFAULT_RESOLUTIONS,
                availableBitrates = MediaInfo.DEFAULT_BITRATES,
                audioTracks = listOf(
                    AudioTrackOption("orig", "Audio original", "orig", isOriginal = true),
                    AudioTrackOption("es", "Español (si está disponible)", "es"),
                    AudioTrackOption("en", "Inglés (si está disponible)", "en"),
                    AudioTrackOption("pt", "Portugués (si está disponible)", "pt")
                ),
                subtitles = MediaInfo.DEFAULT_SUBTITLES
            )
        )
    }

    private fun extractPlaylistFast(url: String): MediaInfo {
        val request = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--flat-playlist")
            addOption("--no-warnings")
            addOption("--skip-download")
            addOption("--socket-timeout", "12")
            addOption("--extractor-args", "youtube:player_client=android")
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
                val rawItemUrl = item.optString("url")
                val itemUrl = if (rawItemUrl.startsWith("http")) {
                    rawItemUrl
                } else {
                    "https://www.youtube.com/watch?v=$id"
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

    private fun fetchOEmbedPreview(youtubeUrl: String): OEmbedResponse? {
        return runCatching {
            val encoded = URLEncoder.encode(youtubeUrl, "UTF-8")
            val req = Request.Builder()
                .url("https://www.youtube.com/oembed?url=$encoded&format=json")
                .get()
                .build()
            okHttpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                oEmbedAdapter.fromJson(res.body?.string().orEmpty())
            }
        }.getOrNull()
    }

    suspend fun enqueueTask(task: DownloadTaskEntity): Long = taskDao.insert(task)

    suspend fun enqueueTasks(tasks: List<DownloadTaskEntity>): List<Long> = taskDao.insertAll(tasks)

    fun setMaxConcurrentDownloads(limit: Int) {
        maxConcurrentDownloads = limit.coerceIn(1, 3)
        downloadSlotsChanged.update { it + 1 }
    }

    private suspend fun <T> withDownloadSlot(block: suspend () -> T): T {
        while (true) {
            var acquired = false
            var observedVersion = 0L
            downloadSlotsMutex.withLock {
                if (activeDownloadCount < maxConcurrentDownloads) {
                    activeDownloadCount++
                    acquired = true
                } else {
                    observedVersion = downloadSlotsChanged.value
                }
            }
            if (acquired) break
            downloadSlotsChanged.first { it != observedVersion }
        }

        try {
            return block()
        } finally {
            downloadSlotsMutex.withLock {
                activeDownloadCount--
                downloadSlotsChanged.update { it + 1 }
            }
        }
    }

    suspend fun processDownloadJob(taskId: Long, settings: AppSettings) {
        if (!activeTaskIds.add(taskId)) return
        try {
            processDownloadJobLocked(taskId, settings)
        } finally {
            activeTaskIds.remove(taskId)
        }
    }

    private suspend fun processDownloadJobLocked(taskId: Long, settings: AppSettings) = withContext(Dispatchers.IO) {
        withDownloadSlot {
        val task = taskDao.getById(taskId) ?: return@withDownloadSlot
        if (task.parsedStatus == DownloadStatus.MEMBERS_ONLY || task.parsedStatus == DownloadStatus.CANCELLED) {
            return@withDownloadSlot
        }

        taskDao.updateStateIfActive(taskId, DownloadStatus.ANALYZING.name, 2, null)

        val ready = ensureEngineReady()
        if (!ready) {
            val err = (_engineStatus.value as? EngineStatus.Error)?.message
                ?: "No se pudo inicializar el motor integrado."
            taskDao.updateStateIfActive(taskId, DownloadStatus.FAILED.name, 0, err)
            return@withDownloadSlot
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
        var retriedDnsFailure = false

        // Start without remote EJS downloads; enable them only if the first client hits a JS challenge.
        val strategies = listOf(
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

        var lastError: String? = null

        for ((index, strategy) in strategies.withIndex()) {
            val latestBeforeAttempt = taskDao.getById(taskId)
            if (latestBeforeAttempt == null || latestBeforeAttempt.parsedStatus == DownloadStatus.CANCELLED) {
                workDir.deleteRecursively()
                return@withDownloadSlot
            }

            // Keep partial files so yt-dlp can resume interrupted fragments.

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
            try {
                taskDao.updateStateIfActive(
                    taskId,
                    DownloadStatus.DOWNLOADING.name,
                    if (index == 0) 5 else 8,
                    null
                )

                YoutubeDL.getInstance().execute(request, processId) { progress, _, line ->
                    val pct = progress.toInt().coerceIn(0, 99)
                    val isConverting = line.contains("[ExtractAudio]", ignoreCase = true) ||
                        line.contains("[Merger]", ignoreCase = true) ||
                        line.contains("[EmbedSubtitle]", ignoreCase = true) ||
                        line.contains("[ffmpeg]", ignoreCase = true)
                    val nextStatus = if (isConverting) DownloadStatus.CONVERTING.name else DownloadStatus.DOWNLOADING.name
                    if (isConverting || pct >= lastSavedProgress + 2) {
                        lastSavedProgress = pct
                        repoScope.launch {
                            taskDao.updateProgressIfActive(
                                id = taskId,
                                status = nextStatus,
                                progress = if (isConverting) maxOf(pct, 92) else pct
                            )
                        }
                    }
                }

                val latestAfter = taskDao.getById(taskId)
                if (latestAfter == null || latestAfter.parsedStatus == DownloadStatus.CANCELLED) {
                    workDir.deleteRecursively()
                    return@withDownloadSlot
                }

                val producedFiles = workDir.listFiles()?.filter { it.isFile }.orEmpty()
                if (producedFiles.isEmpty()) {
                    lastError = "No se generó ningún archivo de salida."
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
                return@withDownloadSlot
            } catch (err: Throwable) {
                val latestOnErr = taskDao.getById(taskId)
                if (latestOnErr == null || latestOnErr.parsedStatus == DownloadStatus.CANCELLED) {
                    workDir.deleteRecursively()
                    return@withDownloadSlot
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
                    return@withDownloadSlot
                }

                if (isPrivateOrUnavailableError(msg)) {
                    workDir.deleteRecursively()
                    taskDao.updateStateIfActive(
                        taskId,
                        DownloadStatus.FAILED.name,
                        0,
                        "Este video es privado o no está disponible."
                    )
                    return@withDownloadSlot
                }

                if (isDnsResolutionError(msg)) {
                    if (retriedDnsFailure) break
                    retriedDnsFailure = true
                    disableAria2c = true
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
                        taskDao.updateStateIfActive(taskId, DownloadStatus.ANALYZING.name, 4, null)
                        val updateResult = updateEngineBinary(forceNightly = true)
                        if (updateResult.isFailure) {
                            autoUpdatedThisSession.set(false)
                        } else {
                            // Updated yt-dlp supports modern JS/EJS flags
                            disableJsRuntimeFlags = false
                            disableRemoteComponents = false
                        }
                    }
                    continue
                }

                if (isAria2cError(msg) && !disableAria2c) {
                    disableAria2c = true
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
                    // Continue loop to next client/format fallback strategy
                    continue
                }

                // Non-retryable fatal error: stop retrying
                break
            }
        }

        workDir.deleteRecursively()
        val finalMsg = when {
            lastError != null && isDnsResolutionError(lastError) ->
                "No se pudo resolver la dirección del servidor de descarga (DNS). Verifica tu conexión o el DNS privado e inténtalo de nuevo."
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
        addOption("--socket-timeout", "15")
        addOption("--retries", "4")
        addOption("--fragment-retries", "4")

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
        val task = taskDao.getById(taskId)
        val processId = task?.remoteJobId ?: "pulso_task_$taskId"
        taskDao.updateCancelledIfActive(taskId)
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }

    suspend fun deleteTask(taskId: Long) {
        val task = taskDao.getById(taskId)
        val processId = task?.remoteJobId ?: "pulso_task_$taskId"
        taskDao.updateCancelledIfActive(taskId)
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        taskDao.deleteById(taskId)
    }

    fun shutdownDownloads() {
        repoScope.launch {
            val taskIds = activeTaskIds.toList()
            taskIds.forEach { taskId ->
                val task = taskDao.getById(taskId)
                val processId = task?.remoteJobId ?: "pulso_task_$taskId"
                taskDao.updateCancelledIfActive(taskId)
                runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            }
        }
    }

    suspend fun resetForRetry(taskId: Long): Boolean {
        if (activeTaskIds.contains(taskId)) return false
        return taskDao.resetCancelledForRetry(taskId) > 0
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

    private fun isAria2cError(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("aria2c") ||
            lowered.contains("external downloader") ||
            lowered.contains("libaria2c")
    }

    private fun isDnsResolutionError(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("no address associated with hostname") ||
            lowered.contains("temporary failure in name resolution") ||
            lowered.contains("name or service not known") ||
            lowered.contains("failed to resolve") ||
            lowered.contains("getaddrinfo failed") ||
            lowered.contains("nodename nor servname")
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
