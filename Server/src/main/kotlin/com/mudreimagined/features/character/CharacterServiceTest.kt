package com.mudreimagined.features.character

import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.WearSlot
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultCharacterService] using in-memory catalog repositories and message bus.
 */
class CharacterServiceTest {

    companion object {
        private const val FIRST_SESSION_ID = "char-sess-1"
        private const val SECOND_SESSION_ID = "char-sess-2"
        private const val CUSTOM_CHARACTER_NAME = "Valen"
        private const val MAGE_CLASS_ID = 3
        private const val HUMAN_RACE_ID = 1
        private const val TWO_HANDED_AXE_ITEM_ID = 7
        private const val BUCKLER_ITEM_ID = 13
        private const val TORCH_ITEM_ID = 20
        private const val MINOR_HEAL_POTION_ITEM_ID = 21
        private const val MANA_DRAUGHT_ITEM_ID = 23
        private const val ANTIDOTE_ITEM_ID = 24
        private const val FIREBALL_SCROLL_ITEM_ID = 30
        private const val FIREBALL_SPELL_ID = 3
        private const val DAMAGED_HP_OFFSET = 10
        private const val SPENT_MANA_OFFSET = 5
        private const val SAMPLE_POISON_LEVEL = 4
        private const val LEVEL_TWO = 2
        private const val EXPECTED_CHARACTER_STATE_EVENT = "character.state"
        private const val EVENT_TIMEOUT_MS = 2_000L
    }

    /**
     * Builds a fresh [DefaultCharacterService] backed by in-memory catalogs and message bus.
     */
    private fun createService(): Pair<DefaultCharacterService, InMemoryMessageBus> {
        val bus = InMemoryMessageBus()
        val service = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        return service to bus
    }

    /**
     * Verifies session creation, lookup by exact or prefix name, reroll preserving room, and removal.
     */
    @Test
    fun `getOrCreateCharacter, findByName, createOrReroll, and removeSession manage session lifecycle`() {
        val (service, _) = createService()

        val first = service.getOrCreateCharacter(FIRST_SESSION_ID)
        val second = service.getOrCreateCharacter(SECOND_SESSION_ID)
        assertEquals("Aldric", first.name)
        assertNotNull(service.findByName("aldric"))
        assertNotNull(service.findByName("Ald"))
        assertNull(service.findByName("   "))
        assertEquals(2, service.allCharacters().size)

        first.roomId = "1/1383"
        val rerolled = service.createOrReroll(
            sessionId = FIRST_SESSION_ID,
            name = CUSTOM_CHARACTER_NAME,
            raceId = HUMAN_RACE_ID,
            classId = MAGE_CLASS_ID,
            lawful = false,
        )
        assertEquals(CUSTOM_CHARACTER_NAME, rerolled.name)
        assertEquals("1/1383", rerolled.roomId)
        assertFalse(rerolled.isLawful)
        assertEquals(1, service.charactersInRoom("1/1383").size)

        service.removeSession(SECOND_SESSION_ID)
        assertNull(service.getCharacter(SECOND_SESSION_ID))
        assertEquals(second.sessionId, SECOND_SESSION_ID)
    }

    /**
     * Verifies equipping/unequipping items, two-handed vs off-hand slot conflicts, and lighting torches.
     */
    @Test
    fun `equipItem and unequipItem enforce two-handed conflicts and light sources`() {
        val (service, _) = createService()
        val itemCatalog = InMemoryItemCatalogRepository()
        val player = service.getOrCreateCharacter(FIRST_SESSION_ID)

        val buckler = itemCatalog.createInstance(BUCKLER_ITEM_ID)!!
        val battleAxe = itemCatalog.createInstance(TWO_HANDED_AXE_ITEM_ID)!!
        val torch = itemCatalog.createInstance(TORCH_ITEM_ID)!!
        val potion = itemCatalog.createInstance(MINOR_HEAL_POTION_ITEM_ID)!!
        player.inventory.addAll(listOf(buckler, battleAxe, torch, potion))

        // Equipping a non-wearable consumable must fail
        assertTrue(service.equipItem(player, "minor healing potion").isFailure)

        // Equip off-hand buckler, then equipping a two-handed weapon un-equips off-hand
        assertTrue(service.equipItem(player, "wooden buckler").isSuccess)
        assertEquals(buckler.instanceId, player.equipped[WearSlot.OFF_HAND.slotId]?.instanceId)

        assertTrue(service.equipItem(player, "battle axe").isSuccess)
        assertNull(player.equipped[WearSlot.OFF_HAND.slotId])
        assertEquals(battleAxe.instanceId, player.equipped[WearSlot.WEAPON.slotId]?.instanceId)

        // Equipping off-hand light source un-equips two-handed weapon and lights the torch
        assertTrue(service.equipItem(player, "torch").isSuccess)
        assertNull(player.equipped[WearSlot.WEAPON.slotId])
        assertTrue(torch.isLit)

        // Unequipping extinguishes the torch and returns it to inventory
        val unequipResult = service.unequipItem(player, "torch")
        assertTrue(unequipResult.isSuccess)
        assertFalse(torch.isLit)
        assertTrue(player.inventory.any { it.instanceId == torch.instanceId })
    }

    /**
     * Verifies consumables restore HP/Mana, cure poison, and scrolls teach new spells once.
     */
    @Test
    fun `useItem applies potion, antidote, and spell scroll effects`() {
        val (service, _) = createService()
        val itemCatalog = InMemoryItemCatalogRepository()
        val player = service.getOrCreateCharacter(FIRST_SESSION_ID)

        player.currentHp = (player.maxHp - DAMAGED_HP_OFFSET).coerceAtLeast(1)
        player.currentMana = (player.maxMana - SPENT_MANA_OFFSET).coerceAtLeast(0)
        player.poisonLevel = SAMPLE_POISON_LEVEL

        player.inventory.add(itemCatalog.createInstance(MINOR_HEAL_POTION_ITEM_ID)!!)
        player.inventory.add(itemCatalog.createInstance(MANA_DRAUGHT_ITEM_ID)!!)
        player.inventory.add(itemCatalog.createInstance(ANTIDOTE_ITEM_ID)!!)
        player.inventory.add(itemCatalog.createInstance(FIREBALL_SCROLL_ITEM_ID)!!)
        player.inventory.add(itemCatalog.createInstance(FIREBALL_SCROLL_ITEM_ID)!!)

        assertTrue(service.useItem(player, "minor healing potion").isSuccess)
        assertEquals(player.maxHp, player.currentHp)

        assertTrue(service.useItem(player, "mana crystal draught").isSuccess)
        assertEquals(player.maxMana, player.currentMana)

        assertTrue(service.useItem(player, "antidote vial").isSuccess)
        assertEquals(0, player.poisonLevel)

        assertTrue(service.useItem(player, "scroll of fireball").isSuccess)
        assertTrue(player.knownSpellIds.contains(FIREBALL_SPELL_ID))

        // Attempting to learn an already known spell from a duplicate scroll fails
        assertTrue(service.useItem(player, "scroll of fireball").isFailure)
    }

    /**
     * Verifies level-up training requires sufficient XP and increases level, HP, and CP.
     */
    @Test
    fun `trainLevelUp enforces experience requirement and advances character stats`() {
        val (service, _) = createService()
        val player = service.getOrCreateCharacter(FIRST_SESSION_ID)
        val initialMaxHp = player.maxHp

        assertTrue(service.trainLevelUp(player).isFailure)

        val neededExp = CharacterFormulas.getTotalExpForLevel(LEVEL_TWO, player.race, player.charClass)
        player.experience = neededExp

        val trainResult = service.trainLevelUp(player)
        assertTrue(trainResult.isSuccess)
        assertEquals(LEVEL_TWO, player.level)
        assertTrue(player.maxHp > initialMaxHp)
        assertEquals(player.maxHp, player.currentHp)
        assertTrue(player.characterPoints > 0)
    }

    /**
     * Verifies that [DefaultCharacterService.publishState] emits a scoped character.state envelope.
     */
    @Test
    fun `publishState emits character state protobuf to player session scope`() = runBlocking {
        val (service, bus) = createService()
        val player = service.getOrCreateCharacter(FIRST_SESSION_ID)
        val expectedScope = "session:$FIRST_SESSION_ID"

        val deferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                bus.subscribe(expectedScope).first()
            }
        }
        service.publishState(player)

        val envelope = deferred.await()
        assertEquals(EXPECTED_CHARACTER_STATE_EVENT, envelope.type)
        assertEquals(expectedScope, envelope.scope)
    }
}
