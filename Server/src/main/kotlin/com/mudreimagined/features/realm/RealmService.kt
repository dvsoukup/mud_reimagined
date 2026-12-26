package com.mudreimagined.features.realm

import com.mudreimagined.features.messages.MessageCatalogRepository
import org.slf4j.LoggerFactory

/**
 * Domain service orchestrating F-036 Realm Generation, repeatable `import -> content`
 * normalization, and non-destructive Live Content Updates.
 */
interface RealmService {
    fun runImportToContent(): ImportPipelineReport
    fun generateFreshRealm(options: RealmGenerationOptions = RealmGenerationOptions()): RealmGenerationReport
    fun applyLiveContentUpdate(
        defaultGraveyardMapId: Int = RealmGenerationOptions.DEFAULT_SPAWN_MAP_ID,
        defaultGraveyardRoomId: Int = RealmGenerationOptions.DEFAULT_SPAWN_ROOM_ID,
    ): LiveContentUpdateReport
    fun getRealmStatus(): RealmStatusReport
}

/**
 * Default implementation of [RealmService] backed by [RealmRepository] and refreshing
 * in-memory content catalogs (such as [MessageCatalogRepository]) after content updates.
 */
class DefaultRealmService(
    private val realmRepository: RealmRepository,
    private val messageCatalog: MessageCatalogRepository,
) : RealmService {
    private val logger = LoggerFactory.getLogger(DefaultRealmService::class.java)

    /**
     * Runs `import.* -> content.*` normalization and reloads in-memory message catalogs.
     */
    override fun runImportToContent(): ImportPipelineReport {
        logger.info("Running import -> content normalization pipeline...")
        val report = realmRepository.runImportToContentPipeline()
        messageCatalog.reload()
        logger.info(
            "Import pipeline complete: {} casted spells, {} abilities, {} combat msgs, {} monster msgs, {} spell msgs, {} item msgs",
            report.castedSpellsCount,
            report.abilitiesCount,
            report.combatMessagesCount,
            report.monsterMessagesCount,
            report.spellMessagesCount,
            report.itemMessagesCount,
        )
        return report
    }

    /**
     * Hydrates fresh `state.*` world data from `content.*` while preserving `state.accounts` (F-036.1).
     */
    override fun generateFreshRealm(options: RealmGenerationOptions): RealmGenerationReport {
        logger.info(
            "Generating fresh realm (runImportPipeline={}, resetPlayersToSpawn={})...",
            options.runImportPipeline,
            options.resetPlayersToSpawn,
        )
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
    ): LiveContentUpdateReport {
        logger.info("Applying non-destructive live content update...")
        val report = realmRepository.applyLiveContentUpdate(defaultGraveyardMapId, defaultGraveyardRoomId)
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
    override fun getRealmStatus(): RealmStatusReport = realmRepository.getRealmStatus()
}
