package com.mudreimagined.features.realm

import com.mudreimagined.features.authentication.ConfigurableProfanityFilter
import com.mudreimagined.features.character.CharacterAppearance
import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PersistedPlayer
import com.mudreimagined.features.character.PlayerRepository
import com.mudreimagined.features.character.PlayerSetting
import com.mudreimagined.features.character.GrantedAbility
import com.mudreimagined.features.combat.CorpseService
import com.mudreimagined.features.combat.InMemoryCorpseRepository
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.config.RealmGameplayConfig
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RealmRulesetServiceTest {

    private val realmRepo = InMemoryRealmCatalogRepository()
    private val profanityFilter = ConfigurableProfanityFilter()
    private val rulesetService = DefaultRealmRulesetService(realmRepo, profanityFilter)

    @Test
    fun `initial realms contain Silvermere, Khazarad, and Rhuduar with canonical rulesets`() {
        val realms = realmRepo.allRealms()
        assertEquals(3, realms.size)

        val silvermere = realmRepo.getRealm(RealmCatalogRepository.REALM_ID_SILVERMERE)!!
        assertEquals("Silvermere", silvermere.name)
        assertEquals(PvpMode.NONE, silvermere.ruleset.pvpMode)
        assertTrue(silvermere.ruleset.chatCensored)
        assertFalse(silvermere.ruleset.corpseRobbingEnabled)
        assertTrue(silvermere.ruleset.canBuyLives)

        val khazarad = realmRepo.getRealm(RealmCatalogRepository.REALM_ID_KHAZARAD)!!
        assertEquals("Khazarad", khazarad.name)
        assertEquals(PvpMode.LEVEL_BRACKET, khazarad.ruleset.pvpMode)
        assertEquals(5, khazarad.ruleset.pvpLevelGap)
        assertFalse(khazarad.ruleset.chatCensored)
        assertFalse(khazarad.ruleset.corpseRobbingEnabled)
        assertTrue(khazarad.ruleset.canBuyLives)

        val rhuduar = realmRepo.getRealm(RealmCatalogRepository.REALM_ID_RHUDUAR)!!
        assertEquals("Rhuduar", rhuduar.name)
        assertEquals(PvpMode.UNCAPPED, rhuduar.ruleset.pvpMode)
        assertFalse(rhuduar.ruleset.chatCensored)
        assertTrue(rhuduar.ruleset.corpseRobbingEnabled)
        assertFalse(rhuduar.ruleset.canBuyLives)
        assertEquals(9, rhuduar.ruleset.maxLives)
    }

    @Test
    fun `pvp eligibility enforces None on Silvermere, 5-level bracket on Khazarad, and Uncapped on Rhuduar`() {
        // Silvermere: PvP always disabled
        assertFalse(rulesetService.canEngagePvp(RealmCatalogRepository.REALM_ID_SILVERMERE, 10, 10).allowed)

        // Khazarad: PvP allowed within 5 levels, blocked beyond 5 levels
        assertTrue(rulesetService.canEngagePvp(RealmCatalogRepository.REALM_ID_KHAZARAD, 10, 15).allowed)
        assertTrue(rulesetService.canEngagePvp(RealmCatalogRepository.REALM_ID_KHAZARAD, 15, 10).allowed)
        assertFalse(rulesetService.canEngagePvp(RealmCatalogRepository.REALM_ID_KHAZARAD, 10, 16).allowed)

        // Rhuduar: Uncapped PvP
        assertTrue(rulesetService.canEngagePvp(RealmCatalogRepository.REALM_ID_RHUDUAR, 1, 50).allowed)
    }

    @Test
    fun `chat censorship masks profanity on Silvermere and preserves raw text on Khazarad and Rhuduar`() {
        val raw = "What the fuck is that dragon?"
        val silvermereFiltered = rulesetService.filterChatMessage(RealmCatalogRepository.REALM_ID_SILVERMERE, raw)
        assertFalse(silvermereFiltered.contains("fuck", ignoreCase = true))
        assertTrue(silvermereFiltered.contains("****"))
        assertTrue(silvermereFiltered.contains("dragon"))

        assertEquals(raw, rulesetService.filterChatMessage(RealmCatalogRepository.REALM_ID_KHAZARAD, raw))
        assertEquals(raw, rulesetService.filterChatMessage(RealmCatalogRepository.REALM_ID_RHUDUAR, raw))
    }

    @Test
    fun `life purchase rules allow buying lives on Silvermere and Khazarad but block on Rhuduar`() {
        assertTrue(rulesetService.canBuyExtraLife(RealmCatalogRepository.REALM_ID_SILVERMERE, 9).allowed)
        assertTrue(rulesetService.canBuyExtraLife(RealmCatalogRepository.REALM_ID_KHAZARAD, 9).allowed)
        assertFalse(rulesetService.canBuyExtraLife(RealmCatalogRepository.REALM_ID_RHUDUAR, 5).allowed)
        assertFalse(rulesetService.canBuyExtraLife(RealmCatalogRepository.REALM_ID_RHUDUAR, 9).allowed)
    }

    @Test
    fun `player realm assignment is immutable once assigned`() {
        val playerUuid = UUID.randomUUID()
        val accountUuid = UUID.randomUUID()
        val assigned = realmRepo.assignPlayerToRealm(playerId = playerUuid, accountId = accountUuid, realmId = RealmCatalogRepository.REALM_ID_KHAZARAD)
        assertTrue(assigned.isSuccess)
        assertEquals("Khazarad", realmRepo.findPlayerRealm(playerUuid)?.name)

        // Idempotent reassignment to same realm succeeds
        assertTrue(realmRepo.assignPlayerToRealm(playerUuid, accountUuid, RealmCatalogRepository.REALM_ID_KHAZARAD).isSuccess)

        // Attempt to switch realm is rejected
        val switchAttempt = realmRepo.assignPlayerToRealm(playerUuid, accountUuid, RealmCatalogRepository.REALM_ID_RHUDUAR)
        assertTrue(switchAttempt.isFailure)
    }

    @Test
    fun `corpse service respects per-realm corpse robbing setting`() {
        val corpseRepo = InMemoryCorpseRepository()
        val worldRepo = object : WorldRepository {
            override fun getRoom(roomId: String): RoomData? = null
            override fun getRoomCount(): Int = 0
            override fun getBiomeCounts(): Map<String, Int> = emptyMap()
            override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
        }
        val corpseService = CorpseService(
            corpseRepository = corpseRepo,
            worldRepository = worldRepo,
            realmConfig = RealmGameplayConfig(pvpEnabled = false, corpseLootProtection = true),
            realmRulesetService = rulesetService,
        )
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = InMemoryMessageBus(),
            profanityFilter = profanityFilter,
            realmCatalog = realmRepo,
        )

        val victim = charService.createOrReroll(
            sessionId = "victim",
            name = "Aldric",
            raceId = 1,
            classId = 1,
            lawful = true,
            realmId = RealmCatalogRepository.REALM_ID_RHUDUAR,
        )
        val death = corpseService.handlePlayerDeath(victim)

        // On Silvermere & Khazarad, non-owners cannot rob death piles
        assertFalse(corpseService.canLootCorpse("robber", death.corpse, RealmCatalogRepository.REALM_ID_SILVERMERE))
        assertFalse(corpseService.canLootCorpse("robber", death.corpse, RealmCatalogRepository.REALM_ID_KHAZARAD))

        // On Rhuduar, corpse robbing is enabled
        assertTrue(corpseService.canLootCorpse("robber", death.corpse, RealmCatalogRepository.REALM_ID_RHUDUAR))
    }

    @Test
    fun `character creation validates first and last name profanity, binds realm permanently, and loads existing character`() {
        val fakePlayerRepo = object : PlayerRepository {
            private val store = linkedMapOf<UUID, PersistedPlayer>()
            override fun findById(playerId: UUID, realmId: Int?, realmSchema: String?): PersistedPlayer? = store[playerId]
            override fun findByAccountId(accountId: UUID, realmId: Int?, realmSchema: String?): List<PersistedPlayer> =
                store.values.filter { it.accountId == accountId }
            override fun createPlayer(player: PersistedPlayer, realmId: Int?, realmSchema: String?): Result<PersistedPlayer> {
                val saved = player.copy(id = UUID.randomUUID())
                store[saved.id] = saved
                return Result.success(saved)
            }
            override fun upsertSetting(playerId: UUID, key: String, value: String, valueType: String, realmSchema: String?) {}
            override fun upsertCharacteristic(playerId: UUID, key: String, value: String, realmSchema: String?) {}
            override fun upsertStat(playerId: UUID, statKey: String, baseValue: Int, realmSchema: String?) {}
            override fun addKnownSpell(playerId: UUID, spellId: Int, realmSchema: String?) {}
            override fun setCurrency(playerId: UUID, currencyType: String, amount: Long, realmSchema: String?) {}
        }

        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = InMemoryMessageBus(),
            profanityFilter = profanityFilter,
            playerRepository = fakePlayerRepo,
            realmCatalog = realmRepo,
        )

        val ownerAccountId = UUID.randomUUID()
        val otherAccountId = UUID.randomUUID()

        // Rejects profane last name
        assertFailsWith<IllegalArgumentException> {
            charService.createOrReroll(
                sessionId = "s1",
                name = "Aldric Fuckface",
                raceId = 1,
                classId = 1,
                lawful = true,
                accountId = ownerAccountId,
                firstName = "Aldric",
                lastName = "Fuckface",
                realmId = RealmCatalogRepository.REALM_ID_KHAZARAD,
            )
        }

        // Creates clean character with first & last name on Khazarad, spawning in Newhaven (1/1382)
        val created = charService.createOrReroll(
            sessionId = "s1",
            name = "Aldric Ironforge",
            raceId = 1,
            classId = 1,
            lawful = true,
            accountId = ownerAccountId,
            firstName = "Aldric",
            lastName = "Ironforge",
            realmId = RealmCatalogRepository.REALM_ID_KHAZARAD,
        )
        assertEquals("Aldric Ironforge", created.name)
        assertEquals(DefaultCharacterService.SPAWN_ROOM_ID, created.roomId)
        assertEquals(RealmCatalogRepository.REALM_ID_KHAZARAD, created.realmId)
        assertEquals("Khazarad", created.realmName)

        // Loading existing character restores name & permanent realm, and blocks wrong account
        val loaded = charService.loadExistingCharacter("s2", accountId = ownerAccountId, playerId = created.persistedPlayerId!!).getOrThrow()
        assertEquals("Aldric Ironforge", loaded.name)
        assertEquals(RealmCatalogRepository.REALM_ID_KHAZARAD, loaded.realmId)
        assertEquals("Khazarad", loaded.realmName)

        val wrongAccount = charService.loadExistingCharacter("s3", accountId = otherAccountId, playerId = created.persistedPlayerId!!)
        assertTrue(wrongAccount.isFailure)
    }

    @Test
    fun `realm schema resolver dynamically routes players and newly added realms without hardcoding`() {
        val customRealm = RealmDefinition(
            id = 4,
            slug = "valoria",
            name = "Valoria",
            schemaName = "realm_valoria",
            purpose = "Seasonal PvP Tournament Realm",
            description = "Dynamic 4th realm added at runtime.",
            isActive = true,
            ruleset = RealmRuleset(pvpMode = PvpMode.LEVEL_BRACKET, pvpLevelGap = 3),
        )
        val dynamicRepo = InMemoryRealmCatalogRepository(RealmCatalogRepository.INITIAL_REALMS + customRealm)
        val resolver = DefaultRealmSchemaResolver(dynamicRepo)

        // Direct lookup by realm ID or slug
        assertEquals("realm_valoria", resolver.resolveSchemaForRealmId(4))
        assertEquals("realm_valoria", resolver.resolveSchemaForRealmSlug("valoria"))
        assertEquals(
            listOf("realm_silvermere", "realm_khazarad", "realm_rhuduar", "realm_valoria"),
            resolver.allActiveRealmSchemas(),
        )

        // Player affixed to dynamic realm resolves to realm_valoria
        val valoriaPlayerId = UUID.randomUUID()
        dynamicRepo.assignPlayerToRealm(playerId = valoriaPlayerId, accountId = UUID.randomUUID(), realmId = 4).getOrThrow()
        assertEquals("realm_valoria", resolver.resolveSchemaForPlayer(valoriaPlayerId))

        // Rejects unsafe SQL injection schema identifiers
        assertFailsWith<IllegalArgumentException> {
            resolver.validateSchemaName("realm_valoria; DROP TABLE global.accounts;")
        }
    }
}
