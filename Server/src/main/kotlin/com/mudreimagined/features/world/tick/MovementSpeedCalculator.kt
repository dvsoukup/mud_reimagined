package com.mudreimagined.features.world.tick

import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.magic.SpellEffectKind
import com.mudreimagined.shared.config.RealmGameplayConfig
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

/**
 * Special status-effect and equipment modifiers that alter room-to-room movement speed.
 *
 * @property quicknessBonusPercent Sum of percentage speed bonuses from equipped gear (e.g., brown leather boots).
 * @property hasHaste Whether a Haste / Quickness / Swiftness beneficial buff is active.
 * @property isSlowed Whether a Slow / Snare debuff is active.
 */
data class MovementModifiers(
    val quicknessBonusPercent: Int = 0,
    val hasHaste: Boolean = false,
    val isSlowed: Boolean = false,
)

/**
 * Calculates dynamic room-to-room movement cooldowns based on character agility and encumbrance.
 *
 * Baseline cadence is ~1 room per 3 seconds ([DEFAULT_BASE_MOVEMENT_INTERVAL_MS]) at
 * [BASELINE_AGILITY] agility and normal encumbrance (<= [NORMAL_ENCUMBRANCE_MAX_PERCENT]%).
 * Higher agility speeds movement up; encumbrance above [NORMAL_ENCUMBRANCE_MAX_PERCENT]% slows
 * movement down linearly up to [MAX_ENCUMBRANCE_SLOWDOWN_MULTIPLIER]x at 100% encumbrance.
 * All results are clamped to [[minCooldownMs], [maxCooldownMs]].
 *
 * @property baseIntervalMs Baseline movement cooldown in milliseconds at 60 agility and <= 33% encumbrance.
 * @property minCooldownMs Lower clamp bound for computed movement cooldowns in milliseconds.
 * @property maxCooldownMs Upper clamp bound for computed movement cooldowns in milliseconds.
 */
class MovementSpeedCalculator(
    private val baseIntervalMs: Long = RealmGameplayConfig.DEFAULT_BASE_MOVEMENT_INTERVAL_MS,
    private val minCooldownMs: Long = DEFAULT_MIN_COOLDOWN_MS,
    private val maxCooldownMs: Long = DEFAULT_MAX_COOLDOWN_MS,
    private val heavyCooldownMs: Long = HEAVY_FIXED_COOLDOWN_MS,
) {
    /**
     * Computes the movement cooldown in milliseconds for the given [agility], [encumbrancePercent],
     * and special [modifiers] (quickness gear, Haste, Slow).
     *
     * Rules:
     * - When Heavy encumbrance (>= [HEAVY_ENCUMBRANCE_THRESHOLD_PERCENT]%), movement cooldown is
     *   fixed at [heavyCooldownMs] (4,000ms) regardless of agility, quickness, or buffs.
     * - Otherwise (None/Light/Medium encumbrance), movement cooldown scales dynamically with
     *   agility, encumbrance, and quickness/haste/slow modifiers, capped at [maxCooldownMs] (3,000ms).
     */
    fun calculateCooldownMs(
        agility: Int,
        encumbrancePercent: Int,
        modifiers: MovementModifiers = MovementModifiers(),
    ): Long {
        // Heavy encumbrance always enforces a flat 4-second movement cooldown no matter what.
        if (encumbrancePercent >= HEAVY_ENCUMBRANCE_THRESHOLD_PERCENT) {
            return heavyCooldownMs
        }

        val agilityDelta = agility - BASELINE_AGILITY
        val agilityAdjustedMs = (baseIntervalMs - (agilityDelta * AGILITY_MS_PER_POINT)).toDouble()

        val clampedEncumbrance = encumbrancePercent.coerceIn(MIN_ENCUMBRANCE_PERCENT, HEAVY_ENCUMBRANCE_THRESHOLD_PERCENT - 1)
        val encumbranceMultiplier = if (clampedEncumbrance <= NORMAL_ENCUMBRANCE_MAX_PERCENT) {
            NORMAL_ENCUMBRANCE_MULTIPLIER
        } else {
            val excessRatio = (clampedEncumbrance - NORMAL_ENCUMBRANCE_MAX_PERCENT).toDouble() /
                MEDIUM_ENCUMBRANCE_SPAN.toDouble()
            NORMAL_ENCUMBRANCE_MULTIPLIER + (excessRatio * MEDIUM_ENCUMBRANCE_MAX_SLOWDOWN)
        }

        val baseCooldownMs = (agilityAdjustedMs * encumbranceMultiplier).roundToLong()

        var speedBonusPct = modifiers.quicknessBonusPercent
        if (modifiers.hasHaste) speedBonusPct += HASTE_SPEED_BONUS_PERCENT
        if (modifiers.isSlowed) speedBonusPct -= SLOW_SPEED_PENALTY_PERCENT

        if (speedBonusPct == 0) {
            return baseCooldownMs.coerceIn(minCooldownMs, maxCooldownMs)
        }

        val speedFactor = (1.0 + (speedBonusPct / PERCENT_DIVISOR)).coerceIn(MIN_SPEED_FACTOR, MAX_SPEED_FACTOR)
        val effectiveMinMs = if (speedBonusPct > 0) MIN_BOOSTED_COOLDOWN_MS else minCooldownMs
        return (baseCooldownMs / speedFactor).roundToLong().coerceIn(effectiveMinMs, maxCooldownMs)
    }

    companion object {
        const val DEFAULT_BASE_MOVEMENT_INTERVAL_MS = RealmGameplayConfig.DEFAULT_BASE_MOVEMENT_INTERVAL_MS
        const val BASELINE_AGILITY = 60
        const val NORMAL_ENCUMBRANCE_MAX_PERCENT = 33
        const val HEAVY_ENCUMBRANCE_THRESHOLD_PERCENT = 67
        const val MIN_ENCUMBRANCE_PERCENT = 0
        const val MAX_ENCUMBRANCE_PERCENT = 100
        const val MEDIUM_ENCUMBRANCE_SPAN = HEAVY_ENCUMBRANCE_THRESHOLD_PERCENT - NORMAL_ENCUMBRANCE_MAX_PERCENT
        const val NORMAL_ENCUMBRANCE_MULTIPLIER = 1.0
        const val MEDIUM_ENCUMBRANCE_MAX_SLOWDOWN = 0.25
        const val AGILITY_MS_PER_POINT = 25L
        const val DEFAULT_MIN_COOLDOWN_MS = 1_000L
        const val MIN_BOOSTED_COOLDOWN_MS = 500L
        const val DEFAULT_MAX_COOLDOWN_MS = 2_500L
        const val HEAVY_FIXED_COOLDOWN_MS = 4_000L
        const val HASTE_SPEED_BONUS_PERCENT = 25
        const val SLOW_SPEED_PENALTY_PERCENT = 35
        const val DEFAULT_QUICKNESS_BOOTS_BONUS_PERCENT = 15
        private const val PERCENT_DIVISOR = 100.0
        private const val MIN_SPEED_FACTOR = 0.45
        private const val MAX_SPEED_FACTOR = 2.5

        /**
         * Resolves movement speed modifiers from a player's active status effects and equipped gear
         * (e.g., Haste/Quickness buffs, Slow debuffs, and quickness items such as brown leather boots).
         */
        fun resolveModifiers(player: PlayerCharacter): MovementModifiers {
            var hasHaste = false
            var isSlowed = false
            for (eff in player.activeSpells) {
                val lower = eff.name.lowercase()
                if (eff.effectKind == SpellEffectKind.BUFF_HASTE ||
                    lower.contains("haste") || lower.contains("quickness") || lower.contains("swift")
                ) {
                    hasHaste = true
                }
                if (eff.effectKind == SpellEffectKind.DEBUFF_SLOW ||
                    lower.contains("slow") || lower.contains("snare")
                ) {
                    isSlowed = true
                }
            }

            var quicknessPct = 0
            for (item in player.equipped.values) {
                val explicitBonus = (item.template.statBonuses["QUICKNESS"] ?: 0) +
                    (item.template.statBonuses["SPEED"] ?: 0)
                if (explicitBonus != 0) {
                    quicknessPct += explicitBonus
                } else {
                    val lowerName = item.template.name.lowercase()
                    if (lowerName.contains("brown leather boots") ||
                        lowerName.contains("boots of speed") ||
                        lowerName.contains("quickness") ||
                        lowerName.contains("swiftness")
                    ) {
                        quicknessPct += DEFAULT_QUICKNESS_BOOTS_BONUS_PERCENT
                    }
                }
            }

            return MovementModifiers(
                quicknessBonusPercent = quicknessPct,
                hasHaste = hasHaste,
                isSlowed = isSlowed,
            )
        }
    }
}

/**
 * Tracks per-session movement cooldown deadlines (`nextAllowedMoveAtMs`) so players cannot
 * traverse rooms faster than their computed movement speed permits.
 *
 * Supports an [enabled] toggle so unit tests or sysop/admin tools can bypass enforcement cleanly.
 *
 * @property clock Time source returning current epoch milliseconds (injectable for deterministic tests).
 * @property enabled Whether movement cooldown enforcement is currently active.
 */
class MovementCooldownTracker(
    private val clock: () -> Long = System::currentTimeMillis,
    @Volatile var enabled: Boolean = true,
) {
    private val nextAllowedMoveAtMs = ConcurrentHashMap<String, Long>()

    /**
     * Returns the remaining cooldown duration in milliseconds for [sessionId], or `0L` if movement is allowed.
     *
     * @param sessionId Active player session identifier.
     * @param nowMs Current epoch timestamp in milliseconds.
     * @return Remaining milliseconds until the next move is permitted, or `0L` when ready or disabled.
     */
    fun remainingCooldownMs(sessionId: String, nowMs: Long = clock()): Long {
        if (!enabled) return NO_COOLDOWN_MS
        val allowedAt = nextAllowedMoveAtMs[sessionId] ?: return NO_COOLDOWN_MS
        return (allowedAt - nowMs).coerceAtLeast(NO_COOLDOWN_MS)
    }

    /**
     * Returns the absolute epoch timestamp when [sessionId] may next move, or `0L` if none is recorded.
     *
     * @param sessionId Active player session identifier.
     * @return Recorded `nextAllowedMoveAtMs` value or `0L`.
     */
    fun getNextAllowedMoveAtMs(sessionId: String): Long =
        nextAllowedMoveAtMs[sessionId] ?: NO_COOLDOWN_MS

    /**
     * Records a completed move for [sessionId] and sets its next allowed move deadline.
     *
     * @param sessionId Active player session identifier.
     * @param cooldownMs Cooldown duration in milliseconds for the completed move.
     * @param nowMs Current epoch timestamp in milliseconds.
     * @return The newly recorded `nextAllowedMoveAtMs` epoch timestamp.
     */
    fun recordMove(sessionId: String, cooldownMs: Long, nowMs: Long = clock()): Long {
        val nextAt = nowMs + cooldownMs.coerceAtLeast(NO_COOLDOWN_MS)
        nextAllowedMoveAtMs[sessionId] = nextAt
        return nextAt
    }

    /**
     * Removes any tracked cooldown state for [sessionId] (e.g., on disconnect or sysop teleport).
     *
     * @param sessionId Active player session identifier.
     */
    fun clearSession(sessionId: String) {
        nextAllowedMoveAtMs.remove(sessionId)
    }

    /**
     * Clears all tracked session cooldowns.
     */
    fun clearAll() {
        nextAllowedMoveAtMs.clear()
    }

    companion object {
        const val NO_COOLDOWN_MS = 0L
    }
}
