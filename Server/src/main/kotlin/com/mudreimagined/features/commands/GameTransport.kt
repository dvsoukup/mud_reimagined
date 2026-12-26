package com.mudreimagined.features.commands

import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.protocol.ChatSendRequest
import com.mudreimagined.protocol.CommandRequest
import com.mudreimagined.protocol.SelectCharacterRequest
import com.mudreimagined.shared.bus.MessageBus

class GameTransport(
    private val messageBus: MessageBus,
    private val commandService: CommandService,
    private val characterService: CharacterService,
    private val chatService: ChatService,
    private val roomFormatter: RoomFormatter,
    private val terminal: TerminalEmitter,
) {
    fun registerHandlers() {
        messageBus.registerHandler("game.command") { ctx, env ->
            val req = CommandRequest.parseFrom(env.payload)
            commandService.executeCommand(ctx, req.rawCommand)
        }

        messageBus.registerHandler("game.select_character") { ctx, env ->
            val req = SelectCharacterRequest.parseFrom(env.payload)
            val created = characterService.createOrReroll(
                sessionId = ctx.sessionId,
                name = req.name,
                raceId = req.raceId,
                classId = req.classId,
                lawful = req.lawful,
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
            chatService.sendChat(ctx.sessionId, req.channel, req.target, req.message)
        }
    }
}
