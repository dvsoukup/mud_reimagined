package com.mudreimagined.features.realm

import org.koin.dsl.module

val realmModule = module {
    single<ImportSchemaInspector> { PostgresImportSchemaInspector(get()) }
    single<ImportSchemaValidator> { DefaultImportSchemaValidator(get()) }
    single<RealmRepository> { PostgresRealmRepository(get()) }
    single<RealmCatalogRepository> { PostgresRealmCatalogRepository(get()) }
    single<RealmRulesetService> { DefaultRealmRulesetService(get(), get()) }
    single<RealmService> { DefaultRealmService(get(), get(), get()) }
    single { RealmTransport(get(), getOrNull()) }
}
