package com.mudreimagined.features.admin.sysop

import com.mudreimagined.features.authentication.Account
import com.mudreimagined.features.authentication.AccountCharacterSummary
import com.mudreimagined.features.authentication.AccountRepository
import com.mudreimagined.features.authentication.AccountSession
import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.combat.InterleavedRoundScheduler
import com.mudreimagined.features.commands.CommandService
import com.mudreimagined.features.commands.RoomFormatter
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.ActiveSpellEffect
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.magic.SpellEffectKind
import com.mudreimagined.features.magic.SpellService
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.quests.DefaultQuestService
import com.mudreimagined.features.quests.InMemoryQuestRepository
import com.mudreimagined.features.reputation.DefaultReputationService
import com.mudreimagined.features.social.gang.InMemoryGangRepository
import com.mudreimagined.features.realm.ImportPipelineReport
import com.mudreimagined.features.realm.ImportValidationReport
import com.mudreimagined.features.realm.LiveContentUpdateReport
import com.mudreimagined.features.realm.RealmGenerationOptions
import com.mudreimagined.features.realm.RealmGenerationReport
import com.mudreimagined.features.realm.RealmService
import com.mudreimagined.features.realm.RealmStatusReport
import com.mudreimagined.features.realm.RealmTransport
import com.mudreimagined.features.world.navigation.DefaultWorldNavigationService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.features.world.tick.RoomResetService
import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.config.DatabaseConfig
import com.mudreimagined.shared.config.ServerConfig
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Comprehensive unit and integration tests for F-022 Admin / Sysop Commands & World Tools:
 * covers all sysop commands, invalid-argument edge cases, RBAC role hierarchy denials,
 * structured audit logging, HTTP `/api/admin/realm` token gating, and [CommandService] wiring.
 */
class SysopCommandServiceTest {

    companion object {
        private const val SYSOP_SESSION = "sysop-sess-1"
        private const val TARGET_SESSION = "player-sess-2"
        private const val MOD_SESSION = "mod-sess-3"
        private const val GM_SESSION = "gm-sess-4"
        private const val START_ROOM_ID = "1/2140"
        private const val EAST_ROOM_ID = "1/1383"
        private const val VAULT_ROOM_ID = "2/10"
        private const val GOBLIN_ENTITY_ID = 50
        private val SYSOP_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000777")
        private val TARGET_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000888")
        private const val ADMIN_TOKEN = "super-secret-sysop-token-123"
    }

    private class FakeWorldRepository : WorldRepository {
        private val rooms = mapOf(
            START_ROOM_ID to RoomData(
                id = START_ROOM_ID,
                mapNumber = 1,
                roomNumber = 1382,
                name = "Silvermere East Gate",
                biome = "silvermere",
                light = 1,
                shopId = 0,
                npcId = 0,
                entities = listOf(RoomEntityData(GOBLIN_ENTITY_ID, "Gate Goblin", hostile = true, artKey = "goblin")),
                exits = mapOf("E" to RoomExitData("E", EAST_ROOM_ID, 1, isDoor = false)),
            ),
            EAST_ROOM_ID to RoomData(
                id = EAST_ROOM_ID,
                mapNumber = 1,
                roomNumber = 1383,
                name = "Eastern Road",
                biome = "road",
                light = 1,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf("W" to RoomExitData("W", START_ROOM_ID, 1, isDoor = true)),
            ),
            VAULT_ROOM_ID to RoomData(
                id = VAULT_ROOM_ID,
                mapNumber = 2,
                roomNumber = 10,
                name = "Sysop Sanctuary",
                biome = "temple",
                light = 2,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = emptyMap(),
            ),
        )

        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun allRooms(): List<RoomData> = rooms.values.toList()
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
    }

    private class FakeAccountRepository(
        private val accountsById: Map<UUID, Account>,
    ) : AccountRepository {
        override fun createAccount(
            email: String,
            passwordHash: String,
            displayName: String,
            isSysop: Boolean,
            phoneNumber: String?,
            phone2faEnabled: Boolean,
        ): Account = error("Not used")

        override fun findById(accountId: UUID): Account? = accountsById[accountId]
        override fun findByEmail(email: String): Account? = null
        override fun updateLastLogin(accountId: UUID, ipAddress: String?) = Unit
        override fun updateTwoFactorSecret(accountId: UUID, secret: String?, enabled: Boolean) = Unit
        override fun markPhoneVerified(accountId: UUID) = Unit
        override fun countCharacters(accountId: UUID): Int = 0
        override fun listCharacters(accountId: UUID): List<AccountCharacterSummary> = emptyList()
        override fun createSession(accountId: UUID, sessionToken: String, ipAddress: String?): AccountSession =
            error("Not used")

        override fun enterRealm(sessionToken: String, accountId: UUID, playerId: UUID): Result<AccountSession> =
            error("Not used")

        override fun leaveRealm(sessionToken: String) = Unit
        override fun disconnectSession(sessionToken: String) = Unit
        override fun findActiveRealmSession(accountId: UUID): AccountSession? = null
        override fun findActiveSessionByPlayerId(playerId: UUID): AccountSession? = null
        override fun findSessionByToken(sessionToken: String): AccountSession? = null
    }

    private class FakeRealmService : RealmService {
        var liveUpdateCalls = 0

        override fun validateImportSchema(): ImportValidationReport =
            ImportValidationReport(checkedTables = 1, issues = emptyList())

        override fun runImportToContent(): ImportPipelineReport =
            ImportPipelineReport(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)

        override fun generateFreshRealm(options: RealmGenerationOptions): RealmGenerationReport =
            RealmGenerationReport(0, 0, 0, 0, 0, 0, 0, 0)

        override fun applyLiveContentUpdate(
            defaultGraveyardMapId: Int,
            defaultGraveyardRoomId: Int,
            realmSchema: String?,
        ): LiveContentUpdateReport {
            liveUpdateCalls += 1
            return LiveContentUpdateReport(
                roomsAdded = 3,
                roomsRemoved = 1,
                shopsAdded = 1,
                shopsRemoved = 0,
                mobsRemoved = 2,
                npcsSpawned = 4,
                playersDiverted = emptyList(),
                itemsReconciled = emptyList(),
            )
        }

        override fun getRealmStatus(realmSchema: String?): RealmStatusReport =
            RealmStatusReport(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13)
    }

    private class FakeClientEventContext(
        override val sessionId: String,
    ) : ClientEventContext {
        val replies = mutableListOf<EventEnvelope>()
        val subscribedScopes = mutableSetOf<String>()

        override suspend fun reply(envelope: EventEnvelope) {
            replies.add(envelope)
        }

        override suspend fun subscribe(scope: String) {
            subscribedScopes.add(scope)
        }

        override suspend fun unsubscribe(scope: String) {
            subscribedScopes.remove(scope)
        }
    }

    private data class TestFixture(
        val sysopService: SysopCommandService,
        val authService: SysopAuthorizationService,
        val auditRepo: InMemorySysopAuditRepository,
        val characterService: DefaultCharacterService,
        val monsterService: MonsterService,
        val groundRepo: RoomGroundRepository,
        val itemCatalog: InMemoryItemCatalogRepository,
        val spellCatalog: InMemorySpellCatalogRepository,
        val realmService: FakeRealmService,
        val messageBus: InMemoryMessageBus,
        val commandService: CommandService,
    )

    private fun createFixture(
        accounts: Map<UUID, Account> = emptyMap(),
        adminToken: String? = null,
        devAutoLoginEmail: String? = null,
    ): TestFixture {
        val worldRepo = FakeWorldRepository()
        val itemCatalog = InMemoryItemCatalogRepository()
        val spellCatalog = InMemorySpellCatalogRepository()
        val charCatalog = InMemoryCharacterCatalogRepository()
        val msgCatalog = InMemoryMessageCatalogRepository()
        val gangRepo = InMemoryGangRepository()
        val questRepo = InMemoryQuestRepository()
        val reputationService = DefaultReputationService()
        val questService = DefaultQuestService(questRepo, reputationService, itemCatalog)
        val messageBus = InMemoryMessageBus()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val secretsService = RoomSecretsService()
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)
        val characterService = DefaultCharacterService(charCatalog, itemCatalog, spellCatalog, messageBus)
        val worldNav = DefaultWorldNavigationService(worldRepo, monsterService, groundRepo, characterService, secretsService)
        val terminal = TerminalEmitter(messageBus)
        val roomFormatter = RoomFormatter(worldRepo, monsterService, groundRepo, characterService, terminal, secretsService)
        val roomResetService = RoomResetService(groundRepo, itemCatalog, secretsService, monsterService)
        val realmService = FakeRealmService()
        val auditRepo = InMemorySysopAuditRepository()
        val serverConfig = ServerConfig(
            host = "127.0.0.1",
            port = 8085,
            database = DatabaseConfig("localhost", 5432, "mud_reimagined_test", "postgres", "postgres"),
            adminToken = adminToken,
            devAutoLoginEmail = devAutoLoginEmail,
        )
        val authService = SysopAuthorizationService(
            auditRepository = auditRepo,
            accountRepository = FakeAccountRepository(accounts),
            serverConfig = serverConfig,
        )
        val sysopService = SysopCommandService(
            authorizationService = authService,
            auditRepository = auditRepo,
            characterService = characterService,
            worldNavigationService = worldNav,
            worldRepository = worldRepo,
            monsterService = monsterService,
            itemCatalog = itemCatalog,
            groundRepository = groundRepo,
            spellCatalog = spellCatalog,
            terminal = terminal,
            messageBus = messageBus,
            roomFormatter = roomFormatter,
            roomResetService = roomResetService,
            realmService = realmService,
            messageCatalog = msgCatalog,
            characterCatalog = charCatalog,
            gangRepository = gangRepo,
            questService = questService,
            questRepository = questRepo,
            serverConfig = serverConfig,
        )
        val spellService = SpellService(spellCatalog, characterService, monsterService, terminal, messageBus, msgCatalog)
        val combatService = CombatService(
            characterService = characterService,
            monsterService = monsterService,
            terminal = terminal,
            messageBus = messageBus,
            messageCatalog = msgCatalog,
            roundScheduler = InterleavedRoundScheduler(),
        )
        val chatService = ChatService(characterService, worldRepo, messageBus, terminal)
        val commandService = CommandService(
            characterService = characterService,
            characterCatalog = charCatalog,
            worldNavigationService = worldNav,
            worldRepository = worldRepo,
            combatService = combatService,
            spellService = spellService,
            spellCatalog = spellCatalog,
            itemCatalog = itemCatalog,
            groundRepository = groundRepo,
            chatService = chatService,
            roomFormatter = roomFormatter,
            terminal = terminal,
            messageBus = messageBus,
            roomSecretsService = secretsService,
            monsterService = monsterService,
            sysopCommandService = sysopService,
        )

        return TestFixture(
            sysopService = sysopService,
            authService = authService,
            auditRepo = auditRepo,
            characterService = characterService,
            monsterService = monsterService,
            groundRepo = groundRepo,
            itemCatalog = itemCatalog,
            spellCatalog = spellCatalog,
            realmService = realmService,
            messageBus = messageBus,
            commandService = commandService,
        )
    }

    // =========================================================================
    // World & Navigation Tests
    // =========================================================================

    @Test
    fun `teleport and goto move self or target player and disengage combat`() = runBlocking {
        val fx = createFixture()
        val sysop = fx.characterService.createOrReroll(SYSOP_SESSION, "Archon", 1, 6, true)
        val target = fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 1, true)
        fx.authService.assignRoleToSession(SYSOP_SESSION, SysopRole.SYSOP)

        sysop.inCombat = true
        sysop.combatTargetName = "Gate Goblin"
        val ctx = FakeClientEventContext(SYSOP_SESSION)
        ctx.subscribedScopes.add("room:${sysop.realmId}:$START_ROOM_ID")

        val selfResult = fx.sysopService.execute(ctx, sysop, "goto $VAULT_ROOM_ID")
        assertTrue(selfResult.success)
        assertEquals(VAULT_ROOM_ID, sysop.roomId)
        assertFalse(sysop.inCombat)
        assertTrue(ctx.subscribedScopes.contains("room:${sysop.realmId}:$VAULT_ROOM_ID"))
        assertFalse(ctx.subscribedScopes.contains("room:${sysop.realmId}:$START_ROOM_ID"))

        val targetResult = fx.sysopService.execute(ctx, sysop, "teleport Bram $EAST_ROOM_ID")
        assertTrue(targetResult.success)
        assertEquals(EAST_ROOM_ID, target.roomId)

        // Invalid room & missing args edge cases
        assertFalse(fx.sysopService.execute(ctx, sysop, "teleport 99/999").success)
        assertFalse(fx.sysopService.execute(ctx, sysop, "teleport Ghost $EAST_ROOM_ID").success)
        assertFalse(fx.sysopService.execute(ctx, sysop, "teleport").success)
    }

    @Test
    fun `summon brings remote player to sysop room`() = runBlocking {
        val fx = createFixture()
        val sysop = fx.characterService.createOrReroll(SYSOP_SESSION, "Archon", 1, 6, true)
        val target = fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 1, true)
        fx.authService.assignRoleToSession(SYSOP_SESSION, SysopRole.GAME_MASTER)
        val ctx = FakeClientEventContext(SYSOP_SESSION)

        sysop.roomId = VAULT_ROOM_ID
        val res = fx.sysopService.execute(ctx, sysop, "summon Bram")
        assertTrue(res.success)
        assertEquals(VAULT_ROOM_ID, target.roomId)

        assertFalse(fx.sysopService.execute(ctx, sysop, "summon").success)
        assertFalse(fx.sysopService.execute(ctx, sysop, "summon Nobody").success)
    }

    @Test
    fun `where locates online players and active monsters`() = runBlocking {
        val fx = createFixture()
        val mod = fx.characterService.createOrReroll(MOD_SESSION, "Watcher", 1, 6, true)
        val target = fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 1, true)
        target.roomId = EAST_ROOM_ID
        fx.authService.assignRoleToSession(MOD_SESSION, SysopRole.MODERATOR)
        fx.monsterService.ensureRoomSpawned(START_ROOM_ID)
        val ctx = FakeClientEventContext(MOD_SESSION)

        val playerRes = fx.sysopService.execute(ctx, mod, "where Bram")
        assertTrue(playerRes.success)
        assertTrue(playerRes.lines.any { it.contains("Bram") && it.contains(EAST_ROOM_ID) })

        val mobRes = fx.sysopService.execute(ctx, mod, "where Goblin")
        assertTrue(mobRes.success)
        assertTrue(mobRes.lines.any { it.contains("Gate Goblin") && it.contains(START_ROOM_ID) })

        val noneRes = fx.sysopService.execute(ctx, mod, "where NonexistentDragon")
        assertTrue(noneRes.success)
        assertTrue(noneRes.message.contains("No online players or active monsters"))

        assertFalse(fx.sysopService.execute(ctx, mod, "where").success)
    }

    @Test
    fun `roominfo displays room metadata, exits, spawns, and ground items`() = runBlocking {
        val fx = createFixture()
        val mod = fx.characterService.createOrReroll(MOD_SESSION, "Watcher", 1, 6, true)
        fx.authService.assignRoleToSession(MOD_SESSION, SysopRole.MODERATOR)
        val ctx = FakeClientEventContext(MOD_SESSION)

        val currentRes = fx.sysopService.execute(ctx, mod, "roominfo")
        assertTrue(currentRes.success)
        assertTrue(currentRes.lines.any { it.contains("Silvermere East Gate") })
        assertTrue(currentRes.lines.any { it.contains("E->$EAST_ROOM_ID") })
        assertTrue(currentRes.lines.any { it.contains("Gate Goblin") })

        val otherRes = fx.sysopService.execute(ctx, mod, "roominfo $EAST_ROOM_ID")
        assertTrue(otherRes.success)
        assertTrue(otherRes.lines.any { it.contains("Eastern Road") })
        assertTrue(otherRes.lines.any { it.contains("(door)") })

        assertFalse(fx.sysopService.execute(ctx, mod, "roominfo 99/999").success)
    }

    // =========================================================================
    // Spawning & World Control Tests
    // =========================================================================

    @Test
    fun `spawn, despawn, and slay manage room monsters cleanly`() = runBlocking {
        val fx = createFixture()
        val gm = fx.characterService.createOrReroll(GM_SESSION, "Master", 1, 6, true)
        fx.authService.assignRoleToSession(GM_SESSION, SysopRole.GAME_MASTER)
        val ctx = FakeClientEventContext(GM_SESSION)

        val spawnRes = fx.sysopService.execute(ctx, gm, "spawn 501 Shadow Wolf hostile")
        assertTrue(spawnRes.success)
        val wolf = fx.monsterService.findMonsterInRoom(START_ROOM_ID, "Shadow Wolf")
        assertNotNull(wolf)
        assertEquals(501, wolf.templateId)
        assertTrue(wolf.hostile)

        val despawnRes = fx.sysopService.execute(ctx, gm, "despawn ${wolf.instanceId}")
        assertTrue(despawnRes.success)
        assertNull(fx.monsterService.findMonsterById(START_ROOM_ID, wolf.instanceId))

        val customSpawn = fx.sysopService.execute(ctx, gm, "spawn Ancient Dragon")
        assertTrue(customSpawn.success)
        val dragon = fx.monsterService.findMonsterInRoom(START_ROOM_ID, "Ancient Dragon")
        assertNotNull(dragon)
        dragon.carriedCopper = 250L

        val slayRes = fx.sysopService.execute(ctx, gm, "slay Ancient Dragon")
        assertTrue(slayRes.success)
        assertNull(fx.monsterService.findMonsterById(START_ROOM_ID, dragon.instanceId))
        assertTrue((fx.groundRepo.get(START_ROOM_ID)?.copper ?: 0L) >= 250L)

        // Edge cases
        assertFalse(fx.sysopService.execute(ctx, gm, "spawn").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "despawn").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "despawn GhostMob").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "slay GhostMob").success)
    }

    @Test
    fun `createitem, giveitem, and grantitem spawn items into inventory or room ground`() = runBlocking {
        val fx = createFixture()
        val gm = fx.characterService.createOrReroll(GM_SESSION, "Master", 1, 6, true)
        val target = fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 1, true)
        fx.authService.assignRoleToSession(GM_SESSION, SysopRole.GAME_MASTER)
        val ctx = FakeClientEventContext(GM_SESSION)

        val selfCountBefore = gm.inventory.size
        val createSelf = fx.sysopService.execute(ctx, gm, "createitem 3")
        assertTrue(createSelf.success)
        assertEquals(selfCountBefore + 1, gm.inventory.size)
        assertTrue(gm.inventory.any { it.template.id == 3 })

        val groundCountBefore = fx.groundRepo.getOrCreate(START_ROOM_ID).items.size
        val createRoom = fx.sysopService.execute(ctx, gm, "createitem 2 room")
        assertTrue(createRoom.success)
        assertEquals(groundCountBefore + 1, fx.groundRepo.getOrCreate(START_ROOM_ID).items.size)

        val targetInvBefore = target.inventory.size
        val giveRes = fx.sysopService.execute(ctx, gm, "giveitem Bram 8")
        assertTrue(giveRes.success)
        assertEquals(targetInvBefore + 1, target.inventory.size)
        assertTrue(target.inventory.any { it.template.id == 8 })

        val grantRes = fx.sysopService.execute(ctx, gm, "grantitem Bram steel broadsword")
        assertTrue(grantRes.success)
        assertEquals(targetInvBefore + 2, target.inventory.size)

        // Invalid edge cases
        assertFalse(fx.sysopService.execute(ctx, gm, "createitem").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "createitem 999999").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "giveitem Nobody 1").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "giveitem Bram").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "grantitem Bram nonexistent item").success)
    }

    @Test
    fun `resetroom and boardreset clear temporary ground items and respawn room mobs`() = runBlocking {
        val fx = createFixture()
        val gm = fx.characterService.createOrReroll(GM_SESSION, "Master", 1, 6, true)
        fx.authService.assignRoleToSession(GM_SESSION, SysopRole.GAME_MASTER)
        val ctx = FakeClientEventContext(GM_SESSION)

        // Add temporary ground item and despawn the Gate Goblin
        val tempSword = fx.itemCatalog.createInstance(1)!!
        fx.groundRepo.addItem(START_ROOM_ID, tempSword)
        fx.groundRepo.addCopper(START_ROOM_ID, 500L)
        val goblin = fx.monsterService.findMonsterInRoom(START_ROOM_ID, "Gate Goblin")!!
        fx.monsterService.despawnMonster(goblin)
        assertTrue(fx.monsterService.getMonstersInRoom(START_ROOM_ID).isEmpty())

        val resetRes = fx.sysopService.execute(ctx, gm, "resetroom $START_ROOM_ID")
        assertTrue(resetRes.success)
        assertEquals(0L, fx.groundRepo.get(START_ROOM_ID)?.copper)
        assertFalse(fx.groundRepo.getOrCreate(START_ROOM_ID).items.any { it.instanceId == tempSword.instanceId })
        assertNotNull(fx.monsterService.findMonsterInRoom(START_ROOM_ID, "Gate Goblin"))

        val boardRes = fx.sysopService.execute(ctx, gm, "boardreset")
        assertTrue(boardRes.success)

        assertFalse(fx.sysopService.execute(ctx, gm, "resetroom 99/999").success)
    }

    @Test
    fun `reloadcontent triggers RealmService applyLiveContentUpdate`() = runBlocking {
        val fx = createFixture()
        val sysop = fx.characterService.createOrReroll(SYSOP_SESSION, "Archon", 1, 6, true)
        fx.authService.assignRoleToSession(SYSOP_SESSION, SysopRole.SYSOP)
        val ctx = FakeClientEventContext(SYSOP_SESSION)

        val res = fx.sysopService.execute(ctx, sysop, "reloadcontent")
        assertTrue(res.success)
        assertEquals(1, fx.realmService.liveUpdateCalls)
        assertTrue(res.message.contains("+3/-1 rooms"))
    }

    // =========================================================================
    // Inspection & Character Modification Tests
    // =========================================================================

    @Test
    fun `inspect and stat show full player snapshot including evilPoints and account`() = runBlocking {
        val fx = createFixture()
        val mod = fx.characterService.createOrReroll(MOD_SESSION, "Watcher", 1, 6, true)
        val target = fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 1, true, accountId = TARGET_ACCOUNT_ID)
        target.evilPoints = -250
        fx.authService.assignRoleToSession(MOD_SESSION, SysopRole.MODERATOR)
        val ctx = FakeClientEventContext(MOD_SESSION)

        val res = fx.sysopService.execute(ctx, mod, "inspect Bram")
        assertTrue(res.success)
        assertTrue(res.lines.any { it.contains("Account=$TARGET_ACCOUNT_ID") })
        assertTrue(res.lines.any { it.contains("EvilPoints: -250") })

        val selfStat = fx.sysopService.execute(ctx, mod, "stat")
        assertTrue(selfStat.success)
        assertTrue(selfStat.lines.any { it.contains("Watcher") })

        assertFalse(fx.sysopService.execute(ctx, mod, "inspect UnknownPlayer").success)
    }

    @Test
    fun `setstat modifies level, hp, mana, exp, copper, gold, evilPoints, and primary stats`() = runBlocking {
        val fx = createFixture()
        val sysop = fx.characterService.createOrReroll(SYSOP_SESSION, "Archon", 1, 6, true)
        val target = fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 6, true)
        fx.authService.assignRoleToSession(SYSOP_SESSION, SysopRole.SYSOP)
        val ctx = FakeClientEventContext(SYSOP_SESSION)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram level 15").success)
        assertEquals(15, target.level)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram maxhp 500").success)
        assertEquals(500, target.maxHp)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram hp 250").success)
        assertEquals(250, target.currentHp)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram maxmana 300").success)
        assertEquals(300, target.maxMana)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram mana 120").success)
        assertEquals(120, target.currentMana)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram exp 95000").success)
        assertEquals(95_000L, target.experience)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram copper 4200").success)
        assertEquals(4200L, target.totalCopper)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram gold 5").success)
        assertEquals(5L * CurrencyHelper.COPPER_PER_GOLD, target.totalCopper)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram evilpoints 300").success)
        assertEquals(300, target.evilPoints)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram str 99").success)
        assertEquals(99, target.baseStats.strength)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram int 88").success)
        assertEquals(88, target.baseStats.intellect)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram wil 77").success)
        assertEquals(77, target.baseStats.willpower)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram agi 66").success)
        assertEquals(66, target.baseStats.agility)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram hlt 85").success)
        assertEquals(85, target.baseStats.health)

        assertTrue(fx.sysopService.execute(ctx, sysop, "setstat Bram chm 75").success)
        assertEquals(75, target.baseStats.charm)

        // Invalid edge cases
        assertFalse(fx.sysopService.execute(ctx, sysop, "setstat Bram level").success)
        assertFalse(fx.sysopService.execute(ctx, sysop, "setstat Bram level notanumber").success)
        assertFalse(fx.sysopService.execute(ctx, sysop, "setstat Bram bogus 10").success)
        assertFalse(fx.sysopService.execute(ctx, sysop, "setstat Nobody level 10").success)
    }

    @Test
    fun `heal restores HP, mana, clears poison, knockdown, and harmful debuffs while keeping buffs`() = runBlocking {
        val fx = createFixture()
        val gm = fx.characterService.createOrReroll(GM_SESSION, "Master", 1, 6, true)
        val target = fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 6, true)
        fx.authService.assignRoleToSession(GM_SESSION, SysopRole.GAME_MASTER)
        val ctx = FakeClientEventContext(GM_SESSION)

        target.currentHp = 1
        target.currentMana = 0
        target.poisonLevel = 5
        target.poisonSourceName = "Spider"
        target.smashKnockdownTicks = 3
        target.knockdownSourceName = "Ogre"
        target.activeSpells.add(
            ActiveSpellEffect(1, "Bless", SpellEffectKind.BUFF_BLESS, 10, 5, beneficial = true, wearOffMessage = ""),
        )
        target.activeSpells.add(
            ActiveSpellEffect(2, "Blind", SpellEffectKind.DEBUFF_BLIND, 5, 5, beneficial = false, wearOffMessage = ""),
        )

        val res = fx.sysopService.execute(ctx, gm, "heal Bram")
        assertTrue(res.success)
        assertEquals(target.maxHp, target.currentHp)
        assertEquals(target.maxMana, target.currentMana)
        assertEquals(0, target.poisonLevel)
        assertEquals(0, target.smashKnockdownTicks)
        assertEquals(1, target.activeSpells.size)
        assertTrue(target.activeSpells.first().beneficial)

        assertFalse(fx.sysopService.execute(ctx, gm, "heal Nobody").success)
    }

    @Test
    fun `grantspell teaches spell by ID or short name`() = runBlocking {
        val fx = createFixture()
        val gm = fx.characterService.createOrReroll(GM_SESSION, "Master", 1, 6, true)
        val target = fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 1, true)
        fx.authService.assignRoleToSession(GM_SESSION, SysopRole.GAME_MASTER)
        val ctx = FakeClientEventContext(GM_SESSION)

        val byId = fx.sysopService.execute(ctx, gm, "grantspell Bram ${InMemorySpellCatalogRepository.SPELL_FIREBALL}")
        assertTrue(byId.success)
        assertTrue(target.knownSpellIds.contains(InMemorySpellCatalogRepository.SPELL_FIREBALL))

        val byName = fx.sysopService.execute(ctx, gm, "grantspell Bram haste")
        assertTrue(byName.success)
        assertTrue(target.knownSpellIds.contains(InMemorySpellCatalogRepository.SPELL_HASTE))

        assertFalse(fx.sysopService.execute(ctx, gm, "grantspell Bram").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "grantspell Nobody haste").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "grantspell Bram nonexistentSpell").success)
    }

    // =========================================================================
    // Moderation, Broadcast, & Audit Log Tests
    // =========================================================================

    @Test
    fun `kick, mute, unmute, ban, unban, broadcast, and auditlog work end to end`() = runBlocking {
        val fx = createFixture()
        val gm = fx.characterService.createOrReroll(GM_SESSION, "Master", 1, 6, true)
        val target = fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 1, true, accountId = TARGET_ACCOUNT_ID)
        fx.authService.assignRoleToSession(GM_SESSION, SysopRole.GAME_MASTER)
        val ctx = FakeClientEventContext(GM_SESSION)

        // Mute / Unmute
        assertTrue(fx.sysopService.execute(ctx, gm, "mute Bram Spamming gossip").success)
        assertTrue(fx.sysopService.isMuted("Bram"))
        assertEquals("Spamming gossip", fx.sysopService.getModerationState("Bram")?.muteReason)

        assertTrue(fx.sysopService.execute(ctx, gm, "unmute Bram").success)
        assertFalse(fx.sysopService.isMuted("Bram"))

        // Broadcast
        val receivedBroadcasts = mutableListOf<EventEnvelope>()
        val collectJob = launch(Dispatchers.Unconfined) {
            fx.messageBus.subscribe("global").collect { env -> receivedBroadcasts.add(env) }
        }
        val brRes = fx.sysopService.execute(ctx, gm, "broadcast Server maintenance in 5 minutes")
        assertTrue(brRes.success)
        assertTrue(receivedBroadcasts.any { it.type == "terminal.output" })
        collectJob.cancel()

        val annRes = fx.sysopService.execute(ctx, gm, "sysannounce Double XP weekend!")
        assertTrue(annRes.success)

        // Kick (cannot kick self)
        assertFalse(fx.sysopService.execute(ctx, gm, "kick Master").success)
        assertTrue(fx.sysopService.execute(ctx, gm, "kick Bram AFK exploit").success)
        assertNull(fx.characterService.getCharacter(TARGET_SESSION))

        // Reconnect target and test Ban / Unban
        fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 1, true, accountId = TARGET_ACCOUNT_ID)
        assertFalse(fx.sysopService.execute(ctx, gm, "ban Master").success)
        assertTrue(fx.sysopService.execute(ctx, gm, "ban Bram Cheating").success)
        assertTrue(fx.sysopService.isBanned("Bram"))
        assertTrue(fx.sysopService.isAccountBanned(TARGET_ACCOUNT_ID))
        assertNull(fx.characterService.getCharacter(TARGET_SESSION))

        assertTrue(fx.sysopService.execute(ctx, gm, "unban Bram").success)
        assertFalse(fx.sysopService.isBanned("Bram"))

        // Audit log inspection
        val logRes = fx.sysopService.execute(ctx, gm, "auditlog 5")
        assertTrue(logRes.success)
        assertTrue(logRes.lines.size >= 2)
        assertTrue(fx.auditRepo.count() >= 5)
        assertTrue(fx.auditRepo.findByActor("Master", 5).isNotEmpty())

        // Invalid edge cases
        assertFalse(fx.sysopService.execute(ctx, gm, "kick").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "mute").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "ban").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "broadcast").success)
        assertFalse(fx.sysopService.execute(ctx, gm, "auditlog notanumber").success)
    }

    // =========================================================================
    // RBAC Permission Enforcement & Audit Trail Tests
    // =========================================================================

    @Test
    fun `unauthorized players and lower roles are strictly denied and audited`() = runBlocking {
        val fx = createFixture(
            accounts = mapOf(
                SYSOP_ACCOUNT_ID to Account(
                    id = SYSOP_ACCOUNT_ID,
                    email = "sysop@mud.local",
                    passwordHash = "hash",
                    isSysop = true,
                ),
            ),
        )
        val regularPlayer = fx.characterService.createOrReroll(TARGET_SESSION, "Bram", 1, 1, true)
        val moderator = fx.characterService.createOrReroll(MOD_SESSION, "Watcher", 1, 6, true)
        val gameMaster = fx.characterService.createOrReroll(GM_SESSION, "Master", 1, 6, true)
        val persistedSysop = fx.characterService.createOrReroll(SYSOP_SESSION, "Archon", 1, 6, true, accountId = SYSOP_ACCOUNT_ID)

        fx.authService.assignRoleToSession(MOD_SESSION, SysopRole.MODERATOR)
        fx.authService.assignRoleToSession(GM_SESSION, SysopRole.GAME_MASTER)

        // Regular player (NONE) denied on every command and audit logged
        val playerCtx = FakeClientEventContext(TARGET_SESSION)
        val deniedTeleport = fx.sysopService.execute(playerCtx, regularPlayer, "teleport $VAULT_ROOM_ID")
        assertFalse(deniedTeleport.success)
        assertFalse(deniedTeleport.authorized)
        assertEquals(START_ROOM_ID, regularPlayer.roomId)
        assertEquals(SysopAuditOutcome.DENIED, deniedTeleport.auditEntry?.outcome)

        val deniedHelp = fx.sysopService.execute(playerCtx, regularPlayer, "help")
        assertFalse(deniedHelp.authorized)
        assertEquals(SysopAuditOutcome.DENIED, deniedHelp.auditEntry?.outcome)

        // Moderator cannot teleport, setstat, ban, or reloadcontent
        val modCtx = FakeClientEventContext(MOD_SESSION)
        assertFalse(fx.sysopService.execute(modCtx, moderator, "teleport $VAULT_ROOM_ID").authorized)
        assertFalse(fx.sysopService.execute(modCtx, moderator, "setstat Bram level 50").authorized)
        assertFalse(fx.sysopService.execute(modCtx, moderator, "reloadcontent").authorized)
        assertFalse(fx.sysopService.execute(modCtx, moderator, "ban Bram").authorized)
        assertEquals(1, regularPlayer.level)
        assertEquals(0, fx.realmService.liveUpdateCalls)

        // Game Master can teleport/heal/ban, but cannot setstat or reloadcontent
        val gmCtx = FakeClientEventContext(GM_SESSION)
        assertTrue(fx.sysopService.execute(gmCtx, gameMaster, "teleport $VAULT_ROOM_ID").authorized)
        assertFalse(fx.sysopService.execute(gmCtx, gameMaster, "setstat Bram level 50").authorized)
        assertFalse(fx.sysopService.execute(gmCtx, gameMaster, "reloadcontent").authorized)

        // Persisted account isSysop=true resolves to SYSOP and allows setstat + reloadcontent
        val sysopCtx = FakeClientEventContext(SYSOP_SESSION)
        assertEquals(SysopRole.SYSOP, fx.authService.resolveRole(persistedSysop))
        assertTrue(fx.sysopService.execute(sysopCtx, persistedSysop, "setstat Bram level 20").success)
        assertEquals(20, regularPlayer.level)
        assertTrue(fx.sysopService.execute(sysopCtx, persistedSysop, "reloadcontent").success)
        assertEquals(1, fx.realmService.liveUpdateCalls)

        // Verify both DENIED and ALLOWED entries exist in audit log
        val allEntries = fx.auditRepo.recent(50)
        assertTrue(allEntries.any { it.outcome == SysopAuditOutcome.DENIED && it.actorName == "Bram" })
        assertTrue(allEntries.any { it.outcome == SysopAuditOutcome.DENIED && it.actorName == "Watcher" })
        assertTrue(allEntries.any { it.outcome == SysopAuditOutcome.DENIED && it.actorName == "Master" })
        assertTrue(allEntries.any { it.outcome == SysopAuditOutcome.ALLOWED && it.actorName == "Archon" })
    }

    // =========================================================================
    // CommandService Wiring & HTTP Admin Token Gating Tests
    // =========================================================================

    @Test
    fun `CommandService delegates sys and sysop commands to SysopCommandService`() = runBlocking {
        val fx = createFixture()
        val sysop = fx.characterService.createOrReroll(SYSOP_SESSION, "Archon", 1, 6, true)
        fx.authService.assignRoleToSession(SYSOP_SESSION, SysopRole.SYSOP)
        val ctx = FakeClientEventContext(SYSOP_SESSION)

        fx.commandService.executeCommand(ctx, "sys goto $VAULT_ROOM_ID")
        assertEquals(VAULT_ROOM_ID, sysop.roomId)

        sysop.currentHp = 5
        fx.commandService.executeCommand(ctx, "sysop heal")
        assertEquals(sysop.maxHp, sysop.currentHp)
    }

    @Test
    fun `RealmTransport gates admin HTTP endpoints when adminToken is configured and preserves fallback when unset`() =
        testApplication {
            val fxUnprotected = createFixture(adminToken = null)
            val fxProtected = createFixture(adminToken = ADMIN_TOKEN)

            application {
                routing {
                    RealmTransport(fxProtected.realmService, fxProtected.authService).installRoutes(this)
                }
            }

            // Missing token -> 401 Unauthorized
            val missingResp = client.get("/api/admin/realm/status")
            assertEquals(HttpStatusCode.Unauthorized, missingResp.status)

            // Wrong token -> 403 Forbidden
            val invalidResp = client.get("/api/admin/realm/status") {
                header(RealmTransport.SYSOP_TOKEN_HEADER, "wrong-token")
            }
            assertEquals(HttpStatusCode.Forbidden, invalidResp.status)

            // Valid X-Sysop-Token -> 200 OK
            val validHeaderResp = client.get("/api/admin/realm/status") {
                header(RealmTransport.SYSOP_TOKEN_HEADER, ADMIN_TOKEN)
            }
            assertEquals(HttpStatusCode.OK, validHeaderResp.status)

            // Valid Authorization: Bearer <token> -> 200 OK
            val validBearerResp = client.get("/api/admin/realm/status") {
                header(HttpHeaders.Authorization, "Bearer $ADMIN_TOKEN")
            }
            assertEquals(HttpStatusCode.OK, validBearerResp.status)

            // Audit log recorded 2 denied and 2 allowed HTTP admin attempts
            val entries = fxProtected.auditRepo.recent(10)
            assertEquals(2, entries.count { it.outcome == SysopAuditOutcome.DENIED })
            assertEquals(2, entries.count { it.outcome == SysopAuditOutcome.ALLOWED })

            // Backward compatibility when no admin token is configured
            assertEquals(
                AdminHttpAuthOutcome.ALLOWED,
                fxUnprotected.authService.authorizeAdminHttpRequest(null, "/api/admin/realm/status"),
            )
        }

    // =========================================================================
    // Reference Sysop Command Suite Tests
    // =========================================================================

    @Test
    fun `setlevel, setrace, setclass recalculate vitals and update character`() = runBlocking {
        val fx = createFixture()
        val sysop = fx.characterService.createOrReroll(SYSOP_SESSION, "Archon", 1, 1, true)
        fx.authService.assignRoleToSession(SYSOP_SESSION, SysopRole.SYSOP)
        val ctx = FakeClientEventContext(SYSOP_SESSION)

        val lvlRes = fx.sysopService.execute(ctx, sysop, "setlevel 15")
        assertTrue(lvlRes.success, lvlRes.message)
        assertEquals(15, sysop.level)
        assertEquals(sysop.maxHp, sysop.currentHp)
        assertTrue(sysop.maxHp > 50)

        val raceRes = fx.sysopService.execute(ctx, sysop, "setrace Elf")
        assertTrue(raceRes.success, raceRes.message)
        assertEquals("Elf", sysop.race.name)

        val classRes = fx.sysopService.execute(ctx, sysop, "setclass Mage")
        assertTrue(classRes.success, classRes.message)
        assertEquals("Mage", sysop.charClass.name)
        assertTrue(sysop.maxMana > 0)
    }

    @Test
    fun `giveitem self with quantity, destroyitm, and grantspell all work`() = runBlocking {
        val fx = createFixture()
        val sysop = fx.characterService.createOrReroll(SYSOP_SESSION, "Archon", 1, 2, true)
        fx.authService.assignRoleToSession(SYSOP_SESSION, SysopRole.SYSOP)
        val ctx = FakeClientEventContext(SYSOP_SESSION)

        val anyItem = fx.itemCatalog.allItems().first()
        val initialCount = sysop.inventory.count { it.template.id == anyItem.id }

        val giveRes = fx.sysopService.execute(ctx, sysop, "giveitem ${anyItem.id} 3")
        assertTrue(giveRes.success, giveRes.message)
        assertEquals(initialCount + 3, sysop.inventory.count { it.template.id == anyItem.id })

        val destroyRes = fx.sysopService.execute(ctx, sysop, "destroyitm ${anyItem.id}")
        assertTrue(destroyRes.success, destroyRes.message)
        assertEquals(initialCount + 2, sysop.inventory.count { it.template.id == anyItem.id })

        val grantAllRes = fx.sysopService.execute(ctx, sysop, "grantspell all")
        assertTrue(grantAllRes.success, grantAllRes.message)
        assertTrue(sysop.knownSpellIds.isNotEmpty())
    }

    @Test
    fun `invis, lightning, jail, pardon, and god subcommands work`() = runBlocking {
        val fx = createFixture()
        val sysop = fx.characterService.createOrReroll(SYSOP_SESSION, "Archon", 1, 6, true)
        val victim = fx.characterService.createOrReroll(TARGET_SESSION, "Victim", 1, 1, true)
        fx.authService.assignRoleToSession(SYSOP_SESSION, SysopRole.SYSOP)
        val ctx = FakeClientEventContext(SYSOP_SESSION)

        assertTrue(fx.sysopService.execute(ctx, sysop, "invis full").success)
        assertTrue(sysop.isSysopInvisible)
        assertTrue(fx.sysopService.execute(ctx, sysop, "invis noaggro").success)
        assertFalse(sysop.isSysopInvisible)
        assertTrue(sysop.isSysopNoAggro)
        assertTrue(fx.sysopService.execute(ctx, sysop, "invis off").success)
        assertFalse(sysop.isSysopNoAggro)

        val hpBefore = victim.currentHp
        assertTrue(fx.sysopService.execute(ctx, sysop, "lightning Victim").success)
        assertTrue(victim.currentHp < hpBefore)

        assertTrue(fx.sysopService.execute(ctx, sysop, "jail Victim").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "pardon Victim").success)

        assertTrue(fx.sysopService.execute(ctx, sysop, "god Victim addcurrency 5 gold").success)
        assertTrue(victim.totalCopper >= 5 * CurrencyHelper.COPPER_PER_GOLD)
        assertTrue(fx.sysopService.execute(ctx, sysop, "god Victim saint").success)
        assertEquals(-300, victim.evilPoints)
        assertTrue(fx.sysopService.execute(ctx, sysop, "god Victim add exp 500").success)
        assertEquals(500L, victim.experience)

        // Self/me alias and multi-word character full names in sys god
        val multiWord = fx.characterService.createOrReroll("multi-sess", "Aldric Storm", 1, 1, true)
        assertTrue(fx.sysopService.execute(ctx, sysop, "god self addcurrency 10 gold").success)
        assertTrue(sysop.totalCopper >= 10 * CurrencyHelper.COPPER_PER_GOLD)
        assertTrue(fx.sysopService.execute(ctx, sysop, "god me good").success)
        assertEquals(-100, sysop.evilPoints)
        assertTrue(fx.sysopService.execute(ctx, sysop, "god Aldric Storm add exp 250").success)
        assertEquals(250L, multiWord.experience)
    }

    @Test
    fun `list, report, map, buffers, diag, configure, reset, cleanup, arena, access, quest, board work`() = runBlocking {
        val fx = createFixture()
        val sysop = fx.characterService.createOrReroll(SYSOP_SESSION, "Archon", 1, 6, true)
        val hero = fx.characterService.createOrReroll(TARGET_SESSION, "Hero", 1, 1, true)
        fx.authService.assignRoleToSession(SYSOP_SESSION, SysopRole.SYSOP)
        val ctx = FakeClientEventContext(SYSOP_SESSION)

        assertTrue(fx.sysopService.execute(ctx, sysop, "list users").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "list evil").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "list items").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "list spells").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "list rooms").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "report summary").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "report users").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "map").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "buffers").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "buffers save").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "diag").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "configure").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "reset area").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "cleanup").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "arena combat").success)
        assertTrue(fx.sysopService.isArenaCombatMode)
        assertTrue(fx.sysopService.execute(ctx, sysop, "arena normal").success)
        assertFalse(fx.sysopService.isArenaCombatMode)

        assertTrue(fx.sysopService.execute(ctx, sysop, "access Hero gm").success)
        assertEquals(SysopRole.GAME_MASTER, fx.authService.resolveRole(hero))

        assertTrue(fx.sysopService.execute(ctx, sysop, "quest").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "quest Hero 1 complete").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "quest Hero").success)

        assertFalse(fx.sysopService.execute(ctx, sysop, "board reset").success)
        assertTrue(fx.sysopService.execute(ctx, sysop, "board reset confirm").success)
    }

    @Test
    fun `devAutoLoginEmail automatically grants SUPER_ADMIN role for local dev`() {
        val devAccountId = UUID.fromString("00000000-0000-0000-0000-000000000042")
        val devAccount = Account(
            id = devAccountId,
            email = "dev@local.test",
            passwordHash = "hash",
            displayName = "Dev",
            isSysop = false,
        )
        val fx = createFixture(
            accounts = mapOf(devAccountId to devAccount),
            devAutoLoginEmail = "dev@local.test",
        )
        val devChar = fx.characterService.createOrReroll(SYSOP_SESSION, "DevHero", 1, 6, true, accountId = devAccountId)
        assertEquals(SysopRole.SUPER_ADMIN, fx.authService.resolveRole(devChar))
    }
}
