package com.mudreimagined.features.game

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.commands.CommandService
import com.mudreimagined.features.commands.RoomFormatter
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.magic.SpellService
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.social.party.DefaultPartyService
import com.mudreimagined.features.world.navigation.DefaultWorldNavigationService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.protocol.TerminalOutputEvent
import com.mudreimagined.protocol.WorldSnapshotPayload
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.bus.InMemorySessionSubscriptionRegistry
import com.mudreimagined.shared.config.RealmGameplayConfig
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PartyMovementIntegrationTest {

    private class FakeWorldRepository(private val rooms: Map<String, RoomData>) : WorldRepository {
        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = rooms.values.take(maxResults)
        override fun allRooms(): Collection<RoomData> = rooms.values
    }

    private class RecordingContext(override val sessionId: String) : ClientEventContext {
        val replies = mutableListOf<EventEnvelope>()
        val subscribedScopes = linkedSetOf<String>()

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

    private data class Harness(
        val commandService: CommandService,
        val partyService: DefaultPartyService,
        val characterService: DefaultCharacterService,
        val bus: InMemoryMessageBus,
        val registry: InMemorySessionSubscriptionRegistry,
    )

    private fun createHarness(): Harness {
        val rooms = mapOf(
            "1/100" to RoomData(
                id = "1/100",
                mapNumber = 1,
                roomNumber = 100,
                name = "Village Square",
                biome = "town",
                light = 10,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf(
                    "E" to RoomExitData("E", "1/101", 1, false),
                    "PATH" to RoomExitData("PATH", "1/102", 1, false),
                ),
            ),
            "1/101" to RoomData(
                id = "1/101",
                mapNumber = 1,
                roomNumber = 101,
                name = "East Road",
                biome = "road",
                light = 10,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf(
                    "W" to RoomExitData("W", "1/100", 1, false),
                ),
            ),
            "1/102" to RoomData(
                id = "1/102",
                mapNumber = 1,
                roomNumber = 102,
                name = "Hidden Path",
                biome = "forest",
                light = 10,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf(
                    "W" to RoomExitData("W", "1/100", 1, false),
                ),
            ),
        )
        val worldRepo = FakeWorldRepository(rooms)
        val bus = InMemoryMessageBus()
        val registry = InMemorySessionSubscriptionRegistry()
        val charCat = InMemoryCharacterCatalogRepository()
        val itemCat = InMemoryItemCatalogRepository()
        val spellCat = InMemorySpellCatalogRepository()
        val msgCat = InMemoryMessageCatalogRepository()
        val terminal = TerminalEmitter(bus)
        val charService = DefaultCharacterService(charCat, itemCat, spellCat, bus)
        val groundRepo = RoomGroundRepository(itemCat)
        val monsterService = MonsterService(worldRepo, itemCat, groundRepo, RealmGameplayConfig())
        val roomSecrets = RoomSecretsService()
        val navService = DefaultWorldNavigationService(
            worldRepository = worldRepo,
            monsterService = monsterService,
            groundRepository = groundRepo,
            characterService = charService,
            roomSecretsService = roomSecrets,
        )
        val combatService = CombatService(charService, monsterService, terminal, bus, msgCat)
        val spellService = SpellService(spellCat, charService, monsterService, terminal, bus, msgCat)
        val partyService = DefaultPartyService(charService, bus)
        val chatService = ChatService(charService, worldRepo, bus, terminal, partyService = partyService)
        val roomFormatter = RoomFormatter(worldRepo, monsterService, groundRepo, charService, terminal, roomSecrets)
        val commandService = CommandService(
            characterService = charService,
            characterCatalog = charCat,
            worldNavigationService = navService,
            worldRepository = worldRepo,
            combatService = combatService,
            spellService = spellService,
            spellCatalog = spellCat,
            itemCatalog = itemCat,
            groundRepository = groundRepo,
            chatService = chatService,
            roomFormatter = roomFormatter,
            terminal = terminal,
            messageBus = bus,
            roomSecretsService = roomSecrets,
            monsterService = monsterService,
            partyService = partyService,
            sessionSubscriptionRegistry = registry,
        )
        return Harness(commandService, partyService, charService, bus, registry)
    }

    @Test
    fun `party leader movement drags party members with directional messages, room subscriptions, and snapshots`() = runBlocking {
        val h = createHarness()
        val leader = h.characterService.createOrReroll("s-leader", "Aldric", 1, 1, true)
        val member = h.characterService.createOrReroll("s-member", "Lyra", 1, 1, true)
        leader.roomId = "1/100"
        member.roomId = "1/100"

        val leaderCtx = RecordingContext("s-leader").apply { subscribe("room:${leader.realmId}:1/100") }
        val memberCtx = RecordingContext("s-member").apply { subscribe("room:${member.realmId}:1/100") }
        h.registry.register(leaderCtx)
        h.registry.register(memberCtx)

        assertTrue(h.partyService.invite("s-leader", "Lyra").isSuccess)
        assertTrue(h.partyService.acceptInvite("s-member").isSuccess)

        val leaderEvents = mutableListOf<EventEnvelope>()
        val memberEvents = mutableListOf<EventEnvelope>()
        val leaderCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            h.bus.subscribe("session:s-leader").collect { leaderEvents.add(it) }
        }
        val memberCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            h.bus.subscribe("session:s-member").collect { memberEvents.add(it) }
        }

        h.commandService.executeCommand(leaderCtx, "e")
        yield()
        leaderCollector.cancel()
        memberCollector.cancel()

        // Both players moved to 1/101
        assertEquals("1/101", leader.roomId)
        assertEquals("1/101", member.roomId)

        // Member's room subscription updated from 1/100 to 1/101
        assertTrue("room:${member.realmId}:1/101" in memberCtx.subscribedScopes)
        assertTrue("room:${member.realmId}:1/100" !in memberCtx.subscribedScopes)

        // Member received a world.snapshot for 1/101
        val memberSnapshots = memberEvents
            .filter { it.type == "world.snapshot" }
            .map { WorldSnapshotPayload.parseFrom(it.payload) }
        assertTrue(memberSnapshots.any { it.currentRoomId == "1/101" })

        // Member saw leader leave to the east
        val memberTerminalTexts = memberEvents
            .filter { it.type == "terminal.output" }
            .map { TerminalOutputEvent.parseFrom(it.payload).segmentsList.joinToString("") { s -> s.text } }
        assertTrue(memberTerminalTexts.any { it.contains("Aldric") && it.contains("east") })

        // Leader saw member enter from the west
        val leaderTerminalTexts = leaderEvents
            .filter { it.type == "terminal.output" }
            .map { TerminalOutputEvent.parseFrom(it.payload).segmentsList.joinToString("") { s -> s.text } }
        assertTrue(leaderTerminalTexts.any { it.contains("Lyra") && it.contains("west") })
    }

    @Test
    fun `party leader go text-exit drags party members along`() = runBlocking {
        val h = createHarness()
        val leader = h.characterService.createOrReroll("s-leader", "Aldric", 1, 1, true)
        val member = h.characterService.createOrReroll("s-member", "Lyra", 1, 1, true)
        leader.roomId = "1/100"
        member.roomId = "1/100"

        val leaderCtx = RecordingContext("s-leader")
        val memberCtx = RecordingContext("s-member")
        h.registry.register(leaderCtx)
        h.registry.register(memberCtx)

        assertTrue(h.partyService.invite("s-leader", "Lyra").isSuccess)
        assertTrue(h.partyService.acceptInvite("s-member").isSuccess)

        h.commandService.executeCommand(leaderCtx, "go path")

        assertEquals("1/102", leader.roomId)
        assertEquals("1/102", member.roomId)
    }

    @Test
    fun `non-leader party member moving manually auto-leaves party`() = runBlocking {
        val h = createHarness()
        val leader = h.characterService.createOrReroll("s-leader", "Aldric", 1, 1, true)
        val member = h.characterService.createOrReroll("s-member", "Lyra", 1, 1, true)
        leader.roomId = "1/100"
        member.roomId = "1/100"

        val memberCtx = RecordingContext("s-member")
        h.registry.register(memberCtx)

        assertTrue(h.partyService.invite("s-leader", "Lyra").isSuccess)
        assertTrue(h.partyService.acceptInvite("s-member").isSuccess)
        assertNotNull(h.partyService.getPartyForSession("s-member"))

        h.commandService.executeCommand(memberCtx, "e")

        assertEquals("1/101", member.roomId)
        assertEquals("1/100", leader.roomId)
        assertNull(h.partyService.getPartyForSession("s-member"))
        val remaining = h.partyService.getPartyForSession("s-leader")
        assertNotNull(remaining)
        assertEquals(1, remaining.members.size)
    }
}
