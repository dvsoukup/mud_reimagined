package com.mudreimagined.features.monsters

import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.WorldRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [MobType], [MonsterInstance], and [MonsterService] using an in-memory
 * fake [WorldRepository] so room spawning, loot drops, respawns, poison, and regen are
 * tested without loading the full world TSV.
 */
class MonsterServiceTest {

    companion object {
        private const val TEST_ROOM_ID = "1/500"
        private const val TEST_MAP_NUMBER = 1
        private const val TEST_ROOM_NUMBER = 500
        private const val GOBLIN_ENTITY_ID = 10
        private const val GUARD_ENTITY_ID = 20
        private const val TORCH_ITEM_ID = 20
        private const val SAMPLE_CARRIED_COPPER = 75L
        private const val SAMPLE_POISON_LEVEL = 3
        private const val INITIAL_KNOCKDOWN_TICKS = 2
        private const val FUTURE_RESPAWN_OFFSET_MS = MonsterService.DEFAULT_RESPAWN_DELAY_MS + 1_000L
    }

    /**
     * Minimal fake [WorldRepository] returning only test rooms.
     */
    private class FakeWorldRepository(
        private val rooms: Map<String, RoomData>,
    ) : WorldRepository {
        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
    }

    /**
     * Builds a test room with one hostile goblin and one town guard.
     */
    private fun createTestRoom(): RoomData = RoomData(
        id = TEST_ROOM_ID,
        mapNumber = TEST_MAP_NUMBER,
        roomNumber = TEST_ROOM_NUMBER,
        name = "Test Courtyard",
        biome = "town",
        light = 0,
        shopId = 0,
        npcId = 0,
        entities = listOf(
            RoomEntityData(GOBLIN_ENTITY_ID, "Goblin Raider", hostile = true, artKey = "goblin"),
            RoomEntityData(GUARD_ENTITY_ID, "Silvermere Guard", hostile = false, artKey = "guard"),
        ),
        exits = emptyMap(),
    )

    /**
     * Verifies [MobType.infer] classifies representative creature names and graveyard biome fallback.
     */
    @Test
    fun `MobType infer classifies creature names and graveyard biome`() {
        assertEquals(MobType.SPIRIT, MobType.infer("Wailing Banshee", "cave"))
        assertEquals(MobType.UNDEAD, MobType.infer("Risen Skeleton", "cave"))
        assertEquals(MobType.CONSTRUCT, MobType.infer("Iron Golem", "town"))
        assertEquals(MobType.ELEMENTAL, MobType.infer("Acid Slime", "sewer"))
        assertEquals(MobType.DEMON, MobType.infer("Abyssal Imp", "volcanic"))
        assertEquals(MobType.INSECTOID, MobType.infer("Giant Spider", "darkwood"))
        assertEquals(MobType.BEAST, MobType.infer("Timber Wolf", "darkwood"))
        assertEquals(MobType.UNDEAD, MobType.infer("Restless Graveyard Stalker", "graveyard"))
        assertEquals(MobType.HUMANOID, MobType.infer("Town Guard", "graveyard"))
    }

    /**
     * Verifies [MonsterService] lazily spawns room entities, finds them by query,
     * drops loot on kill, and respawns them once the respawn timer elapses.
     */
    @Test
    fun `MonsterService spawns monsters, drops loot on kill, and respawns when due`() {
        val worldRepo = FakeWorldRepository(mapOf(TEST_ROOM_ID to createTestRoom()))
        val itemCatalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val service = MonsterService(worldRepo, itemCatalog, groundRepo)

        val spawned = service.getMonstersInRoom(TEST_ROOM_ID)
        assertEquals(2, spawned.size)

        val goblin = service.findMonsterInRoom(TEST_ROOM_ID, "goblin")
        assertNotNull(goblin)
        assertEquals(goblin.instanceId, service.findMonsterById(TEST_ROOM_ID, goblin.instanceId)?.instanceId)

        // Blank query prioritizes hostile monsters
        assertEquals(goblin.instanceId, service.findMonsterInRoom(TEST_ROOM_ID, "")?.instanceId)

        // Attach deterministic loot and verify handleMonsterKilled drops it onto the room floor
        goblin.carriedItems.clear()
        goblin.carriedItems.add(itemCatalog.createInstance(TORCH_ITEM_ID)!!)
        goblin.carriedCopper = SAMPLE_CARRIED_COPPER

        val (droppedItems, droppedCopper) = service.handleMonsterKilled(goblin)
        assertEquals(1, droppedItems.size)
        assertEquals(SAMPLE_CARRIED_COPPER, droppedCopper)
        assertEquals(SAMPLE_CARRIED_COPPER, groundRepo.takeAllCopper(TEST_ROOM_ID))
        assertNotNull(groundRepo.takeItem(TEST_ROOM_ID, "torch"))

        // Respawn should not happen immediately, but should occur once delay passes
        assertTrue(service.processRespawns(System.currentTimeMillis()).isEmpty())
        val respawned = service.processRespawns(System.currentTimeMillis() + FUTURE_RESPAWN_OFFSET_MS)
        assertEquals(1, respawned.size)
        assertEquals("Goblin Raider", respawned.first().name)
    }

    /**
     * Verifies [MonsterService.processSlowTickRegenAndPoison] and [MonsterService.tickKnockdowns]
     * update HP, poison decay, and knockdown timers properly.
     */
    @Test
    fun `slow tick handles poison damage and regeneration and tickKnockdowns decrements timer`() {
        val worldRepo = FakeWorldRepository(mapOf(TEST_ROOM_ID to createTestRoom()))
        val itemCatalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val service = MonsterService(worldRepo, itemCatalog, groundRepo)

        val goblin = service.findMonsterInRoom(TEST_ROOM_ID, "goblin")!!
        val initialHp = goblin.currentHp
        goblin.poisonLevel = SAMPLE_POISON_LEVEL
        goblin.smashKnockdownTicks = INITIAL_KNOCKDOWN_TICKS

        service.tickKnockdowns()
        assertEquals(INITIAL_KNOCKDOWN_TICKS - 1, goblin.smashKnockdownTicks)

        // Poison tick damages HP and decrements poisonLevel
        service.processSlowTickRegenAndPoison()
        assertEquals(initialHp - SAMPLE_POISON_LEVEL, goblin.currentHp)
        assertEquals(SAMPLE_POISON_LEVEL - 1, goblin.poisonLevel)

        // Clearing poison allows natural regeneration on the next slow tick
        goblin.poisonLevel = 0
        val damagedHp = goblin.currentHp
        service.processSlowTickRegenAndPoison()
        assertTrue(goblin.currentHp > damagedHp)
    }
}
