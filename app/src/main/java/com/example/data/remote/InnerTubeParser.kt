package com.example.data.remote

import com.example.data.model.AudioTrackOption
import com.example.data.model.Availability
import com.example.data.model.MediaInfo
import com.example.data.model.MediaKind
import com.example.data.model.PlaylistEntry
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal object InnerTubeParser {

    private val CODECS_REGEX = Regex("""codecs="([^"]+)"""", RegexOption.IGNORE_CASE)
    private val STANDARD_RESOLUTIONS = listOf(360, 480, 720, 1080, 1440, 2160)

    fun parsePlayerResponse(
        videoId: String,
        clientName: String,
        userAgent: String,
        rawJson: String,
        fetchedAtMs: Long = System.currentTimeMillis(),
        latencyMs: Long = 0L
    ): InnerTubePlayerResult {
        val root = JSONObject(rawJson)
        val visitorData = root.optJSONObject("responseContext")
            ?.optString("visitorData")
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        val playability = root.optJSONObject("playabilityStatus")
        val status = playability?.optString("status").orEmpty().uppercase(Locale.ROOT)
        val reason = buildString {
            playability?.optString("reason")?.trim()?.takeIf { it.isNotBlank() }?.let { append(it) }
            val subReason = playability?.optJSONObject("errorScreen")
                ?.optJSONObject("playerErrorMessageRenderer")
                ?.optJSONObject("subreason")
            extractText(subReason)?.takeIf { it.isNotBlank() }?.let {
                if (isNotEmpty()) append(" — ")
                append(it)
            }
        }.trim().takeIf { it.isNotBlank() }

        val reasonLower = reason.orEmpty().lowercase(Locale.ROOT)
        val isMembersOnly = reasonLower.contains("member") ||
            reasonLower.contains("miembro") ||
            reasonLower.contains("join this channel") ||
            reasonLower.contains("únete a este canal")
        val isUnavailable = status == "ERROR" ||
            (status == "UNPLAYABLE" && !isMembersOnly) ||
            (status == "LOGIN_REQUIRED" && !isMembersOnly)

        val details = root.optJSONObject("videoDetails")
        val title = details?.optString("title")?.trim().orEmpty().ifBlank { "Video de YouTube" }
        val author = details?.optString("author")?.trim().orEmpty().ifBlank { "YouTube" }
        val lengthSeconds = details?.optString("lengthSeconds")?.toLongOrNull() ?: 0L
        val isLive = details?.optBoolean("isLiveContent", false) == true &&
            details.optBoolean("isLive", false)
        val thumbnailUrl = extractBestThumbnail(details?.optJSONObject("thumbnail"))
            ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        val streamingData = root.optJSONObject("streamingData")
        val hlsManifestUrl = streamingData?.optString("hlsManifestUrl")?.trim()?.takeIf { it.isNotBlank() }
        val dashManifestUrl = streamingData?.optString("dashManifestUrl")?.trim()?.takeIf { it.isNotBlank() }

        val streams = mutableListOf<InnerTubeStream>()
        parseFormatArray(streamingData?.optJSONArray("formats"), isProgressive = true, out = streams)
        parseFormatArray(streamingData?.optJSONArray("adaptiveFormats"), isProgressive = false, out = streams)

        return InnerTubePlayerResult(
            videoId = videoId,
            title = title,
            author = author,
            lengthSeconds = lengthSeconds,
            isLive = isLive,
            isMembersOnly = isMembersOnly,
            isUnavailable = isUnavailable,
            unavailableReason = reason,
            thumbnailUrl = thumbnailUrl,
            clientName = clientName,
            userAgent = userAgent,
            streams = streams,
            hlsManifestUrl = hlsManifestUrl,
            dashManifestUrl = dashManifestUrl,
            visitorData = visitorData,
            fetchedAtMs = fetchedAtMs,
            latencyMs = latencyMs
        )
    }

    private fun parseFormatArray(
        array: JSONArray?,
        isProgressive: Boolean,
        out: MutableList<InnerTubeStream>
    ) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val itag = obj.optInt("itag", -1)
            val fullMime = obj.optString("mimeType").trim()
            if (fullMime.isBlank()) continue

            val mimeBase = fullMime.substringBefore(';').trim().lowercase(Locale.ROOT)
            val codecs = CODECS_REGEX.find(fullMime)?.groupValues?.getOrNull(1).orEmpty()
            val container = mimeBase.substringAfter('/', "").let { raw ->
                when {
                    mimeBase.startsWith("audio/") && raw == "mp4" -> "m4a"
                    raw.isNotBlank() -> raw
                    else -> "mp4"
                }
            }

            val directUrl = obj.optString("url").trim().takeIf { it.startsWith("http") }
            val hasCipher = obj.has("signatureCipher") || obj.has("cipher")
            val width = obj.optInt("width", 0)
            val height = obj.optInt("height", 0)
            val fps = obj.optInt("fps", 0)
            val bitrate = obj.optLong("bitrate", 0L)
            val contentLength = obj.optString("contentLength").toLongOrNull() ?: -1L

            val audioTrackObj = obj.optJSONObject("audioTrack")
            val trackId = audioTrackObj?.optString("id")?.trim().orEmpty()
            val trackDisplayName = audioTrackObj?.optString("displayName")?.trim()?.takeIf { it.isNotBlank() }
            val isDefaultTrack = audioTrackObj?.optBoolean("audioIsDefault", false) == true ||
                trackDisplayName?.contains("original", ignoreCase = true) == true
            val langCode = trackId.substringBefore('.').trim().takeIf { it.isNotBlank() }

            val isVideoOnly = !isProgressive && mimeBase.startsWith("video/")
            val isAudioOnly = !isProgressive && mimeBase.startsWith("audio/")

            out.add(
                InnerTubeStream(
                    itag = itag,
                    url = directUrl,
                    mimeType = mimeBase,
                    codecs = codecs,
                    container = container,
                    width = width,
                    height = height,
                    fps = fps,
                    bitrate = bitrate,
                    contentLength = contentLength,
                    audioLanguage = langCode,
                    audioDisplayName = trackDisplayName,
                    isOriginalAudio = isDefaultTrack,
                    isVideoOnly = isVideoOnly,
                    isAudioOnly = isAudioOnly,
                    isProgressive = isProgressive,
                    hasSignatureCipher = hasCipher
                )
            )
        }
    }

    fun toMediaInfo(url: String, result: InnerTubePlayerResult): MediaInfo {
        if (result.isMembersOnly) {
            return MediaInfo(
                url = url,
                title = result.title,
                channel = result.author,
                thumbnailUrl = result.thumbnailUrl,
                durationLabel = if (result.isLive) "EN VIVO" else formatDuration(result.lengthSeconds, false),
                kind = if (result.isLive) MediaKind.LIVE else MediaKind.VIDEO,
                availability = Availability.MEMBERS_ONLY,
                isPreviewOnly = true,
                availableResolutions = emptyList(),
                audioTracks = emptyList(),
                subtitles = emptyList(),
                membersOnlyReason = result.unavailableReason
                    ?: "La plataforma requiere una cuenta o membresía activa para acceder a este contenido."
            )
        }

        val heights = result.streams
            .filter { it.isDirect && (it.isVideoOnly || it.isProgressive) && it.height > 0 }
            .map { snapToStandardResolution(it.height) }
            .distinct()
            .sorted()
        val resolutions = if (heights.isNotEmpty()) {
            heights.map { "${it}p" }
        } else {
            MediaInfo.DEFAULT_RESOLUTIONS
        }

        val audioTracks = buildAudioTracks(result.streams)
        val hasProgressive = result.streams.any { it.isDirect && it.isProgressive }
        val hasFragmented = !result.hlsManifestUrl.isNullOrBlank() || !result.dashManifestUrl.isNullOrBlank()

        val directStreams = result.streams.filter { it.isDirect }
        val bestAudio = selectBestMp4aAudio(directStreams, null)
        val bestAudioBytes = estimateStreamBytes(bestAudio, result.lengthSeconds)

        val estimatedResSizes = buildMap<String, Long> {
            heights.forEach { targetHeight ->
                val progressive = directStreams
                    .filter { it.isProgressive && it.isMp4Container && it.height > 0 }
                    .minByOrNull { kotlin.math.abs(it.height - targetHeight) }
                    ?.takeIf { snapToStandardResolution(it.height) == targetHeight }

                val adaptive = directStreams
                    .filter { it.isVideoOnly && it.isAvc1 && it.isMp4Container && it.height > 0 }
                    .minByOrNull { kotlin.math.abs(it.height - targetHeight) }
                    ?: directStreams
                        .filter { it.isVideoOnly && it.height > 0 }
                        .minByOrNull { kotlin.math.abs(it.height - targetHeight) }

                val bytes = when {
                    progressive != null && (adaptive == null || progressive.height >= adaptive.height) -> {
                        estimateStreamBytes(progressive, result.lengthSeconds)
                    }
                    adaptive != null -> {
                        val vBytes = estimateStreamBytes(adaptive, result.lengthSeconds)
                        if (vBytes > 0L) vBytes + bestAudioBytes else 0L
                    }
                    else -> 0L
                }
                if (bytes > 0L) put("${targetHeight}p", bytes)
            }
        }

        val estimatedMp3Sizes = if (result.lengthSeconds > 0L) {
            MediaInfo.DEFAULT_BITRATES.associateWith { kbps ->
                (kbps * 1000L * result.lengthSeconds) / 8L
            }
        } else {
            emptyMap()
        }

        return MediaInfo(
            url = url,
            title = result.title,
            channel = result.author,
            thumbnailUrl = result.thumbnailUrl,
            durationLabel = formatDuration(result.lengthSeconds, result.isLive),
            kind = if (result.isLive) MediaKind.LIVE else MediaKind.VIDEO,
            availability = Availability.PUBLIC,
            isPreviewOnly = false,
            availableResolutions = resolutions,
            availableBitrates = MediaInfo.DEFAULT_BITRATES,
            audioTracks = audioTracks,
            subtitles = MediaInfo.DEFAULT_SUBTITLES,
            hasFragmentedStreams = hasFragmented,
            hasProgressiveStreams = hasProgressive || result.streams.any { it.isDirect && it.isVideoOnly },
            estimatedSizesByResolution = estimatedResSizes,
            estimatedM4aBytes = bestAudioBytes,
            estimatedMp3BytesByBitrate = estimatedMp3Sizes
        )
    }

    private fun estimateStreamBytes(stream: InnerTubeStream?, durationSeconds: Long): Long {
        if (stream == null) return 0L
        if (stream.contentLength > 0L) return stream.contentLength
        if (stream.bitrate > 0L && durationSeconds > 0L) {
            return (stream.bitrate * durationSeconds) / 8L
        }
        return 0L
    }

    /**
     * Strict routing policy:
     * - Native InnerTube + Parallel Range + MediaMuxer ONLY when streams have direct URLs,
     *   video is H.264 (avc1) + audio is AAC (mp4a), and user didn't ask for MP3 transcoding,
     *   embedded subtitles, or a live broadcast.
     * - Everything else gracefully delegates to yt-dlp / FFmpeg fallback.
     */
    fun chooseNativePlan(
        result: InnerTubePlayerResult,
        isAudio: Boolean,
        isM4aFast: Boolean,
        targetHeight: Int,
        audioTrackLabel: String?,
        includeSubtitles: Boolean,
        isLiveTask: Boolean
    ): NativeRouteDecision {
        if (result.isLive || isLiveTask) {
            return NativeRouteDecision.FallbackYtDlp("transmisión en vivo")
        }
        if (includeSubtitles) {
            return NativeRouteDecision.FallbackYtDlp("subtítulos solicitados")
        }
        if (isAudio && !isM4aFast) {
            return NativeRouteDecision.FallbackYtDlp("conversión a MP3")
        }
        val directStreams = result.streams.filter { it.isDirect }
        if (directStreams.isEmpty()) {
            val reason = if (result.hasAnySignatureCipher) "firmas cifradas" else "sin URLs directas"
            return NativeRouteDecision.FallbackYtDlp(reason)
        }

        val bestAudio = selectBestMp4aAudio(directStreams, audioTrackLabel)

        if (isAudio) {
            return if (bestAudio != null) {
                NativeRouteDecision.NativeDirect(
                    NativeTrackPlan(
                        videoStream = null,
                        audioStream = bestAudio,
                        isAudioOnly = true,
                        needsMux = false,
                        clientName = result.clientName,
                        userAgent = result.userAgent,
                        expectedTotalBytes = bestAudio.contentLength.coerceAtLeast(0L)
                    )
                )
            } else {
                NativeRouteDecision.FallbackYtDlp("sin audio directo AAC/M4A")
            }
        }

        // Video mode: prefer adaptive H.264 (avc1) + AAC (mp4a) for zero-reencode MediaMuxer at any height
        val adaptiveAvc1 = directStreams
            .filter { it.isVideoOnly && it.isAvc1 && it.isMp4Container && it.height > 0 }
        val chosenVideo = adaptiveAvc1
            .filter { it.height <= targetHeight }
            .maxWithOrNull(compareBy<InnerTubeStream> { it.height }.thenBy { it.fps }.thenBy { it.bitrate })
            ?: adaptiveAvc1.minByOrNull { kotlin.math.abs(it.height - targetHeight) }

        val chosenProgressive = directStreams
            .filter { it.isProgressive && it.isAvc1 && it.isMp4Container && it.height > 0 }
            .filter { it.height <= targetHeight }
            .maxWithOrNull(compareBy<InnerTubeStream> { it.height }.thenBy { it.bitrate })

        // If progressive already satisfies the exact target height (e.g. 360p/720p), zero muxing needed!
        if (chosenProgressive != null &&
            (chosenVideo == null || chosenProgressive.height >= chosenVideo.height) &&
            (audioTrackLabel.isNullOrBlank() || audioTrackLabel.equals("Audio original", ignoreCase = true))
        ) {
            return NativeRouteDecision.NativeDirect(
                NativeTrackPlan(
                    videoStream = chosenProgressive,
                    audioStream = null,
                    isAudioOnly = false,
                    needsMux = false,
                    clientName = result.clientName,
                    userAgent = result.userAgent,
                    expectedTotalBytes = chosenProgressive.contentLength.coerceAtLeast(0L)
                )
            )
        }

        // Otherwise pair adaptive H.264 + AAC for fast parallel download + MediaMuxer
        if (chosenVideo != null && bestAudio != null) {
            val totalExpected = (chosenVideo.contentLength.coerceAtLeast(0L) + bestAudio.contentLength.coerceAtLeast(0L))
            return NativeRouteDecision.NativeDirect(
                NativeTrackPlan(
                    videoStream = chosenVideo,
                    audioStream = bestAudio,
                    isAudioOnly = false,
                    needsMux = true,
                    clientName = result.clientName,
                    userAgent = result.userAgent,
                    expectedTotalBytes = totalExpected
                )
            )
        }

        return NativeRouteDecision.FallbackYtDlp("códec no compatible con MediaMuxer (H.264/AAC)")
    }

    private fun selectBestMp4aAudio(
        directStreams: List<InnerTubeStream>,
        audioTrackLabel: String?
    ): InnerTubeStream? {
        val mp4a = directStreams.filter { it.isAudioOnly && it.isMp4a && it.isMp4Container }
        if (mp4a.isEmpty()) return null

        val requestedLang = audioTrackLabel
            ?.trim()
            ?.takeUnless { it.isBlank() || it.equals("Audio original", ignoreCase = true) || it.equals("orig", ignoreCase = true) }

        val candidates = if (requestedLang != null) {
            mp4a.filter {
                it.audioLanguage.equals(requestedLang, ignoreCase = true) ||
                    it.audioDisplayName?.contains(requestedLang, ignoreCase = true) == true
            }.ifEmpty { mp4a.filter { it.isOriginalAudio }.ifEmpty { mp4a } }
        } else {
            mp4a.filter { it.isOriginalAudio }.ifEmpty { mp4a }
        }

        return candidates.maxByOrNull { it.bitrate }
    }

    private fun buildAudioTracks(streams: List<InnerTubeStream>): List<AudioTrackOption> {
        val seen = linkedMapOf<String, AudioTrackOption>()
        streams.filter { it.isAudioOnly && it.isDirect }.forEach { s ->
            val lang = s.audioLanguage ?: if (s.isOriginalAudio) "orig" else return@forEach
            val label = s.audioDisplayName ?: if (s.isOriginalAudio) "Audio original" else lang.uppercase(Locale.ROOT)
            if (lang !in seen) {
                seen[lang] = AudioTrackOption(
                    id = lang,
                    label = label,
                    languageCode = lang,
                    isOriginal = s.isOriginalAudio
                )
            }
        }
        return if (seen.isEmpty()) {
            MediaInfo.DEFAULT_AUDIO_TRACKS
        } else {
            seen.values.sortedByDescending { it.isOriginal }
        }
    }

    fun parsePlaylistBrowseResponse(
        playlistId: String,
        rawJson: String
    ): InnerTubePlaylistPage {
        val root = JSONObject(rawJson)
        val header = root.optJSONObject("header")
        val headerRenderer = header?.optJSONObject("playlistHeaderRenderer")
            ?: header?.optJSONObject("pageHeaderRenderer")
        val metadata = root.optJSONObject("metadata")?.optJSONObject("playlistMetadataRenderer")

        val title = metadata?.optString("title")?.trim()?.takeIf { it.isNotBlank() }
            ?: extractText(headerRenderer?.optJSONObject("title"))
            ?: "Lista de reproducción"
        val author = extractText(headerRenderer?.optJSONObject("ownerText"))
            ?: "YouTube"

        val entries = mutableListOf<PlaylistEntry>()
        var continuationToken: String? = null

        val seenIds = mutableSetOf<String>()
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    val videoRenderer = node.optJSONObject("playlistVideoRenderer")
                    if (videoRenderer != null) {
                        val id = videoRenderer.optString("videoId").trim()
                        if (id.isNotBlank() && seenIds.add(id)) {
                            val itemTitle = extractText(videoRenderer.optJSONObject("title")) ?: "Video de la lista"
                            val channel = extractText(videoRenderer.optJSONObject("shortBylineText")) ?: author
                            val duration = extractText(videoRenderer.optJSONObject("lengthText")) ?: "--:--"
                            val badges = videoRenderer.optJSONArray("badges")
                            val isMembers = hasMembersOnlyBadge(badges)
                            val thumb = extractBestThumbnail(videoRenderer.optJSONObject("thumbnail"))
                                ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
                            entries.add(
                                PlaylistEntry(
                                    id = id,
                                    url = "https://www.youtube.com/watch?v=$id",
                                    title = itemTitle,
                                    channel = channel,
                                    durationLabel = duration,
                                    thumbnailUrl = thumb,
                                    availability = if (isMembers) Availability.MEMBERS_ONLY else Availability.PUBLIC
                                )
                            )
                        }
                        return
                    }
                    val contCmd = node.optJSONObject("continuationCommand")
                    if (contCmd != null && continuationToken == null) {
                        contCmd.optString("token").trim().takeIf { it.isNotBlank() }?.let {
                            continuationToken = it
                        }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        walk(node.opt(keys.next()))
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        walk(node.opt(i))
                    }
                }
            }
        }

        walk(root.optJSONObject("contents"))
        walk(root.optJSONArray("onResponseReceivedActions"))

        return InnerTubePlaylistPage(
            playlistId = playlistId,
            title = title,
            author = author,
            entries = entries,
            continuationToken = continuationToken
        )
    }

    private fun hasMembersOnlyBadge(badges: JSONArray?): Boolean {
        if (badges == null) return false
        for (i in 0 until badges.length()) {
            val badge = badges.optJSONObject(i)?.optJSONObject("metadataBadgeRenderer") ?: continue
            val label = badge.optString("label").lowercase(Locale.ROOT)
            if (label.contains("member") || label.contains("miembro")) return true
        }
        return false
    }

    private fun extractText(obj: JSONObject?): String? {
        if (obj == null) return null
        val simple = obj.optString("simpleText").trim()
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return null
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
        }
        return sb.toString().trim().takeIf { it.isNotBlank() }
    }

    private fun extractBestThumbnail(obj: JSONObject?): String? {
        val thumbs = obj?.optJSONArray("thumbnails") ?: return null
        var bestUrl: String? = null
        var bestWidth = -1
        for (i in 0 until thumbs.length()) {
            val t = thumbs.optJSONObject(i) ?: continue
            val url = t.optString("url").trim()
            val w = t.optInt("width", 0)
            if (url.startsWith("http") && w >= bestWidth) {
                bestWidth = w
                bestUrl = url
            }
        }
        return bestUrl
    }

    private fun snapToStandardResolution(height: Int): Int {
        return STANDARD_RESOLUTIONS.minByOrNull { kotlin.math.abs(it - height) } ?: height
    }

    fun formatDuration(seconds: Long, isLive: Boolean): String {
        if (isLive) return "EN VIVO"
        if (seconds <= 0L) return "--:--"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }
}
