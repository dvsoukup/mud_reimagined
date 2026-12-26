package com.mudreimagined.features.system.health

import org.koin.dsl.module

/**
 * Koin dependency injection module for system health and metrics endpoints.
 */
val healthModule = module {
    single<DatabaseHealthChecker> { JdbcDatabaseHealthChecker(get()) }
    single<HealthService> {
        DefaultHealthService(
            metricsRegistry = get(),
            stateSnapshotService = get(),
            serverConfig = get(),
            databaseHealthChecker = get(),
        )
    }
    single { HealthTransport(get(), get()) }
}
