package com.mudreimagined.shared.di

import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.bus.MessageBus
import com.mudreimagined.shared.config.DatabaseConfig
import com.mudreimagined.shared.config.ServerConfig
import com.mudreimagined.shared.database.DataSourceProvider
import com.mudreimagined.shared.database.HikariDataSourceProvider
import com.mudreimagined.shared.transport.WebSocketTransport
import org.koin.dsl.module

val sharedModule = module {
    single<ServerConfig> { ServerConfig.fromEnvironment() }
    single<DatabaseConfig> { get<ServerConfig>().database }
    single<DataSourceProvider> { HikariDataSourceProvider(get()) }
    single<MessageBus> { InMemoryMessageBus() }
    single { WebSocketTransport(get()) }
}
