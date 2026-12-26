package com.mudreimagined.features.social

import com.mudreimagined.features.social.who.WhoAndXpRateService
import org.koin.dsl.module

/**
 * Koin DI module for Who / Personal XP Rate (F-030) and [SocialCommandHandler].
 */
val socialModule = module {
    single { WhoAndXpRateService(get(), get(), getOrNull()) }
    single { SocialCommandHandler(get(), get(), get(), get(), get()) }
}
