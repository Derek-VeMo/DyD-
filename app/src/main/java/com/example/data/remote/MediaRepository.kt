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
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

class MediaRepository(
    private val context: Context,
    private val taskDao: DownloadTaskDao
) {
    private val initMutex = Mutex()
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _engineStatus = MutableStateFlow<EngineStatus>(EngineStatus.Initializing)
    val engineStatus: StateFlow<EngineStatus> = _engineStatus.asStateFlow()

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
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

    suspend fun fetchMediaInfo(url: String, settings: AppSettings): Result<MediaInfo> = withContext(Dispatchers.IO) {
        val normalizedUrl = url.trim()
        if (!YouTubeUrlParser.isValidYouTubeUrl(normalizedUrl)) {
            return@withContext Result.failure(IllegalArgumentException("URL de YouTube no válida"))
        }

        val engineReady = ensureEngineReady()
        if (engineReady) {
            val localResult = runCatching { extractInfoOnDevice(normalizedUrl) }
            if (localResult.isSuccess) return@withContext localResult

            val errMsg = localResult.exceptionOrNull()?.localizedMessage.orEmpty()
            if (isStrictMembersOnlyError(errMsg)) {
                return@withContext Result.success(
                    MediaInfo(
                        url = normalizedUrl,
                        title = "Contenido exclusivo para miembros",
                        channel = "YouTube",
                        thumbnailUrl = YouTubeUrlParser.thumbnailUrlForVideo(normalizedUrl),
                        durationLabel = "--:--",
                        kind = MediaKind.VIDEO,
                        availability = Availability.MEMBERS_ONLY,
                        isPreviewOnly = false,
                        membersOnlyReason = "YouTube exige una cuenta con membresía activa para acceder a este video."
                    )
                )
            }
        }

        // Fast fallback preview via YouTube oEmbed while preserving direct download capability
        val oEmbed = fetchOEmbedPreview(normalizedUrl)
        val detectedKind = YouTubeUrlParser.detectKind(normalizedUrl)
        Result.success(
            MediaInfo(
                url = normalizedUrl,
                title = oEmbed?.title?.takeIf { it.isNotBlank() }
                    ?: when (detectedKind) {
                        MediaKind.PLAYLIST -> "Lista de reproducción de YouTube"
                        MediaKind.LIVE -> "Transmisión en vivo de YouTube"
                        MediaKind.VIDEO -> "Video de YouTube"
                    },
                channel = oEmbed?.author_name?.takeIf { it.isNotBlank() } ?: "YouTube",
                thumbnailUrl = oEmbed?.thumbnail_url?.takeIf { it.isNotBlank() }
                    ?: YouTubeUrlParser.thumbnailUrlForVideo(normalizedUrl),
                durationLabel = when (detectedKind) {
                    MediaKind.LIVE -> "EN VIVO"
                    MediaKind.PLAYLIST -> "LISTA"
                    MediaKind.VIDEO -> "--:--"
                },
                kind = detectedKind,
                availability = Availability.PUBLIC,
                isPreviewOnly = false,
                availableResolutions = MediaInfo.DEFAULT_RESOLUTIONS,
                availableBitrates = MediaInfo.DEFAULT_BITRATES,
                audioTracks = MediaInfo.DEFAULT_AUDIO_TRACKS,
                subtitles = MediaInfo.DEFAULT_SUBTITLES
            )
        )
    }

    private fun extractInfoOnDevice(url: String): MediaInfo {
        val request = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--flat-playlist")
            addOption("--no-warnings")
            addOption("--skip-download")
            addOption("--extractor-args", "youtube:player_client=android_vr,ios,mweb,web")
        }

        val response = YoutubeDL.getInstance().execute(request)
        val json = JSONObject(response.out.trim())
        val type = json.optString("_type")

        if (type == "playlist") {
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

        val isLive = json.optBoolean("is_live", false)
        val availRaw = json.optString("availability").lowercase(Locale.ROOT)
        val availability = if (availRaw == "subscriber_only" || availRaw == "premium_only") {
            Availability.MEMBERS_ONLY
        } else {
            Availability.PUBLIC
        }

        val heights = sortedSetOf<Int>()
        val audioTracks = mutableListOf(
            AudioTrackOption(id = "orig", label = "Audio original", languageCode = "orig", isOriginal = true)
        )
        val seenLangs = mutableSetOf("orig")

        val formats = json.optJSONArray("formats")
        if (formats != null) {
            for (i in 0 until formats.length()) {
                val f = formats.optJSONObject(i) ?: continue
                val vcodec = f.optString("vcodec", "none")
                val acodec = f.optString("acodec", "none")
                val height = f.optInt("height", 0)
                if (vcodec != "none" && height in setOf(360, 480, 720, 1080, 1440, 2160)) {
                    heights.add(height)
                }
                val lang = f.optString("language")
                if (acodec != "none" && lang.isNotBlank() && seenLangs.add(lang)) {
                    val note = f.optString("language_note").ifBlank { lang.uppercase(Locale.ROOT) }
                    audioTracks.add(AudioTrackOption(id = lang, label = note, languageCode = lang))
                }
            }
        }

        val resolutions = if (heights.isNotEmpty()) {
            heights.map { "${it}p" }
        } else {
            MediaInfo.DEFAULT_RESOLUTIONS
        }

        val subtitles = mutableListOf<SubtitleOption>()
        val seenSubs = mutableSetOf<String>()
        val subsJson = json.optJSONObject("subtitles")
        subsJson?.keys()?.forEach { langCode ->
            if (subtitles.size < 10 && seenSubs.add(langCode)) {
                subtitles.add(SubtitleOption(langCode, langCode.uppercase(Locale.ROOT), false))
            }
        }
        val autoSubsJson = json.optJSONObject("automatic_captions")
        val priorityLangs = listOf("es", "en", "pt", "fr", "de", "it")
        autoSubsJson?.keys()?.forEach { langCode ->
            if (langCode in priorityLangs && seenSubs.add(langCode)) {
                subtitles.add(SubtitleOption(langCode, "${langCode.uppercase(Locale.ROOT)} (auto)", true))
            }
        }
        if (subtitles.isEmpty()) subtitles.addAll(MediaInfo.DEFAULT_SUBTITLES)

        return MediaInfo(
            url = url,
            title = json.optString("title").ifBlank { "Video de YouTube" },
            channel = json.optString("uploader").ifBlank {
                json.optString("channel").ifBlank { "YouTube" }
            },
            thumbnailUrl = json.optString("thumbnail").ifBlank {
                YouTubeUrlParser.thumbnailUrlForVideo(url)
            },
            durationLabel = formatDuration(json.optLong("duration", 0L), isLive),
            kind = if (isLive) MediaKind.LIVE else MediaKind.VIDEO,
            availability = availability,
            isPreviewOnly = false,
            availableResolutions = resolutions,
            availableBitrates = MediaInfo.DEFAULT_BITRATES,
            audioTracks = audioTracks.take(8),
            subtitles = subtitles,
            membersOnlyReason = if (availability == Availability.MEMBERS_ONLY) {
                "YouTube exige una cuenta con membresía activa para acceder a este video."
            } else {
                null
            }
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

    suspend fun processDownloadJob(taskId: Long, settings: AppSettings) = withContext(Dispatchers.IO) {
        val task = taskDao.getById(taskId) ?: return@withContext
        if (task.parsedStatus == DownloadStatus.MEMBERS_ONLY || task.parsedStatus == DownloadStatus.CANCELLED) {
            return@withContext
        }

        taskDao.updateState(taskId, DownloadStatus.ANALYZING.name, 2, null)

        val ready = ensureEngineReady()
        if (!ready) {
            val err = (_engineStatus.value as? EngineStatus.Error)?.message
                ?: "No se pudo inicializar el motor integrado."
            taskDao.updateState(taskId, DownloadStatus.FAILED.name, 0, err)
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

        val request = YoutubeDLRequest(task.sourceUrl).apply {
            addOption("-o", "${workDir.absolutePath}/%(title).100s.%(ext)s")
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--no-mtime")
            addOption("--extractor-args", "youtube:player_client=android_vr,ios,mweb,web")

            if (task.liveModeLabel == "DVR") {
                addOption("--live-from-start")
            }

            if (isAudio) {
                addOption("-f", "bestaudio/best")
                addOption("-x")
                addOption("--audio-format", "mp3")
                addOption("--audio-quality", "${bitrate}K")
            } else {
                val trackLang = task.audioTrackLabel.takeIf {
                    it.isNotBlank() && !it.equals("Audio original", ignoreCase = true)
                }
                val formatExpr = if (trackLang != null) {
                    "bestvideo[height<=$height]+bestaudio[language=$trackLang]/bestvideo[height<=$height]+bestaudio/best[height<=$height]/best"
                } else {
                    "bestvideo[height<=$height]+bestaudio/best[height<=$height]/best"
                }
                addOption("-f", formatExpr)
                addOption("--merge-output-format", "mp4")

                if (!task.subtitleLanguage.isNullOrBlank()) {
                    addOption("--write-subs")
                    addOption("--write-auto-subs")
                    addOption("--sub-langs", task.subtitleLanguage)
                    if (task.embedSubtitles) {
                        addOption("--embed-subs")
                    }
                }
            }
        }

        var lastSavedProgress = -1
        try {
            taskDao.updateState(taskId, DownloadStatus.DOWNLOADING.name, 5, null)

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
                        val current = taskDao.getById(taskId)
                        if (current != null && current.parsedStatus != DownloadStatus.CANCELLED) {
                            taskDao.updateState(taskId, nextStatus, if (isConverting) maxOf(pct, 92) else pct, null)
                        }
                    }
                }
            }

            val latestLocal = taskDao.getById(taskId)
            if (latestLocal == null || latestLocal.parsedStatus == DownloadStatus.CANCELLED) {
                workDir.deleteRecursively()
                return@withContext
            }

            val producedFiles = workDir.listFiles()?.filter { it.isFile }.orEmpty()
            if (producedFiles.isEmpty()) {
                taskDao.updateState(taskId, DownloadStatus.FAILED.name, 0, "No se generó ningún archivo.")
                workDir.deleteRecursively()
                return@withContext
            }

            val targetExt = if (isAudio) "mp3" else "mp4"
            val outputFile = producedFiles.firstOrNull { it.extension.equals(targetExt, ignoreCase = true) }
                ?: producedFiles.maxByOrNull { it.length() }
                ?: producedFiles.first()

            val mime = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(outputFile.extension.lowercase(Locale.ROOT))
                ?: if (isAudio) "audio/mpeg" else "video/mp4"

            val safeName = sanitizeFileName(outputFile.name)
            saveFileToMediaStore(taskId, outputFile, safeName, mime)
            workDir.deleteRecursively()
        } catch (err: Throwable) {
            workDir.deleteRecursively()
            val latestLocal = taskDao.getById(taskId)
            if (latestLocal == null || latestLocal.parsedStatus == DownloadStatus.CANCELLED) {
                return@withContext
            }
            val msg = err.localizedMessage ?: err.message ?: "Error al procesar la descarga."
            when {
                isStrictMembersOnlyError(msg) -> taskDao.updateState(
                    taskId,
                    DownloadStatus.MEMBERS_ONLY.name,
                    0,
                    "YouTube requiere una membresía activa para descargar este contenido."
                )
                isPrivateOrUnavailableError(msg) -> taskDao.updateState(
                    taskId,
                    DownloadStatus.FAILED.name,
                    0,
                    "Este video es privado o no está disponible."
                )
                else -> taskDao.updateState(
                    taskId,
                    DownloadStatus.FAILED.name,
                    0,
                    msg.take(220)
                )
            }
        }
    }

    private suspend fun saveFileToMediaStore(
        taskId: Long,
        sourceFile: File,
        fileName: String,
        mimeType: String
    ) {
        val savedUri: Uri
        val fileSize = sourceFile.length()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/PulsoMedia")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            savedUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("No se pudo crear el archivo en Descargas/PulsoMedia")
            resolver.openOutputStream(savedUri)?.use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("No se pudo escribir el archivo en Descargas")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(savedUri, values, null, null)
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "PulsoMedia"
            )
            if (!dir.exists()) dir.mkdirs()
            val dest = File(dir, fileName)
            FileOutputStream(dest).use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out) }
            }
            savedUri = Uri.fromFile(dest)
        }

        taskDao.markCompleted(
            id = taskId,
            status = DownloadStatus.COMPLETED.name,
            localUri = savedUri.toString(),
            mimeType = mimeType,
            fileName = fileName,
            sizeBytes = fileSize
        )
    }

    suspend fun cancelTask(taskId: Long) {
        val task = taskDao.getById(taskId)
        val processId = task?.remoteJobId ?: "pulso_task_$taskId"
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        taskDao.updateState(taskId, DownloadStatus.CANCELLED.name, 0, null)
    }

    suspend fun deleteTask(taskId: Long) {
        val task = taskDao.getById(taskId)
        val processId = task?.remoteJobId ?: "pulso_task_$taskId"
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        taskDao.deleteById(taskId)
    }

    suspend fun resetForRetry(taskId: Long) {
        taskDao.updateState(taskId, DownloadStatus.QUEUED.name, 0, null)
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
