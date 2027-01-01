package com.mudreimagined.shared.transport

import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.protocol.errorPayload
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.MessageBus
import com.mudreimagined.shared.bus.SessionSubscriptionRegistry
import com.mudreimagined.shared.security.PacketSecurityGuard
import com.mudreimagined.shared.security.SecurityValidationResult
import io.ktor.server.routing.Route
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * WebSocket transport layer accepting binary Protobuf [EventEnvelope] frames,
 * validating every frame through [PacketSecurityGuard], and routing to [MessageBus].
 *
 * @param messageBus Abstract pub/sub and command dispatch message bus.
 * @param packetSecurityGuard Per-session rate limiter, replay guard, and payload validator.
 */
class WebSocketTransport(
    private val messageBus: MessageBus,
    private val packetSecurityGuard: PacketSecurityGuard = PacketSecurityGuard(),
    private val sessionRegistry: SessionSubscriptionRegistry? = null,
) {
    companion object {
        private const val MDC_SESSION_ID = "sessionId"
        private const val MDC_EVENT_TYPE = "eventType"
        private const val ERROR_UNKNOWN_EVENT_TYPE = "UNKNOWN_EVENT_TYPE"
        private const val EVENT_SYSTEM_ERROR = "system.error"
    }

    private val logger = LoggerFactory.getLogger(WebSocketTransport::class.java)
    private val connectListeners = mutableListOf<(String) -> Unit>()
    private val disconnectListeners = mutableListOf<(String) -> Unit>()
    private val messageProcessedListeners = mutableListOf<() -> Unit>()
    private val messageRejectedListeners = mutableListOf<() -> Unit>()

    /** Registers a callback invoked whenever a WebSocket client connects. */
    fun onSessionConnected(listener: (String) -> Unit) {
        connectListeners.add(listener)
    }

    /** Registers a callback invoked whenever a WebSocket client disconnects. */
    fun onSessionDisconnected(listener: (String) -> Unit) {
        disconnectListeners.add(listener)
    }

    /** Registers a callback invoked whenever an incoming binary frame is accepted and dispatched. */
    fun onMessageProcessed(listener: () -> Unit) {
        messageProcessedListeners.add(listener)
    }

    /** Registers a callback invoked whenever an incoming binary frame is rejected by security validation. */
    fun onMessageRejected(listener: () -> Unit) {
        messageRejectedListeners.add(listener)
    }

    /**
     * Installs the `/ws` WebSocket endpoint on the Ktor routing tree.
     *
     * @param route Ktor routing root.
     */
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

        MDC.put(MDC_SESSION_ID, sessionId)
        logger.info("Client connected: sessionId={}", sessionId)
        sessionRegistry?.register(context)
        connectListeners.forEach { listener -> runCatching { listener(sessionId) } }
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
            sessionRegistry?.unregister(sessionId)
            subscriptions.values.forEach { it.cancel() }
            subscriptions.clear()
            packetSecurityGuard.clearSession(sessionId)
            disconnectListeners.forEach { listener ->
                runCatching { listener(sessionId) }
            }
            logger.info("Client disconnected: sessionId={}", sessionId)
            MDC.remove(MDC_EVENT_TYPE)
            MDC.remove(MDC_SESSION_ID)
        }
    }

    private suspend fun handleBinaryFrame(context: ClientEventContext, bytes: ByteArray) {
        val validation = packetSecurityGuard.validateRawFrame(context.sessionId, bytes)
        val envelope = when (validation) {
            is SecurityValidationResult.Rejected -> {
                messageRejectedListeners.forEach { listener -> runCatching { listener() } }
                sendError(context, validation.code, validation.message, "")
                return
            }
            is SecurityValidationResult.Allowed -> validation.envelope
        }

        MDC.put(MDC_SESSION_ID, context.sessionId)
        MDC.put(MDC_EVENT_TYPE, envelope.type)
        try {
            messageProcessedListeners.forEach { listener -> runCatching { listener() } }
            val handled = messageBus.dispatch(context, envelope)
            if (!handled) {
                sendError(
                    context = context,
                    code = ERROR_UNKNOWN_EVENT_TYPE,
                    message = "No handler registered for event type '${envelope.type}'",
                    correlationId = envelope.correlationId,
                )
            }
        } finally {
            MDC.remove(MDC_EVENT_TYPE)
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
            type = EVENT_SYSTEM_ERROR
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
