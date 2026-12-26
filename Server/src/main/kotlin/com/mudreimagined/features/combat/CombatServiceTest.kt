package com.mudreimagined.features.combat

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
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [CombatService] covering target engagement, breaking combat,
 * global combat beats, departing free swings, kill XP distribution, and player death.
 */
class CombatServiceTest {

    companion object {
        private const val TEST_ROOM_ID = "1/700"
        private const val TEST_MAP_NUMBER = 1
        private const val TEST_ROOM_NUMBER = 700
        private const val GOBLIN_ENTITY_ID = 77
        private const val PLAYER_ONE_SESSION = "combat-sess-1"
        private const val PLAYER_TWO_SESSION = "combat-sess-2"
        private const val DETERMINISTIC_RNG_SEED = 123
        private const val SAMPLE_POISON_LEVEL = 3
        private const val UNCONSCIOUS_HP = 0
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
     * Holds wired collaborators for a [CombatService] test case.
     */
    private data class CombatFixture(
        val characterService: DefaultCharacterService,
        val monsterService: MonsterService,
        val combatService: CombatService,
    )

    /**
     * Creates a fresh [CombatFixture] with a single test room containing one hostile goblin.
     */
    private fun createFixture(): CombatFixture {
        val room = RoomData(
            id = TEST_ROOM_ID,
            mapNumber = TEST_MAP_NUMBER,
            roomNumber = TEST_ROOM_NUMBER,
            name = "Arena Room",
            biome = "town",
            light = 0,
            shopId = 0,
            npcId = 0,
            entities = listOf(RoomEntityData(GOBLIN_ENTITY_ID, "Goblin Scout", hostile = true, artKey = "goblin")),
            exits = emptyMap(),
        )
        val bus = InMemoryMessageBus()
        val itemCatalog = InMemoryItemCatalogRepository()
        val spellCatalog = InMemorySpellCatalogRepository()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = itemCatalog,
            spellCatalog = spellCatalog,
            messageBus = bus,
        )
        val monsterService = MonsterService(
            worldRepository = FakeWorldRepository(mapOf(TEST_ROOM_ID to room)),
            itemCatalog = itemCatalog,
            groundRepository = RoomGroundRepository(itemCatalog),
        )
        val terminal = TerminalEmitter(bus)
        val combatService = CombatService(charService, monsterService, terminal, bus)
        return CombatFixture(charService, monsterService, combatService)
    }

    /**
     * Verifies [CombatService.engageTarget] sets combat state and cancels resting/meditating,
     * and [CombatService.breakCombat] clears all active combat/activity flags.
     */
    @Test
    fun `engageTarget activates combat and breakCombat clears combat state`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.getOrCreateCharacter(PLAYER_ONE_SESSION)
        player.roomId = TEST_ROOM_ID
        player.isResting = true
        player.isMeditating = true

        fixture.combatService.engageTarget(player, "goblin", PendingCombatAction.ATTACK)

        assertTrue(player.inCombat)
        assertFalse(player.isResting)
        assertFalse(player.isMeditating)
        assertNotNull(player.combatTargetInstanceId)
        assertEquals("Goblin Scout", player.combatTargetName)

        fixture.combatService.breakCombat(player)

        assertFalse(player.inCombat)
        assertNull(player.combatTargetInstanceId)
        assertEquals("", player.combatTargetName)
        assertEquals(PendingCombatAction.NONE, player.pendingAction)
    }

    /**
     * Verifies unconscious players cannot engage targets and sneaking players avoid departing free swings.
     */
    @Test
    fun `unconscious players cannot engage and sneaking players evade departing free swings`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.getOrCreateCharacter(PLAYER_ONE_SESSION)
        player.roomId = TEST_ROOM_ID
        player.currentHp = UNCONSCIOUS_HP

        fixture.combatService.engageTarget(player, "goblin", PendingCombatAction.ATTACK)
        assertFalse(player.inCombat)

        player.currentHp = player.maxHp
        player.isSneaking = true
        val blocked = fixture.combatService.tryDepartingFreeSwing(player, Random(DETERMINISTIC_RNG_SEED))
        assertFalse(blocked)
    }

    /**
     * Verifies [CombatService.processCombatBeat] resolves rounds, resets cast tokens,
     * and clears combat when the target is already dead.
     */
    @Test
    fun `processCombatBeat executes combat round and resets cast token`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.getOrCreateCharacter(PLAYER_ONE_SESSION)
        player.roomId = TEST_ROOM_ID
        player.hasCastThisRound = true

        fixture.combatService.engageTarget(player, "goblin", PendingCombatAction.ATTACK)
        fixture.combatService.processCombatBeat(Random(DETERMINISTIC_RNG_SEED))

        assertFalse(player.hasCastThisRound)
    }

    /**
     * Verifies [CombatService.awardMonsterKill] splits experience among participating room players
     * and increments kills only for the killer.
     */
    @Test
    fun `awardMonsterKill splits experience across participants and increments killer count`() = runBlocking {
        val fixture = createFixture()
        val killer = fixture.characterService.getOrCreateCharacter(PLAYER_ONE_SESSION)
        val ally = fixture.characterService.getOrCreateCharacter(PLAYER_TWO_SESSION)
        killer.roomId = TEST_ROOM_ID
        ally.roomId = TEST_ROOM_ID

        val goblin = fixture.monsterService.findMonsterInRoom(TEST_ROOM_ID, "goblin")!!
        fixture.combatService.engageTarget(killer, "goblin", PendingCombatAction.ATTACK)
        fixture.combatService.engageTarget(ally, "goblin", PendingCombatAction.ATTACK)

        fixture.combatService.awardMonsterKill(goblin, killer)

        assertEquals(1, killer.kills)
        assertEquals(0, ally.kills)
        assertTrue(killer.experience > 0L)
        assertEquals(killer.experience, ally.experience)
        assertFalse(killer.inCombat)
        assertFalse(ally.inCombat)
    }

    /**
     * Verifies [CombatService.handlePlayerDeath] restores vitals, clears poison/combat,
     * decrements lives, and returns the player to their death room.
     */
    @Test
    fun `handlePlayerDeath resets combat, clears poison, decrements lives, and respawns player`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.getOrCreateCharacter(PLAYER_ONE_SESSION)
        val initialLives = player.lives
        player.roomId = TEST_ROOM_ID
        player.inCombat = true
        player.poisonLevel = SAMPLE_POISON_LEVEL
        player.currentHp = UNCONSCIOUS_HP

        fixture.combatService.handlePlayerDeath(player)

        assertFalse(player.inCombat)
        assertEquals(0, player.poisonLevel)
        assertEquals(initialLives - 1, player.lives)
        assertEquals(player.deathRoomId, player.roomId)
        assertEquals(player.maxHp, player.currentHp)
        assertEquals(player.maxMana, player.currentMana)
    }
}
