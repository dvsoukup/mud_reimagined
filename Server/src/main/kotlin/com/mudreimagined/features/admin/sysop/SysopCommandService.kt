package com.mudreimagined.features.admin.sysop

import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PendingCombatAction
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.RoomFormatter
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemTemplate
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.features.magic.SpellDefinition
import com.mudreimagined.features.messages.MessageCatalogRepository
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.realm.RealmService
import com.mudreimagined.features.world.navigation.WorldNavigationService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.features.world.tick.RoomResetService
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.styledSegmentProto
import com.mudreimagined.protocol.terminalOutputEvent
import com.mudreimagined.shared.bus.ClientEventContext
import com.mudreimagined.shared.bus.MessageBus
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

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
) {
    private val moderationByPlayerName = ConcurrentHashMap<String, PlayerModerationState>()
    private val bannedAccountIds = ConcurrentHashMap<Int, PlayerModerationState>()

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
            "teleport", "goto" -> handleTeleport(context, actor, subArgs)
            "summon" -> handleSummon(actor, subArgs)
            "where" -> handleWhere(actor, subArgs)
            "roominfo" -> handleRoomInfo(actor, subArgs)
            "spawn" -> handleSpawn(actor, subArgs)
            "despawn" -> handleDespawnOrSlay(actor, subArgs, slay = false)
            "slay" -> handleDespawnOrSlay(actor, subArgs, slay = true)
            "createitem" -> handleCreateItem(actor, subArgs)
            "giveitem", "grantitem" -> handleGiveItem(actor, subArgs, subcommand)
            "boardreset", "resetroom" -> handleResetRoom(actor, subArgs, subcommand)
            "reloadcontent" -> handleReloadContent(actor)
            "inspect", "stat" -> handleInspect(actor, subArgs, subcommand)
            "setstat" -> handleSetStat(actor, subArgs)
            "heal" -> handleHeal(actor, subArgs)
            "grantspell" -> handleGrantSpell(actor, subArgs)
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
    fun isAccountBanned(accountId: Int): Boolean =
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
            "Navigation: sys teleport [player] <roomId> | sys goto <roomId> | sys summon <player> | sys where <query> | sys roominfo [roomId]",
            "World:      sys spawn <templateId|name> [name] [hostile] | sys despawn <mob> | sys slay <mob> | sys resetroom [roomId] | sys reloadcontent",
            "Items:      sys createitem <itemId|name> [room|player] | sys giveitem <player> <itemId|name> | sys grantitem <player> <itemId|name>",
            "Character:  sys inspect [player] | sys setstat <player> <stat> <value> | sys heal [player] | sys grantspell <player> <spellId|name>",
            "Moderation: sys kick <player> [reason] | sys mute/unmute <player> [reason] | sys ban/unban <player> [reason] | sys broadcast <msg> | sys auditlog [count]",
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
    ): SysopCommandResult = authorized(actor, SysopPermission.TELEPORT, "teleport", args) { role ->
        val tokens = args.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (tokens.isEmpty() || tokens.size > MAX_TELEPORT_TOKENS) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.TELEPORT,
                "teleport",
                args,
                "Usage: sys teleport <roomId> OR sys teleport <player> <roomId>",
            )
        }

        val (target, targetRoomId) = if (tokens.size == SINGLE_TOKEN_COUNT) {
            actor to tokens[0]
        } else {
            val found = characterService.findByName(tokens[0])
                ?: return@authorized fail(
                    actor,
                    role,
                    SysopPermission.TELEPORT,
                    "teleport",
                    args,
                    "Player '${tokens[0]}' not found online.",
                )
            found to tokens[1]
        }

        val room = worldRepository.getRoom(targetRoomId)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.TELEPORT,
                "teleport",
                args,
                "Room '$targetRoomId' does not exist.",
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
        succeed(actor, role, SysopPermission.TELEPORT, "teleport", args, msg)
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
        val parts = args.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        if (parts.size < MIN_SPLIT_TOKENS || parts[1].isBlank()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                cmdName,
                args,
                "Usage: sys $cmdName <playerName> <itemId|itemName>",
            )
        }
        val target = characterService.findByName(parts[0])
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                cmdName,
                args,
                "Player '${parts[0]}' not found online.",
            )
        val template = resolveItemTemplate(parts[1])
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                cmdName,
                args,
                "Item '${parts[1]}' not found in item catalog.",
            )
        val instance = itemCatalog.createInstance(template.id)
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.CREATE_ITEM,
                cmdName,
                args,
                "Could not instantiate item #${template.id}.",
            )

        target.inventory.add(instance)
        characterService.publishState(target)
        if (target.sessionId != actor.sessionId) {
            terminal.sendLineToSession(
                target.sessionId,
                "${actor.name} grants you ${template.name}.",
                MudColorRole.COMBAT_GOOD,
                SYSOP_CATEGORY,
            )
        }
        val msg = "Granted ${template.name} (#${template.id}) to ${target.name}."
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
        val parts = args.split(WHITESPACE_REGEX, limit = SPLIT_COMMAND_AND_ARGS)
        if (parts.size < MIN_SPLIT_TOKENS || parts[1].isBlank()) {
            return@authorized fail(
                actor,
                role,
                SysopPermission.GRANT_SPELL,
                "grantspell",
                args,
                "Usage: sys grantspell <playerName> <spellId|spellName>",
            )
        }

        val target = characterService.findByName(parts[0])
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.GRANT_SPELL,
                "grantspell",
                args,
                "Player '${parts[0]}' not found online.",
            )
        val spell = resolveSpell(parts[1])
            ?: return@authorized fail(
                actor,
                role,
                SysopPermission.GRANT_SPELL,
                "grantspell",
                args,
                "Spell '${parts[1]}' not found in spell catalog.",
            )

        target.knownSpellIds.add(spell.id)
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

            val accountId = targetOnline?.accountId ?: parts[0].toIntOrNull()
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
    }
}
