package com.mudreimagined.features.system.health

import com.mudreimagined.features.system.observability.DefaultServerMetricsRegistry
import com.mudreimagined.features.system.observability.ServerMetricsRegistry
import com.mudreimagined.features.system.observability.ServerMetricsSnapshot
import com.mudreimagined.features.system.observability.StateSnapshotService
import com.mudreimagined.protocol.PongPayload
import com.mudreimagined.protocol.pongPayload
import com.mudreimagined.shared.config.DatabaseConfig
import com.mudreimagined.shared.config.RealmGameplayConfig
import com.mudreimagined.shared.config.ServerConfig
import com.mudreimagined.shared.database.DataSourceProvider

/**
 * Abstraction for checking PostgreSQL connectivity so health checks stay testable without a live DB.
 */
fun interface DatabaseHealthChecker {
    /**
     * Checks whether the backing database is currently reachable and accepting queries.
     *
     * @return `true` when healthy, `false` otherwise.
     */
    fun isHealthy(): Boolean
}

/**
 * JDBC implementation of [DatabaseHealthChecker] using [DataSourceProvider].
 *
 * @param dataSourceProvider Provider for pooled PostgreSQL connections.
 * @param validationTimeoutSeconds JDBC `Connection.isValid` timeout in seconds.
 */
class JdbcDatabaseHealthChecker(
    private val dataSourceProvider: DataSourceProvider,
    private val validationTimeoutSeconds: Int = DEFAULT_VALIDATION_TIMEOUT_SECONDS,
) : DatabaseHealthChecker {

    companion object {
        const val DEFAULT_VALIDATION_TIMEOUT_SECONDS = 2
    }

    override fun isHealthy(): Boolean {
        return runCatching {
            dataSourceProvider.getConnection().use { conn ->
                conn.isValid(validationTimeoutSeconds)
            }
        }.getOrDefault(false)
    }
}

/**
 * Rich server health payload returned by `/health`.
 *
 * @property status Overall health label (`"ok"` or `"degraded"`).
 * @property serverTimeEpochMs Current server UTC epoch milliseconds.
 * @property uptimeSeconds Whole seconds elapsed since server start.
 * @property databaseHealthy Whether PostgreSQL connectivity check succeeded.
 * @property activeSessions Current number of connected WebSocket sessions.
 * @property lastTickDurationMs Duration of the most recent world tick in milliseconds.
 * @property totalSnapshotsSaved Total completed player state snapshots.
 * @property lastSnapshotEpochMs UTC epoch milliseconds of the last snapshot attempt, or `null`.
 * @property lastSnapshotSucceeded Whether the most recent snapshot attempt succeeded.
 * @property realmMode Human-readable realm gameplay mode (`"PvP"` or `"PvE"`).
 * @property pvpEnabled Boolean PvP flag from [RealmGameplayConfig].
 */
data class HealthStatus(
    val status: String,
    val serverTimeEpochMs: Long,
    val uptimeSeconds: Long,
    val databaseHealthy: Boolean,
    val activeSessions: Int,
    val lastTickDurationMs: Long,
    val totalSnapshotsSaved: Long,
    val lastSnapshotEpochMs: Long?,
    val lastSnapshotSucceeded: Boolean,
    val realmMode: String,
    val pvpEnabled: Boolean,
)

/**
 * Service providing health status, runtime metrics, and WebSocket ping/pong responses.
 */
interface HealthService {
    /** Computes current rich server health status including live DB connectivity check. */
    fun getStatus(): HealthStatus

    /** Returns the current [ServerMetricsSnapshot] for the `/metrics` endpoint. */
    fun getMetrics(): ServerMetricsSnapshot

    /** Builds a Protobuf [PongPayload] echoing [clientTimeEpochMs] with current server time. */
    fun createPong(clientTimeEpochMs: Long): PongPayload
}

/**
 * Default [HealthService] aggregating metrics, snapshot status, DB health, and realm configuration.
 *
 * @param metricsRegistry Thread-safe server metrics registry.
 * @param stateSnapshotService Optional snapshot coordinator for latest snapshot outcome.
 * @param serverConfig Active server and realm configuration.
 * @param databaseHealthChecker Connectivity check for PostgreSQL.
 * @param clock UTC epoch millisecond clock supplier.
 */
class DefaultHealthService(
    private val metricsRegistry: ServerMetricsRegistry = DefaultServerMetricsRegistry(),
    private val stateSnapshotService: StateSnapshotService? = null,
    private val serverConfig: ServerConfig = ServerConfig(
        host = ServerConfig.DEFAULT_SERVER_HOST,
        port = ServerConfig.DEFAULT_SERVER_PORT,
        database = DatabaseConfig(
            host = DatabaseConfig.DEFAULT_HOST,
            port = DatabaseConfig.DEFAULT_PORT,
            database = DatabaseConfig.DEFAULT_DATABASE,
            username = DatabaseConfig.DEFAULT_USERNAME,
            password = DatabaseConfig.DEFAULT_PASSWORD,
        ),
        realm = RealmGameplayConfig(),
    ),
    private val databaseHealthChecker: DatabaseHealthChecker = DatabaseHealthChecker { true },
    private val clock: () -> Long = System::currentTimeMillis,
) : HealthService {

    companion object {
        const val STATUS_OK = "ok"
        const val STATUS_DEGRADED = "degraded"
    }

    override fun getStatus(): HealthStatus {
        val dbHealthy = databaseHealthChecker.isHealthy()
        metricsRegistry.setDatabaseHealthy(dbHealthy)

        val metrics = metricsRegistry.snapshot()
        val lastOutcome = stateSnapshotService?.lastOutcome()
        val lastSnapEpoch = lastOutcome?.timestampEpochMs ?: metrics.lastSnapshotEpochMs
        val lastSnapOk = lastOutcome?.succeeded ?: metrics.lastSnapshotSucceeded

        return HealthStatus(
            status = if (dbHealthy) STATUS_OK else STATUS_DEGRADED,
            serverTimeEpochMs = clock(),
            uptimeSeconds = metrics.uptimeSeconds,
            databaseHealthy = dbHealthy,
            activeSessions = metrics.activeWebSocketSessions,
            lastTickDurationMs = metrics.lastTickDurationMs,
            totalSnapshotsSaved = metrics.totalSnapshotsSaved,
            lastSnapshotEpochMs = lastSnapEpoch,
            lastSnapshotSucceeded = lastSnapOk,
            realmMode = serverConfig.realm.realmModeLabel,
            pvpEnabled = serverConfig.realm.pvpEnabled,
        )
    }

    override fun getMetrics(): ServerMetricsSnapshot = metricsRegistry.snapshot()

    override fun createPong(clientTimeEpochMs: Long): PongPayload {
        return pongPayload {
            this.clientTimeEpochMs = clientTimeEpochMs
            serverTimeEpochMs = clock()
        }
    }
}
