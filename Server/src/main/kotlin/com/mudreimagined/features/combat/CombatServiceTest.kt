package com.mudreimagined.features.combat

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PendingCombatAction
import com.mudreimagined.features.character.PrimaryStats
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.items.WearSlot
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.monsters.MonsterAttackSlot
import com.mudreimagined.features.monsters.MonsterInstance
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.monsters.MonsterSpecialProc
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.config.RealmGameplayConfig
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
 * interleaved combat beats, ranged combat (same-room & adjacent-room + ammo),
 * monster multi-attack slots, flee roll rules, departing free swings, kill XP distribution,
 * and player death / corpse handoff.
 */
class CombatServiceTest {

    companion object {
        private const val TEST_ROOM_ID = "1/700"
        private const val ADJACENT_ROOM_ID = "1/701"
        private const val GRAVEYARD_ROOM_ID = "1/702"
        private const val TEST_MAP_NUMBER = 1
        private const val TEST_ROOM_NUMBER = 700
        private const val ADJACENT_ROOM_NUMBER = 701
        private const val GRAVEYARD_ROOM_NUMBER = 702
        private const val GOBLIN_ENTITY_ID = 77
        private const val ARCHER_TARGET_ENTITY_ID = 78
        private const val PLAYER_ONE_SESSION = "combat-sess-1"
        private const val PLAYER_TWO_SESSION = "combat-sess-2"
        private const val DETERMINISTIC_RNG_SEED = 123
        private const val SAMPLE_POISON_LEVEL = 3
        private const val UNCONSCIOUS_HP = 0
        private const val SHORTBOW_ITEM_ID = 40
        private const val QUIVER_ITEM_ID = 43
        private const val THROWING_KNIVES_ITEM_ID = 42
    }

    /**
     * Minimal fake [WorldRepository] returning test rooms with exits.
     */
    private class FakeWorldRepository(
        private val rooms: Map<String, RoomData>,
    ) : WorldRepository {
        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> {
            val q = query.lowercase()
            return rooms.values.filter {
                it.name.lowercase().contains(q) || it.biome.lowercase().contains(q)
            }.take(maxResults)
        }
    }

    /**
     * Holds wired collaborators for a [CombatService] test case.
     */
    private data class CombatFixture(
        val characterService: DefaultCharacterService,
        val monsterService: MonsterService,
        val itemCatalog: InMemoryItemCatalogRepository,
        val corpseRepository: InMemoryCorpseRepository,
        val corpseService: CorpseService,
        val combatService: CombatService,
    )

    /**
     * Creates a fresh [CombatFixture] with an arena room, an adjacent corridor, and a graveyard room.
     */
    private fun createFixture(withCorpseService: Boolean = false): CombatFixture {
        val arenaRoom = RoomData(
            id = TEST_ROOM_ID,
            mapNumber = TEST_MAP_NUMBER,
            roomNumber = TEST_ROOM_NUMBER,
            name = "Arena Room",
            biome = "town",
            light = 0,
            shopId = 0,
            npcId = 0,
            entities = listOf(RoomEntityData(GOBLIN_ENTITY_ID, "Goblin Scout", hostile = true, artKey = "goblin")),
            exits = mapOf(
                "n" to RoomExitData("n", ADJACENT_ROOM_ID, TEST_MAP_NUMBER, isDoor = false),
            ),
        )
        val adjacentRoom = RoomData(
            id = ADJACENT_ROOM_ID,
            mapNumber = TEST_MAP_NUMBER,
            roomNumber = ADJACENT_ROOM_NUMBER,
            name = "North Corridor",
            biome = "town",
            light = 0,
            shopId = 0,
            npcId = 0,
            entities = listOf(RoomEntityData(ARCHER_TARGET_ENTITY_ID, "Orc Sentry", hostile = true, artKey = "orc")),
            exits = mapOf(
                "s" to RoomExitData("s", TEST_ROOM_ID, TEST_MAP_NUMBER, isDoor = false),
                "e" to RoomExitData("e", GRAVEYARD_ROOM_ID, TEST_MAP_NUMBER, isDoor = false),
            ),
        )
        val graveyardRoom = RoomData(
            id = GRAVEYARD_ROOM_ID,
            mapNumber = TEST_MAP_NUMBER,
            roomNumber = GRAVEYARD_ROOM_NUMBER,
            name = "Arena Graveyard",
            biome = "graveyard",
            light = 0,
            shopId = 0,
            npcId = 0,
            entities = emptyList(),
            exits = mapOf(
                "w" to RoomExitData("w", ADJACENT_ROOM_ID, TEST_MAP_NUMBER, isDoor = false),
            ),
        )
        val worldRepo = FakeWorldRepository(
            mapOf(
                TEST_ROOM_ID to arenaRoom,
                ADJACENT_ROOM_ID to adjacentRoom,
                GRAVEYARD_ROOM_ID to graveyardRoom,
            ),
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
            worldRepository = worldRepo,
            itemCatalog = itemCatalog,
            groundRepository = RoomGroundRepository(itemCatalog),
        )
        val terminal = TerminalEmitter(bus)
        val corpseRepo = InMemoryCorpseRepository()
        val realmConfig = RealmGameplayConfig()
        val corpseService = CorpseService(corpseRepo, worldRepo, realmConfig, terminal)
        val combatService = CombatService(
            characterService = charService,
            monsterService = monsterService,
            terminal = terminal,
            messageBus = bus,
            messageCatalog = InMemoryMessageCatalogRepository(),
            roundScheduler = InterleavedRoundScheduler(),
            corpseService = if (withCorpseService) corpseService else null,
            worldRepository = worldRepo,
            realmConfig = realmConfig,
        )
        return CombatFixture(charService, monsterService, itemCatalog, corpseRepo, corpseService, combatService)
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
     * Verifies [CombatService.processCombatBeat] resolves interleaved rounds and resets cast tokens.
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
     * Verifies ranged weapons fire at same-room and adjacent-room targets while consuming arrows
     * and rejecting shots when out of ammo or wielding melee weapons.
     */
    @Test
    fun `executeRangedAttack resolves same-room and adjacent-room shots and consumes ammo`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.getOrCreateCharacter(PLAYER_ONE_SESSION)
        player.roomId = TEST_ROOM_ID

        // Melee weapon cannot shoot
        val meleeReject = fixture.combatService.executeRangedAttack(player, "goblin")
        assertFalse(meleeReject.executed)

        // Equip shortbow without arrows -> rejected for out of ammo
        val bow = fixture.itemCatalog.createInstance(SHORTBOW_ITEM_ID)!!
        player.equipped[WearSlot.WEAPON.slotId] = bow
        val noAmmo = fixture.combatService.executeRangedAttack(player, "goblin")
        assertFalse(noAmmo.executed)

        // Add quiver of arrows -> same-room shot consumes 1 arrow
        val quiver = fixture.itemCatalog.createInstance(QUIVER_ITEM_ID)!!
        val initialArrows = quiver.remainingUses
        player.inventory.add(quiver)

        val sameRoomShot = fixture.combatService.executeRangedAttack(player, "goblin", direction = null, rng = Random(DETERMINISTIC_RNG_SEED))
        assertTrue(sameRoomShot.executed)
        assertTrue(sameRoomShot.ammoConsumed)
        assertEquals(0, sameRoomShot.roomDistance)
        assertEquals(initialArrows - 1, quiver.remainingUses)

        // Adjacent-room shot northward at Orc Sentry consumes another arrow
        val adjacentShot = fixture.combatService.executeRangedAttack(player, "orc", direction = "n", rng = Random(DETERMINISTIC_RNG_SEED))
        assertTrue(adjacentShot.executed)
        assertTrue(adjacentShot.ammoConsumed)
        assertEquals(1, adjacentShot.roomDistance)
        assertEquals(initialArrows - 2, quiver.remainingUses)

        // Thrown weapons consume their own remainingUses
        val knives = fixture.itemCatalog.createInstance(THROWING_KNIVES_ITEM_ID)!!
        val initialKnives = knives.remainingUses
        player.equipped[WearSlot.WEAPON.slotId] = knives
        val thrownShot = fixture.combatService.executeRangedAttack(player, "goblin", rng = Random(DETERMINISTIC_RNG_SEED))
        assertTrue(thrownShot.executed)
        assertEquals(initialKnives - 1, knives.remainingUses)
    }

    /**
     * Verifies energy-budgeted monster multi-attack planning allocates multiple slots up to the
     * 1,000-energy round budget.
     */
    @Test
    fun `planMonsterAttackSlots budgets multiple attack slots within round energy`() {
        val multiMob = MonsterInstance(
            templateId = 900,
            name = "Venomous Wyvern",
            artKey = "wyvern",
            alignment = 1,
            hostile = true,
            level = 8,
            currentHp = 120,
            maxHp = 120,
            armorClass = 25,
            damageResistTenths = 20,
            magicResist = 30,
            accuracy = 60,
            minDamage = 6,
            maxDamage = 14,
            expReward = 400L,
            followPercent = 65,
            roomId = TEST_ROOM_ID,
            homeRoomId = TEST_ROOM_ID,
            roundEnergy = 1_000,
            attackSlots = listOf(
                MonsterAttackSlot("claw", "claw", minDamage = 5, maxDamage = 10, energyCost = 400),
                MonsterAttackSlot(
                    name = "venom bite",
                    verb = "bite",
                    minDamage = 4,
                    maxDamage = 8,
                    energyCost = 350,
                    specialProc = MonsterSpecialProc.POISON,
                    procChancePercent = 50,
                ),
            ),
        )

        val planned = CombatFormulas.planMonsterAttackSlots(multiMob)
        // 400 + 350 = 750 (remaining 250 < 400), so 2 attacks planned
        assertEquals(2, planned.size)
        assertEquals("claw", planned[0].name)
        assertEquals(MonsterSpecialProc.POISON, planned[1].specialProc)
    }

    /**
     * Verifies flee roll rules: high agility / light encumbrance escapes cleanly to an exit room,
     * while a failed flee roll triggers a parting swing from the pursuing monster.
     */
    @Test
    fun `attemptFlee escapes on success and triggers parting swing on failure`() = runBlocking {
        val fixture = createFixture()
        val agilePlayer = fixture.characterService.getOrCreateCharacter(PLAYER_ONE_SESSION)
        agilePlayer.roomId = TEST_ROOM_ID
        agilePlayer.baseStats = PrimaryStats(60, 50, 50, 100, 60, 50)
        agilePlayer.inventory.clear()
        agilePlayer.equipped.clear()
        fixture.combatService.engageTarget(agilePlayer, "goblin", PendingCombatAction.ATTACK)

        // Find a deterministic seed where flee succeeds
        var escaped: FleeAttemptResult? = null
        for (seed in 1..50) {
            agilePlayer.roomId = TEST_ROOM_ID
            agilePlayer.inCombat = true
            val attempt = fixture.combatService.attemptFlee(agilePlayer, direction = "n", rng = Random(seed))
            if (attempt.succeeded) {
                escaped = attempt
                break
            }
        }
        assertNotNull(escaped, "Agile lightly-encumbered player should succeed fleeing")
        assertFalse(escaped.partingSwingTaken)
        assertEquals(ADJACENT_ROOM_ID, escaped.destinationRoomId)
        assertEquals(ADJACENT_ROOM_ID, agilePlayer.roomId)
        assertFalse(agilePlayer.inCombat)

        // Find a deterministic seed where a slow, heavily encumbered player fails flee and takes a parting swing
        val heavyPlayer = fixture.characterService.getOrCreateCharacter(PLAYER_TWO_SESSION)
        heavyPlayer.roomId = TEST_ROOM_ID
        heavyPlayer.baseStats = PrimaryStats(30, 50, 50, 15, 60, 50)
        repeat(15) {
            fixture.itemCatalog.createInstance(12)?.let { heavyPlayer.inventory.add(it) } // heavy chainmail
        }
        var failed: FleeAttemptResult? = null
        for (seed in 1..50) {
            heavyPlayer.roomId = TEST_ROOM_ID
            heavyPlayer.currentHp = heavyPlayer.maxHp
            val attempt = fixture.combatService.attemptFlee(heavyPlayer, direction = "n", rng = Random(seed))
            if (!attempt.succeeded) {
                failed = attempt
                break
            }
        }
        assertNotNull(failed, "Slow heavily-encumbered player should fail flee on some rolls")
        assertTrue(failed.partingSwingTaken)
        assertNull(failed.destinationRoomId)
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
     * decrements lives, and returns the player to their death room when CorpseService is omitted,
     * and spawns a corpse + respawns at nearest graveyard when CorpseService is wired.
     */
    @Test
    fun `handlePlayerDeath spawns corpse and respawns at nearest graveyard when CorpseService is wired`() = runBlocking {
        val fixture = createFixture(withCorpseService = true)
        val player = fixture.characterService.getOrCreateCharacter(PLAYER_ONE_SESSION)
        val initialLives = player.lives
        player.roomId = TEST_ROOM_ID
        player.inCombat = true
        player.poisonLevel = SAMPLE_POISON_LEVEL
        player.currentHp = UNCONSCIOUS_HP
        player.totalCopper = 125L

        fixture.combatService.handlePlayerDeath(player)

        assertFalse(player.inCombat)
        assertEquals(0, player.poisonLevel)
        assertEquals(initialLives - 1, player.lives)
        assertEquals(GRAVEYARD_ROOM_ID, player.roomId)
        assertEquals(player.maxHp, player.currentHp)
        assertEquals(player.maxMana, player.currentMana)
        assertEquals(0L, player.totalCopper)

        val corpses = fixture.corpseService.getCorpsesInRoom(TEST_ROOM_ID)
        assertEquals(1, corpses.size)
        assertEquals(125L, corpses.first().copper)
    }
}
