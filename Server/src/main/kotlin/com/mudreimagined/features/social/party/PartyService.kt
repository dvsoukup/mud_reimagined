package com.mudreimagined.features.social.party

import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.protocol.PartyStateEvent
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.partyMemberProto
import com.mudreimagined.protocol.partyStateEvent
import com.mudreimagined.shared.bus.MessageBus
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Domain service managing player parties, tactical formation ranks, invitations, and
 * real-time [PartyStateEvent] broadcasts over [MessageBus] (F-029).
 */
interface PartyService {
    /**
     * Invites an online player matching [targetName] into the inviter's party.
     * Creates a new party with the inviter as [PartyRank.FRONT] leader if they are not already in one.
     *
     * @param inviterSessionId Session ID of the inviting player.
     * @param targetName Character name of the player to invite.
     * @return [Result.success] with the created [PartyInvite], or [Result.failure] explaining the rejection.
     */
    suspend fun invite(inviterSessionId: String, targetName: String): Result<PartyInvite>

    /**
     * Accepts the pending party invitation for [inviteeSessionId].
     *
     * @param inviteeSessionId Session ID of the invited player.
     * @return [Result.success] with the updated [Party], or [Result.failure] if no valid invite exists or party is full.
     */
    suspend fun acceptInvite(inviteeSessionId: String): Result<Party>

    /**
     * Declines and removes the pending party invitation for [inviteeSessionId].
     *
     * @param inviteeSessionId Session ID of the invited player.
     * @return [Result.success] with the declined [PartyInvite], or [Result.failure] if none is pending.
     */
    suspend fun declineInvite(inviteeSessionId: String): Result<PartyInvite>

    /**
     * Removes a member matching [targetName] from the party. Only the party leader may kick members.
     *
     * @param leaderSessionId Session ID of the party leader.
     * @param targetName Character name of the member to kick.
     * @return [Result.success] with the updated [Party], or [Result.failure] on permission/validation error.
     */
    suspend fun kick(leaderSessionId: String, targetName: String): Result<Party>

    /**
     * Removes [sessionId] from their current party. Promotes the next earliest-joined member if the
     * leader leaves and members remain, or disbands the party when the last member leaves.
     *
     * @param sessionId Session ID of the leaving player.
     * @return [Result.success] with [Unit], or [Result.failure] if not in a party.
     */
    suspend fun leave(sessionId: String): Result<Unit>

    /**
     * Transfers party leadership to another member matching [targetName].
     *
     * @param currentLeaderSessionId Session ID of the current party leader.
     * @param targetName Character name of the new leader.
     * @return [Result.success] with the updated [Party], or [Result.failure] on permission/validation error.
     */
    suspend fun transferLeader(currentLeaderSessionId: String, targetName: String): Result<Party>

    /**
     * Updates the tactical formation rank ([PartyRank.FRONT], [PartyRank.MID], [PartyRank.BACK])
     * of [sessionId] within their current party.
     *
     * @param sessionId Session ID of the party member changing rank.
     * @param newRank Desired [PartyRank].
     * @return [Result.success] with the updated [Party], or [Result.failure] if not in a party.
     */
    suspend fun setRank(sessionId: String, newRank: PartyRank): Result<Party>

    /**
     * Returns the current [Party] containing [sessionId], or `null` if the player is not in a party.
     */
    fun getPartyForSession(sessionId: String): Party?

    /**
     * Returns the active non-expired [PartyInvite] for [sessionId], or `null` if none exists.
     */
    fun getPendingInvite(sessionId: String): PartyInvite?

    /**
     * Returns the current [PartyRank] of [sessionId], or `null` if not in a party.
     */
    fun getMemberRank(sessionId: String): PartyRank?

    /**
     * Returns all member session IDs in [sessionId]'s party, or an empty list if not in a party.
     */
    fun getPartyMemberSessionIds(sessionId: String): List<String>

    /**
     * Publishes an authoritative [PartyStateEvent] to every member of [party] via [MessageBus].
     */
    suspend fun publishPartyState(party: Party)

    /**
     * Cleans up party membership and pending invites when [sessionId] disconnects.
     */
    suspend fun clearSession(sessionId: String)
}

/**
 * Default thread-safe implementation of [PartyService].
 *
 * @param characterService Service used to resolve online characters and live vitals.
 * @param messageBus Abstract pub/sub bus used to broadcast [PartyStateEvent] frames.
 * @param clock Injectable epoch-millisecond clock for deterministic testing.
 */
class DefaultPartyService(
    private val characterService: CharacterService,
    private val messageBus: MessageBus,
    private val clock: () -> Long = System::currentTimeMillis,
) : PartyService {

    private val partiesById = ConcurrentHashMap<String, Party>()
    private val sessionToPartyId = ConcurrentHashMap<String, String>()
    private val pendingInvitesByInvitee = ConcurrentHashMap<String, PartyInvite>()

    override suspend fun invite(inviterSessionId: String, targetName: String): Result<PartyInvite> {
        val inviter = characterService.getCharacter(inviterSessionId)
            ?: return Result.failure(IllegalStateException("You must have an active character to form a party."))
        val query = targetName.trim()
        if (query.isEmpty()) {
            return Result.failure(IllegalArgumentException("Invite whom? Usage: party invite <player>"))
        }
        val target = characterService.findByName(query)
            ?: return Result.failure(NoSuchElementException("No adventurer named '$query' is currently online."))

        if (target.sessionId == inviterSessionId) {
            return Result.failure(IllegalArgumentException("You cannot invite yourself to a party."))
        }
        if (sessionToPartyId.containsKey(target.sessionId)) {
            return Result.failure(IllegalStateException("${target.name} is already in a party."))
        }

        val now = clock()
        var newlyCreated = false
        val existingPartyId = sessionToPartyId[inviterSessionId]
        val party = if (existingPartyId != null) {
            val current = partiesById[existingPartyId]
                ?: return Result.failure(IllegalStateException("Your party no longer exists."))
            if (current.leaderSessionId != inviterSessionId) {
                return Result.failure(IllegalAccessException("Only the party leader may invite new members."))
            }
            current
        } else {
            val newId = "$PARTY_ID_PREFIX${UUID.randomUUID().toString().take(PARTY_ID_SUFFIX_LENGTH)}"
            val created = Party(
                id = newId,
                leaderSessionId = inviterSessionId,
                members = listOf(
                    PartyMember(
                        sessionId = inviterSessionId,
                        name = inviter.name,
                        rank = PartyRank.FRONT,
                        joinedAtEpochMs = now,
                    ),
                ),
                createdAtEpochMs = now,
            )
            partiesById[newId] = created
            sessionToPartyId[inviterSessionId] = newId
            newlyCreated = true
            created
        }

        if (party.isFull()) {
            return Result.failure(
                IllegalStateException("Your party is full (maximum ${Party.MAX_PARTY_SIZE} players)."),
            )
        }

        val invite = PartyInvite(
            partyId = party.id,
            inviterSessionId = inviterSessionId,
            inviterName = inviter.name,
            inviteeSessionId = target.sessionId,
            inviteeName = target.name,
            createdAtEpochMs = now,
            expiresAtEpochMs = now + INVITE_EXPIRATION_MS,
        )
        pendingInvitesByInvitee[target.sessionId] = invite

        if (newlyCreated) {
            publishPartyState(party)
        }

        return Result.success(invite)
    }

    override suspend fun acceptInvite(inviteeSessionId: String): Result<Party> {
        val invite = pendingInvitesByInvitee[inviteeSessionId]
            ?: return Result.failure(NoSuchElementException("You do not have a pending party invitation."))

        val now = clock()
        if (invite.isExpired(now)) {
            pendingInvitesByInvitee.remove(inviteeSessionId)
            return Result.failure(IllegalStateException("Your party invitation from ${invite.inviterName} has expired."))
        }
        if (sessionToPartyId.containsKey(inviteeSessionId)) {
            pendingInvitesByInvitee.remove(inviteeSessionId)
            return Result.failure(IllegalStateException("You are already in a party."))
        }

        val party = partiesById[invite.partyId]
        if (party == null) {
            pendingInvitesByInvitee.remove(inviteeSessionId)
            return Result.failure(IllegalStateException("That party no longer exists."))
        }
        if (party.isFull()) {
            pendingInvitesByInvitee.remove(inviteeSessionId)
            return Result.failure(
                IllegalStateException("That party is full (maximum ${Party.MAX_PARTY_SIZE} players)."),
            )
        }

        val inviteeChar = characterService.getCharacter(inviteeSessionId)
        val frontCount = party.members.count { it.rank == PartyRank.FRONT }
        val midCount = party.members.count { it.rank == PartyRank.MID }
        val initialRank = if (midCount < frontCount) PartyRank.MID else PartyRank.FRONT
        val newMember = PartyMember(
            sessionId = inviteeSessionId,
            name = inviteeChar?.name ?: invite.inviteeName,
            rank = initialRank,
            joinedAtEpochMs = now,
        )
        val updatedParty = party.copy(members = party.members + newMember)
        partiesById[updatedParty.id] = updatedParty
        sessionToPartyId[inviteeSessionId] = updatedParty.id
        pendingInvitesByInvitee.remove(inviteeSessionId)

        publishPartyState(updatedParty)
        return Result.success(updatedParty)
    }

    override suspend fun declineInvite(inviteeSessionId: String): Result<PartyInvite> {
        val removed = pendingInvitesByInvitee.remove(inviteeSessionId)
            ?: return Result.failure(NoSuchElementException("You do not have a pending party invitation."))
        return Result.success(removed)
    }

    override suspend fun kick(leaderSessionId: String, targetName: String): Result<Party> {
        val party = getPartyForSession(leaderSessionId)
            ?: return Result.failure(IllegalStateException("You are not in a party."))
        if (party.leaderSessionId != leaderSessionId) {
            return Result.failure(IllegalAccessException("Only the party leader may kick members."))
        }

        val query = targetName.trim()
        val targetMember = findMemberByName(party, query)
            ?: return Result.failure(NoSuchElementException("No party member named '$query' was found."))
        if (targetMember.sessionId == leaderSessionId) {
            return Result.failure(IllegalArgumentException("You cannot kick yourself; use 'party leave' instead."))
        }

        val remaining = party.members.filterNot { it.sessionId == targetMember.sessionId }
        val rebalanced = rebalanceRanks(remaining, party.leaderSessionId)
        val updated = party.copy(members = rebalanced)
        partiesById[updated.id] = updated
        sessionToPartyId.remove(targetMember.sessionId)

        publishClearedPartyState(targetMember.sessionId)
        publishPartyState(updated)
        return Result.success(updated)
    }

    override suspend fun leave(sessionId: String): Result<Unit> {
        val party = getPartyForSession(sessionId)
            ?: return Result.failure(IllegalStateException("You are not in a party."))

        sessionToPartyId.remove(sessionId)
        publishClearedPartyState(sessionId)

        val remaining = party.members.filterNot { it.sessionId == sessionId }
        if (remaining.isEmpty()) {
            partiesById.remove(party.id)
            clearInvitesForParty(party.id)
            return Result.success(Unit)
        }

        val nextLeaderId = if (party.leaderSessionId == sessionId) {
            remaining.minBy { it.joinedAtEpochMs }.sessionId
        } else {
            party.leaderSessionId
        }
        val rebalanced = rebalanceRanks(remaining, nextLeaderId)
        val updated = party.copy(leaderSessionId = nextLeaderId, members = rebalanced)
        partiesById[updated.id] = updated
        publishPartyState(updated)
        return Result.success(Unit)
    }

    override suspend fun transferLeader(currentLeaderSessionId: String, targetName: String): Result<Party> {
        val party = getPartyForSession(currentLeaderSessionId)
            ?: return Result.failure(IllegalStateException("You are not in a party."))
        if (party.leaderSessionId != currentLeaderSessionId) {
            return Result.failure(IllegalAccessException("Only the party leader may transfer leadership."))
        }

        val query = targetName.trim()
        val targetMember = findMemberByName(party, query)
            ?: return Result.failure(NoSuchElementException("No party member named '$query' was found."))
        if (targetMember.sessionId == currentLeaderSessionId) {
            return Result.failure(IllegalArgumentException("You are already the party leader."))
        }

        val rebalanced = rebalanceRanks(party.members, targetMember.sessionId)
        val updated = party.copy(leaderSessionId = targetMember.sessionId, members = rebalanced)
        partiesById[updated.id] = updated
        publishPartyState(updated)
        return Result.success(updated)
    }

    override suspend fun setRank(sessionId: String, newRank: PartyRank): Result<Party> {
        val party = getPartyForSession(sessionId)
            ?: return Result.failure(IllegalStateException("You are not in a party."))
        val currentMember = party.findMember(sessionId)
            ?: return Result.failure(IllegalStateException("You are not in a party."))

        if (party.leaderSessionId == sessionId && newRank != PartyRank.FRONT) {
            return Result.failure(
                IllegalStateException("As party leader, you must always remain in the Front rank."),
            )
        }
        if (currentMember.rank == newRank) {
            return Result.success(party)
        }

        val updatedMembers = party.members.map { member ->
            if (member.sessionId == sessionId) member.copy(rank = newRank) else member
        }
        val frontCount = updatedMembers.count { it.rank == PartyRank.FRONT }
        val midCount = updatedMembers.count { it.rank == PartyRank.MID }
        val backCount = updatedMembers.count { it.rank == PartyRank.BACK }

        if (midCount > frontCount) {
            return Result.failure(
                IllegalStateException(
                    "Mid rank ($midCount) cannot have more members than Front rank ($frontCount).",
                ),
            )
        }
        if (backCount > frontCount) {
            return Result.failure(
                IllegalStateException(
                    "Back rank ($backCount) cannot have more members than Front rank ($frontCount).",
                ),
            )
        }

        val updated = party.copy(members = updatedMembers)
        partiesById[updated.id] = updated
        publishPartyState(updated)
        return Result.success(updated)
    }

    override fun getPartyForSession(sessionId: String): Party? {
        val partyId = sessionToPartyId[sessionId] ?: return null
        return partiesById[partyId]
    }

    override fun getPendingInvite(sessionId: String): PartyInvite? {
        val invite = pendingInvitesByInvitee[sessionId] ?: return null
        if (invite.isExpired(clock())) {
            pendingInvitesByInvitee.remove(sessionId)
            return null
        }
        return invite
    }

    override fun getMemberRank(sessionId: String): PartyRank? =
        getPartyForSession(sessionId)?.findMember(sessionId)?.rank

    override fun getPartyMemberSessionIds(sessionId: String): List<String> =
        getPartyForSession(sessionId)?.members?.map { it.sessionId } ?: emptyList()

    override suspend fun publishPartyState(party: Party) {
        val payload = toProto(party)
        val now = clock()
        for (member in party.members) {
            messageBus.publish(
                eventEnvelope {
                    type = EVENT_TYPE_PARTY_STATE
                    this.payload = payload.toByteString()
                    timestampEpochMs = now
                    scope = "$SESSION_SCOPE_PREFIX${member.sessionId}"
                },
            )
        }
    }

    override suspend fun clearSession(sessionId: String) {
        pendingInvitesByInvitee.remove(sessionId)
        if (sessionToPartyId.containsKey(sessionId)) {
            leave(sessionId)
        }
    }

    /**
     * Serializes [party] into a Protobuf [PartyStateEvent] enriched with each online member's
     * current level, class, HP, mana, and room ID.
     */
    private fun toProto(party: Party): PartyStateEvent = partyStateEvent {
        partyId = party.id
        leaderSessionId = party.leaderSessionId
        members += party.members.map { member ->
            val liveChar = characterService.getCharacter(member.sessionId)
            partyMemberProto {
                sessionId = member.sessionId
                name = liveChar?.name ?: member.name
                className = liveChar?.charClass?.name ?: UNKNOWN_CLASS_NAME
                level = liveChar?.level ?: DEFAULT_LEVEL
                currentHp = liveChar?.currentHp ?: ZERO_VITAL
                maxHp = liveChar?.maxHp ?: ZERO_VITAL
                currentMana = liveChar?.currentMana ?: ZERO_VITAL
                maxMana = liveChar?.maxMana ?: ZERO_VITAL
                rank = member.rank.name
                isLeader = member.sessionId == party.leaderSessionId
                roomId = liveChar?.roomId ?: ""
                inCombat = liveChar?.inCombat ?: false
                combatTargetName = liveChar?.combatTargetName ?: ""
                combatTargetInstanceId = liveChar?.combatTargetInstanceId ?: ""
                isPoisoned = (liveChar?.poisonLevel ?: 0) > 0
                isUnconscious = liveChar?.isUnconscious ?: false
                activeBuffNames.addAll(
                    liveChar?.activeSpells
                        ?.filter { it.beneficial }
                        ?.map { it.name }
                        ?: emptyList(),
                )
            }
        }
    }

    private suspend fun publishClearedPartyState(sessionId: String) {
        val emptyPayload = partyStateEvent {
            partyId = ""
            leaderSessionId = ""
        }
        messageBus.publish(
            eventEnvelope {
                type = EVENT_TYPE_PARTY_STATE
                payload = emptyPayload.toByteString()
                timestampEpochMs = clock()
                scope = "$SESSION_SCOPE_PREFIX$sessionId"
            },
        )
    }

    private fun findMemberByName(party: Party, query: String): PartyMember? {
        if (query.isEmpty()) return null
        return party.members.firstOrNull { it.name.equals(query, ignoreCase = true) }
            ?: party.members.firstOrNull { it.name.startsWith(query, ignoreCase = true) }
    }

    /**
     * Guarantees the party formation invariants after leadership changes or departures:
     * 1. The party leader is always [PartyRank.FRONT].
     * 2. Neither [PartyRank.MID] nor [PartyRank.BACK] may exceed [PartyRank.FRONT] count.
     * Any overflowing member is pulled forward into [PartyRank.FRONT] (earliest joined first).
     */
    private fun rebalanceRanks(members: List<PartyMember>, leaderSessionId: String): List<PartyMember> {
        val mutable = members.map { member ->
            if (member.sessionId == leaderSessionId && member.rank != PartyRank.FRONT) {
                member.copy(rank = PartyRank.FRONT)
            } else {
                member
            }
        }.toMutableList()

        while (true) {
            val frontCount = mutable.count { it.rank == PartyRank.FRONT }
            val midCount = mutable.count { it.rank == PartyRank.MID }
            val backCount = mutable.count { it.rank == PartyRank.BACK }
            val overflowRank = when {
                midCount > frontCount -> PartyRank.MID
                backCount > frontCount -> PartyRank.BACK
                else -> null
            } ?: break

            val idx = mutable.withIndex()
                .filter { it.value.rank == overflowRank }
                .minByOrNull { it.value.joinedAtEpochMs }
                ?.index ?: break
            mutable[idx] = mutable[idx].copy(rank = PartyRank.FRONT)
        }

        return mutable
    }

    private fun clearInvitesForParty(partyId: String) {
        pendingInvitesByInvitee.entries.removeIf { it.value.partyId == partyId }
    }

    companion object {
        const val EVENT_TYPE_PARTY_STATE = "party.state"
        const val INVITE_EXPIRATION_MS = 120_000L
        private const val SESSION_SCOPE_PREFIX = "session:"
        private const val PARTY_ID_PREFIX = "party-"
        private const val PARTY_ID_SUFFIX_LENGTH = 8
        private const val UNKNOWN_CLASS_NAME = "Adventurer"
        private const val DEFAULT_LEVEL = 1
        private const val ZERO_VITAL = 0
    }
}
