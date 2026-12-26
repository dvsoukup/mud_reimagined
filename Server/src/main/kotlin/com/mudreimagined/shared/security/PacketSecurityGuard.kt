package com.mudreimagined.shared.security

import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.shared.config.RealmGameplayConfig
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Categorized reasons why an incoming client packet or command was rejected or flagged.
 */
enum class SecurityRejectionReason(val errorCode: String) {
    PAYLOAD_TOO_LARGE("PAYLOAD_TOO_LARGE"),
    RATE_LIMIT_EXCEEDED("RATE_LIMIT_EXCEEDED"),
    INVALID_ENVELOPE("INVALID_ENVELOPE"),
    REPLAY_CORRELATION_ID("REPLAY_DETECTED"),
    STALE_TIMESTAMP("STALE_TIMESTAMP"),
    FUTURE_TIMESTAMP("FUTURE_TIMESTAMP"),
    COMMAND_TOO_LONG("COMMAND_TOO_LONG"),
}

/**
 * Structured security anomaly event emitted whenever suspicious or policy-violating traffic is observed.
 *
 * @property sessionId WebSocket session identifier associated with the anomaly.
 * @property reason Categorized rejection or anomaly reason.
 * @property eventType Envelope event type (if parsed), or `"raw.frame"` for unparsed frames.
 * @property detail Human-readable explanation of the violation.
 * @property timestampEpochMs UTC epoch milliseconds when the anomaly occurred.
 */
data class SecurityAnomalyEvent(
    val sessionId: String,
    val reason: SecurityRejectionReason,
    val eventType: String,
    val detail: String,
    val timestampEpochMs: Long,
)

/**
 * Outcome of validating an incoming WebSocket binary frame or Protobuf [EventEnvelope].
 */
sealed class SecurityValidationResult {
    /** Frame passed all security checks and is safe to route. */
    data class Allowed(val envelope: EventEnvelope) : SecurityValidationResult()

    /** Frame violated a security policy and must be rejected. */
    data class Rejected(
        val reason: SecurityRejectionReason,
        val code: String,
        val message: String,
    ) : SecurityValidationResult()
}

/**
 * Configuration parameters for [PacketSecurityGuard].
 *
 * @property maxPayloadBytes Maximum permitted binary WebSocket frame size in bytes.
 * @property maxMessagesPerSecond Sustained token-bucket refill rate per session (messages/sec).
 * @property burstCapacity Maximum token-bucket burst size per session.
 * @property maxClockSkewMs Maximum allowed absolute difference between client envelope timestamp and server time.
 * @property correlationIdTtlMs Time-to-live for tracked correlation IDs used for replay protection.
 * @property maxTrackedCorrelationIdsPerSession Cap on stored correlation IDs per session to prevent memory exhaustion.
 * @property maxCommandLength Maximum permitted length of sanitized text commands/messages.
 */
data class PacketSecurityConfig(
    val maxPayloadBytes: Int = DEFAULT_MAX_PAYLOAD_BYTES,
    val maxMessagesPerSecond: Int = RealmGameplayConfig.DEFAULT_MAX_MESSAGES_PER_SECOND,
    val burstCapacity: Int = maxMessagesPerSecond * DEFAULT_BURST_MULTIPLIER,
    val maxClockSkewMs: Long = DEFAULT_MAX_CLOCK_SKEW_MS,
    val correlationIdTtlMs: Long = DEFAULT_CORRELATION_ID_TTL_MS,
    val maxTrackedCorrelationIdsPerSession: Int = DEFAULT_MAX_TRACKED_CORRELATION_IDS,
    val maxCommandLength: Int = DEFAULT_MAX_COMMAND_LENGTH,
) {
    companion object {
        const val DEFAULT_MAX_PAYLOAD_BYTES = 65_536
        const val DEFAULT_BURST_MULTIPLIER = 2
        const val DEFAULT_MAX_CLOCK_SKEW_MS = 60_000L
        const val DEFAULT_CORRELATION_ID_TTL_MS = 120_000L
        const val DEFAULT_MAX_TRACKED_CORRELATION_IDS = 512
        const val DEFAULT_MAX_COMMAND_LENGTH = 512
    }
}

/**
 * Server-authoritative WebSocket packet security guard enforcing:
 * - Payload size caps
 * - Per-session token-bucket rate limiting
 * - Replay protection via correlation ID deduplication and timestamp window validation
 * - Command/chat text length and control-character sanitization
 * - Structured security anomaly logging
 *
 * @param config Security policy limits and thresholds.
 * @param clock UTC epoch millisecond clock supplier (injectable for deterministic unit tests).
 * @param anomalyListener Optional callback invoked on every [SecurityAnomalyEvent] (useful for telemetry/testing).
 */
class PacketSecurityGuard(
    private val config: PacketSecurityConfig = PacketSecurityConfig(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val anomalyListener: ((SecurityAnomalyEvent) -> Unit)? = null,
) {
    companion object {
        private const val MILLIS_PER_SECOND_DOUBLE = 1_000.0
        private const val TOKEN_COST_PER_MESSAGE = 1.0
        private const val RAW_FRAME_EVENT_TYPE = "raw.frame"
        private const val MDC_SESSION_ID = "sessionId"
        private const val MDC_EVENT_TYPE = "eventType"
        private const val ASCII_CONTROL_MAX = 0x1F
        private const val ASCII_DEL = 0x7F
    }

    private val logger = LoggerFactory.getLogger(PacketSecurityGuard::class.java)
    private val rateBuckets = ConcurrentHashMap<String, TokenBucket>()
    private val seenCorrelationIds = ConcurrentHashMap<String, LinkedHashMap<String, Long>>()

    /**
     * Validates a raw incoming WebSocket binary frame before it is routed to the [com.mudreimagined.shared.bus.MessageBus].
     *
     * @param sessionId WebSocket session identifier.
     * @param bytes Raw binary frame bytes.
     * @return [SecurityValidationResult.Allowed] with parsed [EventEnvelope], or [SecurityValidationResult.Rejected].
     */
    fun validateRawFrame(sessionId: String, bytes: ByteArray): SecurityValidationResult {
        if (bytes.size > config.maxPayloadBytes) {
            return reject(
                sessionId = sessionId,
                reason = SecurityRejectionReason.PAYLOAD_TOO_LARGE,
                eventType = RAW_FRAME_EVENT_TYPE,
                detail = "Payload size ${bytes.size} bytes exceeds limit of ${config.maxPayloadBytes} bytes",
                clientMessage = "Payload exceeds maximum allowed size (${config.maxPayloadBytes} bytes).",
            )
        }

        if (!consumeToken(sessionId)) {
            return reject(
                sessionId = sessionId,
                reason = SecurityRejectionReason.RATE_LIMIT_EXCEEDED,
                eventType = RAW_FRAME_EVENT_TYPE,
                detail = "Session exceeded rate limit of ${config.maxMessagesPerSecond} msg/s (burst ${config.burstCapacity})",
                clientMessage = "Rate limit exceeded. Slow down and try again.",
            )
        }

        val envelope = try {
            EventEnvelope.parseFrom(bytes)
        } catch (ex: Exception) {
            return reject(
                sessionId = sessionId,
                reason = SecurityRejectionReason.INVALID_ENVELOPE,
                eventType = RAW_FRAME_EVENT_TYPE,
                detail = "Failed to parse Protobuf EventEnvelope: ${ex.message}",
                clientMessage = "Failed to parse Protobuf EventEnvelope",
            )
        }

        return validateEnvelope(sessionId, envelope)
    }

    /**
     * Validates a parsed [EventEnvelope] for timestamp freshness and correlation ID replay protection.
     *
     * @param sessionId WebSocket session identifier.
     * @param envelope Parsed Protobuf [EventEnvelope].
     * @return [SecurityValidationResult.Allowed] or [SecurityValidationResult.Rejected].
     */
    fun validateEnvelope(sessionId: String, envelope: EventEnvelope): SecurityValidationResult {
        val now = clock()
        val eventType = envelope.type.ifBlank { RAW_FRAME_EVENT_TYPE }

        // Validate timestamp window only when the client supplies a non-zero timestamp
        if (envelope.timestampEpochMs > 0L) {
            val ageMs = now - envelope.timestampEpochMs
            if (ageMs > config.maxClockSkewMs) {
                return reject(
                    sessionId = sessionId,
                    reason = SecurityRejectionReason.STALE_TIMESTAMP,
                    eventType = eventType,
                    detail = "Envelope timestamp ${envelope.timestampEpochMs} is stale by ${ageMs}ms (limit ${config.maxClockSkewMs}ms)",
                    clientMessage = "Request timestamp is too old.",
                )
            }
            if (ageMs < -config.maxClockSkewMs) {
                return reject(
                    sessionId = sessionId,
                    reason = SecurityRejectionReason.FUTURE_TIMESTAMP,
                    eventType = eventType,
                    detail = "Envelope timestamp ${envelope.timestampEpochMs} is ahead of server time by ${-ageMs}ms",
                    clientMessage = "Request timestamp is too far in the future.",
                )
            }
        }

        // Enforce correlation ID replay protection when a correlation ID is present
        val correlationId = envelope.correlationId.trim()
        if (correlationId.isNotEmpty()) {
            val isDuplicate = recordAndCheckReplay(sessionId, correlationId, now)
            if (isDuplicate) {
                return reject(
                    sessionId = sessionId,
                    reason = SecurityRejectionReason.REPLAY_CORRELATION_ID,
                    eventType = eventType,
                    detail = "Duplicate correlationId '$correlationId' detected within replay window",
                    clientMessage = "Duplicate request correlation ID rejected.",
                )
            }
        }

        return SecurityValidationResult.Allowed(envelope)
    }

    /**
     * Sanitizes user-supplied command or chat text by stripping ASCII control characters,
     * trimming outer whitespace, and capping length at [PacketSecurityConfig.maxCommandLength].
     *
     * @param rawText Untrusted raw input string from client.
     * @param sessionId Optional session identifier for anomaly logging when input is truncated.
     * @param eventType Optional event type context for anomaly logging.
     * @return Cleaned, length-bounded text safe for command/chat processing.
     */
    fun sanitizeCommandText(
        rawText: String,
        sessionId: String? = null,
        eventType: String = "game.command",
    ): String {
        val cleaned = buildString(rawText.length) {
            for (ch in rawText) {
                val code = ch.code
                when {
                    ch == '\t' || ch == '\n' || ch == '\r' -> append(' ')
                    code <= ASCII_CONTROL_MAX || code == ASCII_DEL -> { /* strip non-printable control chars */ }
                    else -> append(ch)
                }
            }
        }.trim()

        if (cleaned.length > config.maxCommandLength) {
            if (sessionId != null) {
                recordAnomaly(
                    SecurityAnomalyEvent(
                        sessionId = sessionId,
                        reason = SecurityRejectionReason.COMMAND_TOO_LONG,
                        eventType = eventType,
                        detail = "Command length ${cleaned.length} exceeded max ${config.maxCommandLength}; truncated",
                        timestampEpochMs = clock(),
                    ),
                )
            }
            return cleaned.substring(0, config.maxCommandLength)
        }

        return cleaned
    }

    /**
     * Releases all per-session rate-limit and replay-cache state when a session disconnects.
     *
     * @param sessionId Disconnected WebSocket session identifier.
     */
    fun clearSession(sessionId: String) {
        rateBuckets.remove(sessionId)
        seenCorrelationIds.remove(sessionId)
    }

    private fun consumeToken(sessionId: String): Boolean {
        val now = clock()
        val bucket = rateBuckets.computeIfAbsent(sessionId) {
            TokenBucket(
                tokens = config.burstCapacity.toDouble(),
                lastRefillEpochMs = now,
            )
        }

        synchronized(bucket) {
            val elapsedMs = (now - bucket.lastRefillEpochMs).coerceAtLeast(0L)
            if (elapsedMs > 0L) {
                val refill = (elapsedMs / MILLIS_PER_SECOND_DOUBLE) * config.maxMessagesPerSecond
                bucket.tokens = min(config.burstCapacity.toDouble(), bucket.tokens + refill)
                bucket.lastRefillEpochMs = now
            }

            return if (bucket.tokens >= TOKEN_COST_PER_MESSAGE) {
                bucket.tokens -= TOKEN_COST_PER_MESSAGE
                true
            } else {
                false
            }
        }
    }

    private fun recordAndCheckReplay(sessionId: String, correlationId: String, now: Long): Boolean {
        val sessionMap = seenCorrelationIds.computeIfAbsent(sessionId) { LinkedHashMap() }
        synchronized(sessionMap) {
            val expirationCutoff = now - config.correlationIdTtlMs
            val iterator = sessionMap.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.value < expirationCutoff) {
                    iterator.remove()
                } else {
                    break
                }
            }

            if (sessionMap.containsKey(correlationId)) {
                return true
            }

            // Enforce per-session upper bound by evicting the oldest entries
            while (sessionMap.size >= config.maxTrackedCorrelationIdsPerSession && sessionMap.isNotEmpty()) {
                val oldestKey = sessionMap.keys.first()
                sessionMap.remove(oldestKey)
            }

            sessionMap[correlationId] = now
            return false
        }
    }

    private fun reject(
        sessionId: String,
        reason: SecurityRejectionReason,
        eventType: String,
        detail: String,
        clientMessage: String,
    ): SecurityValidationResult.Rejected {
        recordAnomaly(
            SecurityAnomalyEvent(
                sessionId = sessionId,
                reason = reason,
                eventType = eventType,
                detail = detail,
                timestampEpochMs = clock(),
            ),
        )
        return SecurityValidationResult.Rejected(
            reason = reason,
            code = reason.errorCode,
            message = clientMessage,
        )
    }

    private fun recordAnomaly(event: SecurityAnomalyEvent) {
        val prevSession = MDC.get(MDC_SESSION_ID)
        val prevEventType = MDC.get(MDC_EVENT_TYPE)
        try {
            MDC.put(MDC_SESSION_ID, event.sessionId)
            MDC.put(MDC_EVENT_TYPE, event.eventType)
            logger.warn(
                "security_anomaly reason={} sessionId={} eventType={} detail={}",
                event.reason.name,
                event.sessionId,
                event.eventType,
                event.detail,
            )
        } finally {
            if (prevSession == null) MDC.remove(MDC_SESSION_ID) else MDC.put(MDC_SESSION_ID, prevSession)
            if (prevEventType == null) MDC.remove(MDC_EVENT_TYPE) else MDC.put(MDC_EVENT_TYPE, prevEventType)
        }
        anomalyListener?.invoke(event)
    }

    private class TokenBucket(
        var tokens: Double,
        var lastRefillEpochMs: Long,
    )
}
