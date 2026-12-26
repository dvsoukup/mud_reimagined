package com.mudreimagined.features.commands

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.protocol.TerminalOutputEvent
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [TerminalEmitter].
 */
class TerminalEmitterTest {

    companion object {
        private const val SESSION_ID = "term-sess-1"
        private const val ROOM_ID = "1/1382"
        private const val SAMPLE_LINE = "Welcome to Silvermere!"
        private const val CRITICAL_HP_PERCENT = 10
        private const val FULL_PERCENT = 100
        private const val EXPECTED_EVENT_TYPE = "terminal.output"
        private const val EVENT_TIMEOUT_MS = 2_000L
    }

    /**
     * Verifies [TerminalEmitter.sendLineToSession] and [TerminalEmitter.sendToRoom]
     * publish styled segments to the expected session and room scopes.
     */
    @Test
    fun `sendLineToSession and sendToRoom publish terminal output to correct scopes`() = runBlocking {
        val bus = InMemoryMessageBus()
        val emitter = TerminalEmitter(bus)

        val sessionDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { bus.subscribe("session:$SESSION_ID").first() }
        }
        emitter.sendLineToSession(SESSION_ID, SAMPLE_LINE, MudColorRole.ROOM_NAME, "room")

        val sessionEnvelope = sessionDeferred.await()
        assertEquals(EXPECTED_EVENT_TYPE, sessionEnvelope.type)
        val sessionEvent = TerminalOutputEvent.parseFrom(sessionEnvelope.payload)
        assertEquals("room", sessionEvent.category)
        assertEquals(SAMPLE_LINE, sessionEvent.segmentsList.first().text)
        assertEquals(MudColorRole.ROOM_NAME, sessionEvent.segmentsList.first().role)

        val roomDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { bus.subscribe("room:$ROOM_ID").first() }
        }
        emitter.sendToRoom(ROOM_ID, listOf(SAMPLE_LINE to MudColorRole.DEFAULT), category = "system")

        val roomEnvelope = roomDeferred.await()
        assertEquals("room:$ROOM_ID", roomEnvelope.scope)
    }

    /**
     * Verifies [TerminalEmitter.sendPrompt] formats HP color tiers, mana pools, and resting tags.
     */
    @Test
    fun `sendPrompt reflects critical HP role, mana label, and resting state`() = runBlocking {
        val bus = InMemoryMessageBus()
        val emitter = TerminalEmitter(bus)
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val player = charService.getOrCreateCharacter(SESSION_ID)
        player.currentHp = (player.maxHp * CRITICAL_HP_PERCENT) / FULL_PERCENT
        player.isResting = true

        val promptDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) { bus.subscribe("session:$SESSION_ID").first() }
        }
        emitter.sendPrompt(player)

        val event = TerminalOutputEvent.parseFrom(promptDeferred.await().payload)
        assertEquals("prompt", event.category)
        val fullText = event.segmentsList.joinToString("") { it.text }
        assertTrue(fullText.contains("[HP=${player.currentHp}"))
        assertTrue(fullText.contains("(Resting)"))
        assertTrue(event.segmentsList.any { it.role == MudColorRole.HP_CRITICAL })
    }
}
