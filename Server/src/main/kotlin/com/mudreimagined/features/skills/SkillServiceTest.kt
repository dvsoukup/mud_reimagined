package com.mudreimagined.features.skills

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PendingCombatAction
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [SkillService] covering class/level/weapon combat ability restrictions,
 * bash stun ticks, stealth vs observer perception rolls, multi-hop BFS track, and
 * search perception checks for hidden exits, traps, and room caches.
 */
class SkillServiceTest {

    companion object {
        private const val ROOM_0 = "1/1382" // Also has a seeded hidden exit in RoomSecretsService
        private const val ROOM_1 = "1/1383"
        private const val ROOM_2 = "1/1384"
        private const val ROOM_3 = "1/1385"
        private const val ROOM_4 = "1/1386"
        private const val SESSION_ID = "skill-sess-1"
        private const val LONGSWORD_ITEM_ID = 2
        private const val DAGGER_ITEM_ID = 4
        private const val POTION_ITEM_ID = 21
        private const val HIDDEN_CACHE_COPPER = 85L
        private const val EASY_DETECT_DC = 40
    }

    private class FakeWorldRepository(
        private val rooms: Map<String, RoomData>,
    ) : WorldRepository {
        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
    }

    private data class SkillFixture(
        val characterService: DefaultCharacterService,
        val monsterService: MonsterService,
        val secretsService: RoomSecretsService,
        val lockpickService: LockpickService,
        val groundRepository: RoomGroundRepository,
        val itemCatalog: InMemoryItemCatalogRepository,
        val skillService: SkillService,
    )

    private fun createFixture(): SkillFixture {
        // Linear 4-hop chain: ROOM_0 -> ROOM_1 -> ROOM_2 -> ROOM_3 -> ROOM_4
        val rooms = mapOf(
            ROOM_0 to RoomData(
                id = ROOM_0, mapNumber = 1, roomNumber = 1382, name = "Gate", biome = "town",
                light = 0, shopId = 0, npcId = 0,
                entities = listOf(RoomEntityData(1, "Watchful Guard", hostile = false, artKey = "guard")),
                exits = mapOf("E" to RoomExitData("E", ROOM_1, 1, isDoor = false)),
            ),
            ROOM_1 to RoomData(
                id = ROOM_1, mapNumber = 1, roomNumber = 1383, name = "Road 1", biome = "road",
                light = 0, shopId = 0, npcId = 0,
                entities = listOf(RoomEntityData(2, "Road Wolf", hostile = true, artKey = "wolf")),
                exits = mapOf(
                    "W" to RoomExitData("W", ROOM_0, 1, isDoor = false),
                    "E" to RoomExitData("E", ROOM_2, 1, isDoor = false),
                ),
            ),
            ROOM_2 to RoomData(
                id = ROOM_2, mapNumber = 1, roomNumber = 1384, name = "Road 2", biome = "road",
                light = 0, shopId = 0, npcId = 0,
                entities = emptyList(),
                exits = mapOf(
                    "W" to RoomExitData("W", ROOM_1, 1, isDoor = false),
                    "E" to RoomExitData("E", ROOM_3, 1, isDoor = false),
                ),
            ),
            ROOM_3 to RoomData(
                id = ROOM_3, mapNumber = 1, roomNumber = 1385, name = "Forest Edge", biome = "forest",
                light = 0, shopId = 0, npcId = 0,
                entities = listOf(RoomEntityData(3, "Darkwood Bear", hostile = true, artKey = "bear")),
                exits = mapOf(
                    "W" to RoomExitData("W", ROOM_2, 1, isDoor = false),
                    "E" to RoomExitData("E", ROOM_4, 1, isDoor = false),
                ),
            ),
            ROOM_4 to RoomData(
                id = ROOM_4, mapNumber = 1, roomNumber = 1386, name = "Deep Woods", biome = "forest",
                light = 0, shopId = 0, npcId = 0,
                entities = listOf(RoomEntityData(4, "Ancient Dragon", hostile = true, artKey = "dragon")),
                exits = mapOf("W" to RoomExitData("W", ROOM_3, 1, isDoor = false)),
            ),
        )
        val bus = InMemoryMessageBus()
        val worldRepo = FakeWorldRepository(rooms)
        val itemCatalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val terminal = TerminalEmitter(bus)
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = itemCatalog,
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)
        val secretsService = RoomSecretsService()
        val lockpickService = LockpickService(itemCatalog, groundRepo, terminal)
        val skillService = SkillService(
            worldRepository = worldRepo,
            monsterService = monsterService,
            roomSecretsService = secretsService,
            lockpickService = lockpickService,
            itemCatalog = itemCatalog,
            groundRepository = groundRepo,
            terminal = terminal,
            messageBus = bus,
        )
        return SkillFixture(charService, monsterService, secretsService, lockpickService, groundRepo, itemCatalog, skillService)
    }

    /**
     * Verifies class, level, and weapon restrictions for backstab, bash, smash, and mystic arts.
     */
    @Test
    fun `validateCombatAbility enforces class, level, and weapon restrictions`() {
        val fixture = createFixture()

        // Warrior (class 1) cannot backstab even with a dagger, and cannot punch/kick
        val warrior = fixture.characterService.createOrReroll(SESSION_ID, "Conan", raceId = 1, classId = 1, lawful = true)
        warrior.equipped["weapon"] = fixture.itemCatalog.createInstance(DAGGER_ITEM_ID)!!
        assertFalse(fixture.skillService.validateCombatAbility(warrior, PendingCombatAction.BACKSTAB).allowed)
        assertTrue(fixture.skillService.validateCombatAbility(warrior, PendingCombatAction.BASH).allowed)
        assertFalse(fixture.skillService.validateCombatAbility(warrior, PendingCombatAction.SMASH).allowed) // Level 1 < 3
        warrior.level = 3
        assertTrue(fixture.skillService.validateCombatAbility(warrior, PendingCombatAction.SMASH).allowed)
        assertFalse(fixture.skillService.validateCombatAbility(warrior, PendingCombatAction.PUNCH).allowed)

        // Thief (class 4) requires a dagger/shortblade to backstab
        val thief = fixture.characterService.createOrReroll(SESSION_ID, "Garrett", raceId = 1, classId = 4, lawful = true)
        thief.equipped["weapon"] = fixture.itemCatalog.createInstance(LONGSWORD_ITEM_ID)!!
        assertFalse(fixture.skillService.validateCombatAbility(thief, PendingCombatAction.BACKSTAB).allowed)
        thief.equipped["weapon"] = fixture.itemCatalog.createInstance(DAGGER_ITEM_ID)!!
        assertTrue(fixture.skillService.validateCombatAbility(thief, PendingCombatAction.BACKSTAB).allowed)

        // Mystic (class 7) must be unarmed and meet level gates for punch/kick/jumpkick
        val mystic = fixture.characterService.createOrReroll(SESSION_ID, "Li", raceId = 1, classId = 7, lawful = true)
        mystic.equipped.remove("weapon")
        assertTrue(fixture.skillService.validateCombatAbility(mystic, PendingCombatAction.PUNCH).allowed)
        assertFalse(fixture.skillService.validateCombatAbility(mystic, PendingCombatAction.KICK).allowed) // Lv 1 < 2
        assertFalse(fixture.skillService.validateCombatAbility(mystic, PendingCombatAction.JUMPKICK).allowed) // Lv 1 < 5
        mystic.level = 5
        assertTrue(fixture.skillService.validateCombatAbility(mystic, PendingCombatAction.JUMPKICK).allowed)
        // Equipping a weapon blocks unarmed martial arts
        mystic.equipped["weapon"] = fixture.itemCatalog.createInstance(DAGGER_ITEM_ID)!!
        assertFalse(fixture.skillService.validateCombatAbility(mystic, PendingCombatAction.PUNCH).allowed)
    }

    /**
     * Verifies bash stun tick rolls apply knockdown ticks on success and zero on resist.
     */
    @Test
    fun `rollBashStunTicks applies stun ticks on successful roll and zero on failed roll`() {
        val fixture = createFixture()
        val warrior = fixture.characterService.createOrReroll(SESSION_ID, "Brutus", raceId = 1, classId = 1, lawful = true)
        val wolf = fixture.monsterService.findMonsterInRoom(ROOM_1, "wolf")!!

        val stunned = fixture.skillService.rollBashStunTicks(
            warrior,
            wolf,
            object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(until: Int): Int = 0
            },
        )
        assertEquals(SkillService.BASH_STUN_TICKS, stunned)

        val resisted = fixture.skillService.rollBashStunTicks(
            warrior,
            wolf,
            object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(until: Int): Int = until - 1
            },
        )
        assertEquals(0, resisted)
    }

    /**
     * Verifies stealth check can be detected by an observing monster in the room,
     * and succeeds when the observer fails its perception roll.
     */
    @Test
    fun `attemptStealth fails when detected by observer and succeeds when evaded`() = runBlocking {
        val fixture = createFixture()
        val thief = fixture.characterService.createOrReroll(SESSION_ID, "Shade", raceId = 2, classId = 4, lawful = true)
        thief.roomId = ROOM_0

        // Roll 0 -> guard detects thief!
        val detected = fixture.skillService.attemptStealth(
            thief,
            isHide = true,
            rng = object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(until: Int): Int = 0
            },
        )
        assertFalse(detected.succeeded)
        assertNotNull(detected.detectedBy)
        assertFalse(thief.isSneaking)

        // Roll 99 -> thief evades guard!
        val hidden = fixture.skillService.attemptStealth(
            thief,
            isHide = true,
            rng = object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(until: Int): Int = until - 1
            },
        )
        assertTrue(hidden.succeeded)
        assertTrue(thief.isSneaking)
    }

    /**
     * Verifies multi-hop BFS track finds monsters up to 4 rooms away for a Ranger
     * and reports accurate first-step direction and hop distances.
     */
    @Test
    fun `trackTargets performs multi-hop BFS reporting direction and hop distance`() = runBlocking {
        val fixture = createFixture()
        val ranger = fixture.characterService.createOrReroll(SESSION_ID, "Strider", raceId = 1, classId = 5, lawful = true)
        ranger.roomId = ROOM_0

        val allTracks = fixture.skillService.trackTargets(ranger, "")
        assertEquals(3, allTracks.size)
        assertEquals("Road Wolf", allTracks[0].monsterName)
        assertEquals(1, allTracks[0].distanceHops)
        assertEquals("E", allTracks[0].firstDirection)

        assertEquals("Darkwood Bear", allTracks[1].monsterName)
        assertEquals(3, allTracks[1].distanceHops)
        assertEquals("E", allTracks[1].firstDirection)

        assertEquals("Ancient Dragon", allTracks[2].monsterName)
        assertEquals(4, allTracks[2].distanceHops)
        assertEquals("E", allTracks[2].firstDirection)

        // Filtered query returns only the matching monster
        val dragonOnly = fixture.skillService.trackTargets(ranger, "dragon")
        assertEquals(1, dragonOnly.size)
        assertEquals(4, dragonOnly.first().distanceHops)
    }

    /**
     * Verifies search perception check reveals hidden exits, armed traps, and hidden room caches.
     */
    @Test
    fun `performSearch reveals hidden exits, traps, and hidden caches on high perception roll`() = runBlocking {
        val fixture = createFixture()
        val ranger = fixture.characterService.createOrReroll(SESSION_ID, "Hawkeye", raceId = 2, classId = 5, lawful = true)
        ranger.roomId = ROOM_0

        fixture.skillService.registerHiddenCache(
            HiddenRoomCache(
                roomId = ROOM_0,
                description = "a loose cobblestone stash",
                detectDc = EASY_DETECT_DC,
                itemIds = listOf(POTION_ITEM_ID),
                copper = HIDDEN_CACHE_COPPER,
            ),
        )

        val result = fixture.skillService.performSearch(
            ranger,
            rng = object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(from: Int, until: Int): Int = until - 1 // Max d100 roll = 100
            },
        )

        assertTrue(result.foundAnything)
        assertEquals(1, result.revealedExits.size)
        assertEquals("D", result.revealedExits.first().direction)
        assertEquals(1, result.revealedTraps.size)
        assertEquals(1, result.revealedCaches.size)
        assertTrue(fixture.secretsService.isRevealed(SESSION_ID, ROOM_0, "D"))
    }
}
