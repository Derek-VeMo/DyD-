package com.example.data.remote

import android.net.Uri
import com.example.data.model.MediaKind

object MediaUrlParser {

    private val URL_REGEX = Regex("""https?://[^\s<>"]+""")

    private val YOUTUBE_HOSTS = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
        "www.youtu.be"
    )

    fun extractFirstUrl(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null
        val matches = URL_REGEX.findAll(rawText.trim())
        for (match in matches) {
            val candidate = match.value.trimEnd('.', ',', ';', ')', ']')
            if (isValidMediaUrl(candidate)) return candidate
        }
        val trimmed = rawText.trim()
        return trimmed.takeIf { isValidMediaUrl(it) }
    }

    fun isValidMediaUrl(url: String): Boolean {
        val uri = runCatching { Uri.parse(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "https" && scheme != "http") return false
        val host = uri.host?.lowercase() ?: return false
        return host.isNotBlank() &&
            host != "localhost" &&
            !host.endsWith(".localhost") &&
            !host.endsWith(".local")
    }

    fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { Uri.parse(url.trim()).host?.lowercase() }.getOrNull()
        return host != null && host in YOUTUBE_HOSTS
    }

    fun detectKind(url: String): MediaKind {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return MediaKind.VIDEO
        val path = uri.path?.lowercase().orEmpty()
        val hasListParam = !uri.getQueryParameter("list").isNullOrBlank()
        val hasVideoParam = !uri.getQueryParameter("v").isNullOrBlank()
        return when {
            path.startsWith("/playlist") || (hasListParam && !hasVideoParam) -> MediaKind.PLAYLIST
            path.startsWith("/live") -> MediaKind.LIVE
            else -> MediaKind.VIDEO
        }
    }

    fun extractVideoId(url: String): String? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (host.contains("youtu.be")) {
            return uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
        }
        uri.getQueryParameter("v")?.takeIf { it.isNotBlank() }?.let { return it }
        val segments = uri.pathSegments
        if (segments.size >= 2 && (segments[0] == "shorts" || segments[0] == "live" || segments[0] == "embed")) {
            return segments[1].takeIf { it.isNotBlank() }
        }
        return null
    }

    fun thumbnailUrlForVideo(url: String): String? {
        if (!isYouTubeUrl(url)) return null
        val id = extractVideoId(url) ?: return null
        return "https://i.ytimg.com/vi/$id/hqdefault.jpg"
    }
}
