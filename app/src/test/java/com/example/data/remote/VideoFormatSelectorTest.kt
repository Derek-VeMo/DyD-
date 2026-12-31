package com.example.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoFormatSelectorTest {
    @Test
    fun `all format fallbacks respect the chosen maximum resolution`() {
        val selector = buildVideoFormatSelector(1080, null)

        assertEquals(
            "bv*[height<=1080]+ba/b[height<=1080]/best[height<=1080]",
            selector
        )
        assertTrue(selector.split('/').all { "height<=1080" in it })
    }

    @Test
    fun `language fallback also respects the chosen maximum resolution`() {
        val selector = buildVideoFormatSelector(720, "es")

        assertTrue("ba[language^=es]" in selector)
        assertTrue(selector.split('/').all { "height<=720" in it })
    }
}
