package com.mudreimagined.features.world.tick

import com.mudreimagined.shared.config.RealmGameplayConfig
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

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
) {
    /**
     * Computes the movement cooldown in milliseconds for the given [agility] and [encumbrancePercent].
     *
     * @param agility Effective character agility stat.
     * @param encumbrancePercent Current carried weight percentage (`0..100+`).
     * @return Movement cooldown duration in milliseconds, clamped to [[minCooldownMs], [maxCooldownMs]].
     */
    fun calculateCooldownMs(agility: Int, encumbrancePercent: Int): Long {
        val agilityDelta = agility - BASELINE_AGILITY
        val agilityAdjustedMs = (baseIntervalMs - (agilityDelta * AGILITY_MS_PER_POINT)).toDouble()

        val clampedEncumbrance = encumbrancePercent.coerceIn(MIN_ENCUMBRANCE_PERCENT, MAX_ENCUMBRANCE_PERCENT)
        val encumbranceMultiplier = if (clampedEncumbrance <= NORMAL_ENCUMBRANCE_MAX_PERCENT) {
            NORMAL_ENCUMBRANCE_MULTIPLIER
        } else {
            val excessRatio = (clampedEncumbrance - NORMAL_ENCUMBRANCE_MAX_PERCENT).toDouble() /
                ENCUMBRANCE_SCALING_SPAN.toDouble()
            NORMAL_ENCUMBRANCE_MULTIPLIER + (excessRatio * (MAX_ENCUMBRANCE_SLOWDOWN_MULTIPLIER - NORMAL_ENCUMBRANCE_MULTIPLIER))
        }

        val rawCooldownMs = (agilityAdjustedMs * encumbranceMultiplier).roundToLong()
        return rawCooldownMs.coerceIn(minCooldownMs, maxCooldownMs)
    }

    companion object {
        const val DEFAULT_BASE_MOVEMENT_INTERVAL_MS = RealmGameplayConfig.DEFAULT_BASE_MOVEMENT_INTERVAL_MS
        const val BASELINE_AGILITY = 60
        const val NORMAL_ENCUMBRANCE_MAX_PERCENT = 33
        const val MIN_ENCUMBRANCE_PERCENT = 0
        const val MAX_ENCUMBRANCE_PERCENT = 100
        const val ENCUMBRANCE_SCALING_SPAN = MAX_ENCUMBRANCE_PERCENT - NORMAL_ENCUMBRANCE_MAX_PERCENT
        const val NORMAL_ENCUMBRANCE_MULTIPLIER = 1.0
        const val MAX_ENCUMBRANCE_SLOWDOWN_MULTIPLIER = 2.0
        const val AGILITY_MS_PER_POINT = 25L
        const val DEFAULT_MIN_COOLDOWN_MS = 1_000L
        const val DEFAULT_MAX_COOLDOWN_MS = 8_000L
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
