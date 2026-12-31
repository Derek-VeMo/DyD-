package com.example.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class MediaInfoCacheTest {

    @Test
    fun `stores retrieves expires and invalidates cached info json`() {
        val tempRoot = Files.createTempDirectory("pulso_cache_test").toFile()
        var now = 1_000L
        try {
            val cache = MediaInfoCache(
                cacheRootDir = tempRoot,
                ttlMs = 60_000L,
                clock = { now }
            )

            val saved = cache.put(
                url = "https://www.youtube.com/watch?v=abc123",
                rawJson = """{"id":"abc123","title":"Fast Test"}""",
                hasFragmentedStreams = true,
                hasProgressiveStreams = false
            )
            assertNotNull(saved)

            val hit = cache.getValid("  HTTPS://www.youtube.com/watch?v=ABC123  ")
            assertNotNull(hit)
            assertTrue(hit!!.hasFragmentedStreams)
            assertEquals("""{"id":"abc123","title":"Fast Test"}""", hit.infoJsonFile.readText())

            now += 61_000L
            assertNull(cache.getValid("https://www.youtube.com/watch?v=abc123"))

            cache.put(
                url = "https://example.com/v",
                rawJson = """{"id":"v"}""",
                hasFragmentedStreams = false,
                hasProgressiveStreams = true
            )
            cache.invalidate("https://example.com/v")
            assertNull(cache.getValid("https://example.com/v"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
