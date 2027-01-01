package com.mudreimagined.features.almanac

import org.koin.dsl.module

/**
 * Koin dependency injection module for F-025 Content Almanac.
 */
val almanacModule = module {
    single<AlmanacService> {
        DefaultAlmanacService(
            itemCatalog = get(),
            worldRepository = get(),
            spellCatalog = get(),
            dataSourceProvider = getOrNull(),
            characterCatalog = getOrNull(),
        )
    }
    single { AlmanacTransport(get(), get()) }
}
