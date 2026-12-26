package com.mudreimagined.features.world.map

import com.mudreimagined.features.economy.ShopRepository
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.FindPathResponse
import com.mudreimagined.protocol.GlobalMapResponse
import com.mudreimagined.protocol.findPathResponse
import com.mudreimagined.protocol.globalMapResponse
import com.mudreimagined.protocol.mapEdgeProto
import com.mudreimagined.protocol.mapRoomPoiProto
import com.mudreimagined.protocol.pathStepProto
import java.util.ArrayDeque
import kotlin.math.abs

/**
 * Single step along a shortest path computed by [MapPathfindingService].
 *
 * @property direction Movement direction token (e.g., `"N"`, `"E"`, `"D"`, `"PORTAL"`).
 * @property roomId Destination room ID entered by this step.
 * @property roomName Display name of the destination room.
 * @property mapNumber Map number of the destination room.
 * @property isTeleport `true` when this step crosses maps or uses a non-adjacent teleport link.
 * @property isHidden `true` when this step traverses a concealed secret exit.
 */
data class PathStep(
    val direction: String,
    val roomId: String,
    val roomName: String,
    val mapNumber: Int = DEFAULT_MAP_NUMBER,
    val isTeleport: Boolean = false,
    val isHidden: Boolean = false,
) {
    companion object {
        const val DEFAULT_MAP_NUMBER = 1
    }
}

/**
 * Result of a room-to-room shortest-path search.
 *
 * @property found `true` if a valid route was found from [fromRoomId] to [toRoomId].
 * @property fromRoomId Starting room ID.
 * @property toRoomId Target room ID.
 * @property steps Ordered list of steps to walk from [fromRoomId] to [toRoomId].
 * @property totalSteps Total number of steps (`steps.size`).
 * @property message Human-readable status or failure explanation.
 */
data class PathResult(
    val found: Boolean,
    val fromRoomId: String,
    val toRoomId: String,
    val steps: List<PathStep>,
    val totalSteps: Int,
    val message: String = "",
)

/**
 * Structured Point-of-Interest (POI) metadata and 3D grid placement for a room node on the interactive map.
 */
data class MapRoomPoi(
    val roomId: String,
    val mapNumber: Int,
    val roomNumber: Int,
    val name: String,
    val biome: String,
    val gridX: Int,
    val gridY: Int,
    val gridZ: Int,
    val shopId: Int,
    val isShop: Boolean,
    val isGangShop: Boolean,
    val isBossRoom: Boolean,
    val hasSecretExit: Boolean,
    val hasSpecialCommand: Boolean,
    val hasRoomSpell: Boolean,
    val recommendedZoneLevel: Int,
)

/**
 * Directed edge connecting two rooms on the interactive realm map.
 */
data class MapEdge(
    val fromRoomId: String,
    val toRoomId: String,
    val direction: String,
    val isDoor: Boolean,
    val isHidden: Boolean,
    val isTeleportLink: Boolean,
    val isCrossMap: Boolean,
)

/**
 * Complete node-and-edge graph payload for Local or Global interactive map views.
 */
data class GlobalMapGraph(
    val mapFilter: Int?,
    val totalRooms: Int,
    val totalEdges: Int,
    val rooms: List<MapRoomPoi>,
    val edges: List<MapEdge>,
)

/**
 * Domain service providing room-to-room BFS pathfinding (F-027) and interactive map metadata (F-026).
 */
interface MapPathfindingService {
    /**
     * Computes the shortest path between [fromRoomId] and [toRoomId] across the interconnected world graph,
     * supporting cross-map transitions, teleports, and optionally hidden exits.
     *
     * @param fromRoomId Origin room ID.
     * @param toRoomId Destination room ID.
     * @param allowHidden When `true`, concealed exits from [RoomSecretsService] are traversable.
     * @return [PathResult] containing the ordered steps if reachable.
     */
    fun findPath(fromRoomId: String, toRoomId: String, allowHidden: Boolean = false): PathResult

    /**
     * Builds structured map node POI metadata and directed edges for Local (`mapFilter != null`)
     * or Global (`mapFilter == null`) interactive map views.
     *
     * @param mapFilter Optional map number to restrict the graph to a single zone/map.
     * @param includeHidden When `true`, concealed secret exits are included as hidden edges.
     * @return [GlobalMapGraph] with 3D coordinates, POI flags, and teleport-annotated edges.
     */
    fun buildGlobalMapGraph(mapFilter: Int? = null, includeHidden: Boolean = false): GlobalMapGraph

    /**
     * Returns POI metadata for a single room, or `null` if [roomId] does not exist.
     *
     * @param roomId Room identifier.
     * @return [MapRoomPoi] for the room, or `null`.
     */
    fun getRoomPoi(roomId: String): MapRoomPoi?

    /**
     * Serializes a [PathResult] into its Protobuf [FindPathResponse] representation.
     */
    fun toFindPathResponseProto(result: PathResult): FindPathResponse

    /**
     * Serializes a [GlobalMapGraph] into its Protobuf [GlobalMapResponse] representation.
     */
    fun toGlobalMapResponseProto(graph: GlobalMapGraph): GlobalMapResponse
}

/**
 * Default [MapPathfindingService] backed by [WorldRepository], optional [RoomSecretsService],
 * and optional [ShopRepository].
 */
class DefaultMapPathfindingService(
    private val worldRepository: WorldRepository,
    private val roomSecretsService: RoomSecretsService? = null,
    private val shopRepository: ShopRepository? = null,
) : MapPathfindingService {

    override fun findPath(fromRoomId: String, toRoomId: String, allowHidden: Boolean): PathResult {
        val originId = fromRoomId.trim()
        val targetId = toRoomId.trim()

        if (originId.isEmpty() || targetId.isEmpty()) {
            return PathResult(
                found = false,
                fromRoomId = originId,
                toRoomId = targetId,
                steps = emptyList(),
                totalSteps = 0,
                message = "Both origin and destination room IDs are required.",
            )
        }

        val originRoom = worldRepository.getRoom(originId)
            ?: return PathResult(
                found = false,
                fromRoomId = originId,
                toRoomId = targetId,
                steps = emptyList(),
                totalSteps = 0,
                message = "Origin room '$originId' was not found.",
            )

        if (worldRepository.getRoom(targetId) == null) {
            return PathResult(
                found = false,
                fromRoomId = originId,
                toRoomId = targetId,
                steps = emptyList(),
                totalSteps = 0,
                message = "Destination room '$targetId' was not found.",
            )
        }

        if (originId == targetId) {
            return PathResult(
                found = true,
                fromRoomId = originId,
                toRoomId = targetId,
                steps = emptyList(),
                totalSteps = 0,
                message = "Already at destination room '${originRoom.name}' ($originId).",
            )
        }

        val visited = HashSet<String>()
        val parentByRoom = HashMap<String, ParentLink>()
        val queue = ArrayDeque<RoomData>()

        visited.add(originRoom.id)
        queue.add(originRoom)

        var found = false
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()

            // Traverse standard exits first in deterministic direction order
            for ((dir, exit) in current.exits) {
                if (visited.contains(exit.targetRoomId)) continue
                val nextRoom = worldRepository.getRoom(exit.targetRoomId) ?: continue
                visited.add(nextRoom.id)
                val isCrossMap = current.mapNumber != nextRoom.mapNumber
                val isTeleport = isCrossMap || !isStandardDirection(dir)
                parentByRoom[nextRoom.id] = ParentLink(
                    previousRoomId = current.id,
                    direction = dir,
                    targetRoom = nextRoom,
                    isTeleport = isTeleport,
                    isHidden = false,
                )
                if (nextRoom.id == targetId) {
                    found = true
                    break
                }
                queue.add(nextRoom)
            }
            if (found) break

            // Optionally traverse hidden secret exits when allowHidden is enabled
            if (allowHidden && roomSecretsService != null) {
                val hiddenExits = roomSecretsService.getHiddenExitsForRoom(current.id)
                for (hidden in hiddenExits) {
                    if (visited.contains(hidden.targetRoomId)) continue
                    val nextRoom = worldRepository.getRoom(hidden.targetRoomId) ?: continue
                    visited.add(nextRoom.id)
                    val isCrossMap = current.mapNumber != nextRoom.mapNumber
                    val isTeleport = isCrossMap || !isStandardDirection(hidden.direction)
                    parentByRoom[nextRoom.id] = ParentLink(
                        previousRoomId = current.id,
                        direction = hidden.direction,
                        targetRoom = nextRoom,
                        isTeleport = isTeleport,
                        isHidden = true,
                    )
                    if (nextRoom.id == targetId) {
                        found = true
                        break
                    }
                    queue.add(nextRoom)
                }
                if (found) break
            }
        }

        if (!found) {
            return PathResult(
                found = false,
                fromRoomId = originId,
                toRoomId = targetId,
                steps = emptyList(),
                totalSteps = 0,
                message = "No path found from '$originId' to '$targetId'.",
            )
        }

        // Reconstruct path backwards from target to origin
        val reversedSteps = ArrayList<PathStep>()
        var cursorId = targetId
        while (cursorId != originId) {
            val link = parentByRoom[cursorId] ?: break
            reversedSteps.add(
                PathStep(
                    direction = link.direction,
                    roomId = link.targetRoom.id,
                    roomName = link.targetRoom.name,
                    mapNumber = link.targetRoom.mapNumber,
                    isTeleport = link.isTeleport,
                    isHidden = link.isHidden,
                ),
            )
            cursorId = link.previousRoomId
        }
        reversedSteps.reverse()

        return PathResult(
            found = true,
            fromRoomId = originId,
            toRoomId = targetId,
            steps = reversedSteps,
            totalSteps = reversedSteps.size,
            message = "Found path with ${reversedSteps.size} step(s).",
        )
    }

    override fun buildGlobalMapGraph(mapFilter: Int?, includeHidden: Boolean): GlobalMapGraph {
        val activeFilter = mapFilter?.takeIf { it > 0 }
        val selectedRooms = worldRepository.allRooms()
            .filter { activeFilter == null || it.mapNumber == activeFilter }
            .sortedWith(compareBy<RoomData> { it.mapNumber }.thenBy { it.roomNumber })

        val roomById = selectedRooms.associateBy { it.id }
        val coordsByRoomId = assignGridCoordinates(selectedRooms, roomById)

        val roomPois = selectedRooms.map { room ->
            val coord = coordsByRoomId[room.id] ?: GridCoord(0, 0, 0)
            buildRoomPoi(room, coord)
        }

        val edges = ArrayList<MapEdge>()
        for (room in selectedRooms) {
            val fromCoord = coordsByRoomId[room.id]
            for ((dir, exit) in room.exits) {
                val targetRoom = roomById[exit.targetRoomId] ?: worldRepository.getRoom(exit.targetRoomId)
                val targetMap = targetRoom?.mapNumber ?: exit.targetMapNumber
                val isCrossMap = room.mapNumber != targetMap
                val toCoord = coordsByRoomId[exit.targetRoomId]
                val isTeleport = isTeleportEdge(dir, isCrossMap, fromCoord, toCoord)

                edges.add(
                    MapEdge(
                        fromRoomId = room.id,
                        toRoomId = exit.targetRoomId,
                        direction = dir,
                        isDoor = exit.isDoor,
                        isHidden = false,
                        isTeleportLink = isTeleport,
                        isCrossMap = isCrossMap,
                    ),
                )
            }

            if (includeHidden && roomSecretsService != null) {
                for (hidden in roomSecretsService.getHiddenExitsForRoom(room.id)) {
                    val targetRoom = roomById[hidden.targetRoomId] ?: worldRepository.getRoom(hidden.targetRoomId)
                    val targetMap = targetRoom?.mapNumber ?: hidden.targetMapNumber
                    val isCrossMap = room.mapNumber != targetMap
                    val toCoord = coordsByRoomId[hidden.targetRoomId]
                    val isTeleport = isTeleportEdge(hidden.direction, isCrossMap, fromCoord, toCoord)

                    edges.add(
                        MapEdge(
                            fromRoomId = room.id,
                            toRoomId = hidden.targetRoomId,
                            direction = hidden.direction,
                            isDoor = hidden.unlockKind.equals(UNLOCK_KIND_DOOR, ignoreCase = true),
                            isHidden = true,
                            isTeleportLink = isTeleport,
                            isCrossMap = isCrossMap,
                        ),
                    )
                }
            }
        }

        return GlobalMapGraph(
            mapFilter = activeFilter,
            totalRooms = roomPois.size,
            totalEdges = edges.size,
            rooms = roomPois,
            edges = edges,
        )
    }

    override fun getRoomPoi(roomId: String): MapRoomPoi? {
        val room = worldRepository.getRoom(roomId.trim()) ?: return null
        return buildRoomPoi(room, GridCoord(0, 0, 0))
    }

    override fun toFindPathResponseProto(result: PathResult): FindPathResponse = findPathResponse {
        found = result.found
        fromRoomId = result.fromRoomId
        toRoomId = result.toRoomId
        totalSteps = result.totalSteps
        message = result.message
        steps.addAll(
            result.steps.map { step ->
                pathStepProto {
                    direction = step.direction
                    roomId = step.roomId
                    roomName = step.roomName
                    mapNumber = step.mapNumber
                    isTeleport = step.isTeleport
                    isHidden = step.isHidden
                }
            },
        )
    }

    override fun toGlobalMapResponseProto(graph: GlobalMapGraph): GlobalMapResponse = globalMapResponse {
        mapFilter = graph.mapFilter ?: NO_MAP_FILTER
        totalRooms = graph.totalRooms
        totalEdges = graph.totalEdges
        rooms.addAll(
            graph.rooms.map { poi ->
                mapRoomPoiProto {
                    roomId = poi.roomId
                    mapNumber = poi.mapNumber
                    roomNumber = poi.roomNumber
                    name = poi.name
                    biome = poi.biome
                    gridX = poi.gridX
                    gridY = poi.gridY
                    gridZ = poi.gridZ
                    shopId = poi.shopId
                    isShop = poi.isShop
                    isGangShop = poi.isGangShop
                    isBossRoom = poi.isBossRoom
                    hasSecretExit = poi.hasSecretExit
                    hasSpecialCommand = poi.hasSpecialCommand
                    hasRoomSpell = poi.hasRoomSpell
                    recommendedZoneLevel = poi.recommendedZoneLevel
                }
            },
        )
        edges.addAll(
            graph.edges.map { edge ->
                mapEdgeProto {
                    fromRoomId = edge.fromRoomId
                    toRoomId = edge.toRoomId
                    direction = edge.direction
                    isDoor = edge.isDoor
                    isHidden = edge.isHidden
                    isTeleportLink = edge.isTeleportLink
                    isCrossMap = edge.isCrossMap
                }
            },
        )
    }

    /**
     * Assigns deterministic 3D grid coordinates to every room in [rooms] via per-component BFS
     * along standard same-map cardinal/vertical exits, spacing disconnected components cleanly.
     */
    private fun assignGridCoordinates(
        rooms: List<RoomData>,
        roomById: Map<String, RoomData>,
    ): Map<String, GridCoord> {
        val coords = HashMap<String, GridCoord>(rooms.size)
        val occupied = HashSet<GridCoord>(rooms.size)
        var nextComponentOriginX = 0

        for (seed in rooms) {
            if (coords.containsKey(seed.id)) continue

            val origin = GridCoord(nextComponentOriginX, 0, 0)
            var maxXInComponent = nextComponentOriginX
            val queue = ArrayDeque<Pair<RoomData, GridCoord>>()

            coords[seed.id] = origin
            occupied.add(origin)
            queue.add(seed to origin)

            while (queue.isNotEmpty()) {
                val (current, curCoord) = queue.removeFirst()
                for ((dir, exit) in current.exits) {
                    if (coords.containsKey(exit.targetRoomId)) continue
                    val nextRoom = roomById[exit.targetRoomId] ?: continue
                    // Do not glue cross-map teleports onto adjacent tiles of the same local grid
                    if (nextRoom.mapNumber != current.mapNumber) continue
                    val offset = DIR_OFFSETS[dir.uppercase()] ?: continue
                    val candidate = GridCoord(
                        x = curCoord.x + offset.first,
                        y = curCoord.y + offset.second,
                        z = curCoord.z + offset.third,
                    )
                    if (occupied.contains(candidate)) continue
                    coords[nextRoom.id] = candidate
                    occupied.add(candidate)
                    if (candidate.x > maxXInComponent) {
                        maxXInComponent = candidate.x
                    }
                    queue.add(nextRoom to candidate)
                }
            }

            nextComponentOriginX = maxXInComponent + COMPONENT_SPACING_X
        }

        return coords
    }

    private fun buildRoomPoi(room: RoomData, coord: GridCoord): MapRoomPoi {
        val lowerName = room.name.lowercase()
        val isShop = room.shopId > 0
        val shopDef = if (isShop) shopRepository?.getShop(room.shopId)?.definition else null

        val isGangShop = isShop && (
            (shopDef != null && (
                shopDef.shopTypeId == GANG_SHOP_TYPE_ID ||
                    !shopDef.isLawful ||
                    GANG_SHOP_KEYWORDS.any { shopDef.name.lowercase().contains(it) || shopDef.description.lowercase().contains(it) }
                )) ||
                GANG_SHOP_KEYWORDS.any { lowerName.contains(it) }
            )

        val hiddenExits = roomSecretsService?.getHiddenExitsForRoom(room.id).orEmpty()
        val hasSecretExit = hiddenExits.isNotEmpty()
        val hasSpecialCommand = hiddenExits.any { it.unlockKind.equals(UNLOCK_KIND_BUTTON, ignoreCase = true) } ||
            SPECIAL_COMMAND_KEYWORDS.any { lowerName.contains(it) }
        val hasRoomSpell = ROOM_SPELL_KEYWORDS.any { lowerName.contains(it) } ||
            ROOM_SPELL_BIOMES.contains(room.biome.lowercase())

        val entityLevels = room.entities.map { ent ->
            computeEntityLevel(room.mapNumber, ent.entityId, ent.name.lowercase())
        }
        val isBossRoom = room.entities.any { ent ->
            val entLower = ent.name.lowercase()
            BOSS_OR_ELITE_KEYWORDS.any { entLower.contains(it) }
        } || (entityLevels.maxOrNull() ?: 0) >= BOSS_ROOM_LEVEL_THRESHOLD

        val recommendedLevel = entityLevels.maxOrNull() ?: defaultMapTierLevel(room.mapNumber)

        return MapRoomPoi(
            roomId = room.id,
            mapNumber = room.mapNumber,
            roomNumber = room.roomNumber,
            name = room.name,
            biome = room.biome,
            gridX = coord.x,
            gridY = coord.y,
            gridZ = coord.z,
            shopId = room.shopId,
            isShop = isShop,
            isGangShop = isGangShop,
            isBossRoom = isBossRoom,
            hasSecretExit = hasSecretExit,
            hasSpecialCommand = hasSpecialCommand,
            hasRoomSpell = hasRoomSpell,
            recommendedZoneLevel = recommendedLevel.coerceAtLeast(MIN_ZONE_LEVEL),
        )
    }

    private fun isTeleportEdge(
        direction: String,
        isCrossMap: Boolean,
        fromCoord: GridCoord?,
        toCoord: GridCoord?,
    ): Boolean {
        if (isCrossMap) return true
        if (!isStandardDirection(direction)) return true
        if (fromCoord != null && toCoord != null) {
            val dx = abs(toCoord.x - fromCoord.x)
            val dy = abs(toCoord.y - fromCoord.y)
            val dz = abs(toCoord.z - fromCoord.z)
            if (maxOf(dx, dy, dz) > ADJACENT_GRID_DISTANCE) {
                return true
            }
        }
        return false
    }

    private fun isStandardDirection(direction: String): Boolean =
        DIR_OFFSETS.containsKey(direction.trim().uppercase())

    private fun computeEntityLevel(mapNumber: Int, entityId: Int, lowerName: String): Int {
        val baseTier = when (mapNumber) {
            1 -> 1 + (abs(entityId) % MAP_ONE_TIER_SPREAD)
            2, 3, 9 -> MID_MAP_BASE_LEVEL + (abs(entityId) % MID_MAP_TIER_SPREAD)
            else -> (mapNumber.coerceIn(1, MAP_TIER_CAP) / MAP_TIER_DIVISOR) + OUTER_MAP_BASE_OFFSET +
                (abs(entityId) % MID_MAP_TIER_SPREAD)
        }
        return when {
            BOSS_KEYWORDS.any { lowerName.contains(it) } -> baseTier + BOSS_LEVEL_BONUS
            ELITE_KEYWORDS.any { lowerName.contains(it) } -> baseTier + ELITE_LEVEL_BONUS
            else -> baseTier.coerceAtLeast(MIN_ZONE_LEVEL)
        }
    }

    private fun defaultMapTierLevel(mapNumber: Int): Int = when (mapNumber) {
        1 -> MIN_ZONE_LEVEL
        2, 3, 9 -> MID_MAP_BASE_LEVEL
        else -> (mapNumber.coerceIn(1, MAP_TIER_CAP) / MAP_TIER_DIVISOR) + OUTER_MAP_BASE_OFFSET
    }

    private data class ParentLink(
        val previousRoomId: String,
        val direction: String,
        val targetRoom: RoomData,
        val isTeleport: Boolean,
        val isHidden: Boolean,
    )

    private data class GridCoord(
        val x: Int,
        val y: Int,
        val z: Int,
    )

    companion object {
        private const val NO_MAP_FILTER = 0
        private const val ADJACENT_GRID_DISTANCE = 1
        private const val COMPONENT_SPACING_X = 4
        private const val GANG_SHOP_TYPE_ID = 5
        private const val MIN_ZONE_LEVEL = 1
        private const val BOSS_ROOM_LEVEL_THRESHOLD = 10

        private const val MAP_ONE_TIER_SPREAD = 3
        private const val MID_MAP_BASE_LEVEL = 3
        private const val MID_MAP_TIER_SPREAD = 4
        private const val MAP_TIER_CAP = 15
        private const val MAP_TIER_DIVISOR = 2
        private const val OUTER_MAP_BASE_OFFSET = 2
        private const val BOSS_LEVEL_BONUS = 6
        private const val ELITE_LEVEL_BONUS = 3

        private const val UNLOCK_KIND_BUTTON = "button"
        private const val UNLOCK_KIND_DOOR = "door"

        private val DIR_OFFSETS = mapOf(
            "N" to Triple(0, 0, -1),
            "NE" to Triple(1, 0, -1),
            "E" to Triple(1, 0, 0),
            "SE" to Triple(1, 0, 1),
            "S" to Triple(0, 0, 1),
            "SW" to Triple(-1, 0, 1),
            "W" to Triple(-1, 0, 0),
            "NW" to Triple(-1, 0, -1),
            "U" to Triple(0, 1, 0),
            "D" to Triple(0, -1, 0),
        )

        private val GANG_SHOP_KEYWORDS = listOf("gang", "guild", "syndicate", "black market", "smuggler")
        private val BOSS_KEYWORDS = listOf("dragon", "demon", "lord", "lich", "overlord", "boss", "ancient", "titan")
        private val ELITE_KEYWORDS = listOf("guard", "captain", "troll", "ogre", "chief", "warden", "champion")
        private val BOSS_OR_ELITE_KEYWORDS = BOSS_KEYWORDS + listOf("captain", "chief", "warden", "champion", "king", "queen")
        private val SPECIAL_COMMAND_KEYWORDS = listOf(
            "lever", "button", "altar", "shrine", "fountain", "pedestal", "vault", "portal", "statue", "switch", "mechanism",
        )
        private val ROOM_SPELL_KEYWORDS = listOf(
            "sanctuary", "shrine", "altar", "arcane", "nexus", "ritual", "cursed", "enchanted", "teleport", "temple", "leyline",
        )
        private val ROOM_SPELL_BIOMES = setOf("temple", "arcane", "sanctuary", "astral")
    }
}
