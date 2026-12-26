package com.mudreimagined.features.commands

import com.mudreimagined.features.monsters.MobType
import com.mudreimagined.features.monsters.MonsterInstance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [MudDescriptionHelper].
 */
class MudDescriptionHelperTest {

    companion object {
        private const val GUARD_ALIGNMENT = 4
        private const val HOSTILE_ALIGNMENT = 1
        private const val PEACEFUL_ALIGNMENT = 3
        private const val SAMPLE_LEVEL = 5
        private const val FULL_HP = 100
        private const val HALF_HP = 50
        private const val EXPECTED_DESCRIPTION_LINES = 3
    }

    /**
     * Helper to construct a [MonsterInstance] with configurable type, alignment, and HP.
     */
    private fun createMonster(
        name: String,
        mobType: MobType,
        alignment: Int,
        hostile: Boolean,
        currentHp: Int = FULL_HP,
    ): MonsterInstance = MonsterInstance(
        templateId = 1,
        name = name,
        artKey = "test",
        mobType = mobType,
        alignment = alignment,
        hostile = hostile,
        level = SAMPLE_LEVEL,
        currentHp = currentHp,
        maxHp = FULL_HP,
        armorClass = 10,
        damageResistTenths = 0,
        magicResist = 10,
        accuracy = 20,
        minDamage = 2,
        maxDamage = 5,
        expReward = 100L,
        followPercent = 50,
        roomId = "1/1",
        homeRoomId = "1/1",
    )

    /**
     * Verifies [MudDescriptionHelper.describeMonster] formats header, type flavor, and health condition
     * for guards, hostile mobs, and peaceful mobs across all [MobType] entries.
     */
    @Test
    fun `describeMonster formats demeanor, mob type description, and health condition`() {
        val guardLines = MudDescriptionHelper.describeMonster(
            createMonster("Town Guard", MobType.HUMANOID, GUARD_ALIGNMENT, hostile = false),
        )
        assertEquals(EXPECTED_DESCRIPTION_LINES, guardLines.size)
        assertTrue(guardLines[0].contains("Lawful Guard"))
        assertTrue(guardLines[2].contains("healthy and unharmed"))

        val woundedBeastLines = MudDescriptionHelper.describeMonster(
            createMonster("Dire Wolf", MobType.BEAST, HOSTILE_ALIGNMENT, hostile = true, currentHp = HALF_HP),
        )
        assertTrue(woundedBeastLines[0].contains("Hostile"))
        assertTrue(woundedBeastLines[2].contains("moderately damaged"))

        for (mobType in MobType.entries) {
            val lines = MudDescriptionHelper.describeMonster(
                createMonster("Sample Mob", mobType, PEACEFUL_ALIGNMENT, hostile = false),
            )
            assertEquals(EXPECTED_DESCRIPTION_LINES, lines.size)
            assertTrue(lines[1].isNotBlank())
        }
    }

    /**
     * Verifies [MudDescriptionHelper.SOCIALS] contains standard emotes with target placeholders.
     */
    @Test
    fun `SOCIALS contains standard emotes with valid templates`() {
        val wave = MudDescriptionHelper.SOCIALS["wave"]
        assertTrue(wave != null)
        assertTrue(wave.selfTarget.contains("{target}"))
        assertTrue(wave.roomTarget.contains("{actor}"))
    }
}
