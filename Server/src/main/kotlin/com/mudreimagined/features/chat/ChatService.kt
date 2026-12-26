package com.mudreimagined.features.chat

import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.chatMessageEvent
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus

class ChatService(
    private val characterService: CharacterService,
    private val worldRepository: WorldRepository,
    private val messageBus: MessageBus,
    private val terminal: TerminalEmitter,
) {
    suspend fun sendChat(
        sessionId: String,
        rawChannel: String,
        targetName: String,
        rawMessage: String,
    ) {
        val msg = rawMessage.trim()
        if (msg.isEmpty()) return
        val sender = characterService.getOrCreateCharacter(sessionId)
        val channel = rawChannel.trim().lowercase()
        val now = System.currentTimeMillis()

        when (channel) {
            "say" -> {
                publishChat("room:${sender.roomId}", "say", sender.name, "", msg, now)
            }
            "yell" -> {
                publishChat("room:${sender.roomId}", "yell", sender.name, "", msg, now)
                // MajorMUD: adjacent rooms hear "Someone yells <msg>"
                val room = worldRepository.getRoom(sender.roomId)
                if (room != null) {
                    val adjRoomIds = room.exits.values.map { it.targetRoomId }.distinct()
                    for (adjId in adjRoomIds) {
                        if (adjId != sender.roomId) {
                            publishChat("room:$adjId", "yell", "Someone", "", msg, now)
                        }
                    }
                }
            }
            "gossip" -> {
                publishChat("global", "gossip", sender.name, "", msg, now)
            }
            "auction" -> {
                publishChat("global", "auction", sender.name, "", msg, now)
            }
            "broadcast" -> {
                publishChat("global", "broadcast", sender.name, "", msg, now)
            }
            "gangpath" -> {
                publishChat("global", "gangpath", sender.name, "", msg, now)
            }
            "telepath" -> {
                val target = characterService.findByName(targetName)
                if (target == null) {
                    terminal.sendLineToSession(
                        sessionId,
                        "No adventurer named '$targetName' is currently in the realm.",
                        MudColorRole.DEFAULT,
                        "system",
                    )
                    return
                }
                publishChat("session:${target.sessionId}", "telepath", sender.name, target.name, msg, now)
                publishChat("session:${sender.sessionId}", "telepath_sent", sender.name, target.name, msg, now)
            }
            else -> {
                publishChat("global", "gossip", sender.name, "", msg, now)
            }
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
                type = "chat.message"
                this.payload = payload.toByteString()
                timestampEpochMs = timestampMs
                this.scope = scope
            },
        )
    }
}
