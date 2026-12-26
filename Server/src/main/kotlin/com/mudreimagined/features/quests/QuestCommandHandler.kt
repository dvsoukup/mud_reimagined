package com.mudreimagined.features.quests

import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.reputation.ReputationService

/**
 * Clean command handler helper for Quest (F-017) and Reputation (F-034) player commands,
 * keeping [com.mudreimagined.features.commands.CommandService] minimal and decoupled.
 */
class QuestCommandHandler(
    private val questService: QuestService,
    private val reputationService: ReputationService,
    private val characterService: CharacterService,
    private val terminal: TerminalEmitter,
) {
    /**
     * Handles `quest` / `quests` commands (active log, `available`, `completed`, or `accept`/`complete`/`abandon`).
     */
    suspend fun handleQuestsCommand(player: PlayerCharacter, args: String) {
        val trimmed = args.trim()
        val sessionId = player.sessionId
        when {
            trimmed.isEmpty() || trimmed.equals("active", ignoreCase = true) -> {
                val active = questService.listActiveQuests(player)
                val available = questService.listAvailableQuests(player, player.roomId)
                if (active.isEmpty()) {
                    terminal.sendLineToSession(sessionId, "You have no active quests.", MudColorRole.DEFAULT, "system")
                } else {
                    terminal.sendLineToSession(sessionId, "=== Active Quests ===", MudColorRole.ROOM_NAME, "system")
                    for ((quest, progress) in active) {
                        val readyTag = if (progress.areAllObjectivesCompleted(quest)) " [READY TO COMPLETE]" else ""
                        terminal.sendLineToSession(
                            sessionId,
                            "  [${quest.id}] ${quest.title} (${quest.slug})$readyTag",
                            MudColorRole.STAT_VALUE,
                            "system",
                        )
                        for (obj in quest.objectives) {
                            val objProg = progress.objectives[obj.id]
                            val count = objProg?.currentCount ?: 0
                            val check = if (objProg?.completed == true) "x" else " "
                            terminal.sendLineToSession(
                                sessionId,
                                "      [$check] ${obj.description} ($count/${obj.requiredCount})",
                                MudColorRole.DEFAULT,
                                "system",
                            )
                        }
                    }
                }
                if (available.isNotEmpty()) {
                    terminal.sendLineToSession(sessionId, "Available quests here:", MudColorRole.STAT_LABEL, "system")
                    for (q in available) {
                        terminal.sendLineToSession(
                            sessionId,
                            "  [${q.id}] ${q.title} (${q.slug}) - offered by ${q.giverNpcName} (use: accept ${q.slug})",
                            MudColorRole.COMBAT_GOOD,
                            "system",
                        )
                    }
                }
            }

            trimmed.equals("available", ignoreCase = true) -> {
                val available = questService.listAvailableQuests(player, player.roomId)
                if (available.isEmpty()) {
                    terminal.sendLineToSession(sessionId, "No quests are available for you here.", MudColorRole.DEFAULT, "system")
                } else {
                    terminal.sendLineToSession(sessionId, "=== Available Quests Here ===", MudColorRole.ROOM_NAME, "system")
                    for (q in available) {
                        terminal.sendLineToSession(
                            sessionId,
                            "  [${q.id}] ${q.title} (${q.slug}) - ${q.description}",
                            MudColorRole.STAT_VALUE,
                            "system",
                        )
                    }
                }
            }

            trimmed.equals("completed", ignoreCase = true) -> {
                val completed = questService.listCompletedQuests(player)
                if (completed.isEmpty()) {
                    terminal.sendLineToSession(sessionId, "You have not completed any quests yet.", MudColorRole.DEFAULT, "system")
                } else {
                    terminal.sendLineToSession(sessionId, "=== Completed Quests ===", MudColorRole.ROOM_NAME, "system")
                    for ((q, _) in completed) {
                        terminal.sendLineToSession(sessionId, "  [${q.id}] ${q.title}", MudColorRole.COMBAT_GOOD, "system")
                    }
                }
            }

            else -> {
                terminal.sendLineToSession(
                    sessionId,
                    "Usage: quests [active|available|completed], accept <quest>, complete <quest>, abandon <quest>",
                    MudColorRole.DEFAULT,
                    "system",
                )
            }
        }
    }

    /**
     * Handles `accept <quest>` command.
     */
    suspend fun handleAccept(player: PlayerCharacter, args: String) {
        val sessionId = player.sessionId
        if (args.isBlank()) {
            terminal.sendLineToSession(sessionId, "Accept which quest? Usage: accept <quest-slug-or-id>", MudColorRole.DEFAULT, "system")
            return
        }
        questService.acceptQuest(player, args)
            .onSuccess { progress ->
                val quest = questService.listActiveQuests(player).firstOrNull { it.second.questId == progress.questId }?.first
                val title = quest?.title ?: args
                terminal.sendLineToSession(sessionId, "Quest accepted: $title", MudColorRole.COMBAT_GOOD, "system")
                quest?.objectives?.forEach { obj ->
                    terminal.sendLineToSession(sessionId, "  - ${obj.description}", MudColorRole.DEFAULT, "system")
                }
            }
            .onFailure { err ->
                terminal.sendLineToSession(sessionId, err.message ?: "Unable to accept quest.", MudColorRole.COMBAT_HIT, "system")
            }
    }

    /**
     * Handles `complete <quest>` command.
     */
    suspend fun handleComplete(player: PlayerCharacter, args: String) {
        val sessionId = player.sessionId
        if (args.isBlank()) {
            terminal.sendLineToSession(sessionId, "Complete which quest? Usage: complete <quest-slug-or-id>", MudColorRole.DEFAULT, "system")
            return
        }
        questService.completeQuest(player, args)
            .onSuccess { result ->
                terminal.sendLineToSession(sessionId, "Quest completed: ${result.quest.title}!", MudColorRole.COMBAT_GOOD, "system")
                if (result.xpGranted > 0L) {
                    terminal.sendLineToSession(sessionId, "  + ${result.xpGranted} XP", MudColorRole.STAT_VALUE, "system")
                }
                if (result.copperGranted > 0L) {
                    val coins = CurrencyHelper.breakdown(result.copperGranted).formatText()
                    terminal.sendLineToSession(sessionId, "  + $coins", MudColorRole.STAT_VALUE, "system")
                }
                if (result.itemsGranted.isNotEmpty()) {
                    terminal.sendLineToSession(sessionId, "  + Items: ${result.itemsGranted.joinToString(", ")}", MudColorRole.STAT_VALUE, "system")
                }
                if (result.reputationDelta != 0) {
                    val sign = if (result.reputationDelta > 0) "+" else ""
                    val newTier = reputationService.getTier(player)
                    terminal.sendLineToSession(
                        sessionId,
                        "  $sign${result.reputationDelta} Reputation (now ${newTier.displayName})",
                        MudColorRole.SPELL_BENEFICIAL,
                        "system",
                    )
                }
                characterService.publishState(player)
            }
            .onFailure { err ->
                terminal.sendLineToSession(sessionId, err.message ?: "Unable to complete quest.", MudColorRole.COMBAT_HIT, "system")
            }
    }

    /**
     * Handles `abandon <quest>` command.
     */
    suspend fun handleAbandon(player: PlayerCharacter, args: String) {
        val sessionId = player.sessionId
        if (args.isBlank()) {
            terminal.sendLineToSession(sessionId, "Abandon which quest? Usage: abandon <quest-slug-or-id>", MudColorRole.DEFAULT, "system")
            return
        }
        questService.abandonQuest(player, args)
            .onSuccess { quest ->
                terminal.sendLineToSession(sessionId, "Abandoned quest: ${quest.title}.", MudColorRole.DEFAULT, "system")
            }
            .onFailure { err ->
                terminal.sendLineToSession(sessionId, err.message ?: "Unable to abandon quest.", MudColorRole.COMBAT_HIT, "system")
            }
    }

    /**
     * Handles `reputation` / `rep` command showing the player's 7-tier standing and world modifiers.
     */
    suspend fun handleReputation(player: PlayerCharacter) {
        val sessionId = player.sessionId
        val score = reputationService.getReputationScore(player)
        val tier = reputationService.getTier(player)
        val priceMult = reputationService.shopPriceMultiplier(tier)
        val shopStatus = if (reputationService.isLawfulShopRefused(tier)) {
            "Refused by lawful town shops"
        } else {
            "${(priceMult * PERCENT_FACTOR).toInt()}% of base shop price"
        }
        val guardStatus = when {
            reputationService.willGuardAssist(tier) -> "Guards will assist you"
            tier.isWanted() -> "Wanted! Town guards will attack on sight"
            else -> "Guards regard you neutrally"
        }

        terminal.sendLineToSession(
            sessionId,
            "Reputation: ${tier.displayName} (Score: $score)  •  $guardStatus  •  Shops: $shopStatus",
            MudColorRole.STAT_VALUE,
            "system",
        )
    }

    /**
     * Attempts to execute a room world trigger matching [rawCommand].
     *
     * @return `true` if a world trigger existed in the room (whether it succeeded or failed its condition),
     *         or `false` if no trigger matched so the caller can continue normal command dispatch.
     */
    suspend fun tryHandleWorldTrigger(player: PlayerCharacter, rawCommand: String): Boolean {
        val result = questService.onWorldTriggerExecuted(player, player.roomId, rawCommand)
        if (result.isFailure) {
            val ex = result.exceptionOrNull()
            if (ex is NoSuchElementException) return false
            terminal.sendLineToSession(player.sessionId, ex?.message ?: "Nothing happens.", MudColorRole.DEFAULT, "room")
            return true
        }

        val triggerResult = result.getOrThrow()
        terminal.sendLineToSession(player.sessionId, triggerResult.message, MudColorRole.ROOM_NOTICE, "room")
        if (triggerResult.effectSummary.isNotBlank()) {
            terminal.sendLineToSession(player.sessionId, triggerResult.effectSummary, MudColorRole.STAT_VALUE, "system")
        }
        emitQuestProgressUpdates(player, triggerResult.questUpdates)
        characterService.publishState(player)
        return true
    }

    /**
     * Emits formatted quest objective progress notifications to [player].
     */
    suspend fun emitQuestProgressUpdates(player: PlayerCharacter, updates: List<QuestProgressUpdate>) {
        for (u in updates) {
            terminal.sendLineToSession(
                player.sessionId,
                "Quest '${u.quest.title}': ${u.objective.description} (${u.currentCount}/${u.requiredCount})",
                MudColorRole.COMBAT_GOOD,
                "system",
            )
            if (u.questReadyToComplete) {
                terminal.sendLineToSession(
                    player.sessionId,
                    "All objectives complete for '${u.quest.title}'! Type 'complete ${u.quest.slug}' to claim your rewards.",
                    MudColorRole.SPELL_BENEFICIAL,
                    "system",
                )
            }
        }
    }

    companion object {
        private const val PERCENT_FACTOR = 100
    }
}
