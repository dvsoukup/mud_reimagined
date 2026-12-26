package com.mudreimagined.features.progression

import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [ClassTitleCatalog] verifying complete 5-level title progression
 * across all playable classes (F-016.1).
 */
class ClassTitleCatalogTest {

    companion object {
        private const val LEVEL_FOUR = 4
        private const val LEVEL_FIVE = 5
        private const val LEVEL_FORTY_NINE = 49
        private const val LEVEL_FIFTY = 50
        private const val LEVEL_SEVENTY_FIVE = 75
    }

    /**
     * Verifies every playable class in [InMemoryCharacterCatalogRepository] has 11 distinct
     * 5-level progression titles covering levels 1, 5, 10, 15, 20, 25, 30, 35, 40, 45, and 50+.
     */
    @Test
    fun `all playable classes define 11 distinct 5-level titles from level 1 through 50+`() {
        val characterCatalog = InMemoryCharacterCatalogRepository()
        val classes = characterCatalog.allClasses()
        assertTrue(classes.isNotEmpty())

        for (charClass in classes) {
            val titles = ClassTitleCatalog.titlesForClass(charClass.id)
            assertNotNull(titles, "Expected title progression for class ${charClass.name} (id=${charClass.id})")
            assertEquals(ClassTitleCatalog.EXPECTED_TIER_COUNT, titles.size)
            assertEquals(titles.size, titles.toSet().size, "Titles for ${charClass.name} must be unique")

            // Verify each 5-level threshold resolves to its expected tier title
            ClassTitleCatalog.TIER_LEVEL_THRESHOLDS.forEachIndexed { idx, thresholdLevel ->
                assertEquals(
                    titles[idx],
                    ClassTitleCatalog.titleFor(charClass.id, thresholdLevel),
                    "Mismatch for ${charClass.name} at level $thresholdLevel",
                )
            }
        }
    }

    /**
     * Verifies level boundary transitions (e.g. 4->5, 49->50) and high-level clamping (50..75).
     */
    @Test
    fun `title tiers advance cleanly at every 5-level milestone and cap at level 50+`() {
        val lv4Warrior = ClassTitleCatalog.titleFor(ClassTitleCatalog.CLASS_ID_WARRIOR, LEVEL_FOUR)
        val lv5Warrior = ClassTitleCatalog.titleFor(ClassTitleCatalog.CLASS_ID_WARRIOR, LEVEL_FIVE)
        assertEquals("Squire", lv4Warrior)
        assertEquals("Footman", lv5Warrior)
        assertNotEquals(lv4Warrior, lv5Warrior)

        val lv49Mage = ClassTitleCatalog.titleFor(ClassTitleCatalog.CLASS_ID_MAGE, LEVEL_FORTY_NINE)
        val lv50Mage = ClassTitleCatalog.titleFor(ClassTitleCatalog.CLASS_ID_MAGE, LEVEL_FIFTY)
        val lv75Mage = ClassTitleCatalog.titleFor(ClassTitleCatalog.CLASS_ID_MAGE, LEVEL_SEVENTY_FIVE)
        assertEquals("High Magus", lv49Mage)
        assertEquals("Grand Magus", lv50Mage)
        assertEquals(lv50Mage, lv75Mage)

        assertEquals("Phantom", ClassTitleCatalog.titleForClassName("Thief", LEVEL_FIFTY))
        assertNull(ClassTitleCatalog.titleForClassName("UnknownClass", LEVEL_FIVE))
    }
}
