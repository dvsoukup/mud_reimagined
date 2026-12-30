package com.mudreimagined.features.quests

import com.mudreimagined.features.reputation.ReputationTier

/**
 * Structured quest objective kinds persisted in `content.quest_objectives`.
 */
enum class QuestObjectiveType {
    KILL_MONSTER,
    COLLECT_ITEM,
    VISIT_ROOM,
    TALK_NPC,
    TRIGGER_ACTION,
}

/**
 * Structured quest reward kinds persisted in `content.quest_rewards`.
 */
enum class QuestRewardType {
    XP,
    CURRENCY,
    ITEM,
    REPUTATION,
}

/**
 * Lifecycle state of a player's quest in `state.player_quests`.
 */
enum class QuestStatus {
    ACTIVE,
    COMPLETED,
    ABANDONED,
}

/**
 * Condition evaluated before a room [WorldTriggerDefinition] fires.
 */
enum class TriggerConditionType {
    NONE,
    HAS_ITEM,
    ACTIVE_QUEST,
    MIN_LEVEL,
    MIN_REPUTATION_TIER,
}

/**
 * Structured world effect executed when a [WorldTriggerDefinition] fires.
 */
enum class TriggerEffectType {
    REVEAL_EXIT,
    TELEPORT,
    GRANT_ITEM,
    GRANT_CURRENCY,
    ADVANCE_QUEST,
    EMIT_MESSAGE,
    ADJUST_REPUTATION,
}

/**
 * Static definition of a single objective within a quest.
 *
 * @property id Surrogate objective ID.
 * @property questId Parent quest ID.
 * @property stepOrder Display and logical step order (1-based).
 * @property objectiveType Type of game event that advances this objective.
 * @property targetKey Identifier matched against the event (monster name, item name/id, room ID, NPC name, or trigger key).
 * @property requiredCount Number of completions required.
 * @property description Human-readable objective text.
 */
data class QuestObjectiveDefinition(
    val id: Int,
    val questId: Int,
    val stepOrder: Int,
    val objectiveType: QuestObjectiveType,
    val targetKey: String,
    val requiredCount: Int,
    val description: String,
)

/**
 * Static definition of a single reward granted upon quest completion.
 *
 * @property id Surrogate reward ID.
 * @property questId Parent quest ID.
 * @property rewardType Category of reward.
 * @property rewardKey Denomination (`copper`, `gold`, etc.), item ID/name, or descriptor.
 * @property amount Numeric quantity (may be negative for reputation penalties).
 */
data class QuestRewardDefinition(
    val id: Int,
    val questId: Int,
    val rewardType: QuestRewardType,
    val rewardKey: String,
    val amount: Int,
)

/**
 * Complete structured quest definition from `content.quests` and its child tables.
 *
 * @property id Surrogate quest ID.
 * @property slug Unique machine-readable slug (e.g. `newhaven_goblin_menace`).
 * @property title Player-facing quest title.
 * @property description Narrative summary of the quest.
 * @property minLevel Minimum character level required to accept.
 * @property minReputationTier Minimum [ReputationTier] required to accept.
 * @property prerequisiteQuestId Optional quest ID that must be completed before accepting.
 * @property giverRoomId Room ID where the quest giver resides.
 * @property giverNpcName Display name of the quest-giving NPC.
 * @property repeatable Whether the quest can be accepted again after completion.
 * @property objectives Ordered list of objectives required to complete the quest.
 * @property rewards List of rewards granted on completion.
 */
data class QuestDefinition(
    val id: Int,
    val slug: String,
    val title: String,
    val description: String,
    val minLevel: Int,
    val minReputationTier: ReputationTier,
    val prerequisiteQuestId: Int?,
    val giverRoomId: String,
    val giverNpcName: String,
    val repeatable: Boolean,
    val objectives: List<QuestObjectiveDefinition>,
    val rewards: List<QuestRewardDefinition>,
)

/**
 * Room-scoped interactive world trigger from `content.world_triggers`.
 *
 * @property id Surrogate trigger ID.
 * @property roomId Room ID where the trigger can be activated.
 * @property triggerCommand Command phrase that activates the trigger (e.g. `pull lever`).
 * @property triggerConditionType Precondition category checked before execution.
 * @property triggerConditionValue Argument for the precondition (e.g. quest slug, item name, tier name).
 * @property effectType Structured effect applied when the trigger succeeds.
 * @property effectPayload Argument for the effect (e.g. target room ID, item ID, quest action key, rep delta).
 * @property message Flavor text emitted to the player upon trigger activation.
 */
data class WorldTriggerDefinition(
    val id: Int,
    val roomId: String,
    val triggerCommand: String,
    val triggerConditionType: TriggerConditionType,
    val triggerConditionValue: String,
    val effectType: TriggerEffectType,
    val effectPayload: String,
    val message: String,
)

/**
 * Mutable-snapshot progress for a single quest objective owned by a player.
 *
 * @property objectiveId Referenced [QuestObjectiveDefinition.id].
 * @property currentCount Current progress count.
 * @property completed Whether `currentCount >= requiredCount`.
 */
data class PlayerObjectiveProgress(
    val objectiveId: Int,
    val currentCount: Int,
    val completed: Boolean,
)

/**
 * Per-player quest tracking state corresponding to `state.player_quests` and `state.player_quest_objectives`.
 *
 * @property playerId Player identifier (session ID in memory or persisted player ID string).
 * @property questId Referenced [QuestDefinition.id].
 * @property status Current [QuestStatus].
 * @property startedAtEpochMs Epoch timestamp in milliseconds when accepted.
 * @property completedAtEpochMs Epoch timestamp in milliseconds when completed, or `null`.
 * @property objectives Map of `objectiveId -> PlayerObjectiveProgress`.
 */
data class PlayerQuestProgress(
    val playerId: String,
    val questId: Int,
    val status: QuestStatus,
    val startedAtEpochMs: Long,
    val completedAtEpochMs: Long? = null,
    val objectives: Map<Int, PlayerObjectiveProgress> = emptyMap(),
    val realmSchema: String? = null,
) {
    /** Returns `true` if every objective in [quest] is completed. */
    fun areAllObjectivesCompleted(quest: QuestDefinition): Boolean =
        quest.objectives.all { obj -> objectives[obj.id]?.completed == true }
}

/**
 * Notification describing an incremental update to an active quest objective.
 */
data class QuestProgressUpdate(
    val quest: QuestDefinition,
    val objective: QuestObjectiveDefinition,
    val currentCount: Int,
    val requiredCount: Int,
    val objectiveCompleted: Boolean,
    val questReadyToComplete: Boolean,
)

/**
 * Summary of rewards granted when a player completes a quest.
 */
data class QuestCompletionResult(
    val quest: QuestDefinition,
    val xpGranted: Long,
    val copperGranted: Long,
    val itemsGranted: List<String>,
    val reputationDelta: Int,
)

/**
 * Result of executing a room [WorldTriggerDefinition].
 */
data class WorldTriggerResult(
    val trigger: WorldTriggerDefinition,
    val message: String,
    val questUpdates: List<QuestProgressUpdate>,
    val effectSummary: String = "",
)
