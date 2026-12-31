package com.example.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadDiagnosticsTest {
    @Test
    fun `formats yt-dlp speed and ETA without inventing progress data`() {
        assertEquals(
            "1.2MiB/s · ETA 1:05",
            DownloadProgressFormatter.format(
                "[download] 20.1% of 10MiB at 1.2MiB/s",
                etaSeconds = 65
            )
        )
        assertEquals(
            "ETA 1:01:05",
            DownloadProgressFormatter.format("[download] 20%", etaSeconds = 3_665)
        )
        assertNull(DownloadProgressFormatter.format("[download] 0%", etaSeconds = 0))
    }

    @Test
    fun `classifies host resolution errors and gives network specific guidance`() {
        assertTrue(
            DownloadNetworkDiagnostics.isDnsResolutionError(
                "Errno 7: No address associated with hostname"
            )
        )
        assertTrue(
            DownloadNetworkDiagnostics.isDnsResolutionError(
                "Temporary failure in name resolution"
            )
        )
        assertFalse(DownloadNetworkDiagnostics.isDnsResolutionError("HTTP Error 403: Forbidden"))
        assertTrue(
            DownloadNetworkDiagnostics.message(hasValidatedInternet = true)
                .contains("DNS privado")
        )
        assertTrue(
            DownloadNetworkDiagnostics.message(hasValidatedInternet = false)
                .contains("Wi-Fi o datos móviles")
        )
    }
}
