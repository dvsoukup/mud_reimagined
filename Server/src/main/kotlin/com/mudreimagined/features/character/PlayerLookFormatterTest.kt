package com.mudreimagined.features.character

import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.WearSlot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlayerLookFormatterTest {

    @Test
    fun `formatPlayerLook orders equipment head-to-toe with off-hand and weapon last and describes current stats`() {
        val charCatalog = InMemoryCharacterCatalogRepository()
        val race = charCatalog.getRace(1)!!
        val cls = charCatalog.getClass(6)!! // Paladin
        val player = PlayerCharacter(
            sessionId = "s1",
            name = "Aldric",
            race = race,
            charClass = cls,
            baseStats = PrimaryStats(strength = 80, intellect = 65, willpower = 72, agility = 62, health = 74, charm = 68),
            level = 5,
            currentHp = 45,
            maxHp = 50,
            currentMana = 20,
            maxMana = 20,
            appearance = CharacterAppearance(gender = "Male", hairStyle = "Short", hairColor = "Brown", eyeColor = "Blue"),
        )

        val catalog = InMemoryItemCatalogRepository()
        // Equip in scrambled order
        player.equipped[WearSlot.WEAPON.slotId] = catalog.createInstance(2)!! // iron longsword
        player.equipped[WearSlot.FEET.slotId] = catalog.createInstance(16)!! // leather boots
        player.equipped[WearSlot.OFF_HAND.slotId] = catalog.createInstance(13)!! // wooden buckler
        player.equipped[WearSlot.HEAD.slotId] = catalog.createInstance(17)!! // iron helm
        player.equipped[WearSlot.TORSO.slotId] = catalog.createInstance(10)!! // leather jerkin
        player.equipped[WearSlot.SLOT_WRIST_LEFT] = catalog.createInstance(62)!! // bronze bracer
        player.equipped[WearSlot.SLOT_FINGER_LEFT] = catalog.createInstance(19)!! // silver ring of warding

        val result = PlayerLookFormatter.formatPlayerLook(player)

        // Stat-driven description reflects current stats
        assertTrue(result.descriptionParagraph.contains("solid"), result.descriptionParagraph)
        assertTrue(result.descriptionParagraph.contains("powerfully built"), result.descriptionParagraph)
        assertTrue(result.descriptionParagraph.contains("gracefully"), result.descriptionParagraph)
        assertTrue(result.descriptionParagraph.contains("bright"), result.descriptionParagraph)
        assertTrue(result.descriptionParagraph.contains("unwounded"), result.descriptionParagraph)
        assertEquals("He is equipped with:", result.equippedHeader)

        // Equipment order: Head -> Torso -> Left Wrist -> Left Finger -> Feet -> Off-Hand -> Weapon Hand
        val orderedSlots = result.equipmentLines.map { it.slotLabel }
        assertEquals(
            listOf("Head", "Torso", "Left Wrist", "Left Finger", "Feet", "Off-Hand", "Weapon Hand"),
            orderedSlots,
        )
    }

    @Test
    fun `formatPlayerLook labels two-handed weapons as Two Handed at the very end`() {
        val charCatalog = InMemoryCharacterCatalogRepository()
        val race = charCatalog.getRace(1)!!
        val cls = charCatalog.getClass(1)!! // Warrior
        val player = PlayerCharacter(
            sessionId = "s2",
            name = "Kael",
            race = race,
            charClass = cls,
            baseStats = PrimaryStats(strength = 75, intellect = 45, willpower = 50, agility = 55, health = 60, charm = 40),
            level = 3,
            currentHp = 25,
            maxHp = 50,
            currentMana = 0,
            maxMana = 0,
        )

        val catalog = InMemoryItemCatalogRepository()
        player.equipped[WearSlot.WEAPON.slotId] = catalog.createInstance(40)!! // hunting shortbow (two-handed)
        player.equipped[WearSlot.HEAD.slotId] = catalog.createInstance(17)!! // iron helm

        val result = PlayerLookFormatter.formatPlayerLook(player)
        assertTrue(result.descriptionParagraph.contains("moderately wounded"))
        assertEquals(listOf("Head", "Two Handed"), result.equipmentLines.map { it.slotLabel })
    }
}
