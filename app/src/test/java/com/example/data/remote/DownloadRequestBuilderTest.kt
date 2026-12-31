package com.example.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRequestBuilderTest {

    @Test
    fun `routes fragmented HLS and DASH streams away from aria2c`() {
        val rules = ExtractionRules.DEFAULT

        assertFalse(
            DownloadRequestBuilder.shouldUseAria2c(
                rules = rules,
                hostOverride = null,
                aria2cAvailable = true,
                isLiveTask = false,
                hasFragmentedStreams = true,
                hasProgressiveStreams = false,
                forceDisabled = false,
                strategyAllowsAria2c = true
            )
        )

        assertTrue(
            DownloadRequestBuilder.shouldUseAria2c(
                rules = rules,
                hostOverride = null,
                aria2cAvailable = true,
                isLiveTask = false,
                hasFragmentedStreams = false,
                hasProgressiveStreams = true,
                forceDisabled = false,
                strategyAllowsAria2c = true
            )
        )
    }

    @Test
    fun `respects host override and live task disabling aria2c`() {
        val rules = ExtractionRules.DEFAULT
        val tiktokOverride = HostRuleOverride(disableAria2c = true)

        assertFalse(
            DownloadRequestBuilder.shouldUseAria2c(
                rules = rules,
                hostOverride = tiktokOverride,
                aria2cAvailable = true,
                isLiveTask = false,
                hasFragmentedStreams = false,
                hasProgressiveStreams = true,
                forceDisabled = false,
                strategyAllowsAria2c = true
            )
        )
        assertFalse(
            DownloadRequestBuilder.shouldUseAria2c(
                rules = rules,
                hostOverride = null,
                aria2cAvailable = true,
                isLiveTask = true,
                hasFragmentedStreams = false,
                hasProgressiveStreams = true,
                forceDisabled = false,
                strategyAllowsAria2c = true
            )
        )
    }

    @Test
    fun `prioritizes cached info json and rules client order for youtube`() {
        val rules = ExtractionRules(youtubeClients = listOf("android,web", "ios,mweb"))
        val strategies = DownloadRequestBuilder.buildStrategies(
            isYouTube = true,
            rules = rules,
            hostOverride = null,
            hasCachedInfo = true
        )

        assertTrue(strategies.first().useCachedInfoJson)
        assertEquals("youtube:player_client=android,web", strategies[1].extractorArgs)
        assertEquals("youtube:player_client=ios,mweb", strategies[2].extractorArgs)
    }

    @Test
    fun `stream copy mp4 video selector prefers avc1 and mp4a respecting max height`() {
        val selector = buildVideoFormatSelector(1080, "es", preferStreamCopyMp4 = true)
        assertTrue(selector.startsWith("bv*[vcodec^=avc1][height<=1080]+ba[acodec^=mp4a][language^=es]/"))
        assertTrue(selector.split('/').all { "height<=1080" in it })
    }

    @Test
    fun `audio selector prefers m4a when fast mode enabled`() {
        val selector = buildAudioFormatSelector(preferM4a = true)
        assertTrue(selector.startsWith("ba[ext=m4a]/ba[acodec^=mp4a]/"))
    }
}
