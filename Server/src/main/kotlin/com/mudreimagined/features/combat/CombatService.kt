package com.mudreimagined.features.combat

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PendingCombatAction
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.WeaponStyle
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.messages.MessageCatalogRepository
import com.mudreimagined.features.messages.MessageFormatter
import com.mudreimagined.features.monsters.MonsterAiActionResult
import com.mudreimagined.features.monsters.MonsterAiService
import com.mudreimagined.features.monsters.MonsterAttackSlot
import com.mudreimagined.features.monsters.MonsterInstance
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.monsters.MonsterSpecialProc
import com.mudreimagined.features.skills.SkillService
import com.mudreimagined.features.world.navigation.SafeRoomPolicy
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.combatSwingEvent
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus
import com.mudreimagined.shared.config.RealmGameplayConfig
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.min
import kotlin.random.Random

/**
 * Result of executing a ranged weapon attack (same-room or adjacent-room).
 *
 * @property executed Whether the shot was actually fired (false if validation or ammo check failed).
 * @property outcome Combat attack outcome when [executed] is true.
 * @property damage Net damage dealt to the target.
 * @property targetKilled Whether this shot killed the target monster.
 * @property ammoConsumed Whether an arrow, bolt, or thrown weapon charge was consumed.
 * @property roomDistance Number of rooms between shooter and target (0 = same room, 1 = adjacent room).
 * @property failureReason Human-readable failure reason when [executed] is false.
 */
data class RangedAttackResult(
    val executed: Boolean,
    val outcome: AttackOutcomeType? = null,
    val damage: Int = 0,
    val targetKilled: Boolean = false,
    val ammoConsumed: Boolean = false,
    val roomDistance: Int = 0,
    val failureReason: String? = null,
)

/**
 * Result of a player's attempt to flee from combat.
 *
 * @property succeeded Whether the player escaped cleanly without taking a parting swing.
 * @property fleeChancePercent Computed percentage chance of escaping.
 * @property destinationRoomId Target room ID moved into on success (null if no exits or failed).
 * @property partingSwingTaken Whether a pursuing monster landed a free parting swing on failure.
 * @property playerIncapacitated Whether the player was knocked down, knocked unconscious, or killed on failure.
 */
data class FleeAttemptResult(
    val succeeded: Boolean,
    val fleeChancePercent: Int,
    val destinationRoomId: String? = null,
    val partingSwingTaken: Boolean = false,
    val playerIncapacitated: Boolean = false,
)

/**
 * Coordinates melee and ranged combat rounds, interleaved swing scheduling (F-010.4),
 * monster multi-attack slots with special procs, flee roll resolution, kill XP distribution,
 * and player death / corpse handoff (F-024).
 */
class CombatService(
    private val characterService: CharacterService,
    private val monsterService: MonsterService,
    private val terminal: TerminalEmitter,
    private val messageBus: MessageBus,
    private val messageCatalog: MessageCatalogRepository = InMemoryMessageCatalogRepository(),
    private val roundScheduler: InterleavedRoundScheduler = InterleavedRoundScheduler(),
    private val corpseService: CorpseService? = null,
    private val worldRepository: WorldRepository? = null,
    private val realmConfig: RealmGameplayConfig? = null,
    private val monsterAiService: MonsterAiService? = null,
    private val skillService: SkillService? = null,
    private val worldNavigationService: com.mudreimagined.features.world.navigation.WorldNavigationService? = null,
    private val roomFormatter: com.mudreimagined.features.commands.RoomFormatter? = null,
) {
    private val queueStampGen = AtomicLong(1L)

    companion object {
        const val MAX_SWINGS_PER_ROUND = InterleavedRoundScheduler.MAX_SWINGS_PER_ROUND
        private const val PERCENT_SCALE = 100
        private const val GUARD_ALIGNMENT = 4
        private const val OUTLAW_EVIL_THRESHOLD = 40
        private const val DEFAULT_WEAPON_SPEED = 1_200
        private const val PUNCH_WEAPON_SPEED = 1_150
        private const val KICK_WEAPON_SPEED = 1_400
        private const val JUMPKICK_WEAPON_SPEED = 1_900
        private const val UNARMED_MIN_DAMAGE = 1
        private const val UNARMED_MAX_DAMAGE = 4
        private const val SMASH_KNOCKDOWN_RESIST_OFFSET = 30
        private const val SMASH_KNOCKDOWN_TICKS = 15
        private const val MONSTER_BASE_CRIT_CHANCE = 5
        private const val MONSTER_POISON_INCREMENT = 2
        private const val MAX_POISON_LEVEL = 10
        private const val MONSTER_KNOCKDOWN_TICKS = 6
        private const val MONSTER_STUN_TICKS = 4
        private const val LIFE_DRAIN_DIVISOR = 2
        private const val MIN_LIVES_REMAINING = 1
        private const val ADJACENT_ROOM_DISTANCE = 1
        private const val SAME_ROOM_DISTANCE = 0
        private const val MONSTER_DEFAULT_ENCUMBRANCE_PCT = 25
        private const val EQUIPPED_WEAPON_SLOT = "weapon"
    }

    /**
     * Returns `true` if [player] is currently in active combat (either flagged `inCombat`
     * or actively targeted by a living monster in their current room).
     */
    fun isPlayerInActiveCombat(player: PlayerCharacter): Boolean =
        player.inCombat ||
            monsterService.getMonstersInRoom(player.roomId).any { m ->
                m.isAlive && m.lockedTargetSessionId == player.sessionId
            }

    /**
     * Engages a living monster in the player's current room using the requested [action].
     */
    suspend fun engageTarget(
        player: PlayerCharacter,
        targetQuery: String,
        action: PendingCombatAction,
    ) {
        if (player.isUnconscious) {
            terminal.sendLineToSession(player.sessionId, "You are unconscious and cannot fight!", MudColorRole.COMBAT_HIT, "combat")
            return
        }
        if (SafeRoomPolicy.isSafeRoom(worldRepository, player.roomId)) {
            terminal.sendLineToSession(player.sessionId, "Combat is not permitted in this safe room.", MudColorRole.COMBAT_HIT, "combat")
            return
        }

        val abilityCheck = skillService?.validateCombatAbility(player, action)
        if (abilityCheck != null && !abilityCheck.allowed) {
            terminal.sendLineToSession(player.sessionId, abilityCheck.denialReason, MudColorRole.COMBAT_HIT, "combat")
            return
        }

        val target = monsterService.findMonsterInRoom(player.roomId, targetQuery)
        if (target == null) {
            terminal.sendLineToSession(player.sessionId, "You don't see '${targetQuery.ifBlank { "anything to fight" }}' here.", MudColorRole.DEFAULT, "combat")
            return
        }

        val sameTarget = player.inCombat && player.combatTargetInstanceId == target.instanceId
        val interruptedLogout = player.recordCombatActivity()
        player.isResting = false
        player.isMeditating = false
        player.inCombat = true
        player.combatTargetInstanceId = target.instanceId
        player.combatTargetName = target.name
        player.pendingAction = action
        player.autocombatQueueStamp = queueStampGen.getAndIncrement()

        if (interruptedLogout) {
            terminal.sendLineToSession(player.sessionId, "Combat interrupted your exit from the realm!", MudColorRole.COMBAT_HIT, "system")
        }
        if (sameTarget) {
            terminal.sendLineToSession(player.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
        }
        terminal.sendLineToSession(player.sessionId, "*Combat Engaged*", MudColorRole.COMBAT_TOGGLE, "combat")
        characterService.publishState(player)
    }

    /**
     * Breaks active combat and clears resting/meditating/sneaking flags for [player].
     */
    suspend fun breakCombat(player: PlayerCharacter) {
        val wasActive = player.inCombat || player.isResting || player.isMeditating || player.isSneaking || player.isLoggingOut
        val wasInCombat = player.inCombat
        val wasLoggingOut = player.cancelLogout()
        player.inCombat = false
        player.combatTargetInstanceId = null
        player.combatTargetName = ""
        player.pendingAction = PendingCombatAction.NONE
        player.isResting = false
        player.isMeditating = false
        player.isSneaking = false
        if (wasInCombat) {
            player.recordCombatActivity()
            terminal.sendLineToSession(player.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
        } else if (wasLoggingOut) {
            terminal.sendLineToSession(player.sessionId, "You stand up, cancelling your exit from the realm.", MudColorRole.DEFAULT, "system")
        } else if (wasActive) {
            terminal.sendLineToSession(player.sessionId, "You stop what you were doing.", MudColorRole.DEFAULT, "system")
        }
        characterService.publishState(player)
    }

    /**
     * Executes a ranged weapon shot (bow, crossbow, or thrown) at a target in the same room
     * or an adjacent room specified by [direction], consuming ammunition or thrown charges.
     *
     * @param player The player firing the ranged weapon.
     * @param targetQuery Monster name or partial match query.
     * @param direction Optional exit direction for adjacent-room ranged shots (`null` = same room).
     * @param rng Random number generator.
     * @return [RangedAttackResult] detailing execution, ammo consumption, hit outcome, and damage.
     */
    suspend fun executeRangedAttack(
        player: PlayerCharacter,
        targetQuery: String,
        direction: String? = null,
        rng: Random = Random,
    ): RangedAttackResult {
        if (player.isUnconscious || player.isDead) {
            val reason = "You are incapacitated and cannot fire a ranged weapon!"
            terminal.sendLineToSession(player.sessionId, reason, MudColorRole.COMBAT_HIT, "combat")
            return RangedAttackResult(executed = false, failureReason = reason)
        }
        if (SafeRoomPolicy.isSafeRoom(worldRepository, player.roomId)) {
            val reason = "Combat is not permitted in this safe room."
            terminal.sendLineToSession(player.sessionId, reason, MudColorRole.COMBAT_HIT, "combat")
            return RangedAttackResult(executed = false, failureReason = reason)
        }

        val weaponInstance = player.equippedWeapon()
        val weapon = weaponInstance?.template
        if (weaponInstance == null || weapon == null || !weapon.isRanged) {
            val reason = "You must wield a ranged weapon to shoot."
            terminal.sendLineToSession(player.sessionId, reason, MudColorRole.DEFAULT, "combat")
            return RangedAttackResult(executed = false, failureReason = reason)
        }

        val (targetRoomId, roomDistance) = resolveRangedTargetRoom(player, weapon.maxRangeRooms, direction)
            ?: return RangedAttackResult(
                executed = false,
                failureReason = "You cannot shoot in direction '$direction' from here.",
            )
        if (SafeRoomPolicy.isSafeRoom(worldRepository, targetRoomId)) {
            val reason = "You cannot attack into a safe room."
            terminal.sendLineToSession(player.sessionId, reason, MudColorRole.COMBAT_HIT, "combat")
            return RangedAttackResult(executed = false, roomDistance = roomDistance, failureReason = reason)
        }

        val target = monsterService.findMonsterInRoom(targetRoomId, targetQuery)
        if (target == null || !target.isAlive) {
            val reason = "You don't see '${targetQuery.ifBlank { "a valid target" }}' in range."
            terminal.sendLineToSession(player.sessionId, reason, MudColorRole.DEFAULT, "combat")
            return RangedAttackResult(executed = false, roomDistance = roomDistance, failureReason = reason)
        }

        val ammoConsumed = consumeRangedAmmo(player, weaponInstance)
        if (!ammoConsumed) {
            val ammoLabel = weapon.ammoType ?: weapon.name
            val reason = "You are out of $ammoLabel!"
            terminal.sendLineToSession(player.sessionId, reason, MudColorRole.COMBAT_MISS, "combat")
            return RangedAttackResult(executed = false, roomDistance = roomDistance, failureReason = reason)
        }

        player.isResting = false
        player.isMeditating = false
        player.isSneaking = false

        val stats = player.effectiveStats()
        val encum = CharacterFormulas.calculateCurrentEncumbrance(player)
        val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
        val encumPct = CharacterFormulas.calculateEncumbrancePercent(encum, maxEncum)
        val (rawEu, _) = CharacterFormulas.calculateWeaponEnergyUse(
            player = player,
            stats = stats,
            weaponSpeed = weapon.speed,
            strReq = weapon.strReq,
            encumPercent = encumPct,
            isBashing = false,
            hasCastThisRound = player.hasCastThisRound,
        )
        val av = CharacterFormulas.calculateBaseAccuracy(player, stats, encumPct)
        val (minDmg, maxDmg) = CharacterFormulas.applyStrengthDamageBonus(weapon.minDamage, weapon.maxDamage, stats.strength)
        val critChance = CharacterFormulas.calculateCritChance(
            level = player.level,
            stats = stats,
            rawEu = rawEu,
            meetsStrReq = stats.strength >= weapon.strReq,
            encumPercent = encumPct,
        )

        val res = CombatFormulas.resolveRangedAttack(
            attackerAv = av,
            defenderAc = target.armorClass,
            defenderDodge = 0,
            defenderDrTenths = target.damageResistTenths,
            minDamage = minDmg,
            maxDamage = maxDmg,
            critChance = critChance,
            roomDistance = roomDistance,
            attackerKnockedDown = player.smashKnockdownTicks > 0,
            defenderKnockedDown = target.smashKnockdownTicks > 0,
            rng = rng,
        )

        if (roomDistance == SAME_ROOM_DISTANCE &&
            (target.lockedTargetSessionId == null || rng.nextInt(1, PERCENT_SCALE) < target.followPercent)
        ) {
            target.lockedTargetSessionId = player.sessionId
        }

        val verb = weapon.weaponStyle.pickVerb(res.outcome == AttackOutcomeType.CRITICAL, rng)
        val rangeSuffix = if (roomDistance > SAME_ROOM_DISTANCE) " from afar" else ""
        when (res.outcome) {
            AttackOutcomeType.MISS ->
                terminal.sendLineToSession(player.sessionId, "You $verb ${target.name}$rangeSuffix with your ${weapon.name}, but miss!", MudColorRole.COMBAT_MISS, "combat")
            AttackOutcomeType.DODGED ->
                terminal.sendLineToSession(player.sessionId, "${target.name} sidesteps your shot from ${weapon.name}!", MudColorRole.COMBAT_MISS, "combat")
            AttackOutcomeType.GLANCED ->
                terminal.sendLineToSession(player.sessionId, "Your shot from ${weapon.name} glances harmlessly off ${target.name}!", MudColorRole.COMBAT_MISS, "combat")
            AttackOutcomeType.HIT -> {
                target.currentHp -= res.damage
                terminal.sendLineToSession(player.sessionId, "You $verb ${target.name}$rangeSuffix with your ${weapon.name} for ${res.damage} damage!", MudColorRole.COMBAT_HIT, "combat")
            }
            AttackOutcomeType.CRITICAL -> {
                target.currentHp -= res.damage
                terminal.sendLineToSession(player.sessionId, "CRITICAL! You $verb ${target.name}$rangeSuffix with your ${weapon.name} for ${res.damage} damage!", MudColorRole.COMBAT_HIT, "combat")
            }
        }

        val killedNow = !target.isAlive
        publishCombatSwing(
            realmId = player.realmId,
            roomId = targetRoomId,
            attackerType = "player",
            attackerId = player.sessionId,
            attackerName = player.name,
            targetType = "monster",
            targetId = target.instanceId,
            targetName = target.name,
            weaponStyle = weapon.weaponStyle.wireKey,
            swingVerb = verb,
            outcome = res.outcome.name.lowercase(),
            damage = res.damage,
            targetCurrentHp = target.currentHp.coerceAtLeast(0),
            targetMaxHp = target.maxHp,
            targetKilled = killedNow,
            swingIndex = 0,
        )

        if (killedNow) {
            awardMonsterKill(target, player)
        }
        characterService.publishState(player)

        return RangedAttackResult(
            executed = true,
            outcome = res.outcome,
            damage = res.damage,
            targetKilled = killedNow,
            ammoConsumed = true,
            roomDistance = roomDistance,
        )
    }

    /**
     * Attempts to flee from hostile or engaged monsters in [player]'s current room.
     *
     * Uses agility and encumbrance vs. monster pursuit checks ([CombatFormulas.resolveFleeRoll]).
     * On success, breaks combat and moves the player through a valid exit (if available).
     * On failure, the pursuing monster executes a free parting swing against the player.
     *
     * @param player The player attempting to flee.
     * @param direction Optional preferred exit direction.
     * @param rng Random number generator.
     * @return [FleeAttemptResult] describing escape outcome, destination room, and any parting swing.
     */
    suspend fun attemptFlee(
        player: PlayerCharacter,
        direction: String? = null,
        rng: Random = Random,
    ): FleeAttemptResult {
        val monstersInRoom = monsterService.getMonstersInRoom(player.roomId)
            .filter { m ->
                m.isAlive && (
                    m.hostile ||
                        m.lockedTargetSessionId == player.sessionId ||
                        player.combatTargetInstanceId == m.instanceId
                    )
            }

        val stats = player.effectiveStats()
        val encum = CharacterFormulas.calculateCurrentEncumbrance(player)
        val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
        val encumPct = CharacterFormulas.calculateEncumbrancePercent(encum, maxEncum)

        val roll = CombatFormulas.resolveFleeRoll(
            playerAgility = stats.agility,
            playerEncumbrancePercent = encumPct,
            monstersInRoom = monstersInRoom,
            rng = rng,
        )

        if (roll.succeeded) {
            val destination = resolveFleeDestinationRoom(player.roomId, direction, rng)
            for (m in monstersInRoom) {
                if (m.lockedTargetSessionId == player.sessionId) {
                    m.lockedTargetSessionId = null
                }
            }
            player.inCombat = false
            player.combatTargetInstanceId = null
            player.combatTargetName = ""
            player.pendingAction = PendingCombatAction.NONE
            if (destination != null) {
                player.roomId = destination
            }
            terminal.sendLineToSession(player.sessionId, "You break free and flee from combat!", MudColorRole.COMBAT_GOOD, "combat")
            characterService.publishState(player)
            return FleeAttemptResult(
                succeeded = true,
                fleeChancePercent = roll.fleeChancePercent,
                destinationRoomId = destination,
                partingSwingTaken = false,
                playerIncapacitated = false,
            )
        }

        terminal.sendLineToSession(player.sessionId, "You fail to break away from combat!", MudColorRole.COMBAT_HIT, "combat")
        val pursuer = roll.pursuingMonster
        if (pursuer != null && pursuer.isAlive) {
            val primarySlot = pursuer.effectiveAttackSlots().first()
            executeMonsterAttackSlot(pursuer, primarySlot, player, swingIndex = 0, rng = rng)
        }
        val incapacitated = player.isDead || player.isUnconscious || player.smashKnockdownTicks > 0
        return FleeAttemptResult(
            succeeded = false,
            fleeChancePercent = roll.fleeChancePercent,
            destinationRoomId = null,
            partingSwingTaken = pursuer != null,
            playerIncapacitated = incapacitated,
        )
    }

    /**
     * Global coordinated combat beat using [InterleavedRoundScheduler] (F-010.4):
     * 1. Housekeeping (prune dead/missing targets).
     * 2. Per-room interleaved scheduling of all active players and monsters (with multi-attack slots),
     *    guaranteeing full planned swing counts unless killed or incapacitated mid-round.
     * 3. Re-grant once-per-round spell cast tokens.
     */
    suspend fun processCombatBeat(rng: Random = Random): Set<String> {
        val affectedRooms = mutableSetOf<String>()
        val players = characterService.allCharacters()
        if (players.isEmpty()) return affectedRooms

        // 1. Housekeeping
        for (p in players) {
            if (p.inCombat) {
                val targetId = p.combatTargetInstanceId
                val target = targetId?.let { monsterService.findMonsterById(p.roomId, it) }
                if (target == null || !target.isAlive) {
                    p.inCombat = false
                    p.combatTargetInstanceId = null
                    p.combatTargetName = ""
                    p.pendingAction = PendingCombatAction.NONE
                    terminal.sendLineToSession(p.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
                    characterService.publishState(p)
                }
            }
        }

        val roundDurationMs = realmConfig?.combatRoundIntervalMs ?: RealmGameplayConfig.DEFAULT_COMBAT_ROUND_INTERVAL_MS
        val playersByRoom = players.groupBy { it.roomId }

        // 2. Per-room interleaved round execution
        for ((roomId, roomPlayers) in playersByRoom) {
            if (SafeRoomPolicy.isSafeRoom(worldRepository, roomId)) {
                for (p in roomPlayers) {
                    if (p.inCombat) {
                        p.inCombat = false
                        p.combatTargetInstanceId = null
                        p.combatTargetName = ""
                        p.pendingAction = PendingCombatAction.NONE
                        terminal.sendLineToSession(p.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
                        characterService.publishState(p)
                    }
                }
                for (m in monsterService.getMonstersInRoom(roomId)) {
                    m.lockedTargetSessionId = null
                }
                continue
            }
            val playerPlans = LinkedHashMap<String, PlayerRoundPlan>()
            val monsterPlans = LinkedHashMap<String, MonsterRoundPlan>()
            val plannedCombatants = mutableListOf<PlannedCombatantRound>()

            val activePlayers = roomPlayers
                .filter { it.inCombat && !it.isUnconscious && !it.isDead }
                .sortedBy { it.autocombatQueueStamp }

            for (p in activePlayers) {
                val plan = buildPlayerRoundPlan(p) ?: continue
                playerPlans[p.sessionId] = plan
                plannedCombatants.add(
                    PlannedCombatantRound(
                        actorId = p.sessionId,
                        kind = CombatantKind.PLAYER,
                        swingCount = plan.swingCount,
                        agility = plan.agility,
                        encumbrancePercent = plan.encumbrancePercent,
                        priorityBand = if (plan.attackKind == AttackKind.BACKSTAB) {
                            PlannedCombatantRound.OPENER_PRIORITY_BAND
                        } else {
                            PlannedCombatantRound.STANDARD_PRIORITY_BAND
                        },
                    ),
                )
            }

            val monsters = monsterService.getMonstersInRoom(roomId)
            for (m in monsters) {
                if (!m.isAlive) continue
                val target = pickMonsterTarget(m, roomPlayers, rng) ?: continue
                val slots = CombatFormulas.planMonsterAttackSlots(m, MAX_SWINGS_PER_ROUND)
                if (slots.isEmpty()) continue
                monsterPlans[m.instanceId] = MonsterRoundPlan(monster = m, target = target, slots = slots)
                plannedCombatants.add(
                    PlannedCombatantRound(
                        actorId = m.instanceId,
                        kind = CombatantKind.MONSTER,
                        swingCount = slots.size,
                        agility = m.agility,
                        encumbrancePercent = MONSTER_DEFAULT_ENCUMBRANCE_PCT,
                        priorityBand = PlannedCombatantRound.STANDARD_PRIORITY_BAND,
                    ),
                )
            }

            if (plannedCombatants.isEmpty()) continue

            val schedule = roundScheduler.scheduleRound(
                combatants = plannedCombatants,
                roundDurationMs = roundDurationMs,
                rng = rng,
            )

            for (swing in schedule) {
                when (swing.kind) {
                    CombatantKind.PLAYER -> {
                        val plan = playerPlans[swing.actorId] ?: continue
                        if (plan.player.isDead || plan.player.isUnconscious || !plan.target.isAlive) continue
                        val killed = executePlayerSwing(plan, swing.swingIndex, rng)
                        if (killed) affectedRooms.add(roomId)
                    }
                    CombatantKind.MONSTER -> {
                        val plan = monsterPlans[swing.actorId] ?: continue
                        if (!plan.monster.isAlive || plan.monster.smashKnockdownTicks > 0) continue
                        val target = if (!plan.target.isDead && plan.target.roomId == roomId) {
                            plan.target
                        } else {
                            pickMonsterTarget(plan.monster, roomPlayers, rng) ?: continue
                        }
                        val slot = plan.slots[swing.swingIndex.coerceIn(0, plan.slots.lastIndex)]
                        executeMonsterAttackSlot(plan.monster, slot, target, swing.swingIndex, rng)
                        if (target.isDead) affectedRooms.add(roomId)
                    }
                }
            }

            // Finalize sticky-action reset and queue stamp for active players
            for (plan in playerPlans.values) {
                if (plan.player.pendingAction == PendingCombatAction.BACKSTAB) {
                    plan.player.pendingAction = PendingCombatAction.ATTACK
                }
                plan.player.autocombatQueueStamp = queueStampGen.getAndIncrement()
            }
        }

        // 3. Re-grant cast tokens for next round
        for (p in players) {
            p.hasCastThisRound = false
        }

        return affectedRooms
    }

    /**
     * Departing free swing when a player moves out of a room containing a hostile monster.
     * Returns true if the move must be aborted (player knocked down, unconscious, or killed).
     */
    suspend fun tryDepartingFreeSwing(player: PlayerCharacter, rng: Random = Random): Boolean {
        if (player.isSneaking) return false
        val monsters = monsterService.getMonstersInRoom(player.roomId)
        val attacker = monsters.firstOrNull { m ->
            val eligible = m.hostile || m.lockedTargetSessionId == player.sessionId
            eligible && rng.nextInt(PERCENT_SCALE) <= m.followPercent
        } ?: return false

        val primarySlot = attacker.effectiveAttackSlots().first()
        executeMonsterAttackSlot(attacker, primarySlot, player, swingIndex = 0, rng = rng)
        return player.isUnconscious || player.isDead || player.smashKnockdownTicks > 0
    }

    /**
     * Awards kill credit, splits XP among participating room players, and announces monster drops.
     */
    suspend fun awardMonsterKill(monster: MonsterInstance, killer: PlayerCharacter) {
        val (droppedItems, droppedCopper) = monsterService.handleMonsterKilled(monster)

        // Split XP among killer + all room players targeting this monster
        val participants = characterService.charactersInRoom(monster.roomId)
            .filter { it.sessionId == killer.sessionId || (it.inCombat && it.combatTargetInstanceId == monster.instanceId) }
            .distinctBy { it.sessionId }
            .ifEmpty { listOf(killer) }

        val scaledExp = monsterAiService?.calculateScaledXpReward(monster, killer.level) ?: monster.expReward
        val share = ceil(scaledExp.toDouble() / participants.size.coerceAtLeast(1)).toLong()

        for (p in participants) {
            p.experience += share
            if (p.sessionId == killer.sessionId) p.kills += 1
            if (p.combatTargetInstanceId == monster.instanceId) {
                p.inCombat = false
                p.combatTargetInstanceId = null
                p.combatTargetName = ""
                p.pendingAction = PendingCombatAction.NONE
            }
            val deathLine = MessageFormatter.formatMonsterDeath(messageCatalog, monster.templateId, monster.name)
            terminal.sendLineToSession(p.sessionId, deathLine, MudColorRole.COMBAT_GOOD, "combat")
            terminal.sendLineToSession(p.sessionId, "You gain $share experience.", MudColorRole.DEFAULT, "combat")
            val nextExp = CharacterFormulas.getTotalExpForLevel(p.level + 1, p.race, p.charClass)
            if (p.experience >= nextExp) {
                terminal.sendLineToSession(p.sessionId, "You have enough experience to advance! Type 'train' to level up.", MudColorRole.COMBAT_GOOD, "system")
            }
            if (droppedItems.isNotEmpty() || droppedCopper > 0L) {
                val lootParts = mutableListOf<String>()
                if (droppedCopper > 0L) lootParts += CurrencyHelper.breakdown(droppedCopper).formatText()
                lootParts += droppedItems.map { it.template.name }
                terminal.sendLineToSession(p.sessionId, "${monster.name} drops ${lootParts.joinToString(", ")}.", MudColorRole.ROOM_NOTICE, "loot")
            }
            terminal.sendLineToSession(p.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
            characterService.publishState(p)
        }
    }

    /**
     * Handles player death, delegating corpse spawning, loyal-item-exempt gear piling,
     * XP/life rules, and nearest graveyard respawn to [CorpseService] when wired.
     */
    suspend fun handlePlayerDeath(player: PlayerCharacter) {
        if (corpseService != null) {
            val result = corpseService.handlePlayerDeath(player)
            terminal.sendLineToSession(player.sessionId, "You have been killed!", MudColorRole.DEATH, "combat")
            if (result.droppedItems.isNotEmpty() || result.droppedCopper > 0L) {
                terminal.sendLineToSession(
                    player.sessionId,
                    "Your belongings remain on your corpse (${result.corpse.corpseId}) in room ${result.corpse.roomId}.",
                    MudColorRole.ROOM_NOTICE,
                    "combat",
                )
            }
            terminal.sendLineToSession(
                player.sessionId,
                "You awaken at the graveyard with ${result.remainingLives} lives remaining.",
                MudColorRole.COMBAT_GOOD,
                "combat",
            )
            syncPlayerRespawnRoom(player)
            characterService.publishState(player)
            return
        }

        // Fallback when CorpseService is not wired (isolated legacy tests)
        player.inCombat = false
        player.combatTargetInstanceId = null
        player.combatTargetName = ""
        player.pendingAction = PendingCombatAction.NONE
        player.activeSpells.clear()
        player.poisonLevel = 0
        player.lives = (player.lives - 1).coerceAtLeast(MIN_LIVES_REMAINING)
        player.roomId = player.deathRoomId
        player.currentHp = player.maxHp
        player.currentMana = player.maxMana

        terminal.sendLineToSession(player.sessionId, "You have been killed!", MudColorRole.DEATH, "combat")
        terminal.sendLineToSession(player.sessionId, "But, due to a miracle, you have been saved. (${player.lives} lives remaining)", MudColorRole.COMBAT_GOOD, "combat")
        syncPlayerRespawnRoom(player)
        characterService.publishState(player)
    }

    /**
     * Synchronizes navigation state and pushes a fresh `world.snapshot` + room look after death respawn
     * so exits and the 3D/map view match [player]'s new room immediately.
     */
    private suspend fun syncPlayerRespawnRoom(player: PlayerCharacter) {
        val nav = worldNavigationService
        if (nav != null) {
            val snapshot = nav.enterWorld(player.sessionId, player.roomId)
            player.roomId = snapshot.currentRoomId
            messageBus.publish(
                eventEnvelope {
                    type = "world.snapshot"
                    payload = snapshot.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    scope = "session:${player.sessionId}"
                },
            )
        }
        roomFormatter?.emitRoomLook(player, forceVerbose = true)
    }

    private fun buildPlayerRoundPlan(player: PlayerCharacter): PlayerRoundPlan? {
        val targetId = player.combatTargetInstanceId ?: return null
        val target = monsterService.findMonsterById(player.roomId, targetId) ?: return null
        if (!target.isAlive) return null

        // Refill stamina pool at start of combat round (carry-over allowed)
        if (player.currentEnergy < player.maxStamina) {
            player.currentEnergy += player.maxStamina
        }
        player.isSneaking = false

        val stats = player.effectiveStats()
        val encum = CharacterFormulas.calculateCurrentEncumbrance(player)
        val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
        val encumPct = CharacterFormulas.calculateEncumbrancePercent(encum, maxEncum)
        val weapon = player.equippedWeapon()?.template

        val attackKind = when (player.pendingAction) {
            PendingCombatAction.BACKSTAB -> AttackKind.BACKSTAB
            PendingCombatAction.BASH -> AttackKind.BASH
            PendingCombatAction.SMASH -> AttackKind.SMASH
            PendingCombatAction.PUNCH -> AttackKind.PUNCH
            PendingCombatAction.KICK -> AttackKind.KICK
            PendingCombatAction.JUMPKICK -> AttackKind.JUMPKICK
            PendingCombatAction.RANGED_ATTACK -> AttackKind.RANGED
            else -> if (weapon?.isRanged == true) AttackKind.RANGED else AttackKind.NORMAL
        }

        val weaponSpeed = when (attackKind) {
            AttackKind.PUNCH -> PUNCH_WEAPON_SPEED
            AttackKind.KICK -> KICK_WEAPON_SPEED
            AttackKind.JUMPKICK -> JUMPKICK_WEAPON_SPEED
            else -> weapon?.speed ?: DEFAULT_WEAPON_SPEED
        }
        val strReq = weapon?.strReq ?: 0
        val (rawEu, effectiveEu) = CharacterFormulas.calculateWeaponEnergyUse(
            player = player,
            stats = stats,
            weaponSpeed = weaponSpeed,
            strReq = strReq,
            encumPercent = encumPct,
            isBashing = attackKind == AttackKind.BASH,
            hasCastThisRound = player.hasCastThisRound,
        )

        val swings = if (attackKind == AttackKind.SMASH) {
            player.currentEnergy = 0
            1
        } else {
            val count = roundScheduler.calculatePlannedSwings(
                availableEnergy = player.currentEnergy,
                effectiveEnergyPerSwing = effectiveEu,
                maxSwings = MAX_SWINGS_PER_ROUND,
            )
            player.currentEnergy = (player.currentEnergy - count * effectiveEu).coerceAtLeast(0)
            count
        }

        val av = if (attackKind == AttackKind.BACKSTAB) {
            CharacterFormulas.calculateBackstabAccuracy(player, stats)
        } else {
            CharacterFormulas.calculateBaseAccuracy(player, stats, encumPct)
        }

        val (baseMin, baseMax) = when {
            attackKind == AttackKind.BACKSTAB -> CombatFormulas.calculateBackstabBounds(
                weaponMin = weapon?.minDamage ?: UNARMED_MIN_DAMAGE,
                weaponMax = weapon?.maxDamage ?: UNARMED_MAX_DAMAGE,
                level = player.level,
                stealth = CharacterFormulas.calculateStealth(player, stats),
                hasRaceStealthOnly = player.race.hasRaceStealth && !player.charClass.hasClassStealth,
            )
            attackKind in listOf(AttackKind.PUNCH, AttackKind.KICK, AttackKind.JUMPKICK) ->
                CombatFormulas.calculateMysticUnarmedBounds(player.level, attackKind)
            else -> (weapon?.minDamage ?: UNARMED_MIN_DAMAGE) to (weapon?.maxDamage ?: UNARMED_MAX_DAMAGE)
        }
        val (minDmg, maxDmg) = CharacterFormulas.applyStrengthDamageBonus(baseMin, baseMax, stats.strength)
        val critChance = CharacterFormulas.calculateCritChance(
            level = player.level,
            stats = stats,
            rawEu = rawEu,
            meetsStrReq = stats.strength >= strReq,
            encumPercent = encumPct,
        )
        val weaponStyle = when {
            attackKind in listOf(AttackKind.PUNCH, AttackKind.KICK, AttackKind.JUMPKICK) -> WeaponStyle.UNARMED
            else -> weapon?.weaponStyle ?: WeaponStyle.UNARMED
        }

        return PlayerRoundPlan(
            player = player,
            target = target,
            attackKind = attackKind,
            swingCount = swings,
            agility = stats.agility,
            strength = stats.strength,
            encumbrancePercent = encumPct,
            av = av,
            minDamage = minDmg,
            maxDamage = maxDmg,
            critChance = critChance,
            weaponId = weapon?.id,
            weaponName = weapon?.name ?: "bare hands",
            weaponStyle = weaponStyle,
        )
    }

    private suspend fun executePlayerSwing(
        plan: PlayerRoundPlan,
        swingIndex: Int,
        rng: Random,
    ): Boolean {
        val player = plan.player
        val target = plan.target
        if (!target.isAlive) return false
        player.recordCombatActivity()

        // If player is auto-attacking with a ranged weapon, consume ammo per swing
        if (plan.attackKind == AttackKind.RANGED) {
            val equippedWeapon = player.equippedWeapon()
            if (equippedWeapon == null || !consumeRangedAmmo(player, equippedWeapon)) {
                terminal.sendLineToSession(player.sessionId, "You are out of ammunition!", MudColorRole.COMBAT_MISS, "combat")
                return false
            }
        }

        val res = CombatFormulas.resolveAttack(
            attackerAv = plan.av,
            defenderAc = target.armorClass,
            defenderDodge = 0,
            defenderDrTenths = target.damageResistTenths,
            minDamage = plan.minDamage,
            maxDamage = plan.maxDamage,
            critChance = plan.critChance,
            attackKind = plan.attackKind,
            attackerKnockedDown = player.smashKnockdownTicks > 0,
            defenderKnockedDown = target.smashKnockdownTicks > 0,
            rng = rng,
        )

        if (target.lockedTargetSessionId == null || rng.nextInt(1, PERCENT_SCALE) < target.followPercent) {
            target.lockedTargetSessionId = player.sessionId
        }

        val verb = when (plan.attackKind) {
            AttackKind.BACKSTAB -> "backstab"
            AttackKind.BASH -> "bash"
            AttackKind.SMASH -> "smash"
            AttackKind.PUNCH -> "punch"
            AttackKind.KICK -> "kick"
            AttackKind.JUMPKICK -> "jumpkick"
            AttackKind.RANGED -> plan.weaponStyle.pickVerb(res.outcome == AttackOutcomeType.CRITICAL, rng)
            else -> MessageFormatter.resolveWeaponHitVerb(
                catalog = messageCatalog,
                itemId = plan.weaponId,
                itemName = if (plan.weaponId != null) plan.weaponName else null,
                fallbackVerb = plan.weaponStyle.pickVerb(res.outcome == AttackOutcomeType.CRITICAL, rng),
                rng = rng,
            )
        }

        when (res.outcome) {
            AttackOutcomeType.MISS -> {
                val missPhrase = if (plan.attackKind == AttackKind.NORMAL) {
                    MessageFormatter.resolveWeaponMissPhrase(
                        messageCatalog,
                        plan.weaponId,
                        if (plan.weaponId != null) plan.weaponName else null,
                        verb,
                        rng,
                    )
                } else {
                    "try to $verb"
                }
                terminal.sendLineToSession(player.sessionId, "You $missPhrase ${target.name} with your ${plan.weaponName}, but miss!", MudColorRole.COMBAT_MISS, "combat")
            }
            AttackOutcomeType.DODGED ->
                terminal.sendLineToSession(player.sessionId, "${target.name} nimbly dodges your ${plan.weaponName}!", MudColorRole.COMBAT_MISS, "combat")
            AttackOutcomeType.GLANCED ->
                terminal.sendLineToSession(player.sessionId, "Your ${plan.weaponName} glances harmlessly off ${target.name}!", MudColorRole.COMBAT_MISS, "combat")
            AttackOutcomeType.HIT -> {
                target.currentHp -= res.damage
                terminal.sendLineToSession(player.sessionId, "You $verb ${target.name} with your ${plan.weaponName} for ${res.damage} damage!", MudColorRole.COMBAT_HIT, "combat")
                if (plan.attackKind == AttackKind.SMASH && (plan.strength + player.level > target.magicResist + SMASH_KNOCKDOWN_RESIST_OFFSET)) {
                    target.smashKnockdownTicks = SMASH_KNOCKDOWN_TICKS
                    terminal.sendLineToSession(player.sessionId, "Your mighty smash knocks ${target.name} sprawling!", MudColorRole.COMBAT_GOOD, "combat")
                }
            }
            AttackOutcomeType.CRITICAL -> {
                target.currentHp -= res.damage
                terminal.sendLineToSession(player.sessionId, "CRITICAL! You $verb ${target.name} with your ${plan.weaponName} for ${res.damage} damage!", MudColorRole.COMBAT_HIT, "combat")
            }
        }

        val killedNow = !target.isAlive
        publishCombatSwing(
            realmId = player.realmId,
            roomId = player.roomId,
            attackerType = "player",
            attackerId = player.sessionId,
            attackerName = player.name,
            targetType = "monster",
            targetId = target.instanceId,
            targetName = target.name,
            weaponStyle = plan.weaponStyle.wireKey,
            swingVerb = verb,
            outcome = res.outcome.name.lowercase(),
            damage = res.damage,
            targetCurrentHp = target.currentHp.coerceAtLeast(0),
            targetMaxHp = target.maxHp,
            targetKilled = killedNow,
            swingIndex = swingIndex,
        )

        if (killedNow) {
            awardMonsterKill(target, player)
            return true
        }
        return false
    }

    private fun pickMonsterTarget(
        monster: MonsterInstance,
        roomPlayers: List<PlayerCharacter>,
        rng: Random,
    ): PlayerCharacter? {
        val living = roomPlayers.filter { !it.isDead && !it.isSneaking }
        if (living.isEmpty()) return null

        val locked = monster.lockedTargetSessionId?.let { id -> living.firstOrNull { it.sessionId == id } }
        if (locked != null) return locked

        // Auto-aggro check: hostile monsters or guards vs Outlaw+ (evilPoints >= 40)
        val eligible = living.filter { p ->
            when {
                monster.alignment == GUARD_ALIGNMENT -> p.evilPoints >= OUTLAW_EVIL_THRESHOLD
                monster.hostile -> true
                else -> false
            }
        }
        if (eligible.isEmpty()) return null
        val chosen = eligible.random(rng)
        if (rng.nextInt(PERCENT_SCALE) < monster.followPercent) {
            monster.lockedTargetSessionId = chosen.sessionId
        }
        return chosen
    }

    private suspend fun executeMonsterAttackSlot(
        monster: MonsterInstance,
        slot: MonsterAttackSlot,
        target: PlayerCharacter,
        swingIndex: Int,
        rng: Random,
    ) {
        val stats = target.effectiveStats()
        val encum = CharacterFormulas.calculateCurrentEncumbrance(target)
        val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
        val encumPct = CharacterFormulas.calculateEncumbrancePercent(encum, maxEncum)
        val playerAc = CharacterFormulas.calculateArmorClass(target)
        val playerDodge = CharacterFormulas.calculateDodge(target, stats, encumPct)
        val playerDrTenths = CharacterFormulas.calculateDamageResistTenths(target)

        target.isResting = false
        target.isMeditating = false
        if (target.recordCombatActivity()) {
            terminal.sendLineToSession(target.sessionId, "Combat interrupted your exit from the realm!", MudColorRole.COMBAT_HIT, "system")
        }

        val res = CombatFormulas.resolveAttack(
            attackerAv = (monster.accuracy + slot.accuracyMod).coerceAtLeast(0),
            defenderAc = playerAc,
            defenderDodge = playerDodge,
            defenderDrTenths = playerDrTenths,
            minDamage = slot.minDamage,
            maxDamage = slot.maxDamage,
            critChance = MONSTER_BASE_CRIT_CHANCE,
            attackKind = AttackKind.NORMAL,
            attackerKnockedDown = monster.smashKnockdownTicks > 0,
            defenderKnockedDown = target.smashKnockdownTicks > 0,
            rng = rng,
        )

        when (res.outcome) {
            AttackOutcomeType.MISS -> {
                val missLine = MessageFormatter.formatMonsterMiss(messageCatalog, monster.templateId, monster.name, rng)
                terminal.sendLineToSession(target.sessionId, missLine, MudColorRole.COMBAT_MISS, "combat")
            }
            AttackOutcomeType.DODGED -> {
                val dodgeLine = MessageFormatter.formatMonsterDodge(messageCatalog, monster.templateId, monster.name, rng)
                terminal.sendLineToSession(target.sessionId, dodgeLine, MudColorRole.COMBAT_MISS, "combat")
            }
            AttackOutcomeType.GLANCED -> {
                val glancedLine = MessageFormatter.formatMonsterGlanced(messageCatalog, monster.templateId, monster.name, rng)
                terminal.sendLineToSession(target.sessionId, glancedLine, MudColorRole.COMBAT_MISS, "combat")
            }
            AttackOutcomeType.HIT, AttackOutcomeType.CRITICAL -> {
                target.currentHp -= res.damage
                val hitLine = MessageFormatter.formatMonsterHit(
                    catalog = messageCatalog,
                    monsterId = monster.templateId,
                    monsterName = monster.name,
                    damage = res.damage,
                    isCrit = res.outcome == AttackOutcomeType.CRITICAL,
                    rng = rng,
                )
                terminal.sendLineToSession(target.sessionId, hitLine, MudColorRole.COMBAT_HIT, "combat")

                applyMonsterSpecialProc(monster, slot, target, res.damage, rng)

                if (target.isDead) {
                    handlePlayerDeath(target)
                } else if (target.isUnconscious) {
                    target.inCombat = false
                    terminal.sendLineToSession(target.sessionId, "You drop to the ground, mortally wounded!", MudColorRole.UNCONSCIOUS, "combat")
                }
            }
        }
        publishCombatSwing(
            realmId = target.realmId,
            roomId = monster.roomId,
            attackerType = "monster",
            attackerId = monster.instanceId,
            attackerName = monster.name,
            targetType = "player",
            targetId = target.sessionId,
            targetName = target.name,
            weaponStyle = "unarmed",
            swingVerb = slot.verb,
            outcome = res.outcome.name.lowercase(),
            damage = res.damage,
            targetCurrentHp = target.currentHp.coerceAtLeast(0),
            targetMaxHp = target.maxHp,
            targetKilled = target.isDead,
            swingIndex = swingIndex,
        )
        characterService.publishState(target)
    }

    private suspend fun applyMonsterSpecialProc(
        monster: MonsterInstance,
        slot: MonsterAttackSlot,
        target: PlayerCharacter,
        damageDealt: Int,
        rng: Random,
    ) {
        if (slot.specialProc == MonsterSpecialProc.NONE || slot.procChancePercent <= 0) return
        if (rng.nextInt(PERCENT_SCALE) >= slot.procChancePercent) return

        when (slot.specialProc) {
            MonsterSpecialProc.POISON -> {
                target.poisonLevel = (target.poisonLevel + MONSTER_POISON_INCREMENT).coerceAtMost(MAX_POISON_LEVEL)
                target.poisonSourceName = monster.name
                terminal.sendLineToSession(target.sessionId, "${monster.name} injects venom into your veins!", MudColorRole.COMBAT_HIT, "combat")
            }
            MonsterSpecialProc.KNOCKDOWN -> {
                target.smashKnockdownTicks = maxOf(target.smashKnockdownTicks, MONSTER_KNOCKDOWN_TICKS)
                target.knockdownSourceName = monster.name
                terminal.sendLineToSession(target.sessionId, "${monster.name}'s heavy blow knocks you to the ground!", MudColorRole.COMBAT_HIT, "combat")
            }
            MonsterSpecialProc.LIFE_DRAIN -> {
                val drained = (damageDealt / LIFE_DRAIN_DIVISOR).coerceAtLeast(1)
                monster.currentHp = min(monster.maxHp, monster.currentHp + drained)
                terminal.sendLineToSession(target.sessionId, "${monster.name} drains $drained life force from you!", MudColorRole.COMBAT_HIT, "combat")
            }
            MonsterSpecialProc.STUN -> {
                target.smashKnockdownTicks = maxOf(target.smashKnockdownTicks, MONSTER_STUN_TICKS)
                terminal.sendLineToSession(target.sessionId, "${monster.name} staggers you with a stunning blow!", MudColorRole.COMBAT_HIT, "combat")
            }
            MonsterSpecialProc.NONE -> Unit
        }
    }

    private fun resolveRangedTargetRoom(
        player: PlayerCharacter,
        maxRangeRooms: Int,
        direction: String?,
    ): Pair<String, Int>? {
        val dir = direction?.trim()?.lowercase().orEmpty()
        if (dir.isEmpty()) {
            return player.roomId to SAME_ROOM_DISTANCE
        }
        if (maxRangeRooms < ADJACENT_ROOM_DISTANCE) {
            return null
        }
        val currentRoom = worldRepository?.getRoom(player.roomId) ?: return null
        val exit = currentRoom.exits[dir]
            ?: currentRoom.exits.entries.firstOrNull { it.key.equals(dir, ignoreCase = true) }?.value
            ?: return null
        return exit.targetRoomId to ADJACENT_ROOM_DISTANCE
    }

    private fun consumeRangedAmmo(player: PlayerCharacter, weaponInstance: ItemInstance): Boolean {
        val ammoType = weaponInstance.template.ammoType
        if (ammoType != null) {
            val ammoStack = player.inventory.firstOrNull {
                it.template.ammoType.equals(ammoType, ignoreCase = true) && it.remainingUses > 0
            } ?: return false
            ammoStack.remainingUses -= 1
            if (ammoStack.remainingUses <= 0) {
                player.inventory.remove(ammoStack)
            }
            return true
        }

        // Thrown weapons consume their own stack uses when maxUses > 0
        if (weaponInstance.template.maxUses > 0) {
            if (weaponInstance.remainingUses <= 0) return false
            weaponInstance.remainingUses -= 1
            if (weaponInstance.remainingUses <= 0) {
                player.equipped.remove(EQUIPPED_WEAPON_SLOT)
            }
            return true
        }
        return true
    }

    private fun resolveFleeDestinationRoom(
        currentRoomId: String,
        preferredDirection: String?,
        rng: Random,
    ): String? {
        val room = worldRepository?.getRoom(currentRoomId) ?: return null
        if (room.exits.isEmpty()) return null
        val dir = preferredDirection?.trim()?.lowercase().orEmpty()
        if (dir.isNotEmpty()) {
            val matchingExit = room.exits[dir]
                ?: room.exits.entries.firstOrNull { it.key.equals(dir, ignoreCase = true) }?.value
            if (matchingExit != null && !SafeRoomPolicy.isSafeRoom(worldRepository, matchingExit.targetRoomId)) {
                return matchingExit.targetRoomId
            }
        }
        val nonSafeExits = room.exits.values.filter { !SafeRoomPolicy.isSafeRoom(worldRepository, it.targetRoomId) }
        if (nonSafeExits.isEmpty()) return null
        return nonSafeExits.random(rng).targetRoomId
    }

    private suspend fun publishCombatSwing(
        realmId: Int,
        roomId: String,
        attackerType: String,
        attackerId: String,
        attackerName: String,
        targetType: String,
        targetId: String,
        targetName: String,
        weaponStyle: String,
        swingVerb: String,
        outcome: String,
        damage: Int,
        targetCurrentHp: Int,
        targetMaxHp: Int,
        targetKilled: Boolean,
        swingIndex: Int,
    ) {
        val payload = combatSwingEvent {
            this.roomId = roomId
            this.attackerType = attackerType
            this.attackerId = attackerId
            this.attackerName = attackerName
            this.targetType = targetType
            this.targetId = targetId
            this.targetName = targetName
            this.weaponStyle = weaponStyle
            this.swingVerb = swingVerb
            this.outcome = outcome
            this.damage = damage
            this.targetCurrentHp = targetCurrentHp
            this.targetMaxHp = targetMaxHp
            this.targetKilled = targetKilled
            this.swingIndex = swingIndex
        }
        messageBus.publish(
            eventEnvelope {
                type = "combat.swing"
                this.payload = payload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "room:$realmId:$roomId"
            },
        )
    }

    private data class PlayerRoundPlan(
        val player: PlayerCharacter,
        val target: MonsterInstance,
        val attackKind: AttackKind,
        val swingCount: Int,
        val agility: Int,
        val strength: Int,
        val encumbrancePercent: Int,
        val av: Int,
        val minDamage: Int,
        val maxDamage: Int,
        val critChance: Int,
        val weaponId: Int?,
        val weaponName: String,
        val weaponStyle: WeaponStyle,
    )

    private data class MonsterRoundPlan(
        val monster: MonsterInstance,
        val target: PlayerCharacter,
        val slots: List<MonsterAttackSlot>,
    )
}
