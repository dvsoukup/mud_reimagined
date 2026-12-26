package com.mudreimagined.features.character

import com.mudreimagined.features.magic.MagerySchool

interface CharacterCatalogRepository {
    fun getRace(id: Int): RaceDefinition?
    fun findRace(query: String): RaceDefinition?
    fun allRaces(): List<RaceDefinition>
    fun getClass(id: Int): ClassDefinition?
    fun findClass(query: String): ClassDefinition?
    fun allClasses(): List<ClassDefinition>
}

class InMemoryCharacterCatalogRepository : CharacterCatalogRepository {
    private val races: Map<Int, RaceDefinition> = listOf(
        RaceDefinition(
            id = 1, name = "Human",
            minStats = PrimaryStats(45, 45, 45, 45, 45, 45),
            maxStats = PrimaryStats(100, 100, 100, 100, 100, 100),
            hpPerLevel = 0, expTablePercent = 0, baseCp = 40,
        ),
        RaceDefinition(
            id = 2, name = "Elf",
            minStats = PrimaryStats(35, 55, 50, 55, 35, 55),
            maxStats = PrimaryStats(85, 115, 105, 115, 85, 115),
            hpPerLevel = -1, expTablePercent = 15, baseCp = 35,
            hasRaceStealth = true, nightVision = 80,
        ),
        RaceDefinition(
            id = 3, name = "Dwarf",
            minStats = PrimaryStats(55, 35, 50, 35, 60, 35),
            maxStats = PrimaryStats(110, 85, 105, 85, 120, 85),
            hpPerLevel = 2, expTablePercent = 10, baseCp = 35,
            naturalAc = 2, nightVision = 100,
        ),
        RaceDefinition(
            id = 4, name = "Half-Orc",
            minStats = PrimaryStats(60, 30, 35, 45, 55, 25),
            maxStats = PrimaryStats(120, 80, 85, 95, 115, 75),
            hpPerLevel = 2, expTablePercent = 10, baseCp = 35,
            nightVision = 80,
        ),
        RaceDefinition(
            id = 5, name = "Gnome",
            minStats = PrimaryStats(30, 60, 55, 50, 40, 45),
            maxStats = PrimaryStats(80, 120, 115, 100, 90, 95),
            hpPerLevel = -1, expTablePercent = 10, baseCp = 35,
            nightVision = 80,
        ),
        RaceDefinition(
            id = 6, name = "Halfling",
            minStats = PrimaryStats(30, 45, 45, 65, 40, 55),
            maxStats = PrimaryStats(80, 95, 95, 125, 90, 110),
            hpPerLevel = -1, expTablePercent = 10, baseCp = 35,
            hasRaceStealth = true,
        ),
        RaceDefinition(
            id = 7, name = "Dark-Elf",
            minStats = PrimaryStats(40, 60, 55, 60, 35, 35),
            maxStats = PrimaryStats(90, 120, 110, 120, 85, 90),
            hpPerLevel = -1, expTablePercent = 25, baseCp = 30,
            hasRaceStealth = true, nightVision = 140,
        ),
        RaceDefinition(
            id = 8, name = "Half-Ogre",
            minStats = PrimaryStats(70, 25, 30, 30, 65, 20),
            maxStats = PrimaryStats(130, 70, 75, 80, 125, 65),
            hpPerLevel = 3, expTablePercent = 20, baseCp = 30,
            naturalAc = 3,
        ),
    ).associateBy { it.id }

    private val classes: Map<Int, ClassDefinition> = listOf(
        ClassDefinition(
            id = 1, name = "Warrior", minHits = 7, hitDelta = 4, expTablePercent = 0,
            magerySchool = MagerySchool.NONE, mageryLevel = 0, combatLevel = 5,
            levelTitles = listOf("Squire", "Footman", "Soldier", "Mercenary", "Veteran", "Champion", "Warlord"),
            starterItemIds = listOf(2, 11, 13, 16, 21),
        ),
        ClassDefinition(
            id = 2, name = "Mage", minHits = 3, hitDelta = 3, expTablePercent = 25,
            magerySchool = MagerySchool.MAGE, mageryLevel = 3, combatLevel = 2,
            levelTitles = listOf("Apprentice", "Acolyte", "Evoker", "Conjurer", "Sorcerer", "Archmage", "Grand Magus"),
            starterItemIds = listOf(5, 15, 16, 23, 21),
        ),
        ClassDefinition(
            id = 3, name = "Priest", minHits = 5, hitDelta = 3, expTablePercent = 15,
            magerySchool = MagerySchool.PRIEST, mageryLevel = 3, combatLevel = 3,
            levelTitles = listOf("Novice", "Cleric", "Curate", "Prelate", "Bishop", "High Priest", "Patriarch"),
            starterItemIds = listOf(6, 10, 13, 21, 24),
        ),
        ClassDefinition(
            id = 4, name = "Thief", minHits = 4, hitDelta = 4, expTablePercent = 5,
            magerySchool = MagerySchool.NONE, mageryLevel = 0, combatLevel = 4,
            hasClassStealth = true,
            levelTitles = listOf("Pickpocket", "Cutpurse", "Burglar", "Rogue", "Shadowblade", "Master Thief", "Phantom"),
            starterItemIds = listOf(4, 10, 16, 21),
        ),
        ClassDefinition(
            id = 5, name = "Ranger", minHits = 6, hitDelta = 4, expTablePercent = 20,
            magerySchool = MagerySchool.DRUID, mageryLevel = 2, combatLevel = 4,
            hasClassStealth = true,
            levelTitles = listOf("Scout", "Pathfinder", "Tracker", "Warden", "Strider", "Forest Lord", "Beastmaster"),
            starterItemIds = listOf(1, 10, 18, 20, 21),
        ),
        ClassDefinition(
            id = 6, name = "Paladin", minHits = 7, hitDelta = 3, expTablePercent = 30,
            magerySchool = MagerySchool.PRIEST, mageryLevel = 2, combatLevel = 5,
            levelTitles = listOf("Gallant", "Crusader", "Templar", "Cavalier", "Justiciar", "Holy Knight", "Exemplar"),
            starterItemIds = listOf(2, 11, 13, 17, 21),
        ),
        ClassDefinition(
            id = 7, name = "Mystic", minHits = 5, hitDelta = 4, expTablePercent = 20,
            magerySchool = MagerySchool.KAI, mageryLevel = 1, combatLevel = 5,
            isMartialArtist = true,
            levelTitles = listOf("Initiate", "Disciple", "Monk", "Sensei", "Master", "Grandmaster", "Enlightened"),
            starterItemIds = listOf(15, 16, 21),
        ),
        ClassDefinition(
            id = 8, name = "Bard", minHits = 5, hitDelta = 3, expTablePercent = 15,
            magerySchool = MagerySchool.BARD, mageryLevel = 2, combatLevel = 3,
            levelTitles = listOf("Minstrel", "Troubadour", "Skald", "Chronicler", "Virtuoso", "Lorekeeper", "Maestro"),
            starterItemIds = listOf(1, 10, 16, 21),
        ),
        ClassDefinition(
            id = 9, name = "Druid", minHits = 4, hitDelta = 4, expTablePercent = 20,
            magerySchool = MagerySchool.DRUID, mageryLevel = 3, combatLevel = 3,
            levelTitles = listOf("Aspirant", "Herbalist", "Ovat", "Shaman", "Archdruid", "Hierophant", "Elder"),
            starterItemIds = listOf(5, 10, 18, 21, 24),
        ),
    ).associateBy { it.id }

    override fun getRace(id: Int): RaceDefinition? = races[id]

    override fun findRace(query: String): RaceDefinition? {
        val q = query.trim().lowercase()
        return races.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: races.values.firstOrNull { it.name.startsWith(q, ignoreCase = true) }
    }

    override fun allRaces(): List<RaceDefinition> = races.values.toList()

    override fun getClass(id: Int): ClassDefinition? = classes[id]

    override fun findClass(query: String): ClassDefinition? {
        val q = query.trim().lowercase()
        return classes.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: classes.values.firstOrNull { it.name.startsWith(q, ignoreCase = true) }
    }

    override fun allClasses(): List<ClassDefinition> = classes.values.toList()
}
