package com.mudreimagined.features.realm

import com.mudreimagined.features.messages.MessageCatalogRepository
import org.slf4j.LoggerFactory

/**
 * Domain service orchestrating F-036 Realm Generation, F-041 legacy `import.*` validation and
 * repeatable `import -> content` normalization, and non-destructive Live Content Updates.
 */
interface RealmService {
    /**
     * Runs pre-flight validation on the legacy `import.*` staging schema (F-041.1).
     */
    fun validateImportSchema(): ImportValidationReport

    /**
     * Runs the repeatable `import.* -> content.*` normalization pipeline and reloads in-memory catalogs.
     */
    fun runImportToContent(): ImportPipelineReport

    /**
     * Hydrates fresh `state.*` world data from `content.*` while preserving `state.accounts` (F-036.1).
     * When `options.runImportPipeline` is `true`, orchestrates the full 3-stage F-041.3 pipeline:
     * `validateImportSchema()` -> `runImportToContentPipeline()` -> `generateFreshRealm()`.
     */
    fun generateFreshRealm(options: RealmGenerationOptions = RealmGenerationOptions()): RealmGenerationReport

    /**
     * Convenience overload to generate a fresh realm with [runImportFirst] controlling whether
     * pre-flight validation and `import -> content` normalization execute before state hydration (F-041.3).
     */
    fun generateFreshRealm(runImportFirst: Boolean): RealmGenerationReport =
        generateFreshRealm(RealmGenerationOptions(runImportPipeline = runImportFirst))

    /**
     * Applies non-destructive live content updates (F-036.2 & F-036.3).
     */
    fun applyLiveContentUpdate(
        defaultGraveyardMapId: Int = RealmGenerationOptions.DEFAULT_SPAWN_MAP_ID,
        defaultGraveyardRoomId: Int = RealmGenerationOptions.DEFAULT_SPAWN_ROOM_ID,
        realmSchema: String? = null,
    ): LiveContentUpdateReport

    /**
     * Returns current row counts across key `content.*`, `global.*`, and target realm schema tables.
     */
    fun getRealmStatus(realmSchema: String? = null): RealmStatusReport

    /**
     * Ensures every active realm schema has been hydrated at least once (rooms, shops, `shop_items`,
     * mobs, and all `item_locations`). Safe to invoke on every server startup.
     */
    fun ensureRealmsHydrated(): Map<String, RealmGenerationReport> = emptyMap()
}

/**
 * Default implementation of [RealmService] backed by [RealmRepository], [ImportSchemaValidator],
 * and [MessageCatalogRepository].
 */
class DefaultRealmService(
    private val realmRepository: RealmRepository,
    private val messageCatalog: MessageCatalogRepository,
    private val importSchemaValidator: ImportSchemaValidator,
) : RealmService {
    private val logger = LoggerFactory.getLogger(DefaultRealmService::class.java)

    /**
     * Executes pre-flight schema validation against `import.*` and logs summary counts (F-041.1).
     */
    override fun validateImportSchema(): ImportValidationReport {
        logger.info("Validating legacy import.* staging schema...")
        val report = importSchemaValidator.validate()
        logger.info(
            "Import schema validation complete: isValid={}, checkedTables={}, errors={}, warnings={}",
            report.isValid,
            report.checkedTables,
            report.errors.size,
            report.warnings.size,
        )
        return report
    }

    /**
     * Runs `import.* -> content.*` normalization and reloads in-memory message catalogs.
     */
    override fun runImportToContent(): ImportPipelineReport {
        logger.info("Running import -> content normalization pipeline...")
        val report = realmRepository.runImportToContentPipeline()
        messageCatalog.reload()
        logger.info(
            "Import pipeline complete: {} casted spells, {} abilities, {} rooms, {} exits, {} shops, {} combat msgs",
            report.castedSpellsCount,
            report.abilitiesCount,
            report.roomsCount,
            report.roomExitsCount,
            report.shopsCount,
            report.combatMessagesCount,
        )
        return report
    }

    /**
     * Hydrates fresh `state.*` world data from `content.*` while preserving `state.accounts` (F-036.1).
     *
     * When `options.runImportPipeline` is `true` (F-041.3), executes the 3-stage pipeline:
     * 1. Pre-flight [validateImportSchema] — aborts cleanly with structured report if blocking errors exist.
     * 2. [RealmRepository.runImportToContentPipeline] (`import -> content`).
     * 3. [RealmRepository.generateFreshRealm] (`content -> state`).
     */
    override fun generateFreshRealm(options: RealmGenerationOptions): RealmGenerationReport {
        logger.info(
            "Generating fresh realm (runImportPipeline={}, resetPlayersToSpawn={})...",
            options.runImportPipeline,
            options.resetPlayersToSpawn,
        )

        if (options.runImportPipeline) {
            val validationReport = validateImportSchema()
            if (validationReport.hasBlockingErrors) {
                logger.error(
                    "Aborting fresh realm generation: {} blocking import schema validation error(s) detected",
                    validationReport.errors.size,
                )
                return RealmGenerationReport.aborted(validationReport)
            }

            val importReport = realmRepository.runImportToContentPipeline()
            val hydrationReport = realmRepository.generateFreshRealm(
                options.copy(runImportPipeline = false),
            )
            messageCatalog.reload()

            val unifiedReport = hydrationReport.copy(
                importReport = importReport,
                validationReport = validationReport,
                aborted = false,
            )
            logger.info(
                "Fresh realm generated with import pipeline: preservedAccounts={}, refreshedPlayers={}, rooms={}, shops={}, mobs={}, groundItems={}",
                unifiedReport.preservedAccounts,
                unifiedReport.refreshedPlayers,
                unifiedReport.hydratedRooms,
                unifiedReport.hydratedShops,
                unifiedReport.hydratedMobs,
                unifiedReport.hydratedGroundItems,
            )
            return unifiedReport
        }

        val report = realmRepository.generateFreshRealm(options)
        messageCatalog.reload()
        logger.info(
            "Fresh realm generated: preservedAccounts={}, refreshedPlayers={}, rooms={}, shops={}, mobs={}, groundItems={}",
            report.preservedAccounts,
            report.refreshedPlayers,
            report.hydratedRooms,
            report.hydratedShops,
            report.hydratedMobs,
            report.hydratedGroundItems,
        )
        return report
    }

    /**
     * Applies non-destructive live content updates (F-036.2) with safe player graveyard diversion
     * and equipment reconciliation (F-036.3), then reloads live message catalogs.
     */
    override fun applyLiveContentUpdate(
        defaultGraveyardMapId: Int,
        defaultGraveyardRoomId: Int,
        realmSchema: String?,
    ): LiveContentUpdateReport {
        logger.info("Applying non-destructive live content update (realmSchema={})...", realmSchema ?: "default")
        val report = realmRepository.applyLiveContentUpdate(defaultGraveyardMapId, defaultGraveyardRoomId, realmSchema)
        messageCatalog.reload()
        logger.info(
            "Live content update complete: +{} / -{} rooms, +{} / -{} shops, -{} mobs, +{} NPCs, {} players diverted, {} items reconciled",
            report.roomsAdded,
            report.roomsRemoved,
            report.shopsAdded,
            report.shopsRemoved,
            report.mobsRemoved,
            report.npcsSpawned,
            report.playersDiverted.size,
            report.itemsReconciled.size,
        )
        return report
    }

    /**
     * Returns current `content.*` and `state.*` counts.
     */
    override fun getRealmStatus(realmSchema: String?): RealmStatusReport =
        realmRepository.getRealmStatus(realmSchema)

    /**
     * Ensures every active realm schema is hydrated with rooms, shops, `shop_items`, mobs,
     * and all `item_locations`.
     */
    override fun ensureRealmsHydrated(): Map<String, RealmGenerationReport> {
        val reports = realmRepository.ensureRealmsHydrated()
        for ((schema, report) in reports) {
            logger.info(
                "Hydrated realm '{}': rooms={}, shops={}, shopItems={}, groundItems={}, shopItemLocations={}, mobItemLocations={}",
                schema,
                report.hydratedRooms,
                report.hydratedShops,
                report.hydratedShopItems,
                report.hydratedGroundItems,
                report.hydratedShopItemLocations,
                report.hydratedMobItemLocations,
            )
        }
        return reports
    }
}
