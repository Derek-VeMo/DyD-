package com.example.data.remote

import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe in-memory TTL cache for InnerTube player responses, visitorData,
 * and optional refreshed apiKey so repeated actions (prefetch -> sheet -> download
 * and playlist lookahead) skip redundant network round-trips.
 */
class InnerTubeCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val playerEntries = ConcurrentHashMap<String, InnerTubePlayerResult>()

    @Volatile
    private var cachedVisitorData: String? = null

    @Volatile
    private var visitorDataUpdatedAtMs: Long = 0L

    @Volatile
    private var cachedApiKey: String? = null

    fun putPlayer(result: InnerTubePlayerResult) {
        pruneExpired()
        playerEntries[result.videoId] = result
        if (!result.visitorData.isNullOrBlank()) {
            putVisitorData(result.visitorData)
        }
    }

    fun getValidPlayer(videoId: String): InnerTubePlayerResult? {
        val entry = playerEntries[videoId] ?: return null
        if (isExpired(entry.fetchedAtMs)) {
            playerEntries.remove(videoId)
            return null
        }
        return entry
    }

    fun invalidatePlayer(videoId: String) {
        playerEntries.remove(videoId)
    }

    fun putVisitorData(visitorData: String) {
        val trimmed = visitorData.trim()
        if (trimmed.isNotBlank()) {
            cachedVisitorData = trimmed
            visitorDataUpdatedAtMs = clock()
        }
    }

    fun getVisitorData(): String? {
        val current = cachedVisitorData ?: return null
        if (isExpired(visitorDataUpdatedAtMs)) {
            cachedVisitorData = null
            return null
        }
        return current
    }

    fun putApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isNotBlank()) cachedApiKey = trimmed
    }

    fun getApiKey(): String? = cachedApiKey

    fun pruneExpired() {
        val iterator = playerEntries.entries.iterator()
        while (iterator.hasNext()) {
            val (_, entry) = iterator.next()
            if (isExpired(entry.fetchedAtMs)) {
                iterator.remove()
            }
        }
    }

    fun size(): Int {
        pruneExpired()
        return playerEntries.size
    }

    private fun isExpired(timestampMs: Long): Boolean {
        return clock() - timestampMs > ttlMs
    }

    companion object {
        const val DEFAULT_TTL_MS: Long = 15L * 60L * 1000L
    }
}
