package com.mudreimagined.features.admin.sysop

import org.koin.dsl.module

/**
 * Koin dependency-injection module for F-022 Admin / Sysop Commands & World Tools.
 */
val sysopModule = module {
    single<SysopAuditRepository> { InMemorySysopAuditRepository() }
    single {
        SysopAuthorizationService(
            auditRepository = get(),
            accountRepository = getOrNull(),
            serverConfig = getOrNull(),
        )
    }
    single {
        SysopCommandService(
            authorizationService = get(),
            auditRepository = get(),
            characterService = get(),
            worldNavigationService = get(),
            worldRepository = get(),
            monsterService = get(),
            itemCatalog = get(),
            groundRepository = get(),
            spellCatalog = get(),
            terminal = get(),
            messageBus = get(),
            roomFormatter = getOrNull(),
            roomResetService = getOrNull(),
            realmService = getOrNull(),
            messageCatalog = getOrNull(),
            characterCatalog = getOrNull(),
            gangRepository = getOrNull(),
            questService = getOrNull(),
            questRepository = getOrNull(),
            serverConfig = getOrNull(),
        )
    }
}
