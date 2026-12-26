package com.mudreimagined.features.system.health

import com.mudreimagined.features.system.observability.DefaultServerMetricsRegistry
import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.config.DatabaseConfig
import com.mudreimagined.shared.config.RealmGameplayConfig
import com.mudreimagined.shared.config.ServerConfig
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit and transport tests for [DefaultHealthService] and [HealthTransport].
 */
class HealthServiceTest {

    companion object {
        private const val EXPECTED_OK_STATUS = "ok"
        private const val EXPECTED_DEGRADED_STATUS = "degraded"
        private const val SAMPLE_CLIENT_TIMESTAMP_MS = 1_700_000_000_000L
        private const val INITIAL_SERVER_TIME_MS = 1_700_000_000_000L
        private const val TEN_SECONDS_MS = 10_000L
        private const val SAMPLE_TICK_MS = 7L
    }

    private fun testServerConfig(pvpEnabled: Boolean): ServerConfig = ServerConfig(
        host = ServerConfig.DEFAULT_SERVER_HOST,
        port = ServerConfig.DEFAULT_SERVER_PORT,
        database = DatabaseConfig(
            host = DatabaseConfig.DEFAULT_HOST,
            port = DatabaseConfig.DEFAULT_PORT,
            database = DatabaseConfig.DEFAULT_DATABASE,
            username = DatabaseConfig.DEFAULT_USERNAME,
            password = DatabaseConfig.DEFAULT_PASSWORD,
        ),
        realm = RealmGameplayConfig(pvpEnabled = pvpEnabled),
    )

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
        assertTrue(status.databaseHealthy)
        assertEquals(RealmGameplayConfig.REALM_MODE_PVE, status.realmMode)
    }

    /**
     * Verifies that [DefaultHealthService.getStatus] reports rich observability metrics, PvP/PvE mode,
     * and transitions to degraded when the database health check fails.
     */
    @Test
    fun `getStatus reports rich metrics and degraded state when database is unhealthy`() {
        var nowMs = INITIAL_SERVER_TIME_MS
        val metrics = DefaultServerMetricsRegistry(clock = { nowMs })
        metrics.incrementActiveSessions()
        metrics.recordTickDurationMs(SAMPLE_TICK_MS)
        nowMs += TEN_SECONDS_MS
        metrics.recordSnapshotSaved(nowMs)

        val healthyService = DefaultHealthService(
            metricsRegistry = metrics,
            serverConfig = testServerConfig(pvpEnabled = true),
            databaseHealthChecker = DatabaseHealthChecker { true },
            clock = { nowMs },
        )

        val okStatus = healthyService.getStatus()
        assertEquals(EXPECTED_OK_STATUS, okStatus.status)
        assertEquals(10L, okStatus.uptimeSeconds)
        assertEquals(1, okStatus.activeSessions)
        assertEquals(SAMPLE_TICK_MS, okStatus.lastTickDurationMs)
        assertEquals(1L, okStatus.totalSnapshotsSaved)
        assertEquals(nowMs, okStatus.lastSnapshotEpochMs)
        assertTrue(okStatus.lastSnapshotSucceeded)
        assertEquals(RealmGameplayConfig.REALM_MODE_PVP, okStatus.realmMode)
        assertTrue(okStatus.pvpEnabled)

        val degradedService = DefaultHealthService(
            metricsRegistry = metrics,
            serverConfig = testServerConfig(pvpEnabled = false),
            databaseHealthChecker = DatabaseHealthChecker { false },
            clock = { nowMs },
        )
        val degradedStatus = degradedService.getStatus()
        assertEquals(EXPECTED_DEGRADED_STATUS, degradedStatus.status)
        assertFalse(degradedStatus.databaseHealthy)
        assertFalse(metrics.snapshot().databaseHealthy)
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

    /**
     * Verifies that [HealthTransport] serves HTTP 200 OK JSON on both `/health` and `/metrics`.
     */
    @Test
    fun `health and metrics HTTP endpoints return rich JSON with HTTP 200 OK`() = testApplication {
        val metrics = DefaultServerMetricsRegistry()
        metrics.incrementActiveSessions()
        metrics.incrementMessagesProcessed()
        val service = DefaultHealthService(
            metricsRegistry = metrics,
            serverConfig = testServerConfig(pvpEnabled = false),
            databaseHealthChecker = DatabaseHealthChecker { true },
        )
        val transport = HealthTransport(service, InMemoryMessageBus())

        application {
            routing {
                transport.installRoutes(this)
            }
        }

        val healthResp = client.get("/health")
        assertEquals(HttpStatusCode.OK, healthResp.status)
        val healthBody = healthResp.bodyAsText()
        assertTrue(healthBody.contains("\"status\":\"ok\""))
        assertTrue(healthBody.contains("\"databaseHealthy\":true"))
        assertTrue(healthBody.contains("\"activeSessions\":1"))
        assertTrue(healthBody.contains("\"realmMode\":\"PvE\""))

        val metricsResp = client.get("/metrics")
        assertEquals(HttpStatusCode.OK, metricsResp.status)
        val metricsBody = metricsResp.bodyAsText()
        assertTrue(metricsBody.contains("\"activeWebSocketSessions\":1"))
        assertTrue(metricsBody.contains("\"messagesProcessed\":1"))
        assertTrue(metricsBody.contains("\"databaseHealthy\":true"))
    }
}
