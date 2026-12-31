package com.example.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExtractionRulesParserTest {

    @Test
    fun `parses valid remote rules json and host overrides`() {
        val rules = ExtractionRulesParser.parse(
            """
            {
              "version": 4,
              "updatedAt": "2026-12-30",
              "youtubeClients": ["ios,web", "android,mweb"],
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
        assertEquals("2026-12-30", rules.updatedAt)
        assertEquals(listOf("ios,web", "android,mweb"), rules.youtubeClients)
        assertEquals(12, rules.aria2cConnections)
        assertEquals("2M", rules.aria2cMinSplitSize)
        assertEquals(10, rules.concurrentFragments)
        assertEquals("8M", rules.httpChunkSize)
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
              "aria2cConnections": 999,
              "concurrentFragments": 0,
              "socketTimeoutSeconds": 1,
              "aria2cMinSplitSize": "invalid"
            }
            """.trimIndent()
        )

        assertEquals(1, rules.version)
        assertEquals(16, rules.aria2cConnections)
        assertEquals(1, rules.concurrentFragments)
        assertEquals(5, rules.socketTimeoutSeconds)
        assertEquals("1M", rules.aria2cMinSplitSize)
    }

    @Test
    fun `normalizes github repo url formats`() {
        assertEquals("Derek-VeMo/DyD-", ExtractionRulesParser.normalizeGitHubRepo("https://github.com/Derek-VeMo/DyD-.git"))
        assertEquals("Derek-VeMo/DyD-", ExtractionRulesParser.normalizeGitHubRepo("  Derek-VeMo/DyD-/  "))
    }
}
