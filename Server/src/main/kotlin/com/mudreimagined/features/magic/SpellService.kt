package com.mudreimagined.features.magic

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.messages.MessageCatalogRepository
import com.mudreimagined.features.messages.MessageFormatter
import com.mudreimagined.features.monsters.MonsterInstance
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.SafeRoomPolicy
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.combatSwingEvent
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Per-target damage breakdown recorded when an offensive or AoE spell resolves.
 *
 * @property monster Affected monster instance.
 * @property rawRoll Unmitigated spell roll before resistances.
 * @property finalDamage Damage dealt after magic resist, elemental resist, and spell defenses.
 * @property killed Whether this hit slew the monster.
 * @property statusApplied Optional status effect name applied (e.g., `"poison"`, `"stun"`).
 * @property statusResisted Whether a secondary status debuff was resisted by the target.
 */
data class SpellTargetImpact(
    val monster: MonsterInstance,
    val rawRoll: Int,
    val finalDamage: Int,
    val killed: Boolean,
    val statusApplied: String? = null,
    val statusResisted: Boolean = false,
)

/**
 * Result returned from [SpellService.castSpell].
 *
 * @property succeeded Whether the spell cast succeeded (not rejected or fizzled).
 * @property killedMonsters Monsters slain by this cast.
 * @property targetImpacts Individual per-target impact records (populated for offensive/AoE casts).
 */
data class SpellCastOutcome(
    val succeeded: Boolean,
    val killedMonsters: List<MonsterInstance> = emptyList(),
    val targetImpacts: List<SpellTargetImpact> = emptyList(),
)

/**
 * Domain service owning spellcasting validation, cast-time/energy enforcement,
 * independent per-target room/AoE damage rolls with elemental & magic resistance scaling (F-012.1),
 * per-mob terminal output & `CombatSwingEvent` broadcasting (F-012.2), and status effect saves.
 */
class SpellService(
    private val spellCatalog: SpellCatalogRepository,
    private val characterService: CharacterService,
    private val monsterService: MonsterService,
    private val terminal: TerminalEmitter,
    private val messageBus: MessageBus,
    private val messageCatalog: MessageCatalogRepository = InMemoryMessageCatalogRepository(),
    private val worldRepository: WorldRepository? = null,
) {

    companion object {
        private const val PERCENT_SCALE = 100
        private const val MAX_CAST_CHANCE = 98
        private const val AUTO_SUCCEED_DIFFICULTY = 200
        private const val FIZZLE_MANA_DIVISOR = 2

        private const val MR_CAP = 150
        private const val MR_BASELINE = 50
        private const val MR_LOW_DIVISOR = 100.0
        private const val MR_HIGH_DIVISOR = 200.0
        private const val ELEMENT_RESIST_MIN = -100
        private const val ELEMENT_RESIST_IMMUNE = 100
        private const val DR_SPELL_DIVISOR = 40 // Minor spell mitigation from damageResistTenths

        private const val MAX_ACTIVE_SPELLS = 10
        private const val MIN_BUFF_DURATION_TICKS = 10
        private const val DEFAULT_DEBUFF_DURATION_TICKS = 10
        private const val POISON_MAGNITUDE_DIVISOR = 2
        private const val STUN_TICKS_PER_MAGNITUDE = 2
        private const val STATUS_SAVE_BASE = 50
        private const val STATUS_SAVE_LEVEL_WEIGHT = 2
        private const val STATUS_SAVE_MIN_CHANCE = 5
        private const val STATUS_SAVE_MAX_CHANCE = 95
    }

    /**
     * Attempts to cast a spell matching [spellQuery] by [caster] against optional [targetQuery].
     * Enforces spell knowledge, once-per-round cast cooldown, energy cost, mana cost, and
     * MajorMUD cast success roll.
     *
     * @param caster Player casting the spell.
     * @param spellQuery Spell short name or full name prefix.
     * @param targetQuery Optional target name (monster or player).
     * @param rng Random source for deterministic testing.
     * @return [SpellCastOutcome] detailing success, slain monsters, and per-target damage impacts.
     */
    suspend fun castSpell(
        caster: PlayerCharacter,
        spellQuery: String,
        targetQuery: String?,
        rng: Random = Random,
    ): SpellCastOutcome {
        val spell = spellCatalog.findByNameOrShort(spellQuery)
        if (spell == null) {
            terminal.sendLineToSession(caster.sessionId, "Unknown spell '$spellQuery'. Type 'spells' to see your spellbook.", MudColorRole.SPELL_FAIL, "spell")
            return SpellCastOutcome(false)
        }
        if (!caster.knownSpellIds.contains(spell.id)) {
            terminal.sendLineToSession(caster.sessionId, "You do not know the spell ${spell.name}.", MudColorRole.SPELL_FAIL, "spell")
            return SpellCastOutcome(false)
        }
        if (caster.hasCastThisRound) {
            terminal.sendLineToSession(caster.sessionId, "You cannot cast another spell until the next combat round.", MudColorRole.SPELL_FAIL, "spell")
            return SpellCastOutcome(false)
        }
        if (spell.energyCost > 0 && caster.currentEnergy < spell.energyCost) {
            terminal.sendLineToSession(
                caster.sessionId,
                "You do not have enough energy to cast ${spell.name} right now (needs ${spell.energyCost}, have ${caster.currentEnergy}).",
                MudColorRole.SPELL_FAIL,
                "spell",
            )
            return SpellCastOutcome(false)
        }
        if (caster.currentMana < spell.manaCost) {
            val resLabel = caster.charClass.magerySchool.resourceLabel.ifEmpty { "mana" }
            terminal.sendLineToSession(caster.sessionId, "You don't have enough $resLabel to cast ${spell.name} (needs ${spell.manaCost}).", MudColorRole.SPELL_FAIL, "spell")
            return SpellCastOutcome(false)
        }

        // Break rest/meditate and consume cast-time / round token
        caster.isResting = false
        caster.isMeditating = false
        caster.hasCastThisRound = true
        if (spell.energyCost > 0) {
            caster.currentEnergy = (caster.currentEnergy - spell.energyCost).coerceAtLeast(0)
        }

        // MajorMUD cast success roll: min(98, SC + diff), auto-succeeds for Kai or diff >= 200
        val stats = caster.effectiveStats()
        val sc = CharacterFormulas.calculateSpellcasting(caster.level, stats, caster.charClass)
        val castSucceeded = spell.difficulty >= AUTO_SUCCEED_DIFFICULTY ||
            caster.charClass.magerySchool == MagerySchool.KAI ||
            rng.nextInt(PERCENT_SCALE) < min(MAX_CAST_CHANCE, sc + spell.difficulty)

        if (!castSucceeded) {
            caster.currentMana = (caster.currentMana - (spell.manaCost / FIZZLE_MANA_DIVISOR)).coerceAtLeast(0)
            terminal.sendLineToSession(caster.sessionId, "Your attempt to cast ${spell.name} fizzles!", MudColorRole.SPELL_FAIL, "spell")
            characterService.publishState(caster)
            return SpellCastOutcome(false)
        }

        caster.currentMana = (caster.currentMana - spell.manaCost).coerceAtLeast(0)
        val killed = mutableListOf<MonsterInstance>()
        val impacts = mutableListOf<SpellTargetImpact>()

        when (spell.targetType) {
            SpellTargetType.SELF, SpellTargetType.BENEFICIAL_SINGLE -> {
                val magnitude = rollMagnitude(spell, caster.level, rng)
                // Beneficial casts break melee autocombat (MajorMUD rule)
                if (caster.inCombat) {
                    caster.inCombat = false
                    caster.combatTargetInstanceId = null
                    caster.combatTargetName = ""
                    terminal.sendLineToSession(caster.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
                }
                val targetPlayer = if (!targetQuery.isNullOrBlank()) {
                    characterService.charactersInRoom(caster.roomId)
                        .firstOrNull { it.name.startsWith(targetQuery, ignoreCase = true) } ?: caster
                } else {
                    caster
                }
                applyBeneficialEffect(caster, targetPlayer, spell, magnitude)
                characterService.publishState(targetPlayer)
            }

            SpellTargetType.OFFENSIVE_SINGLE -> {
                if (SafeRoomPolicy.isSafeRoom(worldRepository, caster.roomId)) {
                    terminal.sendLineToSession(caster.sessionId, "Offensive magic is not permitted in this safe room.", MudColorRole.SPELL_FAIL, "spell")
                    characterService.publishState(caster)
                    return SpellCastOutcome(false)
                }
                val targetMonster = if (!targetQuery.isNullOrBlank()) {
                    monsterService.findMonsterInRoom(caster.roomId, targetQuery)
                } else {
                    caster.combatTargetInstanceId?.let { monsterService.findMonsterById(caster.roomId, it) }
                        ?: monsterService.findMonsterInRoom(caster.roomId, "")
                }
                if (targetMonster == null) {
                    terminal.sendLineToSession(caster.sessionId, "You don't see '${targetQuery ?: "any target"}' here to cast ${spell.name} at.", MudColorRole.SPELL_FAIL, "spell")
                    characterService.publishState(caster)
                    return SpellCastOutcome(false)
                }
                val rawMagnitude = rollMagnitude(spell, caster.level, rng)
                val impact = applyOffensiveEffect(
                    caster = caster,
                    target = targetMonster,
                    spell = spell,
                    rawMagnitude = rawMagnitude,
                    isAoe = false,
                    swingIndex = 0,
                    rng = rng,
                )
                impacts.add(impact)
                if (impact.killed) killed.add(targetMonster)
            }

            SpellTargetType.OFFENSIVE_ROOM_AOE -> {
                if (SafeRoomPolicy.isSafeRoom(worldRepository, caster.roomId)) {
                    terminal.sendLineToSession(caster.sessionId, "Offensive magic is not permitted in this safe room.", MudColorRole.SPELL_FAIL, "spell")
                    characterService.publishState(caster)
                    return SpellCastOutcome(false)
                }
                val targets = monsterService.getMonstersInRoom(caster.roomId).filter { it.hostile }
                if (targets.isEmpty()) {
                    terminal.sendLineToSession(caster.sessionId, "You unleash ${spell.name}, illuminating the empty room.", MudColorRole.SPELL_HOSTILE, "spell")
                } else {
                    terminal.sendLineToSession(caster.sessionId, "You cast ${spell.name} — ${spell.castMessage}", MudColorRole.SPELL_HOSTILE, "spell")
                    targets.forEachIndexed { idx, monster ->
                        // F-012.1: Independently roll damage for EACH mob in the room!
                        val perTargetRoll = rollMagnitude(spell, caster.level, rng)
                        val impact = applyOffensiveEffect(
                            caster = caster,
                            target = monster,
                            spell = spell,
                            rawMagnitude = perTargetRoll,
                            isAoe = true,
                            swingIndex = idx,
                            rng = rng,
                        )
                        impacts.add(impact)
                        if (impact.killed) killed.add(monster)
                    }
                }
            }
        }

        characterService.publishState(caster)
        return SpellCastOutcome(succeeded = true, killedMonsters = killed, targetImpacts = impacts)
    }

    /**
     * Computes final per-target spell damage factoring in [target]'s `magicResist`,
     * elemental resistance for [element], and minor spell defense from `damageResistTenths`.
     *
     * @param rawMagnitude Unmitigated rolled spell damage.
     * @param target Target monster whose defenses are applied.
     * @param element Elemental type of the spell.
     * @return Final damage (`0` if target is immune to [element], otherwise at least `1`).
     */
    fun calculateMitigatedDamage(
        rawMagnitude: Int,
        target: MonsterInstance,
        element: ElementType,
    ): Int {
        val elemResistPct = (target.elementalResists[element] ?: 0)
            .coerceIn(ELEMENT_RESIST_MIN, ELEMENT_RESIST_IMMUNE)
        if (elemResistPct >= ELEMENT_RESIST_IMMUNE) {
            return 0
        }

        val cappedMr = min(target.magicResist, MR_CAP)
        val mrPct = if (cappedMr < MR_BASELINE) {
            (cappedMr - MR_BASELINE) / MR_LOW_DIVISOR
        } else {
            (cappedMr - MR_BASELINE) / MR_HIGH_DIVISOR
        }

        val elemMultiplier = 1.0 - (elemResistPct / PERCENT_SCALE.toDouble())
        val mrMultiplier = (1.0 - mrPct).coerceAtLeast(0.0)
        val spellDefenseReduction = target.damageResistTenths / DR_SPELL_DIVISOR
        val scaled = (rawMagnitude * mrMultiplier * elemMultiplier).roundToInt() - spellDefenseReduction
        return scaled.coerceAtLeast(1)
    }

    /**
     * Evaluates whether [target] resists a status debuff from [casterLevel] and [spell].
     *
     * @param casterLevel Level of the spellcaster.
     * @param target Monster attempting to save against the effect.
     * @param spell Spell attempting to apply the status effect.
     * @param rng Random source for deterministic testing.
     * @return `true` if the target successfully resists the status effect.
     */
    fun rollStatusEffectSave(
        casterLevel: Int,
        target: MonsterInstance,
        spell: SpellDefinition,
        rng: Random = Random,
    ): Boolean {
        val elemResist = target.elementalResists[spell.element] ?: 0
        if (elemResist >= ELEMENT_RESIST_IMMUNE) return true
        val saveChance = (
            STATUS_SAVE_BASE +
                (target.magicResist - MR_BASELINE) / 2 +
                (target.level - casterLevel) * STATUS_SAVE_LEVEL_WEIGHT +
                elemResist / 2
            ).coerceIn(STATUS_SAVE_MIN_CHANCE, STATUS_SAVE_MAX_CHANCE)
        return rng.nextInt(PERCENT_SCALE) < saveChance
    }

    private suspend fun applyBeneficialEffect(
        caster: PlayerCharacter,
        target: PlayerCharacter,
        spell: SpellDefinition,
        magnitude: Int,
    ) {
        when (spell.effectKind) {
            SpellEffectKind.HEAL -> {
                val before = target.currentHp
                target.currentHp = (target.currentHp + magnitude).coerceAtMost(target.maxHp)
                val healed = target.currentHp - before
                val targetDisplay = if (target == caster) "yourself" else target.name
                val fallback = "You cast ${spell.name} — ${spell.castMessage} ${if (target == caster) "you" else target.name} for $healed HP!"
                val line = MessageFormatter.formatBeneficialSpellCast(
                    catalog = messageCatalog,
                    spellId = spell.id,
                    spellName = spell.name,
                    fallbackMessage = fallback,
                    targetDisplay = targetDisplay,
                    amount = healed,
                )
                terminal.sendLineToSession(caster.sessionId, line, MudColorRole.SPELL_BENEFICIAL, "spell")
            }
            SpellEffectKind.CURE_POISON -> {
                target.poisonLevel = 0
                val targetDisplay = if (target == caster) "yourself" else target.name
                val fallback = "You cast ${spell.name} — ${spell.castMessage} ${if (target == caster) "you" else target.name}."
                val line = MessageFormatter.formatBeneficialSpellCast(
                    catalog = messageCatalog,
                    spellId = spell.id,
                    spellName = spell.name,
                    fallbackMessage = fallback,
                    targetDisplay = targetDisplay,
                )
                terminal.sendLineToSession(caster.sessionId, line, MudColorRole.SPELL_BENEFICIAL, "spell")
            }
            else -> {
                target.activeSpells.removeIf { it.spellId == spell.id }
                if (target.activeSpells.size < MAX_ACTIVE_SPELLS) {
                    target.activeSpells.add(
                        ActiveSpellEffect(
                            spellId = spell.id,
                            name = spell.name,
                            effectKind = spell.effectKind,
                            magnitude = magnitude,
                            remainingTicks = spell.durationTicks.coerceAtLeast(MIN_BUFF_DURATION_TICKS),
                            beneficial = true,
                            wearOffMessage = spell.wearOffMessage,
                            sourceName = caster.name,
                            statusMessage = spell.statusMessage,
                        ),
                    )
                }
                val targetDisplay = if (target == caster) "yourself" else target.name
                val fallback = "You cast ${spell.name} — ${spell.castMessage} ${if (target == caster) "you" else target.name}!"
                val line = MessageFormatter.formatBeneficialSpellCast(
                    catalog = messageCatalog,
                    spellId = spell.id,
                    spellName = spell.name,
                    fallbackMessage = fallback,
                    targetDisplay = targetDisplay,
                )
                terminal.sendLineToSession(caster.sessionId, line, MudColorRole.SPELL_BENEFICIAL, "spell")
            }
        }
    }

    private suspend fun applyOffensiveEffect(
        caster: PlayerCharacter,
        target: MonsterInstance,
        spell: SpellDefinition,
        rawMagnitude: Int,
        isAoe: Boolean,
        swingIndex: Int,
        rng: Random,
    ): SpellTargetImpact {
        val isPureDebuff = spell.effectKind in setOf(
            SpellEffectKind.DEBUFF_STUN,
            SpellEffectKind.DEBUFF_SLOW,
            SpellEffectKind.DEBUFF_BLIND,
        )
        val finalDmg = if (isPureDebuff) 0 else calculateMitigatedDamage(rawMagnitude, target, spell.element)

        if (finalDmg > 0) {
            target.currentHp -= finalDmg
        }
        target.lockedTargetSessionId = caster.sessionId

        var statusApplied: String? = null
        var statusResisted = false

        when (spell.effectKind) {
            SpellEffectKind.DEBUFF_POISON -> {
                if (rollStatusEffectSave(caster.level, target, spell, rng)) {
                    statusResisted = true
                } else {
                    target.poisonLevel += (rawMagnitude / POISON_MAGNITUDE_DIVISOR).coerceAtLeast(1)
                    statusApplied = "poison"
                }
            }
            SpellEffectKind.DEBUFF_STUN -> {
                if (rollStatusEffectSave(caster.level, target, spell, rng)) {
                    statusResisted = true
                } else {
                    target.smashKnockdownTicks += (rawMagnitude * STUN_TICKS_PER_MAGNITUDE).coerceAtLeast(1)
                    statusApplied = "stun"
                }
            }
            SpellEffectKind.DEBUFF_SLOW -> {
                if (rollStatusEffectSave(caster.level, target, spell, rng)) {
                    statusResisted = true
                } else {
                    applyMonsterDebuff(target, spell, rawMagnitude, caster.name)
                    statusApplied = "slow"
                }
            }
            SpellEffectKind.DEBUFF_BLIND -> {
                if (rollStatusEffectSave(caster.level, target, spell, rng)) {
                    statusResisted = true
                } else {
                    applyMonsterDebuff(target, spell, rawMagnitude, caster.name)
                    statusApplied = "blind"
                }
            }
            else -> Unit
        }

        // F-012.2: Emit clean per-mob terminal text via MessageFormatter
        val line = when {
            isPureDebuff && statusResisted -> "${target.name} resists your ${spell.name}!"
            isPureDebuff && statusApplied != null -> "You cast ${spell.name} — ${spell.castMessage} ${target.name} ($statusApplied)!"
            isAoe -> MessageFormatter.formatRoomSpellTargetHit(
                catalog = messageCatalog,
                spellId = spell.id,
                spellName = spell.name,
                elementName = spell.element.displayName,
                targetName = target.name,
                damage = finalDmg,
            )
            finalDmg <= 0 -> "${target.name} completely resists your ${spell.name}!"
            else -> MessageFormatter.formatOffensiveSpellCast(
                catalog = messageCatalog,
                spellId = spell.id,
                spellName = spell.name,
                fallbackCastMessage = spell.castMessage,
                targetName = target.name,
                damage = finalDmg,
            )
        }
        terminal.sendLineToSession(caster.sessionId, line, MudColorRole.SPELL_HOSTILE, "spell")
        if (!isPureDebuff && statusApplied != null) {
            terminal.sendLineToSession(caster.sessionId, "${target.name} is afflicted with $statusApplied!", MudColorRole.SPELL_HOSTILE, "spell")
        }

        val killedNow = !target.isAlive
        val outcomeLabel = when {
            isPureDebuff && statusResisted -> "resisted"
            !isPureDebuff && finalDmg <= 0 -> "resisted"
            else -> "hit"
        }
        val swingPayload = combatSwingEvent {
            roomId = caster.roomId
            attackerType = "player"
            attackerId = caster.sessionId
            attackerName = caster.name
            targetType = "monster"
            targetId = target.instanceId
            targetName = target.name
            weaponStyle = "spell"
            swingVerb = spell.name
            outcome = outcomeLabel
            damage = finalDmg
            targetCurrentHp = target.currentHp.coerceAtLeast(0)
            targetMaxHp = target.maxHp
            targetKilled = killedNow
            this.swingIndex = swingIndex
            this.isAoe = isAoe
            this.weaponName = spell.name
        }
        messageBus.publish(
            eventEnvelope {
                type = "combat.swing"
                payload = swingPayload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "room:${caster.realmId}:${caster.roomId}"
            },
        )
        return SpellTargetImpact(
            monster = target,
            rawRoll = rawMagnitude,
            finalDamage = finalDmg,
            killed = killedNow,
            statusApplied = statusApplied,
            statusResisted = statusResisted,
        )
    }

    private fun applyMonsterDebuff(
        target: MonsterInstance,
        spell: SpellDefinition,
        magnitude: Int,
        casterName: String,
    ) {
        target.activeSpells.removeIf { it.spellId == spell.id }
        target.activeSpells.add(
            ActiveSpellEffect(
                spellId = spell.id,
                name = spell.name,
                effectKind = spell.effectKind,
                magnitude = magnitude,
                remainingTicks = spell.durationTicks.coerceAtLeast(DEFAULT_DEBUFF_DURATION_TICKS),
                beneficial = false,
                wearOffMessage = spell.wearOffMessage,
                sourceName = casterName,
            ),
        )
    }

    private fun rollMagnitude(spell: SpellDefinition, casterLevel: Int, rng: Random): Int {
        val effLvl = if (spell.levelCap > 0) min(casterLevel, spell.levelCap) else casterLevel
        val maxVal = spell.maxBase + if (spell.maxIncLvls > 0) (spell.maxInc * effLvl) / spell.maxIncLvls else 0
        val minVal = min(spell.minBase + if (spell.minIncLvls > 0) (spell.minInc * effLvl) / spell.minIncLvls else 0, maxVal)
        val safeMin = minVal.coerceAtLeast(1)
        val safeMax = maxVal.coerceAtLeast(safeMin)
        return rng.nextInt(safeMin, safeMax + 1)
    }

    /**
     * Decrements all active spell effect durations on [player], applies periodic regeneration ticks,
     * and notifies the player when any effect expires.
     *
     * @param player Player whose active spells are ticked.
     * @return `true` if any active spell expired or modified player HP.
     */
    suspend fun tickActiveSpells(player: PlayerCharacter): Boolean {
        if (player.activeSpells.isEmpty()) return false
        var changed = false
        val expired = mutableListOf<ActiveSpellEffect>()
        val iter = player.activeSpells.iterator()
        while (iter.hasNext()) {
            val effect = iter.next()
            if (effect.effectKind == SpellEffectKind.BUFF_REGEN && !player.isDead && player.currentHp < player.maxHp) {
                player.currentHp = (player.currentHp + effect.magnitude).coerceAtMost(player.maxHp)
                changed = true
            }
            effect.remainingTicks -= 1
            if (effect.remainingTicks <= 0) {
                expired.add(effect)
                iter.remove()
                changed = true
            }
        }
        for (e in expired) {
            if (e.wearOffMessage.isNotEmpty()) {
                terminal.sendLineToSession(player.sessionId, e.wearOffMessage, MudColorRole.SPELL_FAIL, "spell")
            }
        }
        return changed
    }
}
