package com.mudreimagined.features.economy

import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.ItemTemplate
import com.mudreimagined.features.items.ItemType
import com.mudreimagined.features.items.WearSlot
import com.mudreimagined.features.reputation.DefaultReputationService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultShopService] and [InMemoryShopRepository] covering per-shop stock tracking,
 * buy/sell/appraise, charm & reputation modifiers, lawful shop refusal, and atomic Sell All Junk.
 */
class ShopServiceTest {

    companion object {
        private const val TEST_SESSION_ID = "shop-sess-1"
        private const val STARTING_COPPER = 10_000L
        private const val JUNK_FANG_ID = 50
        private const val JUNK_TRINKET_ID = 51
        private const val JUNK_TAIL_ID = 52
        private const val POTION_ID = 21
        private const val SAINT_EVIL_POINTS = -250
        private const val OUTLAW_EVIL_POINTS = 60
        private const val CRIMINAL_EVIL_POINTS = 180
        private const val EVIL_EVIL_POINTS = 250
    }

    private val itemCatalog = InMemoryItemCatalogRepository()
    private val characterCatalog = InMemoryCharacterCatalogRepository()
    private val reputationService = DefaultReputationService()

    private fun createService(): Pair<DefaultShopService, InMemoryShopRepository> {
        val repo = InMemoryShopRepository()
        return DefaultShopService(repo, itemCatalog, reputationService) to repo
    }

    private fun createPlayer(
        charm: Int = DefaultShopService.BASELINE_CHARM,
        evilPoints: Int = 0,
        copper: Long = STARTING_COPPER,
    ): PlayerCharacter {
        val race = characterCatalog.getRace(InMemoryCharacterCatalogRepository.RACE_ID_HUMAN)!!
        val cls = characterCatalog.getClass(1)!!
        return PlayerCharacter(
            sessionId = TEST_SESSION_ID,
            name = "MerchantTester",
            race = race,
            charClass = cls,
            baseStats = race.minStats.copy(charm = charm),
            currentHp = 60,
            maxHp = 60,
            currentMana = 0,
            maxMana = 0,
            evilPoints = evilPoints,
            totalCopper = copper,
        )
    }

    /**
     * Verifies distinct Newhaven shops exist with separate catalogs and live stock decrements on purchase.
     */
    @Test
    fun `seeded Newhaven shops maintain independent catalogs and enforce live stock limits`() {
        val (service, repo) = createService()
        val player = createPlayer()

        assertEquals(4, repo.allShops().size)

        // Weaponry carries battle axe (id 7, stock 2), Apothecary does not
        assertTrue(service.buyItem(player, InMemoryShopRepository.SHOP_ID_APOTHECARY, "battle axe").isFailure)

        val firstBuy = service.buyItem(player, InMemoryShopRepository.SHOP_ID_WEAPONRY, "battle axe")
        assertTrue(firstBuy.isSuccess)
        assertEquals(1, firstBuy.getOrThrow().remainingStock)

        val secondBuy = service.buyItem(player, InMemoryShopRepository.SHOP_ID_WEAPONRY, "battle axe")
        assertTrue(secondBuy.isSuccess)
        assertEquals(0, secondBuy.getOrThrow().remainingStock)

        // Third buy fails due to out-of-stock
        val thirdBuy = service.buyItem(player, InMemoryShopRepository.SHOP_ID_WEAPONRY, "battle axe")
        assertTrue(thirdBuy.isFailure)
        assertEquals(2, player.inventory.size)
    }

    /**
     * Verifies charm and reputation modifiers adjust buy, sell, and appraise prices predictably.
     */
    @Test
    fun `charm and reputation modifiers adjust buy, sell, and appraise prices`() {
        val (service, _) = createService()
        val neutralAvg = createPlayer(charm = 50, evilPoints = 0)
        val saintHighCharm = createPlayer(charm = 90, evilPoints = SAINT_EVIL_POINTS)
        val outlawLowCharm = createPlayer(charm = 20, evilPoints = OUTLAW_EVIL_POINTS)

        val neutralAppraise = service.appraiseItem(
            neutralAvg,
            "iron longsword",
            InMemoryShopRepository.SHOP_ID_WEAPONRY,
        ).getOrThrow()
        val saintAppraise = service.appraiseItem(
            saintHighCharm,
            "iron longsword",
            InMemoryShopRepository.SHOP_ID_WEAPONRY,
        ).getOrThrow()
        val outlawAppraise = service.appraiseItem(
            outlawLowCharm,
            "iron longsword",
            InMemoryShopRepository.SHOP_ID_WEAPONRY,
        ).getOrThrow()

        assertTrue(saintAppraise.buyPriceCopper < neutralAppraise.buyPriceCopper)
        assertTrue(neutralAppraise.buyPriceCopper < outlawAppraise.buyPriceCopper)
        assertTrue(saintAppraise.sellPayoutCopper > neutralAppraise.sellPayoutCopper)
        assertTrue(neutralAppraise.sellPayoutCopper > outlawAppraise.sellPayoutCopper)
    }

    /**
     * Verifies lawful town shops refuse service to Criminal and Evil characters.
     */
    @Test
    fun `lawful shops refuse service to Criminal and Evil players`() {
        val (service, _) = createService()
        val criminal = createPlayer(evilPoints = CRIMINAL_EVIL_POINTS)
        val evil = createPlayer(evilPoints = EVIL_EVIL_POINTS)

        assertTrue(service.listStock(criminal, InMemoryShopRepository.SHOP_ID_GENERAL_STORE).isFailure)
        assertTrue(service.buyItem(criminal, InMemoryShopRepository.SHOP_ID_GENERAL_STORE, "torch").isFailure)
        assertTrue(service.sellAllJunk(evil, InMemoryShopRepository.SHOP_ID_GENERAL_STORE).isFailure)
    }

    /**
     * Verifies `sellAllJunk` sells only unequipped, non-loyal junk items atomically
     * and preserves equipped gear, non-junk items, and loyal items.
     */
    @Test
    fun `sellAllJunk atomically sells unequipped non-loyal junk and protects equipped and loyal items`() {
        val (service, _) = createService()
        val player = createPlayer(copper = 0L)

        val fang = itemCatalog.createInstance(JUNK_FANG_ID)!!
        val trinket = itemCatalog.createInstance(JUNK_TRINKET_ID)!!
        val loyalTail = itemCatalog.createInstance(JUNK_TAIL_ID)!!.apply { isLoyal = true }
        val potion = itemCatalog.createInstance(POTION_ID)!!
        val equippedJunk = ItemInstance(
            template = ItemTemplate(
                id = 999,
                name = "battered tin ring",
                description = "A junk ring that happens to be equipped.",
                itemType = ItemType.ARMOR,
                wearSlot = WearSlot.FINGER,
                priceCopper = 20L,
                isJunk = true,
            ),
        )

        player.inventory.addAll(listOf(fang, trinket, loyalTail, potion))
        player.equipped[WearSlot.SLOT_FINGER_LEFT] = equippedJunk

        val result = service.sellAllJunk(player, InMemoryShopRepository.SHOP_ID_GENERAL_STORE)
        assertTrue(result.isSuccess)
        val summary = result.getOrThrow()

        assertEquals(2, summary.soldItems.size)
        assertEquals(1, summary.skippedLoyalCount)
        assertTrue(summary.totalEarnedCopper > 0L)
        assertEquals(summary.totalEarnedCopper, player.totalCopper)

        // Loyal junk and non-junk potion remain in inventory; equipped junk remains equipped
        assertEquals(2, player.inventory.size)
        assertTrue(player.inventory.any { it.instanceId == loyalTail.instanceId })
        assertTrue(player.inventory.any { it.instanceId == potion.instanceId })
        assertEquals(equippedJunk.instanceId, player.equipped[WearSlot.SLOT_FINGER_LEFT]?.instanceId)

        // Selling single loyal item is also refused
        assertTrue(service.sellItem(player, InMemoryShopRepository.SHOP_ID_GENERAL_STORE, "frayed rat tail").isFailure)
    }
}
