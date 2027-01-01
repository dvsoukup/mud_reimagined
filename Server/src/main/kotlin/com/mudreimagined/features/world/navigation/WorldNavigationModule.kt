package com.mudreimagined.features.world.navigation

import com.mudreimagined.features.world.tick.MovementCooldownTracker
import com.mudreimagined.features.world.tick.MovementSpeedCalculator
import com.mudreimagined.shared.config.RealmGameplayConfig
import org.koin.dsl.module

val worldNavigationModule = module {
    single<WorldRepository> { ResourceWorldRepository(getOrNull()) }
    single { RoomSecretsService() }
    single {
        MovementSpeedCalculator(
            baseIntervalMs = get<RealmGameplayConfig>().baseMovementIntervalMs,
        )
    }
    single { MovementCooldownTracker() }
    single<WorldNavigationService> {
        DefaultWorldNavigationService(
            worldRepository = get(),
            monsterService = get(),
            groundRepository = get(),
            characterService = get(),
            roomSecretsService = get(),
            movementSpeedCalculator = get(),
            movementCooldownTracker = get(),
            characterCatalog = getOrNull(),
        )
    }
    single { WorldNavigationTransport(get(), get(), get(), get(), get(), get(), getOrNull()) }
}
