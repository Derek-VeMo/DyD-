package com.example.data.remote

import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class RangeChunk(
    val index: Int,
    val startInclusive: Long,
    val endInclusive: Long
) {
    val sizeBytes: Long
        get() = (endInclusive - startInclusive + 1L).coerceAtLeast(0L)

    fun toRangeHeader(): String = "bytes=$startInclusive-$endInclusive"
}

data class CombinedProgressSnapshot(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val percent: Int,
    val speedBytesPerSec: Double,
    val etaSeconds: Long
) {
    fun formatStatus(prefix: String = "Rápido nativo"): String {
        val parts = mutableListOf(prefix)
        if (speedBytesPerSec > 0.0) {
            val mbPerSec = speedBytesPerSec / (1024.0 * 1024.0)
            val kbPerSec = speedBytesPerSec / 1024.0
            parts.add(
                if (mbPerSec >= 1.0) String.format(Locale.US, "%.1f MB/s", mbPerSec)
                else String.format(Locale.US, "%.0f KB/s", kbPerSec)
            )
        }
        if (etaSeconds > 0L && etaSeconds < 86_400L) {
            val m = etaSeconds / 60L
            val s = etaSeconds % 60L
            parts.add(String.format(Locale.US, "ETA %02d:%02d", m, s))
        }
        if (totalBytes <= 0L) {
            val mbDone = downloadedBytes / (1024.0 * 1024.0)
            parts.add(String.format(Locale.US, "%.1f MB", mbDone))
        }
        return parts.joinToString(" · ")
    }
}

internal object RangeChunkPlanner {

    private val CONTENT_RANGE_REGEX = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)
    const val MIN_ADAPTIVE_CHUNK_BYTES: Long = 512L * 1024L

    fun computeOptimalChunkSize(
        totalBytes: Long,
        configuredChunkBytes: Long,
        targetConnections: Int
    ): Long {
        if (totalBytes <= 0L || configuredChunkBytes <= 0L) return configuredChunkBytes.coerceAtLeast(1L)
        val conns = targetConnections.coerceIn(1, 6)
        if (conns == 1) return configuredChunkBytes
        val evenSplit = (totalBytes + conns - 1L) / conns
        return when {
            evenSplit >= configuredChunkBytes -> configuredChunkBytes
            evenSplit <= MIN_ADAPTIVE_CHUNK_BYTES -> minOf(MIN_ADAPTIVE_CHUNK_BYTES, totalBytes)
            else -> evenSplit
        }
    }

    fun planChunks(totalBytes: Long, chunkSizeBytes: Long): List<RangeChunk> {
        if (totalBytes <= 0L || chunkSizeBytes <= 0L) return emptyList()
        val chunks = mutableListOf<RangeChunk>()
        var start = 0L
        var index = 0
        val firstChunkSize = minOf(MIN_ADAPTIVE_CHUNK_BYTES, chunkSizeBytes)
        while (start < totalBytes) {
            val size = if (index == 0) firstChunkSize else chunkSizeBytes
            val end = minOf(start + size - 1L, totalBytes - 1L)
            chunks.add(RangeChunk(index = index, startInclusive = start, endInclusive = end))
            start = end + 1L
            index++
        }
        return chunks
    }

    fun parseContentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val match = CONTENT_RANGE_REGEX.find(header.trim()) ?: return null
        return match.groupValues.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }
    }
}

/**
 * Adaptive concurrency limiter for HTTP Range chunks. Starts at [initialLimit]
 * (typically 2-6 per track) and immediately downgrades to 1 if the server ignores
 * Range (HTTP 200) or throttles with HTTP 403.
 */
class AdaptiveConcurrencyController(initialLimit: Int) {
    private val current = AtomicInteger(initialLimit.coerceIn(1, 6))
    private val downgraded = AtomicBoolean(false)

    val currentLimit: Int
        get() = current.get()

    val isDowngraded: Boolean
        get() = downgraded.get()

    fun downgradeToLinear() {
        downgraded.set(true)
        current.set(1)
    }

    fun stepDownOnThrottle() {
        val next = (current.get() - 1).coerceAtLeast(1)
        current.set(next)
        if (next == 1) downgraded.set(true)
    }
}

/**
 * Aggregates real-time bytes across parallel video + audio tracks and computes
 * smoothed transfer speed and ETA without allocating on hot loops.
 */
class CombinedProgressTracker(
    initialTotalBytes: Long,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val downloaded = AtomicLong(0L)
    private val total = AtomicLong(initialTotalBytes.coerceAtLeast(0L))
    private val startBytes = AtomicLong(0L)
    private val lastSampleMs = AtomicLong(clockMs())
    private val lastSampleBytes = AtomicLong(0L)

    @Volatile
    private var smoothedSpeed: Double = 0.0

    fun setInitialDownloaded(bytes: Long) {
        val safe = bytes.coerceAtLeast(0L)
        downloaded.set(safe)
        startBytes.set(safe)
        lastSampleBytes.set(safe)
        lastSampleMs.set(clockMs())
    }

    fun addExpectedTotal(additionalBytes: Long) {
        if (additionalBytes > 0L) {
            total.addAndGet(additionalBytes)
        }
    }

    fun addDownloaded(bytes: Long) {
        if (bytes > 0L) {
            downloaded.addAndGet(bytes)
        }
    }

    fun snapshot(): CombinedProgressSnapshot {
        val now = clockMs()
        val done = downloaded.get()
        val expected = total.get()

        val dtMs = now - lastSampleMs.get()
        if (dtMs >= 400L) {
            val prevBytes = lastSampleBytes.get()
            val instantSpeed = ((done - prevBytes).coerceAtLeast(0L) * 1000.0) / dtMs.toDouble()
            smoothedSpeed = if (smoothedSpeed <= 0.0) {
                instantSpeed
            } else {
                smoothedSpeed * 0.65 + instantSpeed * 0.35
            }
            lastSampleMs.set(now)
            lastSampleBytes.set(done)
        }

        val percent = if (expected > 0L) {
            ((done.toDouble() / expected.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        } else {
            0
        }

        val remaining = (expected - done).coerceAtLeast(0L)
        val etaSeconds = if (expected > 0L && smoothedSpeed > 1.0) {
            (remaining / smoothedSpeed).toLong().coerceAtLeast(0L)
        } else {
            0L
        }

        return CombinedProgressSnapshot(
            downloadedBytes = done,
            totalBytes = expected,
            percent = percent,
            speedBytesPerSec = smoothedSpeed,
            etaSeconds = etaSeconds
        )
    }
}
