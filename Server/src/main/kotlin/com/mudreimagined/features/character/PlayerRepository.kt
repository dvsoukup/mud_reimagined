package com.mudreimagined.features.character

import com.mudreimagined.features.realm.RealmSchemaResolver
import com.mudreimagined.shared.database.DataSourceProvider
import org.postgresql.util.PSQLException
import java.sql.Connection
import java.util.UUID

data class PlayerSetting(
    val key: String,
    val value: String,
    val valueType: String = "string",
)

data class GrantedAbility(
    val id: Int = 0,
    val abilityId: Int,
    val abilityValue: Int,
)

data class PersistedInventoryItem(
    val itemTemplateId: Int,
    val usesLeft: Int,
    val wornSlot: String? = null,
)

data class PlayerRuntimeStateUpdate(
    val playerId: UUID,
    val level: Int,
    val experience: Long,
    val currentHp: Int,
    val hpRollSum: Int,
    val currentMana: Int,
    val maxMana: Int,
    val mapId: Int,
    val roomId: Int,
    val lives: Int,
    val characterPoints: Int,
    val alignment: Float,
    val kills: Int,
    val pvpDeaths: Int,
    val pvpScore: Int,
    val totalCopper: Long,
    val stats: Map<String, Int>,
    val knownSpellIds: Set<Int>,
    val inventoryItems: List<PersistedInventoryItem>,
)

data class PersistedPlayer(
    val id: UUID,
    val accountId: UUID,
    val firstName: String,
    val lastName: String,
    val raceId: Int,
    val classId: Int,
    val level: Int,
    val experience: Long,
    val currentHp: Int,
    val hpRollSum: Int,
    val currentMana: Int,
    val maxMana: Int,
    val mapId: Int,
    val roomId: Int,
    val lives: Int,
    val characterPoints: Int,
    val alignment: Float,
    val minEvilPoints: Int,
    val minutesInGame: Int,
    val kills: Int,
    val pvpDeaths: Int,
    val pvpScore: Int,
    val rerolled: Boolean,
    val fromReroll: Boolean,
    val sysPowers: Boolean,
    val stats: Map<String, Int>,
    val characteristics: Map<String, String>,
    val settings: Map<String, PlayerSetting>,
    val knownSpellIds: Set<Int>,
    val grantedAbilities: List<GrantedAbility>,
    val currencies: Map<String, Long>,
    val ignoredPlayerIds: Set<UUID>,
    val realmSchema: String? = null,
    val inventoryItems: List<PersistedInventoryItem> = emptyList(),
)

interface PlayerRepository {
    fun findById(playerId: UUID, realmId: Int? = null, realmSchema: String? = null): PersistedPlayer?
    fun findByAccountId(accountId: UUID, realmId: Int? = null, realmSchema: String? = null): List<PersistedPlayer>
    fun createPlayer(player: PersistedPlayer, realmId: Int? = null, realmSchema: String? = null): Result<PersistedPlayer>
    fun savePlayerRuntimeState(update: PlayerRuntimeStateUpdate, realmSchema: String? = null) {}
    fun upsertSetting(playerId: UUID, key: String, value: String, valueType: String = "string", realmSchema: String? = null)
    fun upsertCharacteristic(playerId: UUID, key: String, value: String, realmSchema: String? = null)
    fun upsertStat(playerId: UUID, statKey: String, baseValue: Int, realmSchema: String? = null)
    fun addKnownSpell(playerId: UUID, spellId: Int, realmSchema: String? = null)
    fun setCurrency(playerId: UUID, currencyType: String, amount: Long, realmSchema: String? = null)
}

class PostgresPlayerRepository(
    private val dataSourceProvider: DataSourceProvider,
    private val realmSchemaResolver: RealmSchemaResolver? = null,
) : PlayerRepository {

    private fun validateExplicitSchema(explicitSchema: String): String =
        realmSchemaResolver?.validateSchemaName(explicitSchema)
            ?: explicitSchema.trim().also {
                require(RealmSchemaResolver.VALID_SCHEMA_NAME_REGEX.matches(it)) {
                    "Invalid PostgreSQL realm schema name: '$explicitSchema'."
                }
            }

    private fun resolveForPlayer(playerId: UUID, explicitSchema: String? = null): String = when {
        !explicitSchema.isNullOrBlank() -> validateExplicitSchema(explicitSchema)
        else -> realmSchemaResolver?.resolveSchemaForPlayer(playerId)
            ?: RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA
    }

    private fun resolveForRealm(realmId: Int?, explicitSchema: String? = null): String = when {
        !explicitSchema.isNullOrBlank() -> validateExplicitSchema(explicitSchema)
        realmId != null && realmSchemaResolver != null -> realmSchemaResolver.resolveSchemaForRealmId(realmId)
        realmSchemaResolver != null -> realmSchemaResolver.defaultRealmSchema()
        else -> RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA
    }

    override fun findById(playerId: UUID, realmId: Int?, realmSchema: String?): PersistedPlayer? {
        val schema = when {
            !realmSchema.isNullOrBlank() -> validateExplicitSchema(realmSchema)
            realmId != null -> resolveForRealm(realmId)
            else -> resolveForPlayer(playerId)
        }
        dataSourceProvider.getConnection().use { conn ->
            return loadPlayer(conn, schema, playerId)
        }
    }

    override fun findByAccountId(accountId: UUID, realmId: Int?, realmSchema: String?): List<PersistedPlayer> {
        val schemas = when {
            !realmSchema.isNullOrBlank() -> listOf(validateExplicitSchema(realmSchema))
            realmId != null -> listOf(resolveForRealm(realmId))
            else -> realmSchemaResolver?.allActiveRealmSchemas() ?: listOf(RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA)
        }
        val players = mutableListOf<PersistedPlayer>()
        dataSourceProvider.getConnection().use { conn ->
            for (schema in schemas) {
                val ids = mutableListOf<UUID>()
                conn.prepareStatement("SELECT id FROM $schema.players WHERE account_id = ? ORDER BY id").use { stmt ->
                    stmt.setObject(1, accountId)
                    stmt.executeQuery().use { rs ->
                        while (rs.next()) ids.add(rs.getObject("id", UUID::class.java))
                    }
                }
                players.addAll(ids.mapNotNull { loadPlayer(conn, schema, it) })
            }
        }
        return players
    }

    override fun createPlayer(player: PersistedPlayer, realmId: Int?, realmSchema: String?): Result<PersistedPlayer> {
        val schema = resolveForRealm(realmId, realmSchema ?: player.realmSchema)
        return try {
            dataSourceProvider.getConnection().use { conn ->
                val prevAutoCommit = conn.autoCommit
                conn.autoCommit = false
                try {
                    val insertCore = """
                        INSERT INTO $schema.players (
                            account_id, first_name, last_name, race_id, class_id,
                            level, experience, current_hp, hp_roll_sum, current_mana, max_mana,
                            map_id, room_id, lives, character_points, alignment, min_evil_points,
                            minutes_in_game, kills, pvp_deaths, pvp_score, rerolled, from_reroll, sys_powers
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        RETURNING id
                    """.trimIndent()

                    val newId = conn.prepareStatement(insertCore).use { stmt ->
                        stmt.setObject(1, player.accountId)
                        stmt.setString(2, player.firstName)
                        stmt.setString(3, player.lastName)
                        stmt.setInt(4, player.raceId)
                        stmt.setInt(5, player.classId)
                        stmt.setInt(6, player.level)
                        stmt.setLong(7, player.experience)
                        stmt.setInt(8, player.currentHp)
                        stmt.setInt(9, player.hpRollSum)
                        stmt.setInt(10, player.currentMana)
                        stmt.setInt(11, player.maxMana)
                        stmt.setInt(12, player.mapId)
                        stmt.setInt(13, player.roomId)
                        stmt.setInt(14, player.lives)
                        stmt.setInt(15, player.characterPoints)
                        stmt.setFloat(16, player.alignment)
                        stmt.setInt(17, player.minEvilPoints)
                        stmt.setInt(18, player.minutesInGame)
                        stmt.setInt(19, player.kills)
                        stmt.setInt(20, player.pvpDeaths)
                        stmt.setInt(21, player.pvpScore)
                        stmt.setBoolean(22, player.rerolled)
                        stmt.setBoolean(23, player.fromReroll)
                        stmt.setBoolean(24, player.sysPowers)
                        stmt.executeQuery().use { rs ->
                            rs.next()
                            rs.getObject("id", UUID::class.java)
                        }
                    }

                    if (player.stats.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO $schema.player_stats (player_id, stat_key, base_value) VALUES (?, ?, ?)"
                        ).use { stmt ->
                            for ((k, v) in player.stats) {
                                stmt.setObject(1, newId)
                                stmt.setString(2, k)
                                stmt.setInt(3, v)
                                stmt.addBatch()
                            }
                            stmt.executeBatch()
                        }
                    }

                    if (player.characteristics.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO $schema.player_characteristics (player_id, characteristic_key, characteristic_value) VALUES (?, ?, ?)"
                        ).use { stmt ->
                            for ((k, v) in player.characteristics) {
                                stmt.setObject(1, newId)
                                stmt.setString(2, k)
                                stmt.setString(3, v)
                                stmt.addBatch()
                            }
                            stmt.executeBatch()
                        }
                    }

                    if (player.settings.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO $schema.player_settings (player_id, setting_key, setting_value, value_type) VALUES (?, ?, ?, ?)"
                        ).use { stmt ->
                            for (setting in player.settings.values) {
                                stmt.setObject(1, newId)
                                stmt.setString(2, setting.key)
                                stmt.setString(3, setting.value)
                                stmt.setString(4, setting.valueType)
                                stmt.addBatch()
                            }
                            stmt.executeBatch()
                        }
                    }

                    if (player.knownSpellIds.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO $schema.player_spells (player_id, spell_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
                        ).use { stmt ->
                            for (spellId in player.knownSpellIds) {
                                stmt.setObject(1, newId)
                                stmt.setInt(2, spellId)
                                stmt.addBatch()
                            }
                            stmt.executeBatch()
                        }
                    }

                    if (player.grantedAbilities.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO $schema.player_granted_abilities (player_id, ability_id, ability_value) VALUES (?, ?, ?)"
                        ).use { stmt ->
                            for (ab in player.grantedAbilities) {
                                stmt.setObject(1, newId)
                                stmt.setInt(2, ab.abilityId)
                                stmt.setInt(3, ab.abilityValue)
                                stmt.addBatch()
                            }
                            stmt.executeBatch()
                        }
                    }

                    if (player.currencies.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO $schema.player_currencies (player_id, currency_type, amount) VALUES (?, ?, ?)"
                        ).use { stmt ->
                            for ((currency, amount) in player.currencies) {
                                if (amount > 0L) {
                                    stmt.setObject(1, newId)
                                    stmt.setString(2, currency)
                                    stmt.setLong(3, amount)
                                    stmt.addBatch()
                                }
                            }
                            stmt.executeBatch()
                        }
                    }

                    conn.commit()
                    Result.success(loadPlayer(conn, schema, newId)!!)
                } catch (ex: Exception) {
                    conn.rollback()
                    throw ex
                } finally {
                    conn.autoCommit = prevAutoCommit
                }
            }
        } catch (ex: PSQLException) {
            if (ex.sqlState == "23514") {
                Result.failure(IllegalStateException(ex.serverErrorMessage?.message ?: "Character limit reached."))
            } else {
                Result.failure(ex)
            }
        }
    }

    override fun savePlayerRuntimeState(update: PlayerRuntimeStateUpdate, realmSchema: String?) {
        val schema = resolveForPlayer(update.playerId, realmSchema)
        dataSourceProvider.getConnection().use { conn ->
            val prevAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                // 1. Core player state (room, level, XP, HP/Mana, lives, CP, alignment, kills)
                val updateCoreSql = """
                    UPDATE $schema.players
                    SET level = ?,
                        experience = ?,
                        current_hp = ?,
                        hp_roll_sum = ?,
                        current_mana = ?,
                        max_mana = ?,
                        map_id = ?,
                        room_id = ?,
                        lives = ?,
                        character_points = ?,
                        alignment = ?,
                        kills = ?,
                        pvp_deaths = ?,
                        pvp_score = ?,
                        updated_at = now()
                    WHERE id = ?
                """.trimIndent()
                conn.prepareStatement(updateCoreSql).use { stmt ->
                    stmt.setInt(1, update.level)
                    stmt.setLong(2, update.experience)
                    stmt.setInt(3, update.currentHp)
                    stmt.setInt(4, update.hpRollSum)
                    stmt.setInt(5, update.currentMana)
                    stmt.setInt(6, update.maxMana)
                    stmt.setInt(7, update.mapId)
                    stmt.setInt(8, update.roomId)
                    stmt.setInt(9, update.lives)
                    stmt.setInt(10, update.characterPoints)
                    stmt.setFloat(11, update.alignment)
                    stmt.setInt(12, update.kills)
                    stmt.setInt(13, update.pvpDeaths)
                    stmt.setInt(14, update.pvpScore)
                    stmt.setObject(15, update.playerId)
                    stmt.executeUpdate()
                }

                // 2. Carried copper currency
                if (update.totalCopper <= 0L) {
                    conn.prepareStatement(
                        "DELETE FROM $schema.player_currencies WHERE player_id = ? AND currency_type = 'copper'"
                    ).use { stmt ->
                        stmt.setObject(1, update.playerId)
                        stmt.executeUpdate()
                    }
                } else {
                    conn.prepareStatement(
                        """
                        INSERT INTO $schema.player_currencies (player_id, currency_type, amount)
                        VALUES (?, 'copper', ?)
                        ON CONFLICT (player_id, currency_type)
                        DO UPDATE SET amount = EXCLUDED.amount
                        """.trimIndent()
                    ).use { stmt ->
                        stmt.setObject(1, update.playerId)
                        stmt.setLong(2, update.totalCopper)
                        stmt.executeUpdate()
                    }
                }

                // 3. Base stats
                if (update.stats.isNotEmpty()) {
                    conn.prepareStatement(
                        """
                        INSERT INTO $schema.player_stats (player_id, stat_key, base_value)
                        VALUES (?, ?, ?)
                        ON CONFLICT (player_id, stat_key)
                        DO UPDATE SET base_value = EXCLUDED.base_value
                        """.trimIndent()
                    ).use { stmt ->
                        for ((k, v) in update.stats) {
                            stmt.setObject(1, update.playerId)
                            stmt.setString(2, k)
                            stmt.setInt(3, v)
                            stmt.addBatch()
                        }
                        stmt.executeBatch()
                    }
                }

                // 4. Known spells
                if (update.knownSpellIds.isNotEmpty()) {
                    conn.prepareStatement(
                        "INSERT INTO $schema.player_spells (player_id, spell_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
                    ).use { stmt ->
                        for (spellId in update.knownSpellIds) {
                            stmt.setObject(1, update.playerId)
                            stmt.setInt(2, spellId)
                            stmt.addBatch()
                        }
                        stmt.executeBatch()
                    }
                }

                // 5. Inventory & worn equipment (replace player's owned items + worn slots atomically)
                conn.prepareStatement("DELETE FROM $schema.player_worn_items WHERE player_id = ?").use { stmt ->
                    stmt.setObject(1, update.playerId)
                    stmt.executeUpdate()
                }
                conn.prepareStatement(
                    "DELETE FROM $schema.item_locations WHERE location_type = 'PLAYER_INVENTORY'::content.item_location_type AND location_id = ?"
                ).use { stmt ->
                    stmt.setString(1, update.playerId.toString())
                    stmt.executeUpdate()
                }

                if (update.inventoryItems.isNotEmpty()) {
                    val insertItemSql = """
                        INSERT INTO $schema.item_locations (
                            item_type_id, uses_left, location_type, location_id, created_by_player_id, delete_at_maint
                        )
                        VALUES (?, ?, 'PLAYER_INVENTORY'::content.item_location_type, ?, ?, false)
                        RETURNING id
                    """.trimIndent()
                    val insertWornSql =
                        "INSERT INTO $schema.player_worn_items (player_id, item_id, wear_slot) VALUES (?, ?, ?)"

                    conn.prepareStatement(insertItemSql).use { itemStmt ->
                        conn.prepareStatement(insertWornSql).use { wornStmt ->
                            var hasWorn = false
                            for (item in update.inventoryItems) {
                                itemStmt.setInt(1, item.itemTemplateId)
                                itemStmt.setInt(2, item.usesLeft)
                                itemStmt.setString(3, update.playerId.toString())
                                itemStmt.setObject(4, update.playerId)
                                val insertedItemId = itemStmt.executeQuery().use { rs ->
                                    rs.next()
                                    rs.getInt("id")
                                }
                                if (!item.wornSlot.isNullOrBlank()) {
                                    wornStmt.setObject(1, update.playerId)
                                    wornStmt.setInt(2, insertedItemId)
                                    wornStmt.setString(3, item.wornSlot)
                                    wornStmt.addBatch()
                                    hasWorn = true
                                }
                            }
                            if (hasWorn) {
                                wornStmt.executeBatch()
                            }
                        }
                    }
                }

                // 6. Persist last_room_id and items_initialized markers
                val settingSql = """
                    INSERT INTO $schema.player_settings (player_id, setting_key, setting_value, value_type)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT (player_id, setting_key)
                    DO UPDATE SET setting_value = EXCLUDED.setting_value, value_type = EXCLUDED.value_type
                """.trimIndent()
                conn.prepareStatement(settingSql).use { stmt ->
                    stmt.setObject(1, update.playerId)
                    stmt.setString(2, "last_room_id")
                    stmt.setString(3, "${update.mapId}/${update.roomId}")
                    stmt.setString(4, "string")
                    stmt.addBatch()

                    stmt.setObject(1, update.playerId)
                    stmt.setString(2, "items_initialized")
                    stmt.setString(3, "true")
                    stmt.setString(4, "boolean")
                    stmt.addBatch()

                    stmt.executeBatch()
                }

                conn.commit()
            } catch (ex: Exception) {
                conn.rollback()
                throw ex
            } finally {
                conn.autoCommit = prevAutoCommit
            }
        }
    }

    override fun upsertSetting(playerId: UUID, key: String, value: String, valueType: String, realmSchema: String?) {
        val schema = resolveForPlayer(playerId, realmSchema)
        val sql = """
            INSERT INTO $schema.player_settings (player_id, setting_key, setting_value, value_type)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (player_id, setting_key)
            DO UPDATE SET setting_value = EXCLUDED.setting_value, value_type = EXCLUDED.value_type
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setObject(1, playerId)
                stmt.setString(2, key)
                stmt.setString(3, value)
                stmt.setString(4, valueType)
                stmt.executeUpdate()
            }
        }
    }

    override fun upsertCharacteristic(playerId: UUID, key: String, value: String, realmSchema: String?) {
        val schema = resolveForPlayer(playerId, realmSchema)
        val sql = """
            INSERT INTO $schema.player_characteristics (player_id, characteristic_key, characteristic_value)
            VALUES (?, ?, ?)
            ON CONFLICT (player_id, characteristic_key)
            DO UPDATE SET characteristic_value = EXCLUDED.characteristic_value
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setObject(1, playerId)
                stmt.setString(2, key)
                stmt.setString(3, value)
                stmt.executeUpdate()
            }
        }
    }

    override fun upsertStat(playerId: UUID, statKey: String, baseValue: Int, realmSchema: String?) {
        val schema = resolveForPlayer(playerId, realmSchema)
        val sql = """
            INSERT INTO $schema.player_stats (player_id, stat_key, base_value)
            VALUES (?, ?, ?)
            ON CONFLICT (player_id, stat_key)
            DO UPDATE SET base_value = EXCLUDED.base_value
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setObject(1, playerId)
                stmt.setString(2, statKey)
                stmt.setInt(3, baseValue)
                stmt.executeUpdate()
            }
        }
    }

    override fun addKnownSpell(playerId: UUID, spellId: Int, realmSchema: String?) {
        val schema = resolveForPlayer(playerId, realmSchema)
        val sql = "INSERT INTO $schema.player_spells (player_id, spell_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setObject(1, playerId)
                stmt.setInt(2, spellId)
                stmt.executeUpdate()
            }
        }
    }

    override fun setCurrency(playerId: UUID, currencyType: String, amount: Long, realmSchema: String?) {
        val schema = resolveForPlayer(playerId, realmSchema)
        dataSourceProvider.getConnection().use { conn ->
            if (amount <= 0L) {
                conn.prepareStatement(
                    "DELETE FROM $schema.player_currencies WHERE player_id = ? AND currency_type = ?"
                ).use { stmt ->
                    stmt.setObject(1, playerId)
                    stmt.setString(2, currencyType)
                    stmt.executeUpdate()
                }
            } else {
                conn.prepareStatement(
                    """
                    INSERT INTO $schema.player_currencies (player_id, currency_type, amount)
                    VALUES (?, ?, ?)
                    ON CONFLICT (player_id, currency_type)
                    DO UPDATE SET amount = EXCLUDED.amount
                    """.trimIndent()
                ).use { stmt ->
                    stmt.setObject(1, playerId)
                    stmt.setString(2, currencyType)
                    stmt.setLong(3, amount)
                    stmt.executeUpdate()
                }
            }
        }
    }

    private fun loadPlayer(conn: Connection, schema: String, playerId: UUID): PersistedPlayer? {
        val coreSql = """
            SELECT id, account_id, first_name, last_name, race_id, class_id,
                   level, experience, current_hp, hp_roll_sum, current_mana, max_mana,
                   map_id, room_id, lives, character_points, alignment, min_evil_points,
                   minutes_in_game, kills, pvp_deaths, pvp_score, rerolled, from_reroll, sys_powers
            FROM $schema.players
            WHERE id = ?
        """.trimIndent()

        var core: PersistedPlayer? = null
        conn.prepareStatement(coreSql).use { stmt ->
            stmt.setObject(1, playerId)
            stmt.executeQuery().use { rs ->
                if (!rs.next()) return null
                core = PersistedPlayer(
                    id = rs.getObject("id", UUID::class.java),
                    accountId = rs.getObject("account_id", UUID::class.java),
                    firstName = rs.getString("first_name") ?: "",
                    lastName = rs.getString("last_name") ?: "",
                    raceId = rs.getInt("race_id"),
                    classId = rs.getInt("class_id"),
                    level = rs.getInt("level"),
                    experience = rs.getLong("experience"),
                    currentHp = rs.getInt("current_hp"),
                    hpRollSum = rs.getInt("hp_roll_sum"),
                    currentMana = rs.getInt("current_mana"),
                    maxMana = rs.getInt("max_mana"),
                    mapId = rs.getInt("map_id"),
                    roomId = rs.getInt("room_id"),
                    lives = rs.getInt("lives"),
                    characterPoints = rs.getInt("character_points"),
                    alignment = rs.getFloat("alignment"),
                    minEvilPoints = rs.getInt("min_evil_points"),
                    minutesInGame = rs.getInt("minutes_in_game"),
                    kills = rs.getInt("kills"),
                    pvpDeaths = rs.getInt("pvp_deaths"),
                    pvpScore = rs.getInt("pvp_score"),
                    rerolled = rs.getBoolean("rerolled"),
                    fromReroll = rs.getBoolean("from_reroll"),
                    sysPowers = rs.getBoolean("sys_powers"),
                    stats = emptyMap(),
                    characteristics = emptyMap(),
                    settings = emptyMap(),
                    knownSpellIds = emptySet(),
                    grantedAbilities = emptyList(),
                    currencies = emptyMap(),
                    ignoredPlayerIds = emptySet(),
                )
            }
        }

        val stats = linkedMapOf<String, Int>()
        conn.prepareStatement("SELECT stat_key, base_value FROM $schema.player_stats WHERE player_id = ?").use { stmt ->
            stmt.setObject(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) stats[rs.getString("stat_key")] = rs.getInt("base_value")
            }
        }

        val characteristics = linkedMapOf<String, String>()
        conn.prepareStatement(
            "SELECT characteristic_key, characteristic_value FROM $schema.player_characteristics WHERE player_id = ?"
        ).use { stmt ->
            stmt.setObject(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    characteristics[rs.getString("characteristic_key")] = rs.getString("characteristic_value")
                }
            }
        }

        val settings = linkedMapOf<String, PlayerSetting>()
        conn.prepareStatement(
            "SELECT setting_key, setting_value, value_type FROM $schema.player_settings WHERE player_id = ?"
        ).use { stmt ->
            stmt.setObject(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    val key = rs.getString("setting_key")
                    settings[key] = PlayerSetting(
                        key = key,
                        value = rs.getString("setting_value"),
                        valueType = rs.getString("value_type"),
                    )
                }
            }
        }

        val spells = linkedSetOf<Int>()
        conn.prepareStatement("SELECT spell_id FROM $schema.player_spells WHERE player_id = ? ORDER BY spell_id").use { stmt ->
            stmt.setObject(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) spells.add(rs.getInt("spell_id"))
            }
        }

        val abilities = mutableListOf<GrantedAbility>()
        conn.prepareStatement(
            "SELECT id, ability_id, ability_value FROM $schema.player_granted_abilities WHERE player_id = ? ORDER BY id"
        ).use { stmt ->
            stmt.setObject(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    abilities.add(
                        GrantedAbility(
                            id = rs.getInt("id"),
                            abilityId = rs.getInt("ability_id"),
                            abilityValue = rs.getInt("ability_value"),
                        )
                    )
                }
            }
        }

        val currencies = linkedMapOf<String, Long>()
        conn.prepareStatement(
            "SELECT currency_type, amount FROM $schema.player_currencies WHERE player_id = ?"
        ).use { stmt ->
            stmt.setObject(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) currencies[rs.getString("currency_type")] = rs.getLong("amount")
            }
        }

        val ignores = linkedSetOf<UUID>()
        conn.prepareStatement(
            "SELECT ignored_player_id FROM $schema.player_ignores WHERE player_id = ?"
        ).use { stmt ->
            stmt.setObject(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) ignores.add(rs.getObject("ignored_player_id", UUID::class.java))
            }
        }

        val inventoryItems = mutableListOf<PersistedInventoryItem>()
        conn.prepareStatement(
            """
            SELECT i.item_type_id, i.uses_left, w.wear_slot
            FROM $schema.item_locations i
            LEFT JOIN $schema.player_worn_items w
              ON w.item_id = i.id AND w.player_id = ?
            WHERE i.location_type = 'PLAYER_INVENTORY'::content.item_location_type
              AND i.location_id = ?
            ORDER BY i.id
            """.trimIndent()
        ).use { stmt ->
            stmt.setObject(1, playerId)
            stmt.setString(2, playerId.toString())
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    inventoryItems.add(
                        PersistedInventoryItem(
                            itemTemplateId = rs.getInt("item_type_id"),
                            usesLeft = rs.getInt("uses_left"),
                            wornSlot = rs.getString("wear_slot"),
                        )
                    )
                }
            }
        }

        return core!!.copy(
            stats = stats,
            characteristics = characteristics,
            settings = settings,
            knownSpellIds = spells,
            grantedAbilities = abilities,
            currencies = currencies,
            ignoredPlayerIds = ignores,
            realmSchema = schema,
            inventoryItems = inventoryItems,
        )
    }
}
