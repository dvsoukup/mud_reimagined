package com.mudreimagined.shared.config

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [ServerConfig], [DatabaseConfig], and [RealmGameplayConfig].
 */
class ServerConfigTest {

    companion object {
        private const val DEFAULT_SERVER_HOST = "0.0.0.0"
        private const val DEFAULT_SERVER_PORT = 8085
        private const val DEFAULT_DB_HOST = "localhost"
        private const val DEFAULT_DB_PORT = 5432
        private const val DEFAULT_DB_NAME = "mud_reimagined"
        private const val DEFAULT_DB_USER = "postgres"
        private const val DEFAULT_DB_PASSWORD = "postgres"

        private const val CUSTOM_SERVER_HOST = "127.0.0.1"
        private const val CUSTOM_SERVER_PORT = 9090
        private const val CUSTOM_DB_HOST = "db.internal"
        private const val CUSTOM_DB_PORT = 5433
        private const val CUSTOM_DB_NAME = "mud_reimagined_test"
        private const val CUSTOM_DB_USER = "mud_user"
        private const val CUSTOM_DB_PASSWORD = "secret"
        private const val CUSTOM_XP_MULTIPLIER = 2.5
        private const val CUSTOM_RESPAWN_MULTIPLIER = 1.5
        private const val CUSTOM_COMBAT_INTERVAL_MS = 3_500L
        private const val CUSTOM_MOVEMENT_INTERVAL_MS = 2_500L
        private const val CUSTOM_CORPSE_DECOMP_SECONDS = 600L
        private const val CUSTOM_SNAPSHOT_INTERVAL_SECONDS = 120L
        private const val CUSTOM_MAX_MSG_PER_SEC = 40
    }

    /**
     * Verifies that [ServerConfig.fromEnvironment] uses expected local and PvE realm defaults
     * when no variables are set.
     */
    @Test
    fun `fromEnvironment applies default server, database, and realm configuration`() {
        val config = ServerConfig.fromEnvironment(emptyMap())

        assertEquals(DEFAULT_SERVER_HOST, config.host)
        assertEquals(DEFAULT_SERVER_PORT, config.port)
        assertEquals(DEFAULT_DB_HOST, config.database.host)
        assertEquals(DEFAULT_DB_PORT, config.database.port)
        assertEquals(DEFAULT_DB_NAME, config.database.database)
        assertEquals(DEFAULT_DB_USER, config.database.username)
        assertEquals(DEFAULT_DB_PASSWORD, config.database.password)
        assertEquals("jdbc:postgresql://$DEFAULT_DB_HOST:$DEFAULT_DB_PORT/$DEFAULT_DB_NAME", config.database.jdbcUrl)

        assertFalse(config.realm.pvpEnabled)
        assertEquals(RealmGameplayConfig.REALM_MODE_PVE, config.realm.realmModeLabel)
        assertTrue(config.realm.corpseLootProtection)
        assertEquals(RealmGameplayConfig.DEFAULT_XP_RATE_MULTIPLIER, config.realm.xpRateMultiplier)
        assertEquals(RealmGameplayConfig.DEFAULT_RESPAWN_RATE_MULTIPLIER, config.realm.respawnRateMultiplier)
        assertEquals(RealmGameplayConfig.DEFAULT_COMBAT_ROUND_INTERVAL_MS, config.realm.combatRoundIntervalMs)
        assertEquals(RealmGameplayConfig.DEFAULT_BASE_MOVEMENT_INTERVAL_MS, config.realm.baseMovementIntervalMs)
        assertEquals(RealmGameplayConfig.DEFAULT_CORPSE_DECOMPOSITION_SECONDS, config.realm.corpseDecompositionSeconds)
        assertEquals(RealmGameplayConfig.DEFAULT_SNAPSHOT_INTERVAL_SECONDS, config.realm.snapshotIntervalSeconds)
        assertEquals(RealmGameplayConfig.DEFAULT_MAX_MESSAGES_PER_SECOND, config.realm.maxMessagesPerSecond)
        assertTrue(config.realm.requireTlsInProduction)
    }

    /**
     * Verifies that [ServerConfig.fromEnvironment] honors explicit environment overrides
     * and falls back to default ports when non-numeric port values are supplied.
     */
    @Test
    fun `fromEnvironment overrides values from environment and falls back on invalid ports`() {
        val customConfig = ServerConfig.fromEnvironment(
            mapOf(
                "SERVER_HOST" to CUSTOM_SERVER_HOST,
                "SERVER_PORT" to CUSTOM_SERVER_PORT.toString(),
                "DB_HOST" to CUSTOM_DB_HOST,
                "DB_PORT" to CUSTOM_DB_PORT.toString(),
                "DB_NAME" to CUSTOM_DB_NAME,
                "DB_USER" to CUSTOM_DB_USER,
                "DB_PASSWORD" to CUSTOM_DB_PASSWORD,
            ),
        )

        assertEquals(CUSTOM_SERVER_HOST, customConfig.host)
        assertEquals(CUSTOM_SERVER_PORT, customConfig.port)
        assertEquals("jdbc:postgresql://$CUSTOM_DB_HOST:$CUSTOM_DB_PORT/$CUSTOM_DB_NAME", customConfig.database.jdbcUrl)

        val invalidPortConfig = ServerConfig.fromEnvironment(
            mapOf(
                "SERVER_PORT" to "not-a-port",
                "DB_PORT" to "bad-port",
            ),
        )
        assertEquals(DEFAULT_SERVER_PORT, invalidPortConfig.port)
        assertEquals(DEFAULT_DB_PORT, invalidPortConfig.database.port)
    }

    /**
     * Verifies that [ServerConfig.load] reads all realm, server, and database settings
     * from an external `.properties` file and lets environment variables override file values.
     */
    @Test
    fun `load reads external properties file and applies environment overrides`() {
        val tempFile = Files.createTempFile("realm-test-", ".properties")
        try {
            Files.writeString(
                tempFile,
                """
                # External realm config
                server.host=$CUSTOM_SERVER_HOST
                server.port=$CUSTOM_SERVER_PORT
                db.host=$CUSTOM_DB_HOST
                db.port=$CUSTOM_DB_PORT
                db.name=$CUSTOM_DB_NAME
                db.user=$CUSTOM_DB_USER
                db.password=$CUSTOM_DB_PASSWORD
                realm.pvpEnabled=true
                realm.corpseLootProtection=false
                realm.xpRateMultiplier=$CUSTOM_XP_MULTIPLIER
                realm.respawnRateMultiplier=$CUSTOM_RESPAWN_MULTIPLIER
                realm.combatRoundIntervalMs=$CUSTOM_COMBAT_INTERVAL_MS
                realm.baseMovementIntervalMs=$CUSTOM_MOVEMENT_INTERVAL_MS
                realm.corpseDecompositionSeconds=$CUSTOM_CORPSE_DECOMP_SECONDS
                realm.snapshotIntervalSeconds=$CUSTOM_SNAPSHOT_INTERVAL_SECONDS
                realm.maxMessagesPerSecond=$CUSTOM_MAX_MSG_PER_SEC
                realm.requireTlsInProduction=false
                """.trimIndent(),
            )

            val loaded = ServerConfig.load(configPath = tempFile, env = emptyMap())
            assertEquals(CUSTOM_SERVER_HOST, loaded.host)
            assertEquals(CUSTOM_SERVER_PORT, loaded.port)
            assertEquals(CUSTOM_DB_NAME, loaded.database.database)
            assertTrue(loaded.realm.pvpEnabled)
            assertEquals(RealmGameplayConfig.REALM_MODE_PVP, loaded.realm.realmModeLabel)
            assertFalse(loaded.realm.corpseLootProtection)
            assertEquals(CUSTOM_XP_MULTIPLIER, loaded.realm.xpRateMultiplier)
            assertEquals(CUSTOM_RESPAWN_MULTIPLIER, loaded.realm.respawnRateMultiplier)
            assertEquals(CUSTOM_COMBAT_INTERVAL_MS, loaded.realm.combatRoundIntervalMs)
            assertEquals(CUSTOM_MOVEMENT_INTERVAL_MS, loaded.realm.baseMovementIntervalMs)
            assertEquals(CUSTOM_CORPSE_DECOMP_SECONDS, loaded.realm.corpseDecompositionSeconds)
            assertEquals(CUSTOM_SNAPSHOT_INTERVAL_SECONDS, loaded.realm.snapshotIntervalSeconds)
            assertEquals(CUSTOM_MAX_MSG_PER_SEC, loaded.realm.maxMessagesPerSecond)
            assertFalse(loaded.realm.requireTlsInProduction)

            // Environment variables must override values loaded from the external file
            val overridden = ServerConfig.load(
                env = mapOf(
                    ServerConfig.ENV_CONFIG_PATH to tempFile.toAbsolutePath().toString(),
                    ServerConfig.ENV_PVP_ENABLED to "false",
                    ServerConfig.ENV_MAX_MESSAGES_PER_SECOND to "15",
                ),
            )
            assertFalse(overridden.realm.pvpEnabled)
            assertEquals(15, overridden.realm.maxMessagesPerSecond)
            assertEquals(CUSTOM_XP_MULTIPLIER, overridden.realm.xpRateMultiplier)
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    /**
     * Verifies that [ServerConfig.load] supports `.conf`-style comments and quoted values,
     * and falls back safely when the config file does not exist or contains invalid numbers.
     */
    @Test
    fun `load supports conf syntax and falls back safely on missing file or invalid values`() {
        val tempConf = Files.createTempFile("realm-test-", ".conf")
        try {
            Files.writeString(
                tempConf,
                """
                // Conf-style comment
                server.host = "10.0.0.5"
                realm.xpRateMultiplier = -3.0
                realm.combatRoundIntervalMs = 0
                realm.maxMessagesPerSecond = invalid
                """.trimIndent(),
            )

            val confLoaded = ServerConfig.load(configPath = tempConf, env = emptyMap())
            assertEquals("10.0.0.5", confLoaded.host)
            assertEquals(RealmGameplayConfig.DEFAULT_XP_RATE_MULTIPLIER, confLoaded.realm.xpRateMultiplier)
            assertEquals(RealmGameplayConfig.DEFAULT_COMBAT_ROUND_INTERVAL_MS, confLoaded.realm.combatRoundIntervalMs)
            assertEquals(RealmGameplayConfig.DEFAULT_MAX_MESSAGES_PER_SECOND, confLoaded.realm.maxMessagesPerSecond)
        } finally {
            Files.deleteIfExists(tempConf)
        }

        val missingPath = tempConf.resolveSibling("nonexistent-realm-config.properties")
        val fallback = ServerConfig.load(configPath = missingPath, env = emptyMap())
        assertEquals(DEFAULT_SERVER_PORT, fallback.port)
        assertFalse(fallback.realm.pvpEnabled)
    }
}
