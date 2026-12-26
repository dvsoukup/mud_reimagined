package com.mudreimagined.features.realm

import com.mudreimagined.features.messages.CombatMessageEntry
import com.mudreimagined.features.messages.ItemMessageBinding
import com.mudreimagined.features.messages.ItemMessageEntry
import com.mudreimagined.features.messages.MessageCatalogRepository
import com.mudreimagined.features.messages.MonsterMessageBinding
import com.mudreimagined.features.messages.MonsterMessageEntry
import com.mudreimagined.features.messages.SpellMessageBinding
import com.mudreimagined.features.messages.SpellMessageEntry
import kotlin.test.Test
import kotlin.test.assertEquals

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

    private class FakeRealmRepository : RealmRepository {
        var lastOptions: RealmGenerationOptions? = null
        var lastGraveyardFallback: Pair<Int, Int>? = null

        override fun runImportToContentPipeline(): ImportPipelineReport =
            ImportPipelineReport(1293, 1427, 854, 152, 2757, 629, 1362)

        override fun generateFreshRealm(options: RealmGenerationOptions): RealmGenerationReport {
            lastOptions = options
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
                    PlayerDiversion(42, "Aldric", 1, 99999, 1, 1382, "Silvermere Graveyard"),
                ),
                itemsReconciled = listOf(
                    ItemReconciliationEntry(42, 500, 12, "Heavy Plate", ItemReconciliationAction.UNWORN_INCOMPATIBLE, "Strength below req"),
                ),
            )
        }

        override fun getRealmStatus(): RealmStatusReport =
            RealmStatusReport(4, 9, 55806, 22324, 68070, 308, 55806, 629, 1362, 1293, 1427, 854, 152)
    }

    @Test
    fun `import, fresh realm generation, and live update reload message catalogs`() {
        val repo = FakeRealmRepository()
        val spyMessages = SpyMessageCatalog()
        val service = DefaultRealmService(repo, spyMessages)

        val importReport = service.runImportToContent()
        assertEquals(629, importReport.castedSpellsCount)
        assertEquals(1362, importReport.abilitiesCount)
        assertEquals(1, spyMessages.reloadCount)

        val genReport = service.generateFreshRealm(RealmGenerationOptions(runImportPipeline = true))
        assertEquals(4, genReport.preservedAccounts)
        assertEquals(55806, genReport.hydratedRooms)
        assertEquals(true, repo.lastOptions?.runImportPipeline)
        assertEquals(2, spyMessages.reloadCount)

        val liveReport = service.applyLiveContentUpdate(1, 1382)
        assertEquals(1, liveReport.playersDiverted.size)
        assertEquals("Aldric", liveReport.playersDiverted.first().playerName)
        assertEquals(1, liveReport.itemsReconciled.size)
        assertEquals(ItemReconciliationAction.UNWORN_INCOMPATIBLE, liveReport.itemsReconciled.first().action)
        assertEquals(1 to 1382, repo.lastGraveyardFallback)
        assertEquals(3, spyMessages.reloadCount)
    }
}
