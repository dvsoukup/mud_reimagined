package com.mudreimagined.features.world.tick

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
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
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlin.test.Test

/**
 * Unit tests for [WorldTickEngine] lifecycle management.
 */
class WorldTickEngineTest {

    /**
     * Minimal empty fake [WorldRepository] for lifecycle testing.
     */
    private class EmptyWorldRepository : WorldRepository {
        override fun getRoom(roomId: String): RoomData? = null
        override fun getRoomCount(): Int = 0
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
            worldRepository = EmptyWorldRepository(),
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
}
