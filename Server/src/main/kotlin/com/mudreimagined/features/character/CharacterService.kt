package com.mudreimagined.features.character

import com.mudreimagined.features.authentication.ProfanityFilter
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.WearSlot
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.features.realm.RealmCatalogRepository
import com.mudreimagined.protocol.CharacterStateEvent
import com.mudreimagined.protocol.accumulatedStatProto
import com.mudreimagined.protocol.activeBuffProto
import com.mudreimagined.protocol.characterStateEvent
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.inventoryItemProto
import com.mudreimagined.protocol.spellSummaryProto
import com.mudreimagined.shared.bus.MessageBus
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

interface CharacterService {
    fun getOrCreateCharacter(sessionId: String): PlayerCharacter
    fun getCharacter(sessionId: String): PlayerCharacter?
    fun findByName(name: String): PlayerCharacter?
    fun findByPersistedPlayerId(playerId: UUID): PlayerCharacter?
    fun rebindSession(oldSessionId: String, newSessionId: String): PlayerCharacter?
    fun allCharacters(): List<PlayerCharacter>
    fun charactersInRealm(realmId: Int): List<PlayerCharacter>
    fun charactersInRoom(roomId: String, realmId: Int? = null): List<PlayerCharacter>
    fun createOrReroll(
        sessionId: String,
        name: String,
        raceId: Int,
        classId: Int,
        lawful: Boolean,
        customStats: PrimaryStats? = null,
        appearance: CharacterAppearance = CharacterAppearance(),
        accountId: UUID? = null,
        firstName: String? = null,
        lastName: String? = null,
        realmId: Int = RealmCatalogRepository.REALM_ID_SILVERMERE,
    ): PlayerCharacter
    fun loadExistingCharacter(
        sessionId: String,
        accountId: UUID,
        playerId: UUID,
    ): Result<PlayerCharacter>
    fun validateStatAllocation(race: RaceDefinition, stats: PrimaryStats): Result<Int>
    fun equipItem(player: PlayerCharacter, query: String): Result<ItemInstance> =
        equipItem(player, query, preferredSlotKey = null)
    fun equipItem(player: PlayerCharacter, query: String, preferredSlotKey: String?): Result<ItemInstance>
    fun unequipItem(player: PlayerCharacter, query: String): Result<ItemInstance>
    fun useItem(player: PlayerCharacter, query: String): Result<String>
    fun trainLevelUp(player: PlayerCharacter): Result<String>
    fun persistPlayerState(player: PlayerCharacter) {}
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
    private val realmCatalog: RealmCatalogRepository? = null,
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

    override fun findByPersistedPlayerId(playerId: UUID): PlayerCharacter? =
        sessions.values.firstOrNull { it.persistedPlayerId == playerId }

    override fun rebindSession(oldSessionId: String, newSessionId: String): PlayerCharacter? {
        val existing = sessions.remove(oldSessionId) ?: return null
        existing.sessionId = newSessionId
        existing.isLinkdead = false
        existing.linkdeadSinceEpochMs = 0L
        sessions[newSessionId] = existing
        return existing
    }

    override fun allCharacters(): List<PlayerCharacter> = sessions.values.toList()

    override fun charactersInRealm(realmId: Int): List<PlayerCharacter> =
        sessions.values.filter { it.realmId == realmId }

    override fun charactersInRoom(roomId: String, realmId: Int?): List<PlayerCharacter> =
        sessions.values.filter { it.roomId == roomId && (realmId == null || it.realmId == realmId) }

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
        val spentCp = calculateTotalStatCpCost(race, stats)
        if (spentCp > race.baseCp) {
            return Result.failure(
                IllegalArgumentException(
                    "Allocated $spentCp CP exceeds ${race.name} creation pool of ${race.baseCp} CP.",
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
        accountId: UUID?,
        firstName: String?,
        lastName: String?,
        realmId: Int,
    ): PlayerCharacter {
        val cleanFirst = firstName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanLast = lastName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanName = when {
            cleanFirst != null && cleanLast != null -> "$cleanFirst $cleanLast"
            cleanFirst != null -> cleanFirst
            else -> name.trim().takeIf { it.isNotEmpty() } ?: DEFAULT_CHARACTER_NAME
        }

        if (cleanFirst != null) {
            profanityFilter?.validateName(cleanFirst, FIRST_NAME_LABEL)?.getOrThrow()
        }
        if (cleanLast != null) {
            profanityFilter?.validateName(cleanLast, LAST_NAME_LABEL)?.getOrThrow()
        }
        profanityFilter?.validateName(cleanName, CHARACTER_NAME_LABEL)?.getOrThrow()

        val resolvedRealm = realmCatalog?.getRealm(realmId)
            ?: realmCatalog?.getRealm(RealmCatalogRepository.REALM_ID_SILVERMERE)
            ?: RealmCatalogRepository.INITIAL_REALMS.firstOrNull { it.id == realmId }
            ?: RealmCatalogRepository.INITIAL_REALMS.first()

        val created = buildCharacter(
            sessionId = sessionId,
            name = cleanName,
            raceId = raceId,
            classId = classId,
            lawful = lawful,
            customStats = customStats,
            appearance = appearance,
            accountId = accountId,
            realmId = resolvedRealm.id,
            realmName = resolvedRealm.name,
            realmSchema = resolvedRealm.schemaName,
        )
        // Newly created and rerolled characters always start in Newhaven (1/2140), completely naked.
        created.roomId = SPAWN_ROOM_ID

        if (accountId != null && playerRepository != null) {
            persistNewCharacter(created, accountId, cleanFirst, cleanLast, resolvedRealm.id)
        }

        sessions[sessionId] = created
        return created
    }

    /**
     * Loads an existing persisted character owned by [accountId] into the active session,
     * restoring its saved stats, level, room, and permanently assigned realm.
     */
    override fun loadExistingCharacter(
        sessionId: String,
        accountId: UUID,
        playerId: UUID,
    ): Result<PlayerCharacter> {
        val repo = playerRepository
            ?: return Result.failure(IllegalStateException("Character persistence is not configured."))
        val persisted = repo.findById(playerId)
            ?: return Result.failure(IllegalArgumentException("Character #$playerId was not found."))
        if (persisted.accountId != accountId) {
            return Result.failure(IllegalArgumentException("Character #$playerId does not belong to this account."))
        }

        val race = catalog.getRace(persisted.raceId) ?: catalog.getRace(DEFAULT_RACE_ID)!!
        val charClass = catalog.getClass(persisted.classId) ?: catalog.getClass(DEFAULT_CLASS_ID)!!
        val stats = PrimaryStats(
            strength = persisted.stats[PrimaryStats.KEY_STRENGTH] ?: race.minStats.strength,
            intellect = persisted.stats[PrimaryStats.KEY_INTELLECT] ?: race.minStats.intellect,
            willpower = persisted.stats[PrimaryStats.KEY_WILLPOWER] ?: race.minStats.willpower,
            agility = persisted.stats[PrimaryStats.KEY_AGILITY] ?: race.minStats.agility,
            health = persisted.stats[PrimaryStats.KEY_HEALTH] ?: race.minStats.health,
            charm = persisted.stats[PrimaryStats.KEY_CHARM] ?: race.minStats.charm,
        )
        val fullName = if (persisted.lastName.isBlank()) {
            persisted.firstName
        } else {
            "${persisted.firstName} ${persisted.lastName}"
        }.ifBlank { DEFAULT_CHARACTER_NAME }

        val assignedRealm = realmCatalog?.findPlayerRealm(playerId)
            ?: realmCatalog?.getRealm(RealmCatalogRepository.REALM_ID_SILVERMERE)
            ?: RealmCatalogRepository.INITIAL_REALMS.first()

        val maxHp = persisted.hpRollSum.coerceAtLeast(CharacterFormulas.calculateStartingHp(stats.health, race, charClass))
        val curHp = persisted.currentHp.coerceIn(1, maxHp)
        val maxMana = persisted.maxMana.coerceAtLeast(CharacterFormulas.calculateMaxMana(persisted.level, charClass))
        val curMana = persisted.currentMana.coerceIn(0, maxMana)
        val roomId = "${persisted.mapId}/${persisted.roomId}"

        val loaded = PlayerCharacter(
            sessionId = sessionId,
            name = fullName,
            race = race,
            charClass = charClass,
            baseStats = stats,
            level = persisted.level.coerceAtLeast(STARTING_LEVEL),
            experience = persisted.experience.coerceAtLeast(0L),
            lives = persisted.lives.coerceAtLeast(1),
            characterPoints = persisted.characterPoints.coerceAtLeast(0),
            currentHp = curHp,
            maxHp = maxHp,
            currentMana = curMana,
            maxMana = maxMana,
            evilPoints = persisted.alignment.toInt(),
            isLawful = persisted.minEvilPoints < 0,
            totalCopper = persisted.currencies[COPPER_CURRENCY_KEY] ?: STARTING_COPPER,
            roomId = roomId,
            deathRoomId = SPAWN_ROOM_ID,
            appearance = CharacterAppearance.fromCharacteristicsMap(persisted.characteristics),
            accountId = persisted.accountId,
            persistedPlayerId = persisted.id,
            realmId = assignedRealm.id,
            realmName = assignedRealm.name,
            realmSchema = assignedRealm.schemaName,
        )
        loaded.kills = persisted.kills
        loaded.knownSpellIds.addAll(persisted.knownSpellIds)
        if (loaded.knownSpellIds.isEmpty()) {
            for (spell in spellCatalog.getStarterSpellsForSchool(charClass.magerySchool)) {
                loaded.knownSpellIds.add(spell.id)
            }
        }
        for (savedItem in persisted.inventoryItems) {
            val inst = itemCatalog.createInstance(savedItem.itemTemplateId) ?: continue
            inst.remainingUses = savedItem.usesLeft
            val slotKey = savedItem.wornSlot?.trim()?.takeIf { it.isNotEmpty() }
            if (slotKey != null && !loaded.equipped.containsKey(slotKey)) {
                loaded.equipped[slotKey] = inst
            } else {
                loaded.inventory.add(inst)
            }
        }

        sessions[sessionId] = loaded
        return Result.success(loaded)
    }

    /**
     * Attempts to persist a newly created character via [PlayerRepository] and bind it permanently
     * to [realmId] via [RealmCatalogRepository], gracefully falling back to in-memory play if unavailable.
     */
    private fun persistNewCharacter(
        player: PlayerCharacter,
        accountId: UUID,
        explicitFirstName: String? = null,
        explicitLastName: String? = null,
        realmId: Int = RealmCatalogRepository.REALM_ID_SILVERMERE,
    ) {
        val repo = playerRepository ?: return
        val nameParts = player.name.trim().split(Regex("\\s+"), limit = 2)
        val firstName = explicitFirstName ?: nameParts.first()
        val lastName = explicitLastName ?: (if (nameParts.size > 1) nameParts[1] else "")
        val (mapId, roomNum) = parseRoomId(player.roomId)

        val persisted = PersistedPlayer(
            id = UUID.randomUUID(),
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

        runCatching { repo.createPlayer(persisted, realmId) }
            .getOrNull()
            ?.getOrNull()
            ?.let { saved ->
                player.persistedPlayerId = saved.id
                realmCatalog?.assignPlayerToRealm(saved.id, accountId, realmId)
                // Persist starter gear and items_initialized marker immediately
                persistPlayerState(player)
            }
    }

    override fun persistPlayerState(player: PlayerCharacter) {
        val repo = playerRepository ?: return
        val playerId = player.persistedPlayerId ?: return
        val (mapId, roomNum) = parseRoomId(player.roomId)

        val items = mutableListOf<PersistedInventoryItem>()
        for ((slotKey, inst) in player.equipped) {
            items.add(
                PersistedInventoryItem(
                    itemTemplateId = inst.template.id,
                    usesLeft = inst.remainingUses,
                    wornSlot = slotKey,
                ),
            )
        }
        for (inst in player.inventory) {
            items.add(
                PersistedInventoryItem(
                    itemTemplateId = inst.template.id,
                    usesLeft = inst.remainingUses,
                    wornSlot = null,
                ),
            )
        }

        val update = PlayerRuntimeStateUpdate(
            playerId = playerId,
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
            kills = player.kills,
            pvpDeaths = 0,
            pvpScore = 0,
            totalCopper = player.totalCopper,
            stats = player.baseStats.toStatsMap(),
            knownSpellIds = player.knownSpellIds.toSet(),
            inventoryItems = items,
        )

        runCatching {
            repo.savePlayerRuntimeState(update, realmSchema = player.realmSchema)
        }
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
        accountId: UUID? = null,
        realmId: Int = RealmCatalogRepository.REALM_ID_SILVERMERE,
        realmName: String = PlayerCharacter.DEFAULT_REALM_NAME,
        realmSchema: String = com.mudreimagined.features.realm.RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA,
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
            realmId = realmId,
            realmName = realmName,
            realmSchema = realmSchema,
        )

        // New characters start completely naked with empty inventory, no equipment, and 0 copper
        // (matching MajorMUD reference CharacterCreation.cs: Map 1, Room 2140, Copper = 0).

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
    override fun equipItem(player: PlayerCharacter, query: String, preferredSlotKey: String?): Result<ItemInstance> {
        val q = query.trim().lowercase()
        val idx = player.inventory.indexOfFirst { it.template.name.equals(q, ignoreCase = true) }
            .takeIf { it >= 0 }
            ?: player.inventory.indexOfFirst { it.template.name.contains(q, ignoreCase = true) }
        if (idx < 0) return Result.failure(IllegalArgumentException("You don't seem to be carrying '$query'."))

        val item = player.inventory[idx]
        val template = item.template
        val slot = template.wearSlot
            ?: return Result.failure(IllegalArgumentException("You cannot equip ${template.name}."))

        // Enforce explicit class restriction
        val namedByClass = player.charClass.id in template.allowedClassIds
        if (template.allowedClassIds.isNotEmpty() && !namedByClass) {
            return Result.failure(
                IllegalArgumentException("Your class (${player.charClass.name}) cannot equip ${template.name}."),
            )
        }

        // Enforce explicit race restriction
        val namedByRace = player.race.id in template.allowedRaceIds
        if (template.allowedRaceIds.isNotEmpty() && !namedByRace) {
            return Result.failure(
                IllegalArgumentException("Your race (${player.race.name}) cannot equip ${template.name}."),
            )
        }

        // Unless explicitly granted by class/race list, enforce class armour weight cap & weapon proficiency
        if (!namedByClass && !namedByRace) {
            if (template.armorType > 0 &&
                player.charClass.maxArmorType > 0 &&
                template.armorType > player.charClass.maxArmorType
            ) {
                val armorName = template.resolvedArmorType().ifEmpty { "that" }
                return Result.failure(
                    IllegalArgumentException("Your class (${player.charClass.name}) cannot wear $armorName armor."),
                )
            }

            if ((template.itemType == com.mudreimagined.features.items.ItemType.WEAPON ||
                    template.itemType == com.mudreimagined.features.items.ItemType.EDGED) &&
                !canClassUseWeapon(player.charClass.weaponTypeCode, template)
            ) {
                val weaponName = template.resolvedWeaponType().ifEmpty { "that type of" }
                return Result.failure(
                    IllegalArgumentException("Your class (${player.charClass.name}) cannot wield $weaponName weapons."),
                )
            }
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

        // If equipping a two-handed weapon, unequip off-hand (and extinguish if lit)
        if (template.twoHanded) {
            player.equipped.remove(WearSlot.OFF_HAND.slotId)?.let { offHand ->
                offHand.isLit = false
                player.inventory.add(offHand)
            }
        }
        // Block equipping an off-hand item while a two-handed weapon is equipped
        val currentWeapon = player.equippedWeapon()
        if (slot == WearSlot.OFF_HAND && currentWeapon?.template?.twoHanded == true) {
            return Result.failure(
                IllegalArgumentException(
                    "You cannot equip ${template.name} in your off-hand while wielding ${currentWeapon.template.name}. Remove it first.",
                ),
            )
        }

        // Resolve target slot: honor explicit side (left/right wrist or finger) when requested,
        // otherwise prefer an empty slot for multi-slot rings/wrists before replacing the primary slot.
        val candidates = WearSlot.candidateSlotKeys(slot)
        val normalizedPref = preferredSlotKey?.trim()?.lowercase()?.let { pref ->
            when {
                pref in candidates -> pref
                pref == "left" && slot == WearSlot.WRIST -> WearSlot.SLOT_WRIST_LEFT
                pref == "right" && slot == WearSlot.WRIST -> WearSlot.SLOT_WRIST_RIGHT
                pref == "left" && slot == WearSlot.FINGER -> WearSlot.SLOT_FINGER_LEFT
                pref == "right" && slot == WearSlot.FINGER -> WearSlot.SLOT_FINGER_RIGHT
                else -> null
            }
        }
        val targetSlotKey = normalizedPref
            ?: candidates.firstOrNull { !player.equipped.containsKey(it) }
            ?: candidates.first()

        player.inventory.removeAt(idx)
        player.equipped.put(targetSlotKey, item)?.let { previous ->
            player.inventory.add(previous)
        }
        if (template.itemType == com.mudreimagined.features.items.ItemType.LIGHT) {
            item.isLit = true
        }
        persistPlayerState(player)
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
        persistPlayerState(player)
        return Result.success(removed)
    }

    override fun useItem(player: PlayerCharacter, query: String): Result<String> {
        val q = query.trim().lowercase()
        // Check equipped light sources first if the player tries to 'use' a torch/lantern they're already holding
        val equippedLight = player.equipped.values.firstOrNull {
            it.template.itemType == com.mudreimagined.features.items.ItemType.LIGHT &&
                (it.template.name.equals(q, ignoreCase = true) || it.template.name.contains(q, ignoreCase = true))
        }
        if (equippedLight != null) {
            if (equippedLight.isLit) {
                return Result.failure(IllegalArgumentException("You're already using that item."))
            }
            equippedLight.isLit = true
            persistPlayerState(player)
            return Result.success("You light your ${equippedLight.template.name}.")
        }

        val idx = player.inventory.indexOfFirst { it.template.name.equals(q, ignoreCase = true) }
            .takeIf { it >= 0 }
            ?: player.inventory.indexOfFirst { it.template.name.contains(q, ignoreCase = true) }
        if (idx < 0) return Result.failure(IllegalArgumentException("You don't have '$query' to use."))

        val item = player.inventory[idx]
        val tmpl = item.template

        if (tmpl.itemType == com.mudreimagined.features.items.ItemType.LIGHT) {
            if (item.isLit) {
                return Result.failure(IllegalArgumentException("You're already using that item."))
            }
            item.isLit = true
            persistPlayerState(player)
            return Result.success("You light your ${tmpl.name}.")
        }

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
        persistPlayerState(player)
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
                        description = item.template.description
                        accuracy = item.template.accuracy
                        strReq = item.template.strReq
                        twoHanded = item.template.twoHanded
                        remainingUses = item.remainingUses
                        maxUses = item.template.maxUses
                        isLit = item.isLit
                        requirements.addAll(formatItemRequirements(item.template, catalog))
                        weaponType = item.template.resolvedWeaponType()
                        armorType = item.template.resolvedArmorType()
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
                        description = item.template.description
                        accuracy = item.template.accuracy
                        strReq = item.template.strReq
                        twoHanded = item.template.twoHanded
                        remainingUses = item.remainingUses
                        maxUses = item.template.maxUses
                        isLit = item.isLit
                        requirements.addAll(formatItemRequirements(item.template, catalog))
                        weaponType = item.template.resolvedWeaponType()
                        armorType = item.template.resolvedArmorType()
                    }
                },
            )

            knownSpells.addAll(
                player.knownSpellIds.mapNotNull { spellCatalog.getById(it) }.map { spell ->
                    val isBuff = spell.effectKind.name.startsWith("BUFF_")
                    val effectiveTicks = if (isBuff) spell.durationTicks.coerceAtLeast(10) else spell.durationTicks
                    spellSummaryProto {
                        spellId = spell.id
                        shortName = spell.shortName
                        name = spell.name
                        manaCost = spell.manaCost
                        targetType = spell.targetType.name
                        effectKind = spell.effectKind.name
                        durationSeconds = effectiveTicks * com.mudreimagined.features.magic.ActiveSpellEffect.SECONDS_PER_MEDIUM_TICK
                        minLevel = spell.minLevel
                        levelCap = spell.levelCap
                        isPartyWide = spell.targetType.name.contains("PARTY") ||
                            (spell.targetType.name.contains("BENEFICIAL") && spell.targetType.name.contains("AOE"))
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
            realmId = player.realmId
            realmName = player.realmName
            isLoggingOut = player.isLoggingOut
            logoutDurationMs = if (player.isLoggingOut) PlayerCharacter.LOGOUT_CHANNEL_DURATION_MS else 0L
            logoutReadyAtEpochMs = if (player.isLoggingOut) player.logoutReadyAtMs else 0L
            combatCooldownReadyAtEpochMs = if (player.lastCombatEpochMs > 0L) {
                player.lastCombatEpochMs + PlayerCharacter.COMBAT_LOGOUT_COOLDOWN_MS
            } else {
                0L
            }
            gearStats.addAll(
                CharacterStatAccumulator.computeGearOnlyStats(player).map { s ->
                    accumulatedStatProto {
                        label = s.label
                        value = s.value
                        category = s.category
                        isPercent = s.isPercent
                    }
                },
            )
            totalAbilityBonuses.addAll(
                CharacterStatAccumulator.computeTotalAbilityBonuses(player).map { s ->
                    accumulatedStatProto {
                        label = s.label
                        value = s.value
                        category = s.category
                        isPercent = s.isPercent
                    }
                },
            )
            manaRegenPerTick = CharacterFormulas.calculateNaturalManaRegen(player.level, stats, player.charClass)
        }
    }

    override suspend fun publishState(player: PlayerCharacter) {
        persistPlayerState(player)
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
        const val SPAWN_ROOM_ID = "1/2140"
        const val SPAWN_MAP_ID = 1
        const val SPAWN_ROOM_NUMBER = 2140
        private const val DEFAULT_CHARACTER_NAME = "Adventurer"
        private const val CHARACTER_NAME_LABEL = "Character name"
        private const val FIRST_NAME_LABEL = "First name"
        private const val LAST_NAME_LABEL = "Last name"
        private const val DEFAULT_RACE_ID = 1
        private const val DEFAULT_CLASS_ID = 6
        private const val STARTING_LEVEL = 1
        private const val STARTING_LIVES = 9
        private const val STARTING_COPPER = 0L
        private const val LAWFUL_EVIL_POINTS = -51
        private const val COPPER_CURRENCY_KEY = "copper"

        /**
         * Progressive CP cost for the 1-based [pointNumber] above racial base:
         * points 1..10 cost 1 CP each, 11..20 cost 2 CP each, 21..30 cost 3 CP each, etc.
         */
        fun pointCpCost(pointNumber: Int): Int =
            if (pointNumber <= 0) 0 else ((pointNumber - 1) / 10) + 1

        /**
         * Total CP required to raise a single stat from [raceMin] to [statValue].
         */
        fun calculateStatCpCost(statValue: Int, raceMin: Int): Int {
            val above = statValue - raceMin
            if (above <= 0) return 0
            var total = 0
            for (i in 1..above) {
                total += pointCpCost(i)
            }
            return total
        }

        /**
         * Incremental CP cost to raise a single stat from [currentValue] by [delta] points above [raceMin].
         */
        fun calculateStatIncrementCpCost(currentValue: Int, raceMin: Int, delta: Int): Int {
            if (delta <= 0) return 0
            return calculateStatCpCost(currentValue + delta, raceMin) - calculateStatCpCost(currentValue, raceMin)
        }

        /**
         * Total CP spent across all 6 primary attributes above [race]'s racial minimums.
         */
        fun calculateTotalStatCpCost(race: RaceDefinition, stats: PrimaryStats): Int =
            calculateStatCpCost(stats.strength, race.minStats.strength) +
                calculateStatCpCost(stats.intellect, race.minStats.intellect) +
                calculateStatCpCost(stats.willpower, race.minStats.willpower) +
                calculateStatCpCost(stats.agility, race.minStats.agility) +
                calculateStatCpCost(stats.health, race.minStats.health) +
                calculateStatCpCost(stats.charm, race.minStats.charm)

        fun formatItemRequirements(
            template: com.mudreimagined.features.items.ItemTemplate,
            catalog: CharacterCatalogRepository? = null,
        ): List<String> {
            val reqs = mutableListOf<String>()
            if (template.strReq > 0) {
                reqs += "Strength ${template.strReq}"
            }
            if (template.allowedClassIds.isNotEmpty()) {
                val names = template.allowedClassIds.sorted().map { id ->
                    catalog?.getClass(id)?.name?.trim()?.ifEmpty { null } ?: "Class #$id"
                }
                reqs += "Class: ${names.joinToString(", ")}"
            }
            if (template.allowedRaceIds.isNotEmpty()) {
                val names = template.allowedRaceIds.sorted().map { id ->
                    catalog?.getRace(id)?.name?.trim()?.ifEmpty { null } ?: "Race #$id"
                }
                reqs += "Race: ${names.joinToString(", ")}"
            }
            return reqs
        }

        /**
         * Evaluates whether a class with MajorMUD weapon proficiency [classWeaponTypeCode] can wield [template].
         * Codes: `4` = One-Handed Weapons (1H Blunt / 1H Sharp), `7` = Blunt Weapons (1H / 2H Blunt),
         * `8` = All Weapons, `9` = Staff & Dagger.
         */
        fun canClassUseWeapon(
            classWeaponTypeCode: Int,
            template: com.mudreimagined.features.items.ItemTemplate,
        ): Boolean {
            val wt = template.resolvedWeaponType()
            return when (classWeaponTypeCode) {
                8, 0 -> true
                4 -> !template.twoHanded && (wt == "1H Blunt" || wt == "1H Sharp" || wt.isEmpty())
                7 -> wt == "1H Blunt" || wt == "2H Blunt"
                9 -> template.name.contains("staff", ignoreCase = true) ||
                    template.name.contains("dagger", ignoreCase = true)
                else -> true
            }
        }
    }
}
