package com.example.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRequestBuilderTest {

    @Test
    fun `disables aria2c when protocol is unknown fragmented live or youtube`() {
        val rules = ExtractionRules.DEFAULT
        val youtubeOverride = rules.overrideForUrl("https://www.youtube.com/watch?v=abc")

        // Unknown protocol (quick audio) must not risk aria2c stall
        assertFalse(
            DownloadRequestBuilder.shouldUseAria2c(
                rules = rules,
                hostOverride = null,
                aria2cAvailable = true,
                isLiveTask = false,
                hasFragmentedStreams = false,
                hasProgressiveStreams = true,
                isProtocolKnown = false,
                forceDisabled = false,
                strategyAllowsAria2c = true
            )
        )

        // YouTube defaults disable aria2c to avoid HTTP 403
        assertFalse(
            DownloadRequestBuilder.shouldUseAria2c(
                rules = rules,
                hostOverride = youtubeOverride,
                aria2cAvailable = true,
                isLiveTask = false,
                hasFragmentedStreams = false,
                hasProgressiveStreams = true,
                isProtocolKnown = true,
                forceDisabled = false,
                strategyAllowsAria2c = true
            )
        )

        // Fragmented HLS/DASH streams stay on native downloader
        assertFalse(
            DownloadRequestBuilder.shouldUseAria2c(
                rules = rules,
                hostOverride = null,
                aria2cAvailable = true,
                isLiveTask = false,
                hasFragmentedStreams = true,
                hasProgressiveStreams = false,
                isProtocolKnown = true,
                forceDisabled = false,
                strategyAllowsAria2c = true
            )
        )

        // Verified non-YouTube progressive HTTP file uses aria2c
        assertTrue(
            DownloadRequestBuilder.shouldUseAria2c(
                rules = rules,
                hostOverride = null,
                aria2cAvailable = true,
                isLiveTask = false,
                hasFragmentedStreams = false,
                hasProgressiveStreams = true,
                isProtocolKnown = true,
                forceDisabled = false,
                strategyAllowsAria2c = true
            )
        )
    }

    @Test
    fun `caps youtube strategies to at most 2 starting with cached or native default`() {
        val rules = ExtractionRules.DEFAULT

        val cachedStrategies = DownloadRequestBuilder.buildStrategies(
            isYouTube = true,
            rules = rules,
            hostOverride = rules.overrideForUrl("https://www.youtube.com/watch?v=1"),
            hasCachedInfo = true
        )
        assertEquals(2, cachedStrategies.size)
        assertTrue(cachedStrategies[0].useCachedInfoJson)
        assertNull(cachedStrategies[1].extractorArgs)

        val freshStrategies = DownloadRequestBuilder.buildStrategies(
            isYouTube = true,
            rules = rules,
            hostOverride = rules.overrideForUrl("https://www.youtube.com/watch?v=1"),
            hasCachedInfo = false
        )
        assertEquals(2, freshStrategies.size)
        assertNull(freshStrategies[0].extractorArgs)
        assertEquals("youtube:player_client=web_embedded,web,tv", freshStrategies[1].extractorArgs)
        assertFalse(freshStrategies[0].allowAria2c)
        assertFalse(freshStrategies[1].allowAria2c)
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
