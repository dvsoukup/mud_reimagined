package com.mudreimagined.features.items

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [WeaponStyle], [CurrencyHelper], [InMemoryItemCatalogRepository],
 * and [RoomGroundRepository].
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
