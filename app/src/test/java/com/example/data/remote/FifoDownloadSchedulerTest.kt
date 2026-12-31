package com.example.data.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FifoDownloadSchedulerTest {
    @Test
    fun `starts queued tasks in fifo order and respects concurrency`() = runTest {
        val started = mutableListOf<Int>()
        val release = (1..3).associateWith { CompletableDeferred<Unit>() }
        val scheduler = FifoDownloadScheduler<Int, Unit>(backgroundScope, 2) { key, _ ->
            started += key
            release.getValue(key).await()
        }

        assertTrue(scheduler.enqueue(1, Unit))
        assertTrue(scheduler.enqueue(2, Unit))
        assertTrue(scheduler.enqueue(3, Unit))
        runCurrent()

        assertEquals(listOf(1, 2), started)
        release.getValue(2).complete(Unit)
        runCurrent()
        assertEquals(listOf(1, 2, 3), started)

        release.values.forEach { it.complete(Unit) }
        runCurrent()
        scheduler.stop()
    }

    @Test
    fun `applies a changed concurrency limit to already queued tasks`() = runTest {
        val started = mutableListOf<Int>()
        val release = (1..3).associateWith { CompletableDeferred<Unit>() }
        val scheduler = FifoDownloadScheduler<Int, Unit>(backgroundScope, 1) { key, _ ->
            started += key
            release.getValue(key).await()
        }

        scheduler.enqueue(1, Unit)
        scheduler.enqueue(2, Unit)
        scheduler.enqueue(3, Unit)
        runCurrent()
        assertEquals(listOf(1), started)

        scheduler.setConcurrency(3)
        runCurrent()
        assertEquals(listOf(1, 2, 3), started)

        scheduler.stop()
    }

    @Test
    fun `ignores duplicate ids and removes cancelled pending tasks`() = runTest {
        val started = mutableListOf<Int>()
        val releaseFirst = CompletableDeferred<Unit>()
        val scheduler = FifoDownloadScheduler<Int, Unit>(backgroundScope, 1) { key, _ ->
            started += key
            if (key == 1) releaseFirst.await()
        }

        assertTrue(scheduler.enqueue(1, Unit))
        assertTrue(scheduler.enqueue(2, Unit))
        assertFalse(scheduler.enqueue(2, Unit))
        runCurrent()

        assertTrue(scheduler.cancelPending(2))
        runCurrent()
        assertEquals(listOf(1), started)
        releaseFirst.complete(Unit)
        runCurrent()
        assertFalse(scheduler.isScheduled(1))
        assertFalse(scheduler.isScheduled(2))
        scheduler.stop()
    }

    @Test
    fun `stopping prevents pending work from starting`() = runTest {
        val started = mutableListOf<Int>()
        val releaseFirst = CompletableDeferred<Unit>()
        val scheduler = FifoDownloadScheduler<Int, Unit>(backgroundScope, 1) { key, _ ->
            started += key
            if (key == 1) releaseFirst.await()
        }

        scheduler.enqueue(1, Unit)
        runCurrent()
        scheduler.enqueue(2, Unit)
        val stopping = scheduler.requestStop()

        assertEquals(setOf(1, 2), stopping.await())
        runCurrent()
        assertEquals(listOf(1), started)
        releaseFirst.complete(Unit)
        runCurrent()
    }

    @Test
    fun `resumes accepting work after the app starts again`() = runTest {
        val started = mutableListOf<Int>()
        val scheduler = FifoDownloadScheduler<Int, Unit>(backgroundScope, 1) { key, _ ->
            started += key
        }

        scheduler.enqueue(1, Unit)
        runCurrent()
        scheduler.stop()
        scheduler.resume()
        assertTrue(scheduler.enqueue(2, Unit))
        runCurrent()

        assertEquals(listOf(1, 2), started)
        scheduler.stop()
    }
}
