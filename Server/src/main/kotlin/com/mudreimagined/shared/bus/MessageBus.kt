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
    private val eventStream = MutableSharedFlow<EventEnvelope>(extraBufferCapacity = 256)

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
        return eventStream.filter { it.scope == scope || it.scope == "global" }
    }
}
