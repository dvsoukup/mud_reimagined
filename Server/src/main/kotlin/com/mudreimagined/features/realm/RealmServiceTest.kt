package com.mudreimagined.features.realm

import com.mudreimagined.features.messages.CombatMessageEntry
import com.mudreimagined.features.messages.ItemMessageBinding
import com.mudreimagined.features.messages.ItemMessageEntry
import com.mudreimagined.features.messages.MessageCatalogRepository
import com.mudreimagined.features.messages.MonsterMessageBinding
import com.mudreimagined.features.messages.MonsterMessageEntry
import com.mudreimagined.features.messages.SpellMessageBinding
import com.mudreimagined.features.messages.SpellMessageEntry
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RealmServiceTest {

    private class SpyMessageCatalog : MessageCatalogRepository {
        var reloadCount = 0
        override fun reload() { reloadCount += 1 }
        override fun getCombatMessage(id: Int): CombatMessageEntry? = null
        override fun getMonsterMessage(id: Int): MonsterMessageEntry? = null
        override fun getSpellMessage(id: Int): SpellMessageEntry? = null
        override fun getItemMessage(id: Int): ItemMessageEntry? = null
        override fun getMonsterBinding(monsterId: Int): MonsterMessageBinding? = null
        override fun getItemBinding(itemId: Int): ItemMessageBinding? = null
        override fun findItemBindingByName(itemName: String): ItemMessageBinding? = null
        override fun getSpellBinding(spellId: Int): SpellMessageBinding? = null
        override fun findSpellBindingByName(spellName: String): SpellMessageBinding? = null
    }

    private class FakeImportSchemaValidator(
        private val report: ImportValidationReport,
        private val callLog: MutableList<String> = mutableListOf(),
    ) : ImportSchemaValidator {
        var validateCount = 0

        override fun validate(): ImportValidationReport {
            validateCount += 1
            callLog.add("validate")
            return report
        }
    }

    private class FakeRealmRepository(
        private val callLog: MutableList<String> = mutableListOf(),
    ) : RealmRepository {
        var lastOptions: RealmGenerationOptions? = null
        var lastGraveyardFallback: Pair<Int, Int>? = null
        var importCalls = 0
        var generateCalls = 0

        override fun runImportToContentPipeline(): ImportPipelineReport {
            importCalls += 1
            callLog.add("import")
            return ImportPipelineReport(
                combatMessagesCount = 1293,
                monsterMessagesCount = 1427,
                spellMessagesCount = 854,
                itemMessagesCount = 152,
                systemMessagesCount = 2757,
                castedSpellsCount = 629,
                abilitiesCount = 1362,
                roomsCount = 55806,
                roomExitsCount = 120000,
                roomPlacedItemsCount = 30,
                shopsCount = 283,
                shopItemsCount = 1400,
                textBlocksCount = 500,
                actionsCount = 220,
            )
        }

        override fun generateFreshRealm(options: RealmGenerationOptions): RealmGenerationReport {
            generateCalls += 1
            lastOptions = options
            callLog.add("generate")
            return RealmGenerationReport(
                preservedAccounts = 4,
                refreshedPlayers = 9,
                hydratedRooms = 55806,
                hydratedRoomCurrencies = 12,
                hydratedShops = 283,
                hydratedMobs = 140,
                hydratedMobCurrencies = 95,
                hydratedGroundItems = 30,
                importReport = if (options.runImportPipeline) runImportToContentPipeline() else null,
            )
        }

        override fun applyLiveContentUpdate(
            defaultGraveyardMapId: Int,
            defaultGraveyardRoomId: Int,
            realmSchema: String?,
        ): LiveContentUpdateReport {
            lastGraveyardFallback = defaultGraveyardMapId to defaultGraveyardRoomId
            return LiveContentUpdateReport(
                roomsAdded = 2,
                roomsRemoved = 1,
                shopsAdded = 0,
                shopsRemoved = 0,
                mobsRemoved = 3,
                npcsSpawned = 1,
                playersDiverted = listOf(
                    PlayerDiversion(UUID.fromString("00000000-0000-0000-0000-000000000042"), "Aldric", 1, 99999, 1, 1382, "Silvermere Graveyard"),
                ),
                itemsReconciled = listOf(
                    ItemReconciliationEntry(UUID.fromString("00000000-0000-0000-0000-000000000042"), 500, 12, "Heavy Plate", ItemReconciliationAction.UNWORN_INCOMPATIBLE, "Strength below req"),
                ),
            )
        }

        override fun getRealmStatus(realmSchema: String?): RealmStatusReport =
            RealmStatusReport(4, 9, 55806, 22324, 68070, 308, 55806, 629, 1362, 1293, 1427, 854, 152)
    }

    private fun validReport(warnings: List<ImportValidationIssue> = emptyList()): ImportValidationReport =
        ImportValidationReport(checkedTables = 10, issues = warnings)

    @Test
    fun `import, fresh realm generation, and live update reload message catalogs`() {
        val repo = FakeRealmRepository()
        val spyMessages = SpyMessageCatalog()
        val validator = FakeImportSchemaValidator(validReport())
        val service = DefaultRealmService(repo, spyMessages, validator)

        val importReport = service.runImportToContent()
        assertEquals(629, importReport.castedSpellsCount)
        assertEquals(1362, importReport.abilitiesCount)
        assertEquals(1, spyMessages.reloadCount)

        val genReport = service.generateFreshRealm(RealmGenerationOptions(runImportPipeline = true))
        assertFalse(genReport.aborted)
        assertEquals(4, genReport.preservedAccounts)
        assertEquals(55806, genReport.hydratedRooms)
        assertNotNull(genReport.validationReport)
        assertNotNull(genReport.importReport)
        assertEquals(false, repo.lastOptions?.runImportPipeline)
        assertEquals(2, spyMessages.reloadCount)

        val liveReport = service.applyLiveContentUpdate(1, 1382)
        assertEquals(1, liveReport.playersDiverted.size)
        assertEquals("Aldric", liveReport.playersDiverted.first().playerName)
        assertEquals(1, liveReport.itemsReconciled.size)
        assertEquals(ItemReconciliationAction.UNWORN_INCOMPATIBLE, liveReport.itemsReconciled.first().action)
        assertEquals(1 to 1382, repo.lastGraveyardFallback)
        assertEquals(3, spyMessages.reloadCount)
    }

    @Test
    fun `generateFreshRealm with runImportFirst orchestrates validate then import then hydrate`() {
        val callLog = mutableListOf<String>()
        val repo = FakeRealmRepository(callLog)
        val spyMessages = SpyMessageCatalog()
        val warning = ImportValidationIssue(
            severity = ImportValidationSeverity.WARNING,
            category = ImportValidationCategory.ORPHANED_REFERENCE,
            tableName = "rooms",
            affectedCount = 3,
            message = "Detected 3 orphaned foreign reference(s) in room_exits -> rooms",
        )
        val validator = FakeImportSchemaValidator(validReport(listOf(warning)), callLog)
        val service = DefaultRealmService(repo, spyMessages, validator)

        val report = service.generateFreshRealm(runImportFirst = true)

        assertFalse(report.aborted)
        assertEquals(listOf("validate", "import", "generate"), callLog)
        assertEquals(1, validator.validateCount)
        assertEquals(1, repo.importCalls)
        assertEquals(1, repo.generateCalls)
        assertEquals(1, spyMessages.reloadCount)
        assertNotNull(report.validationReport)
        assertEquals(1, report.validationReport!!.warnings.size)
        assertNotNull(report.importReport)
        assertEquals(55806, report.importReport!!.roomsCount)
        assertEquals(55806, report.hydratedRooms)
    }

    @Test
    fun `generateFreshRealm aborts without modifying content or state when validation has blocking errors`() {
        val callLog = mutableListOf<String>()
        val repo = FakeRealmRepository(callLog)
        val spyMessages = SpyMessageCatalog()
        val blockingError = ImportValidationIssue(
            severity = ImportValidationSeverity.ERROR,
            category = ImportValidationCategory.MISSING_TABLE,
            tableName = "rooms",
            message = "Required staging table import.rooms does not exist",
        )
        val validator = FakeImportSchemaValidator(
            ImportValidationReport(checkedTables = 10, issues = listOf(blockingError)),
            callLog,
        )
        val service = DefaultRealmService(repo, spyMessages, validator)

        val report = service.generateFreshRealm(runImportFirst = true)

        assertTrue(report.aborted)
        assertEquals(listOf("validate"), callLog)
        assertEquals(0, repo.importCalls)
        assertEquals(0, repo.generateCalls)
        assertEquals(0, spyMessages.reloadCount)
        assertNull(report.importReport)
        assertNotNull(report.validationReport)
        assertTrue(report.validationReport!!.hasBlockingErrors)
        assertEquals(0, report.hydratedRooms)
        assertEquals(0, report.preservedAccounts)
    }

    @Test
    fun `generateFreshRealm with runImportFirst false skips validation and import pipeline`() {
        val callLog = mutableListOf<String>()
        val repo = FakeRealmRepository(callLog)
        val spyMessages = SpyMessageCatalog()
        val validator = FakeImportSchemaValidator(validReport(), callLog)
        val service = DefaultRealmService(repo, spyMessages, validator)

        val report = service.generateFreshRealm(runImportFirst = false)

        assertFalse(report.aborted)
        assertEquals(listOf("generate"), callLog)
        assertEquals(0, validator.validateCount)
        assertEquals(0, repo.importCalls)
        assertNull(report.validationReport)
        assertNull(report.importReport)
        assertEquals(1, spyMessages.reloadCount)
    }

    @Test
    fun `transport exposes validate-import endpoint and returns 422 when generate aborts on validation error`() = testApplication {
        val repo = FakeRealmRepository()
        val spyMessages = SpyMessageCatalog()
        val blockingError = ImportValidationIssue(
            severity = ImportValidationSeverity.ERROR,
            category = ImportValidationCategory.MISSING_COLUMN,
            tableName = "items",
            columnName = "hit msg",
            message = "Required column \"hit msg\" is missing from import.items",
        )
        val validator = FakeImportSchemaValidator(
            ImportValidationReport(checkedTables = 10, issues = listOf(blockingError)),
        )
        val service = DefaultRealmService(repo, spyMessages, validator)
        val transport = RealmTransport(service)

        application {
            routing {
                transport.installRoutes(this)
            }
        }

        val validateResponse = client.get("/api/admin/realm/validate-import")
        assertEquals(HttpStatusCode.OK, validateResponse.status)
        val validateBody = validateResponse.bodyAsText()
        assertTrue(validateBody.contains("\"isValid\":false"))
        assertTrue(validateBody.contains("\"errorCount\":1"))
        assertTrue(validateBody.contains("\"MISSING_COLUMN\""))

        val generateResponse = client.post("/api/admin/realm/generate?runImport=true")
        assertEquals(HttpStatusCode.UnprocessableEntity, generateResponse.status)
        val generateBody = generateResponse.bodyAsText()
        assertTrue(generateBody.contains("\"aborted\":true"))
        assertTrue(generateBody.contains("\"validation\":"))
    }
}
