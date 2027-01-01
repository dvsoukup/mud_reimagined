package com.mudreimagined.features.world.navigation

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.commands.CommandService
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.RoomFormatter
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.messages.MessageFormatter
import com.mudreimagined.protocol.EnterWorldRequest
import com.mudreimagined.protocol.MoveRequest
import com.mudreimagined.protocol.SearchRoomsRequest
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.moveDeniedPayload
import com.mudreimagined.protocol.roomActorEvent
import com.mudreimagined.shared.bus.MessageBus
import io.ktor.http.ContentType
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get
import java.util.concurrent.ConcurrentHashMap

class WorldNavigationTransport(
    private val navigationService: WorldNavigationService,
    private val messageBus: MessageBus,
    private val characterService: CharacterService,
    private val combatService: CombatService,
    private val roomFormatter: RoomFormatter,
    private val terminal: TerminalEmitter,
    private val commandService: CommandService? = null,
) {
    private val announcedRealmEntrySessions = ConcurrentHashMap.newKeySet<String>()

    fun clearSession(sessionId: String) {
        announcedRealmEntrySessions.remove(sessionId)
    }

    fun registerHandlers() {
        messageBus.registerHandler("world.enter") { context, envelope ->
            val request = EnterWorldRequest.parseFrom(envelope.payload)
            val player = characterService.getOrCreateCharacter(context.sessionId)
            val oldRoomId = player.roomId
            val targetRoomId = request.roomId.ifBlank { player.roomId }
            val snapshot = navigationService.enterWorld(context.sessionId, targetRoomId)

            player.roomId = snapshot.currentRoomId
            player.inCombat = false
            player.combatTargetInstanceId = null
            player.combatTargetName = ""
            if (oldRoomId != player.roomId) {
                context.unsubscribe("room:${player.realmId}:$oldRoomId")
                publishPlayerRoomEvent(oldRoomId, "departed", player)
            }
            context.subscribe("room:${player.realmId}:${player.roomId}")
            publishPlayerRoomEvent(player.roomId, "appeared", player)
            if (announcedRealmEntrySessions.add(context.sessionId)) {
                for (other in characterService.charactersInRealm(player.realmId)) {
                    if (other.sessionId != player.sessionId) {
                        terminal.sendLineToSession(
                            other.sessionId,
                            "${player.name} has entered the realm!",
                            MudColorRole.DEFAULT,
                            "system",
                        )
                    }
                }
            }

            val response = eventEnvelope {
                type = "world.snapshot"
                payload = snapshot.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                correlationId = envelope.correlationId
            }
            context.reply(response)
            characterService.publishState(player)
            roomFormatter.emitRoomLook(player)
        }

        messageBus.registerHandler("world.move") { context, envelope ->
            val request = MoveRequest.parseFrom(envelope.payload)
            if (commandService != null) {
                commandService.executeCommand(context, request.direction)
                return@registerHandler
            }

            val player = characterService.getOrCreateCharacter(context.sessionId)
            val stats = player.effectiveStats()
            val encum = CharacterFormulas.calculateCurrentEncumbrance(player)
            val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
            if (CharacterFormulas.calculateEncumbrancePercent(encum, maxEncum) > 100) {
                val denied = moveDeniedPayload {
                    direction = request.direction
                    reason = "You are too heavy to move!"
                    isRoadblock = false
                    targetMapNumber = 1
                }
                context.reply(
                    eventEnvelope {
                        type = "world.move_denied"
                        payload = denied.toByteString()
                        timestampEpochMs = System.currentTimeMillis()
                        correlationId = envelope.correlationId
                    },
                )
                return@registerHandler
            }

            if (combatService.tryDepartingFreeSwing(player)) {
                val denied = moveDeniedPayload {
                    direction = request.direction
                    reason = "You were intercepted while trying to leave!"
                    isRoadblock = false
                    targetMapNumber = 1
                }
                context.reply(
                    eventEnvelope {
                        type = "world.move_denied"
                        payload = denied.toByteString()
                        timestampEpochMs = System.currentTimeMillis()
                        correlationId = envelope.correlationId
                    },
                )
                return@registerHandler
            }

            val oldRoomId = player.roomId
            when (val outcome = navigationService.move(context.sessionId, request.direction)) {
                is MoveOutcome.Success -> {
                    player.roomId = outcome.snapshot.currentRoomId
                    player.isResting = false
                    player.isMeditating = false
                    if (player.inCombat) {
                        player.inCombat = false
                        player.combatTargetInstanceId = null
                        player.combatTargetName = ""
                        terminal.sendLineToSession(player.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
                    }
                    if (oldRoomId != player.roomId) {
                        context.unsubscribe("room:${player.realmId}:$oldRoomId")
                        publishPlayerRoomEvent(oldRoomId, "departed", player)
                        if (!player.isSneaking) {
                            val leaveSegs = MessageFormatter.formatPlayerMoveSegments(player.name, request.direction, entering = false)
                            for (other in characterService.charactersInRoom(oldRoomId, player.realmId)) {
                                if (other.sessionId != player.sessionId) {
                                    terminal.sendToSession(other.sessionId, leaveSegs, category = "room")
                                }
                            }
                        }
                        context.subscribe("room:${player.realmId}:${player.roomId}")
                        publishPlayerRoomEvent(player.roomId, "appeared", player)
                        if (!player.isSneaking) {
                            val enterSegs = MessageFormatter.formatPlayerMoveSegments(player.name, request.direction, entering = true)
                            for (other in characterService.charactersInRoom(player.roomId, player.realmId)) {
                                if (other.sessionId != player.sessionId) {
                                    terminal.sendToSession(other.sessionId, enterSegs, category = "room")
                                }
                            }
                        }
                    }

                    val response = eventEnvelope {
                        type = "world.snapshot"
                        payload = outcome.snapshot.toByteString()
                        timestampEpochMs = System.currentTimeMillis()
                        correlationId = envelope.correlationId
                    }
                    context.reply(response)
                    characterService.publishState(player)
                    roomFormatter.emitRoomLook(player, forceVerbose = false)
                }

                is MoveOutcome.Denied -> {
                    val response = eventEnvelope {
                        type = "world.move_denied"
                        payload = outcome.denied.toByteString()
                        timestampEpochMs = System.currentTimeMillis()
                        correlationId = envelope.correlationId
                    }
                    context.reply(response)
                }
            }
        }

        messageBus.registerHandler("world.search") { context, envelope ->
            val request = SearchRoomsRequest.parseFrom(envelope.payload)
            val result = navigationService.searchRooms(
                query = request.query,
                maxResults = if (request.maxResults > 0) request.maxResults else 20,
            )

            val response = eventEnvelope {
                type = "world.search_results"
                payload = result.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                correlationId = envelope.correlationId
            }
            context.reply(response)
        }
    }

    fun installRoutes(routing: Routing) {
        routing.get("/world/stats") {
            val stats = navigationService.getWorldStats()
            val totalRooms = stats["totalRooms"]
            @Suppress("UNCHECKED_CAST")
            val biomes = stats["biomes"] as Map<String, Int>
            val biomeJson = biomes.entries
                .sortedByDescending { it.value }
                .joinToString(",") { "\"${it.key}\":${it.value}" }
            call.respondText(
                text = "{\"totalRooms\":$totalRooms,\"biomes\":{$biomeJson}}",
                contentType = ContentType.Application.Json,
            )
        }
    }

    private suspend fun publishPlayerRoomEvent(
        roomId: String,
        action: String,
        player: com.mudreimagined.features.character.PlayerCharacter,
    ) {
        val payload = roomActorEvent {
            this.roomId = roomId
            this.action = action
            actorType = "player"
            instanceId = player.sessionId
            name = player.name
            hostile = false
            artKey = "player_hero"
            currentHp = player.currentHp
            maxHp = player.maxHp
            alignment = 4
            level = player.level
        }
        messageBus.publish(
            eventEnvelope {
                type = "room.actor"
                this.payload = payload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "room:${player.realmId}:$roomId"
            },
        )
    }
}
