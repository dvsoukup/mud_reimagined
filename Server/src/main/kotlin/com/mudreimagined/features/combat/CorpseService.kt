package com.mudreimagined.features.combat

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.PendingCombatAction
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.realm.RealmRulesetService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.config.RealmGameplayConfig
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/**
 * Domain service owning player corpse lifecycle, PvE/PvP looting rules, death gear piling with
 * loyal-item exemption, nearest graveyard respawn resolution, and corpse password/reclaim (F-024).
 *
 * @property corpseRepository Repository storing active [PlayerCorpse] records.
 * @property worldRepository World room repository used to locate the nearest graveyard room.
 * @property realmConfig Realm gameplay settings governing PvP mode, loot protection, and decomposition timers.
 * @property terminal Optional terminal emitter for notifying players of corpse and decomposition events.
 * @property clockMs Injectable millisecond clock for deterministic timer testing.
 */
class CorpseService(
    private val corpseRepository: CorpseRepository,
    private val worldRepository: WorldRepository,
    private val realmConfig: RealmGameplayConfig,
    private val terminal: TerminalEmitter? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val realmRulesetService: RealmRulesetService? = null,
) {
    private val defaultCorpsePasswordHashes = ConcurrentHashMap<String, String>()

    companion object {
        private const val MILLIS_PER_SECOND = 1_000L
        private const val MIN_LIVES_REMAINING = 1
        private const val DEATH_XP_LOSS_PERCENT = 10L
        private const val PERCENT_DENOMINATOR = 100L

        // Decomposition stage thresholds as fractions of total decomposition duration
        private const val DECAYING_STAGE_FRACTION = 1.0 / 3.0
        private const val SKELETAL_STAGE_FRACTION = 2.0 / 3.0
        private const val DESPAWNED_STAGE_FRACTION = 1.0

        // Bounded BFS limits when searching for the nearest graveyard room
        private const val MAX_GRAVEYARD_BFS_DEPTH = 30
        private const val MAX_GRAVEYARD_BFS_NODES = 500
        private const val GRAVEYARD_SEARCH_MAX_RESULTS = 20
        private const val GRAVEYARD_BIOME = "graveyard"
        private const val GRAVEYARD_KEYWORD = "graveyard"
        private const val CEMETERY_KEYWORD = "cemetery"
        private const val PASSWORD_HASH_ALGORITHM = "SHA-256"
    }

    /**
     * Handles player death end-to-end (F-024.1 & F-024.3):
     * 1. Moves all non-loyal, droppable equipped and inventory items + carried coins into a new [PlayerCorpse]
     *    in the death room, retaining any `isLoyal` or `isNotDroppable` items on the player.
     * 2. Applies death life decrement and experience loss (clamped to current level floor).
     * 3. Clears active combat, spells, and poison, restores vitals, and respawns the player at the
     *    nearest graveyard room (falling back to `player.deathRoomId` if no graveyard exists).
     *
     * @param player The player character who just died.
     * @return [PlayerDeathResult] summarizing the spawned corpse, gear split, penalties, and respawn room.
     */
    fun handlePlayerDeath(player: PlayerCharacter): PlayerDeathResult {
        val deathRoomId = player.roomId
        val droppedItems = mutableListOf<ItemInstance>()
        val retainedLoyalItems = mutableListOf<ItemInstance>()

        // Partition equipped gear: loyal / non-droppable items stay equipped; everything else drops
        val slotsToRemove = mutableListOf<String>()
        for ((slotId, item) in player.equipped.entries) {
            if (isExemptFromDeathDrop(item)) {
                retainedLoyalItems.add(item)
            } else {
                droppedItems.add(item)
                slotsToRemove.add(slotId)
            }
        }
        for (slotId in slotsToRemove) {
            player.equipped.remove(slotId)
        }

        // Partition inventory gear: loyal / non-droppable items remain in inventory; everything else drops
        val keptInventory = mutableListOf<ItemInstance>()
        for (item in player.inventory) {
            if (isExemptFromDeathDrop(item)) {
                retainedLoyalItems.add(item)
                keptInventory.add(item)
            } else {
                droppedItems.add(item)
            }
        }
        player.inventory.clear()
        player.inventory.addAll(keptInventory)

        // Move carried coins to corpse
        val droppedCopper = player.totalCopper.coerceAtLeast(0L)
        player.totalCopper = 0L

        // Spawn decomposing corpse in the death room
        val nowMs = clockMs()
        val decomposeDurationMs = realmConfig.corpseDecompositionSeconds.coerceAtLeast(1L) * MILLIS_PER_SECOND
        val corpse = PlayerCorpse(
            ownerSessionId = player.sessionId,
            ownerName = player.name,
            roomId = deathRoomId,
            createdAtEpochMs = nowMs,
            decomposeAtEpochMs = nowMs + decomposeDurationMs,
            stage = CorpseDecompositionStage.FRESH,
            items = droppedItems.toMutableList(),
            copper = droppedCopper,
            passwordHash = defaultCorpsePasswordHashes[player.sessionId],
            ownerPlayerId = player.persistedPlayerId,
            realmSchema = player.realmSchema,
        )
        corpseRepository.save(corpse)

        // Apply death life and XP rules (never drops below current level floor)
        player.lives = (player.lives - 1).coerceAtLeast(MIN_LIVES_REMAINING)
        val levelFloorXp = CharacterFormulas.getTotalExpForLevel(player.level, player.race, player.charClass)
        val xpAboveFloor = (player.experience - levelFloorXp).coerceAtLeast(0L)
        val xpLost = (xpAboveFloor * DEATH_XP_LOSS_PERCENT) / PERCENT_DENOMINATOR
        player.experience = (player.experience - xpLost).coerceAtLeast(levelFloorXp)

        // Reset combat/status flags and respawn at nearest graveyard
        val respawnRoomId = findNearestGraveyardRoom(deathRoomId, player.deathRoomId)
        player.inCombat = false
        player.combatTargetInstanceId = null
        player.combatTargetName = ""
        player.pendingAction = PendingCombatAction.NONE
        player.activeSpells.clear()
        player.poisonLevel = 0
        player.poisonSourceName = ""
        player.smashKnockdownTicks = 0
        player.isResting = false
        player.isMeditating = false
        player.isSneaking = false
        player.isAided = false
        player.roomId = respawnRoomId
        player.currentHp = player.maxHp
        player.currentMana = player.maxMana

        return PlayerDeathResult(
            corpse = corpse,
            droppedItems = droppedItems,
            retainedLoyalItems = retainedLoyalItems,
            droppedCopper = droppedCopper,
            respawnRoomId = respawnRoomId,
            experienceLost = xpLost,
            remainingLives = player.lives,
        )
    }

    /**
     * Advances all active corpses through their decomposition lifecycle
     * (`FRESH` -> `DECAYING` -> `SKELETAL` -> `DESPAWNED`) based on elapsed time (F-024.1).
     *
     * @param nowEpochMs Current epoch timestamp in milliseconds (defaults to [clockMs]).
     * @return [CorpseTickResult] listing stage transitions and despawned corpses.
     */
    suspend fun processDecompositionTick(nowEpochMs: Long = clockMs()): CorpseTickResult {
        val transitions = mutableListOf<Pair<PlayerCorpse, CorpseDecompositionStage>>()
        val despawned = mutableListOf<PlayerCorpse>()

        for (corpse in corpseRepository.findAll()) {
            if (!corpse.isActive) continue
            val newStage = computeStage(corpse, nowEpochMs)
            if (newStage == corpse.stage) continue

            corpse.stage = newStage
            transitions.add(corpse to newStage)

            if (newStage == CorpseDecompositionStage.DESPAWNED) {
                corpse.items.clear()
                corpse.copper = 0L
                corpseRepository.remove(corpse.corpseId)
                despawned.add(corpse)
                terminal?.sendToRoom(
                    corpse.roomId,
                    listOf("The skeletal remains of ${corpse.ownerName} crumble to dust." to MudColorRole.ROOM_NOTICE),
                    category = "room",
                )
            } else {
                corpseRepository.save(corpse)
                terminal?.sendToRoom(
                    corpse.roomId,
                    listOf("The corpse of ${corpse.ownerName} is now ${newStage.displayAdjective}." to MudColorRole.ROOM_NOTICE),
                    category = "room",
                )
            }
        }

        return CorpseTickResult(
            stageTransitions = transitions,
            despawnedCorpses = despawned,
        )
    }

    /**
     * Evaluates whether [looterSessionId] is permitted to loot [corpse] under the realm's PvP and
     * PvE corpse loot protection configuration (F-024.2).
     *
     * @param looterSessionId Session ID of the player attempting to loot.
     * @param corpse Target [PlayerCorpse].
     * @return `true` if looting is permitted, `false` if blocked by PvE loot protection.
     */
    fun canLootCorpse(
        looterSessionId: String,
        corpse: PlayerCorpse,
        realmId: Int? = null,
        looterPlayerId: java.util.UUID? = null,
    ): Boolean {
        if (!corpse.isActive) return false
        if (looterSessionId == corpse.ownerSessionId) return true
        if (looterPlayerId != null && corpse.ownerPlayerId != null && looterPlayerId == corpse.ownerPlayerId) return true
        if (looterSessionId in corpse.authorizedSessionIds) return true
        // When multi-realm ruleset service is wired (F-049.5), enforce the realm's corpse robbing toggle
        if (realmRulesetService != null && realmId != null) {
            return realmRulesetService.isCorpseRobbingAllowed(realmId)
        }
        // On PvE realms with loot protection enabled, block non-owners
        if (!realmConfig.pvpEnabled && realmConfig.corpseLootProtection) {
            return false
        }
        return true
    }

    /**
     * Authorizes another player session to loot or reclaim the owner's corpse.
     *
     * @param ownerSessionId Session ID of the corpse owner.
     * @param corpseId Identifier of the corpse.
     * @param targetSessionId Session ID being granted access.
     * @return `true` if the corpse exists, belongs to [ownerSessionId], and authorization was recorded.
     */
    fun authorizeLooter(ownerSessionId: String, corpseId: String, targetSessionId: String): Boolean {
        val corpse = corpseRepository.findById(corpseId) ?: return false
        if (!corpse.isActive || corpse.ownerSessionId != ownerSessionId) return false
        corpse.authorizedSessionIds.add(targetSessionId)
        corpseRepository.save(corpse)
        return true
    }

    /**
     * Attempts to loot a single item matching [itemQuery] from [corpseId] into [looter]'s inventory.
     *
     * @param looter The player attempting to loot.
     * @param corpseId Target corpse ID.
     * @param itemQuery Item name or partial name query.
     * @return [CorpseLootResult] describing success, denial, or not-found.
     */
    fun lootItemFromCorpse(
        looter: PlayerCharacter,
        corpseId: String,
        itemQuery: String,
    ): CorpseLootResult {
        val corpse = corpseRepository.findById(corpseId)
            ?: return CorpseLootResult.NotFound("That corpse is no longer here.")
        if (!corpse.isActive || corpse.roomId != looter.roomId) {
            return CorpseLootResult.NotFound("That corpse is not in this room.")
        }
        if (!canLootCorpse(looter.sessionId, corpse, looter.realmId, looter.persistedPlayerId)) {
            return CorpseLootResult.Denied("Corpse loot protection prevents you from looting ${corpse.ownerName}'s corpse.")
        }

        val query = itemQuery.trim()
        if (query.isEmpty()) {
            return CorpseLootResult.NotFound("Specify which item you want to loot.")
        }

        synchronized(corpse) {
            val idx = corpse.items.indexOfFirst { it.template.name.equals(query, ignoreCase = true) }
                .takeIf { it >= 0 }
                ?: corpse.items.indexOfFirst { it.template.name.contains(query, ignoreCase = true) }
            if (idx < 0) {
                return CorpseLootResult.NotFound("You don't see '$query' on ${corpse.displayName()}.")
            }
            val taken = corpse.items.removeAt(idx)
            looter.inventory.add(taken)
            corpseRepository.save(corpse)
            return CorpseLootResult.Success(item = taken)
        }
    }

    /**
     * Attempts to loot all remaining coins from [corpseId] into [looter]'s purse.
     *
     * @param looter The player attempting to loot coins.
     * @param corpseId Target corpse ID.
     * @return [CorpseLootResult] describing success, denial, or not-found.
     */
    fun lootCopperFromCorpse(
        looter: PlayerCharacter,
        corpseId: String,
    ): CorpseLootResult {
        val corpse = corpseRepository.findById(corpseId)
            ?: return CorpseLootResult.NotFound("That corpse is no longer here.")
        if (!corpse.isActive || corpse.roomId != looter.roomId) {
            return CorpseLootResult.NotFound("That corpse is not in this room.")
        }
        if (!canLootCorpse(looter.sessionId, corpse, looter.realmId, looter.persistedPlayerId)) {
            return CorpseLootResult.Denied("Corpse loot protection prevents you from looting ${corpse.ownerName}'s corpse.")
        }

        synchronized(corpse) {
            val amount = corpse.copper
            if (amount <= 0L) {
                return CorpseLootResult.NotFound("There are no coins left on ${corpse.displayName()}.")
            }
            corpse.copper = 0L
            looter.totalCopper += amount
            corpseRepository.save(corpse)
            return CorpseLootResult.Success(copper = amount)
        }
    }

    /**
     * Sets or updates a player's default corpse password, automatically applied to future corpses (F-024.4).
     *
     * @param ownerSessionId Session ID of the player.
     * @param password Non-blank password string.
     * @return `true` if saved, `false` if [password] was blank.
     */
    fun setDefaultCorpsePassword(ownerSessionId: String, password: String): Boolean {
        val trimmed = password.trim()
        if (trimmed.isEmpty()) return false
        defaultCorpsePasswordHashes[ownerSessionId] = hashPassword(trimmed)
        return true
    }

    /**
     * Sets or updates the corpse password on a specific active corpse owned by [ownerSessionId] (F-024.4).
     *
     * @param ownerSessionId Session ID of the corpse owner.
     * @param corpseId Target corpse ID.
     * @param password Non-blank password string.
     * @return `true` if updated, `false` if the corpse is missing, inactive, not owned, or password is blank.
     */
    fun setCorpsePassword(ownerSessionId: String, corpseId: String, password: String): Boolean {
        val trimmed = password.trim()
        if (trimmed.isEmpty()) return false
        val corpse = corpseRepository.findById(corpseId) ?: return false
        if (!corpse.isActive || corpse.ownerSessionId != ownerSessionId) return false
        corpse.passwordHash = hashPassword(trimmed)
        corpseRepository.save(corpse)
        return true
    }

    /**
     * Reclaims a decomposing corpse before it despawns, restoring all remaining items and coins
     * to [player] and removing the corpse from the world (F-024.4).
     *
     * If a corpse password has been set, [password] must match the stored hash.
     * If no password is set, only the corpse owner or an authorized session may reclaim it.
     *
     * @param player The player attempting to reclaim the corpse.
     * @param corpseId Target corpse ID.
     * @param password Optional corpse password.
     * @return [CorpseReclaimResult] describing restored items/coins, denial, or not-found.
     */
    fun reclaimCorpse(
        player: PlayerCharacter,
        corpseId: String,
        password: String? = null,
    ): CorpseReclaimResult {
        val corpse = corpseRepository.findById(corpseId)
            ?: return CorpseReclaimResult.NotFound("That corpse has already decomposed or does not exist.")
        if (!corpse.isActive) {
            return CorpseReclaimResult.NotFound("That corpse can no longer be reclaimed.")
        }
        if (corpse.roomId != player.roomId) {
            return CorpseReclaimResult.NotFound("You must be in the same room as the corpse to reclaim it.")
        }

        val requiredHash = corpse.passwordHash
        if (requiredHash != null) {
            val provided = password?.trim()
            if (provided.isNullOrEmpty() || hashPassword(provided) != requiredHash) {
                return CorpseReclaimResult.Denied("Invalid corpse password.")
            }
        } else {
            val isOwnerOrAuthorized = player.sessionId == corpse.ownerSessionId ||
                (player.persistedPlayerId != null && player.persistedPlayerId == corpse.ownerPlayerId) ||
                player.sessionId in corpse.authorizedSessionIds
            if (!isOwnerOrAuthorized) {
                return CorpseReclaimResult.Denied("You are not authorized to reclaim ${corpse.ownerName}'s corpse.")
            }
        }

        synchronized(corpse) {
            if (!corpse.isActive) {
                return CorpseReclaimResult.NotFound("That corpse has already been reclaimed.")
            }
            val restoredItems = corpse.items.toList()
            val restoredCopper = corpse.copper
            player.inventory.addAll(restoredItems)
            player.totalCopper += restoredCopper
            corpse.items.clear()
            corpse.copper = 0L
            corpse.reclaimed = true
            corpseRepository.remove(corpse.corpseId)

            return CorpseReclaimResult.Success(
                corpse = corpse,
                restoredItems = restoredItems,
                restoredCopper = restoredCopper,
            )
        }
    }

    /**
     * Lists all active corpses currently in [roomId].
     */
    fun getCorpsesInRoom(roomId: String): List<PlayerCorpse> = corpseRepository.findByRoom(roomId)

    /**
     * Finds the nearest graveyard room to [deathRoomId] using bounded BFS over room exits,
     * falling back to a world search for graveyard rooms (preferring the same map) and finally
     * to [fallbackRoomId] if no graveyard room exists in the world repository.
     *
     * @param deathRoomId Room ID where the player died.
     * @param fallbackRoomId Safe fallback room ID (typically `player.deathRoomId`).
     * @return Room ID of the resolved respawn location.
     */
    fun findNearestGraveyardRoom(deathRoomId: String, fallbackRoomId: String): String {
        val startRoom = worldRepository.getRoom(deathRoomId)
        if (startRoom != null) {
            if (isGraveyardRoom(startRoom)) return startRoom.id

            val visited = HashSet<String>()
            val queue = ArrayDeque<Pair<RoomData, Int>>()
            visited.add(startRoom.id)
            queue.add(startRoom to 0)

            while (queue.isNotEmpty() && visited.size < MAX_GRAVEYARD_BFS_NODES) {
                val (current, depth) = queue.removeFirst()
                if (depth >= MAX_GRAVEYARD_BFS_DEPTH) continue

                for (exit in current.exits.values) {
                    if (!visited.add(exit.targetRoomId)) continue
                    val neighbor = worldRepository.getRoom(exit.targetRoomId) ?: continue
                    if (isGraveyardRoom(neighbor)) {
                        return neighbor.id
                    }
                    queue.add(neighbor to (depth + 1))
                }
            }
        }

        // Secondary fallback: query world repository for any graveyard room, preferring same map
        val candidates = worldRepository.searchRooms(GRAVEYARD_KEYWORD, GRAVEYARD_SEARCH_MAX_RESULTS)
            .filter { isGraveyardRoom(it) }
        if (candidates.isNotEmpty()) {
            val deathMap = startRoom?.mapNumber
            return candidates.firstOrNull { it.mapNumber == deathMap }?.id ?: candidates.first().id
        }

        return fallbackRoomId
    }

    private fun isGraveyardRoom(room: RoomData): Boolean =
        room.biome.equals(GRAVEYARD_BIOME, ignoreCase = true) ||
            room.name.contains(GRAVEYARD_KEYWORD, ignoreCase = true) ||
            room.name.contains(CEMETERY_KEYWORD, ignoreCase = true)

    private fun isExemptFromDeathDrop(item: ItemInstance): Boolean =
        item.template.isLoyal || item.template.isNotDroppable

    private fun computeStage(corpse: PlayerCorpse, nowEpochMs: Long): CorpseDecompositionStage {
        val totalDuration = (corpse.decomposeAtEpochMs - corpse.createdAtEpochMs).coerceAtLeast(1L)
        val elapsed = (nowEpochMs - corpse.createdAtEpochMs).coerceAtLeast(0L)
        val fraction = elapsed.toDouble() / totalDuration.toDouble()
        return when {
            fraction >= DESPAWNED_STAGE_FRACTION -> CorpseDecompositionStage.DESPAWNED
            fraction >= SKELETAL_STAGE_FRACTION -> CorpseDecompositionStage.SKELETAL
            fraction >= DECAYING_STAGE_FRACTION -> CorpseDecompositionStage.DECAYING
            else -> CorpseDecompositionStage.FRESH
        }
    }

    private fun hashPassword(plain: String): String {
        val digest = MessageDigest.getInstance(PASSWORD_HASH_ALGORITHM).digest(plain.toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }
}
