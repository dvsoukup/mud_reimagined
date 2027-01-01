package com.mudreimagined.features.monsters

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.reputation.DefaultReputationService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.CombatSwingEvent
import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.bus.MessageBus
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [MonsterAiService] covering room-entry aggro (including stealth evasion and
 * guard reputation checks), zone-bounded patrolling, room-to-room chasing, monster spellcasting,
 * cowardly fleeing, faction assist calls, loot table rolls, and level-scaled XP rewards.
 */
class MonsterAiServiceTest {

    companion object {
        private const val ROOM_A = "1/100"
        private const val ROOM_B = "1/101"
        private const val OTHER_MAP_ROOM = "2/200"
        private const val PLAYER_SESSION = "ai-player-1"
        private const val DETERMINISTIC_SEED = 42
        private const val OUTLAW_EVIL_POINTS = 60
        private const val ALWAYS_TRIGGER_PCT = 100
        private const val LOW_HP_FOR_FLEE = 2
        private const val HIGH_STEALTH_LEVEL = 25
    }

    private class FakeWorldRepository(
        private val rooms: Map<String, RoomData>,
    ) : WorldRepository {
        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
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

    private data class AiFixture(
        val characterService: DefaultCharacterService,
        val monsterService: MonsterService,
        val aiService: MonsterAiService,
        val bus: RecordingMessageBus,
    )

    private fun createFixture(
        roomAEntities: List<RoomEntityData> = emptyList(),
        roomBEntities: List<RoomEntityData> = emptyList(),
    ): AiFixture {
        val rooms = mapOf(
            ROOM_A to RoomData(
                id = ROOM_A, mapNumber = 1, roomNumber = 100, name = "Town Square", biome = "town",
                light = 0, shopId = 0, npcId = 0,
                entities = roomAEntities,
                exits = mapOf(
                    "E" to RoomExitData("E", ROOM_B, targetMapNumber = 1, isDoor = false),
                    "D" to RoomExitData("D", OTHER_MAP_ROOM, targetMapNumber = 2, isDoor = false),
                ),
            ),
            ROOM_B to RoomData(
                id = ROOM_B, mapNumber = 1, roomNumber = 101, name = "East Alley", biome = "town",
                light = 0, shopId = 0, npcId = 0,
                entities = roomBEntities,
                exits = mapOf("W" to RoomExitData("W", ROOM_A, targetMapNumber = 1, isDoor = false)),
            ),
            OTHER_MAP_ROOM to RoomData(
                id = OTHER_MAP_ROOM, mapNumber = 2, roomNumber = 200, name = "Dungeon Entrance", biome = "cave",
                light = 0, shopId = 0, npcId = 0,
                entities = emptyList(),
                exits = mapOf("U" to RoomExitData("U", ROOM_A, targetMapNumber = 1, isDoor = false)),
            ),
        )
        val bus = RecordingMessageBus()
        val worldRepo = FakeWorldRepository(rooms)
        val itemCatalog = InMemoryItemCatalogRepository()
        val spellCatalog = InMemorySpellCatalogRepository()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = itemCatalog,
            spellCatalog = spellCatalog,
            messageBus = bus,
        )
        val monsterService = MonsterService(worldRepo, itemCatalog, RoomGroundRepository(itemCatalog))
        val aiService = MonsterAiService(
            monsterService = monsterService,
            worldRepository = worldRepo,
            characterService = charService,
            reputationService = DefaultReputationService(),
            spellCatalog = spellCatalog,
            terminal = TerminalEmitter(bus),
            messageBus = bus,
        )
        return AiFixture(charService, monsterService, aiService, bus)
    }

    /**
     * Verifies room-entry aggro triggers for hostile mobs and reputation-hostile guards,
     * while neutral players are ignored by guards and sneaking high-stealth rogues can evade aggro.
     */
    @Test
    fun `onPlayerEnteredRoom respects guard reputation and stealth evasion`() = runBlocking {
        val fixture = createFixture(
            roomAEntities = listOf(
                RoomEntityData(10, "Silvermere Guard", hostile = false, artKey = "guard"),
                RoomEntityData(11, "Goblin Raider", hostile = true, artKey = "goblin"),
            ),
        )
        val player = fixture.characterService.createOrReroll(PLAYER_SESSION, "Shadow", raceId = 2, classId = 4, lawful = true)
        player.roomId = ROOM_A

        // Neutral player enters: Goblin aggros, Guard does NOT
        val neutralAggro = fixture.aiService.onPlayerEnteredRoom(player, ROOM_A, Random(DETERMINISTIC_SEED))
        assertEquals(listOf("Goblin Raider"), neutralAggro.map { it.name })

        // Outlaw player enters: both Goblin and Guard aggro!
        player.evilPoints = OUTLAW_EVIL_POINTS
        val outlawAggro = fixture.aiService.onPlayerEnteredRoom(player, ROOM_A, Random(DETERMINISTIC_SEED))
        assertEquals(setOf("Goblin Raider", "Silvermere Guard"), outlawAggro.map { it.name }.toSet())

        // High-level sneaking Elf Thief with favorable roll evades detection completely
        player.level = HIGH_STEALTH_LEVEL
        player.isSneaking = true
        val evaded = fixture.aiService.onPlayerEnteredRoom(player, ROOM_A, object : Random() {
            override fun nextBits(bitCount: Int): Int = 0
            override fun nextInt(until: Int): Int = until - 1 // Fails detection roll (99 >= detectChance)
        })
        assertTrue(evaded.isEmpty())
        assertTrue(player.isSneaking)
    }

    /**
     * Verifies patrolling/wandering stays within the monster's home map zone,
     * and chasing moves locked monsters with `followPercent > 0` into the player's new room.
     */
    @Test
    fun `patrol stays in home map zone and chasing pursues locked player across rooms`() = runBlocking {
        val fixture = createFixture(
            roomAEntities = listOf(RoomEntityData(20, "Orc Scout", hostile = true, artKey = "orc")),
        )
        val player = fixture.characterService.getOrCreateCharacter(PLAYER_SESSION)
        player.roomId = ROOM_A

        // Spawn Orc Scout in ROOM_A and run patrol tick with 100% wander chance
        val orc = fixture.monsterService.findMonsterInRoom(ROOM_A, "orc")!!
        val moves = fixture.aiService.processPatrolAndWanderTick(Random(DETERMINISTIC_SEED), wanderChancePercent = ALWAYS_TRIGGER_PCT)

        assertEquals(1, moves.size)
        assertEquals(ROOM_B, moves.first().toRoomId) // Never enters OTHER_MAP_ROOM (map 2)
        assertEquals(ROOM_B, orc.roomId)

        // Lock Orc onto player in ROOM_B and move player back to ROOM_A -> Orc chases!
        orc.lockedTargetSessionId = player.sessionId
        val chasers = fixture.aiService.onPlayerLeftRoom(
            player = player,
            fromRoomId = ROOM_B,
            toRoomId = ROOM_A,
            direction = "W",
            rng = object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
                override fun nextInt(until: Int): Int = 0 // 0 < followPercent -> guaranteed chase
            },
        )
        assertEquals(1, chasers.size)
        assertEquals(ROOM_A, orc.roomId)
    }

    /**
     * Verifies caster monsters cast heal spells when injured and offensive spells at healthy HP,
     * emitting a CombatSwingEvent for offensive casts.
     */
    @Test
    fun `tryMonsterCombatAction casts heal when wounded and offensive spell when healthy`() = runBlocking {
        val fixture = createFixture(
            roomAEntities = listOf(RoomEntityData(30, "Goblin Shaman", hostile = true, artKey = "goblin")),
        )
        val player = fixture.characterService.getOrCreateCharacter(PLAYER_SESSION)
        player.roomId = ROOM_A

        val shaman = fixture.monsterService.findMonsterInRoom(ROOM_A, "shaman")!!
        val alwaysZeroRng = object : Random() {
            override fun nextBits(bitCount: Int): Int = 0
            override fun nextInt(until: Int): Int = 0
            override fun nextInt(from: Int, until: Int): Int = from
        }

        // Healthy shaman casts an offensive spell at player
        fixture.bus.published.clear()
        val hpBefore = player.currentHp
        val offensiveResult = fixture.aiService.tryMonsterCombatAction(shaman, player, listOf(shaman), alwaysZeroRng)
        val swingEvents = fixture.bus.published
            .filter { it.type == "combat.swing" && it.scope == "room:${player.realmId}:$ROOM_A" }
            .map { CombatSwingEvent.parseFrom(it.payload) }
        assertIs<MonsterAiActionResult.CastSpell>(offensiveResult)
        assertTrue(offensiveResult.damage > 0)
        assertTrue(player.currentHp < hpBefore)
        assertEquals(1, swingEvents.size)
        assertEquals("spell", swingEvents.first().weaponStyle)

        // Wounded shaman (<= 50% HP, > 20% HP so it does not flee) casts Cure Light Wounds on itself
        shaman.currentHp = (shaman.maxHp * 40) / 100
        val shamanHpBefore = shaman.currentHp
        val healResult = fixture.aiService.tryMonsterCombatAction(shaman, player, listOf(shaman), alwaysZeroRng)
        assertIs<MonsterAiActionResult.CastSpell>(healResult)
        assertTrue(healResult.healed > 0)
        assertTrue(shaman.currentHp > shamanHpBefore)
    }

    /**
     * Verifies cowardly monsters flee when HP drops to <= 20% and same-faction allies rally on assist.
     */
    @Test
    fun `cowardly monster flees at low HP and same-faction ally responds to callForAssist`() = runBlocking {
        val fixture = createFixture(
            roomAEntities = listOf(
                RoomEntityData(40, "Goblin Scout", hostile = true, artKey = "goblin"),
                RoomEntityData(41, "Goblin Warrior", hostile = true, artKey = "goblin"),
            ),
        )
        val player = fixture.characterService.getOrCreateCharacter(PLAYER_SESSION)
        player.roomId = ROOM_A

        val mobs = fixture.monsterService.getMonstersInRoom(ROOM_A)
        val scout = mobs.first { it.name == "Goblin Scout" }
        val warrior = mobs.first { it.name == "Goblin Warrior" }

        // Call for assist rallies unengaged Goblin Warrior
        val rallied = fixture.aiService.callForAssist(scout, player, mobs)
        assertEquals(listOf(warrior.instanceId), rallied.map { it.instanceId })
        assertEquals(player.sessionId, warrior.lockedTargetSessionId)

        // Scout drops to low HP and flees to ROOM_B
        scout.currentHp = LOW_HP_FOR_FLEE
        val fleeResult = fixture.aiService.tryMonsterCombatAction(scout, player, mobs, Random(DETERMINISTIC_SEED))
        assertIs<MonsterAiActionResult.Fled>(fleeResult)
        assertEquals(ROOM_B, fleeResult.destinationRoomId)
        assertEquals(ROOM_B, scout.roomId)
    }

    /**
     * Verifies structured loot table rolls and level-scaled XP reward calculation.
     */
    @Test
    fun `loot table rolls produce valid currency and level-scaled XP rewards adjust by level difference`() {
        val fixture = createFixture(
            roomAEntities = listOf(RoomEntityData(50, "Orc Captain", hostile = true, artKey = "orc")),
        )
        val orc = fixture.monsterService.findMonsterInRoom(ROOM_A, "orc")!!

        val loot = fixture.aiService.rollLootForMonster(orc, Random(DETERMINISTIC_SEED))
        assertTrue(loot.totalCopper > 0L)
        assertTrue(loot.items.size <= LootTable.DEFAULT_MAX_LOOT_ITEMS)

        val equalXp = fixture.aiService.calculateScaledXpReward(orc, killerLevel = orc.level)
        val higherMobXp = fixture.aiService.calculateScaledXpReward(orc, killerLevel = (orc.level - 3).coerceAtLeast(1))
        val lowerMobXp = fixture.aiService.calculateScaledXpReward(orc, killerLevel = orc.level + 5)

        assertEquals(orc.expReward, equalXp)
        assertTrue(higherMobXp > equalXp)
        assertTrue(lowerMobXp < equalXp)
        assertFalse(lowerMobXp <= 0L)
    }
}
