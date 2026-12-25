package com.mudreimagined.shared.database

import com.mudreimagined.shared.config.DatabaseConfig
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.io.Closeable
import java.sql.Connection
import javax.sql.DataSource

interface DataSourceProvider : Closeable {
    val dataSource: DataSource
    fun getConnection(): Connection
}

class HikariDataSourceProvider(
    private val config: DatabaseConfig,
) : DataSourceProvider {

    private val hikari: HikariDataSource by lazy {
        val hikariConfig = HikariConfig().apply {
            jdbcUrl = config.jdbcUrl
            username = config.username
            password = config.password
            maximumPoolSize = config.maxPoolSize
            driverClassName = "org.postgresql.Driver"
            isAutoCommit = true
        }
        HikariDataSource(hikariConfig)
    }

    override val dataSource: DataSource
        get() = hikari

    override fun getConnection(): Connection = hikari.connection

    override fun close() {
        if (hikari.isRunning) {
            hikari.close()
        }
    }
}
