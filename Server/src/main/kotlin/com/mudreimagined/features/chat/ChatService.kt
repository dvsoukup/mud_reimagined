package com.mudreimagined.features.chat

import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.realm.RealmRulesetService
import com.mudreimagined.features.social.gang.GangService
import com.mudreimagined.features.social.party.PartyService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.chatMessageEvent
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus
import java.util.concurrent.ConcurrentHashMap

/**
 * Global and direct chat channels that individual players may mute or unmute via `toggle <channel>`.
 *
 * @property key Canonical lowercase channel identifier.
 */
enum class ToggleableChatChannel(val key: String) {
    GOSSIP("gossip"),
    TELEPATH("telepath"),
    AUCTION("auction"),
    BROADCAST("broadcast");

    companion object {
        /**
         * Resolves a player-entered channel name or alias to a [ToggleableChatChannel], or `null`.
         */
        fun fromInput(raw: String): ToggleableChatChannel? = when (raw.trim().lowercase()) {
            "gossip", "gos" -> GOSSIP
            "telepath", "tell", "whisper", "tp" -> TELEPATH
            "auction", "auc" -> AUCTION
            "broadcast", "br" -> BROADCAST
            else -> null
        }
    }
}

/**
 * Domain service handling all player communication channels (`say`, `yell`, `party`, `gangpath`,
 * `gossip`, `auction`, `broadcast`, `telepath`), per-session ignore lists, and per-session
 * channel mute toggles (F-021).
 *
 * @param characterService Service resolving online characters.
 * @param worldRepository Repository supplying room exits for adjacent-room `yell` echoes.
 * @param messageBus Abstract pub/sub bus used for publishing `chat.message` frames.
 * @param terminal Emitter for system notices sent back to the sender.
 * @param partyService Optional [PartyService] scoping `party` chat strictly to current party members.
 * @param gangService Optional [GangService] scoping `gangpath` chat strictly to online gang members.
 */
class ChatService(
    private val characterService: CharacterService,
    private val worldRepository: WorldRepository,
    private val messageBus: MessageBus,
    private val terminal: TerminalEmitter,
    private val partyService: PartyService? = null,
    private val gangService: GangService? = null,
    private val realmRulesetService: RealmRulesetService? = null,
) {
    // sessionId -> set of lowercased ignored player names
    private val ignoredPlayersBySession = ConcurrentHashMap<String, MutableSet<String>>()

    // sessionId -> set of muted ToggleableChatChannel keys
    private val mutedChannelsBySession = ConcurrentHashMap<String, MutableSet<String>>()

    /**
     * Routes and delivers a chat message on [rawChannel] from [sessionId], applying channel scoping,
     * recipient mute toggles, and recipient ignore-list filters prior to delivery.
     */
    suspend fun sendChat(
        sessionId: String,
        rawChannel: String,
        targetName: String,
        rawMessage: String,
    ) {
        val rawTrimmed = rawMessage.trim()
        if (rawTrimmed.isEmpty()) return
        val sender = characterService.getOrCreateCharacter(sessionId)
        val msg = realmRulesetService?.filterChatMessage(sender.realmId, rawTrimmed) ?: rawTrimmed
        val channel = rawChannel.trim().lowercase()
        val now = System.currentTimeMillis()

        when (channel) {
            CHANNEL_SAY -> {
                publishChat("$ROOM_SCOPE_PREFIX${sender.roomId}", CHANNEL_SAY, sender.name, "", msg, now)
            }

            CHANNEL_YELL -> {
                publishChat("$ROOM_SCOPE_PREFIX${sender.roomId}", CHANNEL_YELL, sender.name, "", msg, now)
                // MajorMUD: adjacent rooms hear "Someone yells <msg>"
                val room = worldRepository.getRoom(sender.roomId)
                if (room != null) {
                    val adjRoomIds = room.exits.values.map { it.targetRoomId }.distinct()
                    for (adjId in adjRoomIds) {
                        if (adjId != sender.roomId) {
                            publishChat("$ROOM_SCOPE_PREFIX$adjId", CHANNEL_YELL, ANONYMOUS_YELL_SENDER, "", msg, now)
                        }
                    }
                }
            }

            CHANNEL_PARTY, ALIAS_PARTY_SHORT, ALIAS_PARTY_TELL -> {
                val memberSessionIds = partyService?.getPartyMemberSessionIds(sessionId).orEmpty()
                if (memberSessionIds.isEmpty()) {
                    terminal.sendLineToSession(
                        sessionId,
                        "You are not currently in a party.",
                        MudColorRole.DEFAULT,
                        SYSTEM_CATEGORY,
                    )
                    return
                }
                deliverToSessions(
                    recipientSessionIds = memberSessionIds,
                    channel = CHANNEL_PARTY,
                    senderSessionId = sender.sessionId,
                    senderName = sender.name,
                    message = msg,
                    timestampMs = now,
                )
            }

            CHANNEL_GANGPATH -> {
                val memberSessionIds = gangService?.getOnlineGangMemberSessionIds(sessionId).orEmpty()
                if (memberSessionIds.isEmpty()) {
                    terminal.sendLineToSession(
                        sessionId,
                        "You are not a member of any gang.",
                        MudColorRole.DEFAULT,
                        SYSTEM_CATEGORY,
                    )
                    return
                }
                deliverToSessions(
                    recipientSessionIds = memberSessionIds,
                    channel = CHANNEL_GANGPATH,
                    senderSessionId = sender.sessionId,
                    senderName = sender.name,
                    message = msg,
                    timestampMs = now,
                )
            }

            CHANNEL_GOSSIP -> {
                deliverGlobalChannel(
                    channel = ToggleableChatChannel.GOSSIP,
                    senderSessionId = sender.sessionId,
                    senderName = sender.name,
                    message = msg,
                    timestampMs = now,
                )
            }

            CHANNEL_AUCTION -> {
                deliverGlobalChannel(
                    channel = ToggleableChatChannel.AUCTION,
                    senderSessionId = sender.sessionId,
                    senderName = sender.name,
                    message = msg,
                    timestampMs = now,
                )
            }

            CHANNEL_BROADCAST -> {
                deliverGlobalChannel(
                    channel = ToggleableChatChannel.BROADCAST,
                    senderSessionId = sender.sessionId,
                    senderName = sender.name,
                    message = msg,
                    timestampMs = now,
                )
            }

            CHANNEL_TELEPATH -> {
                val target = characterService.findByName(targetName)
                if (target == null) {
                    terminal.sendLineToSession(
                        sessionId,
                        "No adventurer named '$targetName' is currently in the realm.",
                        MudColorRole.DEFAULT,
                        SYSTEM_CATEGORY,
                    )
                    return
                }
                if (!isChannelEnabled(target.sessionId, ToggleableChatChannel.TELEPATH.key)) {
                    terminal.sendLineToSession(
                        sessionId,
                        "${target.name} has telepaths turned off.",
                        MudColorRole.DEFAULT,
                        SYSTEM_CATEGORY,
                    )
                    return
                }
                if (isIgnoring(target.sessionId, sender.name)) {
                    terminal.sendLineToSession(
                        sessionId,
                        "${target.name} is currently ignoring you.",
                        MudColorRole.DEFAULT,
                        SYSTEM_CATEGORY,
                    )
                    return
                }
                publishChat(
                    "$SESSION_SCOPE_PREFIX${target.sessionId}",
                    CHANNEL_TELEPATH,
                    sender.name,
                    target.name,
                    msg,
                    now,
                )
                publishChat(
                    "$SESSION_SCOPE_PREFIX${sender.sessionId}",
                    CHANNEL_TELEPATH_SENT,
                    sender.name,
                    target.name,
                    msg,
                    now,
                )
            }

            else -> {
                deliverGlobalChannel(
                    channel = ToggleableChatChannel.GOSSIP,
                    senderSessionId = sender.sessionId,
                    senderName = sender.name,
                    message = msg,
                    timestampMs = now,
                )
            }
        }
    }

    /**
     * Adds [targetName] to [sessionId]'s ignore list so messages from that player are filtered out.
     *
     * @return [Result.success] with the normalized player name, or [Result.failure] on invalid input.
     */
    fun ignorePlayer(sessionId: String, targetName: String): Result<String> {
        val clean = targetName.trim()
        if (clean.isEmpty()) {
            return Result.failure(IllegalArgumentException("Ignore whom? Usage: ignore <player>"))
        }
        val self = characterService.getCharacter(sessionId)
        if (self != null && self.name.equals(clean, ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("You cannot ignore yourself."))
        }
        val normalized = clean.lowercase()
        val set = ignoredPlayersBySession.computeIfAbsent(sessionId) { ConcurrentHashMap.newKeySet() }
        set.add(normalized)
        return Result.success(clean)
    }

    /**
     * Removes [targetName] from [sessionId]'s ignore list.
     *
     * @return [Result.success] with the removed name, or [Result.failure] if not currently ignored.
     */
    fun unignorePlayer(sessionId: String, targetName: String): Result<String> {
        val clean = targetName.trim()
        if (clean.isEmpty()) {
            return Result.failure(IllegalArgumentException("Unignore whom? Usage: unignore <player>"))
        }
        val normalized = clean.lowercase()
        val removed = ignoredPlayersBySession[sessionId]?.remove(normalized) == true
        if (!removed) {
            return Result.failure(NoSuchElementException("You are not ignoring '$clean'."))
        }
        return Result.success(clean)
    }

    /**
     * Returns the sorted list of player names ignored by [sessionId].
     */
    fun getIgnoredPlayers(sessionId: String): List<String> =
        ignoredPlayersBySession[sessionId]?.sorted() ?: emptyList()

    /**
     * Returns `true` if [recipientSessionId] is currently ignoring [senderName].
     */
    fun isIgnoring(recipientSessionId: String, senderName: String): Boolean =
        ignoredPlayersBySession[recipientSessionId]?.contains(senderName.trim().lowercase()) == true

    /**
     * Toggles a [ToggleableChatChannel] (`gossip`, `telepath`, `auction`, `broadcast`) for [sessionId].
     *
     * @return [Result.success] with the new enabled state (`true` = ON, `false` = MUTED),
     *         or [Result.failure] if [channelName] is not toggleable.
     */
    fun toggleChannel(sessionId: String, channelName: String): Result<Boolean> {
        val channel = ToggleableChatChannel.fromInput(channelName)
            ?: return Result.failure(
                IllegalArgumentException(
                    "Unknown toggleable channel '$channelName'. Valid channels: gossip, telepath, auction, broadcast.",
                ),
            )
        val muted = mutedChannelsBySession.computeIfAbsent(sessionId) { ConcurrentHashMap.newKeySet() }
        val nowEnabled = if (muted.contains(channel.key)) {
            muted.remove(channel.key)
            true
        } else {
            muted.add(channel.key)
            false
        }
        return Result.success(nowEnabled)
    }

    /**
     * Explicitly enables or mutes [channelName] for [sessionId].
     */
    fun setChannelEnabled(sessionId: String, channelName: String, enabled: Boolean): Result<Boolean> {
        val channel = ToggleableChatChannel.fromInput(channelName)
            ?: return Result.failure(
                IllegalArgumentException(
                    "Unknown toggleable channel '$channelName'. Valid channels: gossip, telepath, auction, broadcast.",
                ),
            )
        val muted = mutedChannelsBySession.computeIfAbsent(sessionId) { ConcurrentHashMap.newKeySet() }
        if (enabled) muted.remove(channel.key) else muted.add(channel.key)
        return Result.success(enabled)
    }

    /**
     * Returns `true` if [channelName] is currently enabled (not muted) for [sessionId].
     */
    fun isChannelEnabled(sessionId: String, channelName: String): Boolean {
        val key = ToggleableChatChannel.fromInput(channelName)?.key ?: channelName.trim().lowercase()
        return mutedChannelsBySession[sessionId]?.contains(key) != true
    }

    /**
     * Returns the set of muted channel keys for [sessionId].
     */
    fun getMutedChannels(sessionId: String): Set<String> =
        mutedChannelsBySession[sessionId]?.toSet() ?: emptySet()

    /**
     * Clears transient ignore and channel-toggle caches when [sessionId] disconnects.
     */
    fun clearSession(sessionId: String) {
        ignoredPlayersBySession.remove(sessionId)
        mutedChannelsBySession.remove(sessionId)
    }

    private suspend fun deliverGlobalChannel(
        channel: ToggleableChatChannel,
        senderSessionId: String,
        senderName: String,
        message: String,
        timestampMs: Long,
    ) {
        val senderRealmId = characterService.getCharacter(senderSessionId)?.realmId
        val recipients = if (senderRealmId != null) {
            characterService.charactersInRealm(senderRealmId)
        } else {
            characterService.allCharacters()
        }
        for (recipient in recipients) {
            val recipientId = recipient.sessionId
            if (!isChannelEnabled(recipientId, channel.key)) continue
            if (recipientId != senderSessionId && isIgnoring(recipientId, senderName)) continue
            publishChat(
                scope = "$SESSION_SCOPE_PREFIX$recipientId",
                channel = channel.key,
                senderName = senderName,
                targetName = "",
                message = message,
                timestampMs = timestampMs,
            )
        }
    }

    private suspend fun deliverToSessions(
        recipientSessionIds: List<String>,
        channel: String,
        senderSessionId: String,
        senderName: String,
        message: String,
        timestampMs: Long,
    ) {
        for (recipientId in recipientSessionIds.distinct()) {
            if (recipientId != senderSessionId && isIgnoring(recipientId, senderName)) continue
            publishChat(
                scope = "$SESSION_SCOPE_PREFIX$recipientId",
                channel = channel,
                senderName = senderName,
                targetName = "",
                message = message,
                timestampMs = timestampMs,
            )
        }
    }

    private suspend fun publishChat(
        scope: String,
        channel: String,
        senderName: String,
        targetName: String,
        message: String,
        timestampMs: Long,
    ) {
        val payload = chatMessageEvent {
            this.channel = channel
            this.senderName = senderName
            this.targetName = targetName
            this.message = message
            this.timestampEpochMs = timestampMs
        }
        messageBus.publish(
            eventEnvelope {
                type = EVENT_TYPE_CHAT_MESSAGE
                this.payload = payload.toByteString()
                timestampEpochMs = timestampMs
                this.scope = scope
            },
        )
    }

    companion object {
        const val EVENT_TYPE_CHAT_MESSAGE = "chat.message"
        const val CHANNEL_SAY = "say"
        const val CHANNEL_YELL = "yell"
        const val CHANNEL_PARTY = "party"
        const val ALIAS_PARTY_SHORT = "p"
        const val ALIAS_PARTY_TELL = "ptell"
        const val CHANNEL_GANGPATH = "gangpath"
        const val CHANNEL_GOSSIP = "gossip"
        const val CHANNEL_AUCTION = "auction"
        const val CHANNEL_BROADCAST = "broadcast"
        const val CHANNEL_TELEPATH = "telepath"
        const val CHANNEL_TELEPATH_SENT = "telepath_sent"

        private const val ROOM_SCOPE_PREFIX = "room:"
        private const val SESSION_SCOPE_PREFIX = "session:"
        private const val ANONYMOUS_YELL_SENDER = "Someone"
        private const val SYSTEM_CATEGORY = "system"
    }
}
