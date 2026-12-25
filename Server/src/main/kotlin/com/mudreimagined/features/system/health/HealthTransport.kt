package com.mudreimagined.features.system.health

import com.mudreimagined.protocol.PingPayload
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus
import io.ktor.http.ContentType
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

class HealthTransport(
    private val healthService: HealthService,
    private val messageBus: MessageBus,
) {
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

    fun installRoutes(route: Route) {
        route.get("/health") {
            val status = healthService.getStatus()
            call.respondText(
                text = """{"status":"${status.status}","serverTimeEpochMs":${status.serverTimeEpochMs}}""",
                contentType = ContentType.Application.Json,
            )
        }
    }
}
