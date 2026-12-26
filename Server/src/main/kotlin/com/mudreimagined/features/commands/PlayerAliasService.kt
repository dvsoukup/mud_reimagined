package com.mudreimagined.features.commands

import java.util.concurrent.ConcurrentHashMap

/**
 * Result of attempting to expand user-defined command aliases/macros via [PlayerAliasService.expand].
 */
sealed class AliasExpansionResult {
    /**
     * Alias expansion succeeded (or no alias matched, leaving [expandedCommand] unchanged).
     *
     * @property expandedCommand Resulting command text after alias substitution.
     * @property wasExpanded `true` if at least one alias was applied.
     */
    data class Success(
        val expandedCommand: String,
        val wasExpanded: Boolean,
    ) : AliasExpansionResult()

    /**
     * Alias expansion halted because a cycle or maximum recursion depth was detected.
     *
     * @property reason Human-readable explanation of the expansion failure.
     */
    data class CycleOrDepthExceeded(
        val reason: String,
    ) : AliasExpansionResult()
}

/**
 * Manages per-session user-defined command aliases and macros (`alias`, `unalias`, `aliases`)
 * with cycle detection and maximum expansion depth protection.
 *
 * Supports trailing argument forwarding: if alias `k` expands to `attack`, then `k goblin`
 * expands to `attack goblin`. Explicit `$*` placeholder substitution is also supported.
 *
 * @property maxAliasesPerSession Hard cap on aliases stored per session.
 * @property maxExpansionDepth Maximum recursive expansion hops allowed per command.
 * @property maxExpansionLength Maximum character length of an alias expansion string.
 */
class PlayerAliasService(
    private val maxAliasesPerSession: Int = DEFAULT_MAX_ALIASES_PER_SESSION,
    private val maxExpansionDepth: Int = DEFAULT_MAX_EXPANSION_DEPTH,
    private val maxExpansionLength: Int = DEFAULT_MAX_EXPANSION_LENGTH,
) {
    private val aliasesBySession = ConcurrentHashMap<String, MutableMap<String, String>>()

    /**
     * Defines or updates an alias [rawName] -> [rawExpansion] for [sessionId].
     *
     * @param sessionId Active player session identifier.
     * @param rawName Alias trigger word (single token, no whitespace).
     * @param rawExpansion Replacement command or macro text.
     * @return [Result] containing `(normalizedName, trimmedExpansion)` or a validation failure.
     */
    fun setAlias(sessionId: String, rawName: String, rawExpansion: String): Result<Pair<String, String>> {
        val name = rawName.trim().lowercase()
        val expansion = rawExpansion.trim()

        if (name.isEmpty() || name.any { it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("Alias name must be a single non-empty word."))
        }
        if (name in RESERVED_COMMANDS) {
            return Result.failure(IllegalArgumentException("Cannot override built-in alias management command '$name'."))
        }
        if (expansion.isEmpty()) {
            return Result.failure(IllegalArgumentException("Alias expansion cannot be empty."))
        }
        if (expansion.length > maxExpansionLength) {
            return Result.failure(IllegalArgumentException("Alias expansion exceeds maximum length of $maxExpansionLength characters."))
        }

        val sessionMap = aliasesBySession.computeIfAbsent(sessionId) { ConcurrentHashMap() }
        if (!sessionMap.containsKey(name) && sessionMap.size >= maxAliasesPerSession) {
            return Result.failure(IllegalArgumentException("Alias limit reached ($maxAliasesPerSession aliases max)."))
        }

        sessionMap[name] = expansion
        return Result.success(name to expansion)
    }

    /**
     * Removes a previously defined alias [rawName] for [sessionId].
     *
     * @param sessionId Active player session identifier.
     * @param rawName Alias trigger word to remove.
     * @return `true` if the alias existed and was removed, `false` otherwise.
     */
    fun removeAlias(sessionId: String, rawName: String): Boolean {
        val name = rawName.trim().lowercase()
        return aliasesBySession[sessionId]?.remove(name) != null
    }

    /**
     * Returns a sorted snapshot of all aliases defined for [sessionId].
     *
     * @param sessionId Active player session identifier.
     * @return Map of alias trigger name to expansion text.
     */
    fun listAliases(sessionId: String): Map<String, String> =
        aliasesBySession[sessionId]?.toSortedMap() ?: emptyMap()

    /**
     * Expands any matching player aliases at the start of [rawCommand], guarding against
     * cyclic definitions and excessive recursion depth.
     *
     * @param sessionId Active player session identifier.
     * @param rawCommand Raw command line entered by the player.
     * @return [AliasExpansionResult] containing either the expanded command or a cycle/depth error.
     */
    fun expand(sessionId: String, rawCommand: String): AliasExpansionResult {
        val sessionMap = aliasesBySession[sessionId]
        val initial = rawCommand.trim()
        if (sessionMap.isNullOrEmpty() || initial.isEmpty()) {
            return AliasExpansionResult.Success(initial, wasExpanded = false)
        }

        var current = initial
        var depth = 0
        var expandedAny = false
        val visited = LinkedHashSet<String>()

        while (true) {
            val parts = current.split(WHITESPACE_REGEX, limit = SPLIT_HEAD_AND_ARGS)
            val verb = parts[0].lowercase()
            val args = parts.getOrElse(1) { "" }.trim()

            // Never expand alias management commands themselves
            if (verb in RESERVED_COMMANDS) break

            val template = sessionMap[verb] ?: break
            if (!visited.add(verb)) {
                return AliasExpansionResult.CycleOrDepthExceeded(
                    "Alias cycle detected involving '$verb'.",
                )
            }
            depth++
            if (depth > maxExpansionDepth) {
                return AliasExpansionResult.CycleOrDepthExceeded(
                    "Alias expansion exceeded maximum depth of $maxExpansionDepth.",
                )
            }

            current = applyTemplate(template, args)
            expandedAny = true

            // Stop chained verb expansion if expansion produced a multi-command macro containing ';'
            if (current.contains(CommandQueueService.COMMAND_DELIMITER)) {
                break
            }
        }

        return AliasExpansionResult.Success(current, wasExpanded = expandedAny)
    }

    /**
     * Clears all stored aliases for [sessionId].
     *
     * @param sessionId Active player session identifier.
     */
    fun clearSession(sessionId: String) {
        aliasesBySession.remove(sessionId)
    }

    private fun applyTemplate(template: String, args: String): String {
        if (template.contains(ARGS_PLACEHOLDER)) {
            return template.replace(ARGS_PLACEHOLDER, args).trim()
        }
        return if (args.isEmpty()) template else "$template $args"
    }

    companion object {
        const val DEFAULT_MAX_ALIASES_PER_SESSION = 50
        const val DEFAULT_MAX_EXPANSION_DEPTH = 5
        const val DEFAULT_MAX_EXPANSION_LENGTH = 256
        const val ARGS_PLACEHOLDER = "$*"

        private const val SPLIT_HEAD_AND_ARGS = 2
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val RESERVED_COMMANDS = setOf("alias", "unalias", "aliases")
    }
}
