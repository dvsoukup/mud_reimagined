package com.mudreimagined.features.realm

import org.koin.dsl.module

val realmModule = module {
    single<ImportSchemaInspector> { PostgresImportSchemaInspector(get()) }
    single<ImportSchemaValidator> { DefaultImportSchemaValidator(get()) }
    single<RealmCatalogRepository> { PostgresRealmCatalogRepository(get()) }
    single<RealmSchemaResolver> { DefaultRealmSchemaResolver(get()) }
    single<RealmRepository> { PostgresRealmRepository(get(), realmSchemaResolver = get()) }
    single<RealmRulesetService> { DefaultRealmRulesetService(get(), get()) }
    single<RealmService> { DefaultRealmService(get(), get(), get()) }
    single { RealmTransport(get(), getOrNull(), getOrNull()) }
}
