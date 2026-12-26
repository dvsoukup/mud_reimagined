package com.mudreimagined.features.realm

/**
 * Configuration options controlling fresh realm generation (F-036.1).
 *
 * @property runImportPipeline If true, runs the `import.* -> content.*` normalization pipeline before hydrating `state.*`.
 * @property resetPlayersToSpawn If true, resets existing players to the starter spawn room and full vitals while preserving `state.accounts`.
 * @property defaultSpawnMapId Starter map number for fresh/reset players (defaults to Silvermere map 1).
 * @property defaultSpawnRoomId Starter room number for fresh/reset players (defaults to Silvermere East Gate 1382).
 */
data class RealmGenerationOptions(
    val runImportPipeline: Boolean = false,
    val resetPlayersToSpawn: Boolean = true,
    val defaultSpawnMapId: Int = DEFAULT_SPAWN_MAP_ID,
    val defaultSpawnRoomId: Int = DEFAULT_SPAWN_ROOM_ID,
) {
    companion object {
        const val DEFAULT_SPAWN_MAP_ID = 1
        const val DEFAULT_SPAWN_ROOM_ID = 1382
        const val DEFAULT_STARTING_LIVES = 9
    }
}

/**
 * Summary counts returned after running the `import.* -> content.*` sifting and normalization pipeline.
 */
data class ImportPipelineReport(
    val combatMessagesCount: Int,
    val monsterMessagesCount: Int,
    val spellMessagesCount: Int,
    val itemMessagesCount: Int,
    val systemMessagesCount: Int,
    val castedSpellsCount: Int,
    val abilitiesCount: Int,
)

/**
 * Summary report returned after generating a fresh realm (F-036.1).
 */
data class RealmGenerationReport(
    val preservedAccounts: Int,
    val refreshedPlayers: Int,
    val hydratedRooms: Int,
    val hydratedRoomCurrencies: Int,
    val hydratedShops: Int,
    val hydratedMobs: Int,
    val hydratedMobCurrencies: Int,
    val hydratedGroundItems: Int,
    val importReport: ImportPipelineReport? = null,
)

/**
 * Records a player diverted to the nearest valid graveyard during a live content update (F-036.3).
 */
data class PlayerDiversion(
    val playerId: Int,
    val playerName: String,
    val previousMapId: Int,
    val previousRoomId: Int,
    val graveyardMapId: Int,
    val graveyardRoomId: Int,
    val graveyardName: String,
)

/**
 * Action taken when reconciling an item instance against updated `content.items` definitions (F-036.3).
 */
enum class ItemReconciliationAction {
    REMOVED_DELETED_ITEM,
    UNWORN_INCOMPATIBLE,
    USES_CLAMPED,
}

/**
 * Records a single item reconciliation adjustment made during a live content update (F-036.3).
 */
data class ItemReconciliationEntry(
    val playerId: Int?,
    val itemStateId: Int,
    val itemTypeId: Int,
    val itemName: String,
    val action: ItemReconciliationAction,
    val reason: String,
)

/**
 * Summary report returned after applying a non-destructive live content update (F-036.2 & F-036.3).
 */
data class LiveContentUpdateReport(
    val roomsAdded: Int,
    val roomsRemoved: Int,
    val shopsAdded: Int,
    val shopsRemoved: Int,
    val mobsRemoved: Int,
    val npcsSpawned: Int,
    val playersDiverted: List<PlayerDiversion>,
    val itemsReconciled: List<ItemReconciliationEntry>,
)

/**
 * High-level diagnostic snapshot of `content.*` and `state.*` counts.
 */
data class RealmStatusReport(
    val accountsCount: Int,
    val playersCount: Int,
    val stateRoomsCount: Int,
    val stateMobsCount: Int,
    val stateItemsCount: Int,
    val stateShopsCount: Int,
    val contentRoomsCount: Int,
    val contentSpellsCount: Int,
    val contentAbilitiesCount: Int,
    val messagesCombatCount: Int,
    val messagesMonstersCount: Int,
    val messagesSpellsCount: Int,
    val messagesItemsCount: Int,
)
