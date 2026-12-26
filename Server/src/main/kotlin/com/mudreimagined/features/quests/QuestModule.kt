package com.mudreimagined.features.quests

import org.koin.dsl.module

/**
 * Koin DI module for the Structured Quest & World Trigger feature (F-017).
 */
val questModule = module {
    single<QuestRepository> { InMemoryQuestRepository() }
    single<QuestService> { DefaultQuestService(get(), get(), get()) }
    single { QuestCommandHandler(get(), get(), get(), get()) }
}
