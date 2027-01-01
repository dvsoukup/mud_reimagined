package com.mudreimagined.features.combat

import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.CurrencyTier
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.realm.RealmSchemaResolver
import com.mudreimagined.shared.database.DataSourceProvider
import org.slf4j.LoggerFactory
import java.sql.Timestamp
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * PostgreSQL-backed write-through implementation of [CorpseRepository].
 *
 * Persists and hydrates player corpses across all active realm schemas using:
 * - `<realm_schema>.corpses` (`id`, `player_id`, `room_id`, `died_at`, `decay_time`)
 * - `<realm_schema>.corpse_currencies` (`corpse_id`, `currency_type`, `amount`)
 * - `<realm_schema>.item_locations` (`location_type = 'CORPSE'::content.item_location_type`, `location_id = corpse.id::text`)
 */
class PostgresCorpseRepository(
    private val dataSourceProvider: DataSourceProvider,
    private val itemCatalog: ItemCatalogRepository,
    private val realmSchemaResolver: RealmSchemaResolver? = null,
) : CorpseRepository {

    private val logger = LoggerFactory.getLogger(PostgresCorpseRepository::class.java)
    private val corpsesById = ConcurrentHashMap<String, PlayerCorpse>()

    init {
        hydrateFromDatabase()
    }

    /**
     * Loads all active corpses from every provisioned realm schema into the live cache.
     * Gracefully degrades if PostgreSQL is unreachable.
     */
    fun hydrateFromDatabase() {
        val schemas = runCatching {
            realmSchemaResolver?.allActiveRealmSchemas()?.takeIf { it.isNotEmpty() }
                ?: listOf(RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA)
        }.getOrDefault(listOf(RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA))

        var loadedCount = 0
        runCatching {
            dataSourceProvider.getConnection().use { conn ->
                for (rawSchema in schemas) {
                    val schema = validateSchema(rawSchema)
                    val sql = """
                        SELECT c.id, c.player_id, c.room_id, c.died_at, c.decay_time,
                               p.first_name, p.last_name
                        FROM $schema.corpses c
                        JOIN $schema.players p ON p.id = c.player_id
                        ORDER BY c.id
                    """.trimIndent()

                    conn.prepareStatement(sql).use { stmt ->
                        stmt.executeQuery().use { rs ->
                            while (rs.next()) {
                                val dbId = rs.getInt("id")
                                val playerId = rs.getObject("player_id", UUID::class.java)
                                val roomNum = rs.getInt("room_id")
                                val diedAtMs = rs.getTimestamp("died_at")?.time ?: System.currentTimeMillis()
                                val decaySec = rs.getInt("decay_time").coerceAtLeast(1)
                                val firstName = rs.getString("first_name").orEmpty().trim()
                                val lastName = rs.getString("last_name").orEmpty().trim()
                                val ownerName = listOf(firstName, lastName).filter { it.isNotEmpty() }.joinToString(" ")
                                    .ifEmpty { "Adventurer" }

                                val items = loadCorpseItems(conn, schema, dbId)
                                val copper = loadCorpseCopper(conn, schema, dbId)
                                val corpseKey = "$schema:$dbId"

                                val corpse = PlayerCorpse(
                                    corpseId = corpseKey,
                                    ownerSessionId = playerId.toString(),
                                    ownerName = ownerName,
                                    roomId = "1/$roomNum",
                                    createdAtEpochMs = diedAtMs,
                                    decomposeAtEpochMs = diedAtMs + (decaySec.toLong() * 1_000L),
                                    stage = CorpseDecompositionStage.FRESH,
                                    items = items,
                                    copper = copper,
                                    dbId = dbId,
                                    ownerPlayerId = playerId,
                                    realmSchema = schema,
                                )
                                corpsesById[corpse.corpseId] = corpse
                                loadedCount++
                            }
                        }
                    }
                }
            }
            if (loadedCount > 0) {
                logger.info("Hydrated {} persisted player corpse(s) across {} realm schema(s).", loadedCount, schemas.size)
            }
        }.onFailure { err ->
            logger.warn("Unable to hydrate persisted corpses from PostgreSQL: {}", err.message)
        }
    }

    override fun save(corpse: PlayerCorpse) {
        corpsesById[corpse.corpseId] = corpse
        val ownerId = corpse.ownerPlayerId ?: return
        val schema = validateSchema(corpse.realmSchema)
        val roomNum = parseRoomNumber(corpse.roomId)
        val decaySeconds = ((corpse.decomposeAtEpochMs - corpse.createdAtEpochMs) / 1_000L)
            .coerceIn(1L, Int.MAX_VALUE.toLong())
            .toInt()

        runCatching {
            dataSourceProvider.getConnection().use { conn ->
                val prevAutoCommit = conn.autoCommit
                conn.autoCommit = false
                try {
                    val dbId = corpse.dbId ?: insertCorpseRow(conn, schema, ownerId, roomNum, corpse.createdAtEpochMs, decaySeconds)
                        .also { corpse.dbId = it }

                    // Update decay_time if corpse already existed
                    conn.prepareStatement("UPDATE $schema.corpses SET decay_time = ? WHERE id = ?").use { stmt ->
                        stmt.setInt(1, decaySeconds)
                        stmt.setInt(2, dbId)
                        stmt.executeUpdate()
                    }

                    // Replace corpse_currencies atomically
                    conn.prepareStatement("DELETE FROM $schema.corpse_currencies WHERE corpse_id = ?").use { stmt ->
                        stmt.setInt(1, dbId)
                        stmt.executeUpdate()
                    }
                    if (corpse.copper > 0L) {
                        val coins = CurrencyHelper.breakdown(corpse.copper)
                        val rows = listOf(
                            CurrencyTier.COPPER.key to coins.copper,
                            CurrencyTier.SILVER.key to coins.silver,
                            CurrencyTier.GOLD.key to coins.gold,
                            CurrencyTier.PLATINUM.key to coins.platinum,
                            CurrencyTier.RUNIC.key to coins.runic,
                            CurrencyTier.IRIDIUM.key to coins.iridium,
                        ).filter { it.second > 0L }

                        if (rows.isNotEmpty()) {
                            conn.prepareStatement(
                                "INSERT INTO $schema.corpse_currencies (corpse_id, currency_type, amount) VALUES (?, ?, ?)",
                            ).use { stmt ->
                                for ((tierKey, amount) in rows) {
                                    stmt.setInt(1, dbId)
                                    stmt.setString(2, tierKey)
                                    stmt.setLong(3, amount)
                                    stmt.addBatch()
                                }
                                stmt.executeBatch()
                            }
                        }
                    }

                    // Replace corpse items in item_locations atomically
                    conn.prepareStatement(
                        "DELETE FROM $schema.item_locations WHERE location_type = 'CORPSE'::content.item_location_type AND location_id = ?",
                    ).use { stmt ->
                        stmt.setString(1, dbId.toString())
                        stmt.executeUpdate()
                    }
                    if (corpse.items.isNotEmpty()) {
                        val insertItemSql = """
                            INSERT INTO $schema.item_locations (
                                item_type_id, uses_left, location_type, location_id, created_by_player_id, delete_at_maint
                            )
                            VALUES (?, ?, 'CORPSE'::content.item_location_type, ?, ?, false)
                        """.trimIndent()
                        conn.prepareStatement(insertItemSql).use { stmt ->
                            for (item in corpse.items) {
                                stmt.setInt(1, item.template.id)
                                stmt.setInt(2, item.remainingUses)
                                stmt.setString(3, dbId.toString())
                                stmt.setObject(4, ownerId)
                                stmt.addBatch()
                            }
                            stmt.executeBatch()
                        }
                    }

                    conn.commit()
                } catch (e: Exception) {
                    conn.rollback()
                    throw e
                } finally {
                    conn.autoCommit = prevAutoCommit
                }
            }
        }.onFailure { err ->
            logger.warn("Failed to persist corpse '{}' in schema '{}': {}", corpse.corpseId, schema, err.message)
        }
    }

    override fun findById(corpseId: String): PlayerCorpse? = corpsesById[corpseId]

    override fun findByRoom(roomId: String): List<PlayerCorpse> =
        corpsesById.values.filter { it.roomId == roomId && it.isActive }

    override fun findByOwner(ownerSessionId: String): List<PlayerCorpse> =
        corpsesById.values.filter { it.ownerSessionId == ownerSessionId && it.isActive }

    override fun findAll(): List<PlayerCorpse> = corpsesById.values.toList()

    override fun remove(corpseId: String): PlayerCorpse? {
        val removed = corpsesById.remove(corpseId) ?: return null
        val dbId = removed.dbId ?: return removed
        val schema = validateSchema(removed.realmSchema)

        runCatching {
            dataSourceProvider.getConnection().use { conn ->
                val prevAutoCommit = conn.autoCommit
                conn.autoCommit = false
                try {
                    conn.prepareStatement(
                        "DELETE FROM $schema.item_locations WHERE location_type = 'CORPSE'::content.item_location_type AND location_id = ?",
                    ).use { stmt ->
                        stmt.setString(1, dbId.toString())
                        stmt.executeUpdate()
                    }
                    conn.prepareStatement("DELETE FROM $schema.corpses WHERE id = ?").use { stmt ->
                        stmt.setInt(1, dbId)
                        stmt.executeUpdate()
                    }
                    conn.commit()
                } catch (e: Exception) {
                    conn.rollback()
                    throw e
                } finally {
                    conn.autoCommit = prevAutoCommit
                }
            }
        }.onFailure { err ->
            logger.warn("Failed to delete corpse '{}' (dbId={}) from schema '{}': {}", corpseId, dbId, schema, err.message)
        }

        return removed
    }

    private fun insertCorpseRow(
        conn: java.sql.Connection,
        schema: String,
        ownerId: UUID,
        roomNum: Int,
        diedAtMs: Long,
        decaySeconds: Int,
    ): Int {
        val sql = """
            INSERT INTO $schema.corpses (player_id, room_id, died_at, decay_time)
            VALUES (?, ?, ?, ?)
            RETURNING id
        """.trimIndent()
        return conn.prepareStatement(sql).use { stmt ->
            stmt.setObject(1, ownerId)
            stmt.setInt(2, roomNum)
            stmt.setTimestamp(3, Timestamp(diedAtMs))
            stmt.setInt(4, decaySeconds)
            stmt.executeQuery().use { rs ->
                rs.next()
                rs.getInt("id")
            }
        }
    }

    private fun loadCorpseItems(
        conn: java.sql.Connection,
        schema: String,
        corpseDbId: Int,
    ): MutableList<ItemInstance> {
        val items = mutableListOf<ItemInstance>()
        val sql = """
            SELECT item_type_id, uses_left
            FROM $schema.item_locations
            WHERE location_type = 'CORPSE'::content.item_location_type
              AND location_id = ?
            ORDER BY id
        """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.setString(1, corpseDbId.toString())
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    val templateId = rs.getInt("item_type_id")
                    val usesLeft = rs.getInt("uses_left")
                    val inst = itemCatalog.createInstance(templateId) ?: continue
                    inst.remainingUses = usesLeft
                    items.add(inst)
                }
            }
        }
        return items
    }

    private fun loadCorpseCopper(
        conn: java.sql.Connection,
        schema: String,
        corpseDbId: Int,
    ): Long {
        var totalCopper = 0L
        val sql = "SELECT currency_type, amount FROM $schema.corpse_currencies WHERE corpse_id = ?"
        conn.prepareStatement(sql).use { stmt ->
            stmt.setInt(1, corpseDbId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    val tier = CurrencyTier.parse(rs.getString("currency_type").orEmpty()) ?: continue
                    val amount = rs.getLong("amount")
                    totalCopper += CurrencyHelper.toCopper(amount, tier)
                }
            }
        }
        return totalCopper
    }

    private fun validateSchema(raw: String): String =
        realmSchemaResolver?.validateSchemaName(raw)
            ?: raw.trim().also {
                require(RealmSchemaResolver.VALID_SCHEMA_NAME_REGEX.matches(it)) {
                    "Invalid PostgreSQL realm schema name: '$raw'."
                }
            }

    private fun parseRoomNumber(roomId: String): Int {
        val parts = roomId.split("/")
        return (if (parts.size >= 2) parts[1] else parts[0]).toIntOrNull() ?: 1
    }
}
