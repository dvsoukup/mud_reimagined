package com.mudreimagined.features.commands

import com.mudreimagined.features.admin.sysop.SysopCommandService
import com.mudreimagined.features.character.CharacterCatalogRepository
import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PendingCombatAction
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.character.PlayerLookFormatter
import com.mudreimagined.features.character.RealmLogoutService
import com.mudreimagined.features.character.PrimaryStats
import com.mudreimagined.features.chat.ChatService
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.economy.ShopService
import com.mudreimagined.features.items.ContainerService
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.ItemType
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.items.WearSlot
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.features.magic.SpellService
import com.mudreimagined.features.messages.MessageFormatter
import com.mudreimagined.features.monsters.MonsterAiService
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.progression.TrainerService
import com.mudreimagined.features.quests.QuestCommandHandler
import com.mudreimagined.features.skills.LockpickService
import com.mudreimagined.features.skills.SkillService
import com.mudreimagined.features.social.SocialCommandHandler
import com.mudreimagined.features.social.party.PartyService
import com.mudreimagined.features.social.who.WhoFormatter
import com.mudreimagined.features.world.navigation.MoveOutcome
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.SafeRoomPolicy
import com.mudreimagined.features.world.navigation.WorldNavigationService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.features.world.tick.MovementCooldownTracker
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.exitRevealedEvent
import com.mudreimagined.protocol.roomActorEvent
import com.mudreimagined.protocol.roomExitProto
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.MessageBus
import com.mudreimagined.shared.bus.SessionSubscriptionRegistry
import kotlin.math.min

class CommandService(
    private val characterService: CharacterService,
    private val characterCatalog: CharacterCatalogRepository,
    private val worldNavigationService: WorldNavigationService,
    private val worldRepository: WorldRepository,
    private val combatService: CombatService,
    private val spellService: SpellService,
    private val spellCatalog: SpellCatalogRepository,
    private val itemCatalog: ItemCatalogRepository,
    private val groundRepository: RoomGroundRepository,
    private val chatService: ChatService,
    private val roomFormatter: RoomFormatter,
    private val terminal: TerminalEmitter,
    private val messageBus: MessageBus,
    private val roomSecretsService: RoomSecretsService,
    private val monsterService: MonsterService,
    private val questCommandHandler: QuestCommandHandler? = null,
    private val commandRegistry: CommandRegistry = CommandRegistry.createDefault(),
    private val playerAliasService: PlayerAliasService = PlayerAliasService(),
    private val commandQueueService: CommandQueueService = CommandQueueService(),
    private val monsterAiService: MonsterAiService? = null,
    private val skillService: SkillService? = null,
    private val lockpickService: LockpickService? = null,
    private val containerService: ContainerService? = null,
    private val shopService: ShopService? = null,
    private val trainerService: TrainerService? = null,
    private val socialCommandHandler: SocialCommandHandler? = null,
    private val sysopCommandService: SysopCommandService? = null,
    private val movementCooldownTracker: MovementCooldownTracker? = null,
    private val realmLogoutService: RealmLogoutService? = null,
    private val whoAndXpRateService: com.mudreimagined.features.social.who.WhoAndXpRateService? = null,
    private val partyService: PartyService? = null,
    private val sessionSubscriptionRegistry: SessionSubscriptionRegistry? = null,
) {
    private val drainingSessions = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    companion object {
        private const val STAT_COL1_WIDTH = 22
        private const val STAT_COL1_VALUE_START = 7
        private const val STAT_COL2_WIDTH = 25
        private const val STAT_COL2_VALUE_END = 21
        private const val STAT_RIGHT_COL_OFFSET = STAT_COL1_WIDTH + STAT_COL2_WIDTH
        private const val STAT_COL3_WIDTH = 18
        private const val STAT_COL1_STAT_VALUE_END = 15
        private const val STAT_COL2_STAT_VALUE_END = 13

        private val DIRECTION_ALIASES = mapOf(
            "n" to "N", "north" to "N",
            "ne" to "NE", "northeast" to "NE",
            "e" to "E", "east" to "E",
            "se" to "SE", "southeast" to "SE",
            "s" to "S", "south" to "S",
            "sw" to "SW", "southwest" to "SW",
            "w" to "W", "west" to "W",
            "nw" to "NW", "northwest" to "NW",
            "u" to "U", "up" to "U",
            "d" to "D", "down" to "D",
        )
    }

    /**
     * Returns `true` when [rawCommand] is a room-movement command (cardinal/diagonal/vertical alias or `go <dir>`).
     */
    fun isMovementCommand(rawCommand: String): Boolean {
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty()) return false
        val parts = trimmed.split(Regex("\\s+"))
        val verb = parts[0].lowercase()
        if (DIRECTION_ALIASES.containsKey(verb)) return true
        return verb == "go" && parts.size >= 2 && DIRECTION_ALIASES.containsKey(parts[1].lowercase())
    }

    suspend fun executeCommand(context: ClientEventContext, rawInput: String) {
        val sessionId = context.sessionId
        val player = characterService.getOrCreateCharacter(sessionId)
        val trimmed = rawInput.trim()
        commandQueueService.storeContext(sessionId, context)

        // Blank line redisplays current room (classic MajorMUD behavior)
        if (trimmed.isEmpty()) {
            roomFormatter.emitRoomLook(player, forceVerbose = true)
            return
        }

        // Immediate queue flush commands bypass the FIFO queue
        val lower = trimmed.lowercase()
        if (lower == "clearqueue" || lower == "cq") {
            val cleared = commandQueueService.clearQueue(sessionId)
            terminal.sendLineToSession(
                sessionId,
                if (cleared > 0) "Cleared $cleared queued command(s)." else "Your command queue is already empty.",
                MudColorRole.DEFAULT,
                "system",
            )
            return
        }

        // Enqueue single or semicolon-separated commands into the 15-command FIFO queue
        val isChatPrefix = trimmed.startsWith(".") || trimmed.startsWith("\"") ||
            trimmed.startsWith("/") || trimmed.startsWith("'")
        val isAliasDefinition = lower.startsWith("alias ")
        val enqueueResult = if (!isChatPrefix && !isAliasDefinition && trimmed.contains(CommandQueueService.COMMAND_DELIMITER)) {
            commandQueueService.splitAndEnqueue(sessionId, trimmed)
        } else {
            val accepted = commandQueueService.enqueue(sessionId, trimmed)
            CommandEnqueueResult(
                enqueuedCount = if (accepted) 1 else 0,
                droppedCount = if (accepted) 0 else 1,
                currentQueueSize = commandQueueService.size(sessionId),
            )
        }

        if (enqueueResult.droppedCount > 0) {
            terminal.sendLineToSession(
                sessionId,
                "Command queue full (max ${CommandQueueService.DEFAULT_MAX_QUEUE_SIZE}; ${enqueueResult.droppedCount} command(s) dropped).",
                MudColorRole.COMBAT_HIT,
                "system",
            )
        }

        val queueBeforeDrain = enqueueResult.currentQueueSize
        val wasWaitingOnMoveCooldown = movementCooldownTracker != null &&
            movementCooldownTracker.remainingCooldownMs(sessionId) > MovementCooldownTracker.NO_COOLDOWN_MS

        processPendingQueue(sessionId)

        // If the command stayed queued (waiting on cooldown/earlier queued move), give subtle confirmation
        val remaining = commandQueueService.size(sessionId)
        if (remaining > 0 && enqueueResult.enqueuedCount > 0 && (wasWaitingOnMoveCooldown || queueBeforeDrain > 1)) {
            terminal.sendLineToSession(
                sessionId,
                "Queued ($remaining/${CommandQueueService.DEFAULT_MAX_QUEUE_SIZE}): $trimmed",
                MudColorRole.DEFAULT,
                "system",
            )
        }
    }

    /**
     * Drains queued commands for [sessionId] in strict FIFO order, pausing whenever the head
     * command is a movement command still waiting on movement cooldown or the player is knocked down.
     */
    suspend fun processPendingQueue(sessionId: String) {
        if (!drainingSessions.add(sessionId)) return
        try {
            val context = commandQueueService.getContext(sessionId) ?: return
            val player = characterService.getOrCreateCharacter(sessionId)
            while (true) {
                val head = commandQueueService.peek(sessionId) ?: break
                val headIsMove = isMovementCommand(head)
                if (headIsMove && movementCooldownTracker != null) {
                    val remainingMs = movementCooldownTracker.remainingCooldownMs(sessionId)
                    if (remainingMs > MovementCooldownTracker.NO_COOLDOWN_MS) {
                        // Still on movement cooldown: keep head queued until ready
                        break
                    }
                }
                if (player.smashKnockdownTicks > 0 && headIsMove) {
                    break
                }

                val next = commandQueueService.dequeue(sessionId) ?: break
                executeSingleCommand(context, player, next, allowMacroQueue = true)
            }
        } finally {
            drainingSessions.remove(sessionId)
        }
    }

    /**
     * Processes pending command queues for all sessions that currently have queued commands.
     * Invoked periodically by [com.mudreimagined.features.world.tick.WorldTickEngine].
     */
    suspend fun processAllPendingQueues() {
        for (sessionId in commandQueueService.activeSessions()) {
            processPendingQueue(sessionId)
        }
    }

    private suspend fun executeSingleCommand(
        context: ClientEventContext,
        player: PlayerCharacter,
        rawCommand: String,
        allowMacroQueue: Boolean,
    ) {
        val sessionId = context.sessionId
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty()) return

        // Expand user-defined aliases / macros with cycle and depth protection
        val effectiveInput = when (val expanded = playerAliasService.expand(sessionId, trimmed)) {
            is AliasExpansionResult.CycleOrDepthExceeded -> {
                terminal.sendLineToSession(sessionId, expanded.reason, MudColorRole.COMBAT_HIT, "system")
                return
            }
            is AliasExpansionResult.Success -> {
                if (expanded.wasExpanded && allowMacroQueue && expanded.expandedCommand.contains(CommandQueueService.COMMAND_DELIMITER)) {
                    val enqueueResult = commandQueueService.splitAndEnqueue(sessionId, expanded.expandedCommand)
                    if (enqueueResult.droppedCount > 0) {
                        terminal.sendLineToSession(
                            sessionId,
                            "Macro command queue cap reached (${enqueueResult.droppedCount} command(s) dropped).",
                            MudColorRole.COMBAT_HIT,
                            "system",
                        )
                    }
                    for (queued in commandQueueService.drainAll(sessionId)) {
                        executeSingleCommand(context, player, queued, allowMacroQueue = false)
                    }
                    return
                }
                expanded.expandedCommand
            }
        }

        // MajorMUD chat prefix shortcuts (., ", /, >, ', -)
        when {
            effectiveInput.startsWith(".") -> {
                chatService.sendChat(sessionId, "say", "", effectiveInput.drop(1))
                return
            }
            effectiveInput.startsWith("\"") -> {
                chatService.sendChat(sessionId, "yell", "", effectiveInput.drop(1))
                return
            }
            effectiveInput.startsWith("/") || effectiveInput.startsWith(">") -> {
                val rest = effectiveInput.drop(1).trim()
                val spaceIdx = rest.indexOf(' ')
                if (spaceIdx > 0) {
                    chatService.sendChat(sessionId, "telepath", rest.substring(0, spaceIdx), rest.substring(spaceIdx + 1))
                } else {
                    terminal.sendLineToSession(sessionId, "Usage: /<player> <message> or ><player> <message>", MudColorRole.DEFAULT, "system")
                }
                return
            }
            effectiveInput.startsWith("'") || (effectiveInput.startsWith("-") && effectiveInput.length > 1) -> {
                chatService.sendChat(sessionId, "broadcast", "", effectiveInput.drop(1))
                return
            }
        }

        val parts = effectiveInput.split(Regex("\\s+"), limit = 2)
        val rawVerb = parts[0].lowercase()
        val args = parts.getOrElse(1) { "" }.trim()

        // Directional movement
        val dir = DIRECTION_ALIASES[rawVerb]
        if (dir != null) {
            handleMoveCommand(context, player, dir)
            return
        }

        // Room-scoped world triggers (e.g. 'pull lever', 'pray shrine', 'ring bell', 'go teleport')
        val roomBeforeTrigger = player.roomId
        if (questCommandHandler?.tryHandleWorldTrigger(player, effectiveInput) == true) {
            if (player.roomId != roomBeforeTrigger) {
                completeDirectRoomTransition(context, player, roomBeforeTrigger, player.roomId)
            }
            return
        }

        // Resolve canonical command via exact match, alias, or unambiguous prefix abbreviation
        val verb = when (val resolution = commandRegistry.resolve(rawVerb)) {
            is CommandResolution.Resolved -> resolution.canonicalCommand
            is CommandResolution.Ambiguous -> {
                terminal.sendLineToSession(
                    sessionId,
                    "Ambiguous command '$rawVerb'. Did you mean: ${resolution.candidates.joinToString(", ")}?",
                    MudColorRole.DEFAULT,
                    "system",
                )
                return
            }
            is CommandResolution.Unknown -> rawVerb
        }

        when (verb) {
            // =================================================================
            // Exploration & World Commands
            // =================================================================
            "l", "look", "ex", "exam", "examine" -> handleLook(player, args)
            "exits" -> handleExits(player)
            "sea", "search" -> {
                if (skillService != null) {
                    val searchRes = skillService.performSearch(player)
                    if (searchRes.revealedCaches.isNotEmpty() || searchRes.revealedHiddenItems.isNotEmpty() || searchRes.revealedHiddenCopper > 0L) {
                        publishRoomGroundUpdate(player.roomId, player.realmId)
                    }
                } else {
                    handleDiscoverExit(player, "search")
                }
            }
            "pick", "picklock", "unlock" -> {
                lockpickService?.attemptPickLock(player, args)
                    ?: terminal.sendLineToSession(sessionId, "There is nothing here you can pick.", MudColorRole.DEFAULT, "system")
            }
            "disarm" -> {
                lockpickService?.attemptDisarmTrap(player, args)
                    ?: terminal.sendLineToSession(sessionId, "There is no trap here to disarm.", MudColorRole.DEFAULT, "system")
            }
            "push", "press", "pull", "open" -> handleDiscoverExit(player, "button")
            "close" -> handleClose(player, args)
            "lock" -> handleLock(player, args)
            "go", "enter", "borrow", "row", "climb", "crawl" -> handleGoOrTextExit(context, player, verb, args)
            "follow" -> handleFollow(player, args)
            "drag" -> handleDrag(context, player, args)
            "home" -> handleHome(context, player)
            "room" -> handleRoomInfo(player)
            "version" -> handleVersion(player)
            "flee", "run" -> handleFlee(context, player)
            "track" -> {
                if (skillService != null) {
                    skillService.trackTargets(player, args)
                } else {
                    handleTrack(player, args)
                }
            }
            "map" -> handleAsciiMap(player)
            "brief" -> {
                player.briefMode = true
                terminal.sendLineToSession(sessionId, "Brief room descriptions enabled (type 'look' for full descriptions).", MudColorRole.STAT_VALUE, "system")
            }
            "verbose" -> {
                player.briefMode = false
                terminal.sendLineToSession(sessionId, "Verbose room descriptions enabled.", MudColorRole.STAT_VALUE, "system")
            }
            "aid" -> handleAid(player, args)

            // =================================================================
            // Combat Commands
            // =================================================================
            "a", "att", "attack", "k", "kill" -> combatService.engageTarget(player, args, PendingCombatAction.ATTACK)
            "bs", "backstab" -> combatService.engageTarget(player, args, PendingCombatAction.BACKSTAB)
            "aa", "bash" -> combatService.engageTarget(player, args, PendingCombatAction.BASH)
            "smash" -> combatService.engageTarget(player, args, PendingCombatAction.SMASH)
            "p", "punch" -> combatService.engageTarget(player, args, PendingCombatAction.PUNCH)
            "kick" -> combatService.engageTarget(player, args, PendingCombatAction.KICK)
            "jumpkick" -> combatService.engageTarget(player, args, PendingCombatAction.JUMPKICK)
            "guard" -> handleGuard(player)
            "rob" -> handleRob(player, args)
            "break", "stop" -> combatService.breakCombat(player)
            "con", "consider" -> handleConsider(player, args)

            // =================================================================
            // Magic / Spells
            // =================================================================
            "c", "cast", "invoke" -> {
                val spellParts = args.split(Regex("\\s+"), limit = 2)
                if (spellParts[0].isEmpty()) {
                    terminal.sendLineToSession(sessionId, "Cast what? Usage: cast <spell> [target]", MudColorRole.SPELL_FAIL, "spell")
                } else {
                    val outcome = spellService.castSpell(player, spellParts[0], spellParts.getOrNull(1))
                    for (killed in outcome.killedMonsters) {
                        combatService.awardMonsterKill(killed, player)
                    }
                }
            }
            "sp", "spells", "powers" -> handleSpellsList(player)
            "purge" -> handlePurge(player, args)

            // =================================================================
            // Items, Inventory, Lights, Shops & Banking
            // =================================================================
            "g", "get", "take" -> handleGet(player, args)
            "put" -> handlePut(player, args)
            "drop" -> handleDrop(player, args)
            "give" -> handleGive(player, args)
            "share" -> handleShareCoins(player, args)
            "eq", "equip", "wear", "wield", "arm", "ready" -> {
                val (itemQuery, preferredSlot) = parseEquipArgs(args)
                val res = characterService.equipItem(player, itemQuery, preferredSlot)
                res.onSuccess { item ->
                    terminal.sendLineToSession(sessionId, "You equip ${item.template.name}.", MudColorRole.COMBAT_GOOD, "loot")
                    characterService.publishState(player)
                }.onFailure { err ->
                    terminal.sendLineToSession(sessionId, err.message ?: "Cannot equip that.", MudColorRole.DEFAULT, "system")
                }
            }
            "rem", "remove", "unequip" -> {
                val res = characterService.unequipItem(player, args)
                res.onSuccess { item ->
                    terminal.sendLineToSession(sessionId, "You remove ${item.template.name}.", MudColorRole.DEFAULT, "loot")
                    characterService.publishState(player)
                }.onFailure { err ->
                    terminal.sendLineToSession(sessionId, err.message ?: "Cannot remove that.", MudColorRole.DEFAULT, "system")
                }
            }
            "use", "drink", "eat", "read" -> {
                val res = characterService.useItem(player, args)
                res.onSuccess { msg ->
                    terminal.sendLineToSession(sessionId, msg, MudColorRole.SPELL_BENEFICIAL, "system")
                    characterService.publishState(player)
                }.onFailure { err ->
                    terminal.sendLineToSession(sessionId, err.message ?: "Cannot use that.", MudColorRole.DEFAULT, "system")
                }
            }
            "light" -> handleLightToggle(player, args, turnOn = true)
            "extinguish", "unlight" -> handleLightToggle(player, args, turnOn = false)
            "appraise", "app" -> handleAppraise(player, args)
            "i", "inv", "inve", "inventory" -> handleInventory(player)
            "keys" -> handleKeys(player)
            "list" -> handleShopList(player)
            "buy" -> handleShopBuy(player, args)
            "sell" -> handleShopSell(player, args)
            "stock", "unstock", "markup" -> handleGangShopCommand(player, verb, args)
            "deposit", "dep" -> handleBankDeposit(player, args)
            "withdraw", "with" -> handleBankWithdraw(player, args)
            "balance", "bal", "bankbook" -> handleBankBalance(player)

            // =================================================================
            // Character Info, Stealth, Rest & Progression
            // =================================================================
            "st", "sta", "stat", "stats", "status" -> handleStat(player, args)
            "he", "health" -> handleHealth(player)
            "we", "wealth" -> handleWealth(player)
            "ab", "abilities", "skills" -> handleAbilities(player)
            "pr", "profile" -> handleProfile(player)
            "exp", "experience" -> handleExp(player, args)
            "r", "rest" -> {
                if (player.inCombat) {
                    terminal.sendLineToSession(sessionId, "You cannot rest while in combat!", MudColorRole.COMBAT_HIT, "system")
                } else {
                    player.isResting = !player.isResting
                    if (player.isResting) player.isMeditating = false
                    terminal.sendLineToSession(
                        sessionId,
                        if (player.isResting) "You sit down to rest and recover your strength." else "You stand up and stop resting.",
                        MudColorRole.DEFAULT,
                        "system",
                    )
                    characterService.publishState(player)
                }
            }
            "med", "meditate" -> {
                if (player.inCombat) {
                    terminal.sendLineToSession(sessionId, "You cannot meditate while in combat!", MudColorRole.COMBAT_HIT, "system")
                } else if (player.maxMana <= 0) {
                    terminal.sendLineToSession(sessionId, "You have no magical energy to meditate upon.", MudColorRole.DEFAULT, "system")
                } else {
                    player.isMeditating = !player.isMeditating
                    if (player.isMeditating) player.isResting = false
                    terminal.sendLineToSession(
                        sessionId,
                        if (player.isMeditating) "You close your eyes and enter deep meditation." else "You open your eyes and stop meditating.",
                        MudColorRole.SPELL_BENEFICIAL,
                        "system",
                    )
                    characterService.publishState(player)
                }
            }
            "sneak", "hide", "stash" -> {
                if ((verb == "hide" || verb == "stash") && args.isNotBlank()) {
                    handleHideItem(player, args)
                } else if (skillService != null) {
                    skillService.attemptStealth(player, isHide = verb == "hide" || verb == "stash")
                    characterService.publishState(player)
                } else {
                    handleSneakOrHide(player, if (verb == "stash") "hide" else verb)
                }
            }
            "set" -> handleSetPreference(player, args)
            "train" -> handleTrain(player, args)
            "alloc", "allocate" -> handleAllocateStat(player, args)
            "reroll" -> handleReroll(player, args)
            "races" -> {
                val list = characterCatalog.allRaces().joinToString(", ") { "${it.name} (${it.id})" }
                terminal.sendLineToSession(sessionId, "Races: $list", MudColorRole.STAT_VALUE, "system")
            }
            "classes" -> {
                val list = characterCatalog.allClasses().joinToString(", ") { "${it.name} (${it.id})" }
                terminal.sendLineToSession(sessionId, "Classes: $list", MudColorRole.STAT_VALUE, "system")
            }
            "suicide" -> {
                combatService.handlePlayerDeath(player)
            }
            "exit", "x", "quit", "logout" -> {
                if (realmLogoutService != null) {
                    realmLogoutService.requestLogout(player)
                } else {
                    terminal.sendLineToSession(sessionId, "Logout service is not available.", MudColorRole.COMBAT_HIT, "system")
                }
            }

            // =================================================================
            // Social, Chat & Realm Info
            // =================================================================
            "who", "scan" -> {
                if (socialCommandHandler != null) {
                    socialCommandHandler.handleWho(player, args)
                } else {
                    handleWho(sessionId)
                }
            }
            "xprate" -> socialCommandHandler?.handleXpRate(player)
            "party" -> socialCommandHandler?.handleParty(player, args)
            "join" -> socialCommandHandler?.handleParty(player, if (args.isBlank()) "join" else "join $args")
                ?: terminal.sendLineToSession(sessionId, "Party system is not available.", MudColorRole.DEFAULT, "system")
            "invite" -> socialCommandHandler?.handleParty(player, "invite $args")
                ?: terminal.sendLineToSession(sessionId, "Party system is not available.", MudColorRole.DEFAULT, "system")
            "uninvite" -> socialCommandHandler?.handleParty(player, "kick $args")
                ?: terminal.sendLineToSession(sessionId, "Party system is not available.", MudColorRole.DEFAULT, "system")
            "leave" -> socialCommandHandler?.handleParty(player, "leave")
                ?: terminal.sendLineToSession(sessionId, "Party system is not available.", MudColorRole.DEFAULT, "system")
            "frontrank" -> socialCommandHandler?.handleParty(player, "rank front")
                ?: terminal.sendLineToSession(sessionId, "Party system is not available.", MudColorRole.DEFAULT, "system")
            "midrank" -> socialCommandHandler?.handleParty(player, "rank mid")
                ?: terminal.sendLineToSession(sessionId, "Party system is not available.", MudColorRole.DEFAULT, "system")
            "backrank" -> socialCommandHandler?.handleParty(player, "rank back")
                ?: terminal.sendLineToSession(sessionId, "Party system is not available.", MudColorRole.DEFAULT, "system")
            "ptell", "psay" -> {
                if (socialCommandHandler != null) {
                    socialCommandHandler.handlePartyChat(player, args)
                } else {
                    chatService.sendChat(sessionId, "party", "", args)
                }
            }
            "gang" -> socialCommandHandler?.handleGang(player, args)
            "create" -> socialCommandHandler?.handleGang(player, "create $args")
                ?: terminal.sendLineToSession(sessionId, "Gang system is not available.", MudColorRole.DEFAULT, "system")
            "disband" -> socialCommandHandler?.handleGang(player, "disband")
                ?: terminal.sendLineToSession(sessionId, "Gang system is not available.", MudColorRole.DEFAULT, "system")
            "promote" -> socialCommandHandler?.handleGang(player, "promote $args")
                ?: terminal.sendLineToSession(sessionId, "Gang system is not available.", MudColorRole.DEFAULT, "system")
            "demote" -> socialCommandHandler?.handleGang(player, "demote $args")
                ?: terminal.sendLineToSession(sessionId, "Gang system is not available.", MudColorRole.DEFAULT, "system")
            "ignore", "forget" -> socialCommandHandler?.handleIgnore(player, args)
            "unignore" -> socialCommandHandler?.handleUnignore(player, args)
            "ignores" -> socialCommandHandler?.handleIgnoresList(player)
            "forgive" -> handleForgive(player, args)
            "toggle" -> socialCommandHandler?.handleToggle(player, args)
            "top", "topten", "hall", "halloffame" -> handleTopTen(sessionId, args)
            "say" -> chatService.sendChat(sessionId, "say", "", args)
            "yell" -> chatService.sendChat(sessionId, "yell", "", args)
            "gossip", "gos" -> chatService.sendChat(sessionId, "gossip", "", args)
            "auction", "auc" -> chatService.sendChat(sessionId, "auction", "", args)
            "broadcast", "br" -> chatService.sendChat(sessionId, "broadcast", "", args)
            "gangpath", "bg", "gb", "broadgang" -> chatService.sendChat(sessionId, "gangpath", "", args)
            "telepath", "tell", "whisper" -> {
                val tp = args.split(Regex("\\s+"), limit = 2)
                if (tp.size < 2) {
                    terminal.sendLineToSession(sessionId, "Usage: telepath <player> <message>", MudColorRole.DEFAULT, "system")
                } else {
                    chatService.sendChat(sessionId, "telepath", tp[0], tp[1])
                }
            }
            "greet" -> handleGreet(player, args)
            "ask" -> handleAsk(player, args)
            "action" -> handleAction(player, args)
            "quest", "quests" -> questCommandHandler?.handleQuestsCommand(player, args)
            "accept" -> questCommandHandler?.handleAccept(player, args)
            "complete" -> questCommandHandler?.handleComplete(player, args)
            "abandon" -> questCommandHandler?.handleAbandon(player, args)
            "rep", "reputation" -> questCommandHandler?.handleReputation(player)
            "alias" -> handleAlias(sessionId, args)
            "unalias" -> handleUnalias(sessionId, args)
            "aliases" -> handleAliasesList(sessionId)
            "queue" -> handleQueueCommand(sessionId, args)
            "sys", "sysop" -> {
                sysopCommandService?.execute(context, player, args)
                    ?: terminal.sendLineToSession(sessionId, "Sysop tools are not enabled on this server.", MudColorRole.COMBAT_HIT, "system")
            }
            "help", "?" -> handleHelp(player, args)

            else -> {
                // 1. Check social emotes (wave, bow, smile, laugh, cheer, etc.)
                if (MudDescriptionHelper.SOCIALS.containsKey(verb)) {
                    handleSocial(player, verb, args)
                    return
                }
                // 2. Fallback: direct spell short-name cast (classic MajorMUD convenience!)
                val directSpell = spellCatalog.findByNameOrShort(verb)
                if (directSpell != null && player.knownSpellIds.contains(directSpell.id)) {
                    val outcome = spellService.castSpell(player, verb, args.ifBlank { null })
                    for (killed in outcome.killedMonsters) {
                        combatService.awardMonsterKill(killed, player)
                    }
                    return
                }
                terminal.sendLineToSession(sessionId, "Unknown command '$verb'. Type 'help' for a list of commands.", MudColorRole.DEFAULT, "system")
            }
        }
    }

    // =========================================================================
    // Comprehensive MajorMUD LOOK (room, direction, mob, player, item, spell)
    // =========================================================================
    private suspend fun handleLook(player: PlayerCharacter, rawTarget: String) {
        val target = rawTarget.trim()
        if (target.isEmpty()) {
            roomFormatter.emitRoomLook(player, forceVerbose = true)
            return
        }

        val sessionId = player.sessionId
        val lower = target.lowercase()

        // 0. Look inside a carried/worn container: 'look in <bag>'
        if (lower.startsWith("in ") && containerService != null) {
            val containerQuery = target.substring(3).trim()
            val result = containerService.inspectContainer(player, containerQuery)
            result.onSuccess { info ->
                val itemsText = if (info.contents.isEmpty()) {
                    "empty"
                } else {
                    info.contents.joinToString(", ") { it.template.name }
                }
                terminal.sendLineToSession(
                    sessionId,
                    "${info.container.template.name} (${info.usedWeight}/${info.capacityWeight} wt): $itemsText",
                    MudColorRole.STAT_VALUE,
                    "loot",
                )
            }.onFailure { err ->
                terminal.sendLineToSession(sessionId, err.message ?: "Cannot look in '$containerQuery'.", MudColorRole.DEFAULT, "loot")
            }
            return
        }

        // 1. Look at self
        if (lower in listOf("me", "self", "myself", player.name.lowercase())) {
            handleLookPlayer(sessionId, player)
            return
        }

        // 2. Look in a direction (peek into adjacent room!)
        val dir = DIRECTION_ALIASES[lower]
        if (dir != null) {
            val room = worldRepository.getRoom(player.roomId)
            val exitRoomId = room?.exits?.get(dir)?.targetRoomId
                ?: roomSecretsService.findUnlockedExit(sessionId, player.roomId, dir)?.targetRoomId
            if (exitRoomId == null) {
                terminal.sendLineToSession(sessionId, "You see nothing special in that direction.", MudColorRole.DEFAULT, "room")
                return
            }
            val adjRoom = worldRepository.getRoom(exitRoomId)
            if (adjRoom == null) {
                terminal.sendLineToSession(sessionId, "The passage leading $dir fades into impenetrable mist.", MudColorRole.DEFAULT, "room")
                return
            }
            terminal.sendLineToSession(sessionId, "Looking $lower, you see ${adjRoom.name}:", MudColorRole.ROOM_NAME, "room")
            terminal.sendLineToSession(sessionId, RoomFormatter.buildDescription(adjRoom), MudColorRole.DEFAULT, "room")
            val adjMobs = monsterService.getMonstersInRoom(adjRoom.id)
            val adjPlayers = characterService.charactersInRoom(adjRoom.id, player.realmId).filter { !it.isSneaking }
            if (adjMobs.isNotEmpty() || adjPlayers.isNotEmpty()) {
                val names = adjPlayers.map { it.name } + adjMobs.map { it.name }
                terminal.sendLineToSession(sessionId, "You spot there: ${names.joinToString(", ")}.", MudColorRole.ALSO_HERE_LABEL, "room")
            }
            return
        }

        // 3. Look at a monster / NPC in the room
        val monster = monsterService.findMonsterInRoom(player.roomId, target)
        if (monster != null) {
            val lines = MudDescriptionHelper.describeMonster(monster)
            val titleRole = when {
                monster.alignment == 4 -> MudColorRole.MONSTER_GUARD
                monster.hostile -> MudColorRole.MONSTER_HOSTILE
                else -> MudColorRole.MONSTER_PEACEFUL
            }
            val condRole = if (monster.currentHp * 100 / monster.maxHp.coerceAtLeast(1) <= 25) MudColorRole.COMBAT_HIT else MudColorRole.STAT_VALUE
            terminal.sendLineToSession(sessionId, lines[0], titleRole, "room")
            terminal.sendLineToSession(sessionId, lines[1], MudColorRole.DEFAULT, "room")
            terminal.sendLineToSession(sessionId, lines[2], condRole, "room")
            return
        }

        // 4. Look at another player in the room
        val otherPlayer = characterService.charactersInRoom(player.roomId, player.realmId)
            .firstOrNull { it.name.startsWith(target, ignoreCase = true) && !it.isSneaking }
        if (otherPlayer != null) {
            handleLookPlayer(sessionId, otherPlayer)
            return
        }

        // 5. Look at an item (equipped, in inventory, or on the ground)
        val item = findCarriedOrGroundItem(player, target)
        if (item != null) {
            val t = item.template
            terminal.sendLineToSession(sessionId, "${t.name} [${t.itemType.displayName}]", MudColorRole.ROOM_NOTICE, "room")
            terminal.sendLineToSession(sessionId, t.description, MudColorRole.DEFAULT, "room")
            val details = mutableListOf("Weight: ${t.weight}", "Value: ${CurrencyHelper.breakdown(t.priceCopper).formatShort()}")
            if (t.maxDamage > 0) details += "Damage: ${t.minDamage}-${t.maxDamage} (Speed ${t.speed}, Style: ${t.weaponStyle.wireKey})"
            if (t.armorClassTenths > 0 || t.damageResistTenths > 0) details += "AC: ${t.armorClassTenths / 10}, DR: ${t.damageResistTenths / 10}"
            if (t.itemType == ItemType.LIGHT) details += "Fuel: ${item.remainingUses / 10} (${if (item.isLit) "Lit" else "Unlit"})"
            terminal.sendLineToSession(sessionId, details.joinToString("  •  "), MudColorRole.STAT_VALUE, "room")
            return
        }

        // 6. Look at a spell in spellbook
        val spell = spellCatalog.findByNameOrShort(target)
        if (spell != null && player.knownSpellIds.contains(spell.id)) {
            terminal.sendLineToSession(sessionId, "${spell.name} (${spell.shortName}) — ${spell.school.displayName} Spell", MudColorRole.SPELL_BENEFICIAL, "spell")
            terminal.sendLineToSession(sessionId, "Cost: ${spell.manaCost} ${spell.school.resourceLabel}  •  Target: ${spell.targetType.name}  •  Effect: ${spell.effectKind.name}", MudColorRole.STAT_VALUE, "spell")
            return
        }

        terminal.sendLineToSession(sessionId, "You don't see '$target' here.", MudColorRole.DEFAULT, "room")
    }

    private suspend fun handleLookPlayer(viewerSessionId: String, target: PlayerCharacter) {
        val look = PlayerLookFormatter.formatPlayerLook(target)
        terminal.sendLineToSession(viewerSessionId, look.headerLine, MudColorRole.ALSO_HERE_PLAYER, "room")
        terminal.sendLineToSession(viewerSessionId, look.descriptionParagraph, MudColorRole.DEFAULT, "room")
        terminal.sendLineToSession(viewerSessionId, "", MudColorRole.DEFAULT, "room")
        terminal.sendLineToSession(viewerSessionId, look.equippedHeader, MudColorRole.ROOM_NOTICE, "room")
        if (look.equipmentLines.isEmpty()) {
            terminal.sendLineToSession(viewerSessionId, "  Nothing", MudColorRole.DEFAULT, "room")
        } else {
            for (entry in look.equipmentLines) {
                terminal.sendToSession(
                    viewerSessionId,
                    listOf(
                        "  ${entry.itemName.padEnd(30)} " to MudColorRole.COMBAT_GOOD,
                        "(${entry.slotLabel})" to MudColorRole.STAT_VALUE,
                    ),
                    "room",
                )
            }
        }
    }

    private fun findCarriedOrGroundItem(player: PlayerCharacter, query: String): ItemInstance? {
        val q = query.lowercase()
        return player.equipped.values.firstOrNull { it.template.name.contains(q, ignoreCase = true) }
            ?: player.inventory.firstOrNull { it.template.name.contains(q, ignoreCase = true) }
            ?: groundRepository.get(player.roomId)?.let { g ->
                synchronized(g) { g.items.firstOrNull { it.template.name.contains(q, ignoreCase = true) } }
            }
    }

    // =========================================================================
    // Exploration Helpers
    // =========================================================================
    private suspend fun handleExits(player: PlayerCharacter) {
        val room = worldRepository.getRoom(player.roomId) ?: return
        terminal.sendLineToSession(player.sessionId, "=== Obvious Exits from ${room.name} ===", MudColorRole.ROOM_NAME, "room")
        for ((dir, ex) in room.exits) {
            val dest = worldRepository.getRoom(ex.targetRoomId)
            val destName = dest?.name ?: "Sealed Passage (${ex.targetRoomId})"
            val doorTag = if (ex.isDoor) " [Door]" else ""
            terminal.sendLineToSession(player.sessionId, "  ${dir.padEnd(4)} -> $destName [${ex.targetRoomId}]$doorTag", MudColorRole.EXITS, "room")
        }
        for (secret in roomSecretsService.getRevealedHiddenExits(player.sessionId, room.id)) {
            val dest = worldRepository.getRoom(secret.targetRoomId)
            terminal.sendLineToSession(
                player.sessionId,
                "  ${secret.direction.padEnd(4)} -> ${dest?.name ?: secret.targetRoomId} [${secret.targetRoomId}] [Secret]",
                MudColorRole.COMBAT_GOOD,
                "room",
            )
        }
    }

    private suspend fun handleFlee(context: ClientEventContext, player: PlayerCharacter) {
        val room = worldRepository.getRoom(player.roomId) ?: return
        val exits = room.exits.keys.toList()
        if (exits.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "There is nowhere to flee!", MudColorRole.COMBAT_HIT, "combat")
            return
        }
        val dir = exits.random()
        terminal.sendLineToSession(player.sessionId, "You attempt to flee $dir!", MudColorRole.COMBAT_TOGGLE, "combat")
        handleMoveCommand(context, player, dir)
    }

    private suspend fun handleTrack(player: PlayerCharacter, query: String) {
        val room = worldRepository.getRoom(player.roomId) ?: return
        val findings = mutableListOf<String>()
        for ((dir, ex) in room.exits) {
            val mobs = monsterService.getMonstersInRoom(ex.targetRoomId)
            val matched = if (query.isBlank()) mobs else mobs.filter { it.name.contains(query, ignoreCase = true) }
            if (matched.isNotEmpty()) {
                findings += "$dir: ${matched.joinToString(", ") { it.name }}"
            }
        }
        if (findings.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "You scan the ground, but find no fresh tracks nearby.", MudColorRole.DEFAULT, "room")
        } else {
            terminal.sendLineToSession(player.sessionId, "Fresh tracks lead:", MudColorRole.STAT_LABEL, "room")
            for (line in findings) {
                terminal.sendLineToSession(player.sessionId, "  $line", MudColorRole.EXITS, "room")
            }
        }
    }

    private suspend fun handleAsciiMap(player: PlayerCharacter) {
        val room = worldRepository.getRoom(player.roomId) ?: return
        val n = if (room.exits.containsKey("N")) "|" else " "
        val s = if (room.exits.containsKey("S")) "|" else " "
        val w = if (room.exits.containsKey("W")) "--" else "  "
        val e = if (room.exits.containsKey("E")) "--" else "  "
        val nw = if (room.exits.containsKey("NW")) "\\" else " "
        val ne = if (room.exits.containsKey("NE")) "/" else " "
        val sw = if (room.exits.containsKey("SW")) "/" else " "
        val se = if (room.exits.containsKey("SE")) "\\" else " "
        val ud = buildString {
            if (room.exits.containsKey("U")) append(" [UP]")
            if (room.exits.containsKey("D") || roomSecretsService.findUnlockedExit(player.sessionId, room.id, "D") != null) append(" [DOWN]")
        }
        terminal.sendLineToSession(player.sessionId, "  $nw $n $ne", MudColorRole.EXITS, "room")
        terminal.sendLineToSession(player.sessionId, "$w[X]$e  ${room.name} [${room.id}]$ud", MudColorRole.ROOM_NAME, "room")
        terminal.sendLineToSession(player.sessionId, "  $sw $s $se", MudColorRole.EXITS, "room")
    }

    private suspend fun handleAid(player: PlayerCharacter, targetQuery: String) {
        val target = if (targetQuery.isBlank()) {
            characterService.charactersInRoom(player.roomId, player.realmId).firstOrNull { it.isUnconscious }
        } else {
            characterService.charactersInRoom(player.roomId, player.realmId).firstOrNull { it.name.startsWith(targetQuery, ignoreCase = true) }
        }
        if (target == null) {
            terminal.sendLineToSession(player.sessionId, "There is no wounded adventurer here who needs aid.", MudColorRole.DEFAULT, "system")
            return
        }
        if (!target.isUnconscious) {
            terminal.sendLineToSession(player.sessionId, "${target.name} is conscious and does not need stabilization.", MudColorRole.DEFAULT, "system")
            return
        }
        target.isAided = true
        terminal.sendLineToSession(player.sessionId, "You bind ${target.name}'s wounds, stabilizing their bleeding!", MudColorRole.COMBAT_GOOD, "combat")
        terminal.sendLineToSession(target.sessionId, "${player.name} tends your wounds and stops your bleeding!", MudColorRole.COMBAT_GOOD, "combat")
    }

    private suspend fun handleConsider(player: PlayerCharacter, targetQuery: String) {
        val mob = monsterService.findMonsterInRoom(player.roomId, targetQuery)
        if (mob == null) {
            terminal.sendLineToSession(player.sessionId, "Consider whom?", MudColorRole.DEFAULT, "combat")
            return
        }
        val diff = mob.level - player.level
        val verdict = when {
            diff <= -3 -> "You could defeat ${mob.name} with ease."
            diff <= 0 -> "${mob.name} looks like a fair match."
            diff <= 2 -> "${mob.name} looks tougher than you — fight carefully!"
            diff <= 5 -> "${mob.name} is a dangerous foe!"
            else -> "Attacking ${mob.name} would be sheer suicide!"
        }
        val role = if (diff >= 3) MudColorRole.COMBAT_HIT else MudColorRole.STAT_VALUE
        terminal.sendLineToSession(player.sessionId, "$verdict (Lv ${mob.level}, ~${mob.maxHp} HP, AC ${mob.armorClass})", role, "combat")
    }

    // =========================================================================
    // Items, Lights, Shops & Banking
    // =========================================================================
    private suspend fun handleLightToggle(player: PlayerCharacter, query: String, turnOn: Boolean) {
        val light = player.equipped.values.firstOrNull {
            it.template.itemType == ItemType.LIGHT && (query.isBlank() || it.template.name.contains(query, ignoreCase = true))
        } ?: player.inventory.firstOrNull {
            it.template.itemType == ItemType.LIGHT && (query.isBlank() || it.template.name.contains(query, ignoreCase = true))
        }
        if (light == null) {
            terminal.sendLineToSession(player.sessionId, "You aren't carrying a light source.", MudColorRole.DEFAULT, "system")
            return
        }
        if (turnOn && light.isLit) {
            terminal.sendLineToSession(player.sessionId, "You're already using that item.", MudColorRole.DEFAULT, "system")
            return
        }
        if (!turnOn && !light.isLit) {
            terminal.sendLineToSession(player.sessionId, "Your ${light.template.name} isn't lit.", MudColorRole.DEFAULT, "system")
            return
        }
        light.isLit = turnOn
        val duration = formatDurationEstimate(light.remainingUses)
        val msg = if (turnOn) {
            "You light your ${light.template.name} ($duration remaining)."
        } else {
            "You extinguish your ${light.template.name}."
        }
        terminal.sendLineToSession(player.sessionId, msg, MudColorRole.STAT_VALUE, "system")
        characterService.persistPlayerState(player)
        characterService.publishState(player)
    }

    private suspend fun handleAppraise(player: PlayerCharacter, query: String) {
        val item = findCarriedOrGroundItem(player, query)
        if (item == null) {
            terminal.sendLineToSession(player.sessionId, "Appraise what?", MudColorRole.DEFAULT, "system")
            return
        }
        val t = item.template
        val valText = CurrencyHelper.breakdown(t.priceCopper).formatText()
        terminal.sendLineToSession(player.sessionId, "${t.name} is worth roughly $valText (Weight: ${t.weight}).", MudColorRole.STAT_VALUE, "loot")
    }

    private suspend fun handleGive(player: PlayerCharacter, args: String) {
        val tokens = args.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.size < 2) {
            terminal.sendLineToSession(player.sessionId, "Usage: give <item|coins> [to] <player>", MudColorRole.DEFAULT, "loot")
            return
        }
        val targetName = tokens.last()
        val beforeTarget = tokens.dropLast(1)
        val itemTokens = if (beforeTarget.size >= 2 && beforeTarget.last().equals("to", ignoreCase = true)) {
            beforeTarget.dropLast(1)
        } else {
            beforeTarget
        }
        val rawItemPart = itemTokens.joinToString(" ").trim()
        if (rawItemPart.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "Usage: give <item|coins> [to] <player>", MudColorRole.DEFAULT, "loot")
            return
        }
        val recipient = characterService.charactersInRoom(player.roomId, player.realmId)
            .firstOrNull { it.sessionId != player.sessionId && it.name.startsWith(targetName, ignoreCase = true) }
        if (recipient == null) {
            terminal.sendLineToSession(player.sessionId, "You don't see '$targetName' here.", MudColorRole.DEFAULT, "loot")
            return
        }

        val coinQuery = CurrencyHelper.parseCoinCommand(rawItemPart, allowPlainNumber = false)
        if (coinQuery != null && !shouldFallbackCoinTierToInventoryItem(player, coinQuery, rawItemPart)) {
            val giveCopper = resolveHeldCoinAmount(player.totalCopper, coinQuery)
            if (giveCopper <= 0L || player.totalCopper < giveCopper) {
                val label = when (coinQuery) {
                    is CurrencyHelper.CoinCommandQuery.AllCoins -> "any coins"
                    is CurrencyHelper.CoinCommandQuery.AllOfTier -> "any ${coinQuery.tier.pluralName}"
                    is CurrencyHelper.CoinCommandQuery.ExactAmount -> CurrencyHelper.breakdown(coinQuery.totalCopper).formatText()
                }
                terminal.sendLineToSession(player.sessionId, "You don't have $label to give.", MudColorRole.COMBAT_HIT, "loot")
                return
            }
            player.totalCopper -= giveCopper
            recipient.totalCopper += giveCopper
            val formatted = CurrencyHelper.breakdown(giveCopper).formatText()
            terminal.sendLineToSession(player.sessionId, "You give $formatted to ${recipient.name}.", MudColorRole.ROOM_NOTICE, "loot")
            terminal.sendLineToSession(recipient.sessionId, "${player.name} gives you $formatted.", MudColorRole.ROOM_NOTICE, "loot")
            characterService.persistPlayerState(player)
            characterService.persistPlayerState(recipient)
            characterService.publishState(player)
            characterService.publishState(recipient)
            return
        }

        val (requestedCount, itemQuery) = parseCountAndQuery(rawItemPart)
        val given = mutableListOf<ItemInstance>()
        repeat(requestedCount) {
            val idx = player.inventory.indexOfFirst { it.template.name.equals(itemQuery, ignoreCase = true) }
                .takeIf { it >= 0 }
                ?: player.inventory.indexOfFirst { it.template.name.contains(itemQuery, ignoreCase = true) }
            if (idx < 0) return@repeat
            val item = player.inventory.removeAt(idx)
            recipient.inventory.add(item)
            given.add(item)
        }
        if (given.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "You aren't carrying '$itemQuery' in your pack.", MudColorRole.DEFAULT, "loot")
            return
        }
        val summary = if (given.size == 1) given.first().template.name else "${given.size} ${given.first().template.name}"
        terminal.sendLineToSession(player.sessionId, "You give $summary to ${recipient.name}.", MudColorRole.ROOM_NOTICE, "loot")
        terminal.sendLineToSession(recipient.sessionId, "${player.name} gives you $summary.", MudColorRole.ROOM_NOTICE, "loot")
        characterService.persistPlayerState(player)
        characterService.persistPlayerState(recipient)
        characterService.publishState(player)
        characterService.publishState(recipient)
    }

    private suspend fun handleKeys(player: PlayerCharacter) {
        val keys = player.inventory.filter { it.template.itemType == ItemType.KEY }
        if (keys.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "You have no keys on your keyring.", MudColorRole.DEFAULT, "system")
        } else {
            terminal.sendLineToSession(player.sessionId, "Keyring: ${keys.joinToString(", ") { it.template.name }}", MudColorRole.STAT_VALUE, "system")
        }
    }

    private suspend fun handleShopList(player: PlayerCharacter) {
        val room = worldRepository.getRoom(player.roomId) ?: return
        if (room.shopId <= 0) {
            terminal.sendLineToSession(player.sessionId, "There is no shopkeeper here. Look for rooms with a gold coin icon on the map!", MudColorRole.DEFAULT, "system")
            return
        }
        terminal.sendLineToSession(player.sessionId, "=== Merchant Stock (Shop #${room.shopId}) ===", MudColorRole.ROOM_NAME, "system")
        for (item in itemCatalog.allItems().take(16)) {
            val price = CurrencyHelper.breakdown(item.priceCopper).formatShort()
            terminal.sendLineToSession(
                player.sessionId,
                "  ${item.name.padEnd(24)} ${price.padEnd(10)} [${item.itemType.displayName}]",
                MudColorRole.STAT_VALUE,
                "system",
            )
        }
        terminal.sendLineToSession(player.sessionId, "Services: 'buy healing' (restore HP)  |  'buy cure poison' (25 silver)", MudColorRole.STAT_LABEL, "system")
    }

    private suspend fun handleShopBuy(player: PlayerCharacter, query: String) {
        val room = worldRepository.getRoom(player.roomId) ?: return
        if (room.shopId <= 0) {
            terminal.sendLineToSession(player.sessionId, "There is no merchant here to buy from.", MudColorRole.DEFAULT, "system")
            return
        }
        val q = query.trim().lowercase()
        if (q == "healing" || q == "heal") {
            val missing = (player.maxHp - player.currentHp).coerceAtLeast(0)
            if (missing == 0) {
                terminal.sendLineToSession(player.sessionId, "You are already at full health!", MudColorRole.STAT_VALUE, "system")
                return
            }
            val cost = missing * 2L
            if (player.totalCopper < cost) {
                terminal.sendLineToSession(player.sessionId, "Healing costs ${CurrencyHelper.breakdown(cost).formatText()}, which you cannot afford.", MudColorRole.COMBAT_HIT, "system")
                return
            }
            player.totalCopper -= cost
            player.currentHp = player.maxHp
            terminal.sendLineToSession(player.sessionId, "The healer tends your wounds for ${CurrencyHelper.breakdown(cost).formatText()}.", MudColorRole.SPELL_BENEFICIAL, "system")
            characterService.publishState(player)
            return
        }
        if (q == "cure poison" || q == "cure") {
            val cost = if (player.poisonLevel > 0) 250L else 150L
            if (player.totalCopper < cost) {
                terminal.sendLineToSession(player.sessionId, "You cannot afford the healer's fee (${CurrencyHelper.breakdown(cost).formatText()}).", MudColorRole.COMBAT_HIT, "system")
                return
            }
            player.totalCopper -= cost
            player.poisonLevel = 0
            terminal.sendLineToSession(player.sessionId, "The healer administers a cleansing draught for ${CurrencyHelper.breakdown(cost).formatText()}.", MudColorRole.SPELL_BENEFICIAL, "system")
            characterService.publishState(player)
            return
        }

        val tmpl = itemCatalog.findByName(q)
        if (tmpl == null) {
            terminal.sendLineToSession(player.sessionId, "The merchant doesn't carry '$query'. Type 'list' to see stock.", MudColorRole.DEFAULT, "system")
            return
        }
        if (player.totalCopper < tmpl.priceCopper) {
            terminal.sendLineToSession(player.sessionId, "${tmpl.name} costs ${CurrencyHelper.breakdown(tmpl.priceCopper).formatText()}, which you cannot afford.", MudColorRole.COMBAT_HIT, "system")
            return
        }
        val inst = itemCatalog.createInstance(tmpl.id) ?: return
        player.totalCopper -= tmpl.priceCopper
        player.inventory.add(inst)
        terminal.sendLineToSession(player.sessionId, "You purchase ${tmpl.name} for ${CurrencyHelper.breakdown(tmpl.priceCopper).formatText()}.", MudColorRole.COMBAT_GOOD, "loot")
        characterService.publishState(player)
    }

    private suspend fun handleShopSell(player: PlayerCharacter, query: String) {
        val room = worldRepository.getRoom(player.roomId) ?: return
        if (room.shopId <= 0) {
            terminal.sendLineToSession(player.sessionId, "There is no merchant here to sell to.", MudColorRole.DEFAULT, "system")
            return
        }
        // Support 'sell junk' / 'sell all junk' QoL command (F-015.3)
        if (query.trim().lowercase() in listOf("junk", "all junk") && shopService != null) {
            val res = shopService.sellAllJunk(player, room.shopId)
            res.onSuccess { summary ->
                val earnedText = CurrencyHelper.breakdown(summary.totalEarnedCopper).formatText()
                terminal.sendLineToSession(
                    player.sessionId,
                    "Sold ${summary.soldItems.size} junk item(s) at ${summary.shopName} for $earnedText.",
                    MudColorRole.COMBAT_GOOD,
                    "loot",
                )
                characterService.publishState(player)
            }.onFailure { err ->
                terminal.sendLineToSession(player.sessionId, err.message ?: "No junk items to sell.", MudColorRole.DEFAULT, "loot")
            }
            return
        }

        val idx = player.inventory.indexOfFirst { it.template.name.contains(query, ignoreCase = true) }
        if (idx < 0) {
            terminal.sendLineToSession(player.sessionId, "You aren't carrying '$query' to sell (unequip worn gear first).", MudColorRole.DEFAULT, "loot")
            return
        }
        val item = player.inventory.removeAt(idx)
        val payout = (item.template.priceCopper / 2L).coerceAtLeast(1L)
        player.totalCopper += payout
        terminal.sendLineToSession(player.sessionId, "You sell ${item.template.name} for ${CurrencyHelper.breakdown(payout).formatText()}.", MudColorRole.COMBAT_GOOD, "loot")
        characterService.publishState(player)
    }

    private suspend fun handleBankDeposit(player: PlayerCharacter, args: String) {
        val trimmed = args.trim()
        val amount = if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) {
            player.totalCopper
        } else {
            val coinQuery = CurrencyHelper.parseCoinCommand(trimmed, allowPlainNumber = true)
            if (coinQuery == null) {
                terminal.sendLineToSession(
                    player.sessionId,
                    "Usage: deposit <amount [copper|silver|gold|platinum|runic|iridium] | all> (on hand: ${CurrencyHelper.breakdown(player.totalCopper).formatText()})",
                    MudColorRole.DEFAULT,
                    "system",
                )
                return
            }
            resolveHeldCoinAmount(player.totalCopper, coinQuery)
        }
        if (amount <= 0L || amount > player.totalCopper) {
            terminal.sendLineToSession(
                player.sessionId,
                "You don't have enough coins to deposit (on hand: ${CurrencyHelper.breakdown(player.totalCopper).formatText()}).",
                MudColorRole.DEFAULT,
                "system",
            )
            return
        }
        player.totalCopper -= amount
        player.bankCopper += amount
        terminal.sendLineToSession(player.sessionId, "Deposited ${CurrencyHelper.breakdown(amount).formatText()}. Bank balance: ${CurrencyHelper.breakdown(player.bankCopper).formatText()}.", MudColorRole.STAT_VALUE, "system")
        characterService.persistPlayerState(player)
        characterService.publishState(player)
    }

    private suspend fun handleBankWithdraw(player: PlayerCharacter, args: String) {
        val trimmed = args.trim()
        val amount = if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) {
            player.bankCopper
        } else {
            val coinQuery = CurrencyHelper.parseCoinCommand(trimmed, allowPlainNumber = true)
            if (coinQuery == null) {
                terminal.sendLineToSession(
                    player.sessionId,
                    "Usage: withdraw <amount [copper|silver|gold|platinum|runic|iridium] | all> (bank balance: ${CurrencyHelper.breakdown(player.bankCopper).formatText()})",
                    MudColorRole.DEFAULT,
                    "system",
                )
                return
            }
            resolveHeldCoinAmount(player.bankCopper, coinQuery)
        }
        if (amount <= 0L || amount > player.bankCopper) {
            terminal.sendLineToSession(
                player.sessionId,
                "You don't have enough coins in the bank (bank balance: ${CurrencyHelper.breakdown(player.bankCopper).formatText()}).",
                MudColorRole.DEFAULT,
                "system",
            )
            return
        }
        player.bankCopper -= amount
        player.totalCopper += amount
        terminal.sendLineToSession(player.sessionId, "Withdrew ${CurrencyHelper.breakdown(amount).formatText()}. Bank balance: ${CurrencyHelper.breakdown(player.bankCopper).formatText()}.", MudColorRole.STAT_VALUE, "system")
        characterService.persistPlayerState(player)
        characterService.publishState(player)
    }

    private suspend fun handleBankBalance(player: PlayerCharacter) {
        terminal.sendLineToSession(
            player.sessionId,
            "Bank Vault: ${CurrencyHelper.breakdown(player.bankCopper).formatText()}  |  On Hand: ${CurrencyHelper.breakdown(player.totalCopper).formatText()}",
            MudColorRole.STAT_VALUE,
            "system",
        )
    }

    // =========================================================================
    // Character Info & Stat Allocation
    // =========================================================================
    private suspend fun handleHealth(player: PlayerCharacter) {
        val hpPct = if (player.maxHp > 0) (player.currentHp * 100) / player.maxHp else 0
        val role = when {
            hpPct > 50 -> MudColorRole.HP_HEALTHY
            hpPct > 25 -> MudColorRole.HP_WARNING
            else -> MudColorRole.HP_CRITICAL
        }
        val resLabel = player.charClass.magerySchool.resourceLabel.ifEmpty { "MA" }
        val poisonNote = if (player.poisonLevel > 0) " [POISONED Lv ${player.poisonLevel}]" else ""
        terminal.sendLineToSession(
            player.sessionId,
            "HP: ${player.currentHp}/${player.maxHp} ($hpPct%)  •  $resLabel: ${player.currentMana}/${player.maxMana}$poisonNote",
            role,
            "system",
        )
    }

    private suspend fun handleWealth(player: PlayerCharacter) {
        val coins = CurrencyHelper.breakdown(player.totalCopper)
        terminal.sendLineToSession(
            player.sessionId,
            "On Hand: ${coins.formatText()} (Coin weight: ${coins.weight})  •  Bank: ${CurrencyHelper.breakdown(player.bankCopper).formatShort()}",
            MudColorRole.STAT_VALUE,
            "system",
        )
    }

    private suspend fun handleAbilities(player: PlayerCharacter) {
        val stats = player.effectiveStats()
        val encum = CharacterFormulas.calculateCurrentEncumbrance(player)
        val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
        val pct = CharacterFormulas.calculateEncumbrancePercent(encum, maxEncum)
        val weapon = player.equippedWeapon()?.template
        val (rawEu, effEu) = CharacterFormulas.calculateWeaponEnergyUse(player, stats, weapon?.speed ?: 1200, weapon?.strReq ?: 0, pct, false, false)
        val swingsPerRound = min(CombatService.MAX_SWINGS_PER_ROUND, player.maxStamina / effEu).coerceAtLeast(1)
        val crit = CharacterFormulas.calculateCritChance(player.level, stats, rawEu, stats.strength >= (weapon?.strReq ?: 0), pct)

        terminal.sendLineToSession(player.sessionId, "=== Abilities & Combat Preview ===", MudColorRole.ROOM_NAME, "system")
        terminal.sendLineToSession(
            player.sessionId,
            "Perception: ${CharacterFormulas.calculatePerception(stats)}  •  Magic Resist: ${CharacterFormulas.calculateMagicResist(player, stats)}  •  Stealth: ${CharacterFormulas.calculateStealth(player, stats)}",
            MudColorRole.STAT_VALUE,
            "system",
        )
        terminal.sendLineToSession(
            player.sessionId,
            "Crit Chance: $crit%  •  Swings/Round: $swingsPerRound (EU: $effEu)  •  Night Vision: ${player.race.nightVision}  •  Natural AC: ${player.race.naturalAc}",
            MudColorRole.STAT_LABEL,
            "system",
        )
    }

    private suspend fun handleProfile(player: PlayerCharacter) {
        val align = CharacterFormulas.getAlignmentTier(player.evilPoints).displayName
        terminal.sendLineToSession(player.sessionId, "=== Character Profile: ${player.name} ===", MudColorRole.ROOM_NAME, "system")
        terminal.sendLineToSession(
            player.sessionId,
            "${player.race.name} ${player.charClass.name} (${player.title()})  •  Level ${player.level}  •  Alignment: $align (EP: ${player.evilPoints})",
            MudColorRole.STAT_VALUE,
            "system",
        )
        terminal.sendLineToSession(
            player.sessionId,
            "Lives: ${player.lives}/9  •  Unspent CP: ${player.characterPoints}  •  Kills: ${player.kills}  •  Total XP: ${player.experience}",
            MudColorRole.STAT_LABEL,
            "system",
        )
    }

    private suspend fun handleHideItem(player: PlayerCharacter, rawTarget: String) {
        val target = rawTarget.trim()
        if (target.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "Hide what?", MudColorRole.DEFAULT, "system")
            return
        }

        // Coinage hide/stash: "hide 5 gold", "stash 10 silver", "hide coins", "stash gold"
        val coinQuery = CurrencyHelper.parseCoinCommand(target, allowPlainNumber = false)
        if (coinQuery != null && !shouldFallbackCoinTierToInventoryItem(player, coinQuery, target)) {
            val hideCopper = resolveHeldCoinAmount(player.totalCopper, coinQuery)
            if (hideCopper <= 0L || player.totalCopper < hideCopper) {
                val label = when (coinQuery) {
                    is CurrencyHelper.CoinCommandQuery.AllCoins -> "any coins"
                    is CurrencyHelper.CoinCommandQuery.AllOfTier -> "any ${coinQuery.tier.pluralName}"
                    is CurrencyHelper.CoinCommandQuery.ExactAmount -> CurrencyHelper.breakdown(coinQuery.totalCopper).formatText()
                }
                terminal.sendLineToSession(player.sessionId, "You don't have $label to hide.", MudColorRole.COMBAT_HIT, "system")
                return
            }
            player.totalCopper -= hideCopper
            groundRepository.addHiddenCopper(player.roomId, hideCopper)
            characterService.persistPlayerState(player)
            characterService.publishState(player)
            terminal.sendLineToSession(
                player.sessionId,
                "You hide ${CurrencyHelper.breakdown(hideCopper).formatText()} carefully in the room.",
                MudColorRole.DEFAULT,
                "system",
            )
            return
        }

        if (target.equals("all", ignoreCase = true)) {
            val hidNames = mutableListOf<String>()
            val blockedNames = mutableListOf<String>()
            val iterator = player.inventory.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (item.template.isNotDroppable || item.template.isLoyal) {
                    blockedNames += item.template.name
                    continue
                }
                iterator.remove()
                groundRepository.addHiddenItem(player.roomId, item)
                hidNames += item.template.name
            }
            if (hidNames.isEmpty()) {
                val msg = if (blockedNames.isNotEmpty()) {
                    "You cannot hide ${blockedNames.joinToString(", ")}."
                } else {
                    "You aren't carrying anything you can hide."
                }
                terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
                return
            }
            characterService.persistPlayerState(player)
            characterService.publishState(player)
            terminal.sendLineToSession(
                player.sessionId,
                "You hide ${hidNames.joinToString(", ")} carefully in the room.",
                MudColorRole.DEFAULT,
                "system",
            )
            return
        }

        // Optional bulk count: "hide 3 torch" / "stash 2 sword"
        val tokens = target.split(Regex("\\s+"), limit = 2)
        val parsedQty = tokens.getOrNull(0)?.toIntOrNull()
        val (quantity, itemQuery) = if (parsedQty != null && parsedQty > 0 && tokens.size == 2 && tokens[1].isNotBlank()) {
            parsedQty to tokens[1].trim()
        } else {
            1 to target
        }

        var hiddenCount = 0
        var lastItemName = ""
        repeat(quantity) {
            val match = player.inventory.firstOrNull { it.template.name.equals(itemQuery, ignoreCase = true) }
                ?: player.inventory.firstOrNull { it.template.name.startsWith(itemQuery, ignoreCase = true) }
                ?: player.inventory.firstOrNull { it.template.name.contains(itemQuery, ignoreCase = true) }
                ?: return@repeat

            if (match.template.isNotDroppable || match.template.isLoyal) {
                if (hiddenCount == 0) {
                    terminal.sendLineToSession(
                        player.sessionId,
                        "You cannot hide ${match.template.name}.",
                        MudColorRole.COMBAT_HIT,
                        "system",
                    )
                    return
                }
                return@repeat
            }

            player.inventory.remove(match)
            groundRepository.addHiddenItem(player.roomId, match)
            hiddenCount++
            lastItemName = match.template.name
        }

        if (hiddenCount == 0) {
            terminal.sendLineToSession(player.sessionId, "You aren't carrying '$itemQuery'.", MudColorRole.DEFAULT, "system")
            return
        }

        characterService.persistPlayerState(player)
        characterService.publishState(player)
        val msg = if (hiddenCount > 1) {
            "You hide $hiddenCount x $lastItemName carefully in the room."
        } else {
            "You hide $lastItemName carefully in the room."
        }
        terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
    }

    private suspend fun handleSneakOrHide(player: PlayerCharacter, verb: String) {
        val stats = player.effectiveStats()
        if (CharacterFormulas.calculateStealth(player, stats) <= 0) {
            terminal.sendLineToSession(player.sessionId, "You don't possess the stealth training to $verb.", MudColorRole.DEFAULT, "system")
            return
        }
        if (verb == "hide" && monsterService.getMonstersInRoom(player.roomId).any { it.hostile } && !player.isSneaking) {
            terminal.sendLineToSession(player.sessionId, "You cannot hide while hostile eyes are watching you!", MudColorRole.COMBAT_HIT, "system")
            return
        }
        player.isSneaking = !player.isSneaking
        terminal.sendLineToSession(
            player.sessionId,
            if (player.isSneaking) "You slip quietly into the shadows." else "You step back into plain sight.",
            MudColorRole.DEFAULT,
            "system",
        )
        characterService.publishState(player)
    }

    private suspend fun handleTrain(player: PlayerCharacter, args: String) {
        if (args.equals("stats", ignoreCase = true)) {
            terminal.sendLineToSession(
                player.sessionId,
                "You have ${player.characterPoints} CP available. Use 'alloc <str|int|wil|agi|hlt|chm> <amount>' to raise a stat.",
                MudColorRole.STAT_VALUE,
                "system",
            )
            return
        }
        if (trainerService != null) {
            val res = trainerService.trainLevelUp(player, enforceLocation = true, chargeCost = false)
            res.onSuccess { outcome ->
                characterService.persistPlayerState(player)
                val manaNote = if (outcome.manaGained > 0) ", +${outcome.manaGained} Max Mana" else ""
                val titleNote = if (outcome.titleChanged) " You are now known as ${outcome.newTitle}!" else ""
                val spellNote = if (outcome.newlyLearnedSpells.isNotEmpty()) {
                    " Learned spells: ${outcome.newlyLearnedSpells.joinToString(", ")}."
                } else {
                    ""
                }
                val msg = "You advance to level ${outcome.newLevel}! (+${outcome.hpGained} Max HP$manaNote, +${outcome.cpGained} CP)$titleNote$spellNote"
                terminal.sendLineToSession(player.sessionId, msg, MudColorRole.COMBAT_GOOD, "system")
                characterService.publishState(player)
            }.onFailure { err ->
                terminal.sendLineToSession(player.sessionId, err.message ?: "Cannot train right now.", MudColorRole.DEFAULT, "system")
            }
            return
        }
        val res = characterService.trainLevelUp(player)
        res.onSuccess { msg ->
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.COMBAT_GOOD, "system")
            characterService.publishState(player)
        }.onFailure { err ->
            terminal.sendLineToSession(player.sessionId, err.message ?: "Cannot train right now.", MudColorRole.DEFAULT, "system")
        }
    }

    private suspend fun handleAllocateStat(player: PlayerCharacter, args: String) {
        val tokens = args.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.size < 2) {
            terminal.sendLineToSession(player.sessionId, "Usage: alloc <str|int|wil|agi|hlt|chm> <amount>  (CP available: ${player.characterPoints})", MudColorRole.DEFAULT, "system")
            return
        }
        val statKey = tokens[0].lowercase()
        val amount = tokens[1].toIntOrNull() ?: 0
        if (amount <= 0 || amount > player.characterPoints) {
            terminal.sendLineToSession(player.sessionId, "Invalid amount (you have ${player.characterPoints} CP available).", MudColorRole.COMBAT_HIT, "system")
            return
        }
        val cur = player.baseStats
        val max = player.race.maxStats
        val updated: PrimaryStats = when (statKey) {
            "str", "strength" -> cur.copy(strength = (cur.strength + amount).coerceAtMost(max.strength))
            "int", "intellect" -> cur.copy(intellect = (cur.intellect + amount).coerceAtMost(max.intellect))
            "wil", "wis", "willpower" -> cur.copy(willpower = (cur.willpower + amount).coerceAtMost(max.willpower))
            "agi", "agility" -> cur.copy(agility = (cur.agility + amount).coerceAtMost(max.agility))
            "hlt", "hea", "health" -> cur.copy(health = (cur.health + amount).coerceAtMost(max.health))
            "chm", "charm" -> cur.copy(charm = (cur.charm + amount).coerceAtMost(max.charm))
            else -> {
                terminal.sendLineToSession(player.sessionId, "Unknown stat '$statKey'. Use str, int, wil, agi, hlt, or chm.", MudColorRole.COMBAT_HIT, "system")
                return
            }
        }
        val spent = (updated.strength - cur.strength) + (updated.intellect - cur.intellect) +
            (updated.willpower - cur.willpower) + (updated.agility - cur.agility) +
            (updated.health - cur.health) + (updated.charm - cur.charm)
        if (spent <= 0) {
            terminal.sendLineToSession(player.sessionId, "That stat is already at your racial maximum!", MudColorRole.DEFAULT, "system")
            return
        }
        player.baseStats = updated
        player.characterPoints -= spent
        terminal.sendLineToSession(player.sessionId, "Allocated +$spent to ${statKey.uppercase()}. (${player.characterPoints} CP remaining)", MudColorRole.COMBAT_GOOD, "system")
        characterService.publishState(player)
    }

    // =========================================================================
    // Social Emotes, Who, TopTen & Help
    // =========================================================================
    private suspend fun handleSocial(player: PlayerCharacter, verb: String, targetQuery: String) {
        val tmpl = MudDescriptionHelper.SOCIALS[verb] ?: return
        val targetName = if (targetQuery.isNotBlank()) {
            characterService.charactersInRoom(player.roomId, player.realmId).firstOrNull { it.name.startsWith(targetQuery, ignoreCase = true) }?.name
                ?: monsterService.findMonsterInRoom(player.roomId, targetQuery)?.name
                ?: targetQuery
        } else {
            ""
        }

        val selfLine = if (targetName.isEmpty()) tmpl.selfNoTarget else tmpl.selfTarget.replace("{target}", targetName)
        val roomLine = (if (targetName.isEmpty()) tmpl.roomNoTarget else tmpl.roomTarget.replace("{target}", targetName))
            .replace("{actor}", player.name)

        terminal.sendLineToSession(player.sessionId, selfLine, MudColorRole.EXITS, "system")
        for (other in characterService.charactersInRoom(player.roomId, player.realmId)) {
            if (other.sessionId != player.sessionId) {
                terminal.sendLineToSession(other.sessionId, roomLine, MudColorRole.EXITS, "system")
            }
        }
    }

    private suspend fun handleWho(sessionId: String) {
        val viewerRealmId = characterService.getCharacter(sessionId)?.realmId
        val online = if (viewerRealmId != null) {
            characterService.charactersInRealm(viewerRealmId)
        } else {
            characterService.allCharacters()
        }
        WhoFormatter.emitWhoList(terminal, sessionId, WhoFormatter.entriesFromCharacters(online), "system")
    }

    private suspend fun handleTopTen(sessionId: String, rawArgs: String = "") {
        val viewerRealmId = characterService.getCharacter(sessionId)?.realmId
        val candidates = if (viewerRealmId != null) {
            characterService.charactersInRealm(viewerRealmId)
        } else {
            characterService.allCharacters()
        }
        val tokens = rawArgs.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        var limit = 10
        var classFilter: String? = null
        for (tok in tokens) {
            val asInt = tok.toIntOrNull()
            if (asInt != null) {
                limit = asInt.coerceIn(1, 50)
            } else if (!tok.equals("player", ignoreCase = true) && !tok.equals("players", ignoreCase = true)) {
                classFilter = tok
            }
        }
        val filtered = if (classFilter != null) {
            candidates.filter { it.charClass.name.startsWith(classFilter, ignoreCase = true) }
        } else {
            candidates
        }
        val ranked = filtered.sortedWith(compareByDescending<PlayerCharacter> { it.level }.thenByDescending { it.experience }).take(limit)
        val header = if (classFilter != null) "=== Top $limit ($classFilter) Adventurers ===" else "=== Top $limit Adventurers in the Realm ==="
        terminal.sendLineToSession(sessionId, header, MudColorRole.ROOM_NAME, "system")
        if (ranked.isEmpty()) {
            terminal.sendLineToSession(sessionId, "  No matching adventurers online.", MudColorRole.DEFAULT, "system")
            return
        }
        ranked.forEachIndexed { idx, p ->
            terminal.sendLineToSession(
                sessionId,
                "  ${idx + 1}. ${p.name.padEnd(14)} Lv ${p.level} ${p.race.name} ${p.charClass.name} (${p.experience} XP, ${p.kills} kills)",
                MudColorRole.STAT_VALUE,
                "system",
            )
        }
    }

    // =========================================================================
    // Existing Core Handlers (Move, Get, Drop, Inv, Stat, Spells, Reroll, Discover)
    // =========================================================================
    private suspend fun handleMoveCommand(context: ClientEventContext, player: PlayerCharacter, dir: String) {
        val stats = player.effectiveStats()
        val encum = CharacterFormulas.calculateCurrentEncumbrance(player)
        val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
        if (CharacterFormulas.calculateEncumbrancePercent(encum, maxEncum) > 100) {
            terminal.sendLineToSession(player.sessionId, "You are too heavy to move!", MudColorRole.COMBAT_HIT, "system")
            return
        }
        if (player.smashKnockdownTicks > 0) {
            terminal.sendLineToSession(player.sessionId, "You are too stunned to move anywhere!", MudColorRole.COMBAT_HIT, "combat")
            return
        }
        if (lockpickService?.isExitLocked(player.roomId, dir) == true) {
            terminal.sendLineToSession(player.sessionId, "The passage to the $dir is locked! (Try 'pick $dir')", MudColorRole.COMBAT_HIT, "room")
            return
        }
        val currentRoom = worldRepository.getRoom(player.roomId)
        val normalizedDir = dir.trim().uppercase()
        val destRoomId = currentRoom?.exits?.get(normalizedDir)?.targetRoomId
            ?: roomSecretsService?.findUnlockedExit(player.sessionId, player.roomId, normalizedDir)?.targetRoomId
        if (destRoomId != null && SafeRoomPolicy.isSafeRoom(worldRepository, destRoomId) && combatService.isPlayerInActiveCombat(player)) {
            terminal.sendLineToSession(player.sessionId, "You may not enter that room while in combat.", MudColorRole.COMBAT_HIT, "combat")
            return
        }
        if (combatService.tryDepartingFreeSwing(player)) {
            return
        }

        if (player.isLoggingOut) {
            if (realmLogoutService != null) {
                realmLogoutService.cancelLogout(player, "You stand up, cancelling your exit from the realm.")
            } else if (player.cancelLogout()) {
                terminal.sendLineToSession(player.sessionId, "You stand up, cancelling your exit from the realm.", MudColorRole.DEFAULT, "system")
                characterService.publishState(player)
            }
        }
        val oldRoomId = player.roomId
        when (val outcome = worldNavigationService.move(context.sessionId, dir)) {
            is MoveOutcome.Success -> {
                val newRoomId = outcome.snapshot.currentRoomId
                player.roomId = newRoomId
                player.isResting = false
                player.isMeditating = false
                player.isGuarding = false
                if (player.inCombat) {
                    player.inCombat = false
                    player.combatTargetInstanceId = null
                    player.combatTargetName = ""
                    player.recordCombatActivity()
                    terminal.sendLineToSession(player.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
                }
                if (oldRoomId != newRoomId) {
                    context.unsubscribe("room:${player.realmId}:$oldRoomId")
                    publishPlayerRoomEvent(oldRoomId, "departed", player)
                    if (!player.isSneaking) {
                        val leaveSegs = MessageFormatter.formatPlayerMoveSegments(player.name, dir, entering = false)
                        for (other in characterService.charactersInRoom(oldRoomId, player.realmId)) {
                            if (other.sessionId != player.sessionId) {
                                terminal.sendToSession(other.sessionId, leaveSegs, category = "room")
                            }
                        }
                    }
                    context.subscribe("room:${player.realmId}:$newRoomId")
                    publishPlayerRoomEvent(newRoomId, "appeared", player)
                    if (!player.isSneaking) {
                        val enterSegs = MessageFormatter.formatPlayerMoveSegments(player.name, dir, entering = true)
                        for (other in characterService.charactersInRoom(newRoomId, player.realmId)) {
                            if (other.sessionId != player.sessionId) {
                                terminal.sendToSession(other.sessionId, enterSegs, category = "room")
                            }
                        }
                    }
                }
                context.reply(
                    eventEnvelope {
                        type = "world.snapshot"
                        payload = outcome.snapshot.toByteString()
                        timestampEpochMs = System.currentTimeMillis()
                    },
                )
                roomFormatter.emitRoomLook(player, forceVerbose = false)
                if (oldRoomId != newRoomId) {
                    monsterAiService?.onPlayerLeftRoom(player, oldRoomId, newRoomId, dir)
                    monsterAiService?.onPlayerEnteredRoom(player, newRoomId)
                    if (!autoLeavePartyIfNonLeader(player)) {
                        propagateFollowers(player, oldRoomId, newRoomId, dir)
                    }
                }
                characterService.publishState(player)
            }
            is MoveOutcome.Denied -> {
                context.reply(
                    eventEnvelope {
                        type = "world.move_denied"
                        payload = outcome.denied.toByteString()
                        timestampEpochMs = System.currentTimeMillis()
                    },
                )
            }
        }
    }

    private suspend fun handlePut(player: PlayerCharacter, rawArgs: String) {
        val svc = containerService
        if (svc == null) {
            terminal.sendLineToSession(player.sessionId, "Container storage is not available right now.", MudColorRole.DEFAULT, "system")
            return
        }
        val inIdx = rawArgs.lowercase().indexOf(" in ")
        if (inIdx <= 0) {
            terminal.sendLineToSession(player.sessionId, "Usage: put <item> in <container>", MudColorRole.DEFAULT, "loot")
            return
        }
        val itemQuery = rawArgs.substring(0, inIdx).trim()
        val containerQuery = rawArgs.substring(inIdx + 4).trim()
        svc.putInContainer(player, itemQuery, containerQuery).onSuccess { res ->
            terminal.sendLineToSession(
                player.sessionId,
                "You put ${res.item.template.name} into ${res.container.template.name} (${res.containerUsedWeight}/${res.containerCapacityWeight} wt).",
                MudColorRole.ROOM_NOTICE,
                "loot",
            )
            characterService.publishState(player)
        }.onFailure { err ->
            terminal.sendLineToSession(player.sessionId, err.message ?: "Cannot put that in there.", MudColorRole.DEFAULT, "loot")
        }
    }

    private suspend fun handleGet(player: PlayerCharacter, query: String) {
        val q = query.trim().lowercase()
        val fromIdx = q.indexOf(" from ")
        if (fromIdx > 0 && containerService != null) {
            val itemQuery = query.trim().substring(0, fromIdx).trim()
            val containerQuery = query.trim().substring(fromIdx + 6).trim()
            containerService.getFromContainer(player, itemQuery, containerQuery).onSuccess { res ->
                terminal.sendLineToSession(
                    player.sessionId,
                    "You take ${res.item.template.name} from ${res.container.template.name}.",
                    MudColorRole.ROOM_NOTICE,
                    "loot",
                )
                characterService.publishState(player)
            }.onFailure { err ->
                terminal.sendLineToSession(player.sessionId, err.message ?: "Cannot retrieve that item.", MudColorRole.DEFAULT, "loot")
            }
            return
        }
        if (q.isEmpty() || q == "all") {
            var coins = groundRepository.takeAllCopper(player.roomId)
            if (groundRepository.hasRevealedHiddenCopper(player.sessionId, player.roomId)) {
                coins += groundRepository.takeAllHiddenCopper(player.roomId)
            }
            if (coins > 0L) {
                player.totalCopper += coins
                terminal.sendLineToSession(player.sessionId, "You pick up ${CurrencyHelper.breakdown(coins).formatText()}.", MudColorRole.ROOM_NOTICE, "loot")
            }
            val ground = groundRepository.get(player.roomId)
            var picked = 0
            if (ground != null) {
                val snapshot = synchronized(ground) { ground.items.toList() }
                for (item in snapshot) {
                    groundRepository.takeItem(player.roomId, item.template.name)?.let {
                        player.inventory.add(it)
                        terminal.sendLineToSession(player.sessionId, "You pick up ${it.template.name}.", MudColorRole.ROOM_NOTICE, "loot")
                        picked++
                    }
                }
            }
            if (coins == 0L && picked == 0) {
                terminal.sendLineToSession(player.sessionId, "There is nothing here to pick up.", MudColorRole.DEFAULT, "loot")
            } else {
                characterService.persistPlayerState(player)
                characterService.publishState(player)
                publishRoomGroundUpdate(player.roomId, player.realmId)
            }
            return
        }

        val coinQuery = CurrencyHelper.parseCoinCommand(q, allowPlainNumber = false)
        if (coinQuery != null) {
            val revealedHidden = groundRepository.hasRevealedHiddenCopper(player.sessionId, player.roomId)
            val takenCoins = when (coinQuery) {
                is CurrencyHelper.CoinCommandQuery.AllCoins -> {
                    var total = groundRepository.takeAllCopper(player.roomId)
                    if (revealedHidden) {
                        total += groundRepository.takeAllHiddenCopper(player.roomId)
                    }
                    total
                }
                is CurrencyHelper.CoinCommandQuery.AllOfTier -> {
                    val visibleCopper = groundRepository.get(player.roomId)?.let { g -> synchronized(g) { g.copper } } ?: 0L
                    val visibleTierCopper = CurrencyHelper.breakdown(visibleCopper).countOf(coinQuery.tier) * coinQuery.tier.copperValue
                    var total = if (visibleTierCopper > 0L) groundRepository.takeCopper(player.roomId, visibleTierCopper) else 0L
                    if (revealedHidden) {
                        val hiddenCopper = groundRepository.getHiddenCopper(player.roomId)
                        val hiddenTierCopper = CurrencyHelper.breakdown(hiddenCopper).countOf(coinQuery.tier) * coinQuery.tier.copperValue
                        if (hiddenTierCopper > 0L) {
                            total += groundRepository.takeHiddenCopper(player.roomId, hiddenTierCopper)
                        }
                    }
                    total
                }
                is CurrencyHelper.CoinCommandQuery.ExactAmount -> {
                    val fromVisible = groundRepository.takeCopper(player.roomId, coinQuery.totalCopper)
                    val remaining = coinQuery.totalCopper - fromVisible
                    // Naming an exact coin amount retrieves stashed coins even without searching (MajorMUD parity)
                    val fromHidden = if (remaining > 0L) groundRepository.takeHiddenCopper(player.roomId, remaining) else 0L
                    fromVisible + fromHidden
                }
            }
            if (takenCoins > 0L) {
                player.totalCopper += takenCoins
                terminal.sendLineToSession(player.sessionId, "You pick up ${CurrencyHelper.breakdown(takenCoins).formatText()}.", MudColorRole.ROOM_NOTICE, "loot")
                characterService.persistPlayerState(player)
                characterService.publishState(player)
                publishRoomGroundUpdate(player.roomId, player.realmId)
                return
            }
            // For a lone tier word like "get gold" or "get p", fall through to ground item lookup if no matching coins exist
            if (coinQuery !is CurrencyHelper.CoinCommandQuery.AllOfTier) {
                val msg = when (coinQuery) {
                    is CurrencyHelper.CoinCommandQuery.ExactAmount ->
                        coinQuery.tier?.let { "You don't see any ${it.pluralName} here." } ?: "There are no coins here."
                    else -> "There are no coins here."
                }
                terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "loot")
                return
            }
        }

        val (requestedCount, itemQuery) = parseCountAndQuery(q)
        val pickedItems = mutableListOf<ItemInstance>()
        repeat(requestedCount) {
            val taken = groundRepository.takeItem(player.roomId, itemQuery, player.sessionId) ?: return@repeat
            player.inventory.add(taken)
            pickedItems.add(taken)
        }
        if (pickedItems.isEmpty()) {
            val missMsg = if (coinQuery is CurrencyHelper.CoinCommandQuery.AllOfTier) {
                "You don't see any ${coinQuery.tier.pluralName} here."
            } else {
                "You don't see '$itemQuery' on the ground here."
            }
            terminal.sendLineToSession(player.sessionId, missMsg, MudColorRole.DEFAULT, "loot")
            return
        }
        val summary = if (pickedItems.size == 1) {
            pickedItems.first().template.name
        } else {
            "${pickedItems.size} ${pickedItems.first().template.name}"
        }
        terminal.sendLineToSession(player.sessionId, "You pick up $summary.", MudColorRole.ROOM_NOTICE, "loot")
        characterService.persistPlayerState(player)
        characterService.publishState(player)
        publishRoomGroundUpdate(player.roomId, player.realmId)
    }

    private suspend fun handleDrop(player: PlayerCharacter, query: String) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "Drop what?", MudColorRole.DEFAULT, "loot")
            return
        }

        // Coinage drop: "drop 5 gold", "drop 10 silver", "drop coins", "drop gold"
        val coinQuery = CurrencyHelper.parseCoinCommand(q, allowPlainNumber = false)
        if (coinQuery != null && !shouldFallbackCoinTierToInventoryItem(player, coinQuery, q)) {
            val dropCopper = resolveHeldCoinAmount(player.totalCopper, coinQuery)
            if (dropCopper <= 0L || player.totalCopper < dropCopper) {
                val label = when (coinQuery) {
                    is CurrencyHelper.CoinCommandQuery.AllCoins -> "any coins"
                    is CurrencyHelper.CoinCommandQuery.AllOfTier -> "any ${coinQuery.tier.pluralName}"
                    is CurrencyHelper.CoinCommandQuery.ExactAmount -> CurrencyHelper.breakdown(coinQuery.totalCopper).formatText()
                }
                terminal.sendLineToSession(player.sessionId, "You don't have $label to drop.", MudColorRole.COMBAT_HIT, "loot")
                return
            }
            player.totalCopper -= dropCopper
            groundRepository.addCopper(player.roomId, dropCopper)
            terminal.sendLineToSession(
                player.sessionId,
                "You drop ${CurrencyHelper.breakdown(dropCopper).formatText()}.",
                MudColorRole.DEFAULT,
                "loot",
            )
            characterService.persistPlayerState(player)
            characterService.publishState(player)
            publishRoomGroundUpdate(player.roomId, player.realmId)
            return
        }

        val (requestedCount, itemQuery) = parseCountAndQuery(q)
        val droppedItems = mutableListOf<ItemInstance>()
        repeat(requestedCount) {
            val idx = player.inventory.indexOfFirst { it.template.name.equals(itemQuery, ignoreCase = true) }
                .takeIf { it >= 0 }
                ?: player.inventory.indexOfFirst { it.template.name.contains(itemQuery, ignoreCase = true) }
            if (idx < 0) return@repeat
            val candidate = player.inventory[idx]
            if (candidate.template.isNotDroppable || candidate.template.isLoyal) {
                if (droppedItems.isEmpty()) {
                    terminal.sendLineToSession(player.sessionId, "You may not drop ${candidate.template.name}.", MudColorRole.COMBAT_HIT, "loot")
                    return
                }
                return@repeat
            }
            val removed = player.inventory.removeAt(idx)
            groundRepository.addItem(player.roomId, removed)
            droppedItems.add(removed)
        }
        if (droppedItems.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "You aren't carrying '$itemQuery' in your pack (remove equipped items first).", MudColorRole.DEFAULT, "loot")
            return
        }
        val summary = if (droppedItems.size == 1) {
            droppedItems.first().template.name
        } else {
            "${droppedItems.size} ${droppedItems.first().template.name}"
        }
        terminal.sendLineToSession(player.sessionId, "You drop $summary.", MudColorRole.DEFAULT, "loot")
        characterService.persistPlayerState(player)
        characterService.publishState(player)
        publishRoomGroundUpdate(player.roomId, player.realmId)
    }

    private fun resolveHeldCoinAmount(availableCopper: Long, query: CurrencyHelper.CoinCommandQuery): Long =
        when (query) {
            is CurrencyHelper.CoinCommandQuery.AllCoins -> availableCopper
            is CurrencyHelper.CoinCommandQuery.AllOfTier ->
                CurrencyHelper.breakdown(availableCopper).countOf(query.tier) * query.tier.copperValue
            is CurrencyHelper.CoinCommandQuery.ExactAmount -> query.totalCopper
        }

    private fun shouldFallbackCoinTierToInventoryItem(
        player: PlayerCharacter,
        query: CurrencyHelper.CoinCommandQuery,
        rawText: String,
    ): Boolean {
        if (query !is CurrencyHelper.CoinCommandQuery.AllOfTier) return false
        val heldOfTier = CurrencyHelper.breakdown(player.totalCopper).countOf(query.tier)
        if (heldOfTier > 0L) return false
        return player.inventory.any { it.template.name.contains(rawText.trim(), ignoreCase = true) }
    }

    private fun parseCountAndQuery(raw: String): Pair<Int, String> {
        val trimmed = raw.trim()
        val firstSpace = trimmed.indexOf(' ')
        if (firstSpace > 0) {
            val count = trimmed.substring(0, firstSpace).toIntOrNull()
            val rest = trimmed.substring(firstSpace + 1).trim()
            if (count != null && count > 0 && rest.isNotEmpty()) {
                return count.coerceAtMost(999) to rest
            }
        }
        return 1 to trimmed
    }

    private fun formatDurationEstimate(remainingUses: Int): String {
        val totalMinutes = (remainingUses / 10).coerceAtLeast(0)
        if (totalMinutes <= 0) return "<1m"
        val hours = totalMinutes / 60
        val mins = totalMinutes % 60
        return when {
            hours > 0 && mins > 0 -> "${hours}h ${mins}m"
            hours > 0 -> "${hours}h"
            else -> "${mins}m"
        }
    }

    private fun isUniqueTimedInstance(item: ItemInstance): Boolean =
        item.template.maxUses > 1 && (item.isLit || item.remainingUses < item.template.maxUses)

    private fun formatInventoryEntries(items: List<ItemInstance>): List<String> {
        val result = mutableListOf<String>()
        val stackCounts = LinkedHashMap<String, Int>()
        val stackDisplay = HashMap<String, String>()

        for (item in items) {
            if (isUniqueTimedInstance(item)) {
                val dur = formatDurationEstimate(item.remainingUses)
                val litTag = if (item.isLit) ", lit" else ""
                result.add("${item.template.name} ($dur$litTag)")
            } else {
                val durSuffix = if (item.template.itemType == ItemType.LIGHT && item.template.maxUses > 1) {
                    " (${formatDurationEstimate(item.remainingUses)})"
                } else {
                    ""
                }
                val key = "${item.template.id}:$durSuffix"
                stackCounts[key] = (stackCounts[key] ?: 0) + 1
                stackDisplay[key] = "${item.template.name}$durSuffix"
            }
        }

        for ((key, count) in stackCounts) {
            val label = stackDisplay[key] ?: continue
            result.add(if (count > 1) "$count $label" else label)
        }
        return result
    }

    private fun parseEquipArgs(rawArgs: String): Pair<String, String?> {
        val trimmed = rawArgs.trim()
        val lastSpace = trimmed.lastIndexOf(' ')
        if (lastSpace > 0) {
            val suffix = trimmed.substring(lastSpace + 1).lowercase()
            if (suffix in setOf("wrist_left", "wrist_right", "finger_left", "finger_right", "left", "right")) {
                return trimmed.substring(0, lastSpace).trim() to suffix
            }
        }
        return trimmed to null
    }

    private suspend fun publishRoomGroundUpdate(roomId: String, realmId: Int) {
        val players = characterService.charactersInRoom(roomId, realmId)
        for (p in players) {
            val snapshot = worldNavigationService.refreshRoomSnapshot(p.sessionId, roomId) ?: continue
            messageBus.publish(
                eventEnvelope {
                    type = "world.snapshot"
                    payload = snapshot.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    scope = "session:${p.sessionId}"
                },
            )
        }
    }

    private suspend fun handleInventory(player: PlayerCharacter) {
        val stats = player.effectiveStats()
        val encum = CharacterFormulas.calculateCurrentEncumbrance(player)
        val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
        val pct = CharacterFormulas.calculateEncumbrancePercent(encum, maxEncum)
        val tier = CharacterFormulas.encumbranceTier(pct)
        val tierRole = when (tier) {
            "None" -> MudColorRole.ENCUM_NONE
            "Light" -> MudColorRole.ENCUM_LIGHT
            "Medium" -> MudColorRole.ENCUM_MEDIUM
            else -> MudColorRole.ENCUM_HEAVY
        }

        val eqList = player.equipped.entries.joinToString(", ") { (slotKey, item) ->
            val slotLabel = if (slotKey == WearSlot.WEAPON.slotId && item.template.twoHanded) {
                WearSlot.TWO_HANDED.displayName
            } else {
                WearSlot.resolveSlotDisplayName(slotKey)
            }
            val durSuffix = if (item.template.itemType == ItemType.LIGHT && item.template.maxUses > 1) {
                " (${formatDurationEstimate(item.remainingUses)}${if (item.isLit) ", lit" else ""})"
            } else {
                ""
            }
            "${item.template.name}$durSuffix ($slotLabel)"
        }
        val invList = formatInventoryEntries(player.inventory).joinToString(", ")
        terminal.sendLineToSession(player.sessionId, "Equipped: ${eqList.ifEmpty { "nothing" }}", MudColorRole.STAT_VALUE, "system")
        terminal.sendLineToSession(player.sessionId, "Carrying: ${invList.ifEmpty { "nothing" }}", MudColorRole.DEFAULT, "system")
        terminal.sendToSession(
            player.sessionId,
            listOf(
                "Wealth: " to MudColorRole.STAT_LABEL,
                CurrencyHelper.breakdown(player.totalCopper).formatText() to MudColorRole.STAT_VALUE,
            ),
            "system",
        )
        terminal.sendToSession(
            player.sessionId,
            listOf(
                "Encumbrance: " to MudColorRole.STAT_LABEL,
                "$encum/$maxEncum ($pct%) - " to MudColorRole.STAT_VALUE,
                tier to tierRole,
            ),
            "system",
        )
    }

    private suspend fun handleStat(player: PlayerCharacter, rawTarget: String = "") {
        val targetQuery = rawTarget.trim()
        if (targetQuery.isNotEmpty() && !targetQuery.equals("self", ignoreCase = true) && !targetQuery.equals(player.name, ignoreCase = true)) {
            val other = characterService.charactersInRoom(player.roomId, player.realmId)
                .firstOrNull { it.sessionId != player.sessionId && it.name.startsWith(targetQuery, ignoreCase = true) }
            if (other != null) {
                val hpPct = if (other.maxHp > 0) (other.currentHp * 100) / other.maxHp else 0
                terminal.sendLineToSession(
                    player.sessionId,
                    "${other.name} — Level ${other.level} ${other.race.name} ${other.charClass.name} (${other.title}) | Health: $hpPct%",
                    MudColorRole.STAT_VALUE,
                    "system",
                )
                return
            }
            val mob = monsterService.findMonsterInRoom(player.roomId, targetQuery)
            if (mob != null) {
                val hpPct = if (mob.maxHp > 0) (mob.currentHp * 100) / mob.maxHp else 0
                terminal.sendLineToSession(
                    player.sessionId,
                    "${mob.name} — Level ${mob.level} (${if (mob.hostile) "Hostile" else "Neutral"}) | Health: $hpPct%",
                    MudColorRole.STAT_VALUE,
                    "system",
                )
                return
            }
            terminal.sendLineToSession(player.sessionId, "You don't see '$targetQuery' here.", MudColorRole.DEFAULT, "system")
            return
        }
        val base = player.baseStats
        val stats = player.effectiveStats()
        val ac = CharacterFormulas.calculateArmorClass(player)
        val dr = CharacterFormulas.calculateDamageResistTenths(player) / 10
        val sc = CharacterFormulas.calculateSpellcasting(player.level, stats, player.charClass)
        val perception = CharacterFormulas.calculatePerception(stats)
        val stealth = CharacterFormulas.calculateStealth(player, stats)
        val thievery = CharacterFormulas.calculateThievery(player, stats)
        val traps = CharacterFormulas.calculateTraps(player, stats)
        val picklocks = CharacterFormulas.calculatePicklocks(player, stats)
        val tracking = CharacterFormulas.calculateTracking(player, stats)
        val martialArts = CharacterFormulas.calculateMartialArts(player, stats)
        val mr = CharacterFormulas.calculateMagicResist(player, stats)

        fun leftAlignedCol1Cell(label: String, value: String, totalWidth: Int): List<Pair<String, String>> {
            val labelPad = (STAT_COL1_VALUE_START - label.length).coerceAtLeast(1)
            val trailingPad = (totalWidth - label.length - labelPad - value.length).coerceAtLeast(1)
            return listOf(
                label to MudColorRole.STAT_LABEL,
                " ".repeat(labelPad) to MudColorRole.DEFAULT,
                value to MudColorRole.STAT_VALUE,
                " ".repeat(trailingPad) to MudColorRole.DEFAULT,
            )
        }

        fun rightAlignedCol2Cell(label: String, value: String): List<Pair<String, String>> {
            val gapPad = (STAT_COL2_VALUE_END - label.length - value.length).coerceAtLeast(1)
            val trailingPad = (STAT_COL2_WIDTH - label.length - gapPad - value.length).coerceAtLeast(1)
            return listOf(
                label to MudColorRole.STAT_LABEL,
                " ".repeat(gapPad) to MudColorRole.DEFAULT,
                value to MudColorRole.STAT_VALUE,
                " ".repeat(trailingPad) to MudColorRole.DEFAULT,
            )
        }

        fun statCell(label: String, effective: Int, baseVal: Int, valueEnd: Int, totalWidth: Int): List<Pair<String, String>> {
            val modified = effective != baseVal
            val valueStr = if (modified) "*$effective" else "$effective"
            val valueRole = if (modified) MudColorRole.STAT_MODIFIED else MudColorRole.STAT_VALUE
            val leadPad = (valueEnd - label.length - valueStr.length).coerceAtLeast(1)
            val trailingPad = (totalWidth - label.length - leadPad - valueStr.length).coerceAtLeast(1)
            return listOf(
                label to MudColorRole.STAT_LABEL,
                " ".repeat(leadPad) to MudColorRole.DEFAULT,
                valueStr to valueRole,
                " ".repeat(trailingPad) to MudColorRole.DEFAULT,
            )
        }

        fun rightCol(label: String, value: String): List<Pair<String, String>> {
            val pad = (STAT_COL3_WIDTH - label.length - value.length).coerceAtLeast(1)
            return listOf(
                label to MudColorRole.STAT_LABEL,
                " ".repeat(pad) to MudColorRole.DEFAULT,
                value to MudColorRole.STAT_VALUE,
            )
        }

        val showMagic = player.charClass.mageryLevel > 0
        val resourceLabel = when (player.charClass.magerySchool) {
            com.mudreimagined.features.magic.MagerySchool.KAI -> "Kai:"
            else -> "Mana:"
        }

        // Line 1: Name (spans col 1 + col 2, value left-aligned at col 7) + Lives/CP
        terminal.sendToSession(
            player.sessionId,
            leftAlignedCol1Cell("Name:", player.name, STAT_RIGHT_COL_OFFSET) +
                rightCol("Lives/CP:", "${player.lives}/${player.characterPoints}"),
            "system",
        )
        // Line 2: Race + Exp (right-aligned) + Perception
        terminal.sendToSession(
            player.sessionId,
            leftAlignedCol1Cell("Race:", player.race.name, STAT_COL1_WIDTH) +
                rightAlignedCol2Cell("Exp:", player.experience.toString()) +
                rightCol("Perception:", perception.toString()),
            "system",
        )
        // Line 3: Class + Level (right-aligned) + Stealth
        terminal.sendToSession(
            player.sessionId,
            leftAlignedCol1Cell("Class:", player.charClass.name, STAT_COL1_WIDTH) +
                rightAlignedCol2Cell("Level:", player.level.toString()) +
                rightCol("Stealth:", stealth.toString()),
            "system",
        )
        // Line 4: Hits + Armour Class (right-aligned) + Thievery
        terminal.sendToSession(
            player.sessionId,
            leftAlignedCol1Cell("Hits:", "${player.currentHp}/${player.maxHp}", STAT_COL1_WIDTH) +
                rightAlignedCol2Cell("Armour Class:", "$ac/$dr") +
                rightCol("Thievery:", thievery.toString()),
            "system",
        )
        // Line 5: Mana/Kai + Spellcasting (right-aligned) + Traps
        val manaSegments = if (showMagic) {
            leftAlignedCol1Cell(resourceLabel, "${player.currentMana}/${player.maxMana}", STAT_COL1_WIDTH)
        } else {
            listOf(" ".repeat(STAT_COL1_WIDTH) to MudColorRole.DEFAULT)
        }
        val spellcastingSegments = if (showMagic) {
            rightAlignedCol2Cell("Spellcasting:", sc.toString())
        } else {
            listOf(" ".repeat(STAT_COL2_WIDTH) to MudColorRole.DEFAULT)
        }
        terminal.sendToSession(
            player.sessionId,
            manaSegments + spellcastingSegments + rightCol("Traps:", traps.toString()),
            "system",
        )
        // Line 6: Blank left/middle + Picklocks
        terminal.sendToSession(
            player.sessionId,
            listOf(" ".repeat(STAT_RIGHT_COL_OFFSET) to MudColorRole.DEFAULT) +
                rightCol("Picklocks:", picklocks.toString()),
            "system",
        )
        // Line 7: Strength + Agility + Tracking
        terminal.sendToSession(
            player.sessionId,
            statCell("Strength:", stats.strength, base.strength, STAT_COL1_STAT_VALUE_END, STAT_COL1_WIDTH) +
                statCell("Agility:", stats.agility, base.agility, STAT_COL2_STAT_VALUE_END, STAT_COL2_WIDTH) +
                rightCol("Tracking:", tracking.toString()),
            "system",
        )
        // Line 8: Intellect + Health + Martial Arts
        terminal.sendToSession(
            player.sessionId,
            statCell("Intellect:", stats.intellect, base.intellect, STAT_COL1_STAT_VALUE_END, STAT_COL1_WIDTH) +
                statCell("Health:", stats.health, base.health, STAT_COL2_STAT_VALUE_END, STAT_COL2_WIDTH) +
                rightCol("Martial Arts:", martialArts.toString()),
            "system",
        )
        // Line 9: Willpower + Charm + MagicRes
        terminal.sendToSession(
            player.sessionId,
            statCell("Willpower:", stats.willpower, base.willpower, STAT_COL1_STAT_VALUE_END, STAT_COL1_WIDTH) +
                statCell("Charm:", stats.charm, base.charm, STAT_COL2_STAT_VALUE_END, STAT_COL2_WIDTH) +
                rightCol("MagicRes:", mr.toString()),
            "system",
        )

        // Active spell buffs/debuffs and character status effects
        for (active in player.activeSpells) {
            val statusLine = active.statusMessage
                .ifBlank { spellCatalog.getById(active.spellId)?.statusMessage.orEmpty() }
                .ifBlank { active.displayStatusMessage() }
            terminal.sendLineToSession(player.sessionId, statusLine, MudColorRole.DEFAULT, "system")
        }
        val hasPoisonSpell = player.activeSpells.any {
            it.effectKind == com.mudreimagined.features.magic.SpellEffectKind.DEBUFF_POISON
        }
        if (player.poisonLevel > 0 && !hasPoisonSpell) {
            terminal.sendLineToSession(player.sessionId, "You feel sick from poison!", MudColorRole.DEFAULT, "system")
        }
        if (player.smashKnockdownTicks > 0) {
            terminal.sendLineToSession(player.sessionId, "You are knocked off your feet!", MudColorRole.DEFAULT, "system")
        }
        if (player.isResting) {
            terminal.sendLineToSession(player.sessionId, "You are resting.", MudColorRole.DEFAULT, "system")
        }
        if (player.isMeditating) {
            terminal.sendLineToSession(player.sessionId, "You are meditating.", MudColorRole.DEFAULT, "system")
        }
        if (player.isSneaking) {
            terminal.sendLineToSession(player.sessionId, "You are sneaking.", MudColorRole.DEFAULT, "system")
        }
    }

    private suspend fun handleSpellsList(player: PlayerCharacter) {
        val spells = player.knownSpellIds.mapNotNull { spellCatalog.getById(it) }
        if (spells.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "You do not know any spells.", MudColorRole.DEFAULT, "system")
            return
        }
        terminal.sendLineToSession(player.sessionId, "=== Known Spells ===", MudColorRole.ROOM_NAME, "system")
        for (s in spells) {
            terminal.sendLineToSession(
                player.sessionId,
                "  ${s.shortName.padEnd(7)} ${s.name.padEnd(20)} Cost: ${s.manaCost} ${s.school.resourceLabel}",
                MudColorRole.SPELL_BENEFICIAL,
                "system",
            )
        }
    }

    private suspend fun handleReroll(player: PlayerCharacter, args: String) {
        val tokens = args.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.size < 3) {
            terminal.sendLineToSession(player.sessionId, "Usage: reroll <name> <race> <class>  (see 'races' and 'classes')", MudColorRole.DEFAULT, "system")
            return
        }
        val race = characterCatalog.findRace(tokens[1])
        val cls = characterCatalog.findClass(tokens[2])
        if (race == null || cls == null) {
            terminal.sendLineToSession(player.sessionId, "Unknown race or class. Type 'races' and 'classes' to see valid options.", MudColorRole.COMBAT_HIT, "system")
            return
        }
        val created = characterService.createOrReroll(player.sessionId, tokens[0], race.id, cls.id, lawful = true)
        terminal.sendLineToSession(
            player.sessionId,
            "Rerolled as ${created.name} — Level 1 ${race.name} ${cls.name} (${created.maxHp} HP, ${created.maxMana} ${cls.magerySchool.resourceLabel.ifEmpty { "MA" }})!",
            MudColorRole.COMBAT_GOOD,
            "system",
        )
        characterService.publishState(created)
        roomFormatter.emitRoomLook(created, forceVerbose = true)
    }

    private suspend fun handleDiscoverExit(player: PlayerCharacter, triggerKind: String) {
        val revealed = roomSecretsService.tryReveal(player.sessionId, player.roomId, triggerKind)
        if (revealed.isEmpty()) {
            val msg = if (triggerKind == "search") {
                "You search the area carefully, but find nothing hidden."
            } else {
                "You press and probe around the walls, but nothing happens."
            }
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "room")
            return
        }

        for (def in revealed) {
            terminal.sendLineToSession(player.sessionId, def.discoverMessage, MudColorRole.COMBAT_GOOD, "room")
            val payload = exitRevealedEvent {
                roomId = def.roomId
                message = def.discoverMessage
                exit = roomExitProto {
                    direction = def.direction
                    targetRoomId = def.targetRoomId
                    targetMapNumber = def.targetMapNumber
                    isDoor = def.unlockKind == "button" || def.unlockKind == "door"
                    isRoadblocked = false
                    isHidden = true
                    isRevealed = true
                    unlockKind = def.unlockKind
                }
            }
            messageBus.publish(
                eventEnvelope {
                    type = "room.exit_revealed"
                    this.payload = payload.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    scope = "session:${player.sessionId}"
                },
            )
        }
    }

    private suspend fun handleExp(player: PlayerCharacter, rawArgs: String) {
        val sessionId = player.sessionId
        if (rawArgs.trim().equals("reset", ignoreCase = true)) {
            whoAndXpRateService?.recordSessionStart(sessionId)
            terminal.sendLineToSession(sessionId, "XP/hr rate tracker reset.", MudColorRole.MOVEMENT_TEXT, "system")
            return
        }
        val xpPerHour = currentXpPerHour(sessionId)
        terminal.sendToSession(sessionId, buildExpSummarySegments(player), "system")
        terminal.sendToSession(
            sessionId,
            listOf(
                "Current rate: " to MudColorRole.MOVEMENT_TEXT,
                formatXpRate(xpPerHour) to MudColorRole.ROOM_NOTICE,
            ),
            "system",
        )
    }

    private suspend fun handleHelpExp(player: PlayerCharacter) {
        val sessionId = player.sessionId
        val xpPerHour = currentXpPerHour(sessionId)

        val headerLine = String.format(java.util.Locale.US, "  %-68s %s", "Experience", "Topic")
        val divider = "  " + "-".repeat(74)
        terminal.sendLineToSession(sessionId, headerLine, MudColorRole.MOVEMENT_TEXT, "system")
        terminal.sendLineToSession(
            sessionId,
            "  How much experience your character needs for the levels around yours.",
            MudColorRole.MOVEMENT_TEXT,
            "system",
        )
        terminal.sendLineToSession(sessionId, divider, MudColorRole.MOVEMENT_TEXT, "system")
        terminal.sendToSession(sessionId, buildExpSummarySegments(player), "system")
        terminal.sendToSession(
            sessionId,
            listOf(
                "Current rate: " to MudColorRole.MOVEMENT_TEXT,
                formatXpRate(xpPerHour) to MudColorRole.ROOM_NOTICE,
            ),
            "system",
        )
        terminal.sendLineToSession(sessionId, "", MudColorRole.MOVEMENT_TEXT, "system")

        val colHeader = String.format(java.util.Locale.US, "  %-8s %-14s %s", "Level", "Experience", "Estimate at rate")
        val colDivider = String.format(java.util.Locale.US, "  %-8s %-14s %s", "-------", "-------------", "----------------")
        terminal.sendLineToSession(sessionId, colHeader, MudColorRole.MOVEMENT_TEXT, "system")
        terminal.sendLineToSession(sessionId, colDivider, MudColorRole.MOVEMENT_TEXT, "system")

        val startLevel = (player.level + 1).coerceAtLeast(2)
        val endLevel = (startLevel + 19).coerceAtMost(100)
        for (lvl in startLevel..endLevel) {
            val lvlExp = CharacterFormulas.getTotalExpForLevel(lvl, player.race, player.charClass)
            val expFormatted = String.format(java.util.Locale.US, "%,d", lvlExp)
            val remaining = (lvlExp - player.experience).coerceAtLeast(0L)
            val eta = formatEtaAtRate(remaining, xpPerHour)
            val row = String.format(java.util.Locale.US, "  %-8d %-14s %s", lvl, expFormatted, eta)
            terminal.sendLineToSession(sessionId, row, MudColorRole.ROOM_NOTICE, "system")
        }
    }

    private fun currentXpPerHour(sessionId: String): Long =
        whoAndXpRateService?.getPersonalXpPerHour(sessionId)?.getOrNull()?.xpPerHour ?: 0L

    private fun buildExpSummarySegments(player: PlayerCharacter): List<Pair<String, String>> {
        val nextLevel = player.level + 1
        val prevExp = if (player.level <= 1) 0L else CharacterFormulas.getTotalExpForLevel(player.level, player.race, player.charClass)
        val nextExp = CharacterFormulas.getTotalExpForLevel(nextLevel, player.race, player.charClass)
        val needed = (nextExp - player.experience).coerceAtLeast(0L)
        val span = (nextExp - prevExp).coerceAtLeast(1L)
        val pct = (((player.experience - prevExp).coerceAtLeast(0L) * 100L) / span).coerceIn(0L, 100L)
        return listOf(
            "Exp: " to MudColorRole.MOVEMENT_TEXT,
            "${player.experience}" to MudColorRole.ROOM_NOTICE,
            " Level: " to MudColorRole.MOVEMENT_TEXT,
            "${player.level}" to MudColorRole.ROOM_NOTICE,
            " Exp needed for next level: " to MudColorRole.MOVEMENT_TEXT,
            "$needed ($nextExp) [$pct%]" to MudColorRole.ROOM_NOTICE,
        )
    }

    private fun formatXpRate(xpPerHour: Long): String {
        if (xpPerHour <= 0L) return "0/hr"
        if (xpPerHour < 1_000L) return "$xpPerHour/hr"
        if (xpPerHour < 1_000_000L) {
            val k = xpPerHour / 1_000.0
            return if (xpPerHour >= 10_000L || xpPerHour % 1_000L == 0L) {
                "${kotlin.math.round(k).toLong()}k/hr"
            } else {
                String.format(java.util.Locale.US, "%.1fk/hr", k).replace(".0k/hr", "k/hr")
            }
        }
        val m = xpPerHour / 1_000_000.0
        return String.format(java.util.Locale.US, "%.1fM/hr", m).replace(".0M/hr", "M/hr")
    }

    private fun formatEtaAtRate(xpRemaining: Long, xpPerHour: Long): String {
        if (xpRemaining <= 0L) return "Ready"
        if (xpPerHour <= 0L) return "--"
        val totalMinutes = kotlin.math.round((xpRemaining.toDouble() / xpPerHour.toDouble()) * 60.0).toLong()
        if (totalMinutes < 1L) return "<1min"
        if (totalMinutes < 60L) return "~${totalMinutes}min"
        val hours = totalMinutes / 60L
        val remMins = totalMinutes % 60L
        if (hours < 24L) {
            return if (remMins == 0L) {
                "~$hours ${if (hours == 1L) "hr" else "hrs"}"
            } else {
                "~${hours}h ${remMins}m"
            }
        }
        val days = hours / 24L
        val remHours = hours % 24L
        return if (remHours == 0L) "~${days}d" else "~${days}d ${remHours}h"
    }

    private suspend fun handleHelp(player: PlayerCharacter, rawTopic: String) {
        val sessionId = player.sessionId
        val trimmed = rawTopic.trim()
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
        val topic = tokens.firstOrNull()?.lowercase().orEmpty()

        if (topic == "exp" || topic == "experience") {
            handleHelpExp(player)
            return
        }
        if (topic == "expr") {
            val rate = tokens.getOrNull(1)?.toLongOrNull()
            if (rate == null || rate <= 0L) {
                terminal.sendLineToSession(sessionId, "Usage: ? expr <xp_per_hour>  (calculates time to next level)", MudColorRole.DEFAULT, "system")
                return
            }
            val nextExp = CharacterFormulas.getTotalExpForLevel(player.level + 1, player.race, player.charClass)
            val needed = (nextExp - player.experience).coerceAtLeast(0L)
            val hours = needed.toDouble() / rate.toDouble()
            val wholeHours = hours.toLong()
            val mins = ((hours - wholeHours) * 60.0).toInt()
            terminal.sendLineToSession(
                sessionId,
                "At $rate XP/hr, $needed XP to level ${player.level + 1} will take ~${wholeHours}h ${mins}m.",
                MudColorRole.STAT_VALUE,
                "system",
            )
            return
        }

        val lines = when (topic) {
            "combat" -> listOf(
                "=== Combat Commands ===",
                "a/attack <mob>, bs/backstab <mob>, aa/bash <mob>, smash <mob>",
                "p/punch <mob>, kick <mob>, jumpkick <mob>, guard, rob <target>",
                "break/stop, consider <mob>, flee/run",
            )
            "items", "shop" -> listOf(
                "=== Item, Shop & Bank Commands ===",
                "get/take <item|coins|all>, put <item> in <bag>, drop <item>, give <item> <player>, share <coins>",
                "equip/wear/wield <item>, remove <item>, use/drink/eat/read <item>, light/extinguish, appraise <item>",
                "inv, keys, list, buy <item|healing|cure poison>, sell <item>, stock/unstock/markup, deposit/withdraw/balance",
            )
            "world", "explore" -> listOf(
                "=== Exploration Commands ===",
                "n/s/e/w/ne/nw/se/sw/u/d, go/enter/climb/crawl <dir|exit>, look [dir|mob|player|item|spell], exits, map, room",
                "search (sea), picklock/unlock <dir>, disarm, push/open, close, lock, track [mob]",
                "follow [player|off], drag <player> <dir>, home, sneak, hide/stash, brief, verbose, aid [player]",
            )
            "social", "chat", "party", "gang" -> listOf(
                "=== Social, Party, Gang & Chat Commands ===",
                "say (.), yell (\"), gossip (gos), telepath (/name msg or >name msg), auction, broadcast (' or -), gangpath (bg/gb)",
                "party [invite|accept|decline|kick|leave|rank|say], join, invite, uninvite, leave, frontrank/midrank/backrank",
                "gang [create|disband|invite|promote|demote|...], create, disband, promote, demote, forgive <player>",
                "who/scan, xprate, top/topten/hall, greet/ask <npc>, ignore/unignore/ignores, toggle, action [emote]",
            )
            "magic" -> listOf(
                "=== Magic Commands ===",
                "cast/c/invoke <spell> [target] (or type spell shortname directly), spells/powers, purge [spell|all], meditate",
            )
            else -> listOf(
                "=== MUD: Reimagined Commands (type 'help combat|items|world|social|magic' or '? exp') ===",
                "World:  n/s/e/w/ne/nw/se/sw/u/d, look, exits, search, pick, disarm, open/close/lock, follow, drag, home, room, map",
                "Combat: a <mob>, bs, bash, smash, punch/kick/jumpkick, guard, rob, consider, flee, break",
                "Magic:  cast <spell> [target] (or spell shortname), spells, purge",
                "Items:  get, put, drop, give, share, eq, rem, use/read, light, appraise, inv, keys, list/buy/sell, deposit/withdraw/bal",
                "Hero:   stat [target], health, exp, wealth, abilities, profile, rest, med, sneak/hide, train, alloc, set, version, quit",
                "Social: say (.), yell (\"), gos, tell (/ or >), br (' or -), bg, who, top, party, gang, greet, ask, action, alias, queue",
            )
        }
        lines.forEachIndexed { idx, line ->
            terminal.sendLineToSession(
                sessionId,
                line,
                if (idx == 0) MudColorRole.ROOM_NAME else MudColorRole.STAT_VALUE,
                "system",
            )
        }
    }

    // =========================================================================
    // Additional Reference Commands (Follow, Drag, Home, Room, Guard, Rob, etc.)
    // =========================================================================
    private suspend fun autoLeavePartyIfNonLeader(player: PlayerCharacter): Boolean {
        val svc = partyService ?: return false
        val party = svc.getPartyForSession(player.sessionId) ?: return false
        if (party.leaderSessionId == player.sessionId) return false

        val otherMembers = party.members.filter { it.sessionId != player.sessionId }
        val result = svc.leave(player.sessionId)
        if (result.isSuccess) {
            terminal.sendLineToSession(
                player.sessionId,
                "You move away from the party and leave it.",
                MudColorRole.DEFAULT,
                "system",
            )
            for (member in otherMembers) {
                terminal.sendLineToSession(
                    member.sessionId,
                    "${player.name} has left the party.",
                    MudColorRole.DEFAULT,
                    "system",
                )
            }
            return true
        }
        return false
    }

    private suspend fun completeDirectRoomTransition(
        context: ClientEventContext,
        player: PlayerCharacter,
        oldRoomId: String,
        newRoomId: String,
    ) {
        val snapshot = worldNavigationService.enterWorld(player.sessionId, newRoomId)
        player.roomId = snapshot.currentRoomId
        player.isResting = false
        player.isMeditating = false
        player.isGuarding = false
        if (oldRoomId != player.roomId) {
            context.unsubscribe("room:${player.realmId}:$oldRoomId")
            publishPlayerRoomEvent(oldRoomId, "departed", player)
            context.subscribe("room:${player.realmId}:${player.roomId}")
            publishPlayerRoomEvent(player.roomId, "appeared", player)
        }
        context.reply(
            eventEnvelope {
                type = "world.snapshot"
                payload = snapshot.toByteString()
                timestampEpochMs = System.currentTimeMillis()
            },
        )
        roomFormatter.emitRoomLook(player, forceVerbose = true)
        if (oldRoomId != player.roomId) {
            if (!autoLeavePartyIfNonLeader(player)) {
                propagateFollowers(player, oldRoomId, player.roomId, dir = null)
            }
        }
        characterService.publishState(player)
    }

    private suspend fun propagateFollowers(
        leader: PlayerCharacter,
        oldRoomId: String,
        newRoomId: String,
        dir: String?,
    ) {
        val party = partyService?.getPartyForSession(leader.sessionId)
        val isPartyLeader = party != null && party.leaderSessionId == leader.sessionId
        val partyMemberIds = if (isPartyLeader) {
            party!!.members.map { it.sessionId }.toSet()
        } else {
            emptySet()
        }

        val followers = characterService.charactersInRoom(oldRoomId, leader.realmId)
            .filter {
                it.sessionId != leader.sessionId &&
                    (it.sessionId in partyMemberIds || it.followingSessionId == leader.sessionId)
            }

        for (follower in followers) {
            if (follower.isUnconscious || follower.isDead || follower.smashKnockdownTicks > 0) {
                terminal.sendLineToSession(follower.sessionId, "You are unable to follow ${leader.name}!", MudColorRole.COMBAT_HIT, "room")
                continue
            }
            if (SafeRoomPolicy.isSafeRoom(worldRepository, newRoomId) && combatService.isPlayerInActiveCombat(follower)) {
                terminal.sendLineToSession(follower.sessionId, "You may not enter that room while in combat.", MudColorRole.COMBAT_HIT, "combat")
                continue
            }
            if (follower.inCombat) {
                follower.inCombat = false
                follower.combatTargetInstanceId = null
                follower.combatTargetName = ""
                follower.recordCombatActivity()
                terminal.sendLineToSession(follower.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
            }

            follower.roomId = newRoomId
            follower.isResting = false
            follower.isMeditating = false
            follower.isGuarding = false
            val followerSnapshot = worldNavigationService.enterWorld(follower.sessionId, newRoomId)

            sessionSubscriptionRegistry?.unsubscribe(follower.sessionId, "room:${follower.realmId}:$oldRoomId")
            publishPlayerRoomEvent(oldRoomId, "departed", follower)
            if (!follower.isSneaking) {
                val leaveSegs = if (!dir.isNullOrBlank()) {
                    MessageFormatter.formatPlayerMoveSegments(follower.name, dir, entering = false)
                } else {
                    listOf(follower.name to MudColorRole.MOVEMENT_NAME, " leaves with ${leader.name}." to MudColorRole.MOVEMENT_TEXT)
                }
                for (other in characterService.charactersInRoom(oldRoomId, follower.realmId)) {
                    if (other.sessionId != follower.sessionId) {
                        terminal.sendToSession(other.sessionId, leaveSegs, category = "room")
                    }
                }
            }

            sessionSubscriptionRegistry?.subscribe(follower.sessionId, "room:${follower.realmId}:$newRoomId")
            publishPlayerRoomEvent(newRoomId, "appeared", follower)
            if (!follower.isSneaking) {
                val enterSegs = if (!dir.isNullOrBlank()) {
                    MessageFormatter.formatPlayerMoveSegments(follower.name, dir, entering = true)
                } else {
                    listOf(follower.name to MudColorRole.MOVEMENT_NAME, " arrives with ${leader.name}." to MudColorRole.MOVEMENT_TEXT)
                }
                for (other in characterService.charactersInRoom(newRoomId, follower.realmId)) {
                    if (other.sessionId != follower.sessionId) {
                        terminal.sendToSession(other.sessionId, enterSegs, category = "room")
                    }
                }
            }

            messageBus.publish(
                eventEnvelope {
                    type = "world.snapshot"
                    payload = followerSnapshot.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    scope = "session:${follower.sessionId}"
                },
            )
            roomFormatter.emitRoomLook(follower, forceVerbose = false)
            if (!dir.isNullOrBlank()) {
                monsterAiService?.onPlayerLeftRoom(follower, oldRoomId, newRoomId, dir)
            }
            monsterAiService?.onPlayerEnteredRoom(follower, newRoomId)
            characterService.publishState(follower)
        }

        if (isPartyLeader) {
            partyService?.getPartyForSession(leader.sessionId)?.let { latestParty ->
                partyService.publishPartyState(latestParty)
            }
        }
    }

    private suspend fun handleFollow(player: PlayerCharacter, rawArgs: String) {
        val query = rawArgs.trim()
        if (query.isEmpty() || query.equals("off", ignoreCase = true) || query.equals("stop", ignoreCase = true) || query.equals("none", ignoreCase = true)) {
            if (player.followingSessionId == null) {
                terminal.sendLineToSession(player.sessionId, "You are not following anyone. Usage: follow <player>", MudColorRole.DEFAULT, "system")
            } else {
                val prev = characterService.getCharacter(player.followingSessionId!!)?.name ?: "your leader"
                player.followingSessionId = null
                terminal.sendLineToSession(player.sessionId, "You stop following $prev.", MudColorRole.DEFAULT, "system")
            }
            return
        }
        val target = characterService.charactersInRoom(player.roomId, player.realmId)
            .firstOrNull { it.sessionId != player.sessionId && it.name.startsWith(query, ignoreCase = true) }
        if (target == null) {
            terminal.sendLineToSession(player.sessionId, "You don't see '$query' here to follow.", MudColorRole.DEFAULT, "system")
            return
        }
        player.followingSessionId = target.sessionId
        terminal.sendLineToSession(player.sessionId, "You begin following ${target.name}.", MudColorRole.COMBAT_GOOD, "system")
        terminal.sendLineToSession(target.sessionId, "${player.name} begins following you.", MudColorRole.DEFAULT, "room")
    }

    private suspend fun handleDrag(context: ClientEventContext, player: PlayerCharacter, rawArgs: String) {
        val tokens = rawArgs.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.size < 2) {
            terminal.sendLineToSession(player.sessionId, "Usage: drag <player> <direction>", MudColorRole.DEFAULT, "system")
            return
        }
        val dir = DIRECTION_ALIASES[tokens.last().lowercase()]
        if (dir == null) {
            terminal.sendLineToSession(player.sessionId, "Drag which direction? (n, s, e, w, ne, nw, se, sw, u, d)", MudColorRole.DEFAULT, "system")
            return
        }
        val targetQuery = tokens.dropLast(1).joinToString(" ")
        val target = characterService.charactersInRoom(player.roomId, player.realmId)
            .firstOrNull { it.sessionId != player.sessionId && it.name.startsWith(targetQuery, ignoreCase = true) }
        if (target == null) {
            terminal.sendLineToSession(player.sessionId, "You don't see '$targetQuery' here to drag.", MudColorRole.DEFAULT, "system")
            return
        }
        if (!target.isUnconscious && !target.isDead && !target.isResting) {
            terminal.sendLineToSession(player.sessionId, "${target.name} is standing and refuses to be dragged.", MudColorRole.DEFAULT, "system")
            return
        }
        val oldRoomId = player.roomId
        handleMoveCommand(context, player, dir)
        if (player.roomId != oldRoomId) {
            target.roomId = player.roomId
            worldNavigationService.enterWorld(target.sessionId, player.roomId)
            publishPlayerRoomEvent(oldRoomId, "departed", target)
            publishPlayerRoomEvent(player.roomId, "appeared", target)
            terminal.sendLineToSession(player.sessionId, "You drag ${target.name} along with you ($dir).", MudColorRole.COMBAT_GOOD, "room")
            terminal.sendLineToSession(target.sessionId, "${player.name} drags you $dir!", MudColorRole.DEFAULT, "room")
            characterService.publishState(target)
        }
    }

    private suspend fun handleHome(context: ClientEventContext, player: PlayerCharacter) {
        if (player.inCombat || combatService.isPlayerInActiveCombat(player)) {
            terminal.sendLineToSession(player.sessionId, "You cannot return home while in combat!", MudColorRole.COMBAT_HIT, "combat")
            return
        }
        val oldRoomId = player.roomId
        val homeRoomId = com.mudreimagined.features.character.DefaultCharacterService.SPAWN_ROOM_ID
        val snapshot = worldNavigationService.enterWorld(player.sessionId, homeRoomId)
        player.roomId = snapshot.currentRoomId
        player.isResting = false
        player.isMeditating = false
        player.isGuarding = false
        if (oldRoomId != player.roomId) {
            context.unsubscribe("room:${player.realmId}:$oldRoomId")
            publishPlayerRoomEvent(oldRoomId, "departed", player)
            context.subscribe("room:${player.realmId}:${player.roomId}")
            publishPlayerRoomEvent(player.roomId, "appeared", player)
        }
        context.reply(
            eventEnvelope {
                type = "world.snapshot"
                payload = snapshot.toByteString()
                timestampEpochMs = System.currentTimeMillis()
            },
        )
        terminal.sendLineToSession(player.sessionId, "You return home to Newhaven, Village Entrance.", MudColorRole.SPELL_BENEFICIAL, "room")
        roomFormatter.emitRoomLook(player, forceVerbose = true)
        if (oldRoomId != player.roomId) {
            if (!autoLeavePartyIfNonLeader(player)) {
                propagateFollowers(player, oldRoomId, player.roomId, dir = null)
            }
        }
        characterService.publishState(player)
    }

    private suspend fun handleRoomInfo(player: PlayerCharacter) {
        val room = worldRepository.getRoom(player.roomId)
        if (room == null) {
            terminal.sendLineToSession(player.sessionId, "Room ID: ${player.roomId} (unknown metadata)", MudColorRole.DEFAULT, "system")
            return
        }
        val safeTag = if (SafeRoomPolicy.isSafeRoom(worldRepository, room.id)) "Safe Room" else "Combat Allowed"
        val exitList = room.exits.entries.joinToString(", ") { (d, e) -> "$d->${e.targetRoomId}" }.ifEmpty { "none" }
        terminal.sendLineToSession(
            player.sessionId,
            "Room [${room.id}] ${room.name} | Biome: ${room.biome} | $safeTag | Exits: $exitList",
            MudColorRole.STAT_VALUE,
            "system",
        )
    }

    private suspend fun handleVersion(player: PlayerCharacter) {
        terminal.sendLineToSession(
            player.sessionId,
            "MUD: Reimagined Server v1.0 (Realm: ${player.realmName}) — MajorMUD-faithful engine",
            MudColorRole.ROOM_NAME,
            "system",
        )
    }

    private suspend fun handleClose(player: PlayerCharacter, args: String) {
        val target = args.trim()
        val room = worldRepository.getRoom(player.roomId)
        val hasDoorExit = room?.exits?.values?.any { it.isDoor } == true
        if (hasDoorExit) {
            val label = target.ifEmpty { "the door" }
            terminal.sendLineToSession(player.sessionId, "You pull $label shut.", MudColorRole.DEFAULT, "room")
        } else {
            terminal.sendLineToSession(player.sessionId, "There is nothing open here that needs closing.", MudColorRole.DEFAULT, "room")
        }
    }

    private suspend fun handleLock(player: PlayerCharacter, args: String) {
        val keys = player.inventory.filter { it.template.itemType == ItemType.KEY }
        if (keys.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "You aren't carrying any keys to lock anything.", MudColorRole.DEFAULT, "room")
            return
        }
        val room = worldRepository.getRoom(player.roomId)
        val hasDoor = room?.exits?.values?.any { it.isDoor } == true
        if (!hasDoor) {
            terminal.sendLineToSession(player.sessionId, "There is no lockable door here.", MudColorRole.DEFAULT, "room")
            return
        }
        val target = args.trim().ifEmpty { "the door" }
        terminal.sendLineToSession(player.sessionId, "You turn ${keys.first().template.name} in $target.", MudColorRole.STAT_VALUE, "room")
    }

    private suspend fun handleGoOrTextExit(context: ClientEventContext, player: PlayerCharacter, verb: String, rawArgs: String) {
        val query = rawArgs.trim().lowercase()
        val targetDir = DIRECTION_ALIASES[query]
        if (targetDir != null) {
            handleMoveCommand(context, player, targetDir)
            return
        }
        val room = worldRepository.getRoom(player.roomId)
        if (room != null && query.isNotEmpty()) {
            val matchedExit = room.exits.entries.firstOrNull { (dirKey, exit) ->
                dirKey.equals(query, ignoreCase = true) ||
                    (worldRepository.getRoom(exit.targetRoomId)?.name?.contains(query, ignoreCase = true) == true)
            }
            if (matchedExit != null) {
                handleMoveCommand(context, player, matchedExit.key)
                return
            }
            val matchedSecret = roomSecretsService.getHiddenExitsForRoom(player.roomId).firstOrNull { h ->
                roomSecretsService.isRevealed(player.sessionId, player.roomId, h.direction) && (
                    h.direction.equals(query, ignoreCase = true) ||
                        h.unlockKind.equals(query, ignoreCase = true) ||
                        (worldRepository.getRoom(h.targetRoomId)?.name?.contains(query, ignoreCase = true) == true)
                    )
            }
            if (matchedSecret != null) {
                handleMoveCommand(context, player, matchedSecret.direction)
                return
            }
        }
        val prompt = if (verb == "go" || verb == "enter") {
            "Go which direction? (n, s, e, w, ne, nw, se, sw, u, d)"
        } else {
            "You cannot $verb '${rawArgs.ifBlank { "there" }}' from here."
        }
        terminal.sendLineToSession(player.sessionId, prompt, MudColorRole.DEFAULT, "system")
    }

    private suspend fun handleGuard(player: PlayerCharacter) {
        player.isGuarding = !player.isGuarding
        if (player.isGuarding) {
            player.isResting = false
            player.isMeditating = false
        }
        terminal.sendLineToSession(
            player.sessionId,
            if (player.isGuarding) "You brace yourself and assume a defensive guard stance." else "You lower your guard.",
            MudColorRole.STAT_VALUE,
            "combat",
        )
        characterService.publishState(player)
    }

    private suspend fun handleRob(player: PlayerCharacter, rawArgs: String) {
        val targetQuery = rawArgs.trim()
        if (targetQuery.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "Rob whom? Usage: rob <target>", MudColorRole.DEFAULT, "system")
            return
        }
        val thievery = CharacterFormulas.calculateThievery(player, player.effectiveStats())
        if (thievery <= 0 && !player.charClass.hasClassStealth) {
            terminal.sendLineToSession(player.sessionId, "You lack the sleight of hand to rob anyone.", MudColorRole.COMBAT_HIT, "system")
            return
        }
        val mob = monsterService.findMonsterInRoom(player.roomId, targetQuery)
        if (mob != null) {
            val roll = kotlin.random.Random.nextInt(1, 101)
            val chance = (25 + thievery / 2 - mob.level * 3).coerceIn(5, 85)
            if (roll <= chance) {
                val stolen = kotlin.random.Random.nextLong(1L, (mob.level * 5L).coerceAtLeast(3L))
                player.totalCopper += stolen
                terminal.sendLineToSession(player.sessionId, "You deftly lift $stolen copper from ${mob.name}!", MudColorRole.COMBAT_GOOD, "loot")
                characterService.publishState(player)
            } else {
                terminal.sendLineToSession(player.sessionId, "${mob.name} catches your hand in the act!", MudColorRole.COMBAT_HIT, "combat")
                combatService.engageTarget(player, mob.name, PendingCombatAction.ATTACK)
            }
            return
        }
        val other = characterService.charactersInRoom(player.roomId, player.realmId)
            .firstOrNull { it.sessionId != player.sessionId && it.name.startsWith(targetQuery, ignoreCase = true) }
        if (other != null) {
            terminal.sendLineToSession(player.sessionId, "You eye ${other.name}'s pockets, but stealing from fellow adventurers is forbidden in this realm.", MudColorRole.DEFAULT, "system")
            return
        }
        terminal.sendLineToSession(player.sessionId, "You don't see '$targetQuery' here to rob.", MudColorRole.DEFAULT, "system")
    }

    private suspend fun handlePurge(player: PlayerCharacter, rawArgs: String) {
        val query = rawArgs.trim()
        if (player.activeSpells.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "You have no active spell effects to purge.", MudColorRole.DEFAULT, "spell")
            return
        }
        if (query.isEmpty() || query.equals("all", ignoreCase = true)) {
            val count = player.activeSpells.size
            player.activeSpells.clear()
            terminal.sendLineToSession(player.sessionId, "You purge $count active spell effect(s) from yourself.", MudColorRole.SPELL_BENEFICIAL, "spell")
            characterService.publishState(player)
            return
        }
        val removed = player.activeSpells.removeIf { it.name.contains(query, ignoreCase = true) }
        if (removed) {
            terminal.sendLineToSession(player.sessionId, "You dispel '$query' from yourself.", MudColorRole.SPELL_BENEFICIAL, "spell")
            characterService.publishState(player)
        } else {
            terminal.sendLineToSession(player.sessionId, "No active spell matching '$query' was found.", MudColorRole.DEFAULT, "spell")
        }
    }

    private suspend fun handleShareCoins(player: PlayerCharacter, rawArgs: String) {
        val trimmed = rawArgs.trim()
        val withIdx = trimmed.lowercase().indexOf(" with ")
        val coinPart = if (withIdx > 0) trimmed.substring(0, withIdx).trim() else trimmed
        val coinQuery = CurrencyHelper.parseCoinCommand(coinPart, allowPlainNumber = true)
        if (coinQuery == null) {
            terminal.sendLineToSession(player.sessionId, "Usage: share <amount [copper|silver|gold|platinum|runic|iridium] | coins>", MudColorRole.DEFAULT, "loot")
            return
        }
        val amount = resolveHeldCoinAmount(player.totalCopper, coinQuery)
        if (amount <= 0L || player.totalCopper < amount) {
            terminal.sendLineToSession(
                player.sessionId,
                "You don't have ${CurrencyHelper.breakdown(amount.coerceAtLeast(0L)).formatText()} to share.",
                MudColorRole.COMBAT_HIT,
                "loot",
            )
            return
        }
        val peers = characterService.charactersInRoom(player.roomId, player.realmId)
            .filter { it.sessionId != player.sessionId }
        if (peers.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "There is no one else here to share coins with.", MudColorRole.DEFAULT, "loot")
            return
        }
        val totalRecipients = peers.size + 1
        val each = amount / totalRecipients
        if (each <= 0L) {
            terminal.sendLineToSession(
                player.sessionId,
                "${CurrencyHelper.breakdown(amount).formatText()} is too small to split among $totalRecipients adventurers.",
                MudColorRole.DEFAULT,
                "loot",
            )
            return
        }
        val distributed = each * peers.size
        player.totalCopper -= distributed
        val eachText = CurrencyHelper.breakdown(each).formatText()
        val keptText = CurrencyHelper.breakdown(amount - distributed).formatText()
        for (peer in peers) {
            peer.totalCopper += each
            terminal.sendLineToSession(peer.sessionId, "${player.name} shares $eachText with you.", MudColorRole.COMBAT_GOOD, "loot")
            characterService.persistPlayerState(peer)
            characterService.publishState(peer)
        }
        terminal.sendLineToSession(player.sessionId, "You share $eachText each with ${peers.size} adventurer(s) (keeping $keptText).", MudColorRole.COMBAT_GOOD, "loot")
        characterService.persistPlayerState(player)
        characterService.publishState(player)
    }

    private suspend fun handleGangShopCommand(player: PlayerCharacter, verb: String, args: String) {
        terminal.sendLineToSession(
            player.sessionId,
            "You are not standing in a gang-owned shop (cannot '$verb'${if (args.isNotBlank()) " '$args'" else ""}).",
            MudColorRole.DEFAULT,
            "system",
        )
    }

    private suspend fun handleGreet(player: PlayerCharacter, rawArgs: String) {
        val query = rawArgs.trim()
        if (query.isNotEmpty()) {
            val mob = monsterService.findMonsterInRoom(player.roomId, query)
            if (mob != null) {
                if (mob.hostile) {
                    terminal.sendLineToSession(player.sessionId, "${mob.name} snarls at your greeting!", MudColorRole.MONSTER_HOSTILE, "room")
                } else {
                    terminal.sendLineToSession(player.sessionId, "${mob.name} nods in greeting. (Try 'ask ${mob.name} <topic>' or 'quests'.)", MudColorRole.MONSTER_PEACEFUL, "room")
                }
                return
            }
        }
        handleSocial(player, "wave", rawArgs)
    }

    private suspend fun handleAsk(player: PlayerCharacter, rawArgs: String) {
        val tokens = rawArgs.trim().split(Regex("\\s+"), limit = 2)
        if (tokens.isEmpty() || tokens[0].isBlank()) {
            terminal.sendLineToSession(player.sessionId, "Usage: ask <npc> [topic]", MudColorRole.DEFAULT, "system")
            return
        }
        val mob = monsterService.findMonsterInRoom(player.roomId, tokens[0])
        if (mob == null) {
            terminal.sendLineToSession(player.sessionId, "You don't see '${tokens[0]}' here to ask.", MudColorRole.DEFAULT, "system")
            return
        }
        val topic = tokens.getOrElse(1) { "rumors" }.ifBlank { "rumors" }
        if (mob.hostile) {
            terminal.sendLineToSession(player.sessionId, "${mob.name} ignores your question about '$topic' and glares menacingly!", MudColorRole.MONSTER_HOSTILE, "room")
        } else {
            terminal.sendLineToSession(player.sessionId, "${mob.name} considers your question about '$topic', but has nothing further to share right now.", MudColorRole.MONSTER_PEACEFUL, "room")
        }
    }

    private suspend fun handleAction(player: PlayerCharacter, rawArgs: String) {
        val trimmed = rawArgs.trim()
        if (trimmed.isEmpty()) {
            val allEmotes = MudDescriptionHelper.SOCIALS.keys.sorted().joinToString(", ")
            terminal.sendLineToSession(player.sessionId, "Available social actions: $allEmotes", MudColorRole.STAT_VALUE, "system")
            return
        }
        val parts = trimmed.split(Regex("\\s+"), limit = 2)
        val emote = parts[0].lowercase()
        val target = parts.getOrElse(1) { "" }
        if (MudDescriptionHelper.SOCIALS.containsKey(emote)) {
            handleSocial(player, emote, target)
        } else {
            terminal.sendLineToSession(player.sessionId, "Unknown action '$emote'. Type 'action' with no arguments to list emotes.", MudColorRole.DEFAULT, "system")
        }
    }

    private suspend fun handleForgive(player: PlayerCharacter, rawArgs: String) {
        val targetName = rawArgs.trim()
        if (targetName.isEmpty()) {
            terminal.sendLineToSession(player.sessionId, "Usage: forgive <player>", MudColorRole.DEFAULT, "system")
            return
        }
        val target = characterService.charactersInRealm(player.realmId)
            .firstOrNull { it.sessionId != player.sessionId && it.name.startsWith(targetName, ignoreCase = true) }
        if (target == null) {
            terminal.sendLineToSession(player.sessionId, "No adventurer named '$targetName' is online in this realm.", MudColorRole.DEFAULT, "system")
            return
        }
        terminal.sendLineToSession(player.sessionId, "You forgive ${target.name} for past transgressions.", MudColorRole.COMBAT_GOOD, "system")
        terminal.sendLineToSession(target.sessionId, "${player.name} has forgiven you.", MudColorRole.COMBAT_GOOD, "system")
    }

    private suspend fun handleSetPreference(player: PlayerCharacter, rawArgs: String) {
        val tokens = rawArgs.trim().split(Regex("\\s+"), limit = 2)
        if (tokens.isEmpty() || tokens[0].isBlank()) {
            val current = if (player.preferences.isEmpty()) {
                "brief=${if (player.briefMode) "on" else "off"}"
            } else {
                "brief=${if (player.briefMode) "on" else "off"}, " +
                    player.preferences.entries.sortedBy { it.key }.joinToString(", ") { "${it.key}=${it.value}" }
            }
            terminal.sendLineToSession(player.sessionId, "Preferences: $current", MudColorRole.STAT_VALUE, "system")
            terminal.sendLineToSession(player.sessionId, "Usage: set <talk|receive|warning|gang|suicide|keep|mineps|look|brief|statline> <value>", MudColorRole.DEFAULT, "system")
            return
        }
        val key = tokens[0].lowercase()
        val value = tokens.getOrElse(1) { "" }.trim()
        val allowedKeys = setOf("talk", "receive", "warning", "gang", "suicide", "keep", "mineps", "look", "brief", "style", "palette", "statline")
        if (key !in allowedKeys) {
            terminal.sendLineToSession(player.sessionId, "Unknown setting '$key'. Valid settings: ${allowedKeys.sorted().joinToString(", ")}", MudColorRole.DEFAULT, "system")
            return
        }
        if (value.isEmpty()) {
            val existing = if (key == "brief") (if (player.briefMode) "on" else "off") else player.preferences[key] ?: "(default)"
            terminal.sendLineToSession(player.sessionId, "Setting '$key' is currently: $existing", MudColorRole.STAT_VALUE, "system")
            return
        }
        if (key == "brief" || key == "look") {
            player.briefMode = value.equals("on", ignoreCase = true) || value.equals("brief", ignoreCase = true) || value.equals("true", ignoreCase = true)
        }
        player.preferences[key] = value
        terminal.sendLineToSession(player.sessionId, "Set '$key' to '$value'.", MudColorRole.COMBAT_GOOD, "system")
    }

    private suspend fun handleAlias(sessionId: String, args: String) {
        if (args.isBlank()) {
            handleAliasesList(sessionId)
            return
        }
        val parts = args.split(Regex("\\s+"), limit = 2)
        if (parts.size < 2 || parts[1].isBlank()) {
            terminal.sendLineToSession(sessionId, "Usage: alias <name> <expansion>", MudColorRole.DEFAULT, "system")
            return
        }
        playerAliasService.setAlias(sessionId, parts[0], parts[1])
            .onSuccess { (name, expansion) ->
                terminal.sendLineToSession(sessionId, "Alias set: $name -> $expansion", MudColorRole.STAT_VALUE, "system")
            }
            .onFailure { err ->
                terminal.sendLineToSession(sessionId, err.message ?: "Unable to set alias.", MudColorRole.COMBAT_HIT, "system")
            }
    }

    private suspend fun handleUnalias(sessionId: String, args: String) {
        val name = args.trim()
        if (name.isEmpty()) {
            terminal.sendLineToSession(sessionId, "Usage: unalias <name>", MudColorRole.DEFAULT, "system")
            return
        }
        if (playerAliasService.removeAlias(sessionId, name)) {
            terminal.sendLineToSession(sessionId, "Alias '$name' removed.", MudColorRole.STAT_VALUE, "system")
        } else {
            terminal.sendLineToSession(sessionId, "No alias named '$name' is defined.", MudColorRole.DEFAULT, "system")
        }
    }

    private suspend fun handleAliasesList(sessionId: String) {
        val aliases = playerAliasService.listAliases(sessionId)
        if (aliases.isEmpty()) {
            terminal.sendLineToSession(sessionId, "No aliases defined. Usage: alias <name> <expansion>", MudColorRole.DEFAULT, "system")
            return
        }
        terminal.sendLineToSession(sessionId, "=== Personal Aliases (${aliases.size}) ===", MudColorRole.ROOM_NAME, "system")
        for ((name, expansion) in aliases) {
            terminal.sendLineToSession(sessionId, "  ${name.padEnd(12)} -> $expansion", MudColorRole.STAT_VALUE, "system")
        }
    }

    private suspend fun handleQueueCommand(sessionId: String, args: String) {
        if (args.equals("clear", ignoreCase = true)) {
            commandQueueService.clearSession(sessionId)
            terminal.sendLineToSession(sessionId, "Command queue cleared.", MudColorRole.STAT_VALUE, "system")
            return
        }
        val pending = commandQueueService.peekAll(sessionId)
        if (pending.isEmpty()) {
            terminal.sendLineToSession(sessionId, "Command queue is empty.", MudColorRole.DEFAULT, "system")
        } else {
            terminal.sendLineToSession(sessionId, "Queued (${pending.size}): ${pending.joinToString("; ")}", MudColorRole.STAT_VALUE, "system")
        }
    }

    private suspend fun publishPlayerRoomEvent(roomId: String, action: String, player: PlayerCharacter) {
        val payload = roomActorEvent {
            this.roomId = roomId
            this.action = action
            actorType = "player"
            instanceId = player.sessionId
            name = player.name
            hostile = false
            artKey = "player_hero"
            currentHp = player.currentHp
            maxHp = player.maxHp
            alignment = 4
            level = player.level
        }
        messageBus.publish(
            eventEnvelope {
                type = "room.actor"
                this.payload = payload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "room:${player.realmId}:$roomId"
            },
        )
    }
}
