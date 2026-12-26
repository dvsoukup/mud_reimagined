package com.mudreimagined.features.world.tick

import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.monsters.MonsterInstance
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.RoomSecretsService
import java.util.concurrent.ConcurrentHashMap

/**
 * Defines a static placed item that belongs in a room and respawns on room reset intervals
 * whenever fewer than [maxCount] copies remain on the ground.
 *
 * @property roomId Room identifier where the item is placed.
 * @property itemTemplateId Template ID in [ItemCatalogRepository] to instantiate.
 * @property maxCount Maximum simultaneous copies of this placed item allowed in the room.
 * @property respawnIntervalMs Minimum milliseconds between respawns for this placement.
 */
data class PlacedRoomItem(
    val roomId: String,
    val itemTemplateId: Int,
    val maxCount: Int = DEFAULT_MAX_COUNT,
    val respawnIntervalMs: Long = DEFAULT_RESPAWN_INTERVAL_MS,
) {
    companion object {
        const val DEFAULT_MAX_COUNT = 1
        const val DEFAULT_RESPAWN_INTERVAL_MS = 180_000L
    }
}

/**
 * Tracks mutable open/unlocked state for a room door so [RoomResetService] can close
 * and relock it after the configured reset interval.
 *
 * @property roomId Room identifier containing the door.
 * @property direction Exit direction (`N`, `S`, `E`, `W`, etc.).
 * @property isOpen Whether the door is currently open.
 * @property isUnlocked Whether the door is currently unlocked.
 * @property openedAtMs Epoch timestamp when the door was last opened or unlocked.
 */
data class DoorRuntimeState(
    val roomId: String,
    val direction: String,
    var isOpen: Boolean = false,
    var isUnlocked: Boolean = false,
    var openedAtMs: Long = 0L,
)

/**
 * Configurable thresholds and caps for [RoomResetService].
 *
 * @property groundItemDecayMs Age in milliseconds before temporary dropped items decay.
 * @property doorResetMs Age in milliseconds before opened/unlocked doors close and relock.
 * @property secretExitResetMs Age in milliseconds before revealed secret exits re-conceal.
 * @property roomSpawnCap Maximum alive monsters allowed in a single room.
 * @property areaSpawnCap Maximum alive monsters allowed across an entire map/area.
 */
data class RoomResetConfig(
    val groundItemDecayMs: Long = DEFAULT_GROUND_ITEM_DECAY_MS,
    val doorResetMs: Long = DEFAULT_DOOR_RESET_MS,
    val secretExitResetMs: Long = DEFAULT_SECRET_EXIT_RESET_MS,
    val roomSpawnCap: Int = MonsterService.DEFAULT_ROOM_SPAWN_CAP,
    val areaSpawnCap: Int = MonsterService.DEFAULT_AREA_SPAWN_CAP,
) {
    companion object {
        const val DEFAULT_GROUND_ITEM_DECAY_MS = 300_000L
        const val DEFAULT_DOOR_RESET_MS = 180_000L
        const val DEFAULT_SECRET_EXIT_RESET_MS = 300_000L
    }
}

/**
 * Summary of maintenance work performed during a single [RoomResetService.processRoomReset] cycle.
 *
 * @property decayedItemCount Total temporary ground items removed due to age decay.
 * @property respawnedPlacedItemCount Total placed room items respawned onto room floors.
 * @property resetDoorCount Total open/unlocked doors closed and relocked.
 * @property resetSecretExitCount Total revealed secret exits re-concealed.
 * @property respawnedMonsters Monsters spawned during this reset cycle.
 */
data class RoomResetReport(
    val decayedItemCount: Int,
    val respawnedPlacedItemCount: Int,
    val resetDoorCount: Int,
    val resetSecretExitCount: Int,
    val respawnedMonsters: List<MonsterInstance>,
)

/**
 * Periodic room reset and live world maintenance processor (F-009):
 * - Decays expired temporary dropped items while preserving permanent/placed items.
 * - Respawns configured placed room items when missing and their respawn interval has elapsed.
 * - Resets opened/unlocked doors and revealed secret exits after reset intervals.
 * - Processes monster respawns respecting each monster's `regenTimeSeconds` and room/area spawn caps.
 *
 * @property groundRepository Live room ground item storage.
 * @property itemCatalog Static item template catalog for respawning placed items.
 * @property roomSecretsService Secret exit state tracker for periodic re-concealment.
 * @property monsterService Live monster registry for capped respawn processing.
 * @property config Configurable decay, reset, and spawn cap settings.
 */
class RoomResetService(
    private val groundRepository: RoomGroundRepository,
    private val itemCatalog: ItemCatalogRepository,
    private val roomSecretsService: RoomSecretsService,
    private val monsterService: MonsterService,
    private val config: RoomResetConfig = RoomResetConfig(),
) {
    private val placedItems = ConcurrentHashMap<String, PlacedRoomItem>()
    private val lastPlacedRespawnAtMs = ConcurrentHashMap<String, Long>()
    private val doorStates = ConcurrentHashMap<String, DoorRuntimeState>()

    /**
     * Registers a placed room item definition for periodic respawning.
     *
     * @param placed Placement definition specifying room, item template, max count, and interval.
     */
    fun registerPlacedItem(placed: PlacedRoomItem) {
        val key = placedItemKey(placed.roomId, placed.itemTemplateId)
        placedItems[key] = placed
    }

    /**
     * Records that a door in [roomId] leading [direction] was opened and/or unlocked at [nowMs].
     *
     * @param roomId Room identifier containing the door.
     * @param direction Exit direction (`N`, `S`, `E`, `W`, etc.).
     * @param unlocked Whether the door was also unlocked.
     * @param nowMs Current epoch timestamp in milliseconds.
     */
    fun markDoorOpened(
        roomId: String,
        direction: String,
        unlocked: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val normalizedDir = direction.trim().uppercase()
        val key = doorKey(roomId, normalizedDir)
        doorStates[key] = DoorRuntimeState(
            roomId = roomId.trim(),
            direction = normalizedDir,
            isOpen = true,
            isUnlocked = unlocked,
            openedAtMs = nowMs,
        )
    }

    /**
     * Returns whether the door at [roomId]/[direction] is currently open.
     *
     * @param roomId Room identifier.
     * @param direction Exit direction.
     * @return `true` if open, `false` if closed or untracked.
     */
    fun isDoorOpen(roomId: String, direction: String): Boolean =
        doorStates[doorKey(roomId, direction)]?.isOpen == true

    /**
     * Returns whether the door at [roomId]/[direction] is currently unlocked.
     *
     * @param roomId Room identifier.
     * @param direction Exit direction.
     * @return `true` if unlocked, `false` if locked or untracked.
     */
    fun isDoorUnlocked(roomId: String, direction: String): Boolean =
        doorStates[doorKey(roomId, direction)]?.isUnlocked == true

    /**
     * Executes a full room maintenance and reset pass at [nowMs]:
     * 1. Decays expired temporary ground items (preserving permanent items).
     * 2. Respawns missing placed room items whose respawn interval has elapsed.
     * 3. Closes and relocks expired open doors.
     * 4. Re-conceals expired revealed secret exits.
     * 5. Processes due monster respawns respecting room and area spawn caps.
     *
     * @param nowMs Current epoch timestamp in milliseconds.
     * @return [RoomResetReport] summarizing all changes applied.
     */
    fun processRoomReset(nowMs: Long = System.currentTimeMillis()): RoomResetReport {
        val decayedByRoom = groundRepository.removeExpiredTemporaryItems(
            nowMs = nowMs,
            maxAgeMs = config.groundItemDecayMs,
        )
        val decayedCount = decayedByRoom.values.sumOf { it.size }
        val respawnedPlacedCount = processPlacedItemRespawns(nowMs)
        val resetDoorsCount = processDoorResets(nowMs)
        val resetSecretsCount = roomSecretsService.resetRevealedExitsOlderThan(
            maxAgeMs = config.secretExitResetMs,
            nowMs = nowMs,
        )
        val respawnedMonsters = monsterService.processRespawns(
            nowMs = nowMs,
            roomSpawnCap = config.roomSpawnCap,
            areaSpawnCap = config.areaSpawnCap,
        )

        return RoomResetReport(
            decayedItemCount = decayedCount,
            respawnedPlacedItemCount = respawnedPlacedCount,
            resetDoorCount = resetDoorsCount,
            resetSecretExitCount = resetSecretsCount,
            respawnedMonsters = respawnedMonsters,
        )
    }

    private fun processPlacedItemRespawns(nowMs: Long): Int {
        var respawned = 0
        for ((key, placed) in placedItems) {
            val state = groundRepository.getOrCreate(placed.roomId)
            val currentCount = synchronized(state) {
                state.items.count { it.template.id == placed.itemTemplateId }
            }
            if (currentCount >= placed.maxCount) continue

            val lastRespawn = lastPlacedRespawnAtMs[key] ?: NO_PREVIOUS_RESPAWN_MS
            if (lastRespawn > NO_PREVIOUS_RESPAWN_MS && (nowMs - lastRespawn) < placed.respawnIntervalMs) {
                continue
            }

            val instance = itemCatalog.createInstance(placed.itemTemplateId)?.copy(isPermanent = true)
            if (instance != null) {
                groundRepository.addItem(placed.roomId, instance, nowMs)
                lastPlacedRespawnAtMs[key] = nowMs
                respawned++
            }
        }
        return respawned
    }

    private fun processDoorResets(nowMs: Long): Int {
        var resetCount = 0
        for ((_, state) in doorStates) {
            if (!state.isOpen && !state.isUnlocked) continue
            if ((nowMs - state.openedAtMs) >= config.doorResetMs) {
                state.isOpen = false
                state.isUnlocked = false
                resetCount++
            }
        }
        return resetCount
    }

    private fun placedItemKey(roomId: String, templateId: Int): String =
        "${roomId.trim()}:$templateId"

    private fun doorKey(roomId: String, direction: String): String =
        "${roomId.trim()}:${direction.trim().uppercase()}"

    companion object {
        private const val NO_PREVIOUS_RESPAWN_MS = 0L
    }
}
