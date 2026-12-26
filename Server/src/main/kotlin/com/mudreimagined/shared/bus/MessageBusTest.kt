package com.mudreimagined.shared.bus

import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.protocol.eventEnvelope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [InMemoryMessageBus].
 */
class MessageBusTest {

    companion object {
        private const val SESSION_ID = "session-bus-1"
        private const val REGISTERED_EVENT_TYPE = "test.command"
        private const val UNREGISTERED_EVENT_TYPE = "test.unknown"
        private const val TARGET_SCOPE = "room:1/1382"
        private const val OTHER_SCOPE = "room:1/1383"
        private const val MATCHING_EVENT_TYPE = "room.notice"
        private const val OTHER_EVENT_TYPE = "room.other"
        private const val EVENT_TIMEOUT_MS = 2_000L
    }

    /**
     * Minimal fake [ClientEventContext] that records replies and subscriptions.
     */
    private class FakeClientEventContext(
        override val sessionId: String,
    ) : ClientEventContext {
        val replies = mutableListOf<EventEnvelope>()
        val subscribedScopes = mutableSetOf<String>()

        override suspend fun reply(envelope: EventEnvelope) {
            replies.add(envelope)
        }

        override suspend fun subscribe(scope: String) {
            subscribedScopes.add(scope)
        }

        override suspend fun unsubscribe(scope: String) {
            subscribedScopes.remove(scope)
        }
    }

    /**
     * Verifies that [InMemoryMessageBus.dispatch] invokes registered handlers
     * and returns false for unregistered event types.
     */
    @Test
    fun `dispatch routes registered event types and returns false when unhandled`() = runBlocking {
        val bus = InMemoryMessageBus()
        val context = FakeClientEventContext(SESSION_ID)
        var capturedType = ""

        bus.registerHandler(REGISTERED_EVENT_TYPE) { ctx, env ->
            capturedType = env.type
            ctx.reply(env)
        }

        val handled = bus.dispatch(context, eventEnvelope { type = REGISTERED_EVENT_TYPE })
        val unhandled = bus.dispatch(context, eventEnvelope { type = UNREGISTERED_EVENT_TYPE })

        assertTrue(handled)
        assertFalse(unhandled)
        assertEquals(REGISTERED_EVENT_TYPE, capturedType)
        assertEquals(1, context.replies.size)
    }

    /**
     * Verifies that [InMemoryMessageBus.subscribe] delivers only events matching the requested scope.
     */
    @Test
    fun `subscribe filters published events strictly by scope`() = runBlocking {
        val bus = InMemoryMessageBus()

        val deferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                bus.subscribe(TARGET_SCOPE).first()
            }
        }

        // Publish to an unrelated scope first, then the subscribed scope
        bus.publish(eventEnvelope { type = OTHER_EVENT_TYPE; scope = OTHER_SCOPE })
        bus.publish(eventEnvelope { type = MATCHING_EVENT_TYPE; scope = TARGET_SCOPE })

        val received = deferred.await()
        assertEquals(MATCHING_EVENT_TYPE, received.type)
        assertEquals(TARGET_SCOPE, received.scope)
    }
}
