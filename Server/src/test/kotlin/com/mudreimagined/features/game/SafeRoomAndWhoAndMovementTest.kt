package com.mudreimagined.features.game

import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.messages.MessageFormatter
import com.mudreimagined.features.social.who.WhoEntry
import com.mudreimagined.features.social.who.WhoFormatter
import com.mudreimagined.features.world.navigation.RoomAttributes
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.SafeRoomPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SafeRoomAndWhoAndMovementTest {

    @Test
    fun `player room movement uses red name and darker green text`() {
        val enter = MessageFormatter.formatPlayerMoveSegments("Fred", "E", entering = true)
        assertEquals(
            listOf(
                "Fred" to MudColorRole.MOVEMENT_NAME,
                " moves into the room from the west." to MudColorRole.MOVEMENT_TEXT,
            ),
            enter,
        )

        val leave = MessageFormatter.formatPlayerMoveSegments("Fred", "E", entering = false)
        assertEquals(
            listOf(
                "Fred" to MudColorRole.MOVEMENT_NAME,
                " moves out of the room to the east." to MudColorRole.MOVEMENT_TEXT,
            ),
            leave,
        )
    }

    @Test
    fun `monster room movement uses yellow mob name and darker green text`() {
        val catalog = InMemoryMessageCatalogRepository()
        val enter = MessageFormatter.formatMonsterMoveSegments(catalog, 14, "guardsman", "E", entering = true)
        assertEquals(
            listOf(
                "A " to MudColorRole.MOVEMENT_TEXT,
                "guardsman" to MudColorRole.MOVEMENT_MOB_NAME,
                " moves into the room from the west." to MudColorRole.MOVEMENT_TEXT,
            ),
            enter,
        )
    }

    @Test
    fun `who formatter aligns reputation, names, 30-char class title, and guild under headings with colors`() {
        val entries = listOf(
            WhoEntry("s1", "Cole Knower", 10, "Human", "Cleric", "Anvil Saint", "Meatshields", "1/1", 1, "Square", "town", evilPoints = 160),
            WhoEntry("s2", "Abe Simpson", 10, "Human", "Mystic", "Iron Oracle", "Nerds", "1/1", 1, "Square", "town", evilPoints = -100),
            WhoEntry("s3", "Arnyric Redward", 10, "Human", "Mage", "Clad Enchanter", null, "1/1", 1, "Square", "town", evilPoints = 50),
            WhoEntry("s4", "Alen Silverborn", 10, "Human", "Thief", "Cutthroat", null, "1/1", 1, "Square", "town", evilPoints = 0),
            WhoEntry("s5", "Dark Fiend", 10, "Human", "Warlock", "Necromancer", null, "1/1", 1, "Square", "town", evilPoints = 250),
            WhoEntry("s6", "Shady Rogue", 10, "Human", "Thief", "Cutthroat", null, "1/1", 1, "Square", "town", evilPoints = 100),
        )

        val lines = WhoFormatter.formatWhoLines(entries)
        val header = lines[0].joinToString("") { it.first }
        val guildHeaderCol = header.indexOf("Guild")
        assertEquals(WhoFormatter.GUILD_COL_START, guildHeaderCol)

        // First adventurer row (alphabetical: Abe Simpson)
        val abeSegments = lines[3]
        assertTrue(abeSegments.any { it.first == "Good" && it.second == MudColorRole.WHO_REP_GOOD })
        val abeLine = abeSegments.joinToString("") { it.first }
        assertEquals(guildHeaderCol, abeLine.indexOf("of Nerds"))

        // Check reputation roles for Criminal, Outlaw, Fiend, Seedy
        val allSegments = lines.drop(3).flatten()
        assertTrue(allSegments.any { it.first == "Criminal" && it.second == MudColorRole.WHO_REP_CRIMINAL })
        assertTrue(allSegments.any { it.first == "Outlaw" && it.second == MudColorRole.WHO_REP_OUTLAW })
        assertTrue(allSegments.any { it.first == "Fiend" && it.second == MudColorRole.WHO_REP_FIEND })
        assertTrue(allSegments.any { it.first == "Seedy" && it.second == MudColorRole.WHO_REP_SEEDY })
    }

    @Test
    fun `safe room policy uses RoomAttributes PROTECTED bitmask from content rooms`() {
        val earthenTomb = RoomData("1/142", 1, 142, "Earthen Tomb", "graveyard", 0, 0, 0, emptyList(), emptyMap(), attributes = RoomAttributes.PROTECTED)
        val bankVault = RoomData("1/41", 1, 41, "Bank Vault", "town", 0, 0, 0, emptyList(), emptyMap(), attributes = RoomAttributes.PROTECTED or RoomAttributes.PATROL)
        val gangHouse = RoomData("1/1809", 1, 1809, "Gang House", "town", 0, 0, 0, emptyList(), emptyMap(), attributes = RoomAttributes.PROTECTED or RoomAttributes.CLEAR)
        val townSquare = RoomData("1/224", 1, 224, "Town Square", "town", 0, 0, 0, emptyList(), emptyMap(), attributes = RoomAttributes.PATROL)
        val regularRoad = RoomData("1/1383", 1, 1383, "Main Road", "road", 0, 0, 0, emptyList(), emptyMap(), attributes = RoomAttributes.NONE)

        assertTrue(SafeRoomPolicy.isSafeRoom(earthenTomb))
        assertTrue(SafeRoomPolicy.isSafeRoom(bankVault))
        assertTrue(SafeRoomPolicy.isSafeRoom(gangHouse))
        assertFalse(SafeRoomPolicy.isSafeRoom(townSquare))
        assertFalse(SafeRoomPolicy.isSafeRoom(regularRoad))
    }
}
