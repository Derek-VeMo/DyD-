package com.example.data.remote

import com.example.data.model.AudioTrackOption
import com.example.data.model.Availability
import com.example.data.model.MediaInfo
import com.example.data.model.MediaKind
import com.example.data.model.SubtitleOption
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal object YtDlpMediaInfoParser {
    private val liveStatuses = setOf("is_live", "is_upcoming")

    fun parse(url: String, jsonText: String, detectedKind: MediaKind): MediaInfo {
        val json = JSONObject(jsonText)
        val availabilityText = stringValue(json, "availability").lowercase(Locale.ROOT)
        val isMembersOnly = availabilityText in setOf("subscriber_only", "premium_only", "members_only") ||
            json.optBoolean("is_member_only")
        if (json.optBoolean("is_private") || availabilityText == "unavailable") {
            throw IllegalStateException("Este video es privado o no está disponible.")
        }

        val title = stringValue(json, "title").ifBlank { stringValue(json, "id") }
        if (title.isBlank()) throw IllegalStateException("yt-dlp no devolvió el título del video.")

        val liveStatus = stringValue(json, "live_status").lowercase(Locale.ROOT)
        val isLive = detectedKind == MediaKind.LIVE ||
            liveStatus in liveStatuses ||
            json.optBoolean("is_live")
        val kind = if (isLive) MediaKind.LIVE else detectedKind
        val thumbnail = stringValue(json, "thumbnail")
            .takeIf { it.isNotBlank() }
            ?: lastThumbnail(json.optJSONArray("thumbnails")).takeIf { it.isNotBlank() }
            ?: MediaUrlParser.thumbnailUrlForVideo(url)

        if (isMembersOnly) {
            return MediaInfo(
                url = url,
                title = title,
                channel = channelName(json),
                thumbnailUrl = thumbnail,
                durationLabel = formatDuration(json.optLong("duration", 0L), isLive),
                kind = kind,
                availability = Availability.MEMBERS_ONLY,
                isPreviewOnly = true,
                availableResolutions = emptyList(),
                audioTracks = emptyList(),
                subtitles = emptyList(),
                membersOnlyReason = "La plataforma requiere una cuenta o membresía autorizada para acceder a este contenido."
            )
        }

        val formats = json.optJSONArray("formats") ?: JSONArray()
        val durationSeconds = json.optLong("duration", 0L)
        val heights = sortedSetOf<Int>()
        val audioLanguages = linkedSetOf<String>()
        var hasAudioFormat = false
        var hasFragmentedStreams = false
        var hasProgressiveStreams = false
        var bestAudioBytes = 0L
        val heightBestSizes = mutableMapOf<Int, Long>()

        for (index in 0 until formats.length()) {
            val format = formats.optJSONObject(index) ?: continue
            val videoCodec = stringValue(format, "vcodec")
            val audioCodec = stringValue(format, "acodec")
            val height = format.optInt("height", 0)
            val explicitBytes = format.optLong("filesize", 0L)
                .takeIf { it > 0L }
                ?: format.optLong("filesize_approx", 0L).takeIf { it > 0L }
                ?: run {
                    val tbr = format.optDouble("tbr", 0.0)
                    if (tbr > 0.0 && durationSeconds > 0L) ((tbr * 1000.0 * durationSeconds) / 8.0).toLong() else 0L
                }

            if (height > 0 && videoCodec != "none") {
                heights += height
                if (explicitBytes > 0L) {
                    val current = heightBestSizes[height] ?: 0L
                    if (explicitBytes > current) heightBestSizes[height] = explicitBytes
                }
            }

            val language = stringValue(format, "language")
            if (audioCodec != "none") {
                hasAudioFormat = true
                if (videoCodec == "none" && explicitBytes > bestAudioBytes) {
                    bestAudioBytes = explicitBytes
                }
            }
            if (audioCodec != "none" && language.isNotBlank() && language != "und") {
                audioLanguages += language
            }

            val protocol = stringValue(format, "protocol").lowercase(Locale.ROOT)
            if (isFragmentedProtocol(protocol)) {
                hasFragmentedStreams = true
            } else if (protocol == "http" || protocol == "https") {
                hasProgressiveStreams = true
            }
        }
        if (heights.isEmpty() && !hasAudioFormat) {
            throw IllegalStateException("yt-dlp no encontró formatos de video descargables.")
        }

        val estimatedResSizes = heightBestSizes.mapKeys { (h, _) -> "${h}p" }.mapValues { (_, vBytes) ->
            if (bestAudioBytes > 0L && vBytes > 0L) vBytes + bestAudioBytes else vBytes
        }
        val estimatedMp3Sizes = if (durationSeconds > 0L) {
            MediaInfo.DEFAULT_BITRATES.associateWith { kbps ->
                (kbps * 1000L * durationSeconds) / 8L
            }
        } else {
            emptyMap()
        }

        val originalLanguage = stringValue(json, "language")
        val audioTracks = buildList {
            add(AudioTrackOption("orig", "Audio original", "orig", isOriginal = true))
            audioLanguages
                .filterNot { it.equals(originalLanguage, ignoreCase = true) }
                .forEach { language ->
                    add(
                        AudioTrackOption(
                            id = language,
                            label = displayLanguage(language),
                            languageCode = language
                        )
                    )
                }
        }

        return MediaInfo(
            url = url,
            title = title,
            channel = channelName(json),
            thumbnailUrl = thumbnail,
            durationLabel = formatDuration(durationSeconds, isLive),
            kind = kind,
            availability = Availability.PUBLIC,
            availableResolutions = heights.map { "${it}p" },
            audioTracks = audioTracks,
            subtitles = (
                subtitleOptions(json.optJSONObject("subtitles"), false) +
                    subtitleOptions(json.optJSONObject("automatic_captions"), true)
                ).distinctBy { it.languageCode.lowercase(Locale.ROOT) },
            hasFragmentedStreams = hasFragmentedStreams,
            hasProgressiveStreams = hasProgressiveStreams || !hasFragmentedStreams,
            estimatedSizesByResolution = estimatedResSizes,
            estimatedM4aBytes = bestAudioBytes,
            estimatedMp3BytesByBitrate = estimatedMp3Sizes
        )
    }

    internal fun isFragmentedProtocol(protocol: String): Boolean {
        val normalized = protocol.lowercase(Locale.ROOT)
        return normalized.contains("m3u8") ||
            normalized.contains("dash") ||
            normalized.contains("hls") ||
            normalized.contains("ism") ||
            normalized.contains("f4m")
    }

    private fun channelName(json: JSONObject): String {
        return stringValue(json, "channel")
            .ifBlank { stringValue(json, "uploader") }
            .ifBlank { stringValue(json, "creator") }
            .ifBlank { "Fuente de video" }
    }

    private fun subtitleOptions(subtitles: JSONObject?, autoGenerated: Boolean): List<SubtitleOption> {
        if (subtitles == null) return emptyList()
        val languages = mutableListOf<SubtitleOption>()
        val keys = subtitles.keys()
        while (keys.hasNext()) {
            val code = keys.next()
            if (code == "live_chat") continue
            languages += SubtitleOption(
                languageCode = code,
                label = displayLanguage(code),
                isAutoGenerated = autoGenerated
            )
        }
        return languages
    }

    private fun displayLanguage(code: String): String {
        val language = Locale.forLanguageTag(code.replace('_', '-'))
            .getDisplayLanguage(Locale.getDefault())
        return language.takeIf { it.isNotBlank() } ?: code
    }

    private fun lastThumbnail(thumbnails: JSONArray?): String {
        if (thumbnails == null || thumbnails.length() == 0) return ""
        for (index in thumbnails.length() - 1 downTo 0) {
            val url = stringValue(thumbnails.optJSONObject(index), "url")
            if (url.isNotBlank()) return url
        }
        return ""
    }

    private fun stringValue(json: JSONObject?, key: String): String {
        if (json == null) return ""
        return when (val value = json.opt(key)) {
            null, JSONObject.NULL -> ""
            else -> value.toString().trim()
        }
    }

    private fun formatDuration(seconds: Long, isLive: Boolean): String {
        if (isLive) return "EN VIVO"
        if (seconds <= 0L) return "--:--"
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val remainingSeconds = seconds % 60
        return if (hours > 0) {
            "%d:%02d:%02d".format(Locale.US, hours, minutes, remainingSeconds)
        } else {
            "%d:%02d".format(Locale.US, minutes, remainingSeconds)
        }
    }
}
