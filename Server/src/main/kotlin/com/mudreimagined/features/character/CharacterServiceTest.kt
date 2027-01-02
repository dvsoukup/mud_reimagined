package com.mudreimagined.features.character

import com.mudreimagined.features.authentication.ConfigurableProfanityFilter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.WearSlot
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultCharacterService] and [InMemoryCharacterCatalogRepository]
 * covering all 11 initial playable races, custom stat validation, appearance persistence,
 * profanity checks, equipment, consumables, and level-up progression.
 */
class CharacterServiceTest {

    companion object {
        private const val FIRST_SESSION_ID = "char-sess-1"
        private const val SECOND_SESSION_ID = "char-sess-2"
        private const val CUSTOM_CHARACTER_NAME = "Valen"
        private const val MAGE_CLASS_ID = 2
        private const val PALADIN_CLASS_ID = 6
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
        private const val EXPECTED_INITIAL_RACE_COUNT = 11
        private val TEST_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000042")
        private val PERSISTED_PLAYER_ID = UUID.fromString("00000000-0000-0000-0000-000000000700")
    }

    /**
     * In-memory fake [PlayerRepository] for testing persistence hooks and DB-unavailable fallback.
     */
    private class FakePlayerRepository(private val failOnCreate: Boolean = false) : PlayerRepository {
        val createdPlayers = mutableListOf<PersistedPlayer>()

        override fun findById(playerId: UUID, realmId: Int?, realmSchema: String?): PersistedPlayer? = createdPlayers.firstOrNull { it.id == playerId }

        override fun findByAccountId(accountId: UUID, realmId: Int?, realmSchema: String?): List<PersistedPlayer> =
            createdPlayers.filter { it.accountId == accountId }

        override fun createPlayer(player: PersistedPlayer, realmId: Int?, realmSchema: String?): Result<PersistedPlayer> {
            if (failOnCreate) {
                throw IllegalStateException("Simulated database outage")
            }
            val assignedId = if (createdPlayers.isEmpty()) PERSISTED_PLAYER_ID else UUID.randomUUID()
            val saved = player.copy(id = assignedId)
            createdPlayers.add(saved)
            return Result.success(saved)
        }

        override fun savePlayerRuntimeState(update: PlayerRuntimeStateUpdate, realmSchema: String?) {
            val idx = createdPlayers.indexOfFirst { it.id == update.playerId }
            if (idx < 0) return
            val existing = createdPlayers[idx]
            createdPlayers[idx] = existing.copy(
                level = update.level,
                experience = update.experience,
                currentHp = update.currentHp,
                hpRollSum = update.hpRollSum,
                currentMana = update.currentMana,
                maxMana = update.maxMana,
                mapId = update.mapId,
                roomId = update.roomId,
                lives = update.lives,
                characterPoints = update.characterPoints,
                alignment = update.alignment,
                kills = update.kills,
                stats = update.stats,
                knownSpellIds = update.knownSpellIds,
                currencies = if (update.totalCopper > 0L) mapOf("copper" to update.totalCopper) else emptyMap(),
                settings = existing.settings + mapOf(
                    "last_room_id" to PlayerSetting("last_room_id", "${update.mapId}/${update.roomId}", "string"),
                    "items_initialized" to PlayerSetting("items_initialized", "true", "boolean"),
                ),
                inventoryItems = update.inventoryItems,
            )
        }

        override fun upsertSetting(playerId: UUID, key: String, value: String, valueType: String, realmSchema: String?) = Unit
        override fun upsertCharacteristic(playerId: UUID, key: String, value: String, realmSchema: String?) = Unit
        override fun upsertStat(playerId: UUID, statKey: String, baseValue: Int, realmSchema: String?) = Unit
        override fun addKnownSpell(playerId: UUID, spellId: Int, realmSchema: String?) = Unit
        override fun setCurrency(playerId: UUID, currencyType: String, amount: Long, realmSchema: String?) = Unit
    }

    /**
     * Builds a fresh [DefaultCharacterService] backed by in-memory catalogs and message bus.
     */
    private fun createService(
        playerRepository: PlayerRepository? = null,
    ): Pair<DefaultCharacterService, InMemoryMessageBus> {
        val bus = InMemoryMessageBus()
        val service = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
            profanityFilter = ConfigurableProfanityFilter(),
            playerRepository = playerRepository,
        )
        return service to bus
    }

    /**
     * Verifies all 11 initial playable races exist with valid stat bounds and non-zero CP pools.
     */
    @Test
    fun `catalog contains all 11 initial playable races with valid stat bounds`() {
        val catalog = InMemoryCharacterCatalogRepository()
        val races = catalog.allRaces()
        assertEquals(EXPECTED_INITIAL_RACE_COUNT, races.size)

        val expectedNames = listOf(
            "Human", "Elf", "Half-Elf", "Orc", "Ogre", "Night-Elf",
            "Gnome", "Dwarf", "Gaunt-One", "Nekojin", "Half-Orc",
        )
        for (raceName in expectedNames) {
            val race = catalog.findRace(raceName)
            assertNotNull(race, "Expected race '$raceName' to be defined in catalog")
            assertTrue(race.maxStats.strength > race.minStats.strength)
            assertTrue(race.maxStats.intellect > race.minStats.intellect)
            assertTrue(race.maxStats.willpower > race.minStats.willpower)
            assertTrue(race.maxStats.agility > race.minStats.agility)
            assertTrue(race.maxStats.health > race.minStats.health)
            assertTrue(race.maxStats.charm > race.minStats.charm)
            assertTrue(race.baseCp > 0)
        }
    }

    /**
     * Verifies custom stat allocation validates min/max bounds and race CP pool,
     * preserves leftover CP, applies appearance, persists to PlayerRepository, and blocks profanity.
     */
    @Test
    fun `createOrReroll validates custom stats, profanity, appearance, and persistence`() {
        val fakeRepo = FakePlayerRepository()
        val (service, _) = createService(playerRepository = fakeRepo)
        val catalog = InMemoryCharacterCatalogRepository()
        val nekojins = catalog.findRace("Nekojin")!!

        // Offensive character name is rejected
        assertFailsWith<IllegalArgumentException> {
            service.createOrReroll(
                sessionId = FIRST_SESSION_ID,
                name = "Sh1tLord",
                raceId = nekojins.id,
                classId = MAGE_CLASS_ID,
                lawful = false,
            )
        }

        // Stat below race minimum fails
        val belowMin = nekojins.minStats.copy(strength = nekojins.minStats.strength - 1)
        assertFailsWith<IllegalArgumentException> {
            service.createOrReroll(
                sessionId = FIRST_SESSION_ID,
                name = "Kira",
                raceId = nekojins.id,
                classId = MAGE_CLASS_ID,
                lawful = false,
                customStats = belowMin,
            )
        }

        // Spending more than race baseCp fails
        val overBudget = nekojins.minStats.copy(agility = nekojins.minStats.agility + nekojins.baseCp + 1)
        assertFailsWith<IllegalArgumentException> {
            service.createOrReroll(
                sessionId = FIRST_SESSION_ID,
                name = "Kira",
                raceId = nekojins.id,
                classId = MAGE_CLASS_ID,
                lawful = false,
                customStats = overBudget,
            )
        }

        // Valid custom stats spending 20 of Nekojin's 34 CP leaves 14 unspent CP
        val validCustomStats = nekojins.minStats.copy(
            agility = nekojins.minStats.agility + 12,
            intellect = nekojins.minStats.intellect + 8,
        )
        val appearance = CharacterAppearance(
            gender = "female",
            hairStyle = "braided",
            hairColor = "silver",
            eyeColor = "amber",
            skinTone = "tawny",
            build = "lithe",
        )

        val created = service.createOrReroll(
            sessionId = FIRST_SESSION_ID,
            name = "Kira Moonclaw",
            raceId = nekojins.id,
            classId = MAGE_CLASS_ID,
            lawful = true,
            customStats = validCustomStats,
            appearance = appearance,
            accountId = TEST_ACCOUNT_ID,
        )

        assertEquals("Kira Moonclaw", created.name)
        assertEquals("Nekojin", created.race.name)
        assertEquals(validCustomStats, created.baseStats)
        // agility +12 costs 10*1 + 2*2 = 14 CP; intellect +8 costs 8*1 = 8 CP -> 22 CP total
        assertEquals(nekojins.baseCp - 22, created.characterPoints)
        assertEquals(appearance, created.appearance)
        assertEquals(DefaultCharacterService.SPAWN_ROOM_ID, created.roomId)
        assertEquals(PERSISTED_PLAYER_ID, created.persistedPlayerId)
        assertEquals(1, fakeRepo.createdPlayers.size)
        assertEquals("silver", fakeRepo.createdPlayers.first().characteristics[CharacterAppearance.KEY_HAIR_COLOR])
        assertEquals("lithe", fakeRepo.createdPlayers.first().characteristics[CharacterAppearance.KEY_BUILD])
    }

    /**
     * Verifies character creation gracefully falls back to in-memory play if PostgreSQL is unavailable.
     */
    @Test
    fun `createOrReroll falls back gracefully when player repository throws`() {
        val failingRepo = FakePlayerRepository(failOnCreate = true)
        val (service, _) = createService(playerRepository = failingRepo)

        val created = service.createOrReroll(
            sessionId = FIRST_SESSION_ID,
            name = "OfflineHero",
            raceId = HUMAN_RACE_ID,
            classId = MAGE_CLASS_ID,
            lawful = false,
            accountId = TEST_ACCOUNT_ID,
        )

        assertEquals("OfflineHero", created.name)
        assertNull(created.persistedPlayerId)
        assertEquals(DefaultCharacterService.SPAWN_ROOM_ID, created.roomId)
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
        assertEquals(DefaultCharacterService.SPAWN_ROOM_ID, rerolled.roomId)
        assertFalse(rerolled.isLawful)
        assertEquals(2, service.charactersInRoom(DefaultCharacterService.SPAWN_ROOM_ID).size)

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
        // Ensure strength meets battle axe strReq (70)
        player.baseStats = player.baseStats.copy(strength = 75)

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

        // Equipping a two-handed weapon un-equips off-hand
        assertTrue(service.equipItem(player, "battle axe").isSuccess)
        assertNull(player.equipped[WearSlot.OFF_HAND.slotId])
        assertEquals(battleAxe.instanceId, player.equipped[WearSlot.WEAPON.slotId]?.instanceId)

        // Cannot equip an off-hand item while wielding a two-handed weapon
        assertTrue(service.equipItem(player, "torch").isFailure)
        assertNull(player.equipped[WearSlot.OFF_HAND.slotId])
        assertEquals(battleAxe.instanceId, player.equipped[WearSlot.WEAPON.slotId]?.instanceId)

        // Once the two-handed weapon is removed, off-hand can be equipped again and lights the torch
        assertTrue(service.unequipItem(player, "battle axe").isSuccess)
        assertNull(player.equipped[WearSlot.WEAPON.slotId])
        assertTrue(service.equipItem(player, "torch").isSuccess)
        assertTrue(torch.isLit)

        // Unequipping extinguishes the torch and returns it to inventory
        val unequipResult = service.unequipItem(player, "torch")
        assertTrue(unequipResult.isSuccess)
        assertFalse(torch.isLit)
        assertTrue(player.inventory.any { it.instanceId == torch.instanceId })
    }

    /**
     * Verifies multi-slot rings (finger_left/finger_right), multi-slot wrists (wrist_left/wrist_right),
     * and enforcement of strReq, allowedClassIds, and allowedRaceIds on equip.
     */
    @Test
    fun `equipItem supports dual finger and wrist slots and enforces stat, class, and race restrictions`() {
        val (service, _) = createService()
        val itemCatalog = InMemoryItemCatalogRepository()
        val player = service.getOrCreateCharacter(FIRST_SESSION_ID) // Human (1) Paladin (6), STR=60

        val ring1 = itemCatalog.createInstance(19)!! // silver ring of warding
        val ring2 = itemCatalog.createInstance(63)!! // emerald signet ring
        val bracer1 = itemCatalog.createInstance(62)!! // bronze bracer
        val bracer2 = itemCatalog.createInstance(62)!! // bronze bracer
        val heavyAxe = itemCatalog.createInstance(TWO_HANDED_AXE_ITEM_ID)!! // strReq = 70
        val mageOnlyRobe = com.mudreimagined.features.items.ItemInstance(
            template = com.mudreimagined.features.items.ItemTemplate(
                id = 901,
                name = "archmage vestment",
                description = "Mage-only vestment.",
                itemType = com.mudreimagined.features.items.ItemType.ARMOR,
                wearSlot = WearSlot.TORSO,
                allowedClassIds = setOf(MAGE_CLASS_ID),
            ),
        )
        val elfOnlyHelm = com.mudreimagined.features.items.ItemInstance(
            template = com.mudreimagined.features.items.ItemTemplate(
                id = 902,
                name = "elven circlet",
                description = "Elf-only circlet.",
                itemType = com.mudreimagined.features.items.ItemType.ARMOR,
                wearSlot = WearSlot.HEAD,
                allowedRaceIds = setOf(InMemoryCharacterCatalogRepository.RACE_ID_ELF),
            ),
        )

        player.inventory.addAll(listOf(ring1, ring2, bracer1, bracer2, heavyAxe, mageOnlyRobe, elfOnlyHelm))

        // Equipping two rings fills finger_left then finger_right without overwriting
        assertTrue(service.equipItem(player, "silver ring of warding").isSuccess)
        assertTrue(service.equipItem(player, "emerald signet ring").isSuccess)
        assertEquals(ring1.instanceId, player.equipped[WearSlot.SLOT_FINGER_LEFT]?.instanceId)
        assertEquals(ring2.instanceId, player.equipped[WearSlot.SLOT_FINGER_RIGHT]?.instanceId)

        // Equipping two wrist items fills wrist_left then wrist_right without overwriting
        assertTrue(service.equipItem(player, "bronze bracer").isSuccess)
        assertTrue(service.equipItem(player, "bronze bracer").isSuccess)
        assertEquals(bracer1.instanceId, player.equipped[WearSlot.SLOT_WRIST_LEFT]?.instanceId)
        assertEquals(bracer2.instanceId, player.equipped[WearSlot.SLOT_WRIST_RIGHT]?.instanceId)

        // Strength requirement failure (60 < 70)
        assertTrue(service.equipItem(player, "battle axe").isFailure)

        // Class restriction failure (Paladin != Mage)
        assertTrue(service.equipItem(player, "archmage vestment").isFailure)

        // Race restriction failure (Human != Elf)
        assertTrue(service.equipItem(player, "elven circlet").isFailure)
    }

    /**
     * Verifies consumables restore HP/Mana, cure poison, and scrolls teach new spells once.
     */
    @Test
    fun `useItem applies potion, antidote, and spell scroll effects`() {
        val (service, _) = createService()
        val itemCatalog = InMemoryItemCatalogRepository()
        val player = service.getOrCreateCharacter(FIRST_SESSION_ID)
        // Ensure strength meets battle axe strReq (70)
        player.baseStats = player.baseStats.copy(strength = 75)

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

    /**
     * Verifies that movement/teleport, HP/Mana, XP, kills, currency, and equipped/unequipped gear
     * are persisted on state updates and restored faithfully when re-entering the realm.
     */
    @Test
    fun `publishState persists room movement combat xp health and equipment across reload`() = runBlocking {
        val fakeRepo = FakePlayerRepository()
        val (service, _) = createService(playerRepository = fakeRepo)

        val created = service.createOrReroll(
            sessionId = FIRST_SESSION_ID,
            name = "Aldric",
            raceId = HUMAN_RACE_ID,
            classId = PALADIN_CLASS_ID,
            lawful = true,
            accountId = TEST_ACCOUNT_ID,
        )
        val playerId = created.persistedPlayerId!!

        // Simulate teleporting to another room, combat kills/XP/HP/Mana, gold, and unequipping weapon
        created.roomId = "2/415"
        created.experience = 1_250L
        created.kills = 4
        created.currentHp = (created.maxHp - 5).coerceAtLeast(1)
        created.currentMana = (created.maxMana - 3).coerceAtLeast(0)
        created.totalCopper = 987L

        val itemCatalog = InMemoryItemCatalogRepository()
        val sword = itemCatalog.createInstance(2)!!
        created.inventory.add(sword)
        assertTrue(service.equipItem(created, sword.template.name).isSuccess)
        val initialEquippedWeapon = created.equipped["weapon"]
        assertNotNull(initialEquippedWeapon)
        val unequipRes = service.unequipItem(created, initialEquippedWeapon!!.template.name)
        assertTrue(unequipRes.isSuccess)

        service.publishState(created)
        service.removeSession(FIRST_SESSION_ID)

        // Reload the character on a fresh session and assert all state was persisted
        val reloaded = service.loadExistingCharacter("session-relogin", accountId = TEST_ACCOUNT_ID, playerId = playerId).getOrThrow()
        assertEquals("2/415", reloaded.roomId)
        assertEquals(1_250L, reloaded.experience)
        assertEquals(4, reloaded.kills)
        assertEquals(created.currentHp, reloaded.currentHp)
        assertEquals(created.currentMana, reloaded.currentMana)
        assertEquals(987L, reloaded.totalCopper)
        assertNull(reloaded.equipped["weapon"])
        assertTrue(reloaded.inventory.any { it.template.id == initialEquippedWeapon.template.id })
    }

    @Test
    fun `equipItem and unequipItem immediately persist worn slot changes and populate item descriptions in proto`() {
        val fakeRepo = FakePlayerRepository()
        val (service, _) = createService(playerRepository = fakeRepo)

        val created = service.createOrReroll(
            sessionId = FIRST_SESSION_ID,
            name = "Bram",
            raceId = HUMAN_RACE_ID,
            classId = PALADIN_CLASS_ID,
            lawful = true,
            accountId = TEST_ACCOUNT_ID,
        )
        val playerId = created.persistedPlayerId!!

        val itemCatalog = InMemoryItemCatalogRepository()
        val bow = itemCatalog.createInstance(40)!! // hunting shortbow (two-handed)
        created.inventory.add(bow)

        // Equip must immediately persist the worn slot
        assertTrue(service.equipItem(created, bow.template.name).isSuccess)
        val persistedAfterEquip = fakeRepo.findById(playerId)!!
        assertTrue(persistedAfterEquip.inventoryItems.any { it.itemTemplateId == 40 && it.wornSlot == "weapon" })

        // toProto must include description and combat metadata
        val protoAfterEquip = service.toProto(created)
        val protoBow = protoAfterEquip.inventoryList.first { it.itemId == 40 }
        assertTrue(protoBow.equipped)
        assertEquals(bow.template.description, protoBow.description)
        assertEquals(bow.template.accuracy, protoBow.accuracy)
        assertEquals(bow.template.strReq, protoBow.strReq)
        assertTrue(protoBow.twoHanded)

        // Unequip must immediately clear the worn slot in persistence
        assertTrue(service.unequipItem(created, bow.template.name).isSuccess)
        val persistedAfterUnequip = fakeRepo.findById(playerId)!!
        assertTrue(persistedAfterUnequip.inventoryItems.any { it.itemTemplateId == 40 && it.wornSlot == null })
    }

    @Test
    fun `equipItem honors explicit right or left wrist and finger slot placement`() {
        val (service, _) = createService()
        val itemCatalog = InMemoryItemCatalogRepository()
        val player = service.getOrCreateCharacter(FIRST_SESSION_ID)

        val bracer = itemCatalog.createInstance(62)!! // bronze bracer
        val ring = itemCatalog.createInstance(19)!! // silver ring of warding
        player.inventory.addAll(listOf(bracer, ring))

        // Equipping directly to right wrist puts it on wrist_right even when wrist_left is empty
        assertTrue(service.equipItem(player, bracer.template.name, WearSlot.SLOT_WRIST_RIGHT).isSuccess)
        assertNull(player.equipped[WearSlot.SLOT_WRIST_LEFT])
        assertEquals(bracer.instanceId, player.equipped[WearSlot.SLOT_WRIST_RIGHT]?.instanceId)

        // Equipping directly to right finger puts it on finger_right even when finger_left is empty
        assertTrue(service.equipItem(player, ring.template.name, WearSlot.SLOT_FINGER_RIGHT).isSuccess)
        assertNull(player.equipped[WearSlot.SLOT_FINGER_LEFT])
        assertEquals(ring.instanceId, player.equipped[WearSlot.SLOT_FINGER_RIGHT]?.instanceId)
    }

    @Test
    fun `useItem reports already using when lighting an already-lit torch`() {
        val (service, _) = createService()
        val itemCatalog = InMemoryItemCatalogRepository()
        val player = service.getOrCreateCharacter(FIRST_SESSION_ID)

        val torch = itemCatalog.createInstance(TORCH_ITEM_ID)!!
        player.inventory.add(torch)

        assertTrue(service.useItem(player, "torch").isSuccess)
        assertTrue(torch.isLit)

        val secondUse = service.useItem(player, "torch")
        assertTrue(secondUse.isFailure)
        assertEquals("You're already using that item.", secondUse.exceptionOrNull()?.message)
    }
}
