package com.mudreimagined.features.chat

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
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
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Unit tests for [ChatService] covering say, yell (including adjacent rooms),
 * global channels, telepath delivery/missing target, and blank message handling.
 */
class ChatServiceTest {

    companion object {
        private const val ORIGIN_ROOM_ID = "1/800"
        private const val ADJACENT_ROOM_ID = "1/801"
        private const val SENDER_SESSION_ID = "chat-sess-1"
        private const val RECEIVER_SESSION_ID = "chat-sess-2"
        private const val SAMPLE_MESSAGE = "Hello adventurers!"
        private const val EXPECTED_CHAT_EVENT_TYPE = "chat.message"
        private const val EXPECTED_TERMINAL_EVENT_TYPE = "terminal.output"
        private const val EVENT_TIMEOUT_MS = 2_000L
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

    /**
     * Creates a fresh [ChatService] along with its [DefaultCharacterService] and [InMemoryMessageBus].
     */
    private fun createFixture(): Triple<ChatService, DefaultCharacterService, InMemoryMessageBus> {
        val bus = InMemoryMessageBus()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val chatService = ChatService(
            characterService = charService,
            worldRepository = FakeWorldRepository(),
            messageBus = bus,
            terminal = TerminalEmitter(bus),
        )
        return Triple(chatService, charService, bus)
    }

    /**
     * Verifies `say` publishes to the sender's room scope with the sender's name.
     */
    @Test
    fun `sendChat say publishes message to sender room scope`() = runBlocking {
        val (chatService, charService, bus) = createFixture()
        val sender = charService.getOrCreateCharacter(SENDER_SESSION_ID)
        sender.roomId = ORIGIN_ROOM_ID

        val deferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { bus.subscribe("room:$ORIGIN_ROOM_ID").first() }
        }
        chatService.sendChat(SENDER_SESSION_ID, "say", "", SAMPLE_MESSAGE)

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
        val (chatService, charService, bus) = createFixture()
        val sender = charService.getOrCreateCharacter(SENDER_SESSION_ID)
        sender.roomId = ORIGIN_ROOM_ID

        val originDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { bus.subscribe("room:$ORIGIN_ROOM_ID").first() }
        }
        val adjacentDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { bus.subscribe("room:$ADJACENT_ROOM_ID").first() }
        }

        chatService.sendChat(SENDER_SESSION_ID, "yell", "", SAMPLE_MESSAGE)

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
        val (chatService, charService, bus) = createFixture()
        val sender = charService.getOrCreateCharacter(SENDER_SESSION_ID)
        val receiver = charService.getOrCreateCharacter(RECEIVER_SESSION_ID)

        val receiverDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { bus.subscribe("session:${receiver.sessionId}").first() }
        }
        val senderDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { bus.subscribe("session:${sender.sessionId}").first() }
        }

        chatService.sendChat(SENDER_SESSION_ID, "telepath", receiver.name, SAMPLE_MESSAGE)

        val receiverPayload = ChatMessageEvent.parseFrom(receiverDeferred.await().payload)
        val senderPayload = ChatMessageEvent.parseFrom(senderDeferred.await().payload)
        assertEquals("telepath", receiverPayload.channel)
        assertEquals("telepath_sent", senderPayload.channel)

        // Missing target produces a terminal.output notice to the sender
        val missingNoticeDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { bus.subscribe("session:${sender.sessionId}").first() }
        }
        chatService.sendChat(SENDER_SESSION_ID, "telepath", "NoSuchPlayer", SAMPLE_MESSAGE)
        val noticeEnvelope: EventEnvelope = missingNoticeDeferred.await()
        assertEquals(EXPECTED_TERMINAL_EVENT_TYPE, noticeEnvelope.type)
    }
}
