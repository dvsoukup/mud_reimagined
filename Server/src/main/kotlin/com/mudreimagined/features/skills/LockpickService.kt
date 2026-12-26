package com.mudreimagined.features.skills

import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.RoomGroundRepository
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Type of lockable world object managed by [LockpickService].
 */
enum class LockTargetKind {
    EXIT,
    CONTAINER,
}

/**
 * Armed or disarmed trap attached to a locked door, chest, or room feature.
 *
 * @property trapName Human-readable trap description (e.g., `"poison needle trap"`).
 * @property detectDc Perception roll DC required to spot the trap while searching.
 * @property disarmDc Skill roll DC required to safely disarm the trap.
 * @property damage Damage inflicted when the trap springs.
 * @property poisonAmount Optional poison stacks applied when the trap springs.
 * @property isArmed Whether the trap is currently armed.
 * @property isDiscovered Whether the trap has been spotted by search/perception.
 */
data class TrapState(
    val trapName: String,
    val detectDc: Int,
    val disarmDc: Int,
    val damage: Int,
    val poisonAmount: Int = 0,
    var isArmed: Boolean = true,
    var isDiscovered: Boolean = false,
)

/**
 * Lockable exit door or chest/container state stored per room.
 *
 * @property roomId Room containing the locked object.
 * @property targetKey Direction (e.g., `"E"`) for exits or lowercase container name (e.g., `"iron chest"`).
 * @property displayName Human-readable label shown to players.
 * @property kind Whether this lock guards an exit or a container.
 * @property difficultyDc Skill check DC to pick the lock.
 * @property isLocked Whether the object is currently locked.
 * @property isJammed Whether a critical failure has jammed the lock.
 * @property trap Optional [TrapState] guarding this lock.
 * @property lootItemIds Item template IDs revealed when a locked container is opened.
 * @property lootCopper Copper coins revealed when a locked container is opened.
 */
data class LockableObject(
    val roomId: String,
    val targetKey: String,
    val displayName: String,
    val kind: LockTargetKind,
    val difficultyDc: Int,
    var isLocked: Boolean = true,
    var isJammed: Boolean = false,
    val trap: TrapState? = null,
    val lootItemIds: List<Int> = emptyList(),
    val lootCopper: Long = 0L,
)

/**
 * Outcome category for [LockpickService.attemptPickLock].
 */
enum class LockpickOutcome {
    UNLOCKED,
    ALREADY_UNLOCKED,
    JAMMED,
    FAILED,
    CRITICAL_FAILURE,
    NOT_FOUND,
}

/**
 * Detailed result returned by [LockpickService.attemptPickLock].
 */
data class LockpickResult(
    val outcome: LockpickOutcome,
    val rollTotal: Int = 0,
    val difficultyDc: Int = 0,
    val trapTriggered: Boolean = false,
    val trapDamage: Int = 0,
    val unlockedItems: List<ItemInstance> = emptyList(),
    val unlockedCopper: Long = 0L,
    val message: String,
)

/**
 * Outcome category for [LockpickService.attemptDisarmTrap].
 */
enum class DisarmOutcome {
    DISARMED,
    ALREADY_DISARMED,
    FAILED,
    CRITICAL_FAILURE,
    NOT_FOUND,
}

/**
 * Detailed result returned by [LockpickService.attemptDisarmTrap].
 */
data class DisarmResult(
    val outcome: DisarmOutcome,
    val rollTotal: Int = 0,
    val disarmDc: Int = 0,
    val trapTriggered: Boolean = false,
    val trapDamage: Int = 0,
    val message: String,
)

/**
 * Domain service managing locked exits/doors, locked chests/containers, lockpicking rolls,
 * lock jamming on critical failure, and trap disarming (F-013).
 */
class LockpickService(
    private val itemCatalog: ItemCatalogRepository,
    private val groundRepository: RoomGroundRepository,
    private val terminal: TerminalEmitter,
) {
    private val locksByRoom = ConcurrentHashMap<String, MutableList<LockableObject>>()

    init {
        seedDefaultLocks()
    }

    companion object {
        private const val ROLL_DIE_SIDES = 100
        private const val CRIT_FAILURE_MARGIN = 25
        private const val JAMMED_DC_PENALTY = 15
        private const val AGI_SKILL_DIVISOR = 3
        private const val INT_SKILL_DIVISOR = 5
        private const val LEVEL_SKILL_WEIGHT = 3
        private const val THIEF_CLASS_BONUS = 25
        private const val RANGER_BARD_CLASS_BONUS = 10

        private const val SEED_CHEST_ROOM_ID = "1/1382"
        private const val SEED_CHEST_DC = 75
        private const val SEED_CHEST_TRAP_DETECT_DC = 65
        private const val SEED_CHEST_TRAP_DISARM_DC = 70
        private const val SEED_CHEST_TRAP_DAMAGE = 8
        private const val SEED_CHEST_TRAP_POISON = 2
        private const val SEED_CHEST_COPPER = 120L
        private const val SEED_CHEST_POTION_ITEM_ID = 21

        private val LOCKPICK_SPECIALIST_CLASSES = setOf("thief", "rogue", "assassin", "ninja")
        private val LOCKPICK_SECONDARY_CLASSES = setOf("ranger", "bard")
    }

    /**
     * Registers a lockable exit or container in [lockable.roomId].
     */
    fun registerLock(lockable: LockableObject) {
        val list = locksByRoom.computeIfAbsent(lockable.roomId) { mutableListOf() }
        synchronized(list) {
            list.removeIf { it.targetKey.equals(lockable.targetKey, ignoreCase = true) && it.kind == lockable.kind }
            list.add(lockable)
        }
    }

    /**
     * Returns all lockable objects registered in [roomId].
     */
    fun getLocksInRoom(roomId: String): List<LockableObject> {
        val list = locksByRoom[roomId] ?: return emptyList()
        synchronized(list) {
            return list.toList()
        }
    }

    /**
     * Returns `true` if the exit [direction] in [roomId] is currently locked.
     */
    fun isExitLocked(roomId: String, direction: String): Boolean {
        val dir = direction.trim().uppercase()
        return getLocksInRoom(roomId).any {
            it.kind == LockTargetKind.EXIT && it.targetKey.equals(dir, ignoreCase = true) && it.isLocked
        }
    }

    /**
     * Computes the player's lockpick / trap-disarm skill rating from agility, intellect,
     * level, and class specialization.
     */
    fun calculateLockpickSkill(player: PlayerCharacter): Int {
        val stats = player.effectiveStats()
        val className = player.charClass.name.lowercase()
        val classBonus = when {
            className in LOCKPICK_SPECIALIST_CLASSES -> THIEF_CLASS_BONUS
            className in LOCKPICK_SECONDARY_CLASSES || player.charClass.hasClassStealth -> RANGER_BARD_CLASS_BONUS
            else -> 0
        }
        return (stats.agility / AGI_SKILL_DIVISOR) +
            (stats.intellect / INT_SKILL_DIVISOR) +
            (player.level * LEVEL_SKILL_WEIGHT) +
            classBonus
    }

    /**
     * Attempts to pick a locked exit or container matching [targetQuery] in [player]'s current room.
     *
     * On success, unlocks the object and spawns any container loot onto the room ground.
     * On critical failure (roll below `DC - 25`), jams the lock and triggers any armed trap.
     *
     * @param player Player attempting to pick the lock.
     * @param targetQuery Direction (e.g., `"e"`, `"east"`) or container name (e.g., `"chest"`).
     * @param rng Random source for deterministic testing.
     * @return [LockpickResult] describing the roll and resulting state changes.
     */
    suspend fun attemptPickLock(
        player: PlayerCharacter,
        targetQuery: String,
        rng: Random = Random,
    ): LockpickResult {
        val lock = findLockInRoom(player.roomId, targetQuery)
        if (lock == null) {
            val msg = "You don't see any lock matching '${targetQuery.ifBlank { "that" }}' here."
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
            return LockpickResult(LockpickOutcome.NOT_FOUND, message = msg)
        }
        if (!lock.isLocked) {
            val msg = "${lock.displayName} is already unlocked."
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
            return LockpickResult(LockpickOutcome.ALREADY_UNLOCKED, difficultyDc = lock.difficultyDc, message = msg)
        }
        if (lock.isJammed) {
            val msg = "The lock on ${lock.displayName} is jammed solid!"
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.COMBAT_HIT, "system")
            return LockpickResult(LockpickOutcome.JAMMED, difficultyDc = lock.difficultyDc, message = msg)
        }

        val skill = calculateLockpickSkill(player)
        val roll = skill + rng.nextInt(1, ROLL_DIE_SIDES + 1)
        val effectiveDc = lock.difficultyDc

        if (roll >= effectiveDc) {
            lock.isLocked = false
            val spawnedItems = mutableListOf<ItemInstance>()
            var spawnedCopper = 0L
            if (lock.kind == LockTargetKind.CONTAINER) {
                for (itemId in lock.lootItemIds) {
                    itemCatalog.createInstance(itemId)?.let { inst ->
                        groundRepository.addItem(player.roomId, inst)
                        spawnedItems.add(inst)
                    }
                }
                if (lock.lootCopper > 0L) {
                    groundRepository.addCopper(player.roomId, lock.lootCopper)
                    spawnedCopper = lock.lootCopper
                }
            }
            val lootNote = if (spawnedItems.isNotEmpty() || spawnedCopper > 0L) {
                val parts = mutableListOf<String>()
                if (spawnedCopper > 0L) parts += CurrencyHelper.breakdown(spawnedCopper).formatText()
                parts += spawnedItems.map { it.template.name }
                " Inside you find ${parts.joinToString(", ")}!"
            } else {
                ""
            }
            val msg = "Click! You skillfully pick the lock on ${lock.displayName}.$lootNote"
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.COMBAT_GOOD, "system")
            return LockpickResult(
                outcome = LockpickOutcome.UNLOCKED,
                rollTotal = roll,
                difficultyDc = effectiveDc,
                unlockedItems = spawnedItems,
                unlockedCopper = spawnedCopper,
                message = msg,
            )
        }

        if (roll < effectiveDc - CRIT_FAILURE_MARGIN) {
            lock.isJammed = true
            val trapDamage = triggerTrapIfArmed(player, lock.trap)
            val trapTriggered = trapDamage > 0
            val trapNote = if (trapTriggered) {
                " You spring a ${lock.trap?.trapName ?: "trap"} for $trapDamage damage!"
            } else {
                ""
            }
            val msg = "Your pick snaps inside ${lock.displayName}, jamming the mechanism!$trapNote"
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.COMBAT_HIT, "system")
            return LockpickResult(
                outcome = LockpickOutcome.CRITICAL_FAILURE,
                rollTotal = roll,
                difficultyDc = effectiveDc,
                trapTriggered = trapTriggered,
                trapDamage = trapDamage,
                message = msg,
            )
        }

        val msg = "You fumble with the lock on ${lock.displayName}, but fail to open it."
        terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
        return LockpickResult(
            outcome = LockpickOutcome.FAILED,
            rollTotal = roll,
            difficultyDc = effectiveDc,
            message = msg,
        )
    }

    /**
     * Attempts to disarm an armed trap on a lockable object matching [targetQuery] in [player]'s room.
     *
     * @param player Player attempting to disarm the trap.
     * @param targetQuery Target name or blank to select the first armed trap in the room.
     * @param rng Random source for deterministic testing.
     * @return [DisarmResult] describing whether the trap was disarmed or sprung.
     */
    suspend fun attemptDisarmTrap(
        player: PlayerCharacter,
        targetQuery: String,
        rng: Random = Random,
    ): DisarmResult {
        val lock = findLockInRoom(player.roomId, targetQuery)
            ?: getLocksInRoom(player.roomId).firstOrNull { it.trap != null }
        val trap = lock?.trap
        if (lock == null || trap == null) {
            val msg = "You don't find any trap to disarm here."
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
            return DisarmResult(DisarmOutcome.NOT_FOUND, message = msg)
        }
        if (!trap.isArmed) {
            val msg = "The ${trap.trapName} on ${lock.displayName} is already disarmed."
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
            return DisarmResult(DisarmOutcome.ALREADY_DISARMED, disarmDc = trap.disarmDc, message = msg)
        }

        val skill = calculateLockpickSkill(player)
        val roll = skill + rng.nextInt(1, ROLL_DIE_SIDES + 1)

        if (roll >= trap.disarmDc) {
            trap.isArmed = false
            trap.isDiscovered = true
            val msg = "You carefully disarm the ${trap.trapName} on ${lock.displayName}."
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.COMBAT_GOOD, "system")
            return DisarmResult(DisarmOutcome.DISARMED, rollTotal = roll, disarmDc = trap.disarmDc, message = msg)
        }

        if (roll < trap.disarmDc - CRIT_FAILURE_MARGIN) {
            val dmg = triggerTrapIfArmed(player, trap)
            val msg = "Your hand slips! The ${trap.trapName} on ${lock.displayName} springs for $dmg damage!"
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.COMBAT_HIT, "combat")
            return DisarmResult(
                outcome = DisarmOutcome.CRITICAL_FAILURE,
                rollTotal = roll,
                disarmDc = trap.disarmDc,
                trapTriggered = true,
                trapDamage = dmg,
                message = msg,
            )
        }

        val msg = "You fail to disarm the ${trap.trapName} on ${lock.displayName}, but avoid setting it off."
        terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
        return DisarmResult(DisarmOutcome.FAILED, rollTotal = roll, disarmDc = trap.disarmDc, message = msg)
    }

    /**
     * Reveals any undiscovered traps in [roomId] whose `detectDc` is at or below [perceptionRoll].
     */
    fun revealTrapsByPerception(roomId: String, perceptionRoll: Int): List<Pair<LockableObject, TrapState>> {
        val found = mutableListOf<Pair<LockableObject, TrapState>>()
        for (lock in getLocksInRoom(roomId)) {
            val trap = lock.trap ?: continue
            if (trap.isArmed && !trap.isDiscovered && perceptionRoll >= trap.detectDc) {
                trap.isDiscovered = true
                found.add(lock to trap)
            }
        }
        return found
    }

    private fun triggerTrapIfArmed(player: PlayerCharacter, trap: TrapState?): Int {
        if (trap == null || !trap.isArmed) return 0
        trap.isArmed = false
        trap.isDiscovered = true
        player.currentHp -= trap.damage
        if (trap.poisonAmount > 0) {
            player.poisonLevel += trap.poisonAmount
            player.poisonSourceName = trap.trapName
        }
        return trap.damage
    }

    private fun findLockInRoom(roomId: String, query: String): LockableObject? {
        val locks = getLocksInRoom(roomId)
        if (locks.isEmpty()) return null
        val q = query.trim().lowercase()
        if (q.isEmpty()) return locks.firstOrNull { it.isLocked } ?: locks.first()
        return locks.firstOrNull { it.targetKey.equals(q, ignoreCase = true) }
            ?: locks.firstOrNull { it.displayName.equals(q, ignoreCase = true) }
            ?: locks.firstOrNull { it.displayName.contains(q, ignoreCase = true) }
    }

    private fun seedDefaultLocks() {
        registerLock(
            LockableObject(
                roomId = SEED_CHEST_ROOM_ID,
                targetKey = "ironbound chest",
                displayName = "an ironbound chest",
                kind = LockTargetKind.CONTAINER,
                difficultyDc = SEED_CHEST_DC,
                isLocked = true,
                trap = TrapState(
                    trapName = "poison needle trap",
                    detectDc = SEED_CHEST_TRAP_DETECT_DC,
                    disarmDc = SEED_CHEST_TRAP_DISARM_DC,
                    damage = SEED_CHEST_TRAP_DAMAGE,
                    poisonAmount = SEED_CHEST_TRAP_POISON,
                ),
                lootItemIds = listOf(SEED_CHEST_POTION_ITEM_ID),
                lootCopper = SEED_CHEST_COPPER,
            ),
        )
    }
}
