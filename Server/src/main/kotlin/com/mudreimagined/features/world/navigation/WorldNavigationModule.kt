package com.mudreimagined.features.world.navigation

import org.koin.dsl.module

val worldNavigationModule = module {
    single<WorldRepository> { ResourceWorldRepository() }
    single<WorldNavigationService> { DefaultWorldNavigationService(get()) }
    single { WorldNavigationTransport(get(), get()) }
}
