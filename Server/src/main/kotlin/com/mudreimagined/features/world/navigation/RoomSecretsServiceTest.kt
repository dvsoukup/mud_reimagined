package com.mudreimagined.features.world.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [RoomSecretsService].
 */
class RoomSecretsServiceTest {

    companion object {
        private const val SESSION_ONE = "secrets-sess-1"
        private const val SESSION_TWO = "secrets-sess-2"
        private const val SILVERMERE_GATE_ROOM_ID = "1/1382"
        private const val BUTTON_ROOM_ID = "1/1"
        private const val SECRET_DIRECTION_DOWN = "D"
        private const val SECRET_DIRECTION_NORTHEAST = "NE"
        private const val SEARCH_TRIGGER = "search"
        private const val BUTTON_TRIGGER = "button"
        private const val ANY_TRIGGER = "any"
    }

    /**
     * Verifies hidden exits are initially concealed, only unlock for matching trigger kinds,
     * are isolated per session, and reset on [RoomSecretsService.clearSession].
     */
    @Test
    fun `tryReveal unlocks matching exits per session and clearSession resets state`() {
        val service = RoomSecretsService()

        assertTrue(service.getHiddenExitsForRoom(SILVERMERE_GATE_ROOM_ID).isNotEmpty())
        assertFalse(service.isRevealed(SESSION_ONE, SILVERMERE_GATE_ROOM_ID, SECRET_DIRECTION_DOWN))
        assertNull(service.findUnlockedExit(SESSION_ONE, SILVERMERE_GATE_ROOM_ID, SECRET_DIRECTION_DOWN))

        // Wrong trigger kind must not reveal a "search" secret
        assertTrue(service.tryReveal(SESSION_ONE, SILVERMERE_GATE_ROOM_ID, BUTTON_TRIGGER).isEmpty())

        // Correct trigger kind reveals it once, and subsequent calls return empty
        val revealed = service.tryReveal(SESSION_ONE, SILVERMERE_GATE_ROOM_ID, SEARCH_TRIGGER)
        assertEquals(1, revealed.size)
        assertTrue(service.isRevealed(SESSION_ONE, SILVERMERE_GATE_ROOM_ID, SECRET_DIRECTION_DOWN))
        assertNotNull(service.findUnlockedExit(SESSION_ONE, SILVERMERE_GATE_ROOM_ID, "d"))
        assertTrue(service.tryReveal(SESSION_ONE, SILVERMERE_GATE_ROOM_ID, SEARCH_TRIGGER).isEmpty())

        // Other sessions remain unaffected
        assertFalse(service.isRevealed(SESSION_TWO, SILVERMERE_GATE_ROOM_ID, SECRET_DIRECTION_DOWN))

        // "any" trigger reveals button secrets too
        val revealedButton = service.tryReveal(SESSION_ONE, BUTTON_ROOM_ID, ANY_TRIGGER)
        assertEquals(1, revealedButton.size)
        assertNotNull(service.findUnlockedExit(SESSION_ONE, BUTTON_ROOM_ID, SECRET_DIRECTION_NORTHEAST))

        service.clearSession(SESSION_ONE)
        assertFalse(service.isRevealed(SESSION_ONE, SILVERMERE_GATE_ROOM_ID, SECRET_DIRECTION_DOWN))
    }
}
