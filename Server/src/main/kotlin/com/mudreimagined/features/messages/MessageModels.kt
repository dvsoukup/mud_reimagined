package com.mudreimagined.features.messages

/**
 * Semantic category of a row in `content.messages_combat`.
 */
enum class CombatMessageKind(val dbValue: String) {
    WEAPON_HIT("weapon_hit"),
    WEAPON_MISS("weapon_miss"),
    MONSTER_HIT("monster_hit"),
    MONSTER_MISS("monster_miss"),
    MONSTER_DODGE("monster_dodge");

    companion object {
        fun fromDb(value: String): CombatMessageKind =
            entries.firstOrNull { it.dbValue == value } ?: MONSTER_HIT
    }
}

/**
 * Normalized combat text entry from `content.messages_combat`.
 */
data class CombatMessageEntry(
    val id: Int,
    val sourceLegacyId: Int,
    val kind: CombatMessageKind,
    val firstPersonText: String,
    val targetText: String,
    val roomObserverText: String,
)

/**
 * Semantic category of a row in `content.messages_monsters`.
 */
enum class MonsterMessageKind(val dbValue: String) {
    MOVEMENT("movement"),
    DEATH("death");

    companion object {
        fun fromDb(value: String): MonsterMessageKind =
            entries.firstOrNull { it.dbValue == value } ?: DEATH
    }
}

/**
 * Normalized monster movement or death text entry from `content.messages_monsters`.
 */
data class MonsterMessageEntry(
    val id: Int,
    val sourceLegacyId: Int,
    val kind: MonsterMessageKind,
    val enterRoomText: String,
    val leaveRoomText: String,
    val chaseText: String,
    val deathText: String,
)

/**
 * Semantic category of a row in `content.messages_spells`.
 */
enum class SpellMessageKind(val dbValue: String) {
    CAST_PRELUDE("cast_prelude"),
    CAST_EFFECT("cast_effect");

    companion object {
        fun fromDb(value: String): SpellMessageKind =
            entries.firstOrNull { it.dbValue == value } ?: CAST_EFFECT
    }
}

/**
 * Normalized spell casting text entry from `content.messages_spells`.
 */
data class SpellMessageEntry(
    val id: Int,
    val sourceLegacyId: Int,
    val kind: SpellMessageKind,
    val casterText: String,
    val targetText: String,
    val roomObserverText: String,
)

/**
 * Semantic category of a row in `content.messages_items`.
 */
enum class ItemMessageKind(val dbValue: String) {
    USE_OR_READ("use_or_read"),
    DESTRUCT("destruct");

    companion object {
        fun fromDb(value: String): ItemMessageKind =
            entries.firstOrNull { it.dbValue == value } ?: USE_OR_READ
    }
}

/**
 * Normalized item read/use or destruct text entry from `content.messages_items`.
 */
data class ItemMessageEntry(
    val id: Int,
    val sourceLegacyId: Int,
    val kind: ItemMessageKind,
    val userText: String,
    val targetText: String,
    val roomObserverText: String,
)

/**
 * Maps a `content.monsters.id` to its normalized message FKs and equipped weapon info
 * so monster combat messages can interpolate weapon verbs and weapon names accurately.
 */
data class MonsterMessageBinding(
    val monsterId: Int,
    val moveMsgId: Int?,
    val deathMsgId: Int?,
    val attackHitMsgId: Int?,
    val attackMissMsgId: Int?,
    val attackDodgeMsgId: Int?,
    val weaponName: String? = null,
    val weaponHitMsgId: Int? = null,
    val weaponMissMsgId: Int? = null,
)

/**
 * Maps a `content.items.id` (and its canonical name) to its normalized message FKs.
 */
data class ItemMessageBinding(
    val itemId: Int,
    val itemName: String = "",
    val hitMsgId: Int?,
    val missMsgId: Int?,
    val readMsgId: Int?,
    val destructMsgId: Int?,
)

/**
 * Maps a `content.spells.id` (and its canonical name) to its normalized `content.messages_spells` FKs.
 */
data class SpellMessageBinding(
    val spellId: Int,
    val spellName: String = "",
    val castMsgAId: Int?,
    val castMsgBId: Int?,
)
