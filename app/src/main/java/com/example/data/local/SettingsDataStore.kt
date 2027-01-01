package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import com.example.data.model.AppSettings
import com.example.data.model.AudioCodecPreference
import com.example.data.model.BrowserBookmark
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.pulsoDataStore: DataStore<Preferences> by preferencesDataStore(name = "pulso_settings")

class SettingsDataStore(private val context: Context) {

    private object Keys {
        val DEFAULT_RESOLUTION = stringPreferencesKey("default_resolution")
        val DEFAULT_AUDIO_FORMAT = stringPreferencesKey("default_audio_format")
        val DEFAULT_BITRATE = intPreferencesKey("default_bitrate")
        val DEFAULT_SUBTITLES = booleanPreferencesKey("default_subtitles")
        val DEFAULT_SUB_LANG = stringPreferencesKey("default_sub_lang")
        val PREFERRED_AUDIO_LANG = stringPreferencesKey("preferred_audio_lang")
        val MAX_CONCURRENT_DOWNLOADS = intPreferencesKey("max_concurrent_downloads")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val GITHUB_REPO = stringPreferencesKey("github_repo")
        val GITHUB_TOKEN = stringPreferencesKey("github_token")
        val BROWSER_BOOKMARKS = stringPreferencesKey("browser_bookmarks")
    }

    val settingsFlow: Flow<AppSettings> = context.pulsoDataStore.data.map { prefs ->
        readSettings(prefs)
    }

    val bookmarksFlow: Flow<List<BrowserBookmark>> = context.pulsoDataStore.data.map { prefs ->
        decodeBookmarks(prefs[Keys.BROWSER_BOOKMARKS])
    }

    suspend fun addBookmark(title: String, url: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return
        val cleanTitle = title.trim().ifBlank { cleanUrl }
        context.pulsoDataStore.edit { prefs ->
            val current = decodeBookmarks(prefs[Keys.BROWSER_BOOKMARKS]).toMutableList()
            current.removeAll { it.url.equals(cleanUrl, ignoreCase = true) }
            current.add(0, BrowserBookmark(title = cleanTitle, url = cleanUrl))
            prefs[Keys.BROWSER_BOOKMARKS] = encodeBookmarks(current.take(24))
        }
    }

    suspend fun removeBookmark(url: String) {
        context.pulsoDataStore.edit { prefs ->
            val current = decodeBookmarks(prefs[Keys.BROWSER_BOOKMARKS]).filterNot {
                it.url.equals(url.trim(), ignoreCase = true)
            }
            prefs[Keys.BROWSER_BOOKMARKS] = encodeBookmarks(current)
        }
    }

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        context.pulsoDataStore.edit { prefs ->
            val updated = transform(readSettings(prefs))
            prefs[Keys.DEFAULT_RESOLUTION] = updated.defaultResolution
            prefs[Keys.DEFAULT_AUDIO_FORMAT] = updated.defaultAudioFormat.name
            prefs[Keys.DEFAULT_BITRATE] = updated.defaultAudioBitrateKbps
            prefs[Keys.DEFAULT_SUBTITLES] = updated.defaultSubtitlesEnabled
            prefs[Keys.DEFAULT_SUB_LANG] = updated.defaultSubtitleLanguage
            prefs[Keys.PREFERRED_AUDIO_LANG] = updated.preferredAudioLanguage
            prefs[Keys.MAX_CONCURRENT_DOWNLOADS] = updated.maxConcurrentDownloads.coerceIn(1, 3)
            prefs[Keys.WIFI_ONLY] = updated.wifiOnly
            prefs[Keys.GITHUB_REPO] = updated.githubRepo.trim().trim('/')
            prefs[Keys.GITHUB_TOKEN] = updated.githubToken.trim()
        }
    }

    private fun readSettings(prefs: Preferences): AppSettings {
        val audioFmt = runCatching {
            AudioCodecPreference.valueOf(prefs[Keys.DEFAULT_AUDIO_FORMAT] ?: AudioCodecPreference.M4A.name)
        }.getOrDefault(AudioCodecPreference.M4A)
        return AppSettings(
            defaultResolution = prefs[Keys.DEFAULT_RESOLUTION] ?: "720p",
            defaultAudioFormat = audioFmt,
            defaultAudioBitrateKbps = prefs[Keys.DEFAULT_BITRATE] ?: 320,
            defaultSubtitlesEnabled = prefs[Keys.DEFAULT_SUBTITLES] ?: false,
            defaultSubtitleLanguage = prefs[Keys.DEFAULT_SUB_LANG] ?: "es",
            preferredAudioLanguage = prefs[Keys.PREFERRED_AUDIO_LANG] ?: "orig",
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT_DOWNLOADS] ?: 2).coerceIn(1, 3),
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: true,
            githubRepo = prefs[Keys.GITHUB_REPO] ?: BuildConfig.DEFAULT_GITHUB_REPO,
            githubToken = prefs[Keys.GITHUB_TOKEN] ?: ""
        )
    }

    private fun decodeBookmarks(raw: String?): List<BrowserBookmark> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val u = obj.optString("url").trim()
                    val t = obj.optString("title").trim().ifBlank { u }
                    if (u.startsWith("http://") || u.startsWith("https://")) {
                        add(BrowserBookmark(title = t, url = u))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeBookmarks(items: List<BrowserBookmark>): String {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("title", item.title)
                    put("url", item.url)
                }
            )
        }
        return arr.toString()
    }
}
