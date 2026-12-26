package com.mudreimagined.features.items

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PlayerCharacter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultContainerService] covering `put <item> in <bag>`,
 * `get <item> from <bag>`, `look in <bag>`, weight capacity limits, and encumbrance accuracy.
 */
class ContainerServiceTest {

    companion object {
        private const val TEST_SESSION_ID = "container-sess-1"
        private const val POUCH_CAPACITY_WEIGHT = 60
        private const val BACKPACK_ITEM_ID = 40
        private const val POUCH_ITEM_ID = 41
        private const val POTION_ITEM_ID = 21
        private const val CHAINMAIL_ITEM_ID = 12 // weight = 110 (exceeds pouch capacity 60)
        private const val TORCH_ITEM_ID = 20 // weight = 12
    }

    private val itemCatalog = InMemoryItemCatalogRepository()
    private val characterCatalog = InMemoryCharacterCatalogRepository()
    private val containerService: ContainerService = DefaultContainerService()

    private fun createTestPlayer(): PlayerCharacter {
        val race = characterCatalog.getRace(InMemoryCharacterCatalogRepository.RACE_ID_HUMAN)!!
        val cls = characterCatalog.getClass(1)!!
        return PlayerCharacter(
            sessionId = TEST_SESSION_ID,
            name = "Packrat",
            race = race,
            charClass = cls,
            baseStats = race.minStats,
            currentHp = 50,
            maxHp = 50,
            currentMana = 0,
            maxMana = 0,
            totalCopper = 0L,
        )
    }

    /**
     * Verifies put, inspect, and get lifecycle preserves total character encumbrance accurately.
     */
    @Test
    fun `put, inspect, and get manage container contents and preserve accurate encumbrance`() {
        val player = createTestPlayer()
        val pouch = itemCatalog.createInstance(POUCH_ITEM_ID)!! // weight 5, capacity 60
        val potion = itemCatalog.createInstance(POTION_ITEM_ID)!! // weight 8
        val torch = itemCatalog.createInstance(TORCH_ITEM_ID)!! // weight 12
        player.inventory.addAll(listOf(pouch, potion, torch))

        val initialEncumbrance = CharacterFormulas.calculateCurrentEncumbrance(player)
        assertEquals(5 + 8 + 12, initialEncumbrance)

        val putPotion = containerService.putInContainer(player, "minor healing potion", "belt pouch")
        assertTrue(putPotion.isSuccess)
        assertEquals(8, putPotion.getOrThrow().containerUsedWeight)
        assertEquals(POUCH_CAPACITY_WEIGHT, putPotion.getOrThrow().containerCapacityWeight)
        assertEquals(initialEncumbrance, putPotion.getOrThrow().playerEncumbrance)
        assertEquals(2, player.inventory.size)

        val putTorch = containerService.putInContainer(player, "torch", "pouch")
        assertTrue(putTorch.isSuccess)
        assertEquals(20, putTorch.getOrThrow().containerUsedWeight)
        assertEquals(initialEncumbrance, putTorch.getOrThrow().playerEncumbrance)

        val inspect = containerService.inspectContainer(player, "belt pouch")
        assertTrue(inspect.isSuccess)
        assertEquals(2, inspect.getOrThrow().contents.size)
        assertEquals(20, inspect.getOrThrow().usedWeight)

        val getPotion = containerService.getFromContainer(player, "healing potion", "belt pouch")
        assertTrue(getPotion.isSuccess)
        assertEquals(12, getPotion.getOrThrow().containerUsedWeight)
        assertEquals(initialEncumbrance, getPotion.getOrThrow().playerEncumbrance)
        assertTrue(player.inventory.any { it.instanceId == potion.instanceId })
    }

    /**
     * Verifies container weight capacity limits reject items that would overflow the bag.
     */
    @Test
    fun `putInContainer rejects items exceeding remaining container weight capacity`() {
        val player = createTestPlayer()
        val pouch = itemCatalog.createInstance(POUCH_ITEM_ID)!! // capacity 60
        val chainmail = itemCatalog.createInstance(CHAINMAIL_ITEM_ID)!! // weight 110
        player.inventory.addAll(listOf(pouch, chainmail))

        val result = containerService.putInContainer(player, "chainmail hauberk", "belt pouch")
        assertTrue(result.isFailure)
        assertTrue(pouch.contents.isEmpty())
        assertEquals(2, player.inventory.size)
    }

    /**
     * Verifies players can store/retrieve items in worn containers and cannot put a bag inside itself.
     */
    @Test
    fun `container service supports equipped containers and prevents self-nesting`() {
        val player = createTestPlayer()
        val backpack = itemCatalog.createInstance(BACKPACK_ITEM_ID)!! // weight 15, capacity 200
        val potion = itemCatalog.createInstance(POTION_ITEM_ID)!! // weight 8
        player.equipped[WearSlot.BACK.slotId] = backpack
        player.inventory.add(potion)

        val putResult = containerService.putInContainer(player, "minor healing potion", "leather backpack")
        assertTrue(putResult.isSuccess)
        assertEquals(15 + 8, CharacterFormulas.calculateCurrentEncumbrance(player))

        // Put another backpack in inventory and test self-nesting refusal
        val secondPack = itemCatalog.createInstance(POUCH_ITEM_ID)!!
        player.inventory.add(secondPack)
        val selfNest = containerService.putInContainer(player, "belt pouch", "belt pouch")
        assertTrue(selfNest.isFailure)

        // Non-container item cannot be used as a bag
        val nonBag = itemCatalog.createInstance(TORCH_ITEM_ID)!!
        player.inventory.add(nonBag)
        assertTrue(containerService.inspectContainer(player, "torch").isFailure)
    }
}
