package com.mudreimagined.features.authentication

/**
 * Contract for validating account names, email local-parts, and character names
 * against offensive or prohibited terminology.
 */
interface ProfanityFilter {
    /**
     * Checks whether [text] contains any blocked profanity or offensive terms,
     * including common leetspeak and punctuation obfuscations.
     *
     * @param text Input text to inspect.
     * @return `true` if prohibited content is detected, `false` otherwise.
     */
    fun containsProfanity(text: String): Boolean

    /**
     * Validates that [name] is non-blank, within allowed length bounds, and free of profanity.
     *
     * @param name Candidate display name or character name.
     * @param label Human-readable field label used in error messages.
     * @return [Result.success] with the trimmed name, or [Result.failure] with an explanation.
     */
    fun validateName(name: String, label: String = DEFAULT_NAME_LABEL): Result<String>

    /**
     * Validates that the local-part of [email] (before `@`) does not contain profanity
     * or offensive terms, preventing offensive derived account names.
     *
     * @param email Email address to check.
     * @return [Result.success] with the normalized email, or [Result.failure] if offensive.
     */
    fun validateEmailLocalPart(email: String): Result<String>

    companion object {
        const val DEFAULT_NAME_LABEL = "Name"
        const val MIN_NAME_LENGTH = 2
        const val MAX_NAME_LENGTH = 24
    }
}

/**
 * Configurable [ProfanityFilter] that normalizes case, leetspeak substitutions,
 * and separator obfuscation before matching against blocked terms.
 */
class ConfigurableProfanityFilter(
    blockedTerms: Set<String> = DEFAULT_BLOCKED_TERMS,
    private val minLength: Int = ProfanityFilter.MIN_NAME_LENGTH,
    private val maxLength: Int = ProfanityFilter.MAX_NAME_LENGTH,
) : ProfanityFilter {

    private val normalizedSubstringTerms: Set<String> = blockedTerms
        .map { normalizeCompact(it) }
        .filter { it.isNotEmpty() }
        .toSet()

    private val normalizedExactTokenTerms: Set<String> = DEFAULT_EXACT_TOKEN_TERMS
        .map { normalizeCompact(it) }
        .filter { it.isNotEmpty() }
        .toSet()

    override fun containsProfanity(text: String): Boolean {
        if (text.isBlank()) return false

        val compact = normalizeCompact(text)
        if (normalizedSubstringTerms.any { term -> compact.contains(term) }) {
            return true
        }

        // Also check individual alphanumeric tokens so short exact-match slurs are caught
        // without triggering false positives inside legitimate words (e.g. "assassin").
        val tokens = text.split(TOKEN_SEPARATOR_REGEX)
            .map { normalizeCompact(it) }
            .filter { it.isNotEmpty() }
        return tokens.any { token -> token in normalizedExactTokenTerms }
    }

    override fun validateName(name: String, label: String): Result<String> {
        val trimmed = name.trim()
        if (trimmed.length < minLength) {
            return Result.failure(
                IllegalArgumentException("$label must be at least $minLength characters long."),
            )
        }
        if (trimmed.length > maxLength) {
            return Result.failure(
                IllegalArgumentException("$label must be at most $maxLength characters long."),
            )
        }
        if (containsProfanity(trimmed)) {
            return Result.failure(
                IllegalArgumentException("$label contains prohibited or offensive language."),
            )
        }
        return Result.success(trimmed)
    }

    override fun validateEmailLocalPart(email: String): Result<String> {
        val normalized = email.trim().lowercase()
        val atIndex = normalized.indexOf('@')
        if (atIndex <= 0) {
            return Result.failure(IllegalArgumentException("A valid email address is required."))
        }
        val localPart = normalized.substring(0, atIndex)
        if (containsProfanity(localPart)) {
            return Result.failure(
                IllegalArgumentException("Account email contains prohibited or offensive language."),
            )
        }
        return Result.success(normalized)
    }

    /**
     * Converts [input] to lowercase, maps common leetspeak characters to letters,
     * and strips non-letter separators.
     */
    private fun normalizeCompact(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input.lowercase()) {
            val mapped = LEETSPEAK_MAP[ch] ?: ch
            if (mapped in 'a'..'z') {
                sb.append(mapped)
            }
        }
        return sb.toString()
    }

    companion object {
        private val TOKEN_SEPARATOR_REGEX = Regex("[^A-Za-z0-9@\$]+")

        private val LEETSPEAK_MAP: Map<Char, Char> = mapOf(
            '0' to 'o',
            '1' to 'i',
            '3' to 'e',
            '4' to 'a',
            '5' to 's',
            '7' to 't',
            '@' to 'a',
            '$' to 's',
            '!' to 'i',
        )

        /**
         * Unambiguous profanity and offensive root terms checked as substrings after normalization.
         */
        val DEFAULT_BLOCKED_TERMS: Set<String> = setOf(
            "fuck",
            "shit",
            "bitch",
            "asshole",
            "bastard",
            "cunt",
            "dickhead",
            "motherfucker",
            "nigger",
            "faggot",
            "slut",
            "whore",
            "nazi",
            "hitler",
            "retard",
            "porn",
        )

        /**
         * Shorter offensive words checked on whole-token boundaries to avoid false positives
         * on benign fantasy names (e.g. "Assassin", "Cassian").
         */
        private val DEFAULT_EXACT_TOKEN_TERMS: Set<String> = setOf(
            "ass",
            "dick",
            "cock",
            "piss",
            "tits",
            "crap",
        )
    }
}
