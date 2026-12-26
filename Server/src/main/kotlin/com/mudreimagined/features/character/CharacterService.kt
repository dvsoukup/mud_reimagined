package com.mudreimagined.features.character

import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.WearSlot
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.protocol.CharacterStateEvent
import com.mudreimagined.protocol.activeBuffProto
import com.mudreimagined.protocol.characterStateEvent
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.inventoryItemProto
import com.mudreimagined.protocol.spellSummaryProto
import com.mudreimagined.shared.bus.MessageBus
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

interface CharacterService {
    fun getOrCreateCharacter(sessionId: String): PlayerCharacter
    fun getCharacter(sessionId: String): PlayerCharacter?
    fun findByName(name: String): PlayerCharacter?
    fun allCharacters(): List<PlayerCharacter>
    fun charactersInRoom(roomId: String): List<PlayerCharacter>
    fun createOrReroll(sessionId: String, name: String, raceId: Int, classId: Int, lawful: Boolean): PlayerCharacter
    fun equipItem(player: PlayerCharacter, query: String): Result<ItemInstance>
    fun unequipItem(player: PlayerCharacter, query: String): Result<ItemInstance>
    fun useItem(player: PlayerCharacter, query: String): Result<String>
    fun trainLevelUp(player: PlayerCharacter): Result<String>
    fun removeSession(sessionId: String)
    fun toProto(player: PlayerCharacter): CharacterStateEvent
    suspend fun publishState(player: PlayerCharacter)
}

class DefaultCharacterService(
    private val catalog: CharacterCatalogRepository,
    private val itemCatalog: ItemCatalogRepository,
    private val spellCatalog: SpellCatalogRepository,
    private val messageBus: MessageBus,
) : CharacterService {

    private val sessions = ConcurrentHashMap<String, PlayerCharacter>()
    private val heroCounter = AtomicInteger(1)

    override fun getOrCreateCharacter(sessionId: String): PlayerCharacter {
        return sessions.computeIfAbsent(sessionId) {
            val idx = heroCounter.getAndIncrement()
            val defaultName = if (idx == 1) "Aldric" else "Adventurer$idx"
            // Default starter: Human Paladin (has both melee combat + Priest mana/spells so HP & Mana bars are immediately active!)
            buildCharacter(sessionId, defaultName, raceId = 1, classId = 6, lawful = true)
        }
    }

    override fun getCharacter(sessionId: String): PlayerCharacter? = sessions[sessionId]

    override fun findByName(name: String): PlayerCharacter? {
        val q = name.trim()
        if (q.isEmpty()) return null
        return sessions.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: sessions.values.firstOrNull { it.name.startsWith(q, ignoreCase = true) }
    }

    override fun allCharacters(): List<PlayerCharacter> = sessions.values.toList()

    override fun charactersInRoom(roomId: String): List<PlayerCharacter> =
        sessions.values.filter { it.roomId == roomId }

    override fun createOrReroll(
        sessionId: String,
        name: String,
        raceId: Int,
        classId: Int,
        lawful: Boolean,
    ): PlayerCharacter {
        val prevRoom = sessions[sessionId]?.roomId ?: "1/1382"
        val cleanName = name.trim().takeIf { it.isNotEmpty() } ?: "Adventurer"
        val created = buildCharacter(sessionId, cleanName, raceId, classId, lawful)
        created.roomId = prevRoom
        sessions[sessionId] = created
        return created
    }

    private fun buildCharacter(
        sessionId: String,
        name: String,
        raceId: Int,
        classId: Int,
        lawful: Boolean,
    ): PlayerCharacter {
        val race = catalog.getRace(raceId) ?: catalog.getRace(1)!!
        val charClass = catalog.getClass(classId) ?: catalog.getClass(6)!!

        // Distribute race base CP nicely toward class-friendly stats
        val base = allocateStarterStats(race, charClass)
        val startHp = CharacterFormulas.calculateStartingHp(base.health, race, charClass)
        val startMana = CharacterFormulas.calculateMaxMana(1, charClass)

        val player = PlayerCharacter(
            sessionId = sessionId,
            name = name,
            race = race,
            charClass = charClass,
            baseStats = base,
            level = 1,
            experience = 0L,
            lives = 9,
            characterPoints = 0,
            currentHp = startHp,
            maxHp = startHp,
            currentMana = startMana,
            maxMana = startMana,
            evilPoints = if (lawful) -51 else 0,
            isLawful = lawful,
            totalCopper = 150L,
            roomId = "1/1382",
            deathRoomId = "1/1382",
        )

        // Grant starter gear and auto-equip wearable pieces
        for (itemId in charClass.starterItemIds) {
            val inst = itemCatalog.createInstance(itemId) ?: continue
            val slot = inst.template.wearSlot
            if (slot != null && !player.equipped.containsKey(slot.slotId)) {
                player.equipped[slot.slotId] = inst
            } else {
                player.inventory.add(inst)
            }
        }

        // Grant starter spells for the class's magery school
        for (spell in spellCatalog.getStarterSpellsForSchool(charClass.magerySchool)) {
            player.knownSpellIds.add(spell.id)
        }

        return player
    }

    private fun allocateStarterStats(race: RaceDefinition, charClass: ClassDefinition): PrimaryStats {
        var str = race.minStats.strength
        var intel = race.minStats.intellect
        var wil = race.minStats.willpower
        var agi = race.minStats.agility
        var hlt = race.minStats.health
        var chm = race.minStats.charm
        var cp = race.baseCp

        fun add(current: Int, maxVal: Int, want: Int): Pair<Int, Int> {
            val room = (maxVal - current).coerceAtLeast(0)
            val spend = minOf(cp, want, room)
            cp -= spend
            return (current + spend) to spend
        }

        when (charClass.name) {
            "Warrior", "Paladin" -> {
                str = add(str, race.maxStats.strength, 15).first
                hlt = add(hlt, race.maxStats.health, 12).first
                agi = add(agi, race.maxStats.agility, 8).first
                wil = add(wil, race.maxStats.willpower, cp).first
            }
            "Mage" -> {
                intel = add(intel, race.maxStats.intellect, 18).first
                wil = add(wil, race.maxStats.willpower, 10).first
                hlt = add(hlt, race.maxStats.health, cp).first
            }
            "Priest", "Druid" -> {
                wil = add(wil, race.maxStats.willpower, 16).first
                intel = add(intel, race.maxStats.intellect, 10).first
                hlt = add(hlt, race.maxStats.health, cp).first
            }
            "Thief", "Ranger" -> {
                agi = add(agi, race.maxStats.agility, 16).first
                str = add(str, race.maxStats.strength, 10).first
                hlt = add(hlt, race.maxStats.health, cp).first
            }
            else -> {
                str = add(str, race.maxStats.strength, 10).first
                agi = add(agi, race.maxStats.agility, 10).first
                hlt = add(hlt, race.maxStats.health, 10).first
                wil = add(wil, race.maxStats.willpower, cp).first
            }
        }
        return PrimaryStats(str, intel, wil, agi, hlt, chm)
    }

    override fun equipItem(player: PlayerCharacter, query: String): Result<ItemInstance> {
        val q = query.trim().lowercase()
        val idx = player.inventory.indexOfFirst { it.template.name.equals(q, ignoreCase = true) }
            .takeIf { it >= 0 }
            ?: player.inventory.indexOfFirst { it.template.name.contains(q, ignoreCase = true) }
        if (idx < 0) return Result.failure(IllegalArgumentException("You don't seem to be carrying '$query'."))

        val item = player.inventory[idx]
        val slot = item.template.wearSlot
            ?: return Result.failure(IllegalArgumentException("You cannot equip ${item.template.name}."))

        // If equipping a two-handed weapon, unequip off-hand
        if (item.template.twoHanded) {
            player.equipped.remove(WearSlot.OFF_HAND.slotId)?.let { player.inventory.add(it) }
        }
        // If equipping off-hand while holding a two-handed weapon, unequip weapon
        if (slot == WearSlot.OFF_HAND && player.equippedWeapon()?.template?.twoHanded == true) {
            player.equipped.remove(WearSlot.WEAPON.slotId)?.let { player.inventory.add(it) }
        }

        player.inventory.removeAt(idx)
        player.equipped.put(slot.slotId, item)?.let { previous ->
            player.inventory.add(previous)
        }
        if (item.template.itemType == com.mudreimagined.features.items.ItemType.LIGHT) {
            item.isLit = true
        }
        return Result.success(item)
    }

    override fun unequipItem(player: PlayerCharacter, query: String): Result<ItemInstance> {
        val q = query.trim().lowercase()
        val entry = player.equipped.entries.firstOrNull { it.value.template.name.equals(q, ignoreCase = true) }
            ?: player.equipped.entries.firstOrNull { it.value.template.name.contains(q, ignoreCase = true) }
            ?: return Result.failure(IllegalArgumentException("You aren't wearing or wielding '$query'."))

        val removed = player.equipped.remove(entry.key)!!
        removed.isLit = false
        player.inventory.add(removed)
        return Result.success(removed)
    }

    override fun useItem(player: PlayerCharacter, query: String): Result<String> {
        val q = query.trim().lowercase()
        val idx = player.inventory.indexOfFirst { it.template.name.equals(q, ignoreCase = true) }
            .takeIf { it >= 0 }
            ?: player.inventory.indexOfFirst { it.template.name.contains(q, ignoreCase = true) }
        if (idx < 0) return Result.failure(IllegalArgumentException("You don't have '$query' to use."))

        val item = player.inventory[idx]
        val tmpl = item.template
        val effects = mutableListOf<String>()

        if (tmpl.teachesSpellId != null) {
            val spell = spellCatalog.getById(tmpl.teachesSpellId)
            if (spell != null) {
                if (player.knownSpellIds.contains(spell.id)) {
                    return Result.failure(IllegalArgumentException("You already know ${spell.name}."))
                }
                player.knownSpellIds.add(spell.id)
                player.inventory.removeAt(idx)
                return Result.success("You study the ${tmpl.name} and learn ${spell.name} (${spell.shortName})!")
            }
        }

        if (tmpl.healAmount > 0) {
            val before = player.currentHp
            player.currentHp = (player.currentHp + tmpl.healAmount).coerceAtMost(player.maxHp)
            effects += "restored ${player.currentHp - before} HP"
        }
        if (tmpl.manaAmount > 0 && player.maxMana > 0) {
            val before = player.currentMana
            player.currentMana = (player.currentMana + tmpl.manaAmount).coerceAtMost(player.maxMana)
            effects += "restored ${player.currentMana - before} ${player.charClass.magerySchool.resourceLabel}"
        }
        if (tmpl.curesPoison) {
            player.poisonLevel = 0
            effects += "cleansed all poison"
        }

        if (effects.isEmpty()) {
            return Result.failure(IllegalArgumentException("You can't figure out how to use ${tmpl.name}."))
        }

        item.remainingUses -= 1
        if (item.remainingUses <= 0) {
            player.inventory.removeAt(idx)
        }
        return Result.success("You use ${tmpl.name} and ${effects.joinToString(", ")}.")
    }

    override fun trainLevelUp(player: PlayerCharacter): Result<String> {
        val nextLevel = player.level + 1
        if (nextLevel > 75) return Result.failure(IllegalArgumentException("You have reached the maximum level."))
        val needed = CharacterFormulas.getTotalExpForLevel(nextLevel, player.race, player.charClass)
        if (player.experience < needed) {
            val rem = needed - player.experience
            return Result.failure(IllegalArgumentException("You need $rem more experience before you can train to level $nextLevel."))
        }
        val stats = player.effectiveStats()
        val hpGain = CharacterFormulas.rollLevelUpHpGain(stats.health, player.level, player.race, player.charClass)
        val cpGain = CharacterFormulas.cpGainOnTrain(nextLevel)

        player.level = nextLevel
        player.maxHp += hpGain
        player.currentHp = player.maxHp
        player.maxMana = CharacterFormulas.calculateMaxMana(player.level, player.charClass)
        player.currentMana = player.maxMana
        player.characterPoints += cpGain
        player.lives = (player.lives + 5).coerceAtMost(9)

        // Unlock any school spells now eligible by level
        val newlyLearned = mutableListOf<String>()
        for (spell in spellCatalog.allSpells()) {
            if (spell.school == player.charClass.magerySchool && spell.minLevel <= player.level && !player.knownSpellIds.contains(spell.id)) {
                player.knownSpellIds.add(spell.id)
                newlyLearned += "${spell.name} (${spell.shortName})"
            }
        }
        val spellNote = if (newlyLearned.isNotEmpty()) " Learned: ${newlyLearned.joinToString(", ")}." else ""
        return Result.success("Congratulations! You are now a level ${player.level} ${player.title()}! (+$hpGain Max HP, +$cpGain CP)$spellNote")
    }

    override fun removeSession(sessionId: String) {
        sessions.remove(sessionId)
    }

    override fun toProto(player: PlayerCharacter): CharacterStateEvent {
        val stats = player.effectiveStats()
        val encum = CharacterFormulas.calculateCurrentEncumbrance(player)
        val maxEncum = CharacterFormulas.calculateMaxEncumbrance(stats.strength)
        val encumPct = CharacterFormulas.calculateEncumbrancePercent(encum, maxEncum)
        val weapon = player.equippedWeapon()?.template
        val (rawEu, _) = CharacterFormulas.calculateWeaponEnergyUse(
            player = player,
            stats = stats,
            weaponSpeed = weapon?.speed ?: 1200,
            strReq = weapon?.strReq ?: 0,
            encumPercent = encumPct,
            isBashing = false,
            hasCastThisRound = false,
        )
        val crit = CharacterFormulas.calculateCritChance(
            level = player.level,
            stats = stats,
            rawEu = rawEu,
            meetsStrReq = stats.strength >= (weapon?.strReq ?: 0),
            encumPercent = encumPct,
        )
        val nextExp = CharacterFormulas.getTotalExpForLevel(player.level + 1, player.race, player.charClass)

        return characterStateEvent {
            name = player.name
            raceName = player.race.name
            className = player.charClass.name
            title = player.title()
            level = player.level
            experience = player.experience
            nextLevelExperience = nextExp
            lives = player.lives
            characterPoints = player.characterPoints

            currentHp = player.currentHp
            maxHp = player.maxHp
            currentMana = player.currentMana
            maxMana = player.maxMana
            resourceLabel = player.charClass.magerySchool.resourceLabel

            strength = stats.strength
            intellect = stats.intellect
            willpower = stats.willpower
            agility = stats.agility
            health = stats.health
            charm = stats.charm

            armorClass = CharacterFormulas.calculateArmorClass(player)
            damageResist = CharacterFormulas.calculateDamageResistTenths(player) / 10
            accuracy = CharacterFormulas.calculateBaseAccuracy(player, stats, encumPct)
            dodge = CharacterFormulas.calculateDodge(player, stats, encumPct)
            spellcasting = CharacterFormulas.calculateSpellcasting(player.level, stats, player.charClass)
            magicResist = CharacterFormulas.calculateMagicResist(player, stats)
            perception = CharacterFormulas.calculatePerception(stats)
            stealth = CharacterFormulas.calculateStealth(player, stats)
            critChance = crit

            encumbrance = encum
            maxEncumbrance = maxEncum
            encumbranceTier = CharacterFormulas.encumbranceTier(encumPct)

            alignmentName = CharacterFormulas.getAlignmentTier(player.evilPoints).displayName
            evilPoints = player.evilPoints
            totalCopper = player.totalCopper

            inCombat = player.inCombat
            combatTargetName = player.combatTargetName
            combatTargetInstanceId = player.combatTargetInstanceId ?: ""
            isResting = player.isResting
            isMeditating = player.isMeditating
            isSneaking = player.isSneaking
            isUnconscious = player.isUnconscious
            poisonLevel = player.poisonLevel

            activeBuffs.addAll(
                player.activeSpells.map { buff ->
                    activeBuffProto {
                        name = buff.name
                        remainingSeconds = buff.remainingSeconds
                        beneficial = buff.beneficial
                        sourceName = buff.sourceName.ifBlank { player.name }
                        category = if (buff.beneficial) "buff" else "debuff"
                    }
                },
            )
            if (player.poisonLevel > 0) {
                activeBuffs.add(
                    activeBuffProto {
                        name = "Poison (Lv ${player.poisonLevel})"
                        remainingSeconds = 0
                        beneficial = false
                        sourceName = player.poisonSourceName.ifBlank { "Venom" }
                        category = "poison"
                    },
                )
            }
            if (player.smashKnockdownTicks > 0) {
                activeBuffs.add(
                    activeBuffProto {
                        name = "Stunned"
                        remainingSeconds = player.smashKnockdownTicks
                        beneficial = false
                        sourceName = player.knockdownSourceName.ifBlank { "Enemy" }
                        category = "stun"
                    },
                )
            }

            inventory.addAll(
                player.equipped.entries.map { (slot, item) ->
                    inventoryItemProto {
                        instanceId = item.instanceId
                        itemId = item.template.id
                        name = item.template.name
                        itemType = item.template.itemType.displayName
                        wornSlot = item.template.wearSlot?.displayName ?: slot
                        weight = item.template.weight
                        armorClass = item.template.armorClassTenths / 10
                        damageResist = item.template.damageResistTenths / 10
                        minDamage = item.template.minDamage
                        maxDamage = item.template.maxDamage
                        equipped = true
                    }
                },
            )
            inventory.addAll(
                player.inventory.map { item ->
                    inventoryItemProto {
                        instanceId = item.instanceId
                        itemId = item.template.id
                        name = item.template.name
                        itemType = item.template.itemType.displayName
                        wornSlot = item.template.wearSlot?.displayName ?: ""
                        weight = item.template.weight
                        armorClass = item.template.armorClassTenths / 10
                        damageResist = item.template.damageResistTenths / 10
                        minDamage = item.template.minDamage
                        maxDamage = item.template.maxDamage
                        equipped = false
                    }
                },
            )

            knownSpells.addAll(
                player.knownSpellIds.mapNotNull { spellCatalog.getById(it) }.map { spell ->
                    spellSummaryProto {
                        spellId = spell.id
                        shortName = spell.shortName
                        name = spell.name
                        manaCost = spell.manaCost
                        targetType = spell.targetType.name
                    }
                },
            )

            // Authoritative list of combat abilities learned by this class/race/level
            combatAbilities.add("attack")
            if (player.charClass.combatLevel >= 4 && !player.charClass.isMartialArtist) {
                combatAbilities.add("bash")
            }
            if (player.charClass.name in listOf("Warrior", "Paladin") && player.level >= 3) {
                combatAbilities.add("smash")
            }
            if (player.charClass.hasClassStealth || player.race.hasRaceStealth) {
                combatAbilities.add("backstab")
            }
            if (player.charClass.isMartialArtist) {
                combatAbilities.add("punch")
                combatAbilities.add("kick")
                if (player.level >= 3) combatAbilities.add("jumpkick")
            }
        }
    }

    override suspend fun publishState(player: PlayerCharacter) {
        val state = toProto(player)
        messageBus.publish(
            eventEnvelope {
                type = "character.state"
                payload = state.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "session:${player.sessionId}"
            },
        )
    }
}
