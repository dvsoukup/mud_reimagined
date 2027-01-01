package com.mudreimagined.features.admin.sysop

import com.mudreimagined.features.character.CharacterCatalogRepository
import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.ClassDefinition
import com.mudreimagined.features.character.PendingCombatAction
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.character.PrimaryStats
import com.mudreimagined.features.character.RaceDefinition
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.RoomFormatter
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemTemplate
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.MagerySchool
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.features.magic.SpellDefinition
import com.mudreimagined.features.messages.MessageCatalogRepository
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.quests.PlayerObjectiveProgress
import com.mudreimagined.features.quests.PlayerQuestProgress
import com.mudreimagined.features.quests.QuestRepository
import com.mudreimagined.features.quests.QuestService
import com.mudreimagined.features.quests.QuestStatus
import com.mudreimagined.features.realm.RealmService
import com.mudreimagined.features.social.gang.GangRepository
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.WorldNavigationService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.features.world.tick.RoomResetService
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.styledSegmentProto
import com.mudreimagined.protocol.terminalOutputEvent
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.MessageBus
import com.mudreimagined.shared.config.ServerConfig
import java.time.Instant
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.random.Random

/**
 * Domain service executing the full F-022 Sysop / Admin command suite with strict server-side
 * RBAC enforcement via [SysopAuthorizationService] and structured audit logging via [SysopAuditRepository].
 *
 * Supported command categories:
 * - **World & Navigation:** `teleport`/`goto`, `summon`, `where`, `roominfo`
 * - **Spawning & World Control:** `spawn`, `despawn`/`slay`, `createitem`/`giveitem`/`grantitem`,
 *   `boardreset`/`resetroom`, `reloadcontent`
 * - **Inspection & Character Modification:** `inspect`/`stat`, `setstat`, `heal`, `grantspell`
 * - **Account & Player Moderation:** `kick`, `mute`/`unmute`, `ban`/`unban`, `broadcast`/`sysannounce`, `auditlog`
 */
class SysopCommandService(
    private val authorizationService: SysopAuthorizationService,
    private val auditRepository: SysopAuditRepository,
    private val characterService: CharacterService,
    private val worldNavigationService: WorldNavigationService,
    private val worldRepository: WorldRepository,
    private val monsterService: MonsterService,
    private val itemCatalog: ItemCatalogRepository,
    private val groundRepository: RoomGroundRepository,
    private val spellCatalog: SpellCatalogRepository,
    private val terminal: TerminalEmitter,
    private val messageBus: MessageBus,
    private val roomFormatter: RoomFormatter? = null,
    private val roomResetService: RoomResetService? = null,
    private val realmService: RealmService? = null,
    private val messageCatalog: MessageCatalogRepository? = null,
    private val characterCatalog: CharacterCatalogRepository? = null,
    private val gangRepository: GangRepository? = null,
    private val questService: QuestService? = null,
    private val questRepository: QuestRepository? = null,
    private val serverConfig: ServerConfig? = null,
) {
    private val moderationByPlayerName = ConcurrentHashMap<String, PlayerModerationState>()
    private val bannedAccountIds = ConcurrentHashMap<UUID, PlayerModerationState>()
    private val arenaCombatModeFlag = AtomicBoolean(false)

    val isArenaCombatMode: Boolean get() = arenaCombatModeFlag.get()

    /**
     * Parses and executes a sysop command string entered after `sys` / `sysop`.
     *
     * @param context Client session event context for room subscription updates.
     * @param actor Invoking player character.
     * @param rawArgs Subcommand and arguments following the `sys` / `sysop` verb.
     * @return [SysopCommandResult] describing authorization, execution outcome, emitted lines, and audit entry.
     */
    suspend fun execute(
        context: ClientEventContext,
        actor: PlayerCharacter,
        rawArgs: String,
    ): SysopCommandResult {
        val trimmed = rawArgs.trim()
        if (trimmed.isEmpty() || trimmed.equals("help", ignoreCase = true) || trimmed == "?") {
            return handleHelp(actor)
        }

        val parts = trimmed.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        val subcommand = parts[0].lowercase()
        val subArgs = parts.getOrElse(1) { "" }.trim()

        return when (subcommand) {
            "teleport", "goto", "go" -> handleTeleport(context, actor, subArgs, subcommand)
            "summon" -> handleSummon(actor, subArgs)
            "where" -> handleWhere(actor, subArgs)
            "roominfo" -> handleRoomInfo(actor, subArgs)
            "map" -> handleMap(actor)
            "spawn" -> handleSpawn(actor, subArgs)
            "despawn" -> handleDespawnOrSlay(actor, subArgs, slay = false)
            "slay" -> handleDespawnOrSlay(actor, subArgs, slay = true)
            "createitem" -> handleCreateItem(actor, subArgs)
            "giveitem", "grantitem" -> handleGiveItem(actor, subArgs, subcommand)
            "destroyitm", "destroyitem" -> handleDestroyItem(actor, subArgs)
            "boardreset", "resetroom" -> handleResetRoom(actor, subArgs, subcommand)
            "reset" -> handleReset(actor, subArgs)
            "board" -> handleBoard(actor, subArgs)
            "cleanup" -> handleCleanup(actor)
            "reloadcontent", "reloaddata", "reload" -> handleReloadContent(actor)
            "inspect", "stat", "status" -> handleInspectOrStatus(actor, subArgs, subcommand)
            "setstat" -> handleSetStat(actor, subArgs)
            "setlevel" -> handleSetLevel(actor, subArgs)
            "setrace" -> handleSetRace(actor, subArgs)
            "setclass" -> handleSetClass(actor, subArgs)
            "heal" -> handleHeal(actor, subArgs)
            "grantspell" -> handleGrantSpell(actor, subArgs)
            "invis", "invisible" -> handleInvisible(actor, subArgs)
            "lightning" -> handleLightning(actor, subArgs)
            "jail" -> handleJail(actor, subArgs)
            "pardon" -> handlePardon(actor, subArgs)
            "god" -> handleGod(context, actor, subArgs)
            "list" -> handleList(actor, subArgs)
            "report" -> handleReport(actor, subArgs)
            "buffers" -> handleBuffers(actor, subArgs)
            "diag", "diagnostics" -> handleDiagnostics(actor)
            "configure" -> handleConfigure(actor)
            "arena" -> handleArena(actor, subArgs)
            "access" -> handleAccess(actor, subArgs)
            "quest" -> handleQuest(actor, subArgs)
            "disband" -> handleDisbandGang(actor, subArgs)
            "kick" -> handleKick(actor, subArgs)
            "mute" -> handleMute(actor, subArgs, mute = true)
            "unmute" -> handleMute(actor, subArgs, mute = false)
            "ban" -> handleBan(actor, subArgs, ban = true)
            "unban" -> handleBan(actor, subArgs, ban = false)
            "broadcast", "sysannounce" -> handleBroadcast(actor, subArgs, subcommand)
            "auditlog" -> handleAuditLog(actor, subArgs)
            else -> {
                val role = authorizationService.resolveRole(actor)
                if (role == SysopRole.NONE) {
                    val denied = authorizationService.requirePermission(
                        actor = actor,
                        permission = SysopPermission.WHERE,
                        command = subcommand,
                        arguments = subArgs,
                    ) as SysopAuthorizationResult.Denied
                    emitLines(actor.sessionId, listOf(denied.reason), MudColorRole.COMBAT_HIT)
                    SysopCommandResult(
                        success = false,
                        authorized = false,
                        message = denied.reason,
                        auditEntry = denied.auditEntry,
                    )
                } else {
                    val msg = "Unknown sysop command '$subcommand'. Type 'sys help' for available commands."
                    emitLines(actor.sessionId, listOf(msg), MudColorRole.DEFAULT)
                    SysopCommandResult(success = false, authorized = true, message = msg)
                }
            }
        }
    }

    /**
     * Returns whether a player with [playerName] is currently muted.
     */
    fun isMuted(playerName: String): Boolean =
        moderationByPlayerName[normalizeKey(playerName)]?.isMuted == true

    /**
     * Returns whether a player with [playerName] is currently banned.
     */
    fun isBanned(playerName: String): Boolean =
        moderationByPlayerName[normalizeKey(playerName)]?.isBanned == true

    /**
     * Returns whether an account with [accountId] is currently banned.
     */
    fun isAccountBanned(accountId: UUID): Boolean =
        bannedAccountIds[accountId]?.isBanned == true

    /**
     * Returns the current [PlayerModerationState] for [playerName], or `null` if none recorded.
     */
    fun getModerationState(playerName: String): PlayerModerationState? =
        moderationByPlayerName[normalizeKey(playerName)]

    // =========================================================================
    // Help
    // =========================================================================

    private suspend fun handleHelp(actor: PlayerCharacter): SysopCommandResult {
        val role = authorizationService.resolveRole(actor)
        if (role == SysopRole.NONE) {
            val denied = authorizationService.requirePermission(
                actor = actor,
                permission = SysopPermission.WHERE,
                command = "help",
                arguments = "",
            ) as SysopAuthorizationResult.Denied
            emitLines(actor.sessionId, listOf(denied.reason), MudColorRole.COMBAT_HIT)
            return SysopCommandResult(
                success = false,
                authorized = false,
                message = denied.reason,
                auditEntry = denied.auditEntry,
            )
        }

        val lines = listOf(
            "=== Sysop Commands (Role: ${role.displayName}) ===",
            "Navigation: sys goto/go <roomId|location|player> | sys teleport [player] <roomId> | sys summon <player> | sys where <query> | sys roominfo [roomId] | sys map",
            "World:      sys spawn <id|name> [name] [hostile] | sys despawn/slay <mob> | sys reset <room|area> | sys cleanup | sys reloaddata | sys arena [status|normal|combat] | sys board reset confirm",
            "Items:      sys giveitem [player] <itemId|name> [qty] | sys createitem <itemId|name> [room|player] | sys destroyitm <itemId|name>",
            "Character:  sys status/inspect [player|room <id>] | sys setlevel [player] <n> | sys setrace [player] <race> | sys setclass [player] <class> | sys setstat <player> <stat> <val> | sys heal [player] | sys grantspell [player] <spell|all> | sys invis [full|noaggro|off] | sys god <player> <cmd> | sys quest <player> [quest] [complete|reset]",
            "Info/Admin: sys list <users|evil|gang|limited|items|spells|rooms> | sys report <users|summary> | sys buffers [clear|save] | sys diag | sys configure | sys access <player> <role> | sys disband <gang>",
            "Moderation: sys lightning <player> | sys jail <player> | sys pardon <player> | sys kick/mute/unmute/ban/unban <player> [reason] | sys broadcast <msg> | sys auditlog [count]",
        )
        emitLines(actor.sessionId, lines, MudColorRole.STAT_VALUE)
        return SysopCommandResult(success = true, message = lines.first(), lines = lines)
    }

    // =========================================================================
    // World & Navigation Commands
    // =========================================================================

    private suspend fun handleTeleport(
        context: ClientEventContext,
        actor: PlayerCharacter,
        args: String,
        cmdName: String = "teleport",
    ): SysopCommandResult = authorized(actor, SysopPermission.TELEPORT, cmdName, args) { role ->
        val trimmed = args.trim()
        if (trimmed.isEmpty()) {
            if (cmdName == "goto" || cmdName == "go") {
                val names = NAMED_GOTO_LOCATIONS.keys.sorted().joinToString(", ")
                return@authorized succeed(
                    actor,
                    role,
                    SysopPermission.TELEPORT,
                    cmdName,
                    args,
                    "GOTO locations: $names (or <roomId>, <map,room>, <player>, or room name)",
                )
            }
            return@authorized fail(
                actor,
                role,
                SysopPermission.TELEPORT,
                cmdName,
                args,
                "Usage: sys $cmdName <roomId|location|player> OR sys teleport <player> <roomId|location>",
            )
        }

        val tokens = trimmed.split(WHITESPACE_REGEX).filter { it.isNotBlank() }

        // Check if first token is an online player AND there is a second token (teleport <player> <dest>)
        val firstAsPlayer = if (tokens.size >= MIN_SPLIT_TOKENS) characterService.findByName(tokens[0]) else null
        val (target, destQuery) = if (firstAsPlayer != null && tokens.size >= MIN_SPLIT_TOKENS && cmdName == "teleport") {
            firstAsPlayer to tokens.drop(1).joinToString(" ")
        } else if (tokens.size == MAX_TELEPORT_TOKENS && cmdName == "teleport" && resolveRoomDestination(trimmed) == null) {
            val found = characterService.findByName(tokens[0])
                ?: return@authorized fail(
                    actor,
                    role,
                    SysopPermission.TELEPORT,
                    cmdName,
                    args,
                    "Player '${tokens[0]}' not found online.",
                )
            found to tokens[1]
        } else {
            actor to trimmed
        }

        val room = resolveRoomDestination(destQuery)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.TELEPORT,
                cmdName,
                args,
                "Room '$destQuery' does not exist.",
            )

        val oldRoomId = target.roomId
        movePlayerToRoom(target, room.id, if (target.sessionId == actor.sessionId) context else null)

        val msg = if (target.sessionId == actor.sessionId) {
            "Teleported from $oldRoomId to ${room.name} [${room.id}]."
        } else {
            terminal.sendLineToSession(
                target.sessionId,
                "You are whisked away to ${room.name} [${room.id}] by ${actor.name}.",
                MudColorRole.SPELL_BENEFICIAL,
                SYSOP_CATEGORY,
            )
            "Teleported ${target.name} from $oldRoomId to ${room.name} [${room.id}]."
        }
        succeed(actor, role, SysopPermission.TELEPORT, cmdName, args, msg)
    }

    private fun resolveRoomDestination(query: String): RoomData? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        // 1. Direct room ID (e.g. "1/224") or comma format (e.g. "1,224")
        val normalizedId = trimmed.replace(',', '/')
        worldRepository.getRoom(normalizedId)?.let { return it }
        // 2. Named GOTO location keywords
        NAMED_GOTO_LOCATIONS[trimmed.uppercase()]?.let { roomId ->
            worldRepository.getRoom(roomId)?.let { return it }
        }
        // 3. Online player name (goto <player>)
        characterService.findByName(trimmed)?.let { player ->
            worldRepository.getRoom(player.roomId)?.let { return it }
        }
        // 4. Loose room name match (exact, then prefix, then substring)
        val allRooms = worldRepository.allRooms()
        return allRooms.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
            ?: allRooms.firstOrNull { it.name.startsWith(trimmed, ignoreCase = true) }
            ?: allRooms.firstOrNull { it.name.contains(trimmed, ignoreCase = true) }
    }

    private suspend fun handleSummon(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.SUMMON, "summon", args) { role ->
        if (args.isBlank()) {
            return@authorized fail(actor, role, SysopPermission.SUMMON, "summon", args, "Usage: sys summon <player>")
        }
        val target = characterService.findByName(args)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.SUMMON,
                "summon",
                args,
                "Player '$args' not found online.",
            )

        val destRoom = worldRepository.getRoom(actor.roomId)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.SUMMON,
                "summon",
                args,
                "Your current room '${actor.roomId}' is not valid.",
            )

        val oldRoomId = target.roomId
        movePlayerToRoom(target, destRoom.id, context = null)
        terminal.sendLineToSession(
            target.sessionId,
            "You have been summoned to ${destRoom.name} [${destRoom.id}] by ${actor.name}.",
            MudColorRole.SPELL_BENEFICIAL,
            SYSOP_CATEGORY,
        )
        succeed(
            actor,
            role,
            SysopPermission.SUMMON,
            "summon",
            args,
            "Summoned ${target.name} from $oldRoomId to ${destRoom.name} [${destRoom.id}].",
        )
    }

    private suspend fun handleWhere(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.WHERE, "where", args) { role ->
        if (args.isBlank()) {
            return@authorized fail(actor, role, SysopPermission.WHERE, "where", args, "Usage: sys where <playerOrMobName>")
        }
        val query = args.lowercase()
        val matchingPlayers = characterService.allCharacters()
            .filter { it.name.lowercase().contains(query) }
        val matchingMobs = monsterService.getAllActiveMonsters()
            .filter { it.name.lowercase().contains(query) || it.instanceId.equals(args, ignoreCase = true) }

        if (matchingPlayers.isEmpty() && matchingMobs.isEmpty()) {
            val msg = "No online players or active monsters matched '$args'."
            return@authorized succeed(actor, role, SysopPermission.WHERE, "where", args, msg)
        }

        val lines = mutableListOf("=== Where '$args' ===")
        for (p in matchingPlayers) {
            val roomName = worldRepository.getRoom(p.roomId)?.name ?: "Unknown"
            lines += "Player: ${p.name} (Lvl ${p.level}) @ ${p.roomId} [$roomName] HP=${p.currentHp}/${p.maxHp}"
        }
        for (m in matchingMobs.take(MAX_WHERE_RESULTS)) {
            val roomName = worldRepository.getRoom(m.roomId)?.name ?: "Unknown"
            lines += "Mob: ${m.name} (id=${m.instanceId}, tpl=${m.templateId}, Lvl ${m.level}) @ ${m.roomId} [$roomName] HP=${m.currentHp}/${m.maxHp}"
        }
        succeed(actor, role, SysopPermission.WHERE, "where", args, lines.first(), lines)
    }

    private suspend fun handleRoomInfo(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.ROOM_INFO, "roominfo", args) { role ->
        val roomId = args.ifBlank { actor.roomId }
        val room = worldRepository.getRoom(roomId)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.ROOM_INFO,
                "roominfo",
                args,
                "Room '$roomId' does not exist.",
            )

        val players = characterService.charactersInRoom(room.id)
        val monsters = monsterService.getMonstersInRoom(room.id)
        val ground = groundRepository.get(room.id)
        val groundItems = ground?.let { synchronized(it) { it.items.toList() } }.orEmpty()
        val groundCopper = ground?.let { synchronized(it) { it.copper } } ?: 0L

        val exitsSummary = if (room.exits.isEmpty()) {
            "none"
        } else {
            room.exits.values.joinToString(", ") { ex ->
                val doorTag = if (ex.isDoor) " (door)" else ""
                "${ex.direction}->${ex.targetRoomId}$doorTag"
            }
        }
        val staticSpawns = if (room.entities.isEmpty()) {
            "none"
        } else {
            room.entities.joinToString(", ") { "${it.name}(#${it.entityId})" }
        }
        val activeMobs = if (monsters.isEmpty()) {
            "none"
        } else {
            monsters.joinToString(", ") { "${it.name}[${it.instanceId}] HP=${it.currentHp}/${it.maxHp}" }
        }
        val playerList = if (players.isEmpty()) "none" else players.joinToString(", ") { it.name }
        val groundSummary = if (groundItems.isEmpty() && groundCopper == 0L) {
            "none"
        } else {
            val itemNames = groundItems.joinToString(", ") { "${it.template.name}(#${it.template.id})" }
            val coinText = if (groundCopper > 0L) "${CurrencyHelper.breakdown(groundCopper).formatShort()}" else ""
            listOf(itemNames, coinText).filter { it.isNotBlank() }.joinToString("; ")
        }

        val lines = listOf(
            "=== Room Info: ${room.name} [${room.id}] ===",
            "Map: ${room.mapNumber} | Room#: ${room.roomNumber} | Biome: ${room.biome} | Light: ${room.light} | ShopId: ${room.shopId} | NpcId: ${room.npcId}",
            "Exits: $exitsSummary",
            "Static Spawns: $staticSpawns",
            "Active Mobs (${monsters.size}): $activeMobs",
            "Players (${players.size}): $playerList",
            "Ground: $groundSummary",
        )
        succeed(actor, role, SysopPermission.ROOM_INFO, "roominfo", args, lines.first(), lines)
    }

    // =========================================================================
    // Spawning & World Control Commands
    // =========================================================================

    private suspend fun handleSpawn(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.SPAWN_MOB, "spawn", args) { role ->
        if (args.isBlank()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.SPAWN_MOB,
                "spawn",
                args,
                "Usage: sys spawn <templateId> [name] [hostile|peaceful] OR sys spawn <monsterName>",
            )
        }

        val tokens = args.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        val parsedId = tokens[0].toIntOrNull()
        val templateId: Int
        val mobName: String
        var hostile = true

        if (parsedId != null) {
            templateId = parsedId
            val remaining = tokens.drop(1)
            val lastToken = remaining.lastOrNull()?.lowercase()
            val nameTokens = when (lastToken) {
                "hostile", "true" -> {
                    hostile = true
                    remaining.dropLast(1)
                }
                "peaceful", "friendly", "false" -> {
                    hostile = false
                    remaining.dropLast(1)
                }
                else -> remaining
            }
            mobName = nameTokens.joinToString(" ").ifBlank { "Spawned Mob #$templateId" }
        } else {
            mobName = args
            templateId = kotlin.math.abs(mobName.lowercase().hashCode()) % CUSTOM_SPAWN_TEMPLATE_MODULO + CUSTOM_SPAWN_TEMPLATE_BASE
        }

        val spawned = monsterService.spawnMonsterInRoom(
            roomId = actor.roomId,
            templateId = templateId,
            name = mobName,
            hostile = hostile,
        ) ?: return@authorized fail(
            actor,
            role,
            SysopPermission.SPAWN_MOB,
            "spawn",
            args,
            "Failed to spawn '$mobName' in room ${actor.roomId} (room missing or at capacity).",
        )

        val msg = "Spawned ${spawned.name} (id=${spawned.instanceId}, tpl=${spawned.templateId}, Lvl ${spawned.level}, HP=${spawned.maxHp}) in ${actor.roomId}."
        succeed(actor, role, SysopPermission.SPAWN_MOB, "spawn", args, msg)
    }

    private suspend fun handleDespawnOrSlay(
        actor: PlayerCharacter,
        args: String,
        slay: Boolean,
    ): SysopCommandResult {
        val cmdName = if (slay) "slay" else "despawn"
        return authorized(actor, SysopPermission.DESPAWN_MOB, cmdName, args) { role ->
            if (args.isBlank()) {
                return@authorized fail(
                    actor,
                    role,
                    SysopPermission.DESPAWN_MOB,
                    cmdName,
                    args,
                    "Usage: sys $cmdName <monsterNameOrInstanceId>",
                )
            }
            val mob = monsterService.findMonsterById(actor.roomId, args)
                ?: monsterService.findMonsterInRoom(actor.roomId, args)
                ?: return@authorized fail(
                    actor,
                    role,
                    SysopPermission.DESPAWN_MOB,
                    cmdName,
                    args,
                    "No living monster matching '$args' found in room ${actor.roomId}.",
                )

            if (slay) {
                mob.currentHp = 0
                val (droppedItems, droppedCopper) = monsterService.handleMonsterKilled(mob)
                clearCombatTargetingMob(mob.instanceId)
                terminal.sendToRoom(
                    actor.roomId,
                    listOf("${mob.name} is struck down by a bolt of divine sysop lightning!" to MudColorRole.DEATH),
                    SYSOP_CATEGORY,
                )
                val msg = "Slain ${mob.name} (id=${mob.instanceId}); dropped ${droppedItems.size} item(s) and $droppedCopper copper."
                succeed(actor, role, SysopPermission.DESPAWN_MOB, cmdName, args, msg)
            } else {
                monsterService.despawnMonster(mob)
                clearCombatTargetingMob(mob.instanceId)
                val msg = "Despawned ${mob.name} (id=${mob.instanceId}) from room ${actor.roomId}."
                succeed(actor, role, SysopPermission.DESPAWN_MOB, cmdName, args, msg)
            }
        }
    }

    private suspend fun handleCreateItem(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.CREATE_ITEM, "createitem", args) { role ->
        if (args.isBlank()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                "createitem",
                args,
                "Usage: sys createitem <itemId|itemName> [room|playerName]",
            )
        }

        val tokens = args.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        val firstAsId = tokens[0].toIntOrNull()
        val template: ItemTemplate?
        val destinationToken: String?

        if (firstAsId != null) {
            template = itemCatalog.getById(firstAsId)
            destinationToken = tokens.getOrNull(1)
        } else {
            val lastToken = tokens.last()
            val canSplitDest = tokens.size >= MIN_SPLIT_TOKENS &&
                (lastToken.equals("room", ignoreCase = true) ||
                    lastToken.equals("ground", ignoreCase = true) ||
                    characterService.findByName(lastToken) != null)
            if (canSplitDest) {
                val itemNameQuery = tokens.dropLast(1).joinToString(" ")
                template = resolveItemTemplate(itemNameQuery)
                destinationToken = lastToken
            } else {
                template = resolveItemTemplate(args)
                destinationToken = null
            }
        }

        if (template == null) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                "createitem",
                args,
                "Item template '$args' not found in item catalog.",
            )
        }

        val instance = itemCatalog.createInstance(template.id)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                "createitem",
                args,
                "Could not instantiate item #${template.id} (${template.name}).",
            )

        if (destinationToken.equals("room", ignoreCase = true) || destinationToken.equals("ground", ignoreCase = true)) {
            groundRepository.addItem(actor.roomId, instance)
            val msg = "Created ${template.name} (#${template.id}) on the ground in room ${actor.roomId}."
            return@authorized succeed(actor, role, SysopPermission.CREATE_ITEM, "createitem", args, msg)
        }

        val targetPlayer = if (destinationToken != null) {
            characterService.findByName(destinationToken)
                ?: return@authorized fail(
                    actor,
                    role,
                    SysopPermission.CREATE_ITEM,
                    "createitem",
                    args,
                    "Player '$destinationToken' not found online.",
                )
        } else {
            actor
        }

        targetPlayer.inventory.add(instance)
        characterService.publishState(targetPlayer)
        if (targetPlayer.sessionId != actor.sessionId) {
            terminal.sendLineToSession(
                targetPlayer.sessionId,
                "${actor.name} grants you ${template.name}.",
                MudColorRole.COMBAT_GOOD,
                SYSOP_CATEGORY,
            )
        }
        val msg = "Created ${template.name} (#${template.id}) in ${targetPlayer.name}'s inventory."
        succeed(actor, role, SysopPermission.CREATE_ITEM, "createitem", args, msg)
    }

    private suspend fun handleGiveItem(
        actor: PlayerCharacter,
        args: String,
        cmdName: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.CREATE_ITEM, cmdName, args) { role ->
        val trimmed = args.trim()
        if (trimmed.isEmpty()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                cmdName,
                args,
                "Usage: sys $cmdName [playerName] <itemId|itemName> [qty]",
            )
        }

        val parts = trimmed.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        val target: PlayerCharacter
        val itemAndQty: String
        if (parts.size >= MIN_SPLIT_TOKENS && parts[0].toIntOrNull() == null) {
            val foundPlayer = characterService.findByName(parts[0])
            if (foundPlayer != null) {
                target = foundPlayer
                itemAndQty = parts[1].trim()
            } else if (resolveItemTemplate(trimmed) != null) {
                target = actor
                itemAndQty = trimmed
            } else {
                // Check if trailing token is quantity for self (e.g. "iron sword 2")
                val tokens = trimmed.split(WHITESPACE_REGEX)
                val maybeQty = tokens.lastOrNull()?.toIntOrNull()
                if (maybeQty != null && tokens.size >= MIN_SPLIT_TOKENS &&
                    resolveItemTemplate(tokens.dropLast(1).joinToString(" ")) != null
                ) {
                    target = actor
                    itemAndQty = trimmed
                } else {
                    return@authorized fail(
                        actor,
                        role,
                        SysopPermission.CREATE_ITEM,
                        cmdName,
                        args,
                        "Player '${parts[0]}' not found online (and no item matched '$trimmed').",
                    )
                }
            }
        } else {
            target = actor
            itemAndQty = trimmed
        }

        val itemTokens = itemAndQty.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        val (itemQuery, qty) = if (itemTokens.size >= MIN_SPLIT_TOKENS) {
            val parsedQty = itemTokens.last().removePrefix("x").removePrefix("X").toIntOrNull()
            if (parsedQty != null && parsedQty > 0) {
                itemTokens.dropLast(1).joinToString(" ") to parsedQty.coerceAtMost(MAX_GIVE_ITEM_QTY)
            } else {
                itemAndQty to 1
            }
        } else {
            itemAndQty to 1
        }

        val template = resolveItemTemplate(itemQuery)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                cmdName,
                args,
                "Item '$itemQuery' not found in item catalog.",
            )

        var grantedCount = 0
        repeat(qty) {
            val instance = itemCatalog.createInstance(template.id)
            if (instance != null) {
                target.inventory.add(instance)
                grantedCount++
            }
        }
        if (grantedCount == 0) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                cmdName,
                args,
                "Could not instantiate item #${template.id}.",
            )
        }

        characterService.persistPlayerState(target)
        characterService.publishState(target)
        val qtySuffix = if (grantedCount > 1) " x$grantedCount" else ""
        if (target.sessionId != actor.sessionId) {
            terminal.sendLineToSession(
                target.sessionId,
                "${actor.name} grants you ${template.name}$qtySuffix.",
                MudColorRole.COMBAT_GOOD,
                SYSOP_CATEGORY,
            )
        }
        val msg = "Granted ${template.name} (#${template.id})$qtySuffix to ${target.name}."
        succeed(actor, role, SysopPermission.CREATE_ITEM, cmdName, args, msg)
    }

    private suspend fun handleResetRoom(
        actor: PlayerCharacter,
        args: String,
        cmdName: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.RESET_ROOM, cmdName, args) { role ->
        val roomId = args.ifBlank { actor.roomId }
        val room = worldRepository.getRoom(roomId)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.RESET_ROOM,
                cmdName,
                args,
                "Room '$roomId' does not exist.",
            )

        val (clearedItems, clearedCopper) = groundRepository.clearRoom(room.id, includePermanent = false)
        val respawnedMobs = monsterService.resetRoomSpawns(room.id)
        val resetReport = roomResetService?.processRoomReset()

        val extra = if (resetReport != null) {
            " (maintenance: decayed=${resetReport.decayedItemCount}, doors=${resetReport.resetDoorCount}, secrets=${resetReport.resetSecretExitCount})"
        } else {
            ""
        }
        val msg = "Reset room ${room.name} [${room.id}]: cleared $clearedItems item(s) & $clearedCopper copper, respawned $respawnedMobs mob(s)$extra."
        succeed(actor, role, SysopPermission.RESET_ROOM, cmdName, args, msg)
    }

    private suspend fun handleReloadContent(
        actor: PlayerCharacter,
    ): SysopCommandResult = authorized(actor, SysopPermission.RELOAD_CONTENT, "reloadcontent", "") { role ->
        val report = realmService?.applyLiveContentUpdate()
        if (report != null) {
            val msg = "Content reloaded: +${report.roomsAdded}/-${report.roomsRemoved} rooms, " +
                "+${report.shopsAdded}/-${report.shopsRemoved} shops, -${report.mobsRemoved} mobs, " +
                "+${report.npcsSpawned} NPCs, ${report.playersDiverted.size} diverted, " +
                "${report.itemsReconciled.size} reconciled."
            succeed(actor, role, SysopPermission.RELOAD_CONTENT, "reloadcontent", "", msg)
        } else {
            messageCatalog?.reload()
            succeed(
                actor,
                role,
                SysopPermission.RELOAD_CONTENT,
                "reloadcontent",
                "",
                "Message catalog reloaded (RealmService not wired in this runtime).",
            )
        }
    }

    // =========================================================================
    // Inspection & Character Modification Commands
    // =========================================================================

    private suspend fun handleInspect(
        actor: PlayerCharacter,
        args: String,
        cmdName: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.INSPECT_PLAYER, cmdName, args) { role ->
        val target = if (args.isBlank()) {
            actor
        } else {
            characterService.findByName(args)
                ?: return@authorized fail(
                    actor,
                    role,
                    SysopPermission.INSPECT_PLAYER,
                    cmdName,
                    args,
                    "Player '$args' not found online.",
                )
        }

        val stats = target.baseStats
        val eff = target.effectiveStats()
        val targetRole = authorizationService.resolveRole(target)
        val mod = getModerationState(target.name)
        val equippedSummary = if (target.equipped.isEmpty()) {
            "none"
        } else {
            target.equipped.entries.joinToString(", ") { "${it.key}=${it.value.template.name}" }
        }
        val invSummary = if (target.inventory.isEmpty()) {
            "none"
        } else {
            target.inventory.joinToString(", ") { "${it.template.name}(#${it.template.id})" }
        }
        val spellsSummary = if (target.knownSpellIds.isEmpty()) {
            "none"
        } else {
            target.knownSpellIds.joinToString(", ") { id ->
                val name = spellCatalog.getById(id)?.name ?: "Spell#$id"
                "$name(#$id)"
            }
        }

        val lines = listOf(
            "=== Inspect: ${target.name} (Session=${target.sessionId}, Account=${target.accountId ?: "none"}, Role=${targetRole.displayName}) ===",
            "Race: ${target.race.name} | Class: ${target.charClass.name} | Level: ${target.level} | Exp: ${target.experience} | Lives: ${target.lives} | CP: ${target.characterPoints}",
            "Room: ${target.roomId} | HP: ${target.currentHp}/${target.maxHp} | Mana: ${target.currentMana}/${target.maxMana} | Poison: ${target.poisonLevel} | Knockdown: ${target.smashKnockdownTicks}",
            "Stats (Base/Eff): STR=${stats.strength}/${eff.strength} INT=${stats.intellect}/${eff.intellect} WIL=${stats.willpower}/${eff.willpower} AGI=${stats.agility}/${eff.agility} HLT=${stats.health}/${eff.health} CHM=${stats.charm}/${eff.charm}",
            "Wealth: ${CurrencyHelper.breakdown(target.totalCopper).formatShort()} (${target.totalCopper}c) | Bank: ${target.bankCopper}c | EvilPoints: ${target.evilPoints} | Lawful: ${target.isLawful}",
            "Moderation: muted=${mod?.isMuted == true} | banned=${mod?.isBanned == true}",
            "Equipped (${target.equipped.size}): $equippedSummary",
            "Inventory (${target.inventory.size}): $invSummary",
            "Spells (${target.knownSpellIds.size}): $spellsSummary",
        )
        succeed(actor, role, SysopPermission.INSPECT_PLAYER, cmdName, args, lines.first(), lines)
    }

    private suspend fun handleSetStat(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.SET_STAT, "setstat", args) { role ->
        val tokens = args.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (tokens.size != SETSTAT_TOKEN_COUNT) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "setstat",
                args,
                "Usage: sys setstat <player> <level|hp|maxhp|mana|maxmana|exp|copper|gold|evilpoints|lives|cp|str|int|wil|agi|hlt|chm> <value>",
            )
        }

        val target = characterService.findByName(tokens[0])
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "setstat",
                args,
                "Player '${tokens[0]}' not found online.",
            )

        val statKey = tokens[1].lowercase()
        val rawValue = tokens[2].toLongOrNull()
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "setstat",
                args,
                "Invalid numeric value '${tokens[2]}'.",
            )

        val description: String = when (statKey) {
            "level", "lvl" -> {
                val clamped = rawValue.toInt().coerceIn(MIN_LEVEL, MAX_LEVEL)
                target.level = clamped
                target.title = PlayerCharacter.computeClassTitle(clamped, target.charClass)
                "level=$clamped"
            }
            "hp" -> {
                val clamped = rawValue.toInt().coerceIn(MIN_HP_VALUE, target.maxHp.coerceAtLeast(MIN_HP_VALUE))
                target.currentHp = clamped
                "hp=$clamped"
            }
            "maxhp" -> {
                val clamped = rawValue.toInt().coerceIn(MIN_HP_VALUE, MAX_STAT_POOL)
                target.maxHp = clamped
                if (target.currentHp > clamped) target.currentHp = clamped
                "maxHp=$clamped"
            }
            "mana", "mp" -> {
                val clamped = rawValue.toInt().coerceIn(0, target.maxMana.coerceAtLeast(0))
                target.currentMana = clamped
                "mana=$clamped"
            }
            "maxmana", "maxmp" -> {
                val clamped = rawValue.toInt().coerceIn(0, MAX_STAT_POOL)
                target.maxMana = clamped
                if (target.currentMana > clamped) target.currentMana = clamped
                "maxMana=$clamped"
            }
            "exp", "xp" -> {
                val clamped = rawValue.coerceAtLeast(0L)
                target.experience = clamped
                "exp=$clamped"
            }
            "copper" -> {
                val clamped = rawValue.coerceAtLeast(0L)
                target.totalCopper = clamped
                "copper=$clamped"
            }
            "gold" -> {
                val clamped = rawValue.coerceAtLeast(0L) * CurrencyHelper.COPPER_PER_GOLD
                target.totalCopper = clamped
                "copper=$clamped (${rawValue.coerceAtLeast(0L)}G)"
            }
            "evilpoints", "evil" -> {
                val clamped = rawValue.toInt().coerceIn(MIN_EVIL_POINTS, MAX_EVIL_POINTS)
                target.evilPoints = clamped
                "evilPoints=$clamped"
            }
            "lives" -> {
                val clamped = rawValue.toInt().coerceIn(0, MAX_LIVES)
                target.lives = clamped
                "lives=$clamped"
            }
            "cp", "characterpoints" -> {
                val clamped = rawValue.toInt().coerceIn(0, MAX_CP)
                target.characterPoints = clamped
                "characterPoints=$clamped"
            }
            "str", "strength" -> {
                val clamped = rawValue.toInt().coerceIn(MIN_PRIMARY_STAT, MAX_PRIMARY_STAT)
                target.baseStats = target.baseStats.copy(strength = clamped)
                "strength=$clamped"
            }
            "int", "intellect" -> {
                val clamped = rawValue.toInt().coerceIn(MIN_PRIMARY_STAT, MAX_PRIMARY_STAT)
                target.baseStats = target.baseStats.copy(intellect = clamped)
                "intellect=$clamped"
            }
            "wil", "willpower" -> {
                val clamped = rawValue.toInt().coerceIn(MIN_PRIMARY_STAT, MAX_PRIMARY_STAT)
                target.baseStats = target.baseStats.copy(willpower = clamped)
                "willpower=$clamped"
            }
            "agi", "agility" -> {
                val clamped = rawValue.toInt().coerceIn(MIN_PRIMARY_STAT, MAX_PRIMARY_STAT)
                target.baseStats = target.baseStats.copy(agility = clamped)
                "agility=$clamped"
            }
            "hlt", "health" -> {
                val clamped = rawValue.toInt().coerceIn(MIN_PRIMARY_STAT, MAX_PRIMARY_STAT)
                target.baseStats = target.baseStats.copy(health = clamped)
                "health=$clamped"
            }
            "chm", "charm" -> {
                val clamped = rawValue.toInt().coerceIn(MIN_PRIMARY_STAT, MAX_PRIMARY_STAT)
                target.baseStats = target.baseStats.copy(charm = clamped)
                "charm=$clamped"
            }
            else -> return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "setstat",
                args,
                "Unknown stat '$statKey'. Supported: level, hp, maxhp, mana, maxmana, exp, copper, gold, evilpoints, lives, cp, str, int, wil, agi, hlt, chm.",
            )
        }

        characterService.publishState(target)
        val msg = "Updated ${target.name}: $description."
        succeed(actor, role, SysopPermission.SET_STAT, "setstat", args, msg)
    }

    private suspend fun handleHeal(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.HEAL_PLAYER, "heal", args) { role ->
        val target = if (args.isBlank()) {
            actor
        } else {
            characterService.findByName(args)
                ?: return@authorized fail(
                    actor,
                    role,
                    SysopPermission.HEAL_PLAYER,
                    "heal",
                    args,
                    "Player '$args' not found online.",
                )
        }

        target.currentHp = target.maxHp
        target.currentMana = target.maxMana
        target.poisonLevel = 0
        target.poisonSourceName = ""
        target.smashKnockdownTicks = 0
        target.knockdownSourceName = ""
        target.activeSpells.removeIf { !it.beneficial }
        characterService.publishState(target)

        if (target.sessionId != actor.sessionId) {
            terminal.sendLineToSession(
                target.sessionId,
                "A warm divine radiance washes over you — ${actor.name} has fully restored your health and spirit!",
                MudColorRole.SPELL_BENEFICIAL,
                SYSOP_CATEGORY,
            )
        }
        val msg = "Fully healed ${target.name} (HP=${target.currentHp}/${target.maxHp}, Mana=${target.currentMana}/${target.maxMana}, poison & debuffs cleared)."
        succeed(actor, role, SysopPermission.HEAL_PLAYER, "heal", args, msg)
    }

    private suspend fun handleGrantSpell(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.GRANT_SPELL, "grantspell", args) { role ->
        val trimmed = args.trim()
        if (trimmed.isEmpty()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.GRANT_SPELL,
                "grantspell",
                args,
                "Usage: sys grantspell [playerName] <spellId|spellName|all>",
            )
        }

        val parts = trimmed.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        val target: PlayerCharacter
        val spellQuery: String
        if (parts.size >= MIN_SPLIT_TOKENS && parts[0].toIntOrNull() == null) {
            val foundPlayer = characterService.findByName(parts[0])
            if (foundPlayer != null) {
                target = foundPlayer
                spellQuery = parts[1].trim()
            } else if (resolveSpell(trimmed) != null) {
                target = actor
                spellQuery = trimmed
            } else {
                return@authorized fail(
                    actor,
                    role,
                    SysopPermission.GRANT_SPELL,
                    "grantspell",
                    args,
                    "Player '${parts[0]}' not found online.",
                )
            }
        } else {
            target = actor
            spellQuery = trimmed
        }

        if (spellQuery.equals("all", ignoreCase = true) || spellQuery.equals("all!", ignoreCase = true)) {
            val forceAll = spellQuery.endsWith("!") || target.charClass.magerySchool == MagerySchool.NONE
            val matching = spellCatalog.allSpells().filter { sp ->
                forceAll || sp.school == target.charClass.magerySchool
            }
            var added = 0
            for (sp in matching) {
                if (target.knownSpellIds.add(sp.id)) added++
            }
            characterService.persistPlayerState(target)
            characterService.publishState(target)
            val msg = "Granted $added new spell(s) (${target.knownSpellIds.size} total) to ${target.name}."
            return@authorized succeed(actor, role, SysopPermission.GRANT_SPELL, "grantspell", args, msg)
        }

        val spell = resolveSpell(spellQuery)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.GRANT_SPELL,
                "grantspell",
                args,
                "Spell '$spellQuery' not found in spell catalog.",
            )

        target.knownSpellIds.add(spell.id)
        characterService.persistPlayerState(target)
        characterService.publishState(target)
        if (target.sessionId != actor.sessionId) {
            terminal.sendLineToSession(
                target.sessionId,
                "${actor.name} has granted you knowledge of the spell '${spell.name}' (${spell.shortName}).",
                MudColorRole.SPELL_BENEFICIAL,
                SYSOP_CATEGORY,
            )
        }
        val msg = "Granted spell '${spell.name}' (#${spell.id}) to ${target.name}."
        succeed(actor, role, SysopPermission.GRANT_SPELL, "grantspell", args, msg)
    }

    // =========================================================================
    // Account & Player Moderation Commands
    // =========================================================================

    private suspend fun handleKick(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.KICK_PLAYER, "kick", args) { role ->
        val parts = args.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        if (parts.isEmpty() || parts[0].isBlank()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.KICK_PLAYER,
                "kick",
                args,
                "Usage: sys kick <playerName> [reason]",
            )
        }
        val target = characterService.findByName(parts[0])
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.KICK_PLAYER,
                "kick",
                args,
                "Player '${parts[0]}' not found online.",
            )
        if (target.sessionId == actor.sessionId) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.KICK_PLAYER,
                "kick",
                args,
                "You cannot kick yourself.",
            )
        }

        val reason = parts.getOrElse(1) { DEFAULT_MODERATION_REASON }.ifBlank { DEFAULT_MODERATION_REASON }
        disconnectTargetPlayer(target, "You have been kicked by ${actor.name}: $reason")
        val msg = "Kicked ${target.name} (session=${target.sessionId}). Reason: $reason"
        succeed(actor, role, SysopPermission.KICK_PLAYER, "kick", args, msg)
    }

    private suspend fun handleMute(
        actor: PlayerCharacter,
        args: String,
        mute: Boolean,
    ): SysopCommandResult {
        val cmdName = if (mute) "mute" else "unmute"
        return authorized(actor, SysopPermission.MUTE_PLAYER, cmdName, args) { role ->
            val parts = args.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
            if (parts.isEmpty() || parts[0].isBlank()) {
                return@authorized fail(
                    actor,
                    role,
                    SysopPermission.MUTE_PLAYER,
                    cmdName,
                    args,
                    "Usage: sys $cmdName <playerName>${if (mute) " [reason]" else ""}",
                )
            }

            val targetOnline = characterService.findByName(parts[0])
            val targetName = targetOnline?.name ?: parts[0]
            val key = normalizeKey(targetName)
            val now = System.currentTimeMillis()
            val reason = parts.getOrElse(1) { DEFAULT_MODERATION_REASON }.ifBlank { DEFAULT_MODERATION_REASON }

            val updated = moderationByPlayerName.compute(key) { _, existing ->
                val base = existing ?: PlayerModerationState(targetKey = key)
                if (mute) {
                    base.copy(isMuted = true, muteReason = reason, mutedBy = actor.name, mutedAtEpochMs = now)
                } else {
                    base.copy(isMuted = false, muteReason = "", mutedBy = "", mutedAtEpochMs = 0L)
                }
            }!!

            if (targetOnline != null) {
                val notice = if (mute) {
                    "You have been muted by ${actor.name}: $reason"
                } else {
                    "Your mute has been lifted by ${actor.name}."
                }
                terminal.sendLineToSession(targetOnline.sessionId, notice, MudColorRole.COMBAT_HIT, SYSOP_CATEGORY)
            }

            val msg = if (updated.isMuted) {
                "Muted $targetName. Reason: $reason"
            } else {
                "Unmuted $targetName."
            }
            succeed(actor, role, SysopPermission.MUTE_PLAYER, cmdName, args, msg)
        }
    }

    private suspend fun handleBan(
        actor: PlayerCharacter,
        args: String,
        ban: Boolean,
    ): SysopCommandResult {
        val cmdName = if (ban) "ban" else "unban"
        return authorized(actor, SysopPermission.BAN_PLAYER, cmdName, args) { role ->
            val parts = args.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
            if (parts.isEmpty() || parts[0].isBlank()) {
                return@authorized fail(
                    actor,
                    role,
                    SysopPermission.BAN_PLAYER,
                    cmdName,
                    args,
                    "Usage: sys $cmdName <playerName> ${if (ban) "[reason]" else ""}".trim(),
                )
            }

            val targetOnline = characterService.findByName(parts[0])
            if (ban && targetOnline != null && targetOnline.sessionId == actor.sessionId) {
                return@authorized fail(
                    actor,
                    role,
                    SysopPermission.BAN_PLAYER,
                    cmdName,
                    args,
                    "You cannot ban yourself.",
                )
            }

            val targetName = targetOnline?.name ?: parts[0]
            val key = normalizeKey(targetName)
            val now = System.currentTimeMillis()
            val reason = parts.getOrElse(1) { DEFAULT_MODERATION_REASON }.ifBlank { DEFAULT_MODERATION_REASON }

            val updated = moderationByPlayerName.compute(key) { _, existing ->
                val base = existing ?: PlayerModerationState(targetKey = key)
                if (ban) {
                    base.copy(isBanned = true, banReason = reason, bannedBy = actor.name, bannedAtEpochMs = now)
                } else {
                    base.copy(isBanned = false, banReason = "", bannedBy = "", bannedAtEpochMs = 0L)
                }
            }!!

            val accountId = targetOnline?.accountId ?: runCatching { UUID.fromString(parts[0]) }.getOrNull()
            if (accountId != null) {
                if (ban) {
                    bannedAccountIds[accountId] = updated
                } else {
                    bannedAccountIds.remove(accountId)
                }
            }

            if (ban && targetOnline != null) {
                disconnectTargetPlayer(targetOnline, "You have been banned by ${actor.name}: $reason")
            }

            val msg = if (updated.isBanned) {
                "Banned $targetName${if (accountId != null) " (accountId=$accountId)" else ""}. Reason: $reason"
            } else {
                "Unbanned $targetName${if (accountId != null) " (accountId=$accountId)" else ""}."
            }
            succeed(actor, role, SysopPermission.BAN_PLAYER, cmdName, args, msg)
        }
    }

    private suspend fun handleBroadcast(
        actor: PlayerCharacter,
        args: String,
        cmdName: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.BROADCAST, cmdName, args) { role ->
        if (args.isBlank()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.BROADCAST,
                cmdName,
                args,
                "Usage: sys $cmdName <message>",
            )
        }
        val formatted = "[SYSOP ANNOUNCEMENT] $args"
        val payload = terminalOutputEvent {
            category = SYSOP_BROADCAST_CATEGORY
            newline = true
            segments.add(
                styledSegmentProto {
                    this.text = formatted
                    this.role = MudColorRole.ROOM_NOTICE
                },
            )
        }
        messageBus.publish(
            eventEnvelope {
                type = "terminal.output"
                this.payload = payload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = GLOBAL_SCOPE
            },
        )
        succeed(actor, role, SysopPermission.BROADCAST, cmdName, args, "Broadcast sent: $formatted")
    }

    private suspend fun handleAuditLog(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.VIEW_AUDIT_LOG, "auditlog", args) { role ->
        val limit = if (args.isBlank()) {
            DEFAULT_AUDIT_VIEW_LIMIT
        } else {
            val parsed = args.toIntOrNull()
                ?: return@authorized fail(
                    actor,
                    role,
                    SysopPermission.VIEW_AUDIT_LOG,
                    "auditlog",
                    args,
                    "Usage: sys auditlog [count]",
                )
            parsed.coerceIn(MIN_AUDIT_VIEW_LIMIT, MAX_AUDIT_VIEW_LIMIT)
        }

        val entries = auditRepository.recent(limit)
        val lines = mutableListOf("=== Recent Sysop Audit Log (${entries.size} entries) ===")
        for (entry in entries) {
            val ts = Instant.ofEpochMilli(entry.timestampEpochMs).toString()
            lines += "#${entry.id} [$ts] ${entry.outcome.name} ${entry.actorName}(${entry.actorRole.name}) -> ${entry.command} ${entry.arguments}".trim()
        }
        succeed(actor, role, SysopPermission.VIEW_AUDIT_LOG, "auditlog", args, lines.first(), lines)
    }

    // =========================================================================
    // Reference Sysop Commands (SetLevel, SetRace, SetClass, DestroyItem, Invis,
    // Lightning, Jail/Pardon, God, Map, List, Report, Buffers, Reset, Cleanup,
    // Board, Diag, Configure, Arena, Access, Quest, Disband)
    // =========================================================================

    private suspend fun handleInspectOrStatus(
        actor: PlayerCharacter,
        args: String,
        cmdName: String,
    ): SysopCommandResult {
        val tokens = args.trim().split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (tokens.isNotEmpty() && tokens[0].equals("room", ignoreCase = true)) {
            val roomArg = when {
                tokens.size >= 3 -> "${tokens[2]}/${tokens[1]}"
                tokens.size == 2 -> {
                    val tok = tokens[1]
                    if (tok.contains('/') || tok.contains(',')) {
                        tok.replace(',', '/')
                    } else {
                        val currentMap = worldRepository.getRoom(actor.roomId)?.mapNumber ?: 1
                        "$currentMap/$tok"
                    }
                }
                else -> actor.roomId
            }
            return handleRoomInfo(actor, roomArg)
        }
        return handleInspect(actor, args, cmdName)
    }

    private suspend fun handleMap(
        actor: PlayerCharacter,
    ): SysopCommandResult = authorized(actor, SysopPermission.ROOM_INFO, "map", "") { role ->
        val origin = worldRepository.getRoom(actor.roomId)
            ?: return@authorized fail(actor, role, SysopPermission.ROOM_INFO, "map", "", "You are in a void.")

        val coords = linkedMapOf<Pair<Int, Int>, RoomData>()
        val visited = hashSetOf<String>()
        val queue = ArrayDeque<Triple<RoomData, Int, Int>>()
        coords[0 to 0] = origin
        visited.add(origin.id)
        queue.add(Triple(origin, 0, 0))

        while (queue.isNotEmpty()) {
            val (room, x, y) = queue.removeFirst()
            for (exit in room.exits.values) {
                val (dx, dy) = when (exit.direction.lowercase()) {
                    "n", "north" -> 0 to -1
                    "s", "south" -> 0 to 1
                    "e", "east" -> 1 to 0
                    "w", "west" -> -1 to 0
                    "ne", "northeast" -> 1 to -1
                    "nw", "northwest" -> -1 to -1
                    "se", "southeast" -> 1 to 1
                    "sw", "southwest" -> -1 to 1
                    else -> continue
                }
                val nx = x + dx
                val ny = y + dy
                if (kotlin.math.abs(nx) > MAP_RADIUS || kotlin.math.abs(ny) > MAP_RADIUS) continue
                if (nx to ny in coords) continue
                val neighbor = worldRepository.getRoom(exit.targetRoomId) ?: continue
                if (neighbor.mapNumber != origin.mapNumber) continue
                if (!visited.add(neighbor.id)) continue
                coords[nx to ny] = neighbor
                queue.add(Triple(neighbor, nx, ny))
            }
        }

        val minX = coords.keys.minOf { it.first }
        val maxX = coords.keys.maxOf { it.first }
        val minY = coords.keys.minOf { it.second }
        val maxY = coords.keys.maxOf { it.second }

        val lines = mutableListOf("=== Local Map around ${origin.name} [${origin.id}] (Map ${origin.mapNumber}) ===")
        for (y in minY..maxY) {
            val rowBuilder = StringBuilder("  ")
            for (x in minX..maxX) {
                val r = coords[x to y]
                val sym = when {
                    r == null -> " "
                    r.id == origin.id -> "X"
                    r.shopId > 0 -> "S"
                    r.npcId > 0 -> "N"
                    r.exits.values.any { it.direction.lowercase() in setOf("u", "up", "d", "down") } -> "+"
                    else -> "#"
                }
                rowBuilder.append(sym)
                if (x < maxX) {
                    val east = coords[(x + 1) to y]
                    val linked = r != null && east != null &&
                        r.exits.values.any { it.direction.lowercase() in setOf("e", "east") && it.targetRoomId == east.id }
                    rowBuilder.append(if (linked) "-" else " ")
                }
            }
            lines += rowBuilder.toString().trimEnd()
            if (y < maxY) {
                val connBuilder = StringBuilder("  ")
                for (x in minX..maxX) {
                    val r = coords[x to y]
                    val south = coords[x to (y + 1)]
                    val linked = r != null && south != null &&
                        r.exits.values.any { it.direction.lowercase() in setOf("s", "south") && it.targetRoomId == south.id }
                    connBuilder.append(if (linked) "|" else " ")
                    if (x < maxX) connBuilder.append(" ")
                }
                val connLine = connBuilder.toString().trimEnd()
                if (connLine.isNotBlank()) lines += connLine
            }
        }
        lines += "Legend: X=You  S=Shop  N=NPC  +=Stairs  #=Room  (Rooms mapped: ${coords.size})"
        succeed(actor, role, SysopPermission.ROOM_INFO, "map", "", lines.first(), lines)
    }

    private suspend fun handleDestroyItem(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.CREATE_ITEM, "destroyitm", args) { role ->
        val query = args.trim()
        if (query.isEmpty()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                "destroyitm",
                args,
                "Usage: sys destroyitm <itemId|itemName>",
            )
        }

        val itemId = query.toIntOrNull()
        val invMatch = if (itemId != null) {
            actor.inventory.firstOrNull { it.template.id == itemId }
        } else {
            actor.inventory.firstOrNull { it.template.name.equals(query, ignoreCase = true) }
                ?: actor.inventory.firstOrNull { it.template.name.contains(query, ignoreCase = true) }
        }
        if (invMatch != null) {
            actor.inventory.remove(invMatch)
            characterService.persistPlayerState(actor)
            characterService.publishState(actor)
            return@authorized succeed(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                "destroyitm",
                args,
                "Destroyed ${invMatch.template.name} (#${invMatch.template.id}) from inventory.",
            )
        }

        val eqEntry = if (itemId != null) {
            actor.equipped.entries.firstOrNull { it.value.template.id == itemId }
        } else {
            actor.equipped.entries.firstOrNull { it.value.template.name.equals(query, ignoreCase = true) }
                ?: actor.equipped.entries.firstOrNull { it.value.template.name.contains(query, ignoreCase = true) }
        }
        if (eqEntry != null) {
            actor.equipped.remove(eqEntry.key)
            characterService.persistPlayerState(actor)
            characterService.publishState(actor)
            return@authorized succeed(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                "destroyitm",
                args,
                "Destroyed equipped ${eqEntry.value.template.name} (#${eqEntry.value.template.id}) from slot ${eqEntry.key}.",
            )
        }

        fail(actor, role, SysopPermission.CREATE_ITEM, "destroyitm", args, "You aren't carrying or wearing '$query'.")
    }

    private suspend fun handleSetLevel(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.SET_STAT, "setlevel", args) { role ->
        val tokens = args.trim().split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (tokens.isEmpty() || tokens.size > MAX_TELEPORT_TOKENS) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "setlevel",
                args,
                "Usage: sys setlevel [playerName] <level>",
            )
        }

        val (target, rawLevel) = if (tokens.size == SINGLE_TOKEN_COUNT) {
            actor to tokens[0]
        } else {
            val found = characterService.findByName(tokens[0])
                ?: return@authorized fail(
                    actor,
                    role,
                    SysopPermission.SET_STAT,
                    "setlevel",
                    args,
                    "Player '${tokens[0]}' not found online.",
                )
            found to tokens[1]
        }

        val parsedLevel = rawLevel.toIntOrNull()
        if (parsedLevel == null || parsedLevel < MIN_LEVEL) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "setlevel",
                args,
                "Invalid level '$rawLevel'. Must be between $MIN_LEVEL and $MAX_LEVEL.",
            )
        }
        val newLevel = parsedLevel.coerceIn(MIN_LEVEL, MAX_LEVEL)
        val msg = applyLevelRecalculation(actor, target, newLevel)
        succeed(actor, role, SysopPermission.SET_STAT, "setlevel", args, msg)
    }

    private suspend fun applyLevelRecalculation(
        actor: PlayerCharacter,
        target: PlayerCharacter,
        newLevel: Int,
    ): String {
        val oldLevel = target.level
        target.level = newLevel
        target.title = PlayerCharacter.computeClassTitle(newLevel, target.charClass)

        var totalHp = CharacterFormulas.calculateStartingHp(target.baseStats.health, target.race, target.charClass)
        for (lvl in 1 until newLevel) {
            totalHp += CharacterFormulas.rollLevelUpHpGain(target.baseStats.health, lvl, target.race, target.charClass)
        }
        target.maxHp = max(1, totalHp)
        target.currentHp = target.maxHp
        target.maxMana = CharacterFormulas.calculateMaxMana(newLevel, target.charClass)
        target.currentMana = target.maxMana

        var totalCp = target.race.baseCp
        for (lvl in 2..newLevel) {
            totalCp += when {
                lvl <= 10 -> 10
                lvl <= 20 -> 15
                else -> (((lvl - 1) / 10) * 5) + 10
            }
        }
        target.characterPoints = max(target.characterPoints, totalCp)
        target.lives = 9

        characterService.persistPlayerState(target)
        characterService.publishState(target)
        if (target.sessionId != actor.sessionId) {
            terminal.sendLineToSession(
                target.sessionId,
                "A sysop has set your level to $newLevel.",
                MudColorRole.SPELL_BENEFICIAL,
                SYSOP_CATEGORY,
            )
        }
        return "Level changed for ${target.name}: $oldLevel -> $newLevel (HP=${target.maxHp}, Mana=${target.maxMana}, CP=${target.characterPoints})."
    }

    private suspend fun handleSetRace(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.SET_STAT, "setrace", args) { role ->
        val catalog = characterCatalog
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "setrace",
                args,
                "Character catalog is not available on this server.",
            )

        val trimmed = args.trim()
        if (trimmed.isEmpty()) {
            val lines = mutableListOf("Usage: sys setrace [playerName] <raceName|id>", "Available races:")
            for (r in catalog.allRaces().sortedBy { it.id }) {
                lines += "  ${r.id}: ${r.name}"
            }
            return@authorized succeed(actor, role, SysopPermission.SET_STAT, "setrace", args, lines.first(), lines)
        }

        val parts = trimmed.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        val (target, raceQuery) = if (parts.size >= MIN_SPLIT_TOKENS && parts[0].toIntOrNull() == null &&
            characterService.findByName(parts[0]) != null
        ) {
            characterService.findByName(parts[0])!! to parts[1].trim()
        } else {
            actor to trimmed
        }

        val newRace = resolveRace(catalog, raceQuery)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "setrace",
                args,
                "Race '$raceQuery' not found.",
            )

        val msg = applyRaceChange(actor, target, newRace)
        succeed(actor, role, SysopPermission.SET_STAT, "setrace", args, msg)
    }

    private suspend fun applyRaceChange(
        actor: PlayerCharacter,
        target: PlayerCharacter,
        newRace: RaceDefinition,
    ): String {
        target.race = newRace
        val cur = target.baseStats
        target.baseStats = PrimaryStats(
            strength = max(cur.strength, newRace.minStats.strength),
            intellect = max(cur.intellect, newRace.minStats.intellect),
            willpower = max(cur.willpower, newRace.minStats.willpower),
            agility = max(cur.agility, newRace.minStats.agility),
            health = max(cur.health, newRace.minStats.health),
            charm = max(cur.charm, newRace.minStats.charm),
        )
        var totalHp = CharacterFormulas.calculateStartingHp(target.baseStats.health, newRace, target.charClass)
        for (lvl in 1 until target.level) {
            totalHp += CharacterFormulas.rollLevelUpHpGain(target.baseStats.health, lvl, newRace, target.charClass)
        }
        target.maxHp = max(1, totalHp)
        target.currentHp = target.maxHp
        target.maxMana = CharacterFormulas.calculateMaxMana(target.level, target.charClass)
        target.currentMana = target.maxMana

        characterService.persistPlayerState(target)
        characterService.publishState(target)
        if (target.sessionId != actor.sessionId) {
            terminal.sendLineToSession(
                target.sessionId,
                "A sysop has changed your race to ${newRace.name}.",
                MudColorRole.SPELL_BENEFICIAL,
                SYSOP_CATEGORY,
            )
        }
        return "Race changed for ${target.name} to ${newRace.name} (#${newRace.id})."
    }

    private suspend fun handleSetClass(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.SET_STAT, "setclass", args) { role ->
        val catalog = characterCatalog
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "setclass",
                args,
                "Character catalog is not available on this server.",
            )

        val trimmed = args.trim()
        if (trimmed.isEmpty()) {
            val lines = mutableListOf("Usage: sys setclass [playerName] <className|id>", "Available classes:")
            for (c in catalog.allClasses().sortedBy { it.id }) {
                lines += "  ${c.id}: ${c.name}"
            }
            return@authorized succeed(actor, role, SysopPermission.SET_STAT, "setclass", args, lines.first(), lines)
        }

        val parts = trimmed.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        val (target, classQuery) = if (parts.size >= MIN_SPLIT_TOKENS && parts[0].toIntOrNull() == null &&
            characterService.findByName(parts[0]) != null
        ) {
            characterService.findByName(parts[0])!! to parts[1].trim()
        } else {
            actor to trimmed
        }

        val newClass = resolveClass(catalog, classQuery)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "setclass",
                args,
                "Class '$classQuery' not found.",
            )

        val msg = applyClassChange(actor, target, newClass)
        succeed(actor, role, SysopPermission.SET_STAT, "setclass", args, msg)
    }

    private suspend fun applyClassChange(
        actor: PlayerCharacter,
        target: PlayerCharacter,
        newClass: ClassDefinition,
    ): String {
        target.charClass = newClass
        target.title = PlayerCharacter.computeClassTitle(target.level, newClass)
        var totalHp = CharacterFormulas.calculateStartingHp(target.baseStats.health, target.race, newClass)
        for (lvl in 1 until target.level) {
            totalHp += CharacterFormulas.rollLevelUpHpGain(target.baseStats.health, lvl, target.race, newClass)
        }
        target.maxHp = max(1, totalHp)
        target.currentHp = target.maxHp
        target.maxMana = CharacterFormulas.calculateMaxMana(target.level, newClass)
        target.currentMana = target.maxMana

        characterService.persistPlayerState(target)
        characterService.publishState(target)
        if (target.sessionId != actor.sessionId) {
            terminal.sendLineToSession(
                target.sessionId,
                "A sysop has changed your class to ${newClass.name}.",
                MudColorRole.SPELL_BENEFICIAL,
                SYSOP_CATEGORY,
            )
        }
        return "Class changed for ${target.name} to ${newClass.name} (#${newClass.id}) (HP=${target.maxHp}, Mana=${target.maxMana})."
    }

    private suspend fun handleInvisible(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.TELEPORT, "invis", args) { role ->
        val mode = args.trim().lowercase()
        if (mode.isEmpty()) {
            val current = when {
                actor.isSysopInvisible -> "FULL"
                actor.isSysopNoAggro -> "NOAGGRO"
                else -> "OFF"
            }
            val lines = listOf(
                "Current invisibility: $current",
                "Usage: sys invis <full|noaggro|off>",
                "  FULL    -- Completely invisible to players and immune to monster aggro",
                "  NOAGGRO -- Visible to players, but monsters will not aggro you",
                "  OFF     -- Normal visibility",
            )
            return@authorized succeed(actor, role, SysopPermission.TELEPORT, "invis", args, lines.first(), lines)
        }

        val msg = when (mode) {
            "full", "on" -> {
                actor.isSysopInvisible = true
                actor.isSysopNoAggro = false
                "You fade from sight. You are now fully invisible (FULL)."
            }
            "noaggro", "partial", "protected" -> {
                actor.isSysopInvisible = false
                actor.isSysopNoAggro = true
                "A divine shield surrounds you. Monsters will ignore you (NOAGGRO)."
            }
            "off", "none" -> {
                actor.isSysopInvisible = false
                actor.isSysopNoAggro = false
                "You shimmer back into full visibility (OFF)."
            }
            else -> return@authorized fail(
                actor,
                role,
                SysopPermission.TELEPORT,
                "invis",
                args,
                "Usage: sys invis <full|noaggro|off>",
            )
        }
        succeed(actor, role, SysopPermission.TELEPORT, "invis", args, msg)
    }

    private suspend fun handleLightning(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.KICK_PLAYER, "lightning", args) { role ->
        val targetName = args.trim()
        if (targetName.isEmpty()) {
            return@authorized fail(actor, role, SysopPermission.KICK_PLAYER, "lightning", args, "Usage: sys lightning <playerName>")
        }
        val target = characterService.findByName(targetName)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.KICK_PLAYER,
                "lightning",
                args,
                "Player '$targetName' not found online.",
            )
        if (target.sessionId == actor.sessionId) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.KICK_PLAYER,
                "lightning",
                args,
                "You may not lightning yourself.",
            )
        }

        val damage = Random.nextInt(LIGHTNING_MIN_DAMAGE, LIGHTNING_MAX_DAMAGE + 1)
        target.currentHp -= damage
        characterService.persistPlayerState(target)
        characterService.publishState(target)
        terminal.sendLineToSession(
            target.sessionId,
            "A bolt of lightning from the heavens strikes you for $damage points damage!",
            MudColorRole.COMBAT_HIT,
            SYSOP_CATEGORY,
        )
        terminal.sendToRoom(
            target.roomId,
            listOf("A bolt of lightning from the heavens strikes ${target.name}!" to MudColorRole.COMBAT_HIT),
            SYSOP_CATEGORY,
        )
        succeed(
            actor,
            role,
            SysopPermission.KICK_PLAYER,
            "lightning",
            args,
            "Lightning struck ${target.name} for $damage damage (HP=${target.currentHp}/${target.maxHp}).",
        )
    }

    private suspend fun handleJail(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.KICK_PLAYER, "jail", args) { role ->
        val targetName = args.trim()
        if (targetName.isEmpty()) {
            return@authorized fail(actor, role, SysopPermission.KICK_PLAYER, "jail", args, "Usage: sys jail <playerName>")
        }
        val target = characterService.findByName(targetName)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.KICK_PLAYER,
                "jail",
                args,
                "Player '$targetName' not found online.",
            )

        val jailRoom = findJailRoom()
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.KICK_PLAYER,
                "jail",
                args,
                "No jail room is defined in the world.",
            )

        movePlayerToRoom(target, jailRoom.id, context = null)
        terminal.sendLineToSession(
            target.sessionId,
            "The gods cast you into jail!",
            MudColorRole.COMBAT_HIT,
            SYSOP_CATEGORY,
        )
        succeed(
            actor,
            role,
            SysopPermission.KICK_PLAYER,
            "jail",
            args,
            "Jailed ${target.name} to ${jailRoom.name} [${jailRoom.id}].",
        )
    }

    private suspend fun handlePardon(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.KICK_PLAYER, "pardon", args) { role ->
        val targetName = args.trim()
        if (targetName.isEmpty()) {
            return@authorized fail(actor, role, SysopPermission.KICK_PLAYER, "pardon", args, "Usage: sys pardon <playerName>")
        }
        val target = characterService.findByName(targetName)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.KICK_PLAYER,
                "pardon",
                args,
                "Player '$targetName' not found online.",
            )

        val releaseRoom = worldRepository.getRoom(PARDON_RELEASE_ROOM_ID)
            ?: worldRepository.getRoom(DEFAULT_TOWN_ROOM_ID)
            ?: worldRepository.allRooms().firstOrNull()
            ?: return@authorized fail(actor, role, SysopPermission.KICK_PLAYER, "pardon", args, "No release room available.")

        movePlayerToRoom(target, releaseRoom.id, context = null)
        terminal.sendLineToSession(
            target.sessionId,
            "You have been pardoned by the Gods. Be careful!",
            MudColorRole.SPELL_BENEFICIAL,
            SYSOP_CATEGORY,
        )
        succeed(
            actor,
            role,
            SysopPermission.KICK_PLAYER,
            "pardon",
            args,
            "Pardoned ${target.name} and released to ${releaseRoom.name} [${releaseRoom.id}].",
        )
    }

    private suspend fun handleGod(
        context: ClientEventContext,
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.SET_STAT, "god", args) { role ->
        val trimmedArgs = args.trim()
        val firstSplit = trimmedArgs.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        if (firstSplit.size < MIN_SPLIT_TOKENS || firstSplit[1].isBlank()) {
            val lines = listOf(
                "Usage: sys god <player|self> <command>",
                "Options: STATUS, INFO, INVENTORY, PROFILE, SPELLS, ADD LIFE, ADD EXP <n>, ADD EVIL <n>,",
                "  ADDCURRENCY <n> <copper|silver|gold|platinum|runic>, GOOD, SAINT, NEUTRAL, LAWFUL, UNLAWFUL,",
                "  ME/HERE/SUMMON, MOVEPLAYER <dest>, SPEAK <msg>, RETRAIN, JAIL, SETLEVEL <n>, SETRACE <race>,",
                "  SETCLASS <class>, HEAL, GIVEITEM <item>, GRANTSPELL <spell>",
            )
            return@authorized fail(actor, role, SysopPermission.SET_STAT, "god", args, lines.joinToString("\n"))
        }

        val (target, cmd) = resolveGodTargetAndCommand(actor, trimmedArgs, firstSplit)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "god",
                args,
                "Player '${firstSplit[0]}' not found online.",
            )

        if (cmd.isBlank()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "god",
                args,
                "Usage: sys god <player|self> <command>",
            )
        }
        val cmdLower = cmd.lowercase()

        when {
            cmdLower == "status" || cmdLower == "info" -> handleInspect(actor, target.name, "god")
            cmdLower == "inventory" -> succeed(
                actor,
                role,
                SysopPermission.SET_STAT,
                "god",
                args,
                "Info: ${target.name} inventory=${target.inventory.size} equipped=${target.equipped.size}",
            )
            cmdLower == "profile" -> succeed(
                actor,
                role,
                SysopPermission.SET_STAT,
                "god",
                args,
                "Info: ${target.name} brief=${target.briefMode} lawful=${target.isLawful} evil=${target.evilPoints}",
            )
            cmdLower == "spells" -> succeed(
                actor,
                role,
                SysopPermission.SET_STAT,
                "god",
                args,
                "Info: ${target.name} school=${target.charClass.magerySchool.name} mana=${target.currentMana}/${target.maxMana} known=${target.knownSpellIds.size}",
            )
            cmdLower == "add life" -> {
                target.lives = (target.lives + 1).coerceAtMost(MAX_LIVES)
                characterService.persistPlayerState(target)
                characterService.publishState(target)
                succeed(actor, role, SysopPermission.SET_STAT, "god", args, "Added life to ${target.name} (lives=${target.lives}).")
            }
            cmdLower.startsWith("add exp ") || cmdLower.startsWith("add experience ") -> {
                val raw = if (cmdLower.startsWith("add exp ")) cmd.substring(8).trim() else cmd.substring(15).trim()
                val delta = raw.toLongOrNull()
                    ?: return@authorized fail(actor, role, SysopPermission.SET_STAT, "god", args, "Usage: sys god <player> ADD EXP <n>")
                target.experience = (target.experience + delta).coerceAtLeast(0L)
                characterService.persistPlayerState(target)
                characterService.publishState(target)
                succeed(actor, role, SysopPermission.SET_STAT, "god", args, "Updated ${target.name} exp to ${target.experience}.")
            }
            cmdLower.startsWith("add evil ") -> {
                val delta = cmd.substring(9).trim().toIntOrNull()
                    ?: return@authorized fail(actor, role, SysopPermission.SET_STAT, "god", args, "Usage: sys god <player> ADD EVIL <n>")
                target.evilPoints = (target.evilPoints + delta).coerceIn(MIN_EVIL_POINTS, MAX_EVIL_POINTS)
                characterService.persistPlayerState(target)
                characterService.publishState(target)
                succeed(actor, role, SysopPermission.SET_STAT, "god", args, "Updated ${target.name} evilPoints to ${target.evilPoints}.")
            }
            cmdLower.startsWith("addcurrency ") || cmdLower.startsWith("add currency ") -> {
                val raw = if (cmdLower.startsWith("addcurrency ")) cmd.substring(12).trim() else cmd.substring(13).trim()
                val cTokens = raw.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
                val amount = cTokens.getOrNull(0)?.toLongOrNull()
                val denom = cTokens.getOrNull(1)?.lowercase()
                val multiplier = when (denom) {
                    "c", "copper" -> 1L
                    "s", "silver" -> CurrencyHelper.COPPER_PER_SILVER
                    "g", "gold" -> CurrencyHelper.COPPER_PER_GOLD
                    "p", "plat", "platinum" -> CurrencyHelper.COPPER_PER_PLATINUM
                    "r", "runic" -> CurrencyHelper.COPPER_PER_RUNIC
                    else -> null
                }
                if (amount == null || amount <= 0L || multiplier == null) {
                    return@authorized fail(
                        actor,
                        role,
                        SysopPermission.SET_STAT,
                        "god",
                        args,
                        "Usage: sys god <player> ADDCURRENCY <amount> <copper|silver|gold|platinum|runic>",
                    )
                }
                val addedCopper = amount * multiplier
                target.totalCopper += addedCopper
                characterService.persistPlayerState(target)
                characterService.publishState(target)
                succeed(
                    actor,
                    role,
                    SysopPermission.SET_STAT,
                    "god",
                    args,
                    "Granted $amount $denom ($addedCopper copper) to ${target.name}.",
                )
            }
            cmdLower == "good" -> {
                target.evilPoints = -100
                characterService.persistPlayerState(target)
                characterService.publishState(target)
                succeed(actor, role, SysopPermission.SET_STAT, "god", args, "Set ${target.name} alignment to Good (evil=-100).")
            }
            cmdLower == "saint" -> {
                target.evilPoints = -300
                characterService.persistPlayerState(target)
                characterService.publishState(target)
                succeed(actor, role, SysopPermission.SET_STAT, "god", args, "Set ${target.name} alignment to Saint (evil=-300).")
            }
            cmdLower == "neutral" -> {
                target.evilPoints = 0
                characterService.persistPlayerState(target)
                characterService.publishState(target)
                succeed(actor, role, SysopPermission.SET_STAT, "god", args, "Set ${target.name} alignment to Neutral (evil=0).")
            }
            cmdLower == "lawful" -> {
                target.isLawful = true
                target.evilPoints = minOf(target.evilPoints, -100)
                characterService.persistPlayerState(target)
                characterService.publishState(target)
                succeed(actor, role, SysopPermission.SET_STAT, "god", args, "Set ${target.name} to Lawful (evil=${target.evilPoints}).")
            }
            cmdLower == "unlawful" -> {
                target.isLawful = false
                target.evilPoints = maxOf(target.evilPoints, 40)
                characterService.persistPlayerState(target)
                characterService.publishState(target)
                succeed(actor, role, SysopPermission.SET_STAT, "god", args, "Set ${target.name} to Unlawful (evil=${target.evilPoints}).")
            }
            cmdLower == "me" || cmdLower == "here" || cmdLower == "summon" -> handleSummon(actor, target.name)
            cmdLower.startsWith("moveplayer ") || cmdLower.startsWith("move player ") -> {
                val dest = if (cmdLower.startsWith("moveplayer ")) cmd.substring(11).trim() else cmd.substring(12).trim()
                handleTeleport(context, actor, "${target.name} $dest", "teleport")
            }
            cmdLower.startsWith("speak ") -> {
                val msg = cmd.substring(6).trim()
                terminal.sendToRoom(
                    target.roomId,
                    listOf("The gods tell you: $msg" to MudColorRole.ROOM_NOTICE),
                    SYSOP_CATEGORY,
                )
                succeed(actor, role, SysopPermission.SET_STAT, "god", args, "Spoke to ${target.name}'s room: $msg")
            }
            cmdLower == "retrain" -> {
                target.characterPoints = max(target.characterPoints, target.race.baseCp)
                val dest = worldRepository.getRoom(DEFAULT_TOWN_ROOM_ID)?.id ?: target.roomId
                if (dest != target.roomId) movePlayerToRoom(target, dest, context = null)
                characterService.persistPlayerState(target)
                characterService.publishState(target)
                succeed(actor, role, SysopPermission.SET_STAT, "god", args, "Retrained ${target.name} (CP=${target.characterPoints}).")
            }
            cmdLower == "jail" -> handleJail(actor, target.name)
            cmdLower.startsWith("setlevel ") -> handleSetLevel(actor, "${target.name} ${cmd.substring(9).trim()}")
            cmdLower.startsWith("setrace ") -> handleSetRace(actor, "${target.name} ${cmd.substring(8).trim()}")
            cmdLower.startsWith("setclass ") -> handleSetClass(actor, "${target.name} ${cmd.substring(9).trim()}")
            cmdLower == "heal" -> handleHeal(actor, target.name)
            cmdLower.startsWith("giveitem ") -> handleGiveItem(actor, "${target.name} ${cmd.substring(9).trim()}", "giveitem")
            cmdLower.startsWith("grantspell ") -> handleGrantSpell(actor, "${target.name} ${cmd.substring(11).trim()}")
            else -> fail(
                actor,
                role,
                SysopPermission.SET_STAT,
                "god",
                args,
                "Unknown SYSOP GOD option '$cmd'. Run 'sys god' with no arguments for valid options.",
            )
        }
    }

    private fun resolveGodTargetAndCommand(
        actor: PlayerCharacter,
        trimmedArgs: String,
        firstSplit: List<String>,
    ): Pair<PlayerCharacter, String>? {
        val firstToken = firstSplit[0]
        if (firstToken.equals("self", ignoreCase = true) || firstToken.equals("me", ignoreCase = true)) {
            return actor to firstSplit[1].trim()
        }

        // Match full online character names first (longest name first so "First Last" beats "First").
        val lowerArgs = trimmedArgs.lowercase()
        val fullNameMatch = characterService.allCharacters()
            .sortedByDescending { it.name.length }
            .firstOrNull { player ->
                val lowerName = player.name.lowercase()
                lowerArgs.startsWith(lowerName) &&
                    trimmedArgs.length > lowerName.length &&
                    trimmedArgs[lowerName.length].isWhitespace()
            }
        if (fullNameMatch != null) {
            return fullNameMatch to trimmedArgs.substring(fullNameMatch.name.length).trim()
        }

        val singleTokenTarget = characterService.findByName(firstToken) ?: return null
        return singleTokenTarget to firstSplit[1].trim()
    }

    private suspend fun handleList(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.WHERE, "list", args) { role ->
        val parts = args.trim().split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        val kind = parts.getOrNull(0)?.lowercase().orEmpty()
        val filter = parts.getOrNull(1)?.trim().orEmpty()

        when (kind) {
            "users", "user", "players" -> {
                val players = characterService.allCharacters().sortedBy { it.name.lowercase() }
                val lines = mutableListOf("=== Online Users (${players.size}) ===")
                for (p in players) {
                    val pRole = authorizationService.resolveRole(p).displayName
                    val invisTag = when {
                        p.isSysopInvisible -> " [INVIS]"
                        p.isSysopNoAggro -> " [NOAGGRO]"
                        else -> ""
                    }
                    lines += "  ${p.name} (Lvl ${p.level} ${p.race.name} ${p.charClass.name}) @ ${p.roomId} [$pRole]$invisTag"
                }
                succeed(actor, role, SysopPermission.WHERE, "list", args, lines.first(), lines)
            }
            "evil" -> {
                val players = characterService.allCharacters()
                    .sortedWith(compareByDescending<PlayerCharacter> { it.evilPoints }.thenBy { it.name.lowercase() })
                val lines = mutableListOf("=== Online Evil Rankings (${players.size}) ===")
                for (p in players) {
                    lines += "  ${p.name}: evil=${p.evilPoints} lawful=${p.isLawful} @ ${p.roomId}"
                }
                succeed(actor, role, SysopPermission.WHERE, "list", args, lines.first(), lines)
            }
            "gang" -> {
                if (filter.isEmpty()) {
                    return@authorized fail(actor, role, SysopPermission.WHERE, "list", args, "Usage: sys list gang <gangName>")
                }
                val gang = gangRepository?.findGangByName(filter)
                    ?: return@authorized fail(actor, role, SysopPermission.WHERE, "list", args, "Gang '$filter' not found.")
                val lines = mutableListOf("=== Gang: ${gang.name} (${gang.members.size} members) ===")
                for (m in gang.members) {
                    lines += "  ${m.playerName} (${m.rank.name})"
                }
                succeed(actor, role, SysopPermission.WHERE, "list", args, lines.first(), lines)
            }
            "limited", "items" -> {
                val matches = itemCatalog.allItems()
                    .filter { filter.isEmpty() || it.name.contains(filter, ignoreCase = true) || it.id.toString() == filter }
                    .sortedBy { it.id }
                val lines = mutableListOf("=== Catalog Items (${matches.size} matched, showing up to $MAX_LIST_RESULTS) ===")
                for (item in matches.take(MAX_LIST_RESULTS)) {
                    lines += "  #${item.id} ${item.name} [${item.itemType.name}]"
                }
                succeed(actor, role, SysopPermission.WHERE, "list", args, lines.first(), lines)
            }
            "spells" -> {
                val matches = spellCatalog.allSpells()
                    .filter {
                        filter.isEmpty() ||
                            it.name.contains(filter, ignoreCase = true) ||
                            it.shortName.contains(filter, ignoreCase = true) ||
                            it.id.toString() == filter
                    }
                    .sortedBy { it.id }
                val lines = mutableListOf("=== Catalog Spells (${matches.size} matched, showing up to $MAX_LIST_RESULTS) ===")
                for (sp in matches.take(MAX_LIST_RESULTS)) {
                    lines += "  #${sp.id} ${sp.name} (${sp.shortName}) [${sp.school.name} Lvl ${sp.minLevel}]"
                }
                succeed(actor, role, SysopPermission.WHERE, "list", args, lines.first(), lines)
            }
            "rooms" -> {
                val matches = worldRepository.allRooms()
                    .filter {
                        filter.isEmpty() ||
                            it.name.contains(filter, ignoreCase = true) ||
                            it.id.contains(filter, ignoreCase = true)
                    }
                    .sortedBy { it.id }
                val lines = mutableListOf("=== World Rooms (${matches.size} matched, showing up to $MAX_LIST_RESULTS) ===")
                for (r in matches.take(MAX_LIST_RESULTS)) {
                    lines += "  [${r.id}] ${r.name} (${r.biome})"
                }
                succeed(actor, role, SysopPermission.WHERE, "list", args, lines.first(), lines)
            }
            else -> fail(
                actor,
                role,
                SysopPermission.WHERE,
                "list",
                args,
                "Usage: sys list <users|evil|gang <name>|limited|items [q]|spells [q]|rooms [q]>",
            )
        }
    }

    private suspend fun handleReport(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.INSPECT_PLAYER, "report", args) { role ->
        val parts = args.trim().split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        val kind = parts.getOrNull(0)?.lowercase().orEmpty()
        when (kind) {
            "users" -> {
                val mask = parts.getOrNull(1)?.trim().orEmpty()
                val players = characterService.allCharacters()
                    .filter { mask.isEmpty() || it.name.contains(mask, ignoreCase = true) }
                    .sortedBy { it.name.lowercase() }
                val lines = mutableListOf("=== Sysop Report: Users (${players.size}) ===")
                for (p in players) {
                    lines += "  ${p.name} | Lvl ${p.level} ${p.race.name} ${p.charClass.name} | Room ${p.roomId} | Copper ${p.totalCopper}"
                }
                succeed(actor, role, SysopPermission.INSPECT_PLAYER, "report", args, lines.first(), lines)
            }
            "", "summary" -> {
                val players = characterService.allCharacters()
                val mobs = monsterService.getAllActiveMonsters()
                val rooms = worldRepository.allRooms()
                val items = itemCatalog.allItems()
                val spells = spellCatalog.allSpells()
                val lines = listOf(
                    "=== Sysop Realm Report ===",
                    "Online Players: ${players.size} | Active Monsters: ${mobs.size}",
                    "Loaded Rooms: ${rooms.size} | Catalog Items: ${items.size} | Catalog Spells: ${spells.size}",
                    "Arena Combat Mode: ${if (arenaCombatModeFlag.get()) "COMBAT (deaths count)" else "NORMAL (safe)"}",
                )
                succeed(actor, role, SysopPermission.INSPECT_PLAYER, "report", args, lines.first(), lines)
            }
            else -> fail(actor, role, SysopPermission.INSPECT_PLAYER, "report", args, "Usage: sys report <users [mask]|summary>")
        }
    }

    private suspend fun handleBuffers(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.ROOM_INFO, "buffers", args) { role ->
        when (args.trim().lowercase()) {
            "save" -> {
                val online = characterService.allCharacters()
                for (p in online) {
                    characterService.persistPlayerState(p)
                }
                succeed(actor, role, SysopPermission.ROOM_INFO, "buffers", args, "Saved state for ${online.size} online player(s).")
            }
            "clear" -> succeed(actor, role, SysopPermission.ROOM_INFO, "buffers", args, "Runtime buffers cleared.")
            else -> {
                val activeMobs = monsterService.getAllActiveMonsters()
                val activeMobRooms = activeMobs.map { it.roomId }.toSet().size
                val lines = listOf(
                    "=== Sysop Buffers ===",
                    "Online Players:       ${characterService.allCharacters().size}",
                    "Active Monster Rooms: $activeMobRooms",
                    "Active Monsters:      ${activeMobs.size}",
                    "Loaded World Rooms:   ${worldRepository.allRooms().size}",
                    "Commands: sys buffers save | sys buffers clear",
                )
                succeed(actor, role, SysopPermission.ROOM_INFO, "buffers", args, lines.first(), lines)
            }
        }
    }

    private suspend fun handleDiagnostics(
        actor: PlayerCharacter,
    ): SysopCommandResult = authorized(actor, SysopPermission.ROOM_INFO, "diag", "") { role ->
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / BYTES_PER_MB
        val maxMb = rt.maxMemory() / BYTES_PER_MB
        val lines = listOf(
            "=== Server Diagnostics ===",
            "JVM Heap: ${usedMb}MB / ${maxMb}MB | Processors: ${rt.availableProcessors()}",
            "Online Players: ${characterService.allCharacters().size} | Active Monsters: ${monsterService.getAllActiveMonsters().size}",
            "Loaded Rooms: ${worldRepository.allRooms().size} | Items: ${itemCatalog.allItems().size} | Spells: ${spellCatalog.allSpells().size}",
        )
        succeed(actor, role, SysopPermission.ROOM_INFO, "diag", "", lines.first(), lines)
    }

    private suspend fun handleConfigure(
        actor: PlayerCharacter,
    ): SysopCommandResult = authorized(actor, SysopPermission.ROOM_INFO, "configure", "") { role ->
        val cfg = serverConfig?.realm
        val lines = if (cfg != null) {
            listOf(
                "=== Runtime Realm Configuration ===",
                "Mode: ${cfg.realmModeLabel} (pvp=${cfg.pvpEnabled}) | CorpseLootProtection: ${cfg.corpseLootProtection}",
                "XP Multiplier: ${cfg.xpRateMultiplier}x | Respawn Multiplier: ${cfg.respawnRateMultiplier}x",
                "Combat Round: ${cfg.combatRoundIntervalMs}ms | Base Movement: ${cfg.baseMovementIntervalMs}ms",
                "Corpse Decomp: ${cfg.corpseDecompositionSeconds}s | Snapshot Interval: ${cfg.snapshotIntervalSeconds}s",
            )
        } else {
            listOf("Runtime ServerConfig is not wired; using default gameplay settings.")
        }
        succeed(actor, role, SysopPermission.ROOM_INFO, "configure", "", lines.first(), lines)
    }

    private suspend fun handleReset(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.RESET_ROOM, "reset", args) { role ->
        val tokens = args.trim().split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (tokens.isEmpty()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.RESET_ROOM,
                "reset",
                args,
                "Usage: sys reset room [roomId] OR sys reset area [mapNumber]",
            )
        }
        when (tokens[0].lowercase()) {
            "room" -> {
                val roomId = tokens.getOrNull(1) ?: actor.roomId
                handleResetRoom(actor, roomId, "reset")
            }
            "area" -> {
                val targetMap = tokens.getOrNull(1)?.toIntOrNull()
                    ?: worldRepository.getRoom(actor.roomId)?.mapNumber
                    ?: 1
                val areaRooms = worldRepository.allRooms().filter { it.mapNumber == targetMap }
                var totalRespawned = 0
                for (r in areaRooms) {
                    totalRespawned += monsterService.resetRoomSpawns(r.id)
                }
                succeed(
                    actor,
                    role,
                    SysopPermission.RESET_ROOM,
                    "reset",
                    args,
                    "Reset area map #$targetMap (${areaRooms.size} rooms, respawned $totalRespawned mob(s)).",
                )
            }
            else -> fail(
                actor,
                role,
                SysopPermission.RESET_ROOM,
                "reset",
                args,
                "Usage: sys reset room [roomId] OR sys reset area [mapNumber]",
            )
        }
    }

    private suspend fun handleCleanup(
        actor: PlayerCharacter,
    ): SysopCommandResult = authorized(actor, SysopPermission.RESET_ROOM, "cleanup", "") { role ->
        val report = roomResetService?.processRoomReset()
        val msg = if (report != null) {
            "Manual cleanup complete: decayed=${report.decayedItemCount} items, reset=${report.resetDoorCount} doors, ${report.resetSecretExitCount} secrets."
        } else {
            "Manual cleanup complete (RoomResetService not wired in this runtime)."
        }
        succeed(actor, role, SysopPermission.RESET_ROOM, "cleanup", "", msg)
    }

    private suspend fun handleBoard(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.BOARD_RESET, "board", args) { role ->
        val tokens = args.trim().split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (tokens.isEmpty() || !tokens[0].equals("reset", ignoreCase = true)) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.BOARD_RESET,
                "board",
                args,
                "Usage: sys board reset confirm",
            )
        }
        if (tokens.size < 2 || !tokens[1].equals("confirm", ignoreCase = true)) {
            val lines = listOf(
                "WARNING: 'sys board reset confirm' clears all non-permanent ground loot and respawns all rooms.",
                "Type 'sys board reset confirm' to proceed.",
            )
            return@authorized fail(actor, role, SysopPermission.BOARD_RESET, "board", args, lines.joinToString(" "))
        }

        var clearedRooms = 0
        var respawnedMobs = 0
        for (room in worldRepository.allRooms()) {
            groundRepository.clearRoom(room.id, includePermanent = false)
            respawnedMobs += monsterService.resetRoomSpawns(room.id)
            clearedRooms++
        }
        roomResetService?.processRoomReset()
        succeed(
            actor,
            role,
            SysopPermission.BOARD_RESET,
            "board",
            args,
            "Board reset complete across $clearedRooms room(s) ($respawnedMobs monster(s) respawned).",
        )
    }

    private suspend fun handleArena(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.SET_STAT, "arena", args) { role ->
        when (args.trim().lowercase()) {
            "", "status" -> {
                val status = if (arenaCombatModeFlag.get()) {
                    "Arena rooms are in COMBAT mode (death DOES count)."
                } else {
                    "Arena rooms are in NORMAL mode (death does not count)."
                }
                succeed(actor, role, SysopPermission.SET_STAT, "arena", args, status)
            }
            "normal" -> {
                arenaCombatModeFlag.set(false)
                succeed(actor, role, SysopPermission.SET_STAT, "arena", args, "Arena rooms are now in NORMAL mode (death does not count).")
            }
            "combat" -> {
                arenaCombatModeFlag.set(true)
                succeed(actor, role, SysopPermission.SET_STAT, "arena", args, "Arena rooms are now in COMBAT mode (death DOES count).")
            }
            else -> fail(actor, role, SysopPermission.SET_STAT, "arena", args, "Usage: sys arena [status|normal|combat]")
        }
    }

    private suspend fun handleAccess(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.MANAGE_ACCESS, "access", args) { role ->
        val tokens = args.trim().split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (tokens.size < MIN_SPLIT_TOKENS) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.MANAGE_ACCESS,
                "access",
                args,
                "Usage: sys access <playerName> <none|mod|gm|sysop|superadmin|on|off>",
            )
        }
        val targetName = tokens[0]
        val newRole = when (tokens[1].lowercase()) {
            "none", "off", "revoke", "player" -> SysopRole.NONE
            "mod", "moderator", "tester" -> SysopRole.MODERATOR
            "gm", "gamemaster", "game_master" -> SysopRole.GAME_MASTER
            "sysop", "on", "admin" -> SysopRole.SYSOP
            "superadmin", "super_admin", "super" -> SysopRole.SUPER_ADMIN
            else -> return@authorized fail(
                actor,
                role,
                SysopPermission.MANAGE_ACCESS,
                "access",
                args,
                "Unknown role '${tokens[1]}'. Use: none, mod, gm, sysop, superadmin, on, or off.",
            )
        }
        authorizationService.assignRoleToPlayerName(targetName, newRole)
        val online = characterService.findByName(targetName)
        if (online != null) {
            authorizationService.assignRoleToSession(online.sessionId, newRole)
            terminal.sendLineToSession(
                online.sessionId,
                "${actor.name} updated your sysop access to ${newRole.displayName}.",
                MudColorRole.SPELL_BENEFICIAL,
                SYSOP_CATEGORY,
            )
        }
        succeed(
            actor,
            role,
            SysopPermission.MANAGE_ACCESS,
            "access",
            args,
            "Set sysop access for ${online?.name ?: targetName} to ${newRole.displayName}.",
        )
    }

    private suspend fun handleQuest(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.INSPECT_PLAYER, "quest", args) { role ->
        val qService = questService
        val qRepo = questRepository
        if (qService == null || qRepo == null) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.INSPECT_PLAYER,
                "quest",
                args,
                "Quest service is not wired on this server.",
            )
        }

        val tokens = args.trim().split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (tokens.isEmpty()) {
            val allQuests = qRepo.findAllQuests()
            val lines = mutableListOf(
                "Usage: sys quest <player> [<questSlugOrId> <accept|complete|reset>]",
                "Registered quests (${allQuests.size}):",
            )
            for (q in allQuests) {
                lines += "  #${q.id} ${q.slug} — ${q.title} (Lvl ${q.minLevel})"
            }
            return@authorized succeed(actor, role, SysopPermission.INSPECT_PLAYER, "quest", args, lines.first(), lines)
        }

        val target = characterService.findByName(tokens[0])
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.INSPECT_PLAYER,
                "quest",
                args,
                "Player '${tokens[0]}' not found online.",
            )

        if (tokens.size == 1) {
            val active = qService.listActiveQuests(target)
            val completed = qService.listCompletedQuests(target)
            val lines = mutableListOf("=== Quests for ${target.name} (active=${active.size}, completed=${completed.size}) ===")
            for ((def, prog) in active) {
                val doneCount = prog.objectives.values.count { it.completed }
                lines += "  [ACTIVE] #${def.id} ${def.title} (${def.slug}) $doneCount/${def.objectives.size} objectives"
            }
            for ((def, _) in completed) {
                lines += "  [DONE]   #${def.id} ${def.title} (${def.slug})"
            }
            if (active.isEmpty() && completed.isEmpty()) {
                lines += "  (no quests started)"
            }
            return@authorized succeed(actor, role, SysopPermission.INSPECT_PLAYER, "quest", args, lines.first(), lines)
        }

        val questKey = tokens[1]
        val questDef = questKey.toIntOrNull()?.let { qRepo.findQuestById(it) } ?: qRepo.findQuestBySlug(questKey)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.INSPECT_PLAYER,
                "quest",
                args,
                "Unknown quest '$questKey'.",
            )

        val action = tokens.getOrNull(2)?.lowercase()
        if (action == null) {
            val prog = qRepo.getPlayerQuest(target.sessionId, questDef.id)
            val summary = if (prog == null) {
                "${target.name} — ${questDef.title} (#${questDef.id}): not started"
            } else {
                val doneCount = prog.objectives.values.count { it.completed }
                "${target.name} — ${questDef.title} (#${questDef.id}): ${prog.status.name} ($doneCount/${questDef.objectives.size} objectives)"
            }
            return@authorized succeed(actor, role, SysopPermission.INSPECT_PLAYER, "quest", args, summary)
        }

        when (action) {
            "accept", "start" -> {
                val progress = PlayerQuestProgress(
                    playerId = target.sessionId,
                    questId = questDef.id,
                    status = QuestStatus.ACTIVE,
                    startedAtEpochMs = System.currentTimeMillis(),
                    objectives = questDef.objectives.associate {
                        it.id to PlayerObjectiveProgress(objectiveId = it.id, currentCount = 0, completed = false)
                    },
                )
                qRepo.savePlayerQuest(progress)
                succeed(actor, role, SysopPermission.INSPECT_PLAYER, "quest", args, "Started quest '${questDef.title}' for ${target.name}.")
            }
            "complete", "done" -> {
                val now = System.currentTimeMillis()
                val progress = PlayerQuestProgress(
                    playerId = target.sessionId,
                    questId = questDef.id,
                    status = QuestStatus.COMPLETED,
                    startedAtEpochMs = now,
                    completedAtEpochMs = now,
                    objectives = questDef.objectives.associate {
                        it.id to PlayerObjectiveProgress(objectiveId = it.id, currentCount = it.requiredCount, completed = true)
                    },
                )
                qRepo.savePlayerQuest(progress)
                succeed(actor, role, SysopPermission.INSPECT_PLAYER, "quest", args, "Marked quest '${questDef.title}' COMPLETED for ${target.name}.")
            }
            "reset", "clear", "abandon" -> {
                val progress = PlayerQuestProgress(
                    playerId = target.sessionId,
                    questId = questDef.id,
                    status = QuestStatus.ABANDONED,
                    startedAtEpochMs = System.currentTimeMillis(),
                    objectives = emptyMap(),
                )
                qRepo.savePlayerQuest(progress)
                succeed(actor, role, SysopPermission.INSPECT_PLAYER, "quest", args, "Reset quest '${questDef.title}' for ${target.name}.")
            }
            else -> fail(
                actor,
                role,
                SysopPermission.INSPECT_PLAYER,
                "quest",
                args,
                "Usage: sys quest <player> <questSlugOrId> <accept|complete|reset>",
            )
        }
    }

    private suspend fun handleDisbandGang(
        actor: PlayerCharacter,
        args: String,
    ): SysopCommandResult = authorized(actor, SysopPermission.BAN_PLAYER, "disband", args) { role ->
        val gangName = args.trim()
        if (gangName.isEmpty()) {
            return@authorized fail(actor, role, SysopPermission.BAN_PLAYER, "disband", args, "Usage: sys disband <gangName>")
        }
        val repo = gangRepository
            ?: return@authorized fail(actor, role, SysopPermission.BAN_PLAYER, "disband", args, "Gang repository is not available.")
        val gang = repo.findGangByName(gangName)
            ?: return@authorized fail(actor, role, SysopPermission.BAN_PLAYER, "disband", args, "Gang '$gangName' not found.")
        repo.deleteGang(gang.id)
        succeed(actor, role, SysopPermission.BAN_PLAYER, "disband", args, "Disbanded gang '${gang.name}' (${gang.members.size} member(s)).")
    }

    private fun resolveRace(catalog: CharacterCatalogRepository, query: String): RaceDefinition? =
        query.toIntOrNull()?.let { catalog.getRace(it) } ?: catalog.findRace(query)

    private fun resolveClass(catalog: CharacterCatalogRepository, query: String): ClassDefinition? =
        query.toIntOrNull()?.let { catalog.getClass(it) } ?: catalog.findClass(query)

    private fun findJailRoom(): RoomData? {
        val rooms = worldRepository.allRooms()
        return rooms.firstOrNull { it.name.contains("jail", ignoreCase = true) }
            ?: rooms.firstOrNull { it.name.contains("prison", ignoreCase = true) }
            ?: rooms.firstOrNull { it.name.contains("cell", ignoreCase = true) }
            ?: worldRepository.getRoom(DEFAULT_JAIL_ROOM_ID)
            ?: rooms.firstOrNull()
    }

    // =========================================================================
    // Internal Helpers
    // =========================================================================

    private suspend fun authorized(
        actor: PlayerCharacter,
        permission: SysopPermission,
        command: String,
        arguments: String,
        block: suspend (SysopRole) -> SysopCommandResult,
    ): SysopCommandResult {
        return when (val auth = authorizationService.requirePermission(actor, permission, command, arguments)) {
            is SysopAuthorizationResult.Denied -> {
                emitLines(actor.sessionId, listOf(auth.reason), MudColorRole.COMBAT_HIT)
                SysopCommandResult(
                    success = false,
                    authorized = false,
                    message = auth.reason,
                    auditEntry = auth.auditEntry,
                )
            }
            is SysopAuthorizationResult.Allowed -> block(auth.role)
        }
    }

    private suspend fun succeed(
        actor: PlayerCharacter,
        role: SysopRole,
        permission: SysopPermission,
        command: String,
        arguments: String,
        message: String,
        lines: List<String> = listOf(message),
    ): SysopCommandResult {
        val audit = auditRepository.record(
            SysopAuditEntry(
                actorSessionId = actor.sessionId,
                actorName = actor.name,
                actorAccountId = actor.accountId,
                actorRole = role,
                command = command,
                arguments = arguments,
                permission = permission,
                outcome = SysopAuditOutcome.ALLOWED,
                detail = message,
            ),
        )
        emitLines(actor.sessionId, lines, MudColorRole.STAT_VALUE)
        return SysopCommandResult(
            success = true,
            authorized = true,
            message = message,
            lines = lines,
            auditEntry = audit,
        )
    }

    private suspend fun fail(
        actor: PlayerCharacter,
        role: SysopRole,
        permission: SysopPermission,
        command: String,
        arguments: String,
        reason: String,
    ): SysopCommandResult {
        val audit = auditRepository.record(
            SysopAuditEntry(
                actorSessionId = actor.sessionId,
                actorName = actor.name,
                actorAccountId = actor.accountId,
                actorRole = role,
                command = command,
                arguments = arguments,
                permission = permission,
                outcome = SysopAuditOutcome.FAILED,
                detail = reason,
            ),
        )
        emitLines(actor.sessionId, listOf(reason), MudColorRole.COMBAT_HIT)
        return SysopCommandResult(
            success = false,
            authorized = true,
            message = reason,
            auditEntry = audit,
        )
    }

    private suspend fun emitLines(sessionId: String, lines: List<String>, colorRole: String) {
        for (line in lines) {
            terminal.sendLineToSession(sessionId, line, colorRole, SYSOP_CATEGORY)
        }
    }

    private suspend fun movePlayerToRoom(
        target: PlayerCharacter,
        destinationRoomId: String,
        context: ClientEventContext?,
    ) {
        val oldRoomId = target.roomId
        clearPlayerCombatState(target)
        target.roomId = destinationRoomId
        worldNavigationService.enterWorld(target.sessionId, destinationRoomId)
        if (context != null) {
            context.unsubscribe("room:${target.realmId}:$oldRoomId")
            context.subscribe("room:${target.realmId}:$destinationRoomId")
        }
        characterService.publishState(target)
        roomFormatter?.emitRoomLook(target, forceVerbose = true)
    }

    private suspend fun disconnectTargetPlayer(target: PlayerCharacter, notice: String) {
        terminal.sendLineToSession(target.sessionId, notice, MudColorRole.DEATH, SYSOP_CATEGORY)
        clearPlayerCombatState(target)
        worldNavigationService.clearSession(target.sessionId)
        characterService.removeSession(target.sessionId)
    }

    private fun clearPlayerCombatState(player: PlayerCharacter) {
        player.inCombat = false
        player.combatTargetInstanceId = null
        player.combatTargetName = ""
        player.pendingAction = PendingCombatAction.NONE
        player.pendingSpellId = null
    }

    private fun clearCombatTargetingMob(mobInstanceId: String) {
        for (player in characterService.allCharacters()) {
            if (player.combatTargetInstanceId == mobInstanceId) {
                clearPlayerCombatState(player)
            }
        }
    }

    private fun resolveItemTemplate(query: String): ItemTemplate? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        return trimmed.toIntOrNull()?.let { itemCatalog.getById(it) }
            ?: itemCatalog.findByName(trimmed)
    }

    private fun resolveSpell(query: String): SpellDefinition? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        return trimmed.toIntOrNull()?.let { spellCatalog.getById(it) }
            ?: spellCatalog.findByNameOrShort(trimmed)
    }

    private fun normalizeKey(name: String): String = name.trim().lowercase()

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
        private const val SPLIT_COMMAND_AND_ARGS = 2
        private const val SINGLE_TOKEN_COUNT = 1
        private const val MIN_SPLIT_TOKENS = 2
        private const val MAX_TELEPORT_TOKENS = 2
        private const val SETSTAT_TOKEN_COUNT = 3
        private const val MAX_WHERE_RESULTS = 25
        private const val CUSTOM_SPAWN_TEMPLATE_BASE = 90_000
        private const val CUSTOM_SPAWN_TEMPLATE_MODULO = 9_999
        private const val DEFAULT_AUDIT_VIEW_LIMIT = 10
        private const val MIN_AUDIT_VIEW_LIMIT = 1
        private const val MAX_AUDIT_VIEW_LIMIT = 50
        private const val MIN_LEVEL = 1
        private const val MAX_LEVEL = 100
        private const val MIN_HP_VALUE = 1
        private const val MAX_STAT_POOL = 999_999
        private const val MIN_EVIL_POINTS = -10_000
        private const val MAX_EVIL_POINTS = 10_000
        private const val MAX_LIVES = 99
        private const val MAX_CP = 10_000
        private const val MIN_PRIMARY_STAT = 1
        private const val MAX_PRIMARY_STAT = 200
        private const val SYSOP_CATEGORY = "sysop"
        private const val SYSOP_BROADCAST_CATEGORY = "sysop_broadcast"
        private const val GLOBAL_SCOPE = "global"
        private const val DEFAULT_MODERATION_REASON = "Policy violation"
        private const val MAX_GIVE_ITEM_QTY = 50
        private const val MAX_LIST_RESULTS = 40
        private const val MAP_RADIUS = 3
        private const val LIGHTNING_MIN_DAMAGE = 25
        private const val LIGHTNING_MAX_DAMAGE = 120
        private const val BYTES_PER_MB = 1024L * 1024L
        private const val DEFAULT_TOWN_ROOM_ID = "1/1"
        private const val PARDON_RELEASE_ROOM_ID = "1/2140"
        private const val DEFAULT_JAIL_ROOM_ID = "1/1076"

        private val NAMED_GOTO_LOCATIONS: Map<String, String> = mapOf(
            "SILVERMERE" to "1/224",
            "TOWN" to "1/224",
            "NEWHAVEN" to "1/2140",
            "SHADOWMERE" to "5/2",
            "RHUDAUR" to "2/2523",
            "BANK" to "14/1",
            "DESERT" to "12/1",
            "TUNDRA" to "10/35",
            "SEWERS" to "1/766",
            "TEMPLE" to "13/1",
            "CRATER" to "6/1",
            "GRAVEYARD" to "1/816",
            "JUNGLE" to "16/1",
            "MOUNTAIN" to "16/838",
        )
    }
}
