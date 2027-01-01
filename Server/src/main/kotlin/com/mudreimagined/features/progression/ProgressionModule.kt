package com.mudreimagined.features.progression

import org.koin.dsl.module

/**
 * Koin DI module for the Progression feature (F-016: Experience, Leveling & Trainers).
 */
val progressionModule = module {
    single<TrainerRepository> { InMemoryTrainerRepository() }
    single<TrainerService> { DefaultTrainerService(get(), get(), getOrNull(), getOrNull()) }
}
