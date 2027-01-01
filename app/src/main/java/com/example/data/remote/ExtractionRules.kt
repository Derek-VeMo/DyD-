package com.example.data.remote

import android.content.Context
import com.example.BuildConfig
import com.example.data.model.ExtractionRulesStatus
import com.example.data.model.RulesSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class InnerTubeClientProfile(
    val name: String,
    val version: String,
    val osName: String,
    val osVersion: String,
    val deviceModel: String,
    val userAgent: String,
    val staggerMs: Long = 0L
)

data class HostRuleOverride(
    val extractorArgs: String? = null,
    val disableAria2c: Boolean = false,
    val preferStreamCopyMp4: Boolean = true,
    val userAgent: String? = null,
    val referer: String? = null
)

data class ExtractionRules(
    val version: Int = CURRENT_VERSION,
    val updatedAt: String = "integrado",
    val innertubeEnabled: Boolean = true,
    val innertubeClients: List<InnerTubeClientProfile> = DEFAULT_INNERTUBE_CLIENTS,
    val rangeChunkSizeMb: Int = 2,
    val rangeConnectionsPerTrack: Int = 5,
    val lookaheadCount: Int = 3,
    val youtubeClients: List<String> = listOf("default", "web_embedded,web,tv"),
    val aria2cEnabled: Boolean = true,
    val aria2cConnections: Int = 4,
    val aria2cMinSplitSize: String = "2M",
    val concurrentFragments: Int = 4,
    val httpChunkSize: String = "2M",
    val hlsNativeDownloader: Boolean = true,
    val socketTimeoutSeconds: Int = 10,
    val retries: Int = 1,
    val fragmentRetries: Int = 2,
    val enableRemoteEjsOnChallenge: Boolean = false,
    val defaultAudioPreferM4a: Boolean = true,
    val noCheckCertificates: Boolean = false,
    val perHostOverrides: Map<String, HostRuleOverride> = DEFAULT_HOST_OVERRIDES
) {
    val rangeChunkSizeBytes: Long
        get() = rangeChunkSizeMb.coerceIn(1, 10) * 1024L * 1024L

    fun overrideForUrl(url: String): HostRuleOverride? {
        val host = runCatching { java.net.URI(url).host.orEmpty() }
            .getOrDefault("")
            .lowercase(Locale.ROOT)
            .removePrefix("www.")
            .removePrefix("m.")
        if (host.isBlank()) return null
        return perHostOverrides[host]
            ?: perHostOverrides.entries.firstOrNull { (pattern, _) ->
                host == pattern || host.endsWith(".$pattern")
            }?.value
    }

    companion object {
        const val CURRENT_VERSION = 4

        val DEFAULT_INNERTUBE_CLIENTS = listOf(
            InnerTubeClientProfile(
                name = "ANDROID_VR",
                version = "1.65.10",
                osName = "Android",
                osVersion = "12L",
                deviceModel = "Quest 3",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user) gzip",
                staggerMs = 0L
            ),
            InnerTubeClientProfile(
                name = "IOS",
                version = "20.11.6",
                osName = "iPhone",
                osVersion = "16.7.7.20H330",
                deviceModel = "iPhone10,4",
                userAgent = "com.google.ios.youtube/20.11.6 (iPhone10,4; U; CPU iOS 16_7_7 like Mac OS X; en_US)",
                staggerMs = 150L
            ),
            InnerTubeClientProfile(
                name = "ANDROID",
                version = "20.10.38",
                osName = "Android",
                osVersion = "14",
                deviceModel = "Pixel 8",
                userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14; en_US; Pixel 8) gzip",
                staggerMs = 250L
            )
        )

        val DEFAULT_HOST_OVERRIDES = mapOf(
            "youtube.com" to HostRuleOverride(preferStreamCopyMp4 = true, disableAria2c = true),
            "youtu.be" to HostRuleOverride(preferStreamCopyMp4 = true, disableAria2c = true),
            "tiktok.com" to HostRuleOverride(disableAria2c = true),
            "instagram.com" to HostRuleOverride(disableAria2c = true),
            "x.com" to HostRuleOverride(disableAria2c = true),
            "twitter.com" to HostRuleOverride(disableAria2c = true)
        )

        val DEFAULT = ExtractionRules()
    }
}

internal object ExtractionRulesParser {
    private val splitSizePattern = Regex("""^\d+[KMG]?$""", RegexOption.IGNORE_CASE)

    fun parse(jsonText: String): ExtractionRules {
        val json = JSONObject(jsonText)
        val version = json.optInt("version", 1).coerceAtLeast(1)
        val updatedAt = json.optString("updatedAt").trim().ifBlank { "remoto" }

        val innertubeClients = parseInnerTubeClients(json.optJSONArray("innertubeClients"))
            .ifEmpty { ExtractionRules.DEFAULT_INNERTUBE_CLIENTS }

        val clientsArray = json.optJSONArray("youtubeClients")
        val clients = buildList {
            if (clientsArray != null) {
                for (i in 0 until clientsArray.length()) {
                    val value = clientsArray.optString(i).trim()
                    if (value.isNotBlank() && value.length <= 80 && !value.contains(' ')) {
                        add(value)
                    }
                }
            }
        }.ifEmpty { ExtractionRules.DEFAULT.youtubeClients }

        val rawSplitSize = json.optString("aria2cMinSplitSize", "2M").trim()
        val rawChunkSize = json.optString("httpChunkSize", "2M").trim()
        val overridesJson = json.optJSONObject("perHostOverrides")
        val overrides = parseHostOverrides(overridesJson)

        return ExtractionRules(
            version = version,
            updatedAt = updatedAt,
            innertubeEnabled = json.optBoolean("innertubeEnabled", true),
            innertubeClients = innertubeClients,
            rangeChunkSizeMb = json.optInt("rangeChunkSizeMb", 2).coerceIn(1, 10),
            rangeConnectionsPerTrack = json.optInt("rangeConnectionsPerTrack", 5).coerceIn(1, 6),
            lookaheadCount = json.optInt("lookaheadCount", 3).coerceIn(1, 5),
            youtubeClients = clients,
            aria2cEnabled = json.optBoolean("aria2cEnabled", true),
            aria2cConnections = json.optInt("aria2cConnections", 4).coerceIn(1, 8),
            aria2cMinSplitSize = if (splitSizePattern.matches(rawSplitSize)) rawSplitSize else "2M",
            concurrentFragments = json.optInt("concurrentFragments", 4).coerceIn(1, 8),
            httpChunkSize = if (splitSizePattern.matches(rawChunkSize)) rawChunkSize else "2M",
            hlsNativeDownloader = json.optBoolean("hlsNativeDownloader", true),
            socketTimeoutSeconds = json.optInt("socketTimeoutSeconds", 10).coerceIn(5, 30),
            retries = json.optInt("retries", 1).coerceIn(0, 5),
            fragmentRetries = json.optInt("fragmentRetries", 2).coerceIn(0, 5),
            enableRemoteEjsOnChallenge = json.optBoolean("enableRemoteEjsOnChallenge", false),
            defaultAudioPreferM4a = json.optBoolean("defaultAudioPreferM4a", true),
            noCheckCertificates = json.optBoolean("noCheckCertificates", false),
            perHostOverrides = if (overrides.isEmpty()) ExtractionRules.DEFAULT_HOST_OVERRIDES else overrides
        )
    }

    private fun parseInnerTubeClients(array: JSONArray?): List<InnerTubeClientProfile> {
        if (array == null || array.length() == 0) return emptyList()
        val allowedNames = setOf("ANDROID_VR", "IOS", "ANDROID", "TVHTML5_SIMPLY_EMBEDDED_PLAYER", "MWEB", "WEB")
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim().uppercase(Locale.ROOT)
                val version = obj.optString("version").trim()
                val userAgent = obj.optString("userAgent").trim()
                if (name !in allowedNames || version.isBlank() || userAgent.isBlank()) continue
                add(
                    InnerTubeClientProfile(
                        name = name,
                        version = version,
                        osName = obj.optString("osName").trim().ifBlank { "Android" },
                        osVersion = obj.optString("osVersion").trim().ifBlank { "14" },
                        deviceModel = obj.optString("deviceModel").trim().ifBlank { "Pixel 8" },
                        userAgent = userAgent,
                        staggerMs = obj.optLong("staggerMs", i * 150L).coerceIn(0L, 1_500L)
                    )
                )
            }
        }
    }

    private fun parseHostOverrides(json: JSONObject?): Map<String, HostRuleOverride> {
        if (json == null) return emptyMap()
        val result = linkedMapOf<String, HostRuleOverride>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val host = keys.next().trim().lowercase(Locale.ROOT).removePrefix("www.")
            if (host.isBlank()) continue
            val obj = json.optJSONObject(host) ?: json.optJSONObject("www.$host") ?: continue
            result[host] = HostRuleOverride(
                extractorArgs = obj.optString("extractorArgs").trim().takeIf { it.isNotBlank() },
                disableAria2c = obj.optBoolean("disableAria2c", false),
                preferStreamCopyMp4 = obj.optBoolean("preferStreamCopyMp4", true),
                userAgent = obj.optString("userAgent").trim().takeIf { it.isNotBlank() },
                referer = obj.optString("referer").trim().takeIf { it.isNotBlank() }
            )
        }
        return result
    }

    fun normalizeGitHubRepo(repoInput: String): String {
        return repoInput.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .trim('/')
            .removeSuffix(".git")
    }

    fun extractFirstClient(clients: JSONArray?): String? {
        if (clients == null || clients.length() == 0) return null
        return clients.optString(0).trim().takeIf { it.isNotBlank() }
    }
}

class ExtractionRulesManager(
    private val context: Context,
    private val client: OkHttpClient = SharedHttpClient.forApi(12L)
) {
    private val cacheFile: File
        get() = File(context.filesDir, "extraction_rules_cache.json")

    @Volatile
    private var cachedRules: ExtractionRules = ExtractionRules.DEFAULT

    private val _status = MutableStateFlow(ExtractionRulesStatus(version = ExtractionRules.CURRENT_VERSION))
    val status: StateFlow<ExtractionRulesStatus> = _status.asStateFlow()

    init {
        loadFromDisk()
    }

    fun currentRules(): ExtractionRules = cachedRules

    suspend fun refreshFromGitHub(
        repoInput: String,
        token: String = ""
    ): Result<ExtractionRulesStatus> = withContext(Dispatchers.IO) {
        val repo = ExtractionRulesParser.normalizeGitHubRepo(repoInput)
        if (repo.isBlank() || !repo.contains("/") || repo == "USUARIO/REPOSITORIO") {
            return@withContext Result.failure(
                IllegalArgumentException("Configura un repositorio GitHub válido en Ajustes.")
            )
        }

        val candidates = if (token.isNotBlank()) {
            listOf(
                "https://api.github.com/repos/$repo/contents/extraction_rules.json",
                "https://raw.githubusercontent.com/$repo/main/extraction_rules.json",
                "https://raw.githubusercontent.com/$repo/master/extraction_rules.json"
            )
        } else {
            listOf(
                "https://raw.githubusercontent.com/$repo/main/extraction_rules.json",
                "https://raw.githubusercontent.com/$repo/master/extraction_rules.json"
            )
        }

        var lastError: Throwable? = null
        for (url in candidates) {
            val attempt = runCatching {
                val requestBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", "PulsoMedia-Android/${BuildConfig.VERSION_NAME}")
                    .header("Cache-Control", "no-cache")
                if (token.isNotBlank() && url.contains("api.github.com")) {
                    requestBuilder.header("Authorization", "Bearer ${token.trim()}")
                    requestBuilder.header("Accept", "application/vnd.github.raw+json")
                }
                client.newCall(requestBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code}")
                    }
                    val body = response.body?.string().orEmpty()
                    val parsed = ExtractionRulesParser.parse(body)
                    cacheFile.writeText(body)
                    cachedRules = parsed
                    ExtractionRulesStatus(
                        version = parsed.version,
                        updatedAt = parsed.updatedAt,
                        source = RulesSource.REMOTE
                    ).also { _status.value = it }
                }
            }
            if (attempt.isSuccess) return@withContext attempt
            lastError = attempt.exceptionOrNull()
        }

        Result.failure(
            lastError ?: IllegalStateException("No se encontró extraction_rules.json en $repo.")
        )
    }

    private fun loadFromDisk() {
        runCatching {
            if (!cacheFile.exists()) return
            val parsed = ExtractionRulesParser.parse(cacheFile.readText())
            if (parsed.version < ExtractionRules.CURRENT_VERSION) {
                runCatching { cacheFile.delete() }
                cachedRules = ExtractionRules.DEFAULT
                _status.value = ExtractionRulesStatus(version = ExtractionRules.CURRENT_VERSION)
                return
            }
            cachedRules = parsed
            _status.value = ExtractionRulesStatus(
                version = parsed.version,
                updatedAt = parsed.updatedAt,
                source = RulesSource.CACHED
            )
        }.onFailure {
            runCatching { cacheFile.delete() }
            cachedRules = ExtractionRules.DEFAULT
            _status.value = ExtractionRulesStatus(version = ExtractionRules.CURRENT_VERSION)
        }
    }
}
