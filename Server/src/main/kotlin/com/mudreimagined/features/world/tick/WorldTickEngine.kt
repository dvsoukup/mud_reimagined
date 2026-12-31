package com.mudreimagined.features.world.tick

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.RealmLogoutService
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.combat.CorpseService
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.ItemType
import com.mudreimagined.features.magic.SpellService
import com.mudreimagined.features.monsters.MonsterAiService
import com.mudreimagined.features.monsters.MonsterInstance
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.system.observability.ServerMetricsRegistry
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.roomActorEvent
import com.mudreimagined.shared.bus.MessageBus
import com.mudreimagined.shared.config.RealmGameplayConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/**
 * Environmental room effects evaluated periodically by [WorldTickEngine].
 */
enum class RoomEnvironmentEffect {
    /** No special environmental effect. */
    NONE,

    /** Sanctuary / temple room that gently restores HP to non-combatants. */
    HEALING_SANCTUARY,

    /** Toxic or burning hazard room that inflicts periodic environmental damage. */
    TOXIC_BURNING,

    /** Arcane / ley-line room that accelerates mana regeneration. */
    MANA_REGEN,
}

/**
 * Resolves the [RoomEnvironmentEffect] for a given [RoomData].
 */
fun interface RoomEnvironmentResolver {
    /**
     * Returns the environmental effect active in [room].
     *
     * @param room Room metadata.
     * @return Active [RoomEnvironmentEffect].
     */
    fun resolve(room: RoomData): RoomEnvironmentEffect
}

/**
 * Default [RoomEnvironmentResolver] inferring environmental effects from room biome/name keywords
 * with optional explicit room ID overrides.
 *
 * @property overrides Explicit room ID to [RoomEnvironmentEffect] overrides.
 */
class DefaultRoomEnvironmentResolver(
    private val overrides: Map<String, RoomEnvironmentEffect> = emptyMap(),
) : RoomEnvironmentResolver {
    override fun resolve(room: RoomData): RoomEnvironmentEffect {
        overrides[room.id]?.let { return it }
        val combined = "${room.biome} ${room.name}".lowercase()
        return when {
            SANCTUARY_KEYWORDS.any { combined.contains(it) } -> RoomEnvironmentEffect.HEALING_SANCTUARY
            HAZARD_KEYWORDS.any { combined.contains(it) } -> RoomEnvironmentEffect.TOXIC_BURNING
            MANA_KEYWORDS.any { combined.contains(it) } -> RoomEnvironmentEffect.MANA_REGEN
            else -> RoomEnvironmentEffect.NONE
        }
    }

    companion object {
        private val SANCTUARY_KEYWORDS = listOf("sanctuary", "shrine", "temple", "chapel", "altar")
        private val HAZARD_KEYWORDS = listOf("volcano", "lava", "magma", "toxic", "acid", "blight", "inferno")
        private val MANA_KEYWORDS = listOf("ley", "arcane", "mana spring", "mage tower", "nexus")
    }
}

/**
 * Server-authoritative MajorMUD real-time world timer engine (F-006):
 * - Fast Tick (1s): Rest regen (20 ticks), Meditate regen (14 ticks), smash knockdown countdown
 * - Medium Tick (3s): Active spell duration decay & wear-off, monster respawns, out-of-combat stamina refill
 * - Combat Pulse (configurable, default 4s via [RealmGameplayConfig.combatRoundIntervalMs]): Global coordinated combat beat
 * - Mob Patrol Tick (6s): Hook for mob AI patrol / wandering movement
 * - Room Environment Tick (10s): Sanctuary healing, toxic/burning hazard damage, mana-regen rooms
 * - Slow Tick & Room Reset (30s): Natural HP & Mana/Kai regen, poison ticks, unconscious bleed/recovery,
 *   torch fuel burn, and periodic [RoomResetService] maintenance
 *
 * @property characterService Live player character registry.
 * @property monsterService Live monster service.
 * @property combatService Combat round and death processor.
 * @property spellService Active spell effect processor.
 * @property terminal Player terminal message emitter.
 * @property messageBus Pub/sub event bus for room notifications.
 * @property metricsRegistry Optional observability metrics registry.
 * @property gameplayConfig Realm gameplay timing configuration (reads [RealmGameplayConfig.combatRoundIntervalMs]).
 * @property worldRepository Optional world repository for resolving room environmental effects.
 * @property roomResetService Optional room reset processor invoked on room reset intervals.
 * @property environmentResolver Resolver mapping rooms to [RoomEnvironmentEffect]s.
 * @property onMobPatrolTick Optional callback hook invoked on every mob AI patrol tick.
 * @property onRoomResetTick Optional callback hook invoked on every room reset tick.
 * @property onRoomEnvironmentTick Optional callback hook invoked on every room environmental tick.
 */
class WorldTickEngine(
    private val characterService: CharacterService,
    private val monsterService: MonsterService,
    private val combatService: CombatService,
    private val spellService: SpellService,
    private val terminal: TerminalEmitter,
    private val messageBus: MessageBus,
    private val metricsRegistry: ServerMetricsRegistry? = null,
    private val gameplayConfig: RealmGameplayConfig = RealmGameplayConfig(),
    private val worldRepository: WorldRepository? = null,
    private val roomResetService: RoomResetService? = null,
    private val environmentResolver: RoomEnvironmentResolver = DefaultRoomEnvironmentResolver(),
    private val onMobPatrolTick: (suspend (nowMs: Long) -> Unit)? = null,
    private val onRoomResetTick: (suspend (nowMs: Long) -> Unit)? = null,
    private val onRoomEnvironmentTick: (suspend (nowMs: Long) -> Unit)? = null,
    private val corpseService: CorpseService? = null,
    private val monsterAiService: MonsterAiService? = null,
    private val onCommandQueueTick: (suspend () -> Unit)? = null,
    private val realmLogoutService: RealmLogoutService? = null,
) {
    private val logger = LoggerFactory.getLogger(WorldTickEngine::class.java)
    private var scope: CoroutineScope? = null
    private var tickJob: Job? = null
    private var queueDrainJob: Job? = null

    private var mediumAccumulatorMs = ZERO_MS
    private var combatAccumulatorMs = ZERO_MS
    private var mobPatrolAccumulatorMs = ZERO_MS
    private var roomEnvAccumulatorMs = ZERO_MS
    private var slowAccumulatorMs = ZERO_MS
    private var roomResetAccumulatorMs = ZERO_MS

    /**
     * Configured combat round interval in milliseconds (defaults to 4000ms).
     */
    val combatRoundIntervalMs: Long
        get() = gameplayConfig.combatRoundIntervalMs.coerceAtLeast(FAST_TICK_INTERVAL_MS)

    /**
     * Starts the background tick loop if not already running. Idempotent.
     */
    fun start() {
        if (tickJob?.isActive == true) return
        resetAccumulators()
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = newScope
        tickJob = newScope.launch {
            var tickCount = 0L
            logger.info(
                "WorldTickEngine started (fast={}ms / medium={}ms / combat={}ms / patrol={}ms / env={}ms / slow={}ms).",
                FAST_TICK_INTERVAL_MS,
                MEDIUM_TICK_INTERVAL_MS,
                combatRoundIntervalMs,
                MOB_PATROL_TICK_INTERVAL_MS,
                ROOM_ENVIRONMENT_TICK_INTERVAL_MS,
                SLOW_TICK_INTERVAL_MS,
            )
            while (isActive) {
                delay(FAST_TICK_INTERVAL_MS)
                tickCount += 1L
                try {
                    val tickStartMs = System.currentTimeMillis()
                    advanceTick(elapsedMs = FAST_TICK_INTERVAL_MS, nowMs = tickStartMs)
                    metricsRegistry?.recordTickDurationMs(System.currentTimeMillis() - tickStartMs)
                } catch (ex: Exception) {
                    logger.error("Error in WorldTickEngine tick #$tickCount: {}", ex.message, ex)
                }
            }
        }
        queueDrainJob = newScope.launch {
            while (isActive) {
                delay(QUEUE_DRAIN_INTERVAL_MS)
                try {
                    onCommandQueueTick?.invoke()
                } catch (ex: Exception) {
                    logger.error("Error in command queue drain tick: {}", ex.message, ex)
                }
            }
        }
    }

    /**
     * Stops the background tick loop and cancels its coroutine scope. Idempotent.
     */
    fun stop() {
        queueDrainJob?.cancel()
        tickJob?.cancel()
        scope?.cancel()
        queueDrainJob = null
        tickJob = null
        scope = null
        logger.info("WorldTickEngine stopped.")
    }

    /**
     * Advances all world timers by [elapsedMs] milliseconds at wall-clock timestamp [nowMs].
     * Exposed internally for deterministic unit testing of timer cadences without real-time delays.
     *
     * @param elapsedMs Milliseconds elapsed since the previous tick (defaults to [FAST_TICK_INTERVAL_MS]).
     * @param nowMs Current epoch timestamp in milliseconds.
     */
    internal suspend fun advanceTick(
        elapsedMs: Long = FAST_TICK_INTERVAL_MS,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        runFastTick(nowMs)

        mediumAccumulatorMs += elapsedMs
        while (mediumAccumulatorMs >= MEDIUM_TICK_INTERVAL_MS) {
            mediumAccumulatorMs -= MEDIUM_TICK_INTERVAL_MS
            runMediumTick(nowMs)
        }

        val combatCadenceMs = combatRoundIntervalMs
        combatAccumulatorMs += elapsedMs
        while (combatAccumulatorMs >= combatCadenceMs) {
            combatAccumulatorMs -= combatCadenceMs
            runCombatPulse()
        }

        mobPatrolAccumulatorMs += elapsedMs
        while (mobPatrolAccumulatorMs >= MOB_PATROL_TICK_INTERVAL_MS) {
            mobPatrolAccumulatorMs -= MOB_PATROL_TICK_INTERVAL_MS
            runMobPatrolTick(nowMs)
        }

        roomEnvAccumulatorMs += elapsedMs
        while (roomEnvAccumulatorMs >= ROOM_ENVIRONMENT_TICK_INTERVAL_MS) {
            roomEnvAccumulatorMs -= ROOM_ENVIRONMENT_TICK_INTERVAL_MS
            runRoomEnvironmentTick(nowMs)
        }

        slowAccumulatorMs += elapsedMs
        while (slowAccumulatorMs >= SLOW_TICK_INTERVAL_MS) {
            slowAccumulatorMs -= SLOW_TICK_INTERVAL_MS
            runSlowTick()
        }

        roomResetAccumulatorMs += elapsedMs
        while (roomResetAccumulatorMs >= ROOM_RESET_TICK_INTERVAL_MS) {
            roomResetAccumulatorMs -= ROOM_RESET_TICK_INTERVAL_MS
            runRoomResetTick(nowMs)
        }
    }

    private fun resetAccumulators() {
        mediumAccumulatorMs = ZERO_MS
        combatAccumulatorMs = ZERO_MS
        mobPatrolAccumulatorMs = ZERO_MS
        roomEnvAccumulatorMs = ZERO_MS
        slowAccumulatorMs = ZERO_MS
        roomResetAccumulatorMs = ZERO_MS
    }

    private suspend fun runFastTick(nowMs: Long = System.currentTimeMillis()) {
        onCommandQueueTick?.invoke()
        realmLogoutService?.tickLogouts(nowMs)
        monsterService.tickKnockdowns()
        for (player in characterService.allCharacters()) {
            if (player.smashKnockdownTicks > 0) {
                player.smashKnockdownTicks -= 1
            }

            // Resting HP regen: every 20 fast ticks -> 3x natural HP regen
            if (player.isResting && !player.inCombat && !player.isUnconscious) {
                player.restFastTickCounter += 1
                if (player.restFastTickCounter > REST_TICKS_PER_REGEN) {
                    player.restFastTickCounter = 0
                    val stats = player.effectiveStats()
                    val gain = CharacterFormulas.calculateNaturalHpRegen(player.level, stats.health) * REST_REGEN_MULTIPLIER
                    if (player.currentHp < player.maxHp) {
                        player.currentHp = (player.currentHp + gain).coerceAtMost(player.maxHp)
                        characterService.publishState(player)
                    }
                }
            } else {
                player.restFastTickCounter = 0
            }

            // Meditating Mana regen: every 14 fast ticks -> base mana regen, auto-wake at full
            if (player.isMeditating && !player.inCombat && !player.isUnconscious) {
                player.meditateFastTickCounter += 1
                if (player.meditateFastTickCounter > MEDITATE_TICKS_PER_REGEN) {
                    player.meditateFastTickCounter = 0
                    val stats = player.effectiveStats()
                    val gain = CharacterFormulas.calculateNaturalManaRegen(player.level, stats, player.charClass)
                    if (gain > 0 && player.currentMana < player.maxMana) {
                        player.currentMana = (player.currentMana + gain).coerceAtMost(player.maxMana)
                    }
                    if (player.currentMana >= player.maxMana) {
                        player.isMeditating = false
                        terminal.sendLineToSession(
                            player.sessionId,
                            "You awake from deep meditation.",
                            MudColorRole.SPELL_BENEFICIAL,
                            "system",
                        )
                    }
                    characterService.publishState(player)
                }
            } else {
                player.meditateFastTickCounter = 0
            }
        }
    }

    private suspend fun runMediumTick(nowMs: Long) {
        val spawned = monsterService.processRespawns(nowMs)
        publishSpawnedMonsters(spawned, nowMs)

        // Advance player corpse decomposition stages & despawn expired corpses
        corpseService?.processDecompositionTick()

        // Patrol & wander movement for idle non-stationary monsters
        monsterAiService?.processPatrolAndWanderTick()

        // Spell duration ticks & out-of-combat stamina refill
        for (player in characterService.allCharacters()) {
            if (!player.inCombat && player.currentEnergy < player.maxStamina) {
                player.currentEnergy = player.maxStamina
            }
            val spellChanged = spellService.tickActiveSpells(player)
            if (spellChanged) {
                characterService.publishState(player)
            }
        }
    }

    private suspend fun runCombatPulse() {
        combatService.processCombatBeat()
    }

    private suspend fun runMobPatrolTick(nowMs: Long) {
        onMobPatrolTick?.invoke(nowMs)
    }

    private suspend fun runRoomResetTick(nowMs: Long) {
        val report = roomResetService?.processRoomReset(nowMs)
        if (report != null && report.respawnedMonsters.isNotEmpty()) {
            publishSpawnedMonsters(report.respawnedMonsters, nowMs)
        }
        onRoomResetTick?.invoke(nowMs)
    }

    private suspend fun runRoomEnvironmentTick(nowMs: Long) {
        val repo = worldRepository
        if (repo != null) {
            for (player in characterService.allCharacters()) {
                if (player.isUnconscious || player.isDead) continue
                val room = repo.getRoom(player.roomId) ?: continue
                when (environmentResolver.resolve(room)) {
                    RoomEnvironmentEffect.NONE -> Unit
                    RoomEnvironmentEffect.HEALING_SANCTUARY -> {
                        if (!player.inCombat && player.currentHp < player.maxHp) {
                            player.currentHp = (player.currentHp + SANCTUARY_HP_REGEN).coerceAtMost(player.maxHp)
                            terminal.sendLineToSession(
                                player.sessionId,
                                "A soothing warmth from the sanctuary mends your wounds.",
                                MudColorRole.SPELL_BENEFICIAL,
                                "room",
                            )
                            characterService.publishState(player)
                        }
                    }
                    RoomEnvironmentEffect.TOXIC_BURNING -> {
                        player.currentHp -= HAZARD_ROOM_DAMAGE
                        terminal.sendLineToSession(
                            player.sessionId,
                            "The hazardous atmosphere sears you for $HAZARD_ROOM_DAMAGE damage!",
                            MudColorRole.COMBAT_HIT,
                            "room",
                        )
                        if (player.isDead) {
                            combatService.handlePlayerDeath(player)
                        } else {
                            characterService.publishState(player)
                        }
                    }
                    RoomEnvironmentEffect.MANA_REGEN -> {
                        if (player.maxMana > 0 && player.currentMana < player.maxMana) {
                            player.currentMana = (player.currentMana + MANA_ROOM_REGEN).coerceAtMost(player.maxMana)
                            terminal.sendLineToSession(
                                player.sessionId,
                                "Arcane currents replenish your magical reserves.",
                                MudColorRole.SPELL_BENEFICIAL,
                                "room",
                            )
                            characterService.publishState(player)
                        }
                    }
                }
            }
        }
        onRoomEnvironmentTick?.invoke(nowMs)
    }

    private suspend fun runSlowTick() {
        monsterService.processSlowTickRegenAndPoison()

        for (player in characterService.allCharacters()) {
            var changed = false
            val stats = player.effectiveStats()

            // Unconscious bleed (-1) or aided recovery (+1)
            if (player.isUnconscious) {
                if (player.isAided) {
                    player.currentHp += UNCONSCIOUS_HP_DELTA
                    if (player.currentHp >= CONSCIOUS_HP_THRESHOLD) {
                        player.isAided = false
                        terminal.sendLineToSession(player.sessionId, "You regain consciousness!", MudColorRole.COMBAT_GOOD, "combat")
                    }
                } else {
                    player.currentHp -= UNCONSCIOUS_HP_DELTA
                    if (player.isDead) {
                        combatService.handlePlayerDeath(player)
                        continue
                    } else {
                        terminal.sendLineToSession(player.sessionId, "You are bleeding to death...", MudColorRole.COMBAT_HIT, "combat")
                    }
                }
                changed = true
            } else {
                // Natural HP regen (runs even in combat per MajorMUD)
                if (player.currentHp < player.maxHp) {
                    val hpRegen = CharacterFormulas.calculateNaturalHpRegen(player.level, stats.health)
                    player.currentHp = (player.currentHp + hpRegen).coerceAtMost(player.maxHp)
                    changed = true
                }
                // Natural Mana/Kai regen
                if (player.maxMana > 0 && player.currentMana < player.maxMana) {
                    val manaRegen = CharacterFormulas.calculateNaturalManaRegen(player.level, stats, player.charClass)
                    player.currentMana = (player.currentMana + manaRegen).coerceAtMost(player.maxMana)
                    changed = true
                }
                // Poison tick
                if (player.poisonLevel > 0) {
                    player.currentHp -= player.poisonLevel
                    terminal.sendLineToSession(
                        player.sessionId,
                        "Poison courses through your veins for ${player.poisonLevel} damage!",
                        MudColorRole.COMBAT_HIT,
                        "combat",
                    )
                    if (player.isDead) {
                        combatService.handlePlayerDeath(player)
                        continue
                    }
                    changed = true
                }
            }

            // Light source fuel burn (per 30s slow tick)
            val offHand = player.equipped[OFF_HAND_SLOT_ID]
            if (offHand != null && offHand.template.itemType == ItemType.LIGHT && offHand.isLit) {
                offHand.remainingUses -= TORCH_FUEL_BURN_PER_SLOW_TICK
                if (offHand.remainingUses <= 0) {
                    offHand.isLit = false
                    player.equipped.remove(OFF_HAND_SLOT_ID)
                    terminal.sendLineToSession(
                        player.sessionId,
                        "Your ${offHand.template.name} flickers and burns out!",
                        MudColorRole.DEFAULT,
                        "system",
                    )
                    changed = true
                }
            }

            if (changed) {
                characterService.publishState(player)
            }
        }
    }

    private suspend fun publishSpawnedMonsters(spawned: List<MonsterInstance>, nowMs: Long) {
        for (m in spawned) {
            val actorPayload = roomActorEvent {
                roomId = m.roomId
                action = "appeared"
                actorType = "monster"
                instanceId = m.instanceId
                name = m.name
                hostile = m.hostile
                artKey = m.artKey
                currentHp = m.currentHp
                maxHp = m.maxHp
                alignment = m.alignment
                level = m.level
                mobType = m.mobType.wireKey
            }
            messageBus.publish(
                eventEnvelope {
                    type = "room.actor"
                    payload = actorPayload.toByteString()
                    timestampEpochMs = nowMs
                    scope = "room:${m.roomId}"
                },
            )
            terminal.sendToRoom(
                m.roomId,
                listOf("${m.name} appears in the area." to if (m.hostile) MudColorRole.MONSTER_HOSTILE else MudColorRole.MONSTER_PEACEFUL),
                category = "room",
            )
        }
    }

    companion object {
        const val ZERO_MS = 0L
        const val QUEUE_DRAIN_INTERVAL_MS = 200L
        const val FAST_TICK_INTERVAL_MS = 1_000L
        const val MEDIUM_TICK_INTERVAL_MS = 3_000L
        const val MOB_PATROL_TICK_INTERVAL_MS = 6_000L
        const val ROOM_ENVIRONMENT_TICK_INTERVAL_MS = 10_000L
        const val SLOW_TICK_INTERVAL_MS = 30_000L
        const val ROOM_RESET_TICK_INTERVAL_MS = 30_000L

        const val REST_TICKS_PER_REGEN = 20
        const val REST_REGEN_MULTIPLIER = 3
        const val MEDITATE_TICKS_PER_REGEN = 14
        const val UNCONSCIOUS_HP_DELTA = 1
        const val CONSCIOUS_HP_THRESHOLD = 1
        const val TORCH_FUEL_BURN_PER_SLOW_TICK = 10
        const val OFF_HAND_SLOT_ID = "worn-12"

        const val SANCTUARY_HP_REGEN = 3
        const val HAZARD_ROOM_DAMAGE = 3
        const val MANA_ROOM_REGEN = 3
    }
}
