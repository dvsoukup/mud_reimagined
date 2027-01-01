package com.mudreimagined.features.commands

import com.mudreimagined.features.character.CharacterCatalogRepository
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.PlayerRepository
import com.mudreimagined.features.character.PostgresCharacterCatalogRepository
import com.mudreimagined.features.character.PostgresPlayerRepository
import com.mudreimagined.features.character.RealmLogoutService
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.combat.CorpseRepository
import com.mudreimagined.features.combat.CorpseService
import com.mudreimagined.features.combat.InterleavedRoundScheduler
import com.mudreimagined.features.combat.PostgresCorpseRepository
import com.mudreimagined.features.items.ContainerService
import com.mudreimagined.features.items.DefaultContainerService
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.PostgresItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.PostgresSpellCatalogRepository
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.features.magic.SpellService
import com.mudreimagined.features.messages.MessageCatalogRepository
import com.mudreimagined.features.messages.PostgresMessageCatalogRepository
import com.mudreimagined.features.monsters.MonsterAiService
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.tick.RoomResetService
import com.mudreimagined.features.world.tick.WorldTickEngine
import org.koin.dsl.module

val gameEngineModule = module {
    single<ItemCatalogRepository> { PostgresItemCatalogRepository(get()) }
    single<ContainerService> { DefaultContainerService() }
    single { RoomGroundRepository(get()) }
    single<SpellCatalogRepository> { PostgresSpellCatalogRepository(get()) }
    single<CharacterCatalogRepository> { PostgresCharacterCatalogRepository(get()) }
    single<PlayerRepository> { PostgresPlayerRepository(get(), getOrNull()) }
    single<MessageCatalogRepository> { PostgresMessageCatalogRepository(get()) }

    single { TerminalEmitter(get()) }
    single<CharacterService> { DefaultCharacterService(get(), get(), get(), get(), get(), get(), getOrNull()) }
    single { RealmLogoutService(get(), get()) }
    single { MonsterService(get(), get(), get(), get()) }
    single { MonsterAiService(get(), get(), get(), get(), get(), get(), get(), get()) }
    single { SpellService(get(), get(), get(), get(), get(), get(), getOrNull()) }
    single<CorpseRepository> { PostgresCorpseRepository(get(), get(), getOrNull()) }
    single { InterleavedRoundScheduler() }
    single { CorpseService(get(), get(), get(), get(), realmRulesetService = getOrNull()) }
    single {
        CombatService(
            characterService = get(),
            monsterService = get(),
            terminal = get(),
            messageBus = get(),
            messageCatalog = get(),
            roundScheduler = get(),
            corpseService = getOrNull(),
            worldRepository = getOrNull(),
            realmConfig = getOrNull(),
            monsterAiService = getOrNull(),
            skillService = getOrNull(),
            worldNavigationService = getOrNull(),
            roomFormatter = getOrNull(),
            whoAndXpRateService = getOrNull(),
        )
    }
    single {
        ChatService(
            characterService = get(),
            worldRepository = get(),
            messageBus = get(),
            terminal = get(),
            partyService = getOrNull(),
            gangService = getOrNull(),
            realmRulesetService = getOrNull(),
        )
    }
    single { RoomFormatter(get(), get(), get(), get(), get(), get()) }
    single { CommandRegistry.createDefault() }
    single { PlayerAliasService() }
    single { CommandQueueService() }
    single {
        CommandService(
            characterService = get(),
            characterCatalog = get(),
            worldNavigationService = get(),
            worldRepository = get(),
            combatService = get(),
            spellService = get(),
            spellCatalog = get(),
            itemCatalog = get(),
            groundRepository = get(),
            chatService = get(),
            roomFormatter = get(),
            terminal = get(),
            messageBus = get(),
            roomSecretsService = get(),
            monsterService = get(),
            questCommandHandler = getOrNull(),
            commandRegistry = get(),
            playerAliasService = get(),
            commandQueueService = get(),
            monsterAiService = getOrNull(),
            skillService = getOrNull(),
            lockpickService = getOrNull(),
            containerService = getOrNull(),
            shopService = getOrNull(),
            trainerService = getOrNull(),
            socialCommandHandler = getOrNull(),
            sysopCommandService = getOrNull(),
            movementCooldownTracker = getOrNull(),
            realmLogoutService = getOrNull(),
            whoAndXpRateService = getOrNull(),
            partyService = getOrNull(),
            sessionSubscriptionRegistry = getOrNull(),
        )
    }
    single { GameTransport(get(), get(), get(), get(), get(), get(), get()) }
    single { RoomResetService(get(), get(), get(), get()) }
    single {
        WorldTickEngine(
            characterService = get(),
            monsterService = get(),
            combatService = get(),
            spellService = get(),
            terminal = get(),
            messageBus = get(),
            metricsRegistry = getOrNull(),
            gameplayConfig = get(),
            worldRepository = getOrNull(),
            roomResetService = getOrNull(),
            corpseService = getOrNull(),
            monsterAiService = getOrNull(),
            onCommandQueueTick = { get<CommandService>().processAllPendingQueues() },
            realmLogoutService = getOrNull(),
        )
    }
}
