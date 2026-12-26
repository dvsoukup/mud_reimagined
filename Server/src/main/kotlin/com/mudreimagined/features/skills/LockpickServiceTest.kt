package com.mudreimagined.features.skills

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [LockpickService] covering locked exits, locked containers with loot,
 * lockpicking success/failure/critical-failure (jam + trap trigger), and trap disarming.
 */
class LockpickServiceTest {

    companion object {
        private const val TEST_ROOM_ID = "1/900"
        private const val SESSION_ID = "lock-sess-1"
        private const val DOOR_DC = 80
        private const val CHEST_DC = 90
        private const val TRAP_DISARM_DC = 85
        private const val TRAP_DAMAGE = 12
        private const val TRAP_POISON = 3
        private const val CHEST_LOOT_COPPER = 250L
        private const val CHEST_LOOT_ITEM_ID = 21
        private const val IMPOSSIBLE_DC = 250
    }

    private data class LockFixture(
        val characterService: DefaultCharacterService,
        val groundRepository: RoomGroundRepository,
        val lockpickService: LockpickService,
    )

    private fun createFixture(): LockFixture {
        val bus = InMemoryMessageBus()
        val itemCatalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = itemCatalog,
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val lockpickService = LockpickService(itemCatalog, groundRepo, TerminalEmitter(bus))
        return LockFixture(charService, groundRepo, lockpickService)
    }

    /**
     * Verifies lockpicking a locked exit unlocks it and updates [LockpickService.isExitLocked].
     */
    @Test
    fun `attemptPickLock unlocks locked exit on successful roll`() = runBlocking {
        val fixture = createFixture()
        val thief = fixture.characterService.createOrReroll(SESSION_ID, "Locke", raceId = 1, classId = 4, lawful = true)
        thief.roomId = TEST_ROOM_ID

        fixture.lockpickService.registerLock(
            LockableObject(
                roomId = TEST_ROOM_ID,
                targetKey = "E",
                displayName = "the iron gate to the east",
                kind = LockTargetKind.EXIT,
                difficultyDc = DOOR_DC,
            ),
        )
        assertTrue(fixture.lockpickService.isExitLocked(TEST_ROOM_ID, "E"))

        val res = fixture.lockpickService.attemptPickLock(
            thief,
            "E",
            rng = object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(from: Int, until: Int): Int = until - 1 // Max roll
            },
        )

        assertEquals(LockpickOutcome.UNLOCKED, res.outcome)
        assertFalse(fixture.lockpickService.isExitLocked(TEST_ROOM_ID, "E"))
    }

    /**
     * Verifies unlocking a container spawns its loot items and copper onto the room ground.
     */
    @Test
    fun `attemptPickLock unlocks container and spawns loot onto room floor`() = runBlocking {
        val fixture = createFixture()
        val thief = fixture.characterService.createOrReroll(SESSION_ID, "Vex", raceId = 1, classId = 4, lawful = true)
        thief.roomId = TEST_ROOM_ID

        fixture.lockpickService.registerLock(
            LockableObject(
                roomId = TEST_ROOM_ID,
                targetKey = "guild strongbox",
                displayName = "a guild strongbox",
                kind = LockTargetKind.CONTAINER,
                difficultyDc = CHEST_DC,
                lootItemIds = listOf(CHEST_LOOT_ITEM_ID),
                lootCopper = CHEST_LOOT_COPPER,
            ),
        )

        val res = fixture.lockpickService.attemptPickLock(
            thief,
            "strongbox",
            rng = object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(from: Int, until: Int): Int = until - 1
            },
        )

        assertEquals(LockpickOutcome.UNLOCKED, res.outcome)
        assertEquals(1, res.unlockedItems.size)
        assertEquals(CHEST_LOOT_COPPER, res.unlockedCopper)
        assertEquals(CHEST_LOOT_COPPER, fixture.groundRepository.takeAllCopper(TEST_ROOM_ID))
        assertNotNull(fixture.groundRepository.takeItem(TEST_ROOM_ID, "potion"))
    }

    /**
     * Verifies critical failure jams the lock and triggers any armed trap, dealing damage and poison.
     */
    @Test
    fun `attemptPickLock critical failure jams lock and triggers armed trap`() = runBlocking {
        val fixture = createFixture()
        val warrior = fixture.characterService.createOrReroll(SESSION_ID, "Clumsy", raceId = 1, classId = 1, lawful = true)
        warrior.roomId = TEST_ROOM_ID
        val hpBefore = warrior.currentHp

        fixture.lockpickService.registerLock(
            LockableObject(
                roomId = TEST_ROOM_ID,
                targetKey = "trapped chest",
                displayName = "a trapped chest",
                kind = LockTargetKind.CONTAINER,
                difficultyDc = IMPOSSIBLE_DC,
                trap = TrapState(
                    trapName = "acid dart trap",
                    detectDc = 50,
                    disarmDc = TRAP_DISARM_DC,
                    damage = TRAP_DAMAGE,
                    poisonAmount = TRAP_POISON,
                ),
            ),
        )

        val res = fixture.lockpickService.attemptPickLock(
            warrior,
            "trapped chest",
            rng = object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(from: Int, until: Int): Int = from // Min roll = 1
            },
        )

        assertEquals(LockpickOutcome.CRITICAL_FAILURE, res.outcome)
        assertTrue(res.trapTriggered)
        assertEquals(TRAP_DAMAGE, res.trapDamage)
        assertEquals(hpBefore - TRAP_DAMAGE, warrior.currentHp)
        assertEquals(TRAP_POISON, warrior.poisonLevel)

        // Subsequent attempt reports JAMMED
        val retry = fixture.lockpickService.attemptPickLock(warrior, "trapped chest", Random(1))
        assertEquals(LockpickOutcome.JAMMED, retry.outcome)
    }

    /**
     * Verifies [LockpickService.attemptDisarmTrap] disarms traps on success and springs them on critical failure.
     */
    @Test
    fun `attemptDisarmTrap disarms on success and springs trap on critical failure`() = runBlocking {
        val fixture = createFixture()
        val thief = fixture.characterService.createOrReroll(SESSION_ID, "Sly", raceId = 1, classId = 4, lawful = true)
        thief.roomId = TEST_ROOM_ID

        fixture.lockpickService.registerLock(
            LockableObject(
                roomId = TEST_ROOM_ID,
                targetKey = "safebox",
                displayName = "a safebox",
                kind = LockTargetKind.CONTAINER,
                difficultyDc = CHEST_DC,
                trap = TrapState("flame glyph", detectDc = 50, disarmDc = TRAP_DISARM_DC, damage = TRAP_DAMAGE),
            ),
        )

        val disarmed = fixture.lockpickService.attemptDisarmTrap(
            thief,
            "safebox",
            rng = object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(from: Int, until: Int): Int = until - 1
            },
        )
        assertEquals(DisarmOutcome.DISARMED, disarmed.outcome)
        assertFalse(disarmed.trapTriggered)

        // Register a high-DC trap and critically fail to spring it
        val hpBefore = thief.currentHp
        fixture.lockpickService.registerLock(
            LockableObject(
                roomId = TEST_ROOM_ID,
                targetKey = "vault",
                displayName = "the vault",
                kind = LockTargetKind.CONTAINER,
                difficultyDc = IMPOSSIBLE_DC,
                trap = TrapState("scythe blade", detectDc = 50, disarmDc = IMPOSSIBLE_DC, damage = TRAP_DAMAGE),
            ),
        )
        val sprung = fixture.lockpickService.attemptDisarmTrap(
            thief,
            "vault",
            rng = object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(from: Int, until: Int): Int = from
            },
        )
        assertEquals(DisarmOutcome.CRITICAL_FAILURE, sprung.outcome)
        assertTrue(sprung.trapTriggered)
        assertEquals(hpBefore - TRAP_DAMAGE, thief.currentHp)
    }
}
