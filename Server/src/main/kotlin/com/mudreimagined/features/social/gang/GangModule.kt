package com.mudreimagined.features.social.gang

import org.koin.dsl.module

/**
 * Koin DI module for Gangs & Rank Hierarchy (F-031).
 */
val gangModule = module {
    single<GangRepository> { InMemoryGangRepository() }
    single<GangService> { DefaultGangService(get(), get()) }
}
