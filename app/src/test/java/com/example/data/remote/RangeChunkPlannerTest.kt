package com.example.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeChunkPlannerTest {

    @Test
    fun `plans exact inclusive byte ranges including remainder chunk`() {
        val chunks = RangeChunkPlanner.planChunks(totalBytes = 10L, chunkSizeBytes = 4L)
        assertEquals(3, chunks.size)
        assertEquals("bytes=0-3", chunks[0].toRangeHeader())
        assertEquals(4L, chunks[0].sizeBytes)
        assertEquals("bytes=4-7", chunks[1].toRangeHeader())
        assertEquals("bytes=8-9", chunks[2].toRangeHeader())
        assertEquals(2L, chunks[2].sizeBytes)
    }

    @Test
    fun `returns empty list for non-positive inputs`() {
        assertTrue(RangeChunkPlanner.planChunks(0L, 1024L).isEmpty())
        assertTrue(RangeChunkPlanner.planChunks(1024L, 0L).isEmpty())
    }

    @Test
    fun `parses total size from content-range header`() {
        assertEquals(123456L, RangeChunkPlanner.parseContentRangeTotal("bytes 0-1023/123456"))
        assertEquals(999L, RangeChunkPlanner.parseContentRangeTotal("BYTES 100-199/999"))
        assertNull(RangeChunkPlanner.parseContentRangeTotal("bytes 0-1023/*"))
        assertNull(RangeChunkPlanner.parseContentRangeTotal(null))
    }

    @Test
    fun `adaptive concurrency controller steps down and downgrades to linear`() {
        val controller = AdaptiveConcurrencyController(initialLimit = 3)
        assertEquals(3, controller.currentLimit)
        controller.stepDownOnThrottle()
        assertEquals(2, controller.currentLimit)
        controller.downgradeToLinear()
        assertEquals(1, controller.currentLimit)
        assertTrue(controller.isDowngraded)
    }

    @Test
    fun `combined progress tracker aggregates video and audio bytes with speed and eta`() {
        var now = 0L
        val tracker = CombinedProgressTracker(initialTotalBytes = 10_000_000L, clockMs = { now })
        tracker.addDownloaded(2_500_000L)
        now = 1_000L
        val snap = tracker.snapshot()
        assertEquals(25, snap.percent)
        assertTrue(snap.speedBytesPerSec > 0.0)
        assertTrue(snap.etaSeconds > 0L)
        assertTrue(snap.formatStatus().startsWith("Rápido nativo"))
    }
}
