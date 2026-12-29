package com.mudreimagined.features.character

import com.mudreimagined.features.magic.MagerySchool

/**
 * Repository contract providing playable races and classes for character creation and progression.
 */
interface CharacterCatalogRepository {
    fun getRace(id: Int): RaceDefinition?
    fun findRace(query: String): RaceDefinition?
    fun allRaces(): List<RaceDefinition>
    fun getClass(id: Int): ClassDefinition?
    fun findClass(query: String): ClassDefinition?
    fun allClasses(): List<ClassDefinition>
}

/**
 * In-memory [CharacterCatalogRepository] defining all 11 initial playable races and 9 starter classes
 * with MajorMUD-inspired stat bounds, HP/CP bonuses, experience modifiers, and racial abilities.
 */
class InMemoryCharacterCatalogRepository : CharacterCatalogRepository {
    private val races: Map<Int, RaceDefinition> = INITIAL_PLAYABLE_RACES.associateBy { it.id }

    private val classes: Map<Int, ClassDefinition> = INITIAL_PLAYABLE_CLASSES.associateBy { it.id }

    override fun getRace(id: Int): RaceDefinition? = races[id]

    override fun findRace(query: String): RaceDefinition? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return races.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: races.values.firstOrNull { it.name.startsWith(q, ignoreCase = true) }
    }

    override fun allRaces(): List<RaceDefinition> = races.values.toList()

    override fun getClass(id: Int): ClassDefinition? = classes[id]

    override fun findClass(query: String): ClassDefinition? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return classes.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: classes.values.firstOrNull { it.name.startsWith(q, ignoreCase = true) }
    }

    override fun allClasses(): List<ClassDefinition> = classes.values.toList()

    companion object {
        const val RACE_ID_HUMAN = 1
        const val RACE_ID_ELF = 2
        const val RACE_ID_HALF_ELF = 3
        const val RACE_ID_ORC = 4
        const val RACE_ID_OGRE = 5
        const val RACE_ID_NIGHT_ELF = 6
        const val RACE_ID_GNOME = 7
        const val RACE_ID_DWARF = 8
        const val RACE_ID_GAUNT_ONE = 9
        const val RACE_ID_NEKOJIN = 10
        const val RACE_ID_HALF_ORC = 11

        const val DEFAULT_STARTING_CP = 100

        /**
         * Canonical 11 initial playable races for MUD: Reimagined (F-005).
         */
        val INITIAL_PLAYABLE_RACES: List<RaceDefinition> = listOf(
            RaceDefinition(
                id = RACE_ID_HUMAN,
                name = "Human",
                minStats = PrimaryStats(strength = 45, intellect = 45, willpower = 45, agility = 45, health = 45, charm = 45),
                maxStats = PrimaryStats(strength = 100, intellect = 100, willpower = 100, agility = 100, health = 100, charm = 100),
                hpPerLevel = 0,
                expTablePercent = 0,
                baseCp = DEFAULT_STARTING_CP,
            ),
            RaceDefinition(
                id = RACE_ID_ELF,
                name = "Elf",
                minStats = PrimaryStats(strength = 35, intellect = 55, willpower = 50, agility = 55, health = 35, charm = 55),
                maxStats = PrimaryStats(strength = 85, intellect = 115, willpower = 105, agility = 115, health = 85, charm = 115),
                hpPerLevel = -1,
                expTablePercent = 15,
                baseCp = DEFAULT_STARTING_CP,
                hasRaceStealth = true,
                nightVision = 80,
            ),
            RaceDefinition(
                id = RACE_ID_HALF_ELF,
                name = "Half-Elf",
                minStats = PrimaryStats(strength = 40, intellect = 50, willpower = 45, agility = 50, health = 40, charm = 50),
                maxStats = PrimaryStats(strength = 95, intellect = 110, willpower = 100, agility = 110, health = 95, charm = 110),
                hpPerLevel = 0,
                expTablePercent = 10,
                baseCp = DEFAULT_STARTING_CP,
                nightVision = 50,
            ),
            RaceDefinition(
                id = RACE_ID_ORC,
                name = "Orc",
                minStats = PrimaryStats(strength = 65, intellect = 25, willpower = 30, agility = 40, health = 60, charm = 20),
                maxStats = PrimaryStats(strength = 125, intellect = 75, willpower = 80, agility = 90, health = 120, charm = 65),
                hpPerLevel = 2,
                expTablePercent = 15,
                baseCp = DEFAULT_STARTING_CP,
                naturalAc = 1,
                nightVision = 80,
            ),
            RaceDefinition(
                id = RACE_ID_OGRE,
                name = "Ogre",
                minStats = PrimaryStats(strength = 75, intellect = 20, willpower = 25, agility = 25, health = 70, charm = 15),
                maxStats = PrimaryStats(strength = 135, intellect = 65, willpower = 70, agility = 75, health = 130, charm = 60),
                hpPerLevel = 4,
                expTablePercent = 25,
                baseCp = DEFAULT_STARTING_CP,
                naturalAc = 3,
            ),
            RaceDefinition(
                id = RACE_ID_NIGHT_ELF,
                name = "Night-Elf",
                minStats = PrimaryStats(strength = 40, intellect = 60, willpower = 55, agility = 60, health = 35, charm = 35),
                maxStats = PrimaryStats(strength = 90, intellect = 120, willpower = 110, agility = 120, health = 85, charm = 90),
                hpPerLevel = -1,
                expTablePercent = 25,
                baseCp = DEFAULT_STARTING_CP,
                hasRaceStealth = true,
                nightVision = 140,
            ),
            RaceDefinition(
                id = RACE_ID_GNOME,
                name = "Gnome",
                minStats = PrimaryStats(strength = 30, intellect = 60, willpower = 55, agility = 50, health = 40, charm = 45),
                maxStats = PrimaryStats(strength = 80, intellect = 120, willpower = 115, agility = 100, health = 90, charm = 95),
                hpPerLevel = -1,
                expTablePercent = 10,
                baseCp = DEFAULT_STARTING_CP,
                nightVision = 80,
            ),
            RaceDefinition(
                id = RACE_ID_DWARF,
                name = "Dwarf",
                minStats = PrimaryStats(strength = 55, intellect = 35, willpower = 50, agility = 35, health = 60, charm = 35),
                maxStats = PrimaryStats(strength = 110, intellect = 85, willpower = 105, agility = 85, health = 120, charm = 85),
                hpPerLevel = 2,
                expTablePercent = 10,
                baseCp = DEFAULT_STARTING_CP,
                naturalAc = 2,
                nightVision = 100,
            ),
            RaceDefinition(
                id = RACE_ID_GAUNT_ONE,
                name = "Gaunt-One",
                minStats = PrimaryStats(strength = 35, intellect = 65, willpower = 60, agility = 45, health = 30, charm = 30),
                maxStats = PrimaryStats(strength = 85, intellect = 125, willpower = 120, agility = 95, health = 80, charm = 80),
                hpPerLevel = -1,
                expTablePercent = 25,
                baseCp = DEFAULT_STARTING_CP,
                nightVision = 100,
            ),
            RaceDefinition(
                id = RACE_ID_NEKOJIN,
                name = "Nekojin",
                minStats = PrimaryStats(strength = 40, intellect = 45, willpower = 40, agility = 65, health = 40, charm = 50),
                maxStats = PrimaryStats(strength = 95, intellect = 100, willpower = 95, agility = 125, health = 90, charm = 105),
                hpPerLevel = 0,
                expTablePercent = 15,
                baseCp = DEFAULT_STARTING_CP,
                hasRaceStealth = true,
                nightVision = 100,
            ),
            RaceDefinition(
                id = RACE_ID_HALF_ORC,
                name = "Half-Orc",
                minStats = PrimaryStats(strength = 60, intellect = 30, willpower = 35, agility = 45, health = 55, charm = 25),
                maxStats = PrimaryStats(strength = 120, intellect = 80, willpower = 85, agility = 95, health = 115, charm = 75),
                hpPerLevel = 2,
                expTablePercent = 10,
                baseCp = DEFAULT_STARTING_CP,
                nightVision = 80,
            ),
        )

        val INITIAL_PLAYABLE_CLASSES: List<ClassDefinition> = listOf(
            ClassDefinition(
                id = 1, name = "Warrior", minHits = 7, hitDelta = 4, expTablePercent = 0,
                magerySchool = MagerySchool.NONE, mageryLevel = 0, combatLevel = 5,
                levelTitles = listOf("Squire", "Footman", "Soldier", "Mercenary", "Veteran", "Gladiator", "Champion", "Myrmidon", "Commander", "Warlord", "Overlord"),
                starterItemIds = listOf(2, 11, 13, 16, 21),
            ),
            ClassDefinition(
                id = 2, name = "Mage", minHits = 3, hitDelta = 3, expTablePercent = 25,
                magerySchool = MagerySchool.MAGE, mageryLevel = 3, combatLevel = 2,
                levelTitles = listOf("Apprentice", "Acolyte", "Evoker", "Conjurer", "Magician", "Enchanter", "Sorcerer", "Wizard", "Archmage", "High Magus", "Grand Magus"),
                starterItemIds = listOf(5, 15, 16, 23, 21),
            ),
            ClassDefinition(
                id = 3, name = "Priest", minHits = 5, hitDelta = 3, expTablePercent = 15,
                magerySchool = MagerySchool.PRIEST, mageryLevel = 3, combatLevel = 3,
                levelTitles = listOf("Novice", "Adept", "Cleric", "Curate", "Vicar", "Prelate", "Bishop", "Archbishop", "High Priest", "Hierophant", "Patriarch"),
                starterItemIds = listOf(6, 10, 13, 21, 24),
            ),
            ClassDefinition(
                id = 4, name = "Thief", minHits = 4, hitDelta = 4, expTablePercent = 5,
                magerySchool = MagerySchool.NONE, mageryLevel = 0, combatLevel = 4,
                hasClassStealth = true,
                levelTitles = listOf("Pickpocket", "Footpad", "Cutpurse", "Burglar", "Rogue", "Scoundrel", "Nightblade", "Shadowblade", "Master Thief", "Guildmaster", "Phantom"),
                starterItemIds = listOf(4, 10, 16, 21),
            ),
            ClassDefinition(
                id = 5, name = "Ranger", minHits = 6, hitDelta = 4, expTablePercent = 20,
                magerySchool = MagerySchool.DRUID, mageryLevel = 2, combatLevel = 4,
                hasClassStealth = true,
                levelTitles = listOf("Scout", "Forager", "Pathfinder", "Tracker", "Outrider", "Warden", "Strider", "Stalker", "Forest Lord", "Wilds Master", "Beastmaster"),
                starterItemIds = listOf(1, 10, 18, 20, 21),
            ),
            ClassDefinition(
                id = 6, name = "Paladin", minHits = 7, hitDelta = 3, expTablePercent = 30,
                magerySchool = MagerySchool.PRIEST, mageryLevel = 2, combatLevel = 5,
                levelTitles = listOf("Gallant", "Chevalier", "Crusader", "Templar", "Cavalier", "Vindicator", "Justiciar", "Inquisitor", "Holy Knight", "Paragon", "Exemplar"),
                starterItemIds = listOf(2, 11, 13, 17, 21),
            ),
            ClassDefinition(
                id = 7, name = "Mystic", minHits = 5, hitDelta = 4, expTablePercent = 20,
                magerySchool = MagerySchool.KAI, mageryLevel = 1, combatLevel = 5,
                isMartialArtist = true,
                levelTitles = listOf("Initiate", "Novitiate", "Disciple", "Monk", "Ascetic", "Sensei", "Shifu", "Master", "Grandmaster", "Sage", "Enlightened"),
                starterItemIds = listOf(15, 16, 21),
            ),
            ClassDefinition(
                id = 8, name = "Bard", minHits = 5, hitDelta = 3, expTablePercent = 15,
                magerySchool = MagerySchool.BARD, mageryLevel = 2, combatLevel = 3,
                levelTitles = listOf("Minstrel", "Busker", "Troubadour", "Jongleur", "Skald", "Chronicler", "Balladeer", "Virtuoso", "Lorekeeper", "Master Bard", "Maestro"),
                starterItemIds = listOf(1, 10, 16, 21),
            ),
            ClassDefinition(
                id = 9, name = "Druid", minHits = 4, hitDelta = 4, expTablePercent = 20,
                magerySchool = MagerySchool.DRUID, mageryLevel = 3, combatLevel = 3,
                levelTitles = listOf("Aspirant", "Ovate", "Herbalist", "Naturalist", "Shaman", "Grovekeeper", "Earthcaller", "Archdruid", "Wildspeaker", "Elder", "Avatar"),
                starterItemIds = listOf(5, 10, 18, 21, 24),
            ),
        )
    }
}
