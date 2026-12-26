package com.mudreimagined.features.combat

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PendingCombatAction
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.WeaponStyle
import com.mudreimagined.features.messages.InMemoryMessageCatalogRepository
import com.mudreimagined.features.messages.MessageCatalogRepository
import com.mudreimagined.features.messages.MessageFormatter
import com.mudreimagined.features.monsters.MonsterAiActionResult
import com.mudreimagined.features.monsters.MonsterAiService
import com.mudreimagined.features.monsters.MonsterInstance
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.skills.SkillService
import com.mudreimagined.protocol.combatSwingEvent
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.min
import kotlin.random.Random

class CombatService(
    private val characterService: CharacterService,
    private val monsterService: MonsterService,
    private val terminal: TerminalEmitter,
    private val messageBus: MessageBus,
    private val messageCatalog: MessageCatalogRepository = InMemoryMessageCatalogRepository(),
    private val monsterAiService: MonsterAiService? = null,
    private val skillService: SkillService? = null,
) {
    private val queueStampGen = AtomicLong(1L)

    companion object {
        const val MAX_SWINGS_PER_ROUND = 6
    }

    suspend fun engageTarget(
        player: PlayerCharacter,
        targetQuery: String,
        action: PendingCombatAction,
    ) {
        if (player.isUnconscious) {
            terminal.sendLineToSession(player.sessionId, "You are unconscious and cannot fight!", MudColorRole.COMBAT_HIT, "combat")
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
        player.isResting = false
        player.isMeditating = false
        player.inCombat = true
        player.combatTargetInstanceId = target.instanceId
        player.combatTargetName = target.name
        player.pendingAction = action
        player.autocombatQueueStamp = queueStampGen.getAndIncrement()

        if (sameTarget) {
            terminal.sendLineToSession(player.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
        }
        terminal.sendLineToSession(player.sessionId, "*Combat Engaged*", MudColorRole.COMBAT_TOGGLE, "combat")
        characterService.publishState(player)
    }

    suspend fun breakCombat(player: PlayerCharacter) {
        val wasActive = player.inCombat || player.isResting || player.isMeditating || player.isSneaking
        val wasInCombat = player.inCombat
        player.inCombat = false
        player.combatTargetInstanceId = null
        player.combatTargetName = ""
        player.pendingAction = PendingCombatAction.NONE
        player.isResting = false
        player.isMeditating = false
        player.isSneaking = false
        if (wasInCombat) {
            terminal.sendLineToSession(player.sessionId, "*Combat Off*", MudColorRole.COMBAT_TOGGLE, "combat")
        } else if (wasActive) {
            terminal.sendLineToSession(player.sessionId, "You stop what you were doing.", MudColorRole.DEFAULT, "system")
        }
        characterService.publishState(player)
    }

    /**
     * MajorMUD 5-second global combat beat:
     * 1) Housekeeping (prune dead/missing targets)
     * 2) Backstab pre-pass
     * 3) 60/40 coin flip between Player Attack Pass and Monster Attack Pass
     * 4) Re-grant once-per-round spell cast token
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

        val activePlayers = players
            .filter { it.inCombat && !it.isUnconscious }
            .sortedBy { it.autocombatQueueStamp }

        // 2. Backstab pre-pass
        val backstabbers = activePlayers.filter { it.pendingAction == PendingCombatAction.BACKSTAB }
        for (p in backstabbers) {
            if (executePlayerRound(p, rng)) affectedRooms.add(p.roomId)
        }

        // 3. 60/40 coin flip between remaining players and monsters
        val normalPlayers = activePlayers.filter { it.pendingAction != PendingCombatAction.BACKSTAB }
        val playersFirst = rng.nextInt(100) < 60
        if (playersFirst) {
            for (p in normalPlayers) {
                if (executePlayerRound(p, rng)) affectedRooms.add(p.roomId)
            }
            executeMonsterPass(players, rng, affectedRooms)
        } else {
            executeMonsterPass(players, rng, affectedRooms)
            for (p in normalPlayers) {
                if (!p.isUnconscious && executePlayerRound(p, rng)) affectedRooms.add(p.roomId)
            }
        }

        // 4. Re-grant cast tokens for next round
        for (p in players) {
            p.hasCastThisRound = false
        }

        return affectedRooms
    }

    /**
     * Departing free swing when a player moves out of a room containing a hostile monster.
     * Returns true if the move must be aborted (player knocked down or killed).
     */
    suspend fun tryDepartingFreeSwing(player: PlayerCharacter, rng: Random = Random): Boolean {
        if (player.isSneaking) return false
        val monsters = monsterService.getMonstersInRoom(player.roomId)
        val attacker = monsters.firstOrNull { m ->
            val eligible = m.hostile || m.lockedTargetSessionId == player.sessionId
            eligible && rng.nextInt(100) <= m.followPercent
        } ?: return false

        executeSingleMonsterSwing(attacker, player, rng)
        return player.isUnconscious || player.isDead || player.smashKnockdownTicks > 0
    }

    suspend fun awardMonsterKill(monster: MonsterInstance, killer: PlayerCharacter) {
        val (droppedItems, droppedCopper) = monsterService.handleMonsterKilled(monster)

        // Split XP among killer + all room players targeting this monster
        val participants = characterService.charactersInRoom(monster.roomId)
            .filter { it.sessionId == killer.sessionId || (it.inCombat && it.combatTargetInstanceId == monster.instanceId) }
            .distinctBy { it.sessionId }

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

    private suspend fun executePlayerRound(player: PlayerCharacter, rng: Random): Boolean {
        val targetId = player.combatTargetInstanceId ?: return false
        val target = monsterService.findMonsterById(player.roomId, targetId) ?: return false
        if (!target.isAlive) return false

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

        val action = player.pendingAction
        val attackKind = when (action) {
            PendingCombatAction.BACKSTAB -> AttackKind.BACKSTAB
            PendingCombatAction.BASH -> AttackKind.BASH
            PendingCombatAction.SMASH -> AttackKind.SMASH
            PendingCombatAction.PUNCH -> AttackKind.PUNCH
            PendingCombatAction.KICK -> AttackKind.KICK
            PendingCombatAction.JUMPKICK -> AttackKind.JUMPKICK
            else -> AttackKind.NORMAL
        }

        val weaponSpeed = when (attackKind) {
            AttackKind.PUNCH -> 1150
            AttackKind.KICK -> 1400
            AttackKind.JUMPKICK -> 1900
            else -> weapon?.speed ?: 1200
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
            val count = min(MAX_SWINGS_PER_ROUND, player.currentEnergy / effectiveEu).coerceAtLeast(1)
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
                weaponMin = weapon?.minDamage ?: 1,
                weaponMax = weapon?.maxDamage ?: 4,
                level = player.level,
                stealth = CharacterFormulas.calculateStealth(player, stats),
                hasRaceStealthOnly = player.race.hasRaceStealth && !player.charClass.hasClassStealth,
            )
            attackKind in listOf(AttackKind.PUNCH, AttackKind.KICK, AttackKind.JUMPKICK) ->
                CombatFormulas.calculateMysticUnarmedBounds(player.level, attackKind)
            else -> (weapon?.minDamage ?: 1) to (weapon?.maxDamage ?: 4)
        }
        val (minDmg, maxDmg) = CharacterFormulas.applyStrengthDamageBonus(baseMin, baseMax, stats.strength)
        val critChance = CharacterFormulas.calculateCritChance(
            level = player.level,
            stats = stats,
            rawEu = rawEu,
            meetsStrReq = stats.strength >= strReq,
            encumPercent = encumPct,
        )

        val weaponName = weapon?.name ?: "bare hands"
        val weaponStyle = when {
            attackKind in listOf(AttackKind.PUNCH, AttackKind.KICK, AttackKind.JUMPKICK) -> WeaponStyle.UNARMED
            else -> weapon?.weaponStyle ?: WeaponStyle.UNARMED
        }
        var monsterKilled = false

        for (i in 0 until swings) {
            if (!target.isAlive) break
            val res = CombatFormulas.resolveAttack(
                attackerAv = av,
                defenderAc = target.armorClass,
                defenderDodge = 0,
                defenderDrTenths = target.damageResistTenths,
                minDamage = minDmg,
                maxDamage = maxDmg,
                critChance = critChance,
                attackKind = attackKind,
                attackerKnockedDown = player.smashKnockdownTicks > 0,
                defenderKnockedDown = target.smashKnockdownTicks > 0,
                rng = rng,
            )

            // Retarget monster to attacker
            if (target.lockedTargetSessionId == null || rng.nextInt(1, 100) < target.followPercent) {
                target.lockedTargetSessionId = player.sessionId
            }

            val verb = when (attackKind) {
                AttackKind.BACKSTAB -> "backstab"
                AttackKind.BASH -> "bash"
                AttackKind.SMASH -> "smash"
                AttackKind.PUNCH -> "punch"
                AttackKind.KICK -> "kick"
                AttackKind.JUMPKICK -> "jumpkick"
                else -> MessageFormatter.resolveWeaponHitVerb(
                    catalog = messageCatalog,
                    itemId = weapon?.id,
                    itemName = weapon?.name,
                    fallbackVerb = weaponStyle.pickVerb(res.outcome == AttackOutcomeType.CRITICAL, rng),
                    rng = rng,
                )
            }

            when (res.outcome) {
                AttackOutcomeType.MISS -> {
                    val missPhrase = if (attackKind == AttackKind.NORMAL) {
                        MessageFormatter.resolveWeaponMissPhrase(messageCatalog, weapon?.id, weapon?.name, verb, rng)
                    } else {
                        "try to $verb"
                    }
                    terminal.sendLineToSession(player.sessionId, "You $missPhrase ${target.name} with your $weaponName, but miss!", MudColorRole.COMBAT_MISS, "combat")
                }
                AttackOutcomeType.DODGED ->
                    terminal.sendLineToSession(player.sessionId, "${target.name} nimbly dodges your $weaponName!", MudColorRole.COMBAT_MISS, "combat")
                AttackOutcomeType.GLANCED ->
                    terminal.sendLineToSession(player.sessionId, "Your $weaponName glances harmlessly off ${target.name}!", MudColorRole.COMBAT_MISS, "combat")
                AttackOutcomeType.HIT -> {
                    target.currentHp -= res.damage
                    terminal.sendLineToSession(player.sessionId, "You $verb ${target.name} with your $weaponName for ${res.damage} damage!", MudColorRole.COMBAT_HIT, "combat")
                    if (attackKind == AttackKind.SMASH && (stats.strength + player.level > target.magicResist + 30)) {
                        target.smashKnockdownTicks = 15
                        terminal.sendLineToSession(player.sessionId, "Your mighty smash knocks ${target.name} sprawling!", MudColorRole.COMBAT_GOOD, "combat")
                    } else if (attackKind == AttackKind.BASH) {
                        val stunTicks = skillService?.rollBashStunTicks(player, target, rng) ?: 0
                        if (stunTicks > 0) {
                            target.smashKnockdownTicks = maxOf(target.smashKnockdownTicks, stunTicks)
                            terminal.sendLineToSession(player.sessionId, "Your bash stuns ${target.name}!", MudColorRole.COMBAT_GOOD, "combat")
                        }
                    }
                }
                AttackOutcomeType.CRITICAL -> {
                    target.currentHp -= res.damage
                    terminal.sendLineToSession(player.sessionId, "CRITICAL! You $verb ${target.name} with your $weaponName for ${res.damage} damage!", MudColorRole.COMBAT_HIT, "combat")
                }
            }

            val killedNow = !target.isAlive
            publishCombatSwing(
                roomId = player.roomId,
                attackerType = "player",
                attackerId = player.sessionId,
                attackerName = player.name,
                targetType = "monster",
                targetId = target.instanceId,
                targetName = target.name,
                weaponStyle = weaponStyle.wireKey,
                swingVerb = verb,
                outcome = res.outcome.name.lowercase(),
                damage = res.damage,
                targetCurrentHp = target.currentHp.coerceAtLeast(0),
                targetMaxHp = target.maxHp,
                targetKilled = killedNow,
                swingIndex = i,
            )

            if (killedNow) {
                monsterKilled = true
                awardMonsterKill(target, player)
                break
            }
        }

        // Only Backstab resets to normal Attack after firing (MajorMUD sticky-action rule)
        if (player.pendingAction == PendingCombatAction.BACKSTAB) {
            player.pendingAction = PendingCombatAction.ATTACK
        }
        player.autocombatQueueStamp = queueStampGen.getAndIncrement()
        return monsterKilled
    }

    private suspend fun executeMonsterPass(
        players: List<PlayerCharacter>,
        rng: Random,
        affectedRooms: MutableSet<String>,
    ) {
        val roomsWithPlayers = players.groupBy { it.roomId }
        for ((roomId, roomPlayers) in roomsWithPlayers) {
            val monsters = monsterService.getMonstersInRoom(roomId)
            for (m in monsters) {
                if (!m.isAlive) continue
                val target = pickMonsterTarget(m, roomPlayers, rng) ?: continue
                val aiAction = monsterAiService?.tryMonsterCombatAction(m, target, monsters, rng)
                    ?: MonsterAiActionResult.Melee
                when (aiAction) {
                    is MonsterAiActionResult.Fled -> {
                        affectedRooms.add(roomId)
                        affectedRooms.add(aiAction.destinationRoomId)
                    }
                    is MonsterAiActionResult.CastSpell -> {
                        if (target.isDead) {
                            handlePlayerDeath(target)
                            affectedRooms.add(roomId)
                        } else if (target.isUnconscious) {
                            target.inCombat = false
                            terminal.sendLineToSession(target.sessionId, "You drop to the ground, mortally wounded!", MudColorRole.UNCONSCIOUS, "combat")
                        }
                    }
                    MonsterAiActionResult.Melee -> {
                        executeSingleMonsterSwing(m, target, rng)
                        if (target.isDead) affectedRooms.add(roomId)
                    }
                }
            }
        }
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
                monster.alignment == 4 -> p.evilPoints >= 40
                monster.hostile -> true
                else -> false
            }
        }
        if (eligible.isEmpty()) return null
        val chosen = eligible.random(rng)
        if (rng.nextInt(100) < monster.followPercent) {
            monster.lockedTargetSessionId = chosen.sessionId
        }
        return chosen
    }

    private suspend fun executeSingleMonsterSwing(
        monster: MonsterInstance,
        target: PlayerCharacter,
        rng: Random,
    ) {
        val stats = target.effectiveStats()
        val encum = CharacterFormulas.calculateCurrentEncumbrance(target)
        val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
        val encumPct = CharacterFormulas.calculateEncumbrancePercent(encum, maxEncum)
        val playerAc = CharacterFormulas.calculateArmorClass(target)
        val playerDodge = CharacterFormulas.calculateDodge(target, stats, encumPct)
        val playerDrTenths = CharacterFormulas.calculateDamageResistTenths(target)

        // Cancel resting/meditating on attack
        target.isResting = false
        target.isMeditating = false

        val res = CombatFormulas.resolveAttack(
            attackerAv = monster.accuracy,
            defenderAc = playerAc,
            defenderDodge = playerDodge,
            defenderDrTenths = playerDrTenths,
            minDamage = monster.minDamage,
            maxDamage = monster.maxDamage,
            critChance = 5,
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

                // Venomous monsters can inflict poison with their name recorded as the source
                val mLower = monster.name.lowercase()
                if ((mLower.contains("spider") || mLower.contains("snake") || mLower.contains("viper") || mLower.contains("scorpion") || mLower.contains("slime")) && rng.nextInt(100) < 25) {
                    target.poisonLevel = (target.poisonLevel + 2).coerceAtMost(10)
                    target.poisonSourceName = monster.name
                    terminal.sendLineToSession(target.sessionId, "${monster.name} injects venom into your veins!", MudColorRole.COMBAT_HIT, "combat")
                }

                if (target.isDead) {
                    handlePlayerDeath(target)
                } else if (target.isUnconscious) {
                    target.inCombat = false
                    terminal.sendLineToSession(target.sessionId, "You drop to the ground, mortally wounded!", MudColorRole.UNCONSCIOUS, "combat")
                }
            }
        }
        publishCombatSwing(
            roomId = target.roomId,
            attackerType = "monster",
            attackerId = monster.instanceId,
            attackerName = monster.name,
            targetType = "player",
            targetId = target.sessionId,
            targetName = target.name,
            weaponStyle = "unarmed",
            swingVerb = "strike",
            outcome = res.outcome.name.lowercase(),
            damage = res.damage,
            targetCurrentHp = target.currentHp.coerceAtLeast(0),
            targetMaxHp = target.maxHp,
            targetKilled = target.isDead,
            swingIndex = 0,
        )
        characterService.publishState(target)
    }

    private suspend fun publishCombatSwing(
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
                scope = "room:$roomId"
            },
        )
    }

    suspend fun handlePlayerDeath(player: PlayerCharacter) {
        player.inCombat = false
        player.combatTargetInstanceId = null
        player.combatTargetName = ""
        player.pendingAction = PendingCombatAction.NONE
        player.activeSpells.clear()
        player.poisonLevel = 0
        player.lives = (player.lives - 1).coerceAtLeast(1)
        player.roomId = player.deathRoomId
        player.currentHp = player.maxHp
        player.currentMana = player.maxMana

        terminal.sendLineToSession(player.sessionId, "You have been killed!", MudColorRole.DEATH, "combat")
        terminal.sendLineToSession(player.sessionId, "But, due to a miracle, you have been saved. (${player.lives} lives remaining)", MudColorRole.COMBAT_GOOD, "combat")
        characterService.publishState(player)
    }
}
