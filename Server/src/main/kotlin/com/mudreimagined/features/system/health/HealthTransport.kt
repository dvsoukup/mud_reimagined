package com.mudreimagined.features.system.health

import com.mudreimagined.protocol.PingPayload
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/**
 * HTTP and WebSocket transport handlers for system health (`/health`), metrics (`/metrics`), and `system.ping`.
 *
 * @param healthService Domain service supplying health status, metrics, and pong payloads.
 * @param messageBus Abstract message bus for `system.ping` handling.
 */
class HealthTransport(
    private val healthService: HealthService,
    private val messageBus: MessageBus,
) {
    /**
     * Registers WebSocket message bus handlers for `system.ping`.
     */
    fun registerHandlers() {
        messageBus.registerHandler("system.ping") { context, envelope ->
            val ping = PingPayload.parseFrom(envelope.payload)
            val pong = healthService.createPong(ping.clientTimeEpochMs)

            val response = eventEnvelope {
                type = "system.pong"
                payload = pong.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                correlationId = envelope.correlationId
            }

            context.reply(response)
        }
    }

    /**
     * Installs HTTP `GET /health` and `GET /metrics` JSON endpoints.
     *
     * @param route Ktor routing root.
     */
    fun installRoutes(route: Route) {
        route.get("/health") {
            val status = healthService.getStatus()
            val lastSnapshotJson = status.lastSnapshotEpochMs?.toString() ?: "null"
            val json = """{"status":"${status.status}","serverTimeEpochMs":${status.serverTimeEpochMs},"uptimeSeconds":${status.uptimeSeconds},"databaseHealthy":${status.databaseHealthy},"activeSessions":${status.activeSessions},"lastTickDurationMs":${status.lastTickDurationMs},"snapshot":{"totalSaved":${status.totalSnapshotsSaved},"lastEpochMs":$lastSnapshotJson,"lastSucceeded":${status.lastSnapshotSucceeded}},"realmMode":"${status.realmMode}","pvpEnabled":${status.pvpEnabled}}"""
            call.respondText(
                text = json,
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.OK,
            )
        }

        route.get("/metrics") {
            val metrics = healthService.getMetrics()
            val lastSnapshotJson = metrics.lastSnapshotEpochMs?.toString() ?: "null"
            val json = """{"activeWebSocketSessions":${metrics.activeWebSocketSessions},"messagesProcessed":${metrics.messagesProcessed},"messagesRejected":${metrics.messagesRejected},"lastTickDurationMs":${metrics.lastTickDurationMs},"totalSnapshotsSaved":${metrics.totalSnapshotsSaved},"databaseHealthy":${metrics.databaseHealthy},"uptimeSeconds":${metrics.uptimeSeconds},"lastSnapshotEpochMs":$lastSnapshotJson,"lastSnapshotSucceeded":${metrics.lastSnapshotSucceeded}}"""
            call.respondText(
                text = json,
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.OK,
            )
        }
    }
}
