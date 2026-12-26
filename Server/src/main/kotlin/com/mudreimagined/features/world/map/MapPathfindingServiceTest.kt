package com.mudreimagined.features.world.map

import com.mudreimagined.features.economy.InMemoryShopRepository
import com.mudreimagined.features.economy.ShopDefinition
import com.mudreimagined.features.economy.ShopState
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MapPathfindingServiceTest {

    private class FakeWorldRepository(rooms: List<RoomData>) : WorldRepository {
        private val byId = rooms.associateBy { it.id }

        override fun getRoom(roomId: String): RoomData? = byId[roomId]
        override fun getRoomCount(): Int = byId.size
        override fun getBiomeCounts(): Map<String, Int> = byId.values.groupingBy { it.biome }.eachCount()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> =
            byId.values.filter { it.name.contains(query, ignoreCase = true) }.take(maxResults)
        override fun allRooms(): Collection<RoomData> = byId.values
    }

    private fun buildFixture(): Triple<DefaultMapPathfindingService, RoomSecretsService, List<RoomData>> {
        val rooms = listOf(
            // 1/1382 has a built-in hidden exit D -> 9/1 in RoomSecretsService!
            RoomData(
                id = "1/1382",
                mapNumber = 1,
                roomNumber = 1382,
                name = "Silvermere East Gate",
                biome = "town",
                light = 100,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf(
                    "E" to RoomExitData("E", "1/1383", 1, false),
                    "N" to RoomExitData("N", "1/1384", 1, false),
                ),
            ),
            RoomData(
                id = "1/1383",
                mapNumber = 1,
                roomNumber = 1383,
                name = "Newhaven Weaponry",
                biome = "town",
                light = 100,
                shopId = 1,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf(
                    "W" to RoomExitData("W", "1/1382", 1, false),
                    "E" to RoomExitData("E", "1/1385", 1, false),
                ),
            ),
            RoomData(
                id = "1/1384",
                mapNumber = 1,
                roomNumber = 1384,
                name = "Arcane Shrine of Healing",
                biome = "temple",
                light = 100,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf(
                    "S" to RoomExitData("S", "1/1382", 1, false),
                    "E" to RoomExitData("E", "1/1386", 1, false),
                    // Non-cardinal teleport portal straight to 1/1385
                    "PORTAL" to RoomExitData("PORTAL", "1/1385", 1, false),
                ),
            ),
            RoomData(
                id = "1/1386",
                mapNumber = 1,
                roomNumber = 1386,
                name = "Smuggler's Syndicate Alley",
                biome = "town",
                light = 40,
                shopId = 50,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf(
                    "W" to RoomExitData("W", "1/1384", 1, false),
                    "E" to RoomExitData("E", "1/1387", 1, false),
                ),
            ),
            RoomData(
                id = "1/1387",
                mapNumber = 1,
                roomNumber = 1387,
                name = "Long Detour Passage",
                biome = "town",
                light = 40,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf(
                    "W" to RoomExitData("W", "1/1386", 1, false),
                    "S" to RoomExitData("S", "1/1385", 1, false),
                ),
            ),
            RoomData(
                id = "1/1385",
                mapNumber = 1,
                roomNumber = 1385,
                name = "Town Portal Platform",
                biome = "town",
                light = 100,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf(
                    "W" to RoomExitData("W", "1/1383", 1, false),
                    "N" to RoomExitData("N", "1/1387", 1, false),
                    // Cross-map exit to Map 2
                    "E" to RoomExitData("E", "2/1", 2, true),
                ),
            ),
            RoomData(
                id = "2/1",
                mapNumber = 2,
                roomNumber = 1,
                name = "Dragon's Caldera",
                biome = "dungeon",
                light = 15,
                shopId = 0,
                npcId = 0,
                entities = listOf(
                    RoomEntityData(entityId = 777, name = "ancient obsidian dragon", hostile = true, artKey = "shadow_wolf"),
                ),
                exits = mapOf(
                    "W" to RoomExitData("W", "1/1385", 1, true),
                ),
            ),
            // Reachable ONLY via hidden exit D from 1/1382
            RoomData(
                id = "9/1",
                mapNumber = 9,
                roomNumber = 1,
                name = "Hidden Sewer Vault",
                biome = "dungeon",
                light = 10,
                shopId = 0,
                npcId = 0,
                entities = listOf(
                    RoomEntityData(entityId = 404, name = "sewer rat", hostile = true, artKey = "shadow_wolf"),
                ),
                exits = emptyMap(),
            ),
            // Completely isolated unreachable room
            RoomData(
                id = "99/1",
                mapNumber = 99,
                roomNumber = 1,
                name = "Astral Island",
                biome = "astral",
                light = 100,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = emptyMap(),
            ),
        )

        val shops = InMemoryShopRepository(
            seedShops = InMemoryShopRepository.defaultNewhavenShops() + listOf(
                ShopState(
                    definition = ShopDefinition(
                        id = 50,
                        name = "Shadow Syndicate Black Market",
                        description = "An illicit gang-run fence dealing in contraband.",
                        shopTypeId = 5,
                        isLawful = false,
                    ),
                    stock = linkedMapOf(),
                ),
            ),
        )
        val secrets = RoomSecretsService()
        val service = DefaultMapPathfindingService(
            worldRepository = FakeWorldRepository(rooms),
            roomSecretsService = secrets,
            shopRepository = shops,
        )
        return Triple(service, secrets, rooms)
    }

    @Test
    fun `findPath computes shortest same-map path over longer detours`() {
        val (service, _, _) = buildFixture()

        val result = service.findPath("1/1382", "1/1385")
        assertTrue(result.found)
        assertEquals(2, result.totalSteps)
        assertEquals(listOf("1/1383", "1/1385"), result.steps.map { it.roomId })
        assertEquals(listOf("E", "E"), result.steps.map { it.direction })
        assertTrue(result.steps.none { it.isTeleport || it.isHidden })
    }

    @Test
    fun `findPath handles origin equal to destination with zero steps`() {
        val (service, _, _) = buildFixture()

        val result = service.findPath("1/1382", "1/1382")
        assertTrue(result.found)
        assertEquals(0, result.totalSteps)
        assertTrue(result.steps.isEmpty())
    }

    @Test
    fun `findPath traverses cross-map transitions and flags teleport step`() {
        val (service, _, _) = buildFixture()

        val result = service.findPath("1/1382", "2/1")
        assertTrue(result.found)
        assertEquals(3, result.totalSteps)
        assertEquals("2/1", result.steps.last().roomId)
        assertEquals(2, result.steps.last().mapNumber)
        assertTrue(result.steps.last().isTeleport)
    }

    @Test
    fun `findPath returns not found for unreachable or unknown rooms`() {
        val (service, _, _) = buildFixture()

        val unreachable = service.findPath("1/1382", "99/1")
        assertFalse(unreachable.found)
        assertEquals(0, unreachable.totalSteps)

        val unknownTarget = service.findPath("1/1382", "555/999")
        assertFalse(unknownTarget.found)

        val unknownOrigin = service.findPath("555/999", "1/1382")
        assertFalse(unknownOrigin.found)
    }

    @Test
    fun `findPath respects allowHidden toggle for concealed secret exits`() {
        val (service, _, _) = buildFixture()

        val withoutHidden = service.findPath("1/1382", "9/1", allowHidden = false)
        assertFalse(withoutHidden.found)

        val withHidden = service.findPath("1/1382", "9/1", allowHidden = true)
        assertTrue(withHidden.found)
        assertEquals(1, withHidden.totalSteps)
        assertEquals("D", withHidden.steps.first().direction)
        assertEquals("9/1", withHidden.steps.first().roomId)
        assertTrue(withHidden.steps.first().isHidden)
        assertTrue(withHidden.steps.first().isTeleport) // Crosses from map 1 to map 9
    }

    @Test
    fun `buildGlobalMapGraph detects all POI flags and zone levels`() {
        val (service, _, _) = buildFixture()

        val graph = service.buildGlobalMapGraph(mapFilter = null, includeHidden = true)
        assertEquals(9, graph.totalRooms)
        val byId = graph.rooms.associateBy { it.roomId }

        val weaponry = assertNotNull(byId["1/1383"])
        assertTrue(weaponry.isShop)
        assertFalse(weaponry.isGangShop)

        val gangShop = assertNotNull(byId["1/1386"])
        assertTrue(gangShop.isShop)
        assertTrue(gangShop.isGangShop)

        val bossRoom = assertNotNull(byId["2/1"])
        assertTrue(bossRoom.isBossRoom)
        assertTrue(bossRoom.recommendedZoneLevel >= 9)

        val gate = assertNotNull(byId["1/1382"])
        assertTrue(gate.hasSecretExit)
        assertFalse(gate.isBossRoom)

        val shrine = assertNotNull(byId["1/1384"])
        assertTrue(shrine.hasRoomSpell)
        assertTrue(shrine.hasSpecialCommand)

        val vault = assertNotNull(byId["9/1"])
        assertTrue(vault.hasSpecialCommand)
        assertTrue(vault.recommendedZoneLevel >= 3)
    }

    @Test
    fun `buildGlobalMapGraph marks cross-map and portal edges as dashed teleport links`() {
        val (service, _, _) = buildFixture()

        val graph = service.buildGlobalMapGraph(mapFilter = null, includeHidden = true)

        val normalEdge = graph.edges.first { it.fromRoomId == "1/1382" && it.toRoomId == "1/1383" }
        assertFalse(normalEdge.isTeleportLink)
        assertFalse(normalEdge.isCrossMap)
        assertFalse(normalEdge.isHidden)

        val crossMapEdge = graph.edges.first { it.fromRoomId == "1/1385" && it.toRoomId == "2/1" }
        assertTrue(crossMapEdge.isTeleportLink)
        assertTrue(crossMapEdge.isCrossMap)
        assertTrue(crossMapEdge.isDoor)

        val portalEdge = graph.edges.first { it.fromRoomId == "1/1384" && it.toRoomId == "1/1385" }
        assertTrue(portalEdge.isTeleportLink)
        assertFalse(portalEdge.isCrossMap)

        val hiddenEdge = graph.edges.first { it.fromRoomId == "1/1382" && it.toRoomId == "9/1" }
        assertTrue(hiddenEdge.isHidden)
        assertTrue(hiddenEdge.isTeleportLink)
        assertTrue(hiddenEdge.isCrossMap)
    }

    @Test
    fun `buildGlobalMapGraph supports mapFilter and Protobuf conversion`() {
        val (service, _, _) = buildFixture()

        val map1Only = service.buildGlobalMapGraph(mapFilter = 1, includeHidden = false)
        assertEquals(1, map1Only.mapFilter)
        assertEquals(6, map1Only.totalRooms)
        assertTrue(map1Only.rooms.all { it.mapNumber == 1 })
        assertTrue(map1Only.edges.none { it.isHidden })

        val mapProto = service.toGlobalMapResponseProto(map1Only)
        assertEquals(1, mapProto.mapFilter)
        assertEquals(6, mapProto.totalRooms)
        assertEquals(map1Only.edges.size, mapProto.edgesCount)

        val path = service.findPath("1/1382", "2/1")
        val pathProto = service.toFindPathResponseProto(path)
        assertTrue(pathProto.found)
        assertEquals(3, pathProto.totalSteps)
        assertEquals("2/1", pathProto.stepsList.last().roomId)
    }
}
