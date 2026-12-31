package com.mudreimagined.features.messages

import com.mudreimagined.features.commands.MudColorRole
import kotlin.random.Random

/**
 * Formats normalized `content.messages_*` templates into player-facing terminal text,
 * handling pipe-delimited verb choices (e.g., `slice|carve|dissect|cleave`),
 * legacy MajorMUD adverb prefix slots (`%s` glued directly before a verb), ANSI escape stripping,
 * and `%s` / `%d` placeholders with graceful fallbacks.
 */
object MessageFormatter {

    private val placeholderRegex = Regex("%[sd]")
    private val gluedAdverbRegex = Regex("%s(?=[a-zA-Z])")
    private val ansiEscapeRegex = Regex("""(?:\u001B|\\x1[bB])\[[0-9;]*[a-zA-Z]""")

    private const val DEFAULT_MONSTER_WEAPON_NAME = "weapon"
    private const val DEFAULT_MONSTER_HIT_VERB = "strikes"
    private const val DEFAULT_MONSTER_MISS_VERB = "swings at"

    /**
     * Picks one variant from a pipe-delimited verb/phrase string (e.g., `slice|carve|cleave`).
     */
    fun pickPipeVariant(raw: String, rng: Random = Random): String {
        val parts = raw.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ""
        return parts[rng.nextInt(parts.size)]
    }

    /**
     * Strips raw ANSI escape codes and removes MajorMUD's glued adverb `%s` prefix
     * (e.g., `%sflails` -> `flails`) prior to positional placeholder substitution.
     */
    fun normalizeTemplate(raw: String): String =
        ansiEscapeRegex.replace(raw, "")
            .let { gluedAdverbRegex.replace(it, "") }
            .trim()

    /**
     * Safely substitutes `%s` and `%d` placeholders sequentially without throwing on arity mismatch.
     */
    fun formatTemplate(template: String, vararg args: Any): String {
        val normalized = normalizeTemplate(template)
        var idx = 0
        return placeholderRegex.replace(normalized) {
            if (idx < args.size) args[idx++].toString() else ""
        }.replace(Regex("\\s{2,}"), " ").trim()
    }

    /**
     * Resolves a player weapon hit verb from `content.messages_combat` (`weapon_hit`) if bound
     * for the matching item, falling back to [fallbackVerb].
     */
    fun resolveWeaponHitVerb(
        catalog: MessageCatalogRepository,
        itemId: Int?,
        itemName: String? = null,
        fallbackVerb: String,
        rng: Random = Random,
    ): String {
        val binding = resolveItemBinding(catalog, itemId, itemName)
        val entry = binding?.hitMsgId?.let { catalog.getCombatMessage(it) }
        val picked = entry?.firstPersonText?.let { pickPipeVariant(it, rng) }.orEmpty()
        return picked.ifBlank { fallbackVerb }
    }

    /**
     * Resolves a player weapon miss phrase from `content.messages_combat` (`weapon_miss`) if bound
     * for the matching item, falling back to `try to <fallbackVerb>`.
     */
    fun resolveWeaponMissPhrase(
        catalog: MessageCatalogRepository,
        itemId: Int?,
        itemName: String? = null,
        fallbackVerb: String,
        rng: Random = Random,
    ): String {
        val binding = resolveItemBinding(catalog, itemId, itemName)
        val entry = binding?.missMsgId?.let { catalog.getCombatMessage(it) }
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
        rng: Random = Random,
    ): String {
        val binding = catalog.getMonsterBinding(monsterId)
        val raw = binding?.attackHitMsgId?.let { catalog.getCombatMessage(it)?.targetText }.orEmpty()
        val normalized = normalizeTemplate(raw)
        val critActor = if (isCrit) "$monsterName critically" else monsterName
        if (normalized.isNotEmpty() && !normalized.startsWith("You cast", ignoreCase = true)) {
            val placeholders = placeholderRegex.findAll(normalized).map { it.value }.toList()
            return when (placeholders) {
                listOf("%s", "%d") -> formatTemplate(normalized, critActor, damage)
                listOf("%s", "%s", "%d") -> {
                    val verb = resolveMonsterWeaponHitVerb(catalog, binding, rng)
                    val critVerb = if (isCrit) "critically $verb" else verb
                    formatTemplate(normalized, monsterName, critVerb, damage)
                }
                listOf("%s") -> "${formatTemplate(normalized, critActor)} ($damage damage!)"
                else -> "$critActor hits you for $damage damage!"
            }
        }
        return "$critActor hits you for $damage damage!"
    }

    /**
     * Formats a monster melee miss message from `content.messages_combat` (`monster_miss`),
     * interpolating the monster's weapon miss verb and weapon name when the template expects them.
     */
    fun formatMonsterMiss(
        catalog: MessageCatalogRepository,
        monsterId: Int,
        monsterName: String,
        rng: Random = Random,
    ): String {
        val binding = catalog.getMonsterBinding(monsterId)
        val raw = binding?.attackMissMsgId?.let { catalog.getCombatMessage(it)?.targetText }.orEmpty()
        val normalized = normalizeTemplate(raw)
        if (normalized.isNotEmpty()) {
            val count = placeholderRegex.findAll(normalized).count()
            return when (count) {
                0 -> normalized
                1 -> formatTemplate(normalized, monsterName)
                2 -> formatTemplate(normalized, monsterName, resolveMonsterWeaponMissVerb(catalog, binding, rng))
                3 -> formatTemplate(
                    normalized,
                    monsterName,
                    resolveMonsterWeaponMissVerb(catalog, binding, rng),
                    binding?.weaponName ?: DEFAULT_MONSTER_WEAPON_NAME,
                )
                else -> "$monsterName swings at you, but misses!"
            }
        }
        return "$monsterName swings at you, but misses!"
    }

    /**
     * Formats a monster melee dodge message from `content.messages_combat` (`monster_dodge`).
     */
    fun formatMonsterDodge(
        catalog: MessageCatalogRepository,
        monsterId: Int,
        monsterName: String,
        rng: Random = Random,
    ): String {
        val binding = catalog.getMonsterBinding(monsterId)
        val entry = binding?.attackDodgeMsgId?.let { catalog.getCombatMessage(it) }
        val raw = entry?.firstPersonText?.trim().orEmpty().ifEmpty { entry?.targetText?.trim().orEmpty() }
        val normalized = normalizeTemplate(raw)
        if (normalized.isNotEmpty()) {
            val count = placeholderRegex.findAll(normalized).count()
            return when (count) {
                0 -> normalized
                1 -> formatTemplate(normalized, monsterName)
                2 -> formatTemplate(normalized, monsterName, resolveMonsterWeaponHitVerb(catalog, binding, rng))
                3 -> formatTemplate(
                    normalized,
                    monsterName,
                    resolveMonsterWeaponMissVerb(catalog, binding, rng),
                    binding?.weaponName ?: DEFAULT_MONSTER_WEAPON_NAME,
                )
                else -> "You dodge $monsterName's attack!"
            }
        }
        return "You dodge $monsterName's attack!"
    }

    /**
     * Formats a monster armor-deflect / glanced blow message from `content.messages_combat` (`monster_dodge.targetText`).
     */
    fun formatMonsterGlanced(
        catalog: MessageCatalogRepository,
        monsterId: Int,
        monsterName: String,
        rng: Random = Random,
    ): String {
        val binding = catalog.getMonsterBinding(monsterId)
        val raw = binding?.attackDodgeMsgId?.let { catalog.getCombatMessage(it)?.targetText }.orEmpty()
        val normalized = normalizeTemplate(raw)
        if (normalized.isNotEmpty() && normalized.contains("armour", ignoreCase = true) || normalized.contains("armor", ignoreCase = true)) {
            val count = placeholderRegex.findAll(normalized).count()
            return when (count) {
                1 -> formatTemplate(normalized, monsterName)
                2 -> formatTemplate(normalized, monsterName, resolveMonsterWeaponHitVerb(catalog, binding, rng))
                else -> "$monsterName's blow glances harmlessly off your armor!"
            }
        }
        return "$monsterName's blow glances harmlessly off your armor!"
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
        val raw = msgId?.let { catalog.getMonsterMessage(it)?.deathText }.orEmpty()
        val normalized = normalizeTemplate(raw)
        // Guard against legacy rows where line3 was blank and line1 was a combat hit message (%d)
        if (normalized.isNotEmpty() && !normalized.contains("%d")) {
            return formatTemplate(normalized, monsterName)
        }
        return "$monsterName falls dead!"
    }

    /**
     * Formats a monster room entrance or exit message from `content.messages_monsters` (`movement`).
     *
     * Converts short exit codes (`N`, `NE`, `E`, `SE`, `S`, `SW`, `W`, `NW`, `U`, `D`) into natural
     * direction phrases (`the East`, `the West`, `above`, `below`, etc.). When [entering] is `true`,
     * the travel direction is inverted so a creature walking East from room A enters room B from the West.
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
        val raw = if (entering) entry?.enterRoomText.orEmpty() else entry?.leaveRoomText.orEmpty()
        val normalized = normalizeTemplate(raw)
        val lastPlaceholderIdx = normalized.lastIndexOf("%s")
        val hasLeadingThe = lastPlaceholderIdx >= 4 &&
            normalized.substring(0, lastPlaceholderIdx).endsWith("the ", ignoreCase = true)
        val dirPhrase = formatDirectionPhrase(direction, entering = entering, includeArticle = !hasLeadingThe)
        if (normalized.isNotEmpty()) {
            return formatTemplate(normalized, monsterName, dirPhrase)
        }
        return if (entering) "$monsterName arrives from $dirPhrase." else "$monsterName leaves to $dirPhrase."
    }

    /**
     * Formats a player room entrance or exit as styled terminal segments with the player's name
     * in red ([MudColorRole.MOVEMENT_NAME]) and the movement text in darker green
     * ([MudColorRole.MOVEMENT_TEXT]).
     */
    fun formatPlayerMoveSegments(
        playerName: String,
        direction: String,
        entering: Boolean,
    ): List<Pair<String, String>> {
        val dirPhrase = formatDirectionPhrase(direction, entering = entering).lowercase()
        val actionText = if (entering) {
            " moves into the room from $dirPhrase."
        } else {
            " moves out of the room to $dirPhrase."
        }
        return listOf(
            playerName to MudColorRole.MOVEMENT_NAME,
            actionText to MudColorRole.MOVEMENT_TEXT,
        )
    }

    /**
     * Formats an NPC/monster room entrance or exit as styled terminal segments with the mob's name
     * in yellow ([MudColorRole.MOVEMENT_MOB_NAME]) and the surrounding text in darker green
     * ([MudColorRole.MOVEMENT_TEXT]).
     */
    fun formatMonsterMoveSegments(
        catalog: MessageCatalogRepository,
        monsterId: Int,
        monsterName: String,
        direction: String,
        entering: Boolean,
    ): List<Pair<String, String>> {
        val msgId = catalog.getMonsterBinding(monsterId)?.moveMsgId
        val entry = msgId?.let { catalog.getMonsterMessage(it) }
        val raw = if (entering) entry?.enterRoomText.orEmpty() else entry?.leaveRoomText.orEmpty()
        val fullText = if (normalizeTemplate(raw).isNotEmpty()) {
            formatMonsterMove(catalog, monsterId, monsterName, direction, entering)
        } else {
            val dirPhrase = formatDirectionPhrase(direction, entering = entering).lowercase()
            val prefix = indefiniteArticlePrefix(monsterName)
            if (entering) {
                "${prefix}$monsterName moves into the room from $dirPhrase."
            } else {
                "${prefix}$monsterName moves out of the room to $dirPhrase."
            }
        }
        return splitNameHighlight(fullText, monsterName, MudColorRole.MOVEMENT_MOB_NAME, MudColorRole.MOVEMENT_TEXT)
    }

    private fun indefiniteArticlePrefix(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return ""
        val first = trimmed.first()
        // Proper nouns (e.g., "Sheriff Lionheart", "Mayor Godfrey") do not take an article
        if (first.isUpperCase()) return ""
        return if (first.lowercaseChar() in setOf('a', 'e', 'i', 'o', 'u')) "An " else "A "
    }

    private fun splitNameHighlight(
        text: String,
        name: String,
        nameRole: String,
        restRole: String,
    ): List<Pair<String, String>> {
        if (name.isEmpty()) return listOf(text to restRole)
        val idx = text.indexOf(name)
        if (idx < 0) return listOf(text to restRole)
        val segments = mutableListOf<Pair<String, String>>()
        if (idx > 0) {
            segments += text.substring(0, idx) to restRole
        }
        segments += name to nameRole
        val afterIdx = idx + name.length
        if (afterIdx < text.length) {
            segments += text.substring(afterIdx) to restRole
        }
        return segments
    }

    /**
     * Converts a short direction code (e.g., `"E"`, `"SW"`, `"U"`) into a natural English phrase
     * (e.g., `"the East"`, `"the Southwest"`, `"above"`). When [entering] is `true`, the direction
     * is inverted to reflect the side the actor entered from.
     */
    fun formatDirectionPhrase(
        direction: String,
        entering: Boolean = false,
        includeArticle: Boolean = true,
    ): String {
        val normalizedCode = direction.trim().uppercase()
        val effectiveCode = if (entering) oppositeDirection(normalizedCode) else normalizedCode
        val article = if (includeArticle) "the " else ""
        return when (effectiveCode) {
            "N", "NORTH" -> "${article}North"
            "NE", "NORTHEAST" -> "${article}Northeast"
            "E", "EAST" -> "${article}East"
            "SE", "SOUTHEAST" -> "${article}Southeast"
            "S", "SOUTH" -> "${article}South"
            "SW", "SOUTHWEST" -> "${article}Southwest"
            "W", "WEST" -> "${article}West"
            "NW", "NORTHWEST" -> "${article}Northwest"
            "U", "UP" -> "above"
            "D", "DOWN" -> "below"
            else -> direction.trim()
        }
    }

    private fun oppositeDirection(code: String): String = when (code) {
        "N", "NORTH" -> "S"
        "NE", "NORTHEAST" -> "SW"
        "E", "EAST" -> "W"
        "SE", "SOUTHEAST" -> "NW"
        "S", "SOUTH" -> "N"
        "SW", "SOUTHWEST" -> "NE"
        "W", "WEST" -> "E"
        "NW", "NORTHWEST" -> "SE"
        "U", "UP" -> "D"
        "D", "DOWN" -> "U"
        else -> code
    }

    /**
     * Formats an offensive spell cast message from `content.messages_spells` (`cast_effect`),
     * handling 3-placeholder (`%s` spell, `%s` target, `%d` damage), 2-placeholder (`%s` target, `%d` damage),
     * and 1-placeholder templates cleanly.
     */
    fun formatOffensiveSpellCast(
        catalog: MessageCatalogRepository,
        spellId: Int,
        spellName: String,
        fallbackCastMessage: String,
        targetName: String,
        damage: Int,
    ): String {
        val binding = resolveSpellBinding(catalog, spellId, spellName)
        val raw = binding?.castMsgBId?.let { catalog.getSpellMessage(it)?.casterText }.orEmpty()
        val normalized = normalizeTemplate(raw)
        if (normalized.isNotEmpty()) {
            val placeholders = placeholderRegex.findAll(normalized).map { it.value }.toList()
            val formatted = when (placeholders) {
                listOf("%s", "%s", "%d") -> formatTemplate(normalized, spellName.lowercase(), targetName, damage)
                listOf("%s", "%d") -> formatTemplate(normalized, targetName, damage)
                listOf("%s", "%s") -> "${formatTemplate(normalized, spellName.lowercase(), targetName)} ($damage damage!)"
                listOf("%s") -> {
                    val arg = if (normalized.startsWith("You cast", ignoreCase = true)) spellName.lowercase() else targetName
                    "${formatTemplate(normalized, arg)} ($damage damage!)"
                }
                emptyList<String>() -> "$normalized ($damage damage!)"
                else -> "You cast $spellName — $fallbackCastMessage $targetName for $damage damage!"
            }
            return formatted
        }
        return "You cast $spellName — $fallbackCastMessage $targetName for $damage damage!"
    }

    /**
     * Formats an individual target impact line for a room/AoE offensive spell (F-012.2),
     * showing each affected mob's own damage roll or elemental immunity clearly.
     *
     * @param catalog Message catalog for optional spell template lookup.
     * @param spellId Numeric spell identifier.
     * @param spellName Display name of the spell.
     * @param elementName Display name of the spell's element (e.g., "Fire", "Cold").
     * @param targetName Name of the affected monster.
     * @param damage Final per-target damage dealt (0 when completely resisted/immune).
     * @return Formatted per-mob impact line for terminal output.
     */
    fun formatRoomSpellTargetHit(
        catalog: MessageCatalogRepository,
        spellId: Int,
        spellName: String,
        elementName: String,
        targetName: String,
        damage: Int,
    ): String {
        if (damage <= 0) {
            return "$targetName completely resists your $spellName!"
        }
        val binding = resolveSpellBinding(catalog, spellId, spellName)
        val rawTarget = binding?.castMsgBId?.let { catalog.getSpellMessage(it)?.roomObserverText }.orEmpty()
        val normalized = normalizeTemplate(rawTarget)
        if (normalized.isNotEmpty()) {
            val placeholders = placeholderRegex.findAll(normalized).map { it.value }.toList()
            when (placeholders) {
                listOf("%s", "%d") -> return formatTemplate(normalized, targetName, damage)
                listOf("%s", "%s", "%d") -> return formatTemplate(normalized, targetName, spellName.lowercase(), damage)
            }
        }
        val verb = when (elementName.lowercase()) {
            "fire" -> "is seared by"
            "cold" -> "is battered by"
            "lightning" -> "is jolted by"
            "acid" -> "is burned by"
            "poison" -> "is withered by"
            "holy" -> "is smitten by"
            "shadow" -> "is wracked by"
            else -> "is struck by"
        }
        return "$targetName $verb your $spellName for $damage damage!"
    }

    /**
     * Formats a beneficial/healing spell cast message from `content.messages_spells` (`cast_effect`).
     */
    fun formatBeneficialSpellCast(
        catalog: MessageCatalogRepository,
        spellId: Int,
        spellName: String,
        fallbackMessage: String,
        targetDisplay: String,
        amount: Int? = null,
    ): String {
        val binding = resolveSpellBinding(catalog, spellId, spellName)
        val raw = binding?.castMsgBId?.let { catalog.getSpellMessage(it)?.casterText }.orEmpty()
        val normalized = normalizeTemplate(raw)
        if (normalized.isNotEmpty()) {
            val placeholders = placeholderRegex.findAll(normalized).map { it.value }.toList()
            return when (placeholders) {
                listOf("%s", "%s", "%d") -> if (amount != null) formatTemplate(normalized, spellName.lowercase(), targetDisplay, amount) else fallbackMessage
                listOf("%s", "%s") -> formatTemplate(normalized, spellName.lowercase(), targetDisplay)
                listOf("%s") -> {
                    val arg = if (normalized.startsWith("You cast", ignoreCase = true)) spellName.lowercase() else targetDisplay
                    formatTemplate(normalized, arg)
                }
                emptyList<String>() -> normalized
                else -> fallbackMessage
            }
        }
        return fallbackMessage
    }

    /**
     * Formats an item destruct/expire message from `content.messages_items` (`destruct`).
     */
    fun formatItemDestruct(
        catalog: MessageCatalogRepository,
        itemId: Int,
        itemName: String,
    ): String {
        val binding = resolveItemBinding(catalog, itemId, itemName)
        val raw = binding?.destructMsgId?.let { catalog.getItemMessage(it)?.userText }.orEmpty()
        val normalized = normalizeTemplate(raw)
        if (normalized.isNotEmpty()) {
            return formatTemplate(normalized, itemName)
        }
        return "Your $itemName crumbles to dust."
    }

    private fun resolveMonsterWeaponHitVerb(
        catalog: MessageCatalogRepository,
        binding: MonsterMessageBinding?,
        rng: Random,
    ): String {
        val entry = binding?.weaponHitMsgId?.let { catalog.getCombatMessage(it) }
        val picked = entry?.targetText?.let { pickPipeVariant(it, rng) }.orEmpty()
        return picked.ifBlank { DEFAULT_MONSTER_HIT_VERB }
    }

    private fun resolveMonsterWeaponMissVerb(
        catalog: MessageCatalogRepository,
        binding: MonsterMessageBinding?,
        rng: Random,
    ): String {
        val entry = binding?.weaponMissMsgId?.let { catalog.getCombatMessage(it) }
        val picked = entry?.targetText?.let { pickPipeVariant(it, rng) }.orEmpty()
        return picked.ifBlank { DEFAULT_MONSTER_MISS_VERB }
    }

    private fun resolveItemBinding(
        catalog: MessageCatalogRepository,
        itemId: Int?,
        itemName: String?,
    ): ItemMessageBinding? {
        if (!itemName.isNullOrBlank()) {
            val byName = catalog.findItemBindingByName(itemName)
            if (byName != null) return byName
        }
        val byId = itemId?.let { catalog.getItemBinding(it) } ?: return null
        // Avoid ID collisions between in-memory starter catalog IDs and PostgreSQL content.items IDs
        if (!itemName.isNullOrBlank() && byId.itemName.isNotBlank() && !byId.itemName.equals(itemName, ignoreCase = true)) {
            return null
        }
        return byId
    }

    private fun resolveSpellBinding(
        catalog: MessageCatalogRepository,
        spellId: Int,
        spellName: String,
    ): SpellMessageBinding? {
        if (spellName.isNotBlank()) {
            val byName = catalog.findSpellBindingByName(spellName)
            if (byName != null) return byName
        }
        val byId = catalog.getSpellBinding(spellId) ?: return null
        // Avoid ID collisions between InMemorySpellCatalogRepository IDs and PostgreSQL content.spells IDs
        if (spellName.isNotBlank() && byId.spellName.isNotBlank() && !byId.spellName.equals(spellName, ignoreCase = true)) {
            return null
        }
        return byId
    }
}
