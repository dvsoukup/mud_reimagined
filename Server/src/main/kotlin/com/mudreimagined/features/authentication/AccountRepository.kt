package com.mudreimagined.features.authentication

import com.mudreimagined.shared.database.DataSourceProvider
import org.postgresql.util.PSQLException
import java.sql.ResultSet
import java.sql.Types

interface AccountRepository {
    fun createAccount(email: String, passwordHash: String, isSysop: Boolean = false): Account
    fun findById(accountId: Int): Account?
    fun findByEmail(email: String): Account?
    fun updateLastLogin(accountId: Int, ipAddress: String?)
    fun countCharacters(accountId: Int): Int
    fun listCharacters(accountId: Int): List<AccountCharacterSummary>
    fun createSession(accountId: Int, sessionToken: String, ipAddress: String?): AccountSession
    fun enterRealm(sessionToken: String, accountId: Int, playerId: Int): Result<AccountSession>
    fun leaveRealm(sessionToken: String)
    fun disconnectSession(sessionToken: String)
    fun findActiveRealmSession(accountId: Int): AccountSession?
    fun findSessionByToken(sessionToken: String): AccountSession?
}

class PostgresAccountRepository(
    private val dataSourceProvider: DataSourceProvider,
) : AccountRepository {

    override fun createAccount(email: String, passwordHash: String, isSysop: Boolean): Account {
        val sql = """
            INSERT INTO state.accounts (email, password_hash, is_sysop)
            VALUES (?, ?, ?)
            RETURNING id, email, password_hash, status, is_sysop, last_known_ip, created_at, updated_at, last_login_at
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setString(1, email.trim().lowercase())
                stmt.setString(2, passwordHash)
                stmt.setBoolean(3, isSysop)
                stmt.executeQuery().use { rs ->
                    rs.next()
                    return mapAccount(rs)
                }
            }
        }
    }

    override fun findById(accountId: Int): Account? {
        val sql = """
            SELECT id, email, password_hash, status, is_sysop, last_known_ip, created_at, updated_at, last_login_at
            FROM state.accounts
            WHERE id = ?
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setInt(1, accountId)
                stmt.executeQuery().use { rs ->
                    return if (rs.next()) mapAccount(rs) else null
                }
            }
        }
    }

    override fun findByEmail(email: String): Account? {
        val sql = """
            SELECT id, email, password_hash, status, is_sysop, last_known_ip, created_at, updated_at, last_login_at
            FROM state.accounts
            WHERE lower(email) = lower(?)
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setString(1, email.trim())
                stmt.executeQuery().use { rs ->
                    return if (rs.next()) mapAccount(rs) else null
                }
            }
        }
    }

    override fun updateLastLogin(accountId: Int, ipAddress: String?) {
        val sql = """
            UPDATE state.accounts
            SET last_login_at = now(), last_known_ip = COALESCE(?, last_known_ip), updated_at = now()
            WHERE id = ?
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                if (ipAddress != null) stmt.setString(1, ipAddress) else stmt.setNull(1, Types.VARCHAR)
                stmt.setInt(2, accountId)
                stmt.executeUpdate()
            }
        }
    }

    override fun countCharacters(accountId: Int): Int {
        val sql = "SELECT count(*) FROM state.players WHERE account_id = ?"
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setInt(1, accountId)
                stmt.executeQuery().use { rs ->
                    rs.next()
                    return rs.getInt(1)
                }
            }
        }
    }

    override fun listCharacters(accountId: Int): List<AccountCharacterSummary> {
        val sql = """
            SELECT id, account_id, first_name, last_name, race_id, class_id, level, map_id, room_id
            FROM state.players
            WHERE account_id = ?
            ORDER BY id
        """.trimIndent()
        val result = mutableListOf<AccountCharacterSummary>()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setInt(1, accountId)
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        result.add(
                            AccountCharacterSummary(
                                playerId = rs.getInt("id"),
                                accountId = rs.getInt("account_id"),
                                firstName = rs.getString("first_name") ?: "",
                                lastName = rs.getString("last_name") ?: "",
                                raceId = rs.getInt("race_id"),
                                classId = rs.getInt("class_id"),
                                level = rs.getInt("level"),
                                mapId = rs.getInt("map_id"),
                                roomId = rs.getInt("room_id"),
                            )
                        )
                    }
                }
            }
        }
        return result
    }

    override fun createSession(accountId: Int, sessionToken: String, ipAddress: String?): AccountSession {
        val sql = """
            INSERT INTO state.account_sessions (account_id, session_token, ip_address)
            VALUES (?, ?, ?)
            RETURNING id, account_id, player_id, session_token, ip_address, connected_at, last_activity_at, disconnected_at
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setInt(1, accountId)
                stmt.setString(2, sessionToken)
                if (ipAddress != null) stmt.setString(3, ipAddress) else stmt.setNull(3, Types.VARCHAR)
                stmt.executeQuery().use { rs ->
                    rs.next()
                    return mapSession(rs)
                }
            }
        }
    }

    override fun enterRealm(sessionToken: String, accountId: Int, playerId: Int): Result<AccountSession> {
        val sql = """
            UPDATE state.account_sessions
            SET player_id = ?, last_activity_at = now()
            WHERE session_token = ? AND account_id = ? AND disconnected_at IS NULL
            RETURNING id, account_id, player_id, session_token, ip_address, connected_at, last_activity_at, disconnected_at
        """.trimIndent()
        return try {
            dataSourceProvider.getConnection().use { conn ->
                conn.prepareStatement(sql).use { stmt ->
                    stmt.setInt(1, playerId)
                    stmt.setString(2, sessionToken)
                    stmt.setInt(3, accountId)
                    stmt.executeQuery().use { rs ->
                        if (rs.next()) {
                            Result.success(mapSession(rs))
                        } else {
                            Result.failure(IllegalStateException("Active session not found for account."))
                        }
                    }
                }
            }
        } catch (ex: PSQLException) {
            when (ex.sqlState) {
                "23505" -> Result.failure(
                    IllegalStateException("Account already has a character logged into the realm.")
                )
                "23503" -> Result.failure(
                    IllegalArgumentException("Character $playerId does not belong to account $accountId.")
                )
                else -> Result.failure(ex)
            }
        }
    }

    override fun leaveRealm(sessionToken: String) {
        val sql = """
            UPDATE state.account_sessions
            SET player_id = NULL, last_activity_at = now()
            WHERE session_token = ? AND disconnected_at IS NULL
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setString(1, sessionToken)
                stmt.executeUpdate()
            }
        }
    }

    override fun disconnectSession(sessionToken: String) {
        val sql = """
            UPDATE state.account_sessions
            SET player_id = NULL, disconnected_at = now(), last_activity_at = now()
            WHERE session_token = ? AND disconnected_at IS NULL
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setString(1, sessionToken)
                stmt.executeUpdate()
            }
        }
    }

    override fun findActiveRealmSession(accountId: Int): AccountSession? {
        val sql = """
            SELECT id, account_id, player_id, session_token, ip_address, connected_at, last_activity_at, disconnected_at
            FROM state.account_sessions
            WHERE account_id = ? AND disconnected_at IS NULL AND player_id IS NOT NULL
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setInt(1, accountId)
                stmt.executeQuery().use { rs ->
                    return if (rs.next()) mapSession(rs) else null
                }
            }
        }
    }

    override fun findSessionByToken(sessionToken: String): AccountSession? {
        val sql = """
            SELECT id, account_id, player_id, session_token, ip_address, connected_at, last_activity_at, disconnected_at
            FROM state.account_sessions
            WHERE session_token = ?
        """.trimIndent()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setString(1, sessionToken)
                stmt.executeQuery().use { rs ->
                    return if (rs.next()) mapSession(rs) else null
                }
            }
        }
    }

    private fun mapAccount(rs: ResultSet): Account = Account(
        id = rs.getInt("id"),
        email = rs.getString("email"),
        passwordHash = rs.getString("password_hash"),
        status = rs.getString("status"),
        isSysop = rs.getBoolean("is_sysop"),
        lastKnownIp = rs.getString("last_known_ip"),
        createdAt = rs.getTimestamp("created_at").toInstant(),
        updatedAt = rs.getTimestamp("updated_at").toInstant(),
        lastLoginAt = rs.getTimestamp("last_login_at")?.toInstant(),
    )

    private fun mapSession(rs: ResultSet): AccountSession {
        val pid = rs.getObject("player_id") as? Int
        return AccountSession(
            id = rs.getInt("id"),
            accountId = rs.getInt("account_id"),
            playerId = pid,
            sessionToken = rs.getString("session_token"),
            ipAddress = rs.getString("ip_address"),
            connectedAt = rs.getTimestamp("connected_at").toInstant(),
            lastActivityAt = rs.getTimestamp("last_activity_at").toInstant(),
            disconnectedAt = rs.getTimestamp("disconnected_at")?.toInstant(),
        )
    }
}
