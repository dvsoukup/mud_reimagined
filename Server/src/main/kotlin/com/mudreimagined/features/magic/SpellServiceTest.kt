package com.mudreimagined.features.magic

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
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
import kotlin.test.assertTrue

/**
 * Unit tests for [SpellService] covering validation guards, beneficial heals/buffs,
 * offensive damage, and active spell tick expiration.
 */
class SpellServiceTest {

    companion object {
        private const val TEST_ROOM_ID = "1/710"
        private const val TEST_MAP_NUMBER = 1
        private const val TEST_ROOM_NUMBER = 710
        private const val GOBLIN_ENTITY_ID = 88
        private const val CASTER_SESSION_ID = "spell-sess-1"
        private const val AUTO_SUCCEED_DIFFICULTY = 250
        private const val HEAL_SPELL_ID = 901
        private const val BLAST_SPELL_ID = 902
        private const val BUFF_SPELL_ID = 903
        private const val HEAL_MANA_COST = 4
        private const val BLAST_MANA_COST = 5
        private const val BUFF_MANA_COST = 3
        private const val FIXED_SPELL_MAGNITUDE = 12
        private const val DETERMINISTIC_RNG_SEED = 99
        private const val DAMAGED_HP_OFFSET = 15
        private const val SHORT_BUFF_TICKS = 1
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
     * Deterministic fake [SpellCatalogRepository] with auto-succeeding test spells.
     */
    private class FakeSpellCatalogRepository : SpellCatalogRepository {
        private val spells = listOf(
            SpellDefinition(
                id = HEAL_SPELL_ID,
                shortName = "heal",
                name = "Test Heal",
                school = MagerySchool.PRIEST,
                minLevel = 1,
                manaCost = HEAL_MANA_COST,
                difficulty = AUTO_SUCCEED_DIFFICULTY,
                energyCost = 0,
                targetType = SpellTargetType.SELF,
                effectKind = SpellEffectKind.HEAL,
                minBase = FIXED_SPELL_MAGNITUDE,
                maxBase = FIXED_SPELL_MAGNITUDE,
                minInc = 0,
                maxInc = 0,
                castMessage = "warm light mends",
            ),
            SpellDefinition(
                id = BLAST_SPELL_ID,
                shortName = "blast",
                name = "Test Blast",
                school = MagerySchool.MAGE,
                minLevel = 1,
                manaCost = BLAST_MANA_COST,
                difficulty = AUTO_SUCCEED_DIFFICULTY,
                energyCost = 0,
                targetType = SpellTargetType.OFFENSIVE_SINGLE,
                effectKind = SpellEffectKind.DAMAGE,
                element = ElementType.FIRE,
                minBase = FIXED_SPELL_MAGNITUDE,
                maxBase = FIXED_SPELL_MAGNITUDE,
                minInc = 0,
                maxInc = 0,
                castMessage = "a bolt of fire strikes",
            ),
            SpellDefinition(
                id = BUFF_SPELL_ID,
                shortName = "ward",
                name = "Test Ward",
                school = MagerySchool.PRIEST,
                minLevel = 1,
                manaCost = BUFF_MANA_COST,
                difficulty = AUTO_SUCCEED_DIFFICULTY,
                energyCost = 0,
                targetType = SpellTargetType.SELF,
                effectKind = SpellEffectKind.BUFF_AC,
                minBase = FIXED_SPELL_MAGNITUDE,
                maxBase = FIXED_SPELL_MAGNITUDE,
                minInc = 0,
                maxInc = 0,
                durationTicks = 10,
                castMessage = "a shimmering ward surrounds",
                wearOffMessage = "Your ward fades.",
            ),
        )

        override fun getById(id: Int): SpellDefinition? = spells.firstOrNull { it.id == id }

        override fun findByNameOrShort(query: String): SpellDefinition? =
            spells.firstOrNull {
                it.shortName.equals(query, ignoreCase = true) || it.name.equals(query, ignoreCase = true)
            }

        override fun getStarterSpellsForSchool(school: MagerySchool): List<SpellDefinition> =
            spells.filter { it.school == school }

        override fun allSpells(): List<SpellDefinition> = spells
    }

    /**
     * Holds wired collaborators for a [SpellService] test case.
     */
    private data class SpellFixture(
        val characterService: DefaultCharacterService,
        val monsterService: MonsterService,
        val spellService: SpellService,
    )

    /**
     * Builds a fresh [SpellFixture] with deterministic spells and a room containing a goblin.
     */
    private fun createFixture(): SpellFixture {
        val room = RoomData(
            id = TEST_ROOM_ID,
            mapNumber = TEST_MAP_NUMBER,
            roomNumber = TEST_ROOM_NUMBER,
            name = "Sanctum",
            biome = "blue_tower",
            light = 0,
            shopId = 0,
            npcId = 0,
            entities = listOf(RoomEntityData(GOBLIN_ENTITY_ID, "Goblin Mage", hostile = true, artKey = "goblin")),
            exits = emptyMap(),
        )
        val bus = InMemoryMessageBus()
        val spellCatalog = FakeSpellCatalogRepository()
        val itemCatalog = InMemoryItemCatalogRepository()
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
        val spellService = SpellService(
            spellCatalog = spellCatalog,
            characterService = charService,
            monsterService = monsterService,
            terminal = TerminalEmitter(bus),
            messageBus = bus,
        )
        return SpellFixture(charService, monsterService, spellService)
    }

    /**
     * Verifies [SpellService.castSpell] rejects unknown spells, unlearned spells,
     * duplicate casts in the same round, and insufficient mana.
     */
    @Test
    fun `castSpell rejects unknown, unlearned, duplicate-round, and low-mana casts`() = runBlocking {
        val fixture = createFixture()
        val caster = fixture.characterService.getOrCreateCharacter(CASTER_SESSION_ID)
        caster.roomId = TEST_ROOM_ID

        assertFalse(fixture.spellService.castSpell(caster, "nonexistent", null, Random(DETERMINISTIC_RNG_SEED)).succeeded)
        assertFalse(fixture.spellService.castSpell(caster, "blast", "goblin", Random(DETERMINISTIC_RNG_SEED)).succeeded)

        caster.hasCastThisRound = true
        assertFalse(fixture.spellService.castSpell(caster, "heal", null, Random(DETERMINISTIC_RNG_SEED)).succeeded)

        caster.hasCastThisRound = false
        caster.currentMana = 0
        assertFalse(fixture.spellService.castSpell(caster, "heal", null, Random(DETERMINISTIC_RNG_SEED)).succeeded)
    }

    /**
     * Verifies beneficial heal spells restore HP, spend mana, and break melee autocombat.
     */
    @Test
    fun `castSpell applies beneficial heal and breaks active combat`() = runBlocking {
        val fixture = createFixture()
        val caster = fixture.characterService.getOrCreateCharacter(CASTER_SESSION_ID)
        caster.roomId = TEST_ROOM_ID
        caster.currentHp = (caster.maxHp - DAMAGED_HP_OFFSET).coerceAtLeast(1)
        caster.inCombat = true
        val hpBefore = caster.currentHp
        val manaBefore = caster.currentMana

        val outcome = fixture.spellService.castSpell(caster, "heal", null, Random(DETERMINISTIC_RNG_SEED))

        assertTrue(outcome.succeeded)
        assertFalse(caster.inCombat)
        assertTrue(caster.currentHp > hpBefore)
        assertEquals(manaBefore - HEAL_MANA_COST, caster.currentMana)
    }

    /**
     * Verifies offensive spells damage monsters and lock aggro onto the caster.
     */
    @Test
    fun `castSpell deals damage to offensive target and locks monster aggro`() = runBlocking {
        val fixture = createFixture()
        val caster = fixture.characterService.getOrCreateCharacter(CASTER_SESSION_ID)
        caster.roomId = TEST_ROOM_ID
        caster.knownSpellIds.add(BLAST_SPELL_ID)

        val goblin = fixture.monsterService.findMonsterInRoom(TEST_ROOM_ID, "goblin")!!
        val hpBefore = goblin.currentHp

        val outcome = fixture.spellService.castSpell(caster, "blast", "goblin", Random(DETERMINISTIC_RNG_SEED))

        assertTrue(outcome.succeeded)
        assertTrue(goblin.currentHp < hpBefore)
        assertEquals(caster.sessionId, goblin.lockedTargetSessionId)
    }

    /**
     * Verifies [SpellService.tickActiveSpells] decrements remaining ticks and removes expired buffs.
     */
    @Test
    fun `tickActiveSpells expires finished buffs and reports state change`() = runBlocking {
        val fixture = createFixture()
        val caster = fixture.characterService.getOrCreateCharacter(CASTER_SESSION_ID)
        caster.activeSpells.add(
            ActiveSpellEffect(
                spellId = BUFF_SPELL_ID,
                name = "Test Ward",
                effectKind = SpellEffectKind.BUFF_AC,
                magnitude = FIXED_SPELL_MAGNITUDE,
                remainingTicks = SHORT_BUFF_TICKS,
                beneficial = true,
                wearOffMessage = "Your ward fades.",
            ),
        )

        val expired = fixture.spellService.tickActiveSpells(caster)

        assertTrue(expired)
        assertTrue(caster.activeSpells.isEmpty())
        assertFalse(fixture.spellService.tickActiveSpells(caster))
    }
}
