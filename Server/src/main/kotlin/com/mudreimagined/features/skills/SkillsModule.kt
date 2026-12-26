package com.mudreimagined.features.skills

import org.koin.dsl.module

/**
 * Koin dependency injection module for F-013 Skills & Class Abilities
 * ([LockpickService] and [SkillService]).
 */
val skillsModule = module {
    single { LockpickService(get(), get(), get()) }
    single { SkillService(get(), get(), get(), get(), get(), get(), get(), get()) }
}
