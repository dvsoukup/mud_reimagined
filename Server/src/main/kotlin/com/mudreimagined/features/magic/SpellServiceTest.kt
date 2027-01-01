package com.mudreimagined.features.magic

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.monsters.MonsterInstance
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.CombatSwingEvent
import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.protocol.TerminalOutputEvent
import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.bus.MessageBus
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
        private const val AOE_HAIL_SPELL_ID = 904
        private const val ENERGY_HEAVY_SPELL_ID = 905
        private const val STUN_SPELL_ID = 906
        private const val REGEN_SPELL_ID = 907
        private const val HEAL_MANA_COST = 4
        private const val BLAST_MANA_COST = 5
        private const val BUFF_MANA_COST = 3
        private const val AOE_MANA_COST = 6
        private const val AOE_ENERGY_COST = 400
        private const val HEAVY_ENERGY_COST = 800
        private const val AOE_MIN_BASE = 20
        private const val AOE_MAX_BASE = 60
        private const val FIXED_SPELL_MAGNITUDE = 12
        private const val REGEN_MAGNITUDE = 5
        private const val DETERMINISTIC_RNG_SEED = 99
        private const val DAMAGED_HP_OFFSET = 15
        private const val SHORT_BUFF_TICKS = 1
        private const val ELEMENT_RESIST_HALF = 50
        private const val ELEMENT_RESIST_IMMUNE = 100
        private const val ELEMENT_VULNERABLE_HALF = -50
        private const val HIGH_TEST_HP = 500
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
            SpellDefinition(
                id = AOE_HAIL_SPELL_ID,
                shortName = "hail",
                name = "Hail Storm",
                school = MagerySchool.MAGE,
                minLevel = 1,
                manaCost = AOE_MANA_COST,
                difficulty = AUTO_SUCCEED_DIFFICULTY,
                energyCost = AOE_ENERGY_COST,
                targetType = SpellTargetType.OFFENSIVE_ROOM_AOE,
                effectKind = SpellEffectKind.DAMAGE,
                element = ElementType.COLD,
                minBase = AOE_MIN_BASE,
                maxBase = AOE_MAX_BASE,
                minInc = 0,
                maxInc = 0,
                castMessage = "a tempest of razor-sharp hailstones batters the room!",
            ),
            SpellDefinition(
                id = ENERGY_HEAVY_SPELL_ID,
                shortName = "heavy",
                name = "Heavy Cast",
                school = MagerySchool.MAGE,
                minLevel = 1,
                manaCost = 2,
                difficulty = AUTO_SUCCEED_DIFFICULTY,
                energyCost = HEAVY_ENERGY_COST,
                targetType = SpellTargetType.OFFENSIVE_SINGLE,
                effectKind = SpellEffectKind.DAMAGE,
                element = ElementType.ARCANE,
                minBase = FIXED_SPELL_MAGNITUDE,
                maxBase = FIXED_SPELL_MAGNITUDE,
                minInc = 0,
                maxInc = 0,
                castMessage = "a dense bolt strikes",
            ),
            SpellDefinition(
                id = STUN_SPELL_ID,
                shortName = "hold",
                name = "Hold Person",
                school = MagerySchool.PRIEST,
                minLevel = 1,
                manaCost = 2,
                difficulty = AUTO_SUCCEED_DIFFICULTY,
                energyCost = 0,
                targetType = SpellTargetType.OFFENSIVE_SINGLE,
                effectKind = SpellEffectKind.DEBUFF_STUN,
                element = ElementType.ARCANE,
                minBase = 3,
                maxBase = 3,
                minInc = 0,
                maxInc = 0,
                castMessage = "binding runes paralyze",
            ),
            SpellDefinition(
                id = REGEN_SPELL_ID,
                shortName = "regen",
                name = "Regeneration",
                school = MagerySchool.DRUID,
                minLevel = 1,
                manaCost = 2,
                difficulty = AUTO_SUCCEED_DIFFICULTY,
                energyCost = 0,
                targetType = SpellTargetType.SELF,
                effectKind = SpellEffectKind.BUFF_REGEN,
                element = ElementType.HOLY,
                minBase = REGEN_MAGNITUDE,
                maxBase = REGEN_MAGNITUDE,
                minInc = 0,
                maxInc = 0,
                durationTicks = 5,
                castMessage = "verdant vitality flows through",
                wearOffMessage = "Regeneration fades.",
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

    private class RecordingMessageBus(
        private val delegate: InMemoryMessageBus = InMemoryMessageBus(),
    ) : MessageBus by delegate {
        val published = mutableListOf<EventEnvelope>()
        override suspend fun publish(envelope: EventEnvelope) {
            published.add(envelope)
            delegate.publish(envelope)
        }
    }

    /**
     * Holds wired collaborators for a [SpellService] test case.
     */
    private data class SpellFixture(
        val characterService: DefaultCharacterService,
        val monsterService: MonsterService,
        val spellService: SpellService,
        val bus: RecordingMessageBus,
    )

    /**
     * Builds a fresh [SpellFixture] with deterministic spells and a room containing a goblin.
     */
    private fun createFixture(
        entities: List<RoomEntityData> = listOf(RoomEntityData(GOBLIN_ENTITY_ID, "Goblin Mage", hostile = true, artKey = "goblin")),
    ): SpellFixture {
        val room = RoomData(
            id = TEST_ROOM_ID,
            mapNumber = TEST_MAP_NUMBER,
            roomNumber = TEST_ROOM_NUMBER,
            name = "Sanctum",
            biome = "blue_tower",
            light = 0,
            shopId = 0,
            npcId = 0,
            entities = entities,
            exits = emptyMap(),
        )
        val bus = RecordingMessageBus()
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
        return SpellFixture(charService, monsterService, spellService, bus)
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

    /**
     * Verifies F-012.1 & F-012.2: room AoE spells roll damage independently per mob,
     * emit per-mob terminal damage lines, and publish per-mob CombatSwingEvents with
     * `isAoe = true` and `weaponName = spell.name`.
     */
    @Test
    fun `OFFENSIVE_ROOM_AOE rolls damage independently per mob and emits per-mob swing events and text`() = runBlocking {
        val entities = listOf(
            RoomEntityData(101, "Orc Grunt", hostile = true, artKey = "orc"),
            RoomEntityData(102, "Orc Archer", hostile = true, artKey = "orc"),
            RoomEntityData(103, "Orc Brute", hostile = true, artKey = "orc"),
            RoomEntityData(104, "Town Guard", hostile = false, artKey = "guard"),
        )
        val fixture = createFixture(entities)
        val caster = fixture.characterService.getOrCreateCharacter(CASTER_SESSION_ID)
        caster.roomId = TEST_ROOM_ID
        caster.currentMana = 50
        caster.currentEnergy = 1000
        caster.knownSpellIds.add(AOE_HAIL_SPELL_ID)

        fixture.bus.published.clear()
        val outcome = fixture.spellService.castSpell(caster, "hail", null, Random(DETERMINISTIC_RNG_SEED))

        val swingEvents = fixture.bus.published
            .filter { it.type == "combat.swing" && it.scope == "room:${caster.realmId}:$TEST_ROOM_ID" }
            .map { CombatSwingEvent.parseFrom(it.payload) }
        val terminalLines = fixture.bus.published
            .filter { it.type == "terminal.output" && it.scope == "session:$CASTER_SESSION_ID" }
            .map { TerminalOutputEvent.parseFrom(it.payload).segmentsList.joinToString("") { seg -> seg.text } }

        assertTrue(outcome.succeeded)
        assertEquals(3, outcome.targetImpacts.size)
        // Independent rolls across 3 mobs with range [20, 60] should not all be identical
        assertTrue(outcome.targetImpacts.map { it.rawRoll }.toSet().size > 1)
        // Energy cost deducted
        assertEquals(1000 - AOE_ENERGY_COST, caster.currentEnergy)

        // Per-mob CombatSwingEvents with isAoe = true and weaponName = "Hail Storm"
        assertEquals(3, swingEvents.size)
        assertTrue(swingEvents.all { it.isAoe })
        assertTrue(swingEvents.all { it.weaponName == "Hail Storm" })
        assertEquals(setOf("Orc Grunt", "Orc Archer", "Orc Brute"), swingEvents.map { it.targetName }.toSet())

        // Per-mob terminal output lines contain each mob's name and its individual damage
        for (impact in outcome.targetImpacts) {
            assertTrue(
                terminalLines.any { it.contains(impact.monster.name) && it.contains("${impact.finalDamage}") },
                "Expected terminal line mentioning ${impact.monster.name} and ${impact.finalDamage} damage",
            )
        }
    }

    /**
     * Verifies [SpellService.calculateMitigatedDamage] applies elemental resistance, vulnerability,
     * and immunity accurately across targets.
     */
    @Test
    fun `calculateMitigatedDamage scales by elemental resistance, vulnerability, and immunity`() {
        val fixture = createFixture()
        val baseMob = MonsterInstance(
            templateId = 1, name = "Dummy", artKey = "orc", alignment = 1, hostile = true,
            level = 5, currentHp = HIGH_TEST_HP, maxHp = HIGH_TEST_HP, armorClass = 10,
            damageResistTenths = 0, magicResist = 50, accuracy = 20, minDamage = 2, maxDamage = 5,
            expReward = 50L, followPercent = 0, roomId = TEST_ROOM_ID, homeRoomId = TEST_ROOM_ID,
        )
        val resistantMob = baseMob.copy(elementalResists = mapOf(ElementType.COLD to ELEMENT_RESIST_HALF))
        val immuneMob = baseMob.copy(elementalResists = mapOf(ElementType.COLD to ELEMENT_RESIST_IMMUNE))
        val vulnerableMob = baseMob.copy(elementalResists = mapOf(ElementType.COLD to ELEMENT_VULNERABLE_HALF))

        val neutralDmg = fixture.spellService.calculateMitigatedDamage(40, baseMob, ElementType.COLD)
        val resistDmg = fixture.spellService.calculateMitigatedDamage(40, resistantMob, ElementType.COLD)
        val immuneDmg = fixture.spellService.calculateMitigatedDamage(40, immuneMob, ElementType.COLD)
        val vulnDmg = fixture.spellService.calculateMitigatedDamage(40, vulnerableMob, ElementType.COLD)

        assertEquals(40, neutralDmg)
        assertEquals(20, resistDmg)
        assertEquals(0, immuneDmg)
        assertEquals(60, vulnDmg)
    }

    /**
     * Verifies cast-time/energyCost enforcement rejects casts when energy is insufficient
     * and deducts energy on valid casts.
     */
    @Test
    fun `castSpell enforces energyCost and deducts energy on cast`() = runBlocking {
        val fixture = createFixture()
        val caster = fixture.characterService.getOrCreateCharacter(CASTER_SESSION_ID)
        caster.roomId = TEST_ROOM_ID
        caster.currentMana = 20
        caster.knownSpellIds.add(ENERGY_HEAVY_SPELL_ID)

        // Insufficient energy -> rejected without consuming mana or round cast token
        caster.currentEnergy = HEAVY_ENERGY_COST - 100
        val rejected = fixture.spellService.castSpell(caster, "heavy", "goblin", Random(DETERMINISTIC_RNG_SEED))
        assertFalse(rejected.succeeded)
        assertFalse(caster.hasCastThisRound)
        assertEquals(20, caster.currentMana)

        // Sufficient energy -> succeeds and deducts energy
        caster.currentEnergy = HEAVY_ENERGY_COST
        val ok = fixture.spellService.castSpell(caster, "heavy", "goblin", Random(DETERMINISTIC_RNG_SEED))
        assertTrue(ok.succeeded)
        assertTrue(caster.hasCastThisRound)
        assertEquals(0, caster.currentEnergy)
    }

    /**
     * Verifies [SpellEffectKind.BUFF_REGEN] heals the player on each active spell tick.
     */
    @Test
    fun `tickActiveSpells applies regeneration healing on each tick`() = runBlocking {
        val fixture = createFixture()
        val caster = fixture.characterService.getOrCreateCharacter(CASTER_SESSION_ID)
        caster.currentHp = (caster.maxHp - DAMAGED_HP_OFFSET).coerceAtLeast(1)
        val hpBefore = caster.currentHp
        caster.activeSpells.add(
            ActiveSpellEffect(
                spellId = REGEN_SPELL_ID,
                name = "Regeneration",
                effectKind = SpellEffectKind.BUFF_REGEN,
                magnitude = REGEN_MAGNITUDE,
                remainingTicks = 3,
                beneficial = true,
                wearOffMessage = "Regeneration fades.",
            ),
        )

        val changed = fixture.spellService.tickActiveSpells(caster)

        assertTrue(changed)
        assertEquals((hpBefore + REGEN_MAGNITUDE).coerceAtMost(caster.maxHp), caster.currentHp)
    }
}
