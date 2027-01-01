package com.example.data.remote

import android.os.StatFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class Http403Exception(message: String) : IOException(message)

class InsufficientStorageException(message: String) : IOException(message)

/**
 * High-speed HTTP Range downloader backed by dedicated HTTP/1.1 OkHttp sockets.
 *
 * Key characteristics:
 * - Zero extra HEAD probe (uses InnerTube contentLength or Content-Range from chunk 0).
 * - Checks free disk space via StatFs before RandomAccessFile.setLength preallocation.
 * - Direct positional writes with FileChannel and 256 KB buffers.
 * - Adaptive chunk sizing and concurrent video + audio track downloads feeding a single tracker.
 * - Persists completed chunk indices (.chunks) so pause/resume skips finished chunks.
 * - Automatically steps down concurrency or downgrades to linear on HTTP 200 or 403 throttling.
 */
class ParallelRangeDownloader(
    private val httpClientProvider: (socketTimeoutSeconds: Int) -> OkHttpClient = {
        SharedHttpClient.forStreaming(it)
    }
) {
    private companion object {
        const val BUFFER_SIZE = 256 * 1024
        const val FREE_SPACE_MARGIN_BYTES = 6L * 1024L * 1024L
        const val PROGRESS_REPORT_INTERVAL_MS = 280L
    }

    suspend fun downloadPlan(
        plan: NativeTrackPlan,
        workDir: File,
        chunkSizeBytes: Long,
        connectionsPerTrack: Int,
        socketTimeoutSeconds: Int,
        destinationSpaceDir: File? = null,
        onProgress: (CombinedProgressSnapshot) -> Unit
    ): Pair<File?, File?> = withContext(Dispatchers.IO) {
        workDir.mkdirs()
        val client = httpClientProvider(socketTimeoutSeconds)
        val tracker = CombinedProgressTracker(plan.expectedTotalBytes)
        val lastReportAt = AtomicLong(0L)

        val videoTarget = plan.videoStream?.let { File(workDir, "native_video.mp4") }
        val audioTarget = plan.audioStream?.let { File(workDir, "native_audio.m4a") }

        val totalExpected = plan.expectedTotalBytes
        if (totalExpected > 0L) {
            ensureEnoughDiskSpace(workDir, totalExpected)
            if (destinationSpaceDir != null) {
                ensureEnoughDiskSpace(destinationSpaceDir, totalExpected)
            }
        }

        val emitProgress: (Boolean) -> Unit = { force ->
            val now = System.currentTimeMillis()
            val prev = lastReportAt.get()
            if (force || now - prev >= PROGRESS_REPORT_INTERVAL_MS) {
                if (force || lastReportAt.compareAndSet(prev, now)) {
                    onProgress(tracker.snapshot())
                }
            }
        }

        coroutineScope {
            val videoJob = plan.videoStream?.let { stream ->
                val partFile = File(workDir, "native_video.mp4.part")
                val stateFile = File(workDir, "native_video.chunks")
                async {
                    downloadTrack(
                        client = client,
                        stream = stream,
                        userAgent = plan.userAgent,
                        partFile = partFile,
                        finalFile = videoTarget!!,
                        stateFile = stateFile,
                        chunkSizeBytes = chunkSizeBytes,
                        maxConnections = connectionsPerTrack,
                        tracker = tracker,
                        emitProgress = emitProgress
                    )
                    videoTarget
                }
            }

            val audioJob = plan.audioStream?.let { stream ->
                val partFile = File(workDir, "native_audio.m4a.part")
                val stateFile = File(workDir, "native_audio.chunks")
                async {
                    downloadTrack(
                        client = client,
                        stream = stream,
                        userAgent = plan.userAgent,
                        partFile = partFile,
                        finalFile = audioTarget!!,
                        stateFile = stateFile,
                        chunkSizeBytes = chunkSizeBytes,
                        maxConnections = connectionsPerTrack.coerceAtMost(3),
                        tracker = tracker,
                        emitProgress = emitProgress
                    )
                    audioTarget
                }
            }

            val results = listOfNotNull(videoJob, audioJob).awaitAll()
            emitProgress(true)
            val resolvedVideo = if (videoJob != null) results.first() else null
            val resolvedAudio = if (audioJob != null) results.last() else null
            resolvedVideo to resolvedAudio
        }
    }

    private suspend fun downloadTrack(
        client: OkHttpClient,
        stream: InnerTubeStream,
        userAgent: String,
        partFile: File,
        finalFile: File,
        stateFile: File,
        chunkSizeBytes: Long,
        maxConnections: Int,
        tracker: CombinedProgressTracker,
        emitProgress: (Boolean) -> Unit
    ) {
        val url = stream.url ?: throw IOException("URL vacía para pista ${stream.itag}")
        if (finalFile.exists() && finalFile.length() > 0L &&
            (stream.contentLength <= 0L || finalFile.length() == stream.contentLength)
        ) {
            tracker.addDownloaded(finalFile.length())
            emitProgress(false)
            return
        }

        val knownTotal = stream.contentLength
        val resolvedTotal: Long
        var initialChunkWritten = false
        val firstChunkEnd = RangeChunkPlanner.MIN_ADAPTIVE_CHUNK_BYTES - 1L

        if (knownTotal > 0L) {
            resolvedTotal = knownTotal
        } else {
            // Zero HEAD probe: fetch lightweight chunk 0 with GET Range and learn total from Content-Range
            val firstReq = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=0-$firstChunkEnd")
                .build()
            executeCancellable(client, firstReq).use { response ->
                when (response.code) {
                    403 -> throw Http403Exception("HTTP 403 al iniciar descarga directa.")
                    200 -> {
                        val contentLen = response.body?.contentLength() ?: -1L
                        if (contentLen > 0L) {
                            ensureEnoughDiskSpace(partFile.parentFile ?: partFile, contentLen)
                            tracker.addExpectedTotal(contentLen)
                        }
                        streamLinearFromResponse(response.body!!.byteStream(), partFile, tracker, emitProgress)
                        finalizePartFile(partFile, finalFile, stateFile)
                        return
                    }
                    206 -> {
                        val parsedTotal = RangeChunkPlanner.parseContentRangeTotal(response.header("Content-Range"))
                        if (parsedTotal == null || parsedTotal <= 0L) {
                            streamLinearFromResponse(response.body!!.byteStream(), partFile, tracker, emitProgress)
                            finalizePartFile(partFile, finalFile, stateFile)
                            return
                        }
                        resolvedTotal = parsedTotal
                        ensureEnoughDiskSpace(partFile.parentFile ?: partFile, resolvedTotal)
                        tracker.addExpectedTotal(resolvedTotal)
                        RandomAccessFile(partFile, "rw").use { raf ->
                            val channel = raf.channel
                            val buffer = ByteArray(BUFFER_SIZE)
                            val byteBuf = ByteBuffer.wrap(buffer)
                            var offset = 0L
                            response.body!!.byteStream().use { input ->
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    byteBuf.clear()
                                    byteBuf.limit(read)
                                    while (byteBuf.hasRemaining()) {
                                        offset += channel.write(byteBuf, offset)
                                    }
                                    tracker.addDownloaded(read.toLong())
                                    emitProgress(false)
                                }
                            }
                        }
                        saveCompletedChunk(stateFile, 0)
                        initialChunkWritten = true
                    }
                    else -> throw IOException("HTTP ${response.code} al consultar rango inicial.")
                }
            }
        }

        val maxConns = maxConnections.coerceIn(1, 6)
        val effectiveChunkSize = if (initialChunkWritten) {
            chunkSizeBytes
        } else {
            RangeChunkPlanner.computeOptimalChunkSize(resolvedTotal, chunkSizeBytes, maxConns)
        }
        val chunks = RangeChunkPlanner.planChunks(resolvedTotal, effectiveChunkSize)
        if (chunks.isEmpty()) {
            downloadLinear(client, url, userAgent, partFile, tracker, emitProgress)
            finalizePartFile(partFile, finalFile, stateFile)
            return
        }

        val completedChunks = loadCompletedChunks(stateFile).toMutableSet()
        if (initialChunkWritten) completedChunks.add(0)

        // Validate existing part file without synchronous full-file setLength preallocation
        if (!partFile.exists() || partFile.length() <= 0L || partFile.length() > resolvedTotal) {
            if (!initialChunkWritten) {
                completedChunks.clear()
                stateFile.delete()
                if (partFile.exists()) partFile.delete()
            }
        }

        val resumedBytes = chunks.filter { it.index in completedChunks }.sumOf { it.sizeBytes }
        if (resumedBytes > 0L && !initialChunkWritten) {
            tracker.addDownloaded(resumedBytes)
            emitProgress(false)
        }

        val pendingChunks = chunks.filterNot { it.index in completedChunks }
        if (pendingChunks.isEmpty()) {
            finalizePartFile(partFile, finalFile, stateFile)
            return
        }

        val controller = AdaptiveConcurrencyController(maxConns)
        val fallbackToLinear = AtomicBoolean(false)
        val syncCompleted = Collections.synchronizedSet(completedChunks)
        val stateLock = Any()
        val nextChunkIdx = AtomicInteger(0)

        RandomAccessFile(partFile, "rw").use { raf ->
            val channel = raf.channel

            try {
                coroutineScope {
                    val workers = (0 until maxConns).map { workerId ->
                        async {
                            while (!fallbackToLinear.get()) {
                                if (workerId >= controller.currentLimit) break
                                val idx = nextChunkIdx.getAndIncrement()
                                if (idx >= pendingChunks.size) break
                                val chunk = pendingChunks[idx]
                                downloadChunkWithRetry(
                                    client = client,
                                    url = url,
                                    userAgent = userAgent,
                                    chunk = chunk,
                                    channel = channel,
                                    controller = controller,
                                    fallbackToLinear = fallbackToLinear,
                                    tracker = tracker,
                                    emitProgress = emitProgress
                                )
                                if (!fallbackToLinear.get()) {
                                    syncCompleted.add(chunk.index)
                                    synchronized(stateLock) {
                                        appendCompletedChunk(stateFile, chunk.index)
                                    }
                                }
                            }
                        }
                    }
                    workers.awaitAll()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }

        if (fallbackToLinear.get()) {
            // Reset and download linearly in a single clean stream
            stateFile.delete()
            tracker.setInitialDownloaded(0L)
            downloadLinear(client, url, userAgent, partFile, tracker, emitProgress)
        }

        finalizePartFile(partFile, finalFile, stateFile)
    }

    private suspend fun downloadChunkWithRetry(
        client: OkHttpClient,
        url: String,
        userAgent: String,
        chunk: RangeChunk,
        channel: java.nio.channels.FileChannel,
        controller: AdaptiveConcurrencyController,
        fallbackToLinear: AtomicBoolean,
        tracker: CombinedProgressTracker,
        emitProgress: (Boolean) -> Unit
    ) {
        var lastError: Throwable? = null
        for (attempt in 0..1) {
            var writtenThisAttempt = 0L
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", userAgent)
                    .header("Accept-Encoding", "identity")
                    .header("Range", chunk.toRangeHeader())
                    .build()
                executeCancellable(client, request).use { response ->
                    when (response.code) {
                        200 -> {
                            // Server ignored Range header; switch to single linear download
                            controller.downgradeToLinear()
                            fallbackToLinear.set(true)
                            return
                        }
                        403 -> {
                            controller.stepDownOnThrottle()
                            throw Http403Exception("HTTP 403 en fragmento ${chunk.index}")
                        }
                        206 -> {
                            val buffer = ByteArray(BUFFER_SIZE)
                            val byteBuf = ByteBuffer.wrap(buffer)
                            var offset = chunk.startInclusive
                            val body = response.body ?: throw IOException("Cuerpo vacío en fragmento ${chunk.index}")
                            body.byteStream().use { input ->
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    byteBuf.clear()
                                    byteBuf.limit(read)
                                    while (byteBuf.hasRemaining()) {
                                        offset += channel.write(byteBuf, offset)
                                    }
                                    writtenThisAttempt += read.toLong()
                                    tracker.addDownloaded(read.toLong())
                                    emitProgress(false)
                                }
                            }
                            if (offset - chunk.startInclusive < chunk.sizeBytes) {
                                throw IOException("Fragmento ${chunk.index} incompleto")
                            }
                            return
                        }
                        else -> throw IOException("HTTP ${response.code} en fragmento ${chunk.index}")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                if (writtenThisAttempt > 0L) {
                    tracker.addDownloaded(-writtenThisAttempt)
                }
                lastError = err
                if (attempt == 0 && err !is Http403Exception) {
                    delay(350L)
                } else if (attempt == 0 && err is Http403Exception && chunk.index > 0) {
                    delay(500L)
                } else {
                    throw err
                }
            }
        }
        throw lastError ?: IOException("Error desconocido descargando fragmento ${chunk.index}")
    }

    private suspend fun downloadLinear(
        client: OkHttpClient,
        url: String,
        userAgent: String,
        partFile: File,
        tracker: CombinedProgressTracker,
        emitProgress: (Boolean) -> Unit
    ) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept-Encoding", "identity")
            .build()
        executeCancellable(client, request).use { response ->
            if (response.code == 403) throw Http403Exception("HTTP 403 en descarga lineal.")
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} en descarga lineal.")
            val body = response.body ?: throw IOException("Respuesta vacía en descarga lineal.")
            streamLinearFromResponse(body.byteStream(), partFile, tracker, emitProgress)
        }
    }

    private suspend fun executeCancellable(client: OkHttpClient, request: Request): Response {
        return suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        response.close()
                    }
                }
            })
        }
    }

    private fun streamLinearFromResponse(
        input: java.io.InputStream,
        partFile: File,
        tracker: CombinedProgressTracker,
        emitProgress: (Boolean) -> Unit
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        FileOutputStream(partFile, false).use { out ->
            input.use { stream ->
                while (true) {
                    val read = stream.read(buffer)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                    tracker.addDownloaded(read.toLong())
                    emitProgress(false)
                }
            }
        }
    }

    private fun finalizePartFile(partFile: File, finalFile: File, stateFile: File) {
        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }
        stateFile.delete()
    }

    private fun ensureEnoughDiskSpace(dir: File, requiredBytes: Long) {
        if (requiredBytes <= 0L) return
        val target = if (dir.exists()) dir else dir.parentFile ?: dir
        runCatching {
            val stats = StatFs(target.absolutePath)
            val available = stats.availableBytes
            val needed = requiredBytes + FREE_SPACE_MARGIN_BYTES
            if (available < needed) {
                val availMb = available / (1024L * 1024L)
                val needMb = needed / (1024L * 1024L)
                throw InsufficientStorageException(
                    "Espacio insuficiente: disponibles $availMb MB, necesarios $needMb MB."
                )
            }
        }.onFailure { err ->
            if (err is InsufficientStorageException) throw err
        }
    }

    private fun loadCompletedChunks(stateFile: File): Set<Int> {
        if (!stateFile.exists()) return emptySet()
        return runCatching {
            stateFile.readLines()
                .mapNotNull { it.trim().toIntOrNull() }
                .toSet()
        }.getOrDefault(emptySet())
    }

    private fun saveCompletedChunk(stateFile: File, index: Int) {
        runCatching { stateFile.writeText("$index\n") }
    }

    private fun appendCompletedChunk(stateFile: File, index: Int) {
        runCatching { stateFile.appendText("$index\n") }
    }
}
