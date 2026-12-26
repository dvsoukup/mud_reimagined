package com.mudreimagined.features.messages

import kotlin.random.Random

/**
 * Formats normalized `content.messages_*` templates into player-facing terminal text,
 * handling pipe-delimited verb choices (e.g., `slice|carve|dissect|cleave`) and
 * `%s` / `%d` placeholders with graceful fallbacks.
 */
object MessageFormatter {

    private val placeholderRegex = Regex("%[sd]")

    /**
     * Picks one variant from a pipe-delimited verb/phrase string (e.g., `slice|carve|cleave`).
     */
    fun pickPipeVariant(raw: String, rng: Random = Random): String {
        val parts = raw.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ""
        return parts[rng.nextInt(parts.size)]
    }

    /**
     * Safely substitutes `%s` and `%d` placeholders sequentially without throwing on arity mismatch.
     */
    fun formatTemplate(template: String, vararg args: Any): String {
        var idx = 0
        return placeholderRegex.replace(template) {
            if (idx < args.size) args[idx++].toString() else ""
        }.replace(Regex("\\s{2,}"), " ").trim()
    }

    /**
     * Resolves a player weapon hit verb from `content.messages_combat` (`weapon_hit`) if bound,
     * falling back to [fallbackVerb].
     */
    fun resolveWeaponHitVerb(
        catalog: MessageCatalogRepository,
        itemId: Int?,
        fallbackVerb: String,
        rng: Random = Random,
    ): String {
        val msgId = itemId?.let { catalog.getItemBinding(it)?.hitMsgId }
        val entry = msgId?.let { catalog.getCombatMessage(it) }
        val picked = entry?.firstPersonText?.let { pickPipeVariant(it, rng) }.orEmpty()
        return picked.ifBlank { fallbackVerb }
    }

    /**
     * Resolves a player weapon miss phrase from `content.messages_combat` (`weapon_miss`) if bound,
     * falling back to `try to <fallbackVerb>`.
     */
    fun resolveWeaponMissPhrase(
        catalog: MessageCatalogRepository,
        itemId: Int?,
        fallbackVerb: String,
        rng: Random = Random,
    ): String {
        val msgId = itemId?.let { catalog.getItemBinding(it)?.missMsgId }
        val entry = msgId?.let { catalog.getCombatMessage(it) }
        val picked = entry?.firstPersonText?.let { pickPipeVariant(it, rng) }.orEmpty()
        return picked.ifBlank { "try to $fallbackVerb" }
    }

    /**
     * Formats a monster melee hit message from `content.messages_combat` (`monster_hit`).
     */
    fun formatMonsterHit(
        catalog: MessageCatalogRepository,
        monsterId: Int,
        monsterName: String,
        damage: Int,
        isCrit: Boolean,
    ): String {
        val msgId = catalog.getMonsterBinding(monsterId)?.attackHitMsgId
        val raw = msgId?.let { catalog.getCombatMessage(it)?.targetText }.orEmpty().trim()
        val critPrefix = if (isCrit) "CRITICAL! " else ""
        if (raw.isNotEmpty()) {
            return critPrefix + formatTemplate(raw, monsterName, damage)
        }
        val critTag = if (isCrit) " CRITICALLY" else ""
        return "$monsterName$critTag hits you for $damage damage!"
    }

    /**
     * Formats a monster melee miss message from `content.messages_combat` (`monster_miss`).
     */
    fun formatMonsterMiss(
        catalog: MessageCatalogRepository,
        monsterId: Int,
        monsterName: String,
    ): String {
        val msgId = catalog.getMonsterBinding(monsterId)?.attackMissMsgId
        val raw = msgId?.let { catalog.getCombatMessage(it)?.targetText }.orEmpty().trim()
        if (raw.isNotEmpty()) {
            return formatTemplate(raw, monsterName, "", "")
        }
        return "$monsterName swings at you, but misses!"
    }

    /**
     * Formats a monster melee dodge/deflect message from `content.messages_combat` (`monster_dodge`).
     */
    fun formatMonsterDodge(
        catalog: MessageCatalogRepository,
        monsterId: Int,
        monsterName: String,
    ): String {
        val msgId = catalog.getMonsterBinding(monsterId)?.attackDodgeMsgId
        val entry = msgId?.let { catalog.getCombatMessage(it) }
        val raw = entry?.firstPersonText?.trim().orEmpty().ifEmpty { entry?.targetText?.trim().orEmpty() }
        if (raw.isNotEmpty()) {
            return formatTemplate(raw, monsterName, "", "")
        }
        return "You dodge $monsterName's attack!"
    }

    /**
     * Formats a monster death message from `content.messages_monsters` (`death`).
     */
    fun formatMonsterDeath(
        catalog: MessageCatalogRepository,
        monsterId: Int,
        monsterName: String,
    ): String {
        val msgId = catalog.getMonsterBinding(monsterId)?.deathMsgId
        val raw = msgId?.let { catalog.getMonsterMessage(it)?.deathText }.orEmpty().trim()
        if (raw.isNotEmpty()) {
            return formatTemplate(raw, monsterName)
        }
        return "$monsterName falls dead!"
    }

    /**
     * Formats a monster room entrance or exit message from `content.messages_monsters` (`movement`).
     */
    fun formatMonsterMove(
        catalog: MessageCatalogRepository,
        monsterId: Int,
        monsterName: String,
        direction: String,
        entering: Boolean,
    ): String {
        val msgId = catalog.getMonsterBinding(monsterId)?.moveMsgId
        val entry = msgId?.let { catalog.getMonsterMessage(it) }
        val raw = if (entering) entry?.enterRoomText.orEmpty().trim() else entry?.leaveRoomText.orEmpty().trim()
        if (raw.isNotEmpty()) {
            return formatTemplate(raw, monsterName, direction)
        }
        return if (entering) "$monsterName arrives from $direction." else "$monsterName leaves to $direction."
    }

    /**
     * Formats a spell offensive cast message from `content.messages_spells` (`cast_effect`).
     */
    fun formatOffensiveSpellCast(
        catalog: MessageCatalogRepository,
        spellId: Int,
        spellName: String,
        fallbackCastMessage: String,
        targetName: String,
        damage: Int,
    ): String {
        val msgId = catalog.getSpellBinding(spellId)?.castMsgBId
        val raw = msgId?.let { catalog.getSpellMessage(it)?.casterText }.orEmpty().trim()
        if (raw.isNotEmpty()) {
            val formatted = formatTemplate(raw, targetName, damage)
            return if (formatted.contains(damage.toString())) formatted else "$formatted ($damage damage!)"
        }
        return "You cast $spellName — $fallbackCastMessage $targetName for $damage damage!"
    }

    /**
     * Formats an item destruct/expire message from `content.messages_items` (`destruct`).
     */
    fun formatItemDestruct(
        catalog: MessageCatalogRepository,
        itemId: Int,
        itemName: String,
    ): String {
        val msgId = catalog.getItemBinding(itemId)?.destructMsgId
        val raw = msgId?.let { catalog.getItemMessage(it)?.userText }.orEmpty().trim()
        if (raw.isNotEmpty()) {
            return formatTemplate(raw, itemName)
        }
        return "Your $itemName crumbles to dust."
    }
}
