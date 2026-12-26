package com.mudreimagined.features.social.gang

private const val RANK_CAP_LEADERS = 1
private const val RANK_CAP_CAPTAINS = 2
private const val RANK_CAP_SERGEANTS = 4

private const val RANK_LEVEL_MEMBER = 1
private const val RANK_LEVEL_SERGEANT = 2
private const val RANK_LEVEL_CAPTAIN = 3
private const val RANK_LEVEL_LEADER = 4

/**
 * Hierarchical rank within a player gang (F-031).
 *
 * Enforces strict per-gang role caps:
 * - [LEADER]: 1 per gang (full administrative authority, disband, promote to Captain, transfer leadership)
 * - [CAPTAIN]: up to 2 per gang (invite, promote Member -> Sergeant, demote Sergeant, kick lower ranks)
 * - [SERGEANT]: up to 4 per gang (invite, kick Members)
 * - [MEMBER]: unlimited (standard gang member with gangpath chat access)
 *
 * @property displayName Human-readable rank name.
 * @property hierarchyLevel Numeric authority tier (higher value = higher authority).
 * @property maxPerGang Hard cap on members holding this rank in one gang, or `null` for unlimited.
 */
enum class GangRank(
    val displayName: String,
    val hierarchyLevel: Int,
    val maxPerGang: Int?,
) {
    LEADER(
        displayName = "Leader",
        hierarchyLevel = RANK_LEVEL_LEADER,
        maxPerGang = RANK_CAP_LEADERS,
    ),
    CAPTAIN(
        displayName = "Captain",
        hierarchyLevel = RANK_LEVEL_CAPTAIN,
        maxPerGang = RANK_CAP_CAPTAINS,
    ),
    SERGEANT(
        displayName = "Sergeant",
        hierarchyLevel = RANK_LEVEL_SERGEANT,
        maxPerGang = RANK_CAP_SERGEANTS,
    ),
    MEMBER(
        displayName = "Member",
        hierarchyLevel = RANK_LEVEL_MEMBER,
        maxPerGang = null,
    );

    /** Returns `true` if this rank is permitted to invite new players into the gang. */
    fun canInvite(): Boolean = hierarchyLevel >= RANK_LEVEL_SERGEANT

    /** Returns `true` if this rank can kick a member holding [targetRank]. */
    fun canKick(targetRank: GangRank): Boolean =
        hierarchyLevel >= RANK_LEVEL_SERGEANT && hierarchyLevel > targetRank.hierarchyLevel

    /**
     * Returns `true` if this rank is authorized to promote a member to [newRank].
     *
     * Only [LEADER] may promote to [CAPTAIN], and [LEADER] or [CAPTAIN] may promote to [SERGEANT].
     * Direct promotion to [LEADER] is prohibited (must use leadership transfer).
     */
    fun canPromoteTo(newRank: GangRank): Boolean = when (newRank) {
        LEADER -> false
        CAPTAIN -> this == LEADER
        SERGEANT -> hierarchyLevel >= RANK_LEVEL_CAPTAIN
        MEMBER -> false
    }

    /**
     * Returns `true` if this rank is authorized to demote a member holding [targetRank].
     */
    fun canDemote(targetRank: GangRank): Boolean =
        targetRank != LEADER && targetRank != MEMBER && hierarchyLevel > targetRank.hierarchyLevel

    /** Returns the next rank up in the hierarchy, or `null` if already at [LEADER]. */
    fun nextHigherRank(): GangRank? = when (this) {
        MEMBER -> SERGEANT
        SERGEANT -> CAPTAIN
        CAPTAIN -> LEADER
        LEADER -> null
    }

    /** Returns the next rank down in the hierarchy, or `null` if already at [MEMBER]. */
    fun nextLowerRank(): GangRank? = when (this) {
        LEADER -> CAPTAIN
        CAPTAIN -> SERGEANT
        SERGEANT -> MEMBER
        MEMBER -> null
    }

    companion object {
        const val MAX_LEADERS = RANK_CAP_LEADERS
        const val MAX_CAPTAINS = RANK_CAP_CAPTAINS
        const val MAX_SERGEANTS = RANK_CAP_SERGEANTS

        /**
         * Parses a rank name from database text or user input.
         *
         * @param raw Raw rank name string.
         * @return Matching [GangRank], or `null` if unrecognized.
         */
        fun fromInput(raw: String): GangRank? = when (raw.trim().lowercase()) {
            "leader", "ldr" -> LEADER
            "captain", "cpt", "cap" -> CAPTAIN
            "sergeant", "sgt" -> SERGEANT
            "member", "mem" -> MEMBER
            else -> null
        }
    }
}

/**
 * Membership record linking a player to a [Gang] with their current [GangRank].
 *
 * @property gangId Owning gang identifier.
 * @property playerKey Stable player key (persisted player ID string or session ID fallback).
 * @property playerName Character display name.
 * @property rank Member's current [GangRank].
 * @property joinedAtEpochMs Epoch timestamp in milliseconds when the member joined.
 * @property invitedByPlayerKey Optional player key of the member who sent the invite.
 */
data class GangMember(
    val gangId: Int,
    val playerKey: String,
    val playerName: String,
    val rank: GangRank,
    val joinedAtEpochMs: Long,
    val invitedByPlayerKey: String? = null,
)

/**
 * Authoritative gang aggregate with roster and rank-count helpers.
 *
 * @property id Unique gang identifier.
 * @property name Unique gang display name.
 * @property experience Accumulated gang experience.
 * @property leaderPlayerKey Stable player key of the current [GangRank.LEADER].
 * @property createdAtEpochMs Epoch timestamp in milliseconds when the gang was founded.
 * @property members Current roster of gang members.
 */
data class Gang(
    val id: Int,
    val name: String,
    val experience: Long = 0L,
    val leaderPlayerKey: String,
    val createdAtEpochMs: Long,
    val members: List<GangMember>,
) {
    /** Finds a [GangMember] by [playerKey], or `null` if absent. */
    fun findMember(playerKey: String): GangMember? = members.firstOrNull { it.playerKey == playerKey }

    /** Counts how many current members hold [rank]. */
    fun countByRank(rank: GangRank): Int = members.count { it.rank == rank }

    /** Returns `true` if [rank] has a cap and the gang has already reached it. */
    fun isRankAtCap(rank: GangRank): Boolean {
        val cap = rank.maxPerGang ?: return false
        return countByRank(rank) >= cap
    }

    /** Returns members sorted from highest rank to lowest, then by earliest join time. */
    fun sortedRoster(): List<GangMember> =
        members.sortedWith(
            compareByDescending<GangMember> { it.rank.hierarchyLevel }
                .thenBy { it.joinedAtEpochMs },
        )
}

/**
 * Pending invitation for a player to join a [Gang].
 *
 * @property gangId Target gang ID.
 * @property gangName Target gang name.
 * @property inviterPlayerKey Player key of the inviting officer.
 * @property inviterName Display name of the inviting officer.
 * @property inviteePlayerKey Player key of the invited adventurer.
 * @property inviteeName Display name of the invited adventurer.
 * @property createdAtEpochMs Epoch timestamp in milliseconds when the invite was created.
 */
data class GangInvite(
    val gangId: Int,
    val gangName: String,
    val inviterPlayerKey: String,
    val inviterName: String,
    val inviteePlayerKey: String,
    val inviteeName: String,
    val createdAtEpochMs: Long,
)
