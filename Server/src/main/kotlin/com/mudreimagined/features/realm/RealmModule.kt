package com.mudreimagined.features.realm

import org.koin.dsl.module

val realmModule = module {
    single<RealmRepository> { PostgresRealmRepository(get()) }
    single<RealmService> { DefaultRealmService(get(), get()) }
    single { RealmTransport(get()) }
}
