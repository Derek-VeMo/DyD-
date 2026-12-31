package com.example.data.remote

internal fun buildVideoFormatSelector(
    maxHeight: Int,
    audioLanguage: String?,
    preferStreamCopyMp4: Boolean = false
): String {
    val height = maxHeight.coerceAtLeast(1)
    val language = audioLanguage?.takeIf { it.isNotBlank() }
    val mp4FastPrefix = if (preferStreamCopyMp4) {
        if (language != null) {
            "bv*[vcodec^=avc1][height<=$height]+ba[acodec^=mp4a][language^=$language]/bv*[vcodec^=avc1][height<=$height]+ba[acodec^=mp4a]/"
        } else {
            "bv*[vcodec^=avc1][height<=$height]+ba[acodec^=mp4a]/"
        }
    } else {
        ""
    }
    return if (language != null) {
        "${mp4FastPrefix}bv*[height<=$height]+ba[language^=$language]/bv*[height<=$height]+ba/b[height<=$height]/best[height<=$height]"
    } else {
        "${mp4FastPrefix}bv*[height<=$height]+ba/b[height<=$height]/best[height<=$height]"
    }
}

internal fun buildAudioFormatSelector(preferM4a: Boolean): String {
    return if (preferM4a) {
        "ba[ext=m4a]/ba[acodec^=mp4a]/ba/bestaudio/b/best"
    } else {
        "ba[ext=m4a]/ba/bestaudio/b/best"
    }
}
