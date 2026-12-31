package com.mudreimagined.features.character

import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.magic.MagerySchool
import com.mudreimagined.features.magic.SpellEffectKind
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure, server-authoritative MajorMUD character & progression formulas.
 */
object CharacterFormulas {

    // MajorMUD iterative XP progression ratio table (indices 0..25)
    private val EXP_RATIO_TABLE: List<Pair<Long, Long>> = listOf(
        1L to 1L,
        40L to 20L,
        44L to 24L, 44L to 24L,
        48L to 28L, 48L to 28L,
        52L to 32L, 52L to 32L,
        56L to 36L, 56L to 36L,
        60L to 40L, 60L to 40L,
        65L to 45L, 65L to 45L,
        70L to 50L, 70L to 50L,
        75L to 55L,
        50L to 40L, 50L to 40L, 50L to 40L, 50L to 40L,
        50L to 40L, 50L to 40L, 50L to 40L, 50L to 40L,
        23L to 20L,
    )

    fun calculateStartingHp(health: Int, race: RaceDefinition, charClass: ClassDefinition): Int {
        val raw = (health / 2) + charClass.minHits + max(0, charClass.hitDelta) + race.hpPerLevel + ((health - 50) / 16)
        return max(1, raw)
    }

    fun rollLevelUpHpGain(health: Int, prevLevel: Int, race: RaceDefinition, charClass: ClassDefinition, rng: Random = Random): Int {
        val rolled = rng.nextInt(charClass.minHits, charClass.minHits + max(0, charClass.hitDelta) + 1)
        val healthDelta = (((health - 50) * (prevLevel + 1)) / 16) - (((health - 50) * prevLevel) / 16)
        return max(1, rolled + race.hpPerLevel + healthDelta)
    }

    fun calculateMaxMana(level: Int, charClass: ClassDefinition): Int = when {
        charClass.magerySchool == MagerySchool.KAI -> max(0, level - 1)
        charClass.mageryLevel > 0 -> 6 + 2 * (charClass.mageryLevel * level)
        else -> 0
    }

    fun calculateSpellcasting(level: Int, stats: PrimaryStats, charClass: ClassDefinition): Int {
        if (charClass.magerySchool == MagerySchool.NONE) return 0
        val statBase = when (charClass.magerySchool) {
            MagerySchool.MAGE -> (3 * stats.intellect + stats.willpower) / 6
            MagerySchool.PRIEST -> (3 * stats.willpower + stats.intellect) / 6
            MagerySchool.DRUID -> (stats.intellect + stats.willpower) / 3
            MagerySchool.BARD -> (3 * stats.charm + stats.willpower) / 6
            MagerySchool.KAI -> (stats.willpower + stats.agility) / 3
            MagerySchool.NONE -> 0
        }
        return (2 * level) + statBase + (5 * charClass.mageryLevel)
    }

    fun calculatePerception(stats: PrimaryStats): Int =
        ((5 * stats.intellect) + (2 * stats.willpower) + stats.charm) / 8

    fun calculateMagicResist(player: PlayerCharacter, stats: PrimaryStats): Int {
        val itemMr = player.equipped.values.sumOf { it.template.statBonuses["MR"] ?: 0 }
        return ((3 * stats.willpower) + stats.intellect) / 4 + itemMr
    }

    fun calculateStealth(player: PlayerCharacter, stats: PrimaryStats): Int {
        val hasRace = player.race.hasRaceStealth
        val hasClass = player.charClass.hasClassStealth
        if (!hasRace && !hasClass) return 0
        val stealthLvl = if (player.level <= 15) player.level * 2 else player.level + 15
        var base = (stats.charm / 6) + (stats.agility / 4) + stealthLvl + (stats.intellect / 8) + 20
        if (hasRace && !hasClass) base -= 15
        if (hasRace && hasClass) base += 10
        return max(0, base)
    }

    private fun calculateSkillLevel(level: Int): Int =
        if (level <= 15) level else 15 + ((level - 15) / 2)

    fun calculateThievery(player: PlayerCharacter, stats: PrimaryStats): Int {
        val cls = player.charClass.name.lowercase()
        if (cls !in THIEVERY_CLASSES) return 0
        return max(0, (stats.agility + stats.intellect + stats.charm + (24 * calculateSkillLevel(player.level))) / 6)
    }

    fun calculateTraps(player: PlayerCharacter, stats: PrimaryStats): Int {
        val cls = player.charClass.name.lowercase()
        if (cls !in TRAPS_CLASSES) return 0
        return max(0, (stats.intellect + stats.agility + (2 * stats.charm) + (28 * calculateSkillLevel(player.level))) / 7)
    }

    fun calculatePicklocks(player: PlayerCharacter, stats: PrimaryStats): Int {
        val cls = player.charClass.name.lowercase()
        if (cls !in PICKLOCKS_CLASSES) return 0
        return max(0, (2 * (stats.agility + stats.intellect + (10 * calculateSkillLevel(player.level)))) / 7)
    }

    fun calculateTracking(player: PlayerCharacter, stats: PrimaryStats): Int {
        val cls = player.charClass.name.lowercase()
        if (cls !in TRACKING_CLASSES) return 0
        return max(0, ((2 * stats.intellect) + stats.willpower + stats.charm + (40 * calculateSkillLevel(player.level))) / 8)
    }

    fun calculateMartialArts(player: PlayerCharacter, stats: PrimaryStats): Int {
        val baseCrit = ((player.level / 10) +
            ((stats.intellect - 50) / 10) +
            ((stats.agility - 50) / 20) +
            ((stats.charm - 50) / 30)).coerceIn(1, 75)
        val base = baseCrit + (stats.charm / 10) + (stats.agility / 5) + (player.level / 5)
        return max(0, if (player.charClass.isMartialArtist) (base + player.level) * 2 else base)
    }

    fun calculateMaxEncumbrance(strength: Int): Int =
        if (strength <= 100) 48 * strength else (84 * strength) - 3600

    fun calculateCurrentEncumbrance(player: PlayerCharacter): Int {
        val invWeight = player.inventory.sumOf { it.totalWeight() }
        val eqWeight = player.equipped.values.sumOf { it.totalWeight() }
        val coinWeight = CurrencyHelper.breakdown(player.totalCopper).weight
        return invWeight + eqWeight + coinWeight
    }

    fun calculateEncumbrancePercent(current: Int, maxEncum: Int): Int {
        if (maxEncum <= 0) return 100
        return (current * 100) / maxEncum
    }

    fun encumbranceTier(encumPercent: Int): String = when {
        encumPercent < 15 -> "None"
        encumPercent < 33 -> "Light"
        encumPercent < 67 -> "Medium"
        else -> "Heavy"
    }

    fun calculateArmorClass(player: PlayerCharacter): Int {
        val itemAcTenths = player.equipped.values.sumOf { it.template.armorClassTenths }
        val buffAc = player.activeSpells
            .filter {
                it.effectKind == SpellEffectKind.BUFF_AC ||
                    it.effectKind == SpellEffectKind.BUFF_BLESS ||
                    it.effectKind == SpellEffectKind.BUFF_SHIELD
            }
            .sumOf { it.magnitude }
        return (itemAcTenths / 10) + player.race.naturalAc + buffAc
    }

    fun calculateDamageResistTenths(player: PlayerCharacter): Int =
        player.equipped.values.sumOf { it.template.damageResistTenths }

    fun calculateBaseAccuracy(player: PlayerCharacter, stats: PrimaryStats, encumPercent: Int): Int {
        val combatLvl = player.charClass.combatLevel
        val weaponAccy = player.equippedWeapon()?.template?.accuracy ?: 0
        val blessBonus = player.activeSpells
            .filter { it.effectKind == SpellEffectKind.BUFF_BLESS }
            .sumOf { it.magnitude }
        val lightEncumBonus = if (player.currentHp > 0 && encumPercent < 33) 15 - (encumPercent / 10) else 0
        return ((stats.strength - 50) / 3) +
            (((combatLvl - 1) * floor(sqrt(player.level.toDouble())).toInt() + combatLvl * 2 + (player.level / 2) - 2) * 2) +
            ((stats.agility - 50) / 6) +
            weaponAccy + blessBonus + lightEncumBonus
    }

    fun calculateBackstabAccuracy(player: PlayerCharacter, stats: PrimaryStats): Int {
        val stealth = calculateStealth(player, stats)
        val stealthAdj = when {
            player.race.hasRaceStealth && player.charClass.hasClassStealth -> 5
            player.race.hasRaceStealth -> -15
            else -> 0
        }
        return ((stealth + stats.agility) / 2) + stealthAdj + (stats.agility / 2)
    }

    fun calculateDodge(player: PlayerCharacter, stats: PrimaryStats, encumPercent: Int): Int {
        if (player.currentHp <= 0) return -1
        val lightBonus = if (encumPercent < 33) 10 - (encumPercent / 10) else 0
        return ((stats.charm - 50) / 5) + (player.level / 5) + ((stats.agility - 50) / 3) + lightBonus
    }

    fun calculateCritChance(level: Int, stats: PrimaryStats, rawEu: Int, meetsStrReq: Boolean, encumPercent: Int): Int {
        var crit = ((level / 10) + ((stats.intellect - 50) / 10) + ((stats.agility - 50) / 20) + ((stats.charm - 50) / 30))
            .coerceIn(1, 75)
        // Quick & Deadly bonus
        if (meetsStrReq && rawEu < 200 && encumPercent <= 66) {
            var qd = min(20, (200 - rawEu) + ((stats.agility - 50) / 10)).coerceAtLeast(0)
            if (encumPercent >= 33) qd /= 2
            crit += qd
        }
        // Diminishing returns above 40%
        if (crit > 40) {
            crit = (crit - 40) / 3 + 40
        }
        return crit.coerceIn(1, 95)
    }

    fun calculateWeaponEnergyUse(
        player: PlayerCharacter,
        stats: PrimaryStats,
        weaponSpeed: Int,
        strReq: Int,
        encumPercent: Int,
        isBashing: Boolean,
        hasCastThisRound: Boolean,
    ): Pair<Int, Int> {
        val denom = max(1, ((player.level * player.charClass.combatLevel) + 45) * (stats.agility + 150) * 1500 / 9000)
        var eu = (weaponSpeed * 1000) / denom
        if (stats.strength < strReq) {
            eu = (((strReq - stats.strength) * 3) + 200) * eu / 200
        }
        eu = eu * ((encumPercent / 2) + 75) / 100
        val hasteMod = player.activeSpells
            .firstOrNull { it.effectKind == SpellEffectKind.BUFF_HASTE }
            ?.magnitude ?: 100
        eu = max(1, (eu * hasteMod) / 100)
        if (isBashing) eu *= 2
        val rawEu = eu
        val adjusted = if (hasCastThisRound) (rawEu * 110) / 100 else rawEu
        val effectiveEu = adjusted.coerceIn(200, player.maxStamina)
        return rawEu to effectiveEu
    }

    fun applyStrengthDamageBonus(baseMin: Int, baseMax: Int, strength: Int): Pair<Int, Int> {
        val newMax = max(0, baseMax + ((strength - 50) / 10))
        val newMin = min(newMax, max(0, baseMin + max(0, ((strength - 100) / 10) * 2)))
        return newMin to newMax
    }

    fun calculateNaturalHpRegen(level: Int, health: Int): Int =
        max(1, ((level + 20) * health) / 750)

    fun calculateNaturalManaRegen(level: Int, stats: PrimaryStats, charClass: ClassDefinition): Int {
        if (charClass.magerySchool == MagerySchool.KAI) return 1
        if (charClass.mageryLevel <= 0) return 0
        val manaStat = when (charClass.magerySchool) {
            MagerySchool.MAGE -> stats.intellect
            MagerySchool.PRIEST -> stats.willpower
            MagerySchool.DRUID -> (stats.intellect + stats.willpower) / 2
            MagerySchool.BARD -> stats.charm
            else -> stats.intellect
        }
        return max(1, ((level + 20) * manaStat * (charClass.mageryLevel + 2)) / 1650)
    }

    fun getTotalExpForLevel(targetLevel: Int, race: RaceDefinition, charClass: ClassDefinition): Long {
        if (targetLevel <= 1) return 0L
        var xp = ((race.expTablePercent + charClass.expTablePercent) * 10L) + 1000L
        if (targetLevel == 2) return xp
        for (i in 1 until (targetLevel - 1)) {
            xp = if (i < EXP_RATIO_TABLE.size) {
                val (num, den) = EXP_RATIO_TABLE[i]
                (xp * num) / den
            } else {
                val mult = when {
                    i < 54 -> 1.15
                    i < 57 -> 1.09
                    else -> 1.08
                }
                (xp * mult).toLong()
            }
        }
        return xp
    }

    fun cpGainOnTrain(newLevel: Int): Int = when {
        newLevel <= 10 -> 10
        newLevel <= 20 -> 15
        else -> (((newLevel - 1) / 10) * 5) + 10
    }

    private val THIEVERY_CLASSES = setOf("thief", "rogue", "assassin", "ninja", "bard")
    private val TRAPS_CLASSES = setOf("thief", "rogue", "assassin", "ninja", "ranger")
    private val PICKLOCKS_CLASSES = setOf("thief", "rogue", "assassin", "ninja", "ranger", "bard")
    private val TRACKING_CLASSES = setOf("ranger", "gypsy", "missionary")

    private const val SAINT_MAX_EVIL_POINTS = -201
    private const val GOOD_MAX_EVIL_POINTS = -51
    private const val NEUTRAL_MAX_EVIL_POINTS = 39
    private const val OUTLAW_MAX_EVIL_POINTS = 79
    private const val VILLAIN_MAX_EVIL_POINTS = 149
    private const val CRIMINAL_MAX_EVIL_POINTS = 209

    /**
     * Maps a player's `evilPoints` to the 7-tier [AlignmentTier] scale.
     *
     * @param evilPoints Signed evil points (negative = good/saint, positive = outlaw..evil).
     * @return Corresponding [AlignmentTier].
     */
    fun getAlignmentTier(evilPoints: Int): AlignmentTier = when {
        evilPoints <= SAINT_MAX_EVIL_POINTS -> AlignmentTier.SAINT
        evilPoints <= GOOD_MAX_EVIL_POINTS -> AlignmentTier.GOOD
        evilPoints <= NEUTRAL_MAX_EVIL_POINTS -> AlignmentTier.NEUTRAL
        evilPoints <= OUTLAW_MAX_EVIL_POINTS -> AlignmentTier.OUTLAW
        evilPoints <= VILLAIN_MAX_EVIL_POINTS -> AlignmentTier.VILLAIN
        evilPoints <= CRIMINAL_MAX_EVIL_POINTS -> AlignmentTier.CRIMINAL
        else -> AlignmentTier.EVIL
    }

    fun getLightDescription(effectiveLight: Int): String? = when {
        effectiveLight < -200 -> "The room is pitch black - you can't see anything."
        effectiveLight < -150 -> "The room is very dark - you can't see anything."
        effectiveLight < 0 -> "The room is dimly lit."
        effectiveLight >= 900 -> "You are blind from the intense light!"
        else -> null
    }
}
