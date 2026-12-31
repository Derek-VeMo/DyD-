package com.example.data.remote

import com.example.data.model.MediaKind
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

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
        val uri = parseUri(url) ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "https" && scheme != "http") return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host.isNotBlank() &&
            host != "localhost" &&
            !host.endsWith(".localhost") &&
            !host.endsWith(".local")
    }

    fun isYouTubeUrl(url: String): Boolean {
        val host = parseUri(url)?.host?.lowercase(Locale.ROOT)
        return host != null && host in YOUTUBE_HOSTS
    }

    fun detectKind(url: String): MediaKind {
        val uri = parseUri(url) ?: return MediaKind.VIDEO
        val path = uri.path.orEmpty().lowercase(Locale.ROOT)
        val hasListParam = !queryParam(uri, "list").isNullOrBlank()
        val hasVideoParam = !queryParam(uri, "v").isNullOrBlank()
        return when {
            path.startsWith("/playlist") || (hasListParam && !hasVideoParam) -> MediaKind.PLAYLIST
            path.startsWith("/live") -> MediaKind.LIVE
            else -> MediaKind.VIDEO
        }
    }

    fun extractVideoId(url: String): String? {
        val uri = parseUri(url) ?: return null
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        if (host !in YOUTUBE_HOSTS) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        if (host.contains("youtu.be")) {
            return segments.firstOrNull()?.takeIf { it.isNotBlank() }
        }
        queryParam(uri, "v")?.takeIf { it.isNotBlank() }?.let { return it }
        if (segments.size >= 2 && (segments[0] == "shorts" || segments[0] == "live" || segments[0] == "embed")) {
            return segments[1].takeIf { it.isNotBlank() }
        }
        return null
    }

    fun extractPlaylistId(url: String): String? {
        val uri = parseUri(url) ?: return null
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        if (host !in YOUTUBE_HOSTS) return null
        return queryParam(uri, "list")?.trim()?.takeIf { it.length >= 2 }
    }

    fun thumbnailUrlForVideo(url: String): String? {
        if (!isYouTubeUrl(url)) return null
        val id = extractVideoId(url) ?: return null
        return "https://i.ytimg.com/vi/$id/hqdefault.jpg"
    }

    private fun parseUri(url: String): URI? {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return null
        return runCatching { URI(trimmed) }.getOrNull()
    }

    private fun queryParam(uri: URI, name: String): String? {
        val rawQuery = uri.rawQuery ?: return null
        for (pair in rawQuery.split('&')) {
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            if (rawKey == name) {
                val rawValue = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
                return runCatching { URLDecoder.decode(rawValue, "UTF-8") }.getOrDefault(rawValue)
            }
        }
        return null
    }
}
