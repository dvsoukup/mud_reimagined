package com.mudreimagined.shared.database

import com.mudreimagined.shared.config.DatabaseConfig
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Statement
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaMigrationRunnerTest {

    @Test
    fun `discoverMigrationFiles sorts numerically and ignores non-migration files`() {
        val tempDir = Files.createTempDirectory("mud_migrations_test")
        try {
            Files.writeString(tempDir.resolve("V010__tenth_migration.sql"), "SELECT 10;")
            Files.writeString(tempDir.resolve("V002__second_migration.sql"), "SELECT 2;")
            Files.writeString(tempDir.resolve("V001__first_migration.sql"), "SELECT 1;")
            Files.writeString(tempDir.resolve("README.md"), "not a migration")

            val discovered = PostgresSchemaMigrationRunner.discoverMigrationFiles(tempDir)
            assertEquals(listOf("V001", "V002", "V010"), discovered.map { it.version })
            assertEquals("second migration", discovered[1].description)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `stripOuterTransactionStatements removes top-level BEGIN and COMMIT`() {
        val raw = """
            -- header
            BEGIN;
            CREATE TABLE example (id int);
            COMMIT;
        """.trimIndent()
        val stripped = PostgresSchemaMigrationRunner.stripOuterTransactionStatements(raw)
        assertFalse(stripped.contains("BEGIN;"))
        assertFalse(stripped.contains("COMMIT;"))
        assertTrue(stripped.contains("CREATE TABLE example (id int);"))
    }

    @Test
    fun `runPendingMigrations skips applied versions and executes pending migrations in order`() {
        val tempDir = Files.createTempDirectory("mud_migrations_exec")
        try {
            Files.writeString(tempDir.resolve("V001__init.sql"), "BEGIN;\nCREATE TABLE t1 (id int);\nCOMMIT;")
            Files.writeString(tempDir.resolve("V002__add_col.sql"), "BEGIN;\nALTER TABLE t1 ADD COLUMN name text;\nCOMMIT;")
            Files.writeString(tempDir.resolve("V003__add_idx.sql"), "CREATE INDEX ix_t1 ON t1(name);")

            val executedSql = mutableListOf<String>()
            val recordedVersions = mutableListOf<String>()
            val alreadyApplied = listOf("V001")

            val fakeProvider = fakeDataSourceProvider(
                appliedVersions = alreadyApplied,
                executedSql = executedSql,
                recordedVersions = recordedVersions,
            )

            val runner = PostgresSchemaMigrationRunner(fakeProvider, tempDir)
            val report = runner.runPendingMigrations()

            assertEquals(1, report.alreadyAppliedCount)
            assertEquals(listOf("V002", "V003"), report.newlyApplied)
            assertEquals(listOf("V002", "V003"), recordedVersions)
            assertTrue(executedSql.any { it.contains("ALTER TABLE t1 ADD COLUMN name text;") })
            assertTrue(executedSql.any { it.contains("CREATE INDEX ix_t1 ON t1(name);") })
            assertFalse(executedSql.any { it.contains("CREATE TABLE t1") })
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `live local database reports all V001-V012 migrations already applied`() {
        val dbConfig = DatabaseConfig(
            host = System.getenv("DB_HOST") ?: DatabaseConfig.DEFAULT_HOST,
            port = System.getenv("DB_PORT")?.toIntOrNull() ?: DatabaseConfig.DEFAULT_PORT,
            database = System.getenv("DB_NAME") ?: DatabaseConfig.DEFAULT_DATABASE,
            username = System.getenv("DB_USER") ?: DatabaseConfig.DEFAULT_USERNAME,
            password = System.getenv("DB_PASSWORD") ?: DatabaseConfig.DEFAULT_PASSWORD,
        )
        val provider = HikariDataSourceProvider(dbConfig)
        try {
            val runner = PostgresSchemaMigrationRunner(provider)
            val report = runner.runPendingMigrations()
            assertTrue(report.alreadyAppliedCount >= 12)
            assertTrue(report.newlyApplied.isEmpty())
        } finally {
            provider.close()
        }
    }

    private fun fakeDataSourceProvider(
        appliedVersions: List<String>,
        executedSql: MutableList<String>,
        recordedVersions: MutableList<String>,
    ): DataSourceProvider {
        val stmt = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Statement::class.java),
        ) { _, method, args ->
            when (method.name) {
                "execute" -> {
                    val sql = args?.firstOrNull() as? String
                    if (sql != null && !sql.contains("CREATE TABLE IF NOT EXISTS public.schema_migrations")) {
                        executedSql.add(sql)
                    }
                    true
                }
                "close" -> Unit
                else -> null
            }
        } as Statement

        val conn = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Connection::class.java),
        ) { _, method, args ->
            when (method.name) {
                "createStatement" -> stmt
                "prepareStatement" -> {
                    val sql = args?.firstOrNull() as? String ?: ""
                    var param1 = ""
                    var rsIndex = -1
                    val rs = Proxy.newProxyInstance(
                        javaClass.classLoader,
                        arrayOf(ResultSet::class.java),
                    ) { _, rsMethod, _ ->
                        when (rsMethod.name) {
                            "next" -> {
                                rsIndex += 1
                                rsIndex < appliedVersions.size
                            }
                            "getString" -> appliedVersions[rsIndex]
                            "close" -> Unit
                            else -> null
                        }
                    } as ResultSet

                    Proxy.newProxyInstance(
                        javaClass.classLoader,
                        arrayOf(PreparedStatement::class.java),
                    ) { _, psMethod, psArgs ->
                        when (psMethod.name) {
                            "setString" -> {
                                if ((psArgs?.get(0) as? Int) == 1) {
                                    param1 = psArgs[1] as? String ?: ""
                                }
                                Unit
                            }
                            "executeQuery" -> rs
                            "executeUpdate" -> {
                                if (sql.contains("INSERT INTO public.schema_migrations")) {
                                    recordedVersions.add(param1)
                                }
                                1
                            }
                            "close" -> Unit
                            else -> null
                        }
                    } as PreparedStatement
                }
                "getAutoCommit" -> true
                "setAutoCommit", "commit", "rollback", "close" -> Unit
                else -> null
            }
        } as Connection

        return object : DataSourceProvider {
            override val dataSource: DataSource
                get() = error("Not used")

            override fun getConnection(): Connection = conn
            override fun close() = Unit
        }
    }
}
