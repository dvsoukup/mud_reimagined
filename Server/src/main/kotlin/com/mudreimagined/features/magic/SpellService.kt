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
import com.mudreimagined.protocol.combatSwingEvent
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

data class SpellCastOutcome(
    val succeeded: Boolean,
    val killedMonsters: List<MonsterInstance> = emptyList(),
)

class SpellService(
    private val spellCatalog: SpellCatalogRepository,
    private val characterService: CharacterService,
    private val monsterService: MonsterService,
    private val terminal: TerminalEmitter,
    private val messageBus: MessageBus,
    private val messageCatalog: MessageCatalogRepository = InMemoryMessageCatalogRepository(),
) {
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
        if (caster.currentMana < spell.manaCost) {
            val resLabel = caster.charClass.magerySchool.resourceLabel.ifEmpty { "mana" }
            terminal.sendLineToSession(caster.sessionId, "You don't have enough $resLabel to cast ${spell.name} (needs ${spell.manaCost}).", MudColorRole.SPELL_FAIL, "spell")
            return SpellCastOutcome(false)
        }

        // Break rest/meditate on casting
        caster.isResting = false
        caster.isMeditating = false
        caster.hasCastThisRound = true

        // MajorMUD cast success roll: min(98, SC + diff), auto-succeeds for Kai or diff >= 200
        val stats = caster.effectiveStats()
        val sc = CharacterFormulas.calculateSpellcasting(caster.level, stats, caster.charClass)
        val castSucceeded = spell.difficulty >= 200 ||
            caster.charClass.magerySchool == MagerySchool.KAI ||
            rng.nextInt(100) < min(98, sc + spell.difficulty)

        if (!castSucceeded) {
            caster.currentMana = (caster.currentMana - (spell.manaCost / 2)).coerceAtLeast(0)
            terminal.sendLineToSession(caster.sessionId, "Your attempt to cast ${spell.name} fizzles!", MudColorRole.SPELL_FAIL, "spell")
            characterService.publishState(caster)
            return SpellCastOutcome(false)
        }

        caster.currentMana = (caster.currentMana - spell.manaCost).coerceAtLeast(0)
        val magnitude = rollMagnitude(spell, caster.level, rng)
        val killed = mutableListOf<MonsterInstance>()

        when (spell.targetType) {
            SpellTargetType.SELF, SpellTargetType.BENEFICIAL_SINGLE -> {
                // Beneficial casts break melee autocombat (MajorMUD rule)
                if (caster.inCombat) {
                    caster.inCombat = false
                    caster.combatTargetInstanceId = null
                    caster.combatTargetName = ""
                    terminal.sendLineToSession(caster.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
                }
                val targetPlayer = if (!targetQuery.isNullOrBlank()) {
                    characterService.charactersInRoom(caster.roomId).firstOrNull { it.name.startsWith(targetQuery, ignoreCase = true) } ?: caster
                } else {
                    caster
                }
                applyBeneficialEffect(caster, targetPlayer, spell, magnitude)
                characterService.publishState(targetPlayer)
            }

            SpellTargetType.OFFENSIVE_SINGLE -> {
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
                if (applyOffensiveEffect(caster, targetMonster, spell, magnitude)) {
                    killed.add(targetMonster)
                }
            }

            SpellTargetType.OFFENSIVE_ROOM_AOE -> {
                val targets = monsterService.getMonstersInRoom(caster.roomId).filter { it.hostile }
                if (targets.isEmpty()) {
                    terminal.sendLineToSession(caster.sessionId, "You unleash ${spell.name}, illuminating the empty room.", MudColorRole.SPELL_HOSTILE, "spell")
                } else {
                    terminal.sendLineToSession(caster.sessionId, "You cast ${spell.name} — ${spell.castMessage}", MudColorRole.SPELL_HOSTILE, "spell")
                    for (m in targets) {
                        if (applyOffensiveEffect(caster, m, spell, magnitude, suppressHeader = true)) {
                            killed.add(m)
                        }
                    }
                }
            }
        }

        characterService.publishState(caster)
        return SpellCastOutcome(true, killed)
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
                if (target.activeSpells.size < 10) {
                    target.activeSpells.add(
                        ActiveSpellEffect(
                            spellId = spell.id,
                            name = spell.name,
                            effectKind = spell.effectKind,
                            magnitude = magnitude,
                            remainingTicks = spell.durationTicks.coerceAtLeast(10),
                            beneficial = true,
                            wearOffMessage = spell.wearOffMessage,
                            sourceName = caster.name,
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
        suppressHeader: Boolean = false,
    ): Boolean {
        // MajorMUD Magic Resistance damage scaling
        val cappedMr = min(target.magicResist, 150)
        val mrPct = if (cappedMr < 50) (cappedMr - 50) / 100.0 else (cappedMr - 50) / 200.0
        val finalDmg = (rawMagnitude * (1.0 - mrPct)).roundToInt().coerceAtLeast(1)

        target.currentHp -= finalDmg
        target.lockedTargetSessionId = caster.sessionId

        if (spell.effectKind == SpellEffectKind.DEBUFF_POISON) {
            target.poisonLevel += (rawMagnitude / 2).coerceAtLeast(1)
        }

        val line = if (suppressHeader) {
            "${target.name} is seared for $finalDmg damage!"
        } else {
            MessageFormatter.formatOffensiveSpellCast(
                catalog = messageCatalog,
                spellId = spell.id,
                spellName = spell.name,
                fallbackCastMessage = spell.castMessage,
                targetName = target.name,
                damage = finalDmg,
            )
        }
        terminal.sendLineToSession(caster.sessionId, line, MudColorRole.SPELL_HOSTILE, "spell")
        val killedNow = !target.isAlive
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
            outcome = "hit"
            damage = finalDmg
            targetCurrentHp = target.currentHp.coerceAtLeast(0)
            targetMaxHp = target.maxHp
            targetKilled = killedNow
            swingIndex = 0
        }
        messageBus.publish(
            eventEnvelope {
                type = "combat.swing"
                payload = swingPayload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "room:${caster.roomId}"
            },
        )
        return killedNow
    }

    private fun rollMagnitude(spell: SpellDefinition, casterLevel: Int, rng: Random): Int {
        val effLvl = if (spell.levelCap > 0) min(casterLevel, spell.levelCap) else casterLevel
        val maxVal = spell.maxBase + if (spell.maxIncLvls > 0) (spell.maxInc * effLvl) / spell.maxIncLvls else 0
        val minVal = min(spell.minBase + if (spell.minIncLvls > 0) (spell.minInc * effLvl) / spell.minIncLvls else 0, maxVal)
        return rng.nextInt(minVal.coerceAtLeast(1), maxVal.coerceAtLeast(minVal.coerceAtLeast(1)) + 1)
    }

    suspend fun tickActiveSpells(player: PlayerCharacter): Boolean {
        if (player.activeSpells.isEmpty()) return false
        var changed = false
        val expired = mutableListOf<ActiveSpellEffect>()
        val iter = player.activeSpells.iterator()
        while (iter.hasNext()) {
            val effect = iter.next()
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
