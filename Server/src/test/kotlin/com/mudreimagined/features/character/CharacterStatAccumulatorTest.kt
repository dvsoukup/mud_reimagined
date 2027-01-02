package com.mudreimagined.features.character

import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.ItemTemplate
import com.mudreimagined.features.items.ItemType
import com.mudreimagined.features.items.WearSlot
import com.mudreimagined.features.magic.ActiveSpellEffect
import com.mudreimagined.features.magic.MagerySchool
import com.mudreimagined.features.magic.SpellEffectKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CharacterStatAccumulatorTest {

    private fun samplePlayer(naturalAc: Int = 0): PlayerCharacter {
        val stats = PrimaryStats(60, 50, 50, 55, 60, 50)
        val race = RaceDefinition(
            id = 1,
            name = "Human",
            minStats = stats,
            maxStats = PrimaryStats(100, 100, 100, 100, 100, 100),
            hpPerLevel = 2,
            expTablePercent = 100,
            baseCp = 100,
            naturalAc = naturalAc,
        )
        val charClass = ClassDefinition(
            id = 1,
            name = "Warrior",
            minHits = 8,
            hitDelta = 4,
            expTablePercent = 100,
            magerySchool = MagerySchool.NONE,
            mageryLevel = 0,
            combatLevel = 5,
            levelTitles = listOf("Fighter"),
            starterItemIds = emptyList(),
        )
        return PlayerCharacter(
            sessionId = "s-acc",
            name = "Valen",
            race = race,
            charClass = charClass,
            baseStats = stats,
            currentHp = 80,
            maxHp = 80,
            currentMana = 0,
            maxMana = 0,
        )
    }

    @Test
    fun `computeGearOnlyStats aggregates only equipped gear and excludes spells`() {
        val player = samplePlayer(naturalAc = 2)
        player.equipped["weapon"] = ItemInstance(
            template = ItemTemplate(
                id = 10,
                name = "Steel Broadsword",
                description = "A fine blade.",
                itemType = ItemType.WEAPON,
                wearSlot = WearSlot.WEAPON,
                minDamage = 4,
                maxDamage = 11,
                accuracy = 12,
                statBonuses = mapOf("STR" to 5),
            ),
        )
        player.equipped["worn-11"] = ItemInstance(
            template = ItemTemplate(
                id = 11,
                name = "Chainmail Hauberk",
                description = "Sturdy mail.",
                itemType = ItemType.ARMOR,
                wearSlot = WearSlot.TORSO,
                armorClassTenths = 60,
                damageResistTenths = 20,
                statBonuses = mapOf("MAX_HP" to 50, "PICKLOCKING" to 15),
            ),
        )
        player.activeSpells.add(
            ActiveSpellEffect(
                spellId = 1,
                name = "Bless",
                effectKind = SpellEffectKind.BUFF_BLESS,
                magnitude = 10,
                remainingTicks = 20,
                beneficial = true,
                wearOffMessage = "",
            ),
        )

        val gearOnly = CharacterStatAccumulator.computeGearOnlyStats(player).associateBy { it.label }

        assertEquals(12, gearOnly["Accuracy"]?.value)
        assertEquals(6, gearOnly["AC"]?.value)
        assertEquals(2, gearOnly["Damage Resist"]?.value)
        assertEquals(4, gearOnly["Min Dmg"]?.value)
        assertEquals(11, gearOnly["Max Dmg"]?.value)
        assertEquals(5, gearOnly["Strength"]?.value)
        assertEquals(50, gearOnly["HP"]?.value)
        assertEquals(15, gearOnly["Picklocking"]?.value)
    }

    @Test
    fun `computeTotalAbilityBonuses combines gear spells racial bonuses and negative debuffs`() {
        val player = samplePlayer(naturalAc = 2)
        player.equipped["weapon"] = ItemInstance(
            template = ItemTemplate(
                id = 20,
                name = "Iron Longsword",
                description = "Sharp steel.",
                itemType = ItemType.WEAPON,
                wearSlot = WearSlot.WEAPON,
                accuracy = 20,
            ),
        )
        player.activeSpells.add(
            ActiveSpellEffect(
                spellId = 1,
                name = "Bless",
                effectKind = SpellEffectKind.BUFF_BLESS,
                magnitude = 10,
                remainingTicks = 20,
                beneficial = true,
                wearOffMessage = "",
            ),
        )
        player.activeSpells.add(
            ActiveSpellEffect(
                spellId = 2,
                name = "Slow",
                effectKind = SpellEffectKind.DEBUFF_SLOW,
                magnitude = 15,
                remainingTicks = 10,
                beneficial = false,
                wearOffMessage = "",
            ),
        )
        player.poisonLevel = 3

        val totals = CharacterStatAccumulator.computeTotalAbilityBonuses(player).associateBy { it.label }

        // 20 (gear) + 10 (bless) = 30
        assertEquals(30, totals["Accuracy"]?.value)
        // 2 (racial) + 10 (bless) = 12
        assertEquals(12, totals["AC"]?.value)
        // Negative debuffs preserved as negative values
        assertEquals(-15, totals["Attack Speed"]?.value)
        assertTrue(totals["Attack Speed"]?.isPercent == true)
        assertEquals(-3, totals["HP Regen"]?.value)
    }

    @Test
    fun `cancelling positive and negative modifiers omit zero entries`() {
        val player = samplePlayer()
        player.equipped["weapon"] = ItemInstance(
            template = ItemTemplate(
                id = 30,
                name = "Training Sword",
                description = "Balanced.",
                itemType = ItemType.WEAPON,
                wearSlot = WearSlot.WEAPON,
                accuracy = 20,
            ),
        )
        player.activeSpells.add(
            ActiveSpellEffect(
                spellId = 3,
                name = "Blind",
                effectKind = SpellEffectKind.DEBUFF_BLIND,
                magnitude = 20,
                remainingTicks = 5,
                beneficial = false,
                wearOffMessage = "",
            ),
        )

        val totals = CharacterStatAccumulator.computeTotalAbilityBonuses(player).associateBy { it.label }
        assertNull(totals["Accuracy"])
    }

    @Test
    fun `cloth wearing class cannot equip platemail while warrior can`() {
        val messageBus = com.mudreimagined.shared.bus.InMemoryMessageBus()
        val service = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = com.mudreimagined.features.items.InMemoryItemCatalogRepository(),
            spellCatalog = com.mudreimagined.features.magic.InMemorySpellCatalogRepository(),
            messageBus = messageBus,
        )

        val plateHelm = ItemTemplate(
            id = 500,
            name = "Platinum Greathelm",
            description = "Heavy plate helm.",
            itemType = ItemType.ARMOR,
            wearSlot = WearSlot.HEAD,
            armorClassTenths = 30,
            armorType = 9,
            armorTypeLabel = "Platemail",
        )

        val mage = samplePlayer().apply {
            charClass = charClass.copy(id = 12, name = "Mage", maxArmorType = 1, weaponTypeCode = 9)
            inventory.add(ItemInstance(template = plateHelm))
        }
        val mageResult = service.equipItem(mage, "platinum greathelm")
        assertTrue(mageResult.isFailure)
        assertTrue(mageResult.exceptionOrNull()?.message?.contains("Platemail") == true)

        val warrior = samplePlayer().apply {
            charClass = charClass.copy(id = 1, name = "Warrior", maxArmorType = 9, weaponTypeCode = 8)
            inventory.add(ItemInstance(template = plateHelm))
        }
        val warriorResult = service.equipItem(warrior, "platinum greathelm")
        assertTrue(warriorResult.isSuccess)
    }
}
