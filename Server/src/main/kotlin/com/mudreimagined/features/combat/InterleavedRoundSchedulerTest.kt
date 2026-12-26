package com.mudreimagined.features.combat

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [InterleavedRoundScheduler] (F-010.4) covering mixed swing interleaving,
 * full round swing-count guarantees, agility/encumbrance first-strike skew, priority bands,
 * and energy-budgeted swing count calculation.
 */
class InterleavedRoundSchedulerTest {

    companion object {
        private const val ROUND_DURATION_MS = 4_000L
        private const val STATISTICAL_TRIALS = 2_000
        private const val DETERMINISTIC_SEED = 2026
        private const val HIGH_AGILITY = 95
        private const val LOW_AGILITY = 20
        private const val LIGHT_ENCUMBRANCE = 5
        private const val HEAVY_ENCUMBRANCE = 90
        private const val NEUTRAL_AGILITY = 50
        private const val NEUTRAL_ENCUMBRANCE = 30
        private const val MIN_EXPECTED_FAST_FIRST_STRIKE_RATE = 0.62
        private const val MAX_EXPECTED_FAST_FIRST_STRIKE_RATE = 0.92
    }

    /**
     * Verifies every active combatant receives its full planned swing count with strictly
     * ascending swing indices within the 4-second round window.
     */
    @Test
    fun `scheduleRound guarantees full swing count and ascending swing indices for every combatant`() {
        val scheduler = InterleavedRoundScheduler()
        val combatants = listOf(
            PlannedCombatantRound("player-1", CombatantKind.PLAYER, swingCount = 4, agility = 75, encumbrancePercent = 15),
            PlannedCombatantRound("player-2", CombatantKind.PLAYER, swingCount = 2, agility = 55, encumbrancePercent = 40),
            PlannedCombatantRound("mob-1", CombatantKind.MONSTER, swingCount = 3, agility = 60, encumbrancePercent = 25),
            PlannedCombatantRound("mob-idle", CombatantKind.MONSTER, swingCount = 0, agility = 50, encumbrancePercent = 25),
        )

        val schedule = scheduler.scheduleRound(combatants, ROUND_DURATION_MS, Random(DETERMINISTIC_SEED))

        assertEquals(9, schedule.size)
        val byActor = schedule.groupBy { it.actorId }
        assertEquals(listOf(0, 1, 2, 3), byActor["player-1"]!!.map { it.swingIndex })
        assertEquals(listOf(0, 1), byActor["player-2"]!!.map { it.swingIndex })
        assertEquals(listOf(0, 1, 2), byActor["mob-1"]!!.map { it.swingIndex })
        assertTrue("mob-idle" !in byActor)
        assertTrue(schedule.all { it.roundOffsetMs in 0L..ROUND_DURATION_MS })
    }

    /**
     * Verifies multi-swing combatants are interleaved across the round rather than executing
     * all swings of one actor back-to-back.
     */
    @Test
    fun `scheduleRound interleaves swings across combatants instead of clustering back-to-back`() {
        val scheduler = InterleavedRoundScheduler()
        val combatants = listOf(
            PlannedCombatantRound("player-1", CombatantKind.PLAYER, swingCount = 4, agility = NEUTRAL_AGILITY, encumbrancePercent = NEUTRAL_ENCUMBRANCE),
            PlannedCombatantRound("mob-1", CombatantKind.MONSTER, swingCount = 4, agility = NEUTRAL_AGILITY, encumbrancePercent = NEUTRAL_ENCUMBRANCE),
        )

        val rng = Random(DETERMINISTIC_SEED)
        var interleavedRounds = 0
        repeat(50) {
            val schedule = scheduler.scheduleRound(combatants, ROUND_DURATION_MS, rng)
            val actors = schedule.map { it.actorId }
            val firstHalfActors = actors.take(4).toSet()
            val secondHalfActors = actors.drop(4).toSet()
            // Because swings are distributed across 4 even windows, both combatants must appear in both halves
            if (firstHalfActors.size == 2 && secondHalfActors.size == 2) {
                interleavedRounds++
            }
        }
        assertEquals(50, interleavedRounds, "Multi-swing combatants should always interleave across round halves")
    }

    /**
     * Verifies ordering is mostly RNG while statistically skewed toward earlier/first strikes
     * for combatants with higher agility and lighter encumbrance.
     */
    @Test
    fun `higher agility and lighter encumbrance statistically skew first strike while remaining RNG`() {
        val scheduler = InterleavedRoundScheduler()
        val fastLight = PlannedCombatantRound(
            actorId = "agile-rogue",
            kind = CombatantKind.PLAYER,
            swingCount = 2,
            agility = HIGH_AGILITY,
            encumbrancePercent = LIGHT_ENCUMBRANCE,
        )
        val slowHeavy = PlannedCombatantRound(
            actorId = "heavy-ogre",
            kind = CombatantKind.MONSTER,
            swingCount = 2,
            agility = LOW_AGILITY,
            encumbrancePercent = HEAVY_ENCUMBRANCE,
        )

        val rng = Random(DETERMINISTIC_SEED)
        var fastFirstCount = 0
        repeat(STATISTICAL_TRIALS) {
            val schedule = scheduler.scheduleRound(listOf(fastLight, slowHeavy), ROUND_DURATION_MS, rng)
            if (schedule.first().actorId == "agile-rogue") {
                fastFirstCount++
            }
        }

        val fastFirstRate = fastFirstCount.toDouble() / STATISTICAL_TRIALS.toDouble()
        assertTrue(
            fastFirstRate >= MIN_EXPECTED_FAST_FIRST_STRIKE_RATE,
            "High agility + light encumbrance should strongly favor first strike, got rate=$fastFirstRate",
        )
        assertTrue(
            fastFirstRate <= MAX_EXPECTED_FAST_FIRST_STRIKE_RATE,
            "Ordering should remain mostly RNG (not 100% deterministic), got rate=$fastFirstRate",
        )
    }

    /**
     * Verifies opener priority band (e.g., backstab) executes before standard round swings.
     */
    @Test
    fun `opener priority band executes before standard combatants`() {
        val scheduler = InterleavedRoundScheduler()
        val opener = PlannedCombatantRound(
            actorId = "backstabber",
            kind = CombatantKind.PLAYER,
            swingCount = 1,
            agility = LOW_AGILITY,
            encumbrancePercent = HEAVY_ENCUMBRANCE,
            priorityBand = PlannedCombatantRound.OPENER_PRIORITY_BAND,
        )
        val standard = PlannedCombatantRound(
            actorId = "fast-mob",
            kind = CombatantKind.MONSTER,
            swingCount = 3,
            agility = HIGH_AGILITY,
            encumbrancePercent = LIGHT_ENCUMBRANCE,
            priorityBand = PlannedCombatantRound.STANDARD_PRIORITY_BAND,
        )

        val schedule = scheduler.scheduleRound(listOf(standard, opener), ROUND_DURATION_MS, Random(DETERMINISTIC_SEED))
        assertEquals("backstabber", schedule.first().actorId)
    }

    /**
     * Verifies energy-budgeted swing count calculation respects minimum 1 swing and max swing cap.
     */
    @Test
    fun `calculatePlannedSwings respects energy budget and swing caps`() {
        val scheduler = InterleavedRoundScheduler()
        assertEquals(1, scheduler.calculatePlannedSwings(availableEnergy = 100, effectiveEnergyPerSwing = 500))
        assertEquals(4, scheduler.calculatePlannedSwings(availableEnergy = 1_000, effectiveEnergyPerSwing = 250))
        assertEquals(
            InterleavedRoundScheduler.MAX_SWINGS_PER_ROUND,
            scheduler.calculatePlannedSwings(availableEnergy = 5_000, effectiveEnergyPerSwing = 200),
        )
    }
}
