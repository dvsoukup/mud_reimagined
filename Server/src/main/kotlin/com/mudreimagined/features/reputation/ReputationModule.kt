package com.mudreimagined.features.reputation

import org.koin.dsl.module

/**
 * Koin DI module for the Reputation & Alignment feature (F-034).
 */
val reputationModule = module {
    single<ReputationService> { DefaultReputationService() }
}
