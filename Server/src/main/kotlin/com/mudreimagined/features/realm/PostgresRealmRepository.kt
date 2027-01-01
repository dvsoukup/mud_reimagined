package com.mudreimagined.features.realm

import com.mudreimagined.features.items.ItemLocationType
import com.mudreimagined.shared.database.DataSourceProvider
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.util.UUID

/**
 * PostgreSQL implementation of [RealmRepository] powering F-036 fresh realm generation,
 * repeatable `import -> content` normalization, and non-destructive live content updates.
 */
class PostgresRealmRepository(
    private val dataSourceProvider: DataSourceProvider,
    private val importScriptPath: Path = Path.of("Database", "scripts", "import_to_content.sql"),
    private val realmSchemaResolver: RealmSchemaResolver? = null,
) : RealmRepository {

    private fun resolveTargetSchema(
        realmId: Int? = null,
        realmSlug: String? = null,
        explicitSchema: String? = null,
    ): String {
        val resolver = realmSchemaResolver
        return when {
            !explicitSchema.isNullOrBlank() ->
                resolver?.validateSchemaName(explicitSchema) ?: validateFallbackSchema(explicitSchema)
            realmId != null && resolver != null -> resolver.resolveSchemaForRealmId(realmId)
            !realmSlug.isNullOrBlank() && resolver != null -> resolver.resolveSchemaForRealmSlug(realmSlug)
            resolver != null -> resolver.defaultRealmSchema()
            else -> RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA
        }
    }

    private fun validateFallbackSchema(schema: String): String {
        val trimmed = schema.trim()
        require(RealmSchemaResolver.VALID_SCHEMA_NAME_REGEX.matches(trimmed)) {
            "Invalid PostgreSQL realm schema name: '$schema'."
        }
        return trimmed
    }

    companion object {
        private const val GRAVEYARD_NAME_PATTERN =
            "(?i)(graveyard|cemetary|cemetery|sanctuary|temple|shrine|revive|altar)"
    }

    /**
     * Executes the repeatable `import_to_content.sql` script transactionally and returns
     * resulting counts for the normalized `messages_*`, `spells`, and `abilities` tables.
     */
    override fun runImportToContentPipeline(): ImportPipelineReport {
        val resolved = resolveImportScriptPath()
            ?: error("Import-to-content SQL script not found at $importScriptPath")
        val rawSql = Files.readString(resolved)
        // Strip outer BEGIN;/COMMIT; because we control the JDBC transaction explicitly
        val bodySql = rawSql
            .replace(Regex("""(?im)^\s*BEGIN\s*;\s*$"""), "")
            .replace(Regex("""(?im)^\s*COMMIT\s*;\s*$"""), "")

        dataSourceProvider.getConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.createStatement().use { stmt ->
                    stmt.execute(bodySql)
                }
                val report = ImportPipelineReport(
                    combatMessagesCount = queryCount(conn, "SELECT count(*) FROM content.messages_combat"),
                    monsterMessagesCount = queryCount(conn, "SELECT count(*) FROM content.messages_monsters"),
                    spellMessagesCount = queryCount(conn, "SELECT count(*) FROM content.messages_spells"),
                    itemMessagesCount = queryCount(conn, "SELECT count(*) FROM content.messages_items"),
                    systemMessagesCount = queryCount(conn, "SELECT count(*) FROM content.messages_system"),
                    castedSpellsCount = queryCount(conn, "SELECT count(*) FROM content.spells"),
                    abilitiesCount = queryCount(conn, "SELECT count(*) FROM content.abilities"),
                    roomsCount = queryCount(conn, "SELECT count(*) FROM content.rooms"),
                    roomExitsCount = queryCount(conn, "SELECT count(*) FROM content.room_exits"),
                    roomPlacedItemsCount = queryCount(conn, "SELECT count(*) FROM content.room_placed_items"),
                    shopsCount = queryCount(conn, "SELECT count(*) FROM content.shops"),
                    shopItemsCount = queryCount(conn, "SELECT count(*) FROM content.shop_items"),
                    textBlocksCount = queryCount(conn, "SELECT count(*) FROM content.text_blocks"),
                    actionsCount = queryCount(conn, "SELECT count(*) FROM content.actions"),
                )
                conn.commit()
                return report
            } catch (e: Exception) {
                conn.rollback()
                throw e
            } finally {
                conn.autoCommit = true
            }
        }
    }

    /**
     * Performs a transactional fresh realm hydration (F-036.1):
     * - Preserves `global.accounts`
     * - Closes active realm sessions cleanly
     * - Rebuilds `$schema.rooms`, `$schema.room_currencies`, `$schema.shops`, `$schema.mobs`,
     *   `$schema.mob_currencies`, and `$schema.items` (room-placed items) from `content.*`
     * - Optionally resets existing `$schema.players` to starter spawn & full vitals
     */
    override fun generateFreshRealm(options: RealmGenerationOptions): RealmGenerationReport {
        val schema = resolveTargetSchema(
            realmId = options.realmId,
            realmSlug = options.realmSlug,
            explicitSchema = options.realmSchema,
        )
        val importReport = if (options.runImportPipeline) runImportToContentPipeline() else null

        dataSourceProvider.getConnection().use { conn ->
            conn.autoCommit = false
            try {
                val preservedAccounts = queryCount(conn, "SELECT count(*) FROM global.accounts")

                // Close active realm sessions ONLY for the target realm being refreshed (other realms stay untouched)
                conn.prepareStatement(
                    """
                    UPDATE global.account_sessions s
                    SET player_id = NULL, disconnected_at = COALESCE(s.disconnected_at, now())
                    WHERE s.player_id IN (
                        SELECT pr.player_id
                        FROM global.player_realms pr
                        JOIN global.realms r ON r.id = pr.realm_id
                        WHERE r.schema_name = ?
                    )
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.setString(1, schema)
                    stmt.executeUpdate()
                }

                // Clear ephemeral world & combat state for THIS realm only while keeping global.accounts and other realms intact
                conn.createStatement().use { stmt ->
                    stmt.executeUpdate("DELETE FROM $schema.corpse_currencies")
                    stmt.executeUpdate("DELETE FROM $schema.corpses")
                    stmt.executeUpdate("DELETE FROM $schema.deaths")
                    stmt.executeUpdate("DELETE FROM $schema.gossips")
                    stmt.executeUpdate("DELETE FROM $schema.mob_currencies")
                    stmt.executeUpdate("DELETE FROM $schema.mobs")
                    stmt.executeUpdate("DELETE FROM $schema.room_currencies")
                    stmt.executeUpdate("DELETE FROM $schema.rooms")
                    stmt.executeUpdate("DELETE FROM $schema.shop_items")
                    stmt.executeUpdate("DELETE FROM $schema.shops")
                    stmt.executeUpdate("DELETE FROM $schema.player_worn_items")
                    stmt.executeUpdate("DELETE FROM $schema.item_locations")
                }

                // Refresh existing players to fresh realm spawn while preserving their account linkage
                val refreshedPlayers = if (options.resetPlayersToSpawn) {
                    val (spawnMap, spawnRoom) = resolveValidRoom(
                        conn,
                        options.defaultSpawnMapId,
                        options.defaultSpawnRoomId,
                    )
                    conn.prepareStatement(
                        """
                        UPDATE $schema.players
                        SET map_id = ?,
                            room_id = ?,
                            lives = ?,
                            updated_at = now()
                        """.trimIndent(),
                    ).use { stmt ->
                        stmt.setInt(1, spawnMap)
                        stmt.setInt(2, spawnRoom)
                        stmt.setInt(3, RealmGenerationOptions.DEFAULT_STARTING_LIVES)
                        stmt.executeUpdate()
                    }
                } else {
                    0
                }

                // 1. Hydrate $schema.rooms from content.rooms
                val hydratedRooms = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        INSERT INTO $schema.rooms (id, room_id, shop_id)
                        SELECT r.id, r.id, r.shop_number
                        FROM content.rooms r
                        ORDER BY r.id
                        """.trimIndent(),
                    )
                }

                // 2. Hydrate $schema.room_currencies from content.room_hidden_currencies
                val hydratedRoomCurrencies = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        INSERT INTO $schema.room_currencies (room_state_id, currency_type, is_hidden, amount)
                        SELECT sr.id, rhc.currency_type, true, rhc.amount::bigint
                        FROM content.room_hidden_currencies rhc
                        JOIN $schema.rooms sr ON sr.room_id = rhc.room_id
                        WHERE rhc.amount > 0
                        """.trimIndent(),
                    )
                }

                // 3. Hydrate $schema.shops from content.shops
                val hydratedShops = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        INSERT INTO $schema.shops (shop_type_id)
                        SELECT s.id
                        FROM content.shops s
                        ORDER BY s.id
                        """.trimIndent(),
                    )
                }

                // 3b. Hydrate $schema.shop_items from content.shop_items
                val hydratedShopItems = hydrateShopItems(conn, schema)

                // 4. Hydrate permanent NPCs into $schema.mobs from content.rooms + content.monsters
                val hydratedMobs = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        INSERT INTO $schema.mobs (
                            monster_id, map_id, room_id, home_map_id, home_room_id, current_hp, killed_at, name_modifier
                        )
                        SELECT
                            m.id, r.map_number, r.room_number, r.map_number, r.room_number,
                            GREATEST(m.hit_points, 1), NULL, ''
                        FROM content.rooms r
                        JOIN content.monsters m ON m.id = r.perm_npc_id
                        WHERE r.perm_npc_id > 0
                        """.trimIndent(),
                    )
                }

                // 5. Hydrate $schema.mob_currencies from content.monster_currencies
                val hydratedMobCurrencies = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        INSERT INTO $schema.mob_currencies (mob_id, currency_type, amount)
                        SELECT sm.id, mc.currency_type, mc.amount::bigint
                        FROM $schema.mobs sm
                        JOIN content.monster_currencies mc ON mc.monster_id = sm.monster_id
                        WHERE mc.amount > 0
                        """.trimIndent(),
                    )
                }

                // 6a. Hydrate placed room items (ROOM_FLOOR & ROOM_HIDDEN) into $schema.item_locations
                val hydratedGroundItems = hydrateRoomPlacedItemLocations(conn, schema)

                // 6b. Hydrate stocked shop items (SHOP_STOCK) into $schema.item_locations
                val hydratedShopItemLocations = hydrateShopStockItemLocations(conn, schema)

                // 6c. Hydrate permanent NPC equipment/loot (MOB_INVENTORY) into $schema.item_locations
                val hydratedMobItemLocations = hydrateMobInventoryItemLocations(conn, schema)

                conn.commit()
                return RealmGenerationReport(
                    preservedAccounts = preservedAccounts,
                    refreshedPlayers = refreshedPlayers,
                    hydratedRooms = hydratedRooms,
                    hydratedRoomCurrencies = hydratedRoomCurrencies,
                    hydratedShops = hydratedShops,
                    hydratedMobs = hydratedMobs,
                    hydratedMobCurrencies = hydratedMobCurrencies,
                    hydratedGroundItems = hydratedGroundItems,
                    hydratedShopItems = hydratedShopItems,
                    hydratedShopItemLocations = hydratedShopItemLocations,
                    hydratedMobItemLocations = hydratedMobItemLocations,
                    importReport = importReport,
                )
            } catch (e: Exception) {
                conn.rollback()
                throw e
            } finally {
                conn.autoCommit = true
            }
        }
    }

    /**
     * Applies a non-destructive live content update (F-036.2) with full player & item state
     * reconciliation (F-036.3) inside a single transaction.
     */
    override fun applyLiveContentUpdate(
        defaultGraveyardMapId: Int,
        defaultGraveyardRoomId: Int,
        realmSchema: String?,
    ): LiveContentUpdateReport {
        val schema = resolveTargetSchema(explicitSchema = realmSchema)
        dataSourceProvider.getConnection().use { conn ->
            conn.autoCommit = false
            try {
                // 1. Add $schema.rooms for newly added content.rooms
                val roomsAdded = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        INSERT INTO $schema.rooms (id, room_id, shop_id)
                        SELECT cr.id, cr.id, cr.shop_number
                        FROM content.rooms cr
                        WHERE NOT EXISTS (SELECT 1 FROM $schema.rooms sr WHERE sr.room_id = cr.id)
                        """.trimIndent(),
                    )
                }

                // Sync shop_id on existing $schema.rooms if content.rooms.shop_number changed
                conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        UPDATE $schema.rooms sr
                        SET shop_id = cr.shop_number
                        FROM content.rooms cr
                        WHERE sr.room_id = cr.id AND sr.shop_id <> cr.shop_number
                        """.trimIndent(),
                    )
                }

                // Remove any $schema.rooms whose content room no longer exists
                val roomsRemoved = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        DELETE FROM $schema.rooms sr
                        WHERE NOT EXISTS (SELECT 1 FROM content.rooms cr WHERE cr.id = sr.room_id)
                        """.trimIndent(),
                    )
                }

                // 2. Reconcile shops (add new, remove deleted)
                val shopsAdded = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        INSERT INTO $schema.shops (shop_type_id)
                        SELECT cs.id
                        FROM content.shops cs
                        WHERE NOT EXISTS (SELECT 1 FROM $schema.shops ss WHERE ss.shop_type_id = cs.id)
                        """.trimIndent(),
                    )
                }
                val shopsRemoved = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        DELETE FROM $schema.shops ss
                        WHERE NOT EXISTS (SELECT 1 FROM content.shops cs WHERE cs.id = ss.shop_type_id)
                        """.trimIndent(),
                    )
                }

                // 2b. Reconcile $schema.shop_items and SHOP_STOCK item_locations
                hydrateShopItems(conn, schema)
                conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        DELETE FROM $schema.shop_items si
                        USING $schema.shops ss
                        WHERE ss.id = si.shop_id
                          AND NOT EXISTS (
                              SELECT 1 FROM content.shop_items csi
                              WHERE csi.shop_id = ss.shop_type_id AND csi.item_id = si.item_id
                          )
                        """.trimIndent(),
                    )
                }
                hydrateMissingShopStockItemLocations(conn, schema)

                // 3. Reconcile mobs (remove mobs in deleted rooms or with deleted templates; spawn new perm NPCs)
                val mobsRemoved = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        DELETE FROM $schema.mobs sm
                        WHERE NOT EXISTS (SELECT 1 FROM content.monsters cm WHERE cm.id = sm.monster_id)
                           OR NOT EXISTS (
                               SELECT 1 FROM content.rooms cr
                               WHERE cr.map_number = sm.map_id AND cr.room_number = sm.room_id
                           )
                        """.trimIndent(),
                    )
                }
                val npcsSpawned = conn.createStatement().use { stmt ->
                    stmt.executeUpdate(
                        """
                        INSERT INTO $schema.mobs (
                            monster_id, map_id, room_id, home_map_id, home_room_id, current_hp, killed_at, name_modifier
                        )
                        SELECT
                            cm.id, cr.map_number, cr.room_number, cr.map_number, cr.room_number,
                            GREATEST(cm.hit_points, 1), NULL, ''
                        FROM content.rooms cr
                        JOIN content.monsters cm ON cm.id = cr.perm_npc_id
                        WHERE cr.perm_npc_id > 0
                          AND NOT EXISTS (
                              SELECT 1 FROM $schema.mobs sm
                              WHERE sm.monster_id = cm.id
                                AND sm.home_map_id = cr.map_number
                                AND sm.home_room_id = cr.room_number
                          )
                        """.trimIndent(),
                    )
                }

                // 4. F-036.3 Player Room Reconciliation: divert players in invalid/removed rooms to nearest graveyard
                val playersDiverted = reconcileDisplacedPlayers(conn, schema, defaultGraveyardMapId, defaultGraveyardRoomId)

                // 5. F-036.3 Item Reconciliation: remove deleted items, ungear incompatible worn items, clamp uses
                val itemsReconciled = reconcileItemsAndEquipment(conn, schema)

                conn.commit()
                return LiveContentUpdateReport(
                    roomsAdded = roomsAdded,
                    roomsRemoved = roomsRemoved,
                    shopsAdded = shopsAdded,
                    shopsRemoved = shopsRemoved,
                    mobsRemoved = mobsRemoved,
                    npcsSpawned = npcsSpawned,
                    playersDiverted = playersDiverted,
                    itemsReconciled = itemsReconciled,
                )
            } catch (e: Exception) {
                conn.rollback()
                throw e
            } finally {
                conn.autoCommit = true
            }
        }
    }

    /**
     * Returns current counts across `$schema.*` and normalized `content.*` tables.
     */
    override fun getRealmStatus(realmSchema: String?): RealmStatusReport {
        val schema = resolveTargetSchema(explicitSchema = realmSchema)
        dataSourceProvider.getConnection().use { conn ->
            return RealmStatusReport(
                accountsCount = queryCount(conn, "SELECT count(*) FROM global.accounts"),
                playersCount = queryCount(conn, "SELECT count(*) FROM $schema.players"),
                stateRoomsCount = queryCount(conn, "SELECT count(*) FROM $schema.rooms"),
                stateMobsCount = queryCount(conn, "SELECT count(*) FROM $schema.mobs"),
                stateItemsCount = queryCount(conn, "SELECT count(*) FROM $schema.item_locations"),
                stateShopsCount = queryCount(conn, "SELECT count(*) FROM $schema.shops"),
                stateShopItemsCount = queryCount(conn, "SELECT count(*) FROM $schema.shop_items"),
                contentRoomsCount = queryCount(conn, "SELECT count(*) FROM content.rooms"),
                contentSpellsCount = queryCount(conn, "SELECT count(*) FROM content.spells"),
                contentAbilitiesCount = queryCount(conn, "SELECT count(*) FROM content.abilities"),
                messagesCombatCount = queryCount(conn, "SELECT count(*) FROM content.messages_combat"),
                messagesMonstersCount = queryCount(conn, "SELECT count(*) FROM content.messages_monsters"),
                messagesSpellsCount = queryCount(conn, "SELECT count(*) FROM content.messages_spells"),
                messagesItemsCount = queryCount(conn, "SELECT count(*) FROM content.messages_items"),
            )
        }
    }

    private fun reconcileDisplacedPlayers(
        conn: Connection,
        schema: String,
        defaultGraveyardMapId: Int,
        defaultGraveyardRoomId: Int,
    ): List<PlayerDiversion> {
        data class DisplacedPlayer(val id: UUID, val name: String, val mapId: Int, val roomId: Int)

        val displaced = mutableListOf<DisplacedPlayer>()
        conn.prepareStatement(
            """
            SELECT p.id, p.first_name, p.map_id, p.room_id
            FROM $schema.players p
            WHERE NOT EXISTS (
                SELECT 1 FROM content.rooms cr
                WHERE cr.map_number = p.map_id AND cr.room_number = p.room_id
            )
            ORDER BY p.id
            """.trimIndent(),
        ).use { stmt ->
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    displaced.add(
                        DisplacedPlayer(
                            id = rs.getObject("id", UUID::class.java),
                            name = rs.getString("first_name") ?: "Unknown",
                            mapId = rs.getInt("map_id"),
                            roomId = rs.getInt("room_id"),
                        ),
                    )
                }
            }
        }

        if (displaced.isEmpty()) return emptyList()

        val diversions = mutableListOf<PlayerDiversion>()
        for (p in displaced) {
            val (gyMap, gyRoom, gyName) = findNearestGraveyard(
                conn,
                p.mapId,
                p.roomId,
                defaultGraveyardMapId,
                defaultGraveyardRoomId,
            )
            conn.prepareStatement(
                "UPDATE $schema.players SET map_id = ?, room_id = ?, updated_at = now() WHERE id = ?",
            ).use { stmt ->
                stmt.setInt(1, gyMap)
                stmt.setInt(2, gyRoom)
                stmt.setObject(3, p.id)
                stmt.executeUpdate()
            }
            diversions.add(
                PlayerDiversion(
                    playerId = p.id,
                    playerName = p.name,
                    previousMapId = p.mapId,
                    previousRoomId = p.roomId,
                    graveyardMapId = gyMap,
                    graveyardRoomId = gyRoom,
                    graveyardName = gyName,
                ),
            )
        }
        return diversions
    }

    private fun findNearestGraveyard(
        conn: Connection,
        mapId: Int,
        roomId: Int,
        fallbackMapId: Int,
        fallbackRoomId: Int,
    ): Triple<Int, Int, String> {
        // 1. Prefer nearest graveyard/sanctuary room on the same map, then any map
        conn.prepareStatement(
            """
            SELECT map_number, room_number, COALESCE(name, 'Graveyard') AS room_name
            FROM content.rooms
            WHERE name ~* ?
            ORDER BY (map_number = ?) DESC, abs(map_number - ?), abs(room_number - ?)
            LIMIT 1
            """.trimIndent(),
        ).use { stmt ->
            stmt.setString(1, GRAVEYARD_NAME_PATTERN)
            stmt.setInt(2, mapId)
            stmt.setInt(3, mapId)
            stmt.setInt(4, roomId)
            stmt.executeQuery().use { rs ->
                if (rs.next()) {
                    return Triple(
                        rs.getInt("map_number"),
                        rs.getInt("room_number"),
                        rs.getString("room_name"),
                    )
                }
            }
        }

        // 2. Fallback to configured default spawn room if valid, else first existing room
        val (validMap, validRoom) = resolveValidRoom(conn, fallbackMapId, fallbackRoomId)
        return Triple(validMap, validRoom, "Sanctuary ($validMap/$validRoom)")
    }

    private fun reconcileItemsAndEquipment(conn: Connection, schema: String): List<ItemReconciliationEntry> {
        val entries = mutableListOf<ItemReconciliationEntry>()

        // 1. Remove $schema.item_locations whose content.items template was deleted
        val deletedItemIds = mutableListOf<Int>()
        conn.prepareStatement(
            """
            SELECT si.id, si.item_type_id, w.player_id
            FROM $schema.item_locations si
            LEFT JOIN $schema.player_worn_items w ON w.item_id = si.id
            WHERE NOT EXISTS (SELECT 1 FROM content.items ci WHERE ci.id = si.item_type_id)
            """.trimIndent(),
        ).use { stmt ->
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    val stateId = rs.getInt("id")
                    val typeId = rs.getInt("item_type_id")
                    val playerId = rs.getObject("player_id", UUID::class.java)
                    deletedItemIds.add(stateId)
                    entries.add(
                        ItemReconciliationEntry(
                            playerId = playerId,
                            itemStateId = stateId,
                            itemTypeId = typeId,
                            itemName = "Deleted Item #$typeId",
                            action = ItemReconciliationAction.REMOVED_DELETED_ITEM,
                            reason = "Item template $typeId removed from content.items",
                        ),
                    )
                }
            }
        }
        if (deletedItemIds.isNotEmpty()) {
            conn.createStatement().use { stmt ->
                stmt.executeUpdate(
                    """
                    DELETE FROM $schema.item_locations si
                    WHERE NOT EXISTS (SELECT 1 FROM content.items ci WHERE ci.id = si.item_type_id)
                    """.trimIndent(),
                )
            }
        }

        // 2. Ungear worn items that are no longer wearable or violate class/race/strength requirements
        val wornIdsToUngear = mutableListOf<Int>()
        conn.prepareStatement(
            """
            SELECT
                w.id AS worn_id,
                w.player_id,
                si.id AS item_state_id,
                ci.id AS item_type_id,
                COALESCE(ci.name, 'Unknown Item') AS item_name,
                CASE
                    WHEN COALESCE(ci.worn_on, 0) <= 0 THEN 'Item is no longer wearable'
                    WHEN EXISTS (SELECT 1 FROM content.item_allowed_classes iac WHERE iac.item_id = ci.id)
                         AND NOT EXISTS (SELECT 1 FROM content.item_allowed_classes iac WHERE iac.item_id = ci.id AND iac.class_id = p.class_id)
                         THEN 'Player class no longer permitted to wear item'
                    WHEN EXISTS (SELECT 1 FROM content.item_allowed_races iar WHERE iar.item_id = ci.id)
                         AND NOT EXISTS (SELECT 1 FROM content.item_allowed_races iar WHERE iar.item_id = ci.id AND iar.race_id = p.race_id)
                         THEN 'Player race no longer permitted to wear item'
                    WHEN ci.req_str > COALESCE(ps.base_value, 0)
                         THEN 'Player strength below updated item requirement'
                    ELSE NULL
                END AS violation_reason
            FROM $schema.player_worn_items w
            JOIN $schema.players p ON p.id = w.player_id
            JOIN $schema.item_locations si ON si.id = w.item_id
            JOIN content.items ci ON ci.id = si.item_type_id
            LEFT JOIN $schema.player_stats ps ON ps.player_id = p.id AND ps.stat_key = 'strength'
            """.trimIndent(),
        ).use { stmt ->
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    val reason = rs.getString("violation_reason") ?: continue
                    wornIdsToUngear.add(rs.getInt("worn_id"))
                    entries.add(
                        ItemReconciliationEntry(
                            playerId = rs.getObject("player_id", UUID::class.java),
                            itemStateId = rs.getInt("item_state_id"),
                            itemTypeId = rs.getInt("item_type_id"),
                            itemName = rs.getString("item_name"),
                            action = ItemReconciliationAction.UNWORN_INCOMPATIBLE,
                            reason = reason,
                        ),
                    )
                }
            }
        }
        if (wornIdsToUngear.isNotEmpty()) {
            conn.prepareStatement("DELETE FROM $schema.player_worn_items WHERE id = ?").use { stmt ->
                for (wornId in wornIdsToUngear) {
                    stmt.setInt(1, wornId)
                    stmt.addBatch()
                }
                stmt.executeBatch()
            }
        }

        // 3. Clamp uses_left on items whose max uses decreased in content.items
        conn.prepareStatement(
            """
            UPDATE $schema.item_locations si
            SET uses_left = ci.uses
            FROM content.items ci
            WHERE si.item_type_id = ci.id
              AND ci.uses > 0
              AND si.uses_left > ci.uses
            RETURNING si.id, si.item_type_id, COALESCE(ci.name, 'Unknown Item') AS item_name
            """.trimIndent(),
        ).use { stmt ->
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    entries.add(
                        ItemReconciliationEntry(
                            playerId = null,
                            itemStateId = rs.getInt("id"),
                            itemTypeId = rs.getInt("item_type_id"),
                            itemName = rs.getString("item_name"),
                            action = ItemReconciliationAction.USES_CLAMPED,
                            reason = "Clamped uses_left to updated content.items.uses",
                        ),
                    )
                }
            }
        }

        return entries
    }

    override fun ensureRealmsHydrated(): Map<String, RealmGenerationReport> {
        val reports = linkedMapOf<String, RealmGenerationReport>()
        val schemas = dataSourceProvider.getConnection().use { conn ->
            val list = mutableListOf<String>()
            conn.prepareStatement(
                """
                SELECT r.schema_name
                FROM global.realms r
                JOIN information_schema.schemata s ON s.schema_name = r.schema_name
                ORDER BY r.id
                """.trimIndent(),
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        list.add(resolveTargetSchema(explicitSchema = rs.getString("schema_name")))
                    }
                }
            }
            list
        }

        for (schema in schemas) {
            val counts = dataSourceProvider.getConnection().use { conn ->
                val r = queryCount(conn, "SELECT count(*) FROM $schema.rooms")
                val sh = queryCount(conn, "SELECT count(*) FROM $schema.shops")
                val si = queryCount(conn, "SELECT count(*) FROM $schema.shop_items")
                val ssl = queryCount(
                    conn,
                    "SELECT count(*) FROM $schema.item_locations WHERE location_type = '${ItemLocationType.SHOP_STOCK.dbValue}'::content.item_location_type",
                )
                val cr = queryCount(conn, "SELECT count(*) FROM content.rooms")
                val csi = queryCount(conn, "SELECT count(*) FROM content.shop_items")
                val mobs = queryCount(conn, "SELECT count(*) FROM $schema.mobs")
                val mobInv = queryCount(
                    conn,
                    "SELECT count(*) FROM $schema.item_locations WHERE location_type = '${ItemLocationType.MOB_INVENTORY.dbValue}'::content.item_location_type",
                )
                intArrayOf(r, sh, si, ssl, cr, csi, mobs, mobInv)
            }
            val roomsCount = counts[0]
            val shopsCount = counts[1]
            val shopItemsCount = counts[2]
            val shopStockLocationsCount = counts[3]
            val contentRoomsCount = counts[4]
            val contentShopItemsCount = counts[5]
            val mobsCount = counts[6]
            val mobInvLocationsCount = counts[7]

            if (roomsCount == 0 && contentRoomsCount > 0) {
                // First-time full realm hydration
                reports[schema] = generateFreshRealm(
                    RealmGenerationOptions(
                        runImportPipeline = false,
                        resetPlayersToSpawn = false,
                        realmSchema = schema,
                    ),
                )
            } else if (
                ((shopItemsCount == 0 || shopStockLocationsCount == 0) && contentShopItemsCount > 0) ||
                (mobInvLocationsCount == 0 && mobsCount > 0)
            ) {
                // Non-destructive backfill of shop_items and shop/mob item_locations for already-hydrated realms
                dataSourceProvider.getConnection().use { conn ->
                    conn.autoCommit = false
                    try {
                        val addedShops = if (shopsCount == 0) {
                            conn.createStatement().use { stmt ->
                                stmt.executeUpdate(
                                    """
                                    INSERT INTO $schema.shops (shop_type_id)
                                    SELECT s.id
                                    FROM content.shops s
                                    WHERE NOT EXISTS (SELECT 1 FROM $schema.shops ss WHERE ss.shop_type_id = s.id)
                                    ORDER BY s.id
                                    """.trimIndent(),
                                )
                            }
                        } else {
                            0
                        }
                        val addedShopItems = hydrateShopItems(conn, schema)
                        val addedShopStockLocs = hydrateMissingShopStockItemLocations(conn, schema)
                        val addedMobLocs = if (mobInvLocationsCount == 0 && mobsCount > 0) {
                            hydrateMobInventoryItemLocations(conn, schema)
                        } else {
                            0
                        }
                        val accounts = queryCount(conn, "SELECT count(*) FROM global.accounts")
                        conn.commit()
                        reports[schema] = RealmGenerationReport(
                            preservedAccounts = accounts,
                            refreshedPlayers = 0,
                            hydratedRooms = 0,
                            hydratedRoomCurrencies = 0,
                            hydratedShops = addedShops,
                            hydratedMobs = 0,
                            hydratedMobCurrencies = 0,
                            hydratedGroundItems = 0,
                            hydratedShopItems = addedShopItems,
                            hydratedShopItemLocations = addedShopStockLocs,
                            hydratedMobItemLocations = addedMobLocs,
                        )
                    } catch (e: Exception) {
                        conn.rollback()
                        throw e
                    } finally {
                        conn.autoCommit = true
                    }
                }
            }
        }
        return reports
    }

    private fun hydrateShopItems(conn: Connection, schema: String): Int =
        conn.createStatement().use { stmt ->
            stmt.executeUpdate(
                """
                INSERT INTO $schema.shop_items (
                    shop_id, item_id, current_stock, max_stock, normal_stock,
                    regen_time, regen_number, regen_percent
                )
                SELECT DISTINCT ON (ss.id, csi.item_id)
                    ss.id,
                    csi.item_id,
                    GREATEST(csi.normal_stock, 0),
                    GREATEST(csi.max_stock, 0),
                    GREATEST(csi.normal_stock, 0),
                    csi.regen_time,
                    csi.regen_number,
                    csi.regen_percent
                FROM content.shop_items csi
                JOIN $schema.shops ss ON ss.shop_type_id = csi.shop_id
                JOIN content.items ci ON ci.id = csi.item_id
                ORDER BY ss.id, csi.item_id, csi.id
                ON CONFLICT (shop_id, item_id) DO NOTHING
                """.trimIndent(),
            )
        }

    private fun hydrateRoomPlacedItemLocations(conn: Connection, schema: String): Int =
        conn.prepareStatement(
            """
            INSERT INTO $schema.item_locations (
                item_type_id, uses_left, location_type, location_id, created_by_player_id, delete_at_maint
            )
            SELECT
                ci.id,
                GREATEST(ci.uses, 0),
                CASE WHEN rpi.hidden
                     THEN CAST(? AS content.item_location_type)
                     ELSE CAST(? AS content.item_location_type)
                END,
                sr.id::text,
                NULL,
                false
            FROM content.room_placed_items rpi
            JOIN content.rooms cr ON cr.map_number = rpi.map_number AND cr.room_number = rpi.room_number
            JOIN $schema.rooms sr ON sr.room_id = cr.id
            JOIN content.items ci ON ci.id = rpi.item_id
            """.trimIndent(),
        ).use { stmt ->
            stmt.setString(1, ItemLocationType.ROOM_HIDDEN.dbValue)
            stmt.setString(2, ItemLocationType.ROOM_FLOOR.dbValue)
            stmt.executeUpdate()
        }

    private fun hydrateShopStockItemLocations(conn: Connection, schema: String): Int =
        conn.prepareStatement(
            """
            INSERT INTO $schema.item_locations (
                item_type_id, uses_left, location_type, location_id, created_by_player_id, delete_at_maint
            )
            SELECT
                ci.id,
                GREATEST(ci.uses, 0),
                CAST(? AS content.item_location_type),
                si.shop_id::text,
                NULL,
                false
            FROM $schema.shop_items si
            JOIN content.items ci ON ci.id = si.item_id
            WHERE si.current_stock > 0
            """.trimIndent(),
        ).use { stmt ->
            stmt.setString(1, ItemLocationType.SHOP_STOCK.dbValue)
            stmt.executeUpdate()
        }

    private fun hydrateMissingShopStockItemLocations(conn: Connection, schema: String): Int =
        conn.prepareStatement(
            """
            INSERT INTO $schema.item_locations (
                item_type_id, uses_left, location_type, location_id, created_by_player_id, delete_at_maint
            )
            SELECT
                ci.id,
                GREATEST(ci.uses, 0),
                CAST(? AS content.item_location_type),
                si.shop_id::text,
                NULL,
                false
            FROM $schema.shop_items si
            JOIN content.items ci ON ci.id = si.item_id
            WHERE si.current_stock > 0
              AND NOT EXISTS (
                  SELECT 1 FROM $schema.item_locations il
                  WHERE il.location_type = CAST(? AS content.item_location_type)
                    AND il.location_id = si.shop_id::text
                    AND il.item_type_id = si.item_id
              )
            """.trimIndent(),
        ).use { stmt ->
            stmt.setString(1, ItemLocationType.SHOP_STOCK.dbValue)
            stmt.setString(2, ItemLocationType.SHOP_STOCK.dbValue)
            stmt.executeUpdate()
        }

    private fun hydrateMobInventoryItemLocations(conn: Connection, schema: String): Int {
        val weaponRows = conn.prepareStatement(
            """
            INSERT INTO $schema.item_locations (
                item_type_id, uses_left, location_type, location_id, created_by_player_id, delete_at_maint
            )
            SELECT
                ci.id,
                GREATEST(ci.uses, 0),
                CAST(? AS content.item_location_type),
                sm.id::text,
                NULL,
                false
            FROM $schema.mobs sm
            JOIN content.monsters cm ON cm.id = sm.monster_id
            JOIN content.items ci ON ci.id = cm.weapon_number
            WHERE cm.weapon_number > 0
            """.trimIndent(),
        ).use { stmt ->
            stmt.setString(1, ItemLocationType.MOB_INVENTORY.dbValue)
            stmt.executeUpdate()
        }

        val guaranteedLootRows = conn.prepareStatement(
            """
            INSERT INTO $schema.item_locations (
                item_type_id, uses_left, location_type, location_id, created_by_player_id, delete_at_maint
            )
            SELECT
                ci.id,
                GREATEST(COALESCE(NULLIF(mli.uses, 0), ci.uses), 0),
                CAST(? AS content.item_location_type),
                sm.id::text,
                NULL,
                false
            FROM $schema.mobs sm
            JOIN content.monster_loot_items mli ON mli.monster_id = sm.monster_id
            JOIN content.items ci ON ci.id = mli.item_id
            WHERE mli.drop_percent >= 100
            """.trimIndent(),
        ).use { stmt ->
            stmt.setString(1, ItemLocationType.MOB_INVENTORY.dbValue)
            stmt.executeUpdate()
        }

        return weaponRows + guaranteedLootRows
    }

    private fun resolveValidRoom(conn: Connection, preferredMapId: Int, preferredRoomId: Int): Pair<Int, Int> {
        conn.prepareStatement(
            "SELECT map_number, room_number FROM content.rooms WHERE map_number = ? AND room_number = ? LIMIT 1",
        ).use { stmt ->
            stmt.setInt(1, preferredMapId)
            stmt.setInt(2, preferredRoomId)
            stmt.executeQuery().use { rs ->
                if (rs.next()) return rs.getInt("map_number") to rs.getInt("room_number")
            }
        }
        conn.createStatement().use { stmt ->
            stmt.executeQuery("SELECT map_number, room_number FROM content.rooms ORDER BY id LIMIT 1").use { rs ->
                if (rs.next()) return rs.getInt("map_number") to rs.getInt("room_number")
            }
        }
        return preferredMapId to preferredRoomId
    }

    private fun resolveImportScriptPath(): Path? {
        val candidates = listOf(
            importScriptPath,
            Path.of("..", "Database", "scripts", "import_to_content.sql"),
        )
        return candidates.firstOrNull { Files.isRegularFile(it) }
    }

    private fun queryCount(conn: Connection, sql: String): Int {
        conn.createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                return if (rs.next()) rs.getInt(1) else 0
            }
        }
    }
}
