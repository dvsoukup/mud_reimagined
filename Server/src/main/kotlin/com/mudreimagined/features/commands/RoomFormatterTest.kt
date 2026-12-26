package com.mudreimagined.features.commands

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.TerminalOutputEvent
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Unit tests for [RoomFormatter] covering biome descriptions, pitch-black darkness handling,
 * ground items, monsters/players, and revealed hidden exits.
 */
class RoomFormatterTest {

    companion object {
        private const val SESSION_ID = "fmt-sess-1"
        private const val LIT_ROOM_ID = "1/1382"
        private const val DARK_ROOM_ID = "1/900"
        private const val PITCH_BLACK_LIGHT = -300
        private const val SHOP_ID = 12
        private const val GOBLIN_ENTITY_ID = 33
        private const val SAMPLE_GROUND_COPPER = 40L
    }

    /**
     * Minimal fake [WorldRepository] supplying one lit room and one pitch-black room.
     */
    private class FakeWorldRepository : WorldRepository {
        private val rooms = mapOf(
            LIT_ROOM_ID to RoomData(
                id = LIT_ROOM_ID,
                mapNumber = 1,
                roomNumber = 1382,
                name = "Silvermere East Gate",
                biome = "silvermere",
                light = 0,
                shopId = SHOP_ID,
                npcId = 0,
                entities = listOf(RoomEntityData(GOBLIN_ENTITY_ID, "Street Goblin", hostile = true, artKey = "goblin")),
                exits = mapOf("E" to RoomExitData("E", "1/1383", 1, isDoor = false)),
            ),
            DARK_ROOM_ID to RoomData(
                id = DARK_ROOM_ID,
                mapNumber = 1,
                roomNumber = 900,
                name = "Deep Cavern",
                biome = "cave",
                light = PITCH_BLACK_LIGHT,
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

    /**
     * Verifies [RoomFormatter.buildDescription] appends shop signage when a room has a shopId.
     */
    @Test
    fun `buildDescription includes biome flavor and shop note when shopId is positive`() {
        val worldRepo = FakeWorldRepository()
        val description = RoomFormatter.buildDescription(worldRepo.getRoom(LIT_ROOM_ID)!!)

        assertTrue(description.contains("Silvermere"))
        assertTrue(description.contains("merchant sign"))
    }

    /**
     * Verifies [RoomFormatter.emitRoomLook] emits room name, ground notice, monster listing,
     * and obvious exits including revealed secret exits.
     */
    @Test
    fun `emitRoomLook renders room contents and includes revealed hidden exits`() = runBlocking {
        val bus = InMemoryMessageBus()
        val worldRepo = FakeWorldRepository()
        val itemCatalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        groundRepo.addCopper(LIT_ROOM_ID, SAMPLE_GROUND_COPPER)

        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = itemCatalog,
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)
        val secretsService = RoomSecretsService()
        secretsService.tryReveal(SESSION_ID, LIT_ROOM_ID, "search")

        val formatter = RoomFormatter(
            worldRepository = worldRepo,
            monsterService = monsterService,
            groundRepository = groundRepo,
            characterService = charService,
            terminal = TerminalEmitter(bus),
            roomSecretsService = secretsService,
        )

        val player = charService.getOrCreateCharacter(SESSION_ID)
        player.roomId = LIT_ROOM_ID

        val collectedLines = mutableListOf<String>()
        val collector = launch {
            bus.subscribe("session:$SESSION_ID").collect { env ->
                val evt = TerminalOutputEvent.parseFrom(env.payload)
                collectedLines.add(evt.segmentsList.joinToString("") { it.text })
            }
        }
        yield()

        formatter.emitRoomLook(player, forceVerbose = true)
        yield()
        collector.cancel()

        assertTrue(collectedLines.any { it.contains("Silvermere East Gate") })
        assertTrue(collectedLines.any { it.contains("You notice") })
        assertTrue(collectedLines.any { it.contains("Also here:") && it.contains("Street Goblin") })
        assertTrue(collectedLines.any { it.contains("Obvious exits:") && it.contains("east") && it.contains("down") })
    }

    /**
     * Verifies [RoomFormatter.emitRoomLook] hides room details when effective lighting is pitch black.
     */
    @Test
    fun `emitRoomLook hides exits and contents in pitch black rooms`() = runBlocking {
        val bus = InMemoryMessageBus()
        val worldRepo = FakeWorldRepository()
        val itemCatalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = itemCatalog,
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val formatter = RoomFormatter(
            worldRepository = worldRepo,
            monsterService = MonsterService(worldRepo, itemCatalog, groundRepo),
            groundRepository = groundRepo,
            characterService = charService,
            terminal = TerminalEmitter(bus),
        )

        val player = charService.getOrCreateCharacter(SESSION_ID)
        player.roomId = DARK_ROOM_ID

        val collectedLines = mutableListOf<String>()
        val collector = launch {
            bus.subscribe("session:$SESSION_ID").collect { env ->
                val evt = TerminalOutputEvent.parseFrom(env.payload)
                collectedLines.add(evt.segmentsList.joinToString("") { it.text })
            }
        }
        yield()

        formatter.emitRoomLook(player, forceVerbose = true)
        yield()
        collector.cancel()

        assertTrue(collectedLines.any { it.contains("Deep Cavern") })
        assertTrue(collectedLines.none { it.contains("Obvious exits:") })
    }
}
