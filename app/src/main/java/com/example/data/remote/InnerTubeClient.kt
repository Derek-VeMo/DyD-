package com.example.data.remote

import com.example.data.model.PlaylistEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class InnerTubeClient(
    val cache: InnerTubeCache = InnerTubeCache(),
    private val httpClient: OkHttpClient = SharedHttpClient.forApi(8L)
) {
    private companion object {
        const val PLAYER_ENDPOINT = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        const val BROWSE_ENDPOINT = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
        const val WEB_CLIENT_VERSION = "2.20250401.00.00"
        const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun numericClientId(clientName: String): String? = when (clientName.uppercase()) {
            "WEB" -> "1"
            "MWEB" -> "2"
            "ANDROID" -> "3"
            "IOS" -> "5"
            "ANDROID_VR" -> "28"
            "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> "85"
            else -> null
        }

        fun androidSdkFor(clientName: String, osVersion: String): Int? = when (clientName.uppercase()) {
            "ANDROID_VR" -> 32
            "ANDROID" -> when {
                osVersion.startsWith("15") -> 35
                osVersion.startsWith("14") -> 34
                osVersion.startsWith("13") -> 33
                else -> 32
            }
            else -> null
        }
    }

    /**
     * Pre-warms DNS + TLS + HTTP/2 connection pool to youtube.com in the background
     * so the very first InnerTube resolve starts without cold handshake latency.
     */
    suspend fun warmUp() = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://www.youtube.com/generate_204")
                .head()
                .header("User-Agent", WEB_USER_AGENT)
                .build()
            httpClient.newCall(req).execute().close()
        }
    }

    /**
     * Pre-warms DNS + TLS + HTTP/1.1 connection pool for a resolved googlevideo CDN stream URL
     * while the user selects a format so download startup incurs zero TLS handshake delay.
     */
    suspend fun warmCdnHost(streamUrl: String) = withContext(Dispatchers.IO) {
        if (!streamUrl.startsWith("http")) return@withContext
        runCatching {
            val req = Request.Builder()
                .url(streamUrl)
                .get()
                .header("Range", "bytes=0-0")
                .header("User-Agent", WEB_USER_AGENT)
                .build()
            SharedHttpClient.forStreaming(8).newCall(req).execute().close()
        }
    }

    /**
     * Resolves video formats via staggered parallel racing with TRUE OkHttp call cancellation:
     * as soon as the fastest client returns valid direct streams, losing OkHttp calls are
     * immediately cancelled instead of blocking coroutineScope until timeout.
     */
    suspend fun resolvePlayer(
        videoId: String,
        rules: ExtractionRules,
        bypassCache: Boolean = false,
        excludedClients: Set<String> = emptySet()
    ): Result<InnerTubePlayerResult> = withContext(Dispatchers.IO) {
        if (!bypassCache) {
            cache.getValidPlayer(videoId)?.let { cached ->
                if (cached.clientName !in excludedClients) {
                    return@withContext Result.success(cached)
                }
            }
        }

        val allProfiles = rules.innertubeClients.ifEmpty { ExtractionRules.DEFAULT_INNERTUBE_CLIENTS }
        val profiles = allProfiles.filterNot { it.name in excludedClients }.ifEmpty { allProfiles }
        val startNs = System.nanoTime()

        coroutineScope {
            val winnerFound = AtomicBoolean(false)
            val outcomes = Channel<Result<InnerTubePlayerResult>>(capacity = profiles.size)
            val jobs = mutableListOf<Job>()

            for (profile in profiles) {
                val job = launch {
                    if (profile.staggerMs > 0L) {
                        delay(profile.staggerMs)
                    }
                    if (winnerFound.get()) {
                        outcomes.trySend(Result.failure(CancellationException("Cancelled after faster winner")))
                        return@launch
                    }
                    val attempt = fetchPlayerWithProfile(videoId, profile, startNs)
                    attempt.getOrNull()?.let { parsed ->
                        if (parsed.visitorData != null) {
                            cache.putVisitorData(parsed.visitorData)
                        }
                        if (parsed.hasDirectStreams || parsed.isMembersOnly) {
                            winnerFound.set(true)
                        }
                    }
                    outcomes.trySend(attempt)
                }
                jobs.add(job)
            }

            var bestFallback: InnerTubePlayerResult? = null
            var lastError: Throwable? = null
            var received = 0

            while (received < profiles.size) {
                val res = outcomes.receive()
                received++
                val value = res.getOrNull()
                if (value != null) {
                    if (value.isMembersOnly) {
                        jobs.forEach { it.cancel() }
                        cache.putPlayer(value)
                        return@coroutineScope Result.success(value)
                    }
                    if (value.hasDirectStreams) {
                        jobs.forEach { it.cancel() }
                        cache.putPlayer(value)
                        return@coroutineScope Result.success(value)
                    }
                    if (bestFallback == null || value.streams.size > bestFallback.streams.size) {
                        bestFallback = value
                    }
                } else {
                    val err = res.exceptionOrNull()
                    if (err != null && err !is CancellationException) {
                        lastError = err
                    }
                }
            }

            if (bestFallback != null) {
                Result.success(bestFallback)
            } else {
                Result.failure(lastError ?: IOException("InnerTube no devolvió formatos válidos."))
            }
        }
    }

    private suspend fun fetchPlayerWithProfile(
        videoId: String,
        profile: InnerTubeClientProfile,
        raceStartNs: Long
    ): Result<InnerTubePlayerResult> = try {
        val apiKey = cache.getApiKey()
        val url = if (!apiKey.isNullOrBlank()) "$PLAYER_ENDPOINT&key=$apiKey" else PLAYER_ENDPOINT
        val visitorData = cache.getVisitorData()

        val clientObj = JSONObject().apply {
            put("clientName", profile.name)
            put("clientVersion", profile.version)
            put("hl", "es")
            put("gl", "US")
            put("osName", profile.osName)
            put("osVersion", profile.osVersion)
            put("deviceModel", profile.deviceModel)
            put("userAgent", profile.userAgent)
            androidSdkFor(profile.name, profile.osVersion)?.let { put("androidSdkVersion", it) }
            if (!visitorData.isNullOrBlank()) {
                put("visitorData", visitorData)
            }
            if (profile.name.equals("ANDROID_VR", ignoreCase = true)) {
                put("deviceMake", "Oculus")
            } else if (profile.name.equals("IOS", ignoreCase = true)) {
                put("deviceMake", "Apple")
            } else if (profile.name.equals("ANDROID", ignoreCase = true)) {
                put("deviceMake", "Google")
            }
        }

        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put("context", JSONObject().put("client", clientObj))
        }

        val requestBuilder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("User-Agent", profile.userAgent)
            .header("X-YouTube-Client-Version", profile.version)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

        numericClientId(profile.name)?.let { id ->
            requestBuilder.header("X-YouTube-Client-Name", id)
        }
        // Only send web Origin for web-family clients; native mobile clients reject mismatched origins
        if (profile.name.equals("WEB", ignoreCase = true) || profile.name.equals("MWEB", ignoreCase = true)) {
            requestBuilder.header("Origin", "https://www.youtube.com")
        }
        if (!visitorData.isNullOrBlank()) {
            requestBuilder.header("X-Goog-Visitor-Id", visitorData)
        }

        val body = executeCancellable(requestBuilder.build(), "InnerTube ${profile.name}")
        if (body.isBlank()) throw IOException("Respuesta vacía de InnerTube (${profile.name})")
        val latencyMs = ((System.nanoTime() - raceStartNs) / 1_000_000L).coerceAtLeast(1L)
        Result.success(
            InnerTubeParser.parsePlayerResponse(
                videoId = videoId,
                clientName = profile.name,
                userAgent = profile.userAgent,
                rawJson = body,
                fetchedAtMs = System.currentTimeMillis(),
                latencyMs = latencyMs
            )
        )
    } catch (cancelled: CancellationException) {
        Result.failure(cancelled)
    } catch (err: Throwable) {
        Result.failure(err)
    }

    /**
     * Fetches playlist entries rapidly via /youtubei/v1/browse and paginates on demand
     * using continuation tokens up to [maxItems] without resolving individual video URLs.
     */
    suspend fun fetchPlaylist(
        playlistId: String,
        maxItems: Int = 150
    ): Result<InnerTubePlaylistPage> = withContext(Dispatchers.IO) {
        try {
            val firstPage = executeBrowse(
                playlistId = playlistId,
                browseId = "VL$playlistId",
                continuation = null
            )
            val combined = mutableListOf<PlaylistEntry>()
            val seen = mutableSetOf<String>()
            firstPage.entries.forEach { if (seen.add(it.id)) combined.add(it) }

            var nextToken = firstPage.continuationToken
            var pages = 1
            while (!nextToken.isNullOrBlank() && combined.size < maxItems && pages < 5) {
                val page = executeBrowse(
                    playlistId = playlistId,
                    browseId = null,
                    continuation = nextToken
                )
                val addedBefore = combined.size
                page.entries.forEach { if (seen.add(it.id)) combined.add(it) }
                nextToken = if (combined.size == addedBefore) null else page.continuationToken
                pages++
            }

            if (combined.isEmpty()) {
                throw IOException("La lista no devolvió elementos visibles en InnerTube.")
            }

            Result.success(
                firstPage.copy(
                    entries = combined.take(maxItems),
                    continuationToken = nextToken
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    private suspend fun executeBrowse(
        playlistId: String,
        browseId: String?,
        continuation: String?
    ): InnerTubePlaylistPage {
        val visitorData = cache.getVisitorData()
        val clientObj = JSONObject().apply {
            put("clientName", "WEB")
            put("clientVersion", WEB_CLIENT_VERSION)
            put("hl", "es")
            put("gl", "US")
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
        }
        val payload = JSONObject().apply {
            put("context", JSONObject().put("client", clientObj))
            if (!browseId.isNullOrBlank()) put("browseId", browseId)
            if (!continuation.isNullOrBlank()) put("continuation", continuation)
        }
        val request = Request.Builder()
            .url(BROWSE_ENDPOINT)
            .header("Content-Type", "application/json")
            .header("User-Agent", WEB_USER_AGENT)
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", WEB_CLIENT_VERSION)
            .header("Origin", "https://www.youtube.com")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val body = executeCancellable(request, "InnerTube browse")
        return InnerTubeParser.parsePlaylistBrowseResponse(playlistId, body)
    }

    private suspend fun executeCancellable(request: Request, label: String): String {
        return suspendCancellableCoroutine { cont ->
            val call = httpClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        if (!res.isSuccessful) {
                            if (cont.isActive) {
                                cont.resumeWithException(IOException("$label HTTP ${res.code}"))
                            }
                            return
                        }
                        val body = runCatching { res.body?.string().orEmpty() }.getOrElse { err ->
                            if (cont.isActive) cont.resumeWithException(err)
                            return
                        }
                        if (cont.isActive) cont.resume(body)
                    }
                }
            })
        }
    }
}
