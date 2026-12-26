package com.mudreimagined.features.world.navigation

import java.util.concurrent.ConcurrentHashMap

data class HiddenExitDefinition(
    val roomId: String,
    val direction: String,
    val targetRoomId: String,
    val targetMapNumber: Int,
    val unlockKind: String, // "search", "button", "door"
    val discoverMessage: String,
)

/**
 * Tracks secret/hidden exits (searchable passages, hidden buttons/levers) and per-session unlocks.
 * Exits here are NOT shown in "Obvious exits" and have NO clickable arrow until unlocked.
 */
class RoomSecretsService {
    private val hiddenByRoom: Map<String, List<HiddenExitDefinition>> = listOf(
        HiddenExitDefinition(
            roomId = "1/1382",
            direction = "D",
            targetRoomId = "9/1",
            targetMapNumber = 9,
            unlockKind = "search",
            discoverMessage = "You notice a loose iron grate hidden beneath the cobblestones, revealing a secret passage leading down!",
        ),
        HiddenExitDefinition(
            roomId = "1/1",
            direction = "NE",
            targetRoomId = "1/1382",
            targetMapNumber = 1,
            unlockKind = "button",
            discoverMessage = "With a heavy mechanical click, a concealed stone panel slides open to the northeast!",
        ),
        HiddenExitDefinition(
            roomId = "1/1396",
            direction = "SE",
            targetRoomId = "1/2327",
            targetMapNumber = 1,
            unlockKind = "search",
            discoverMessage = "Parting the dense briars, you uncover a hidden forest trail leading southeast!",
        ),
    ).groupBy { it.roomId }

    private val revealedBySession = ConcurrentHashMap<String, MutableSet<String>>()
    private val revealedAtBySession = ConcurrentHashMap<String, MutableMap<String, Long>>()

    fun getHiddenExitsForRoom(roomId: String): List<HiddenExitDefinition> =
        hiddenByRoom[roomId] ?: emptyList()

    fun isRevealed(sessionId: String, roomId: String, direction: String): Boolean {
        val set = revealedBySession[sessionId] ?: return false
        return set.contains(key(roomId, direction))
    }

    fun getRevealedHiddenExits(sessionId: String, roomId: String): List<HiddenExitDefinition> {
        val all = hiddenByRoom[roomId] ?: return emptyList()
        return all.filter { isRevealed(sessionId, roomId, it.direction) }
    }

    fun findUnlockedExit(sessionId: String, roomId: String, direction: String): HiddenExitDefinition? {
        val dir = direction.trim().uppercase()
        return getRevealedHiddenExits(sessionId, roomId).firstOrNull { it.direction == dir }
    }

    fun tryReveal(
        sessionId: String,
        roomId: String,
        triggerKind: String,
        nowMs: Long = System.currentTimeMillis(),
    ): List<HiddenExitDefinition> {
        val hidden = hiddenByRoom[roomId] ?: return emptyList()
        val set = revealedBySession.computeIfAbsent(sessionId) { ConcurrentHashMap.newKeySet() }
        val timestamps = revealedAtBySession.computeIfAbsent(sessionId) { ConcurrentHashMap() }
        val newlyRevealed = mutableListOf<HiddenExitDefinition>()

        for (def in hidden) {
            val k = key(roomId, def.direction)
            if (set.contains(k)) continue
            val matches = triggerKind == "any" || def.unlockKind.equals(triggerKind, ignoreCase = true)
            if (matches) {
                set.add(k)
                timestamps[k] = nowMs
                newlyRevealed.add(def)
            }
        }
        return newlyRevealed
    }

    /**
     * Re-conceals all revealed secret exits whose discovery timestamp is at least [maxAgeMs] old.
     *
     * @param maxAgeMs Elapsed milliseconds before a revealed secret exit resets to hidden.
     * @param nowMs Current epoch timestamp in milliseconds.
     * @return Number of secret exit revelations reset across all sessions.
     */
    fun resetRevealedExitsOlderThan(maxAgeMs: Long, nowMs: Long = System.currentTimeMillis()): Int {
        var resetCount = 0
        for ((sessionId, timestamps) in revealedAtBySession) {
            val revealedSet = revealedBySession[sessionId] ?: continue
            val expiredKeys = timestamps.entries
                .filter { (_, revealedAt) -> (nowMs - revealedAt) >= maxAgeMs }
                .map { it.key }
            for (k in expiredKeys) {
                if (revealedSet.remove(k)) {
                    resetCount++
                }
                timestamps.remove(k)
            }
        }
        return resetCount
    }

    /**
     * Re-conceals all revealed secret exits in [roomId] across every active session.
     *
     * @param roomId Room identifier to reset.
     * @return Number of secret exit revelations reset.
     */
    fun resetRevealedExitsForRoom(roomId: String): Int {
        val prefix = "${roomId.trim()}:"
        var resetCount = 0
        for ((sessionId, revealedSet) in revealedBySession) {
            val toRemove = revealedSet.filter { it.startsWith(prefix) }
            val timestamps = revealedAtBySession[sessionId]
            for (k in toRemove) {
                if (revealedSet.remove(k)) {
                    resetCount++
                }
                timestamps?.remove(k)
            }
        }
        return resetCount
    }

    fun clearSession(sessionId: String) {
        revealedBySession.remove(sessionId)
        revealedAtBySession.remove(sessionId)
    }

    private fun key(roomId: String, direction: String): String = "${roomId.trim()}:${direction.trim().uppercase()}"
}
