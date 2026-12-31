package com.example.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExtractionRulesParserTest {

    @Test
    fun `parses valid remote rules json v3 and innertube profiles`() {
        val rules = ExtractionRulesParser.parse(
            """
            {
              "version": 4,
              "updatedAt": "2026-12-31",
              "innertubeEnabled": true,
              "innertubeClients": [
                {
                  "name": "ANDROID_VR",
                  "version": "1.65.10",
                  "osName": "Android",
                  "osVersion": "12L",
                  "deviceModel": "Quest 3",
                  "userAgent": "VR-UA/1.65.10",
                  "staggerMs": 0
                },
                {
                  "name": "IOS",
                  "version": "20.11.6",
                  "osName": "iPhone",
                  "osVersion": "16.7.7",
                  "deviceModel": "iPhone10,4",
                  "userAgent": "iOS-UA/20.11.6",
                  "staggerMs": 150
                }
              ],
              "rangeChunkSizeMb": 4,
              "rangeConnectionsPerTrack": 4,
              "lookaheadCount": 2,
              "youtubeClients": ["default", "web_embedded,web,tv"],
              "aria2cEnabled": true,
              "aria2cConnections": 12,
              "aria2cMinSplitSize": "2M",
              "concurrentFragments": 10,
              "httpChunkSize": "8M",
              "hlsNativeDownloader": true,
              "socketTimeoutSeconds": 20,
              "retries": 3,
              "fragmentRetries": 4,
              "enableRemoteEjsOnChallenge": false,
              "defaultAudioPreferM4a": true,
              "perHostOverrides": {
                "example.com": {
                  "disableAria2c": true,
                  "preferStreamCopyMp4": false,
                  "userAgent": "CustomUA/1.0"
                }
              }
            }
            """.trimIndent()
        )

        assertEquals(4, rules.version)
        assertTrue(rules.innertubeEnabled)
        assertEquals(2, rules.innertubeClients.size)
        assertEquals("ANDROID_VR", rules.innertubeClients[0].name)
        assertEquals(150L, rules.innertubeClients[1].staggerMs)
        assertEquals(4, rules.rangeChunkSizeMb)
        assertEquals(4L * 1024L * 1024L, rules.rangeChunkSizeBytes)
        assertEquals(4, rules.rangeConnectionsPerTrack)
        assertEquals(2, rules.lookaheadCount)
        assertEquals(8, rules.aria2cConnections)
        assertEquals(8, rules.concurrentFragments)
        assertEquals(20, rules.socketTimeoutSeconds)
        assertFalse(rules.enableRemoteEjsOnChallenge)

        val hostOverride = rules.overrideForUrl("https://www.example.com/watch?v=1")
        assertNotNull(hostOverride)
        assertTrue(hostOverride!!.disableAria2c)
        assertFalse(hostOverride.preferStreamCopyMp4)
        assertEquals("CustomUA/1.0", hostOverride.userAgent)
    }

    @Test
    fun `clamps out-of-range numeric values safely`() {
        val rules = ExtractionRulesParser.parse(
            """
            {
              "version": -5,
              "rangeChunkSizeMb": 500,
              "rangeConnectionsPerTrack": 99,
              "lookaheadCount": 0,
              "aria2cConnections": 999,
              "concurrentFragments": 0,
              "socketTimeoutSeconds": 1,
              "aria2cMinSplitSize": "invalid",
              "innertubeClients": [
                {
                  "name": "UNTRUSTED_CLIENT",
                  "version": "1.0",
                  "userAgent": "BadUA"
                }
              ]
            }
            """.trimIndent()
        )

        assertEquals(1, rules.version)
        assertEquals(10, rules.rangeChunkSizeMb)
        assertEquals(4, rules.rangeConnectionsPerTrack)
        assertEquals(1, rules.lookaheadCount)
        assertEquals(ExtractionRules.DEFAULT_INNERTUBE_CLIENTS.size, rules.innertubeClients.size)
        assertEquals(8, rules.aria2cConnections)
        assertEquals(1, rules.concurrentFragments)
        assertEquals(5, rules.socketTimeoutSeconds)
        assertEquals("2M", rules.aria2cMinSplitSize)
        assertTrue(ExtractionRules.DEFAULT.overrideForUrl("https://www.youtube.com/watch?v=1")?.disableAria2c == true)
        assertNull(ExtractionRules.DEFAULT.overrideForUrl("https://vimeo.com/123456"))
    }

    @Test
    fun `normalizes github repo url formats`() {
        assertEquals("Derek-VeMo/DyD-", ExtractionRulesParser.normalizeGitHubRepo("https://github.com/Derek-VeMo/DyD-.git"))
        assertEquals("Derek-VeMo/DyD-", ExtractionRulesParser.normalizeGitHubRepo("  Derek-VeMo/DyD-/  "))
    }
}
