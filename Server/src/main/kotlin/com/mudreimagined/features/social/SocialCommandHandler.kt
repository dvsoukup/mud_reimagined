package com.mudreimagined.features.social

import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.social.gang.GangRank
import com.mudreimagined.features.social.gang.GangService
import com.mudreimagined.features.social.party.PartyRank
import com.mudreimagined.features.social.party.PartyService
import com.mudreimagined.features.social.who.WhoAndXpRateService

/**
 * Clean command handler for all Wave 3 Social features — Parties (F-029), Gangs (F-031),
 * Chat Filters & Channel Toggles (F-021), and Who / Personal XP Rate (F-030) — keeping
 * [com.mudreimagined.features.commands.CommandService] minimal and decoupled.
 */
class SocialCommandHandler(
    private val partyService: PartyService,
    private val gangService: GangService,
    private val chatService: ChatService,
    private val whoAndXpRateService: WhoAndXpRateService,
    private val terminal: TerminalEmitter,
) {
    /**
     * Handles `party` subcommands: status, `invite`, `accept`, `decline`, `kick`, `leave`,
     * `leader`, `rank <front|mid|back>`, and `say <message>`.
     */
    suspend fun handleParty(player: PlayerCharacter, args: String) {
        val sessionId = player.sessionId
        val tokens = args.trim().split(Regex("\\s+"), limit = MAX_SUBCOMMAND_TOKENS)
        val sub = tokens[0].lowercase()
        val rest = tokens.getOrElse(1) { "" }.trim()

        when (sub) {
            "", "status", "list" -> emitPartyStatus(sessionId)
            "invite", "inv" -> {
                partyService.invite(sessionId, rest)
                    .onSuccess { invite ->
                        terminal.sendLineToSession(
                            sessionId,
                            "You invited ${invite.inviteeName} to join your party.",
                            MudColorRole.COMBAT_GOOD,
                            SYSTEM_CATEGORY,
                        )
                        terminal.sendLineToSession(
                            invite.inviteeSessionId,
                            "${invite.inviterName} has invited you to join their party. Type 'party accept' or 'party decline'.",
                            MudColorRole.SPELL_BENEFICIAL,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "accept", "join" -> {
                partyService.acceptInvite(sessionId)
                    .onSuccess { party ->
                        terminal.sendLineToSession(
                            sessionId,
                            "You joined the party (${party.members.size} members).",
                            MudColorRole.COMBAT_GOOD,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "decline", "reject" -> {
                partyService.declineInvite(sessionId)
                    .onSuccess { invite ->
                        terminal.sendLineToSession(
                            sessionId,
                            "You declined ${invite.inviterName}'s party invitation.",
                            MudColorRole.DEFAULT,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "kick", "remove" -> {
                partyService.kick(sessionId, rest)
                    .onSuccess {
                        terminal.sendLineToSession(
                            sessionId,
                            "Removed '$rest' from the party.",
                            MudColorRole.DEFAULT,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "leave", "quit" -> {
                partyService.leave(sessionId)
                    .onSuccess {
                        terminal.sendLineToSession(sessionId, "You left the party.", MudColorRole.DEFAULT, SYSTEM_CATEGORY)
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "leader", "promote" -> {
                partyService.transferLeader(sessionId, rest)
                    .onSuccess { party ->
                        val newLeader = party.findMember(party.leaderSessionId)?.name ?: rest
                        terminal.sendLineToSession(
                            sessionId,
                            "$newLeader is now the party leader.",
                            MudColorRole.STAT_VALUE,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "rank", "position", "pos" -> {
                val parsedRank = PartyRank.fromInput(rest)
                if (parsedRank == null) {
                    emitError(sessionId, "Invalid party rank '$rest'. Choose: front, mid, or back.")
                    return
                }
                partyService.setRank(sessionId, parsedRank)
                    .onSuccess {
                        terminal.sendLineToSession(
                            sessionId,
                            "Your party formation rank is now ${parsedRank.displayName}.",
                            MudColorRole.STAT_VALUE,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "say", "chat", "tell" -> {
                chatService.sendChat(sessionId, ChatService.CHANNEL_PARTY, "", rest)
            }

            else -> {
                terminal.sendLineToSession(
                    sessionId,
                    "Usage: party [invite <name>|accept|decline|kick <name>|leave|leader <name>|rank <front|mid|back>|say <msg>]",
                    MudColorRole.DEFAULT,
                    SYSTEM_CATEGORY,
                )
            }
        }
    }

    /**
     * Handles direct `ptell <message>` party chat command.
     */
    suspend fun handlePartyChat(player: PlayerCharacter, args: String) {
        if (args.isBlank()) {
            terminal.sendLineToSession(player.sessionId, "Usage: ptell <message>", MudColorRole.DEFAULT, SYSTEM_CATEGORY)
            return
        }
        chatService.sendChat(player.sessionId, ChatService.CHANNEL_PARTY, "", args)
    }

    /**
     * Handles `gang` subcommands: status/roster, `create`, `invite`, `accept`, `decline`,
     * `promote`, `demote`, `leader`, `kick`, `leave`, and `disband`.
     */
    suspend fun handleGang(player: PlayerCharacter, args: String) {
        val sessionId = player.sessionId
        val tokens = args.trim().split(Regex("\\s+"), limit = MAX_SUBCOMMAND_TOKENS)
        val sub = tokens[0].lowercase()
        val rest = tokens.getOrElse(1) { "" }.trim()

        when (sub) {
            "", "status", "roster", "info" -> emitGangRoster(sessionId)
            "create", "found" -> {
                gangService.createGang(sessionId, rest)
                    .onSuccess { gang ->
                        terminal.sendLineToSession(
                            sessionId,
                            "You founded the gang '${gang.name}' as its Leader!",
                            MudColorRole.COMBAT_GOOD,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "invite", "inv" -> {
                gangService.invite(sessionId, rest)
                    .onSuccess { invite ->
                        terminal.sendLineToSession(
                            sessionId,
                            "Invited ${invite.inviteeName} to join '${invite.gangName}'.",
                            MudColorRole.COMBAT_GOOD,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "accept", "join" -> {
                gangService.acceptInvite(sessionId)
                    .onSuccess { gang ->
                        terminal.sendLineToSession(
                            sessionId,
                            "You joined the gang '${gang.name}'!",
                            MudColorRole.COMBAT_GOOD,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "decline", "reject" -> {
                gangService.declineInvite(sessionId)
                    .onSuccess { invite ->
                        terminal.sendLineToSession(
                            sessionId,
                            "You declined the invitation to '${invite.gangName}'.",
                            MudColorRole.DEFAULT,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "promote" -> {
                val promoParts = rest.split(Regex("\\s+"), limit = MAX_SUBCOMMAND_TOKENS)
                val targetName = promoParts[0]
                val explicitRank = promoParts.getOrNull(1)?.let { GangRank.fromInput(it) }
                gangService.promote(sessionId, targetName, explicitRank)
                    .onSuccess {
                        terminal.sendLineToSession(
                            sessionId,
                            "Promoted $targetName within the gang.",
                            MudColorRole.COMBAT_GOOD,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "demote" -> {
                gangService.demote(sessionId, rest)
                    .onSuccess {
                        terminal.sendLineToSession(
                            sessionId,
                            "Demoted $rest within the gang.",
                            MudColorRole.DEFAULT,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "leader", "transfer" -> {
                gangService.transferLeadership(sessionId, rest)
                    .onSuccess {
                        terminal.sendLineToSession(
                            sessionId,
                            "Transferred gang leadership to $rest.",
                            MudColorRole.STAT_VALUE,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "kick", "remove" -> {
                gangService.kick(sessionId, rest)
                    .onSuccess {
                        terminal.sendLineToSession(
                            sessionId,
                            "Removed $rest from the gang.",
                            MudColorRole.DEFAULT,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "leave", "quit" -> {
                gangService.leave(sessionId)
                    .onSuccess {
                        terminal.sendLineToSession(sessionId, "You left your gang.", MudColorRole.DEFAULT, SYSTEM_CATEGORY)
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            "disband" -> {
                gangService.disband(sessionId)
                    .onSuccess { gangName ->
                        terminal.sendLineToSession(
                            sessionId,
                            "Gang '$gangName' has been disbanded.",
                            MudColorRole.COMBAT_HIT,
                            SYSTEM_CATEGORY,
                        )
                    }
                    .onFailure { emitError(sessionId, it.message) }
            }

            else -> {
                terminal.sendLineToSession(
                    sessionId,
                    "Usage: gang [roster|create <name>|invite <name>|accept|decline|promote <name> [rank]|demote <name>|leader <name>|kick <name>|leave|disband]",
                    MudColorRole.DEFAULT,
                    SYSTEM_CATEGORY,
                )
            }
        }
    }

    /** Handles `ignore <name>` command. */
    suspend fun handleIgnore(player: PlayerCharacter, args: String) {
        chatService.ignorePlayer(player.sessionId, args)
            .onSuccess { ignored ->
                terminal.sendLineToSession(
                    player.sessionId,
                    "You are now ignoring $ignored.",
                    MudColorRole.STAT_VALUE,
                    SYSTEM_CATEGORY,
                )
            }
            .onFailure { emitError(player.sessionId, it.message) }
    }

    /** Handles `unignore <name>` command. */
    suspend fun handleUnignore(player: PlayerCharacter, args: String) {
        chatService.unignorePlayer(player.sessionId, args)
            .onSuccess { removed ->
                terminal.sendLineToSession(
                    player.sessionId,
                    "You are no longer ignoring $removed.",
                    MudColorRole.STAT_VALUE,
                    SYSTEM_CATEGORY,
                )
            }
            .onFailure { emitError(player.sessionId, it.message) }
    }

    /** Handles `ignores` command displaying the player's current ignore list. */
    suspend fun handleIgnoresList(player: PlayerCharacter) {
        val ignored = chatService.getIgnoredPlayers(player.sessionId)
        val msg = if (ignored.isEmpty()) {
            "You are not ignoring anyone."
        } else {
            "Ignored players: ${ignored.joinToString(", ")}"
        }
        terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, SYSTEM_CATEGORY)
    }

    /** Handles `toggle <gossip|telepath|auction|broadcast>` channel mute command. */
    suspend fun handleToggle(player: PlayerCharacter, args: String) {
        val channel = args.trim()
        if (channel.isEmpty()) {
            val muted = chatService.getMutedChannels(player.sessionId)
            val status = if (muted.isEmpty()) "All channels enabled." else "Muted channels: ${muted.sorted().joinToString(", ")}"
            terminal.sendLineToSession(
                player.sessionId,
                "$status (Usage: toggle <gossip|telepath|auction|broadcast>)",
                MudColorRole.STAT_VALUE,
                SYSTEM_CATEGORY,
            )
            return
        }
        chatService.toggleChannel(player.sessionId, channel)
            .onSuccess { enabled ->
                val stateLabel = if (enabled) "ON" else "OFF (muted)"
                terminal.sendLineToSession(
                    player.sessionId,
                    "Channel '${channel.lowercase()}' is now $stateLabel.",
                    MudColorRole.STAT_VALUE,
                    SYSTEM_CATEGORY,
                )
            }
            .onFailure { emitError(player.sessionId, it.message) }
    }

    /**
     * Handles `who` (`who`, `who realm`, `who map`, `who local`) online directory queries (F-030).
     */
    suspend fun handleWho(player: PlayerCharacter, args: String) {
        val scopeArg = args.trim().lowercase()
        val isMapLocal = scopeArg == "map" || scopeArg == "local"
        val entries = if (isMapLocal) {
            whoAndXpRateService.getMapWhoList(player.sessionId)
        } else {
            whoAndXpRateService.getRealmWhoList()
        }
        val heading = if (isMapLocal) {
            "=== Adventurers on Current Map (${entries.size}) ==="
        } else {
            "=== Adventurers in the Realm (${entries.size}) ==="
        }
        terminal.sendLineToSession(player.sessionId, heading, MudColorRole.ROOM_NAME, SYSTEM_CATEGORY)
        for (entry in entries) {
            val gangTag = entry.gangName?.let { " <$it>" } ?: ""
            terminal.sendLineToSession(
                player.sessionId,
                "  ${entry.name}$gangTag — Lv ${entry.level} ${entry.raceName} ${entry.className} (${entry.title}) [${entry.roomName}]",
                MudColorRole.ALSO_HERE_PLAYER,
                SYSTEM_CATEGORY,
            )
        }
    }

    /**
     * Handles `xprate` command showing the requesting player's private XP-per-hour statistics (F-030).
     */
    suspend fun handleXpRate(player: PlayerCharacter) {
        whoAndXpRateService.getPersonalXpPerHour(player.sessionId)
            .onSuccess { report ->
                terminal.sendLineToSession(
                    player.sessionId,
                    "Personal XP Rate: ${report.xpPerHour} XP/hr (${report.totalXpGained} XP gained over ${report.sessionDurationSeconds}s)",
                    MudColorRole.STAT_VALUE,
                    SYSTEM_CATEGORY,
                )
            }
            .onFailure { emitError(player.sessionId, it.message) }
    }

    private suspend fun emitPartyStatus(sessionId: String) {
        val party = partyService.getPartyForSession(sessionId)
        if (party == null) {
            terminal.sendLineToSession(sessionId, "You are not currently in a party.", MudColorRole.DEFAULT, SYSTEM_CATEGORY)
            return
        }
        terminal.sendLineToSession(
            sessionId,
            "=== Party (${party.members.size}/${com.mudreimagined.features.social.party.Party.MAX_PARTY_SIZE}) ===",
            MudColorRole.ROOM_NAME,
            SYSTEM_CATEGORY,
        )
        for (member in party.members) {
            val leaderTag = if (member.sessionId == party.leaderSessionId) " [Leader]" else ""
            terminal.sendLineToSession(
                sessionId,
                "  ${member.name}$leaderTag — Rank: ${member.rank.displayName}",
                MudColorRole.STAT_VALUE,
                SYSTEM_CATEGORY,
            )
        }
    }

    private suspend fun emitGangRoster(sessionId: String) {
        val gang = gangService.getGangForSession(sessionId)
        if (gang == null) {
            terminal.sendLineToSession(sessionId, "You are not a member of any gang.", MudColorRole.DEFAULT, SYSTEM_CATEGORY)
            return
        }
        terminal.sendLineToSession(
            sessionId,
            "=== Gang: ${gang.name} (${gang.members.size} members) ===",
            MudColorRole.ROOM_NAME,
            SYSTEM_CATEGORY,
        )
        for (member in gang.sortedRoster()) {
            terminal.sendLineToSession(
                sessionId,
                "  [${member.rank.displayName}] ${member.playerName}",
                MudColorRole.STAT_VALUE,
                SYSTEM_CATEGORY,
            )
        }
    }

    private suspend fun emitError(sessionId: String, message: String?) {
        terminal.sendLineToSession(
            sessionId,
            message ?: "Unable to complete social command.",
            MudColorRole.COMBAT_HIT,
            SYSTEM_CATEGORY,
        )
    }

    companion object {
        private const val MAX_SUBCOMMAND_TOKENS = 2
        private const val SYSTEM_CATEGORY = "system"
    }
}
