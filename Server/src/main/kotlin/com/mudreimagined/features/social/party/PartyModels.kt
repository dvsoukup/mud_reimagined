package com.mudreimagined.features.social.party

private const val FRONT_MELEE_MULTIPLIER = 1.15
private const val FRONT_RANGED_SPELL_MULTIPLIER = 0.90
private const val FRONT_AC_BONUS = 2
private const val FRONT_AGGRO_WEIGHT = 1.50

private const val MID_MELEE_MULTIPLIER = 1.00
private const val MID_RANGED_SPELL_MULTIPLIER = 1.00
private const val MID_AC_BONUS = 0
private const val MID_AGGRO_WEIGHT = 1.00

private const val BACK_MELEE_MULTIPLIER = 0.85
private const val BACK_RANGED_SPELL_MULTIPLIER = 1.15
private const val BACK_AC_BONUS = 0
private const val BACK_AGGRO_WEIGHT = 0.50

/**
 * Tactical formation rank within a player party (F-029).
 *
 * Each rank confers distinct combat and aggro modifiers:
 * - [FRONT]: Vanguard melee fighters with bonus melee damage, armor class, and higher aggro draw.
 * - [MID]: Balanced skirmishers with neutral melee, ranged, spell, and aggro modifiers.
 * - [BACK]: Casters and archers with bonus ranged/spell power, reduced aggro draw, and melee
 *   protection while at least one [FRONT]-rank ally remains standing.
 *
 * @property displayName Human-readable rank label.
 * @property meleeDamageMultiplier Multiplier applied to melee damage dealt from this rank.
 * @property rangedAndSpellMultiplier Multiplier applied to ranged and spell power from this rank.
 * @property armorClassBonus Flat armor class bonus granted while holding this rank.
 * @property aggroWeight Relative monster threat/targeting weight for this rank.
 * @property protectedFromMeleeWhenFrontStands Whether melee enemies are blocked while a [FRONT] ally stands.
 */
enum class PartyRank(
    val displayName: String,
    val meleeDamageMultiplier: Double,
    val rangedAndSpellMultiplier: Double,
    val armorClassBonus: Int,
    val aggroWeight: Double,
    val protectedFromMeleeWhenFrontStands: Boolean,
) {
    FRONT(
        displayName = "Front",
        meleeDamageMultiplier = FRONT_MELEE_MULTIPLIER,
        rangedAndSpellMultiplier = FRONT_RANGED_SPELL_MULTIPLIER,
        armorClassBonus = FRONT_AC_BONUS,
        aggroWeight = FRONT_AGGRO_WEIGHT,
        protectedFromMeleeWhenFrontStands = false,
    ),
    MID(
        displayName = "Mid",
        meleeDamageMultiplier = MID_MELEE_MULTIPLIER,
        rangedAndSpellMultiplier = MID_RANGED_SPELL_MULTIPLIER,
        armorClassBonus = MID_AC_BONUS,
        aggroWeight = MID_AGGRO_WEIGHT,
        protectedFromMeleeWhenFrontStands = false,
    ),
    BACK(
        displayName = "Back",
        meleeDamageMultiplier = BACK_MELEE_MULTIPLIER,
        rangedAndSpellMultiplier = BACK_RANGED_SPELL_MULTIPLIER,
        armorClassBonus = BACK_AC_BONUS,
        aggroWeight = BACK_AGGRO_WEIGHT,
        protectedFromMeleeWhenFrontStands = true,
    );

    companion object {
        /**
         * Parses a player-supplied rank name (e.g., `"front"`, `"mid"`, `"middle"`, `"back"`, `"rear"`).
         *
         * @param raw Raw user input string.
         * @return Matching [PartyRank], or `null` if unrecognized.
         */
        fun fromInput(raw: String): PartyRank? = when (raw.trim().lowercase()) {
            "front", "f", "vanguard" -> FRONT
            "mid", "m", "middle", "center" -> MID
            "back", "b", "rear" -> BACK
            else -> null
        }
    }
}

/**
 * Snapshot of a member currently belonging to a [Party].
 *
 * @property sessionId Active session identifier of the member.
 * @property name Character display name at join/update time.
 * @property rank Tactical formation rank ([PartyRank.FRONT], [PartyRank.MID], or [PartyRank.BACK]).
 * @property joinedAtEpochMs Epoch timestamp in milliseconds when the member joined.
 */
data class PartyMember(
    val sessionId: String,
    val name: String,
    val rank: PartyRank = PartyRank.MID,
    val joinedAtEpochMs: Long,
)

/**
 * Authoritative party aggregate enforcing the hard cap of [MAX_PARTY_SIZE] players.
 *
 * @property id Unique party identifier.
 * @property leaderSessionId Session ID of the current party leader.
 * @property members Ordered list of party members (never exceeding [MAX_PARTY_SIZE]).
 * @property createdAtEpochMs Epoch timestamp in milliseconds when the party was created.
 */
data class Party(
    val id: String,
    val leaderSessionId: String,
    val members: List<PartyMember>,
    val createdAtEpochMs: Long,
) {
    /** Returns `true` when the party has reached the hard cap of [MAX_PARTY_SIZE] members. */
    fun isFull(): Boolean = members.size >= MAX_PARTY_SIZE

    /** Finds a [PartyMember] by [sessionId], or `null` if not in this party. */
    fun findMember(sessionId: String): PartyMember? = members.firstOrNull { it.sessionId == sessionId }

    /**
     * Checks whether at least one [PartyRank.FRONT]-rank member satisfies [isStanding].
     *
     * @param isStanding Predicate returning `true` when the given session's character is conscious and alive.
     * @return `true` if a front-rank defender is standing.
     */
    fun hasStandingFrontRank(isStanding: (String) -> Boolean): Boolean =
        members.any { it.rank == PartyRank.FRONT && isStanding(it.sessionId) }

    /**
     * Determines whether [sessionId] is protected from direct melee attacks by a standing front rank.
     *
     * @param sessionId Session ID of the member being evaluated.
     * @param isStanding Predicate returning `true` when the given session's character is conscious and alive.
     * @return `true` if the member is in a protected rank and at least one [PartyRank.FRONT] ally stands.
     */
    fun isProtectedFromMelee(sessionId: String, isStanding: (String) -> Boolean): Boolean {
        val member = findMember(sessionId) ?: return false
        return member.rank.protectedFromMeleeWhenFrontStands && hasStandingFrontRank(isStanding)
    }

    companion object {
        /** Hard upper limit on simultaneous members in a single party. */
        const val MAX_PARTY_SIZE = 10
    }
}

/**
 * Pending party invitation sent by a party leader to an online player.
 *
 * @property partyId Identifier of the party extending the invite.
 * @property inviterSessionId Session ID of the inviting leader.
 * @property inviterName Character name of the inviting leader.
 * @property inviteeSessionId Session ID of the invited player.
 * @property inviteeName Character name of the invited player.
 * @property createdAtEpochMs Epoch timestamp in milliseconds when the invite was created.
 * @property expiresAtEpochMs Epoch timestamp in milliseconds after which the invite expires.
 */
data class PartyInvite(
    val partyId: String,
    val inviterSessionId: String,
    val inviterName: String,
    val inviteeSessionId: String,
    val inviteeName: String,
    val createdAtEpochMs: Long,
    val expiresAtEpochMs: Long,
) {
    /** Returns `true` if the invite has expired at [nowEpochMs]. */
    fun isExpired(nowEpochMs: Long): Boolean = nowEpochMs >= expiresAtEpochMs
}
