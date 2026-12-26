package com.mudreimagined.features.combat

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.ItemTemplate
import com.mudreimagined.features.items.ItemType
import com.mudreimagined.features.items.WearSlot
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.config.RealmGameplayConfig
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [CorpseService] (F-024) covering death gear piling, loyal/non-droppable item
 * exemption, nearest graveyard respawn, decomposition stages and despawn timer, PvE vs PvP
 * corpse loot protection, and corpse password / reclaim flows.
 */
class CorpseServiceTest {

    companion object {
        private const val START_EPOCH_MS = 1_000_000L
        private const val DECOMPOSE_SECONDS = 300L
        private const val MILLIS_PER_SECOND = 1_000L
        private const val OWNER_SESSION = "owner-sess"
        private const val OTHER_SESSION = "other-sess"
        private const val ALLY_SESSION = "ally-sess"
        private const val DEATH_ROOM_ID = "1/100"
        private const val HALLWAY_ROOM_ID = "1/101"
        private const val GRAVEYARD_ROOM_ID = "1/102"
        private const val FALLBACK_ROOM_ID = "1/1382"
        private const val CARRIED_COPPER = 450L
        private const val CORPSE_PASSWORD = "silvermere-secret"
    }

    private class FakeWorldRepository(
        private val rooms: Map<String, RoomData>,
    ) : WorldRepository {
        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> {
            val q = query.lowercase()
            return rooms.values.filter {
                it.name.lowercase().contains(q) || it.biome.lowercase().contains(q)
            }.take(maxResults)
        }
    }

    private fun buildWorldWithGraveyard(): WorldRepository {
        val deathRoom = RoomData(
            id = DEATH_ROOM_ID,
            mapNumber = 1,
            roomNumber = 100,
            name = "Goblin Cavern",
            biome = "dungeon",
            light = 0,
            shopId = 0,
            npcId = 0,
            entities = emptyList(),
            exits = mapOf("n" to RoomExitData("n", HALLWAY_ROOM_ID, 1, isDoor = false)),
        )
        val hallway = RoomData(
            id = HALLWAY_ROOM_ID,
            mapNumber = 1,
            roomNumber = 101,
            name = "Quiet Path",
            biome = "road",
            light = 0,
            shopId = 0,
            npcId = 0,
            entities = emptyList(),
            exits = mapOf(
                "s" to RoomExitData("s", DEATH_ROOM_ID, 1, isDoor = false),
                "e" to RoomExitData("e", GRAVEYARD_ROOM_ID, 1, isDoor = false),
            ),
        )
        val graveyard = RoomData(
            id = GRAVEYARD_ROOM_ID,
            mapNumber = 1,
            roomNumber = 102,
            name = "Silvermere Graveyard",
            biome = "graveyard",
            light = 0,
            shopId = 0,
            npcId = 0,
            entities = emptyList(),
            exits = mapOf("w" to RoomExitData("w", HALLWAY_ROOM_ID, 1, isDoor = false)),
        )
        return FakeWorldRepository(
            mapOf(
                DEATH_ROOM_ID to deathRoom,
                HALLWAY_ROOM_ID to hallway,
                GRAVEYARD_ROOM_ID to graveyard,
            ),
        )
    }

    private fun createCharacterService(): DefaultCharacterService {
        val bus = InMemoryMessageBus()
        return DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
    }

    /**
     * Verifies death piles all non-loyal equipped & inventory gear + coins onto the corpse,
     * keeps `isLoyal` and `isNotDroppable` items on the player, applies life/XP penalties,
     * and respawns the player at the nearest graveyard room.
     */
    @Test
    fun `handlePlayerDeath drops non-loyal gear and coins, retains loyal items, and respawns at nearest graveyard`() {
        val charService = createCharacterService()
        val itemCatalog = InMemoryItemCatalogRepository()
        val player = charService.getOrCreateCharacter(OWNER_SESSION)
        player.roomId = DEATH_ROOM_ID
        player.deathRoomId = FALLBACK_ROOM_ID
        player.totalCopper = CARRIED_COPPER
        player.level = 2
        val lvl2Floor = CharacterFormulas.getTotalExpForLevel(2, player.race, player.charClass)
        player.experience = lvl2Floor + 500L
        val initialLives = player.lives

        // Equip a loyal ring and place a non-droppable quest item in inventory alongside normal loot
        val loyalRing = itemCatalog.createInstance(45)!! // isLoyal = true
        val questKey = ItemInstance(
            template = ItemTemplate(
                id = 999,
                name = "bound sanctuary key",
                description = "Cannot be dropped.",
                itemType = ItemType.KEY,
                isNotDroppable = true,
            ),
        )
        val normalPotion = itemCatalog.createInstance(21)!!
        player.equipped[WearSlot.FINGER.slotId] = loyalRing
        player.inventory.add(questKey)
        player.inventory.add(normalPotion)

        val repo = InMemoryCorpseRepository()
        val service = CorpseService(
            corpseRepository = repo,
            worldRepository = buildWorldWithGraveyard(),
            realmConfig = RealmGameplayConfig(corpseDecompositionSeconds = DECOMPOSE_SECONDS),
            clockMs = { START_EPOCH_MS },
        )

        val result = service.handlePlayerDeath(player)

        assertEquals(DEATH_ROOM_ID, result.corpse.roomId)
        assertEquals(GRAVEYARD_ROOM_ID, result.respawnRoomId)
        assertEquals(GRAVEYARD_ROOM_ID, player.roomId)
        assertEquals(0L, player.totalCopper)
        assertEquals(CARRIED_COPPER, result.corpse.copper)
        assertEquals(initialLives - 1, player.lives)
        assertEquals(50L, result.experienceLost)
        assertEquals(lvl2Floor + 450L, player.experience)

        // Loyal & non-droppable items stayed on the player
        assertEquals(loyalRing, player.equipped[WearSlot.FINGER.slotId])
        assertTrue(player.inventory.any { it.instanceId == questKey.instanceId })
        assertFalse(player.inventory.any { it.instanceId == normalPotion.instanceId })

        // Normal gear moved onto the corpse
        assertTrue(result.corpse.items.any { it.instanceId == normalPotion.instanceId })
        assertFalse(result.corpse.items.any { it.instanceId == loyalRing.instanceId })
        assertFalse(result.corpse.items.any { it.instanceId == questKey.instanceId })
    }

    /**
     * Verifies nearest graveyard lookup safely falls back to `player.deathRoomId` when
     * no graveyard exists in the world repository.
     */
    @Test
    fun `findNearestGraveyardRoom falls back to player deathRoomId when no graveyard exists`() {
        val repo = InMemoryCorpseRepository()
        val emptyWorld = FakeWorldRepository(emptyMap())
        val service = CorpseService(
            corpseRepository = repo,
            worldRepository = emptyWorld,
            realmConfig = RealmGameplayConfig(),
        )

        assertEquals(FALLBACK_ROOM_ID, service.findNearestGraveyardRoom(DEATH_ROOM_ID, FALLBACK_ROOM_ID))
    }

    /**
     * Verifies corpses progress through FRESH -> DECAYING -> SKELETAL -> DESPAWNED
     * according to `RealmGameplayConfig.corpseDecompositionSeconds` and despawn cleanly.
     */
    @Test
    fun `processDecompositionTick advances corpse stages and despawns at expiry`() = runBlocking {
        var nowMs = START_EPOCH_MS
        val charService = createCharacterService()
        val player = charService.getOrCreateCharacter(OWNER_SESSION)
        player.roomId = DEATH_ROOM_ID

        val bus = InMemoryMessageBus()
        val repo = InMemoryCorpseRepository()
        val service = CorpseService(
            corpseRepository = repo,
            worldRepository = buildWorldWithGraveyard(),
            realmConfig = RealmGameplayConfig(corpseDecompositionSeconds = DECOMPOSE_SECONDS),
            terminal = TerminalEmitter(bus),
            clockMs = { nowMs },
        )

        val deathResult = service.handlePlayerDeath(player)
        val corpseId = deathResult.corpse.corpseId
        assertEquals(CorpseDecompositionStage.FRESH, repo.findById(corpseId)!!.stage)

        // Advance to 1/3 -> DECAYING
        nowMs = START_EPOCH_MS + (DECOMPOSE_SECONDS / 3L) * MILLIS_PER_SECOND
        val tick1 = service.processDecompositionTick(nowMs)
        assertEquals(1, tick1.stageTransitions.size)
        assertEquals(CorpseDecompositionStage.DECAYING, repo.findById(corpseId)!!.stage)
        assertTrue(tick1.despawnedCorpses.isEmpty())

        // Advance to 2/3 -> SKELETAL
        nowMs = START_EPOCH_MS + ((DECOMPOSE_SECONDS * 2L) / 3L) * MILLIS_PER_SECOND
        val tick2 = service.processDecompositionTick(nowMs)
        assertEquals(CorpseDecompositionStage.SKELETAL, repo.findById(corpseId)!!.stage)
        assertTrue(tick2.despawnedCorpses.isEmpty())

        // Advance to full decomposition -> DESPAWNED and removed
        nowMs = START_EPOCH_MS + DECOMPOSE_SECONDS * MILLIS_PER_SECOND
        val tick3 = service.processDecompositionTick(nowMs)
        assertEquals(1, tick3.despawnedCorpses.size)
        assertEquals(CorpseDecompositionStage.DESPAWNED, tick3.despawnedCorpses.first().stage)
        assertNull(repo.findById(corpseId))
    }

    /**
     * Verifies PvE loot protection blocks non-owners from looting another player's corpse,
     * allows the owner and authorized allies, and PvP realms allow non-owner looting.
     */
    @Test
    fun `PvE loot protection blocks non-owners while allowing owner, authorized allies, and PvP looting`() {
        val charService = createCharacterService()
        val owner = charService.getOrCreateCharacter(OWNER_SESSION)
        val stranger = charService.getOrCreateCharacter(OTHER_SESSION)
        val ally = charService.getOrCreateCharacter(ALLY_SESSION)
        owner.roomId = DEATH_ROOM_ID
        stranger.roomId = DEATH_ROOM_ID
        ally.roomId = DEATH_ROOM_ID
        owner.totalCopper = CARRIED_COPPER

        // PvE realm with loot protection enabled
        val pveRepo = InMemoryCorpseRepository()
        val pveService = CorpseService(
            corpseRepository = pveRepo,
            worldRepository = buildWorldWithGraveyard(),
            realmConfig = RealmGameplayConfig(pvpEnabled = false, corpseLootProtection = true),
            clockMs = { START_EPOCH_MS },
        )
        val pveCorpse = pveService.handlePlayerDeath(owner).corpse

        // Stranger is blocked on PvE
        val deniedLoot = pveService.lootCopperFromCorpse(stranger, pveCorpse.corpseId)
        assertIs<CorpseLootResult.Denied>(deniedLoot)

        // Authorized ally is permitted
        assertTrue(pveService.authorizeLooter(OWNER_SESSION, pveCorpse.corpseId, ALLY_SESSION))
        val allyLoot = pveService.lootCopperFromCorpse(ally, pveCorpse.corpseId)
        assertIs<CorpseLootResult.Success>(allyLoot)
        assertEquals(CARRIED_COPPER, allyLoot.copper)

        // PvP realm permits non-owner looting
        val owner2 = charService.getOrCreateCharacter("pvp-owner")
        owner2.roomId = DEATH_ROOM_ID
        owner2.totalCopper = 200L
        val pvpRepo = InMemoryCorpseRepository()
        val pvpService = CorpseService(
            corpseRepository = pvpRepo,
            worldRepository = buildWorldWithGraveyard(),
            realmConfig = RealmGameplayConfig(pvpEnabled = true, corpseLootProtection = true),
            clockMs = { START_EPOCH_MS },
        )
        val pvpCorpse = pvpService.handlePlayerDeath(owner2).corpse
        val pvpLoot = pvpService.lootCopperFromCorpse(stranger, pvpCorpse.corpseId)
        assertIs<CorpseLootResult.Success>(pvpLoot)
        assertEquals(200L, pvpLoot.copper)
    }

    /**
     * Verifies corpse password protection and corpse reclaim restore remaining items and coins
     * before decomposition completes, and reject wrong passwords or post-despawn reclaims.
     */
    @Test
    fun `setCorpsePassword and reclaimCorpse enforce password and restore remaining gear`() = runBlocking {
        var nowMs = START_EPOCH_MS
        val charService = createCharacterService()
        val itemCatalog = InMemoryItemCatalogRepository()
        val owner = charService.getOrCreateCharacter(OWNER_SESSION)
        owner.roomId = DEATH_ROOM_ID
        owner.totalCopper = CARRIED_COPPER
        val potion = itemCatalog.createInstance(21)!!
        owner.inventory.add(potion)

        val repo = InMemoryCorpseRepository()
        val service = CorpseService(
            corpseRepository = repo,
            worldRepository = buildWorldWithGraveyard(),
            realmConfig = RealmGameplayConfig(corpseDecompositionSeconds = DECOMPOSE_SECONDS),
            clockMs = { nowMs },
        )

        val corpse = service.handlePlayerDeath(owner).corpse
        assertTrue(service.setCorpsePassword(OWNER_SESSION, corpse.corpseId, CORPSE_PASSWORD))

        // Return owner to death room to reclaim
        owner.roomId = DEATH_ROOM_ID

        // Missing or wrong password is denied
        assertIs<CorpseReclaimResult.Denied>(service.reclaimCorpse(owner, corpse.corpseId, password = null))
        assertIs<CorpseReclaimResult.Denied>(service.reclaimCorpse(owner, corpse.corpseId, password = "wrong-pass"))

        // Correct password reclaims all remaining items & coins and removes corpse
        val reclaimed = service.reclaimCorpse(owner, corpse.corpseId, password = CORPSE_PASSWORD)
        val success = assertIs<CorpseReclaimResult.Success>(reclaimed)
        assertEquals(CARRIED_COPPER, success.restoredCopper)
        assertEquals(CARRIED_COPPER, owner.totalCopper)
        assertTrue(owner.inventory.any { it.instanceId == potion.instanceId })
        assertNull(repo.findById(corpse.corpseId))

        // Reclaiming again fails as not found
        assertIs<CorpseReclaimResult.NotFound>(service.reclaimCorpse(owner, corpse.corpseId, password = CORPSE_PASSWORD))
    }
}
