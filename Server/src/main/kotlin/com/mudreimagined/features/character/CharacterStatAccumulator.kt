package com.mudreimagined.features.character

import com.mudreimagined.features.magic.SpellEffectKind

/**
 * Represents a single aggregated stat or ability modifier displayed in the
 * Equipment UI (equipped gear only) or the Character Stats & Abilities window
 * (all active sources combined: gear, spells/buffs/debuffs, racial/permanent bonuses).
 */
data class AccumulatedStat(
    val label: String,
    val value: Int,
    val category: String,
    val isPercent: Boolean = false,
)

/**
 * Pure aggregation utility for computing both equipped-gear-only bonuses and
 * all-source combined bonuses/debuffs for a [PlayerCharacter].
 */
object CharacterStatAccumulator {
    const val CATEGORY_COMBAT = "COMBAT"
    const val CATEGORY_ATTRIBUTES = "ATTRIBUTES"
    const val CATEGORY_SKILLS = "SKILLS"

    private data class StatSpec(
        val label: String,
        val category: String,
        val isPercent: Boolean = false,
    )

    private val KNOWN_BONUS_KEYS: Map<String, StatSpec> = mapOf(
        "ACCY" to StatSpec("Accuracy", CATEGORY_COMBAT),
        "ACCURACY" to StatSpec("Accuracy", CATEGORY_COMBAT),
        "AC" to StatSpec("AC", CATEGORY_COMBAT),
        "ARMOR_CLASS" to StatSpec("AC", CATEGORY_COMBAT),
        "DR" to StatSpec("Damage Resist", CATEGORY_COMBAT),
        "DAMAGE_RESIST" to StatSpec("Damage Resist", CATEGORY_COMBAT),
        "MIN_DMG" to StatSpec("Min Dmg", CATEGORY_COMBAT),
        "MAX_DMG" to StatSpec("Max Dmg", CATEGORY_COMBAT),
        "DMG" to StatSpec("Damage", CATEGORY_COMBAT),
        "CRIT" to StatSpec("Crit Chance", CATEGORY_COMBAT, isPercent = true),
        "CRIT_CHANCE" to StatSpec("Crit Chance", CATEGORY_COMBAT, isPercent = true),
        "DODGE" to StatSpec("Dodge", CATEGORY_COMBAT),
        "HASTE" to StatSpec("Attack Speed", CATEGORY_COMBAT, isPercent = true),
        "ATTACK_SPEED" to StatSpec("Attack Speed", CATEGORY_COMBAT, isPercent = true),
        "STR" to StatSpec("Strength", CATEGORY_ATTRIBUTES),
        "STRENGTH" to StatSpec("Strength", CATEGORY_ATTRIBUTES),
        "INT" to StatSpec("Intellect", CATEGORY_ATTRIBUTES),
        "INTELLECT" to StatSpec("Intellect", CATEGORY_ATTRIBUTES),
        "WIL" to StatSpec("Willpower", CATEGORY_ATTRIBUTES),
        "WILLPOWER" to StatSpec("Willpower", CATEGORY_ATTRIBUTES),
        "AGI" to StatSpec("Agility", CATEGORY_ATTRIBUTES),
        "AGILITY" to StatSpec("Agility", CATEGORY_ATTRIBUTES),
        "HLT" to StatSpec("Health", CATEGORY_ATTRIBUTES),
        "HEALTH" to StatSpec("Health", CATEGORY_ATTRIBUTES),
        "CHM" to StatSpec("Charm", CATEGORY_ATTRIBUTES),
        "CHARM" to StatSpec("Charm", CATEGORY_ATTRIBUTES),
        "HP" to StatSpec("HP", CATEGORY_ATTRIBUTES),
        "MAX_HP" to StatSpec("HP", CATEGORY_ATTRIBUTES),
        "MANA" to StatSpec("Mana", CATEGORY_ATTRIBUTES),
        "MAX_MANA" to StatSpec("Mana", CATEGORY_ATTRIBUTES),
        "HP_REGEN" to StatSpec("HP Regen", CATEGORY_ATTRIBUTES),
        "MANA_REGEN" to StatSpec("Mana Regen", CATEGORY_ATTRIBUTES),
        "MR" to StatSpec("Magic Resist", CATEGORY_SKILLS),
        "MAGIC_RESIST" to StatSpec("Magic Resist", CATEGORY_SKILLS),
        "PICKLOCKS" to StatSpec("Picklocking", CATEGORY_SKILLS),
        "PICKLOCKING" to StatSpec("Picklocking", CATEGORY_SKILLS),
        "STEALTH" to StatSpec("Stealth", CATEGORY_SKILLS),
        "PERCEPTION" to StatSpec("Perception", CATEGORY_SKILLS),
        "THIEVERY" to StatSpec("Thievery", CATEGORY_SKILLS),
        "TRAPS" to StatSpec("Traps", CATEGORY_SKILLS),
        "TRACKING" to StatSpec("Tracking", CATEGORY_SKILLS),
        "SPELLCASTING" to StatSpec("Spellcasting", CATEGORY_SKILLS),
        "LIGHT" to StatSpec("Light", CATEGORY_SKILLS),
    )

    private val DISPLAY_ORDER: List<String> = listOf(
        // Combat & Defense
        "Accuracy",
        "AC",
        "Damage Resist",
        "Min Dmg",
        "Max Dmg",
        "Damage",
        "Crit Chance",
        "Dodge",
        "Attack Speed",
        // Attributes & Vitals
        "HP",
        "Mana",
        "HP Regen",
        "Mana Regen",
        "Strength",
        "Intellect",
        "Willpower",
        "Agility",
        "Health",
        "Charm",
        // Skills & Resistances
        "Magic Resist",
        "Picklocking",
        "Stealth",
        "Perception",
        "Thievery",
        "Traps",
        "Tracking",
        "Spellcasting",
        "Light",
    )

    /**
     * Computes accumulated stat & ability totals strictly from [player]'s currently equipped gear.
     */
    fun computeGearOnlyStats(player: PlayerCharacter): List<AccumulatedStat> {
        val acc = LinkedHashMap<String, MutableEntry>()
        accumulateGearInto(player, acc)
        return finalizeSorted(acc)
    }

    /**
     * Computes accumulated stat & ability totals from ALL active sources combined:
     * equipped gear, active spells (positive buffs and negative debuffs), racial natural armor,
     * and active status afflictions — without exposing source labels.
     */
    fun computeTotalAbilityBonuses(player: PlayerCharacter): List<AccumulatedStat> {
        val acc = LinkedHashMap<String, MutableEntry>()
        accumulateGearInto(player, acc)

        // Racial passive bonuses
        if (player.race.naturalAc != 0) {
            add(acc, "AC", player.race.naturalAc, CATEGORY_COMBAT)
        }

        // Active spell buffs & debuffs
        for (effect in player.activeSpells) {
            val mag = effect.magnitude
            when (effect.effectKind) {
                SpellEffectKind.BUFF_AC,
                SpellEffectKind.BUFF_SHIELD,
                -> add(acc, "AC", mag, CATEGORY_COMBAT)

                SpellEffectKind.BUFF_BLESS -> {
                    add(acc, "AC", mag, CATEGORY_COMBAT)
                    add(acc, "Accuracy", mag, CATEGORY_COMBAT)
                }

                SpellEffectKind.BUFF_STR -> add(acc, "Strength", mag, CATEGORY_ATTRIBUTES)

                SpellEffectKind.BUFF_HASTE -> {
                    // Haste magnitude is an energy multiplier percentage (e.g., 80 => +20% speed)
                    val speedGain = if (mag in 1..99) 100 - mag else mag.coerceAtLeast(10)
                    add(acc, "Attack Speed", speedGain, CATEGORY_COMBAT, isPercent = true)
                }

                SpellEffectKind.BUFF_REGEN -> add(acc, "HP Regen", mag, CATEGORY_ATTRIBUTES)

                SpellEffectKind.BUFF_LIGHT -> add(acc, "Light", mag.coerceAtLeast(1), CATEGORY_SKILLS)

                SpellEffectKind.DEBUFF_SLOW -> {
                    val slowPenalty = if (mag > 100) mag - 100 else mag.coerceAtLeast(15)
                    add(acc, "Attack Speed", -slowPenalty, CATEGORY_COMBAT, isPercent = true)
                }

                SpellEffectKind.DEBUFF_BLIND -> add(acc, "Accuracy", -mag.coerceAtLeast(20), CATEGORY_COMBAT)

                SpellEffectKind.DEBUFF_STUN -> add(acc, "Dodge", -mag.coerceAtLeast(20), CATEGORY_COMBAT)

                SpellEffectKind.DEBUFF_POISON -> add(acc, "HP Regen", -mag.coerceAtLeast(1), CATEGORY_ATTRIBUTES)

                SpellEffectKind.DAMAGE,
                SpellEffectKind.HEAL,
                SpellEffectKind.CURE_POISON,
                -> Unit
            }
        }

        // Active poison affliction
        if (player.poisonLevel > 0) {
            add(acc, "HP Regen", -player.poisonLevel, CATEGORY_ATTRIBUTES)
        }

        // Active stun/knockdown affliction
        if (player.smashKnockdownTicks > 0) {
            add(acc, "Dodge", -20, CATEGORY_COMBAT)
        }

        return finalizeSorted(acc)
    }

    private fun accumulateGearInto(
        player: PlayerCharacter,
        acc: LinkedHashMap<String, MutableEntry>,
    ) {
        var acTenths = 0
        var drTenths = 0
        var accuracy = 0
        var minDmg = 0
        var maxDmg = 0
        var light = 0

        for (item in player.equipped.values) {
            val tpl = item.template
            acTenths += tpl.armorClassTenths
            drTenths += tpl.damageResistTenths
            accuracy += tpl.accuracy
            minDmg += tpl.minDamage
            maxDmg += tpl.maxDamage
            if (tpl.lightBonus != 0 && (tpl.maxUses <= 0 || item.isLit)) {
                light += tpl.lightBonus
            }

            for ((rawKey, rawVal) in tpl.statBonuses) {
                if (rawVal == 0) continue
                val key = rawKey.trim().uppercase()
                val spec = KNOWN_BONUS_KEYS[key] ?: StatSpec(
                    label = formatCustomStatLabel(rawKey),
                    category = CATEGORY_SKILLS,
                )
                add(acc, spec.label, rawVal, spec.category, spec.isPercent)
            }
        }

        val itemAc = acTenths / 10
        val itemDr = drTenths / 10
        if (accuracy != 0) add(acc, "Accuracy", accuracy, CATEGORY_COMBAT)
        if (itemAc != 0) add(acc, "AC", itemAc, CATEGORY_COMBAT)
        if (itemDr != 0) add(acc, "Damage Resist", itemDr, CATEGORY_COMBAT)
        if (minDmg != 0) add(acc, "Min Dmg", minDmg, CATEGORY_COMBAT)
        if (maxDmg != 0) add(acc, "Max Dmg", maxDmg, CATEGORY_COMBAT)
        if (light != 0) add(acc, "Light", light, CATEGORY_SKILLS)
    }

    private fun add(
        acc: LinkedHashMap<String, MutableEntry>,
        label: String,
        delta: Int,
        category: String,
        isPercent: Boolean = false,
    ) {
        if (delta == 0) return
        val existing = acc[label]
        if (existing != null) {
            existing.value += delta
        } else {
            acc[label] = MutableEntry(label, delta, category, isPercent)
        }
    }

    private fun finalizeSorted(acc: LinkedHashMap<String, MutableEntry>): List<AccumulatedStat> {
        return acc.values
            .filter { it.value != 0 }
            .sortedWith(
                compareBy<MutableEntry>(
                    { categoryOrder(it.category) },
                    { displayIndex(it.label) },
                    { it.label },
                ),
            )
            .map { AccumulatedStat(it.label, it.value, it.category, it.isPercent) }
    }

    private fun categoryOrder(category: String): Int = when (category) {
        CATEGORY_COMBAT -> 0
        CATEGORY_ATTRIBUTES -> 1
        CATEGORY_SKILLS -> 2
        else -> 3
    }

    private fun displayIndex(label: String): Int {
        val idx = DISPLAY_ORDER.indexOf(label)
        return if (idx >= 0) idx else Int.MAX_VALUE
    }

    private fun formatCustomStatLabel(rawKey: String): String =
        rawKey.trim()
            .replace('_', ' ')
            .replace('-', ' ')
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .joinToString(" ") { part ->
                part.lowercase().replaceFirstChar { it.uppercase() }
            }

    private data class MutableEntry(
        val label: String,
        var value: Int,
        val category: String,
        val isPercent: Boolean,
    )
}
