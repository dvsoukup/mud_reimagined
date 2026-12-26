package com.mudreimagined.features.character

import com.mudreimagined.shared.database.DataSourceProvider
import org.postgresql.util.PSQLException
import java.sql.Connection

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

data class PersistedPlayer(
    val id: Int,
    val accountId: Int,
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
    val ignoredPlayerIds: Set<Int>,
)

interface PlayerRepository {
    fun findById(playerId: Int): PersistedPlayer?
    fun findByAccountId(accountId: Int): List<PersistedPlayer>
    fun createPlayer(player: PersistedPlayer): Result<PersistedPlayer>
    fun upsertSetting(playerId: Int, key: String, value: String, valueType: String = "string")
    fun upsertCharacteristic(playerId: Int, key: String, value: String)
    fun upsertStat(playerId: Int, statKey: String, baseValue: Int)
    fun addKnownSpell(playerId: Int, spellId: Int)
    fun setCurrency(playerId: Int, currencyType: String, amount: Long)
}

class PostgresPlayerRepository(
    private val dataSourceProvider: DataSourceProvider,
) : PlayerRepository {

    override fun findById(playerId: Int): PersistedPlayer? {
        dataSourceProvider.getConnection().use { conn ->
            return loadPlayer(conn, playerId)
        }
    }

    override fun findByAccountId(accountId: Int): List<PersistedPlayer> {
        val ids = mutableListOf<Int>()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement("SELECT id FROM state.players WHERE account_id = ? ORDER BY id").use { stmt ->
                stmt.setInt(1, accountId)
                stmt.executeQuery().use { rs ->
                    while (rs.next()) ids.add(rs.getInt("id"))
                }
            }
            return ids.mapNotNull { loadPlayer(conn, it) }
        }
    }

    override fun createPlayer(player: PersistedPlayer): Result<PersistedPlayer> {
        return try {
            dataSourceProvider.getConnection().use { conn ->
                val prevAutoCommit = conn.autoCommit
                conn.autoCommit = false
                try {
                    val insertCore = """
                        INSERT INTO state.players (
                            account_id, first_name, last_name, race_id, class_id,
                            level, experience, current_hp, hp_roll_sum, current_mana, max_mana,
                            map_id, room_id, lives, character_points, alignment, min_evil_points,
                            minutes_in_game, kills, pvp_deaths, pvp_score, rerolled, from_reroll, sys_powers
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        RETURNING id
                    """.trimIndent()

                    val newId = conn.prepareStatement(insertCore).use { stmt ->
                        stmt.setInt(1, player.accountId)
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
                            rs.getInt("id")
                        }
                    }

                    if (player.stats.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO state.player_stats (player_id, stat_key, base_value) VALUES (?, ?, ?)"
                        ).use { stmt ->
                            for ((k, v) in player.stats) {
                                stmt.setInt(1, newId)
                                stmt.setString(2, k)
                                stmt.setInt(3, v)
                                stmt.addBatch()
                            }
                            stmt.executeBatch()
                        }
                    }

                    if (player.characteristics.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO state.player_characteristics (player_id, characteristic_key, characteristic_value) VALUES (?, ?, ?)"
                        ).use { stmt ->
                            for ((k, v) in player.characteristics) {
                                stmt.setInt(1, newId)
                                stmt.setString(2, k)
                                stmt.setString(3, v)
                                stmt.addBatch()
                            }
                            stmt.executeBatch()
                        }
                    }

                    if (player.settings.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO state.player_settings (player_id, setting_key, setting_value, value_type) VALUES (?, ?, ?, ?)"
                        ).use { stmt ->
                            for (setting in player.settings.values) {
                                stmt.setInt(1, newId)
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
                            "INSERT INTO state.player_spells (player_id, spell_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
                        ).use { stmt ->
                            for (spellId in player.knownSpellIds) {
                                stmt.setInt(1, newId)
                                stmt.setInt(2, spellId)
                                stmt.addBatch()
                            }
                            stmt.executeBatch()
                        }
                    }

                    if (player.grantedAbilities.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO state.player_granted_abilities (player_id, ability_id, ability_value) VALUES (?, ?, ?)"
                        ).use { stmt ->
                            for (ab in player.grantedAbilities) {
                                stmt.setInt(1, newId)
                                stmt.setInt(2, ab.abilityId)
                                stmt.setInt(3, ab.abilityValue)
                                stmt.addBatch()
                            }
                            stmt.executeBatch()
                        }
                    }

                    if (player.currencies.isNotEmpty()) {
                        conn.prepareStatement(
                            "INSERT INTO state.player_currencies (player_id, currency_type, amount) VALUES (?, ?, ?)"
                        ).use { stmt ->
                            for ((currency, amount) in player.currencies) {
                                if (amount > 0L) {
                                    stmt.setInt(1, newId)
                                    stmt.setString(2, currency)
                                    stmt.setLong(3, amount)
                                    stmt.addBatch()
                                }
                            }
                            stmt.executeBatch()
                        }
                    }

                    conn.commit()
                    Result.success(loadPlayer(conn, newId)!!)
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

    override fun upsertSetting(playerId: Int, key: String, value: String, valueType: String) {
        val sql = """
            INSERT INTO state.player_settings (player_id, setting_key, setting_value, value_type)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (player_id, setting_key)
            DO UPDATE SET setting_value = EXCLUDED.setting_value, value_type = EXCLUDED.value_type
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setInt(1, playerId)
                stmt.setString(2, key)
                stmt.setString(3, value)
                stmt.setString(4, valueType)
                stmt.executeUpdate()
            }
        }
    }

    override fun upsertCharacteristic(playerId: Int, key: String, value: String) {
        val sql = """
            INSERT INTO state.player_characteristics (player_id, characteristic_key, characteristic_value)
            VALUES (?, ?, ?)
            ON CONFLICT (player_id, characteristic_key)
            DO UPDATE SET characteristic_value = EXCLUDED.characteristic_value
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setInt(1, playerId)
                stmt.setString(2, key)
                stmt.setString(3, value)
                stmt.executeUpdate()
            }
        }
    }

    override fun upsertStat(playerId: Int, statKey: String, baseValue: Int) {
        val sql = """
            INSERT INTO state.player_stats (player_id, stat_key, base_value)
            VALUES (?, ?, ?)
            ON CONFLICT (player_id, stat_key)
            DO UPDATE SET base_value = EXCLUDED.base_value
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setInt(1, playerId)
                stmt.setString(2, statKey)
                stmt.setInt(3, baseValue)
                stmt.executeUpdate()
            }
        }
    }

    override fun addKnownSpell(playerId: Int, spellId: Int) {
        val sql = "INSERT INTO state.player_spells (player_id, spell_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setInt(1, playerId)
                stmt.setInt(2, spellId)
                stmt.executeUpdate()
            }
        }
    }

    override fun setCurrency(playerId: Int, currencyType: String, amount: Long) {
        dataSourceProvider.getConnection().use { conn ->
            if (amount <= 0L) {
                conn.prepareStatement(
                    "DELETE FROM state.player_currencies WHERE player_id = ? AND currency_type = ?"
                ).use { stmt ->
                    stmt.setInt(1, playerId)
                    stmt.setString(2, currencyType)
                    stmt.executeUpdate()
                }
            } else {
                conn.prepareStatement(
                    """
                    INSERT INTO state.player_currencies (player_id, currency_type, amount)
                    VALUES (?, ?, ?)
                    ON CONFLICT (player_id, currency_type)
                    DO UPDATE SET amount = EXCLUDED.amount
                    """.trimIndent()
                ).use { stmt ->
                    stmt.setInt(1, playerId)
                    stmt.setString(2, currencyType)
                    stmt.setLong(3, amount)
                    stmt.executeUpdate()
                }
            }
        }
    }

    private fun loadPlayer(conn: Connection, playerId: Int): PersistedPlayer? {
        val coreSql = """
            SELECT id, account_id, first_name, last_name, race_id, class_id,
                   level, experience, current_hp, hp_roll_sum, current_mana, max_mana,
                   map_id, room_id, lives, character_points, alignment, min_evil_points,
                   minutes_in_game, kills, pvp_deaths, pvp_score, rerolled, from_reroll, sys_powers
            FROM state.players
            WHERE id = ?
        """.trimIndent()

        var core: PersistedPlayer? = null
        conn.prepareStatement(coreSql).use { stmt ->
            stmt.setInt(1, playerId)
            stmt.executeQuery().use { rs ->
                if (!rs.next()) return null
                core = PersistedPlayer(
                    id = rs.getInt("id"),
                    accountId = rs.getInt("account_id"),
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
        conn.prepareStatement("SELECT stat_key, base_value FROM state.player_stats WHERE player_id = ?").use { stmt ->
            stmt.setInt(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) stats[rs.getString("stat_key")] = rs.getInt("base_value")
            }
        }

        val characteristics = linkedMapOf<String, String>()
        conn.prepareStatement(
            "SELECT characteristic_key, characteristic_value FROM state.player_characteristics WHERE player_id = ?"
        ).use { stmt ->
            stmt.setInt(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    characteristics[rs.getString("characteristic_key")] = rs.getString("characteristic_value")
                }
            }
        }

        val settings = linkedMapOf<String, PlayerSetting>()
        conn.prepareStatement(
            "SELECT setting_key, setting_value, value_type FROM state.player_settings WHERE player_id = ?"
        ).use { stmt ->
            stmt.setInt(1, playerId)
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
        conn.prepareStatement("SELECT spell_id FROM state.player_spells WHERE player_id = ? ORDER BY spell_id").use { stmt ->
            stmt.setInt(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) spells.add(rs.getInt("spell_id"))
            }
        }

        val abilities = mutableListOf<GrantedAbility>()
        conn.prepareStatement(
            "SELECT id, ability_id, ability_value FROM state.player_granted_abilities WHERE player_id = ? ORDER BY id"
        ).use { stmt ->
            stmt.setInt(1, playerId)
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
            "SELECT currency_type, amount FROM state.player_currencies WHERE player_id = ?"
        ).use { stmt ->
            stmt.setInt(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) currencies[rs.getString("currency_type")] = rs.getLong("amount")
            }
        }

        val ignores = linkedSetOf<Int>()
        conn.prepareStatement(
            "SELECT ignored_player_id FROM state.player_ignores WHERE player_id = ?"
        ).use { stmt ->
            stmt.setInt(1, playerId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) ignores.add(rs.getInt("ignored_player_id"))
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
        )
    }
}
