package com.mudreimagined.shared.transport

import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.protocol.errorPayload
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.MessageBus
import io.ktor.server.routing.Route
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class WebSocketTransport(
    private val messageBus: MessageBus,
) {
    private val logger = LoggerFactory.getLogger(WebSocketTransport::class.java)
    private val disconnectListeners = mutableListOf<(String) -> Unit>()

    fun onSessionDisconnected(listener: (String) -> Unit) {
        disconnectListeners.add(listener)
    }

    fun installRoutes(route: Route) {
        route.webSocket("/ws") {
            handleSession(this)
        }
    }

    private suspend fun handleSession(session: DefaultWebSocketServerSession) {
        val sessionId = UUID.randomUUID().toString()
        val subscriptions = ConcurrentHashMap<String, Job>()
        val context = SessionEventContext(
            sessionId = sessionId,
            session = session,
            scope = session,
            messageBus = messageBus,
            subscriptions = subscriptions,
        )

        logger.info("Client connected: sessionId={}", sessionId)
        try {
            // Subscribe every connected client to global and its own private session stream
            context.subscribe("global")
            context.subscribe("session:$sessionId")

            for (frame in session.incoming) {
                if (frame is Frame.Binary) {
                    handleBinaryFrame(context, frame.readBytes())
                }
            }
        } catch (ex: Exception) {
            logger.warn("WebSocket session error (sessionId={}): {}", sessionId, ex.message)
        } finally {
            subscriptions.values.forEach { it.cancel() }
            subscriptions.clear()
            disconnectListeners.forEach { listener ->
                runCatching { listener(sessionId) }
            }
            logger.info("Client disconnected: sessionId={}", sessionId)
        }
    }

    private suspend fun handleBinaryFrame(context: ClientEventContext, bytes: ByteArray) {
        val envelope = try {
            EventEnvelope.parseFrom(bytes)
        } catch (ex: Exception) {
            sendError(context, "INVALID_ENVELOPE", "Failed to parse Protobuf EventEnvelope", "")
            return
        }

        val handled = messageBus.dispatch(context, envelope)
        if (!handled) {
            sendError(
                context = context,
                code = "UNKNOWN_EVENT_TYPE",
                message = "No handler registered for event type '${envelope.type}'",
                correlationId = envelope.correlationId,
            )
        }
    }

    private suspend fun sendError(
        context: ClientEventContext,
        code: String,
        message: String,
        correlationId: String,
    ) {
        val error = errorPayload {
            this.code = code
            this.message = message
        }

        val response = eventEnvelope {
            type = "system.error"
            payload = error.toByteString()
            timestampEpochMs = System.currentTimeMillis()
            this.correlationId = correlationId
        }

        context.reply(response)
    }

    private class SessionEventContext(
        override val sessionId: String,
        private val session: DefaultWebSocketServerSession,
        private val scope: CoroutineScope,
        private val messageBus: MessageBus,
        private val subscriptions: ConcurrentHashMap<String, Job>,
    ) : ClientEventContext {

        override suspend fun reply(envelope: EventEnvelope) {
            session.send(Frame.Binary(true, envelope.toByteArray()))
        }

        override suspend fun subscribe(scope: String) {
            if (subscriptions.containsKey(scope)) return
            val job = this.scope.launch {
                messageBus.subscribe(scope).collect { event ->
                    reply(event)
                }
            }
            subscriptions[scope] = job
        }

        override suspend fun unsubscribe(scope: String) {
            subscriptions.remove(scope)?.cancel()
        }
    }
}
