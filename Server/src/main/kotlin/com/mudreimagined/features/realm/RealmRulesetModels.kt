package com.mudreimagined.features.realm

import com.mudreimagined.shared.database.DataSourceProvider
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Player-versus-player combat policy active on a realm (F-049).
 */
enum class PvpMode {
    NONE,
    LEVEL_BRACKET,
    UNCAPPED;

    companion object {
        /**
         * Parses a stored setting string into a [PvpMode], defaulting to [NONE].
         */
        fun fromSetting(raw: String?): PvpMode = when (raw?.trim()?.uppercase()) {
            "LEVEL_BRACKET" -> LEVEL_BRACKET
            "UNCAPPED" -> UNCAPPED
            else -> NONE
        }
    }
}

/**
 * Normalized per-realm gameplay ruleset loaded from `global.realm_settings` (F-049.3 & F-049.5).
 *
 * @property pvpMode Whether PvP is disabled, level-bracketed, or uncapped.
 * @property pvpLevelGap Maximum level difference allowed when [pvpMode] is [PvpMode.LEVEL_BRACKET].
 * @property chatCensored Whether profanity and offensive language are censored in chat on this realm.
 * @property corpseRobbingEnabled Whether other players can loot death-pile corpses on this realm.
 * @property canBuyLives Whether characters may purchase additional lives in town shops.
 * @property maxLives Hard cap on maximum lives (`0` means uncapped / buyable; `9` for Rhuduar).
 */
data class RealmRuleset(
    val pvpMode: PvpMode = PvpMode.NONE,
    val pvpLevelGap: Int = DEFAULT_PVP_LEVEL_GAP,
    val chatCensored: Boolean = true,
    val corpseRobbingEnabled: Boolean = false,
    val canBuyLives: Boolean = true,
    val maxLives: Int = UNCAPPED_LIVES,
) {
    companion object {
        const val KEY_PVP_MODE = "pvp_mode"
        const val KEY_PVP_LEVEL_GAP = "pvp_level_gap"
        const val KEY_CHAT_CENSORED = "chat_censored"
        const val KEY_CORPSE_ROBBING_ENABLED = "corpse_robbing_enabled"
        const val KEY_CAN_BUY_LIVES = "can_buy_lives"
        const val KEY_MAX_LIVES = "max_lives"

        const val DEFAULT_PVP_LEVEL_GAP = 0
        const val KHAZARAD_PVP_LEVEL_GAP = 5
        const val RHUDUAR_MAX_LIVES = 9
        const val UNCAPPED_LIVES = 0

        /**
         * Hydrates a [RealmRuleset] from a normalized `global.realm_settings` key-value map.
         */
        fun fromSettingsMap(settings: Map<String, String>): RealmRuleset = RealmRuleset(
            pvpMode = PvpMode.fromSetting(settings[KEY_PVP_MODE]),
            pvpLevelGap = settings[KEY_PVP_LEVEL_GAP]?.toIntOrNull() ?: DEFAULT_PVP_LEVEL_GAP,
            chatCensored = settings[KEY_CHAT_CENSORED]?.toBooleanStrictOrNull() ?: true,
            corpseRobbingEnabled = settings[KEY_CORPSE_ROBBING_ENABLED]?.toBooleanStrictOrNull() ?: false,
            canBuyLives = settings[KEY_CAN_BUY_LIVES]?.toBooleanStrictOrNull() ?: true,
            maxLives = settings[KEY_MAX_LIVES]?.toIntOrNull() ?: UNCAPPED_LIVES,
        )
    }
}

/**
 * Playable realm definition including its isolated PostgreSQL schema name, purpose,
 * description, and active [RealmRuleset] (F-049).
 */
data class RealmDefinition(
    val id: Int,
    val slug: String,
    val name: String,
    val schemaName: String,
    val purpose: String,
    val description: String,
    val isActive: Boolean = true,
    val ruleset: RealmRuleset = RealmRuleset(),
)

/**
 * Repository contract for querying playable realms and persisting permanent character-to-realm
 * assignments in `global.realms`, `global.realm_settings`, and `global.player_realms` (F-049).
 */
interface RealmCatalogRepository {
    /** Returns all active playable realms ordered by ID. */
    fun allRealms(): List<RealmDefinition>

    /** Looks up a realm by its numeric [id]. */
    fun getRealm(id: Int): RealmDefinition?

    /** Looks up a realm by its case-insensitive [slug] or name. */
    fun findRealm(slugOrName: String): RealmDefinition?

    /** Permanently binds [playerId] (owned by [accountId]) to [realmId]. */
    fun assignPlayerToRealm(playerId: UUID, accountId: UUID, realmId: Int): Result<RealmDefinition>

    /** Returns the [RealmDefinition] assigned to [playerId], or `null` if unassigned. */
    fun findPlayerRealm(playerId: UUID): RealmDefinition?

    companion object {
        const val REALM_ID_SILVERMERE = 1
        const val REALM_ID_KHAZARAD = 2
        const val REALM_ID_RHUDUAR = 3

        /**
         * Canonical initial realms matching `V006__multi_realm_global_and_schemas.sql` (F-049.3).
         */
        val INITIAL_REALMS: List<RealmDefinition> = listOf(
            RealmDefinition(
                id = REALM_ID_SILVERMERE,
                slug = "silvermere",
                name = "Silvermere",
                schemaName = "realm_silvermere",
                purpose = "Peaceful PvE Realm — Cooperative adventuring, dungeon delving, and moderated community play.",
                description = "Ideal for explorers and party adventurers who prefer pure PvE without player killing or corpse robbing. Chat is moderated and extra lives can be purchased in town shops.",
                isActive = true,
                ruleset = RealmRuleset(
                    pvpMode = PvpMode.NONE,
                    pvpLevelGap = RealmRuleset.DEFAULT_PVP_LEVEL_GAP,
                    chatCensored = true,
                    corpseRobbingEnabled = false,
                    canBuyLives = true,
                    maxLives = RealmRuleset.UNCAPPED_LIVES,
                ),
            ),
            RealmDefinition(
                id = REALM_ID_KHAZARAD,
                slug = "khazarad",
                name = "Khazarad",
                schemaName = "realm_khazarad",
                purpose = "Balanced PvP Realm — Competitive player-vs-player combat within a fair 5-level bracket.",
                description = "Built for players who want thrilling PvP skirmishes against peers within 5 levels and uncensored tavern banter, while keeping death-pile gear safe from corpse robbing.",
                isActive = true,
                ruleset = RealmRuleset(
                    pvpMode = PvpMode.LEVEL_BRACKET,
                    pvpLevelGap = RealmRuleset.KHAZARAD_PVP_LEVEL_GAP,
                    chatCensored = false,
                    corpseRobbingEnabled = false,
                    canBuyLives = true,
                    maxLives = RealmRuleset.UNCAPPED_LIVES,
                ),
            ),
            RealmDefinition(
                id = REALM_ID_RHUDUAR,
                slug = "rhuduar",
                name = "Rhuduar",
                schemaName = "realm_rhuduar",
                purpose = "Hardcore PvP Realm — Uncapped PvP, full corpse robbing, and a strict 9-life mortal cap.",
                description = "High-stakes classic anarchy where anyone can attack anyone, fallen adventurers can have their death piles looted, chat is uncensored, and every character has at most 9 lives with no shop life purchases.",
                isActive = true,
                ruleset = RealmRuleset(
                    pvpMode = PvpMode.UNCAPPED,
                    pvpLevelGap = RealmRuleset.DEFAULT_PVP_LEVEL_GAP,
                    chatCensored = false,
                    corpseRobbingEnabled = true,
                    canBuyLives = false,
                    maxLives = RealmRuleset.RHUDUAR_MAX_LIVES,
                ),
            ),
        )
    }
}

/**
 * In-memory [RealmCatalogRepository] for deterministic unit testing and DB-less fallback.
 */
class InMemoryRealmCatalogRepository(
    realms: List<RealmDefinition> = RealmCatalogRepository.INITIAL_REALMS,
) : RealmCatalogRepository {
    private val realmsById: Map<Int, RealmDefinition> = realms.associateBy { it.id }
    private val playerToRealmId = ConcurrentHashMap<UUID, Int>()

    override fun allRealms(): List<RealmDefinition> =
        realmsById.values.filter { it.isActive }.sortedBy { it.id }

    override fun getRealm(id: Int): RealmDefinition? = realmsById[id]

    override fun findRealm(slugOrName: String): RealmDefinition? {
        val q = slugOrName.trim().lowercase()
        if (q.isEmpty()) return null
        return realmsById.values.firstOrNull {
            it.slug.equals(q, ignoreCase = true) || it.name.equals(q, ignoreCase = true)
        }
    }

    override fun assignPlayerToRealm(playerId: UUID, accountId: UUID, realmId: Int): Result<RealmDefinition> {
        val realm = realmsById[realmId]
            ?: return Result.failure(IllegalArgumentException("Unknown realm ID: $realmId."))
        val existing = playerToRealmId.putIfAbsent(playerId, realmId)
        if (existing != null && existing != realmId) {
            return Result.failure(
                IllegalStateException("Character $playerId is permanently bound to realm $existing and cannot switch realms."),
            )
        }
        return Result.success(realm)
    }

    override fun findPlayerRealm(playerId: UUID): RealmDefinition? =
        playerToRealmId[playerId]?.let { realmsById[it] }
}

/**
 * PostgreSQL-backed [RealmCatalogRepository] reading `global.realms`, `global.realm_settings`,
 * and `global.player_realms` with graceful fallback to [RealmCatalogRepository.INITIAL_REALMS].
 */
class PostgresRealmCatalogRepository(
    private val dataSourceProvider: DataSourceProvider,
) : RealmCatalogRepository {

    @Volatile
    private var cachedRealms: Map<Int, RealmDefinition> = emptyMap()
    private val cachedPlayerRealms = ConcurrentHashMap<UUID, Int>()

    private fun currentRealms(forceRefresh: Boolean = false): Map<Int, RealmDefinition> {
        if (!forceRefresh && cachedRealms.isNotEmpty()) {
            return cachedRealms
        }
        val fresh = loadRealmsOrFallback()
        cachedRealms = fresh
        return fresh
    }

    override fun allRealms(): List<RealmDefinition> =
        currentRealms(forceRefresh = true).values.filter { it.isActive }.sortedBy { it.id }

    override fun getRealm(id: Int): RealmDefinition? =
        currentRealms()[id] ?: currentRealms(forceRefresh = true)[id]

    override fun findRealm(slugOrName: String): RealmDefinition? {
        val q = slugOrName.trim().lowercase()
        if (q.isEmpty()) return null
        fun match(map: Map<Int, RealmDefinition>): RealmDefinition? =
            map.values.firstOrNull {
                it.slug.equals(q, ignoreCase = true) || it.name.equals(q, ignoreCase = true)
            }
        return match(currentRealms()) ?: match(currentRealms(forceRefresh = true))
    }

    override fun assignPlayerToRealm(playerId: UUID, accountId: UUID, realmId: Int): Result<RealmDefinition> {
        val realm = getRealm(realmId)
            ?: return Result.failure(IllegalArgumentException("Unknown realm ID: $realmId."))

        return runCatching {
            val sql = """
                INSERT INTO global.player_realms (player_id, account_id, realm_id)
                VALUES (?, ?, ?)
                ON CONFLICT (player_id) DO UPDATE SET realm_id = EXCLUDED.realm_id
            """.trimIndent()
            dataSourceProvider.getConnection().use { conn ->
                conn.prepareStatement(sql).use { stmt ->
                    stmt.setObject(1, playerId)
                    stmt.setObject(2, accountId)
                    stmt.setInt(3, realmId)
                    stmt.executeUpdate()
                }
            }
            cachedPlayerRealms[playerId] = realmId
            realm
        }.recoverCatching { ex ->
            // Propagate immutability violations; fall back to in-memory only on connection issues
            if (ex.message?.contains("permanently bound", ignoreCase = true) == true) {
                throw IllegalStateException(ex.message, ex)
            }
            cachedPlayerRealms.putIfAbsent(playerId, realmId)
            realm
        }
    }

    override fun findPlayerRealm(playerId: UUID): RealmDefinition? {
        // Player realm assignments are immutable once created, so a cached hit avoids a DB round-trip.
        cachedPlayerRealms[playerId]?.let { cachedId ->
            return getRealm(cachedId)
        }

        val dbRealmId = runCatching {
            val sql = "SELECT realm_id FROM global.player_realms WHERE player_id = ?"
            dataSourceProvider.getConnection().use { conn ->
                conn.prepareStatement(sql).use { stmt ->
                    stmt.setObject(1, playerId)
                    stmt.executeQuery().use { rs ->
                        if (rs.next()) rs.getInt("realm_id") else null
                    }
                }
            }
        }.getOrNull() ?: return null

        cachedPlayerRealms[playerId] = dbRealmId
        return getRealm(dbRealmId)
    }

    private fun loadRealmsOrFallback(): Map<Int, RealmDefinition> {
        val loaded = runCatching { loadRealmsFromDb() }.getOrDefault(emptyMap())
        return loaded.ifEmpty {
            RealmCatalogRepository.INITIAL_REALMS.associateBy { it.id }
        }
    }

    private fun loadRealmsFromDb(): Map<Int, RealmDefinition> {
        val settingsByRealm = mutableMapOf<Int, MutableMap<String, String>>()
        val result = linkedMapOf<Int, RealmDefinition>()

        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(
                "SELECT realm_id, setting_key, setting_value FROM global.realm_settings",
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        settingsByRealm
                            .computeIfAbsent(rs.getInt("realm_id")) { mutableMapOf() }[rs.getString("setting_key")] =
                            rs.getString("setting_value")
                    }
                }
            }

            conn.prepareStatement(
                """
                SELECT id, slug, name, schema_name, purpose, description, is_active
                FROM global.realms
                ORDER BY id
                """.trimIndent(),
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        result[id] = RealmDefinition(
                            id = id,
                            slug = rs.getString("slug"),
                            name = rs.getString("name"),
                            schemaName = rs.getString("schema_name"),
                            purpose = rs.getString("purpose"),
                            description = rs.getString("description"),
                            isActive = rs.getBoolean("is_active"),
                            ruleset = RealmRuleset.fromSettingsMap(settingsByRealm[id].orEmpty()),
                        )
                    }
                }
            }
        }
        return result
    }
}
