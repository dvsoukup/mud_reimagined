package com.mudreimagined.features.monsters

import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.ActiveSpellEffect
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomEntityData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.shared.config.RealmGameplayConfig
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random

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
 *
 * @property name Descriptive name of the attack (e.g., "claw swipe", "venomous bite").
 * @property verb Action verb emitted in combat swing events.
 * @property accuracyMod Additive accuracy modifier applied to the monster's base accuracy.
 * @property minDamage Minimum base damage roll for this slot.
 * @property maxDamage Maximum base damage roll for this slot.
 * @property energyCost Energy consumed from the monster's per-round energy budget.
 * @property specialProc Optional special effect triggered on a successful hit.
 * @property procChancePercent Percentage chance (0..100) for [specialProc] to trigger on hit.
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
 * Alignment values matching MajorMUD conventions:
 * 0 = Passive, 1/2/5/6 = Hostile, 3 = Peaceful, 4 = Guard/Lawful
 */
data class MonsterInstance(
    val instanceId: String = UUID.randomUUID().toString().take(8),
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

    companion object {
        const val DEFAULT_AGILITY = 50
        const val DEFAULT_ROUND_ENERGY = 1_000
    }

    fun healthConditionText(): String {
        val pct = if (maxHp > 0) (currentHp * 100) / maxHp else 0
        return when {
            pct >= 100 -> "healthy and unharmed"
            pct >= 85 -> "slightly scratched"
            pct >= 65 -> "lightly wounded"
            pct >= 45 -> "moderately damaged"
            pct >= 25 -> "heavily wounded"
            pct >= 10 -> "critically wounded"
            else -> "near death"
        }
    }
}

data class PendingRespawn(
    val roomId: String,
    val entityId: Int,
    val name: String,
    val hostile: Boolean,
    val artKey: String,
    val respawnAtMs: Long,
    val regenTimeSeconds: Int = RoomEntityData.DEFAULT_REGEN_TIME_SECONDS,
)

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
    }

    fun getMonstersInRoom(roomId: String): List<MonsterInstance> {
        ensureRoomSpawned(roomId)
        val list = monstersByRoom[roomId] ?: return emptyList()
        synchronized(list) {
            return list.filter { it.isAlive }
        }
    }

    fun findMonsterInRoom(roomId: String, query: String): MonsterInstance? {
        val monsters = getMonstersInRoom(roomId)
        val q = query.trim().lowercase()
        if (q.isEmpty()) return monsters.firstOrNull { it.hostile } ?: monsters.firstOrNull()
        return monsters.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: monsters.firstOrNull { it.name.startsWith(q, ignoreCase = true) }
            ?: monsters.firstOrNull { it.name.contains(q, ignoreCase = true) }
    }

    fun findMonsterById(roomId: String, instanceId: String): MonsterInstance? =
        getMonstersInRoom(roomId).firstOrNull { it.instanceId == instanceId }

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
     *
     * @param regenTimeSeconds Monster template regeneration time in seconds.
     * @return Effective respawn delay in milliseconds, at least [MIN_RESPAWN_DELAY_MS].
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
     *
     * @param mapNumber Area / map number to count.
     * @return Total alive monsters in the area.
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

    fun processSlowTickRegenAndPoison() {
        for (list in monstersByRoom.values) {
            synchronized(list) {
                for (m in list) {
                    if (!m.isAlive) continue
                    if (m.poisonLevel > 0) {
                        m.currentHp = (m.currentHp - m.poisonLevel).coerceAtLeast(1)
                        m.poisonLevel = (m.poisonLevel - 1).coerceAtLeast(0)
                    } else if (m.currentHp < m.maxHp) {
                        m.currentHp = (m.currentHp + (m.maxHp / 12).coerceAtLeast(1)).coerceAtMost(m.maxHp)
                    }
                }
            }
        }
    }

    fun tickKnockdowns() {
        for (list in monstersByRoom.values) {
            synchronized(list) {
                for (m in list) {
                    if (m.smashKnockdownTicks > 0) m.smashKnockdownTicks -= 1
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
            isGuard -> 4
            hostile -> 1
            else -> 3
        }

        // Deterministic tier scaling based on map number + entity hash so mobs feel authentic across zones
        val baseTier = when (room.mapNumber) {
            1 -> 1 + (abs(entityId) % 3)
            2, 3, 9 -> 3 + (abs(entityId) % 4)
            else -> (room.mapNumber.coerceIn(1, 15) / 2) + 2 + (abs(entityId) % 4)
        }
        val level = when {
            lower.contains("dragon") || lower.contains("demon") || lower.contains("lord") -> baseTier + 6
            lower.contains("guard") || lower.contains("captain") || lower.contains("troll") || lower.contains("ogre") -> baseTier + 3
            lower.contains("rat") || lower.contains("kobold") || lower.contains("goblin") || lower.contains("wolf") -> baseTier.coerceAtLeast(1)
            else -> baseTier
        }

        val maxHp = (14 + level * 11 + (abs(entityId) % 8))
        val ac = (10 + level * 3)
        val drTenths = (level * 4)
        val mr = (15 + level * 4)
        val accy = (22 + level * 5)
        val minDmg = (2 + level).coerceAtLeast(1)
        val maxDmg = (5 + level * 2)
        val exp = (45L + level * 45L)
        val followPct = if (hostile) 55 else 25

        val carried = mutableListOf<ItemInstance>()
        // Roll treasure drop (25% chance for a thematic item)
        if (hostile && Random.nextInt(100) < 30) {
            val dropPool = if (level <= 3) listOf(1, 4, 10, 16, 20, 21, 25) else listOf(2, 6, 11, 13, 17, 18, 21, 22, 23, 24)
            itemCatalog.createInstance(dropPool.random())?.let { carried.add(it) }
        }
        val copper = if (hostile) Random.nextLong(8L * level, 28L * level + 10L) else 0L

        val agility = (DEFAULT_MONSTER_BASE_AGILITY + level * AGILITY_PER_LEVEL).coerceAtMost(MAX_MONSTER_AGILITY)
        val attackSlots = buildDefaultAttackSlots(lower, level, minDmg, maxDmg)

        return MonsterInstance(
            templateId = entityId,
            name = name,
            artKey = artKey,
            mobType = MobType.infer(name, room.biome),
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
            carriedItems = carried,
            carriedCopper = copper,
            regenTimeSeconds = regenTimeSeconds,
            agility = agility,
            roundEnergy = MonsterInstance.DEFAULT_ROUND_ENERGY,
            attackSlots = attackSlots,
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
}
