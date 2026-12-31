package com.mudreimagined.features.magic

/**
 * MajorMUD-inspired spellcasting schools and their primary mana/kai resource labels.
 */
enum class MagerySchool(val code: Int, val displayName: String, val resourceLabel: String) {
    NONE(0, "None", ""),
    MAGE(1, "Mage", "MA"),
    PRIEST(2, "Priest", "MA"),
    DRUID(3, "Druid", "MA"),
    BARD(4, "Bard", "MA"),
    KAI(5, "Kai", "KAI"),
}

/**
 * Targeting mode determining which actors a spell affects upon cast.
 */
enum class SpellTargetType {
    SELF,
    BENEFICIAL_SINGLE,
    OFFENSIVE_SINGLE,
    OFFENSIVE_ROOM_AOE,
}

/**
 * Functional effect applied by a spell when resolved.
 */
enum class SpellEffectKind {
    DAMAGE,
    HEAL,
    BUFF_AC,
    BUFF_STR,
    BUFF_HASTE,
    BUFF_BLESS,
    BUFF_LIGHT,
    BUFF_SHIELD,
    BUFF_REGEN,
    DEBUFF_POISON,
    DEBUFF_STUN,
    DEBUFF_SLOW,
    DEBUFF_BLIND,
    CURE_POISON,
}

/**
 * Elemental / damage-type classification used for per-target elemental resistance scaling.
 */
enum class ElementType(val displayName: String) {
    NONE("Physical"),
    FIRE("Fire"),
    COLD("Cold"),
    LIGHTNING("Lightning"),
    ACID("Acid"),
    POISON("Poison"),
    HOLY("Holy"),
    SHADOW("Shadow"),
    ARCANE("Arcane"),
}

/**
 * Static definition of a castable spell from `content.spells` or the in-memory fallback catalog.
 */
data class SpellDefinition(
    val id: Int,
    val shortName: String,
    val name: String,
    val school: MagerySchool,
    val minLevel: Int,
    val manaCost: Int,
    val difficulty: Int, // MajorMUD cast chance = min(98, SC + difficulty)
    val energyCost: Int, // > 0 consumes round energy / cast-time; 0 = instant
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
    val statusMessage: String = "",
)

/**
 * Active timed buff or debuff applied to a player or monster.
 */
data class ActiveSpellEffect(
    val spellId: Int,
    val name: String,
    val effectKind: SpellEffectKind,
    val magnitude: Int,
    var remainingTicks: Int, // Decremented every 3s medium tick
    val beneficial: Boolean,
    val wearOffMessage: String,
    val sourceName: String = "Self",
    val statusMessage: String = "",
) {
    val remainingSeconds: Int get() = (remainingTicks * SECONDS_PER_MEDIUM_TICK).coerceAtLeast(0)

    /**
     * Resolves the player-facing status line displayed in the `stat` command output.
     */
    fun displayStatusMessage(): String =
        statusMessage.ifBlank { defaultStatusMessageFor(effectKind, name) }

    companion object {
        const val SECONDS_PER_MEDIUM_TICK = 3

        fun defaultStatusMessageFor(effectKind: SpellEffectKind, spellName: String): String = when (effectKind) {
            SpellEffectKind.BUFF_AC -> "You are protected by $spellName."
            SpellEffectKind.BUFF_STR -> "You feel unusually strong!"
            SpellEffectKind.BUFF_HASTE -> "You feel remarkably swift!"
            SpellEffectKind.BUFF_BLESS -> "You feel blessed!"
            SpellEffectKind.BUFF_LIGHT -> "A floating orb of light illuminates your way."
            SpellEffectKind.BUFF_SHIELD -> "You are encased in a protective force shield."
            SpellEffectKind.BUFF_REGEN -> "Regenerative vitality courses through your body."
            SpellEffectKind.DEBUFF_POISON -> "You feel sick from poison!"
            SpellEffectKind.DEBUFF_STUN -> "You are paralyzed and unable to move!"
            SpellEffectKind.DEBUFF_SLOW -> "Your movements feel sluggish and slow."
            SpellEffectKind.DEBUFF_BLIND -> "You are blinded by magical darkness!"
            else -> "You are affected by $spellName."
        }
    }
}

/**
 * Read-only catalog of castable spells.
 */
interface SpellCatalogRepository {
    fun getById(id: Int): SpellDefinition?
    fun findByNameOrShort(query: String): SpellDefinition?
    fun getStarterSpellsForSchool(school: MagerySchool): List<SpellDefinition>
    fun allSpells(): List<SpellDefinition>
}

/**
 * In-memory [SpellCatalogRepository] providing canonical starter and core spells
 * for unit tests and offline fallback when PostgreSQL is unavailable.
 */
class InMemorySpellCatalogRepository : SpellCatalogRepository {
    private val spells: Map<Int, SpellDefinition> = DEFAULT_SPELLS.associateBy { it.id }

    override fun getById(id: Int): SpellDefinition? = spells[id]

    override fun findByNameOrShort(query: String): SpellDefinition? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return spells.values.firstOrNull { it.shortName.equals(q, ignoreCase = true) }
            ?: spells.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: spells.values.firstOrNull {
                it.name.startsWith(q, ignoreCase = true) || it.shortName.startsWith(q, ignoreCase = true)
            }
    }

    override fun getStarterSpellsForSchool(school: MagerySchool): List<SpellDefinition> = when (school) {
        MagerySchool.MAGE -> listOfNotNull(spells[SPELL_MAGIC_MISSILE], spells[SPELL_ARCANE_SHIELD], spells[SPELL_ILLUMINATION])
        MagerySchool.PRIEST -> listOfNotNull(spells[SPELL_CURE_LIGHT], spells[SPELL_BLESS], spells[SPELL_HOLY_SMITE], spells[SPELL_CURE_POISON])
        MagerySchool.DRUID -> listOfNotNull(spells[SPELL_CURE_LIGHT], spells[SPELL_STRENGTH], spells[SPELL_VENOM_STRIKE], spells[SPELL_BARKSKIN])
        MagerySchool.BARD -> listOfNotNull(spells[SPELL_MAGIC_MISSILE], spells[SPELL_BATTLE_HYMN], spells[SPELL_CURE_LIGHT])
        MagerySchool.KAI -> listOfNotNull(spells[SPELL_KAI_MEND])
        MagerySchool.NONE -> emptyList()
    }

    override fun allSpells(): List<SpellDefinition> = spells.values.toList()

    companion object {
        const val SPELL_MAGIC_MISSILE = 1
        const val SPELL_LIGHTNING_BOLT = 2
        const val SPELL_FIREBALL = 3
        const val SPELL_ARCANE_SHIELD = 4
        const val SPELL_CURE_LIGHT = 5
        const val SPELL_BLESS = 6
        const val SPELL_CURE_POISON = 7
        const val SPELL_HASTE = 8
        const val SPELL_STRENGTH = 9
        const val SPELL_VENOM_STRIKE = 10
        const val SPELL_ILLUMINATION = 11
        const val SPELL_HOLY_SMITE = 12
        const val SPELL_BATTLE_HYMN = 13
        const val SPELL_KAI_MEND = 14
        const val SPELL_BARKSKIN = 15
        const val SPELL_HAIL_STORM = 16
        const val SPELL_ACID_ARROW = 17
        const val SPELL_SHADOW_BOLT = 18
        const val SPELL_HOLD_PERSON = 19
        const val SPELL_SLOW = 20
        const val SPELL_BLINDNESS = 21
        const val SPELL_REGENERATION = 22
        const val SPELL_FORCE_SHIELD = 23

        val DEFAULT_SPELLS: List<SpellDefinition> = listOf(
            // Mage / Warlock spells
            SpellDefinition(
                id = SPELL_MAGIC_MISSILE, shortName = "mmis", name = "Magic Missile", school = MagerySchool.MAGE,
                minLevel = 1, manaCost = 3, difficulty = 30, energyCost = 500,
                targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.ARCANE,
                minBase = 6, maxBase = 12, minInc = 1, minIncLvls = 1, maxInc = 2, maxIncLvls = 1, levelCap = 20,
                castMessage = "bolts of arcane force streak toward",
            ),
            SpellDefinition(
                id = SPELL_LIGHTNING_BOLT, shortName = "lbolt", name = "Lightning Bolt", school = MagerySchool.MAGE,
                minLevel = 3, manaCost = 6, difficulty = 20, energyCost = 600,
                targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.LIGHTNING,
                minBase = 12, maxBase = 24, minInc = 2, minIncLvls = 1, maxInc = 3, maxIncLvls = 1, levelCap = 30,
                castMessage = "a crackling bolt of lightning arcs into",
            ),
            SpellDefinition(
                id = SPELL_FIREBALL, shortName = "fbal", name = "Fireball", school = MagerySchool.MAGE,
                minLevel = 5, manaCost = 10, difficulty = 15, energyCost = 750,
                targetType = SpellTargetType.OFFENSIVE_ROOM_AOE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.FIRE,
                minBase = 14, maxBase = 28, minInc = 2, minIncLvls = 1, maxInc = 4, maxIncLvls = 1, levelCap = 35,
                castMessage = "a roaring sphere of flame erupts across the room!",
            ),
            SpellDefinition(
                id = SPELL_ARCANE_SHIELD, shortName = "shld", name = "Arcane Shield", school = MagerySchool.MAGE,
                minLevel = 1, manaCost = 4, difficulty = 35, energyCost = 0,
                targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_AC,
                minBase = 4, maxBase = 6, minInc = 1, minIncLvls = 4, maxInc = 1, maxIncLvls = 3, levelCap = 25,
                durationTicks = 40, // 120s
                castMessage = "a shimmering barrier of force surrounds",
                wearOffMessage = "Your arcane shield shimmers and fades away.",
                statusMessage = "You are protected by a shimmering arcane shield.",
            ),
            SpellDefinition(
                id = SPELL_CURE_LIGHT, shortName = "cure", name = "Cure Light Wounds", school = MagerySchool.PRIEST,
                minLevel = 1, manaCost = 4, difficulty = 35, energyCost = 0,
                targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.HEAL, element = ElementType.HOLY,
                minBase = 10, maxBase = 20, minInc = 2, minIncLvls = 1, maxInc = 3, maxIncLvls = 1, levelCap = 25,
                castMessage = "warm golden light knits the wounds of",
            ),
            SpellDefinition(
                id = SPELL_BLESS, shortName = "blss", name = "Bless", school = MagerySchool.PRIEST,
                minLevel = 1, manaCost = 5, difficulty = 35, energyCost = 0,
                targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_BLESS,
                minBase = 5, maxBase = 8, minInc = 1, minIncLvls = 5, maxInc = 1, maxIncLvls = 4, levelCap = 25,
                durationTicks = 50, // 150s
                castMessage = "a radiant blessing descends upon",
                wearOffMessage = "The divine blessing upon you fades.",
                statusMessage = "You feel blessed!",
            ),
            SpellDefinition(
                id = SPELL_CURE_POISON, shortName = "cpoi", name = "Cure Poison", school = MagerySchool.PRIEST,
                minLevel = 2, manaCost = 5, difficulty = 30, energyCost = 0,
                targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.CURE_POISON,
                minBase = 1, maxBase = 1,
                castMessage = "purifying radiance cleanses the venom from",
            ),
            SpellDefinition(
                id = SPELL_HASTE, shortName = "hast", name = "Haste", school = MagerySchool.MAGE,
                minLevel = 4, manaCost = 8, difficulty = 20, energyCost = 0,
                targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_HASTE,
                minBase = 75, maxBase = 75, // 75% weapon EU speed modifier (faster swings!)
                durationTicks = 30, // 90s
                castMessage = "crackling momentum accelerates",
                wearOffMessage = "You feel your movements slow back to normal.",
                statusMessage = "You feel remarkably swift!",
            ),
            SpellDefinition(
                id = SPELL_STRENGTH, shortName = "stren", name = "Strength", school = MagerySchool.DRUID,
                minLevel = 1, manaCost = 5, difficulty = 30, energyCost = 0,
                targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_STR,
                minBase = 8, maxBase = 12, minInc = 1, minIncLvls = 3, maxInc = 1, maxIncLvls = 2, levelCap = 20,
                durationTicks = 45,
                castMessage = "primal vigor surges through",
                wearOffMessage = "Your surge of primal strength subsides.",
                statusMessage = "You feel unusually strong!",
            ),
            SpellDefinition(
                id = SPELL_VENOM_STRIKE, shortName = "pois", name = "Venom Strike", school = MagerySchool.DRUID,
                minLevel = 1, manaCost = 5, difficulty = 25, energyCost = 500,
                targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DEBUFF_POISON, element = ElementType.POISON,
                minBase = 3, maxBase = 6, minInc = 1, minIncLvls = 3, maxInc = 1, maxIncLvls = 2, levelCap = 25,
                durationTicks = 15,
                castMessage = "a cloud of stinging venom engulfs",
                wearOffMessage = "The venom coursing through your veins dissipates.",
            ),
            SpellDefinition(
                id = SPELL_ILLUMINATION, shortName = "illu", name = "Illumination", school = MagerySchool.MAGE,
                minLevel = 1, manaCost = 3, difficulty = 40, energyCost = 0,
                targetType = SpellTargetType.SELF, effectKind = SpellEffectKind.BUFF_LIGHT,
                minBase = 150, maxBase = 150,
                durationTicks = 60, // 180s
                castMessage = "a floating orb of pale light ignites beside",
                wearOffMessage = "Your floating orb of light winks out.",
                statusMessage = "A floating orb of pale light illuminates your way.",
            ),
            SpellDefinition(
                id = SPELL_HOLY_SMITE, shortName = "smite", name = "Holy Smite", school = MagerySchool.PRIEST,
                minLevel = 1, manaCost = 4, difficulty = 30, energyCost = 550,
                targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.HOLY,
                minBase = 7, maxBase = 14, minInc = 1, minIncLvls = 1, maxInc = 2, maxIncLvls = 1, levelCap = 25,
                castMessage = "a pillar of searing light strikes",
            ),
            SpellDefinition(
                id = SPELL_BATTLE_HYMN, shortName = "song", name = "Battle Hymn", school = MagerySchool.BARD,
                minLevel = 1, manaCost = 4, difficulty = 35, energyCost = 0,
                targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_BLESS,
                minBase = 6, maxBase = 10, minInc = 1, minIncLvls = 4, maxInc = 1, maxIncLvls = 3, levelCap = 25,
                durationTicks = 40,
                castMessage = "an inspiring battle hymn rallies",
                wearOffMessage = "The echoes of the battle hymn fade away.",
                statusMessage = "An inspiring battle hymn bolsters your spirit.",
            ),
            SpellDefinition(
                id = SPELL_KAI_MEND, shortName = "kheal", name = "Kai Mend", school = MagerySchool.KAI,
                minLevel = 2, manaCost = 1, difficulty = 200, energyCost = 0,
                targetType = SpellTargetType.SELF, effectKind = SpellEffectKind.HEAL,
                minBase = 15, maxBase = 25, minInc = 3, minIncLvls = 1, maxInc = 5, maxIncLvls = 1, levelCap = 30,
                castMessage = "centered inner energy mends the body of",
            ),
            SpellDefinition(
                id = SPELL_BARKSKIN, shortName = "bark", name = "Barkskin", school = MagerySchool.DRUID,
                minLevel = 1, manaCost = 4, difficulty = 35, energyCost = 0,
                targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_AC,
                minBase = 5, maxBase = 8, minInc = 1, minIncLvls = 3, maxInc = 1, maxIncLvls = 2, levelCap = 25,
                durationTicks = 50,
                castMessage = "thick, iron-hard bark sheaths the skin of",
                wearOffMessage = "The protective barkskin around you crumbles away.",
                statusMessage = "Thick, iron-hard bark sheaths your skin.",
            ),
            SpellDefinition(
                id = SPELL_HAIL_STORM, shortName = "hail", name = "Hail Storm", school = MagerySchool.MAGE,
                minLevel = 6, manaCost = 11, difficulty = 15, energyCost = 750,
                targetType = SpellTargetType.OFFENSIVE_ROOM_AOE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.COLD,
                minBase = 16, maxBase = 32, minInc = 2, minIncLvls = 1, maxInc = 4, maxIncLvls = 1, levelCap = 35,
                castMessage = "a tempest of razor-sharp hailstones batters the room!",
            ),
            SpellDefinition(
                id = SPELL_ACID_ARROW, shortName = "acid", name = "Acid Arrow", school = MagerySchool.MAGE,
                minLevel = 3, manaCost = 6, difficulty = 25, energyCost = 550,
                targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.ACID,
                minBase = 10, maxBase = 20, minInc = 1, minIncLvls = 1, maxInc = 3, maxIncLvls = 1, levelCap = 30,
                castMessage = "a sizzling dart of corrosive acid strikes",
            ),
            SpellDefinition(
                id = SPELL_SHADOW_BOLT, shortName = "sbolt", name = "Shadow Bolt", school = MagerySchool.MAGE,
                minLevel = 4, manaCost = 7, difficulty = 20, energyCost = 600,
                targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DAMAGE, element = ElementType.SHADOW,
                minBase = 12, maxBase = 24, minInc = 2, minIncLvls = 1, maxInc = 3, maxIncLvls = 1, levelCap = 30,
                castMessage = "a lance of dark necrotic energy pierces",
            ),
            SpellDefinition(
                id = SPELL_HOLD_PERSON, shortName = "stun", name = "Hold Person", school = MagerySchool.PRIEST,
                minLevel = 3, manaCost = 6, difficulty = 20, energyCost = 500,
                targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DEBUFF_STUN, element = ElementType.ARCANE,
                minBase = 3, maxBase = 5, minInc = 1, minIncLvls = 5, maxInc = 1, maxIncLvls = 4, levelCap = 25,
                durationTicks = 5,
                castMessage = "binding runes paralyze",
                wearOffMessage = "You break free from the paralyzing runes.",
            ),
            SpellDefinition(
                id = SPELL_SLOW, shortName = "slow", name = "Slow", school = MagerySchool.MAGE,
                minLevel = 4, manaCost = 6, difficulty = 20, energyCost = 450,
                targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DEBUFF_SLOW, element = ElementType.COLD,
                minBase = 25, maxBase = 35, minInc = 1, minIncLvls = 4, maxInc = 2, maxIncLvls = 4, levelCap = 25,
                durationTicks = 15,
                castMessage = "sluggish temporal frost clings to",
                wearOffMessage = "The temporal sluggishness lifts from your limbs.",
            ),
            SpellDefinition(
                id = SPELL_BLINDNESS, shortName = "blind", name = "Blindness", school = MagerySchool.PRIEST,
                minLevel = 3, manaCost = 5, difficulty = 25, energyCost = 450,
                targetType = SpellTargetType.OFFENSIVE_SINGLE, effectKind = SpellEffectKind.DEBUFF_BLIND, element = ElementType.SHADOW,
                minBase = 15, maxBase = 25, minInc = 1, minIncLvls = 5, maxInc = 1, maxIncLvls = 4, levelCap = 25,
                durationTicks = 12,
                castMessage = "a veil of blinding darkness falls over",
                wearOffMessage = "Your vision clears as the magical darkness lifts.",
            ),
            SpellDefinition(
                id = SPELL_REGENERATION, shortName = "regen", name = "Regeneration", school = MagerySchool.DRUID,
                minLevel = 4, manaCost = 8, difficulty = 25, energyCost = 0,
                targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_REGEN, element = ElementType.HOLY,
                minBase = 4, maxBase = 7, minInc = 1, minIncLvls = 4, maxInc = 1, maxIncLvls = 3, levelCap = 30,
                durationTicks = 25,
                castMessage = "verdant vitality flows through",
                wearOffMessage = "The surge of regenerative vitality fades.",
                statusMessage = "Verdant vitality courses through your body.",
            ),
            SpellDefinition(
                id = SPELL_FORCE_SHIELD, shortName = "fshld", name = "Force Shield", school = MagerySchool.MAGE,
                minLevel = 3, manaCost = 6, difficulty = 25, energyCost = 0,
                targetType = SpellTargetType.BENEFICIAL_SINGLE, effectKind = SpellEffectKind.BUFF_SHIELD, element = ElementType.ARCANE,
                minBase = 6, maxBase = 10, minInc = 1, minIncLvls = 4, maxInc = 1, maxIncLvls = 3, levelCap = 30,
                durationTicks = 40,
                castMessage = "a translucent ward of arcane force encases",
                wearOffMessage = "Your force shield flickers and collapses.",
                statusMessage = "You are encased in a translucent force shield.",
            ),
        )
    }
}
