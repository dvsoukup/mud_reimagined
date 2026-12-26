package com.mudreimagined.shared.config

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Unit tests for [ServerConfig] and [DatabaseConfig].
 */
class ServerConfigTest {

    companion object {
        private const val DEFAULT_SERVER_HOST = "0.0.0.0"
        private const val DEFAULT_SERVER_PORT = 8080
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
    }

    /**
     * Verifies that [ServerConfig.fromEnvironment] uses expected local defaults when no variables are set.
     */
    @Test
    fun `fromEnvironment applies default server and database configuration`() {
        val config = ServerConfig.fromEnvironment(emptyMap())

        assertEquals(DEFAULT_SERVER_HOST, config.host)
        assertEquals(DEFAULT_SERVER_PORT, config.port)
        assertEquals(DEFAULT_DB_HOST, config.database.host)
        assertEquals(DEFAULT_DB_PORT, config.database.port)
        assertEquals(DEFAULT_DB_NAME, config.database.database)
        assertEquals(DEFAULT_DB_USER, config.database.username)
        assertEquals(DEFAULT_DB_PASSWORD, config.database.password)
        assertEquals("jdbc:postgresql://$DEFAULT_DB_HOST:$DEFAULT_DB_PORT/$DEFAULT_DB_NAME", config.database.jdbcUrl)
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
}
