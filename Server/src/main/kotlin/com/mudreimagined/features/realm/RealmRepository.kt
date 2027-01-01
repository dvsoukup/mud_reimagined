package com.mudreimagined.features.realm

/**
 * Data access contract for F-036 Realm Generation, `import -> content` normalization,
 * and non-destructive Live Content Updates with player/item reconciliation.
 */
interface RealmRepository {
    /**
     * Executes the repeatable `import.* -> content.*` normalization pipeline, sifting messages
     * into `content.messages_*` tables and splitting casted spells from non-casted abilities.
     */
    fun runImportToContentPipeline(): ImportPipelineReport

    /**
     * Hydrates `state.*` world tables from `content.*` for a fresh realm start while preserving
     * `state.accounts` (F-036.1).
     */
    fun generateFreshRealm(options: RealmGenerationOptions = RealmGenerationOptions()): RealmGenerationReport

    /**
     * Non-destructively reconciles live `state.*` tables against updated `content.*` definitions
     * (F-036.2), diverting players in removed/invalid rooms to the nearest graveyard and
     * reconciling/ungearing incompatible or removed items (F-036.3).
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
     * Ensures every active realm schema has been hydrated at least once (populating rooms,
     * shops, `shop_items`, mobs, and all `item_locations` from `content.*`).
     *
     * @return Map of realm schema name to [RealmGenerationReport] for each realm that was hydrated or backfilled.
     */
    fun ensureRealmsHydrated(): Map<String, RealmGenerationReport> = emptyMap()
}
