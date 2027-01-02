package com.mudreimagined.features.world.navigation

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.commands.RoomFormatter
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.tick.MovementCooldownTracker
import com.mudreimagined.features.world.tick.MovementSpeedCalculator
import com.mudreimagined.protocol.MoveDeniedPayload
import com.mudreimagined.protocol.SearchRoomsResponse
import com.mudreimagined.protocol.WorldSnapshotPayload
import com.mudreimagined.protocol.groundItemProto
import com.mudreimagined.protocol.moveDeniedPayload
import com.mudreimagined.protocol.roomEntityProto
import com.mudreimagined.protocol.roomExitProto
import com.mudreimagined.protocol.roomNodeProto
import com.mudreimagined.protocol.roomSummaryProto
import com.mudreimagined.protocol.searchRoomsResponse
import com.mudreimagined.protocol.worldSnapshotPayload
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

sealed class MoveOutcome {
    data class Success(val snapshot: WorldSnapshotPayload) : MoveOutcome()
    data class Denied(val denied: MoveDeniedPayload) : MoveOutcome()
}

interface WorldNavigationService {
    fun enterWorld(sessionId: String, requestedRoomId: String): WorldSnapshotPayload
    fun move(sessionId: String, rawDirection: String): MoveOutcome
    fun move(sessionId: String, rawDirection: String, bypassCooldown: Boolean): MoveOutcome =
        move(sessionId, rawDirection)
    fun searchRooms(query: String, maxResults: Int = 20): SearchRoomsResponse
    fun refreshRoomSnapshot(sessionId: String, roomId: String): WorldSnapshotPayload? = null
    fun getWorldStats(): Map<String, Any>
    fun clearSession(sessionId: String)
}

class DefaultWorldNavigationService(
    private val worldRepository: WorldRepository,
    private val monsterService: MonsterService? = null,
    private val groundRepository: RoomGroundRepository? = null,
    private val characterService: CharacterService? = null,
    private val roomSecretsService: RoomSecretsService? = null,
    private val movementSpeedCalculator: MovementSpeedCalculator = MovementSpeedCalculator(),
    private val movementCooldownTracker: MovementCooldownTracker? = null,
    private val characterCatalog: com.mudreimagined.features.character.CharacterCatalogRepository? = null,
) : WorldNavigationService {

    companion object {
        const val DEFAULT_START_ROOM = "1/2140" // Newhaven, Village Entrance (MajorMUD starting room)
        const val STREAM_RADIUS_HOPS = 4
        private const val MILLIS_PER_SECOND = 1_000.0
        private const val MIN_REPORTED_COOLDOWN_SECONDS = 0.1

        private val DIR_OFFSETS = mapOf(
            "N" to Triple(0, 0, -1),
            "NE" to Triple(1, 0, -1),
            "E" to Triple(1, 0, 0),
            "SE" to Triple(1, 0, 1),
            "S" to Triple(0, 0, 1),
            "SW" to Triple(-1, 0, 1),
            "W" to Triple(-1, 0, 0),
            "NW" to Triple(-1, 0, -1),
            "U" to Triple(0, 1, 0),
            "D" to Triple(0, -1, 0),
        )
    }

    private val sessionRooms = ConcurrentHashMap<String, String>()

    override fun enterWorld(sessionId: String, requestedRoomId: String): WorldSnapshotPayload {
        val trimmed = requestedRoomId.trim()
        val targetId = if (trimmed.isNotEmpty() && worldRepository.getRoom(trimmed) != null) {
            trimmed
        } else {
            DEFAULT_START_ROOM
        }
        sessionRooms[sessionId] = targetId
        groundRepository?.clearRevealedHiddenForSession(sessionId)
        val room = worldRepository.getRoom(targetId)
            ?: error("Start room $targetId not found in world repository")
        return buildSnapshot(sessionId, room, "Entered ${room.name} [${room.id}].")
    }

    override fun move(sessionId: String, rawDirection: String): MoveOutcome =
        move(sessionId, rawDirection, bypassCooldown = false)

    override fun move(sessionId: String, rawDirection: String, bypassCooldown: Boolean): MoveOutcome {
        val dir = rawDirection.trim().uppercase()
        val authoritativeRoomId = characterService?.getCharacter(sessionId)?.roomId
        val currentId = if (!authoritativeRoomId.isNullOrBlank() && worldRepository.getRoom(authoritativeRoomId) != null) {
            sessionRooms[sessionId] = authoritativeRoomId
            authoritativeRoomId
        } else {
            sessionRooms[sessionId] ?: DEFAULT_START_ROOM
        }
        val currentRoom = worldRepository.getRoom(currentId)
            ?: return MoveOutcome.Denied(
                moveDeniedPayload {
                    direction = dir
                    reason = "Current room $currentId could not be found."
                    isRoadblock = false
                    targetMapNumber = 1
                },
            )

        if (!bypassCooldown && movementCooldownTracker != null) {
            val remainingMs = movementCooldownTracker.remainingCooldownMs(sessionId)
            if (remainingMs > MovementCooldownTracker.NO_COOLDOWN_MS) {
                val seconds = (remainingMs / MILLIS_PER_SECOND).coerceAtLeast(MIN_REPORTED_COOLDOWN_SECONDS)
                return MoveOutcome.Denied(
                    moveDeniedPayload {
                        direction = dir
                        reason = "You are moving too fast! Wait %.1fs before moving again.".format(seconds)
                        isRoadblock = false
                        targetMapNumber = currentRoom.mapNumber
                    },
                )
            }
        }

        val standardExit = currentRoom.exits[dir]
        val revealedSecret = if (standardExit == null) roomSecretsService?.findUnlockedExit(sessionId, currentRoom.id, dir) else null

        val targetRoomId = standardExit?.targetRoomId ?: revealedSecret?.targetRoomId
        val targetMapNum = standardExit?.targetMapNumber ?: revealedSecret?.targetMapNumber ?: currentRoom.mapNumber

        if (targetRoomId == null) {
            return MoveOutcome.Denied(
                moveDeniedPayload {
                    direction = dir
                    reason = "There is no path leading $dir."
                    isRoadblock = false
                    targetMapNumber = currentRoom.mapNumber
                },
            )
        }

        val nextRoom = worldRepository.getRoom(targetRoomId)
            ?: return MoveOutcome.Denied(
                moveDeniedPayload {
                    direction = dir
                    reason = "The passage leading $dir ($targetRoomId) is currently sealed."
                    isRoadblock = true
                    targetMapNumber = targetMapNum
                },
            )

        sessionRooms[sessionId] = nextRoom.id
        if (!bypassCooldown && movementCooldownTracker != null && movementCooldownTracker.enabled) {
            val player = characterService?.getCharacter(sessionId)
            val agility = player?.effectiveStats()?.agility ?: MovementSpeedCalculator.BASELINE_AGILITY
            val encumPct = if (player != null) {
                val stats = player.effectiveStats()
                val curEncum = CharacterFormulas.calculateCurrentEncumbrance(player)
                val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
                CharacterFormulas.calculateEncumbrancePercent(curEncum, maxEncum)
            } else {
                MovementSpeedCalculator.MIN_ENCUMBRANCE_PERCENT
            }
            val modifiers = if (player != null) {
                MovementSpeedCalculator.resolveModifiers(player)
            } else {
                com.mudreimagined.features.world.tick.MovementModifiers()
            }
            val cooldownMs = movementSpeedCalculator.calculateCooldownMs(agility, encumPct, modifiers)
            val readyAtMs = movementCooldownTracker.recordMove(sessionId, cooldownMs)
            if (player != null) {
                player.lastMovementCooldownMs = cooldownMs
                player.movementReadyAtMs = readyAtMs
            }
        }
        groundRepository?.clearRevealedHiddenForSession(sessionId)
        return MoveOutcome.Success(buildSnapshot(sessionId, nextRoom, "Moved $dir to ${nextRoom.name} [${nextRoom.id}]."))
    }

    override fun refreshRoomSnapshot(sessionId: String, roomId: String): WorldSnapshotPayload? {
        val room = worldRepository.getRoom(roomId) ?: return null
        return buildSnapshot(sessionId, room, "")
    }

    override fun searchRooms(query: String, maxResults: Int): SearchRoomsResponse {
        val matches = worldRepository.searchRooms(query, maxResults)
        return searchRoomsResponse {
            this.query = query
            results.addAll(
                matches.map { room ->
                    roomSummaryProto {
                        roomId = room.id
                        name = room.name
                        biome = room.biome
                        mapNumber = room.mapNumber
                    }
                },
            )
        }
    }

    override fun getWorldStats(): Map<String, Any> = mapOf(
        "totalRooms" to worldRepository.getRoomCount(),
        "biomes" to worldRepository.getBiomeCounts(),
    )

    override fun clearSession(sessionId: String) {
        sessionRooms.remove(sessionId)
        groundRepository?.clearRevealedHiddenForSession(sessionId)
        roomSecretsService?.clearSession(sessionId)
        movementCooldownTracker?.clearSession(sessionId)
    }

    private fun buildSnapshot(sessionId: String, center: RoomData, statusMessage: String): WorldSnapshotPayload {
        data class QueueEntry(val room: RoomData, val rx: Int, val ry: Int, val rz: Int, val depth: Int)

        val visitedRooms = HashSet<String>()
        val occupiedCoords = HashSet<Triple<Int, Int, Int>>()
        val visibleNodes = ArrayList<QueueEntry>()
        val queue = ArrayDeque<QueueEntry>()

        visitedRooms.add(center.id)
        occupiedCoords.add(Triple(0, 0, 0))
        queue.add(QueueEntry(center, 0, 0, 0, 0))

        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            visibleNodes.add(cur)
            if (cur.depth >= STREAM_RADIUS_HOPS) continue

            for ((dir, exit) in cur.room.exits) {
                if (visitedRooms.contains(exit.targetRoomId)) continue
                val offset = DIR_OFFSETS[dir] ?: continue
                val nx = cur.rx + offset.first
                val ny = cur.ry + offset.second
                val nz = cur.rz + offset.third
                val coord = Triple(nx, ny, nz)
                // Avoid non-Euclidean overlap on the local 3D streaming grid
                if (occupiedCoords.contains(coord)) continue
                val nextRoom = worldRepository.getRoom(exit.targetRoomId) ?: continue
                visitedRooms.add(nextRoom.id)
                occupiedCoords.add(coord)
                queue.add(QueueEntry(nextRoom, nx, ny, nz, cur.depth + 1))
            }
        }

        return worldSnapshotPayload {
            currentRoomId = center.id
            this.statusMessage = statusMessage
            totalWorldRooms = worldRepository.getRoomCount()
            visibleRooms.addAll(
                visibleNodes.map { entry ->
                    roomNodeProto {
                        roomId = entry.room.id
                        mapNumber = entry.room.mapNumber
                        roomNumber = entry.room.roomNumber
                        name = entry.room.name
                        biome = entry.room.biome
                        light = entry.room.light
                        shopId = entry.room.shopId
                        npcId = entry.room.npcId
                        relX = entry.rx
                        relY = entry.ry
                        relZ = entry.rz
                        exits.addAll(
                            entry.room.exits.values.map { ex ->
                                roomExitProto {
                                    direction = ex.direction
                                    targetRoomId = ex.targetRoomId
                                    targetMapNumber = ex.targetMapNumber
                                    isDoor = ex.isDoor
                                    isRoadblocked = worldRepository.getRoom(ex.targetRoomId) == null
                                    isHidden = false
                                    isRevealed = true
                                    unlockKind = if (ex.isDoor) "door" else ""
                                }
                            },
                        )
                        val hiddenExits = roomSecretsService?.getHiddenExitsForRoom(entry.room.id) ?: emptyList()
                        for (h in hiddenExits) {
                            if (entry.room.exits.containsKey(h.direction)) continue
                            exits.add(
                                roomExitProto {
                                    direction = h.direction
                                    targetRoomId = h.targetRoomId
                                    targetMapNumber = h.targetMapNumber
                                    isDoor = h.unlockKind == "button" || h.unlockKind == "door"
                                    isRoadblocked = worldRepository.getRoom(h.targetRoomId) == null
                                    isHidden = true
                                    isRevealed = roomSecretsService?.isRevealed(sessionId, entry.room.id, h.direction) == true
                                    unlockKind = h.unlockKind
                                },
                            )
                        }
                        description = RoomFormatter.buildDescription(entry.room)
                        if (monsterService != null) {
                            entities.addAll(
                                monsterService.getMonstersInRoom(entry.room.id).map { m ->
                                    roomEntityProto {
                                        entityId = m.templateId
                                        name = m.name
                                        hostile = m.hostile
                                        artKey = m.artKey
                                        instanceId = m.instanceId
                                        currentHp = m.currentHp
                                        maxHp = m.maxHp
                                        alignment = m.alignment
                                        level = m.level
                                        mobType = m.mobType.wireKey
                                    }
                                },
                            )
                        } else {
                            entities.addAll(
                                entry.room.entities.map { ent ->
                                    roomEntityProto {
                                        entityId = ent.entityId
                                        name = ent.name
                                        hostile = ent.hostile
                                        artKey = ent.artKey
                                    }
                                },
                            )
                        }
                        val ground = groundRepository?.get(entry.room.id)
                        if (ground != null) {
                            synchronized(ground) {
                                groundCopper = ground.copper
                                groundItems.addAll(
                                    ground.items.map { item ->
                                        groundItemProto {
                                            instanceId = item.instanceId
                                            itemId = item.template.id
                                            name = item.template.name
                                            quantity = 1
                                            itemType = item.template.itemType.displayName
                                            wornSlot = item.template.wearSlot?.displayName ?: ""
                                            weight = item.totalWeight()
                                            armorClass = item.template.armorClassTenths / 10
                                            damageResist = item.template.damageResistTenths / 10
                                            minDamage = item.template.minDamage
                                            maxDamage = item.template.maxDamage
                                            description = item.template.description
                                            remainingUses = item.remainingUses
                                            maxUses = item.template.maxUses
                                            isLit = item.isLit
                                            twoHanded = item.template.twoHanded
                                            strReq = item.template.strReq
                                            requirements.addAll(
                                                com.mudreimagined.features.character.DefaultCharacterService.formatItemRequirements(
                                                    item.template,
                                                    characterCatalog,
                                                ),
                                            )
                                            isHidden = false
                                            weaponType = item.template.resolvedWeaponType()
                                            armorType = item.template.resolvedArmorType()
                                        }
                                    },
                                )
                            }
                            if (entry.room.id == center.id) {
                                val revealedHidden = groundRepository.getRevealedHiddenItems(sessionId, entry.room.id)
                                groundItems.addAll(
                                    revealedHidden.map { item ->
                                        groundItemProto {
                                            instanceId = item.instanceId
                                            itemId = item.template.id
                                            name = item.template.name
                                            quantity = 1
                                            itemType = item.template.itemType.displayName
                                            wornSlot = item.template.wearSlot?.displayName ?: ""
                                            weight = item.totalWeight()
                                            armorClass = item.template.armorClassTenths / 10
                                            damageResist = item.template.damageResistTenths / 10
                                            minDamage = item.template.minDamage
                                            maxDamage = item.template.maxDamage
                                            description = item.template.description
                                            remainingUses = item.remainingUses
                                            maxUses = item.template.maxUses
                                            isLit = item.isLit
                                            twoHanded = item.template.twoHanded
                                            strReq = item.template.strReq
                                            requirements.addAll(
                                                com.mudreimagined.features.character.DefaultCharacterService.formatItemRequirements(
                                                    item.template,
                                                    characterCatalog,
                                                ),
                                            )
                                            isHidden = true
                                            weaponType = item.template.resolvedWeaponType()
                                            armorType = item.template.resolvedArmorType()
                                        }
                                    },
                                )
                            }
                        }
                        if (characterService != null) {
                            val viewerRealmId = characterService.getCharacter(sessionId)?.realmId
                            playerNames.addAll(
                                characterService.charactersInRoom(entry.room.id, viewerRealmId).map { it.name },
                            )
                        }
                    }
                },
            )
        }
    }
}
