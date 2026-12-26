package com.mudreimagined.features.world.tick

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PendingCombatAction
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.combat.InterleavedRoundScheduler
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.magic.SpellService
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.bus.MessageBus
import com.mudreimagined.shared.config.RealmGameplayConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [WorldTickEngine] covering lifecycle management, 4-second combat round cadence,
 * mob patrol / room reset hooks, and room environmental effects.
 */
class WorldTickEngineTest {

    companion object {
        private const val SESSION_ID = "tick-sess-1"
        private const val SANCTUARY_ROOM_ID = "1/10"
        private const val HAZARD_ROOM_ID = "1/11"
        private const val MANA_ROOM_ID = "1/12"
        private const val ARENA_ROOM_ID = "1/13"
    }

    private class FakeTickWorldRepository : WorldRepository {
        private val rooms = mapOf(
            SANCTUARY_ROOM_ID to RoomData(
                id = SANCTUARY_ROOM_ID,
                mapNumber = 1,
                roomNumber = 10,
                name = "Silvermere Sanctuary",
                biome = "sanctuary",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = emptyMap(),
            ),
            HAZARD_ROOM_ID to RoomData(
                id = HAZARD_ROOM_ID,
                mapNumber = 1,
                roomNumber = 11,
                name = "Volcano Vent",
                biome = "volcano",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = emptyMap(),
            ),
            MANA_ROOM_ID to RoomData(
                id = MANA_ROOM_ID,
                mapNumber = 1,
                roomNumber = 12,
                name = "Arcane Ley Nexus",
                biome = "arcane",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = emptyMap(),
            ),
            ARENA_ROOM_ID to RoomData(
                id = ARENA_ROOM_ID,
                mapNumber = 1,
                roomNumber = 13,
                name = "Training Yard",
                biome = "town",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = listOf(RoomEntityData(999, "Training Dummy", hostile = false, artKey = "dummy")),
                exits = emptyMap(),
            ),
        )

        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
    }

    /**
     * Verifies [WorldTickEngine.start] and [WorldTickEngine.stop] are idempotent and clean up cleanly.
     */
    @Test
    fun `start and stop lifecycle calls are idempotent and do not throw`() {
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
            worldRepository = FakeTickWorldRepository(),
            itemCatalog = itemCatalog,
            groundRepository = RoomGroundRepository(itemCatalog),
        )
        val terminal = TerminalEmitter(bus)
        val combatService = CombatService(
            characterService = charService,
            monsterService = monsterService,
            terminal = terminal,
            messageBus = bus,
            messageCatalog = InMemoryMessageCatalogRepository(),
            roundScheduler = InterleavedRoundScheduler(),
        )
        val spellService = SpellService(spellCatalog, charService, monsterService, terminal, bus)
        val engine = WorldTickEngine(
            characterService = charService,
            monsterService = monsterService,
            combatService = combatService,
            spellService = spellService,
            terminal = terminal,
            messageBus = bus,
        )

        // Calling start twice and stop twice should remain safe and idempotent
        engine.start()
        engine.start()
        engine.stop()
        engine.stop()
    }

    /**
     * Verifies combat rounds fire on the exact default 4-second cadence (4s, 8s, 12s) and not at 1-3s or 5s.
     */
    @Test
    fun `combat rounds fire on exact 4-second cadence from RealmGameplayConfig`() = runBlocking {
        val delegateBus = InMemoryMessageBus()
        val publishedEvents = mutableListOf<EventEnvelope>()
        val recordingBus = object : MessageBus {
            override fun registerHandler(
                eventType: String,
                handler: suspend (ClientEventContext, EventEnvelope) -> Unit,
            ) = delegateBus.registerHandler(eventType, handler)
            override suspend fun dispatch(
                context: ClientEventContext,
                envelope: EventEnvelope,
            ) = delegateBus.dispatch(context, envelope)
            override suspend fun publish(envelope: EventEnvelope) {
                publishedEvents.add(envelope)
                delegateBus.publish(envelope)
            }
            override fun subscribe(scope: String): Flow<EventEnvelope> = delegateBus.subscribe(scope)
        }
        val worldRepo = FakeTickWorldRepository()
        val itemCatalog = InMemoryItemCatalogRepository()
        val spellCatalog = InMemorySpellCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = itemCatalog,
            spellCatalog = spellCatalog,
            messageBus = recordingBus,
        )
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)
        val terminal = TerminalEmitter(recordingBus)
        val combatService = CombatService(charService, monsterService, terminal, recordingBus)
        val spellService = SpellService(spellCatalog, charService, monsterService, terminal, recordingBus)

        fun countCombatTerminalLines(): Int = publishedEvents.count { env ->
            env.type == "terminal.output" &&
                env.scope == "session:$SESSION_ID" &&
                (env.payload.toStringUtf8().contains("Training Dummy", ignoreCase = true) ||
                    env.payload.toStringUtf8().contains("miss", ignoreCase = true))
        }

        val player = charService.getOrCreateCharacter(SESSION_ID)
        player.roomId = ARENA_ROOM_ID
        player.currentHp = 500
        player.maxHp = 500
        val dummy = monsterService.getMonstersInRoom(ARENA_ROOM_ID).first()
        dummy.currentHp = 10_000
        combatService.engageTarget(player, "dummy", PendingCombatAction.ATTACK)
        publishedEvents.clear() // reset after engagement line

        val engine = WorldTickEngine(
            characterService = charService,
            monsterService = monsterService,
            combatService = combatService,
            spellService = spellService,
            terminal = terminal,
            messageBus = recordingBus,
            gameplayConfig = RealmGameplayConfig(combatRoundIntervalMs = 4_000L),
        )
        assertEquals(4_000L, engine.combatRoundIntervalMs)

        // Ticks 1, 2, 3s -> no combat pulse yet
        repeat(3) { engine.advanceTick(elapsedMs = 1_000L) }
        assertEquals(0, countCombatTerminalLines(), "Combat pulse must not fire before 4 seconds")

        // Tick 4s -> first combat pulse fires
        engine.advanceTick(elapsedMs = 1_000L)
        val after4s = countCombatTerminalLines()
        assertTrue(after4s > 0, "Combat pulse must fire at 4 seconds")

        // Tick 5s, 6s, 7s -> no second pulse yet
        repeat(3) { engine.advanceTick(elapsedMs = 1_000L) }
        assertEquals(after4s, countCombatTerminalLines(), "Combat pulse must not fire at 5s-7s")

        // Tick 8s -> second combat pulse fires
        engine.advanceTick(elapsedMs = 1_000L)
        assertTrue(countCombatTerminalLines() > after4s, "Second combat pulse must fire at 8 seconds")
    }

    /**
     * Verifies mob patrol hook, room reset hook, and room environmental effects (sanctuary, hazard, mana-regen).
     */
    @Test
    fun `engine invokes mob patrol, room reset, and environmental room effect ticks`() = runBlocking {
        val bus = InMemoryMessageBus()
        val worldRepo = FakeTickWorldRepository()
        val itemCatalog = InMemoryItemCatalogRepository()
        val spellCatalog = InMemorySpellCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val secrets = RoomSecretsService()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = itemCatalog,
            spellCatalog = spellCatalog,
            messageBus = bus,
        )
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)
        val terminal = TerminalEmitter(bus)
        val combatService = CombatService(charService, monsterService, terminal, bus)
        val spellService = SpellService(spellCatalog, charService, monsterService, terminal, bus)
        val roomResetService = RoomResetService(groundRepo, itemCatalog, secrets, monsterService)

        var patrolTicks = 0
        var resetTicks = 0
        var envTicks = 0

        val engine = WorldTickEngine(
            characterService = charService,
            monsterService = monsterService,
            combatService = combatService,
            spellService = spellService,
            terminal = terminal,
            messageBus = bus,
            worldRepository = worldRepo,
            roomResetService = roomResetService,
            onMobPatrolTick = { patrolTicks++ },
            onRoomResetTick = { resetTicks++ },
            onRoomEnvironmentTick = { envTicks++ },
        )

        val player = charService.getOrCreateCharacter(SESSION_ID)

        // 1. Sanctuary heals wounded player on 10s env tick
        player.roomId = SANCTUARY_ROOM_ID
        player.maxHp = 100
        player.currentHp = 50
        repeat(10) { engine.advanceTick(elapsedMs = 1_000L) }
        assertEquals(50 + WorldTickEngine.SANCTUARY_HP_REGEN, player.currentHp)
        assertEquals(1, patrolTicks) // 6s passed once in 10s
        assertEquals(1, envTicks)
        assertEquals(0, resetTicks)

        // 2. Toxic/burning room deals damage on next 10s env tick
        player.roomId = HAZARD_ROOM_ID
        val hpBeforeHazard = player.currentHp
        repeat(10) { engine.advanceTick(elapsedMs = 1_000L) }
        assertEquals(hpBeforeHazard - WorldTickEngine.HAZARD_ROOM_DAMAGE, player.currentHp)

        // 3. Mana-regen room restores mana on next 10s env tick (30s total -> triggers room reset tick too)
        player.roomId = MANA_ROOM_ID
        player.maxMana = 50
        player.currentMana = 10
        repeat(10) { engine.advanceTick(elapsedMs = 1_000L) }
        assertTrue(player.currentMana >= 10 + WorldTickEngine.MANA_ROOM_REGEN)
        assertEquals(5, patrolTicks) // 30s / 6s = 5
        assertEquals(3, envTicks)    // 30s / 10s = 3
        assertEquals(1, resetTicks)  // 30s / 30s = 1
    }
}
