package com.example.data.remote

import java.io.File
import java.security.MessageDigest
import java.util.Locale

data class CachedMediaInfo(
    val infoJsonFile: File,
    val hasFragmentedStreams: Boolean,
    val hasProgressiveStreams: Boolean,
    val createdAtMs: Long
)

class MediaInfoCache(
    private val cacheRootDir: File,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val dir: File
        get() = File(cacheRootDir, "info_cache").apply { if (!exists()) mkdirs() }

    private val entries = java.util.concurrent.ConcurrentHashMap<String, CachedMediaInfo>()

    fun put(
        url: String,
        rawJson: String,
        hasFragmentedStreams: Boolean,
        hasProgressiveStreams: Boolean
    ): CachedMediaInfo? {
        val key = keyForUrl(url)
        return runCatching {
            pruneExpired()
            val target = File(dir, "$key.info.json")
            val temp = File(dir, "$key.info.json.tmp")
            temp.writeText(rawJson)
            if (!temp.renameTo(target)) {
                target.writeText(rawJson)
                temp.delete()
            }
            CachedMediaInfo(
                infoJsonFile = target,
                hasFragmentedStreams = hasFragmentedStreams,
                hasProgressiveStreams = hasProgressiveStreams,
                createdAtMs = clock()
            ).also { entries[key] = it }
        }.getOrNull()
    }

    fun getValid(url: String): CachedMediaInfo? {
        val key = keyForUrl(url)
        val entry = entries[key] ?: return null
        val age = clock() - entry.createdAtMs
        if (age > ttlMs || !entry.infoJsonFile.exists() || entry.infoJsonFile.length() == 0L) {
            invalidate(url)
            return null
        }
        return entry
    }

    fun invalidate(url: String) {
        val key = keyForUrl(url)
        entries.remove(key)?.let { runCatching { it.infoJsonFile.delete() } }
        runCatching { File(dir, "$key.info.json").delete() }
    }

    fun pruneExpired() {
        val now = clock()
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (now - entry.createdAtMs > ttlMs || !entry.infoJsonFile.exists()) {
                runCatching { entry.infoJsonFile.delete() }
                iterator.remove()
                runCatching { File(dir, "$key.info.json").delete() }
            }
        }
        // Clean stray orphaned files left from previous process runs
        runCatching {
            dir.listFiles()?.forEach { file ->
                if (now - file.lastModified() > ttlMs) file.delete()
            }
        }
    }

    fun clearAll() {
        entries.clear()
        runCatching {
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    private fun keyForUrl(rawUrl: String): String {
        val normalized = rawUrl.trim().lowercase(Locale.ROOT)
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    companion object {
        const val DEFAULT_TTL_MS: Long = 15L * 60L * 1000L
    }
}
