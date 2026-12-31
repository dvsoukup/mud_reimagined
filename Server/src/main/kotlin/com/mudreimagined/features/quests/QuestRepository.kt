package com.mudreimagined.features.quests

import com.mudreimagined.features.realm.RealmSchemaResolver
import com.mudreimagined.features.reputation.ReputationTier
import com.mudreimagined.shared.database.DataSourceProvider
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Repository abstraction for structured quest definitions, world triggers, and player quest progress.
 */
interface QuestRepository {
    /** Finds a quest definition by its numeric [questId], or `null` if absent. */
    fun findQuestById(questId: Int): QuestDefinition?

    /** Finds a quest definition by its case-insensitive [slug], or `null` if absent. */
    fun findQuestBySlug(slug: String): QuestDefinition?

    /** Returns all registered quest definitions ordered by ID. */
    fun findAllQuests(): List<QuestDefinition>

    /** Returns all quest definitions offered in [roomId]. */
    fun findQuestsByGiverRoom(roomId: String): List<QuestDefinition>

    /** Returns all world triggers located in [roomId]. */
    fun findTriggersInRoom(roomId: String): List<WorldTriggerDefinition>

    /** Finds a world trigger in [roomId] matching [command] (case-insensitive), or `null`. */
    fun findTrigger(roomId: String, command: String): WorldTriggerDefinition?

    /** Returns all quest progress entries for [playerId]. */
    fun getPlayerQuests(playerId: String): List<PlayerQuestProgress>

    /** Returns a specific quest progress entry for [playerId] and [questId], or `null`. */
    fun getPlayerQuest(playerId: String, questId: Int): PlayerQuestProgress?

    /** Inserts or updates a player's quest progress and its objective counters. */
    fun savePlayerQuest(progress: PlayerQuestProgress)
}

/**
 * Thread-safe in-memory [QuestRepository] seeded with starter quests and world triggers
 * for Newhaven (`1/1382`) and surrounding biomes.
 */
class InMemoryQuestRepository(
    seedQuests: List<QuestDefinition> = defaultStarterQuests(),
    seedTriggers: List<WorldTriggerDefinition> = defaultStarterTriggers(),
) : QuestRepository {

    private val questsById: Map<Int, QuestDefinition> = seedQuests.associateBy { it.id }
    private val questsBySlug: Map<String, QuestDefinition> = seedQuests.associateBy { it.slug.lowercase() }
    private val triggersByRoom: Map<String, List<WorldTriggerDefinition>> = seedTriggers.groupBy { it.roomId }
    private val playerProgress = ConcurrentHashMap<String, ConcurrentHashMap<Int, PlayerQuestProgress>>()

    override fun findQuestById(questId: Int): QuestDefinition? = questsById[questId]

    override fun findQuestBySlug(slug: String): QuestDefinition? = questsBySlug[slug.trim().lowercase()]

    override fun findAllQuests(): List<QuestDefinition> = questsById.values.sortedBy { it.id }

    override fun findQuestsByGiverRoom(roomId: String): List<QuestDefinition> =
        questsById.values.filter { it.giverRoomId == roomId }.sortedBy { it.id }

    override fun findTriggersInRoom(roomId: String): List<WorldTriggerDefinition> =
        triggersByRoom[roomId].orEmpty()

    override fun findTrigger(roomId: String, command: String): WorldTriggerDefinition? {
        val normalized = normalizeCommand(command)
        return triggersByRoom[roomId]?.firstOrNull {
            normalizeCommand(it.triggerCommand) == normalized
        }
    }

    override fun getPlayerQuests(playerId: String): List<PlayerQuestProgress> =
        playerProgress[playerId]?.values?.sortedBy { it.questId } ?: emptyList()

    override fun getPlayerQuest(playerId: String, questId: Int): PlayerQuestProgress? =
        playerProgress[playerId]?.get(questId)

    override fun savePlayerQuest(progress: PlayerQuestProgress) {
        val byQuest = playerProgress.computeIfAbsent(progress.playerId) { ConcurrentHashMap() }
        byQuest[progress.questId] = progress
    }

    companion object {
        const val NEWHAVEN_GATE_ROOM_ID = "1/1382"
        const val EASTERN_ROAD_ROOM_ID = "1/1383"

        const val QUEST_ID_GOBLIN_MENACE = 1
        const val QUEST_ID_SEWER_SEAL = 2
        const val QUEST_ID_SANCTUARY_BLESSING = 3
        const val QUEST_ID_ROAD_PATROL_BOUNTY = 4

        const val SLUG_GOBLIN_MENACE = "newhaven_goblin_menace"
        const val SLUG_SEWER_SEAL = "newhaven_sewer_seal"
        const val SLUG_SANCTUARY_BLESSING = "sanctuary_blessing"
        const val SLUG_ROAD_PATROL_BOUNTY = "bounty_goblin_ears"

        private const val ITEM_ID_MINOR_HEALING_POTION = "21"
        private const val ITEM_ID_SILVER_RING_OF_WARDING = "19"

        private const val GOBLIN_MENACE_KILL_COUNT = 3
        private const val GOBLIN_MENACE_XP = 300
        private const val GOBLIN_MENACE_COPPER = 150
        private const val GOBLIN_MENACE_REP = 15

        private const val SEWER_SEAL_XP = 500
        private const val SEWER_SEAL_COPPER = 250
        private const val SEWER_SEAL_REP = 25

        private const val SANCTUARY_MIN_LEVEL = 2
        private const val SANCTUARY_XP = 400
        private const val SANCTUARY_REP = 30

        private const val BOUNTY_KILL_COUNT = 2
        private const val BOUNTY_XP = 150
        private const val BOUNTY_COPPER = 100
        private const val BOUNTY_REP = 10

        /** Normalizes command whitespace and casing for trigger lookup. */
        fun normalizeCommand(raw: String): String =
            raw.trim().lowercase().replace(Regex("\\s+"), " ")

        /**
         * Builds the default starter quest catalog for Newhaven and surrounding biomes,
         * including a multi-step chained quest, a reputation-gated quest, and a repeatable bounty.
         */
        fun defaultStarterQuests(): List<QuestDefinition> = listOf(
            QuestDefinition(
                id = QUEST_ID_GOBLIN_MENACE,
                slug = SLUG_GOBLIN_MENACE,
                title = "Newhaven Gate Defense",
                description = "Captain Aldren asks you to drive back the goblins harassing travelers outside the East Gate and scout the Eastern Road.",
                minLevel = 1,
                minReputationTier = ReputationTier.NEUTRAL,
                prerequisiteQuestId = null,
                giverRoomId = NEWHAVEN_GATE_ROOM_ID,
                giverNpcName = "Captain Aldren",
                repeatable = false,
                objectives = listOf(
                    QuestObjectiveDefinition(
                        id = 1,
                        questId = QUEST_ID_GOBLIN_MENACE,
                        stepOrder = 1,
                        objectiveType = QuestObjectiveType.KILL_MONSTER,
                        targetKey = "goblin",
                        requiredCount = GOBLIN_MENACE_KILL_COUNT,
                        description = "Slay 3 goblins near the East Gate.",
                    ),
                    QuestObjectiveDefinition(
                        id = 2,
                        questId = QUEST_ID_GOBLIN_MENACE,
                        stepOrder = 2,
                        objectiveType = QuestObjectiveType.VISIT_ROOM,
                        targetKey = EASTERN_ROAD_ROOM_ID,
                        requiredCount = 1,
                        description = "Scout the Eastern Road beyond the gate.",
                    ),
                ),
                rewards = listOf(
                    QuestRewardDefinition(1, QUEST_ID_GOBLIN_MENACE, QuestRewardType.XP, "xp", GOBLIN_MENACE_XP),
                    QuestRewardDefinition(2, QUEST_ID_GOBLIN_MENACE, QuestRewardType.CURRENCY, "copper", GOBLIN_MENACE_COPPER),
                    QuestRewardDefinition(3, QUEST_ID_GOBLIN_MENACE, QuestRewardType.ITEM, ITEM_ID_MINOR_HEALING_POTION, 1),
                    QuestRewardDefinition(4, QUEST_ID_GOBLIN_MENACE, QuestRewardType.REPUTATION, "reputation", GOBLIN_MENACE_REP),
                ),
            ),
            QuestDefinition(
                id = QUEST_ID_SEWER_SEAL,
                slug = SLUG_SEWER_SEAL,
                title = "Secrets Beneath Newhaven",
                description = "With the gate secured, Captain Aldren tasks you with activating the rusted drainage lever on the Eastern Road and acquiring a torch for the passages below.",
                minLevel = 1,
                minReputationTier = ReputationTier.NEUTRAL,
                prerequisiteQuestId = QUEST_ID_GOBLIN_MENACE,
                giverRoomId = NEWHAVEN_GATE_ROOM_ID,
                giverNpcName = "Captain Aldren",
                repeatable = false,
                objectives = listOf(
                    QuestObjectiveDefinition(
                        id = 3,
                        questId = QUEST_ID_SEWER_SEAL,
                        stepOrder = 1,
                        objectiveType = QuestObjectiveType.TRIGGER_ACTION,
                        targetKey = "pull_sewer_lever",
                        requiredCount = 1,
                        description = "Pull the rusted iron lever on the Eastern Road.",
                    ),
                    QuestObjectiveDefinition(
                        id = 4,
                        questId = QUEST_ID_SEWER_SEAL,
                        stepOrder = 2,
                        objectiveType = QuestObjectiveType.COLLECT_ITEM,
                        targetKey = "torch",
                        requiredCount = 1,
                        description = "Acquire a torch to light the dark passages.",
                    ),
                ),
                rewards = listOf(
                    QuestRewardDefinition(5, QUEST_ID_SEWER_SEAL, QuestRewardType.XP, "xp", SEWER_SEAL_XP),
                    QuestRewardDefinition(6, QUEST_ID_SEWER_SEAL, QuestRewardType.CURRENCY, "copper", SEWER_SEAL_COPPER),
                    QuestRewardDefinition(7, QUEST_ID_SEWER_SEAL, QuestRewardType.ITEM, ITEM_ID_SILVER_RING_OF_WARDING, 1),
                    QuestRewardDefinition(8, QUEST_ID_SEWER_SEAL, QuestRewardType.REPUTATION, "reputation", SEWER_SEAL_REP),
                ),
            ),
            QuestDefinition(
                id = QUEST_ID_SANCTUARY_BLESSING,
                slug = SLUG_SANCTUARY_BLESSING,
                title = "Champion of the Light",
                description = "High Cleric Seraphina seeks virtuous adventurers of Good standing to receive the Sanctuary blessing.",
                minLevel = SANCTUARY_MIN_LEVEL,
                minReputationTier = ReputationTier.GOOD,
                prerequisiteQuestId = null,
                giverRoomId = NEWHAVEN_GATE_ROOM_ID,
                giverNpcName = "High Cleric Seraphina",
                repeatable = false,
                objectives = listOf(
                    QuestObjectiveDefinition(
                        id = 5,
                        questId = QUEST_ID_SANCTUARY_BLESSING,
                        stepOrder = 1,
                        objectiveType = QuestObjectiveType.TALK_NPC,
                        targetKey = "seraphina",
                        requiredCount = 1,
                        description = "Speak with High Cleric Seraphina at the East Gate.",
                    ),
                ),
                rewards = listOf(
                    QuestRewardDefinition(9, QUEST_ID_SANCTUARY_BLESSING, QuestRewardType.XP, "xp", SANCTUARY_XP),
                    QuestRewardDefinition(10, QUEST_ID_SANCTUARY_BLESSING, QuestRewardType.REPUTATION, "reputation", SANCTUARY_REP),
                ),
            ),
            QuestDefinition(
                id = QUEST_ID_ROAD_PATROL_BOUNTY,
                slug = SLUG_ROAD_PATROL_BOUNTY,
                title = "Road Patrol Bounty",
                description = "Captain Aldren offers an ongoing bounty for thinning goblin raiders along the roads around Newhaven.",
                minLevel = 1,
                minReputationTier = ReputationTier.OUTLAW,
                prerequisiteQuestId = null,
                giverRoomId = NEWHAVEN_GATE_ROOM_ID,
                giverNpcName = "Captain Aldren",
                repeatable = true,
                objectives = listOf(
                    QuestObjectiveDefinition(
                        id = 6,
                        questId = QUEST_ID_ROAD_PATROL_BOUNTY,
                        stepOrder = 1,
                        objectiveType = QuestObjectiveType.KILL_MONSTER,
                        targetKey = "goblin",
                        requiredCount = BOUNTY_KILL_COUNT,
                        description = "Slay 2 goblin raiders along the road.",
                    ),
                ),
                rewards = listOf(
                    QuestRewardDefinition(11, QUEST_ID_ROAD_PATROL_BOUNTY, QuestRewardType.XP, "xp", BOUNTY_XP),
                    QuestRewardDefinition(12, QUEST_ID_ROAD_PATROL_BOUNTY, QuestRewardType.CURRENCY, "copper", BOUNTY_COPPER),
                    QuestRewardDefinition(13, QUEST_ID_ROAD_PATROL_BOUNTY, QuestRewardType.REPUTATION, "reputation", BOUNTY_REP),
                ),
            ),
        )

        /**
         * Builds the default starter world triggers for Newhaven and surrounding rooms.
         */
        fun defaultStarterTriggers(): List<WorldTriggerDefinition> = listOf(
            WorldTriggerDefinition(
                id = 1,
                roomId = EASTERN_ROAD_ROOM_ID,
                triggerCommand = "pull lever",
                triggerConditionType = TriggerConditionType.ACTIVE_QUEST,
                triggerConditionValue = SLUG_SEWER_SEAL,
                effectType = TriggerEffectType.ADVANCE_QUEST,
                effectPayload = "pull_sewer_lever",
                message = "With a heavy groan of rusted iron, the drainage lever clicks into place!",
            ),
            WorldTriggerDefinition(
                id = 2,
                roomId = NEWHAVEN_GATE_ROOM_ID,
                triggerCommand = "pray shrine",
                triggerConditionType = TriggerConditionType.MIN_REPUTATION_TIER,
                triggerConditionValue = ReputationTier.NEUTRAL.name,
                effectType = TriggerEffectType.ADJUST_REPUTATION,
                effectPayload = "5",
                message = "A warm radiance washes over you as you offer a quiet prayer at the Newhaven shrine.",
            ),
            WorldTriggerDefinition(
                id = 3,
                roomId = NEWHAVEN_GATE_ROOM_ID,
                triggerCommand = "ring bell",
                triggerConditionType = TriggerConditionType.NONE,
                triggerConditionValue = "",
                effectType = TriggerEffectType.EMIT_MESSAGE,
                effectPayload = "The bronze watchtower bell tolls clearly across Newhaven!",
                message = "You pull the braided rope and the bronze watchtower bell rings out clearly.",
            ),
        )
    }
}

/**
 * PostgreSQL-backed [QuestRepository] reading from `content.quests`, `content.quest_objectives`,
 * `content.quest_rewards`, `content.world_triggers`, and dynamically resolving per-realm
 * `<realm_schema>.player_quests` and `<realm_schema>.player_quest_objectives` via [RealmSchemaResolver].
 */
class PostgresQuestRepository(
    private val dataSourceProvider: DataSourceProvider,
    private val realmSchemaResolver: RealmSchemaResolver? = null,
) : QuestRepository {

    private fun resolveForPlayer(playerId: UUID, explicitSchema: String? = null): String = when {
        !explicitSchema.isNullOrBlank() ->
            realmSchemaResolver?.validateSchemaName(explicitSchema) ?: explicitSchema.trim()
        else -> realmSchemaResolver?.resolveSchemaForPlayer(playerId)
            ?: RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA
    }

    override fun findQuestById(questId: Int): QuestDefinition? {
        dataSourceProvider.getConnection().use { conn ->
            return loadQuestBySql(
                conn = conn,
                whereClause = "WHERE id = ?",
                binder = { it.setInt(1, questId) },
            ).firstOrNull()
        }
    }

    override fun findQuestBySlug(slug: String): QuestDefinition? {
        dataSourceProvider.getConnection().use { conn ->
            return loadQuestBySql(
                conn = conn,
                whereClause = "WHERE lower(slug) = lower(?)",
                binder = { it.setString(1, slug.trim()) },
            ).firstOrNull()
        }
    }

    override fun findAllQuests(): List<QuestDefinition> {
        dataSourceProvider.getConnection().use { conn ->
            return loadQuestBySql(conn = conn, whereClause = "", binder = {})
        }
    }

    override fun findQuestsByGiverRoom(roomId: String): List<QuestDefinition> {
        dataSourceProvider.getConnection().use { conn ->
            return loadQuestBySql(
                conn = conn,
                whereClause = "WHERE giver_room_id = ?",
                binder = { it.setString(1, roomId) },
            )
        }
    }

    override fun findTriggersInRoom(roomId: String): List<WorldTriggerDefinition> {
        val sql = """
            SELECT id, room_id, trigger_command, trigger_condition_type, trigger_condition_value,
                   effect_type, effect_payload, message
            FROM content.world_triggers
            WHERE room_id = ?
            ORDER BY id
        """.trimIndent()
        val result = mutableListOf<WorldTriggerDefinition>()
        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setString(1, roomId)
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        result.add(
                            WorldTriggerDefinition(
                                id = rs.getInt("id"),
                                roomId = rs.getString("room_id"),
                                triggerCommand = rs.getString("trigger_command"),
                                triggerConditionType = TriggerConditionType.valueOf(rs.getString("trigger_condition_type")),
                                triggerConditionValue = rs.getString("trigger_condition_value"),
                                effectType = TriggerEffectType.valueOf(rs.getString("effect_type")),
                                effectPayload = rs.getString("effect_payload"),
                                message = rs.getString("message"),
                            ),
                        )
                    }
                }
            }
        }
        return result
    }

    override fun findTrigger(roomId: String, command: String): WorldTriggerDefinition? {
        val normalized = InMemoryQuestRepository.normalizeCommand(command)
        return findTriggersInRoom(roomId).firstOrNull {
            InMemoryQuestRepository.normalizeCommand(it.triggerCommand) == normalized
        }
    }

    override fun getPlayerQuests(playerId: String): List<PlayerQuestProgress> {
        val playerUuid = parsePlayerUuid(playerId) ?: return emptyList()
        dataSourceProvider.getConnection().use { conn ->
            return loadPlayerQuests(conn, playerUuid, questIdFilter = null)
        }
    }

    override fun getPlayerQuest(playerId: String, questId: Int): PlayerQuestProgress? {
        val playerUuid = parsePlayerUuid(playerId) ?: return null
        dataSourceProvider.getConnection().use { conn ->
            return loadPlayerQuests(conn, playerUuid, questIdFilter = questId).firstOrNull()
        }
    }

    override fun savePlayerQuest(progress: PlayerQuestProgress) {
        val playerUuid = parsePlayerUuid(progress.playerId)
            ?: throw IllegalArgumentException("PostgresQuestRepository requires a UUID playerId, got '${progress.playerId}'")
        val schema = resolveForPlayer(playerUuid, progress.realmSchema)

        val upsertQuestSql = """
            INSERT INTO $schema.player_quests (player_id, quest_id, status, started_at, completed_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (player_id, quest_id) DO UPDATE SET
                status = EXCLUDED.status,
                started_at = EXCLUDED.started_at,
                completed_at = EXCLUDED.completed_at
        """.trimIndent()

        val upsertObjSql = """
            INSERT INTO $schema.player_quest_objectives (player_id, quest_id, objective_id, current_count, completed)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (player_id, quest_id, objective_id) DO UPDATE SET
                current_count = EXCLUDED.current_count,
                completed = EXCLUDED.completed
        """.trimIndent()

        dataSourceProvider.getConnection().use { conn ->
            val prevAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                conn.prepareStatement(upsertQuestSql).use { stmt ->
                    stmt.setObject(1, playerUuid)
                    stmt.setInt(2, progress.questId)
                    stmt.setString(3, progress.status.name)
                    stmt.setTimestamp(4, Timestamp.from(Instant.ofEpochMilli(progress.startedAtEpochMs)))
                    if (progress.completedAtEpochMs != null) {
                        stmt.setTimestamp(5, Timestamp.from(Instant.ofEpochMilli(progress.completedAtEpochMs)))
                    } else {
                        stmt.setNull(5, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                    }
                    stmt.executeUpdate()
                }

                conn.prepareStatement(upsertObjSql).use { stmt ->
                    for (obj in progress.objectives.values) {
                        stmt.setObject(1, playerUuid)
                        stmt.setInt(2, progress.questId)
                        stmt.setInt(3, obj.objectiveId)
                        stmt.setInt(4, obj.currentCount)
                        stmt.setBoolean(5, obj.completed)
                        stmt.addBatch()
                    }
                    stmt.executeBatch()
                }

                conn.commit()
            } catch (ex: Exception) {
                conn.rollback()
                throw ex
            } finally {
                conn.autoCommit = prevAutoCommit
            }
        }
    }

    private fun parsePlayerUuid(playerId: String): UUID? =
        runCatching { UUID.fromString(playerId.trim()) }.getOrNull()

    private fun loadQuestBySql(
        conn: Connection,
        whereClause: String,
        binder: (java.sql.PreparedStatement) -> Unit,
    ): List<QuestDefinition> {
        val sql = """
            SELECT id, slug, title, description, min_level, min_reputation_tier,
                   prerequisite_quest_id, giver_room_id, giver_npc_name, repeatable
            FROM content.quests
            $whereClause
            ORDER BY id
        """.trimIndent()

        val rows = mutableListOf<QuestDefinition>()
        conn.prepareStatement(sql).use { stmt ->
            binder(stmt)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    val questId = rs.getInt("id")
                    val prereqObj = rs.getObject("prerequisite_quest_id") as? Number
                    val minTier = ReputationTier.fromNameOrNull(rs.getString("min_reputation_tier"))
                        ?: ReputationTier.EVIL
                    rows.add(
                        QuestDefinition(
                            id = questId,
                            slug = rs.getString("slug"),
                            title = rs.getString("title"),
                            description = rs.getString("description"),
                            minLevel = rs.getInt("min_level"),
                            minReputationTier = minTier,
                            prerequisiteQuestId = prereqObj?.toInt(),
                            giverRoomId = rs.getString("giver_room_id"),
                            giverNpcName = rs.getString("giver_npc_name"),
                            repeatable = rs.getBoolean("repeatable"),
                            objectives = loadObjectives(conn, questId),
                            rewards = loadRewards(conn, questId),
                        ),
                    )
                }
            }
        }
        return rows
    }

    private fun loadObjectives(conn: Connection, questId: Int): List<QuestObjectiveDefinition> {
        val sql = """
            SELECT id, quest_id, step_order, objective_type, target_key, required_count, description
            FROM content.quest_objectives
            WHERE quest_id = ?
            ORDER BY step_order, id
        """.trimIndent()
        val list = mutableListOf<QuestObjectiveDefinition>()
        conn.prepareStatement(sql).use { stmt ->
            stmt.setInt(1, questId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    list.add(
                        QuestObjectiveDefinition(
                            id = rs.getInt("id"),
                            questId = rs.getInt("quest_id"),
                            stepOrder = rs.getInt("step_order"),
                            objectiveType = QuestObjectiveType.valueOf(rs.getString("objective_type")),
                            targetKey = rs.getString("target_key"),
                            requiredCount = rs.getInt("required_count"),
                            description = rs.getString("description"),
                        ),
                    )
                }
            }
        }
        return list
    }

    private fun loadRewards(conn: Connection, questId: Int): List<QuestRewardDefinition> {
        val sql = """
            SELECT id, quest_id, reward_type, reward_key, amount
            FROM content.quest_rewards
            WHERE quest_id = ?
            ORDER BY id
        """.trimIndent()
        val list = mutableListOf<QuestRewardDefinition>()
        conn.prepareStatement(sql).use { stmt ->
            stmt.setInt(1, questId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    list.add(
                        QuestRewardDefinition(
                            id = rs.getInt("id"),
                            questId = rs.getInt("quest_id"),
                            rewardType = QuestRewardType.valueOf(rs.getString("reward_type")),
                            rewardKey = rs.getString("reward_key"),
                            amount = rs.getInt("amount"),
                        ),
                    )
                }
            }
        }
        return list
    }

    private fun loadPlayerQuests(
        conn: Connection,
        playerId: UUID,
        questIdFilter: Int?,
    ): List<PlayerQuestProgress> {
        val schema = resolveForPlayer(playerId)
        val filterClause = if (questIdFilter != null) "AND quest_id = ?" else ""
        val sql = """
            SELECT player_id, quest_id, status, started_at, completed_at
            FROM $schema.player_quests
            WHERE player_id = ? $filterClause
            ORDER BY quest_id
        """.trimIndent()

        val result = mutableListOf<PlayerQuestProgress>()
        conn.prepareStatement(sql).use { stmt ->
            stmt.setObject(1, playerId)
            if (questIdFilter != null) {
                stmt.setInt(2, questIdFilter)
            }
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    val questId = rs.getInt("quest_id")
                    val startedTs = rs.getTimestamp("started_at")
                    val completedTs = rs.getTimestamp("completed_at")
                    result.add(
                        PlayerQuestProgress(
                            playerId = playerId.toString(),
                            questId = questId,
                            status = QuestStatus.valueOf(rs.getString("status")),
                            startedAtEpochMs = startedTs?.time ?: 0L,
                            completedAtEpochMs = completedTs?.time,
                            objectives = loadPlayerObjectives(conn, schema, playerId, questId),
                            realmSchema = schema,
                        ),
                    )
                }
            }
        }
        return result
    }

    private fun loadPlayerObjectives(
        conn: Connection,
        schema: String,
        playerId: UUID,
        questId: Int,
    ): Map<Int, PlayerObjectiveProgress> {
        val sql = """
            SELECT objective_id, current_count, completed
            FROM $schema.player_quest_objectives
            WHERE player_id = ? AND quest_id = ?
        """.trimIndent()
        val map = linkedMapOf<Int, PlayerObjectiveProgress>()
        conn.prepareStatement(sql).use { stmt ->
            stmt.setObject(1, playerId)
            stmt.setInt(2, questId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    val objId = rs.getInt("objective_id")
                    map[objId] = PlayerObjectiveProgress(
                        objectiveId = objId,
                        currentCount = rs.getInt("current_count"),
                        completed = rs.getBoolean("completed"),
                    )
                }
            }
        }
        return map
    }
}
