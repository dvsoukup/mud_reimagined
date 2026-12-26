package com.mudreimagined.features.commands

import com.mudreimagined.shared.bus.ClientEventContext
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/**
 * Result of enqueuing one or more commands into [CommandQueueService].
 *
 * @property enqueuedCount Number of commands successfully added to the session queue.
 * @property droppedCount Number of commands dropped because the queue reached its maximum capacity.
 * @property currentQueueSize Total number of pending commands in the session queue after the operation.
 */
data class CommandEnqueueResult(
    val enqueuedCount: Int,
    val droppedCount: Int,
    val currentQueueSize: Int,
)

/**
 * Per-session FIFO command queue supporting semicolon-separated multi-command strings
 * (e.g., `n; n; look; get all`) and queued actions with a strict maximum capacity cap.
 *
 * @property maxQueueSize Maximum number of queued commands permitted per session.
 */
class CommandQueueService(
    private val maxQueueSize: Int = DEFAULT_MAX_QUEUE_SIZE,
) {
    private val queuesBySession = ConcurrentHashMap<String, ArrayDeque<String>>()
    private val contextsBySession = ConcurrentHashMap<String, ClientEventContext>()

    /**
     * Associates the latest [ClientEventContext] with [sessionId] so background tick loops
     * can execute deferred queued commands once cooldowns expire.
     */
    fun storeContext(sessionId: String, context: ClientEventContext) {
        contextsBySession[sessionId] = context
    }

    /**
     * Returns the stored [ClientEventContext] for [sessionId], or `null` if none is registered.
     */
    fun getContext(sessionId: String): ClientEventContext? = contextsBySession[sessionId]

    /**
     * Returns the head command currently waiting for [sessionId] without removing it, or `null` if empty.
     */
    fun peek(sessionId: String): String? {
        val queue = queuesBySession[sessionId] ?: return null
        synchronized(queue) {
            return queue.peekFirst()
        }
    }

    /**
     * Returns a snapshot of all session IDs that currently have at least one queued command.
     */
    fun activeSessions(): Set<String> =
        queuesBySession.entries
            .filter { (_, q) -> synchronized(q) { q.isNotEmpty() } }
            .map { it.key }
            .toSet()

    /**
     * Splits [rawInput] on [COMMAND_DELIMITER] (`;`) and enqueues each non-blank command up to [maxQueueSize].
     *
     * @param sessionId Active player session identifier.
     * @param rawInput Raw command string potentially containing semicolon-separated commands.
     * @return [CommandEnqueueResult] summarizing accepted and dropped commands.
     */
    fun splitAndEnqueue(sessionId: String, rawInput: String): CommandEnqueueResult {
        val segments = rawInput
            .split(COMMAND_DELIMITER)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val queue = queuesBySession.computeIfAbsent(sessionId) { ArrayDeque() }
        var enqueued = 0
        var dropped = 0
        val sizeAfter: Int
        synchronized(queue) {
            for (segment in segments) {
                if (queue.size < maxQueueSize) {
                    queue.addLast(segment)
                    enqueued++
                } else {
                    dropped++
                }
            }
            sizeAfter = queue.size
        }
        return CommandEnqueueResult(
            enqueuedCount = enqueued,
            droppedCount = dropped,
            currentQueueSize = sizeAfter,
        )
    }

    /**
     * Enqueues a single trimmed command for [sessionId] if capacity remains.
     *
     * @param sessionId Active player session identifier.
     * @param command Command text to enqueue.
     * @return `true` if enqueued, `false` if blank or queue is full.
     */
    fun enqueue(sessionId: String, command: String): Boolean {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return false
        val queue = queuesBySession.computeIfAbsent(sessionId) { ArrayDeque() }
        synchronized(queue) {
            if (queue.size >= maxQueueSize) return false
            queue.addLast(trimmed)
            return true
        }
    }

    /**
     * Removes and returns the next queued command for [sessionId], or `null` if empty.
     *
     * @param sessionId Active player session identifier.
     * @return Next queued command string or `null`.
     */
    fun dequeue(sessionId: String): String? {
        val queue = queuesBySession[sessionId] ?: return null
        synchronized(queue) {
            return queue.pollFirst()
        }
    }

    /**
     * Drains and returns all currently queued commands for [sessionId] in FIFO order.
     *
     * @param sessionId Active player session identifier.
     * @return List of drained command strings.
     */
    fun drainAll(sessionId: String): List<String> {
        val queue = queuesBySession[sessionId] ?: return emptyList()
        synchronized(queue) {
            val drained = ArrayList<String>(queue.size)
            while (queue.isNotEmpty()) {
                drained.add(queue.removeFirst())
            }
            return drained
        }
    }

    /**
     * Returns a non-destructive snapshot of currently queued commands for [sessionId].
     *
     * @param sessionId Active player session identifier.
     * @return Ordered list of pending commands.
     */
    fun peekAll(sessionId: String): List<String> {
        val queue = queuesBySession[sessionId] ?: return emptyList()
        synchronized(queue) {
            return queue.toList()
        }
    }

    /**
     * Returns the number of commands currently queued for [sessionId].
     *
     * @param sessionId Active player session identifier.
     * @return Current queue length.
     */
    fun size(sessionId: String): Int {
        val queue = queuesBySession[sessionId] ?: return 0
        synchronized(queue) {
            return queue.size
        }
    }

    /**
     * Clears and removes the command queue for [sessionId].
     *
     * @param sessionId Active player session identifier.
     */
    fun clearSession(sessionId: String) {
        queuesBySession.remove(sessionId)
        contextsBySession.remove(sessionId)
    }

    /**
     * Clears only the pending queued commands for [sessionId] while retaining the session context.
     *
     * @param sessionId Active player session identifier.
     * @return Number of queued commands removed.
     */
    fun clearQueue(sessionId: String): Int {
        val queue = queuesBySession[sessionId] ?: return 0
        synchronized(queue) {
            val count = queue.size
            queue.clear()
            return count
        }
    }

    companion object {
        const val DEFAULT_MAX_QUEUE_SIZE = 15
        const val COMMAND_DELIMITER = ';'
    }
}
