package com.mudreimagined.features.world.tick

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.combat.CombatService
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.ItemType
import com.mudreimagined.features.magic.SpellService
import com.mudreimagined.features.monsters.MonsterAiService
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.system.observability.ServerMetricsRegistry
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.roomActorEvent
import com.mudreimagined.shared.bus.MessageBus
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
 * Server-authoritative MajorMUD real-time world timer engine:
 * - Fast Tick (1s): Rest regen (20 ticks), Meditate regen (14 ticks), smash knockdown countdown
 * - Medium Tick (3s): Active spell duration decay & wear-off, monster respawns, out-of-combat stamina refill
 * - Combat Pulse (5s): Global coordinated combat beat
 * - Slow Tick (30s): Natural HP & Mana/Kai regen, poison ticks, unconscious bleed/recovery, torch fuel burn
 */
class WorldTickEngine(
    private val characterService: CharacterService,
    private val monsterService: MonsterService,
    private val combatService: CombatService,
    private val spellService: SpellService,
    private val terminal: TerminalEmitter,
    private val messageBus: MessageBus,
    private val metricsRegistry: ServerMetricsRegistry? = null,
    private val monsterAiService: MonsterAiService? = null,
) {
    private val logger = LoggerFactory.getLogger(WorldTickEngine::class.java)
    private var scope: CoroutineScope? = null
    private var tickJob: Job? = null

    fun start() {
        if (tickJob?.isActive == true) return
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = newScope
        tickJob = newScope.launch {
            var secondsElapsed = 0L
            logger.info("WorldTickEngine started (1s fast / 3s medium / 5s combat / 30s slow).")
            while (isActive) {
                delay(1_000L)
                secondsElapsed += 1L
                try {
                    val tickStartMs = System.currentTimeMillis()
                    runFastTick()
                    if (secondsElapsed % 3L == 0L) runMediumTick()
                    if (secondsElapsed % 5L == 0L) runCombatPulse()
                    if (secondsElapsed % 30L == 0L) runSlowTick()
                    metricsRegistry?.recordTickDurationMs(System.currentTimeMillis() - tickStartMs)
                } catch (ex: Exception) {
                    logger.error("Error in WorldTickEngine tick #$secondsElapsed: {}", ex.message, ex)
                }
            }
        }
    }

    fun stop() {
        tickJob?.cancel()
        scope?.cancel()
        tickJob = null
        scope = null
        logger.info("WorldTickEngine stopped.")
    }

    private suspend fun runFastTick() {
        monsterService.tickKnockdowns()
        for (player in characterService.allCharacters()) {
            if (player.smashKnockdownTicks > 0) {
                player.smashKnockdownTicks -= 1
            }

            // Resting HP regen: every 20 fast ticks -> 3x natural HP regen
            if (player.isResting && !player.inCombat && !player.isUnconscious) {
                player.restFastTickCounter += 1
                if (player.restFastTickCounter > 20) {
                    player.restFastTickCounter = 0
                    val stats = player.effectiveStats()
                    val gain = CharacterFormulas.calculateNaturalHpRegen(player.level, stats.health) * 3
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
                if (player.meditateFastTickCounter > 14) {
                    player.meditateFastTickCounter = 0
                    val stats = player.effectiveStats()
                    val gain = CharacterFormulas.calculateNaturalManaRegen(player.level, stats, player.charClass)
                    if (gain > 0 && player.currentMana < player.maxMana) {
                        player.currentMana = (player.currentMana + gain).coerceAtMost(player.maxMana)
                    }
                    if (player.currentMana >= player.maxMana) {
                        player.isMeditating = false
                        terminal.sendLineToSession(player.sessionId, "You awake from deep meditation.", MudColorRole.SPELL_BENEFICIAL, "system")
                    }
                    characterService.publishState(player)
                }
            } else {
                player.meditateFastTickCounter = 0
            }
        }
    }

    private suspend fun runMediumTick() {
        // Respawn any due monsters
        val spawned = monsterService.processRespawns()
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
                    timestampEpochMs = System.currentTimeMillis()
                    scope = "room:${m.roomId}"
                },
            )
            terminal.sendToRoom(
                m.roomId,
                listOf("${m.name} appears in the area." to if (m.hostile) MudColorRole.MONSTER_HOSTILE else MudColorRole.MONSTER_PEACEFUL),
                category = "room",
            )
        }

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

    private suspend fun runSlowTick() {
        monsterService.processSlowTickRegenAndPoison()

        for (player in characterService.allCharacters()) {
            var changed = false
            val stats = player.effectiveStats()

            // Unconscious bleed (-1) or aided recovery (+1)
            if (player.isUnconscious) {
                if (player.isAided) {
                    player.currentHp += 1
                    if (player.currentHp >= 1) {
                        player.isAided = false
                        terminal.sendLineToSession(player.sessionId, "You regain consciousness!", MudColorRole.COMBAT_GOOD, "combat")
                    }
                } else {
                    player.currentHp -= 1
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
                    terminal.sendLineToSession(player.sessionId, "Poison courses through your veins for ${player.poisonLevel} damage!", MudColorRole.COMBAT_HIT, "combat")
                    if (player.isDead) {
                        combatService.handlePlayerDeath(player)
                        continue
                    }
                    changed = true
                }
            }

            // Light source fuel burn (1 unit per 30s slow tick)
            val offHand = player.equipped["worn-12"]
            if (offHand != null && offHand.template.itemType == ItemType.LIGHT && offHand.isLit) {
                offHand.remainingUses -= 10
                if (offHand.remainingUses <= 0) {
                    offHand.isLit = false
                    player.equipped.remove("worn-12")
                    terminal.sendLineToSession(player.sessionId, "Your ${offHand.template.name} flickers and burns out!", MudColorRole.DEFAULT, "system")
                    changed = true
                }
            }

            if (changed) {
                characterService.publishState(player)
            }
        }
    }
}
