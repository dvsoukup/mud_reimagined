package com.mudreimagined.features.social.who

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.social.gang.DefaultGangService
import com.mudreimagined.features.social.gang.InMemoryGangRepository
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [WhoAndXpRateService] covering Current Map vs Entire Realm `who` listings,
 * gang affiliation display, personal XP-per-hour calculation, and strict privacy enforcement (F-030).
 */
class WhoAndXpRateServiceTest {

    companion object {
        private const val MAP1_ROOM_A = "1/1382"
        private const val MAP1_ROOM_B = "1/1383"
        private const val MAP2_ROOM_A = "2/100"
        private const val START_EPOCH_MS = 1_700_000_000_000L
        private const val HALF_HOUR_MS = 1_800_000L
        private const val HALF_HOUR_SECONDS = 1_800L
        private const val SAMPLE_XP_GAINED = 1_500L
        private const val EXPECTED_XP_PER_HOUR = 3_000L
        private const val RACE_HUMAN_ID = 1
        private const val CLASS_WARRIOR_ID = 1
    }

    private class FakeMultiMapWorldRepository : WorldRepository {
        private val rooms = mapOf(
            MAP1_ROOM_A to RoomData(
                id = MAP1_ROOM_A,
                mapNumber = 1,
                roomNumber = 1382,
                name = "Newhaven Square",
                biome = "town",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = emptyMap(),
            ),
            MAP1_ROOM_B to RoomData(
                id = MAP1_ROOM_B,
                mapNumber = 1,
                roomNumber = 1383,
                name = "Eastern Road",
                biome = "road",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = emptyMap(),
            ),
            MAP2_ROOM_A to RoomData(
                id = MAP2_ROOM_A,
                mapNumber = 2,
                roomNumber = 100,
                name = "Crypt Entrance",
                biome = "dungeon",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = emptyMap(),
            ),
        )

        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
    }

    @Test
    fun `who list splits Current Map vs Entire Realm and includes gang and room metadata`() {
        val bus = InMemoryMessageBus()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val gangService = DefaultGangService(InMemoryGangRepository(), charService)
        val whoService = WhoAndXpRateService(
            characterService = charService,
            worldRepository = FakeMultiMapWorldRepository(),
            gangService = gangService,
            clock = { START_EPOCH_MS },
        )

        val aldric = charService.createOrReroll("w-1", "Aldric", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true).apply {
            level = 5
            roomId = MAP1_ROOM_A
        }
        charService.createOrReroll("w-2", "Lyra", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true).apply {
            level = 3
            roomId = MAP1_ROOM_B
        }
        charService.createOrReroll("w-3", "Bram", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true).apply {
            level = 8
            roomId = MAP2_ROOM_A
        }
        gangService.createGang(aldric.sessionId, "Dawnblade")

        // Entire Realm includes all 3 players sorted by level descending
        val realmWho = whoService.getRealmWhoList()
        assertEquals(listOf("Bram", "Aldric", "Lyra"), realmWho.map { it.name })
        assertEquals("Dawnblade", realmWho.first { it.name == "Aldric" }.gangName)
        assertEquals("Crypt Entrance", realmWho.first { it.name == "Bram" }.roomName)

        // Current Map for Aldric (Map 1) includes only Map 1 players
        val map1Who = whoService.getMapWhoList("w-1")
        assertEquals(listOf("Aldric", "Lyra"), map1Who.map { it.name })

        // Current Map for Bram (Map 2) includes only Map 2 players
        val map2Who = whoService.getMapWhoList("w-3")
        assertEquals(listOf("Bram"), map2Who.map { it.name })
    }

    @Test
    fun `personal XP per hour calculates accurately and rejects cross-player queries`() {
        var nowMs = START_EPOCH_MS
        val bus = InMemoryMessageBus()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val whoService = WhoAndXpRateService(
            characterService = charService,
            worldRepository = FakeMultiMapWorldRepository(),
            clock = { nowMs },
        )

        whoService.recordSessionStart("xp-1", nowMs)
        whoService.recordXpGained("xp-1", 1_000L)
        whoService.recordXpGained("xp-1", 500L)
        whoService.recordXpGained("xp-1", -200L) // non-positive ignored

        // Advance clock by 30 minutes -> 1,500 XP in 0.5 hr = 3,000 XP/hr
        nowMs += HALF_HOUR_MS
        val reportResult = whoService.getPersonalXpPerHour("xp-1")
        assertTrue(reportResult.isSuccess)
        val report = reportResult.getOrThrow()
        assertEquals(HALF_HOUR_SECONDS, report.sessionDurationSeconds)
        assertEquals(SAMPLE_XP_GAINED, report.totalXpGained)
        assertEquals(EXPECTED_XP_PER_HOUR, report.xpPerHour)

        // Attempting to view another player's XP rate is strictly denied
        val unauthorized = whoService.getPersonalXpPerHour(requesterSessionId = "xp-2", targetSessionId = "xp-1")
        assertTrue(unauthorized.isFailure)
        assertIs<SecurityException>(unauthorized.exceptionOrNull())
    }
}
