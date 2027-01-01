package com.mudreimagined.shared.bus

import com.mudreimagined.protocol.EventEnvelope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import java.util.concurrent.ConcurrentHashMap

/**
 * Context for an incoming client command/event handled by a feature handler.
 */
interface ClientEventContext {
    val sessionId: String
    suspend fun reply(envelope: EventEnvelope)
    suspend fun subscribe(scope: String)
    suspend fun unsubscribe(scope: String)
}

/**
 * Registry tracking active [ClientEventContext]s by session ID so server-side services
 * (such as party movement) can update another session's room subscriptions when moving them.
 */
interface SessionSubscriptionRegistry {
    fun register(context: ClientEventContext)
    fun unregister(sessionId: String)
    suspend fun subscribe(sessionId: String, scope: String)
    suspend fun unsubscribe(sessionId: String, scope: String)
}

class InMemorySessionSubscriptionRegistry : SessionSubscriptionRegistry {
    private val contexts = ConcurrentHashMap<String, ClientEventContext>()

    override fun register(context: ClientEventContext) {
        contexts[context.sessionId] = context
    }

    override fun unregister(sessionId: String) {
        contexts.remove(sessionId)
    }

    override suspend fun subscribe(sessionId: String, scope: String) {
        contexts[sessionId]?.subscribe(scope)
    }

    override suspend fun unsubscribe(sessionId: String, scope: String) {
        contexts[sessionId]?.unsubscribe(scope)
    }
}

typealias CommandHandler = suspend (context: ClientEventContext, envelope: EventEnvelope) -> Unit

/**
 * Abstract, feature-agnostic pub/sub message bus.
 * Features register handlers for incoming message types and publish/subscribe
 * to scoped domain event streams without coupling to other features.
 */
interface MessageBus {
    fun registerHandler(eventType: String, handler: CommandHandler)
    suspend fun dispatch(context: ClientEventContext, envelope: EventEnvelope): Boolean
    suspend fun publish(envelope: EventEnvelope)
    fun subscribe(scope: String): Flow<EventEnvelope>
}

class InMemoryMessageBus : MessageBus {
    private val handlers = ConcurrentHashMap<String, CommandHandler>()
    private val eventStream = MutableSharedFlow<EventEnvelope>(extraBufferCapacity = 1024)

    override fun registerHandler(eventType: String, handler: CommandHandler) {
        handlers[eventType] = handler
    }

    override suspend fun dispatch(context: ClientEventContext, envelope: EventEnvelope): Boolean {
        val handler = handlers[envelope.type] ?: return false
        handler(context, envelope)
        return true
    }

    override suspend fun publish(envelope: EventEnvelope) {
        eventStream.emit(envelope)
    }

    override fun subscribe(scope: String): Flow<EventEnvelope> {
        return eventStream.filter { it.scope == scope }
    }
}
