package com.mudreimagined.features.social.party

import org.koin.dsl.module

/**
 * Koin DI module for Parties & Group Formation (F-029).
 */
val partyModule = module {
    single<PartyService> { DefaultPartyService(get(), get()) }
}
