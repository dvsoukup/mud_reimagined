package com.mudreimagined.features.system.observability

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultServerMetricsRegistry].
 */
class ServerMetricsRegistryTest {

    companion object {
        private const val INITIAL_EPOCH_MS = 1_700_000_000_000L
        private const val FORTY_FIVE_SECONDS_MS = 45_000L
        private const val SAMPLE_TICK_DURATION_MS = 12L
        private const val NEGATIVE_TICK_DURATION_MS = -5L
        private const val CONCURRENT_THREADS = 8
        private const val INCREMENTS_PER_THREAD = 250
        private const val LATCH_TIMEOUT_SECONDS = 5L
    }

    /**
     * Verifies session counters, message counters, tick duration, snapshot metadata, and uptime calculation.
     */
    @Test
    fun `tracks counters, gauges, snapshot status, and uptime accurately`() {
        var nowMs = INITIAL_EPOCH_MS
        val registry = DefaultServerMetricsRegistry(clock = { nowMs })

        val initial = registry.snapshot()
        assertEquals(0, initial.activeWebSocketSessions)
        assertEquals(0L, initial.messagesProcessed)
        assertEquals(0L, initial.messagesRejected)
        assertEquals(0L, initial.lastTickDurationMs)
        assertEquals(0L, initial.totalSnapshotsSaved)
        assertTrue(initial.databaseHealthy)
        assertEquals(0L, initial.uptimeSeconds)
        assertNull(initial.lastSnapshotEpochMs)

        assertEquals(1, registry.incrementActiveSessions())
        assertEquals(2, registry.incrementActiveSessions())
        assertEquals(1, registry.decrementActiveSessions())
        assertEquals(0, registry.decrementActiveSessions())
        // Decrementing below zero must clamp to 0
        assertEquals(0, registry.decrementActiveSessions())

        registry.incrementMessagesProcessed()
        registry.incrementMessagesProcessed()
        registry.incrementMessagesRejected()

        registry.recordTickDurationMs(SAMPLE_TICK_DURATION_MS)
        assertEquals(SAMPLE_TICK_DURATION_MS, registry.snapshot().lastTickDurationMs)
        registry.recordTickDurationMs(NEGATIVE_TICK_DURATION_MS)
        assertEquals(0L, registry.snapshot().lastTickDurationMs)

        nowMs += FORTY_FIVE_SECONDS_MS
        registry.recordSnapshotSaved(nowMs)
        registry.setDatabaseHealthy(false)

        val snap = registry.snapshot()
        assertEquals(2L, snap.messagesProcessed)
        assertEquals(1L, snap.messagesRejected)
        assertEquals(1L, snap.totalSnapshotsSaved)
        assertEquals(nowMs, snap.lastSnapshotEpochMs)
        assertTrue(snap.lastSnapshotSucceeded)
        assertFalse(snap.databaseHealthy)
        assertEquals(45L, snap.uptimeSeconds)

        registry.recordSnapshotFailed(nowMs + 1_000L)
        val afterFail = registry.snapshot()
        assertFalse(afterFail.lastSnapshotSucceeded)
        assertEquals(1L, afterFail.totalSnapshotsSaved)
        assertEquals(nowMs + 1_000L, afterFail.lastSnapshotEpochMs)
    }

    /**
     * Verifies thread safety under concurrent increments from multiple worker threads.
     */
    @Test
    fun `handles concurrent metric increments without lost updates`() {
        val registry = DefaultServerMetricsRegistry()
        val executor = Executors.newFixedThreadPool(CONCURRENT_THREADS)
        val latch = CountDownLatch(CONCURRENT_THREADS)

        try {
            repeat(CONCURRENT_THREADS) {
                executor.submit {
                    repeat(INCREMENTS_PER_THREAD) {
                        registry.incrementMessagesProcessed()
                        registry.incrementMessagesRejected()
                    }
                    latch.countDown()
                }
            }
            assertTrue(latch.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        val expectedTotal = (CONCURRENT_THREADS * INCREMENTS_PER_THREAD).toLong()
        val snap = registry.snapshot()
        assertEquals(expectedTotal, snap.messagesProcessed)
        assertEquals(expectedTotal, snap.messagesRejected)
    }
}
