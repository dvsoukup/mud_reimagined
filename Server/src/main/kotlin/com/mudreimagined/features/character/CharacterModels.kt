package com.mudreimagined.features.character

import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.magic.ActiveSpellEffect
import com.mudreimagined.features.magic.MagerySchool
import com.mudreimagined.features.realm.RealmCatalogRepository
import java.util.UUID
import com.mudreimagined.features.realm.RealmSchemaResolver
import java.util.concurrent.ConcurrentHashMap

data class PrimaryStats(
    val strength: Int,
    val intellect: Int,
    val willpower: Int,
    val agility: Int,
    val health: Int,
    val charm: Int,
) {
    /**
     * Converts primary stats into the normalized `state.player_stats` key-value map.
     */
    fun toStatsMap(): Map<String, Int> = mapOf(
        KEY_STRENGTH to strength,
        KEY_INTELLECT to intellect,
        KEY_WILLPOWER to willpower,
        KEY_AGILITY to agility,
        KEY_HEALTH to health,
        KEY_CHARM to charm,
    )

    companion object {
        const val KEY_STRENGTH = "strength"
        const val KEY_INTELLECT = "intellect"
        const val KEY_WILLPOWER = "willpower"
        const val KEY_AGILITY = "agility"
        const val KEY_HEALTH = "health"
        const val KEY_CHARM = "charm"
    }
}

/**
 * Cosmetic appearance customization persisted in `state.player_characteristics`.
 */
data class CharacterAppearance(
    val gender: String = DEFAULT_GENDER,
    val hairStyle: String = DEFAULT_HAIR_STYLE,
    val hairColor: String = DEFAULT_HAIR_COLOR,
    val eyeColor: String = DEFAULT_EYE_COLOR,
    val skinTone: String = DEFAULT_SKIN_TONE,
    val build: String = DEFAULT_BUILD,
) {
    /**
     * Converts appearance fields into the normalized `state.player_characteristics` map.
     */
    fun toCharacteristicsMap(): Map<String, String> = mapOf(
        KEY_GENDER to gender,
        KEY_HAIR_STYLE to hairStyle,
        KEY_HAIR_COLOR to hairColor,
        KEY_EYE_COLOR to eyeColor,
        KEY_SKIN_TONE to skinTone,
        KEY_BUILD to build,
    )

    companion object {
        const val KEY_GENDER = "gender"
        const val KEY_HAIR_STYLE = "hair_style"
        const val KEY_HAIR_COLOR = "hair_color"
        const val KEY_EYE_COLOR = "eye_color"
        const val KEY_SKIN_TONE = "skin_tone"
        const val KEY_BUILD = "build"

        const val DEFAULT_GENDER = "unspecified"
        const val DEFAULT_HAIR_STYLE = "short"
        const val DEFAULT_HAIR_COLOR = "brown"
        const val DEFAULT_EYE_COLOR = "hazel"
        const val DEFAULT_SKIN_TONE = "fair"
        const val DEFAULT_BUILD = "average"

        /**
         * Reconstructs a [CharacterAppearance] from a `state.player_characteristics` map.
         */
        fun fromCharacteristicsMap(characteristics: Map<String, String>): CharacterAppearance =
            CharacterAppearance(
                gender = characteristics[KEY_GENDER]?.takeIf { it.isNotBlank() } ?: DEFAULT_GENDER,
                hairStyle = characteristics[KEY_HAIR_STYLE]?.takeIf { it.isNotBlank() } ?: DEFAULT_HAIR_STYLE,
                hairColor = characteristics[KEY_HAIR_COLOR]?.takeIf { it.isNotBlank() } ?: DEFAULT_HAIR_COLOR,
                eyeColor = characteristics[KEY_EYE_COLOR]?.takeIf { it.isNotBlank() } ?: DEFAULT_EYE_COLOR,
                skinTone = characteristics[KEY_SKIN_TONE]?.takeIf { it.isNotBlank() } ?: DEFAULT_SKIN_TONE,
                build = characteristics[KEY_BUILD]?.takeIf { it.isNotBlank() } ?: DEFAULT_BUILD,
            )
    }
}

data class RaceDefinition(
    val id: Int,
    val name: String,
    val minStats: PrimaryStats,
    val maxStats: PrimaryStats,
    val hpPerLevel: Int,
    val expTablePercent: Int,
    val baseCp: Int,
    val hasRaceStealth: Boolean = false,
    val naturalAc: Int = 0,
    val nightVision: Int = 0,
)

data class ClassDefinition(
    val id: Int,
    val name: String,
    val minHits: Int,
    val hitDelta: Int, // Level-up rolls [minHits, minHits + hitDelta]
    val expTablePercent: Int,
    val magerySchool: MagerySchool,
    val mageryLevel: Int,
    val combatLevel: Int,
    val hasClassStealth: Boolean = false,
    val isMartialArtist: Boolean = false,
    val levelTitles: List<String>,
    val starterItemIds: List<Int>,
    val maxArmorType: Int = 9,
    val weaponTypeCode: Int = 8,
)

/**
 * 7-tier character alignment scale aligned with [com.mudreimagined.features.reputation.ReputationTier].
 *
 * @property displayName Player-facing alignment title.
 * @property code Ordinal tier code from 0 ([EVIL]) to 6 ([SAINT]).
 */
enum class AlignmentTier(val displayName: String, val code: Int) {
    EVIL("Evil", 0),
    CRIMINAL("Criminal", 1),
    VILLAIN("Villain", 2),
    OUTLAW("Outlaw", 3),
    NEUTRAL("Neutral", 4),
    GOOD("Good", 5),
    SAINT("Saint", 6),
}

enum class PendingCombatAction {
    NONE,
    ATTACK,
    BACKSTAB,
    BASH,
    SMASH,
    PUNCH,
    KICK,
    JUMPKICK,
    CAST_SPELL,
    RANGED_ATTACK,
}

class PlayerCharacter(
    var sessionId: String,
    var name: String,
    var race: RaceDefinition,
    var charClass: ClassDefinition,
    var baseStats: PrimaryStats,
    var level: Int = 1,
    var experience: Long = 0L,
    var lives: Int = 9,
    var characterPoints: Int = 0,
    var currentHp: Int,
    var maxHp: Int,
    var currentMana: Int,
    var maxMana: Int,
    var evilPoints: Int = 0,
    var isLawful: Boolean = false,
    var totalCopper: Long = 0L,
    var roomId: String = "1/2140",
    var deathRoomId: String = "1/2140",
    var appearance: CharacterAppearance = CharacterAppearance(),
    var accountId: UUID? = null,
    var persistedPlayerId: UUID? = null,
    var realmId: Int = RealmCatalogRepository.REALM_ID_SILVERMERE,
    var realmName: String = DEFAULT_REALM_NAME,
    var realmSchema: String = RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA,
) {
    val inventory: MutableList<ItemInstance> = mutableListOf()
    val equipped: MutableMap<String, ItemInstance> = ConcurrentHashMap() // slotId -> ItemInstance
    val knownSpellIds: MutableSet<Int> = linkedSetOf()
    val activeSpells: MutableList<ActiveSpellEffect> = mutableListOf()

    // Live combat & state flags
    var inCombat: Boolean = false
    var combatTargetInstanceId: String? = null
    var combatTargetName: String = ""
    var pendingAction: PendingCombatAction = PendingCombatAction.NONE
    var pendingSpellId: Int? = null
    var currentEnergy: Int = 1000
    var maxStamina: Int = 1000
    var hasCastThisRound: Boolean = false
    var autocombatQueueStamp: Long = 0L
    var smashKnockdownTicks: Int = 0

    // World timer counters
    var isResting: Boolean = false
    var restFastTickCounter: Int = 0
    var isMeditating: Boolean = false
    var meditateFastTickCounter: Int = 0
    var isSneaking: Boolean = false
    var isGuarding: Boolean = false
    var followingSessionId: String? = null
    val preferences: MutableMap<String, String> = ConcurrentHashMap()
    var isAided: Boolean = false
    var poisonLevel: Int = 0
    var poisonSourceName: String = ""
    var knockdownSourceName: String = ""
    var bankCopper: Long = 0L
    var briefMode: Boolean = false
    var kills: Int = 0
    var lastMovementCooldownMs: Long = 0L
    var movementReadyAtMs: Long = 0L
    var lastCombatEpochMs: Long = 0L
    var isLoggingOut: Boolean = false
    var isKneeling: Boolean = false
    var logoutStartedAtMs: Long = 0L
    var logoutReadyAtMs: Long = 0L
    var isLinkdead: Boolean = false
    var linkdeadSinceEpochMs: Long = 0L
    var isSysopInvisible: Boolean = false
    var isSysopNoAggro: Boolean = false
    var title: String = computeClassTitle(level, charClass)

    val isUnconscious: Boolean get() = currentHp <= 0 && currentHp > DEFAULT_DEATH_HP
    val isDead: Boolean get() = currentHp <= DEFAULT_DEATH_HP

    /**
     * Records combat activity at [nowMs], refreshing the 30-second post-combat logout cooldown.
     * Cancels any active logout countdown and returns `true` if a logout was interrupted.
     */
    fun recordCombatActivity(nowMs: Long = System.currentTimeMillis()): Boolean {
        lastCombatEpochMs = nowMs
        return cancelLogout()
    }

    /**
     * Cancels any active kneel-to-exit logout countdown and returns `true` if one was active.
     */
    fun cancelLogout(): Boolean {
        if (!isLoggingOut) return false
        isLoggingOut = false
        isKneeling = false
        logoutStartedAtMs = 0L
        logoutReadyAtMs = 0L
        return true
    }

    /**
     * Returns remaining milliseconds before this character may begin exiting the realm.
     * Returns [COMBAT_LOGOUT_COOLDOWN_MS] while actively in combat, or remaining post-combat cooldown time.
     */
    fun combatCooldownRemainingMs(nowMs: Long = System.currentTimeMillis()): Long {
        if (inCombat) return COMBAT_LOGOUT_COOLDOWN_MS
        if (lastCombatEpochMs <= 0L) return 0L
        return (lastCombatEpochMs + COMBAT_LOGOUT_COOLDOWN_MS - nowMs).coerceAtLeast(0L)
    }

    fun equippedWeapon(): ItemInstance? = equipped["weapon"]

    fun effectiveStats(): PrimaryStats {
        var str = baseStats.strength
        var intel = baseStats.intellect
        var wil = baseStats.willpower
        var agi = baseStats.agility
        var hlt = baseStats.health
        var chm = baseStats.charm

        for (item in equipped.values) {
            str += item.template.statBonuses["STR"] ?: 0
            intel += item.template.statBonuses["INT"] ?: 0
            wil += item.template.statBonuses["WIL"] ?: 0
            agi += item.template.statBonuses["AGI"] ?: 0
            hlt += item.template.statBonuses["HLT"] ?: 0
            chm += item.template.statBonuses["CHM"] ?: 0
        }
        for (buff in activeSpells) {
            if (buff.effectKind == com.mudreimagined.features.magic.SpellEffectKind.BUFF_STR) {
                str += buff.magnitude
            }
        }
        return PrimaryStats(str, intel, wil, agi, hlt, chm)
    }

    fun title(): String = title

    companion object {
        const val DEFAULT_DEATH_HP = -15
        const val DEFAULT_REALM_NAME = "Silvermere"
        const val COMBAT_LOGOUT_COOLDOWN_MS = 30_000L
        const val LOGOUT_CHANNEL_DURATION_MS = 10_000L
        private const val TITLE_LEVEL_INTERVAL = 5

        /**
         * Computes the 5-level milestone title from [charClass]'s title table without creating a
         * cross-feature dependency cycle.
         */
        fun computeClassTitle(level: Int, charClass: ClassDefinition): String {
            if (charClass.levelTitles.isEmpty()) return charClass.name
            val clamped = level.coerceAtLeast(1)
            val idx = if (clamped < TITLE_LEVEL_INTERVAL) 0 else clamped / TITLE_LEVEL_INTERVAL
            return charClass.levelTitles[idx.coerceIn(0, charClass.levelTitles.lastIndex)]
        }
    }
}
