package com.mudreimagined

import com.mudreimagined.features.admin.sysop.sysopModule
import com.mudreimagined.features.almanac.AlmanacTransport
import com.mudreimagined.features.almanac.almanacModule
import com.mudreimagined.features.authentication.AuthenticationTransport
import com.mudreimagined.features.authentication.authenticationModule
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.RealmLogoutService
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.features.commands.GameTransport
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.commands.gameEngineModule
import com.mudreimagined.features.economy.economyModule
import com.mudreimagined.features.progression.progressionModule
import com.mudreimagined.features.quests.questModule
import com.mudreimagined.features.realm.RealmService
import com.mudreimagined.features.realm.RealmTransport
import com.mudreimagined.features.realm.realmModule
import com.mudreimagined.features.reputation.reputationModule
import com.mudreimagined.features.skills.skillsModule
import com.mudreimagined.features.social.gang.gangModule
import com.mudreimagined.features.social.party.PartyService
import com.mudreimagined.features.social.party.partyModule
import com.mudreimagined.features.social.socialModule
import com.mudreimagined.features.social.who.WhoAndXpRateService
import com.mudreimagined.features.system.health.HealthTransport
import com.mudreimagined.features.system.health.healthModule
import com.mudreimagined.features.system.observability.ServerMetricsRegistry
import com.mudreimagined.features.system.observability.StateSnapshotService
import com.mudreimagined.features.system.observability.observabilityModule
import com.mudreimagined.features.world.map.WorldMapTransport
import com.mudreimagined.features.world.map.worldMapModule
import com.mudreimagined.features.world.navigation.WorldNavigationService
import com.mudreimagined.features.world.navigation.WorldNavigationTransport
import com.mudreimagined.features.world.navigation.worldNavigationModule
import com.mudreimagined.features.world.tick.WorldTickEngine
import com.mudreimagined.shared.config.ServerConfig
import com.mudreimagined.shared.database.DataSourceProvider
import com.mudreimagined.shared.database.SchemaMigrationRunner
import com.mudreimagined.shared.di.sharedModule
import com.mudreimagined.shared.transport.WebSocketTransport
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import org.koin.ktor.ext.inject
import org.koin.ktor.plugin.Koin
import org.koin.logger.slf4jLogger
import kotlin.time.Duration.Companion.seconds

fun main() {
    val config = ServerConfig.load()
    embeddedServer(Netty, host = config.host, port = config.port, module = Application::module)
        .start(wait = true)
}

fun Application.module() {
    install(Koin) {
        slf4jLogger()
        modules(
            sharedModule,
            authenticationModule,
            observabilityModule,
            healthModule,
            reputationModule,
            questModule,
            skillsModule,
            economyModule,
            progressionModule,
            partyModule,
            gangModule,
            socialModule,
            gameEngineModule,
            realmModule,
            worldNavigationModule,
            almanacModule,
            worldMapModule,
            sysopModule,
        )
    }

    install(CallLogging)
    install(WebSockets) {
        pingPeriod = 15.seconds
        timeout = 30.seconds
        maxFrameSize = Long.MAX_VALUE
        masking = false
    }

    val schemaMigrationRunner by inject<SchemaMigrationRunner>()
    schemaMigrationRunner.runPendingMigrations()

    val realmService by inject<RealmService>()
    realmService.ensureRealmsHydrated()

    val webSocketTransport by inject<WebSocketTransport>()
    val authenticationTransport by inject<AuthenticationTransport>()
    val healthTransport by inject<HealthTransport>()
    val worldNavigationTransport by inject<WorldNavigationTransport>()
    val almanacTransport by inject<AlmanacTransport>()
    val worldMapTransport by inject<WorldMapTransport>()
    val gameTransport by inject<GameTransport>()
    val realmTransport by inject<RealmTransport>()
    val worldNavigationService by inject<WorldNavigationService>()
    val characterService by inject<CharacterService>()
    val realmLogoutService by inject<RealmLogoutService>()
    val terminalEmitter by inject<TerminalEmitter>()
    val chatService by inject<ChatService>()
    val partyService by inject<PartyService>()
    val whoAndXpRateService by inject<WhoAndXpRateService>()
    val worldTickEngine by inject<WorldTickEngine>()
    val stateSnapshotService by inject<StateSnapshotService>()
    val metricsRegistry by inject<ServerMetricsRegistry>()
    val dataSourceProvider by inject<DataSourceProvider>()

    authenticationTransport.registerHandlers()
    healthTransport.registerHandlers()
    worldNavigationTransport.registerHandlers()
    almanacTransport.registerHandlers()
    worldMapTransport.registerHandlers()
    gameTransport.registerHandlers()

    realmLogoutService.onLogoutCompleted = { player ->
        characterService.persistPlayerState(player)
        worldNavigationService.clearSession(player.sessionId)
        worldNavigationTransport.clearSession(player.sessionId)
        partyService.clearSession(player.sessionId)
        chatService.clearSession(player.sessionId)
        whoAndXpRateService.clearSession(player.sessionId)
        authenticationTransport.completeLogoutForSession(player.sessionId)
    }
    authenticationTransport.onCharacterReconnected = { oldSessionId, newSessionId, player ->
        if (oldSessionId != newSessionId) {
            worldNavigationService.clearSession(oldSessionId)
            chatService.clearSession(oldSessionId)
            whoAndXpRateService.clearSession(oldSessionId)
        }
        worldNavigationService.enterWorld(newSessionId, player.roomId)
        terminalEmitter.sendLineToSession(
            newSessionId,
            "Reconnected to ${player.name} in the realm.",
            MudColorRole.MOVEMENT_TEXT,
            "system",
        )
    }

    webSocketTransport.onSessionConnected { sessionId ->
        metricsRegistry.incrementActiveSessions()
        whoAndXpRateService.recordSessionStart(sessionId)
    }
    webSocketTransport.onSessionDisconnected { sessionId ->
        metricsRegistry.decrementActiveSessions()
        val liveCharacter = characterService.getCharacter(sessionId)
        if (liveCharacter != null && liveCharacter.persistedPlayerId != null) {
            // Closing the game client without completing the 10s kneel-to-exit leaves the character
            // linkdead in the realm (vulnerable to monsters/combat) until the player re-logs in.
            liveCharacter.isLinkdead = true
            liveCharacter.linkdeadSinceEpochMs = System.currentTimeMillis()
            characterService.persistPlayerState(liveCharacter)
            authenticationTransport.detachSocketOnly(sessionId)
            kotlinx.coroutines.runBlocking {
                for (other in characterService.charactersInRoom(liveCharacter.roomId, liveCharacter.realmId)) {
                    if (other.sessionId != sessionId) {
                        terminalEmitter.sendLineToSession(
                            other.sessionId,
                            "${liveCharacter.name} goes linkdead.",
                            MudColorRole.MOVEMENT_TEXT,
                            "room",
                        )
                    }
                }
            }
        } else {
            authenticationTransport.clearSocketSession(sessionId)
            worldNavigationService.clearSession(sessionId)
            worldNavigationTransport.clearSession(sessionId)
            kotlinx.coroutines.runBlocking { partyService.clearSession(sessionId) }
            chatService.clearSession(sessionId)
            whoAndXpRateService.clearSession(sessionId)
            characterService.removeSession(sessionId)
        }
    }
    webSocketTransport.onMessageProcessed {
        metricsRegistry.incrementMessagesProcessed()
    }
    webSocketTransport.onMessageRejected {
        metricsRegistry.incrementMessagesRejected()
    }

    worldTickEngine.start()
    stateSnapshotService.start()

    routing {
        webSocketTransport.installRoutes(this)
        authenticationTransport.installRoutes(this)
        healthTransport.installRoutes(this)
        realmTransport.installRoutes(this)
        worldNavigationTransport.installRoutes(this)
        almanacTransport.installRoutes(this)
        worldMapTransport.installRoutes(this)
    }

    monitor.subscribe(ApplicationStopped) {
        characterService.allCharacters().forEach { characterService.persistPlayerState(it) }
        stateSnapshotService.stop()
        worldTickEngine.stop()
        dataSourceProvider.close()
    }
}
