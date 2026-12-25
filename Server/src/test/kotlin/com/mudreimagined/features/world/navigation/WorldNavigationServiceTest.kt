package com.mudreimagined.features.world.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WorldNavigationServiceTest {

    private val repository = ResourceWorldRepository()
    private val service = DefaultWorldNavigationService(repository)

    @Test
    fun `loads all 55808 rooms across all 17 maps`() {
        val count = repository.getRoomCount()
        assertEquals(55_808, count, "Expected all 55,808 rooms from Paramud MDB")

        // Verify iconic rooms across multiple maps exist
        assertNotNull(repository.getRoom("1/1382"), "Silvermere East Gate should exist")
        assertNotNull(repository.getRoom("1/2327"), "Blue Tower should exist")
        assertNotNull(repository.getRoom("5/1"), "Shadowmere Town Gates should exist")
        assertNotNull(repository.getRoom("12/1"), "Scorching Desert should exist")
        assertNotNull(repository.getRoom("14/1"), "Bank of Albion should exist")
        assertNotNull(repository.getRoom("16/1"), "Tasloi Village should exist")
    }

    @Test
    fun `enterWorld streams sliding window neighborhood around Silvermere East Gate`() {
        val snapshot = service.enterWorld("test-session-1", "1/1382")
        assertEquals("1/1382", snapshot.currentRoomId)
        assertEquals(55_808, snapshot.totalWorldRooms)
        assertTrue(snapshot.visibleRoomsList.size > 5, "Expected multiple streamed neighbor rooms")

        val center = snapshot.visibleRoomsList.first { it.roomId == "1/1382" }
        assertEquals(0, center.relX)
        assertEquals(0, center.relY)
        assertEquals(0, center.relZ)
    }

    @Test
    fun `move navigates seamlessly across rooms and across maps`() {
        service.enterWorld("test-session-2", "1/1382")
        val moveEast = service.move("test-session-2", "E")
        val success = assertIs<MoveOutcome.Success>(moveEast)
        assertEquals("1/1383", success.snapshot.currentRoomId)

        // Test cross-map transition: 3/1 (Mossy Cave, Waterfall) D -> 1/2362
        service.enterWorld("test-session-3", "3/1")
        val crossMap = service.move("test-session-3", "D")
        val crossSuccess = assertIs<MoveOutcome.Success>(crossMap)
        assertEquals("1/2362", crossSuccess.snapshot.currentRoomId)
    }

    @Test
    fun `searchRooms finds rooms by exact ID, name, or biome`() {
        val byId = service.searchRooms("1/2327", 10)
        assertEquals(1, byId.resultsCount)
        assertEquals("1/2327", byId.resultsList.first().roomId)

        val byName = service.searchRooms("Scorching Desert", 10)
        assertTrue(byName.resultsCount > 0, "Expected Scorching Desert matches")
    }
}
