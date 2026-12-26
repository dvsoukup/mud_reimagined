package com.mudreimagined.features.social.gang

import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PlayerCharacter
import java.util.concurrent.ConcurrentHashMap

/**
 * Domain service managing player gangs, rank hierarchy permissions, role caps
 * (1 Leader, up to 2 Captains, up to 4 Sergeants, unlimited Members), and online
 * member resolution for scoped `gangpath` chat (F-031).
 */
interface GangService {
    /**
     * Founds a new gang with [gangName], making the caller's character the [GangRank.LEADER].
     *
     * @param sessionId Session ID of the founding player.
     * @param gangName Desired gang name.
     * @return [Result.success] with the created [Gang], or [Result.failure] on validation error.
     */
    fun createGang(sessionId: String, gangName: String): Result<Gang>

    /**
     * Invites an online player matching [targetName] to join the caller's gang.
     * Requires [GangRank.SERGEANT] or higher.
     *
     * @param inviterSessionId Session ID of the inviting gang officer.
     * @param targetName Character name of the player to invite.
     * @return [Result.success] with the created [GangInvite], or [Result.failure] on error.
     */
    fun invite(inviterSessionId: String, targetName: String): Result<GangInvite>

    /**
     * Accepts the pending gang invitation for [inviteeSessionId], adding them as [GangRank.MEMBER].
     */
    fun acceptInvite(inviteeSessionId: String): Result<Gang>

    /**
     * Declines the pending gang invitation for [inviteeSessionId].
     */
    fun declineInvite(inviteeSessionId: String): Result<GangInvite>

    /**
     * Promotes a gang member matching [targetName] to [desiredRank] (or the next rank up if omitted),
     * enforcing rank permission hierarchy and strict caps (1 Leader, 2 Captains, 4 Sergeants).
     *
     * @param actorSessionId Session ID of the officer performing the promotion.
     * @param targetName Character name of the member to promote.
     * @param desiredRank Optional explicit target rank; defaults to one rank above target's current rank.
     * @return [Result.success] with the updated [Gang], or [Result.failure] on permission or cap violation.
     */
    fun promote(actorSessionId: String, targetName: String, desiredRank: GangRank? = null): Result<Gang>

    /**
     * Demotes a gang member matching [targetName] by one rank (or to [GangRank.MEMBER] if [GangRank.SERGEANT]
     * slots are full when demoting a Captain), enforcing strict rank permission hierarchy.
     *
     * @param actorSessionId Session ID of the officer performing the demotion.
     * @param targetName Character name of the member to demote.
     * @return [Result.success] with the updated [Gang], or [Result.failure] on permission/validation error.
     */
    fun demote(actorSessionId: String, targetName: String): Result<Gang>

    /**
     * Transfers [GangRank.LEADER] status from the current leader to [targetName],
     * stepping the previous leader down to the highest available officer/member slot.
     *
     * @param leaderSessionId Session ID of the current gang leader.
     * @param targetName Character name of the successor.
     * @return [Result.success] with the updated [Gang], or [Result.failure] on permission/validation error.
     */
    fun transferLeadership(leaderSessionId: String, targetName: String): Result<Gang>

    /**
     * Removes a lower-ranking member matching [targetName] from the gang.
     */
    fun kick(actorSessionId: String, targetName: String): Result<Gang>

    /**
     * Removes [sessionId]'s character from their gang. If the leader leaves and other members remain,
     * leadership passes to the highest-ranking (then earliest-joined) remaining member; if the last
     * member leaves, the gang is disbanded.
     */
    fun leave(sessionId: String): Result<Unit>

    /**
     * Permanently disbands the gang. Only the [GangRank.LEADER] may disband.
     *
     * @param leaderSessionId Session ID of the gang leader.
     * @return [Result.success] with the disbanded gang's name, or [Result.failure] on error.
     */
    fun disband(leaderSessionId: String): Result<String>

    /** Returns the [Gang] that [sessionId]'s character belongs to, or `null`. */
    fun getGangForSession(sessionId: String): Gang?

    /** Returns the sorted gang roster for [sessionId]'s gang, or an empty list if not in a gang. */
    fun getGangRoster(sessionId: String): List<GangMember>

    /** Returns the gang name for [sessionId]'s character, or `null` if unaffiliated. */
    fun getGangNameForSession(sessionId: String): String?

    /**
     * Returns the session IDs of all currently online members in [sessionId]'s gang,
     * used to strictly scope `gangpath` chat delivery.
     */
    fun getOnlineGangMemberSessionIds(sessionId: String): List<String>

    /** Returns the pending [GangInvite] for [sessionId], or `null` if none exists. */
    fun getPendingInvite(sessionId: String): GangInvite?
}

/**
 * Default implementation of [GangService] backed by an injected [GangRepository].
 *
 * @param gangRepository Persistence repository for gang records and rosters.
 * @param characterService Service resolving online characters and sessions.
 * @param clock Injectable epoch-millisecond clock for deterministic testing.
 */
class DefaultGangService(
    private val gangRepository: GangRepository,
    private val characterService: CharacterService,
    private val clock: () -> Long = System::currentTimeMillis,
) : GangService {

    private val pendingInvitesByPlayerKey = ConcurrentHashMap<String, GangInvite>()

    override fun createGang(sessionId: String, gangName: String): Result<Gang> {
        val founder = characterService.getCharacter(sessionId)
            ?: return Result.failure(IllegalStateException("You must have an active character to create a gang."))
        val cleanName = gangName.trim()
        if (cleanName.length < MIN_GANG_NAME_LENGTH || cleanName.length > MAX_GANG_NAME_LENGTH) {
            return Result.failure(
                IllegalArgumentException(
                    "Gang name must be between $MIN_GANG_NAME_LENGTH and $MAX_GANG_NAME_LENGTH characters.",
                ),
            )
        }

        val founderKey = playerKeyFor(founder)
        if (gangRepository.findGangByMember(founderKey) != null) {
            return Result.failure(IllegalStateException("You are already a member of a gang."))
        }
        if (gangRepository.findGangByName(cleanName) != null) {
            return Result.failure(IllegalStateException("A gang named '$cleanName' already exists."))
        }

        val gang = gangRepository.createGang(
            name = cleanName,
            leaderPlayerKey = founderKey,
            leaderName = founder.name,
            createdAtEpochMs = clock(),
        )
        return Result.success(gang)
    }

    override fun invite(inviterSessionId: String, targetName: String): Result<GangInvite> {
        val inviter = characterService.getCharacter(inviterSessionId)
            ?: return Result.failure(IllegalStateException("You must have an active character."))
        val inviterKey = playerKeyFor(inviter)
        val gang = gangRepository.findGangByMember(inviterKey)
            ?: return Result.failure(IllegalStateException("You are not a member of any gang."))
        val inviterMember = gang.findMember(inviterKey)
            ?: return Result.failure(IllegalStateException("You are not a member of any gang."))

        if (!inviterMember.rank.canInvite()) {
            return Result.failure(
                IllegalAccessException("Only Sergeants, Captains, or the Leader may invite players to the gang."),
            )
        }

        val query = targetName.trim()
        val target = characterService.findByName(query)
            ?: return Result.failure(NoSuchElementException("No adventurer named '$query' is currently online."))
        val targetKey = playerKeyFor(target)
        if (targetKey == inviterKey) {
            return Result.failure(IllegalArgumentException("You cannot invite yourself to your own gang."))
        }
        if (gangRepository.findGangByMember(targetKey) != null) {
            return Result.failure(IllegalStateException("${target.name} is already in a gang."))
        }

        val invite = GangInvite(
            gangId = gang.id,
            gangName = gang.name,
            inviterPlayerKey = inviterKey,
            inviterName = inviter.name,
            inviteePlayerKey = targetKey,
            inviteeName = target.name,
            createdAtEpochMs = clock(),
        )
        pendingInvitesByPlayerKey[targetKey] = invite
        return Result.success(invite)
    }

    override fun acceptInvite(inviteeSessionId: String): Result<Gang> {
        val invitee = characterService.getCharacter(inviteeSessionId)
            ?: return Result.failure(IllegalStateException("You must have an active character."))
        val inviteeKey = playerKeyFor(invitee)
        val invite = pendingInvitesByPlayerKey[inviteeKey]
            ?: return Result.failure(NoSuchElementException("You do not have a pending gang invitation."))

        if (gangRepository.findGangByMember(inviteeKey) != null) {
            pendingInvitesByPlayerKey.remove(inviteeKey)
            return Result.failure(IllegalStateException("You are already in a gang."))
        }

        val gang = gangRepository.findGangById(invite.gangId)
        if (gang == null) {
            pendingInvitesByPlayerKey.remove(inviteeKey)
            return Result.failure(IllegalStateException("The gang '${invite.gangName}' no longer exists."))
        }

        val newMember = GangMember(
            gangId = gang.id,
            playerKey = inviteeKey,
            playerName = invitee.name,
            rank = GangRank.MEMBER,
            joinedAtEpochMs = clock(),
            invitedByPlayerKey = invite.inviterPlayerKey,
        )
        val updated = gangRepository.addMember(gang.id, newMember)
            ?: return Result.failure(IllegalStateException("Failed to join gang '${gang.name}'."))
        pendingInvitesByPlayerKey.remove(inviteeKey)
        return Result.success(updated)
    }

    override fun declineInvite(inviteeSessionId: String): Result<GangInvite> {
        val invitee = characterService.getCharacter(inviteeSessionId)
            ?: return Result.failure(IllegalStateException("You must have an active character."))
        val removed = pendingInvitesByPlayerKey.remove(playerKeyFor(invitee))
            ?: return Result.failure(NoSuchElementException("You do not have a pending gang invitation."))
        return Result.success(removed)
    }

    override fun promote(actorSessionId: String, targetName: String, desiredRank: GangRank?): Result<Gang> {
        val (gang, actorMember) = requireGangMembership(actorSessionId).getOrElse { return Result.failure(it) }
        val targetMember = findMemberByName(gang, targetName)
            ?: return Result.failure(NoSuchElementException("No gang member named '${targetName.trim()}' was found."))

        if (targetMember.playerKey == actorMember.playerKey) {
            return Result.failure(IllegalArgumentException("You cannot promote yourself."))
        }

        val nextRank = desiredRank ?: targetMember.rank.nextHigherRank()
            ?: return Result.failure(IllegalStateException("${targetMember.playerName} already holds the highest rank."))

        if (nextRank.hierarchyLevel <= targetMember.rank.hierarchyLevel) {
            return Result.failure(
                IllegalArgumentException(
                    "${targetMember.playerName} is already ${targetMember.rank.displayName}; cannot promote to ${nextRank.displayName}.",
                ),
            )
        }

        if (nextRank == GangRank.LEADER) {
            return Result.failure(
                IllegalStateException(
                    "A gang may only have ${GangRank.MAX_LEADERS} Leader. Use 'gang leader <player>' to transfer leadership.",
                ),
            )
        }

        if (!actorMember.rank.canPromoteTo(nextRank)) {
            return Result.failure(
                IllegalAccessException(
                    "Your rank (${actorMember.rank.displayName}) cannot promote members to ${nextRank.displayName}.",
                ),
            )
        }

        if (gang.isRankAtCap(nextRank)) {
            val cap = nextRank.maxPerGang
            return Result.failure(
                IllegalStateException(
                    "Cannot promote ${targetMember.playerName}: gang already has the maximum of $cap ${nextRank.displayName}(s).",
                ),
            )
        }

        val updated = gangRepository.updateMemberRank(gang.id, targetMember.playerKey, nextRank)
            ?: return Result.failure(IllegalStateException("Failed to update rank."))
        return Result.success(updated)
    }

    override fun demote(actorSessionId: String, targetName: String): Result<Gang> {
        val (gang, actorMember) = requireGangMembership(actorSessionId).getOrElse { return Result.failure(it) }
        val targetMember = findMemberByName(gang, targetName)
            ?: return Result.failure(NoSuchElementException("No gang member named '${targetName.trim()}' was found."))

        if (targetMember.playerKey == actorMember.playerKey) {
            return Result.failure(IllegalArgumentException("You cannot demote yourself."))
        }
        if (!actorMember.rank.canDemote(targetMember.rank)) {
            return Result.failure(
                IllegalAccessException(
                    "Your rank (${actorMember.rank.displayName}) cannot demote ${targetMember.playerName} (${targetMember.rank.displayName}).",
                ),
            )
        }

        val naturalLower = targetMember.rank.nextLowerRank()
            ?: return Result.failure(IllegalStateException("${targetMember.playerName} is already at the lowest rank."))
        // If demoting a Captain to Sergeant when all Sergeant slots are filled, step down to Member.
        val resolvedRank = if (naturalLower == GangRank.SERGEANT && gang.isRankAtCap(GangRank.SERGEANT)) {
            GangRank.MEMBER
        } else {
            naturalLower
        }

        val updated = gangRepository.updateMemberRank(gang.id, targetMember.playerKey, resolvedRank)
            ?: return Result.failure(IllegalStateException("Failed to update rank."))
        return Result.success(updated)
    }

    override fun transferLeadership(leaderSessionId: String, targetName: String): Result<Gang> {
        val (gang, actorMember) = requireGangMembership(leaderSessionId).getOrElse { return Result.failure(it) }
        if (actorMember.rank != GangRank.LEADER) {
            return Result.failure(IllegalAccessException("Only the Gang Leader may transfer leadership."))
        }

        val targetMember = findMemberByName(gang, targetName)
            ?: return Result.failure(NoSuchElementException("No gang member named '${targetName.trim()}' was found."))
        if (targetMember.playerKey == actorMember.playerKey) {
            return Result.failure(IllegalArgumentException("You are already the Gang Leader."))
        }

        // Determine the highest available non-leader slot for the outgoing leader.
        val outgoingRank = when {
            !gang.isRankAtCap(GangRank.CAPTAIN) || targetMember.rank == GangRank.CAPTAIN -> GangRank.CAPTAIN
            !gang.isRankAtCap(GangRank.SERGEANT) || targetMember.rank == GangRank.SERGEANT -> GangRank.SERGEANT
            else -> GangRank.MEMBER
        }

        gangRepository.updateMemberRank(gang.id, actorMember.playerKey, outgoingRank)
        gangRepository.updateMemberRank(gang.id, targetMember.playerKey, GangRank.LEADER)
        val updated = gangRepository.updateLeader(gang.id, targetMember.playerKey)
            ?: return Result.failure(IllegalStateException("Failed to transfer gang leadership."))
        return Result.success(updated)
    }

    override fun kick(actorSessionId: String, targetName: String): Result<Gang> {
        val (gang, actorMember) = requireGangMembership(actorSessionId).getOrElse { return Result.failure(it) }
        val targetMember = findMemberByName(gang, targetName)
            ?: return Result.failure(NoSuchElementException("No gang member named '${targetName.trim()}' was found."))

        if (targetMember.playerKey == actorMember.playerKey) {
            return Result.failure(IllegalArgumentException("You cannot kick yourself; use 'gang leave' instead."))
        }
        if (!actorMember.rank.canKick(targetMember.rank)) {
            return Result.failure(
                IllegalAccessException(
                    "Your rank (${actorMember.rank.displayName}) cannot kick ${targetMember.playerName} (${targetMember.rank.displayName}).",
                ),
            )
        }

        val updated = gangRepository.removeMember(gang.id, targetMember.playerKey)
            ?: return Result.failure(IllegalStateException("Failed to remove member from gang."))
        return Result.success(updated)
    }

    override fun leave(sessionId: String): Result<Unit> {
        val (gang, member) = requireGangMembership(sessionId).getOrElse { return Result.failure(it) }
        val remaining = gang.members.filterNot { it.playerKey == member.playerKey }
        if (remaining.isEmpty()) {
            gangRepository.deleteGang(gang.id)
            clearInvitesForGang(gang.id)
            return Result.success(Unit)
        }

        gangRepository.removeMember(gang.id, member.playerKey)
        if (member.rank == GangRank.LEADER) {
            val successor = remaining.sortedWith(
                compareByDescending<GangMember> { it.rank.hierarchyLevel }
                    .thenBy { it.joinedAtEpochMs },
            ).first()
            gangRepository.updateMemberRank(gang.id, successor.playerKey, GangRank.LEADER)
            gangRepository.updateLeader(gang.id, successor.playerKey)
        }
        return Result.success(Unit)
    }

    override fun disband(leaderSessionId: String): Result<String> {
        val (gang, member) = requireGangMembership(leaderSessionId).getOrElse { return Result.failure(it) }
        if (member.rank != GangRank.LEADER) {
            return Result.failure(IllegalAccessException("Only the Gang Leader may disband the gang."))
        }
        gangRepository.deleteGang(gang.id)
        clearInvitesForGang(gang.id)
        return Result.success(gang.name)
    }

    override fun getGangForSession(sessionId: String): Gang? {
        val player = characterService.getCharacter(sessionId) ?: return null
        return gangRepository.findGangByMember(playerKeyFor(player))
    }

    override fun getGangRoster(sessionId: String): List<GangMember> =
        getGangForSession(sessionId)?.sortedRoster() ?: emptyList()

    override fun getGangNameForSession(sessionId: String): String? =
        getGangForSession(sessionId)?.name

    override fun getOnlineGangMemberSessionIds(sessionId: String): List<String> {
        val gang = getGangForSession(sessionId) ?: return emptyList()
        val memberKeys = gang.members.map { it.playerKey }.toSet()
        return characterService.allCharacters()
            .filter { playerKeyFor(it) in memberKeys }
            .map { it.sessionId }
    }

    override fun getPendingInvite(sessionId: String): GangInvite? {
        val player = characterService.getCharacter(sessionId) ?: return null
        return pendingInvitesByPlayerKey[playerKeyFor(player)]
    }

    private fun requireGangMembership(sessionId: String): Result<Pair<Gang, GangMember>> {
        val player = characterService.getCharacter(sessionId)
            ?: return Result.failure(IllegalStateException("You must have an active character."))
        val key = playerKeyFor(player)
        val gang = gangRepository.findGangByMember(key)
            ?: return Result.failure(IllegalStateException("You are not a member of any gang."))
        val member = gang.findMember(key)
            ?: return Result.failure(IllegalStateException("You are not a member of any gang."))
        return Result.success(gang to member)
    }

    private fun findMemberByName(gang: Gang, rawName: String): GangMember? {
        val query = rawName.trim()
        if (query.isEmpty()) return null
        return gang.members.firstOrNull { it.playerName.equals(query, ignoreCase = true) }
            ?: gang.members.firstOrNull { it.playerName.startsWith(query, ignoreCase = true) }
    }

    private fun playerKeyFor(player: PlayerCharacter): String =
        player.persistedPlayerId?.toString() ?: player.sessionId

    private fun clearInvitesForGang(gangId: Int) {
        pendingInvitesByPlayerKey.entries.removeIf { it.value.gangId == gangId }
    }

    companion object {
        const val MIN_GANG_NAME_LENGTH = 3
        const val MAX_GANG_NAME_LENGTH = 32
    }
}
