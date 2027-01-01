package com.example.data.remote

import java.util.Locale

internal object DownloadProgressFormatter {
    private val speedPattern = Regex("""(?i)\bat\s+([\d.]+\s*(?:[kmgt]?i?b/s))""")

    fun format(line: String, etaSeconds: Long): String? {
        val speed = speedPattern.find(line)?.groupValues?.get(1)?.trim()
        val eta = if (etaSeconds > 0L) {
            val hours = etaSeconds / 3600
            val minutes = (etaSeconds % 3600) / 60
            val seconds = etaSeconds % 60
            if (hours > 0) {
                "ETA %d:%02d:%02d".format(Locale.ROOT, hours, minutes, seconds)
            } else {
                "ETA %d:%02d".format(Locale.ROOT, minutes, seconds)
            }
        } else {
            null
        }
        return listOfNotNull(speed, eta).takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun formatStage(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower.contains("[youtube]") && lower.contains("webpage") -> "extrayendo página…"
            lower.contains("[youtube]") && lower.contains("player") -> "resolviendo reproductor…"
            lower.contains("[youtube]") -> "analizando enlace…"
            lower.contains("[info]") -> "preparando formato…"
            lower.contains("[download] destination:") -> "abriendo flujo…"
            lower.contains("sleeping") -> "esperando turno…"
            lower.contains("retrying") || lower.contains("got error") -> "reintentando conexión…"
            else -> null
        }
    }
}

internal object DownloadNetworkDiagnostics {
    fun isDnsResolutionError(message: String): Boolean {
        val lowered = message.lowercase(Locale.ROOT)
        return lowered.contains("no address associated with hostname") ||
            lowered.contains("temporary failure in name resolution") ||
            lowered.contains("name or service not known") ||
            lowered.contains("failed to resolve") ||
            lowered.contains("unable to resolve host") ||
            lowered.contains("unknown host") ||
            lowered.contains("getaddrinfo failed") ||
            lowered.contains("nodename nor servname")
    }

    fun message(hasValidatedInternet: Boolean): String {
        return if (hasValidatedInternet) {
            "Android tiene conexión, pero no pudo resolver un servidor de YouTube. Revisa DNS privado, VPN o bloqueadores de red e inténtalo de nuevo."
        } else {
            "Android no detecta una conexión a Internet validada. Revisa Wi-Fi o datos móviles y vuelve a intentarlo."
        }
    }
}
