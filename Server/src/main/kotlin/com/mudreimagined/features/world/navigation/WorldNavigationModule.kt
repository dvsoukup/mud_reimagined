package com.mudreimagined.features.world.navigation

import org.koin.dsl.module

val worldNavigationModule = module {
    single<WorldRepository> { ResourceWorldRepository() }
    single { RoomSecretsService() }
    single<WorldNavigationService> { DefaultWorldNavigationService(get(), get(), get(), get(), get()) }
    single { WorldNavigationTransport(get(), get(), get(), get(), get(), get()) }
}
