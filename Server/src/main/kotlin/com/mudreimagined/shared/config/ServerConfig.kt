package com.mudreimagined.shared.config

data class DatabaseConfig(
    val host: String,
    val port: Int,
    val database: String,
    val username: String,
    val password: String,
    val maxPoolSize: Int = 10,
) {
    val jdbcUrl: String
        get() = "jdbc:postgresql://$host:$port/$database"
}

data class ServerConfig(
    val host: String,
    val port: Int,
    val database: DatabaseConfig,
) {
    companion object {
        fun fromEnvironment(env: Map<String, String> = System.getenv()): ServerConfig {
            return ServerConfig(
                host = env["SERVER_HOST"] ?: "0.0.0.0",
                port = env["SERVER_PORT"]?.toIntOrNull() ?: 8080,
                database = DatabaseConfig(
                    host = env["DB_HOST"] ?: "localhost",
                    port = env["DB_PORT"]?.toIntOrNull() ?: 5432,
                    // Defaults to local development PostgreSQL database (override via DB_* env vars)
                    database = env["DB_NAME"] ?: "mud_reimagined",
                    username = env["DB_USER"] ?: "postgres",
                    password = env["DB_PASSWORD"] ?: "postgres",
                ),
            )
        }
    }
}
