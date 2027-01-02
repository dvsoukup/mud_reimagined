package com.mudreimagined.features.character

import com.mudreimagined.features.magic.MagerySchool
import com.mudreimagined.shared.database.DataSourceProvider

/**
 * PostgreSQL-backed implementation of [CharacterCatalogRepository] reading from the
 * normalized content schema:
 * - content.character_races + content.character_race_stat_bounds + content.character_race_abilities
 * - content.character_classes + content.character_class_abilities
 */
class PostgresCharacterCatalogRepository(
    private val dataSourceProvider: DataSourceProvider,
) : CharacterCatalogRepository {

    private val racesById: Map<Int, RaceDefinition> by lazy { loadRacesOrFallback() }
    private val classesById: Map<Int, ClassDefinition> by lazy { loadClassesOrFallback() }

    override fun getRace(id: Int): RaceDefinition? = racesById[id]

    override fun findRace(query: String): RaceDefinition? {
        val q = query.trim().lowercase()
        return racesById.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: racesById.values.firstOrNull { it.name.startsWith(q, ignoreCase = true) }
    }

    override fun allRaces(): List<RaceDefinition> = racesById.values.toList()

    override fun getClass(id: Int): ClassDefinition? = classesById[id]

    override fun findClass(query: String): ClassDefinition? {
        val q = query.trim().lowercase()
        return classesById.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: classesById.values.firstOrNull { it.name.startsWith(q, ignoreCase = true) }
    }

    override fun allClasses(): List<ClassDefinition> = classesById.values.toList()

    /**
     * Loads playable races from PostgreSQL, falling back to the canonical 11 initial playable races
     * in [InMemoryCharacterCatalogRepository.INITIAL_PLAYABLE_RACES] if the database is unavailable or empty.
     */
    private fun loadRacesOrFallback(): Map<Int, RaceDefinition> {
        val loaded = runCatching { loadRaces() }.getOrDefault(emptyMap())
        return loaded.ifEmpty {
            InMemoryCharacterCatalogRepository.INITIAL_PLAYABLE_RACES.associateBy { it.id }
        }
    }

    /**
     * Loads playable classes from PostgreSQL, falling back to [InMemoryCharacterCatalogRepository.INITIAL_PLAYABLE_CLASSES]
     * if the database is unavailable or empty.
     */
    private fun loadClassesOrFallback(): Map<Int, ClassDefinition> {
        val loaded = runCatching { loadClasses() }.getOrDefault(emptyMap())
        return loaded.ifEmpty {
            InMemoryCharacterCatalogRepository.INITIAL_PLAYABLE_CLASSES.associateBy { it.id }
        }
    }

    private fun loadRaces(): Map<Int, RaceDefinition> {
        val statBoundsByRace = mutableMapOf<Int, MutableMap<String, Pair<Int, Int>>>()
        val abilitiesByRace = mutableMapOf<Int, MutableList<Pair<Int, Int>>>()
        val result = linkedMapOf<Int, RaceDefinition>()

        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(
                "SELECT race_id, stat_key, min_value, max_value FROM content.character_race_stat_bounds"
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        val map = statBoundsByRace.computeIfAbsent(rs.getInt("race_id")) { mutableMapOf() }
                        map[rs.getString("stat_key")] = rs.getInt("min_value") to rs.getInt("max_value")
                    }
                }
            }

            conn.prepareStatement(
                "SELECT race_id, ability_id, ability_value FROM content.character_race_abilities ORDER BY race_id, slot_index"
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        abilitiesByRace
                            .computeIfAbsent(rs.getInt("race_id")) { mutableListOf() }
                            .add(rs.getInt("ability_id") to rs.getInt("ability_value"))
                    }
                }
            }

            conn.prepareStatement(
                "SELECT id, name, hp_bonus, cp, exp_percent FROM content.character_races ORDER BY id"
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        val bounds = statBoundsByRace[id].orEmpty()
                        val abilities = abilitiesByRace[id].orEmpty()
                        val nightVision = abilities.firstOrNull { it.first == ABILITY_NIGHT_VISION }?.second ?: 0
                        val hasStealth = abilities.any { it.first == ABILITY_STEALTH }
                        val naturalAc = abilities.firstOrNull { it.first == ABILITY_NATURAL_AC }?.second ?: 0

                        result[id] = RaceDefinition(
                            id = id,
                            name = rs.getString("name")?.trim()?.ifEmpty { null } ?: "Race $id",
                            minStats = PrimaryStats(
                                strength = bounds["strength"]?.first ?: 40,
                                intellect = bounds["intellect"]?.first ?: 40,
                                willpower = bounds["willpower"]?.first ?: 40,
                                agility = bounds["agility"]?.first ?: 40,
                                health = bounds["health"]?.first ?: 40,
                                charm = bounds["charm"]?.first ?: 40,
                            ),
                            maxStats = PrimaryStats(
                                strength = bounds["strength"]?.second ?: 100,
                                intellect = bounds["intellect"]?.second ?: 100,
                                willpower = bounds["willpower"]?.second ?: 100,
                                agility = bounds["agility"]?.second ?: 100,
                                health = bounds["health"]?.second ?: 100,
                                charm = bounds["charm"]?.second ?: 100,
                            ),
                            hpPerLevel = rs.getInt("hp_bonus"),
                            expTablePercent = rs.getInt("exp_percent"),
                            baseCp = rs.getInt("cp"),
                            hasRaceStealth = hasStealth,
                            naturalAc = naturalAc,
                            nightVision = nightVision,
                        )
                    }
                }
            }
        }
        return result
    }

    private fun loadClasses(): Map<Int, ClassDefinition> {
        val abilitiesByClass = mutableMapOf<Int, MutableList<Pair<Int, Int>>>()
        val result = linkedMapOf<Int, ClassDefinition>()

        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(
                "SELECT class_id, ability_id, ability_value FROM content.character_class_abilities ORDER BY class_id, slot_index"
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        abilitiesByClass
                            .computeIfAbsent(rs.getInt("class_id")) { mutableListOf() }
                            .add(rs.getInt("ability_id") to rs.getInt("ability_value"))
                    }
                }
            }

            conn.prepareStatement(
                """
                SELECT id, name, min_hp, max_hp, exp_percent, magic_type, magic_level, weapon, armour, combat
                FROM content.character_classes
                ORDER BY id
                """.trimIndent()
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        val name = rs.getString("name")?.trim()?.ifEmpty { null } ?: "Class $id"
                        val minHp = rs.getInt("min_hp")
                        val maxHp = rs.getInt("max_hp")
                        val abilities = abilitiesByClass[id].orEmpty()

                        result[id] = ClassDefinition(
                            id = id,
                            name = name,
                            minHits = minHp,
                            hitDelta = (maxHp - minHp).coerceAtLeast(1),
                            expTablePercent = rs.getInt("exp_percent"),
                            magerySchool = mapMagerySchool(rs.getInt("magic_type")),
                            mageryLevel = rs.getInt("magic_level"),
                            combatLevel = rs.getInt("combat"),
                            hasClassStealth = abilities.any { it.first == ABILITY_STEALTH },
                            isMartialArtist = abilities.any { it.first == ABILITY_MARTIAL_ARTS },
                            levelTitles = listOf(name),
                            starterItemIds = emptyList(),
                            maxArmorType = rs.getInt("armour").coerceAtLeast(0),
                            weaponTypeCode = rs.getInt("weapon").coerceAtLeast(0),
                        )
                    }
                }
            }
        }
        return result
    }

    private fun mapMagerySchool(magicType: Int): MagerySchool = when (magicType) {
        1 -> MagerySchool.MAGE
        2 -> MagerySchool.PRIEST
        3 -> MagerySchool.DRUID
        4 -> MagerySchool.BARD
        5 -> MagerySchool.KAI
        else -> MagerySchool.NONE
    }

    companion object {
        private const val ABILITY_NIGHT_VISION = 13
        private const val ABILITY_NATURAL_AC = 36
        private const val ABILITY_STEALTH = 102
        private const val ABILITY_MARTIAL_ARTS = 58
    }
}
