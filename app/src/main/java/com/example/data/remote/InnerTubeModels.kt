package com.example.data.remote

import com.example.data.model.PlaylistEntry

data class InnerTubeStream(
    val itag: Int,
    val url: String?,
    val mimeType: String,
    val codecs: String,
    val container: String,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val bitrate: Long = 0L,
    val contentLength: Long = -1L,
    val audioLanguage: String? = null,
    val audioDisplayName: String? = null,
    val isOriginalAudio: Boolean = false,
    val isVideoOnly: Boolean = false,
    val isAudioOnly: Boolean = false,
    val isProgressive: Boolean = false,
    val hasSignatureCipher: Boolean = false
) {
    val isDirect: Boolean
        get() = !url.isNullOrBlank() && !hasSignatureCipher

    val isAvc1: Boolean
        get() = codecs.contains("avc1", ignoreCase = true)

    val isMp4a: Boolean
        get() = codecs.contains("mp4a", ignoreCase = true)

    val isMp4Container: Boolean
        get() = container.equals("mp4", ignoreCase = true) || container.equals("m4a", ignoreCase = true)
}

data class InnerTubePlayerResult(
    val videoId: String,
    val title: String,
    val author: String,
    val lengthSeconds: Long,
    val isLive: Boolean,
    val isMembersOnly: Boolean,
    val isUnavailable: Boolean,
    val unavailableReason: String? = null,
    val thumbnailUrl: String?,
    val clientName: String,
    val userAgent: String,
    val streams: List<InnerTubeStream>,
    val hlsManifestUrl: String? = null,
    val dashManifestUrl: String? = null,
    val visitorData: String? = null,
    val fetchedAtMs: Long = System.currentTimeMillis(),
    val latencyMs: Long = 0L
) {
    val hasDirectStreams: Boolean
        get() = streams.any { it.isDirect }

    val hasAnySignatureCipher: Boolean
        get() = streams.any { it.hasSignatureCipher }
}

data class InnerTubePlaylistPage(
    val playlistId: String,
    val title: String,
    val author: String,
    val entries: List<PlaylistEntry>,
    val continuationToken: String? = null
)

data class NativeTrackPlan(
    val videoStream: InnerTubeStream?,
    val audioStream: InnerTubeStream?,
    val isAudioOnly: Boolean,
    val needsMux: Boolean,
    val clientName: String,
    val userAgent: String,
    val expectedTotalBytes: Long
)

sealed class NativeRouteDecision {
    data class NativeDirect(val plan: NativeTrackPlan) : NativeRouteDecision()
    data class FallbackYtDlp(val reason: String) : NativeRouteDecision()
}
