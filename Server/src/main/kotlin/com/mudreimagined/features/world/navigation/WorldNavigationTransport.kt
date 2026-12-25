package com.mudreimagined.features.world.navigation

import com.mudreimagined.protocol.EnterWorldRequest
import com.mudreimagined.protocol.MoveRequest
import com.mudreimagined.protocol.SearchRoomsRequest
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus
import io.ktor.http.ContentType
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get

class WorldNavigationTransport(
    private val navigationService: WorldNavigationService,
    private val messageBus: MessageBus,
) {
    fun registerHandlers() {
        messageBus.registerHandler("world.enter") { context, envelope ->
            val request = EnterWorldRequest.parseFrom(envelope.payload)
            val snapshot = navigationService.enterWorld(context.sessionId, request.roomId)

            val response = eventEnvelope {
                type = "world.snapshot"
                payload = snapshot.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                correlationId = envelope.correlationId
            }
            context.reply(response)
        }

        messageBus.registerHandler("world.move") { context, envelope ->
            val request = MoveRequest.parseFrom(envelope.payload)
            when (val outcome = navigationService.move(context.sessionId, request.direction)) {
                is MoveOutcome.Success -> {
                    val response = eventEnvelope {
                        type = "world.snapshot"
                        payload = outcome.snapshot.toByteString()
                        timestampEpochMs = System.currentTimeMillis()
                        correlationId = envelope.correlationId
                    }
                    context.reply(response)
                }

                is MoveOutcome.Denied -> {
                    val response = eventEnvelope {
                        type = "world.move_denied"
                        payload = outcome.denied.toByteString()
                        timestampEpochMs = System.currentTimeMillis()
                        correlationId = envelope.correlationId
                    }
                    context.reply(response)
                }
            }
        }

        messageBus.registerHandler("world.search") { context, envelope ->
            val request = SearchRoomsRequest.parseFrom(envelope.payload)
            val result = navigationService.searchRooms(
                query = request.query,
                maxResults = if (request.maxResults > 0) request.maxResults else 20,
            )

            val response = eventEnvelope {
                type = "world.search_results"
                payload = result.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                correlationId = envelope.correlationId
            }
            context.reply(response)
        }
    }

    fun installRoutes(routing: Routing) {
        routing.get("/world/stats") {
            val stats = navigationService.getWorldStats()
            val totalRooms = stats["totalRooms"]
            @Suppress("UNCHECKED_CAST")
            val biomes = stats["biomes"] as Map<String, Int>
            val biomeJson = biomes.entries
                .sortedByDescending { it.value }
                .joinToString(",") { "\"${it.key}\":${it.value}" }
            call.respondText(
                text = "{\"totalRooms\":$totalRooms,\"biomes\":{$biomeJson}}",
                contentType = ContentType.Application.Json,
            )
        }
    }
}
