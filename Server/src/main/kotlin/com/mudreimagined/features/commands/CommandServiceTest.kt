package com.mudreimagined.features.commands

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.combat.InterleavedRoundScheduler
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.magic.SpellService
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.DefaultWorldNavigationService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [CommandService] covering core player commands: movement, brief/verbose,
 * secret exit discovery, combat engage/break, and item get/drop/equip/unequip.
 */
class CommandServiceTest {

    companion object {
        private const val SESSION_ID = "cmd-sess-1"
        private const val START_ROOM_ID = "1/1382"
        private const val EAST_ROOM_ID = "1/1383"
        private const val SECRET_ROOM_ID = "9/1"
        private const val GOBLIN_ENTITY_ID = 50
    }

    /**
     * Minimal fake [WorldRepository] with Silvermere East Gate, an east room, and a secret room.
     */
    private class FakeWorldRepository : WorldRepository {
        private val rooms = mapOf(
            START_ROOM_ID to RoomData(
                id = START_ROOM_ID,
                mapNumber = 1,
                roomNumber = 1382,
                name = "Silvermere East Gate",
                biome = "silvermere",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = listOf(RoomEntityData(GOBLIN_ENTITY_ID, "Gate Goblin", hostile = true, artKey = "goblin")),
                exits = mapOf("E" to RoomExitData("E", EAST_ROOM_ID, 1, isDoor = false)),
            ),
            EAST_ROOM_ID to RoomData(
                id = EAST_ROOM_ID,
                mapNumber = 1,
                roomNumber = 1383,
                name = "Eastern Road",
                biome = "road",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf("W" to RoomExitData("W", START_ROOM_ID, 1, isDoor = false)),
            ),
            SECRET_ROOM_ID to RoomData(
                id = SECRET_ROOM_ID,
                mapNumber = 9,
                roomNumber = 1,
                name = "Hidden Sewer",
                biome = "sewer",
                light = 0,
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
     * Minimal fake [ClientEventContext] that captures replies and room subscriptions.
     */
    private class FakeClientEventContext(
        override val sessionId: String,
    ) : ClientEventContext {
        val replies = mutableListOf<EventEnvelope>()
        val subscribedScopes = mutableSetOf<String>()

        override suspend fun reply(envelope: EventEnvelope) {
            replies.add(envelope)
        }

        override suspend fun subscribe(scope: String) {
            subscribedScopes.add(scope)
        }

        override suspend fun unsubscribe(scope: String) {
            subscribedScopes.remove(scope)
        }
    }

    /**
     * Holds wired collaborators for a [CommandService] test case.
     */
    private data class CommandFixture(
        val commandService: CommandService,
        val characterService: DefaultCharacterService,
        val secretsService: RoomSecretsService,
        val navigationService: DefaultWorldNavigationService,
        val context: FakeClientEventContext,
    )

    /**
     * Creates a fresh [CommandFixture] backed entirely by in-memory repositories.
     */
    private fun createFixture(): CommandFixture {
        val bus = InMemoryMessageBus()
        val worldRepo = FakeWorldRepository()
        val charCatalog = InMemoryCharacterCatalogRepository()
        val itemCatalog = InMemoryItemCatalogRepository()
        val spellCatalog = InMemorySpellCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val secretsService = RoomSecretsService()
        val navService = DefaultWorldNavigationService(
            worldRepository = worldRepo,
            roomSecretsService = secretsService,
        )
        val charService = DefaultCharacterService(charCatalog, itemCatalog, spellCatalog, bus)
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)
        val terminal = TerminalEmitter(bus)
        val combatService = CombatService(
            characterService = charService,
            monsterService = monsterService,
            terminal = terminal,
            messageBus = bus,
            messageCatalog = InMemoryMessageCatalogRepository(),
            roundScheduler = InterleavedRoundScheduler(),
            worldRepository = worldRepo,
        )
        val spellService = SpellService(spellCatalog, charService, monsterService, terminal, bus)
        val chatService = ChatService(charService, worldRepo, bus, terminal)
        val roomFormatter = RoomFormatter(worldRepo, monsterService, groundRepo, charService, terminal, secretsService)

        val commandService = CommandService(
            characterService = charService,
            characterCatalog = charCatalog,
            worldNavigationService = navService,
            worldRepository = worldRepo,
            combatService = combatService,
            spellService = spellService,
            spellCatalog = spellCatalog,
            itemCatalog = itemCatalog,
            groundRepository = groundRepo,
            chatService = chatService,
            roomFormatter = roomFormatter,
            terminal = terminal,
            messageBus = bus,
            roomSecretsService = secretsService,
            monsterService = monsterService,
        )

        navService.enterWorld(SESSION_ID, START_ROOM_ID)
        return CommandFixture(
            commandService = commandService,
            characterService = charService,
            secretsService = secretsService,
            navigationService = navService,
            context = FakeClientEventContext(SESSION_ID),
        )
    }

    /**
     * Verifies brief/verbose toggles, directional movement, and secret exit discovery via `search`.
     */
    @Test
    fun `executeCommand handles brief mode, directional movement, and search discovery`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.getOrCreateCharacter(SESSION_ID)

        fixture.commandService.executeCommand(fixture.context, "brief")
        assertTrue(player.briefMode)

        fixture.commandService.executeCommand(fixture.context, "verbose")
        assertFalse(player.briefMode)

        // Move east while sneaking so departing free swing cannot interrupt the test
        player.isSneaking = true
        fixture.commandService.executeCommand(fixture.context, "e")
        assertEquals(EAST_ROOM_ID, player.roomId)

        // Move back west and search for the hidden grate leading down
        fixture.commandService.executeCommand(fixture.context, "w")
        assertEquals(START_ROOM_ID, player.roomId)

        fixture.commandService.executeCommand(fixture.context, "search")
        assertTrue(fixture.secretsService.isRevealed(SESSION_ID, START_ROOM_ID, "D"))
    }

    /**
     * Verifies combat commands engage and break combat, and `get`/`drop` move items between floor and inventory.
     */
    @Test
    fun `executeCommand handles combat engagement, break, and ground item pickup`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.getOrCreateCharacter(SESSION_ID)

        fixture.commandService.executeCommand(fixture.context, "attack goblin")
        assertTrue(player.inCombat)

        fixture.commandService.executeCommand(fixture.context, "break")
        assertFalse(player.inCombat)

        // Room 1/1382 is seeded with a torch on the floor
        fixture.commandService.executeCommand(fixture.context, "get torch")
        assertTrue(player.inventory.any { it.template.name.equals("torch", ignoreCase = true) })

        fixture.commandService.executeCommand(fixture.context, "drop torch")
        assertFalse(player.inventory.any { it.template.name.equals("torch", ignoreCase = true) })
    }
}
