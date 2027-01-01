package com.mudreimagined.features.realm

import java.util.UUID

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
    val realmId: Int? = null,
    val realmSlug: String? = null,
    val realmSchema: String? = null,
) {
    companion object {
        const val DEFAULT_SPAWN_MAP_ID = 1
        const val DEFAULT_SPAWN_ROOM_ID = 2140
        const val DEFAULT_STARTING_LIVES = 9
    }
}

/**
 * Severity level for a pre-flight `import.*` schema validation finding (F-041.1).
 */
enum class ImportValidationSeverity {
    ERROR,
    WARNING,
}

/**
 * Category classifying a pre-flight `import.*` schema validation issue (F-041.1).
 */
enum class ImportValidationCategory {
    MISSING_TABLE,
    MISSING_COLUMN,
    MALFORMED_KEY,
    ORPHANED_REFERENCE,
}

/**
 * Individual issue discovered while validating the legacy `import.*` staging schema (F-041.1).
 *
 * @property severity Blocking [ImportValidationSeverity.ERROR] or non-blocking [ImportValidationSeverity.WARNING].
 * @property category Classification of the issue.
 * @property tableName Legacy `import.*` table name where the issue was found.
 * @property columnName Optional column name associated with the issue.
 * @property affectedCount Number of malformed or orphaned rows detected (0 for structural table/column checks).
 * @property message Human-readable diagnostic description.
 */
data class ImportValidationIssue(
    val severity: ImportValidationSeverity,
    val category: ImportValidationCategory,
    val tableName: String,
    val columnName: String? = null,
    val affectedCount: Int = 0,
    val message: String,
)

/**
 * Structured pre-flight validation report for the legacy `import.*` schema (F-041.1).
 *
 * @property checkedTables Total number of expected `import.*` tables inspected.
 * @property issues All blocking errors and non-blocking warnings discovered during validation.
 */
data class ImportValidationReport(
    val checkedTables: Int,
    val issues: List<ImportValidationIssue>,
) {
    /** Blocking errors that prevent running the `import -> content` pipeline safely. */
    val errors: List<ImportValidationIssue>
        get() = issues.filter { it.severity == ImportValidationSeverity.ERROR }

    /** Non-blocking warnings (e.g., missing optional tables or orphaned legacy foreign references). */
    val warnings: List<ImportValidationIssue>
        get() = issues.filter { it.severity == ImportValidationSeverity.WARNING }

    /** True when one or more blocking errors were detected. */
    val hasBlockingErrors: Boolean
        get() = errors.isNotEmpty()

    /** True when validation passed with zero blocking errors. */
    val isValid: Boolean
        get() = !hasBlockingErrors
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
    val roomsCount: Int = 0,
    val roomExitsCount: Int = 0,
    val roomPlacedItemsCount: Int = 0,
    val shopsCount: Int = 0,
    val shopItemsCount: Int = 0,
    val textBlocksCount: Int = 0,
    val actionsCount: Int = 0,
)

/**
 * Summary report returned after generating a fresh realm (F-036.1 & F-041.3).
 *
 * When `runImportPipeline = true` and pre-flight validation detects blocking errors, [aborted] is `true`,
 * [validationReport] contains the blocking errors, [importReport] is `null`, and no `content.*` or `state.*`
 * tables are modified.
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
    val hydratedShopItems: Int = 0,
    val hydratedShopItemLocations: Int = 0,
    val hydratedMobItemLocations: Int = 0,
    val importReport: ImportPipelineReport? = null,
    val validationReport: ImportValidationReport? = null,
    val aborted: Boolean = false,
) {
    companion object {
        private const val ZERO_COUNT = 0

        /**
         * Creates an aborted [RealmGenerationReport] carrying the blocking [validationReport].
         */
        fun aborted(validationReport: ImportValidationReport): RealmGenerationReport =
            RealmGenerationReport(
                preservedAccounts = ZERO_COUNT,
                refreshedPlayers = ZERO_COUNT,
                hydratedRooms = ZERO_COUNT,
                hydratedRoomCurrencies = ZERO_COUNT,
                hydratedShops = ZERO_COUNT,
                hydratedMobs = ZERO_COUNT,
                hydratedMobCurrencies = ZERO_COUNT,
                hydratedGroundItems = ZERO_COUNT,
                importReport = null,
                validationReport = validationReport,
                aborted = true,
            )
    }
}

/**
 * Records a player diverted to the nearest valid graveyard during a live content update (F-036.3).
 */
data class PlayerDiversion(
    val playerId: UUID,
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
    val playerId: UUID?,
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
    val stateShopItemsCount: Int = 0,
)
