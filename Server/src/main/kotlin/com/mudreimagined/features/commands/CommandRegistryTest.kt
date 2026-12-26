package com.mudreimagined.features.commands

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.magic.SpellService
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.DefaultWorldNavigationService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomExitData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.EventEnvelope
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [CommandRegistry], [PlayerAliasService], [CommandQueueService], and their
 * integration with [CommandService].
 */
class CommandRegistryTest {

    companion object {
        private const val SESSION_ID = "reg-sess-1"
        private const val ROOM_A = "1/1382"
        private const val ROOM_B = "1/1383"
    }

    private class SimpleWorldRepository : WorldRepository {
        private val rooms = mapOf(
            ROOM_A to RoomData(
                id = ROOM_A,
                mapNumber = 1,
                roomNumber = 1382,
                name = "Town Square",
                biome = "silvermere",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf("E" to RoomExitData("E", ROOM_B, 1, isDoor = false)),
            ),
            ROOM_B to RoomData(
                id = ROOM_B,
                mapNumber = 1,
                roomNumber = 1383,
                name = "East Gate",
                biome = "road",
                light = 0,
                shopId = 0,
                npcId = 0,
                entities = emptyList(),
                exits = mapOf("W" to RoomExitData("W", ROOM_A, 1, isDoor = false)),
            ),
        )

        override fun getRoom(roomId: String): RoomData? = rooms[roomId]
        override fun getRoomCount(): Int = rooms.size
        override fun getBiomeCounts(): Map<String, Int> = emptyMap()
        override fun searchRooms(query: String, maxResults: Int): List<RoomData> = emptyList()
    }

    private class CapturingContext(override val sessionId: String) : ClientEventContext {
        val replies = mutableListOf<EventEnvelope>()
        override suspend fun reply(envelope: EventEnvelope) { replies.add(envelope) }
        override suspend fun subscribe(scope: String) {}
        override suspend fun unsubscribe(scope: String) {}
    }

    /**
     * Verifies prefix resolution and explicit alias resolution for standard commands.
     */
    @Test
    fun `registry resolves prefixes and explicit aliases accurately`() {
        val registry = CommandRegistry.createDefault()

        assertEquals(
            CommandResolution.Resolved("equip", CommandMatchKind.PREFIX),
            registry.resolve("equ"),
        )
        assertEquals(
            CommandResolution.Resolved("exits", CommandMatchKind.PREFIX),
            registry.resolve("exi"),
        )
        assertEquals(
            CommandResolution.Resolved("train", CommandMatchKind.ALIAS),
            registry.resolve("tra"),
        )
        assertEquals(
            CommandResolution.Resolved("track", CommandMatchKind.PREFIX),
            registry.resolve("trac"),
        )
        assertEquals(
            CommandResolution.Resolved("inventory", CommandMatchKind.ALIAS),
            registry.resolve("inv"),
        )
        assertEquals(
            CommandResolution.Resolved("look", CommandMatchKind.PREFIX),
            registry.resolve("loo"),
        )
        assertEquals(
            CommandResolution.Resolved("attack", CommandMatchKind.ALIAS),
            registry.resolve("att"),
        )
        assertEquals(
            CommandResolution.Resolved("brief", CommandMatchKind.EXACT),
            registry.resolve("BRIEF"),
        )
    }

    /**
     * Verifies ambiguous prefixes return all matching canonical candidates sorted alphabetically.
     */
    @Test
    fun `registry reports ambiguous prefixes with sorted candidates`() {
        val registry = CommandRegistry.createDefault()
        val result = registry.resolve("re")

        val ambiguous = assertIs<CommandResolution.Ambiguous>(result)
        assertEquals("re", ambiguous.input)
        assertTrue(ambiguous.candidates.containsAll(listOf("remove", "reputation", "reroll", "rest")))
        assertEquals(ambiguous.candidates.sorted(), ambiguous.candidates)
    }

    /**
     * Verifies unknown commands return [CommandResolution.Unknown].
     */
    @Test
    fun `registry returns unknown for unmatched input`() {
        val registry = CommandRegistry.createDefault()
        assertEquals(CommandResolution.Unknown("xyzzy"), registry.resolve("xyzzy"))
    }

    /**
     * Verifies [PlayerAliasService] supports alias CRUD, argument forwarding, placeholder substitution,
     * cycle detection, and max recursion depth protection.
     */
    @Test
    fun `alias service handles expansion, arguments, cycles, and depth limits`() {
        val aliases = PlayerAliasService(maxAliasesPerSession = 10, maxExpansionDepth = 3)

        assertTrue(aliases.setAlias(SESSION_ID, "k", "attack").isSuccess)
        assertTrue(aliases.setAlias(SESSION_ID, "greetall", "say Hello $*!").isSuccess)

        val expandedArgs = assertIs<AliasExpansionResult.Success>(aliases.expand(SESSION_ID, "k goblin"))
        assertEquals("attack goblin", expandedArgs.expandedCommand)
        assertTrue(expandedArgs.wasExpanded)

        val expandedPlaceholder = assertIs<AliasExpansionResult.Success>(aliases.expand(SESSION_ID, "greetall friends"))
        assertEquals("say Hello friends!", expandedPlaceholder.expandedCommand)

        // Direct and mutual cycles are caught cleanly
        assertTrue(aliases.setAlias(SESSION_ID, "loop1", "loop2").isSuccess)
        assertTrue(aliases.setAlias(SESSION_ID, "loop2", "loop1").isSuccess)
        val cycleResult = aliases.expand(SESSION_ID, "loop1")
        assertIs<AliasExpansionResult.CycleOrDepthExceeded>(cycleResult)
        assertTrue(cycleResult.reason.contains("cycle", ignoreCase = true))

        // Chain exceeding maxExpansionDepth (3) is rejected
        assertTrue(aliases.setAlias(SESSION_ID, "c1", "c2").isSuccess)
        assertTrue(aliases.setAlias(SESSION_ID, "c2", "c3").isSuccess)
        assertTrue(aliases.setAlias(SESSION_ID, "c3", "c4").isSuccess)
        assertTrue(aliases.setAlias(SESSION_ID, "c4", "look").isSuccess)
        val depthResult = aliases.expand(SESSION_ID, "c1")
        assertIs<AliasExpansionResult.CycleOrDepthExceeded>(depthResult)
        assertTrue(depthResult.reason.contains("depth", ignoreCase = true))

        // Removal works cleanly
        assertTrue(aliases.removeAlias(SESSION_ID, "k"))
        assertFalse(aliases.removeAlias(SESSION_ID, "k"))
        val unexpanded = assertIs<AliasExpansionResult.Success>(aliases.expand(SESSION_ID, "k goblin"))
        assertFalse(unexpanded.wasExpanded)
    }

    /**
     * Verifies [CommandQueueService] splits semicolon-separated commands in FIFO order and enforces queue cap.
     */
    @Test
    fun `command queue splits semicolons and enforces maximum capacity`() {
        val queue = CommandQueueService(maxQueueSize = 3)
        val result = queue.splitAndEnqueue(SESSION_ID, "n; e; look; get all; inv")

        assertEquals(3, result.enqueuedCount)
        assertEquals(2, result.droppedCount)
        assertEquals(3, result.currentQueueSize)
        assertEquals(listOf("n", "e", "look"), queue.drainAll(SESSION_ID))
        assertEquals(0, queue.size(SESSION_ID))
    }

    /**
     * Verifies [CommandService] executes prefix commands, user aliases, and semicolon-separated macro queues end-to-end.
     */
    @Test
    fun `command service dispatches prefixes, aliases, and semicolon command queues`() = runBlocking {
        val bus = InMemoryMessageBus()
        val worldRepo = SimpleWorldRepository()
        val charCatalog = InMemoryCharacterCatalogRepository()
        val itemCatalog = InMemoryItemCatalogRepository()
        val spellCatalog = InMemorySpellCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val secretsService = RoomSecretsService()
        val navService = DefaultWorldNavigationService(worldRepository = worldRepo, roomSecretsService = secretsService)
        val charService = DefaultCharacterService(charCatalog, itemCatalog, spellCatalog, bus)
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)
        val terminal = TerminalEmitter(bus)
        val combatService = CombatService(charService, monsterService, terminal, bus)
        val spellService = SpellService(spellCatalog, charService, monsterService, terminal, bus)
        val chatService = ChatService(charService, worldRepo, bus, terminal)
        val roomFormatter = RoomFormatter(worldRepo, monsterService, groundRepo, charService, terminal, secretsService)
        val aliasService = PlayerAliasService()
        val queueService = CommandQueueService()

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
            commandRegistry = CommandRegistry.createDefault(),
            playerAliasService = aliasService,
            commandQueueService = queueService,
        )

        navService.enterWorld(SESSION_ID, ROOM_A)
        val ctx = CapturingContext(SESSION_ID)
        val player = charService.getOrCreateCharacter(SESSION_ID)

        // Unambiguous prefix abbreviation 'bri' -> 'brief'
        commandService.executeCommand(ctx, "bri")
        assertTrue(player.briefMode)

        // Define a multi-command macro alias and invoke it
        commandService.executeCommand(ctx, "alias hop e; verbose")
        commandService.executeCommand(ctx, "hop")
        assertEquals(ROOM_B, player.roomId)
        assertFalse(player.briefMode)

        // Semicolon-separated direct command queue
        commandService.executeCommand(ctx, "w; brief")
        assertEquals(ROOM_A, player.roomId)
        assertTrue(player.briefMode)
    }

    /**
     * Verifies commands queue up to 15 items and movement commands wait patiently while on
     * movement cooldown, executing in FIFO order only once the cooldown expires.
     */
    @Test
    fun `command queue caps at 15 and defers queued moves until movement cooldown expires`() = runBlocking {
        assertEquals(15, CommandQueueService.DEFAULT_MAX_QUEUE_SIZE)

        var nowMs = 10_000L
        val cooldownTracker = com.mudreimagined.features.world.tick.MovementCooldownTracker(clock = { nowMs }, enabled = true)
        val bus = InMemoryMessageBus()
        val worldRepo = SimpleWorldRepository()
        val charCatalog = InMemoryCharacterCatalogRepository()
        val itemCatalog = InMemoryItemCatalogRepository()
        val spellCatalog = InMemorySpellCatalogRepository()
        val groundRepo = RoomGroundRepository(itemCatalog)
        val secretsService = RoomSecretsService()
        val navService = DefaultWorldNavigationService(
            worldRepository = worldRepo,
            roomSecretsService = secretsService,
            movementCooldownTracker = cooldownTracker,
        )
        val charService = DefaultCharacterService(charCatalog, itemCatalog, spellCatalog, bus)
        val monsterService = MonsterService(worldRepo, itemCatalog, groundRepo)
        val terminal = TerminalEmitter(bus)
        val combatService = CombatService(charService, monsterService, terminal, bus)
        val spellService = SpellService(spellCatalog, charService, monsterService, terminal, bus)
        val chatService = ChatService(charService, worldRepo, bus, terminal)
        val roomFormatter = RoomFormatter(worldRepo, monsterService, groundRepo, charService, terminal, secretsService)
        val queueService = CommandQueueService()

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
            commandRegistry = CommandRegistry.createDefault(),
            playerAliasService = PlayerAliasService(),
            commandQueueService = queueService,
            movementCooldownTracker = cooldownTracker,
        )

        navService.enterWorld(SESSION_ID, ROOM_A)
        val ctx = CapturingContext(SESSION_ID)
        val player = charService.getOrCreateCharacter(SESSION_ID)

        // First move executes immediately (ROOM_A -> ROOM_B) and starts movement cooldown (~3000ms)
        commandService.executeCommand(ctx, "e")
        assertEquals(ROOM_B, player.roomId)
        assertTrue(cooldownTracker.remainingCooldownMs(SESSION_ID, nowMs) > 0L)

        // Queue a return move + brief while still on cooldown: neither should fire yet!
        commandService.executeCommand(ctx, "w")
        commandService.executeCommand(ctx, "brief")
        assertEquals(ROOM_B, player.roomId)
        assertFalse(player.briefMode)
        assertEquals(2, queueService.size(SESSION_ID))

        // Ticking while still on cooldown does NOT trigger the queued move
        nowMs += 1_000L
        commandService.processAllPendingQueues()
        assertEquals(ROOM_B, player.roomId)
        assertEquals(2, queueService.size(SESSION_ID))

        // Once cooldown expires, draining executes 'w' (ROOM_B -> ROOM_A) and then 'brief' in FIFO order
        nowMs += 5_000L
        commandService.processAllPendingQueues()
        assertEquals(ROOM_A, player.roomId)
        assertTrue(player.briefMode)
        assertEquals(0, queueService.size(SESSION_ID))

        // Enqueuing 17 commands while on cooldown caps at 15 and clearqueue flushes them immediately
        repeat(17) { commandService.executeCommand(ctx, "e") }
        assertEquals(15, queueService.size(SESSION_ID))
        commandService.executeCommand(ctx, "cq")
        assertEquals(0, queueService.size(SESSION_ID))
    }
}
