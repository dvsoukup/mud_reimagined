package com.mudreimagined.features.monsters

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.magic.ActiveSpellEffect
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.features.magic.SpellDefinition
import com.mudreimagined.features.magic.SpellEffectKind
import com.mudreimagined.features.magic.SpellTargetType
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.messages.MessageCatalogRepository
import com.mudreimagined.features.messages.MessageFormatter
import com.mudreimagined.features.reputation.ReputationService
import com.mudreimagined.features.world.navigation.SafeRoomPolicy
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.combatSwingEvent
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.roomActorEvent
import com.mudreimagined.shared.bus.MessageBus
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Outcome of a monster's combat AI turn evaluation.
 */
sealed class MonsterAiActionResult {
    /** Monster chose to flee from combat into [destinationRoomId]. */
    data class Fled(val destinationRoomId: String, val direction: String) : MonsterAiActionResult()

    /** Monster cast [spell] during its combat turn, dealing [damage] (or healing [healed]). */
    data class CastSpell(
        val spell: SpellDefinition,
        val damage: Int = 0,
        val healed: Int = 0,
    ) : MonsterAiActionResult()

    /** Monster falls through to its standard melee swing. */
    data object Melee : MonsterAiActionResult()
}

/**
 * Record of a single monster patrol or wander relocation.
 */
data class MonsterMoveRecord(
    val monster: MonsterInstance,
    val fromRoomId: String,
    val toRoomId: String,
    val direction: String,
)

/**
 * Domain service implementing F-011 Monster AI & Behavior:
 * - Immediate room-entry aggro respecting stealth detection and [ReputationService] hostility rules
 * - Zone-bounded patrolling/wandering and room-to-room chasing (`followPercent`)
 * - Monster combat AI: cowardly flee, same-faction call for assist, and offensive/heal/buff spellcasting
 * - Structured loot table rolls and level-scaled XP reward calculation
 */
class MonsterAiService(
    private val monsterService: MonsterService,
    private val worldRepository: WorldRepository,
    private val characterService: CharacterService,
    private val reputationService: ReputationService,
    private val spellCatalog: SpellCatalogRepository,
    private val terminal: TerminalEmitter,
    private val messageBus: MessageBus,
    private val messageCatalog: MessageCatalogRepository = InMemoryMessageCatalogRepository(),
) {

    companion object {
        private const val PERCENT_SCALE = 100
        private const val WANDER_CHANCE_PERCENT = 20
        private const val COWARDLY_FLEE_HP_PERCENT = 20
        private const val HEAL_TRIGGER_HP_PERCENT = 50
        private const val DETECTION_ROLL_BASE = 40
        private const val DETECTION_LEVEL_WEIGHT = 2
        private const val MIN_DETECTION_CHANCE = 5
        private const val MAX_DETECTION_CHANCE = 95
        private const val MR_CAP = 150
        private const val MR_BASELINE = 50
        private const val MR_LOW_DIVISOR = 100.0
        private const val MR_HIGH_DIVISOR = 200.0
        private const val MIN_BUFF_DURATION_TICKS = 10
        private const val MONSTER_POISON_INCREMENT = 2
        private const val MAX_PLAYER_POISON = 10
    }

    /**
     * Immediately checks aggro for all living monsters in [roomId] when [player] enters.
     * Respects player stealth (requiring a perception vs stealth check to spot sneaking players)
     * and [ReputationService.isHostileDueToReputation] for guards and non-chaotic-evil NPCs.
     *
     * @param player Player entering the room.
     * @param roomId Identifier of the room entered.
     * @param rng Random source for deterministic testing.
     * @return List of monsters that locked aggro onto [player].
     */
    suspend fun onPlayerEnteredRoom(
        player: PlayerCharacter,
        roomId: String,
        rng: Random = Random,
    ): List<MonsterInstance> {
        if (player.isDead || player.isSysopInvisible || player.isSysopNoAggro) return emptyList()
        if (SafeRoomPolicy.isSafeRoom(worldRepository, roomId)) return emptyList()
        val monsters = monsterService.getMonstersInRoom(roomId)
        if (monsters.isEmpty()) return emptyList()

        val playerTier = reputationService.getTier(player)
        val aggroed = mutableListOf<MonsterInstance>()

        for (monster in monsters) {
            if (!monster.isAlive || monster.smashKnockdownTicks > 0) continue

            val repHostile = reputationService.isHostileDueToReputation(playerTier, monster.alignment)
            val alreadyLocked = monster.lockedTargetSessionId == player.sessionId
            val shouldAggro = alreadyLocked || monster.hostile || repHostile
            if (!shouldAggro) continue

            // Respect player stealth: sneaking players must be spotted by monster perception
            if (player.isSneaking) {
                if (!rollStealthDetection(player, monster, rng)) {
                    continue
                }
                player.isSneaking = false
                terminal.sendLineToSession(
                    player.sessionId,
                    "${monster.name} spots you lurking in the shadows!",
                    MudColorRole.COMBAT_HIT,
                    "combat",
                )
            }

            monster.lockedTargetSessionId = player.sessionId
            aggroed.add(monster)

            val notice = if (repHostile && !monster.hostile) {
                "${monster.name} recognizes your infamous reputation and moves to attack!"
            } else {
                "${monster.name} notices you and prepares to attack!"
            }
            terminal.sendLineToSession(player.sessionId, notice, MudColorRole.MONSTER_HOSTILE, "combat")
        }

        return aggroed
    }

    /**
     * Evaluates whether [monster] detects a sneaking [player] based on monster perception
     * versus player stealth skill.
     *
     * @param player Sneaking player.
     * @param monster Observing monster.
     * @param rng Random source for deterministic testing.
     * @return `true` if the monster detects the player.
     */
    fun rollStealthDetection(
        player: PlayerCharacter,
        monster: MonsterInstance,
        rng: Random = Random,
    ): Boolean {
        val stealth = CharacterFormulas.calculateStealth(player, player.effectiveStats())
        val observerScore = monster.perception + monster.level * DETECTION_LEVEL_WEIGHT
        val detectChance = (DETECTION_ROLL_BASE + observerScore - stealth)
            .coerceIn(MIN_DETECTION_CHANCE, MAX_DETECTION_CHANCE)
        return rng.nextInt(PERCENT_SCALE) < detectChance
    }

    /**
     * Checks whether monsters locked onto [player] in [fromRoomId] chase the player into [toRoomId].
     * Only non-stationary, alive, non-stunned monsters with `followPercent > 0` attempt to chase,
     * and they stay within their home map zone.
     *
     * @param player Player who just moved.
     * @param fromRoomId Room the player departed.
     * @param toRoomId Room the player entered.
     * @param direction Cardinal direction of travel.
     * @param rng Random source for deterministic testing.
     * @return List of monsters that successfully chased the player into [toRoomId].
     */
    suspend fun onPlayerLeftRoom(
        player: PlayerCharacter,
        fromRoomId: String,
        toRoomId: String,
        direction: String,
        rng: Random = Random,
    ): List<MonsterInstance> {
        if (player.isSneaking || fromRoomId == toRoomId) return emptyList()
        val destRoom = worldRepository.getRoom(toRoomId) ?: return emptyList()
        if (SafeRoomPolicy.isSafeRoom(destRoom)) return emptyList()
        val chasers = monsterService.getMonstersInRoom(fromRoomId).filter { m ->
            m.isAlive &&
                !m.isStationary &&
                m.smashKnockdownTicks <= 0 &&
                m.followPercent > 0 &&
                m.lockedTargetSessionId == player.sessionId
        }
        val moved = mutableListOf<MonsterInstance>()
        for (monster in chasers) {
            val homeRoom = worldRepository.getRoom(monster.homeRoomId)
            if (homeRoom != null && homeRoom.mapNumber != destRoom.mapNumber) continue
            if (rng.nextInt(PERCENT_SCALE) >= monster.followPercent) continue

            if (monsterService.moveMonster(monster, toRoomId)) {
                moved.add(monster)
                emitMonsterMove(monster, fromRoomId, toRoomId, direction)
                terminal.sendLineToSession(
                    player.sessionId,
                    "${monster.name} pursues you into the room!",
                    MudColorRole.MONSTER_HOSTILE,
                    "combat",
                )
            }
        }
        return moved
    }

    /**
     * Advances patrolling and wandering monsters across connected exits within their home map zone.
     * Monsters that are stationary, stunned, or actively engaged with a player in their current room
     * do not wander.
     *
     * @param rng Random source for deterministic testing.
     * @param wanderChancePercent Override probability (`1..100`) per eligible monster to move this tick.
     * @return List of [MonsterMoveRecord]s describing every relocation performed.
     */
    suspend fun processPatrolAndWanderTick(
        rng: Random = Random,
        wanderChancePercent: Int = WANDER_CHANCE_PERCENT,
    ): List<MonsterMoveRecord> {
        val moved = mutableListOf<MonsterMoveRecord>()
        val activeMonsters = monsterService.getAllActiveMonsters()

        for (monster in activeMonsters) {
            if (!monster.isAlive || monster.isStationary || monster.smashKnockdownTicks > 0) continue

            val roomPlayers = characterService.charactersInRoom(monster.roomId)
            val engagedInRoom = monster.lockedTargetSessionId != null &&
                roomPlayers.any { it.sessionId == monster.lockedTargetSessionId && !it.isDead }
            if (engagedInRoom) continue

            if (rng.nextInt(PERCENT_SCALE) >= wanderChancePercent) continue

            val currentRoom = worldRepository.getRoom(monster.roomId) ?: continue
            val homeMap = worldRepository.getRoom(monster.homeRoomId)?.mapNumber ?: currentRoom.mapNumber
            val validExits = currentRoom.exits.entries.filter { (_, ex) ->
                val targetRoom = worldRepository.getRoom(ex.targetRoomId)
                ex.targetMapNumber == homeMap && targetRoom != null && !SafeRoomPolicy.isSafeRoom(targetRoom)
            }
            if (validExits.isEmpty()) continue

            val chosen = validExits[rng.nextInt(validExits.size)]
            val fromRoomId = monster.roomId
            val toRoomId = chosen.value.targetRoomId
            if (monsterService.moveMonster(monster, toRoomId)) {
                emitMonsterMove(monster, fromRoomId, toRoomId, chosen.key)
                moved.add(MonsterMoveRecord(monster, fromRoomId, toRoomId, chosen.key))
            }
        }
        return moved
    }

    /**
     * Evaluates a monster's special combat AI during the monster attack pass:
     * 1. Cowardly flee when HP drops to or below 20%
     * 2. Call for assist from unengaged same-faction allies in the room
     * 3. Caster/boss spellcasting (heal when <= 50% HP, buff, or offensive spell)
     *
     * @param monster Acting monster.
     * @param target Current player target.
     * @param roomMonsters All living monsters in the room.
     * @param rng Random source for deterministic testing.
     * @return [MonsterAiActionResult] indicating whether the monster fled, cast a spell, or should melee.
     */
    suspend fun tryMonsterCombatAction(
        monster: MonsterInstance,
        target: PlayerCharacter,
        roomMonsters: List<MonsterInstance>,
        rng: Random = Random,
    ): MonsterAiActionResult {
        if (!monster.isAlive || monster.smashKnockdownTicks > 0) return MonsterAiActionResult.Melee

        // 1. Cowardly flee check
        val hpPct = if (monster.maxHp > 0) (monster.currentHp * PERCENT_SCALE) / monster.maxHp else 0
        if (monster.isCowardly && hpPct <= COWARDLY_FLEE_HP_PERCENT && !monster.isStationary) {
            val fled = tryCowardlyFlee(monster, target, rng)
            if (fled != null) return fled
        }

        // 2. Call for assist from unengaged same-faction allies in the room
        callForAssist(monster, target, roomMonsters)

        // 3. Monster spellcasting (heal / buff / offensive)
        if (monster.spellIds.isNotEmpty() && rng.nextInt(PERCENT_SCALE) < monster.spellCastPercent) {
            val castResult = tryCastMonsterSpell(monster, target, hpPct, rng)
            if (castResult != null) return castResult
        }

        return MonsterAiActionResult.Melee
    }

    /**
     * Alerts unengaged same-faction allies in [roomMonsters] to lock onto [target].
     *
     * @param caller Monster calling for help.
     * @param target Player target to assist against.
     * @param roomMonsters All monsters in the room.
     * @return List of newly rallied ally monsters.
     */
    suspend fun callForAssist(
        caller: MonsterInstance,
        target: PlayerCharacter,
        roomMonsters: List<MonsterInstance>,
    ): List<MonsterInstance> {
        if (caller.factionId.isBlank()) return emptyList()
        val rallied = mutableListOf<MonsterInstance>()
        for (ally in roomMonsters) {
            if (ally.instanceId == caller.instanceId) continue
            if (!ally.isAlive || ally.factionId != caller.factionId) continue
            if (ally.lockedTargetSessionId != null) continue

            ally.lockedTargetSessionId = target.sessionId
            rallied.add(ally)
            terminal.sendLineToSession(
                target.sessionId,
                "${ally.name} hears ${caller.name}'s cry and rushes to assist!",
                MudColorRole.MONSTER_HOSTILE,
                "combat",
            )
        }
        return rallied
    }

    /**
     * Rolls structured loot for [monster] using [MonsterService.buildLootTable] and [MonsterService.rollLoot].
     */
    fun rollLootForMonster(monster: MonsterInstance, rng: Random = Random): LootRollResult {
        val table = monsterService.buildLootTable(monster.hostile, monster.level)
        return monsterService.rollLoot(table, rng)
    }

    /**
     * Calculates level-scaled XP reward when a player of [killerLevel] defeats [monster].
     */
    fun calculateScaledXpReward(monster: MonsterInstance, killerLevel: Int): Long =
        monsterService.calculateScaledExp(monster.level, killerLevel, monster.expReward)

    private suspend fun tryCowardlyFlee(
        monster: MonsterInstance,
        target: PlayerCharacter,
        rng: Random,
    ): MonsterAiActionResult.Fled? {
        val currentRoom = worldRepository.getRoom(monster.roomId) ?: return null
        val homeMap = worldRepository.getRoom(monster.homeRoomId)?.mapNumber ?: currentRoom.mapNumber
        val exits = currentRoom.exits.entries.filter { (_, ex) ->
            ex.targetMapNumber == homeMap && worldRepository.getRoom(ex.targetRoomId) != null
        }
        if (exits.isEmpty()) return null

        val chosen = exits[rng.nextInt(exits.size)]
        val fromRoomId = monster.roomId
        val toRoomId = chosen.value.targetRoomId
        if (!monsterService.moveMonster(monster, toRoomId)) return null

        monster.lockedTargetSessionId = null
        emitMonsterMove(monster, fromRoomId, toRoomId, chosen.key)
        terminal.sendLineToSession(
            target.sessionId,
            "${monster.name} panics and flees to the ${chosen.key}!",
            MudColorRole.COMBAT_GOOD,
            "combat",
        )
        return MonsterAiActionResult.Fled(toRoomId, chosen.key)
    }

    private suspend fun tryCastMonsterSpell(
        monster: MonsterInstance,
        target: PlayerCharacter,
        hpPct: Int,
        rng: Random,
    ): MonsterAiActionResult.CastSpell? {
        val knownSpells = monster.spellIds.mapNotNull { spellCatalog.getById(it) }
        if (knownSpells.isEmpty()) return null

        // Prefer healing when at or below 50% HP
        if (hpPct <= HEAL_TRIGGER_HP_PERCENT) {
            val healSpell = knownSpells.firstOrNull { it.effectKind == SpellEffectKind.HEAL }
            if (healSpell != null) {
                val amount = rollMonsterSpellMagnitude(healSpell, monster.level, rng)
                val before = monster.currentHp
                monster.currentHp = (monster.currentHp + amount).coerceAtMost(monster.maxHp)
                val healed = monster.currentHp - before
                terminal.sendLineToSession(
                    target.sessionId,
                    "${monster.name} casts ${healSpell.name}, restoring $healed HP!",
                    MudColorRole.SPELL_HOSTILE,
                    "spell",
                )
                return MonsterAiActionResult.CastSpell(spell = healSpell, healed = healed)
            }
        }

        // Apply self-buff if not already active
        val buffSpell = knownSpells.firstOrNull { sp ->
            (sp.targetType == SpellTargetType.SELF || sp.targetType == SpellTargetType.BENEFICIAL_SINGLE) &&
                sp.effectKind != SpellEffectKind.HEAL &&
                monster.activeSpells.none { it.spellId == sp.id }
        }
        if (buffSpell != null) {
            val mag = rollMonsterSpellMagnitude(buffSpell, monster.level, rng)
            monster.activeSpells.add(
                ActiveSpellEffect(
                    spellId = buffSpell.id,
                    name = buffSpell.name,
                    effectKind = buffSpell.effectKind,
                    magnitude = mag,
                    remainingTicks = buffSpell.durationTicks.coerceAtLeast(MIN_BUFF_DURATION_TICKS),
                    beneficial = true,
                    wearOffMessage = buffSpell.wearOffMessage,
                    sourceName = monster.name,
                ),
            )
            terminal.sendLineToSession(
                target.sessionId,
                "${monster.name} casts ${buffSpell.name} upon itself!",
                MudColorRole.SPELL_HOSTILE,
                "spell",
            )
            return MonsterAiActionResult.CastSpell(spell = buffSpell)
        }

        // Otherwise cast an offensive spell against target
        val offensiveSpells = knownSpells.filter {
            it.targetType == SpellTargetType.OFFENSIVE_SINGLE || it.targetType == SpellTargetType.OFFENSIVE_ROOM_AOE
        }
        if (offensiveSpells.isEmpty()) return null

        val chosen = offensiveSpells[rng.nextInt(offensiveSpells.size)]
        val raw = rollMonsterSpellMagnitude(chosen, monster.level, rng)
        val playerMr = CharacterFormulas.calculateMagicResist(target, target.effectiveStats())
        val cappedMr = min(playerMr, MR_CAP)
        val mrPct = if (cappedMr < MR_BASELINE) {
            (cappedMr - MR_BASELINE) / MR_LOW_DIVISOR
        } else {
            (cappedMr - MR_BASELINE) / MR_HIGH_DIVISOR
        }
        val finalDmg = (raw * (1.0 - mrPct)).roundToInt().coerceAtLeast(1)

        target.isResting = false
        target.isMeditating = false
        target.currentHp -= finalDmg

        if (chosen.effectKind == SpellEffectKind.DEBUFF_POISON) {
            target.poisonLevel = (target.poisonLevel + MONSTER_POISON_INCREMENT).coerceAtMost(MAX_PLAYER_POISON)
            target.poisonSourceName = monster.name
        }

        terminal.sendLineToSession(
            target.sessionId,
            "${monster.name} casts ${chosen.name} at you for $finalDmg damage!",
            MudColorRole.COMBAT_HIT,
            "spell",
        )

        val swingPayload = combatSwingEvent {
            roomId = target.roomId
            attackerType = "monster"
            attackerId = monster.instanceId
            attackerName = monster.name
            targetType = "player"
            targetId = target.sessionId
            targetName = target.name
            weaponStyle = "spell"
            swingVerb = chosen.name
            outcome = "hit"
            damage = finalDmg
            targetCurrentHp = target.currentHp.coerceAtLeast(0)
            targetMaxHp = target.maxHp
            targetKilled = target.isDead
            swingIndex = 0
            isAoe = chosen.targetType == SpellTargetType.OFFENSIVE_ROOM_AOE
            weaponName = chosen.name
        }
        messageBus.publish(
            eventEnvelope {
                type = "combat.swing"
                payload = swingPayload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "room:${target.realmId}:${target.roomId}"
            },
        )
        characterService.publishState(target)
        return MonsterAiActionResult.CastSpell(spell = chosen, damage = finalDmg)
    }

    private fun rollMonsterSpellMagnitude(spell: SpellDefinition, level: Int, rng: Random): Int {
        val effLvl = if (spell.levelCap > 0) min(level, spell.levelCap) else level
        val maxVal = spell.maxBase + if (spell.maxIncLvls > 0) (spell.maxInc * effLvl) / spell.maxIncLvls else 0
        val minVal = min(spell.minBase + if (spell.minIncLvls > 0) (spell.minInc * effLvl) / spell.minIncLvls else 0, maxVal)
        val safeMin = minVal.coerceAtLeast(1)
        val safeMax = maxVal.coerceAtLeast(safeMin)
        return rng.nextInt(safeMin, safeMax + 1)
    }

    private suspend fun emitMonsterMove(
        monster: MonsterInstance,
        fromRoomId: String,
        toRoomId: String,
        direction: String,
    ) {
        val departPayload = roomActorEvent {
            roomId = fromRoomId
            action = "departed"
            actorType = "monster"
            instanceId = monster.instanceId
            name = monster.name
            hostile = monster.hostile
            artKey = monster.artKey
            currentHp = monster.currentHp
            maxHp = monster.maxHp
            alignment = monster.alignment
            level = monster.level
            mobType = monster.mobType.wireKey
        }
        messageBus.publish(
            eventEnvelope {
                type = "room.actor"
                payload = departPayload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "room:$fromRoomId"
            },
        )
        val leaveSegments = MessageFormatter.formatMonsterMoveSegments(messageCatalog, monster.templateId, monster.name, direction, entering = false)
        terminal.sendToRoom(fromRoomId, leaveSegments, category = "room")

        val appearPayload = roomActorEvent {
            roomId = toRoomId
            action = "appeared"
            actorType = "monster"
            instanceId = monster.instanceId
            name = monster.name
            hostile = monster.hostile
            artKey = monster.artKey
            currentHp = monster.currentHp
            maxHp = monster.maxHp
            alignment = monster.alignment
            level = monster.level
            mobType = monster.mobType.wireKey
        }
        messageBus.publish(
            eventEnvelope {
                type = "room.actor"
                payload = appearPayload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "room:$toRoomId"
            },
        )
        val enterSegments = MessageFormatter.formatMonsterMoveSegments(messageCatalog, monster.templateId, monster.name, direction, entering = true)
        terminal.sendToRoom(toRoomId, enterSegments, category = "room")
    }
}
