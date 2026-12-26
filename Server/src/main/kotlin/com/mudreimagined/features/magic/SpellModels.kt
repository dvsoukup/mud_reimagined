package com.mudreimagined.features.magic

enum class MagerySchool(val code: Int, val displayName: String, val resourceLabel: String) {
    NONE(0, "None", ""),
    MAGE(1, "Mage", "MA"),
    PRIEST(2, "Priest", "MA"),
    DRUID(3, "Druid", "MA"),
    BARD(4, "Bard", "MA"),
    KAI(5, "Kai", "KAI"),
}

enum class SpellTargetType {
    SELF,
    BENEFICIAL_SINGLE,
    OFFENSIVE_SINGLE,
    OFFENSIVE_ROOM_AOE,
}

enum class SpellEffectKind {
    DAMAGE,
    HEAL,
    BUFF_AC,
    BUFF_STR,
    BUFF_HASTE,
    BUFF_BLESS,
    BUFF_LIGHT,
    DEBUFF_POISON,
    CURE_POISON,
}

enum class ElementType {
    NONE,
    FIRE,
    COLD,
    LIGHTNING,
    POISON,
    HOLY,
}

data class SpellDefinition(
    val id: Int,
    val shortName: String,
    val name: String,
    val school: MagerySchool,
    val minLevel: Int,
    val manaCost: Int,
    val difficulty: Int, // MajorMUD cast chance = min(98, SC + difficulty)
    val energyCost: Int, // > 0 repeats in combat rounds; 0 = instant
    val targetType: SpellTargetType,
    val effectKind: SpellEffectKind,
    val element: ElementType = ElementType.NONE,
    val minBase: Int,
    val maxBase: Int,
    val minInc: Int = 1,
    val minIncLvls: Int = 2,
    val maxInc: Int = 2,
    val maxIncLvls: Int = 1,
    val levelCap: Int = 30,
    val durationTicks: Int = 0, // 1 tick = 3s medium tick
    val castMessage: String,
    val wearOffMessage: String = "",
)

data class ActiveSpellEffect(
    val spellId: Int,
    val name: String,
    val effectKind: SpellEffectKind,
    val magnitude: Int,
    var remainingTicks: Int, // Decremented every 3s medium tick
    val beneficial: Boolean,
    val wearOffMessage: String,
    val sourceName: String = "Self",
) {
    val remainingSeconds: Int get() = (remainingTicks * 3).coerceAtLeast(0)
}

interface SpellCatalogRepository {
    fun getById(id: Int): SpellDefinition?
    fun findByNameOrShort(query: String): SpellDefinition?
    fun getStarterSpellsForSchool(school: MagerySchool): List<SpellDefinition>
    fun allSpells(): List<SpellDefinition>
}

class InMemorySpellCatalogRepository : SpellCatalogRepository {
    private val spells: Map<Int, SpellDefinition> = listOf(
        // Mage / Warlock spells
        SpellDefinition(
            id = 1, shortName = "mmis", name = "Magic Missile", school = MagerySchool.MAGE,
            minLevel = 1, manaCost = 3, difficulty = 30, energyCost = 500,
            targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.NONE,
            minBase = 6, maxBase = 12, minInc = 1, minIncLvls = 1, maxInc = 2, maxIncLvls = 1, levelCap = 20,
            castMessage = "bolts of arcane force streak toward",
        ),
        SpellDefinition(
            id = 2, shortName = "lbolt", name = "Lightning Bolt", school = MagerySchool.MAGE,
            minLevel = 3, manaCost = 6, difficulty = 20, energyCost = 600,
            targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.LIGHTNING,
            minBase = 12, maxBase = 24, minInc = 2, minIncLvls = 1, maxInc = 3, maxIncLvls = 1, levelCap = 30,
            castMessage = "a crackling bolt of lightning arcs into",
        ),
        SpellDefinition(
            id = 3, shortName = "fbal", name = "Fireball", school = MagerySchool.MAGE,
            minLevel = 5, manaCost = 10, difficulty = 15, energyCost = 750,
            targetType = SpellTargetType.OFFENSIVE_ROOM_AOE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.FIRE,
            minBase = 14, maxBase = 28, minInc = 2, minIncLvls = 1, maxInc = 4, maxIncLvls = 1, levelCap = 35,
            castMessage = "a roaring sphere of flame erupts across the room!",
        ),
        SpellDefinition(
            id = 4, shortName = "shld", name = "Arcane Shield", school = MagerySchool.MAGE,
            minLevel = 1, manaCost = 4, difficulty = 35, energyCost = 0,
            targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_AC,
            minBase = 4, maxBase = 6, minInc = 1, minIncLvls = 4, maxInc = 1, maxIncLvls = 3, levelCap = 25,
            durationTicks = 40, // 120s
            castMessage = "a shimmering barrier of force surrounds",
            wearOffMessage = "Your arcane shield shimmers and fades away.",
        ),
        SpellDefinition(
            id = 5, shortName = "cure", name = "Cure Light Wounds", school = MagerySchool.PRIEST,
            minLevel = 1, manaCost = 4, difficulty = 35, energyCost = 0,
            targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.HEAL, element = ElementType.HOLY,
            minBase = 10, maxBase = 20, minInc = 2, minIncLvls = 1, maxInc = 3, maxIncLvls = 1, levelCap = 25,
            castMessage = "warm golden light knits the wounds of",
        ),
        SpellDefinition(
            id = 6, shortName = "blss", name = "Bless", school = MagerySchool.PRIEST,
            minLevel = 1, manaCost = 5, difficulty = 35, energyCost = 0,
            targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_BLESS,
            minBase = 5, maxBase = 8, minInc = 1, minIncLvls = 5, maxInc = 1, maxIncLvls = 4, levelCap = 25,
            durationTicks = 50, // 150s
            castMessage = "a radiant blessing descends upon",
            wearOffMessage = "The divine blessing upon you fades.",
        ),
        SpellDefinition(
            id = 7, shortName = "cpoi", name = "Cure Poison", school = MagerySchool.PRIEST,
            minLevel = 2, manaCost = 5, difficulty = 30, energyCost = 0,
            targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.CURE_POISON,
            minBase = 1, maxBase = 1,
            castMessage = "purifying radiance cleanses the venom from",
        ),
        SpellDefinition(
            id = 8, shortName = "hast", name = "Haste", school = MagerySchool.MAGE,
            minLevel = 4, manaCost = 8, difficulty = 20, energyCost = 0,
            targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_HASTE,
            minBase = 75, maxBase = 75, // 75% weapon EU speed modifier (faster swings!)
            durationTicks = 30, // 90s
            castMessage = "crackling momentum accelerates",
            wearOffMessage = "You feel your movements slow back to normal.",
        ),
        SpellDefinition(
            id = 9, shortName = "stren", name = "Strength", school = MagerySchool.DRUID,
            minLevel = 1, manaCost = 5, difficulty = 30, energyCost = 0,
            targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_STR,
            minBase = 8, maxBase = 12, minInc = 1, minIncLvls = 3, maxInc = 1, maxIncLvls = 2, levelCap = 20,
            durationTicks = 45,
            castMessage = "primal vigor surges through",
            wearOffMessage = "Your surge of primal strength subsides.",
        ),
        SpellDefinition(
            id = 10, shortName = "pois", name = "Venom Strike", school = MagerySchool.DRUID,
            minLevel = 1, manaCost = 5, difficulty = 25, energyCost = 500,
            targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DEBUFF_POISON, element = ElementType.POISON,
            minBase = 3, maxBase = 6, minInc = 1, minIncLvls = 3, maxInc = 1, maxIncLvls = 2, levelCap = 25,
            durationTicks = 15,
            castMessage = "a cloud of stinging venom engulfs",
            wearOffMessage = "The venom coursing through your veins dissipates.",
        ),
        SpellDefinition(
            id = 11, shortName = "illu", name = "Illumination", school = MagerySchool.MAGE,
            minLevel = 1, manaCost = 3, difficulty = 40, energyCost = 0,
            targetType = SpellTargetType.SELF, effectKind = SpellEffectKind.BUFF_LIGHT,
            minBase = 150, maxBase = 150,
            durationTicks = 60, // 180s
            castMessage = "a floating orb of pale light ignites beside",
            wearOffMessage = "Your floating orb of light winks out.",
        ),
        SpellDefinition(
            id = 12, shortName = "smite", name = "Holy Smite", school = MagerySchool.PRIEST,
            minLevel = 1, manaCost = 4, difficulty = 30, energyCost = 550,
            targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.HOLY,
            minBase = 7, maxBase = 14, minInc = 1, minIncLvls = 1, maxInc = 2, maxIncLvls = 1, levelCap = 25,
            castMessage = "a pillar of searing light strikes",
        ),
        SpellDefinition(
            id = 13, shortName = "song", name = "Battle Hymn", school = MagerySchool.BARD,
            minLevel = 1, manaCost = 4, difficulty = 35, energyCost = 0,
            targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_BLESS,
            minBase = 6, maxBase = 10, minInc = 1, minIncLvls = 4, maxInc = 1, maxIncLvls = 3, levelCap = 25,
            durationTicks = 40,
            castMessage = "an inspiring battle hymn rallies",
            wearOffMessage = "The echoes of the battle hymn fade away.",
        ),
        SpellDefinition(
            id = 14, shortName = "kheal", name = "Kai Mend", school = MagerySchool.KAI,
            minLevel = 2, manaCost = 1, difficulty = 200, energyCost = 0,
            targetType = SpellTargetType.SELF, effectKind = SpellEffectKind.HEAL,
            minBase = 15, maxBase = 25, minInc = 3, minIncLvls = 1, maxInc = 5, maxIncLvls = 1, levelCap = 30,
            castMessage = "centered inner energy mends the body of",
        ),
        SpellDefinition(
            id = 15, shortName = "bark", name = "Barkskin", school = MagerySchool.DRUID,
            minLevel = 1, manaCost = 4, difficulty = 35, energyCost = 0,
            targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_AC,
            minBase = 5, maxBase = 8, minInc = 1, minIncLvls = 3, maxInc = 1, maxIncLvls = 2, levelCap = 25,
            durationTicks = 50,
            castMessage = "thick, iron-hard bark sheaths the skin of",
            wearOffMessage = "The protective barkskin around you crumbles away.",
        ),
    ).associateBy { it.id }

    override fun getById(id: Int): SpellDefinition? = spells[id]

    override fun findByNameOrShort(query: String): SpellDefinition? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return spells.values.firstOrNull { it.shortName.equals(q, ignoreCase = true) }
            ?: spells.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: spells.values.firstOrNull { it.name.startsWith(q, ignoreCase = true) || it.shortName.startsWith(q, ignoreCase = true) }
    }

    override fun getStarterSpellsForSchool(school: MagerySchool): List<SpellDefinition> = when (school) {
        MagerySchool.MAGE -> listOfNotNull(spells[1], spells[4], spells[11])
        MagerySchool.PRIEST -> listOfNotNull(spells[5], spells[6], spells[12], spells[7])
        MagerySchool.DRUID -> listOfNotNull(spells[5], spells[9], spells[10], spells[15])
        MagerySchool.BARD -> listOfNotNull(spells[1], spells[13], spells[5])
        MagerySchool.KAI -> listOfNotNull(spells[14])
        MagerySchool.NONE -> emptyList()
    }

    override fun allSpells(): List<SpellDefinition> = spells.values.toList()
}
