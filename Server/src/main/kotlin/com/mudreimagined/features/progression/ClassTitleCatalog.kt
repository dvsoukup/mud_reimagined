package com.mudreimagined.features.progression

/**
 * Authoritative 5-level class title progression catalog (F-016.1).
 *
 * Every playable class progresses through 11 distinct title tiers at levels:
 * `1, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50+`.
 */
object ClassTitleCatalog {

    const val TITLE_TIER_LEVEL_INTERVAL = 5
    const val MIN_TITLE_LEVEL = 1
    const val EXPECTED_TIER_COUNT = 11
    private const val MAX_TIER_INDEX = EXPECTED_TIER_COUNT - 1

    const val CLASS_ID_WARRIOR = 1
    const val CLASS_ID_MAGE = 2
    const val CLASS_ID_PRIEST = 3
    const val CLASS_ID_THIEF = 4
    const val CLASS_ID_RANGER = 5
    const val CLASS_ID_PALADIN = 6
    const val CLASS_ID_MYSTIC = 7
    const val CLASS_ID_BARD = 8
    const val CLASS_ID_DRUID = 9

    /** Level thresholds corresponding to indices 0..10 in every class's title list. */
    val TIER_LEVEL_THRESHOLDS: List<Int> = listOf(1, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50)

    private val titlesByClassId: Map<Int, List<String>> = mapOf(
        CLASS_ID_WARRIOR to listOf(
            "Squire",       // Lv 1
            "Footman",      // Lv 5
            "Soldier",      // Lv 10
            "Mercenary",    // Lv 15
            "Veteran",      // Lv 20
            "Gladiator",    // Lv 25
            "Champion",     // Lv 30
            "Myrmidon",     // Lv 35
            "Commander",    // Lv 40
            "Warlord",      // Lv 45
            "Overlord",     // Lv 50+
        ),
        CLASS_ID_MAGE to listOf(
            "Apprentice",   // Lv 1
            "Acolyte",      // Lv 5
            "Evoker",       // Lv 10
            "Conjurer",     // Lv 15
            "Magician",     // Lv 20
            "Enchanter",    // Lv 25
            "Sorcerer",     // Lv 30
            "Wizard",       // Lv 35
            "Archmage",     // Lv 40
            "High Magus",   // Lv 45
            "Grand Magus",  // Lv 50+
        ),
        CLASS_ID_PRIEST to listOf(
            "Novice",       // Lv 1
            "Adept",        // Lv 5
            "Cleric",       // Lv 10
            "Curate",       // Lv 15
            "Vicar",        // Lv 20
            "Prelate",      // Lv 25
            "Bishop",       // Lv 30
            "Archbishop",   // Lv 35
            "High Priest",  // Lv 40
            "Hierophant",   // Lv 45
            "Patriarch",    // Lv 50+
        ),
        CLASS_ID_THIEF to listOf(
            "Pickpocket",   // Lv 1
            "Footpad",      // Lv 5
            "Cutpurse",     // Lv 10
            "Burglar",      // Lv 15
            "Rogue",        // Lv 20
            "Scoundrel",    // Lv 25
            "Nightblade",   // Lv 30
            "Shadowblade",  // Lv 35
            "Master Thief", // Lv 40
            "Guildmaster",  // Lv 45
            "Phantom",      // Lv 50+
        ),
        CLASS_ID_RANGER to listOf(
            "Scout",        // Lv 1
            "Forager",      // Lv 5
            "Pathfinder",   // Lv 10
            "Tracker",      // Lv 15
            "Outrider",     // Lv 20
            "Warden",       // Lv 25
            "Strider",      // Lv 30
            "Stalker",      // Lv 35
            "Forest Lord",  // Lv 40
            "Wilds Master", // Lv 45
            "Beastmaster",  // Lv 50+
        ),
        CLASS_ID_PALADIN to listOf(
            "Gallant",      // Lv 1
            "Chevalier",    // Lv 5
            "Crusader",     // Lv 10
            "Templar",      // Lv 15
            "Cavalier",     // Lv 20
            "Vindicator",   // Lv 25
            "Justiciar",    // Lv 30
            "Inquisitor",   // Lv 35
            "Holy Knight",  // Lv 40
            "Paragon",      // Lv 45
            "Exemplar",     // Lv 50+
        ),
        CLASS_ID_MYSTIC to listOf(
            "Initiate",     // Lv 1
            "Novitiate",    // Lv 5
            "Disciple",     // Lv 10
            "Monk",         // Lv 15
            "Ascetic",      // Lv 20
            "Sensei",       // Lv 25
            "Shifu",        // Lv 30
            "Master",       // Lv 35
            "Grandmaster",  // Lv 40
            "Sage",         // Lv 45
            "Enlightened",  // Lv 50+
        ),
        CLASS_ID_BARD to listOf(
            "Minstrel",     // Lv 1
            "Busker",       // Lv 5
            "Troubadour",   // Lv 10
            "Jongleur",     // Lv 15
            "Skald",        // Lv 20
            "Chronicler",   // Lv 25
            "Balladeer",    // Lv 30
            "Virtuoso",     // Lv 35
            "Lorekeeper",   // Lv 40
            "Master Bard",  // Lv 45
            "Maestro",      // Lv 50+
        ),
        CLASS_ID_DRUID to listOf(
            "Aspirant",     // Lv 1
            "Ovate",        // Lv 5
            "Herbalist",    // Lv 10
            "Naturalist",   // Lv 15
            "Shaman",       // Lv 20
            "Grovekeeper",  // Lv 25
            "Earthcaller",  // Lv 30
            "Archdruid",    // Lv 35
            "Wildspeaker",  // Lv 40
            "Elder",        // Lv 45
            "Avatar",       // Lv 50+
        ),
    )

    private val classIdByName: Map<String, Int> = mapOf(
        "warrior" to CLASS_ID_WARRIOR,
        "mage" to CLASS_ID_MAGE,
        "priest" to CLASS_ID_PRIEST,
        "thief" to CLASS_ID_THIEF,
        "ranger" to CLASS_ID_RANGER,
        "paladin" to CLASS_ID_PALADIN,
        "mystic" to CLASS_ID_MYSTIC,
        "bard" to CLASS_ID_BARD,
        "druid" to CLASS_ID_DRUID,
    )

    /**
     * Maps a character [level] to its 0-based title tier index (`0..10`):
     * - Levels 1–4 -> index 0 (tier 1)
     * - Levels 5–9 -> index 1 (tier 5)
     * - ...
     * - Levels 45–49 -> index 9 (tier 45)
     * - Levels 50+ -> index 10 (tier 50+)
     *
     * @param level Character level (clamped to at least 1).
     * @return 0-based index into a class's 11-tier title list.
     */
    fun tierIndexForLevel(level: Int): Int {
        val clamped = level.coerceAtLeast(MIN_TITLE_LEVEL)
        if (clamped < TITLE_TIER_LEVEL_INTERVAL) return 0
        return (clamped / TITLE_TIER_LEVEL_INTERVAL).coerceAtMost(MAX_TIER_INDEX)
    }

    /**
     * Returns all 11 progression titles for [classId], or `null` if unknown.
     */
    fun titlesForClass(classId: Int): List<String>? = titlesByClassId[classId]

    /**
     * Returns all known class IDs registered in the catalog.
     */
    fun allClassIds(): Set<Int> = titlesByClassId.keys

    /**
     * Resolves the class title for [classId] at [level], falling back to [fallbackTitles]
     * or `"Adventurer"` if [classId] is not in the catalog.
     *
     * @param classId Playable class ID.
     * @param level Character level.
     * @param fallbackTitles Optional fallback title list from `ClassDefinition.levelTitles`.
     * @return Resolved title string.
     */
    fun titleFor(classId: Int, level: Int, fallbackTitles: List<String> = emptyList()): String {
        val idx = tierIndexForLevel(level)
        val catalogTitles = titlesByClassId[classId]
        if (catalogTitles != null) {
            return catalogTitles[idx.coerceIn(0, catalogTitles.lastIndex)]
        }
        if (fallbackTitles.isNotEmpty()) {
            return fallbackTitles[idx.coerceIn(0, fallbackTitles.lastIndex)]
        }
        return "Adventurer"
    }

    /**
     * Resolves the class title by case-insensitive [className] at [level].
     */
    fun titleForClassName(className: String, level: Int): String? {
        val classId = classIdByName[className.trim().lowercase()] ?: return null
        return titleFor(classId, level)
    }
}
