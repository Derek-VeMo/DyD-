package com.example.data.remote

import com.example.data.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaUrlParserTest {
    @Test
    fun `accepts http and https links for supported extractors`() {
        assertTrue(MediaUrlParser.isValidMediaUrl("https://vimeo.com/123"))
        assertTrue(MediaUrlParser.isValidMediaUrl("http://example.com/video"))
        assertFalse(MediaUrlParser.isValidMediaUrl("ftp://example.com/video"))
        assertFalse(MediaUrlParser.isValidMediaUrl("http://localhost/video"))
        assertFalse(MediaUrlParser.isValidMediaUrl("https://router.local/video"))
    }

    @Test
    fun `extracts shared media links and retains youtube playlist detection`() {
        assertEquals(
            "https://vimeo.com/123",
            MediaUrlParser.extractFirstUrl("Share this: https://vimeo.com/123).")
        )
        assertEquals(
            MediaKind.PLAYLIST,
            MediaUrlParser.detectKind("https://youtube.com/playlist?list=PL123")
        )
    }
}
