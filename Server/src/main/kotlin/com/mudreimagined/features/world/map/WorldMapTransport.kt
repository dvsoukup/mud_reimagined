package com.mudreimagined.features.world.map

import com.mudreimagined.protocol.FindPathRequest
import com.mudreimagined.protocol.GlobalMapRequest
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get
import io.ktor.server.routing.route

/**
 * REST and WebSocket Protobuf transport layer for F-026 Interactive Realm Map Metadata
 * and F-027 Room-to-Room Auto-Navigation Pathfinding.
 *
 * Delegates all graph building and pathfinding logic strictly to [MapPathfindingService].
 */
class WorldMapTransport(
    private val mapPathfindingService: MapPathfindingService,
    private val messageBus: MessageBus,
) {
    /**
     * Registers WebSocket Protobuf handlers (`world.map_graph`, `world.find_path`) on the [MessageBus].
     */
    fun registerHandlers() {
        messageBus.registerHandler(EVENT_WORLD_MAP_GRAPH) { context, envelope ->
            val request = GlobalMapRequest.parseFrom(envelope.payload)
            val graph = mapPathfindingService.buildGlobalMapGraph(
                mapFilter = request.mapFilter.takeIf { it > 0 },
                includeHidden = request.includeHidden,
            )
            val proto = mapPathfindingService.toGlobalMapResponseProto(graph)
            context.reply(
                eventEnvelope {
                    type = EVENT_WORLD_MAP_GRAPH_RESULT
                    payload = proto.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    correlationId = envelope.correlationId
                },
            )
        }

        messageBus.registerHandler(EVENT_WORLD_FIND_PATH) { context, envelope ->
            val request = FindPathRequest.parseFrom(envelope.payload)
            val result = mapPathfindingService.findPath(
                fromRoomId = request.fromRoomId,
                toRoomId = request.toRoomId,
                allowHidden = request.allowHidden,
            )
            val proto = mapPathfindingService.toFindPathResponseProto(result)
            context.reply(
                eventEnvelope {
                    type = EVENT_WORLD_PATH_RESULT
                    payload = proto.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    correlationId = envelope.correlationId
                },
            )
        }
    }

    /**
     * Installs `/api/world/map/{global,path,room/...}` HTTP REST endpoints on [routing].
     */
    fun installRoutes(routing: Routing) {
        routing.route(BASE_ROUTE) {
            get("/global") {
                val mapFilter = (call.request.queryParameters["mapFilter"] ?: call.request.queryParameters["map"])
                    ?.toIntOrNull()
                val includeHidden = call.request.queryParameters["includeHidden"]?.toBooleanStrictOrNull() ?: false
                val graph = mapPathfindingService.buildGlobalMapGraph(
                    mapFilter = mapFilter,
                    includeHidden = includeHidden,
                )
                call.respondText(
                    serializeGlobalMapGraph(graph),
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }

            get("/path") {
                val from = call.request.queryParameters["from"].orEmpty()
                val to = call.request.queryParameters["to"].orEmpty()
                val allowHidden = call.request.queryParameters["allowHidden"]?.toBooleanStrictOrNull() ?: false
                if (from.isBlank() || to.isBlank()) {
                    call.respondText(
                        "{\"error\":\"Query parameters 'from' and 'to' are required.\"}",
                        ContentType.Application.Json,
                        HttpStatusCode.BadRequest,
                    )
                    return@get
                }
                val result = mapPathfindingService.findPath(
                    fromRoomId = from,
                    toRoomId = to,
                    allowHidden = allowHidden,
                )
                call.respondText(
                    serializePathResult(result),
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }

            get("/room/{roomId}") {
                val roomId = call.parameters["roomId"].orEmpty()
                respondWithRoomPoi(roomId)?.let { (json, status) ->
                    call.respondText(json, ContentType.Application.Json, status)
                }
            }

            // Support unencoded slash-delimited room IDs such as /api/world/map/room/1/1382
            get("/room/{mapNumber}/{roomNumber}") {
                val mapNumber = call.parameters["mapNumber"].orEmpty()
                val roomNumber = call.parameters["roomNumber"].orEmpty()
                val roomId = "$mapNumber/$roomNumber"
                respondWithRoomPoi(roomId)?.let { (json, status) ->
                    call.respondText(json, ContentType.Application.Json, status)
                }
            }
        }
    }

    private fun respondWithRoomPoi(roomId: String): Pair<String, HttpStatusCode>? {
        val poi = mapPathfindingService.getRoomPoi(roomId)
            ?: return "{\"error\":\"Room ${escapeJson(roomId)} not found.\"}" to HttpStatusCode.NotFound
        return serializeRoomPoi(poi) to HttpStatusCode.OK
    }

    private fun serializeGlobalMapGraph(graph: GlobalMapGraph): String = buildString {
        append("{")
        append("\"mapFilter\":${graph.mapFilter ?: 0},")
        append("\"totalRooms\":${graph.totalRooms},")
        append("\"totalEdges\":${graph.totalEdges},")
        append("\"rooms\":[")
        graph.rooms.forEachIndexed { idx, poi ->
            if (idx > 0) append(",")
            append(serializeRoomPoi(poi))
        }
        append("],\"edges\":[")
        graph.edges.forEachIndexed { idx, edge ->
            if (idx > 0) append(",")
            append(serializeEdge(edge))
        }
        append("]}")
    }

    private fun serializeRoomPoi(poi: MapRoomPoi): String = buildString {
        append("{")
        append("\"roomId\":${jsonString(poi.roomId)},")
        append("\"mapNumber\":${poi.mapNumber},")
        append("\"roomNumber\":${poi.roomNumber},")
        append("\"name\":${jsonString(poi.name)},")
        append("\"biome\":${jsonString(poi.biome)},")
        append("\"gridX\":${poi.gridX},")
        append("\"gridY\":${poi.gridY},")
        append("\"gridZ\":${poi.gridZ},")
        append("\"shopId\":${poi.shopId},")
        append("\"isShop\":${poi.isShop},")
        append("\"isGangShop\":${poi.isGangShop},")
        append("\"isBossRoom\":${poi.isBossRoom},")
        append("\"hasSecretExit\":${poi.hasSecretExit},")
        append("\"hasSpecialCommand\":${poi.hasSpecialCommand},")
        append("\"hasRoomSpell\":${poi.hasRoomSpell},")
        append("\"recommendedZoneLevel\":${poi.recommendedZoneLevel}")
        append("}")
    }

    private fun serializeEdge(edge: MapEdge): String = buildString {
        append("{")
        append("\"fromRoomId\":${jsonString(edge.fromRoomId)},")
        append("\"toRoomId\":${jsonString(edge.toRoomId)},")
        append("\"direction\":${jsonString(edge.direction)},")
        append("\"isDoor\":${edge.isDoor},")
        append("\"isHidden\":${edge.isHidden},")
        append("\"isTeleportLink\":${edge.isTeleportLink},")
        append("\"isCrossMap\":${edge.isCrossMap}")
        append("}")
    }

    private fun serializePathResult(result: PathResult): String = buildString {
        append("{")
        append("\"found\":${result.found},")
        append("\"fromRoomId\":${jsonString(result.fromRoomId)},")
        append("\"toRoomId\":${jsonString(result.toRoomId)},")
        append("\"totalSteps\":${result.totalSteps},")
        append("\"message\":${jsonString(result.message)},")
        append("\"steps\":[")
        result.steps.forEachIndexed { idx, step ->
            if (idx > 0) append(",")
            append("{")
            append("\"direction\":${jsonString(step.direction)},")
            append("\"roomId\":${jsonString(step.roomId)},")
            append("\"roomName\":${jsonString(step.roomName)},")
            append("\"mapNumber\":${step.mapNumber},")
            append("\"isTeleport\":${step.isTeleport},")
            append("\"isHidden\":${step.isHidden}")
            append("}")
        }
        append("]}")
    }

    private fun jsonString(value: String): String = "\"${escapeJson(value)}\""

    private fun escapeJson(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    companion object {
        const val BASE_ROUTE = "/api/world/map"
        const val EVENT_WORLD_MAP_GRAPH = "world.map_graph"
        const val EVENT_WORLD_MAP_GRAPH_RESULT = "world.map_graph_result"
        const val EVENT_WORLD_FIND_PATH = "world.find_path"
        const val EVENT_WORLD_PATH_RESULT = "world.path_result"
    }
}
