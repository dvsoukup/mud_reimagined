package com.mudreimagined.features.system.observability

import com.mudreimagined.shared.config.ServerConfig
import org.koin.dsl.module

/**
 * Koin dependency injection module for server observability metrics and periodic state snapshots.
 */
val observabilityModule = module {
    single<ServerMetricsRegistry> { DefaultServerMetricsRegistry() }
    single<StateSnapshotService> {
        DefaultStateSnapshotService(
            characterService = get(),
            playerRepository = get(),
            metricsRegistry = get(),
            realmConfig = get<ServerConfig>().realm,
        )
    }
}
