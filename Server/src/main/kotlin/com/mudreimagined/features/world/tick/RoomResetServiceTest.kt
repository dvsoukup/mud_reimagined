package com.mudreimagined.features.world.tick

import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.config.RealmGameplayConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [RoomResetService] covering temporary ground item decay, placed item respawning,
 * door/secret exit resets, and monster respawn timing & caps.
 */
class RoomResetServiceTest {

    companion object {
        private const val ROOM_GATE = "1/1382"
        private const val ROOM_CRYPT = "1/2001"
        private const val SESSION_ID = "reset-sess-1"
        private const val TORCH_TEMPLATE_ID = 20
        private const val POTION_TEMPLATE_ID = 21
        private const val DAGGER_TEMPLATE_ID = 4
        private const val BASE_TIME_MS = 100_000L
    }

    private class FakeWorldRepository : WorldRepository {
        private val rooms = mapOf(
            ROOM_GATE to RoomData(
                id = ROOM_GATE,
                mapNumber = 1,
                roomNumber = 1382,
                name = "Silvermere East Gate",
                biome = "silvermere",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = listOf(
                    RoomEntityData(
                        entityId = 101,
                        name = "Crypt Rat",
                        hostile = true,
                        artKey = "rat",
                        regenTimeSeconds = 30,
                    ),
                ),
                exits = emptyMap(),
            ),
            ROOM_CRYPT to RoomData(
                id = ROOM_CRYPT,
                mapNumber = 1,
                roomNumber = 2001,
                name = "Shallow Crypt",
                biome = "crypt",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = listOf(
                    RoomEntityData(
                        entityId = 102,
                        name = "Crypt Skeleton",
                        hostile = true,
                        artKey = "skeleton",
                        regenTimeSeconds = 60,
                    ),
                ),
                exits = emptyMap(),
            ),
        )

        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
    }

    /**
     * Verifies expired temporary dropped items decay while permanent items and fresh drops are preserved.
     */
    @Test
    fun `ground decay removes expired temporary items and preserves permanent items`() {
        val itemCatalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val secrets = RoomSecretsService()
        val worldRepo = FakeWorldRepository()
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)

        val resetService = RoomResetService(
            groundRepository = groundRepo,
            itemCatalog = itemCatalog,
            roomSecretsService = secrets,
            monsterService = monsterService,
            config = RoomResetConfig(groundItemDecayMs = 60_000L),
        )

        val permanentItem = itemCatalog.createInstance(DAGGER_TEMPLATE_ID)!!.copy(isPermanent = true)
        val oldTempItem = itemCatalog.createInstance(TORCH_TEMPLATE_ID)!!.copy(isPermanent = false)
        val freshTempItem = itemCatalog.createInstance(POTION_TEMPLATE_ID)!!.copy(isPermanent = false)

        groundRepo.addItem(ROOM_CRYPT, permanentItem, nowMs = BASE_TIME_MS)
        groundRepo.addItem(ROOM_CRYPT, oldTempItem, nowMs = BASE_TIME_MS)
        groundRepo.addItem(ROOM_CRYPT, freshTempItem, nowMs = BASE_TIME_MS + 40_000L)

        // At +65s, oldTempItem (age 65s) decays; freshTempItem (age 25s) and permanentItem survive
        val report = resetService.processRoomReset(nowMs = BASE_TIME_MS + 65_000L)
        assertEquals(1, report.decayedItemCount)

        val remaining = groundRepo.get(ROOM_CRYPT)!!.items
        assertEquals(2, remaining.size)
        assertTrue(remaining.any { it.instanceId == permanentItem.instanceId })
        assertTrue(remaining.any { it.instanceId == freshTempItem.instanceId })
        assertFalse(remaining.any { it.instanceId == oldTempItem.instanceId })
    }

    /**
     * Verifies placed room items respawn when missing after their respawn interval and respect maxCount.
     */
    @Test
    fun `placed room items respawn on reset interval without exceeding maxCount`() {
        val itemCatalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val secrets = RoomSecretsService()
        val worldRepo = FakeWorldRepository()
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)

        val resetService = RoomResetService(
            groundRepository = groundRepo,
            itemCatalog = itemCatalog,
            roomSecretsService = secrets,
            monsterService = monsterService,
        )

        resetService.registerPlacedItem(
            PlacedRoomItem(
                roomId = ROOM_CRYPT,
                itemTemplateId = POTION_TEMPLATE_ID,
                maxCount = 1,
                respawnIntervalMs = 30_000L,
            ),
        )

        // Initial reset spawns 1 placed potion
        val first = resetService.processRoomReset(nowMs = BASE_TIME_MS)
        assertEquals(1, first.respawnedPlacedItemCount)
        assertEquals(1, groundRepo.get(ROOM_CRYPT)!!.items.count { it.template.id == POTION_TEMPLATE_ID })

        // Subsequent reset while item is still present does not exceed maxCount
        val second = resetService.processRoomReset(nowMs = BASE_TIME_MS + 60_000L)
        assertEquals(0, second.respawnedPlacedItemCount)

        // Player takes the potion; before interval elapses, no respawn
        groundRepo.takeItem(ROOM_CRYPT, "potion")
        val tooSoon = resetService.processRoomReset(nowMs = BASE_TIME_MS + 10_000L)
        assertEquals(0, tooSoon.respawnedPlacedItemCount)

        // After respawnIntervalMs elapses, potion respawns
        val respawned = resetService.processRoomReset(nowMs = BASE_TIME_MS + 35_000L)
        assertEquals(1, respawned.respawnedPlacedItemCount)
        assertEquals(1, groundRepo.get(ROOM_CRYPT)!!.items.count { it.template.id == POTION_TEMPLATE_ID })
    }

    /**
     * Verifies opened/unlocked doors and revealed secret exits reset after their configured intervals.
     */
    @Test
    fun `doors and revealed secret exits reset after reset intervals`() {
        val itemCatalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val secrets = RoomSecretsService()
        val worldRepo = FakeWorldRepository()
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)

        val resetService = RoomResetService(
            groundRepository = groundRepo,
            itemCatalog = itemCatalog,
            roomSecretsService = secrets,
            monsterService = monsterService,
            config = RoomResetConfig(
                doorResetMs = 20_000L,
                secretExitResetMs = 30_000L,
            ),
        )

        resetService.markDoorOpened(ROOM_GATE, "E", unlocked = true, nowMs = BASE_TIME_MS)
        assertTrue(resetService.isDoorOpen(ROOM_GATE, "E"))
        assertTrue(resetService.isDoorUnlocked(ROOM_GATE, "E"))

        val revealed = secrets.tryReveal(SESSION_ID, ROOM_GATE, "search", nowMs = BASE_TIME_MS)
        assertEquals(1, revealed.size)
        assertTrue(secrets.isRevealed(SESSION_ID, ROOM_GATE, "D"))

        // At +25s: door resets, secret exit still revealed
        val midReport = resetService.processRoomReset(nowMs = BASE_TIME_MS + 25_000L)
        assertEquals(1, midReport.resetDoorCount)
        assertEquals(0, midReport.resetSecretExitCount)
        assertFalse(resetService.isDoorOpen(ROOM_GATE, "E"))
        assertFalse(resetService.isDoorUnlocked(ROOM_GATE, "E"))
        assertTrue(secrets.isRevealed(SESSION_ID, ROOM_GATE, "D"))

        // At +35s: secret exit re-conceals
        val lateReport = resetService.processRoomReset(nowMs = BASE_TIME_MS + 35_000L)
        assertEquals(1, lateReport.resetSecretExitCount)
        assertFalse(secrets.isRevealed(SESSION_ID, ROOM_GATE, "D"))
    }

    /**
     * Verifies monster respawn delay respects regenTimeSeconds, respawnRateMultiplier, and area/room spawn caps.
     */
    @Test
    fun `monster respawn respects regenTimeSeconds, multiplier, and spawn caps`() {
        val itemCatalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val secrets = RoomSecretsService()
        val worldRepo = FakeWorldRepository()
        // 2x respawn speed -> 30s regenTimeSeconds becomes 15_000ms
        val monsterService = MonsterService(
            worldRepository = worldRepo,
            itemCatalog = itemCatalog,
            groundRepository = groundRepo,
            gameplayConfig = RealmGameplayConfig(respawnRateMultiplier = 2.0),
        )

        // Area cap = 1 while ROOM_CRYPT already has 1 alive skeleton -> blocks ROOM_GATE respawn until cap rises
        val cappedReset = RoomResetService(
            groundRepository = groundRepo,
            itemCatalog = itemCatalog,
            roomSecretsService = secrets,
            monsterService = monsterService,
            config = RoomResetConfig(roomSpawnCap = 5, areaSpawnCap = 1),
        )

        val rat = monsterService.getMonstersInRoom(ROOM_GATE).first()
        monsterService.getMonstersInRoom(ROOM_CRYPT) // spawns 1 skeleton in map 1
        monsterService.handleMonsterKilled(rat, nowMs = BASE_TIME_MS)

        // Before 15s delay: no respawn
        val early = cappedReset.processRoomReset(nowMs = BASE_TIME_MS + 10_000L)
        assertTrue(early.respawnedMonsters.isEmpty())

        // After 15s delay: still blocked by areaSpawnCap = 1
        val blockedByAreaCap = cappedReset.processRoomReset(nowMs = BASE_TIME_MS + 16_000L)
        assertTrue(blockedByAreaCap.respawnedMonsters.isEmpty())

        // With higher areaSpawnCap, pending respawn immediately succeeds
        val uncappedReset = RoomResetService(
            groundRepository = groundRepo,
            itemCatalog = itemCatalog,
            roomSecretsService = secrets,
            monsterService = monsterService,
            config = RoomResetConfig(roomSpawnCap = 5, areaSpawnCap = 10),
        )
        val spawned = uncappedReset.processRoomReset(nowMs = BASE_TIME_MS + 16_000L)
        assertEquals(1, spawned.respawnedMonsters.size)
        assertEquals("Crypt Rat", spawned.respawnedMonsters.first().name)
    }
}
