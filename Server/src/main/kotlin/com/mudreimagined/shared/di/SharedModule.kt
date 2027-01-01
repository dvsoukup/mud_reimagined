package com.mudreimagined.shared.di

import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.bus.InMemorySessionSubscriptionRegistry
import com.mudreimagined.shared.bus.MessageBus
import com.mudreimagined.shared.bus.SessionSubscriptionRegistry
import com.mudreimagined.shared.config.DatabaseConfig
import com.mudreimagined.shared.config.RealmGameplayConfig
import com.mudreimagined.shared.config.ServerConfig
import com.mudreimagined.shared.database.DataSourceProvider
import com.mudreimagined.shared.database.HikariDataSourceProvider
import com.mudreimagined.shared.database.PostgresSchemaMigrationRunner
import com.mudreimagined.shared.database.SchemaMigrationRunner
import com.mudreimagined.shared.security.PacketSecurityConfig
import com.mudreimagined.shared.security.PacketSecurityGuard
import com.mudreimagined.shared.transport.WebSocketTransport
import org.koin.dsl.module

/**
 * Koin module registering core cross-cutting server infrastructure.
 */
val sharedModule = module {
    single<ServerConfig> { ServerConfig.load() }
    single<DatabaseConfig> { get<ServerConfig>().database }
    single<RealmGameplayConfig> { get<ServerConfig>().realm }
    single<DataSourceProvider> { HikariDataSourceProvider(get()) }
    single<SchemaMigrationRunner> { PostgresSchemaMigrationRunner(get()) }
    single<MessageBus> { InMemoryMessageBus() }
    single<SessionSubscriptionRegistry> { InMemorySessionSubscriptionRegistry() }
    single {
        PacketSecurityConfig(
            maxMessagesPerSecond = get<RealmGameplayConfig>().maxMessagesPerSecond,
        )
    }
    single { PacketSecurityGuard(config = get()) }
    single {
        WebSocketTransport(
            messageBus = get(),
            packetSecurityGuard = get(),
            sessionRegistry = get(),
        )
    }
}
