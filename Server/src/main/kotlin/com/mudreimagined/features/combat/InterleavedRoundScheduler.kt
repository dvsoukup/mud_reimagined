package com.mudreimagined.features.combat

import com.mudreimagined.shared.config.RealmGameplayConfig
import kotlin.math.min
import kotlin.random.Random

/**
 * Distinguishes player combatants from monster combatants in a scheduled combat round.
 */
enum class CombatantKind {
    PLAYER,
    MONSTER,
}

/**
 * Planned combat round participation for a single actor (player or monster).
 *
 * @property actorId Unique identifier for the actor (player `sessionId` or monster `instanceId`).
 * @property kind Whether this combatant is a [CombatantKind.PLAYER] or [CombatantKind.MONSTER].
 * @property swingCount Total number of swings planned for this actor in the round (must be >= 0).
 * @property agility Actor's effective agility used to skew earlier/first-strike placement.
 * @property encumbrancePercent Actor's encumbrance percentage (0..100); lighter encumbrance skews earlier.
 * @property priorityBand Lower values execute in earlier priority bands (e.g., 0 for backstab opener, 1 for standard).
 */
data class PlannedCombatantRound(
    val actorId: String,
    val kind: CombatantKind,
    val swingCount: Int,
    val agility: Int,
    val encumbrancePercent: Int,
    val priorityBand: Int = STANDARD_PRIORITY_BAND,
) {
    companion object {
        const val OPENER_PRIORITY_BAND = 0
        const val STANDARD_PRIORITY_BAND = 1
    }
}

/**
 * A single scheduled swing within a coordinated combat round.
 *
 * @property actorId Unique identifier of the swinging combatant.
 * @property kind Whether the combatant is a player or monster.
 * @property swingIndex Zero-based index of this swing within the actor's round swings (`0 until totalPlannedSwings`).
 * @property totalPlannedSwings Total swings planned for this actor during the round.
 * @property roundOffsetMs Estimated offset in milliseconds from the start of the combat round.
 * @property sortKey Normalized ordering key within `[0.0, 1.0]` used to interleave swings.
 */
data class ScheduledSwing(
    val actorId: String,
    val kind: CombatantKind,
    val swingIndex: Int,
    val totalPlannedSwings: Int,
    val roundOffsetMs: Long,
    val sortKey: Double,
)

/**
 * Schedules and interleaves all active combatants' planned swings across a coordinated combat round (F-010.4).
 *
 * Rather than executing all of one combatant's swings back-to-back, each actor's `N` planned swings are
 * distributed across `N` even timeline windows across the round. Within each window, placement is primarily
 * RNG-driven with a bounded first-strike skew favoring higher agility and lighter encumbrance.
 *
 * Guarantees:
 * - Every combatant with `swingCount > 0` receives all `swingCount` scheduled swings in ascending `swingIndex` order.
 * - Multi-swing actors naturally interleave with other combatants across the round.
 * - Higher agility and lighter encumbrance statistically favor earlier/first strikes without becoming deterministic.
 */
class InterleavedRoundScheduler {

    companion object {
        const val ROUND_ENERGY_BUDGET = 1_000
        const val MAX_SWINGS_PER_ROUND = 6
        const val MIN_SWINGS_PER_ROUND = 1

        private const val BASELINE_AGILITY = 50
        private const val MAX_AGILITY_DELTA = 50
        private const val MIN_ENCUMBRANCE_PCT = 0
        private const val MAX_ENCUMBRANCE_PCT = 100
        private const val BASELINE_ENCUMBRANCE_PCT = 50

        // Relative contribution of agility vs. lightness of encumbrance to initiative skew
        private const val AGILITY_INITIATIVE_WEIGHT = 0.65
        private const val ENCUMBRANCE_INITIATIVE_WEIGHT = 0.35

        // Bounded skew magnitude relative to a swing window so RNG still dominates ordering
        private const val WINDOW_INITIATIVE_SKEW_FACTOR = 0.28
        private const val MIN_WINDOW_POSITION = 0.0
        private const val MAX_WINDOW_POSITION = 0.999999
        private const val MIN_NORMALIZED_KEY = 0.0
        private const val MAX_NORMALIZED_KEY = 1.0
    }

    /**
     * Computes how many swings a combatant earns in a round from their available energy pool
     * and per-swing effective energy cost.
     *
     * @param availableEnergy Current energy pool (typically refilled by 1,000 per 4-second round).
     * @param effectiveEnergyPerSwing Effective energy required per swing after weapon weight/speed, level, STR, AGI, and encumbrance.
     * @param maxSwings Hard cap on swings per round.
     * @return Number of planned swings in `[MIN_SWINGS_PER_ROUND, maxSwings]`.
     */
    fun calculatePlannedSwings(
        availableEnergy: Int,
        effectiveEnergyPerSwing: Int,
        maxSwings: Int = MAX_SWINGS_PER_ROUND,
    ): Int {
        val safeCost = effectiveEnergyPerSwing.coerceAtLeast(1)
        val safeEnergy = availableEnergy.coerceAtLeast(0)
        return min(maxSwings, safeEnergy / safeCost).coerceAtLeast(MIN_SWINGS_PER_ROUND)
    }

    /**
     * Produces an interleaved schedule of swings for all active combatants in a room for one combat round.
     *
     * @param combatants Active combatants participating in the room's combat round.
     * @param roundDurationMs Duration of the combat round in milliseconds (defaults to 4,000 ms).
     * @param rng Random generator for mostly-RNG interleaving (injectable for deterministic tests).
     * @return Ordered list of [ScheduledSwing]s ready for sequential execution.
     */
    fun scheduleRound(
        combatants: List<PlannedCombatantRound>,
        roundDurationMs: Long = RealmGameplayConfig.DEFAULT_COMBAT_ROUND_INTERVAL_MS,
        rng: Random = Random,
    ): List<ScheduledSwing> {
        val active = combatants.filter { it.swingCount > 0 }
        if (active.isEmpty()) return emptyList()

        val safeDurationMs = roundDurationMs.coerceAtLeast(1L)
        val entries = ArrayList<PrioritizedScheduledSwing>()

        for (combatant in active) {
            val swingCount = combatant.swingCount
            val initiativeScore = computeInitiativeScore(combatant.agility, combatant.encumbrancePercent)
            val windowSkew = initiativeScore * WINDOW_INITIATIVE_SKEW_FACTOR

            for (swingIdx in 0 until swingCount) {
                // Place swing within window [swingIdx / N, (swingIdx + 1) / N), skewed earlier by initiative
                val randomInWindow = rng.nextDouble()
                val skewedInWindow = (randomInWindow - windowSkew).coerceIn(MIN_WINDOW_POSITION, MAX_WINDOW_POSITION)
                val normalizedKey = ((swingIdx + skewedInWindow) / swingCount.toDouble())
                    .coerceIn(MIN_NORMALIZED_KEY, MAX_NORMALIZED_KEY)
                val offsetMs = (normalizedKey * safeDurationMs).toLong().coerceIn(0L, safeDurationMs)

                entries.add(
                    PrioritizedScheduledSwing(
                        priorityBand = combatant.priorityBand,
                        swing = ScheduledSwing(
                            actorId = combatant.actorId,
                            kind = combatant.kind,
                            swingIndex = swingIdx,
                            totalPlannedSwings = swingCount,
                            roundOffsetMs = offsetMs,
                            sortKey = normalizedKey,
                        ),
                    ),
                )
            }
        }

        // Sort by priority band first (e.g., openers), then by normalized interleaved timeline key
        entries.sortWith(
            compareBy<PrioritizedScheduledSwing> { it.priorityBand }
                .thenBy { it.swing.sortKey }
                .thenBy { it.swing.swingIndex }
                .thenBy { it.swing.actorId },
        )

        return entries.map { it.swing }
    }

    /**
     * Computes a bounded initiative score in `[-1.0, +1.0]` where positive values favor earlier strikes.
     *
     * Higher agility and lighter encumbrance yield higher scores.
     */
    internal fun computeInitiativeScore(agility: Int, encumbrancePercent: Int): Double {
        val agilityDelta = (agility - BASELINE_AGILITY).coerceIn(-MAX_AGILITY_DELTA, MAX_AGILITY_DELTA)
        val agilityComponent = agilityDelta / MAX_AGILITY_DELTA.toDouble()

        val clampedEncum = encumbrancePercent.coerceIn(MIN_ENCUMBRANCE_PCT, MAX_ENCUMBRANCE_PCT)
        val encumbranceComponent = (BASELINE_ENCUMBRANCE_PCT - clampedEncum) / BASELINE_ENCUMBRANCE_PCT.toDouble()

        return (AGILITY_INITIATIVE_WEIGHT * agilityComponent) + (ENCUMBRANCE_INITIATIVE_WEIGHT * encumbranceComponent)
    }

    private data class PrioritizedScheduledSwing(
        val priorityBand: Int,
        val swing: ScheduledSwing,
    )
}
