package com.mudreimagined.features.commands

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.combat.InterleavedRoundScheduler
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.ActiveSpellEffect
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.magic.SpellEffectKind
import com.mudreimagined.features.magic.SpellService
import com.mudreimagined.protocol.TerminalOutputEvent
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.DefaultWorldNavigationService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [CommandService] covering core player commands: movement, brief/verbose,
 * secret exit discovery, combat engage/break, and item get/drop/equip/unequip.
 */
class CommandServiceTest {

    companion object {
        private const val SESSION_ID = "cmd-sess-1"
        private const val START_ROOM_ID = "1/1382"
        private const val EAST_ROOM_ID = "1/1383"
        private const val SECRET_ROOM_ID = "9/1"
        private const val GOBLIN_ENTITY_ID = 50
    }

    /**
     * Minimal fake [WorldRepository] with Silvermere East Gate, an east room, and a secret room.
     */
    private class FakeWorldRepository : WorldRepository {
        private val rooms = mapOf(
            START_ROOM_ID to RoomData(
                id = START_ROOM_ID,
                mapNumber = 1,
                roomNumber = 1382,
                name = "Silvermere East Gate",
                biome = "silvermere",
                light = 0,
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
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf("W" to RoomExitData("W", START_ROOM_ID, 1, isDoor = false)),
            ),
            SECRET_ROOM_ID to RoomData(
                id = SECRET_ROOM_ID,
                mapNumber = 9,
                roomNumber = 1,
                name = "Hidden Sewer",
                biome = "sewer",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf("U" to RoomExitData("U", START_ROOM_ID, 1, isDoor = false)),
            ),
        )

        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
    }

    /**
     * Minimal fake [ClientEventContext] that captures replies and room subscriptions.
     */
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

    /**
     * Holds wired collaborators for a [CommandService] test case.
     */
    private data class CommandFixture(
        val commandService: CommandService,
        val characterService: DefaultCharacterService,
        val secretsService: RoomSecretsService,
        val navigationService: DefaultWorldNavigationService,
        val bus: InMemoryMessageBus,
        val context: FakeClientEventContext,
        val itemCatalog: InMemoryItemCatalogRepository,
        val groundRepo: RoomGroundRepository,
    )

    /**
     * Creates a fresh [CommandFixture] backed entirely by in-memory repositories.
     */
    private fun createFixture(): CommandFixture {
        val bus = InMemoryMessageBus()
        val worldRepo = FakeWorldRepository()
        val charCatalog = InMemoryCharacterCatalogRepository()
        val itemCatalog = InMemoryItemCatalogRepository()
        val spellCatalog = InMemorySpellCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val secretsService = RoomSecretsService()
        val charService = DefaultCharacterService(charCatalog, itemCatalog, spellCatalog, bus)
        val navService = DefaultWorldNavigationService(
            worldRepository = worldRepo,
            characterService = charService,
            roomSecretsService = secretsService,
        )
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)
        val terminal = TerminalEmitter(bus)
        val combatService = CombatService(
            characterService = charService,
            monsterService = monsterService,
            terminal = terminal,
            messageBus = bus,
            messageCatalog = InMemoryMessageCatalogRepository(),
            roundScheduler = InterleavedRoundScheduler(),
            worldRepository = worldRepo,
        )
        val spellService = SpellService(spellCatalog, charService, monsterService, terminal, bus)
        val chatService = ChatService(charService, worldRepo, bus, terminal)
        val roomFormatter = RoomFormatter(worldRepo, monsterService, groundRepo, charService, terminal, secretsService)

        val commandService = CommandService(
            characterService = charService,
            characterCatalog = charCatalog,
            worldNavigationService = navService,
            worldRepository = worldRepo,
            combatService = combatService,
            spellService = spellService,
            spellCatalog = spellCatalog,
            itemCatalog = itemCatalog,
            groundRepository = groundRepo,
            chatService = chatService,
            roomFormatter = roomFormatter,
            terminal = terminal,
            messageBus = bus,
            roomSecretsService = secretsService,
            monsterService = monsterService,
        )

        navService.enterWorld(SESSION_ID, START_ROOM_ID)
        return CommandFixture(
            commandService = commandService,
            characterService = charService,
            secretsService = secretsService,
            navigationService = navService,
            bus = bus,
            context = FakeClientEventContext(SESSION_ID),
            itemCatalog = itemCatalog,
            groundRepo = groundRepo,
        )
    }

    /**
     * Verifies brief/verbose toggles, directional movement, and secret exit discovery via `search`.
     */
    @Test
    fun `executeCommand handles brief mode, directional movement, and search discovery`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.getOrCreateCharacter(SESSION_ID)

        fixture.commandService.executeCommand(fixture.context, "brief")
        assertTrue(player.briefMode)

        fixture.commandService.executeCommand(fixture.context, "verbose")
        assertFalse(player.briefMode)

        // Move east while sneaking so departing free swing cannot interrupt the test
        player.isSneaking = true
        fixture.commandService.executeCommand(fixture.context, "e")
        assertEquals(EAST_ROOM_ID, player.roomId)

        // Move back west and search for the hidden grate leading down
        fixture.commandService.executeCommand(fixture.context, "w")
        assertEquals(START_ROOM_ID, player.roomId)

        fixture.commandService.executeCommand(fixture.context, "search")
        assertTrue(fixture.secretsService.isRevealed(SESSION_ID, START_ROOM_ID, "D"))
    }

    /**
     * Verifies combat commands engage and break combat, and `get`/`drop` move items between floor and inventory.
     */
    @Test
    fun `executeCommand handles combat engagement, break, and ground item pickup`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.getOrCreateCharacter(SESSION_ID)
        player.roomId = START_ROOM_ID

        fixture.commandService.executeCommand(fixture.context, "attack goblin")
        assertTrue(player.inCombat)

        fixture.commandService.executeCommand(fixture.context, "break")
        assertFalse(player.inCombat)

        // Room 1/1382 is seeded with a torch on the floor
        fixture.commandService.executeCommand(fixture.context, "get torch")
        assertTrue(player.inventory.any { it.template.name.equals("torch", ignoreCase = true) })

        fixture.commandService.executeCommand(fixture.context, "drop torch")
        assertFalse(player.inventory.any { it.template.name.equals("torch", ignoreCase = true) })
    }

    /**
     * Verifies `st` / `stat` / `stats` emit the MajorMUD 3-column stat sheet with aligned labels,
     * green/cyan color roles, red asterisk markers for modified stats, and active buff status lines.
     */
    @Test
    fun `executeCommand stat formats aligned three-column sheet with modified stats and buffs`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.createOrReroll(SESSION_ID, "Gemini Boron", raceId = 1, classId = 9, lawful = true)
        player.experience = 130L
        player.lives = 9
        player.characterPoints = 0
        player.currentHp = 43
        player.maxHp = 43
        player.currentMana = 12
        player.maxMana = 12

        // Apply a Strength buff spell (modifies Strength) and a custom-message buff
        player.activeSpells.add(
            ActiveSpellEffect(
                spellId = InMemorySpellCatalogRepository.SPELL_STRENGTH,
                name = "Strength",
                effectKind = SpellEffectKind.BUFF_STR,
                magnitude = 15,
                remainingTicks = 20,
                beneficial = true,
                wearOffMessage = "Your surge of primal strength subsides.",
                statusMessage = "You feel scary!",
            ),
        )
        player.activeSpells.add(
            ActiveSpellEffect(
                spellId = InMemorySpellCatalogRepository.SPELL_BARKSKIN,
                name = "Barkskin",
                effectKind = SpellEffectKind.BUFF_AC,
                magnitude = 5,
                remainingTicks = 20,
                beneficial = true,
                wearOffMessage = "The protective barkskin around you crumbles away.",
                statusMessage = "Thick, iron-hard bark sheaths your skin.",
            ),
        )

        val emitted = mutableListOf<TerminalOutputEvent>()
        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.bus.subscribe("session:$SESSION_ID").collect { env ->
                if (env.type == "terminal.output") {
                    emitted.add(TerminalOutputEvent.parseFrom(env.payload))
                }
            }
        }

        try {
            fixture.commandService.executeCommand(fixture.context, "st")
            yield()

            val lines = emitted.map { evt -> evt.segmentsList.joinToString("") { it.text } }
            assertEquals(11, lines.size, "Expected 9 stat-sheet rows + 2 active buff lines, got:\n${lines.joinToString("\n")}")

            // Verify left-aligned columns: col 2 starts at index 22, col 3 starts at index 47
            assertEquals(47, lines[0].indexOf("Lives/CP:"))
            assertEquals(22, lines[1].indexOf("Exp:"))
            assertEquals(47, lines[1].indexOf("Perception:"))
            assertEquals(22, lines[2].indexOf("Level:"))
            assertEquals(47, lines[2].indexOf("Stealth:"))
            assertEquals(22, lines[3].indexOf("Armour Class:"))
            assertEquals(47, lines[3].indexOf("Thievery:"))
            assertEquals(22, lines[4].indexOf("Spellcasting:"))
            assertEquals(47, lines[4].indexOf("Traps:"))
            assertEquals(47, lines[5].indexOf("Picklocks:"))
            assertEquals(22, lines[6].indexOf("Agility:"))
            assertEquals(47, lines[6].indexOf("Tracking:"))
            assertEquals(22, lines[7].indexOf("Health:"))
            assertEquals(47, lines[7].indexOf("Martial Arts:"))
            assertEquals(22, lines[8].indexOf("Charm:"))
            assertEquals(47, lines[8].indexOf("MagicRes:"))

            // Verify col 1 values (Name, Race, Class, Hits, Mana) are all left-aligned at index 7
            assertEquals(7, lines[0].indexOf("Gemini Boron"))
            assertEquals(7, lines[1].indexOf(player.race.name))
            assertEquals(7, lines[2].indexOf(player.charClass.name))
            assertEquals(7, lines[3].indexOf("43/43"))
            assertEquals(7, lines[4].indexOf("12/12"))

            // Verify col 2 values (Exp, Level, Armour Class, Spellcasting) are all right-aligned ending at index 43
            val col2End = 22 + 21
            val expEnd = lines[1].indexOf("130") + "130".length
            val lvlEnd = lines[2].indexOf("1", startIndex = 22) + "1".length
            val acStr = "${com.mudreimagined.features.character.CharacterFormulas.calculateArmorClass(player)}/${com.mudreimagined.features.character.CharacterFormulas.calculateDamageResistTenths(player) / 10}"
            val acEnd = lines[3].indexOf(acStr, startIndex = 22) + acStr.length
            val scStr = com.mudreimagined.features.character.CharacterFormulas.calculateSpellcasting(player.level, player.effectiveStats(), player.charClass).toString()
            val scEnd = lines[4].indexOf(scStr, startIndex = 22) + scStr.length
            assertEquals(col2End, expEnd)
            assertEquals(col2End, lvlEnd)
            assertEquals(col2End, acEnd)
            assertEquals(col2End, scEnd)

            // Verify color roles: labels are green (stat_label), unmodified values are cyan (stat_value),
            // modified Strength has leading '*' and is red (stat_modified)
            val nameRowSegments = emitted[0].segmentsList
            assertTrue(nameRowSegments.any { it.text == "Name:" && it.role == MudColorRole.STAT_LABEL })
            assertTrue(nameRowSegments.any { it.text == "Gemini Boron" && it.role == MudColorRole.STAT_VALUE })
            assertTrue(nameRowSegments.any { it.text == "Lives/CP:" && it.role == MudColorRole.STAT_LABEL })
            assertTrue(nameRowSegments.any { it.text == "9/0" && it.role == MudColorRole.STAT_VALUE })

            val strengthRowSegments = emitted[6].segmentsList
            val expectedStr = "*${player.baseStats.strength + 15}"
            assertTrue(
                strengthRowSegments.any { it.text == expectedStr && it.role == MudColorRole.STAT_MODIFIED },
                "Expected modified strength '$expectedStr' in red, segments: ${strengthRowSegments.map { it.text to it.role }}",
            )
            assertTrue(
                strengthRowSegments.any { it.text == player.baseStats.agility.toString() && it.role == MudColorRole.STAT_VALUE },
                "Expected unmodified agility in cyan, segments: ${strengthRowSegments.map { it.text to it.role }}",
            )

            // Verify primary stat values are right-aligned (col 1 ends at 15, col 2 ends at 35) with >= 1 space after label
            val strEnd = lines[6].indexOf(expectedStr) + expectedStr.length
            val intStr = player.baseStats.intellect.toString()
            val intEnd = lines[7].indexOf(intStr) + intStr.length
            val wilStr = player.baseStats.willpower.toString()
            val wilEnd = lines[8].indexOf(wilStr) + wilStr.length
            assertEquals(15, strEnd)
            assertEquals(15, intEnd)
            assertEquals(15, wilEnd)
            assertTrue(lines[6].substring("Strength:".length, lines[6].indexOf(expectedStr)).length >= 1)
            assertTrue(lines[7].substring("Intellect:".length, lines[7].indexOf(intStr)).length >= 2)

            val agiStr = player.baseStats.agility.toString()
            val hltStr = player.baseStats.health.toString()
            val chmStr = player.baseStats.charm.toString()
            assertEquals(35, lines[6].indexOf(agiStr, startIndex = 22) + agiStr.length)
            assertEquals(35, lines[7].indexOf(hltStr, startIndex = 22) + hltStr.length)
            assertEquals(35, lines[8].indexOf(chmStr, startIndex = 22) + chmStr.length)

            // Verify buff status lines appear below the stat grid
            assertEquals("You feel scary!", lines[9])
            assertEquals("Thick, iron-hard bark sheaths your skin.", lines[10])

            // Verify `stats` alias also works
            emitted.clear()
            fixture.commandService.executeCommand(fixture.context, "stats")
            yield()
            assertEquals(11, emitted.size)
        } finally {
            collectorJob.cancel()
        }
    }

    /**
     * Verifies denied moves emit only `world.move_denied` (no duplicate terminal line), and
     * moving after an out-of-band room change (e.g., death respawn) uses the player's current room.
     */
    @Test
    fun `executeCommand move avoids duplicate denial message and syncs after respawn room change`() = runBlocking {
        val fixture = createFixture()
        val player = fixture.characterService.getOrCreateCharacter(SESSION_ID)
        player.isSneaking = true

        val terminalLines = mutableListOf<TerminalOutputEvent>()
        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.bus.subscribe("session:$SESSION_ID").collect { env ->
                if (env.type == "terminal.output") {
                    terminalLines.add(TerminalOutputEvent.parseFrom(env.payload))
                }
            }
        }

        try {
            // Start room (1/1382) has no U exit: should reply with world.move_denied and NOT duplicate via terminal.output
            fixture.context.replies.clear()
            terminalLines.clear()
            fixture.commandService.executeCommand(fixture.context, "u")
            yield()

            assertEquals(1, fixture.context.replies.count { it.type == "world.move_denied" })
            assertEquals(0, terminalLines.size, "Move denial must not be duplicated via terminal.output")

            // Simulate out-of-band death respawn into SECRET_ROOM_ID (which has a U exit back to START_ROOM_ID)
            player.roomId = SECRET_ROOM_ID
            fixture.context.replies.clear()
            fixture.commandService.executeCommand(fixture.context, "u")
            yield()

            assertEquals(START_ROOM_ID, player.roomId)
            assertTrue(fixture.context.replies.any { it.type == "world.snapshot" })
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun `executeCommand supports newly added reference commands, aliases, and chat prefixes`() = runBlocking {
        val fixture = createFixture()
        val leader = fixture.characterService.createOrReroll(SESSION_ID, "Kael", raceId = 1, classId = 1, lawful = true)
        val follower = fixture.characterService.createOrReroll("sess-follower", "Mira", raceId = 1, classId = 4, lawful = true)
        leader.roomId = START_ROOM_ID
        follower.roomId = START_ROOM_ID
        leader.totalCopper = 100L
        follower.totalCopper = 0L

        val followerCtx = FakeClientEventContext("sess-follower")
        val terminalLines = mutableListOf<String>()
        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.bus.subscribe("session:$SESSION_ID").collect { env ->
                if (env.type == "terminal.output") {
                    val out = TerminalOutputEvent.parseFrom(env.payload)
                    terminalLines.add(out.segmentsList.joinToString("") { it.text })
                }
            }
        }

        try {
            // Registry resolves previously unregistered & new commands
            val registry = CommandRegistry.createDefault()
            assertEquals("picklock", (registry.resolve("pick") as CommandResolution.Resolved).canonicalCommand)
            assertEquals("disarm", (registry.resolve("disarm") as CommandResolution.Resolved).canonicalCommand)
            assertEquals("put", (registry.resolve("put") as CommandResolution.Resolved).canonicalCommand)
            assertEquals("hide", (registry.resolve("stash") as CommandResolution.Resolved).canonicalCommand)
            assertEquals("gangpath", (registry.resolve("broadgang") as CommandResolution.Resolved).canonicalCommand)
            assertEquals("ignore", (registry.resolve("forget") as CommandResolution.Resolved).canonicalCommand)

            // Guard toggles stance
            fixture.commandService.executeCommand(fixture.context, "guard")
            assertTrue(leader.isGuarding)
            fixture.commandService.executeCommand(fixture.context, "guard")
            assertFalse(leader.isGuarding)

            // Follow + auto-follow on leader move
            fixture.commandService.executeCommand(followerCtx, "follow Kael")
            assertEquals(leader.sessionId, follower.followingSessionId)
            leader.isSneaking = true
            fixture.commandService.executeCommand(fixture.context, "e")
            assertEquals(EAST_ROOM_ID, leader.roomId)
            assertEquals(EAST_ROOM_ID, follower.roomId)
            fixture.commandService.executeCommand(followerCtx, "follow off")
            assertEquals(null, follower.followingSessionId)

            // Share coins splits evenly between adventurers in room
            fixture.commandService.executeCommand(fixture.context, "share 40")
            assertEquals(80L, leader.totalCopper)
            assertEquals(20L, follower.totalCopper)

            // Set preference updates briefMode and preferences map
            fixture.commandService.executeCommand(fixture.context, "set brief on")
            assertTrue(leader.briefMode)
            assertEquals("on", leader.preferences["brief"])

            // Room, Version, Action, Forgive, ? exp, ? expr, and chat prefixes (- and >)
            terminalLines.clear()
            fixture.commandService.executeCommand(fixture.context, "room")
            fixture.commandService.executeCommand(fixture.context, "version")
            fixture.commandService.executeCommand(fixture.context, "action")
            fixture.commandService.executeCommand(fixture.context, "forgive Mira")
            fixture.commandService.executeCommand(fixture.context, "? exp")
            fixture.commandService.executeCommand(fixture.context, "? expr 1000")
            fixture.commandService.executeCommand(fixture.context, "-Hello realm!")
            fixture.commandService.executeCommand(fixture.context, ">Mira Psst!")
            yield()

            assertTrue(terminalLines.any { it.contains("Room [$EAST_ROOM_ID]") })
            assertTrue(terminalLines.any { it.contains("MUD: Reimagined Server") })
            assertTrue(terminalLines.any { it.contains("Available social actions:") })
            assertTrue(terminalLines.any { it.contains("You forgive Mira") })
            assertTrue(terminalLines.any { it.contains("Experience") && it.contains("Topic") })
            assertTrue(terminalLines.any { it.contains("Exp:") && it.contains("Exp needed for next level:") })
            assertTrue(terminalLines.any { it.contains("Current rate:") })
            assertTrue(terminalLines.any { it.contains("Level") && it.contains("Estimate at rate") })
            assertTrue(terminalLines.any { it.contains("At 1000 XP/hr") })

            // Hide / stash item on ground -> hidden from normal floor, revealable via search & pickable
            val sword = fixture.itemCatalog.createInstance(1)!!
            leader.inventory.add(sword)
            terminalLines.clear()
            fixture.commandService.executeCommand(fixture.context, "stash ${sword.template.name}")
            yield()
            assertTrue(leader.inventory.none { it.instanceId == sword.instanceId })
            assertTrue(terminalLines.any { it.contains("You hide ${sword.template.name}") })
            val revealed = fixture.groundRepo.revealNextHiddenItems(leader.sessionId, leader.roomId, maxToReveal = 1)
            assertEquals(1, revealed.size)
            assertEquals(sword.instanceId, revealed.first().instanceId)

            // Coinage across drop, get, hide/stash, give, share, deposit, and withdraw
            fixture.groundRepo.clearRoom(leader.roomId)
            leader.totalCopper = 100_000L // 10 gold
            leader.bankCopper = 0L
            follower.totalCopper = 0L

            // Drop specific coinage & pick up partial/full coinage
            fixture.commandService.executeCommand(fixture.context, "drop 2 gold")
            assertEquals(80_000L, leader.totalCopper)
            assertEquals(20_000L, fixture.groundRepo.get(leader.roomId)?.copper)

            fixture.commandService.executeCommand(fixture.context, "get 50 silver")
            assertEquals(85_000L, leader.totalCopper)
            assertEquals(15_000L, fixture.groundRepo.get(leader.roomId)?.copper)

            fixture.commandService.executeCommand(fixture.context, "get coins")
            assertEquals(100_000L, leader.totalCopper)
            assertEquals(0L, fixture.groundRepo.get(leader.roomId)?.copper)

            // Hide / stash coinage -> stored in hiddenCopper, invisible on normal floor, retrievable by exact get or search+get
            fixture.commandService.executeCommand(fixture.context, "stash 3 gold")
            assertEquals(70_000L, leader.totalCopper)
            assertEquals(0L, fixture.groundRepo.get(leader.roomId)?.copper)
            assertEquals(30_000L, fixture.groundRepo.getHiddenCopper(leader.roomId))

            fixture.commandService.executeCommand(fixture.context, "get 1 gold")
            assertEquals(80_000L, leader.totalCopper)
            assertEquals(20_000L, fixture.groundRepo.getHiddenCopper(leader.roomId))

            assertEquals(20_000L, fixture.groundRepo.revealHiddenCopper(leader.sessionId, leader.roomId))
            fixture.commandService.executeCommand(fixture.context, "get coins")
            assertEquals(100_000L, leader.totalCopper)
            assertEquals(0L, fixture.groundRepo.getHiddenCopper(leader.roomId))

            // Give coinage (with and without "to")
            fixture.commandService.executeCommand(fixture.context, "give 2 gold to Mira")
            assertEquals(80_000L, leader.totalCopper)
            assertEquals(20_000L, follower.totalCopper)

            fixture.commandService.executeCommand(fixture.context, "give 50 silver Mira")
            assertEquals(75_000L, leader.totalCopper)
            assertEquals(25_000L, follower.totalCopper)

            // Share coinage with denomination
            fixture.commandService.executeCommand(fixture.context, "share 2 gold")
            assertEquals(65_000L, leader.totalCopper)
            assertEquals(35_000L, follower.totalCopper)

            // Deposit & withdraw with denominations (and invalid input does not deposit everything)
            fixture.commandService.executeCommand(fixture.context, "deposit notacoin")
            assertEquals(65_000L, leader.totalCopper)
            assertEquals(0L, leader.bankCopper)

            fixture.commandService.executeCommand(fixture.context, "deposit 1 gold 50 silver")
            assertEquals(50_000L, leader.totalCopper)
            assertEquals(15_000L, leader.bankCopper)

            fixture.commandService.executeCommand(fixture.context, "withdraw 50 silver")
            assertEquals(55_000L, leader.totalCopper)
            assertEquals(10_000L, leader.bankCopper)
        } finally {
            collectorJob.cancel()
        }
    }
}
