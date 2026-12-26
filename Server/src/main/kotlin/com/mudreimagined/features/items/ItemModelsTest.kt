package com.mudreimagined.features.items

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [WeaponStyle], 6-tier 100:1 [CurrencyHelper], [CurrencyTier],
 * [InMemoryItemCatalogRepository], and [RoomGroundRepository].
 */
class ItemModelsTest {

    companion object {
        private const val RNG_SEED = 7
        private const val TEST_ROOM_ID = "1/9999"
        private const val SEEDED_START_ROOM_ID = "1/1382"
        private const val TORCH_ITEM_ID = 20
        private const val UNKNOWN_ITEM_ID = 9999
        private const val MAX_GROUND_ITEMS = 17
        private const val OVERFLOW_ITEM_COUNT = 20
        private const val SAMPLE_COPPER_DROP = 250L
        private const val NEGATIVE_COPPER = -50L
        private const val SIX_TIER_SAMPLE_COPPER = 10_203_040_506L // 1I 2R 3P 4G 5S 6C
    }

    /**
     * Verifies that [WeaponStyle.pickVerb] selects from critical verbs on crits and normal verbs otherwise.
     */
    @Test
    fun `WeaponStyle pickVerb returns verb from matching normal or critical pool`() {
        val rng = Random(RNG_SEED)
        for (style in WeaponStyle.entries) {
            assertTrue(style.normalVerbs.contains(style.pickVerb(isCrit = false, rng = rng)))
            assertTrue(style.critVerbs.contains(style.pickVerb(isCrit = true, rng = rng)))
        }
    }

    /**
     * Verifies exact 6-tier 100:1 denomination ratios from Copper (1) through Iridium (10,000,000,000).
     */
    @Test
    fun `CurrencyHelper enforces exact 6-tier 100-to-1 ratios from Copper to Iridium`() {
        assertEquals(1L, CurrencyHelper.COPPER_PER_COPPER)
        assertEquals(100L, CurrencyHelper.COPPER_PER_SILVER)
        assertEquals(10_000L, CurrencyHelper.COPPER_PER_GOLD)
        assertEquals(1_000_000L, CurrencyHelper.COPPER_PER_PLATINUM)
        assertEquals(100_000_000L, CurrencyHelper.COPPER_PER_RUNIC)
        assertEquals(10_000_000_000L, CurrencyHelper.COPPER_PER_IRIDIUM)

        val coins = CurrencyHelper.breakdown(SIX_TIER_SAMPLE_COPPER)
        assertEquals(1L, coins.iridium)
        assertEquals(2L, coins.runic)
        assertEquals(3L, coins.platinum)
        assertEquals(4L, coins.gold)
        assertEquals(5L, coins.silver)
        assertEquals(6L, coins.copper)
        assertEquals(SIX_TIER_SAMPLE_COPPER, coins.totalCopper)

        assertEquals(
            "1 iridium sovereign, 2 runic coins, 3 platinum pieces, 4 gold crowns, 5 silver nobles, 6 copper farthings",
            coins.formatText(),
        )
        assertEquals("1I 2R 3P 4G 5S 6C", coins.formatShort())
    }

    /**
     * Verifies [CurrencyHelper.breakdown], text formatting, short formatting, and negative clamping.
     */
    @Test
    fun `CurrencyHelper formats text, short notation, and clamps negative copper`() {
        val zero = CurrencyHelper.breakdown(NEGATIVE_COPPER)
        assertEquals(0L, zero.totalCopper)
        assertEquals("nothing", zero.formatText())
        assertEquals("0C", zero.formatShort())

        val mixed = CurrencyHelper.breakdown(
            CurrencyHelper.COPPER_PER_GOLD + CurrencyHelper.COPPER_PER_SILVER * 2L + 1L,
        )
        assertEquals("1 gold crown, 2 silver nobles, 1 copper farthing", mixed.formatText())
        assertEquals("1G 2S 1C", mixed.formatShort())
    }

    /**
     * Verifies [CurrencyHelper.parseCurrency] and [CurrencyHelper.convert] across all 6 denominations.
     */
    @Test
    fun `CurrencyHelper parses multi-tier strings and converts denominations`() {
        assertEquals(SIX_TIER_SAMPLE_COPPER, CurrencyHelper.parseCurrency("1I 2R 3P 4G 5S 6C"))
        assertEquals(
            CurrencyHelper.COPPER_PER_IRIDIUM * 2L + CurrencyHelper.COPPER_PER_GOLD * 5L,
            CurrencyHelper.parseCurrency("2 iridium, 5 gold"),
        )
        assertEquals(250L, CurrencyHelper.parseCurrency("250"))
        assertNull(CurrencyHelper.parseCurrency(""))
        assertNull(CurrencyHelper.parseCurrency("50 bananas"))
        assertNull(CurrencyHelper.parseCurrency("-10"))

        val (goldFromPlat, rem1) = CurrencyHelper.convert(3L, CurrencyTier.PLATINUM, CurrencyTier.GOLD)
        assertEquals(300L, goldFromPlat)
        assertEquals(0L, rem1)

        val (goldFromSilver, rem2) = CurrencyHelper.convert(250L, CurrencyTier.SILVER, CurrencyTier.GOLD)
        assertEquals(2L, goldFromSilver)
        assertEquals(50L * CurrencyHelper.COPPER_PER_SILVER, rem2)
    }

    /**
     * Verifies [InMemoryItemCatalogRepository] lookups by ID, exact/partial name, and instance creation.
     */
    @Test
    fun `InMemoryItemCatalogRepository resolves items by id and name`() {
        val catalog = InMemoryItemCatalogRepository()

        assertNotNull(catalog.getById(TORCH_ITEM_ID))
        assertNull(catalog.getById(UNKNOWN_ITEM_ID))
        assertNotNull(catalog.findByName("torch"))
        assertNotNull(catalog.findByName("healing"))
        assertNull(catalog.findByName("   "))
        assertNotNull(catalog.createInstance(TORCH_ITEM_ID))
        assertNull(catalog.createInstance(UNKNOWN_ITEM_ID))
    }

    /**
     * Verifies [RoomGroundRepository] enforces floor capacity, item pickup, and copper collection.
     */
    @Test
    fun `RoomGroundRepository manages ground items, capacity limit, and copper`() {
        val catalog = InMemoryItemCatalogRepository()
        val groundRepo = RoomGroundRepository(catalog)

        assertNotNull(groundRepo.get(SEEDED_START_ROOM_ID))

        repeat(OVERFLOW_ITEM_COUNT) {
            groundRepo.addItem(TEST_ROOM_ID, catalog.createInstance(TORCH_ITEM_ID)!!)
        }
        assertEquals(MAX_GROUND_ITEMS, groundRepo.get(TEST_ROOM_ID)?.items?.size)

        val pickedUp = groundRepo.takeItem(TEST_ROOM_ID, "torch")
        assertNotNull(pickedUp)
        assertEquals(MAX_GROUND_ITEMS - 1, groundRepo.get(TEST_ROOM_ID)?.items?.size)

        groundRepo.addCopper(TEST_ROOM_ID, NEGATIVE_COPPER)
        assertEquals(0L, groundRepo.takeAllCopper(TEST_ROOM_ID))

        groundRepo.addCopper(TEST_ROOM_ID, SAMPLE_COPPER_DROP)
        assertEquals(SAMPLE_COPPER_DROP, groundRepo.takeAllCopper(TEST_ROOM_ID))
        assertEquals(0L, groundRepo.takeAllCopper(TEST_ROOM_ID))
    }
}
