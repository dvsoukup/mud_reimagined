package com.mudreimagined.shared.config

import org.slf4j.LoggerFactory
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Properties

/**
 * PostgreSQL connection configuration for the game server.
 *
 * @property host Database hostname or IP address.
 * @property port Database TCP port.
 * @property database Target PostgreSQL database name.
 * @property username Database authentication username.
 * @property password Database authentication password.
 * @property maxPoolSize Maximum HikariCP connection pool size.
 */
data class DatabaseConfig(
    val host: String,
    val port: Int,
    val database: String,
    val username: String,
    val password: String,
    val maxPoolSize: Int = DEFAULT_MAX_POOL_SIZE,
) {
    /**
     * JDBC connection URL derived from [host], [port], and [database].
     */
    val jdbcUrl: String
        get() = "jdbc:postgresql://$host:$port/$database"

    companion object {
        const val DEFAULT_HOST = "localhost"
        const val DEFAULT_PORT = 5432
        const val DEFAULT_DATABASE = "mud_reimagined"
        const val DEFAULT_USERNAME = "postgres"
        const val DEFAULT_PASSWORD = "postgres"
        const val DEFAULT_MAX_POOL_SIZE = 10
    }
}

/**
 * Realm-wide gameplay, rate-limiting, persistence, and security configuration flags.
 *
 * All values can be externalized via a `.properties` or `.conf` file and overridden by environment variables.
 *
 * @property pvpEnabled Whether player-versus-player combat is enabled (`false` defaults to PvE).
 * @property corpseLootProtection Whether player corpses are protected from looting by non-owners.
 * @property xpRateMultiplier Global experience gain multiplier (must be > 0).
 * @property respawnRateMultiplier Global monster respawn speed multiplier (must be > 0).
 * @property combatRoundIntervalMs Duration of one coordinated combat round in milliseconds.
 * @property baseMovementIntervalMs Base movement cooldown/interval in milliseconds.
 * @property corpseDecompositionSeconds Seconds before an unclaimed corpse decomposes.
 * @property snapshotIntervalSeconds Interval in seconds between periodic player state snapshots.
 * @property maxMessagesPerSecond Maximum incoming WebSocket messages allowed per session per second.
 * @property requireTlsInProduction Whether production deployments require TLS (`wss://` / HTTPS).
 */
data class RealmGameplayConfig(
    val pvpEnabled: Boolean = DEFAULT_PVP_ENABLED,
    val corpseLootProtection: Boolean = DEFAULT_CORPSE_LOOT_PROTECTION,
    val xpRateMultiplier: Double = DEFAULT_XP_RATE_MULTIPLIER,
    val respawnRateMultiplier: Double = DEFAULT_RESPAWN_RATE_MULTIPLIER,
    val combatRoundIntervalMs: Long = DEFAULT_COMBAT_ROUND_INTERVAL_MS,
    val baseMovementIntervalMs: Long = DEFAULT_BASE_MOVEMENT_INTERVAL_MS,
    val corpseDecompositionSeconds: Long = DEFAULT_CORPSE_DECOMPOSITION_SECONDS,
    val snapshotIntervalSeconds: Long = DEFAULT_SNAPSHOT_INTERVAL_SECONDS,
    val maxMessagesPerSecond: Int = DEFAULT_MAX_MESSAGES_PER_SECOND,
    val requireTlsInProduction: Boolean = DEFAULT_REQUIRE_TLS_IN_PRODUCTION,
) {
    /**
     * Human-readable realm mode label ("PvP" or "PvE").
     */
    val realmModeLabel: String
        get() = if (pvpEnabled) REALM_MODE_PVP else REALM_MODE_PVE

    companion object {
        const val DEFAULT_PVP_ENABLED = false
        const val DEFAULT_CORPSE_LOOT_PROTECTION = true
        const val DEFAULT_XP_RATE_MULTIPLIER = 1.0
        const val DEFAULT_RESPAWN_RATE_MULTIPLIER = 1.0
        const val DEFAULT_COMBAT_ROUND_INTERVAL_MS = 4_000L
        const val DEFAULT_BASE_MOVEMENT_INTERVAL_MS = 2_000L
        const val DEFAULT_CORPSE_DECOMPOSITION_SECONDS = 300L
        const val DEFAULT_SNAPSHOT_INTERVAL_SECONDS = 60L
        const val DEFAULT_MAX_MESSAGES_PER_SECOND = 20
        const val DEFAULT_REQUIRE_TLS_IN_PRODUCTION = true

        const val REALM_MODE_PVP = "PvP"
        const val REALM_MODE_PVE = "PvE"
    }
}

/**
 * Top-level server configuration combining network binding, database connectivity, and realm gameplay flags.
 *
 * @property host Bind address for the Ktor server.
 * @property port Listening TCP port for the Ktor server.
 * @property database PostgreSQL connection configuration.
 * @property realm Realm-wide gameplay and operational configuration.
 */
data class ServerConfig(
    val host: String,
    val port: Int,
    val database: DatabaseConfig,
    val realm: RealmGameplayConfig = RealmGameplayConfig(),
    val adminToken: String? = null,
    val devAutoLoginEmail: String? = null,
) {
    companion object {
        private val logger = LoggerFactory.getLogger(ServerConfig::class.java)

        const val DEFAULT_SERVER_HOST = "0.0.0.0"
        const val DEFAULT_SERVER_PORT = 8085
        const val DEFAULT_CONFIG_FILE_PATH = "./config/realm.properties"

        // Environment variable keys
        const val ENV_CONFIG_PATH = "MUD_CONFIG_PATH"
        const val ENV_SERVER_HOST = "SERVER_HOST"
        const val ENV_SERVER_PORT = "SERVER_PORT"
        const val ENV_DB_HOST = "DB_HOST"
        const val ENV_DB_PORT = "DB_PORT"
        const val ENV_DB_NAME = "DB_NAME"
        const val ENV_DB_USER = "DB_USER"
        const val ENV_DB_PASSWORD = "DB_PASSWORD"
        const val ENV_DB_MAX_POOL_SIZE = "DB_MAX_POOL_SIZE"
        const val ENV_PVP_ENABLED = "REALM_PVP_ENABLED"
        const val ENV_CORPSE_LOOT_PROTECTION = "REALM_CORPSE_LOOT_PROTECTION"
        const val ENV_XP_RATE_MULTIPLIER = "REALM_XP_RATE_MULTIPLIER"
        const val ENV_RESPAWN_RATE_MULTIPLIER = "REALM_RESPAWN_RATE_MULTIPLIER"
        const val ENV_COMBAT_ROUND_INTERVAL_MS = "REALM_COMBAT_ROUND_INTERVAL_MS"
        const val ENV_BASE_MOVEMENT_INTERVAL_MS = "REALM_BASE_MOVEMENT_INTERVAL_MS"
        const val ENV_CORPSE_DECOMPOSITION_SECONDS = "REALM_CORPSE_DECOMPOSITION_SECONDS"
        const val ENV_SNAPSHOT_INTERVAL_SECONDS = "REALM_SNAPSHOT_INTERVAL_SECONDS"
        const val ENV_MAX_MESSAGES_PER_SECOND = "REALM_MAX_MESSAGES_PER_SECOND"
        const val ENV_REQUIRE_TLS_IN_PRODUCTION = "REALM_REQUIRE_TLS_IN_PRODUCTION"
        const val ENV_ADMIN_TOKEN = "MUD_ADMIN_TOKEN"
        const val ENV_DEV_AUTO_LOGIN_EMAIL = "DEV_AUTO_LOGIN_EMAIL"

        // External file property keys
        const val PROP_SERVER_HOST = "server.host"
        const val PROP_SERVER_PORT = "server.port"
        const val PROP_DB_HOST = "db.host"
        const val PROP_DB_PORT = "db.port"
        const val PROP_DB_NAME = "db.name"
        const val PROP_DB_USER = "db.user"
        const val PROP_DB_PASSWORD = "db.password"
        const val PROP_DB_MAX_POOL_SIZE = "db.maxPoolSize"
        const val PROP_PVP_ENABLED = "realm.pvpEnabled"
        const val PROP_CORPSE_LOOT_PROTECTION = "realm.corpseLootProtection"
        const val PROP_XP_RATE_MULTIPLIER = "realm.xpRateMultiplier"
        const val PROP_RESPAWN_RATE_MULTIPLIER = "realm.respawnRateMultiplier"
        const val PROP_COMBAT_ROUND_INTERVAL_MS = "realm.combatRoundIntervalMs"
        const val PROP_BASE_MOVEMENT_INTERVAL_MS = "realm.baseMovementIntervalMs"
        const val PROP_CORPSE_DECOMPOSITION_SECONDS = "realm.corpseDecompositionSeconds"
        const val PROP_SNAPSHOT_INTERVAL_SECONDS = "realm.snapshotIntervalSeconds"
        const val PROP_MAX_MESSAGES_PER_SECOND = "realm.maxMessagesPerSecond"
        const val PROP_REQUIRE_TLS_IN_PRODUCTION = "realm.requireTlsInProduction"
        const val PROP_ADMIN_TOKEN = "server.adminToken"
        const val PROP_DEV_AUTO_LOGIN_EMAIL = "server.devAutoLoginEmail"

        private const val MIN_VALID_PORT = 1
        private const val MAX_VALID_PORT = 65_535
        private const val MIN_POSITIVE_INT = 1
        private const val MIN_POSITIVE_LONG = 1L
        private const val MIN_POSITIVE_DOUBLE = 0.0

        /**
         * Builds a [ServerConfig] purely from environment variables and safe built-in defaults
         * without reading an external configuration file.
         *
         * @param env Map of environment variables (defaults to [System.getenv]).
         * @return Resolved [ServerConfig].
         */
        fun fromEnvironment(env: Map<String, String> = System.getenv()): ServerConfig {
            return resolveConfig(fileProperties = emptyMap(), env = env)
        }

        /**
         * Loads [ServerConfig] from an external `.properties` or `.conf` file with safe defaults
         * and environment-variable overrides.
         *
         * Precedence order (highest to lowest):
         * 1. Environment variables in [env]
         * 2. External config file resolved from [configPath], `MUD_CONFIG_PATH`, or `./config/realm.properties`
         * 3. Built-in safe defaults
         *
         * @param configPath Optional explicit path to an external `.properties` or `.conf` file.
         * @param env Map of environment variables (defaults to [System.getenv]).
         * @return Resolved [ServerConfig].
         */
        fun load(
            configPath: Path? = null,
            env: Map<String, String> = System.getenv(),
        ): ServerConfig {
            val resolvedPath = configPath
                ?: env[ENV_CONFIG_PATH]?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
                ?: Paths.get(DEFAULT_CONFIG_FILE_PATH)

            val fileProperties = readExternalProperties(resolvedPath)
            return resolveConfig(fileProperties = fileProperties, env = env)
        }

        private fun readExternalProperties(path: Path): Map<String, String> {
            if (!Files.exists(path) || !Files.isRegularFile(path)) {
                logger.info("External config file not found at '{}'; using defaults and environment overrides.", path)
                return emptyMap()
            }

            return runCatching {
                val rawLines = Files.readAllLines(path)
                // Normalize .conf-style comments ("//") so java.util.Properties parses both .properties and .conf files
                val normalized = rawLines.joinToString(separator = "\n") { line ->
                    val trimmed = line.trimStart()
                    if (trimmed.startsWith("//")) "#${trimmed.removePrefix("//")}" else line
                }
                val props = Properties()
                props.load(StringReader(normalized))
                props.stringPropertyNames().associateWith { key ->
                    stripSurroundingQuotes(props.getProperty(key).orEmpty().trim())
                }
            }.onSuccess { loaded ->
                logger.info("Loaded {} properties from external config '{}'.", loaded.size, path)
            }.onFailure { ex ->
                logger.warn("Failed to read external config '{}': {}. Falling back to defaults.", path, ex.message)
            }.getOrDefault(emptyMap())
        }

        private fun resolveConfig(
            fileProperties: Map<String, String>,
            env: Map<String, String>,
        ): ServerConfig {
            fun resolveString(envKey: String, propKey: String, default: String): String =
                env[envKey]?.takeIf { it.isNotBlank() }
                    ?: fileProperties[propKey]?.takeIf { it.isNotBlank() }
                    ?: default

            fun resolvePort(envKey: String, propKey: String, default: Int): Int {
                val raw = env[envKey] ?: fileProperties[propKey]
                val parsed = raw?.trim()?.toIntOrNull()
                return if (parsed != null && parsed in MIN_VALID_PORT..MAX_VALID_PORT) parsed else default
            }

            fun resolvePositiveInt(envKey: String, propKey: String, default: Int): Int {
                val raw = env[envKey] ?: fileProperties[propKey]
                val parsed = raw?.trim()?.toIntOrNull()
                return if (parsed != null && parsed >= MIN_POSITIVE_INT) parsed else default
            }

            fun resolvePositiveLong(envKey: String, propKey: String, default: Long): Long {
                val raw = env[envKey] ?: fileProperties[propKey]
                val parsed = raw?.trim()?.toLongOrNull()
                return if (parsed != null && parsed >= MIN_POSITIVE_LONG) parsed else default
            }

            fun resolvePositiveDouble(envKey: String, propKey: String, default: Double): Double {
                val raw = env[envKey] ?: fileProperties[propKey]
                val parsed = raw?.trim()?.toDoubleOrNull()
                return if (parsed != null && parsed.isFinite() && parsed > MIN_POSITIVE_DOUBLE) parsed else default
            }

            fun resolveBoolean(envKey: String, propKey: String, default: Boolean): Boolean {
                val raw = env[envKey] ?: fileProperties[propKey]
                return parseBooleanStrict(raw) ?: default
            }

            return ServerConfig(
                host = resolveString(ENV_SERVER_HOST, PROP_SERVER_HOST, DEFAULT_SERVER_HOST),
                port = resolvePort(ENV_SERVER_PORT, PROP_SERVER_PORT, DEFAULT_SERVER_PORT),
                database = DatabaseConfig(
                    host = resolveString(ENV_DB_HOST, PROP_DB_HOST, DatabaseConfig.DEFAULT_HOST),
                    port = resolvePort(ENV_DB_PORT, PROP_DB_PORT, DatabaseConfig.DEFAULT_PORT),
                    database = resolveString(ENV_DB_NAME, PROP_DB_NAME, DatabaseConfig.DEFAULT_DATABASE),
                    username = resolveString(ENV_DB_USER, PROP_DB_USER, DatabaseConfig.DEFAULT_USERNAME),
                    password = resolveString(ENV_DB_PASSWORD, PROP_DB_PASSWORD, DatabaseConfig.DEFAULT_PASSWORD),
                    maxPoolSize = resolvePositiveInt(
                        ENV_DB_MAX_POOL_SIZE,
                        PROP_DB_MAX_POOL_SIZE,
                        DatabaseConfig.DEFAULT_MAX_POOL_SIZE,
                    ),
                ),
                realm = RealmGameplayConfig(
                    pvpEnabled = resolveBoolean(
                        ENV_PVP_ENABLED,
                        PROP_PVP_ENABLED,
                        RealmGameplayConfig.DEFAULT_PVP_ENABLED,
                    ),
                    corpseLootProtection = resolveBoolean(
                        ENV_CORPSE_LOOT_PROTECTION,
                        PROP_CORPSE_LOOT_PROTECTION,
                        RealmGameplayConfig.DEFAULT_CORPSE_LOOT_PROTECTION,
                    ),
                    xpRateMultiplier = resolvePositiveDouble(
                        ENV_XP_RATE_MULTIPLIER,
                        PROP_XP_RATE_MULTIPLIER,
                        RealmGameplayConfig.DEFAULT_XP_RATE_MULTIPLIER,
                    ),
                    respawnRateMultiplier = resolvePositiveDouble(
                        ENV_RESPAWN_RATE_MULTIPLIER,
                        PROP_RESPAWN_RATE_MULTIPLIER,
                        RealmGameplayConfig.DEFAULT_RESPAWN_RATE_MULTIPLIER,
                    ),
                    combatRoundIntervalMs = resolvePositiveLong(
                        ENV_COMBAT_ROUND_INTERVAL_MS,
                        PROP_COMBAT_ROUND_INTERVAL_MS,
                        RealmGameplayConfig.DEFAULT_COMBAT_ROUND_INTERVAL_MS,
                    ),
                    baseMovementIntervalMs = resolvePositiveLong(
                        ENV_BASE_MOVEMENT_INTERVAL_MS,
                        PROP_BASE_MOVEMENT_INTERVAL_MS,
                        RealmGameplayConfig.DEFAULT_BASE_MOVEMENT_INTERVAL_MS,
                    ),
                    corpseDecompositionSeconds = resolvePositiveLong(
                        ENV_CORPSE_DECOMPOSITION_SECONDS,
                        PROP_CORPSE_DECOMPOSITION_SECONDS,
                        RealmGameplayConfig.DEFAULT_CORPSE_DECOMPOSITION_SECONDS,
                    ),
                    snapshotIntervalSeconds = resolvePositiveLong(
                        ENV_SNAPSHOT_INTERVAL_SECONDS,
                        PROP_SNAPSHOT_INTERVAL_SECONDS,
                        RealmGameplayConfig.DEFAULT_SNAPSHOT_INTERVAL_SECONDS,
                    ),
                    maxMessagesPerSecond = resolvePositiveInt(
                        ENV_MAX_MESSAGES_PER_SECOND,
                        PROP_MAX_MESSAGES_PER_SECOND,
                        RealmGameplayConfig.DEFAULT_MAX_MESSAGES_PER_SECOND,
                    ),
                    requireTlsInProduction = resolveBoolean(
                        ENV_REQUIRE_TLS_IN_PRODUCTION,
                        PROP_REQUIRE_TLS_IN_PRODUCTION,
                        RealmGameplayConfig.DEFAULT_REQUIRE_TLS_IN_PRODUCTION,
                    ),
                ),
                adminToken = env[ENV_ADMIN_TOKEN]?.takeIf { it.isNotBlank() }
                    ?: fileProperties[PROP_ADMIN_TOKEN]?.takeIf { it.isNotBlank() },
                devAutoLoginEmail = env[ENV_DEV_AUTO_LOGIN_EMAIL]?.takeIf { it.isNotBlank() }
                    ?: fileProperties[PROP_DEV_AUTO_LOGIN_EMAIL]?.takeIf { it.isNotBlank() },
            )
        }

        private fun stripSurroundingQuotes(value: String): String {
            if (value.length >= 2) {
                val first = value.first()
                val last = value.last()
                if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                    return value.substring(1, value.length - 1)
                }
            }
            return value
        }

        private fun parseBooleanStrict(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> null
        }
    }
}
