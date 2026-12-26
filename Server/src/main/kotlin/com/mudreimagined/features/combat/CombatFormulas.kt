package com.mudreimagined.features.combat

import com.mudreimagined.features.monsters.MonsterAttackSlot
import com.mudreimagined.features.monsters.MonsterInstance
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
    RANGED(0, 0, 1, true),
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
 * Result of a player flee roll against pursuing monsters in the room.
 *
 * @property succeeded Whether the player broke free without taking a parting swing.
 * @property fleeChancePercent Calculated percentage chance of escaping (clamped to `[15, 95]`).
 * @property pursuingMonster The monster that pursued (and gets a parting swing on failure), if any.
 */
data class FleeRollResult(
    val succeeded: Boolean,
    val fleeChancePercent: Int,
    val pursuingMonster: MonsterInstance?,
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

    private const val ADJACENT_ROOM_ACCURACY_PENALTY = 12
    private const val BASE_FLEE_CHANCE_PERCENT = 55
    private const val FLEE_BASELINE_AGILITY = 50
    private const val FLEE_AGILITY_DIVISOR = 2
    private const val FLEE_ENCUMBRANCE_DIVISOR = 2
    private const val FLEE_MONSTER_AGILITY_DIVISOR = 3
    private const val FLEE_MONSTER_FOLLOW_DIVISOR = 4
    private const val FLEE_EXTRA_MONSTER_PENALTY = 6
    private const val MIN_FLEE_CHANCE_PERCENT = 15
    private const val MAX_FLEE_CHANCE_PERCENT = 95
    private const val PERCENT_SCALE = 100

    /**
     * Resolves a ranged weapon attack (bow, crossbow, or thrown), applying a distance accuracy
     * penalty when firing into an adjacent room (`roomDistance > 0`).
     *
     * @param attackerAv Attacker's base attack value.
     * @param defenderAc Defender's armor class.
     * @param defenderDodge Defender's dodge rating.
     * @param defenderDrTenths Defender's damage resistance in tenths.
     * @param minDamage Minimum weapon damage after strength/stat modifiers.
     * @param maxDamage Maximum weapon damage after strength/stat modifiers.
     * @param critChance Attacker's critical hit percentage.
     * @param roomDistance Number of rooms between attacker and target (`0` = same room, `1` = adjacent room).
     * @param attackerKnockedDown Whether the attacker is currently knocked down.
     * @param defenderKnockedDown Whether the defender is currently knocked down.
     * @param rng Random number generator.
     * @return [AttackResult] describing the ranged hit outcome and damage.
     */
    fun resolveRangedAttack(
        attackerAv: Int,
        defenderAc: Int,
        defenderDodge: Int,
        defenderDrTenths: Int,
        minDamage: Int,
        maxDamage: Int,
        critChance: Int,
        roomDistance: Int = 0,
        attackerKnockedDown: Boolean = false,
        defenderKnockedDown: Boolean = false,
        rng: Random = Random,
    ): AttackResult {
        val distancePenalty = max(0, roomDistance) * ADJACENT_ROOM_ACCURACY_PENALTY
        val effectiveAv = max(0, attackerAv - distancePenalty)
        return resolveAttack(
            attackerAv = effectiveAv,
            defenderAc = defenderAc,
            defenderDodge = defenderDodge,
            defenderDrTenths = defenderDrTenths,
            minDamage = minDamage,
            maxDamage = maxDamage,
            critChance = critChance,
            attackKind = AttackKind.RANGED,
            attackerKnockedDown = attackerKnockedDown,
            defenderKnockedDown = defenderKnockedDown,
            rng = rng,
        )
    }

    /**
     * Plans the sequence of energy-budgeted [MonsterAttackSlot]s a monster executes during one combat round.
     *
     * Consumes from [MonsterInstance.roundEnergy] across the monster's configured attack slots up to
     * [maxSwings], always guaranteeing at least one attack slot.
     *
     * @param monster The monster whose round attacks are being planned.
     * @param maxSwings Maximum number of attacks allowed per round.
     * @return Ordered list of [MonsterAttackSlot]s to execute this round.
     */
    fun planMonsterAttackSlots(
        monster: MonsterInstance,
        maxSwings: Int = InterleavedRoundScheduler.MAX_SWINGS_PER_ROUND,
    ): List<MonsterAttackSlot> {
        val slots = monster.effectiveAttackSlots()
        if (slots.isEmpty()) return emptyList()

        val planned = mutableListOf<MonsterAttackSlot>()
        var remainingEnergy = monster.roundEnergy.coerceAtLeast(0)
        var slotIdx = 0

        while (planned.size < maxSwings) {
            val slot = slots[slotIdx % slots.size]
            val cost = slot.energyCost.coerceAtLeast(1)
            if (planned.isEmpty() || remainingEnergy >= cost) {
                planned.add(slot)
                remainingEnergy -= cost
                slotIdx++
                if (remainingEnergy <= 0) break
            } else {
                break
            }
        }
        return planned
    }

    /**
     * Resolves a flee attempt pitting the player's agility and encumbrance against the pursuit
     * capability of hostile or engaged monsters in the room.
     *
     * @param playerAgility Player's effective agility stat.
     * @param playerEncumbrancePercent Player's current encumbrance percentage (0..100).
     * @param monstersInRoom Active hostile or engaged monsters contesting the player's escape.
     * @param rng Random number generator.
     * @return [FleeRollResult] indicating escape success, computed chance, and the primary pursuer.
     */
    fun resolveFleeRoll(
        playerAgility: Int,
        playerEncumbrancePercent: Int,
        monstersInRoom: List<MonsterInstance>,
        rng: Random = Random,
    ): FleeRollResult {
        val livingMonsters = monstersInRoom.filter { it.isAlive }
        if (livingMonsters.isEmpty()) {
            return FleeRollResult(
                succeeded = true,
                fleeChancePercent = MAX_FLEE_CHANCE_PERCENT,
                pursuingMonster = null,
            )
        }

        val primaryPursuer = livingMonsters.maxByOrNull { it.followPercent + it.agility }!!
        val agilityBonus = (playerAgility - FLEE_BASELINE_AGILITY) / FLEE_AGILITY_DIVISOR
        val encumbrancePenalty = playerEncumbrancePercent.coerceIn(0, PERCENT_SCALE) / FLEE_ENCUMBRANCE_DIVISOR
        val pursuerAgilityPenalty = (primaryPursuer.agility - FLEE_BASELINE_AGILITY) / FLEE_MONSTER_AGILITY_DIVISOR
        val pursuerFollowPenalty = primaryPursuer.followPercent / FLEE_MONSTER_FOLLOW_DIVISOR
        val crowdPenalty = max(0, livingMonsters.size - 1) * FLEE_EXTRA_MONSTER_PENALTY

        val fleeChance = (
            BASE_FLEE_CHANCE_PERCENT +
                agilityBonus -
                encumbrancePenalty -
                pursuerAgilityPenalty -
                pursuerFollowPenalty -
                crowdPenalty
            ).coerceIn(MIN_FLEE_CHANCE_PERCENT, MAX_FLEE_CHANCE_PERCENT)

        val roll = rng.nextInt(PERCENT_SCALE)
        return FleeRollResult(
            succeeded = roll < fleeChance,
            fleeChancePercent = fleeChance,
            pursuingMonster = primaryPursuer,
        )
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
