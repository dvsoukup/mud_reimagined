package com.mudreimagined

import com.mudreimagined.features.system.health.HealthTransport
import com.mudreimagined.features.system.health.healthModule
import com.mudreimagined.features.world.navigation.WorldNavigationTransport
import com.mudreimagined.features.world.navigation.worldNavigationModule
import com.mudreimagined.shared.config.ServerConfig
import com.mudreimagined.shared.database.DataSourceProvider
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
    val config = ServerConfig.fromEnvironment()
    embeddedServer(Netty, host = config.host, port = config.port, module = Application::module)
        .start(wait = true)
}

fun Application.module() {
    install(Koin) {
        slf4jLogger()
        modules(
            sharedModule,
            healthModule,
            worldNavigationModule,
        )
    }

    install(CallLogging)
    install(WebSockets) {
        pingPeriod = 15.seconds
        timeout = 30.seconds
        maxFrameSize = Long.MAX_VALUE
        masking = false
    }

    val webSocketTransport by inject<WebSocketTransport>()
    val healthTransport by inject<HealthTransport>()
    val worldNavigationTransport by inject<WorldNavigationTransport>()
    val dataSourceProvider by inject<DataSourceProvider>()

    healthTransport.registerHandlers()
    worldNavigationTransport.registerHandlers()

    routing {
        webSocketTransport.installRoutes(this)
        healthTransport.installRoutes(this)
        worldNavigationTransport.installRoutes(this)
    }

    monitor.subscribe(ApplicationStopped) {
        dataSourceProvider.close()
    }
}
