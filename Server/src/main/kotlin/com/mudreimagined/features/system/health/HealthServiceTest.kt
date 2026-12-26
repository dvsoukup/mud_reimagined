package com.mudreimagined.features.system.health

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultHealthService].
 */
class HealthServiceTest {

    companion object {
        private const val EXPECTED_OK_STATUS = "ok"
        private const val SAMPLE_CLIENT_TIMESTAMP_MS = 1_700_000_000_000L
    }

    /**
     * Verifies that [DefaultHealthService.getStatus] returns an ok status with a valid epoch timestamp.
     */
    @Test
    fun `getStatus returns ok status and current server timestamp`() {
        val service = DefaultHealthService()
        val beforeMs = System.currentTimeMillis()
        val status = service.getStatus()
        val afterMs = System.currentTimeMillis()

        assertEquals(EXPECTED_OK_STATUS, status.status)
        assertTrue(status.serverTimeEpochMs in beforeMs..afterMs)
    }

    /**
     * Verifies that [DefaultHealthService.createPong] echoes the client timestamp and sets server time.
     */
    @Test
    fun `createPong echoes client timestamp and includes server timestamp`() {
        val service = DefaultHealthService()
        val beforeMs = System.currentTimeMillis()
        val pong = service.createPong(SAMPLE_CLIENT_TIMESTAMP_MS)
        val afterMs = System.currentTimeMillis()

        assertEquals(SAMPLE_CLIENT_TIMESTAMP_MS, pong.clientTimeEpochMs)
        assertTrue(pong.serverTimeEpochMs in beforeMs..afterMs)
    }
}
