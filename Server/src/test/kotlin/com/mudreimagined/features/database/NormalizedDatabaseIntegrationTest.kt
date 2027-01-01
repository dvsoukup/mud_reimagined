package com.mudreimagined.features.database

import com.mudreimagined.features.authentication.ConfigurableProfanityFilter
import com.mudreimagined.features.authentication.DefaultAccountService
import com.mudreimagined.features.authentication.Pbkdf2PasswordHasher
import com.mudreimagined.features.authentication.PostgresAccountRepository
import com.mudreimagined.features.authentication.Rfc6238TotpAuthenticator
import com.mudreimagined.features.character.PersistedPlayer
import com.mudreimagined.features.character.PlayerSetting
import com.mudreimagined.features.character.PostgresCharacterCatalogRepository
import com.mudreimagined.features.character.PostgresPlayerRepository
import com.mudreimagined.features.magic.MagerySchool
import com.mudreimagined.features.magic.PostgresSpellCatalogRepository
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.features.magic.SpellDefinition
import com.mudreimagined.shared.config.ServerConfig
import com.mudreimagined.shared.database.HikariDataSourceProvider
import com.mudreimagined.shared.database.PostgresSchemaMigrationRunner
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NormalizedDatabaseIntegrationTest {

    private lateinit var dataSourceProvider: HikariDataSourceProvider
    private lateinit var accountRepo: PostgresAccountRepository
    private lateinit var accountService: DefaultAccountService
    private lateinit var playerRepo: PostgresPlayerRepository
    private lateinit var catalogRepo: PostgresCharacterCatalogRepository
    private var dbAvailable = false

    @BeforeAll
    fun setUp() {
        val config = ServerConfig.fromEnvironment()
        dataSourceProvider = HikariDataSourceProvider(config.database)
        dbAvailable = runCatching {
            dataSourceProvider.getConnection().use { it.isValid(2) }
        }.getOrDefault(false)

        if (dbAvailable) {
            PostgresSchemaMigrationRunner(dataSourceProvider).runPendingMigrations()
            accountRepo = PostgresAccountRepository(dataSourceProvider)
            accountService = DefaultAccountService(
                accountRepository = accountRepo,
                passwordHasher = Pbkdf2PasswordHasher(),
                totpAuthenticator = Rfc6238TotpAuthenticator(),
                profanityFilter = ConfigurableProfanityFilter(),
            )
            playerRepo = PostgresPlayerRepository(dataSourceProvider)
            catalogRepo = PostgresCharacterCatalogRepository(dataSourceProvider)
        }
    }

    @AfterAll
    fun tearDown() {
        if (::dataSourceProvider.isInitialized) {
            dataSourceProvider.close()
        }
    }

    @Test
    fun `migrated player data is loaded from normalized state tables`() {
        assumeTrue(dbAvailable, "PostgreSQL not available")

        val nodePlayerId = dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement("SELECT id FROM realm_silvermere.players WHERE first_name = 'Node' LIMIT 1").use { stmt ->
                stmt.executeQuery().use { rs -> if (rs.next()) rs.getObject("id", UUID::class.java) else null }
            }
        }
        assertNotNull(nodePlayerId, "Migrated player 'Node' should exist")
        val player = playerRepo.findById(nodePlayerId)
        assertNotNull(player, "Migrated player 'Node' should load by UUID")
        assertEquals("Node", player.firstName)
        assertEquals(6, player.stats.size, "All 6 primary stats should be in realm_silvermere.player_stats")
        assertEquals(160, player.stats["strength"])
        assertTrue(player.characteristics.containsKey("gender"))
        assertEquals("m", player.characteristics["gender"])
        assertEquals(13, player.settings.size, "All 13 migrated settings should be in realm_silvermere.player_settings")
        assertEquals("true", player.settings["allow_gossips"]?.value)
        assertTrue(player.knownSpellIds.isNotEmpty(), "Migrated spells should be in realm_silvermere.player_spells")
        assertTrue(player.grantedAbilities.isNotEmpty(), "Migrated abilities should be in realm_silvermere.player_granted_abilities")
        assertEquals(99L, player.currencies["runic"])
    }

    @Test
    fun `content character catalog reads normalized races, stat bounds, and classes`() {
        assumeTrue(dbAvailable, "PostgreSQL not available")

        val races = catalogRepo.allRaces()
        val classes = catalogRepo.allClasses()
        assertEquals(13, races.size)
        assertEquals(15, classes.size)

        val dwarf = catalogRepo.findRace("Dwarf")
        assertNotNull(dwarf)
        assertEquals(75, dwarf.nightVision)
        assertEquals(10, dwarf.naturalAc)
        assertTrue(dwarf.maxStats.health > dwarf.minStats.health)
    }

    @Test
    fun `content spell catalog loads spells directly from postgresql without fallback`() {
        assumeTrue(dbAvailable, "PostgreSQL not available")

        val emptyFallback = object : SpellCatalogRepository {
            override fun getById(id: Int): SpellDefinition? = null
            override fun findByNameOrShort(query: String): SpellDefinition? = null
            override fun getStarterSpellsForSchool(school: MagerySchool): List<SpellDefinition> = emptyList()
            override fun allSpells(): List<SpellDefinition> = emptyList()
        }

        val spellRepo = PostgresSpellCatalogRepository(dataSourceProvider, fallback = emptyFallback)
        val spells = spellRepo.allSpells()
        assertTrue(spells.size > 100, "Expected content.spells to load directly from PostgreSQL, got ${spells.size}")
        assertTrue(spells.any { it.difficulty > 0 || it.durationTicks > 0 })
    }

    @Test
    fun `account enforces max 20 characters, ownership, and at most 1 active realm character`() {
        assumeTrue(dbAvailable, "PostgreSQL not available")

        val suffix = UUID.randomUUID().toString().take(8)
        val emailA = "test-a-$suffix@example.com"
        val emailB = "test-b-$suffix@example.com"
        var accountAId: UUID? = null
        var accountBId: UUID? = null

        try {
            val accountA = accountService.registerAccount(emailA, "StrongPassA1!").getOrThrow()
            val accountB = accountService.registerAccount(emailB, "StrongPassB2!").getOrThrow()
            accountAId = accountA.id
            accountBId = accountB.id

            // Case-insensitive duplicate email rejected
            assertTrue(accountService.registerAccount(emailA.uppercase(), "StrongPassDup!").isFailure)

            // Create 20 characters on accountA
            val createdIds = mutableListOf<UUID>()
            for (i in 1..20) {
                assertTrue(accountService.canCreateCharacter(accountA.id))
                val created = playerRepo.createPlayer(samplePlayer(accountA.id, "Hero$i")).getOrThrow()
                createdIds.add(created.id)
            }
            assertEquals(20, accountService.listCharacters(accountA.id).size)
            assertFalse(accountService.canCreateCharacter(accountA.id))

            // 21st character must be rejected by PostgreSQL trigger trg_players_max_per_account
            val twentyFirst = playerRepo.createPlayer(samplePlayer(accountA.id, "Hero21"))
            assertTrue(twentyFirst.isFailure, "21st character on an account must fail")

            // Add a brand-new setting key as a row without any schema change (including 'long' value_type from V014)
            playerRepo.upsertSetting(createdIds[0], "ui_compact_bars", "true", "boolean")
            playerRepo.upsertSetting(createdIds[0], "last_snapshot_epoch_ms", "1798701561240", "long")
            val reloaded = playerRepo.findById(createdIds[0])!!
            assertEquals("true", reloaded.settings["ui_compact_bars"]?.value)
            assertEquals("1798701561240", reloaded.settings["last_snapshot_epoch_ms"]?.value)
            assertEquals("long", reloaded.settings["last_snapshot_epoch_ms"]?.valueType)

            // Create 1 character on accountB to verify cross-account ownership protection
            val charB = playerRepo.createPlayer(samplePlayer(accountB.id, "OtherHero")).getOrThrow()

            // Login accountA on two sessions
            val session1 = accountService.login(emailA, "StrongPassA1!", ipAddress = "127.0.0.1").getOrThrow()
            val session2 = accountService.login(emailA, "StrongPassA1!", ipAddress = "127.0.0.1").getOrThrow()

            // AccountA cannot enter realm with AccountB's character (composite FK rejects it)
            val wrongOwner = accountService.enterRealm(session1.sessionToken, accountA.id, charB.id)
            assertTrue(wrongOwner.isFailure, "Account must not log into realm with another account's character")

            // AccountA enters realm with Hero1 on session1 -> succeeds
            val entered1 = accountService.enterRealm(session1.sessionToken, accountA.id, createdIds[0])
            assertTrue(entered1.isSuccess)
            assertEquals(createdIds[0], entered1.getOrThrow().playerId)

            // AccountA enters realm with Hero2 on session2 simultaneously -> succeeds (multi-character support)
            val entered2 = accountService.enterRealm(session2.sessionToken, accountA.id, createdIds[1])
            assertTrue(entered2.isSuccess, "Account should be able to have 2 different characters in realm simultaneously")
            assertEquals(createdIds[1], entered2.getOrThrow().playerId)

            // Same character cannot be double-logged in simultaneously via raw repository call
            val session3 = accountService.login(emailA, "StrongPassA1!", ipAddress = "127.0.0.1").getOrThrow()
            val rawDoubleSameChar = accountRepo.enterRealm(session3.sessionToken, accountA.id, createdIds[0])
            assertTrue(rawDoubleSameChar.isFailure, "DB partial unique index must block double-logging the same character")

            // Once session1 leaves realm, session3 can enter realm with Hero1
            accountService.leaveRealm(session1.sessionToken)
            val enteredAfterLeave = accountService.enterRealm(session3.sessionToken, accountA.id, createdIds[0])
            assertTrue(enteredAfterLeave.isSuccess)
            assertEquals(createdIds[0], enteredAfterLeave.getOrThrow().playerId)

            accountService.logout(session1.sessionToken)
            accountService.logout(session2.sessionToken)
            accountService.logout(session3.sessionToken)
        } finally {
            dataSourceProvider.getConnection().use { conn ->
                listOfNotNull(accountAId, accountBId).forEach { id ->
                    conn.prepareStatement("DELETE FROM global.accounts WHERE id = ?").use { stmt ->
                        stmt.setObject(1, id)
                        stmt.executeUpdate()
                    }
                }
            }
        }
    }

    @Test
    fun `V020 converts account IDs to UUID and lists ID columns first in accounts, player_realms, account_sessions, and realm players`() {
        assumeTrue(dbAvailable, "PostgreSQL not available")

        dataSourceProvider.getConnection().use { conn ->
            fun firstColumns(schema: String, table: String, count: Int): List<Pair<String, String>> {
                val sql = """
                    SELECT column_name, data_type
                    FROM information_schema.columns
                    WHERE table_schema = ? AND table_name = ?
                    ORDER BY ordinal_position
                    LIMIT ?
                """.trimIndent()
                val cols = mutableListOf<Pair<String, String>>()
                conn.prepareStatement(sql).use { stmt ->
                    stmt.setString(1, schema)
                    stmt.setString(2, table)
                    stmt.setInt(3, count)
                    stmt.executeQuery().use { rs ->
                        while (rs.next()) {
                            cols.add(rs.getString("column_name") to rs.getString("data_type"))
                        }
                    }
                }
                return cols
            }

            assertEquals(listOf("id" to "uuid"), firstColumns("global", "accounts", 1))
            assertEquals(listOf("player_id" to "uuid", "account_id" to "uuid"), firstColumns("global", "player_realms", 2))
            assertEquals(
                listOf("id" to "integer", "account_id" to "uuid", "player_id" to "uuid"),
                firstColumns("global", "account_sessions", 3),
            )
            for (realmSchema in listOf("realm_silvermere", "realm_khazarad", "realm_rhuduar")) {
                assertEquals(
                    listOf("id" to "uuid", "account_id" to "uuid"),
                    firstColumns(realmSchema, "players", 2),
                    "Expected id (uuid) and account_id (uuid) first in $realmSchema.players",
                )
            }
        }
    }

    private fun samplePlayer(accountId: UUID, firstName: String): PersistedPlayer = PersistedPlayer(
        id = UUID.randomUUID(),
        accountId = accountId,
        firstName = firstName,
        lastName = "Tester",
        raceId = 1,
        classId = 1,
        level = 1,
        experience = 0L,
        currentHp = 25,
        hpRollSum = 10,
        currentMana = 0,
        maxMana = 0,
        mapId = 1,
        roomId = 3,
        lives = 9,
        characterPoints = 0,
        alignment = 0f,
        minEvilPoints = 0,
        minutesInGame = 0,
        kills = 0,
        pvpDeaths = 0,
        pvpScore = 0,
        rerolled = false,
        fromReroll = false,
        sysPowers = false,
        stats = mapOf(
            "strength" to 50,
            "agility" to 50,
            "health" to 50,
            "intellect" to 50,
            "willpower" to 50,
            "charm" to 50,
        ),
        characteristics = mapOf("gender" to "m", "hair_color" to "brown"),
        settings = mapOf(
            "allow_gossips" to PlayerSetting("allow_gossips", "true", "boolean"),
        ),
        knownSpellIds = emptySet(),
        grantedAbilities = emptyList(),
        currencies = mapOf("copper" to 100L),
        ignoredPlayerIds = emptySet(),
    )
}
