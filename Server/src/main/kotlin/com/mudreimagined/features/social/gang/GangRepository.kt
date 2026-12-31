package com.mudreimagined.features.social.gang

import com.mudreimagined.features.realm.RealmSchemaResolver
import com.mudreimagined.shared.database.DataSourceProvider
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Persistence abstraction for player gangs and their ranked rosters (F-031).
 */
interface GangRepository {
    /** Creates a new gang with the founding [leaderPlayerKey] assigned [GangRank.LEADER]. */
    fun createGang(
        name: String,
        leaderPlayerKey: String,
        leaderName: String,
        createdAtEpochMs: Long,
    ): Gang

    /** Finds a gang by its unique numeric [gangId], or `null` if absent. */
    fun findGangById(gangId: Int): Gang?

    /** Finds a gang by case-insensitive [name], or `null` if absent. */
    fun findGangByName(name: String): Gang?

    /** Finds the gang containing [playerKey], or `null` if the player is not in a gang. */
    fun findGangByMember(playerKey: String): Gang?

    /** Adds [member] to [gangId] and returns the updated [Gang], or `null` if the gang does not exist. */
    fun addMember(gangId: Int, member: GangMember): Gang?

    /** Removes [playerKey] from [gangId] and returns the updated [Gang], or `null` if the gang does not exist. */
    fun removeMember(gangId: Int, playerKey: String): Gang?

    /** Updates [playerKey]'s rank within [gangId] and returns the updated [Gang], or `null` if absent. */
    fun updateMemberRank(gangId: Int, playerKey: String, newRank: GangRank): Gang?

    /** Updates the recorded leader of [gangId] to [newLeaderPlayerKey] and returns the updated [Gang]. */
    fun updateLeader(gangId: Int, newLeaderPlayerKey: String): Gang?

    /** Permanently deletes [gangId] and all of its membership rows. */
    fun deleteGang(gangId: Int): Boolean
}

/**
 * Thread-safe in-memory [GangRepository] for unit tests and local development without PostgreSQL.
 */
class InMemoryGangRepository : GangRepository {
    private val nextId = AtomicInteger(INITIAL_GANG_ID)
    private val gangsById = ConcurrentHashMap<Int, Gang>()
    private val memberToGangId = ConcurrentHashMap<String, Int>()

    override fun createGang(
        name: String,
        leaderPlayerKey: String,
        leaderName: String,
        createdAtEpochMs: Long,
    ): Gang {
        val id = nextId.getAndIncrement()
        val leaderMember = GangMember(
            gangId = id,
            playerKey = leaderPlayerKey,
            playerName = leaderName,
            rank = GangRank.LEADER,
            joinedAtEpochMs = createdAtEpochMs,
        )
        val gang = Gang(
            id = id,
            name = name,
            experience = INITIAL_EXPERIENCE,
            leaderPlayerKey = leaderPlayerKey,
            createdAtEpochMs = createdAtEpochMs,
            members = listOf(leaderMember),
        )
        gangsById[id] = gang
        memberToGangId[leaderPlayerKey] = id
        return gang
    }

    override fun findGangById(gangId: Int): Gang? = gangsById[gangId]

    override fun findGangByName(name: String): Gang? {
        val target = name.trim()
        return gangsById.values.firstOrNull { it.name.equals(target, ignoreCase = true) }
    }

    override fun findGangByMember(playerKey: String): Gang? {
        val gangId = memberToGangId[playerKey] ?: return null
        return gangsById[gangId]
    }

    override fun addMember(gangId: Int, member: GangMember): Gang? {
        val existing = gangsById[gangId] ?: return null
        val updated = existing.copy(members = existing.members + member)
        gangsById[gangId] = updated
        memberToGangId[member.playerKey] = gangId
        return updated
    }

    override fun removeMember(gangId: Int, playerKey: String): Gang? {
        val existing = gangsById[gangId] ?: return null
        val updated = existing.copy(members = existing.members.filterNot { it.playerKey == playerKey })
        gangsById[gangId] = updated
        memberToGangId.remove(playerKey)
        return updated
    }

    override fun updateMemberRank(gangId: Int, playerKey: String, newRank: GangRank): Gang? {
        val existing = gangsById[gangId] ?: return null
        val updatedMembers = existing.members.map { member ->
            if (member.playerKey == playerKey) member.copy(rank = newRank) else member
        }
        val updated = existing.copy(members = updatedMembers)
        gangsById[gangId] = updated
        return updated
    }

    override fun updateLeader(gangId: Int, newLeaderPlayerKey: String): Gang? {
        val existing = gangsById[gangId] ?: return null
        val updated = existing.copy(leaderPlayerKey = newLeaderPlayerKey)
        gangsById[gangId] = updated
        return updated
    }

    override fun deleteGang(gangId: Int): Boolean {
        val removed = gangsById.remove(gangId) ?: return false
        for (member in removed.members) {
            memberToGangId.remove(member.playerKey)
        }
        return true
    }

    companion object {
        private const val INITIAL_GANG_ID = 1
        private const val INITIAL_EXPERIENCE = 0L
    }
}

/**
 * PostgreSQL-backed [GangRepository] dynamically resolving per-realm `<realm_schema>.gangs`
 * and `<realm_schema>.gang_members` via [RealmSchemaResolver].
 *
 * @param dataSourceProvider Shared HikariCP data source provider.
 * @param realmSchemaResolver Dynamic resolver mapping players/realms to their PostgreSQL schema.
 */
class PostgresGangRepository(
    private val dataSourceProvider: DataSourceProvider,
    private val realmSchemaResolver: RealmSchemaResolver? = null,
) : GangRepository {

    private val gangSchemaCache = ConcurrentHashMap<Int, String>()

    private fun resolveForPlayer(playerId: UUID): String =
        realmSchemaResolver?.resolveSchemaForPlayer(playerId)
            ?: RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA

    private fun allSchemas(): List<String> =
        realmSchemaResolver?.allActiveRealmSchemas()
            ?: listOf(RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA)

    override fun createGang(
        name: String,
        leaderPlayerKey: String,
        leaderName: String,
        createdAtEpochMs: Long,
    ): Gang {
        val leaderId = parsePlayerUuid(leaderPlayerKey)
        val schema = resolveForPlayer(leaderId)
        val createdTimestamp = Timestamp.from(Instant.ofEpochMilli(createdAtEpochMs))

        dataSourceProvider.getConnection().use { conn ->
            conn.autoCommit = false
            try {
                val gangId = conn.prepareStatement(sqlInsertGang(schema)).use { stmt ->
                    stmt.setString(1, name)
                    stmt.setLong(2, INITIAL_EXPERIENCE)
                    stmt.setObject(3, leaderId)
                    stmt.setTimestamp(4, createdTimestamp)
                    stmt.executeQuery().use { rs ->
                        check(rs.next()) { "Failed to insert gang '$name'." }
                        rs.getInt(1)
                    }
                }

                conn.prepareStatement(sqlInsertMember(schema)).use { stmt ->
                    stmt.setInt(1, gangId)
                    stmt.setObject(2, leaderId)
                    stmt.setTimestamp(3, createdTimestamp)
                    stmt.setObject(4, null)
                    stmt.setString(5, GangRank.LEADER.name)
                    stmt.executeUpdate()
                }

                conn.commit()
                gangSchemaCache[gangId] = schema
                return Gang(
                    id = gangId,
                    name = name,
                    experience = INITIAL_EXPERIENCE,
                    leaderPlayerKey = leaderPlayerKey,
                    createdAtEpochMs = createdAtEpochMs,
                    members = listOf(
                        GangMember(
                            gangId = gangId,
                            playerKey = leaderPlayerKey,
                            playerName = leaderName,
                            rank = GangRank.LEADER,
                            joinedAtEpochMs = createdAtEpochMs,
                        ),
                    ),
                )
            } catch (ex: Exception) {
                conn.rollback()
                throw ex
            } finally {
                conn.autoCommit = true
            }
        }
    }

    override fun findGangById(gangId: Int): Gang? =
        dataSourceProvider.getConnection().use { conn ->
            gangSchemaCache[gangId]?.let { cached ->
                return@use loadGangById(conn, cached, gangId)
            }
            for (schema in allSchemas()) {
                val found = loadGangById(conn, schema, gangId)
                if (found != null) {
                    gangSchemaCache[gangId] = schema
                    return@use found
                }
            }
            null
        }

    override fun findGangByName(name: String): Gang? =
        dataSourceProvider.getConnection().use { conn ->
            for (schema in allSchemas()) {
                val gangId = conn.prepareStatement(sqlFindGangIdByName(schema)).use { stmt ->
                    stmt.setString(1, name.trim())
                    stmt.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else null }
                }
                if (gangId != null) {
                    return@use loadGangById(conn, schema, gangId)
                }
            }
            null
        }

    override fun findGangByMember(playerKey: String): Gang? {
        val playerId = tryParsePlayerUuid(playerKey) ?: return null
        val schema = resolveForPlayer(playerId)
        return dataSourceProvider.getConnection().use { conn ->
            val gangId = conn.prepareStatement(sqlFindGangIdByMember(schema)).use { stmt ->
                stmt.setObject(1, playerId)
                stmt.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else null }
            } ?: return@use null
            loadGangById(conn, schema, gangId)
        }
    }

    override fun addMember(gangId: Int, member: GangMember): Gang? {
        val playerId = parsePlayerUuid(member.playerKey)
        val schema = resolveForPlayer(playerId)
        val inviterId = member.invitedByPlayerKey?.let { tryParsePlayerUuid(it) }
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sqlInsertMember(schema)).use { stmt ->
                stmt.setInt(1, gangId)
                stmt.setObject(2, playerId)
                stmt.setTimestamp(3, Timestamp.from(Instant.ofEpochMilli(member.joinedAtEpochMs)))
                if (inviterId != null) stmt.setObject(4, inviterId) else stmt.setObject(4, null)
                stmt.setString(5, member.rank.name)
                stmt.executeUpdate()
            }
            return loadGangById(conn, schema, gangId)
        }
    }

    override fun removeMember(gangId: Int, playerKey: String): Gang? {
        val playerId = parsePlayerUuid(playerKey)
        val schema = resolveForPlayer(playerId)
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sqlDeleteMember(schema)).use { stmt ->
                stmt.setInt(1, gangId)
                stmt.setObject(2, playerId)
                stmt.executeUpdate()
            }
            return loadGangById(conn, schema, gangId)
        }
    }

    override fun updateMemberRank(gangId: Int, playerKey: String, newRank: GangRank): Gang? {
        val playerId = parsePlayerUuid(playerKey)
        val schema = resolveForPlayer(playerId)
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sqlUpdateMemberRank(schema)).use { stmt ->
                stmt.setString(1, newRank.name)
                stmt.setInt(2, gangId)
                stmt.setObject(3, playerId)
                stmt.executeUpdate()
            }
            return loadGangById(conn, schema, gangId)
        }
    }

    override fun updateLeader(gangId: Int, newLeaderPlayerKey: String): Gang? {
        val newLeaderId = parsePlayerUuid(newLeaderPlayerKey)
        val schema = resolveForPlayer(newLeaderId)
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sqlUpdateGangLeader(schema)).use { stmt ->
                stmt.setObject(1, newLeaderId)
                stmt.setInt(2, gangId)
                stmt.executeUpdate()
            }
            return loadGangById(conn, schema, gangId)
        }
    }

    override fun deleteGang(gangId: Int): Boolean =
        dataSourceProvider.getConnection().use { conn ->
            val cached = gangSchemaCache.remove(gangId)
            if (cached != null) {
                return@use conn.prepareStatement(sqlDeleteGang(cached)).use { stmt ->
                    stmt.setInt(1, gangId)
                    stmt.executeUpdate() > 0
                }
            }
            allSchemas().any { schema ->
                conn.prepareStatement(sqlDeleteGang(schema)).use { stmt ->
                    stmt.setInt(1, gangId)
                    stmt.executeUpdate() > 0
                }
            }
        }

    private fun loadGangById(conn: Connection, schema: String, gangId: Int): Gang? {
        var name: String? = null
        var experience = INITIAL_EXPERIENCE
        var leaderPlayerKey = ""
        var createdAtMs = 0L

        conn.prepareStatement(sqlSelectGangById(schema)).use { stmt ->
            stmt.setInt(1, gangId)
            stmt.executeQuery().use { rs ->
                if (!rs.next()) return null
                name = rs.getString("name")
                experience = rs.getLong("experience")
                leaderPlayerKey = rs.getObject("leader_player_id", UUID::class.java).toString()
                createdAtMs = rs.getTimestamp("created_at")?.time ?: 0L
            }
        }

        val members = mutableListOf<GangMember>()
        conn.prepareStatement(sqlSelectGangMembers(schema)).use { stmt ->
            stmt.setInt(1, gangId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    val memberPlayerId = rs.getObject("player_id", UUID::class.java)
                    val inviterObj = rs.getObject("invited_by_player_id")
                    val rank = GangRank.fromInput(rs.getString("rank")) ?: GangRank.MEMBER
                    members.add(
                        GangMember(
                            gangId = gangId,
                            playerKey = memberPlayerId.toString(),
                            playerName = rs.getString("player_name") ?: "Player#$memberPlayerId",
                            rank = rank,
                            joinedAtEpochMs = rs.getTimestamp("joined_at")?.time ?: 0L,
                            invitedByPlayerKey = inviterObj?.toString(),
                        ),
                    )
                }
            }
        }

        return Gang(
            id = gangId,
            name = name ?: return null,
            experience = experience,
            leaderPlayerKey = leaderPlayerKey,
            createdAtEpochMs = createdAtMs,
            members = members,
        )
    }

    private fun tryParsePlayerUuid(playerKey: String): UUID? =
        runCatching { UUID.fromString(playerKey.trim()) }.getOrNull()

    private fun parsePlayerUuid(playerKey: String): UUID =
        requireNotNull(tryParsePlayerUuid(playerKey)) {
            "PostgresGangRepository requires UUID persisted player IDs, received '$playerKey'."
        }

    companion object {
        private const val INITIAL_EXPERIENCE = 0L

        private fun sqlInsertGang(schema: String) = """
            INSERT INTO $schema.gangs (name, experience, leader_player_id, created_at)
            VALUES (?, ?, ?, ?)
            RETURNING id
        """.trimIndent()

        private fun sqlInsertMember(schema: String) = """
            INSERT INTO $schema.gang_members (gang_id, player_id, joined_at, invited_by_player_id, rank)
            VALUES (?, ?, ?, ?, ?)
        """.trimIndent()

        private fun sqlSelectGangById(schema: String) = """
            SELECT id, name, experience, leader_player_id, created_at
            FROM $schema.gangs
            WHERE id = ?
        """.trimIndent()

        private fun sqlSelectGangMembers(schema: String) = """
            SELECT gm.player_id, gm.joined_at, gm.invited_by_player_id, gm.rank,
                   COALESCE(p.first_name, 'Player#' || gm.player_id::text) AS player_name
            FROM $schema.gang_members gm
            LEFT JOIN $schema.players p ON p.id = gm.player_id
            WHERE gm.gang_id = ?
            ORDER BY gm.joined_at ASC
        """.trimIndent()

        private fun sqlFindGangIdByName(schema: String) =
            "SELECT id FROM $schema.gangs WHERE lower(name) = lower(?) LIMIT 1"

        private fun sqlFindGangIdByMember(schema: String) =
            "SELECT gang_id FROM $schema.gang_members WHERE player_id = ? LIMIT 1"

        private fun sqlDeleteMember(schema: String) =
            "DELETE FROM $schema.gang_members WHERE gang_id = ? AND player_id = ?"

        private fun sqlUpdateMemberRank(schema: String) =
            "UPDATE $schema.gang_members SET rank = ? WHERE gang_id = ? AND player_id = ?"

        private fun sqlUpdateGangLeader(schema: String) =
            "UPDATE $schema.gangs SET leader_player_id = ? WHERE id = ?"

        private fun sqlDeleteGang(schema: String) =
            "DELETE FROM $schema.gangs WHERE id = ?"
    }
}
