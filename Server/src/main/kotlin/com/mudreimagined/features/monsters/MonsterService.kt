package com.mudreimagined.features.monsters

import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.ActiveSpellEffect
import com.mudreimagined.features.magic.ElementType
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.WorldRepository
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
 * Single item drop entry in a monster's structured [LootTable].
 *
 * @property itemId Template ID in [ItemCatalogRepository].
 * @property dropChancePercent Roll probability (`1..100`) for this entry to drop.
 */
data class LootTableEntry(
    val itemId: Int,
    val dropChancePercent: Int,
)

/**
 * Structured loot table defining candidate item drops and copper currency bounds for a monster.
 *
 * @property entries Weighted item drop entries evaluated independently.
 * @property minCopper Minimum copper value dropped on defeat.
 * @property maxCopper Maximum copper value dropped on defeat.
 * @property maxItems Maximum number of items that can drop from a single roll.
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
    val elementalResists: Map<ElementType, Int> = emptyMap(),
    val spellIds: List<Int> = emptyList(),
    val spellCastPercent: Int = 0,
    val isCowardly: Boolean = false,
    val factionId: String = "",
    val perception: Int = DEFAULT_PERCEPTION,
) {
    val isAlive: Boolean get() = currentHp > 0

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
)

/**
 * Domain service managing monster spawning, room membership, movement, loot tables,
 * level-scaled XP calculations, respawns, poison, and knockdown ticks.
 */
class MonsterService(
    private val worldRepository: WorldRepository,
    private val itemCatalog: ItemCatalogRepository,
    private val groundRepository: RoomGroundRepository,
) {
    private val monstersByRoom = ConcurrentHashMap<String, MutableList<MonsterInstance>>()
    private val initializedRooms = ConcurrentHashMap.newKeySet<String>()
    private val pendingRespawns = ConcurrentHashMap.newKeySet<PendingRespawn>()

    companion object {
        const val DEFAULT_RESPAWN_DELAY_MS = 90_000L
        const val MAX_MONSTERS_PER_ROOM = 15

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
     * Lazily spawns all static entities defined in [roomId] if not yet initialized.
     */
    fun ensureRoomSpawned(roomId: String) {
        if (!initializedRooms.add(roomId)) return
        val room = worldRepository.getRoom(roomId) ?: return
        val list = monstersByRoom.computeIfAbsent(roomId) { mutableListOf() }
        synchronized(list) {
            for (ent in room.entities) {
                list.add(spawnFromEntity(room, ent.entityId, ent.name, ent.hostile, ent.artKey))
            }
        }
    }

    /**
     * Moves an alive [monster] from its current room into [targetRoomId], respecting room capacity.
     *
     * @param monster Monster instance to relocate.
     * @param targetRoomId Destination room identifier.
     * @return `true` if the monster was moved; `false` if destination is invalid, same room, or full.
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
     *
     * @param table Loot table to roll.
     * @param rng Random source for deterministic testing.
     * @return [LootRollResult] with rolled items and copper.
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
    fun handleMonsterKilled(monster: MonsterInstance): Pair<List<ItemInstance>, Long> {
        val list = monstersByRoom[monster.roomId]
        if (list != null) {
            synchronized(list) {
                list.removeIf { it.instanceId == monster.instanceId }
            }
        }
        // Drop carried loot & coins onto the room floor
        val droppedItems = monster.carriedItems.toList()
        for (item in droppedItems) {
            groundRepository.addItem(monster.roomId, item)
        }
        val droppedCopper = monster.carriedCopper
        if (droppedCopper > 0L) {
            groundRepository.addCopper(monster.roomId, droppedCopper)
        }
        // Schedule respawn in home room
        pendingRespawns.add(
            PendingRespawn(
                roomId = monster.homeRoomId,
                entityId = monster.templateId,
                name = monster.name,
                hostile = monster.hostile,
                artKey = monster.artKey,
                respawnAtMs = System.currentTimeMillis() + DEFAULT_RESPAWN_DELAY_MS,
            ),
        )
        return droppedItems to droppedCopper
    }

    /**
     * Spawns all pending monsters whose respawn timestamp is at or before [nowMs].
     */
    fun processRespawns(nowMs: Long = System.currentTimeMillis()): List<MonsterInstance> {
        val spawned = mutableListOf<MonsterInstance>()
        val due = pendingRespawns.filter { it.respawnAtMs <= nowMs }
        for (entry in due) {
            if (!pendingRespawns.remove(entry)) continue
            val room = worldRepository.getRoom(entry.roomId) ?: continue
            val list = monstersByRoom.computeIfAbsent(entry.roomId) { mutableListOf() }
            synchronized(list) {
                if (list.size < MAX_MONSTERS_PER_ROOM) {
                    val m = spawnFromEntity(room, entry.entityId, entry.name, entry.hostile, entry.artKey)
                    list.add(m)
                    spawned.add(m)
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
            elementalResists = inferElementalResists(lower, mobType),
            spellIds = spellIds,
            spellCastPercent = castPct,
            isCowardly = inferCowardly(lower),
            factionId = inferFaction(lower, isGuard, mobType),
            perception = BASE_PERCEPTION + level * PERCEPTION_PER_LEVEL,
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
