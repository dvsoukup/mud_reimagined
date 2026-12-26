package com.mudreimagined.features.system.observability

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable point-in-time snapshot of core server runtime metrics.
 *
 * @property activeWebSocketSessions Current number of connected WebSocket clients.
 * @property messagesProcessed Total incoming messages accepted and dispatched.
 * @property messagesRejected Total incoming messages rejected (rate limit, replay, payload cap, or invalid).
 * @property lastTickDurationMs Duration of the most recent world tick in milliseconds.
 * @property totalSnapshotsSaved Total number of completed periodic state snapshots.
 * @property databaseHealthy Latest observed PostgreSQL connectivity health flag.
 * @property uptimeSeconds Whole seconds elapsed since the registry was initialized.
 * @property lastSnapshotEpochMs UTC epoch milliseconds of the last snapshot attempt, or `null` if none yet.
 * @property lastSnapshotSucceeded Whether the most recent snapshot attempt succeeded.
 */
data class ServerMetricsSnapshot(
    val activeWebSocketSessions: Int,
    val messagesProcessed: Long,
    val messagesRejected: Long,
    val lastTickDurationMs: Long,
    val totalSnapshotsSaved: Long,
    val databaseHealthy: Boolean,
    val uptimeSeconds: Long,
    val lastSnapshotEpochMs: Long?,
    val lastSnapshotSucceeded: Boolean,
)

/**
 * Thread-safe registry for server observability counters and gauges.
 */
interface ServerMetricsRegistry {
    /** Increments the active WebSocket session count and returns the updated value. */
    fun incrementActiveSessions(): Int

    /** Decrements the active WebSocket session count (clamped at 0) and returns the updated value. */
    fun decrementActiveSessions(): Int

    /** Increments the total processed message counter and returns the updated value. */
    fun incrementMessagesProcessed(): Long

    /** Increments the total rejected/rate-limited message counter and returns the updated value. */
    fun incrementMessagesRejected(): Long

    /** Records the duration of the most recent world tick in milliseconds. */
    fun recordTickDurationMs(durationMs: Long)

    /** Increments the total saved snapshot counter and records its completion timestamp. */
    fun recordSnapshotSaved(timestampEpochMs: Long): Long

    /** Records a failed snapshot attempt timestamp without incrementing saved count. */
    fun recordSnapshotFailed(timestampEpochMs: Long)

    /** Updates the latest database connectivity health flag. */
    fun setDatabaseHealthy(healthy: Boolean)

    /** Returns the current uptime in whole seconds. */
    fun getUptimeSeconds(): Long

    /** Returns an immutable [ServerMetricsSnapshot] of all tracked counters and gauges. */
    fun snapshot(): ServerMetricsSnapshot
}

/**
 * Default lock-free [ServerMetricsRegistry] backed by JVM atomics.
 *
 * @param clock Monotonic/wall-clock supplier in UTC epoch milliseconds (injectable for deterministic tests).
 */
class DefaultServerMetricsRegistry(
    private val clock: () -> Long = System::currentTimeMillis,
) : ServerMetricsRegistry {

    companion object {
        private const val MILLIS_PER_SECOND = 1_000L
        private const val NO_SNAPSHOT_RECORDED = -1L
        private const val MIN_COUNTER_VALUE = 0
        private const val MIN_DURATION_MS = 0L
    }

    private val startedAtEpochMs: Long = clock()
    private val activeSessions = AtomicInteger(MIN_COUNTER_VALUE)
    private val messagesProcessed = AtomicLong(0L)
    private val messagesRejected = AtomicLong(0L)
    private val lastTickDurationMs = AtomicLong(MIN_DURATION_MS)
    private val totalSnapshotsSaved = AtomicLong(0L)
    private val databaseHealthy = AtomicBoolean(true)
    private val lastSnapshotEpochMs = AtomicLong(NO_SNAPSHOT_RECORDED)
    private val lastSnapshotSucceeded = AtomicBoolean(true)

    override fun incrementActiveSessions(): Int = activeSessions.incrementAndGet()

    override fun decrementActiveSessions(): Int =
        activeSessions.updateAndGet { current -> (current - 1).coerceAtLeast(MIN_COUNTER_VALUE) }

    override fun incrementMessagesProcessed(): Long = messagesProcessed.incrementAndGet()

    override fun incrementMessagesRejected(): Long = messagesRejected.incrementAndGet()

    override fun recordTickDurationMs(durationMs: Long) {
        lastTickDurationMs.set(durationMs.coerceAtLeast(MIN_DURATION_MS))
    }

    override fun recordSnapshotSaved(timestampEpochMs: Long): Long {
        lastSnapshotEpochMs.set(timestampEpochMs)
        lastSnapshotSucceeded.set(true)
        return totalSnapshotsSaved.incrementAndGet()
    }

    override fun recordSnapshotFailed(timestampEpochMs: Long) {
        lastSnapshotEpochMs.set(timestampEpochMs)
        lastSnapshotSucceeded.set(false)
    }

    override fun setDatabaseHealthy(healthy: Boolean) {
        databaseHealthy.set(healthy)
    }

    override fun getUptimeSeconds(): Long =
        ((clock() - startedAtEpochMs).coerceAtLeast(0L)) / MILLIS_PER_SECOND

    override fun snapshot(): ServerMetricsSnapshot {
        val lastSnap = lastSnapshotEpochMs.get()
        return ServerMetricsSnapshot(
            activeWebSocketSessions = activeSessions.get(),
            messagesProcessed = messagesProcessed.get(),
            messagesRejected = messagesRejected.get(),
            lastTickDurationMs = lastTickDurationMs.get(),
            totalSnapshotsSaved = totalSnapshotsSaved.get(),
            databaseHealthy = databaseHealthy.get(),
            uptimeSeconds = getUptimeSeconds(),
            lastSnapshotEpochMs = if (lastSnap == NO_SNAPSHOT_RECORDED) null else lastSnap,
            lastSnapshotSucceeded = lastSnapshotSucceeded.get(),
        )
    }
}
