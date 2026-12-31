package com.example.data.remote

internal fun buildVideoFormatSelector(maxHeight: Int, audioLanguage: String?): String {
    val height = maxHeight.coerceAtLeast(1)
    val language = audioLanguage?.takeIf { it.isNotBlank() }
    return if (language != null) {
        "bv*[height<=$height]+ba[language^=$language]/bv*[height<=$height]+ba/b[height<=$height]/best[height<=$height]"
    } else {
        "bv*[height<=$height]+ba/b[height<=$height]/best[height<=$height]"
    }
}
