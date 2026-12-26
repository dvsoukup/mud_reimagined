package com.mudreimagined.features.world.tick

import com.mudreimagined.features.world.navigation.DefaultWorldNavigationService
import com.mudreimagined.features.world.navigation.MoveOutcome
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.WorldRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [MovementSpeedCalculator], [MovementCooldownTracker], and navigation cooldown enforcement.
 */
class MovementSpeedCalculatorTest {

    companion object {
        private const val SESSION_ID = "move-sess-1"
        private const val ROOM_A = "1/1382"
        private const val ROOM_B = "1/1383"
        private const val START_TIME_MS = 10_000L
    }

    private class TwoRoomWorldRepository : WorldRepository {
        private val rooms = mapOf(
            ROOM_A to RoomData(
                id = ROOM_A,
                mapNumber = 1,
                roomNumber = 1382,
                name = "Gate",
                biome = "silvermere",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf("E" to RoomExitData("E", ROOM_B, 1, isDoor = false)),
            ),
            ROOM_B to RoomData(
                id = ROOM_B,
                mapNumber = 1,
                roomNumber = 1383,
                name = "Road",
                biome = "road",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf("W" to RoomExitData("W", ROOM_A, 1, isDoor = false)),
            ),
        )

        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
    }

    /**
     * Verifies baseline cooldown is exactly 3000ms at 60 agility and normal encumbrance (<= 33%).
     */
    @Test
    fun `baseline cooldown is 3000ms at 60 agility and normal encumbrance`() {
        val calc = MovementSpeedCalculator()
        assertEquals(3_000L, calc.calculateCooldownMs(agility = 60, encumbrancePercent = 0))
        assertEquals(3_000L, calc.calculateCooldownMs(agility = 60, encumbrancePercent = 20))
        assertEquals(3_000L, calc.calculateCooldownMs(agility = 60, encumbrancePercent = 33))
    }

    /**
     * Verifies non-heavy encumbrance is capped at 3000ms while Heavy encumbrance (>= 67%)
     * always forces 4000ms regardless of agility, quickness, or haste.
     */
    @Test
    fun `heavy encumbrance forces 4000ms no matter what while non-heavy caps at 3000ms`() {
        val calc = MovementSpeedCalculator()
        val fastNormal = calc.calculateCooldownMs(agility = 100, encumbrancePercent = 20)
        val fastMedium = calc.calculateCooldownMs(agility = 100, encumbrancePercent = 60)
        val lowAgiMedium = calc.calculateCooldownMs(agility = 20, encumbrancePercent = 66)
        val heavyBaseline = calc.calculateCooldownMs(agility = 60, encumbrancePercent = 67)
        val heavyMaxAgiAndHaste = calc.calculateCooldownMs(
            agility = 200,
            encumbrancePercent = 85,
            modifiers = MovementModifiers(quicknessBonusPercent = 30, hasHaste = true),
        )

        assertTrue(fastMedium > fastNormal, "Expected medium encumbrance ($fastMedium) > normal ($fastNormal)")
        assertEquals(3_000L, lowAgiMedium, "Non-heavy movement cooldown should cap at 3000ms")
        assertEquals(4_000L, heavyBaseline, "Heavy encumbrance (>= 67%) should be 4000ms")
        assertEquals(4_000L, heavyMaxAgiAndHaste, "Heavy encumbrance should remain 4000ms even with high agility, quickness, and haste")
    }

    /**
     * Verifies higher agility reduces movement cooldown while non-heavy slow agility caps at 3000ms.
     */
    @Test
    fun `agility dynamically speeds up movement while non-heavy caps at 3000ms`() {
        val calc = MovementSpeedCalculator()
        val fast = calc.calculateCooldownMs(agility = 100, encumbrancePercent = 10)
        val baseline = calc.calculateCooldownMs(agility = 60, encumbrancePercent = 10)
        val slow = calc.calculateCooldownMs(agility = 20, encumbrancePercent = 10)

        assertEquals(2_000L, fast)
        assertEquals(3_000L, baseline)
        assertEquals(3_000L, slow)
    }

    /**
     * Verifies computed cooldowns are always clamped to configured minimum and maximum bounds.
     */
    @Test
    fun `cooldown is clamped to min and max bounds`() {
        val calc = MovementSpeedCalculator()
        val extremeFast = calc.calculateCooldownMs(agility = 300, encumbrancePercent = 0)
        val extremeSlowNonHeavy = calc.calculateCooldownMs(agility = 0, encumbrancePercent = 50)
        val extremeHeavy = calc.calculateCooldownMs(agility = 0, encumbrancePercent = 150)

        assertEquals(MovementSpeedCalculator.DEFAULT_MIN_COOLDOWN_MS, extremeFast)
        assertEquals(MovementSpeedCalculator.DEFAULT_MAX_COOLDOWN_MS, extremeSlowNonHeavy)
        assertEquals(MovementSpeedCalculator.HEAVY_FIXED_COOLDOWN_MS, extremeHeavy)
    }

    /**
     * Verifies [MovementCooldownTracker] enforces cooldowns, respects clock advancement, and supports bypass toggles.
     */
    @Test
    fun `navigation enforces movement cooldown and supports bypass toggle`() {
        var nowMs = START_TIME_MS
        val tracker = MovementCooldownTracker(clock = { nowMs }, enabled = true)
        val nav = DefaultWorldNavigationService(
            worldRepository = TwoRoomWorldRepository(),
            movementSpeedCalculator = MovementSpeedCalculator(),
            movementCooldownTracker = tracker,
        )

        nav.enterWorld(SESSION_ID, ROOM_A)

        // First move succeeds and sets 3000ms cooldown
        val firstMove = nav.move(SESSION_ID, "E")
        assertIs<MoveOutcome.Success>(firstMove)
        assertEquals(START_TIME_MS + 3_000L, tracker.getNextAllowedMoveAtMs(SESSION_ID))

        // Immediate second move is denied due to cooldown
        nowMs += 1_000L
        val tooFast = nav.move(SESSION_ID, "W")
        assertIs<MoveOutcome.Denied>(tooFast)
        assertTrue(tooFast.denied.reason.contains("too fast", ignoreCase = true))

        // Bypass flag (e.g. sysop teleport / test) succeeds even during cooldown
        val bypassed = nav.move(SESSION_ID, "W", bypassCooldown = true)
        assertIs<MoveOutcome.Success>(bypassed)

        // After cooldown elapses, normal move succeeds again
        nowMs += 2_000L
        val afterCooldown = nav.move(SESSION_ID, "E")
        assertIs<MoveOutcome.Success>(afterCooldown)

        // Disabling tracker allows immediate consecutive moves
        tracker.enabled = false
        val disabledMove = nav.move(SESSION_ID, "W")
        assertIs<MoveOutcome.Success>(disabledMove)
    }

    /**
     * Verifies special status effects (Haste, Slow) and quickness gear (e.g., brown leather boots)
     * adjust movement cooldown speed accurately.
     */
    @Test
    fun `quickness boots and haste speed up movement while slow debuff slows it down`() {
        val calc = MovementSpeedCalculator()
        val baseline = calc.calculateCooldownMs(agility = 60, encumbrancePercent = 20)
        val withBoots = calc.calculateCooldownMs(
            agility = 60,
            encumbrancePercent = 20,
            modifiers = MovementModifiers(quicknessBonusPercent = 15),
        )
        val withHasteAndBoots = calc.calculateCooldownMs(
            agility = 60,
            encumbrancePercent = 20,
            modifiers = MovementModifiers(quicknessBonusPercent = 15, hasHaste = true),
        )
        val withSlow = calc.calculateCooldownMs(
            agility = 100,
            encumbrancePercent = 20,
            modifiers = MovementModifiers(isSlowed = true),
        )
        val fastBaseline = calc.calculateCooldownMs(agility = 100, encumbrancePercent = 20)

        assertTrue(withBoots < baseline, "Quickness boots ($withBoots ms) should be faster than baseline ($baseline ms)")
        assertTrue(withHasteAndBoots < withBoots, "Haste + boots ($withHasteAndBoots ms) should be faster than boots alone ($withBoots ms)")
        assertTrue(withSlow > fastBaseline, "Slow debuff ($withSlow ms) should be slower than fast baseline ($fastBaseline ms)")
        assertTrue(withSlow <= MovementSpeedCalculator.DEFAULT_MAX_COOLDOWN_MS, "Non-heavy slow debuff should still cap at 3000ms")
    }
}
