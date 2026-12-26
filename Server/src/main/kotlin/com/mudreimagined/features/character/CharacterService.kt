package com.mudreimagined.features.character

import com.mudreimagined.features.authentication.ProfanityFilter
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
    fun createOrReroll(
        sessionId: String,
        name: String,
        raceId: Int,
        classId: Int,
        lawful: Boolean,
        customStats: PrimaryStats? = null,
        appearance: CharacterAppearance = CharacterAppearance(),
        accountId: Int? = null,
    ): PlayerCharacter
    fun validateStatAllocation(race: RaceDefinition, stats: PrimaryStats): Result<Int>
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
    private val profanityFilter: ProfanityFilter? = null,
    private val playerRepository: PlayerRepository? = null,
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

    /**
     * Validates that [stats] stay within [race] min/max bounds and spend no more than [race.baseCp].
     *
     * @param race Playable race definition providing min/max stat bounds and creation CP pool.
     * @param stats Candidate stat allocation chosen by the player.
     * @return [Result.success] with remaining unspent CP, or [Result.failure] with an explanation.
     */
    override fun validateStatAllocation(race: RaceDefinition, stats: PrimaryStats): Result<Int> {
        val checks = listOf(
            Triple("Strength", stats.strength, race.minStats.strength..race.maxStats.strength),
            Triple("Intellect", stats.intellect, race.minStats.intellect..race.maxStats.intellect),
            Triple("Willpower", stats.willpower, race.minStats.willpower..race.maxStats.willpower),
            Triple("Agility", stats.agility, race.minStats.agility..race.maxStats.agility),
            Triple("Health", stats.health, race.minStats.health..race.maxStats.health),
            Triple("Charm", stats.charm, race.minStats.charm..race.maxStats.charm),
        )
        for ((statName, value, range) in checks) {
            if (value !in range) {
                return Result.failure(
                    IllegalArgumentException(
                        "$statName ($value) must be between ${range.first} and ${range.last} for ${race.name}.",
                    ),
                )
            }
        }
        val spentCp = (stats.strength - race.minStats.strength) +
            (stats.intellect - race.minStats.intellect) +
            (stats.willpower - race.minStats.willpower) +
            (stats.agility - race.minStats.agility) +
            (stats.health - race.minStats.health) +
            (stats.charm - race.minStats.charm)
        if (spentCp > race.baseCp) {
            return Result.failure(
                IllegalArgumentException(
                    "Allocated $spentCp stat points exceeds ${race.name} creation pool of ${race.baseCp} CP.",
                ),
            )
        }
        return Result.success(race.baseCp - spentCp)
    }

    /**
     * Creates a new character (spawning at Newhaven Town Square `1/1382`) or rerolls an existing session's character,
     * applying profanity filtering, optional custom stat validation, appearance customization, starter gear,
     * and optional database persistence when [accountId] is provided.
     */
    override fun createOrReroll(
        sessionId: String,
        name: String,
        raceId: Int,
        classId: Int,
        lawful: Boolean,
        customStats: PrimaryStats?,
        appearance: CharacterAppearance,
        accountId: Int?,
    ): PlayerCharacter {
        val prevRoom = sessions[sessionId]?.roomId ?: SPAWN_ROOM_ID
        val cleanName = name.trim().takeIf { it.isNotEmpty() } ?: DEFAULT_CHARACTER_NAME
        profanityFilter?.validateName(cleanName, CHARACTER_NAME_LABEL)?.getOrThrow()

        val created = buildCharacter(
            sessionId = sessionId,
            name = cleanName,
            raceId = raceId,
            classId = classId,
            lawful = lawful,
            customStats = customStats,
            appearance = appearance,
            accountId = accountId,
        )
        created.roomId = prevRoom

        if (accountId != null && playerRepository != null) {
            persistNewCharacter(created, accountId)
        }

        sessions[sessionId] = created
        return created
    }

    /**
     * Attempts to persist a newly created character via [PlayerRepository], gracefully falling back
     * to in-memory play if the database is unavailable.
     */
    private fun persistNewCharacter(player: PlayerCharacter, accountId: Int) {
        val repo = playerRepository ?: return
        val nameParts = player.name.trim().split(Regex("\\s+"), limit = 2)
        val firstName = nameParts.first()
        val lastName = if (nameParts.size > 1) nameParts[1] else ""
        val (mapId, roomNum) = parseRoomId(player.roomId)

        val persisted = PersistedPlayer(
            id = 0,
            accountId = accountId,
            firstName = firstName,
            lastName = lastName,
            raceId = player.race.id,
            classId = player.charClass.id,
            level = player.level,
            experience = player.experience,
            currentHp = player.currentHp,
            hpRollSum = player.maxHp,
            currentMana = player.currentMana,
            maxMana = player.maxMana,
            mapId = mapId,
            roomId = roomNum,
            lives = player.lives,
            characterPoints = player.characterPoints,
            alignment = player.evilPoints.toFloat(),
            minEvilPoints = if (player.isLawful) LAWFUL_EVIL_POINTS else 0,
            minutesInGame = 0,
            kills = player.kills,
            pvpDeaths = 0,
            pvpScore = 0,
            rerolled = false,
            fromReroll = false,
            sysPowers = false,
            stats = player.baseStats.toStatsMap(),
            characteristics = player.appearance.toCharacteristicsMap(),
            settings = emptyMap(),
            knownSpellIds = player.knownSpellIds.toSet(),
            grantedAbilities = emptyList(),
            currencies = mapOf(COPPER_CURRENCY_KEY to player.totalCopper),
            ignoredPlayerIds = emptySet(),
        )

        runCatching { repo.createPlayer(persisted) }
            .getOrNull()
            ?.getOrNull()
            ?.let { saved -> player.persistedPlayerId = saved.id }
    }

    private fun parseRoomId(roomId: String): Pair<Int, Int> {
        val parts = roomId.split('/')
        val mapId = parts.getOrNull(0)?.toIntOrNull() ?: SPAWN_MAP_ID
        val roomNum = parts.getOrNull(1)?.toIntOrNull() ?: SPAWN_ROOM_NUMBER
        return mapId to roomNum
    }

    private fun buildCharacter(
        sessionId: String,
        name: String,
        raceId: Int,
        classId: Int,
        lawful: Boolean,
        customStats: PrimaryStats? = null,
        appearance: CharacterAppearance = CharacterAppearance(),
        accountId: Int? = null,
    ): PlayerCharacter {
        val race = catalog.getRace(raceId) ?: catalog.getRace(DEFAULT_RACE_ID)!!
        val charClass = catalog.getClass(classId) ?: catalog.getClass(DEFAULT_CLASS_ID)!!

        val (base, remainingCp) = if (customStats != null) {
            val unspent = validateStatAllocation(race, customStats).getOrThrow()
            customStats to unspent
        } else {
            allocateStarterStats(race, charClass) to 0
        }

        val startHp = CharacterFormulas.calculateStartingHp(base.health, race, charClass)
        val startMana = CharacterFormulas.calculateMaxMana(STARTING_LEVEL, charClass)

        val player = PlayerCharacter(
            sessionId = sessionId,
            name = name,
            race = race,
            charClass = charClass,
            baseStats = base,
            level = STARTING_LEVEL,
            experience = 0L,
            lives = STARTING_LIVES,
            characterPoints = remainingCp,
            currentHp = startHp,
            maxHp = startHp,
            currentMana = startMana,
            maxMana = startMana,
            evilPoints = if (lawful) LAWFUL_EVIL_POINTS else 0,
            isLawful = lawful,
            totalCopper = STARTING_COPPER,
            roomId = SPAWN_ROOM_ID,
            deathRoomId = SPAWN_ROOM_ID,
            appearance = appearance,
            accountId = accountId,
        )

        // Grant starter gear and auto-equip wearable pieces
        for (itemId in charClass.starterItemIds) {
            val inst = itemCatalog.createInstance(itemId) ?: continue
            val slot = inst.template.wearSlot
            val targetSlotKey = slot?.let { ws ->
                WearSlot.candidateSlotKeys(ws).firstOrNull { !player.equipped.containsKey(it) }
            }
            if (targetSlotKey != null) {
                player.equipped[targetSlotKey] = inst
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

    /**
     * Equips an inventory item matching [query], enforcing strength, class, and race restrictions
     * as well as two-handed conflicts and multi-slot ring (`finger_left`/`finger_right`) and
     * wrist (`wrist_left`/`wrist_right`) allocation.
     *
     * @param player Acting player character.
     * @param query Exact or partial item name in the player's inventory.
     * @return [Result.success] with the equipped [ItemInstance], or [Result.failure] with a reason.
     */
    override fun equipItem(player: PlayerCharacter, query: String): Result<ItemInstance> {
        val q = query.trim().lowercase()
        val idx = player.inventory.indexOfFirst { it.template.name.equals(q, ignoreCase = true) }
            .takeIf { it >= 0 }
            ?: player.inventory.indexOfFirst { it.template.name.contains(q, ignoreCase = true) }
        if (idx < 0) return Result.failure(IllegalArgumentException("You don't seem to be carrying '$query'."))

        val item = player.inventory[idx]
        val template = item.template
        val slot = template.wearSlot
            ?: return Result.failure(IllegalArgumentException("You cannot equip ${template.name}."))

        // Enforce class restriction
        if (template.allowedClassIds.isNotEmpty() && player.charClass.id !in template.allowedClassIds) {
            return Result.failure(
                IllegalArgumentException("Your class (${player.charClass.name}) cannot equip ${template.name}."),
            )
        }

        // Enforce race restriction
        if (template.allowedRaceIds.isNotEmpty() && player.race.id !in template.allowedRaceIds) {
            return Result.failure(
                IllegalArgumentException("Your race (${player.race.name}) cannot equip ${template.name}."),
            )
        }

        // Enforce strength requirement
        val effectiveStr = player.effectiveStats().strength
        if (template.strReq > 0 && effectiveStr < template.strReq) {
            return Result.failure(
                IllegalArgumentException(
                    "You need at least ${template.strReq} Strength to equip ${template.name} (you have $effectiveStr).",
                ),
            )
        }

        // If equipping a two-handed weapon, unequip off-hand
        if (template.twoHanded) {
            player.equipped.remove(WearSlot.OFF_HAND.slotId)?.let { player.inventory.add(it) }
        }
        // If equipping off-hand while holding a two-handed weapon, unequip weapon
        if (slot == WearSlot.OFF_HAND && player.equippedWeapon()?.template?.twoHanded == true) {
            player.equipped.remove(WearSlot.WEAPON.slotId)?.let { player.inventory.add(it) }
        }

        // Resolve target slot: prefer an empty slot for multi-slot rings/wrists before replacing the primary slot
        val candidates = WearSlot.candidateSlotKeys(slot)
        val targetSlotKey = candidates.firstOrNull { !player.equipped.containsKey(it) } ?: candidates.first()

        player.inventory.removeAt(idx)
        player.equipped.put(targetSlotKey, item)?.let { previous ->
            player.inventory.add(previous)
        }
        if (template.itemType == com.mudreimagined.features.items.ItemType.LIGHT) {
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
        player.title = PlayerCharacter.computeClassTitle(player.level, player.charClass)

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
                        wornSlot = WearSlot.resolveSlotDisplayName(slot)
                        weight = item.totalWeight()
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
                        weight = item.totalWeight()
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

            val liveMoveCooldownMs = if (player.movementReadyAtMs > System.currentTimeMillis() && player.lastMovementCooldownMs > 0L) {
                player.lastMovementCooldownMs
            } else {
                com.mudreimagined.features.world.tick.MovementSpeedCalculator().calculateCooldownMs(
                    agility = stats.agility,
                    encumbrancePercent = encumPct,
                    modifiers = com.mudreimagined.features.world.tick.MovementSpeedCalculator.resolveModifiers(player),
                )
            }
            movementCooldownMs = liveMoveCooldownMs
            movementReadyAtEpochMs = player.movementReadyAtMs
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

    companion object {
        const val SPAWN_ROOM_ID = "1/1382"
        const val SPAWN_MAP_ID = 1
        const val SPAWN_ROOM_NUMBER = 1382
        private const val DEFAULT_CHARACTER_NAME = "Adventurer"
        private const val CHARACTER_NAME_LABEL = "Character name"
        private const val DEFAULT_RACE_ID = 1
        private const val DEFAULT_CLASS_ID = 6
        private const val STARTING_LEVEL = 1
        private const val STARTING_LIVES = 9
        private const val STARTING_COPPER = 150L
        private const val LAWFUL_EVIL_POINTS = -51
        private const val COPPER_CURRENCY_KEY = "copper"
    }
}
