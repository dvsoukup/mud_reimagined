package com.mudreimagined.features.realm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ImportSchemaValidatorTest {

    private class FakeImportSchemaInspector(
        private val snapshot: ImportSchemaSnapshot,
    ) : ImportSchemaInspector {
        override fun inspectImportSchema(expectedTables: List<ImportTableExpectation>): ImportSchemaSnapshot = snapshot
    }

    private fun completeTablesAndColumns(): Map<String, Set<String>> =
        DefaultImportSchemaValidator.EXPECTED_TABLES.associate { table ->
            table.tableName.lowercase() to table.requiredColumns.map { it.lowercase() }.toSet()
        }

    @Test
    fun `passes validation when all tables, columns, keys, and references are clean`() {
        val validator = DefaultImportSchemaValidator(
            FakeImportSchemaInspector(
                ImportSchemaSnapshot(existingTablesAndColumns = completeTablesAndColumns()),
            ),
        )

        val report = validator.validate()

        assertTrue(report.isValid)
        assertFalse(report.hasBlockingErrors)
        assertEquals(DefaultImportSchemaValidator.EXPECTED_TABLES.size, report.checkedTables)
        assertTrue(report.errors.isEmpty())
        assertTrue(report.warnings.isEmpty())
    }

    @Test
    fun `missing required table produces blocking error`() {
        val partial = completeTablesAndColumns().toMutableMap()
        partial.remove("rooms")

        val validator = DefaultImportSchemaValidator(
            FakeImportSchemaInspector(ImportSchemaSnapshot(existingTablesAndColumns = partial)),
        )

        val report = validator.validate()

        assertFalse(report.isValid)
        assertTrue(report.hasBlockingErrors)
        assertEquals(1, report.errors.size)
        val error = report.errors.single()
        assertEquals(ImportValidationCategory.MISSING_TABLE, error.category)
        assertEquals("rooms", error.tableName)
    }

    @Test
    fun `missing optional tables produce non-blocking warnings`() {
        val partial = completeTablesAndColumns().toMutableMap()
        partial.remove("textblocks")
        partial.remove("actions")

        val validator = DefaultImportSchemaValidator(
            FakeImportSchemaInspector(ImportSchemaSnapshot(existingTablesAndColumns = partial)),
        )

        val report = validator.validate()

        assertTrue(report.isValid)
        assertFalse(report.hasBlockingErrors)
        assertEquals(2, report.warnings.size)
        assertTrue(report.warnings.all { it.category == ImportValidationCategory.MISSING_TABLE })
    }

    @Test
    fun `missing required column produces blocking error`() {
        val tables = completeTablesAndColumns().toMutableMap()
        tables["items"] = tables["items"]!! - "hit msg"

        val validator = DefaultImportSchemaValidator(
            FakeImportSchemaInspector(ImportSchemaSnapshot(existingTablesAndColumns = tables)),
        )

        val report = validator.validate()

        assertFalse(report.isValid)
        assertEquals(1, report.errors.size)
        val error = report.errors.single()
        assertEquals(ImportValidationCategory.MISSING_COLUMN, error.category)
        assertEquals("items", error.tableName)
        assertEquals("hit msg", error.columnName)
    }

    @Test
    fun `null or duplicate keys produce blocking errors`() {
        val validator = DefaultImportSchemaValidator(
            FakeImportSchemaInspector(
                ImportSchemaSnapshot(
                    existingTablesAndColumns = completeTablesAndColumns(),
                    malformedKeys = listOf(
                        ImportMalformedKeyCheck("items", "number", 2, "null or negative primary key number"),
                        ImportMalformedKeyCheck("rooms", "map number, room number", 1, "duplicate (map number, room number) key"),
                    ),
                ),
            ),
        )

        val report = validator.validate()

        assertFalse(report.isValid)
        assertEquals(2, report.errors.size)
        assertTrue(report.errors.all { it.category == ImportValidationCategory.MALFORMED_KEY })
        assertEquals(2, report.errors.first { it.tableName == "items" }.affectedCount)
    }

    @Test
    fun `orphaned foreign references are reported as structured warnings`() {
        val validator = DefaultImportSchemaValidator(
            FakeImportSchemaInspector(
                ImportSchemaSnapshot(
                    existingTablesAndColumns = completeTablesAndColumns(),
                    orphanedReferences = listOf(
                        ImportOrphanedReferenceCheck("rooms", "room_exits -> rooms", 3),
                        ImportOrphanedReferenceCheck("shops", "shop_items -> items", 2),
                        ImportOrphanedReferenceCheck("monsters", "monster_loot_items -> items", 1),
                    ),
                ),
            ),
        )

        val report = validator.validate()

        assertTrue(report.isValid)
        assertFalse(report.hasBlockingErrors)
        assertEquals(3, report.warnings.size)
        assertTrue(report.warnings.all { it.category == ImportValidationCategory.ORPHANED_REFERENCE })
        assertEquals(3, report.warnings.first { it.tableName == "rooms" }.affectedCount)
        assertEquals(2, report.warnings.first { it.tableName == "shops" }.affectedCount)
        assertEquals(1, report.warnings.first { it.tableName == "monsters" }.affectedCount)
    }
}
