package com.mudreimagined.features.realm

import com.mudreimagined.shared.database.DataSourceProvider
import java.sql.Connection

/**
 * Specification for an expected legacy `import.*` staging table and its required columns (F-041.1).
 *
 * @property tableName Lowercase table name inside the `import` schema.
 * @property required If true, a missing table is a blocking [ImportValidationSeverity.ERROR]; otherwise a [ImportValidationSeverity.WARNING].
 * @property requiredColumns Column names expected to be present on the table.
 */
data class ImportTableExpectation(
    val tableName: String,
    val required: Boolean,
    val requiredColumns: List<String>,
)

/**
 * Result of checking a legacy `import.*` table for null, negative, blank, or duplicate primary keys.
 *
 * @property tableName Legacy `import.*` table inspected.
 * @property columnName Key column (or composite key description) inspected.
 * @property malformedCount Number of invalid or duplicate key rows detected.
 * @property reason Human-readable explanation of the key defect.
 */
data class ImportMalformedKeyCheck(
    val tableName: String,
    val columnName: String,
    val malformedCount: Int,
    val reason: String,
)

/**
 * Result of checking a legacy `import.*` table for foreign references pointing to nonexistent targets.
 *
 * @property sourceTable Legacy `import.*` table holding the foreign reference.
 * @property referenceName Logical relationship name (e.g., `room_exits -> rooms`).
 * @property orphanedCount Number of orphaned reference rows detected.
 */
data class ImportOrphanedReferenceCheck(
    val sourceTable: String,
    val referenceName: String,
    val orphanedCount: Int,
)

/**
 * Raw structural and data-integrity snapshot collected from the `import` schema by [ImportSchemaInspector].
 *
 * @property existingTablesAndColumns Map of lowercase table name to its set of lowercase column names.
 * @property malformedKeys Detected null, negative, blank, or duplicate key anomalies.
 * @property orphanedReferences Detected orphaned foreign reference counts across legacy tables.
 */
data class ImportSchemaSnapshot(
    val existingTablesAndColumns: Map<String, Set<String>>,
    val malformedKeys: List<ImportMalformedKeyCheck> = emptyList(),
    val orphanedReferences: List<ImportOrphanedReferenceCheck> = emptyList(),
)

/**
 * Data-access abstraction that inspects PostgreSQL `import.*` metadata and key/reference integrity.
 * Decouples [DefaultImportSchemaValidator] from JDBC so validation rules can be unit tested with fakes.
 */
interface ImportSchemaInspector {
    /**
     * Collects existing tables, columns, malformed key counts, and orphaned reference counts
     * for the given [expectedTables].
     */
    fun inspectImportSchema(expectedTables: List<ImportTableExpectation>): ImportSchemaSnapshot
}

/**
 * Domain validator contract for pre-flight `import.*` staging schema validation (F-041.1).
 */
interface ImportSchemaValidator {
    /**
     * Validates the `import.*` schema and returns a structured [ImportValidationReport] separating
     * blocking [ImportValidationSeverity.ERROR]s from non-blocking [ImportValidationSeverity.WARNING]s.
     */
    fun validate(): ImportValidationReport
}

/**
 * Default implementation of [ImportSchemaValidator] that evaluates an [ImportSchemaSnapshot]
 * against the canonical MajorMUD `import.*` table and column contract (F-041.1).
 */
class DefaultImportSchemaValidator(
    private val inspector: ImportSchemaInspector,
) : ImportSchemaValidator {

    companion object {
        const val IMPORT_SCHEMA_NAME = "import"
        const val CROSS_MAP_EXIT_TYPE_ID = 8
        private const val ZERO_COUNT = 0

        /**
         * Canonical set of legacy `import.*` tables and minimum required columns needed by
         * `Database/scripts/import_to_content.sql`.
         */
        val EXPECTED_TABLES: List<ImportTableExpectation> = listOf(
            ImportTableExpectation(
                tableName = "messages",
                required = true,
                requiredColumns = listOf("number", "line 1", "line 2", "line 3"),
            ),
            ImportTableExpectation(
                tableName = "spells",
                required = true,
                requiredColumns = listOf(
                    "number", "name", "short name", "level", "mana",
                    "cast msg a", "cast msg b", "magery a", "magery b",
                ),
            ),
            ImportTableExpectation(
                tableName = "classes",
                required = true,
                requiredColumns = listOf("number", "name", "min hp", "max hp", "exp %"),
            ),
            ImportTableExpectation(
                tableName = "races",
                required = true,
                requiredColumns = listOf(
                    "number", "name", "hp bonus", "cp", "exp %",
                    "min int", "max int", "min str", "max str",
                ),
            ),
            ImportTableExpectation(
                tableName = "items",
                required = true,
                requiredColumns = listOf(
                    "number", "name", "weight", "type", "uses", "cost",
                    "hit msg", "miss msg", "read msg", "distruct msg",
                ),
            ),
            ImportTableExpectation(
                tableName = "monsters",
                required = true,
                requiredColumns = listOf(
                    "number", "name", "hit points", "experience",
                    "move msg", "death msg", "item number 0",
                ),
            ),
            ImportTableExpectation(
                tableName = "rooms",
                required = true,
                requiredColumns = listOf(
                    "map number", "room number", "name", "shop number", "perm npc",
                    "exit 0", "type 0", "para1 0", "placed item 0",
                ),
            ),
            ImportTableExpectation(
                tableName = "shops",
                required = true,
                requiredColumns = listOf("number", "name", "type", "item 0", "max 0", "normal 0"),
            ),
            ImportTableExpectation(
                tableName = "textblocks",
                required = false,
                requiredColumns = listOf("number", "part #", "link to", "data"),
            ),
            ImportTableExpectation(
                tableName = "actions",
                required = false,
                requiredColumns = listOf("action", "single to user", "single to room"),
            ),
        )
    }

    /**
     * Runs all structural, key-integrity, and foreign-reference validation rules against the
     * `import.*` schema snapshot and returns a structured [ImportValidationReport].
     */
    override fun validate(): ImportValidationReport {
        val snapshot = inspector.inspectImportSchema(EXPECTED_TABLES)
        val issues = mutableListOf<ImportValidationIssue>()

        // 1. Validate required & optional table existence and required column presence
        for (expectation in EXPECTED_TABLES) {
            val presentColumns = snapshot.existingTablesAndColumns[expectation.tableName.lowercase()]
            if (presentColumns == null) {
                val severity = if (expectation.required) {
                    ImportValidationSeverity.ERROR
                } else {
                    ImportValidationSeverity.WARNING
                }
                issues.add(
                    ImportValidationIssue(
                        severity = severity,
                        category = ImportValidationCategory.MISSING_TABLE,
                        tableName = expectation.tableName,
                        message = if (expectation.required) {
                            "Required staging table import.${expectation.tableName} does not exist"
                        } else {
                            "Optional staging table import.${expectation.tableName} does not exist and will be skipped"
                        },
                    ),
                )
                continue
            }

            for (expectedCol in expectation.requiredColumns) {
                if (expectedCol.lowercase() !in presentColumns) {
                    issues.add(
                        ImportValidationIssue(
                            severity = ImportValidationSeverity.ERROR,
                            category = ImportValidationCategory.MISSING_COLUMN,
                            tableName = expectation.tableName,
                            columnName = expectedCol,
                            message = "Required column \"$expectedCol\" is missing from import.${expectation.tableName}",
                        ),
                    )
                }
            }
        }

        // 2. Report null, negative, blank, or duplicate primary keys as blocking errors
        for (keyCheck in snapshot.malformedKeys) {
            if (keyCheck.malformedCount > ZERO_COUNT) {
                issues.add(
                    ImportValidationIssue(
                        severity = ImportValidationSeverity.ERROR,
                        category = ImportValidationCategory.MALFORMED_KEY,
                        tableName = keyCheck.tableName,
                        columnName = keyCheck.columnName,
                        affectedCount = keyCheck.malformedCount,
                        message = "import.${keyCheck.tableName} has ${keyCheck.malformedCount} malformed key row(s) on ${keyCheck.columnName}: ${keyCheck.reason}",
                    ),
                )
            }
        }

        // 3. Report orphaned foreign references as structured warnings (pipeline safely filters them)
        for (refCheck in snapshot.orphanedReferences) {
            if (refCheck.orphanedCount > ZERO_COUNT) {
                issues.add(
                    ImportValidationIssue(
                        severity = ImportValidationSeverity.WARNING,
                        category = ImportValidationCategory.ORPHANED_REFERENCE,
                        tableName = refCheck.sourceTable,
                        affectedCount = refCheck.orphanedCount,
                        message = "Detected ${refCheck.orphanedCount} orphaned foreign reference(s) in ${refCheck.referenceName}",
                    ),
                )
            }
        }

        return ImportValidationReport(
            checkedTables = EXPECTED_TABLES.size,
            issues = issues,
        )
    }
}

/**
 * PostgreSQL implementation of [ImportSchemaInspector] that reads `information_schema.columns`
 * and executes read-only integrity checks against existing `import.*` staging tables.
 */
class PostgresImportSchemaInspector(
    private val dataSourceProvider: DataSourceProvider,
) : ImportSchemaInspector {

    companion object {
        private const val NUMERIC_KEY_TABLES_COLUMN = "number"
        private const val ZERO_COUNT = 0
        private val SINGLE_NUMBER_KEY_TABLES = listOf(
            "messages",
            "spells",
            "classes",
            "races",
            "items",
            "monsters",
            "shops",
        )
    }

    /**
     * Queries PostgreSQL for existing `import.*` tables/columns, malformed keys, and orphaned
     * foreign references across all present legacy staging tables.
     */
    override fun inspectImportSchema(expectedTables: List<ImportTableExpectation>): ImportSchemaSnapshot {
        dataSourceProvider.getConnection().use { conn ->
            val tablesAndColumns = loadExistingTablesAndColumns(conn)
            val malformedKeys = inspectMalformedKeys(conn, tablesAndColumns)
            val orphanedReferences = inspectOrphanedReferences(conn, tablesAndColumns)
            return ImportSchemaSnapshot(
                existingTablesAndColumns = tablesAndColumns,
                malformedKeys = malformedKeys,
                orphanedReferences = orphanedReferences,
            )
        }
    }

    private fun loadExistingTablesAndColumns(conn: Connection): Map<String, Set<String>> {
        val result = mutableMapOf<String, MutableSet<String>>()
        conn.prepareStatement(
            """
            SELECT table_name, column_name
            FROM information_schema.columns
            WHERE table_schema = ?
            """.trimIndent(),
        ).use { stmt ->
            stmt.setString(1, DefaultImportSchemaValidator.IMPORT_SCHEMA_NAME)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    val tableName = rs.getString("table_name").lowercase()
                    val columnName = rs.getString("column_name").lowercase()
                    result.getOrPut(tableName) { mutableSetOf() }.add(columnName)
                }
            }
        }
        return result
    }

    private fun inspectMalformedKeys(
        conn: Connection,
        tablesAndColumns: Map<String, Set<String>>,
    ): List<ImportMalformedKeyCheck> {
        val checks = mutableListOf<ImportMalformedKeyCheck>()

        for (table in SINGLE_NUMBER_KEY_TABLES) {
            val cols = tablesAndColumns[table] ?: continue
            if (NUMERIC_KEY_TABLES_COLUMN !in cols) continue

            val nullOrNeg = queryCount(
                conn,
                "SELECT count(*) FROM import.$table WHERE number IS NULL OR number < 0",
            )
            if (nullOrNeg > ZERO_COUNT) {
                checks.add(
                    ImportMalformedKeyCheck(
                        tableName = table,
                        columnName = NUMERIC_KEY_TABLES_COLUMN,
                        malformedCount = nullOrNeg,
                        reason = "null or negative primary key number",
                    ),
                )
            }

            val duplicates = queryCount(
                conn,
                "SELECT count(*) FROM (SELECT number FROM import.$table WHERE number IS NOT NULL GROUP BY number HAVING count(*) > 1) d",
            )
            if (duplicates > ZERO_COUNT) {
                checks.add(
                    ImportMalformedKeyCheck(
                        tableName = table,
                        columnName = NUMERIC_KEY_TABLES_COLUMN,
                        malformedCount = duplicates,
                        reason = "duplicate primary key number",
                    ),
                )
            }
        }

        val roomCols = tablesAndColumns["rooms"]
        if (roomCols != null && "map number" in roomCols && "room number" in roomCols) {
            val invalidRooms = queryCount(
                conn,
                """
                SELECT count(*) FROM import.rooms
                WHERE "map number" IS NULL OR "room number" IS NULL OR "map number" < 0 OR "room number" < 0
                """.trimIndent(),
            )
            if (invalidRooms > ZERO_COUNT) {
                checks.add(
                    ImportMalformedKeyCheck(
                        tableName = "rooms",
                        columnName = "map number, room number",
                        malformedCount = invalidRooms,
                        reason = "null or negative room coordinates",
                    ),
                )
            }

            val duplicateRooms = queryCount(
                conn,
                """
                SELECT count(*) FROM (
                    SELECT "map number", "room number"
                    FROM import.rooms
                    WHERE "map number" IS NOT NULL AND "room number" IS NOT NULL
                    GROUP BY "map number", "room number"
                    HAVING count(*) > 1
                ) d
                """.trimIndent(),
            )
            if (duplicateRooms > ZERO_COUNT) {
                checks.add(
                    ImportMalformedKeyCheck(
                        tableName = "rooms",
                        columnName = "map number, room number",
                        malformedCount = duplicateRooms,
                        reason = "duplicate (map number, room number) key",
                    ),
                )
            }
        }

        val textBlockCols = tablesAndColumns["textblocks"]
        if (textBlockCols != null && "number" in textBlockCols && "part #" in textBlockCols) {
            val invalidTextBlocks = queryCount(
                conn,
                """SELECT count(*) FROM import.textblocks WHERE number IS NULL OR "part #" IS NULL""",
            )
            if (invalidTextBlocks > ZERO_COUNT) {
                checks.add(
                    ImportMalformedKeyCheck(
                        tableName = "textblocks",
                        columnName = "number, part #",
                        malformedCount = invalidTextBlocks,
                        reason = "null composite key component",
                    ),
                )
            }
        }

        val actionCols = tablesAndColumns["actions"]
        if (actionCols != null && "action" in actionCols) {
            val blankActions = queryCount(
                conn,
                "SELECT count(*) FROM import.actions WHERE action IS NULL OR trim(action) = ''",
            )
            if (blankActions > ZERO_COUNT) {
                checks.add(
                    ImportMalformedKeyCheck(
                        tableName = "actions",
                        columnName = "action",
                        malformedCount = blankActions,
                        reason = "null or blank action verb",
                    ),
                )
            }
        }

        return checks
    }

    private fun inspectOrphanedReferences(
        conn: Connection,
        tablesAndColumns: Map<String, Set<String>>,
    ): List<ImportOrphanedReferenceCheck> {
        val checks = mutableListOf<ImportOrphanedReferenceCheck>()

        val roomCols = tablesAndColumns["rooms"]
        val itemCols = tablesAndColumns["items"]
        val shopCols = tablesAndColumns["shops"]
        val monsterCols = tablesAndColumns["monsters"]

        // 1. Orphaned room exits pointing to nonexistent (map number, room number)
        if (roomCols != null && hasColumns(roomCols, "map number", "room number", "exit 0", "type 0", "para1 0")) {
            val orphanedExits = queryCount(
                conn,
                """
                SELECT count(*)
                FROM import.rooms r
                CROSS JOIN LATERAL (
                    VALUES
                        (r."exit 0", r."type 0", r."para1 0"),
                        (r."exit 1", r."type 1", r."para1 1"),
                        (r."exit 2", r."type 2", r."para1 2"),
                        (r."exit 3", r."type 3", r."para1 3"),
                        (r."exit 4", r."type 4", r."para1 4"),
                        (r."exit 5", r."type 5", r."para1 5"),
                        (r."exit 6", r."type 6", r."para1 6"),
                        (r."exit 7", r."type 7", r."para1 7"),
                        (r."exit 8", r."type 8", r."para1 8"),
                        (r."exit 9", r."type 9", r."para1 9")
                ) AS v(dest_room, exit_type, para1)
                WHERE v.dest_room > 0
                  AND NOT EXISTS (
                      SELECT 1 FROM import.rooms tr
                      WHERE tr."map number" = CASE WHEN v.exit_type = ${DefaultImportSchemaValidator.CROSS_MAP_EXIT_TYPE_ID} THEN v.para1 ELSE r."map number" END
                        AND tr."room number" = v.dest_room
                  )
                """.trimIndent(),
            )
            if (orphanedExits > ZERO_COUNT) {
                checks.add(
                    ImportOrphanedReferenceCheck(
                        sourceTable = "rooms",
                        referenceName = "room_exits -> rooms",
                        orphanedCount = orphanedExits,
                    ),
                )
            }
        }

        // 2. Orphaned shop items pointing to nonexistent items
        if (shopCols != null && itemCols != null && hasColumns(shopCols, "item 0") && "number" in itemCols) {
            val orphanedShopItems = queryCount(
                conn,
                """
                SELECT count(*)
                FROM import.shops s
                CROSS JOIN LATERAL (
                    VALUES
                        (s."item 0"),  (s."item 1"),  (s."item 2"),  (s."item 3"),  (s."item 4"),
                        (s."item 5"),  (s."item 6"),  (s."item 7"),  (s."item 8"),  (s."item 9"),
                        (s."item 10"), (s."item 11"), (s."item 12"), (s."item 13"), (s."item 14"),
                        (s."item 15"), (s."item 16"), (s."item 17"), (s."item 18"), (s."item 19")
                ) AS v(item_id)
                WHERE v.item_id > 0
                  AND NOT EXISTS (SELECT 1 FROM import.items i WHERE i.number = v.item_id)
                """.trimIndent(),
            )
            if (orphanedShopItems > ZERO_COUNT) {
                checks.add(
                    ImportOrphanedReferenceCheck(
                        sourceTable = "shops",
                        referenceName = "shop_items -> items",
                        orphanedCount = orphanedShopItems,
                    ),
                )
            }
        }

        // 3. Orphaned room shop numbers pointing to nonexistent shops
        if (roomCols != null && shopCols != null && "shop number" in roomCols && "number" in shopCols) {
            val orphanedRoomShops = queryCount(
                conn,
                """
                SELECT count(*)
                FROM import.rooms r
                WHERE r."shop number" > 0
                  AND NOT EXISTS (SELECT 1 FROM import.shops s WHERE s.number = r."shop number")
                """.trimIndent(),
            )
            if (orphanedRoomShops > ZERO_COUNT) {
                checks.add(
                    ImportOrphanedReferenceCheck(
                        sourceTable = "rooms",
                        referenceName = "rooms.shop_number -> shops",
                        orphanedCount = orphanedRoomShops,
                    ),
                )
            }
        }

        // 4. Orphaned monster loot items pointing to nonexistent items
        if (monsterCols != null && itemCols != null && "item number 0" in monsterCols && "number" in itemCols) {
            val orphanedLoot = queryCount(
                conn,
                """
                SELECT count(*)
                FROM import.monsters m
                CROSS JOIN LATERAL (
                    VALUES
                        (m."item number 0"), (m."item number 1"), (m."item number 2"), (m."item number 3"), (m."item number 4"),
                        (m."item number 5"), (m."item number 6"), (m."item number 7"), (m."item number 8"), (m."item number 9")
                ) AS v(item_id)
                WHERE v.item_id > 0
                  AND NOT EXISTS (SELECT 1 FROM import.items i WHERE i.number = v.item_id)
                """.trimIndent(),
            )
            if (orphanedLoot > ZERO_COUNT) {
                checks.add(
                    ImportOrphanedReferenceCheck(
                        sourceTable = "monsters",
                        referenceName = "monster_loot_items -> items",
                        orphanedCount = orphanedLoot,
                    ),
                )
            }
        }

        // 5. Orphaned room placed items pointing to nonexistent items
        if (roomCols != null && itemCols != null && "placed item 0" in roomCols && "number" in itemCols) {
            val orphanedPlacedItems = queryCount(
                conn,
                """
                SELECT count(*)
                FROM import.rooms r
                CROSS JOIN LATERAL (
                    VALUES
                        (r."placed item 0"), (r."placed item 1"), (r."placed item 2"), (r."placed item 3"), (r."placed item 4"),
                        (r."placed item 5"), (r."placed item 6"), (r."placed item 7"), (r."placed item 8"), (r."placed item 9")
                ) AS v(item_id)
                WHERE v.item_id > 0
                  AND NOT EXISTS (SELECT 1 FROM import.items i WHERE i.number = v.item_id)
                """.trimIndent(),
            )
            if (orphanedPlacedItems > ZERO_COUNT) {
                checks.add(
                    ImportOrphanedReferenceCheck(
                        sourceTable = "rooms",
                        referenceName = "room_placed_items -> items",
                        orphanedCount = orphanedPlacedItems,
                    ),
                )
            }
        }

        return checks
    }

    private fun hasColumns(present: Set<String>, vararg required: String): Boolean =
        required.all { it.lowercase() in present }

    private fun queryCount(conn: Connection, sql: String): Int {
        conn.createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                return if (rs.next()) rs.getInt(1) else ZERO_COUNT
            }
        }
    }
}
