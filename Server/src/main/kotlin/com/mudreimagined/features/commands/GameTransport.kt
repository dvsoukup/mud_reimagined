package com.mudreimagined.features.commands

import com.mudreimagined.features.character.CharacterAppearance
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PrimaryStats
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.protocol.ChatSendRequest
import com.mudreimagined.protocol.CommandRequest
import com.mudreimagined.protocol.SelectCharacterRequest
import com.mudreimagined.shared.bus.MessageBus
import com.mudreimagined.shared.security.PacketSecurityGuard

class GameTransport(
    private val messageBus: MessageBus,
    private val commandService: CommandService,
    private val characterService: CharacterService,
    private val chatService: ChatService,
    private val roomFormatter: RoomFormatter,
    private val terminal: TerminalEmitter,
    private val packetSecurityGuard: PacketSecurityGuard = PacketSecurityGuard(),
) {
    fun registerHandlers() {
        messageBus.registerHandler("game.command") { ctx, env ->
            val req = CommandRequest.parseFrom(env.payload)
            val sanitized = packetSecurityGuard.sanitizeCommandText(
                rawText = req.rawCommand,
                sessionId = ctx.sessionId,
                eventType = env.type,
            )
            commandService.executeCommand(ctx, sanitized)
        }

        messageBus.registerHandler("game.select_character") { ctx, env ->
            val req = SelectCharacterRequest.parseFrom(env.payload)
            val customStats = if (req.hasCustomStats()) {
                PrimaryStats(
                    strength = req.customStats.strength,
                    intellect = req.customStats.intellect,
                    willpower = req.customStats.willpower,
                    agility = req.customStats.agility,
                    health = req.customStats.health,
                    charm = req.customStats.charm,
                )
            } else {
                null
            }
            val appearance = if (req.hasAppearance()) {
                CharacterAppearance(
                    gender = req.appearance.gender.ifBlank { CharacterAppearance.DEFAULT_GENDER },
                    hairStyle = req.appearance.hairStyle.ifBlank { CharacterAppearance.DEFAULT_HAIR_STYLE },
                    hairColor = req.appearance.hairColor.ifBlank { CharacterAppearance.DEFAULT_HAIR_COLOR },
                    eyeColor = req.appearance.eyeColor.ifBlank { CharacterAppearance.DEFAULT_EYE_COLOR },
                    skinTone = req.appearance.skinTone.ifBlank { CharacterAppearance.DEFAULT_SKIN_TONE },
                    build = req.appearance.build.ifBlank { CharacterAppearance.DEFAULT_BUILD },
                )
            } else {
                CharacterAppearance()
            }
            val created = characterService.createOrReroll(
                sessionId = ctx.sessionId,
                name = req.name,
                raceId = req.raceId,
                classId = req.classId,
                lawful = req.lawful,
                customStats = customStats,
                appearance = appearance,
            )
            terminal.sendLineToSession(
                ctx.sessionId,
                "Welcome, ${created.name} (${created.race.name} ${created.charClass.name})!",
                MudColorRole.COMBAT_GOOD,
                "system",
            )
            characterService.publishState(created)
            roomFormatter.emitRoomLook(created)
        }

        messageBus.registerHandler("chat.send") { ctx, env ->
            val req = ChatSendRequest.parseFrom(env.payload)
            val sanitizedMessage = packetSecurityGuard.sanitizeCommandText(
                rawText = req.message,
                sessionId = ctx.sessionId,
                eventType = env.type,
            )
            chatService.sendChat(ctx.sessionId, req.channel, req.target, sanitizedMessage)
        }
    }
}
