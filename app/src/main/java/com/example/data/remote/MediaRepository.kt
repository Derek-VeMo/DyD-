package com.example.data.remote

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.data.local.DownloadTaskDao
import com.example.data.local.DownloadTaskEntity
import com.example.data.model.AppSettings
import com.example.data.model.AudioTrackOption
import com.example.data.model.Availability
import com.example.data.model.DownloadFormat
import com.example.data.model.DownloadStatus
import com.example.data.model.MediaInfo
import com.example.data.model.MediaKind
import com.example.data.model.PlaylistEntry
import com.example.data.model.ServerConnectionState
import com.example.data.model.SubtitleOption
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class MediaRepository(
    private val context: Context,
    private val taskDao: DownloadTaskDao
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val oEmbedAdapter = moshi.adapter(OEmbedResponse::class.java)
    private val healthAdapter = moshi.adapter(BackendHealthResponse::class.java)
    private val infoReqAdapter = moshi.adapter(BackendInfoRequest::class.java)
    private val infoResAdapter = moshi.adapter(BackendInfoResponse::class.java)
    private val jobReqAdapter = moshi.adapter(BackendCreateJobRequest::class.java)
    private val jobResAdapter = moshi.adapter(BackendJobResponse::class.java)

    val tasksFlow: Flow<List<DownloadTaskEntity>> = taskDao.observeAll()

    suspend fun testBackendConnection(baseUrl: String): ServerConnectionState = withContext(Dispatchers.IO) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        if (cleanUrl.isBlank()) return@withContext ServerConnectionState.NotConfigured
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            return@withContext ServerConnectionState.Error("La URL debe empezar con https:// o http://")
        }
        runCatching {
            val req = Request.Builder()
                .url("$cleanUrl/api/health")
                .get()
                .build()
            okHttpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    return@withContext ServerConnectionState.Error("HTTP ${res.code}: servidor no disponible")
                }
                val body = res.body?.string().orEmpty()
                val dto = runCatching { healthAdapter.fromJson(body) }.getOrNull()
                ServerConnectionState.Connected(dto?.version ?: "OK")
            }
        }.getOrElse { err ->
            ServerConnectionState.Error(err.localizedMessage ?: "No se pudo conectar al servidor")
        }
    }

    suspend fun fetchMediaInfo(url: String, settings: AppSettings): Result<MediaInfo> = withContext(Dispatchers.IO) {
        val normalizedUrl = url.trim()
        if (!YouTubeUrlParser.isValidYouTubeUrl(normalizedUrl)) {
            return@withContext Result.failure(IllegalArgumentException("URL de YouTube no válida"))
        }

        val backendUrl = settings.backendBaseUrl.trim().trimEnd('/')
        if (backendUrl.isNotBlank()) {
            val backendResult = fetchInfoFromBackend(backendUrl, normalizedUrl)
            if (backendResult.isSuccess) return@withContext backendResult
        }

        // Fallback: real public preview using YouTube oEmbed
        val oEmbed = fetchOEmbedPreview(normalizedUrl)
        val detectedKind = YouTubeUrlParser.detectKind(normalizedUrl)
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
                    MediaKind.VIDEO -> "--:--"
                },
                kind = detectedKind,
                availability = Availability.PUBLIC,
                isPreviewOnly = backendUrl.isBlank(),
                availableResolutions = MediaInfo.DEFAULT_RESOLUTIONS,
                availableBitrates = MediaInfo.DEFAULT_BITRATES,
                audioTracks = MediaInfo.DEFAULT_AUDIO_TRACKS,
                subtitles = MediaInfo.DEFAULT_SUBTITLES
            )
        )
    }

    private fun fetchInfoFromBackend(baseUrl: String, targetUrl: String): Result<MediaInfo> = runCatching {
        val jsonBody = infoReqAdapter.toJson(BackendInfoRequest(targetUrl))
        val req = Request.Builder()
            .url("$baseUrl/api/info")
            .post(jsonBody.toRequestBody(jsonMediaType))
            .build()
        okHttpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                throw IllegalStateException("Backend HTTP ${res.code}")
            }
            val body = res.body?.string().orEmpty()
            val dto = infoResAdapter.fromJson(body) ?: throw IllegalStateException("Respuesta inválida")
            val kind = runCatching { MediaKind.valueOf(dto.kind.uppercase()) }.getOrDefault(YouTubeUrlParser.detectKind(targetUrl))
            val availability = runCatching { Availability.valueOf(dto.availability.uppercase()) }
                .getOrDefault(Availability.PUBLIC)

            val audioTracks = dto.audioTracks?.map {
                AudioTrackOption(it.id, it.label, it.languageCode, it.isOriginal)
            }?.takeIf { it.isNotEmpty() } ?: MediaInfo.DEFAULT_AUDIO_TRACKS

            val subtitles = dto.subtitles?.map {
                SubtitleOption(it.languageCode, it.label, it.isAutoGenerated)
            }?.takeIf { it.isNotEmpty() } ?: MediaInfo.DEFAULT_SUBTITLES

            val entries = dto.playlistEntries?.map { item ->
                PlaylistEntry(
                    id = item.id,
                    url = item.url,
                    title = item.title,
                    channel = item.channel.ifBlank { "YouTube" },
                    durationLabel = item.durationLabel,
                    thumbnailUrl = item.thumbnailUrl,
                    availability = runCatching { Availability.valueOf(item.availability.uppercase()) }
                        .getOrDefault(Availability.PUBLIC)
                )
            } ?: emptyList()

            MediaInfo(
                url = dto.url ?: targetUrl,
                title = dto.title ?: "Contenido multimedia",
                channel = dto.channel ?: "YouTube",
                thumbnailUrl = dto.thumbnailUrl ?: YouTubeUrlParser.thumbnailUrlForVideo(targetUrl),
                durationLabel = dto.durationLabel ?: if (kind == MediaKind.LIVE) "EN VIVO" else "--:--",
                kind = kind,
                availability = availability,
                isPreviewOnly = false,
                availableResolutions = dto.resolutions?.takeIf { it.isNotEmpty() } ?: MediaInfo.DEFAULT_RESOLUTIONS,
                availableBitrates = dto.bitrates?.takeIf { it.isNotEmpty() } ?: MediaInfo.DEFAULT_BITRATES,
                audioTracks = audioTracks,
                subtitles = subtitles,
                playlistEntries = entries,
                membersOnlyReason = dto.membersOnlyReason
            )
        }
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

        val backendUrl = settings.backendBaseUrl.trim().trimEnd('/')
        if (backendUrl.isBlank()) {
            taskDao.updateState(
                id = taskId,
                status = DownloadStatus.FAILED.name,
                progress = 0,
                errorMessage = "Configura la URL de tu servidor backend en Ajustes para procesar y descargar archivos reales."
            )
            return@withContext
        }

        taskDao.updateState(taskId, DownloadStatus.ANALYZING.name, 5, null)

        val isAudio = task.parsedFormat == DownloadFormat.AUDIO_MP3
        val bitrate = if (isAudio) task.qualityLabel.filter { it.isDigit() }.toIntOrNull() ?: settings.defaultAudioBitrateKbps else null
        val resolution = if (!isAudio) task.qualityLabel else null

        val createRes = runCatching {
            val payload = jobReqAdapter.toJson(
                BackendCreateJobRequest(
                    url = task.sourceUrl,
                    format = task.format,
                    resolution = resolution,
                    audioBitrateKbps = bitrate,
                    includeSubtitles = !task.subtitleLanguage.isNullOrBlank(),
                    subtitleLanguage = task.subtitleLanguage,
                    embedSubtitles = task.embedSubtitles,
                    audioTrackId = task.audioTrackLabel,
                    liveCaptureMode = task.liveModeLabel
                )
            )
            val req = Request.Builder()
                .url("$backendUrl/api/jobs")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            okHttpClient.newCall(req).execute().use { res ->
                if (res.code == 403) {
                    taskDao.updateState(
                        taskId,
                        DownloadStatus.MEMBERS_ONLY.name,
                        0,
                        "YouTube requiere una membresía activa para descargar este contenido."
                    )
                    return@withContext
                }
                if (!res.isSuccessful) {
                    throw IllegalStateException("Error del servidor (HTTP ${res.code})")
                }
                jobResAdapter.fromJson(res.body?.string().orEmpty())
                    ?: throw IllegalStateException("Respuesta de trabajo inválida")
            }
        }

        val initialJob = createRes.getOrElse { err ->
            taskDao.updateState(taskId, DownloadStatus.FAILED.name, 0, err.localizedMessage ?: "Error al crear trabajo")
            return@withContext
        }

        taskDao.updateRemoteJobId(taskId, initialJob.id)

        // Poll job status until complete, failed, or cancelled
        var currentJob = initialJob
        var attempts = 0
        while (attempts < 180) {
            val latestLocal = taskDao.getById(taskId)
            if (latestLocal == null || latestLocal.parsedStatus == DownloadStatus.CANCELLED) return@withContext

            when (currentJob.status.uppercase()) {
                "MEMBERS_ONLY" -> {
                    taskDao.updateState(
                        taskId,
                        DownloadStatus.MEMBERS_ONLY.name,
                        0,
                        currentJob.error ?: "Contenido exclusivo para miembros."
                    )
                    return@withContext
                }
                "FAILED", "ERROR" -> {
                    taskDao.updateState(
                        taskId,
                        DownloadStatus.FAILED.name,
                        currentJob.progress,
                        currentJob.error ?: "El servidor no pudo completar la descarga."
                    )
                    return@withContext
                }
                "COMPLETED", "READY" -> {
                    val downloadPath = currentJob.downloadPath ?: "/api/files/${currentJob.id}"
                    val fileUrl = if (downloadPath.startsWith("http")) downloadPath else "$backendUrl${if (downloadPath.startsWith("/")) "" else "/"}$downloadPath"
                    val fallbackExt = if (isAudio) "mp3" else "mp4"
                    val safeName = sanitizeFileName(currentJob.fileName ?: "${task.title}.$fallbackExt")
                    val mime = currentJob.mimeType ?: if (isAudio) "audio/mpeg" else "video/mp4"
                    downloadResultToMediaStore(taskId, fileUrl, safeName, mime)
                    return@withContext
                }
                "CONVERTING" -> {
                    taskDao.updateState(taskId, DownloadStatus.CONVERTING.name, currentJob.progress.coerceIn(0, 99), null)
                }
                else -> {
                    taskDao.updateState(taskId, DownloadStatus.DOWNLOADING.name, currentJob.progress.coerceIn(5, 95), null)
                }
            }

            delay(1500)
            attempts++
            currentJob = runCatching {
                val pollReq = Request.Builder()
                    .url("$backendUrl/api/jobs/${initialJob.id}")
                    .get()
                    .build()
                okHttpClient.newCall(pollReq).execute().use { res ->
                    if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
                    jobResAdapter.fromJson(res.body?.string().orEmpty()) ?: currentJob
                }
            }.getOrElse {
                taskDao.updateState(taskId, DownloadStatus.FAILED.name, currentJob.progress, "Se perdió la conexión con el servidor")
                return@withContext
            }
        }

        taskDao.updateState(taskId, DownloadStatus.FAILED.name, currentJob.progress, "Tiempo de espera agotado")
    }

    private suspend fun downloadResultToMediaStore(
        taskId: Long,
        fileUrl: String,
        fileName: String,
        mimeType: String
    ) {
        runCatching {
            val req = Request.Builder().url(fileUrl).get().build()
            okHttpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) throw IllegalStateException("Error al descargar archivo (HTTP ${res.code})")
                val body = res.body ?: throw IllegalStateException("Archivo vacío")
                val total = body.contentLength()

                val savedUri: Uri
                var copiedBytes = 0L

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/PulsoMedia")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    savedUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("No se pudo crear archivo en Descargas")
                    resolver.openOutputStream(savedUri)?.use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(8192)
                            var read: Int
                            while (input.read(buffer).also { read = it } != -1) {
                                out.write(buffer, 0, read)
                                copiedBytes += read
                                if (total > 0) {
                                    val pct = ((copiedBytes * 100) / total).toInt().coerceIn(0, 99)
                                    taskDao.updateState(taskId, DownloadStatus.DOWNLOADING.name, pct, null)
                                }
                            }
                        }
                    } ?: throw IllegalStateException("No se pudo escribir archivo")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(savedUri, values, null, null)
                } else {
                    val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "PulsoMedia")
                    if (!dir.exists()) dir.mkdirs()
                    val dest = File(dir, fileName)
                    FileOutputStream(dest).use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(8192)
                            var read: Int
                            while (input.read(buffer).also { read = it } != -1) {
                                out.write(buffer, 0, read)
                                copiedBytes += read
                            }
                        }
                    }
                    savedUri = Uri.fromFile(dest)
                }

                taskDao.markCompleted(
                    id = taskId,
                    status = DownloadStatus.COMPLETED.name,
                    localUri = savedUri.toString(),
                    mimeType = mimeType,
                    fileName = fileName,
                    sizeBytes = copiedBytes
                )
            }
        }.onFailure { err ->
            taskDao.updateState(taskId, DownloadStatus.FAILED.name, 0, err.localizedMessage ?: "Error guardando archivo")
        }
    }

    suspend fun cancelTask(taskId: Long) {
        taskDao.updateState(taskId, DownloadStatus.CANCELLED.name, 0, null)
    }

    suspend fun deleteTask(taskId: Long) {
        taskDao.deleteById(taskId)
    }

    suspend fun resetForRetry(taskId: Long) {
        taskDao.updateState(taskId, DownloadStatus.QUEUED.name, 0, null)
    }

    private fun sanitizeFileName(raw: String): String {
        return raw.replace(Regex("""[\\/:*?"<>|]"""), "_").take(120).ifBlank { "pulso_media" }
    }
}
