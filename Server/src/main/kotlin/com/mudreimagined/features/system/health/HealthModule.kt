package com.mudreimagined.features.system.health

import org.koin.dsl.module

val healthModule = module {
    single<HealthService> { DefaultHealthService() }
    single { HealthTransport(get(), get()) }
}
