package com.mudreimagined.features.chat

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.social.gang.DefaultGangService
import com.mudreimagined.features.social.gang.InMemoryGangRepository
import com.mudreimagined.features.social.party.DefaultPartyService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.ChatMessageEvent
import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [ChatService] covering say, yell (including adjacent rooms),
 * telepath delivery/missing target, party chat scoping, gangpath scoping,
 * ignore-list filtering, and channel toggle settings (F-021).
 */
class ChatServiceTest {

    companion object {
        private const val ORIGIN_ROOM_ID = "1/800"
        private const val ADJACENT_ROOM_ID = "1/801"
        private const val SENDER_SESSION_ID = "chat-sess-1"
        private const val RECEIVER_SESSION_ID = "chat-sess-2"
        private const val OUTSIDER_SESSION_ID = "chat-sess-3"
        private const val SAMPLE_MESSAGE = "Hello adventurers!"
        private const val EXPECTED_CHAT_EVENT_TYPE = "chat.message"
        private const val EXPECTED_TERMINAL_EVENT_TYPE = "terminal.output"
        private const val EVENT_TIMEOUT_MS = 2_000L
        private const val NO_EVENT_TIMEOUT_MS = 150L
        private const val RACE_HUMAN_ID = 1
        private const val CLASS_WARRIOR_ID = 1
    }

    /**
     * Minimal fake [WorldRepository] linking an origin room to one adjacent room.
     */
    private class FakeWorldRepository : WorldRepository {
        private val rooms = mapOf(
            ORIGIN_ROOM_ID to RoomData(
                id = ORIGIN_ROOM_ID,
                mapNumber = 1,
                roomNumber = 800,
                name = "Origin Square",
                biome = "town",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf("E" to RoomExitData("E", ADJACENT_ROOM_ID, 1, isDoor = false)),
            ),
            ADJACENT_ROOM_ID to RoomData(
                id = ADJACENT_ROOM_ID,
                mapNumber = 1,
                roomNumber = 801,
                name = "East Alley",
                biome = "town",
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

    private data class Fixture(
        val chatService: ChatService,
        val charService: DefaultCharacterService,
        val bus: InMemoryMessageBus,
        val partyService: DefaultPartyService,
        val gangService: DefaultGangService,
    )

    /**
     * Creates a fresh [ChatService] wired with [DefaultCharacterService], [DefaultPartyService],
     * [DefaultGangService], and [InMemoryMessageBus].
     */
    private fun createFixture(): Fixture {
        val bus = InMemoryMessageBus()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val partyService = DefaultPartyService(charService, bus)
        val gangService = DefaultGangService(InMemoryGangRepository(), charService)
        val chatService = ChatService(
            characterService = charService,
            worldRepository = FakeWorldRepository(),
            messageBus = bus,
            terminal = TerminalEmitter(bus),
            partyService = partyService,
            gangService = gangService,
        )
        return Fixture(chatService, charService, bus, partyService, gangService)
    }

    /**
     * Verifies `say` publishes to the sender's room scope with the sender's name.
     */
    @Test
    fun `sendChat say publishes message to sender room scope`() = runBlocking {
        val fixture = createFixture()
        val sender = fixture.charService.getOrCreateCharacter(SENDER_SESSION_ID)
        sender.roomId = ORIGIN_ROOM_ID

        val deferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { fixture.bus.subscribe("room:$ORIGIN_ROOM_ID").first() }
        }
        fixture.chatService.sendChat(SENDER_SESSION_ID, "say", "", SAMPLE_MESSAGE)

        val envelope = deferred.await()
        assertEquals(EXPECTED_CHAT_EVENT_TYPE, envelope.type)
        val payload = ChatMessageEvent.parseFrom(envelope.payload)
        assertEquals("say", payload.channel)
        assertEquals(sender.name, payload.senderName)
        assertEquals(SAMPLE_MESSAGE, payload.message)
    }

    /**
     * Verifies `yell` publishes to both the sender's room and adjacent rooms (anonymized as "Someone").
     */
    @Test
    fun `sendChat yell echoes to adjacent rooms as Someone`() = runBlocking {
        val fixture = createFixture()
        val sender = fixture.charService.getOrCreateCharacter(SENDER_SESSION_ID)
        sender.roomId = ORIGIN_ROOM_ID

        val originDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { fixture.bus.subscribe("room:$ORIGIN_ROOM_ID").first() }
        }
        val adjacentDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { fixture.bus.subscribe("room:$ADJACENT_ROOM_ID").first() }
        }

        fixture.chatService.sendChat(SENDER_SESSION_ID, "yell", "", SAMPLE_MESSAGE)

        val originPayload = ChatMessageEvent.parseFrom(originDeferred.await().payload)
        val adjacentPayload = ChatMessageEvent.parseFrom(adjacentDeferred.await().payload)
        assertEquals(sender.name, originPayload.senderName)
        assertEquals("Someone", adjacentPayload.senderName)
        assertEquals(SAMPLE_MESSAGE, adjacentPayload.message)
    }

    /**
     * Verifies `telepath` delivers to both target and sender when found,
     * and emits a terminal notice when the target is not online.
     */
    @Test
    fun `sendChat telepath delivers to online target and notifies sender when missing`() = runBlocking {
        val fixture = createFixture()
        val sender = fixture.charService.getOrCreateCharacter(SENDER_SESSION_ID)
        val receiver = fixture.charService.getOrCreateCharacter(RECEIVER_SESSION_ID)

        val receiverDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { fixture.bus.subscribe("session:${receiver.sessionId}").first() }
        }
        val senderDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { fixture.bus.subscribe("session:${sender.sessionId}").first() }
        }

        fixture.chatService.sendChat(SENDER_SESSION_ID, "telepath", receiver.name, SAMPLE_MESSAGE)

        val receiverPayload = ChatMessageEvent.parseFrom(receiverDeferred.await().payload)
        val senderPayload = ChatMessageEvent.parseFrom(senderDeferred.await().payload)
        assertEquals("telepath", receiverPayload.channel)
        assertEquals("telepath_sent", senderPayload.channel)

        // Missing target produces a terminal.output notice to the sender
        val missingNoticeDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { fixture.bus.subscribe("session:${sender.sessionId}").first() }
        }
        fixture.chatService.sendChat(SENDER_SESSION_ID, "telepath", "NoSuchPlayer", SAMPLE_MESSAGE)
        val noticeEnvelope: EventEnvelope = missingNoticeDeferred.await()
        assertEquals(EXPECTED_TERMINAL_EVENT_TYPE, noticeEnvelope.type)
    }

    /**
     * Verifies `party` / `p` / `ptell` chat delivers strictly to party members and never to outsiders.
     */
    @Test
    fun `party chat delivers strictly to party members and notifies solo players`() = runBlocking {
        val fixture = createFixture()
        fixture.charService.createOrReroll(SENDER_SESSION_ID, "Aldric", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true)
        fixture.charService.createOrReroll(RECEIVER_SESSION_ID, "Lyra", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true)
        fixture.charService.createOrReroll(OUTSIDER_SESSION_ID, "Outsider", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true)

        // Solo player gets a system notice
        val soloNotice = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { fixture.bus.subscribe("session:$SENDER_SESSION_ID").first() }
        }
        fixture.chatService.sendChat(SENDER_SESSION_ID, "ptell", "", "Anyone there?")
        assertEquals(EXPECTED_TERMINAL_EVENT_TYPE, soloNotice.await().type)

        // Form a party with Aldric and Lyra (excluding Outsider)
        fixture.partyService.invite(SENDER_SESSION_ID, "Lyra")
        fixture.partyService.acceptInvite(RECEIVER_SESSION_ID)

        val receiverDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$RECEIVER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }
        val outsiderDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(NO_EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$OUTSIDER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }

        fixture.chatService.sendChat(SENDER_SESSION_ID, "p", "", "Hold the front line!")

        val partyPayload = ChatMessageEvent.parseFrom(receiverDeferred.await().payload)
        assertEquals(ChatService.CHANNEL_PARTY, partyPayload.channel)
        assertEquals("Aldric", partyPayload.senderName)
        assertEquals("Hold the front line!", partyPayload.message)
        assertNull(outsiderDeferred.await())
    }

    /**
     * Verifies `gangpath` delivers strictly to online gang members instead of global broadcast.
     */
    @Test
    fun `gangpath delivers strictly to online gang members and not outsiders`() = runBlocking {
        val fixture = createFixture()
        fixture.charService.createOrReroll(SENDER_SESSION_ID, "Aldric", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true)
        fixture.charService.createOrReroll(RECEIVER_SESSION_ID, "Lyra", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true)
        fixture.charService.createOrReroll(OUTSIDER_SESSION_ID, "Outsider", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true)

        fixture.gangService.createGang(SENDER_SESSION_ID, "Iron Wolves")
        fixture.gangService.invite(SENDER_SESSION_ID, "Lyra")
        fixture.gangService.acceptInvite(RECEIVER_SESSION_ID)

        val gangMemberDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$RECEIVER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }
        val outsiderDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(NO_EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$OUTSIDER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }

        fixture.chatService.sendChat(SENDER_SESSION_ID, "gangpath", "", "Rally at East Gate!")

        val gangPayload = ChatMessageEvent.parseFrom(gangMemberDeferred.await().payload)
        assertEquals(ChatService.CHANNEL_GANGPATH, gangPayload.channel)
        assertEquals("Aldric", gangPayload.senderName)
        assertEquals("Rally at East Gate!", gangPayload.message)
        assertNull(outsiderDeferred.await())
    }

    /**
     * Verifies ignore list filters messages from ignored senders across gossip and telepath,
     * and that unignoring restores delivery.
     */
    @Test
    fun `ignore list blocks messages from ignored senders until unignored`() = runBlocking {
        val fixture = createFixture()
        fixture.charService.createOrReroll(SENDER_SESSION_ID, "Aldric", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true)
        fixture.charService.createOrReroll(RECEIVER_SESSION_ID, "Lyra", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true)

        assertTrue(fixture.chatService.ignorePlayer(RECEIVER_SESSION_ID, "Aldric").isSuccess)
        assertTrue(fixture.chatService.isIgnoring(RECEIVER_SESSION_ID, "Aldric"))
        assertEquals(listOf("aldric"), fixture.chatService.getIgnoredPlayers(RECEIVER_SESSION_ID))

        val blockedGossip = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(NO_EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$RECEIVER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }
        fixture.chatService.sendChat(SENDER_SESSION_ID, "gossip", "", "Can you hear me?")
        assertNull(blockedGossip.await())

        val blockedTelepath = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(NO_EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$RECEIVER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }
        fixture.chatService.sendChat(SENDER_SESSION_ID, "telepath", "Lyra", "Direct whisper")
        assertNull(blockedTelepath.await())

        // Unignore restores delivery
        assertTrue(fixture.chatService.unignorePlayer(RECEIVER_SESSION_ID, "Aldric").isSuccess)
        assertFalse(fixture.chatService.isIgnoring(RECEIVER_SESSION_ID, "Aldric"))

        val allowedGossip = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$RECEIVER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }
        fixture.chatService.sendChat(SENDER_SESSION_ID, "gossip", "", "Welcome back!")
        assertEquals("Welcome back!", ChatMessageEvent.parseFrom(allowedGossip.await().payload).message)
    }

    /**
     * Verifies channel toggles mute and unmute gossip, telepath, auction, and broadcast cleanly.
     */
    @Test
    fun `channel toggles suppress muted channels and restore when toggled back on`() = runBlocking {
        val fixture = createFixture()
        fixture.charService.createOrReroll(SENDER_SESSION_ID, "Aldric", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true)
        fixture.charService.createOrReroll(RECEIVER_SESSION_ID, "Lyra", RACE_HUMAN_ID, CLASS_WARRIOR_ID, true)

        // Mute gossip and telepath for Lyra
        assertEquals(false, fixture.chatService.toggleChannel(RECEIVER_SESSION_ID, "gossip").getOrThrow())
        assertEquals(false, fixture.chatService.toggleChannel(RECEIVER_SESSION_ID, "telepath").getOrThrow())
        assertFalse(fixture.chatService.isChannelEnabled(RECEIVER_SESSION_ID, "gossip"))
        assertFalse(fixture.chatService.isChannelEnabled(RECEIVER_SESSION_ID, "telepath"))
        assertTrue(fixture.chatService.isChannelEnabled(RECEIVER_SESSION_ID, "auction"))

        val mutedGossip = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(NO_EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$RECEIVER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }
        fixture.chatService.sendChat(SENDER_SESSION_ID, "gossip", "", "Muted gossip")
        assertNull(mutedGossip.await())

        val mutedTelepath = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(NO_EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$RECEIVER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }
        fixture.chatService.sendChat(SENDER_SESSION_ID, "telepath", "Lyra", "Muted telepath")
        assertNull(mutedTelepath.await())

        // Auction is still enabled -> delivered
        val auctionReceived = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$RECEIVER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }
        fixture.chatService.sendChat(SENDER_SESSION_ID, "auction", "", "Selling silver sword!")
        assertEquals("auction", ChatMessageEvent.parseFrom(auctionReceived.await().payload).channel)

        // Toggle gossip back ON -> delivered
        assertEquals(true, fixture.chatService.toggleChannel(RECEIVER_SESSION_ID, "gossip").getOrThrow())
        val unmutedGossip = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                fixture.bus.subscribe("session:$RECEIVER_SESSION_ID").first { it.type == EXPECTED_CHAT_EVENT_TYPE }
            }
        }
        fixture.chatService.sendChat(SENDER_SESSION_ID, "gossip", "", "Gossip restored")
        assertEquals("Gossip restored", ChatMessageEvent.parseFrom(unmutedGossip.await().payload).message)
    }
}
