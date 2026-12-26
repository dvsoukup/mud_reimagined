package com.mudreimagined.features.monsters

import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.ActiveSpellEffect
import com.mudreimagined.features.magic.ElementType
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.config.RealmGameplayConfig
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Creature archetype classification used for elemental resistances, AI behavior, and client visuals.
 */
enum class MobType(val wireKey: String, val displayName: String) {
    HUMANOID("humanoid", "Humanoid"),
    BEAST("beast", "Beast"),
    UNDEAD("undead", "Undead"),
    SPIRIT("spirit", "Spirit"),
    CONSTRUCT("construct", "Construct"),
    ELEMENTAL("elemental", "Elemental"),
    DEMON("demon", "Demon"),
    INSECTOID("insectoid", "Insectoid");

    companion object {
        /**
         * Infers the [MobType] from a monster's display [name] and spawn [biome].
         */
        fun infer(name: String, biome: String): MobType {
            val n = name.lowercase()
            return when {
                n.contains("ghost") || n.contains("spirit") || n.contains("wraith") || n.contains("specter") ||
                    n.contains("spectre") || n.contains("phantom") || n.contains("shade") || n.contains("banshee") ||
                    n.contains("apparition") || n.contains("wisp") -> SPIRIT
                n.contains("skeleton") || n.contains("zombie") || n.contains("ghoul") || n.contains("lich") ||
                    n.contains("vampire") || n.contains("mummy") || n.contains("undead") || n.contains("wight") ||
                    n.contains("corpse") || n.contains("revenant") -> UNDEAD
                n.contains("golem") || n.contains("gargoyle") || n.contains("statue") || n.contains("automaton") ||
                    n.contains("construct") || n.contains("animated") -> CONSTRUCT
                n.contains("elemental") || n.contains("slime") || n.contains("ooze") || n.contains("jelly") ||
                    n.contains("flame") || n.contains("djinn") || n.contains("efreet") -> ELEMENTAL
                n.contains("demon") || n.contains("devil") || n.contains("imp") || n.contains("fiend") ||
                    n.contains("hellhound") || n.contains("succubus") || n.contains("balrog") -> DEMON
                n.contains("spider") || n.contains("scorpion") || n.contains("beetle") || n.contains("ant") ||
                    n.contains("wasp") || n.contains("mantis") || n.contains("centipede") || n.contains("crawler") -> INSECTOID
                n.contains("wolf") || n.contains("bear") || n.contains("rat") || n.contains("boar") ||
                    n.contains("dog") || n.contains("hound") || n.contains("cat") || n.contains("panther") ||
                    n.contains("lion") || n.contains("tiger") || n.contains("snake") || n.contains("viper") ||
                    n.contains("bat") || n.contains("hawk") || n.contains("eagle") || n.contains("drake") ||
                    n.contains("dragon") || n.contains("wyvern") || n.contains("stag") || n.contains("deer") -> BEAST
                biome == "graveyard" && !n.contains("guard") -> UNDEAD
                else -> HUMANOID
            }
        }
    }
}

/**
 * Special on-hit proc effects that a monster attack slot may trigger.
 */
enum class MonsterSpecialProc {
    NONE,
    POISON,
    KNOCKDOWN,
    LIFE_DRAIN,
    STUN,
}

/**
 * Defines a single energy-budgeted attack slot available to a monster within a combat round.
 */
data class MonsterAttackSlot(
    val name: String,
    val verb: String = "strike",
    val accuracyMod: Int = 0,
    val minDamage: Int,
    val maxDamage: Int,
    val energyCost: Int = DEFAULT_ENERGY_COST,
    val specialProc: MonsterSpecialProc = MonsterSpecialProc.NONE,
    val procChancePercent: Int = 0,
) {
    companion object {
        const val DEFAULT_ENERGY_COST = 500
    }
}

/**
 * Single item drop entry in a monster's structured [LootTable].
 */
data class LootTableEntry(
    val itemId: Int,
    val dropChancePercent: Int,
)

/**
 * Structured loot table defining candidate item drops and copper currency bounds for a monster.
 */
data class LootTable(
    val entries: List<LootTableEntry>,
    val minCopper: Long,
    val maxCopper: Long,
    val maxItems: Int = DEFAULT_MAX_LOOT_ITEMS,
) {
    companion object {
        const val DEFAULT_MAX_LOOT_ITEMS = 2
    }
}

/**
 * Result of rolling a monster's [LootTable].
 */
data class LootRollResult(
    val items: List<ItemInstance>,
    val totalCopper: Long,
)

/**
 * Live runtime instance of a monster or NPC in a room.
 *
 * Alignment values matching MajorMUD conventions:
 * 0 = Passive, 1/2/5/6 = Hostile, 3 = Peaceful, 4 = Guard/Lawful
 */
data class MonsterInstance(
    val instanceId: String = UUID.randomUUID().toString().take(INSTANCE_ID_LENGTH),
    val templateId: Int,
    val name: String,
    val artKey: String,
    val mobType: MobType = MobType.HUMANOID,
    val alignment: Int,
    val hostile: Boolean,
    val level: Int,
    var currentHp: Int,
    val maxHp: Int,
    val armorClass: Int,
    val damageResistTenths: Int,
    val magicResist: Int,
    val accuracy: Int,
    val minDamage: Int,
    val maxDamage: Int,
    val expReward: Long,
    val followPercent: Int,
    var roomId: String,
    val homeRoomId: String,
    val isStationary: Boolean = false,
    var lockedTargetSessionId: String? = null,
    var smashKnockdownTicks: Int = 0,
    var poisonLevel: Int = 0,
    val carriedItems: MutableList<ItemInstance> = mutableListOf(),
    var carriedCopper: Long = 0L,
    val activeSpells: MutableList<ActiveSpellEffect> = mutableListOf(),
    val regenTimeSeconds: Int = RoomEntityData.DEFAULT_REGEN_TIME_SECONDS,
    val agility: Int = DEFAULT_AGILITY,
    val roundEnergy: Int = DEFAULT_ROUND_ENERGY,
    val attackSlots: List<MonsterAttackSlot> = emptyList(),
    val elementalResists: Map<ElementType, Int> = emptyMap(),
    val spellIds: List<Int> = emptyList(),
    val spellCastPercent: Int = 0,
    val isCowardly: Boolean = false,
    val factionId: String = "",
    val perception: Int = DEFAULT_PERCEPTION,
) {
    val isAlive: Boolean get() = currentHp > 0

    /**
     * Returns the monster's configured attack slots, or a single default slot derived from its base damage.
     */
    fun effectiveAttackSlots(): List<MonsterAttackSlot> =
        if (attackSlots.isNotEmpty()) {
            attackSlots
        } else {
            listOf(
                MonsterAttackSlot(
                    name = "attack",
                    verb = "strike",
                    minDamage = minDamage,
                    maxDamage = maxDamage,
                    energyCost = roundEnergy,
                ),
            )
        }

    /**
     * Returns a qualitative health condition phrase based on current HP percentage.
     */
    fun healthConditionText(): String {
        val pct = if (maxHp > 0) (currentHp * PERCENT_SCALE) / maxHp else 0
        return when {
            pct >= FULL_HP_PCT -> "healthy and unharmed"
            pct >= SCRATCHED_HP_PCT -> "slightly scratched"
            pct >= LIGHT_WOUND_HP_PCT -> "lightly wounded"
            pct >= MODERATE_WOUND_HP_PCT -> "moderately damaged"
            pct >= HEAVY_WOUND_HP_PCT -> "heavily wounded"
            pct >= CRITICAL_WOUND_HP_PCT -> "critically wounded"
            else -> "near death"
        }
    }

    companion object {
        const val DEFAULT_AGILITY = 50
        const val DEFAULT_ROUND_ENERGY = 1_000
        private const val INSTANCE_ID_LENGTH = 8
        const val DEFAULT_PERCEPTION = 30
        private const val PERCENT_SCALE = 100
        private const val FULL_HP_PCT = 100
        private const val SCRATCHED_HP_PCT = 85
        private const val LIGHT_WOUND_HP_PCT = 65
        private const val MODERATE_WOUND_HP_PCT = 45
        private const val HEAVY_WOUND_HP_PCT = 25
        private const val CRITICAL_WOUND_HP_PCT = 10
    }
}

/**
 * Scheduled respawn entry queued after a monster is defeated.
 */
data class PendingRespawn(
    val roomId: String,
    val entityId: Int,
    val name: String,
    val hostile: Boolean,
    val artKey: String,
    val respawnAtMs: Long,
    val regenTimeSeconds: Int = RoomEntityData.DEFAULT_REGEN_TIME_SECONDS,
)

/**
 * Domain service managing monster spawning, room membership, movement, loot tables,
 * level-scaled XP calculations, respawns, poison, and knockdown ticks.
 */
class MonsterService(
    private val worldRepository: WorldRepository,
    private val itemCatalog: ItemCatalogRepository,
    private val groundRepository: RoomGroundRepository,
    private val gameplayConfig: RealmGameplayConfig = RealmGameplayConfig(),
) {
    private val monstersByRoom = ConcurrentHashMap<String, MutableList<MonsterInstance>>()
    private val initializedRooms = ConcurrentHashMap.newKeySet<String>()
    private val pendingRespawns = ConcurrentHashMap.newKeySet<PendingRespawn>()

    companion object {
        const val DEFAULT_RESPAWN_DELAY_MS = 90_000L
        const val MIN_RESPAWN_DELAY_MS = 1_000L
        const val MILLIS_PER_SECOND = 1_000L
        const val DEFAULT_ROOM_SPAWN_CAP = 15
        const val DEFAULT_AREA_SPAWN_CAP = 200
        const val MAX_MONSTERS_PER_ROOM = 15
        private const val DEFAULT_MONSTER_BASE_AGILITY = 42
        private const val AGILITY_PER_LEVEL = 3
        private const val MAX_MONSTER_AGILITY = 100
        private const val MULTI_ATTACK_MIN_LEVEL = 4
        private const val SINGLE_ATTACK_ENERGY_COST = 1_000
        private const val MULTI_PRIMARY_ENERGY_COST = 550
        private const val MULTI_SECONDARY_ENERGY_COST = 450
        private const val SECONDARY_DAMAGE_NUMERATOR = 3
        private const val SECONDARY_DAMAGE_DENOMINATOR = 4
        private const val SECONDARY_ACCURACY_MOD = -5
        private const val VENOM_PROC_CHANCE_PERCENT = 25
        private const val KNOCKDOWN_PROC_CHANCE_PERCENT = 20
        private const val LIFE_DRAIN_PROC_CHANCE_PERCENT = 20

        const val ALIGNMENT_PASSIVE = 0
        const val ALIGNMENT_HOSTILE = 1
        const val ALIGNMENT_PEACEFUL = 3
        const val ALIGNMENT_GUARD = 4

        private const val PERCENT_SCALE = 100
        private const val REGEN_HP_DIVISOR = 12
        private const val LOW_TIER_LEVEL_MAX = 3
        private const val BOSS_LEVEL_BONUS = 6
        private const val ELITE_LEVEL_BONUS = 3
        private const val MAP_TIER_CAP = 15
        private const val BASE_HP = 14
        private const val HP_PER_LEVEL = 11
        private const val HP_ENTITY_MOD = 8
        private const val BASE_AC = 10
        private const val AC_PER_LEVEL = 3
        private const val DR_TENTHS_PER_LEVEL = 4
        private const val BASE_MR = 15
        private const val MR_PER_LEVEL = 4
        private const val BASE_ACCURACY = 22
        private const val ACCURACY_PER_LEVEL = 5
        private const val BASE_MIN_DMG = 2
        private const val BASE_MAX_DMG = 5
        private const val MAX_DMG_PER_LEVEL = 2
        private const val BASE_EXP = 45L
        private const val EXP_PER_LEVEL = 45L
        private const val HOSTILE_FOLLOW_PCT = 55
        private const val PEACEFUL_FOLLOW_PCT = 25
        private const val BASE_PERCEPTION = 25
        private const val PERCEPTION_PER_LEVEL = 3
        private const val CASTER_SPELL_PCT = 35
        private const val BOSS_SPELL_PCT = 45

        private const val RESIST_IMMUNE = 100
        private const val RESIST_STRONG = 50
        private const val RESIST_MODERATE = 25
        private const val VULNERABLE_MODERATE = -30
        private const val VULNERABLE_STRONG = -50

        private const val COPPER_MIN_PER_LEVEL = 8L
        private const val COPPER_MAX_PER_LEVEL = 28L
        private const val COPPER_FLAT_BONUS = 10L
        private const val LOW_TIER_DROP_CHANCE = 25
        private const val HIGH_TIER_DROP_CHANCE = 20

        private const val XP_SCALE_PER_LEVEL_DIFF = 0.12
        private const val MIN_XP_MULTIPLIER = 0.25
        private const val MAX_XP_MULTIPLIER = 1.75
        private const val MIN_SCALED_XP = 1L

        private val LOW_TIER_LOOT_ITEMS = listOf(1, 4, 10, 16, 20, 21, 25)
        private val HIGH_TIER_LOOT_ITEMS = listOf(2, 6, 11, 13, 17, 18, 21, 22, 23, 24)
    }

    /**
     * Returns all living monsters currently in [roomId], lazily spawning the room on first access.
     */
    fun getMonstersInRoom(roomId: String): List<MonsterInstance> {
        ensureRoomSpawned(roomId)
        val list = monstersByRoom[roomId] ?: return emptyList()
        synchronized(list) {
            return list.filter { it.isAlive }
        }
    }

    /**
     * Returns a snapshot of all living monsters across all currently spawned rooms.
     */
    fun getAllActiveMonsters(): List<MonsterInstance> {
        val result = mutableListOf<MonsterInstance>()
        for (list in monstersByRoom.values) {
            synchronized(list) {
                for (m in list) {
                    if (m.isAlive) result.add(m)
                }
            }
        }
        return result
    }

    /**
     * Finds a living monster in [roomId] matching [query] by exact name, prefix, or substring.
     * Blank queries prioritize hostile monsters.
     */
    fun findMonsterInRoom(roomId: String, query: String): MonsterInstance? {
        val monsters = getMonstersInRoom(roomId)
        val q = query.trim().lowercase()
        if (q.isEmpty()) return monsters.firstOrNull { it.hostile } ?: monsters.firstOrNull()
        return monsters.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: monsters.firstOrNull { it.name.startsWith(q, ignoreCase = true) }
            ?: monsters.firstOrNull { it.name.contains(q, ignoreCase = true) }
    }

    /**
     * Finds a living monster in [roomId] by its unique [instanceId].
     */
    fun findMonsterById(roomId: String, instanceId: String): MonsterInstance? =
        getMonstersInRoom(roomId).firstOrNull { it.instanceId == instanceId }

    /**
     * Spawns a monster directly into [roomId] from a template ID and display parameters (e.g., sysop spawn).
     *
     * @param roomId Target room identifier.
     * @param templateId Monster template/entity ID.
     * @param name Display name of the monster.
     * @param hostile Whether the monster is hostile to players.
     * @param artKey Visual art key used by the client.
     * @return The spawned [MonsterInstance], or `null` if [roomId] does not exist or is at capacity.
     */
    fun spawnMonsterInRoom(
        roomId: String,
        templateId: Int,
        name: String,
        hostile: Boolean = true,
        artKey: String = "orc_rogue",
    ): MonsterInstance? {
        val room = worldRepository.getRoom(roomId) ?: return null
        ensureRoomSpawned(roomId)
        val list = monstersByRoom.computeIfAbsent(roomId) { mutableListOf() }
        synchronized(list) {
            if (list.count { it.isAlive } >= MAX_MONSTERS_PER_ROOM) return null
            val instance = spawnFromEntity(room, templateId, name, hostile, artKey)
            list.add(instance)
            return instance
        }
    }

    /**
     * Immediately removes [monster] from its current room without dropping loot or queueing a respawn.
     *
     * @param monster Active monster instance to despawn.
     * @return `true` if the monster was found and removed.
     */
    fun despawnMonster(monster: MonsterInstance): Boolean {
        val list = monstersByRoom[monster.roomId] ?: return false
        synchronized(list) {
            val removed = list.removeIf { it.instanceId == monster.instanceId }
            if (removed) {
                monster.currentHp = 0
                monster.lockedTargetSessionId = null
            }
            return removed
        }
    }

    /**
     * Clears all current monsters and pending respawns in [roomId] and re-spawns its static room entities.
     *
     * @param roomId Target room identifier.
     * @return Number of monsters freshly spawned into the room.
     */
    fun resetRoomSpawns(roomId: String): Int {
        val room = worldRepository.getRoom(roomId) ?: return 0
        pendingRespawns.removeIf { it.roomId == roomId }
        val list = monstersByRoom.computeIfAbsent(roomId) { mutableListOf() }
        initializedRooms.add(roomId)
        synchronized(list) {
            list.clear()
            for (ent in room.entities) {
                list.add(spawnFromEntity(room, ent.entityId, ent.name, ent.hostile, ent.artKey, ent.regenTimeSeconds))
            }
            return list.size
        }
    }

    /**
     * Lazily spawns all static entities defined in [roomId] if not yet initialized.
     */
    fun ensureRoomSpawned(roomId: String) {
        if (!initializedRooms.add(roomId)) return
        val room = worldRepository.getRoom(roomId) ?: return
        val list = monstersByRoom.computeIfAbsent(roomId) { mutableListOf() }
        synchronized(list) {
            for (ent in room.entities) {
                list.add(spawnFromEntity(room, ent.entityId, ent.name, ent.hostile, ent.artKey, ent.regenTimeSeconds))
            }
        }
    }

    /**
     * Computes the effective respawn delay in milliseconds for a monster with [regenTimeSeconds],
     * scaled by [RealmGameplayConfig.respawnRateMultiplier].
     */
    fun calculateRespawnDelayMs(regenTimeSeconds: Int): Long {
        val baseDelayMs = if (regenTimeSeconds > 0) {
            regenTimeSeconds.toLong() * MILLIS_PER_SECOND
        } else {
            DEFAULT_RESPAWN_DELAY_MS
        }
        val multiplier = gameplayConfig.respawnRateMultiplier.coerceAtLeast(0.01)
        return (baseDelayMs / multiplier).roundToLong().coerceAtLeast(MIN_RESPAWN_DELAY_MS)
    }

    /**
     * Counts all currently alive monster instances in rooms belonging to [mapNumber].
     */
    fun countAliveMonstersInArea(mapNumber: Int): Int {
        var count = 0
        for ((roomId, list) in monstersByRoom) {
            val room = worldRepository.getRoom(roomId) ?: continue
            if (room.mapNumber != mapNumber) continue
            synchronized(list) {
                count += list.count { it.isAlive }
            }
        }
        return count
    }

    /**
     * Moves an alive [monster] from its current room into [targetRoomId], respecting room capacity.
     */
    fun moveMonster(monster: MonsterInstance, targetRoomId: String): Boolean {
        if (!monster.isAlive || monster.roomId == targetRoomId) return false
        if (worldRepository.getRoom(targetRoomId) == null) return false

        val oldRoomId = monster.roomId
        val destList = monstersByRoom.computeIfAbsent(targetRoomId) { mutableListOf() }
        synchronized(destList) {
            if (destList.size >= MAX_MONSTERS_PER_ROOM) return false
        }

        val oldList = monstersByRoom[oldRoomId]
        if (oldList != null) {
            synchronized(oldList) {
                if (!oldList.removeIf { it.instanceId == monster.instanceId }) return false
            }
        }
        monster.roomId = targetRoomId
        synchronized(destList) {
            destList.add(monster)
        }
        return true
    }

    /**
     * Builds the structured [LootTable] for a monster based on hostility and level tier.
     */
    fun buildLootTable(hostile: Boolean, level: Int): LootTable {
        if (!hostile) {
            return LootTable(entries = emptyList(), minCopper = 0L, maxCopper = 0L)
        }
        val pool = if (level <= LOW_TIER_LEVEL_MAX) LOW_TIER_LOOT_ITEMS else HIGH_TIER_LOOT_ITEMS
        val chance = if (level <= LOW_TIER_LEVEL_MAX) LOW_TIER_DROP_CHANCE else HIGH_TIER_DROP_CHANCE
        return LootTable(
            entries = pool.map { LootTableEntry(itemId = it, dropChancePercent = chance) },
            minCopper = COPPER_MIN_PER_LEVEL * level,
            maxCopper = COPPER_MAX_PER_LEVEL * level + COPPER_FLAT_BONUS,
        )
    }

    /**
     * Rolls a [LootTable] to produce item instances and tiered copper currency.
     */
    fun rollLoot(table: LootTable, rng: Random = Random): LootRollResult {
        val items = mutableListOf<ItemInstance>()
        for (entry in table.entries) {
            if (items.size >= table.maxItems) break
            if (rng.nextInt(PERCENT_SCALE) < entry.dropChancePercent) {
                itemCatalog.createInstance(entry.itemId)?.let { items.add(it) }
            }
        }
        val copper = if (table.maxCopper > table.minCopper) {
            rng.nextLong(table.minCopper, table.maxCopper + 1L)
        } else {
            table.minCopper.coerceAtLeast(0L)
        }
        return LootRollResult(items = items, totalCopper = copper)
    }

    /**
     * Computes level-scaled experience reward when a player of [killerLevel] defeats a monster
     * of [monsterLevel] with base experience [baseExp].
     */
    fun calculateScaledExp(monsterLevel: Int, killerLevel: Int, baseExp: Long): Long {
        if (baseExp <= 0L) return 0L
        val levelDiff = monsterLevel - killerLevel
        val multiplier = (1.0 + levelDiff * XP_SCALE_PER_LEVEL_DIFF)
            .coerceIn(MIN_XP_MULTIPLIER, MAX_XP_MULTIPLIER)
        return (baseExp * multiplier).roundToLong().coerceAtLeast(MIN_SCALED_XP)
    }

    /**
     * Removes a slain [monster] from its room, drops carried loot onto the room floor,
     * and queues a respawn in its home room.
     */
    fun handleMonsterKilled(
        monster: MonsterInstance,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<List<ItemInstance>, Long> {
        val list = monstersByRoom[monster.roomId]
        if (list != null) {
            synchronized(list) {
                list.removeIf { it.instanceId == monster.instanceId }
            }
        }
        // Drop carried loot & coins onto the room floor
        val droppedItems = monster.carriedItems.toList()
        for (item in droppedItems) {
            groundRepository.addItem(monster.roomId, item, nowMs)
        }
        val droppedCopper = monster.carriedCopper
        if (droppedCopper > 0L) {
            groundRepository.addCopper(monster.roomId, droppedCopper)
        }
        // Schedule respawn in home room respecting regenTimeSeconds & respawnRateMultiplier
        val delayMs = calculateRespawnDelayMs(monster.regenTimeSeconds)
        pendingRespawns.add(
            PendingRespawn(
                roomId = monster.homeRoomId,
                entityId = monster.templateId,
                name = monster.name,
                hostile = monster.hostile,
                artKey = monster.artKey,
                respawnAtMs = nowMs + delayMs,
                regenTimeSeconds = monster.regenTimeSeconds,
            ),
        )
        return droppedItems to droppedCopper
    }

    /**
     * Spawns all pending monsters whose respawn timestamp is at or before [nowMs].
     */
    fun processRespawns(
        nowMs: Long = System.currentTimeMillis(),
        roomSpawnCap: Int = DEFAULT_ROOM_SPAWN_CAP,
        areaSpawnCap: Int = DEFAULT_AREA_SPAWN_CAP,
    ): List<MonsterInstance> {
        val spawned = mutableListOf<MonsterInstance>()
        val due = pendingRespawns.filter { it.respawnAtMs <= nowMs }
        for (entry in due) {
            val room = worldRepository.getRoom(entry.roomId)
            if (room == null) {
                pendingRespawns.remove(entry)
                continue
            }
            val list = monstersByRoom.computeIfAbsent(entry.roomId) { mutableListOf() }
            val areaAlive = countAliveMonstersInArea(room.mapNumber)
            if (areaAlive >= areaSpawnCap) {
                continue
            }
            synchronized(list) {
                val roomAlive = list.count { it.isAlive }
                if (roomAlive < roomSpawnCap) {
                    if (pendingRespawns.remove(entry)) {
                        val m = spawnFromEntity(
                            room,
                            entry.entityId,
                            entry.name,
                            entry.hostile,
                            entry.artKey,
                            entry.regenTimeSeconds,
                        )
                        list.add(m)
                        spawned.add(m)
                    }
                }
            }
        }
        return spawned
    }

    /**
     * Applies slow-tick poison damage or natural HP regeneration to all active monsters.
     */
    fun processSlowTickRegenAndPoison() {
        for (list in monstersByRoom.values) {
            synchronized(list) {
                for (m in list) {
                    if (!m.isAlive) continue
                    if (m.poisonLevel > 0) {
                        m.currentHp = (m.currentHp - m.poisonLevel).coerceAtLeast(1)
                        m.poisonLevel = (m.poisonLevel - 1).coerceAtLeast(0)
                    } else if (m.currentHp < m.maxHp) {
                        m.currentHp = (m.currentHp + (m.maxHp / REGEN_HP_DIVISOR).coerceAtLeast(1)).coerceAtMost(m.maxHp)
                    }
                }
            }
        }
    }

    /**
     * Decrements knockdown/stun timers and active spell durations on all active monsters.
     */
    fun tickKnockdowns() {
        for (list in monstersByRoom.values) {
            synchronized(list) {
                for (m in list) {
                    if (m.smashKnockdownTicks > 0) m.smashKnockdownTicks -= 1
                    val iter = m.activeSpells.iterator()
                    while (iter.hasNext()) {
                        val eff = iter.next()
                        eff.remainingTicks -= 1
                        if (eff.remainingTicks <= 0) iter.remove()
                    }
                }
            }
        }
    }

    private fun spawnFromEntity(
        room: RoomData,
        entityId: Int,
        name: String,
        hostile: Boolean,
        artKey: String,
        regenTimeSeconds: Int = RoomEntityData.DEFAULT_REGEN_TIME_SECONDS,
    ): MonsterInstance {
        val lower = name.lowercase()
        val isGuard = lower.contains("guard") || lower.contains("knight") || lower.contains("constable") || lower.contains("watchman")
        val alignment = when {
            isGuard -> ALIGNMENT_GUARD
            hostile -> ALIGNMENT_HOSTILE
            else -> ALIGNMENT_PEACEFUL
        }

        // Deterministic tier scaling based on map number + entity hash so mobs feel authentic across zones
        val baseTier = when (room.mapNumber) {
            1 -> 1 + (abs(entityId) % 3)
            2, 3, 9 -> 3 + (abs(entityId) % 4)
            else -> (room.mapNumber.coerceIn(1, MAP_TIER_CAP) / 2) + 2 + (abs(entityId) % 4)
        }
        val level = when {
            lower.contains("dragon") || lower.contains("demon") || lower.contains("lord") -> baseTier + BOSS_LEVEL_BONUS
            lower.contains("guard") || lower.contains("captain") || lower.contains("troll") || lower.contains("ogre") -> baseTier + ELITE_LEVEL_BONUS
            lower.contains("rat") || lower.contains("kobold") || lower.contains("goblin") || lower.contains("wolf") -> baseTier.coerceAtLeast(1)
            else -> baseTier
        }

        val maxHp = BASE_HP + level * HP_PER_LEVEL + (abs(entityId) % HP_ENTITY_MOD)
        val ac = BASE_AC + level * AC_PER_LEVEL
        val drTenths = level * DR_TENTHS_PER_LEVEL
        val mr = BASE_MR + level * MR_PER_LEVEL
        val accy = BASE_ACCURACY + level * ACCURACY_PER_LEVEL
        val minDmg = (BASE_MIN_DMG + level).coerceAtLeast(1)
        val maxDmg = BASE_MAX_DMG + level * MAX_DMG_PER_LEVEL
        val exp = BASE_EXP + level * EXP_PER_LEVEL
        val followPct = if (hostile) HOSTILE_FOLLOW_PCT else PEACEFUL_FOLLOW_PCT
        val mobType = MobType.infer(name, room.biome)

        val lootTable = buildLootTable(hostile, level)
        val rolledLoot = rollLoot(lootTable)
        val (spellIds, castPct) = inferMonsterSpells(lower, mobType)

        val agility = (DEFAULT_MONSTER_BASE_AGILITY + level * AGILITY_PER_LEVEL).coerceAtMost(MAX_MONSTER_AGILITY)
        val attackSlots = buildDefaultAttackSlots(lower, level, minDmg, maxDmg)

        return MonsterInstance(
            templateId = entityId,
            name = name,
            artKey = artKey,
            mobType = mobType,
            alignment = alignment,
            hostile = hostile,
            level = level,
            currentHp = maxHp,
            maxHp = maxHp,
            armorClass = ac,
            damageResistTenths = drTenths,
            magicResist = mr,
            accuracy = accy,
            minDamage = minDmg,
            maxDamage = maxDmg,
            expReward = exp,
            followPercent = followPct,
            roomId = room.id,
            homeRoomId = room.id,
            isStationary = !hostile && !isGuard,
            carriedItems = rolledLoot.items.toMutableList(),
            carriedCopper = rolledLoot.totalCopper,
            regenTimeSeconds = regenTimeSeconds,
            agility = agility,
            roundEnergy = MonsterInstance.DEFAULT_ROUND_ENERGY,
            attackSlots = attackSlots,
            elementalResists = inferElementalResists(lower, mobType),
            spellIds = spellIds,
            spellCastPercent = castPct,
            isCowardly = inferCowardly(lower),
            factionId = inferFaction(lower, isGuard, mobType),
            perception = BASE_PERCEPTION + level * PERCEPTION_PER_LEVEL,
        )
    }

    /**
     * Builds thematic energy-budgeted attack slots and special hit procs for a spawned monster.
     */
    private fun buildDefaultAttackSlots(
        lowerName: String,
        level: Int,
        minDmg: Int,
        maxDmg: Int,
    ): List<MonsterAttackSlot> {
        val isVenomous = lowerName.contains("spider") || lowerName.contains("snake") ||
            lowerName.contains("viper") || lowerName.contains("scorpion") || lowerName.contains("slime")
        val isHeavyBruiser = lowerName.contains("dragon") || lowerName.contains("troll") ||
            lowerName.contains("ogre") || lowerName.contains("golem")
        val isVampiric = lowerName.contains("vampire") || lowerName.contains("wraith") ||
            lowerName.contains("lich")

        val primaryProc = when {
            isVenomous -> MonsterSpecialProc.POISON
            isHeavyBruiser -> MonsterSpecialProc.KNOCKDOWN
            isVampiric -> MonsterSpecialProc.LIFE_DRAIN
            else -> MonsterSpecialProc.NONE
        }
        val primaryProcChance = when (primaryProc) {
            MonsterSpecialProc.POISON -> VENOM_PROC_CHANCE_PERCENT
            MonsterSpecialProc.KNOCKDOWN -> KNOCKDOWN_PROC_CHANCE_PERCENT
            MonsterSpecialProc.LIFE_DRAIN -> LIFE_DRAIN_PROC_CHANCE_PERCENT
            else -> 0
        }

        if (level < MULTI_ATTACK_MIN_LEVEL) {
            return listOf(
                MonsterAttackSlot(
                    name = "primary strike",
                    verb = "strike",
                    minDamage = minDmg,
                    maxDamage = maxDmg,
                    energyCost = SINGLE_ATTACK_ENERGY_COST,
                    specialProc = primaryProc,
                    procChancePercent = primaryProcChance,
                ),
            )
        }

        val secondaryMin = (minDmg * SECONDARY_DAMAGE_NUMERATOR / SECONDARY_DAMAGE_DENOMINATOR).coerceAtLeast(1)
        val secondaryMax = (maxDmg * SECONDARY_DAMAGE_NUMERATOR / SECONDARY_DAMAGE_DENOMINATOR).coerceAtLeast(secondaryMin)
        return listOf(
            MonsterAttackSlot(
                name = "primary strike",
                verb = "strike",
                minDamage = minDmg,
                maxDamage = maxDmg,
                energyCost = MULTI_PRIMARY_ENERGY_COST,
                specialProc = primaryProc,
                procChancePercent = primaryProcChance,
            ),
            MonsterAttackSlot(
                name = "follow-up strike",
                verb = "slash",
                accuracyMod = SECONDARY_ACCURACY_MOD,
                minDamage = secondaryMin,
                maxDamage = secondaryMax,
                energyCost = MULTI_SECONDARY_ENERGY_COST,
            ),
        )
    }

    private fun inferElementalResists(lowerName: String, mobType: MobType): Map<ElementType, Int> {
        val resists = mutableMapOf<ElementType, Int>()
        when (mobType) {
            MobType.UNDEAD, MobType.SPIRIT -> {
                resists[ElementType.COLD] = RESIST_STRONG
                resists[ElementType.POISON] = RESIST_IMMUNE
                resists[ElementType.SHADOW] = RESIST_STRONG
                resists[ElementType.HOLY] = VULNERABLE_STRONG
                resists[ElementType.FIRE] = VULNERABLE_MODERATE
            }
            MobType.DEMON -> {
                resists[ElementType.FIRE] = RESIST_STRONG
                resists[ElementType.SHADOW] = RESIST_STRONG
                resists[ElementType.HOLY] = VULNERABLE_STRONG
                resists[ElementType.COLD] = VULNERABLE_MODERATE
            }
            MobType.CONSTRUCT -> {
                resists[ElementType.POISON] = RESIST_IMMUNE
                resists[ElementType.ARCANE] = RESIST_MODERATE
                resists[ElementType.ACID] = VULNERABLE_MODERATE
            }
            MobType.ELEMENTAL -> {
                when {
                    lowerName.contains("fire") || lowerName.contains("flame") || lowerName.contains("efreet") -> {
                        resists[ElementType.FIRE] = RESIST_IMMUNE
                        resists[ElementType.COLD] = VULNERABLE_STRONG
                    }
                    lowerName.contains("ice") || lowerName.contains("frost") -> {
                        resists[ElementType.COLD] = RESIST_IMMUNE
                        resists[ElementType.FIRE] = VULNERABLE_STRONG
                    }
                    lowerName.contains("acid") || lowerName.contains("slime") || lowerName.contains("ooze") -> {
                        resists[ElementType.ACID] = RESIST_IMMUNE
                        resists[ElementType.POISON] = RESIST_STRONG
                    }
                }
            }
            MobType.INSECTOID -> {
                resists[ElementType.POISON] = RESIST_MODERATE
                resists[ElementType.FIRE] = VULNERABLE_MODERATE
            }
            else -> Unit
        }
        return resists
    }

    private fun inferMonsterSpells(lowerName: String, mobType: MobType): Pair<List<Int>, Int> = when {
        lowerName.contains("lich") || lowerName.contains("necromancer") -> listOf(
            InMemorySpellCatalogRepository.SPELL_SHADOW_BOLT,
            InMemorySpellCatalogRepository.SPELL_HAIL_STORM,
        ) to BOSS_SPELL_PCT
        lowerName.contains("dragon") || lowerName.contains("demon") || lowerName.contains("efreet") -> listOf(
            InMemorySpellCatalogRepository.SPELL_FIREBALL,
            InMemorySpellCatalogRepository.SPELL_LIGHTNING_BOLT,
        ) to BOSS_SPELL_PCT
        lowerName.contains("mage") || lowerName.contains("wizard") || lowerName.contains("sorcerer") || lowerName.contains("warlock") -> listOf(
            InMemorySpellCatalogRepository.SPELL_MAGIC_MISSILE,
            InMemorySpellCatalogRepository.SPELL_LIGHTNING_BOLT,
            InMemorySpellCatalogRepository.SPELL_ARCANE_SHIELD,
        ) to CASTER_SPELL_PCT
        lowerName.contains("shaman") || lowerName.contains("priest") || lowerName.contains("cleric") || lowerName.contains("druid") -> listOf(
            InMemorySpellCatalogRepository.SPELL_CURE_LIGHT,
            InMemorySpellCatalogRepository.SPELL_VENOM_STRIKE,
            InMemorySpellCatalogRepository.SPELL_HOLY_SMITE,
        ) to CASTER_SPELL_PCT
        mobType == MobType.DEMON -> listOf(InMemorySpellCatalogRepository.SPELL_SHADOW_BOLT) to CASTER_SPELL_PCT
        else -> emptyList<Int>() to 0
    }

    private fun inferCowardly(lowerName: String): Boolean =
        lowerName.contains("goblin") ||
            lowerName.contains("kobold") ||
            lowerName.contains("rat") ||
            lowerName.contains("imp") ||
            lowerName.contains("bandit")

    private fun inferFaction(lowerName: String, isGuard: Boolean, mobType: MobType): String = when {
        isGuard -> "guard"
        lowerName.contains("goblin") -> "goblin"
        lowerName.contains("orc") -> "orc"
        lowerName.contains("kobold") -> "kobold"
        lowerName.contains("bandit") || lowerName.contains("thief") -> "bandit"
        lowerName.contains("wolf") || lowerName.contains("hound") -> "wolf"
        mobType == MobType.UNDEAD -> "undead"
        mobType == MobType.DEMON -> "demon"
        else -> ""
    }
}
