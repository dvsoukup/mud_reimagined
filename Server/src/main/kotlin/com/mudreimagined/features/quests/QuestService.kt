package com.mudreimagined.features.quests

import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.reputation.ReputationService
import com.mudreimagined.features.reputation.ReputationTier

/**
 * Domain service for the structured Quest, Action & World Trigger system (F-017).
 *
 * Manages quest eligibility (level, reputation tier, prerequisites, repeatability),
 * objective progress tracking, reward distribution, and room-scoped world triggers.
 */
interface QuestService {
    /**
     * Attempts to accept a quest identified by slug or numeric ID for [player].
     *
     * @param player The accepting player.
     * @param questSlugOrId Quest slug (e.g. `newhaven_goblin_menace`) or numeric ID string.
     * @return [Result.success] with initial [PlayerQuestProgress], or [Result.failure] explaining why acceptance failed.
     */
    fun acceptQuest(player: PlayerCharacter, questSlugOrId: String): Result<PlayerQuestProgress>

    /**
     * Abandons an active quest for [player].
     *
     * @param player The abandoning player.
     * @param questSlugOrId Quest slug or numeric ID string.
     * @return [Result.success] with the abandoned [QuestDefinition], or [Result.failure].
     */
    fun abandonQuest(player: PlayerCharacter, questSlugOrId: String): Result<QuestDefinition>

    /**
     * Completes an active quest whose objectives are all satisfied and grants all configured rewards.
     *
     * @param player The completing player.
     * @param questSlugOrId Quest slug or numeric ID string.
     * @return [Result.success] with [QuestCompletionResult], or [Result.failure].
     */
    fun completeQuest(player: PlayerCharacter, questSlugOrId: String): Result<QuestCompletionResult>

    /**
     * Advances matching [QuestObjectiveType.KILL_MONSTER] objectives when [player] slays a monster.
     */
    fun onMonsterKilled(player: PlayerCharacter, monsterName: String): List<QuestProgressUpdate>

    /**
     * Advances matching [QuestObjectiveType.COLLECT_ITEM] objectives when [player] collects an item.
     */
    fun onItemCollected(player: PlayerCharacter, itemName: String, count: Int = 1): List<QuestProgressUpdate>

    /**
     * Advances matching [QuestObjectiveType.VISIT_ROOM] objectives when [player] enters [roomId].
     */
    fun onRoomEntered(player: PlayerCharacter, roomId: String): List<QuestProgressUpdate>

    /**
     * Advances matching [QuestObjectiveType.TALK_NPC] objectives when [player] speaks with [npcName].
     */
    fun onNpcTalked(player: PlayerCharacter, npcName: String): List<QuestProgressUpdate>

    /**
     * Evaluates and executes a room world trigger matching [roomId] and [command].
     *
     * @param player Player executing the command.
     * @param roomId Current room ID.
     * @param command Raw command phrase (e.g. `pull lever`).
     * @return [Result.success] with [WorldTriggerResult], or [Result.failure] if no trigger matched or conditions failed.
     */
    fun onWorldTriggerExecuted(
        player: PlayerCharacter,
        roomId: String,
        command: String,
    ): Result<WorldTriggerResult>

    /**
     * Lists all active quests and their progress for [player].
     */
    fun listActiveQuests(player: PlayerCharacter): List<Pair<QuestDefinition, PlayerQuestProgress>>

    /**
     * Lists all completed quests and their progress records for [player].
     */
    fun listCompletedQuests(player: PlayerCharacter): List<Pair<QuestDefinition, PlayerQuestProgress>>

    /**
     * Lists quests that [player] is currently eligible to accept, optionally scoped to [roomId].
     */
    fun listAvailableQuests(player: PlayerCharacter, roomId: String? = null): List<QuestDefinition>
}

/**
 * Default implementation of [QuestService] using constructor-injected collaborators.
 */
class DefaultQuestService(
    private val questRepository: QuestRepository,
    private val reputationService: ReputationService,
    private val itemCatalog: ItemCatalogRepository,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) : QuestService {

    override fun acceptQuest(player: PlayerCharacter, questSlugOrId: String): Result<PlayerQuestProgress> {
        val quest = resolveQuest(questSlugOrId)
            ?: return Result.failure(IllegalArgumentException("Unknown quest '$questSlugOrId'."))

        val existing = questRepository.getPlayerQuest(player.sessionId, quest.id)
        if (existing != null) {
            if (existing.status == QuestStatus.ACTIVE) {
                return Result.failure(IllegalStateException("You are already on the quest '${quest.title}'."))
            }
            if (existing.status == QuestStatus.COMPLETED && !quest.repeatable) {
                return Result.failure(IllegalStateException("You have already completed '${quest.title}'."))
            }
        }

        if (player.level < quest.minLevel) {
            return Result.failure(
                IllegalStateException("You must be at least level ${quest.minLevel} to accept '${quest.title}'."),
            )
        }

        val playerTier = reputationService.getTier(player)
        if (!reputationService.meetsQuestReputation(playerTier, quest.minReputationTier)) {
            return Result.failure(
                IllegalStateException(
                    "'${quest.title}' requires at least ${quest.minReputationTier.displayName} reputation (you are ${playerTier.displayName}).",
                ),
            )
        }

        val prereqId = quest.prerequisiteQuestId
        if (prereqId != null) {
            val prereqProgress = questRepository.getPlayerQuest(player.sessionId, prereqId)
            if (prereqProgress?.status != QuestStatus.COMPLETED) {
                val prereqTitle = questRepository.findQuestById(prereqId)?.title ?: "quest #$prereqId"
                return Result.failure(
                    IllegalStateException("You must complete '$prereqTitle' before accepting '${quest.title}'."),
                )
            }
        }

        val initialObjectives = quest.objectives.associate { obj ->
            obj.id to PlayerObjectiveProgress(
                objectiveId = obj.id,
                currentCount = 0,
                completed = false,
            )
        }
        val progress = PlayerQuestProgress(
            playerId = player.sessionId,
            questId = quest.id,
            status = QuestStatus.ACTIVE,
            startedAtEpochMs = clockEpochMs(),
            completedAtEpochMs = null,
            objectives = initialObjectives,
        )
        questRepository.savePlayerQuest(progress)
        return Result.success(progress)
    }

    override fun abandonQuest(player: PlayerCharacter, questSlugOrId: String): Result<QuestDefinition> {
        val quest = resolveQuest(questSlugOrId)
            ?: return Result.failure(IllegalArgumentException("Unknown quest '$questSlugOrId'."))

        val existing = questRepository.getPlayerQuest(player.sessionId, quest.id)
        if (existing == null || existing.status != QuestStatus.ACTIVE) {
            return Result.failure(IllegalStateException("You do not have an active quest named '${quest.title}'."))
        }

        questRepository.savePlayerQuest(
            existing.copy(status = QuestStatus.ABANDONED),
        )
        return Result.success(quest)
    }

    override fun completeQuest(player: PlayerCharacter, questSlugOrId: String): Result<QuestCompletionResult> {
        val quest = resolveQuest(questSlugOrId)
            ?: return Result.failure(IllegalArgumentException("Unknown quest '$questSlugOrId'."))

        val existing = questRepository.getPlayerQuest(player.sessionId, quest.id)
        if (existing == null || existing.status != QuestStatus.ACTIVE) {
            return Result.failure(IllegalStateException("Quest '${quest.title}' is not currently active."))
        }

        if (!existing.areAllObjectivesCompleted(quest)) {
            return Result.failure(
                IllegalStateException("You have not yet completed all objectives for '${quest.title}'."),
            )
        }

        val completedProgress = existing.copy(
            status = QuestStatus.COMPLETED,
            completedAtEpochMs = clockEpochMs(),
        )
        questRepository.savePlayerQuest(completedProgress)

        var xpGranted = 0L
        var copperGranted = 0L
        val itemsGranted = mutableListOf<String>()
        var reputationDelta = 0

        for (reward in quest.rewards) {
            when (reward.rewardType) {
                QuestRewardType.XP -> {
                    val xp = reward.amount.toLong().coerceAtLeast(0L)
                    player.experience += xp
                    xpGranted += xp
                }

                QuestRewardType.CURRENCY -> {
                    val copper = toCopper(reward.rewardKey, reward.amount)
                    player.totalCopper += copper
                    copperGranted += copper
                }

                QuestRewardType.ITEM -> {
                    val template = reward.rewardKey.toIntOrNull()?.let { itemCatalog.getById(it) }
                        ?: itemCatalog.findByName(reward.rewardKey)
                    if (template != null && reward.amount > 0) {
                        repeat(reward.amount) {
                            itemCatalog.createInstance(template.id)?.let { instance ->
                                player.inventory.add(instance)
                                itemsGranted.add(instance.template.name)
                            }
                        }
                    }
                }

                QuestRewardType.REPUTATION -> {
                    val repResult = reputationService.onQuestReputationReward(player, reward.amount, quest.title)
                    reputationDelta += repResult.appliedDelta
                }
            }
        }

        return Result.success(
            QuestCompletionResult(
                quest = quest,
                xpGranted = xpGranted,
                copperGranted = copperGranted,
                itemsGranted = itemsGranted,
                reputationDelta = reputationDelta,
            ),
        )
    }

    override fun onMonsterKilled(player: PlayerCharacter, monsterName: String): List<QuestProgressUpdate> =
        advanceObjectives(player, QuestObjectiveType.KILL_MONSTER, monsterName, increment = 1, exactMatch = false)

    override fun onItemCollected(player: PlayerCharacter, itemName: String, count: Int): List<QuestProgressUpdate> {
        if (count <= 0) return emptyList()
        return advanceObjectives(player, QuestObjectiveType.COLLECT_ITEM, itemName, increment = count, exactMatch = false)
    }

    override fun onRoomEntered(player: PlayerCharacter, roomId: String): List<QuestProgressUpdate> =
        advanceObjectives(player, QuestObjectiveType.VISIT_ROOM, roomId, increment = 1, exactMatch = true)

    override fun onNpcTalked(player: PlayerCharacter, npcName: String): List<QuestProgressUpdate> =
        advanceObjectives(player, QuestObjectiveType.TALK_NPC, npcName, increment = 1, exactMatch = false)

    override fun onWorldTriggerExecuted(
        player: PlayerCharacter,
        roomId: String,
        command: String,
    ): Result<WorldTriggerResult> {
        val trigger = questRepository.findTrigger(roomId, command)
            ?: return Result.failure(NoSuchElementException("No world trigger matches '$command' in room $roomId."))

        val conditionFailure = evaluateTriggerCondition(player, trigger)
        if (conditionFailure != null) {
            return Result.failure(IllegalStateException(conditionFailure))
        }

        val updates = mutableListOf<QuestProgressUpdate>()
        var effectSummary = ""

        when (trigger.effectType) {
            TriggerEffectType.ADVANCE_QUEST -> {
                updates.addAll(
                    advanceObjectives(
                        player = player,
                        type = QuestObjectiveType.TRIGGER_ACTION,
                        eventKey = trigger.effectPayload,
                        increment = 1,
                        exactMatch = true,
                    ),
                )
            }

            TriggerEffectType.GRANT_ITEM -> {
                val template = trigger.effectPayload.toIntOrNull()?.let { itemCatalog.getById(it) }
                    ?: itemCatalog.findByName(trigger.effectPayload)
                if (template != null) {
                    itemCatalog.createInstance(template.id)?.let { instance ->
                        player.inventory.add(instance)
                        effectSummary = "Received ${instance.template.name}."
                        updates.addAll(onItemCollected(player, instance.template.name))
                    }
                }
            }

            TriggerEffectType.GRANT_CURRENCY -> {
                val copper = trigger.effectPayload.toLongOrNull() ?: 0L
                if (copper > 0L) {
                    player.totalCopper += copper
                    effectSummary = "Received ${CurrencyHelper.breakdown(copper).formatText()}."
                }
            }

            TriggerEffectType.ADJUST_REPUTATION -> {
                val delta = trigger.effectPayload.toIntOrNull() ?: 0
                if (delta != 0) {
                    val repChange = reputationService.adjustReputation(player, delta, trigger.message)
                    effectSummary = "Reputation changed by ${repChange.appliedDelta} (${repChange.newTier.displayName})."
                }
            }

            TriggerEffectType.TELEPORT -> {
                if (trigger.effectPayload.isNotBlank()) {
                    player.roomId = trigger.effectPayload
                    effectSummary = "Teleported to ${trigger.effectPayload}."
                    updates.addAll(onRoomEntered(player, trigger.effectPayload))
                }
            }

            TriggerEffectType.REVEAL_EXIT -> {
                effectSummary = "Revealed exit: ${trigger.effectPayload}."
            }

            TriggerEffectType.EMIT_MESSAGE -> {
                effectSummary = trigger.effectPayload
            }
        }

        // Also match any TRIGGER_ACTION objective keyed directly to the trigger command
        if (trigger.effectType != TriggerEffectType.ADVANCE_QUEST) {
            updates.addAll(
                advanceObjectives(
                    player = player,
                    type = QuestObjectiveType.TRIGGER_ACTION,
                    eventKey = trigger.triggerCommand,
                    increment = 1,
                    exactMatch = true,
                ),
            )
        }

        return Result.success(
            WorldTriggerResult(
                trigger = trigger,
                message = trigger.message,
                questUpdates = updates,
                effectSummary = effectSummary,
            ),
        )
    }

    override fun listActiveQuests(player: PlayerCharacter): List<Pair<QuestDefinition, PlayerQuestProgress>> =
        questRepository.getPlayerQuests(player.sessionId)
            .filter { it.status == QuestStatus.ACTIVE }
            .mapNotNull { progress ->
                questRepository.findQuestById(progress.questId)?.let { it to progress }
            }

    override fun listCompletedQuests(player: PlayerCharacter): List<Pair<QuestDefinition, PlayerQuestProgress>> =
        questRepository.getPlayerQuests(player.sessionId)
            .filter { it.status == QuestStatus.COMPLETED }
            .mapNotNull { progress ->
                questRepository.findQuestById(progress.questId)?.let { it to progress }
            }

    override fun listAvailableQuests(player: PlayerCharacter, roomId: String?): List<QuestDefinition> {
        val candidates = if (roomId != null) {
            questRepository.findQuestsByGiverRoom(roomId)
        } else {
            questRepository.findAllQuests()
        }
        val playerTier = reputationService.getTier(player)
        val progressByQuest = questRepository.getPlayerQuests(player.sessionId).associateBy { it.questId }

        return candidates.filter { quest ->
            val existing = progressByQuest[quest.id]
            val notBlockedByStatus = when (existing?.status) {
                QuestStatus.ACTIVE -> false
                QuestStatus.COMPLETED -> quest.repeatable
                else -> true
            }
            val meetsLevel = player.level >= quest.minLevel
            val meetsRep = reputationService.meetsQuestReputation(playerTier, quest.minReputationTier)
            val meetsPrereq = quest.prerequisiteQuestId == null ||
                progressByQuest[quest.prerequisiteQuestId]?.status == QuestStatus.COMPLETED

            notBlockedByStatus && meetsLevel && meetsRep && meetsPrereq
        }
    }

    private fun resolveQuest(slugOrId: String): QuestDefinition? {
        val trimmed = slugOrId.trim()
        if (trimmed.isEmpty()) return null
        trimmed.toIntOrNull()?.let { id ->
            questRepository.findQuestById(id)?.let { return it }
        }
        questRepository.findQuestBySlug(trimmed)?.let { return it }
        return questRepository.findAllQuests().firstOrNull {
            it.title.equals(trimmed, ignoreCase = true) || it.title.contains(trimmed, ignoreCase = true)
        }
    }

    private fun advanceObjectives(
        player: PlayerCharacter,
        type: QuestObjectiveType,
        eventKey: String,
        increment: Int,
        exactMatch: Boolean,
    ): List<QuestProgressUpdate> {
        val normalizedEvent = eventKey.trim().lowercase()
        if (normalizedEvent.isEmpty()) return emptyList()

        val activeEntries = questRepository.getPlayerQuests(player.sessionId)
            .filter { it.status == QuestStatus.ACTIVE }
        val updates = mutableListOf<QuestProgressUpdate>()

        for (progress in activeEntries) {
            val quest = questRepository.findQuestById(progress.questId) ?: continue
            val mutableObjectives = progress.objectives.toMutableMap()
            var changed = false

            for (objective in quest.objectives) {
                if (objective.objectiveType != type) continue
                val current = mutableObjectives[objective.id]
                    ?: PlayerObjectiveProgress(objective.id, currentCount = 0, completed = false)
                if (current.completed) continue

                val target = objective.targetKey.trim().lowercase()
                val matched = if (exactMatch) {
                    normalizedEvent == target
                } else {
                    normalizedEvent == target || normalizedEvent.contains(target)
                }
                if (!matched) continue

                val newCount = (current.currentCount + increment).coerceAtMost(objective.requiredCount)
                val nowCompleted = newCount >= objective.requiredCount
                mutableObjectives[objective.id] = PlayerObjectiveProgress(
                    objectiveId = objective.id,
                    currentCount = newCount,
                    completed = nowCompleted,
                )
                changed = true

                val updatedSnapshot = progress.copy(objectives = mutableObjectives.toMap())
                updates.add(
                    QuestProgressUpdate(
                        quest = quest,
                        objective = objective,
                        currentCount = newCount,
                        requiredCount = objective.requiredCount,
                        objectiveCompleted = nowCompleted,
                        questReadyToComplete = updatedSnapshot.areAllObjectivesCompleted(quest),
                    ),
                )
            }

            if (changed) {
                questRepository.savePlayerQuest(progress.copy(objectives = mutableObjectives.toMap()))
            }
        }

        return updates
    }

    private fun evaluateTriggerCondition(
        player: PlayerCharacter,
        trigger: WorldTriggerDefinition,
    ): String? = when (trigger.triggerConditionType) {
        TriggerConditionType.NONE -> null

        TriggerConditionType.HAS_ITEM -> {
            val required = trigger.triggerConditionValue.trim()
            val requiredId = required.toIntOrNull()
            val allItems = player.inventory + player.equipped.values
            val hasItem = allItems.any { item ->
                (requiredId != null && item.template.id == requiredId) ||
                    item.template.name.equals(required, ignoreCase = true) ||
                    item.template.name.contains(required, ignoreCase = true)
            }
            if (hasItem) null else "You lack the required item ($required) to do that."
        }

        TriggerConditionType.ACTIVE_QUEST -> {
            val quest = resolveQuest(trigger.triggerConditionValue)
            val progress = quest?.let { questRepository.getPlayerQuest(player.sessionId, it.id) }
            if (progress?.status == QuestStatus.ACTIVE) {
                null
            } else {
                "Nothing happens. You have no reason to do that right now."
            }
        }

        TriggerConditionType.MIN_LEVEL -> {
            val minLevel = trigger.triggerConditionValue.toIntOrNull() ?: 1
            if (player.level >= minLevel) null else "You must be at least level $minLevel to do that."
        }

        TriggerConditionType.MIN_REPUTATION_TIER -> {
            val requiredTier = ReputationTier.fromNameOrNull(trigger.triggerConditionValue)
                ?: ReputationTier.NEUTRAL
            val playerTier = reputationService.getTier(player)
            if (reputationService.meetsQuestReputation(playerTier, requiredTier)) {
                null
            } else {
                "Your reputation (${playerTier.displayName}) is too low; ${requiredTier.displayName} standing is required."
            }
        }
    }

    private fun toCopper(currencyKey: String, amount: Int): Long {
        val qty = amount.toLong().coerceAtLeast(0L)
        return when (currencyKey.trim().lowercase()) {
            "iridium" -> qty * CurrencyHelper.COPPER_PER_IRIDIUM
            "runic" -> qty * CurrencyHelper.COPPER_PER_RUNIC
            "platinum" -> qty * CurrencyHelper.COPPER_PER_PLATINUM
            "gold" -> qty * CurrencyHelper.COPPER_PER_GOLD
            "silver" -> qty * CurrencyHelper.COPPER_PER_SILVER
            else -> qty
        }
    }
}
