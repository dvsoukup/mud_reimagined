package com.mudreimagined.shared.database

import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection

/**
 * Represents a versioned SQL migration script discovered under `Database/migrations/`.
 *
 * @property version Canonical version identifier (e.g. `V012`).
 * @property numericVersion Parsed integer version used for strict numeric ordering.
 * @property description Human-readable description derived from the filename.
 * @property fileName Original `.sql` filename.
 * @property sql Raw SQL contents of the migration file.
 */
data class MigrationFile(
    val version: String,
    val numericVersion: Int,
    val description: String,
    val fileName: String,
    val sql: String,
)

/**
 * Summary report produced by [SchemaMigrationRunner.runPendingMigrations].
 *
 * @property alreadyAppliedCount Number of migrations already recorded in `public.schema_migrations`.
 * @property newlyApplied Ordered list of migration versions applied during this run.
 * @property skippedReason Optional reason if migration execution was skipped (e.g. directory missing).
 */
data class MigrationRunReport(
    val alreadyAppliedCount: Int,
    val newlyApplied: List<String>,
    val skippedReason: String? = null,
)

/**
 * Contract for discovering and applying pending versioned SQL migrations on server startup.
 */
interface SchemaMigrationRunner {
    /**
     * Scans versioned `V###__*.sql` files, compares them against `public.schema_migrations`,
     * and transactionally applies any unapplied migrations in ascending numeric order.
     *
     * @return [MigrationRunReport] describing already-applied and newly-applied versions.
     */
    fun runPendingMigrations(): MigrationRunReport
}

/**
 * PostgreSQL-backed [SchemaMigrationRunner] that automatically discovers and applies pending
 * `Database/migrations/V###__*.sql` scripts before the Ktor server accepts traffic.
 *
 * @property dataSourceProvider Shared HikariCP database connection provider.
 * @property migrationsDir Relative or absolute directory containing versioned SQL migrations.
 */
class PostgresSchemaMigrationRunner(
    private val dataSourceProvider: DataSourceProvider,
    private val migrationsDir: Path = Path.of(DEFAULT_MIGRATIONS_DIR_ROOT, DEFAULT_MIGRATIONS_DIR_SUB),
) : SchemaMigrationRunner {

    private val logger = LoggerFactory.getLogger(PostgresSchemaMigrationRunner::class.java)

    override fun runPendingMigrations(): MigrationRunReport {
        val resolvedDir = resolveMigrationsDirectory()
        if (resolvedDir == null) {
            logger.warn("Migrations directory not found at '{}'; skipping startup migrations.", migrationsDir)
            return MigrationRunReport(
                alreadyAppliedCount = 0,
                newlyApplied = emptyList(),
                skippedReason = "Migrations directory not found",
            )
        }

        val discovered = discoverMigrationFiles(resolvedDir)
        if (discovered.isEmpty()) {
            return MigrationRunReport(alreadyAppliedCount = 0, newlyApplied = emptyList())
        }

        val newlyApplied = mutableListOf<String>()
        dataSourceProvider.getConnection().use { conn ->
            ensureMigrationsTable(conn)
            val appliedVersions = loadAppliedVersions(conn)

            val pending = discovered.filter { it.version !in appliedVersions }
            if (pending.isEmpty()) {
                logger.info(
                    "Database schema is up to date ({} migration(s) already applied).",
                    appliedVersions.size,
                )
                return MigrationRunReport(
                    alreadyAppliedCount = appliedVersions.size,
                    newlyApplied = emptyList(),
                )
            }

            logger.info("Applying {} pending database migration(s)...", pending.size)
            for (migration in pending) {
                applySingleMigration(conn, migration)
                newlyApplied.add(migration.version)
                logger.info("Applied migration {} ({})", migration.version, migration.fileName)
            }

            return MigrationRunReport(
                alreadyAppliedCount = appliedVersions.size,
                newlyApplied = newlyApplied,
            )
        }
    }

    private fun ensureMigrationsTable(conn: Connection) {
        conn.createStatement().use { stmt ->
            stmt.execute(
                """
                CREATE TABLE IF NOT EXISTS public.schema_migrations (
                    version text PRIMARY KEY,
                    description text NOT NULL,
                    applied_at timestamptz NOT NULL DEFAULT now()
                )
                """.trimIndent(),
            )
        }
    }

    private fun loadAppliedVersions(conn: Connection): Set<String> {
        val versions = linkedSetOf<String>()
        conn.prepareStatement("SELECT version FROM public.schema_migrations").use { stmt ->
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    versions.add(rs.getString("version").trim())
                }
            }
        }
        return versions
    }

    private fun applySingleMigration(conn: Connection, migration: MigrationFile) {
        val prevAutoCommit = conn.autoCommit
        conn.autoCommit = false
        try {
            val executableSql = stripOuterTransactionStatements(migration.sql)
            conn.createStatement().use { stmt ->
                stmt.execute(executableSql)
            }
            conn.prepareStatement(
                """
                INSERT INTO public.schema_migrations (version, description)
                VALUES (?, ?)
                ON CONFLICT (version) DO NOTHING
                """.trimIndent(),
            ).use { stmt ->
                stmt.setString(1, migration.version)
                stmt.setString(2, migration.description)
                stmt.executeUpdate()
            }
            conn.commit()
        } catch (ex: Exception) {
            runCatching { conn.rollback() }
            logger.error("Failed to apply migration {} ({}): {}", migration.version, migration.fileName, ex.message)
            throw IllegalStateException(
                "Database migration ${migration.version} (${migration.fileName}) failed: ${ex.message}",
                ex,
            )
        } finally {
            conn.autoCommit = prevAutoCommit
        }
    }

    private fun resolveMigrationsDirectory(): Path? {
        val candidates = listOf(
            migrationsDir,
            Path.of("..").resolve(migrationsDir),
        )
        return candidates.firstOrNull { Files.isDirectory(it) }
    }

    companion object {
        private const val DEFAULT_MIGRATIONS_DIR_ROOT = "Database"
        private const val DEFAULT_MIGRATIONS_DIR_SUB = "migrations"
        private val MIGRATION_FILENAME_REGEX = Regex("""^(V(\d+))__(.+)\.sql$""")
        private val OUTER_BEGIN_REGEX = Regex("""(?im)^\s*BEGIN\s*;\s*$""")
        private val OUTER_COMMIT_REGEX = Regex("""(?im)^\s*COMMIT\s*;\s*$""")

        /**
         * Discovers and numerically sorts all `V###__<description>.sql` files inside [directory].
         */
        fun discoverMigrationFiles(directory: Path): List<MigrationFile> {
            if (!Files.isDirectory(directory)) return emptyList()
            Files.list(directory).use { stream ->
                return stream
                    .filter { Files.isRegularFile(it) }
                    .map { path ->
                        val fileName = path.fileName.toString()
                        val match = MIGRATION_FILENAME_REGEX.matchEntire(fileName) ?: return@map null
                        val version = match.groupValues[1]
                        val numericVersion = match.groupValues[2].toIntOrNull() ?: return@map null
                        val description = match.groupValues[3].replace('_', ' ').trim()
                        MigrationFile(
                            version = version,
                            numericVersion = numericVersion,
                            description = description,
                            fileName = fileName,
                            sql = Files.readString(path),
                        )
                    }
                    .toList()
                    .filterNotNull()
                    .sortedBy { it.numericVersion }
            }
        }

        /**
         * Strips top-level `BEGIN;` / `COMMIT;` statements so the runner can control the JDBC
         * transaction boundary explicitly without nested-transaction warnings.
         */
        fun stripOuterTransactionStatements(rawSql: String): String = rawSql
            .replace(OUTER_BEGIN_REGEX, "")
            .replace(OUTER_COMMIT_REGEX, "")
            .trim()
    }
}
