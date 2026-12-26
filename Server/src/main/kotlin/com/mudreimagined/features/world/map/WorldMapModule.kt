package com.mudreimagined.features.world.map

import org.koin.dsl.module

/**
 * Koin dependency injection module for F-026 Interactive Realm Map Metadata
 * and F-027 Room-to-Room Auto-Navigation Pathfinding.
 */
val worldMapModule = module {
    single<MapPathfindingService> {
        DefaultMapPathfindingService(
            worldRepository = get(),
            roomSecretsService = getOrNull(),
            shopRepository = getOrNull(),
        )
    }
    single { WorldMapTransport(get(), get()) }
}
