package com.example.data.remote

import android.content.Context
import android.net.Uri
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
import java.util.concurrent.TimeUnit

data class HostRuleOverride(
    val extractorArgs: String? = null,
    val disableAria2c: Boolean = false,
    val preferStreamCopyMp4: Boolean = true,
    val userAgent: String? = null,
    val referer: String? = null
)

data class ExtractionRules(
    val version: Int = 1,
    val updatedAt: String = "integrado",
    val youtubeClients: List<String> = listOf("android,web", "ios,mweb", "tv,web_safari"),
    val aria2cEnabled: Boolean = true,
    val aria2cConnections: Int = 8,
    val aria2cMinSplitSize: String = "1M",
    val concurrentFragments: Int = 8,
    val httpChunkSize: String = "10M",
    val hlsNativeDownloader: Boolean = true,
    val socketTimeoutSeconds: Int = 12,
    val retries: Int = 2,
    val fragmentRetries: Int = 3,
    val enableRemoteEjsOnChallenge: Boolean = true,
    val defaultAudioPreferM4a: Boolean = true,
    val noCheckCertificates: Boolean = false,
    val perHostOverrides: Map<String, HostRuleOverride> = DEFAULT_HOST_OVERRIDES
) {
    fun overrideForUrl(url: String): HostRuleOverride? {
        val host = runCatching { Uri.parse(url).host.orEmpty() }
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
        val DEFAULT_HOST_OVERRIDES = mapOf(
            "youtube.com" to HostRuleOverride(preferStreamCopyMp4 = true, disableAria2c = false),
            "youtu.be" to HostRuleOverride(preferStreamCopyMp4 = true, disableAria2c = false),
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

        val rawSplitSize = json.optString("aria2cMinSplitSize", "1M").trim()
        val rawChunkSize = json.optString("httpChunkSize", "10M").trim()
        val overridesJson = json.optJSONObject("perHostOverrides")
        val overrides = parseHostOverrides(overridesJson)

        return ExtractionRules(
            version = version,
            updatedAt = updatedAt,
            youtubeClients = clients,
            aria2cEnabled = json.optBoolean("aria2cEnabled", true),
            aria2cConnections = json.optInt("aria2cConnections", 8).coerceIn(1, 16),
            aria2cMinSplitSize = if (splitSizePattern.matches(rawSplitSize)) rawSplitSize else "1M",
            concurrentFragments = json.optInt("concurrentFragments", 8).coerceIn(1, 16),
            httpChunkSize = if (splitSizePattern.matches(rawChunkSize)) rawChunkSize else "10M",
            hlsNativeDownloader = json.optBoolean("hlsNativeDownloader", true),
            socketTimeoutSeconds = json.optInt("socketTimeoutSeconds", 12).coerceIn(5, 60),
            retries = json.optInt("retries", 2).coerceIn(0, 10),
            fragmentRetries = json.optInt("fragmentRetries", 3).coerceIn(0, 10),
            enableRemoteEjsOnChallenge = json.optBoolean("enableRemoteEjsOnChallenge", true),
            defaultAudioPreferM4a = json.optBoolean("defaultAudioPreferM4a", true),
            noCheckCertificates = json.optBoolean("noCheckCertificates", false),
            perHostOverrides = if (overrides.isEmpty()) ExtractionRules.DEFAULT_HOST_OVERRIDES else overrides
        )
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

class ExtractionRulesManager(private val context: Context) {
    private val cacheFile: File
        get() = File(context.filesDir, "extraction_rules_cache.json")

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    @Volatile
    private var cachedRules: ExtractionRules = ExtractionRules.DEFAULT

    private val _status = MutableStateFlow(ExtractionRulesStatus())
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
            cachedRules = parsed
            _status.value = ExtractionRulesStatus(
                version = parsed.version,
                updatedAt = parsed.updatedAt,
                source = RulesSource.CACHED
            )
        }.onFailure {
            runCatching { cacheFile.delete() }
            cachedRules = ExtractionRules.DEFAULT
            _status.value = ExtractionRulesStatus()
        }
    }
}
