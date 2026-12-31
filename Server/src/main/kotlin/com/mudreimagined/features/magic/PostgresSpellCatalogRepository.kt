package com.mudreimagined.features.magic

import com.mudreimagined.shared.database.DataSourceProvider
import org.slf4j.LoggerFactory

/**
 * PostgreSQL-backed [SpellCatalogRepository] reading casted spells from `content.spells`,
 * with graceful fallback to [InMemorySpellCatalogRepository] when the database is unavailable
 * or returns no rows.
 */
class PostgresSpellCatalogRepository(
    private val dataSourceProvider: DataSourceProvider,
    private val fallback: SpellCatalogRepository = InMemorySpellCatalogRepository(),
) : SpellCatalogRepository {

    private val logger = LoggerFactory.getLogger(PostgresSpellCatalogRepository::class.java)
    private val spellsById: Map<Int, SpellDefinition> by lazy { loadSpellsOrFallback() }

    /**
     * Returns the [SpellDefinition] matching [id], or `null` if unknown.
     */
    override fun getById(id: Int): SpellDefinition? = spellsById[id]

    /**
     * Looks up a spell by exact short name, exact full name, or prefix match.
     */
    override fun findByNameOrShort(query: String): SpellDefinition? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return spellsById.values.firstOrNull { it.shortName.equals(q, ignoreCase = true) }
            ?: spellsById.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: spellsById.values.firstOrNull {
                it.name.startsWith(q, ignoreCase = true) || it.shortName.startsWith(q, ignoreCase = true)
            }
    }

    /**
     * Returns starter spells for [school], preferring low-level database spells or delegating
     * to [fallback] when none are tagged for the school.
     */
    override fun getStarterSpellsForSchool(school: MagerySchool): List<SpellDefinition> {
        if (school == MagerySchool.NONE) return emptyList()
        val dbStarters = spellsById.values
            .filter { it.school == school && it.minLevel <= MAX_STARTER_SPELL_LEVEL }
            .sortedBy { it.id }
            .take(MAX_STARTER_SPELLS_PER_SCHOOL)
        return dbStarters.ifEmpty { fallback.getStarterSpellsForSchool(school) }
    }

    /**
     * Returns all loaded spells in the catalog.
     */
    override fun allSpells(): List<SpellDefinition> = spellsById.values.toList()

    private fun loadSpellsOrFallback(): Map<Int, SpellDefinition> {
        val loaded = runCatching { loadSpellsFromDb() }
            .onFailure { ex ->
                logger.warn(
                    "Could not load content.spells from PostgreSQL (falling back to InMemorySpellCatalogRepository): {}",
                    ex.message,
                )
            }
            .getOrDefault(emptyMap())
        return loaded.ifEmpty { fallback.allSpells().associateBy { it.id } }
    }

    private fun loadSpellsFromDb(): Map<Int, SpellDefinition> {
        val result = linkedMapOf<Int, SpellDefinition>()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(
                """
                SELECT
                    id,
                    short_name,
                    name,
                    level,
                    magery_a,
                    mana,
                    difficulty,
                    energy,
                    spell_type,
                    resist_type,
                    attack_type,
                    min_value,
                    max_value,
                    min_increase,
                    levels_min_increase,
                    max_increase,
                    levels_max_increase,
                    level_cap,
                    duration,
                    description
                FROM content.spells
                ORDER BY id
                """.trimIndent(),
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        val name = rs.getString("name")?.trim().orEmpty().ifEmpty { "Spell $id" }
                        val shortName = rs.getString("short_name")?.trim().orEmpty()
                            .ifEmpty { name.lowercase().replace(" ", "").take(DEFAULT_SHORT_NAME_LEN) }
                        val school = mapMagerySchool(rs.getInt("magery_a"))
                        val spellType = rs.getInt("spell_type")
                        val attackType = rs.getInt("attack_type")
                        val resistType = rs.getInt("resist_type")
                        val targetType = mapTargetType(spellType, attackType)
                        val effectKind = mapEffectKind(spellType, attackType, name)
                        val element = mapElement(resistType, name)

                        result[id] = SpellDefinition(
                            id = id,
                            shortName = shortName,
                            name = name,
                            school = school,
                            minLevel = rs.getInt("level").coerceAtLeast(DEFAULT_MIN_LEVEL),
                            manaCost = rs.getInt("mana").coerceAtLeast(0),
                            difficulty = rs.getInt("difficulty"),
                            energyCost = rs.getInt("energy").coerceAtLeast(0),
                            targetType = targetType,
                            effectKind = effectKind,
                            element = element,
                            minBase = rs.getInt("min_value").coerceAtLeast(1),
                            maxBase = rs.getInt("max_value").coerceAtLeast(1),
                            minInc = rs.getInt("min_increase").coerceAtLeast(0),
                            minIncLvls = rs.getInt("levels_min_increase").coerceAtLeast(0),
                            maxInc = rs.getInt("max_increase").coerceAtLeast(0),
                            maxIncLvls = rs.getInt("levels_max_increase").coerceAtLeast(0),
                            levelCap = rs.getInt("level_cap").coerceAtLeast(0),
                            durationTicks = rs.getInt("duration").coerceAtLeast(0),
                            castMessage = rs.getString("description")?.trim().orEmpty()
                                .ifEmpty { "arcane energy erupts from $name toward" },
                        )
                    }
                }
            }
        }
        return result
    }

    private fun mapMagerySchool(code: Int): MagerySchool = when (code) {
        MagerySchool.MAGE.code -> MagerySchool.MAGE
        MagerySchool.PRIEST.code -> MagerySchool.PRIEST
        MagerySchool.DRUID.code -> MagerySchool.DRUID
        MagerySchool.BARD.code -> MagerySchool.BARD
        MagerySchool.KAI.code -> MagerySchool.KAI
        else -> MagerySchool.NONE
    }

    private fun mapTargetType(spellType: Int, attackType: Int): SpellTargetType = when {
        spellType == DB_TARGET_SELF -> SpellTargetType.SELF
        spellType == DB_TARGET_ROOM_AOE || attackType == DB_ATTACK_ROOM_AOE -> SpellTargetType.OFFENSIVE_ROOM_AOE
        spellType == DB_TARGET_BENEFICIAL -> SpellTargetType.BENEFICIAL_SINGLE
        else -> SpellTargetType.OFFENSIVE_SINGLE
    }

    private fun mapEffectKind(spellType: Int, attackType: Int, name: String): SpellEffectKind {
        val lower = name.lowercase()
        return when {
            lower.contains("cure poison") -> SpellEffectKind.CURE_POISON
            lower.contains("cure") || lower.contains("heal") || lower.contains("mend") -> SpellEffectKind.HEAL
            lower.contains("regen") -> SpellEffectKind.BUFF_REGEN
            lower.contains("haste") -> SpellEffectKind.BUFF_HASTE
            lower.contains("bless") || lower.contains("hymn") -> SpellEffectKind.BUFF_BLESS
            lower.contains("shield") -> SpellEffectKind.BUFF_SHIELD
            lower.contains("bark") || lower.contains("armor") -> SpellEffectKind.BUFF_AC
            lower.contains("strength") -> SpellEffectKind.BUFF_STR
            lower.contains("light") || lower.contains("illuminat") -> SpellEffectKind.BUFF_LIGHT
            lower.contains("poison") || lower.contains("venom") -> SpellEffectKind.DEBUFF_POISON
            lower.contains("hold") || lower.contains("stun") || lower.contains("paralyz") -> SpellEffectKind.DEBUFF_STUN
            lower.contains("slow") -> SpellEffectKind.DEBUFF_SLOW
            lower.contains("blind") -> SpellEffectKind.DEBUFF_BLIND
            spellType == DB_TARGET_BENEFICIAL && attackType == 0 -> SpellEffectKind.BUFF_AC
            else -> SpellEffectKind.DAMAGE
        }
    }

    private fun mapElement(resistType: Int, name: String): ElementType {
        val lower = name.lowercase()
        return when {
            resistType == DB_RESIST_FIRE || lower.contains("fire") || lower.contains("flame") -> ElementType.FIRE
            resistType == DB_RESIST_COLD || lower.contains("cold") || lower.contains("ice") || lower.contains("hail") || lower.contains("frost") -> ElementType.COLD
            resistType == DB_RESIST_LIGHTNING || lower.contains("lightning") || lower.contains("shock") -> ElementType.LIGHTNING
            resistType == DB_RESIST_ACID || lower.contains("acid") -> ElementType.ACID
            resistType == DB_RESIST_POISON || lower.contains("poison") || lower.contains("venom") -> ElementType.POISON
            resistType == DB_RESIST_HOLY || lower.contains("holy") || lower.contains("smite") -> ElementType.HOLY
            resistType == DB_RESIST_SHADOW || lower.contains("shadow") || lower.contains("dark") || lower.contains("necrotic") -> ElementType.SHADOW
            resistType == DB_RESIST_ARCANE || lower.contains("arcane") || lower.contains("magic") -> ElementType.ARCANE
            else -> ElementType.NONE
        }
    }

    companion object {
        private const val DEFAULT_MIN_LEVEL = 1
        private const val DEFAULT_SHORT_NAME_LEN = 6
        private const val MAX_STARTER_SPELL_LEVEL = 2
        private const val MAX_STARTER_SPELLS_PER_SCHOOL = 4

        private const val DB_TARGET_SELF = 1
        private const val DB_TARGET_BENEFICIAL = 2
        private const val DB_TARGET_ROOM_AOE = 4
        private const val DB_ATTACK_ROOM_AOE = 4

        private const val DB_RESIST_FIRE = 1
        private const val DB_RESIST_COLD = 2
        private const val DB_RESIST_LIGHTNING = 3
        private const val DB_RESIST_ACID = 4
        private const val DB_RESIST_POISON = 5
        private const val DB_RESIST_HOLY = 6
        private const val DB_RESIST_SHADOW = 7
        private const val DB_RESIST_ARCANE = 8
    }
}
