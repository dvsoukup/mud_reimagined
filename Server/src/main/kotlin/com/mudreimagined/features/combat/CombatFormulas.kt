package com.mudreimagined.features.combat

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

enum class AttackKind(
    val accuracyMod: Int,
    val preRollDamagePct: Int,
    val postDrMultiplier: Int,
    val allowsCrit: Boolean,
) {
    NORMAL(0, 0, 1, true),
    PUNCH(0, 0, 1, true),
    KICK(0, 33, 1, true),
    JUMPKICK(0, 66, 1, true),
    BACKSTAB(0, 0, 1, false),
    BASH(-15, 10, 3, false),
    SMASH(-25, 20, 5, false),
}

enum class AttackOutcomeType {
    MISS,
    DODGED,
    GLANCED,
    HIT,
    CRITICAL,
}

data class AttackResult(
    val outcome: AttackOutcomeType,
    val damage: Int,
    val hitChance: Int,
)

/**
 * Pure MajorMUD combat resolution math (AC^2 / 140 hit curve, crit with diminishing returns,
 * post-hit skill dodge, DR/10 mitigation, glancing blows, and special attack modifiers).
 */
object CombatFormulas {

    fun resolveAttack(
        attackerAv: Int,
        defenderAc: Int,
        defenderDodge: Int,
        defenderDrTenths: Int,
        minDamage: Int,
        maxDamage: Int,
        critChance: Int,
        attackKind: AttackKind,
        attackerKnockedDown: Boolean = false,
        defenderKnockedDown: Boolean = false,
        rng: Random = Random,
    ): AttackResult {
        val effAv = if (attackerKnockedDown) max(0, attackerAv - 35) else attackerAv
        val effAc = if (defenderKnockedDown) max(0, defenderAc - 35) else defenderAc

        val scaledMin = (minDamage * (100 + attackKind.preRollDamagePct)) / 100
        val scaledMax = max(scaledMin, (maxDamage * (100 + attackKind.preRollDamagePct)) / 100)

        // 1. To-hit chance clamped [10, 99]
        val rawHitChance = when {
            defenderDodge < 0 && rng.nextInt(100) > defenderDodge + 100 -> 99
            attackKind == AttackKind.BACKSTAB -> effAv - (effAc / 2)
            else -> {
                val adjAv = max(0, effAv + attackKind.accuracyMod)
                val temp = (adjAv * adjAv) / 140
                if (temp <= 0) 5 else 100 - (((effAc + max(0, defenderDodge)) * (effAc + max(0, defenderDodge))) / temp)
            }
        }
        val hitChance = rawHitChance.coerceIn(10, 99)

        if (hitChance <= rng.nextInt(1, 100)) {
            return AttackResult(AttackOutcomeType.MISS, 0, hitChance)
        }

        // 2. Crit & damage roll
        val isCrit = attackKind.allowsCrit && rng.nextInt(100) < critChance
        val rolled = if (isCrit) {
            val lo = max(1, scaledMax * 2)
            val hi = max(lo, scaledMax * 4)
            rng.nextInt(lo, hi + 1)
        } else {
            val lo = max(1, scaledMin)
            val hi = max(lo, scaledMax)
            rng.nextInt(lo, hi + 1)
        }

        // 3. Post-hit skill dodge gate
        if (defenderDodge > 0 && effAv >= 9) {
            var dodgeChance = min(95, (defenderDodge * 10) / max(1, effAv / 8))
            if (attackKind == AttackKind.BACKSTAB) dodgeChance /= 5
            if (rng.nextInt(100) < dodgeChance) {
                return AttackResult(AttackOutcomeType.DODGED, 0, hitChance)
            }
        }

        // 4. DR subtraction & attack multiplier
        val mitigated = (rolled - (defenderDrTenths / 10)) * attackKind.postDrMultiplier
        if (mitigated < 1) {
            return AttackResult(AttackOutcomeType.GLANCED, 0, hitChance)
        }

        return AttackResult(
            outcome = if (isCrit) AttackOutcomeType.CRITICAL else AttackOutcomeType.HIT,
            damage = mitigated,
            hitChance = hitChance,
        )
    }

    fun calculateBackstabBounds(
        weaponMin: Int,
        weaponMax: Int,
        level: Int,
        stealth: Int,
        hasRaceStealthOnly: Boolean,
    ): Pair<Int, Int> {
        val bonus = (level * 2) + (stealth / 10)
        var minDmg = (weaponMin * 2) + bonus
        var maxDmg = (weaponMax * 2) + bonus
        if (hasRaceStealthOnly) {
            minDmg = (minDmg * 75) / 100
            maxDmg = (maxDmg * 75) / 100
        }
        minDmg = (minDmg * (level + 100)) / 100
        maxDmg = (maxDmg * (level + 100)) / 100
        return max(1, minDmg) to max(1, maxDmg)
    }

    fun calculateMysticUnarmedBounds(level: Int, kind: AttackKind): Pair<Int, Int> {
        val effLvl = min(level, 20)
        return when (kind) {
            AttackKind.PUNCH -> (effLvl / 4 + 2) to ((effLvl + 3) / 2 + 6)
            AttackKind.KICK -> (effLvl / 4 + 2) to (effLvl / 3 + 7)
            AttackKind.JUMPKICK -> (effLvl / 4 + 2) to (effLvl / 3 + 8)
            else -> 1 to 4
        }
    }
}
