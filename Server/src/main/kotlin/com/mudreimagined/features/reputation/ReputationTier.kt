package com.mudreimagined.features.reputation

/**
 * Named score boundaries and ordinal ranks for the 7-tier Reputation & Alignment scale (F-034).
 */
object ReputationThresholds {
    const val RANK_EVIL = 0
    const val RANK_CRIMINAL = 1
    const val RANK_VILLAIN = 2
    const val RANK_OUTLAW = 3
    const val RANK_NEUTRAL = 4
    const val RANK_GOOD = 5
    const val RANK_SAINT = 6

    const val EVIL_MAX_SCORE = -210
    const val CRIMINAL_MIN_SCORE = -209
    const val CRIMINAL_MAX_SCORE = -150
    const val VILLAIN_MIN_SCORE = -149
    const val VILLAIN_MAX_SCORE = -80
    const val OUTLAW_MIN_SCORE = -79
    const val OUTLAW_MAX_SCORE = -40
    const val NEUTRAL_MIN_SCORE = -39
    const val NEUTRAL_MAX_SCORE = 50
    const val GOOD_MIN_SCORE = 51
    const val GOOD_MAX_SCORE = 200
    const val SAINT_MIN_SCORE = 201
}

/**
 * Exact 7-tier reputation & alignment scale for MUD: Reimagined (F-034),
 * ordered from lowest standing ([EVIL], rank 0) to highest standing ([SAINT], rank 6).
 *
 * Numeric reputation score is the inverse of legacy `evilPoints`:
 * `reputationScore = -evilPoints`.
 *
 * @property rank Ordinal standing rank from 0 ([EVIL]) to 6 ([SAINT]).
 * @property displayName Human-readable tier title shown in UI and terminal output.
 * @property minReputationScore Inclusive lower bound of the reputation score band.
 * @property maxReputationScore Inclusive upper bound of the reputation score band.
 */
enum class ReputationTier(
    val rank: Int,
    val displayName: String,
    val minReputationScore: Int,
    val maxReputationScore: Int,
) {
    EVIL(
        rank = ReputationThresholds.RANK_EVIL,
        displayName = "Evil",
        minReputationScore = Int.MIN_VALUE,
        maxReputationScore = ReputationThresholds.EVIL_MAX_SCORE,
    ),
    CRIMINAL(
        rank = ReputationThresholds.RANK_CRIMINAL,
        displayName = "Criminal",
        minReputationScore = ReputationThresholds.CRIMINAL_MIN_SCORE,
        maxReputationScore = ReputationThresholds.CRIMINAL_MAX_SCORE,
    ),
    VILLAIN(
        rank = ReputationThresholds.RANK_VILLAIN,
        displayName = "Villain",
        minReputationScore = ReputationThresholds.VILLAIN_MIN_SCORE,
        maxReputationScore = ReputationThresholds.VILLAIN_MAX_SCORE,
    ),
    OUTLAW(
        rank = ReputationThresholds.RANK_OUTLAW,
        displayName = "Outlaw",
        minReputationScore = ReputationThresholds.OUTLAW_MIN_SCORE,
        maxReputationScore = ReputationThresholds.OUTLAW_MAX_SCORE,
    ),
    NEUTRAL(
        rank = ReputationThresholds.RANK_NEUTRAL,
        displayName = "Neutral",
        minReputationScore = ReputationThresholds.NEUTRAL_MIN_SCORE,
        maxReputationScore = ReputationThresholds.NEUTRAL_MAX_SCORE,
    ),
    GOOD(
        rank = ReputationThresholds.RANK_GOOD,
        displayName = "Good",
        minReputationScore = ReputationThresholds.GOOD_MIN_SCORE,
        maxReputationScore = ReputationThresholds.GOOD_MAX_SCORE,
    ),
    SAINT(
        rank = ReputationThresholds.RANK_SAINT,
        displayName = "Saint",
        minReputationScore = ReputationThresholds.SAINT_MIN_SCORE,
        maxReputationScore = Int.MAX_VALUE,
    );

    /**
     * Checks whether this tier meets or exceeds the [required] minimum reputation tier.
     *
     * @param required Minimum required tier.
     * @return `true` if `this.rank >= required.rank`.
     */
    fun isAtLeast(required: ReputationTier): Boolean = rank >= required.rank

    /**
     * Returns `true` when the player is considered wanted by town guards ([OUTLAW] or worse).
     */
    fun isWanted(): Boolean = rank <= OUTLAW.rank

    /**
     * Returns `true` when lawful town merchants refuse service ([CRIMINAL] or [EVIL]).
     */
    fun isLawfulShopRefused(): Boolean = rank <= CRIMINAL.rank

    companion object {
        /**
         * Maps a numeric reputation score (`-evilPoints`) to its corresponding [ReputationTier].
         *
         * @param score Signed numeric reputation score (negative = evil, positive = good).
         * @return Matching [ReputationTier].
         */
        fun fromReputationScore(score: Int): ReputationTier = when {
            score >= ReputationThresholds.SAINT_MIN_SCORE -> SAINT
            score >= ReputationThresholds.GOOD_MIN_SCORE -> GOOD
            score >= ReputationThresholds.NEUTRAL_MIN_SCORE -> NEUTRAL
            score >= ReputationThresholds.OUTLAW_MIN_SCORE -> OUTLAW
            score >= ReputationThresholds.VILLAIN_MIN_SCORE -> VILLAIN
            score >= ReputationThresholds.CRIMINAL_MIN_SCORE -> CRIMINAL
            else -> EVIL
        }

        /**
         * Maps legacy `evilPoints` (positive = evil, negative = good) to its [ReputationTier].
         *
         * @param evilPoints Player's evil points value.
         * @return Matching [ReputationTier].
         */
        fun fromEvilPoints(evilPoints: Int): ReputationTier = fromReputationScore(-evilPoints)

        /**
         * Parses a case-insensitive tier name (e.g. `"GOOD"`, `"Neutral"`), returning `null` if invalid.
         *
         * @param raw Tier name string.
         * @return Parsed [ReputationTier] or `null`.
         */
        fun fromNameOrNull(raw: String): ReputationTier? =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}
