package com.mudreimagined.features.combat

import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.realm.RealmSchemaResolver
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Sequential decomposition stages of a [PlayerCorpse] from spawn until despawn (F-024.1).
 *
 * @property displayAdjective Human-readable descriptor used when rendering the corpse in a room.
 */
enum class CorpseDecompositionStage(val displayAdjective: String) {
    FRESH("fresh"),
    DECAYING("decaying"),
    SKELETAL("skeletal"),
    DESPAWNED("despawned"),
}

/**
 * Represents a player's corpse left behind in a room upon death, holding dropped non-loyal gear and coins.
 *
 * @property corpseId Unique identifier for this corpse instance.
 * @property ownerSessionId Session ID of the deceased player who owns the corpse.
 * @property ownerName Character name of the deceased player.
 * @property roomId Room ID where the player died and the corpse resides.
 * @property createdAtEpochMs Epoch timestamp (ms) when the corpse was spawned.
 * @property decomposeAtEpochMs Epoch timestamp (ms) when the corpse finishes decomposing and despawns.
 * @property stage Current [CorpseDecompositionStage].
 * @property items Remaining dropped non-loyal items inside the corpse.
 * @property copper Remaining dropped coins (in total copper) inside the corpse.
 * @property passwordHash Optional SHA-256 hash of a corpse password protecting reclaim (F-024.4).
 * @property authorizedSessionIds Session IDs explicitly authorized by the owner to loot/reclaim.
 * @property reclaimed Whether the corpse has already been reclaimed before despawning.
 */
data class PlayerCorpse(
    val corpseId: String = UUID.randomUUID().toString().take(CORPSE_ID_LENGTH),
    val ownerSessionId: String,
    val ownerName: String,
    val roomId: String,
    val createdAtEpochMs: Long,
    val decomposeAtEpochMs: Long,
    var stage: CorpseDecompositionStage = CorpseDecompositionStage.FRESH,
    val items: MutableList<ItemInstance> = mutableListOf(),
    var copper: Long = 0L,
    var passwordHash: String? = null,
    val authorizedSessionIds: MutableSet<String> = ConcurrentHashMap.newKeySet(),
    var reclaimed: Boolean = false,
    var dbId: Int? = null,
    val ownerPlayerId: UUID? = null,
    val realmSchema: String = RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA,
) {
    /**
     * Returns true when the corpse is still active in the world (neither despawned nor reclaimed).
     */
    val isActive: Boolean
        get() = !reclaimed && stage != CorpseDecompositionStage.DESPAWNED

    /**
     * Formatted room display description reflecting the current decomposition stage.
     */
    fun displayName(): String = "the ${stage.displayAdjective} corpse of $ownerName"

    companion object {
        private const val CORPSE_ID_LENGTH = 8
    }
}

/**
 * Outcome summary of processing a player's death, gear pile, XP/life penalty, and graveyard respawn.
 *
 * @property corpse The spawned [PlayerCorpse] in the death room.
 * @property droppedItems Non-loyal items moved from the player onto the corpse.
 * @property retainedLoyalItems Loyal or non-droppable items kept on the player.
 * @property droppedCopper Total carried copper moved onto the corpse.
 * @property respawnRoomId Room ID where the player was respawned (nearest graveyard or fallback).
 * @property experienceLost Amount of experience lost due to death.
 * @property remainingLives Player's remaining lives after applying the death penalty.
 */
data class PlayerDeathResult(
    val corpse: PlayerCorpse,
    val droppedItems: List<ItemInstance>,
    val retainedLoyalItems: List<ItemInstance>,
    val droppedCopper: Long,
    val respawnRoomId: String,
    val experienceLost: Long,
    val remainingLives: Int,
)

/**
 * Outcome of an attempt to loot an item or coins from a [PlayerCorpse].
 */
sealed class CorpseLootResult {
    /**
     * Loot succeeded and transferred [item] and/or [copper] to the looter.
     */
    data class Success(
        val item: ItemInstance? = null,
        val copper: Long = 0L,
    ) : CorpseLootResult()

    /**
     * Loot was blocked by realm PvE protection or ownership rules.
     */
    data class Denied(val reason: String) : CorpseLootResult()

    /**
     * Target corpse or requested item/coins could not be found.
     */
    data class NotFound(val reason: String) : CorpseLootResult()
}

/**
 * Outcome of an attempt to reclaim a decomposing [PlayerCorpse].
 */
sealed class CorpseReclaimResult {
    /**
     * Reclaim succeeded, restoring remaining items and coins to the player.
     */
    data class Success(
        val corpse: PlayerCorpse,
        val restoredItems: List<ItemInstance>,
        val restoredCopper: Long,
    ) : CorpseReclaimResult()

    /**
     * Reclaim was rejected due to missing/invalid password or lack of authorization.
     */
    data class Denied(val reason: String) : CorpseReclaimResult()

    /**
     * Target corpse does not exist, is in another room, or has already decomposed/been reclaimed.
     */
    data class NotFound(val reason: String) : CorpseReclaimResult()
}

/**
 * Summary of corpse decomposition updates produced by a single decomposition tick.
 *
 * @property stageTransitions Pairs of corpses and the new stage they transitioned into.
 * @property despawnedCorpses Corpses that reached [CorpseDecompositionStage.DESPAWNED] and were removed.
 */
data class CorpseTickResult(
    val stageTransitions: List<Pair<PlayerCorpse, CorpseDecompositionStage>>,
    val despawnedCorpses: List<PlayerCorpse>,
)

/**
 * Persistence/storage abstraction for active [PlayerCorpse] records.
 */
interface CorpseRepository {
    /**
     * Stores or updates a [PlayerCorpse].
     */
    fun save(corpse: PlayerCorpse)

    /**
     * Retrieves an active corpse by its [corpseId], or null if not found.
     */
    fun findById(corpseId: String): PlayerCorpse?

    /**
     * Returns all active corpses currently located in [roomId].
     */
    fun findByRoom(roomId: String): List<PlayerCorpse>

    /**
     * Returns all active corpses owned by [ownerSessionId].
     */
    fun findByOwner(ownerSessionId: String): List<PlayerCorpse>

    /**
     * Returns all active corpses across the realm.
     */
    fun findAll(): List<PlayerCorpse>

    /**
     * Removes a corpse by [corpseId] and returns it if present.
     */
    fun remove(corpseId: String): PlayerCorpse?
}

/**
 * Thread-safe in-memory implementation of [CorpseRepository].
 */
class InMemoryCorpseRepository : CorpseRepository {
    private val corpsesById = ConcurrentHashMap<String, PlayerCorpse>()

    override fun save(corpse: PlayerCorpse) {
        corpsesById[corpse.corpseId] = corpse
    }

    override fun findById(corpseId: String): PlayerCorpse? = corpsesById[corpseId]

    override fun findByRoom(roomId: String): List<PlayerCorpse> =
        corpsesById.values.filter { it.roomId == roomId && it.isActive }

    override fun findByOwner(ownerSessionId: String): List<PlayerCorpse> =
        corpsesById.values.filter { it.ownerSessionId == ownerSessionId && it.isActive }

    override fun findAll(): List<PlayerCorpse> = corpsesById.values.toList()

    override fun remove(corpseId: String): PlayerCorpse? = corpsesById.remove(corpseId)
}
