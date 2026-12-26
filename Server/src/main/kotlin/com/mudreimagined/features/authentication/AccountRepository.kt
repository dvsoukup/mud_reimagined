package com.mudreimagined.features.authentication

import com.mudreimagined.shared.database.DataSourceProvider
import org.postgresql.util.PSQLException
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Persistence contract for account credentials, 2FA state, sessions, and character listings.
 */
interface AccountRepository {
    fun createAccount(
        email: String,
        passwordHash: String,
        displayName: String = "",
        isSysop: Boolean = false,
    ): Account

    fun findById(accountId: Int): Account?
    fun findByEmail(email: String): Account?
    fun updateLastLogin(accountId: Int, ipAddress: String?)
    fun updateTwoFactorSecret(accountId: Int, secret: String?, enabled: Boolean)
    fun countCharacters(accountId: Int): Int
    fun listCharacters(accountId: Int): List<AccountCharacterSummary>
    fun createSession(accountId: Int, sessionToken: String, ipAddress: String?): AccountSession
    fun enterRealm(sessionToken: String, accountId: Int, playerId: Int): Result<AccountSession>
    fun leaveRealm(sessionToken: String)
    fun disconnectSession(sessionToken: String)
    fun findActiveRealmSession(accountId: Int): AccountSession?
    fun findSessionByToken(sessionToken: String): AccountSession?
}

/**
 * PostgreSQL-backed implementation of [AccountRepository] operating against `state.accounts`,
 * `state.account_sessions`, and `state.players`.
 */
class PostgresAccountRepository(
    private val dataSourceProvider: DataSourceProvider,
) : AccountRepository {

    private data class AccountSecurityMetadata(
        val displayName: String = "",
        val totpSecret: String? = null,
        val totpEnabled: Boolean = false,
    )

    // In-memory metadata overlay for fields not yet present on legacy state.accounts tables.
    private val securityMetadataByAccountId = ConcurrentHashMap<Int, AccountSecurityMetadata>()

    override fun createAccount(
        email: String,
        passwordHash: String,
        displayName: String,
        isSysop: Boolean,
    ): Account {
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
                    val base = mapAccount(rs)
                    securityMetadataByAccountId[base.id] = AccountSecurityMetadata(displayName = displayName)
                    return base.copy(displayName = displayName)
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

    override fun updateTwoFactorSecret(accountId: Int, secret: String?, enabled: Boolean) {
        securityMetadataByAccountId.compute(accountId) { _, existing ->
            (existing ?: AccountSecurityMetadata()).copy(
                totpSecret = secret,
                totpEnabled = enabled,
            )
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
                            ),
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
                SQL_STATE_UNIQUE_VIOLATION -> Result.failure(
                    IllegalStateException("Account already has a character logged into the realm."),
                )
                SQL_STATE_FOREIGN_KEY_VIOLATION -> Result.failure(
                    IllegalArgumentException("Character $playerId does not belong to account $accountId."),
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

    private fun mapAccount(rs: ResultSet): Account {
        val id = rs.getInt("id")
        val metadata = securityMetadataByAccountId[id]
        return Account(
            id = id,
            email = rs.getString("email"),
            passwordHash = rs.getString("password_hash"),
            displayName = metadata?.displayName.orEmpty(),
            status = rs.getString("status"),
            isSysop = rs.getBoolean("is_sysop"),
            totpSecret = metadata?.totpSecret,
            totpEnabled = metadata?.totpEnabled ?: false,
            lastKnownIp = rs.getString("last_known_ip"),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            updatedAt = rs.getTimestamp("updated_at").toInstant(),
            lastLoginAt = rs.getTimestamp("last_login_at")?.toInstant(),
        )
    }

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

    companion object {
        private const val SQL_STATE_UNIQUE_VIOLATION = "23505"
        private const val SQL_STATE_FOREIGN_KEY_VIOLATION = "23503"
    }
}

/**
 * Thread-safe in-memory implementation of [AccountRepository] for unit testing and offline development.
 * Enforces unique case-insensitive emails, character ownership, and the single active realm character rule.
 */
class InMemoryAccountRepository : AccountRepository {
    private val nextAccountId = AtomicInteger(1)
    private val nextSessionId = AtomicInteger(1)
    private val accountsById = ConcurrentHashMap<Int, Account>()
    private val sessionsByToken = ConcurrentHashMap<String, AccountSession>()
    private val charactersByAccountId = ConcurrentHashMap<Int, MutableList<AccountCharacterSummary>>()

    /**
     * Registers a character summary under an account for offline development and unit testing.
     */
    fun addCharacter(summary: AccountCharacterSummary) {
        charactersByAccountId
            .computeIfAbsent(summary.accountId) { mutableListOf() }
            .add(summary)
    }

    /**
     * Updates an account's status (e.g. "suspended", "banned") for testing or moderation flows.
     */
    fun updateAccountStatus(accountId: Int, status: String) {
        accountsById.computeIfPresent(accountId) { _, existing ->
            existing.copy(status = status, updatedAt = Instant.now())
        }
    }

    override fun createAccount(
        email: String,
        passwordHash: String,
        displayName: String,
        isSysop: Boolean,
    ): Account {
        val normalized = email.trim().lowercase()
        synchronized(accountsById) {
            if (accountsById.values.any { it.email.equals(normalized, ignoreCase = true) }) {
                throw IllegalStateException("An account with email '$normalized' already exists.")
            }
            val now = Instant.now()
            val account = Account(
                id = nextAccountId.getAndIncrement(),
                email = normalized,
                passwordHash = passwordHash,
                displayName = displayName,
                isSysop = isSysop,
                createdAt = now,
                updatedAt = now,
            )
            accountsById[account.id] = account
            return account
        }
    }

    override fun findById(accountId: Int): Account? = accountsById[accountId]

    override fun findByEmail(email: String): Account? =
        accountsById.values.firstOrNull { it.email.equals(email.trim(), ignoreCase = true) }

    override fun updateLastLogin(accountId: Int, ipAddress: String?) {
        accountsById.computeIfPresent(accountId) { _, existing ->
            val now = Instant.now()
            existing.copy(
                lastLoginAt = now,
                lastKnownIp = ipAddress ?: existing.lastKnownIp,
                updatedAt = now,
            )
        }
    }

    override fun updateTwoFactorSecret(accountId: Int, secret: String?, enabled: Boolean) {
        accountsById.computeIfPresent(accountId) { _, existing ->
            existing.copy(
                totpSecret = secret,
                totpEnabled = enabled,
                updatedAt = Instant.now(),
            )
        }
    }

    override fun countCharacters(accountId: Int): Int =
        charactersByAccountId[accountId]?.size ?: 0

    override fun listCharacters(accountId: Int): List<AccountCharacterSummary> =
        charactersByAccountId[accountId]?.toList() ?: emptyList()

    override fun createSession(accountId: Int, sessionToken: String, ipAddress: String?): AccountSession {
        val now = Instant.now()
        val session = AccountSession(
            id = nextSessionId.getAndIncrement(),
            accountId = accountId,
            playerId = null,
            sessionToken = sessionToken,
            ipAddress = ipAddress,
            connectedAt = now,
            lastActivityAt = now,
            disconnectedAt = null,
        )
        sessionsByToken[sessionToken] = session
        return session
    }

    override fun enterRealm(sessionToken: String, accountId: Int, playerId: Int): Result<AccountSession> {
        synchronized(sessionsByToken) {
            val session = sessionsByToken[sessionToken]
            if (session == null || session.accountId != accountId || session.disconnectedAt != null) {
                return Result.failure(IllegalStateException("Active session not found for account."))
            }
            val activeOther = sessionsByToken.values.firstOrNull {
                it.accountId == accountId &&
                    it.disconnectedAt == null &&
                    it.playerId != null &&
                    it.sessionToken != sessionToken
            }
            if (activeOther != null) {
                return Result.failure(
                    IllegalStateException("Account already has a character logged into the realm."),
                )
            }
            val ownedCharacters = charactersByAccountId[accountId]
            if (!ownedCharacters.isNullOrEmpty() && ownedCharacters.none { it.playerId == playerId }) {
                return Result.failure(
                    IllegalArgumentException("Character $playerId does not belong to account $accountId."),
                )
            }
            val updated = session.copy(playerId = playerId, lastActivityAt = Instant.now())
            sessionsByToken[sessionToken] = updated
            return Result.success(updated)
        }
    }

    override fun leaveRealm(sessionToken: String) {
        sessionsByToken.computeIfPresent(sessionToken) { _, existing ->
            if (existing.disconnectedAt == null) {
                existing.copy(playerId = null, lastActivityAt = Instant.now())
            } else {
                existing
            }
        }
    }

    override fun disconnectSession(sessionToken: String) {
        sessionsByToken.computeIfPresent(sessionToken) { _, existing ->
            if (existing.disconnectedAt == null) {
                val now = Instant.now()
                existing.copy(playerId = null, disconnectedAt = now, lastActivityAt = now)
            } else {
                existing
            }
        }
    }

    override fun findActiveRealmSession(accountId: Int): AccountSession? =
        sessionsByToken.values.firstOrNull {
            it.accountId == accountId && it.disconnectedAt == null && it.playerId != null
        }

    override fun findSessionByToken(sessionToken: String): AccountSession? =
        sessionsByToken[sessionToken]
}
