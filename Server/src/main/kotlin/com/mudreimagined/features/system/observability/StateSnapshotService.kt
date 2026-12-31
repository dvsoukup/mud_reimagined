package com.mudreimagined.features.system.observability

import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PlayerRepository
import com.mudreimagined.shared.config.RealmGameplayConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicReference

/**
 * Outcome summary of a periodic or on-demand player state snapshot run.
 *
 * @property succeeded Whether the snapshot completed without persistence errors.
 * @property playersSnapshotted Number of active persisted players flushed to [PlayerRepository].
 * @property activeSessionsObserved Total active character sessions inspected during the run.
 * @property timestampEpochMs UTC epoch milliseconds when the snapshot completed.
 * @property errorMessage Optional error detail when [succeeded] is `false`.
 */
data class SnapshotOutcome(
    val succeeded: Boolean,
    val playersSnapshotted: Int,
    val activeSessionsObserved: Int,
    val timestampEpochMs: Long,
    val errorMessage: String? = null,
)

/**
 * Coordinates periodic persistence snapshots of active player state and exposes snapshot health.
 */
interface StateSnapshotService {
    /**
     * Captures and persists a snapshot of all currently active characters.
     * Safe to invoke even when the backing database is unavailable.
     *
     * @return [SnapshotOutcome] describing the snapshot result.
     */
    fun takeSnapshot(): SnapshotOutcome

    /**
     * Returns the most recent [SnapshotOutcome], or `null` if no snapshot has run yet.
     */
    fun lastOutcome(): SnapshotOutcome?

    /** Starts the periodic background snapshot loop (idempotent). */
    fun start()

    /** Stops the periodic background snapshot loop cleanly (idempotent). */
    fun stop()
}

/**
 * Default [StateSnapshotService] that periodically persists active player runtime state
 * via [PlayerRepository] and records outcomes in [ServerMetricsRegistry].
 *
 * @param characterService Source of currently active player sessions.
 * @param playerRepository Persistence repository for player state updates.
 * @param metricsRegistry Observability registry recording snapshot counters and DB health.
 * @param realmConfig Realm configuration providing [RealmGameplayConfig.snapshotIntervalSeconds].
 * @param clock UTC epoch millisecond clock supplier (injectable for deterministic tests).
 */
class DefaultStateSnapshotService(
    private val characterService: CharacterService,
    private val playerRepository: PlayerRepository,
    private val metricsRegistry: ServerMetricsRegistry,
    private val realmConfig: RealmGameplayConfig,
    private val clock: () -> Long = System::currentTimeMillis,
) : StateSnapshotService {

    companion object {
        private const val MILLIS_PER_SECOND = 1_000L
        private const val CURRENCY_COPPER = "copper"
        private const val SETTING_LAST_ROOM_ID = "last_room_id"
        private const val SETTING_LAST_SNAPSHOT_MS = "last_snapshot_epoch_ms"
        private const val SETTING_TYPE_STRING = "string"
        private const val SETTING_TYPE_LONG = "long"
    }

    private val logger = LoggerFactory.getLogger(DefaultStateSnapshotService::class.java)
    private val lastOutcomeRef = AtomicReference<SnapshotOutcome?>(null)
    private var scope: CoroutineScope? = null
    private var snapshotJob: Job? = null

    override fun takeSnapshot(): SnapshotOutcome {
        val now = clock()
        val activePlayers = characterService.allCharacters()
        var persistedCount = 0

        return try {
            for (player in activePlayers) {
                val playerId = player.persistedPlayerId ?: continue
                val schema = player.realmSchema
                characterService.persistPlayerState(player)
                playerRepository.setCurrency(playerId, CURRENCY_COPPER, player.totalCopper, realmSchema = schema)
                playerRepository.upsertSetting(playerId, SETTING_LAST_ROOM_ID, player.roomId, SETTING_TYPE_STRING, realmSchema = schema)
                playerRepository.upsertSetting(playerId, SETTING_LAST_SNAPSHOT_MS, now.toString(), SETTING_TYPE_LONG, realmSchema = schema)
                persistedCount += 1
            }

            metricsRegistry.recordSnapshotSaved(now)
            val outcome = SnapshotOutcome(
                succeeded = true,
                playersSnapshotted = persistedCount,
                activeSessionsObserved = activePlayers.size,
                timestampEpochMs = now,
            )
            lastOutcomeRef.set(outcome)
            logger.info(
                "State snapshot succeeded: playersSnapshotted={} activeSessions={}",
                persistedCount,
                activePlayers.size,
            )
            outcome
        } catch (ex: Exception) {
            metricsRegistry.recordSnapshotFailed(now)
            metricsRegistry.setDatabaseHealthy(false)
            val outcome = SnapshotOutcome(
                succeeded = false,
                playersSnapshotted = persistedCount,
                activeSessionsObserved = activePlayers.size,
                timestampEpochMs = now,
                errorMessage = ex.message ?: ex::class.simpleName,
            )
            lastOutcomeRef.set(outcome)
            logger.warn(
                "State snapshot failed safely (DB may be unavailable): playersSnapshotted={} error={}",
                persistedCount,
                outcome.errorMessage,
            )
            outcome
        }
    }

    override fun lastOutcome(): SnapshotOutcome? = lastOutcomeRef.get()

    override fun start() {
        if (snapshotJob?.isActive == true) return
        val intervalMs = realmConfig.snapshotIntervalSeconds * MILLIS_PER_SECOND
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        snapshotJob = newScope.launch {
            logger.info("StateSnapshotService started (interval={}s).", realmConfig.snapshotIntervalSeconds)
            while (isActive) {
                delay(intervalMs)
                takeSnapshot()
            }
        }
    }

    override fun stop() {
        snapshotJob?.cancel()
        scope?.cancel()
        snapshotJob = null
        scope = null
        logger.info("StateSnapshotService stopped.")
    }
}
