package com.mudreimagined.features.almanac

import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.almanacSearchRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AlmanacServiceTest {

    private class FakeWorldRepository(rooms: List<RoomData>) : WorldRepository {
        private val byId = rooms.associateBy { it.id }

        override fun getRoom(roomId: String): RoomData? = byId[roomId]
        override fun getRoomCount(): Int = byId.size
        override fun getBiomeCounts(): Map<String, Int> = byId.values.groupingBy { it.biome }.eachCount()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> =
            byId.values.filter { it.name.contains(query, ignoreCase = true) }.take(maxResults)
        override fun allRooms(): Collection<RoomData> = byId.values
    }

    private fun createService(): DefaultAlmanacService {
        val rooms = listOf(
            RoomData(
                id = "1/1",
                mapNumber = 1,
                roomNumber = 1,
                name = "Silvermere Town Square",
                biome = "town",
                light = 100,
                shopId = 1,
                npcId = 10,
                entities = listOf(
                    RoomEntityData(entityId = 101, name = "town guard", hostile = false, artKey = "orc_rogue"),
                ),
                exits = mapOf(
                    "E" to RoomExitData("E", "1/2", 1, false),
                ),
            ),
            RoomData(
                id = "1/2",
                mapNumber = 1,
                roomNumber = 2,
                name = "Darkwood Trail",
                biome = "forest",
                light = 50,
                shopId = 0,
                npcId = 0,
                entities = listOf(
                    RoomEntityData(entityId = 201, name = "gray wolf", hostile = true, artKey = "shadow_wolf"),
                    RoomEntityData(entityId = 202, name = "goblin scout", hostile = true, artKey = "orc_rogue"),
                ),
                exits = mapOf(
                    "W" to RoomExitData("W", "1/1", 1, false),
                    "D" to RoomExitData("D", "9/1", 9, false),
                ),
            ),
            RoomData(
                id = "9/1",
                mapNumber = 9,
                roomNumber = 1,
                name = "Obsidian Dragon Lair",
                biome = "dungeon",
                light = 10,
                shopId = 0,
                npcId = 0,
                entities = listOf(
                    RoomEntityData(entityId = 901, name = "ancient red dragon", hostile = true, artKey = "shadow_wolf"),
                    RoomEntityData(entityId = 201, name = "gray wolf", hostile = true, artKey = "shadow_wolf"),
                ),
                exits = mapOf(
                    "U" to RoomExitData("U", "1/2", 1, false),
                ),
            ),
            RoomData(
                id = "2/10",
                mapNumber = 2,
                roomNumber = 10,
                name = "Moonlit Crypt",
                biome = "graveyard",
                light = 20,
                shopId = 0,
                npcId = 0,
                entities = listOf(
                    RoomEntityData(entityId = 301, name = "skeletal warrior", hostile = true, artKey = "orc_rogue"),
                ),
                exits = emptyMap(),
            ),
        )
        return DefaultAlmanacService(
            itemCatalog = InMemoryItemCatalogRepository(),
            worldRepository = FakeWorldRepository(rooms),
            spellCatalog = InMemorySpellCatalogRepository(),
            dataSourceProvider = null,
        )
    }

    @Test
    fun `searchItems supports substring and fuzzy search with type filter`() {
        val service = createService()

        val substringPage = service.searchItems(
            AlmanacQuery(
                category = AlmanacCategory.ITEMS,
                query = "sword",
                filterType = "Weapon",
            ),
        )
        assertTrue(substringPage.totalItems >= 3)
        assertTrue(substringPage.items.all { it.itemType == "Weapon" && it.name.contains("sword", ignoreCase = true) })

        // Multi-word token match on item name only (never matches descriptions)
        val multiTokenPage = service.searchItems(
            AlmanacQuery(
                category = AlmanacCategory.ITEMS,
                query = "iron sword",
            ),
        )
        assertTrue(multiTokenPage.items.any { it.name.equals("iron longsword", ignoreCase = true) })
        assertTrue(multiTokenPage.items.all { it.name.contains("iron", ignoreCase = true) && it.name.contains("sword", ignoreCase = true) })
    }

    @Test
    fun `searchItems sorts by VALUE, WEIGHT, DAMAGE, and AC in ASC and DESC order`() {
        val service = createService()

        val byValueDesc = service.searchItems(
            AlmanacQuery(
                category = AlmanacCategory.ITEMS,
                sortBy = AlmanacSortField.VALUE,
                sortDir = SortDirection.DESC,
                pageSize = 50,
            ),
        )
        assertTrue(byValueDesc.items.zipWithNext().all { (a, b) -> a.priceCopper >= b.priceCopper })

        val byWeightAsc = service.searchItems(
            AlmanacQuery(
                category = AlmanacCategory.ITEMS,
                sortBy = AlmanacSortField.WEIGHT,
                sortDir = SortDirection.ASC,
                pageSize = 50,
            ),
        )
        assertTrue(byWeightAsc.items.zipWithNext().all { (a, b) -> a.weight <= b.weight })

        val byDamageDesc = service.searchItems(
            AlmanacQuery(
                category = AlmanacCategory.ITEMS,
                sortBy = AlmanacSortField.DAMAGE,
                sortDir = SortDirection.DESC,
                pageSize = 50,
            ),
        )
        assertTrue(byDamageDesc.items.zipWithNext().all { (a, b) -> a.maxDamage >= b.maxDamage })
        assertEquals("battle axe", byDamageDesc.items.first().name)

        val byAcDesc = service.searchItems(
            AlmanacQuery(
                category = AlmanacCategory.ITEMS,
                sortBy = AlmanacSortField.AC,
                sortDir = SortDirection.DESC,
                pageSize = 50,
            ),
        )
        assertTrue(byAcDesc.items.zipWithNext().all { (a, b) -> a.armorClass >= b.armorClass })
        assertEquals("chainmail hauberk", byAcDesc.items.first().name)
    }

    @Test
    fun `searchItems paginates accurately and handles out-of-range pages`() {
        val service = createService()
        val full = service.searchItems(AlmanacQuery(category = AlmanacCategory.ITEMS, pageSize = 100))

        val page1 = service.searchItems(AlmanacQuery(category = AlmanacCategory.ITEMS, page = 1, pageSize = 5))
        val page2 = service.searchItems(AlmanacQuery(category = AlmanacCategory.ITEMS, page = 2, pageSize = 5))
        val outOfRange = service.searchItems(AlmanacQuery(category = AlmanacCategory.ITEMS, page = 999, pageSize = 5))

        assertEquals(full.totalItems, page1.totalItems)
        assertEquals(5, page1.items.size)
        assertEquals(5, page2.items.size)
        assertTrue(page1.items.map { it.id }.intersect(page2.items.map { it.id }.toSet()).isEmpty())
        assertTrue(outOfRange.items.isEmpty())
        assertEquals(page1.totalPages, outOfRange.totalPages)
    }

    @Test
    fun `searchRooms filters by biome, level bounds, and sorts by MAP_NUMBER`() {
        val service = createService()

        val dungeonRooms = service.searchRooms(
            AlmanacQuery(
                category = AlmanacCategory.ROOMS,
                filterType = "dungeon",
            ),
        )
        assertEquals(1, dungeonRooms.totalItems)
        assertEquals("9/1", dungeonRooms.items.first().roomId)

        val sortedByMapDesc = service.searchRooms(
            AlmanacQuery(
                category = AlmanacCategory.ROOMS,
                sortBy = AlmanacSortField.MAP_NUMBER,
                sortDir = SortDirection.DESC,
            ),
        )
        assertEquals(listOf(9, 2, 1, 1), sortedByMapDesc.items.map { it.mapNumber })

        val highLevelRooms = service.searchRooms(
            AlmanacQuery(
                category = AlmanacCategory.ROOMS,
                minLevel = 8,
            ),
        )
        assertEquals(1, highLevelRooms.totalItems)
        assertEquals("Obsidian Dragon Lair", highLevelRooms.items.first().name)
    }

    @Test
    fun `searchMonsters deduplicates spawns, counts rooms, filters bosses and sorts by LEVEL`() {
        val service = createService()

        val allMobs = service.searchMonsters(
            AlmanacQuery(
                category = AlmanacCategory.MONSTERS,
                sortBy = AlmanacSortField.LEVEL,
                sortDir = SortDirection.DESC,
            ),
        )
        assertEquals(5, allMobs.totalItems)
        assertEquals("ancient red dragon", allMobs.items.first().name)
        assertTrue(allMobs.items.first().isBoss)

        val wolf = allMobs.items.first { it.name == "gray wolf" }
        assertEquals(2, wolf.spawnRoomCount)

        val bossOnly = service.searchMonsters(
            AlmanacQuery(
                category = AlmanacCategory.MONSTERS,
                filterType = "boss",
            ),
        )
        assertEquals(1, bossOnly.totalItems)
        assertEquals("ancient red dragon", bossOnly.items.first().name)

        val peacefulOnly = service.searchMonsters(
            AlmanacQuery(
                category = AlmanacCategory.MONSTERS,
                filterType = "peaceful",
            ),
        )
        assertEquals(1, peacefulOnly.totalItems)
        assertEquals("town guard", peacefulOnly.items.first().name)
    }

    @Test
    fun `searchSpells filters by school and level and sorts by MANA_COST`() {
        val service = createService()

        val mageSpells = service.searchSpells(
            AlmanacQuery(
                category = AlmanacCategory.SPELLS,
                filterType = "Mage",
                minLevel = 3,
                maxLevel = 6,
                sortBy = AlmanacSortField.MANA_COST,
                sortDir = SortDirection.DESC,
            ),
        )
        assertTrue(mageSpells.totalItems >= 4)
        assertTrue(mageSpells.items.all { it.school == "Mage" && it.minLevel in 3..6 })
        assertTrue(mageSpells.items.zipWithNext().all { (a, b) -> a.manaCost >= b.manaCost })
        assertEquals("Hail Storm", mageSpells.items.first().name)

        // Short name search
        val byShortName = service.searchSpells(
            AlmanacQuery(
                category = AlmanacCategory.SPELLS,
                query = "fbal",
            ),
        )
        assertTrue(byShortName.items.any { it.name == "Fireball" })
    }

    @Test
    fun `searchProto maps all 4 categories into AlmanacSearchResponse`() {
        val service = createService()

        for (cat in listOf("ITEMS", "ROOMS", "MONSTERS", "SPELLS")) {
            val response = service.searchProto(
                almanacSearchRequest {
                    category = cat
                    page = 1
                    pageSize = 3
                    sortBy = "NAME"
                    sortDir = "ASC"
                },
            )
            assertEquals(cat, response.category)
            assertEquals(1, response.page)
            assertEquals(3, response.pageSize)
            assertTrue(response.totalItems > 0)
            assertTrue(response.entriesList.isNotEmpty())
            assertTrue(response.entriesList.all { it.category == cat })
        }
    }
}
