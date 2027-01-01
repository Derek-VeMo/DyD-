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
    fun `adaptive concurrency controller allows up to 6 steps down and downgrades to linear`() {
        val controller = AdaptiveConcurrencyController(initialLimit = 6)
        assertEquals(6, controller.currentLimit)
        controller.stepDownOnThrottle()
        assertEquals(5, controller.currentLimit)
        controller.downgradeToLinear()
        assertEquals(1, controller.currentLimit)
        assertTrue(controller.isDowngraded)
    }

    @Test
    fun `computeOptimalChunkSize caps large files splits medium files and floors tiny files`() {
        val twoMb = 2L * 1024L * 1024L
        val fiveHundredTwelveKb = RangeChunkPlanner.MIN_ADAPTIVE_CHUNK_BYTES

        // Large file: keep configured 2 MB chunk size
        assertEquals(
            twoMb,
            RangeChunkPlanner.computeOptimalChunkSize(
                totalBytes = 50L * 1024L * 1024L,
                configuredChunkBytes = twoMb,
                targetConnections = 5
            )
        )

        // Medium file (5 MB across 5 connections -> 1 MB chunks instead of 2 MB)
        val fiveMb = 5L * 1024L * 1024L
        assertEquals(
            1L * 1024L * 1024L,
            RangeChunkPlanner.computeOptimalChunkSize(
                totalBytes = fiveMb,
                configuredChunkBytes = twoMb,
                targetConnections = 5
            )
        )

        // Small file (1 MB across 5 connections -> floored at 512 KB)
        assertEquals(
            fiveHundredTwelveKb,
            RangeChunkPlanner.computeOptimalChunkSize(
                totalBytes = 1L * 1024L * 1024L,
                configuredChunkBytes = twoMb,
                targetConnections = 5
            )
        )

        // Tiny file smaller than 512 KB -> floored at totalBytes
        assertEquals(
            200_000L,
            RangeChunkPlanner.computeOptimalChunkSize(
                totalBytes = 200_000L,
                configuredChunkBytes = twoMb,
                targetConnections = 5
            )
        )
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
