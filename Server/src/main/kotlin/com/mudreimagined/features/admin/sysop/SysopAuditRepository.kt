package com.mudreimagined.features.admin.sysop

import org.slf4j.LoggerFactory
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

/**
 * Persistence and query contract for structured F-022 sysop audit trail records.
 */
interface SysopAuditRepository {
    /**
     * Persists a new [SysopAuditEntry], assigning a monotonic ID and emitting a structured audit log line.
     *
     * @param entry Audit entry to record.
     * @return The persisted [SysopAuditEntry] with its assigned [SysopAuditEntry.id].
     */
    fun record(entry: SysopAuditEntry): SysopAuditEntry

    /**
     * Returns up to [limit] most recent audit entries in reverse chronological order (newest first).
     *
     * @param limit Maximum number of entries to return.
     * @return Recent [SysopAuditEntry] list.
     */
    fun recent(limit: Int = DEFAULT_RECENT_LIMIT): List<SysopAuditEntry>

    /**
     * Returns up to [limit] most recent audit entries initiated by [actorName] (case-insensitive).
     *
     * @param actorName Actor name to filter by.
     * @param limit Maximum number of entries to return.
     * @return Matching [SysopAuditEntry] list in reverse chronological order.
     */
    fun findByActor(actorName: String, limit: Int = DEFAULT_RECENT_LIMIT): List<SysopAuditEntry>

    /**
     * Returns the total number of retained audit entries.
     */
    fun count(): Int

    companion object {
        const val DEFAULT_RECENT_LIMIT = 20
        const val MAX_RECENT_LIMIT = 100
        const val DEFAULT_MAX_RETAINED_ENTRIES = 1_000
    }
}

/**
 * Thread-safe in-memory [SysopAuditRepository] backed by a bounded ring buffer and a dedicated
 * structured SLF4J audit logger (`com.mudreimagined.audit.sysop`).
 *
 * @property maxEntries Maximum number of audit entries retained in memory before evicting oldest entries.
 */
class InMemorySysopAuditRepository(
    private val maxEntries: Int = SysopAuditRepository.DEFAULT_MAX_RETAINED_ENTRIES,
) : SysopAuditRepository {

    private val auditLogger = LoggerFactory.getLogger(AUDIT_LOGGER_NAME)
    private val idSequence = AtomicLong(INITIAL_SEQUENCE_ID)
    private val entries = ArrayDeque<SysopAuditEntry>()
    private val lock = Any()

    init {
        require(maxEntries >= MIN_RETAINED_ENTRIES) {
            "maxEntries must be at least $MIN_RETAINED_ENTRIES"
        }
    }

    /**
     * Records [entry] into the ring buffer and emits a structured SLF4J audit log event.
     */
    override fun record(entry: SysopAuditEntry): SysopAuditEntry {
        val assigned = entry.copy(
            id = idSequence.incrementAndGet(),
            timestampEpochMs = if (entry.timestampEpochMs > 0L) entry.timestampEpochMs else System.currentTimeMillis(),
        )
        synchronized(lock) {
            entries.addLast(assigned)
            while (entries.size > maxEntries) {
                entries.removeFirst()
            }
        }
        emitStructuredLog(assigned)
        return assigned
    }

    /**
     * Returns up to [limit] most recent audit entries (newest first).
     */
    override fun recent(limit: Int): List<SysopAuditEntry> {
        val clampedLimit = limit.coerceIn(MIN_QUERY_LIMIT, SysopAuditRepository.MAX_RECENT_LIMIT)
        synchronized(lock) {
            return entries.descendingIterator().asSequence().take(clampedLimit).toList()
        }
    }

    /**
     * Returns up to [limit] most recent audit entries matching [actorName] (case-insensitive).
     */
    override fun findByActor(actorName: String, limit: Int): List<SysopAuditEntry> {
        val normalized = actorName.trim()
        if (normalized.isEmpty()) return emptyList()
        val clampedLimit = limit.coerceIn(MIN_QUERY_LIMIT, SysopAuditRepository.MAX_RECENT_LIMIT)
        synchronized(lock) {
            return entries.descendingIterator()
                .asSequence()
                .filter { it.actorName.equals(normalized, ignoreCase = true) }
                .take(clampedLimit)
                .toList()
        }
    }

    /**
     * Returns the current count of retained audit entries.
     */
    override fun count(): Int = synchronized(lock) { entries.size }

    private fun emitStructuredLog(entry: SysopAuditEntry) {
        val permissionName = entry.permission?.name ?: NO_PERMISSION_LABEL
        when (entry.outcome) {
            SysopAuditOutcome.ALLOWED -> auditLogger.info(
                "sysop_audit id={} outcome={} actor={} session={} accountId={} role={} cmd={} args=\"{}\" permission={} detail=\"{}\"",
                entry.id,
                entry.outcome.name,
                entry.actorName,
                entry.actorSessionId,
                entry.actorAccountId ?: NO_ACCOUNT_LABEL,
                entry.actorRole.name,
                entry.command,
                entry.arguments,
                permissionName,
                entry.detail,
            )
            SysopAuditOutcome.DENIED, SysopAuditOutcome.FAILED -> auditLogger.warn(
                "sysop_audit id={} outcome={} actor={} session={} accountId={} role={} cmd={} args=\"{}\" permission={} detail=\"{}\"",
                entry.id,
                entry.outcome.name,
                entry.actorName,
                entry.actorSessionId,
                entry.actorAccountId ?: NO_ACCOUNT_LABEL,
                entry.actorRole.name,
                entry.command,
                entry.arguments,
                permissionName,
                entry.detail,
            )
        }
    }

    companion object {
        const val AUDIT_LOGGER_NAME = "com.mudreimagined.audit.sysop"
        private const val INITIAL_SEQUENCE_ID = 0L
        private const val MIN_RETAINED_ENTRIES = 1
        private const val MIN_QUERY_LIMIT = 1
        private const val NO_PERMISSION_LABEL = "NONE"
        private const val NO_ACCOUNT_LABEL = "none"
    }
}
