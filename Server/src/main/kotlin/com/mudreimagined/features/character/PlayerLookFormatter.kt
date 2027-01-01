package com.mudreimagined.features.character

import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.WearSlot

/**
 * Formats authentic MajorMUD-style character descriptions (based on live effective stats)
 * and head-to-toe equipment listings (with off-hand and weapons displayed last) for `look <player>`.
 */
object PlayerLookFormatter {

    data class EquippedDisplayEntry(
        val slotKey: String,
        val itemName: String,
        val slotLabel: String,
    )

    data class PlayerLookResult(
        val headerLine: String,
        val descriptionParagraph: String,
        val equippedHeader: String,
        val equipmentLines: List<EquippedDisplayEntry>,
    )

    // Head-to-toe body slot ordering, with Off-Hand and Weapon Hand placed last.
    private val HEAD_TO_TOE_SLOT_ORDER: List<String> = listOf(
        WearSlot.HEAD.slotId,
        WearSlot.EYES.slotId,
        WearSlot.EARS.slotId,
        WearSlot.FACE.slotId,
        WearSlot.NECK.slotId,
        WearSlot.BACK.slotId,
        WearSlot.TORSO.slotId,
        WearSlot.ARMS.slotId,
        WearSlot.SLOT_WRIST_LEFT,
        WearSlot.SLOT_WRIST_RIGHT,
        WearSlot.HANDS.slotId,
        WearSlot.SLOT_FINGER_LEFT,
        WearSlot.SLOT_FINGER_RIGHT,
        WearSlot.WAIST.slotId,
        WearSlot.LEGS.slotId,
        WearSlot.FEET.slotId,
        WearSlot.OFF_HAND.slotId,
        WearSlot.WEAPON.slotId,
    )

    private val STRENGTH_DESCRIPTORS = listOf(
        "puny", "weak", "slightly built", "moderately built", "well built",
        "muscular", "powerfully built", "heroically proportioned", "Herculean",
        "physically Godlike",
    )

    private val AGILITY_DESCRIPTORS = listOf(
        "slowly", "clumsily", "sluggishly", "cautiously", "gracefully",
        "very swiftly", "with uncanny speed", "with catlike agility",
        "blindingly fast",
    )

    private val HEALTH_DESCRIPTORS = listOf(
        "sickly", "frail", "thin", "healthy", "stout",
        "solid", "massive", "gigantic", "colossal",
    )

    private val CHARM_DESCRIPTORS = listOf(
        "openly hostile and quite revolting",
        "hostile and rather unappealing",
        "quite unfriendly and aloof",
        "likable in an unassuming sort of way",
        "quite attractive and pleasant to be around",
        "charismatic and outgoing.  You can't help but like {obj}",
        "extremely likeable, and fairly radiates charisma",
        "incredibly charismatic.  You are almost overpowered by {pos} strong personality",
        "overwhelmingly charismatic.  You almost drop to your knees in wonder at the sight of {obj}!",
    )

    private val INTELLECT_DESCRIPTORS = listOf(
        "utterly moronic", "quite stupid", "slightly dull", "intelligent",
        "bright", "extremely clever", "brilliant", "a genius", "all-knowing",
    )

    private val WILLPOWER_DESCRIPTORS = listOf(
        "seems selfish and hot-tempered",
        "seems sullen and impulsive",
        "seems a little naive",
        "looks fairly knowledgeable",
        "looks quite experienced and wise",
        "has a worldly air about {obj}",
        "seems to possess a wisdom beyond {pos} years",
        "seems to be in an enlightened state of mind",
        "looks like {subj} is one with the Gods",
    )

    private fun statTier9(stat: Int): Int = when {
        stat < 30 -> 0
        stat < 40 -> 1
        stat < 50 -> 2
        stat < 60 -> 3
        stat < 70 -> 4
        stat < 80 -> 5
        stat < 90 -> 6
        stat < 100 -> 7
        else -> 8
    }

    private fun statTier10(stat: Int): Int = when {
        stat < 25 -> 0
        stat < 35 -> 1
        stat < 45 -> 2
        stat < 55 -> 3
        stat < 65 -> 4
        stat < 75 -> 5
        stat < 85 -> 6
        stat < 95 -> 7
        stat < 105 -> 8
        else -> 9
    }

    fun woundDescriptor(currentHp: Int, maxHp: Int): String {
        if (maxHp <= 0) return "dead"
        if (currentHp <= 0) return "mortally wounded"
        val pct = (currentHp * 100) / maxHp
        return when {
            pct < 20 -> "critically wounded"
            pct < 40 -> "severely wounded"
            pct < 60 -> "moderately wounded"
            pct < 80 -> "slightly wounded"
            else -> "unwounded"
        }
    }

    /**
     * Returns all equipped items on [target] ordered head-to-toe with Off-Hand and Weapon Hand last.
     */
    fun getOrderedEquippedItems(target: PlayerCharacter): List<EquippedDisplayEntry> {
        val ordered = mutableListOf<EquippedDisplayEntry>()
        val seen = HashSet<String>()

        for (slotKey in HEAD_TO_TOE_SLOT_ORDER) {
            val item = target.equipped[slotKey] ?: continue
            seen.add(slotKey)
            ordered.add(buildEntry(slotKey, item))
        }

        // Append any unexpected custom slots (before weapon/off-hand if any existed, or at end)
        for ((slotKey, item) in target.equipped) {
            if (slotKey !in seen) {
                ordered.add(buildEntry(slotKey, item))
            }
        }

        return ordered
    }

    /**
     * Formats the full `look <player>` readout including header, stat-driven description paragraph,
     * and head-to-toe equipment list (weapons last).
     */
    fun formatPlayerLook(target: PlayerCharacter): PlayerLookResult {
        val stats = target.effectiveStats()
        val align = CharacterFormulas.getAlignmentTier(target.evilPoints).displayName

        val isFemale = target.appearance.gender.equals("Female", ignoreCase = true)
        val heSheCap = if (isFemale) "She" else "He"
        val heSheLower = if (isFemale) "she" else "he"
        val himHer = if (isFemale) "her" else "him"
        val hisHer = if (isFemale) "her" else "his"

        val healthDesc = HEALTH_DESCRIPTORS[statTier9(stats.health)]
        val strengthDesc = STRENGTH_DESCRIPTORS[statTier10(stats.strength)]
        val agilityDesc = AGILITY_DESCRIPTORS[statTier9(stats.agility)]
        val intellectDesc = INTELLECT_DESCRIPTORS[statTier9(stats.intellect)]
        val charmDesc = CHARM_DESCRIPTORS[statTier9(stats.charm)]
            .replace("{obj}", himHer)
            .replace("{pos}", hisHer)
        val willpowerDesc = WILLPOWER_DESCRIPTORS[statTier9(stats.willpower)]
            .replace("{obj}", himHer)
            .replace("{pos}", hisHer)
            .replace("{subj}", heSheLower)
        val woundDesc = woundDescriptor(target.currentHp, target.maxHp)

        val hairStyle = target.appearance.hairStyle.trim().lowercase()
        val hairColor = target.appearance.hairColor.trim().lowercase().ifEmpty { "dark" }
        val eyeColor = target.appearance.eyeColor.trim().lowercase().ifEmpty { "brown" }
        val hairPhrase = if (hairStyle.isEmpty() || hairStyle == "bald") {
            "no hair"
        } else {
            "$hairStyle $hairColor hair"
        }

        val headerLine = "[ ${target.name} ] — Level ${target.level} ${target.race.name} ${target.charClass.name} [$align]"

        val descriptionParagraph =
            "${target.name} is a $healthDesc, $strengthDesc ${target.race.name} ${target.charClass.name} " +
                "with $hairPhrase and $eyeColor eyes.  " +
                "${target.name} moves $agilityDesc, and is $charmDesc.  " +
                "${target.name} appears to be $intellectDesc and $willpowerDesc.  " +
                "${target.name} is $woundDesc."

        return PlayerLookResult(
            headerLine = headerLine,
            descriptionParagraph = descriptionParagraph,
            equippedHeader = "$heSheCap is equipped with:",
            equipmentLines = getOrderedEquippedItems(target),
        )
    }

    private fun buildEntry(slotKey: String, item: ItemInstance): EquippedDisplayEntry {
        val label = if (slotKey == WearSlot.WEAPON.slotId && item.template.twoHanded) {
            WearSlot.TWO_HANDED.displayName
        } else {
            WearSlot.resolveSlotDisplayName(slotKey)
        }
        return EquippedDisplayEntry(
            slotKey = slotKey,
            itemName = item.template.name,
            slotLabel = label,
        )
    }
}
