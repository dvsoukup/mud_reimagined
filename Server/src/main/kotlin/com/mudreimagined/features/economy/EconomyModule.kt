package com.mudreimagined.features.economy

import org.koin.dsl.module

/**
 * Koin DI module for the Economy feature (F-015: Shops, Vendors & Currency).
 */
val economyModule = module {
    single<ShopRepository> { PostgresShopRepository(get(), getOrNull()) }
    single<ShopService> { DefaultShopService(get(), get(), get()) }
}
