package com.mudreimagined.features.skills

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.PendingCombatAction
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.items.WeaponStyle
import com.mudreimagined.features.monsters.MonsterInstance
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.HiddenExitDefinition
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.exitRevealedEvent
import com.mudreimagined.protocol.roomExitProto
import com.mudreimagined.shared.bus.MessageBus
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Result of validating whether a player may use a combat class ability (backstab, bash, smash, martial arts).
 */
data class AbilityCheckResult(
    val allowed: Boolean,
    val denialReason: String = "",
)

/**
 * Result of a stealth (`sneak` / `hide`) attempt against observing monsters in the room.
 */
data class StealthCheckResult(
    val succeeded: Boolean,
    val detectedBy: MonsterInstance? = null,
    val message: String,
)

/**
 * Single monster trail discovered during a multi-hop BFS `track` search.
 *
 * @property monsterName Name of the tracked creature.
 * @property firstDirection Initial exit direction from the player's current room toward the target.
 * @property distanceHops Number of rooms away (`1..MAX_TRACK_HOPS`).
 * @property targetRoomId Room ID where the monster currently resides.
 */
data class TrackedTarget(
    val monsterName: String,
    val firstDirection: String,
    val distanceHops: Int,
    val targetRoomId: String,
)

/**
 * Hidden stash of items or coins discoverable via a `search` perception check.
 */
data class HiddenRoomCache(
    val roomId: String,
    val description: String,
    val detectDc: Int,
    val itemIds: List<Int> = emptyList(),
    val copper: Long = 0L,
    var discovered: Boolean = false,
)

/**
 * Aggregate result of a `search` perception check in a room.
 */
data class SearchResult(
    val perceptionRoll: Int,
    val revealedExits: List<HiddenExitDefinition> = emptyList(),
    val revealedTraps: List<Pair<LockableObject, TrapState>> = emptyList(),
    val revealedCaches: List<HiddenRoomCache> = emptyList(),
    val revealedHiddenItems: List<ItemInstance> = emptyList(),
    val revealedHiddenCopper: Long = 0L,
) {
    val foundAnything: Boolean
        get() = revealedExits.isNotEmpty() || revealedTraps.isNotEmpty() ||
            revealedCaches.isNotEmpty() || revealedHiddenItems.isNotEmpty() ||
            revealedHiddenCopper > 0L
}

/**
 * Domain service implementing F-013 Skills & Class Abilities:
 * - Server-side enforcement of class, level, and weapon restrictions for combat abilities
 * - Bash/smash knockdown & stun tick calculation
 * - Stealth (`sneak`/`hide`) vs observer perception detection rolls
 * - Multi-hop BFS `track` (up to 3–4 hops scaled by tracking skill)
 * - `search` perception checks revealing hidden exits, traps, and hidden room caches
 */
class SkillService(
    private val worldRepository: WorldRepository,
    private val monsterService: MonsterService,
    private val roomSecretsService: RoomSecretsService,
    private val lockpickService: LockpickService,
    private val itemCatalog: ItemCatalogRepository,
    private val groundRepository: RoomGroundRepository,
    private val terminal: TerminalEmitter,
    private val messageBus: MessageBus,
) {
    private val hiddenCachesByRoom = ConcurrentHashMap<String, MutableList<HiddenRoomCache>>()

    companion object {
        private const val PERCENT_SCALE = 100
        private const val ROLL_DIE_SIDES = 100

        // Class ability requirements
        private const val BACKSTAB_MIN_LEVEL = 1
        private const val BASH_MIN_COMBAT_LEVEL = 3
        private const val BASH_MIN_LEVEL = 1
        private const val SMASH_MIN_COMBAT_LEVEL = 4
        private const val SMASH_MIN_LEVEL = 3
        private const val PUNCH_MIN_LEVEL = 1
        private const val KICK_MIN_LEVEL = 2
        private const val JUMPKICK_MIN_LEVEL = 5

        // Bash stun calculation
        private const val BASH_STUN_BASE_CHANCE = 35
        private const val BASH_STR_WEIGHT_DIVISOR = 2
        private const val BASH_STR_BASELINE = 50
        private const val BASH_MIN_CHANCE = 10
        private const val BASH_MAX_CHANCE = 85
        const val BASH_STUN_TICKS = 6

        // Stealth vs perception
        private const val STEALTH_DETECT_BASE = 45
        private const val STEALTH_LEVEL_WEIGHT = 2
        private const val STEALTH_DETECT_MIN = 5
        private const val STEALTH_DETECT_MAX = 95

        // Multi-hop track BFS
        private const val BASE_TRACK_HOPS = 2
        private const val HIGH_PERCEPTION_TRACK_THRESHOLD = 55
        private const val HIGH_PERCEPTION_TRACK_HOPS = 3
        const val MAX_TRACK_HOPS = 4

        // Search perception check
        private const val SEARCH_LEVEL_WEIGHT = 2
        const val HIDDEN_EXIT_SEARCH_DC = 60

        private val BACKSTAB_ALLOWED_CLASSES = setOf("thief", "assassin", "ninja", "rogue", "ranger")
        private val TRACKER_SPECIALIST_CLASSES = setOf("ranger", "druid", "thief", "assassin")
    }

    /**
     * Registers a hidden item/coin cache in [cache.roomId] discoverable via [performSearch].
     */
    fun registerHiddenCache(cache: HiddenRoomCache) {
        val list = hiddenCachesByRoom.computeIfAbsent(cache.roomId) { mutableListOf() }
        synchronized(list) {
            list.add(cache)
        }
    }

    /**
     * Enforces server-side class, level, and weapon restrictions for combat abilities.
     *
     * @param player Player attempting the ability.
     * @param action Requested [PendingCombatAction].
     * @return [AbilityCheckResult] indicating whether the ability is allowed or why it was denied.
     */
    fun validateCombatAbility(player: PlayerCharacter, action: PendingCombatAction): AbilityCheckResult {
        val className = player.charClass.name.lowercase()
        val weapon = player.equippedWeapon()?.template

        return when (action) {
            PendingCombatAction.BACKSTAB -> {
                val classAllowed = player.charClass.hasClassStealth || className in BACKSTAB_ALLOWED_CLASSES
                if (!classAllowed) {
                    return AbilityCheckResult(false, "Your class (${player.charClass.name}) is not trained in backstabbing.")
                }
                if (player.level < BACKSTAB_MIN_LEVEL) {
                    return AbilityCheckResult(false, "You must be at least level $BACKSTAB_MIN_LEVEL to backstab.")
                }
                val validWeapon = weapon != null && (weapon.canBackstab || weapon.weaponStyle == WeaponStyle.DAGGER)
                if (!validWeapon) {
                    return AbilityCheckResult(false, "You must wield a dagger or short blade to backstab!")
                }
                AbilityCheckResult(true)
            }

            PendingCombatAction.BASH -> {
                if (player.charClass.combatLevel < BASH_MIN_COMBAT_LEVEL) {
                    return AbilityCheckResult(false, "Your class (${player.charClass.name}) lacks the martial training to bash.")
                }
                if (player.level < BASH_MIN_LEVEL) {
                    return AbilityCheckResult(false, "You must be at least level $BASH_MIN_LEVEL to bash.")
                }
                AbilityCheckResult(true)
            }

            PendingCombatAction.SMASH -> {
                if (player.charClass.combatLevel < SMASH_MIN_COMBAT_LEVEL) {
                    return AbilityCheckResult(false, "Your class (${player.charClass.name}) cannot perform a mighty smash.")
                }
                if (player.level < SMASH_MIN_LEVEL) {
                    return AbilityCheckResult(false, "You must be at least level $SMASH_MIN_LEVEL to smash.")
                }
                AbilityCheckResult(true)
            }

            PendingCombatAction.PUNCH, PendingCombatAction.KICK, PendingCombatAction.JUMPKICK -> {
                if (!player.charClass.isMartialArtist) {
                    return AbilityCheckResult(false, "Only martial artists (Mystics) can perform unarmed ${action.name.lowercase()} techniques.")
                }
                if (weapon != null) {
                    return AbilityCheckResult(false, "You must be unarmed to use ${action.name.lowercase()} (remove your ${weapon.name} first).")
                }
                val reqLevel = when (action) {
                    PendingCombatAction.PUNCH -> PUNCH_MIN_LEVEL
                    PendingCombatAction.KICK -> KICK_MIN_LEVEL
                    PendingCombatAction.JUMPKICK -> JUMPKICK_MIN_LEVEL
                    else -> PUNCH_MIN_LEVEL
                }
                if (player.level < reqLevel) {
                    return AbilityCheckResult(false, "You must be at least level $reqLevel to use ${action.name.lowercase()}.")
                }
                AbilityCheckResult(true)
            }

            else -> AbilityCheckResult(true)
        }
    }

    /**
     * Rolls whether a successful `bash` hit knocks down / stuns [target] and returns the stun ticks
     * to apply (`0` if the target resists the knockdown).
     */
    fun rollBashStunTicks(player: PlayerCharacter, target: MonsterInstance, rng: Random = Random): Int {
        val stats = player.effectiveStats()
        val strBonus = (stats.strength - BASH_STR_BASELINE) / BASH_STR_WEIGHT_DIVISOR
        val levelBonus = (player.level - target.level) * STEALTH_LEVEL_WEIGHT
        val chance = (BASH_STUN_BASE_CHANCE + strBonus + levelBonus)
            .coerceIn(BASH_MIN_CHANCE, BASH_MAX_CHANCE)
        return if (rng.nextInt(PERCENT_SCALE) < chance) BASH_STUN_TICKS else 0
    }

    /**
     * Evaluates whether an observer with [observerPerception] detects a sneaking [player].
     *
     * @param player Sneaking player.
     * @param observerPerception Effective perception score of the observer.
     * @param rng Random source for deterministic testing.
     * @return `true` if the observer spots the player.
     */
    fun rollStealthDetection(player: PlayerCharacter, observerPerception: Int, rng: Random = Random): Boolean {
        val stealth = CharacterFormulas.calculateStealth(player, player.effectiveStats())
        val detectChance = (STEALTH_DETECT_BASE + observerPerception - stealth)
            .coerceIn(STEALTH_DETECT_MIN, STEALTH_DETECT_MAX)
        return rng.nextInt(PERCENT_SCALE) < detectChance
    }

    /**
     * Executes a `sneak` or `hide` attempt for [player], testing stealth against the perception
     * of living monsters currently in the room.
     *
     * @param player Player attempting to enter or leave stealth.
     * @param isHide `true` for `hide`, `false` for `sneak`.
     * @param rng Random source for deterministic testing.
     * @return [StealthCheckResult] detailing success or the monster that detected the player.
     */
    suspend fun attemptStealth(
        player: PlayerCharacter,
        isHide: Boolean,
        rng: Random = Random,
    ): StealthCheckResult {
        val verb = if (isHide) "hide" else "sneak"
        val stats = player.effectiveStats()
        val stealth = CharacterFormulas.calculateStealth(player, stats)
        if (stealth <= 0) {
            val msg = "You don't possess the stealth training to $verb."
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
            return StealthCheckResult(succeeded = false, message = msg)
        }

        // Toggle off if already sneaking
        if (player.isSneaking) {
            player.isSneaking = false
            val msg = "You step back into plain sight."
            terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
            return StealthCheckResult(succeeded = true, message = msg)
        }

        // Check living observers in the room
        val observers = monsterService.getMonstersInRoom(player.roomId)
            .filter { it.isAlive && (it.hostile || it.alignment == MonsterService.ALIGNMENT_GUARD) }
        for (mob in observers) {
            val mobPerception = mob.perception + mob.level * STEALTH_LEVEL_WEIGHT
            if (rollStealthDetection(player, mobPerception, rng)) {
                val msg = "${mob.name} sees right through your attempt to $verb!"
                terminal.sendLineToSession(player.sessionId, msg, MudColorRole.COMBAT_HIT, "system")
                return StealthCheckResult(succeeded = false, detectedBy = mob, message = msg)
            }
        }

        player.isSneaking = true
        val msg = "You slip quietly into the shadows."
        terminal.sendLineToSession(player.sessionId, msg, MudColorRole.DEFAULT, "system")
        return StealthCheckResult(succeeded = true, message = msg)
    }

    /**
     * Computes the maximum BFS room depth [player] can track based on class and perception.
     */
    fun calculateMaxTrackHops(player: PlayerCharacter): Int {
        val className = player.charClass.name.lowercase()
        if (className in TRACKER_SPECIALIST_CLASSES) return MAX_TRACK_HOPS
        val perception = CharacterFormulas.calculatePerception(player.effectiveStats())
        return if (perception >= HIGH_PERCEPTION_TRACK_THRESHOLD) HIGH_PERCEPTION_TRACK_HOPS else BASE_TRACK_HOPS
    }

    /**
     * Performs a depth-limited multi-hop BFS across connected rooms from [player]'s current room,
     * finding living monsters matching [query] (or all nearby monsters if blank) and reporting
     * first-step direction and hop distance.
     *
     * @param player Player executing `track`.
     * @param query Optional monster name substring filter.
     * @return List of [TrackedTarget] sorted by hop distance.
     */
    suspend fun trackTargets(player: PlayerCharacter, query: String): List<TrackedTarget> {
        val startRoom = worldRepository.getRoom(player.roomId) ?: return emptyList()
        val maxHops = calculateMaxTrackHops(player)

        val visited = mutableSetOf(startRoom.id)
        val queue = ArrayDeque<Triple<String, String, Int>>() // (roomId, firstDir, hops)

        for ((dir, exit) in startRoom.exits) {
            if (visited.add(exit.targetRoomId)) {
                queue.addLast(Triple(exit.targetRoomId, dir, 1))
            }
        }

        val results = mutableListOf<TrackedTarget>()
        while (queue.isNotEmpty()) {
            val (roomId, firstDir, hops) = queue.removeFirst()
            val mobs = monsterService.getMonstersInRoom(roomId)
            val matched = if (query.isBlank()) mobs else mobs.filter { it.name.contains(query, ignoreCase = true) }
            for (mob in matched) {
                results.add(
                    TrackedTarget(
                        monsterName = mob.name,
                        firstDirection = firstDir,
                        distanceHops = hops,
                        targetRoomId = roomId,
                    ),
                )
            }

            if (hops < maxHops) {
                val room = worldRepository.getRoom(roomId) ?: continue
                for ((_, nextExit) in room.exits) {
                    if (visited.add(nextExit.targetRoomId)) {
                        queue.addLast(Triple(nextExit.targetRoomId, firstDir, hops + 1))
                    }
                }
            }
        }

        val sorted = results.sortedBy { it.distanceHops }
        if (sorted.isEmpty()) {
            terminal.sendLineToSession(
                player.sessionId,
                "You scan the ground, but find no fresh tracks within $maxHops rooms.",
                MudColorRole.DEFAULT,
                "room",
            )
        } else {
            terminal.sendLineToSession(player.sessionId, "Fresh tracks lead (range: $maxHops rooms):", MudColorRole.STAT_LABEL, "room")
            for (t in sorted) {
                val roomWord = if (t.distanceHops == 1) "room" else "rooms"
                terminal.sendLineToSession(
                    player.sessionId,
                    "  ${t.monsterName} — ${t.distanceHops} $roomWord to the ${t.firstDirection}",
                    MudColorRole.EXITS,
                    "room",
                )
            }
        }
        return sorted
    }

    /**
     * Performs a perception-based `search` in [player]'s current room, checking for:
     * 1. Hidden exits in [RoomSecretsService]
     * 2. Undiscovered traps in [LockpickService]
     * 3. Hidden room caches (items & coins)
     *
     * @param player Player searching the room.
     * @param rng Random source for deterministic testing.
     * @return [SearchResult] detailing the perception roll and everything discovered.
     */
    suspend fun performSearch(player: PlayerCharacter, rng: Random = Random): SearchResult {
        val stats = player.effectiveStats()
        val perception = CharacterFormulas.calculatePerception(stats)
        val roll = perception + (player.level * SEARCH_LEVEL_WEIGHT) + rng.nextInt(1, ROLL_DIE_SIDES + 1)

        // 1. Hidden exits (if perception meets search DC)
        val revealedExits = if (roll >= HIDDEN_EXIT_SEARCH_DC) {
            roomSecretsService.tryReveal(player.sessionId, player.roomId, "search")
        } else {
            emptyList()
        }
        for (secret in revealedExits) {
            terminal.sendLineToSession(player.sessionId, secret.discoverMessage, MudColorRole.COMBAT_GOOD, "room")
            val payload = exitRevealedEvent {
                roomId = player.roomId
                exit = roomExitProto {
                    direction = secret.direction
                    targetRoomId = secret.targetRoomId
                    targetMapNumber = secret.targetMapNumber
                    isDoor = secret.unlockKind == "door"
                }
                message = secret.discoverMessage
            }
            messageBus.publish(
                eventEnvelope {
                    type = "room.exit_revealed"
                    this.payload = payload.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    scope = "session:${player.sessionId}"
                },
            )
        }

        // 2. Armed traps in the room
        val revealedTraps = lockpickService.revealTrapsByPerception(player.roomId, roll)
        for ((lock, trap) in revealedTraps) {
            terminal.sendLineToSession(
                player.sessionId,
                "Your keen eyes spot a ${trap.trapName} rigged to ${lock.displayName}!",
                MudColorRole.COMBAT_HIT,
                "room",
            )
        }

        // 3. Hidden room caches (items / coins)
        val revealedCaches = mutableListOf<HiddenRoomCache>()
        val caches = hiddenCachesByRoom[player.roomId]
        if (caches != null) {
            synchronized(caches) {
                for (cache in caches) {
                    if (!cache.discovered && roll >= cache.detectDc) {
                        cache.discovered = true
                        revealedCaches.add(cache)
                    }
                }
            }
        }
        for (cache in revealedCaches) {
            val parts = mutableListOf<String>()
            if (cache.copper > 0L) {
                groundRepository.addCopper(player.roomId, cache.copper)
                parts += CurrencyHelper.breakdown(cache.copper).formatText()
            }
            for (itemId in cache.itemIds) {
                itemCatalog.createInstance(itemId)?.let { inst ->
                    groundRepository.addHiddenItem(player.roomId, inst)
                    groundRepository.markHiddenItemRevealed(player.sessionId, inst.instanceId)
                    parts += inst.template.name
                }
            }
            val contentsNote = if (parts.isNotEmpty()) " (${parts.joinToString(", ")})" else ""
            terminal.sendLineToSession(
                player.sessionId,
                "You uncover ${cache.description}$contentsNote!",
                MudColorRole.COMBAT_GOOD,
                "loot",
            )
        }

        // 4. Hidden room items & coins already concealed in the room (progressively revealed on repeated searches)
        val newlyRevealedHidden = groundRepository.revealNextHiddenItems(player.sessionId, player.roomId, maxToReveal = 1)
        for (hiddenItem in newlyRevealedHidden) {
            terminal.sendLineToSession(
                player.sessionId,
                "You spot a hidden ${hiddenItem.template.name} concealed here!",
                MudColorRole.COMBAT_GOOD,
                "loot",
            )
        }
        val revealedHiddenCopper = groundRepository.revealHiddenCopper(player.sessionId, player.roomId)
        if (revealedHiddenCopper > 0L) {
            terminal.sendLineToSession(
                player.sessionId,
                "You spot ${CurrencyHelper.breakdown(revealedHiddenCopper).formatText()} hidden here!",
                MudColorRole.COMBAT_GOOD,
                "loot",
            )
        }

        val result = SearchResult(
            perceptionRoll = roll,
            revealedExits = revealedExits,
            revealedTraps = revealedTraps,
            revealedCaches = revealedCaches,
            revealedHiddenItems = newlyRevealedHidden,
            revealedHiddenCopper = revealedHiddenCopper,
        )
        if (!result.foundAnything) {
            terminal.sendLineToSession(
                player.sessionId,
                "You search the area carefully, but find nothing hidden.",
                MudColorRole.DEFAULT,
                "room",
            )
        }
        return result
    }
}
