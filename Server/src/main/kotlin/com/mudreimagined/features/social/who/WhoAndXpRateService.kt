package com.mudreimagined.features.social.who

import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.social.gang.GangService
import com.mudreimagined.features.world.navigation.WorldRepository
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

/**
 * Snapshot of an online adventurer returned in map-local or realm-wide `who` queries (F-030).
 *
 * @property sessionId Online session identifier.
 * @property name Character display name.
 * @property level Character level.
 * @property raceName Character race display name.
 * @property className Character class display name.
 * @property title Character milestone title.
 * @property gangName Name of the character's gang, or `null` if unaffiliated.
 * @property roomId Current room key (e.g., `"1/1382"`).
 * @property mapNumber Numeric map/zone ID derived from room metadata or [roomId].
 * @property roomName Current room name (or [roomId] fallback).
 * @property biome Current room biome label.
 */
data class WhoEntry(
    val sessionId: String,
    val name: String,
    val level: Int,
    val raceName: String,
    val className: String,
    val title: String,
    val gangName: String?,
    val roomId: String,
    val mapNumber: Int,
    val roomName: String,
    val biome: String,
    val evilPoints: Int = 0,
    val isLawful: Boolean = false,
    val inCombat: Boolean = false,
    val isLinkdead: Boolean = false,
)

/**
 * Private personal XP-per-hour session report visible only to the owning player (F-030).
 *
 * @property sessionId Owning player's session ID.
 * @property sessionDurationSeconds Elapsed session duration in whole seconds.
 * @property totalXpGained Total experience earned during this session.
 * @property xpPerHour Calculated experience gained per hour.
 */
data class PersonalXpRateReport(
    val sessionId: String,
    val sessionDurationSeconds: Long,
    val totalXpGained: Long,
    val xpPerHour: Long,
)

/**
 * Service providing online player directory queries split into **Current Map** (`who map` / `who local`)
 * and **Entire Realm** (`who` / `who realm`), plus private personal XP-per-hour tracking (F-030).
 *
 * @param characterService Service providing online character snapshots.
 * @param worldRepository Repository resolving room names, map numbers, and biomes.
 * @param gangService Optional [GangService] providing gang tags for directory listings.
 * @param clock Injectable epoch-millisecond clock for deterministic testing.
 */
class WhoAndXpRateService(
    private val characterService: CharacterService,
    private val worldRepository: WorldRepository,
    private val gangService: GangService? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class SessionXpTracker(
        val startedAtEpochMs: Long,
        var totalXpGained: Long = INITIAL_XP,
    )

    private val xpTrackersBySession = ConcurrentHashMap<String, SessionXpTracker>()

    /**
     * Returns all online adventurers across the entire realm, sorted by level descending then name.
     */
    fun getRealmWhoList(): List<WhoEntry> =
        characterService.allCharacters()
            .map { buildEntry(it) }
            .sortedWith(compareByDescending<WhoEntry> { it.level }.thenBy { it.name.lowercase() })

    /**
     * Returns online adventurers currently on the **same map** as [requesterSessionId].
     *
     * @param requesterSessionId Session ID of the requesting player.
     * @return Sorted list of [WhoEntry] records on the requester's current map.
     */
    fun getMapWhoList(requesterSessionId: String): List<WhoEntry> {
        val requester = characterService.getCharacter(requesterSessionId) ?: return emptyList()
        val targetMap = resolveMapNumber(requester.roomId)
        return characterService.allCharacters()
            .filter { resolveMapNumber(it.roomId) == targetMap }
            .map { buildEntry(it) }
            .sortedWith(compareByDescending<WhoEntry> { it.level }.thenBy { it.name.lowercase() })
    }

    /**
     * Initializes (or resets) the session start timestamp for XP-per-hour tracking.
     *
     * @param sessionId Player session identifier.
     * @param startEpochMs Start timestamp in epoch milliseconds (defaults to current [clock] time).
     */
    fun recordSessionStart(sessionId: String, startEpochMs: Long = clock()) {
        xpTrackersBySession[sessionId] = SessionXpTracker(startedAtEpochMs = startEpochMs)
    }

    /**
     * Adds [xpDelta] to [sessionId]'s tracked session XP total. Non-positive deltas are ignored.
     *
     * @param sessionId Player session identifier.
     * @param xpDelta Positive experience points earned.
     */
    fun recordXpGained(sessionId: String, xpDelta: Long) {
        if (xpDelta <= INITIAL_XP) return
        val tracker = xpTrackersBySession.computeIfAbsent(sessionId) {
            SessionXpTracker(startedAtEpochMs = clock())
        }
        synchronized(tracker) {
            tracker.totalXpGained += xpDelta
        }
    }

    /**
     * Computes the personal XP-per-hour report for [targetSessionId], strictly enforcing that
     * [requesterSessionId] may only inspect their **own** character's XP rate.
     *
     * @param requesterSessionId Session ID of the player making the request.
     * @param targetSessionId Session ID whose XP rate is requested (defaults to [requesterSessionId]).
     * @return [Result.success] with [PersonalXpRateReport], or [Result.failure] with [SecurityException]
     *         if a player attempts to view another character's XP rate.
     */
    fun getPersonalXpPerHour(
        requesterSessionId: String,
        targetSessionId: String = requesterSessionId,
    ): Result<PersonalXpRateReport> {
        if (requesterSessionId != targetSessionId) {
            return Result.failure(
                SecurityException("XP-per-hour statistics are private and visible only for your own character."),
            )
        }

        val now = clock()
        val tracker = xpTrackersBySession.computeIfAbsent(requesterSessionId) {
            SessionXpTracker(startedAtEpochMs = now)
        }
        val (startedAt, totalXp) = synchronized(tracker) {
            tracker.startedAtEpochMs to tracker.totalXpGained
        }
        val elapsedMs = (now - startedAt).coerceAtLeast(ZERO_MS)
        val elapsedSeconds = elapsedMs / MS_PER_SECOND
        val xpPerHour = if (elapsedMs <= ZERO_MS || totalXp <= INITIAL_XP) {
            INITIAL_XP
        } else {
            ((totalXp.toDouble() * MS_PER_HOUR) / elapsedMs.toDouble()).roundToLong()
        }

        return Result.success(
            PersonalXpRateReport(
                sessionId = requesterSessionId,
                sessionDurationSeconds = elapsedSeconds,
                totalXpGained = totalXp,
                xpPerHour = xpPerHour,
            ),
        )
    }

    /**
     * Removes session XP tracking state when [sessionId] disconnects.
     */
    fun clearSession(sessionId: String) {
        xpTrackersBySession.remove(sessionId)
    }

    private fun buildEntry(player: PlayerCharacter): WhoEntry {
        val room = worldRepository.getRoom(player.roomId)
        val mapNumber = room?.mapNumber ?: parseMapNumberFromRoomId(player.roomId)
        return WhoEntry(
            sessionId = player.sessionId,
            name = player.name,
            level = player.level,
            raceName = player.race.name,
            className = player.charClass.name,
            title = player.title(),
            gangName = gangService?.getGangNameForSession(player.sessionId),
            roomId = player.roomId,
            mapNumber = mapNumber,
            roomName = room?.name ?: player.roomId,
            biome = room?.biome ?: DEFAULT_BIOME,
            evilPoints = player.evilPoints,
            isLawful = player.isLawful,
            inCombat = player.inCombat,
            isLinkdead = player.isLinkdead,
        )
    }

    private fun resolveMapNumber(roomId: String): Int =
        worldRepository.getRoom(roomId)?.mapNumber ?: parseMapNumberFromRoomId(roomId)

    private fun parseMapNumberFromRoomId(roomId: String): Int =
        roomId.substringBefore(ROOM_ID_SEPARATOR, missingDelimiterValue = "").toIntOrNull() ?: DEFAULT_MAP_NUMBER

    companion object {
        private const val INITIAL_XP = 0L
        private const val ZERO_MS = 0L
        private const val MS_PER_SECOND = 1_000L
        private const val MS_PER_HOUR = 3_600_000L
        private const val DEFAULT_MAP_NUMBER = 1
        private const val ROOM_ID_SEPARATOR = '/'
        private const val DEFAULT_BIOME = "unknown"
    }
}
