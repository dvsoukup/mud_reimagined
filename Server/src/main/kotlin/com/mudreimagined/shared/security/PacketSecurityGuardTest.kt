package com.mudreimagined.shared.security

import com.mudreimagined.protocol.eventEnvelope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [PacketSecurityGuard] covering payload caps, rate limiting,
 * replay protection, timestamp window checks, and command text sanitization.
 */
class PacketSecurityGuardTest {

    companion object {
        private const val SESSION_A = "session-a"
        private const val BASE_TIME_MS = 1_700_000_000_000L
        private const val SMALL_MAX_PAYLOAD_BYTES = 64
        private const val SMALL_RATE_LIMIT = 2
        private const val SMALL_BURST = 2
        private const val CLOCK_SKEW_MS = 10_000L
        private const val CORRELATION_TTL_MS = 30_000L
        private const val SMALL_MAX_COMMAND_LENGTH = 16
    }

    private fun buildValidFrame(
        type: String = "game.command",
        timestampMs: Long = BASE_TIME_MS,
        correlationId: String = "",
    ): ByteArray = eventEnvelope {
        this.type = type
        this.timestampEpochMs = timestampMs
        this.correlationId = correlationId
    }.toByteArray()

    /**
     * Verifies that valid binary envelopes pass validation.
     */
    @Test
    fun `validateRawFrame allows valid envelope within policy limits`() {
        val guard = PacketSecurityGuard(clock = { BASE_TIME_MS })
        val frame = buildValidFrame(correlationId = "req-1")

        val result = guard.validateRawFrame(SESSION_A, frame)
        val allowed = assertIs<SecurityValidationResult.Allowed>(result)
        assertEquals("game.command", allowed.envelope.type)
        assertEquals("req-1", allowed.envelope.correlationId)
    }

    /**
     * Verifies that frames exceeding [PacketSecurityConfig.maxPayloadBytes] are rejected and logged.
     */
    @Test
    fun `validateRawFrame rejects oversized payloads and emits security anomaly`() {
        val anomalies = mutableListOf<SecurityAnomalyEvent>()
        val guard = PacketSecurityGuard(
            config = PacketSecurityConfig(maxPayloadBytes = SMALL_MAX_PAYLOAD_BYTES),
            clock = { BASE_TIME_MS },
            anomalyListener = { anomalies.add(it) },
        )

        val oversized = ByteArray(SMALL_MAX_PAYLOAD_BYTES + 1)
        val result = guard.validateRawFrame(SESSION_A, oversized)

        val rejected = assertIs<SecurityValidationResult.Rejected>(result)
        assertEquals(SecurityRejectionReason.PAYLOAD_TOO_LARGE, rejected.reason)
        assertEquals(1, anomalies.size)
        assertEquals(SecurityRejectionReason.PAYLOAD_TOO_LARGE, anomalies.first().reason)
    }

    /**
     * Verifies per-session token-bucket rate limiting rejects bursts beyond capacity
     * and refills tokens once time advances.
     */
    @Test
    fun `validateRawFrame enforces per-session token bucket rate limit and refills over time`() {
        var nowMs = BASE_TIME_MS
        val guard = PacketSecurityGuard(
            config = PacketSecurityConfig(
                maxMessagesPerSecond = SMALL_RATE_LIMIT,
                burstCapacity = SMALL_BURST,
            ),
            clock = { nowMs },
        )

        val frame = buildValidFrame(timestampMs = nowMs)
        assertIs<SecurityValidationResult.Allowed>(guard.validateRawFrame(SESSION_A, frame))
        assertIs<SecurityValidationResult.Allowed>(guard.validateRawFrame(SESSION_A, frame))

        // Third immediate frame must be rate-limited
        val limited = assertIs<SecurityValidationResult.Rejected>(guard.validateRawFrame(SESSION_A, frame))
        assertEquals(SecurityRejectionReason.RATE_LIMIT_EXCEEDED, limited.reason)

        // Advancing 1 second refills tokens
        nowMs += 1_000L
        val refreshedFrame = buildValidFrame(timestampMs = nowMs)
        assertIs<SecurityValidationResult.Allowed>(guard.validateRawFrame(SESSION_A, refreshedFrame))
    }

    /**
     * Verifies replay protection rejects duplicate correlation IDs within TTL
     * and accepts them again once TTL expires or session is cleared.
     */
    @Test
    fun `validateRawFrame rejects duplicate correlation IDs until TTL expires`() {
        var nowMs = BASE_TIME_MS
        val guard = PacketSecurityGuard(
            config = PacketSecurityConfig(correlationIdTtlMs = CORRELATION_TTL_MS),
            clock = { nowMs },
        )

        val first = buildValidFrame(timestampMs = nowMs, correlationId = "corr-123")
        assertIs<SecurityValidationResult.Allowed>(guard.validateRawFrame(SESSION_A, first))

        val duplicate = assertIs<SecurityValidationResult.Rejected>(guard.validateRawFrame(SESSION_A, first))
        assertEquals(SecurityRejectionReason.REPLAY_CORRELATION_ID, duplicate.reason)

        // Advance past TTL -> correlation ID evicted
        nowMs += CORRELATION_TTL_MS + 1_000L
        val afterTtl = buildValidFrame(timestampMs = nowMs, correlationId = "corr-123")
        assertIs<SecurityValidationResult.Allowed>(guard.validateRawFrame(SESSION_A, afterTtl))

        // Clearing session also resets replay cache
        guard.clearSession(SESSION_A)
        assertIs<SecurityValidationResult.Allowed>(guard.validateRawFrame(SESSION_A, afterTtl))
    }

    /**
     * Verifies stale and far-future envelope timestamps are rejected.
     */
    @Test
    fun `validateRawFrame rejects stale and far-future timestamps`() {
        val guard = PacketSecurityGuard(
            config = PacketSecurityConfig(maxClockSkewMs = CLOCK_SKEW_MS),
            clock = { BASE_TIME_MS },
        )

        val staleFrame = buildValidFrame(timestampMs = BASE_TIME_MS - CLOCK_SKEW_MS - 1_000L)
        val staleResult = assertIs<SecurityValidationResult.Rejected>(guard.validateRawFrame(SESSION_A, staleFrame))
        assertEquals(SecurityRejectionReason.STALE_TIMESTAMP, staleResult.reason)

        val futureFrame = buildValidFrame(timestampMs = BASE_TIME_MS + CLOCK_SKEW_MS + 1_000L)
        val futureResult = assertIs<SecurityValidationResult.Rejected>(guard.validateRawFrame(SESSION_A, futureFrame))
        assertEquals(SecurityRejectionReason.FUTURE_TIMESTAMP, futureResult.reason)
    }

    /**
     * Verifies malformed binary payloads are rejected cleanly with [SecurityRejectionReason.INVALID_ENVELOPE].
     */
    @Test
    fun `validateRawFrame rejects malformed protobuf bytes`() {
        val guard = PacketSecurityGuard(clock = { BASE_TIME_MS })
        val garbage = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())

        val result = assertIs<SecurityValidationResult.Rejected>(guard.validateRawFrame(SESSION_A, garbage))
        assertEquals(SecurityRejectionReason.INVALID_ENVELOPE, result.reason)
    }

    /**
     * Verifies [PacketSecurityGuard.sanitizeCommandText] strips control characters,
     * normalizes whitespace, and caps length while logging an anomaly.
     */
    @Test
    fun `sanitizeCommandText strips control chars and truncates overly long commands`() {
        val anomalies = mutableListOf<SecurityAnomalyEvent>()
        val guard = PacketSecurityGuard(
            config = PacketSecurityConfig(maxCommandLength = SMALL_MAX_COMMAND_LENGTH),
            clock = { BASE_TIME_MS },
            anomalyListener = { anomalies.add(it) },
        )

        val cleaned = guard.sanitizeCommandText("  look\u0000\u0007\troom\n ", sessionId = SESSION_A)
        assertEquals("look room", cleaned)
        assertTrue(anomalies.isEmpty())

        val tooLong = "attack goblin with a very long injected command string"
        val truncated = guard.sanitizeCommandText(tooLong, sessionId = SESSION_A)
        assertEquals(SMALL_MAX_COMMAND_LENGTH, truncated.length)
        assertEquals(1, anomalies.size)
        assertEquals(SecurityRejectionReason.COMMAND_TOO_LONG, anomalies.first().reason)
    }
}
