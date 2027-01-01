package com.mudreimagined.features.database

import com.mudreimagined.features.authentication.ConfigurableProfanityFilter
import com.mudreimagined.features.authentication.DefaultAccountService
import com.mudreimagined.features.authentication.Pbkdf2PasswordHasher
import com.mudreimagined.features.authentication.PostgresAccountRepository
import com.mudreimagined.features.authentication.Rfc6238TotpAuthenticator
import com.mudreimagined.features.character.PersistedPlayer
import com.mudreimagined.features.character.PostgresPlayerRepository
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.ItemLocationType
import com.mudreimagined.features.items.ItemTemplate
import com.mudreimagined.features.items.PostgresItemCatalogRepository
import com.mudreimagined.features.messages.MessageFormatter
import com.mudreimagined.features.messages.PostgresMessageCatalogRepository
import com.mudreimagined.features.realm.DefaultImportSchemaValidator
import com.mudreimagined.features.realm.DefaultRealmService
import com.mudreimagined.features.realm.ItemReconciliationAction
import com.mudreimagined.features.realm.PostgresImportSchemaInspector
import com.mudreimagined.features.realm.PostgresRealmRepository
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
class RealmAndSchemaIntegrationTest {

    private lateinit var dataSourceProvider: HikariDataSourceProvider
    private lateinit var messageCatalog: PostgresMessageCatalogRepository
    private lateinit var realmRepo: PostgresRealmRepository
    private lateinit var realmService: DefaultRealmService
    private lateinit var accountService: DefaultAccountService
    private lateinit var playerRepo: PostgresPlayerRepository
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
            messageCatalog = PostgresMessageCatalogRepository(dataSourceProvider)
            realmRepo = PostgresRealmRepository(dataSourceProvider)
            val schemaValidator = DefaultImportSchemaValidator(PostgresImportSchemaInspector(dataSourceProvider))
            realmService = DefaultRealmService(realmRepo, messageCatalog, schemaValidator)
            accountService = DefaultAccountService(
                accountRepository = PostgresAccountRepository(dataSourceProvider),
                passwordHasher = Pbkdf2PasswordHasher(),
                totpAuthenticator = Rfc6238TotpAuthenticator(),
                profanityFilter = ConfigurableProfanityFilter(),
            )
            playerRepo = PostgresPlayerRepository(dataSourceProvider)
        }
    }

    @AfterAll
    fun tearDown() {
        if (::dataSourceProvider.isInitialized) {
            dataSourceProvider.close()
        }
    }

    @Test
    fun `messages are normalized into domain tables and spells are separated from abilities`() {
        assumeTrue(dbAvailable, "PostgreSQL not available")

        val status = realmService.getRealmStatus()
        assertTrue(status.messagesCombatCount > 1000, "content.messages_combat should be populated")
        assertTrue(status.messagesMonstersCount > 1000, "content.messages_monsters should be populated")
        assertTrue(status.messagesSpellsCount > 500, "content.messages_spells should be populated")
        assertTrue(status.messagesItemsCount > 100, "content.messages_items should be populated")
        assertTrue(status.contentSpellsCount in 500..800, "content.spells should hold casted player/mob spells only")
        assertTrue(status.contentAbilitiesCount > 1000, "content.abilities should hold non-casted abilities")

        // Verify legacy flat content.messages table no longer exists
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(
                "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'content' AND table_name = 'messages'",
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    rs.next()
                    assertEquals(0, rs.getInt(1), "Legacy content.messages table should be dropped")
                }
            }
        }

        // Verify MessageCatalogRepository resolves real normalized messages from PostgreSQL
        val spellBinding = messageCatalog.getSpellBinding(1) // magic missile
        assertNotNull(spellBinding, "Spell #1 binding should be loaded")
        val mmLine = MessageFormatter.formatOffensiveSpellCast(messageCatalog, 1, "Magic Missile", "fallback", "orc rogue", 12)
        assertEquals("You fire a magic missile at orc rogue for 12 damage!", mmLine)

        // Verify weapon-wielding monster #6 (orc rogue with shortsword) formats cleanly with no empty placeholders
        val orcMiss = MessageFormatter.formatMonsterMiss(messageCatalog, 6, "orc rogue")
        assertEquals("The orc rogue lunges at you with their shortsword!", orcMiss)
        val orcDodge = MessageFormatter.formatMonsterDodge(messageCatalog, 6, "orc rogue")
        assertEquals("The orc rogue lunges at you with their shortsword, but you dodge!", orcDodge)
        val orcHit = MessageFormatter.formatMonsterHit(messageCatalog, 6, "orc rogue", 9, isCrit = false)
        assertEquals("The orc rogue slashes you for 9 damage!", orcHit)

        val deathLine = MessageFormatter.formatMonsterDeath(messageCatalog, 1, "Monster")
        assertTrue(deathLine.isNotBlank())
    }

    @Test
    fun `live content update diverts players in invalid rooms to nearest graveyard and reconciles incompatible worn items`() {
        assumeTrue(dbAvailable, "PostgreSQL not available")

        val suffix = UUID.randomUUID().toString().take(8)
        val account = accountService.registerAccount("f036-$suffix@example.com", "RealmTestPass1!").getOrThrow()
        var createdItemStateId: Int? = null
        var deletedItemStateId: Int? = null

        try {
            // 1. Create a player placed in a non-existent (removed) room (map 1, room 999999) with low strength (10)
            val player = playerRepo.createPlayer(
                PersistedPlayer(
                    id = UUID.randomUUID(),
                    accountId = account.id,
                    firstName = "Displaced$suffix",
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
                    roomId = 999999,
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
                        "strength" to 10,
                        "agility" to 50,
                        "health" to 50,
                        "intellect" to 50,
                        "willpower" to 50,
                        "charm" to 50,
                    ),
                    characteristics = emptyMap(),
                    settings = emptyMap(),
                    knownSpellIds = emptySet(),
                    grantedAbilities = emptyList(),
                    currencies = emptyMap(),
                    ignoredPlayerIds = emptySet(),
                ),
            ).getOrThrow()

            // 2. Equip a real high-strength item (req_str > 10) AND an item referencing a deleted item_type_id
            dataSourceProvider.getConnection().use { conn ->
                var highStrItemTypeId = 0
                conn.createStatement().use { stmt ->
                    stmt.executeQuery("SELECT id FROM content.items WHERE req_str > 20 AND worn_on > 0 LIMIT 1").use { rs ->
                        if (rs.next()) highStrItemTypeId = rs.getInt(1)
                    }
                }
                assertTrue(highStrItemTypeId > 0, "Expected at least one wearable item with req_str > 20")

                conn.prepareStatement(
                    "INSERT INTO realm_silvermere.item_locations (item_type_id, uses_left, location_type, location_id, created_by_player_id, delete_at_maint) VALUES (?, 0, 'PLAYER_INVENTORY'::content.item_location_type, ?, ?, false) RETURNING id",
                ).use { stmt ->
                    stmt.setInt(1, highStrItemTypeId)
                    stmt.setString(2, player.id.toString())
                    stmt.setObject(3, player.id)
                    stmt.executeQuery().use { rs ->
                        rs.next()
                        createdItemStateId = rs.getInt(1)
                    }
                }
                conn.prepareStatement(
                    "INSERT INTO realm_silvermere.player_worn_items (player_id, item_id, wear_slot) VALUES (?, ?, 'worn')",
                ).use { stmt ->
                    stmt.setObject(1, player.id)
                    stmt.setInt(2, createdItemStateId!!)
                    stmt.executeUpdate()
                }

                // Also insert a realm_silvermere.item_locations row referencing a deleted item template (-99999)
                conn.prepareStatement(
                    "INSERT INTO realm_silvermere.item_locations (item_type_id, uses_left, location_type, location_id, created_by_player_id, delete_at_maint) VALUES (-99999, 1, 'PLAYER_INVENTORY'::content.item_location_type, ?, ?, false) RETURNING id",
                ).use { stmt ->
                    stmt.setString(1, player.id.toString())
                    stmt.setObject(2, player.id)
                    stmt.executeQuery().use { rs ->
                        rs.next()
                        deletedItemStateId = rs.getInt(1)
                    }
                }
            }

            // 3. Run F-036.2 / F-036.3 non-destructive live content update
            val report = realmService.applyLiveContentUpdate()

            // Verify player was diverted from invalid room 1/999999 to a valid graveyard room
            val diversion = report.playersDiverted.firstOrNull { it.playerId == player.id }
            assertNotNull(diversion, "Displaced player should be diverted to nearest graveyard")
            assertEquals(1, diversion.previousMapId)
            assertEquals(999999, diversion.previousRoomId)
            val updatedPlayer = playerRepo.findById(player.id)!!
            assertEquals(diversion.graveyardMapId, updatedPlayer.mapId)
            assertEquals(diversion.graveyardRoomId, updatedPlayer.roomId)

            // Verify incompatible worn item was ungeared (removed from player_worn_items) and deleted item was removed
            assertTrue(
                report.itemsReconciled.any {
                    it.itemStateId == createdItemStateId && it.action == ItemReconciliationAction.UNWORN_INCOMPATIBLE
                },
                "High-STR item should be ungeared from low-STR player",
            )
            assertTrue(
                report.itemsReconciled.any {
                    it.itemStateId == deletedItemStateId && it.action == ItemReconciliationAction.REMOVED_DELETED_ITEM
                },
                "Item referencing deleted template should be removed",
            )

            // Verify ungeared item still exists safely in realm_silvermere.item_locations inventory
            dataSourceProvider.getConnection().use { conn ->
                conn.prepareStatement("SELECT count(*) FROM realm_silvermere.item_locations WHERE id = ?").use { stmt ->
                    stmt.setInt(1, createdItemStateId!!)
                    stmt.executeQuery().use { rs ->
                        rs.next()
                        assertEquals(1, rs.getInt(1), "Ungeared item should remain in player inventory")
                    }
                }
                conn.prepareStatement("SELECT count(*) FROM realm_silvermere.player_worn_items WHERE item_id = ?").use { stmt ->
                    stmt.setInt(1, createdItemStateId!!)
                    stmt.executeQuery().use { rs ->
                        rs.next()
                        assertEquals(0, rs.getInt(1), "Ungeared item should no longer be worn")
                    }
                }
                conn.prepareStatement("SELECT count(*) FROM realm_silvermere.item_locations WHERE id = ?").use { stmt ->
                    stmt.setInt(1, deletedItemStateId!!)
                    stmt.executeQuery().use { rs ->
                        rs.next()
                        assertFalse(rs.getInt(1) > 0, "Deleted-template item should be removed")
                    }
                }
            }
        } finally {
            dataSourceProvider.getConnection().use { conn ->
                createdItemStateId?.let { id ->
                    conn.prepareStatement("DELETE FROM realm_silvermere.item_locations WHERE id = ?").use { stmt ->
                        stmt.setInt(1, id)
                        stmt.executeUpdate()
                    }
                }
                conn.prepareStatement("DELETE FROM global.accounts WHERE id = ?").use { stmt ->
                    stmt.setObject(1, account.id)
                    stmt.executeUpdate()
                }
            }
        }
    }

    @Test
    fun `content item_location_type enum, realm item_locations, shop_items, and content item catalog work end-to-end`() {
        assumeTrue(dbAvailable, "PostgreSQL not available")

        // 1. Verify content.item_location_type enum exists and realm tables are item_locations + shop_items
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(
                """
                SELECT count(*)
                FROM pg_type t
                JOIN pg_namespace n ON n.oid = t.typnamespace
                WHERE n.nspname = 'content' AND t.typname = 'item_location_type'
                """.trimIndent(),
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1), "content.item_location_type enum should exist")
                }
            }

            conn.prepareStatement(
                """
                SELECT udt_schema, udt_name
                FROM information_schema.columns
                WHERE table_schema = 'realm_silvermere'
                  AND table_name = 'item_locations'
                  AND column_name = 'location_type'
                """.trimIndent(),
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    assertTrue(rs.next(), "realm_silvermere.item_locations.location_type should exist")
                    assertEquals("content", rs.getString("udt_schema"))
                    assertEquals("item_location_type", rs.getString("udt_name"))
                }
            }

            conn.prepareStatement(
                """
                SELECT count(*)
                FROM information_schema.tables
                WHERE table_schema = 'realm_silvermere' AND table_name = 'shop_items'
                """.trimIndent(),
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1), "realm_silvermere.shop_items should exist")
                }
            }
        }

        // 2. Verify PostgresItemCatalogRepository loads directly from content.items without fallback
        val emptyFallback = object : ItemCatalogRepository {
            override fun getById(id: Int): ItemTemplate? = null
            override fun findByName(query: String): ItemTemplate? = null
            override fun allItems(): List<ItemTemplate> = emptyList()
            override fun createInstance(itemId: Int): ItemInstance? = null
        }
        val itemCatalog = PostgresItemCatalogRepository(dataSourceProvider, fallback = emptyFallback)
        val allItems = itemCatalog.allItems()
        assertTrue(allItems.size > 1000, "Expected content.items to load directly from PostgreSQL, got ${allItems.size}")
        assertNotNull(itemCatalog.findByName("grey robes"), "Expected lookup against content.items to find 'grey robes'")

        // 3. Verify ensureRealmsHydrated populates shop_items and all item_locations types across realms
        realmService.ensureRealmsHydrated()
        dataSourceProvider.getConnection().use { conn ->
            for (schema in listOf("realm_silvermere", "realm_khazarad", "realm_rhuduar")) {
                conn.createStatement().use { stmt ->
                    stmt.executeQuery("SELECT count(*) FROM $schema.shop_items").use { rs ->
                        rs.next()
                        assertTrue(rs.getInt(1) > 1000, "$schema.shop_items should be hydrated")
                    }
                    stmt.executeQuery(
                        "SELECT count(*) FROM $schema.item_locations WHERE location_type = '${ItemLocationType.SHOP_STOCK.dbValue}'::content.item_location_type",
                    ).use { rs ->
                        rs.next()
                        assertTrue(rs.getInt(1) > 500, "$schema.item_locations should contain SHOP_STOCK entries")
                    }
                    stmt.executeQuery(
                        "SELECT count(*) FROM $schema.item_locations WHERE location_type = '${ItemLocationType.ROOM_FLOOR.dbValue}'::content.item_location_type",
                    ).use { rs ->
                        rs.next()
                        assertTrue(rs.getInt(1) > 100, "$schema.item_locations should contain ROOM_FLOOR entries")
                    }
                    stmt.executeQuery(
                        "SELECT count(*) FROM $schema.item_locations WHERE location_type = '${ItemLocationType.MOB_INVENTORY.dbValue}'::content.item_location_type",
                    ).use { rs ->
                        rs.next()
                        assertTrue(rs.getInt(1) > 100, "$schema.item_locations should contain MOB_INVENTORY entries")
                    }
                }
            }
        }
    }
}
