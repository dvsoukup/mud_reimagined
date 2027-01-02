package com.mudreimagined.features.almanac

import com.mudreimagined.features.character.CharacterCatalogRepository
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemTemplate
import com.mudreimagined.features.items.ItemType
import com.mudreimagined.features.items.WeaponStyle
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.features.magic.SpellDefinition
import com.mudreimagined.features.magic.SpellTargetType
import com.mudreimagined.features.monsters.MobType
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.AlmanacEntryProto
import com.mudreimagined.protocol.AlmanacSearchRequest
import com.mudreimagined.protocol.AlmanacSearchResponse
import com.mudreimagined.protocol.almanacEntryProto
import com.mudreimagined.protocol.almanacSearchResponse
import com.mudreimagined.shared.database.DataSourceProvider
import org.slf4j.LoggerFactory
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Domain service powering F-025 Content Almanac queries across items, rooms, monsters, and spells.
 */
interface AlmanacService {
    /**
     * Searches, filters, sorts, and paginates catalog items.
     */
    fun searchItems(query: AlmanacQuery): AlmanacPage<AlmanacItemSummary>

    /**
     * Searches, filters, sorts, and paginates world rooms.
     */
    fun searchRooms(query: AlmanacQuery): AlmanacPage<AlmanacRoomSummary>

    /**
     * Searches, filters, sorts, and paginates realm monsters.
     */
    fun searchMonsters(query: AlmanacQuery): AlmanacPage<AlmanacMonsterSummary>

    /**
     * Searches, filters, sorts, and paginates castable spells.
     */
    fun searchSpells(query: AlmanacQuery): AlmanacPage<AlmanacSpellSummary>

    /**
     * Executes a Protobuf [AlmanacSearchRequest] and maps the paginated results into [AlmanacSearchResponse].
     */
    fun searchProto(request: AlmanacSearchRequest): AlmanacSearchResponse
}

/**
 * Default [AlmanacService] aggregating data from [ItemCatalogRepository], [WorldRepository],
 * [SpellCatalogRepository], and optionally `content.monsters` when a [DataSourceProvider] is available.
 */
class DefaultAlmanacService(
    private val itemCatalog: ItemCatalogRepository,
    private val worldRepository: WorldRepository,
    private val spellCatalog: SpellCatalogRepository,
    private val dataSourceProvider: DataSourceProvider? = null,
    private val characterCatalog: CharacterCatalogRepository? = null,
) : AlmanacService {

    private val cachedDatabaseMonsters: List<AlmanacMonsterSummary> by lazy { loadMonstersFromDatabase() }
    private val cachedSpellAbilities: Map<Int, List<Pair<Int, Int>>> by lazy { loadSpellAbilitiesFromDatabase() }
    private val cachedDatabaseRooms: List<AlmanacRoomSummary> by lazy { loadRoomsFromDatabase() }

    override fun searchItems(query: AlmanacQuery): AlmanacPage<AlmanacItemSummary> {
        val searchTerm = query.query.trim()
        val filterType = query.filterType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val filtered = itemCatalog.allItems()
            .asSequence()
            .map { toItemSummary(it) }
            .filter { item -> matchesItemName(searchTerm, item.name) }
            .filter { item ->
                filterType == null ||
                    item.itemType.lowercase() == filterType ||
                    item.wearSlot.lowercase() == filterType
            }
            .filter { item -> matchesLevelBounds(item.level, query.minLevel, query.maxLevel) }
            .toList()

        val sorted = sortItems(filtered, query.sortBy, query.sortDir)
        return paginate(sorted, query.page, query.pageSize)
    }

    override fun searchRooms(query: AlmanacQuery): AlmanacPage<AlmanacRoomSummary> {
        val searchTerm = query.query.trim()
        val filterType = query.filterType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val allRooms = buildRoomCatalog()
        val filtered = allRooms
            .asSequence()
            .filter { room ->
                matchesSearch(
                    searchTerm,
                    room.name,
                    room.roomId,
                    room.biome,
                    room.mapNumber.toString(),
                    resolveMapDisplayName(room.mapNumber),
                )
            }
            .filter { room ->
                filterType == null ||
                    room.biome.lowercase() == filterType ||
                    room.mapNumber.toString() == filterType ||
                    resolveMapDisplayName(room.mapNumber).lowercase().contains(filterType)
            }
            .filter { room -> matchesLevelBounds(room.recommendedLevel, query.minLevel, query.maxLevel) }
            .toList()

        val sorted = sortRooms(filtered, query.sortBy, query.sortDir)
        return paginate(sorted, query.page, query.pageSize)
    }

    override fun searchMonsters(query: AlmanacQuery): AlmanacPage<AlmanacMonsterSummary> {
        val searchTerm = query.query.trim()
        val filterType = query.filterType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val catalog = buildMonsterCatalog()
        val filtered = catalog
            .asSequence()
            .filter { mob ->
                matchesSearch(searchTerm, mob.name, mob.mobType, mob.sampleRoomId, mob.entityId.toString())
            }
            .filter { mob ->
                when (filterType) {
                    null -> true
                    FILTER_HOSTILE -> mob.hostile
                    FILTER_PEACEFUL -> !mob.hostile
                    FILTER_BOSS -> mob.isBoss
                    FILTER_ELITE -> mob.isElite
                    else -> mob.mobType.lowercase() == filterType || mob.mapNumber.toString() == filterType
                }
            }
            .filter { mob -> matchesLevelBounds(mob.level, query.minLevel, query.maxLevel) }
            .toList()

        val sorted = sortMonsters(filtered, query.sortBy, query.sortDir)
        return paginate(sorted, query.page, query.pageSize)
    }

    override fun searchSpells(query: AlmanacQuery): AlmanacPage<AlmanacSpellSummary> {
        val searchTerm = query.query.trim()
        val filterType = query.filterType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val exactOnly = filterType == "exact"

        val filtered = spellCatalog.allSpells()
            .asSequence()
            .map { toSpellSummary(it) }
            .filter { spell ->
                if (exactOnly && searchTerm.isNotEmpty()) {
                    spell.name.equals(searchTerm, ignoreCase = true) ||
                        spell.shortName.equals(searchTerm, ignoreCase = true)
                } else {
                    matchesSpellName(searchTerm, spell.name, spell.shortName)
                }
            }
            .filter { spell ->
                exactOnly || filterType == null ||
                    spell.school.lowercase() == filterType ||
                    spell.element.lowercase() == filterType ||
                    spell.effectKind.lowercase() == filterType
            }
            .filter { spell -> matchesLevelBounds(spell.minLevel, query.minLevel, query.maxLevel) }
            .toList()

        val sorted = sortSpells(filtered, query.sortBy, query.sortDir)
        return paginate(sorted, query.page, query.pageSize)
    }

    private fun matchesSpellName(searchTerm: String, name: String, shortName: String): Boolean {
        if (searchTerm.isBlank()) return true
        val lowerQuery = searchTerm.trim().lowercase()
        val lowerName = name.lowercase()
        val lowerShort = shortName.lowercase()
        if (lowerName.contains(lowerQuery) || (lowerShort.isNotEmpty() && lowerShort.contains(lowerQuery))) {
            return true
        }
        val tokens = lowerQuery.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        return tokens.size > 1 && tokens.all { lowerName.contains(it) }
    }

    override fun searchProto(request: AlmanacSearchRequest): AlmanacSearchResponse {
        val category = AlmanacCategory.parse(request.category) ?: AlmanacCategory.ITEMS
        val query = AlmanacQuery(
            category = category,
            query = request.query,
            filterType = request.filterType.takeIf { it.isNotBlank() },
            sortBy = AlmanacSortField.parseOrDefault(request.sortBy),
            sortDir = SortDirection.parseOrDefault(request.sortDir),
            minLevel = request.minLevel.takeIf { it > 0 },
            maxLevel = request.maxLevel.takeIf { it > 0 },
            page = if (request.page > 0) request.page else AlmanacQuery.DEFAULT_PAGE,
            pageSize = if (request.pageSize > 0) request.pageSize else AlmanacQuery.DEFAULT_PAGE_SIZE,
        )

        return when (category) {
            AlmanacCategory.ITEMS -> {
                val page = searchItems(query)
                buildSearchResponse(category, query.query, page) { item -> toItemProto(item) }
            }
            AlmanacCategory.ROOMS -> {
                if (request.filterType.equals(FILTER_ROOM_MAP_GROUPS, ignoreCase = true) && query.query.isBlank()) {
                    buildRoomMapGroupsResponse(query)
                } else {
                    val page = searchRooms(query)
                    buildSearchResponse(category, query.query, page) { room -> toRoomProto(room) }
                }
            }
            AlmanacCategory.MONSTERS -> {
                val page = searchMonsters(query)
                buildSearchResponse(category, query.query, page) { mob -> toMonsterProto(mob) }
            }
            AlmanacCategory.SPELLS -> {
                val page = searchSpells(query)
                buildSearchResponse(category, query.query, page) { spell -> toSpellProto(spell) }
            }
        }
    }

    private fun toItemSummary(template: ItemTemplate): AlmanacItemSummary {
        val ac = template.armorClassTenths / TENTHS_DIVISOR
        val dr = template.damageResistTenths / TENTHS_DIVISOR
        val derivedLevel = deriveItemLevel(template)
        val isWeaponLike = template.itemType == ItemType.WEAPON ||
            template.itemType == ItemType.EDGED ||
            template.maxDamage > 0 ||
            template.isRanged
        val styleLabel = if (isWeaponLike && template.weaponStyle != WeaponStyle.UNARMED) {
            template.weaponStyle.wireKey.replaceFirstChar { it.uppercase() }
        } else {
            ""
        }
        val armorTypeLabel = when (template.armorType) {
            in 1..2 -> "Cloth/Leather"
            in 3..6 -> "Chain"
            in 7..8 -> "Scale"
            9 -> "Plate"
            else -> ""
        }
        val teachesName = template.teachesSpellId?.let { id ->
            spellCatalog.getById(id)?.name
        } ?: ""
        val classNames = template.allowedClassIds.sorted().map { id ->
            characterCatalog?.getClass(id)?.name ?: "Class #$id"
        }
        val raceNames = template.allowedRaceIds.sorted().map { id ->
            characterCatalog?.getRace(id)?.name ?: "Race #$id"
        }
        return AlmanacItemSummary(
            id = template.id,
            name = template.name,
            description = template.description,
            itemType = template.itemType.displayName,
            wearSlot = template.wearSlot?.displayName ?: SLOT_NONE,
            level = derivedLevel,
            weight = template.weight,
            priceCopper = template.priceCopper,
            minDamage = template.minDamage,
            maxDamage = template.maxDamage,
            armorClass = ac,
            damageResist = dr,
            strReq = template.strReq,
            isRanged = template.isRanged,
            isJunk = template.isJunk,
            isLoyal = template.isLoyal,
            accuracy = template.accuracy,
            speed = if (isWeaponLike) template.speed else 0,
            twoHanded = template.twoHanded,
            weaponStyle = styleLabel,
            armorType = armorTypeLabel,
            canBackstab = template.canBackstab,
            isNotDroppable = template.isNotDroppable,
            maxUses = template.maxUses,
            lightBonus = template.lightBonus,
            healAmount = template.healAmount,
            manaAmount = template.manaAmount,
            curesPoison = template.curesPoison,
            teachesSpell = teachesName,
            statBonuses = template.statBonuses,
            allowedClasses = classNames,
            allowedRaces = raceNames,
            maxRangeRooms = template.maxRangeRooms,
            ammoType = template.ammoType ?: "",
            containerCapacityWeight = template.containerCapacityWeight,
        )
    }

    private fun deriveItemLevel(template: ItemTemplate): Int {
        if (template.strReq > 0) {
            return (template.strReq / STR_REQ_LEVEL_DIVISOR).coerceAtLeast(MIN_ITEM_LEVEL)
        }
        return when {
            template.priceCopper >= HIGH_TIER_ITEM_COPPER -> HIGH_TIER_ITEM_LEVEL
            template.priceCopper >= MID_TIER_ITEM_COPPER -> MID_TIER_ITEM_LEVEL
            else -> MIN_ITEM_LEVEL
        }
    }

    private fun buildRoomCatalog(): List<AlmanacRoomSummary> =
        if (cachedDatabaseRooms.isNotEmpty()) cachedDatabaseRooms else worldRepository.allRooms().map { toRoomSummary(it) }

    private fun loadRoomsFromDatabase(): List<AlmanacRoomSummary> {
        val ds = dataSourceProvider ?: return emptyList()
        return runCatching {
            val result = mutableListOf<AlmanacRoomSummary>()
            ds.getConnection().use { conn ->
                conn.prepareStatement(
                    """
                    SELECT map_number,
                           room_number,
                           COALESCE(name, '') AS name,
                           COALESCE(light, 0) AS light,
                           COALESCE(shop_number, 0) AS shop_number,
                           COALESCE(perm_npc_id, 0) AS perm_npc_id
                    FROM content.rooms
                    ORDER BY map_number, room_number
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.executeQuery().use { rs ->
                        while (rs.next()) {
                            val mapNum = rs.getInt("map_number")
                            val roomNum = rs.getInt("room_number")
                            val roomId = "$mapNum/$roomNum"
                            val liveRoom = worldRepository.getRoom(roomId)
                            if (liveRoom != null) {
                                result.add(toRoomSummary(liveRoom))
                            } else {
                                val rawName = rs.getString("name").orEmpty().trim()
                                val displayName = rawName.ifEmpty { "Room $roomId" }
                                result.add(
                                    AlmanacRoomSummary(
                                        roomId = roomId,
                                        mapNumber = mapNum,
                                        roomNumber = roomNum,
                                        name = displayName,
                                        biome = inferBiomeFromMapNumber(mapNum),
                                        light = rs.getInt("light"),
                                        shopId = rs.getInt("shop_number"),
                                        npcId = rs.getInt("perm_npc_id"),
                                        exitCount = 0,
                                        monsterCount = 0,
                                        recommendedLevel = 1,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    private fun buildRoomMapGroupsResponse(query: AlmanacQuery): AlmanacSearchResponse {
        val allRooms = buildRoomCatalog()
            .filter { room -> matchesLevelBounds(room.recommendedLevel, query.minLevel, query.maxLevel) }
        val countsByMap = allRooms.groupingBy { it.mapNumber }.eachCount()
        val sortedMaps = countsByMap.keys.sorted()

        return almanacSearchResponse {
            category = AlmanacCategory.ROOMS.name
            this.query = ""
            page = 1
            pageSize = sortedMaps.size.coerceAtLeast(1)
            totalItems = allRooms.size
            totalPages = 1
            entries.addAll(
                sortedMaps.map { mapNum ->
                    val mapName = resolveMapDisplayName(mapNum)
                    val count = countsByMap[mapNum] ?: 0
                    almanacEntryProto {
                        id = "map:$mapNum"
                        category = AlmanacCategory.ROOMS.name
                        name = mapName
                        subtitle = "$count rooms"
                        description = "Map $mapNum — $mapName ($count rooms)"
                        mapNumber = mapNum
                        value = count.toLong()
                        attributes["is_map_group"] = "true"
                        attributes["map_name"] = mapName
                        attributes["room_count"] = count.toString()
                    }
                },
            )
        }
    }

    private fun toRoomSummary(room: RoomData): AlmanacRoomSummary {
        val recommendedLevel = computeRoomRecommendedLevel(room)
        return AlmanacRoomSummary(
            roomId = room.id,
            mapNumber = room.mapNumber,
            roomNumber = room.roomNumber,
            name = room.name,
            biome = room.biome,
            light = room.light,
            shopId = room.shopId,
            npcId = room.npcId,
            exitCount = room.exits.size,
            monsterCount = room.entities.size,
            recommendedLevel = recommendedLevel,
        )
    }

    private fun toSpellSummary(spell: SpellDefinition): AlmanacSpellSummary = AlmanacSpellSummary(
        id = spell.id,
        shortName = spell.shortName,
        name = spell.name,
        school = spell.school.displayName,
        minLevel = spell.minLevel,
        manaCost = spell.manaCost,
        difficulty = spell.difficulty,
        energyCost = spell.energyCost,
        targetType = spell.targetType.name,
        effectKind = spell.effectKind.name,
        element = spell.element.displayName,
        minBase = spell.minBase,
        maxBase = spell.maxBase,
        durationTicks = spell.durationTicks,
        castMessage = spell.castMessage,
        abilities = formatSpellAbilities(spell.id, spell.minBase, spell.maxBase),
    )

    private fun loadSpellAbilitiesFromDatabase(): Map<Int, List<Pair<Int, Int>>> {
        val provider = dataSourceProvider ?: return emptyMap()
        return runCatching {
            val map = mutableMapOf<Int, MutableList<Pair<Int, Int>>>()
            provider.getConnection().use { conn ->
                conn.prepareStatement(
                    """
                    SELECT spell_id, ability_id, COALESCE(ability_value, 0) AS ability_value
                    FROM content.spell_abilities
                    ORDER BY spell_id, slot_index
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.executeQuery().use { rs ->
                        while (rs.next()) {
                            val spellId = rs.getInt("spell_id")
                            val abilId = rs.getInt("ability_id")
                            val abilVal = rs.getInt("ability_value")
                            if (abilId > 0) {
                                map.getOrPut(spellId) { mutableListOf() }.add(abilId to abilVal)
                            }
                        }
                    }
                }
            }
            map
        }.onFailure { ex ->
            logger.warn("Failed to load content.spell_abilities for Almanac", ex)
        }.getOrDefault(emptyMap())
    }

    private fun formatSpellAbilities(spellId: Int, minVal: Int, maxVal: Int): List<String> {
        val rows = cachedSpellAbilities[spellId].orEmpty()
        if (rows.isEmpty()) return emptyList()
        val out = linkedSetOf<String>()
        for ((abilId, rawVal) in rows) {
            val formatted = formatSingleSpellAbility(abilId, rawVal, minVal, maxVal)
            if (formatted != null) out.add(formatted)
        }
        return out.toList()
    }

    private fun formatSingleSpellAbility(abilId: Int, value: Int, minVal: Int, maxVal: Int): String? {
        // Skip internal messages, flags, quest markers, and follow-on/chained spell triggers
        if (abilId in IGNORED_SPELL_ABILITY_IDS) return null

        fun signed(v: Int): String = if (v >= 0) "+$v" else "$v"
        fun rangeText(): String? = when {
            value != 0 -> "$value"
            minVal != 0 && maxVal != 0 && minVal != maxVal -> "$minVal-$maxVal"
            minVal != 0 -> "$minVal"
            maxVal != 0 -> "$maxVal"
            else -> null
        }
        fun withRange(label: String, unit: String = ""): String {
            val r = rangeText() ?: return label
            val suffix = if (unit.isNotEmpty()) " $unit" else ""
            return "$label: $r$suffix"
        }
        fun rangeOrSigned(label: String): String = when {
            value != 0 -> "${signed(value)} $label"
            minVal != 0 && maxVal != 0 && minVal != maxVal -> "$minVal to $maxVal $label"
            minVal != 0 -> "${signed(minVal)} $label"
            maxVal != 0 -> "${signed(maxVal)} $label"
            else -> label
        }

        return when (abilId) {
            1 -> withRange("Damage (Ignores Armor)")
            2 -> rangeOrSigned("AC")
            3 -> rangeOrSigned("Cold Def")
            4 -> rangeOrSigned("Dmg")
            5 -> rangeOrSigned("Fire Def")
            6 -> if (value != 0) "Charm / Enslave (Lvl $value)" else "Charm / Enslave"
            7 -> rangeOrSigned("DR")
            8 -> withRange("Steal HP")
            9 -> "Shadow Stealth"
            10 -> rangeOrSigned("Shield")
            11 -> rangeOrSigned("Energy")
            12 -> "Summon Creature"
            13, 14, 54 -> rangeOrSigned("Light")
            17 -> withRange("Damage (vs Armor)")
            18 -> withRange("Heal", "HP")
            19 -> withRange("Poison")
            20 -> "Cure Poison"
            21 -> "Poison Immunity"
            22, 105, 106 -> rangeOrSigned("Acc")
            23 -> withRange("Kill Undead")
            24 -> rangeOrSigned("Def vs Evil")
            25 -> rangeOrSigned("Def vs Good")
            26 -> "Detect Magic"
            27 -> rangeOrSigned("Stealth")
            34 -> rangeOrSigned("Dodge")
            36 -> rangeOrSigned("MR")
            44 -> rangeOrSigned("INT")
            45 -> rangeOrSigned("WIL")
            46 -> rangeOrSigned("STR")
            47 -> rangeOrSigned("HLT")
            48 -> rangeOrSigned("AGI")
            49 -> rangeOrSigned("CHM")
            51 -> rangeOrSigned("Anti-Magic")
            52 -> rangeOrSigned("Evil in Combat")
            53 -> "Blinding Light"
            57 -> "See Hidden"
            58 -> rangeOrSigned("Crit")
            60 -> "Fear / Flee"
            65 -> rangeOrSigned("Resist Stone")
            66 -> rangeOrSigned("Resist Lightning")
            67 -> if (value != 0) "${signed(value)} Quickness" else "+Quickness"
            68 -> if (value != 0) "${signed(value)} Slowness" else "+Slowness"
            69 -> rangeOrSigned("Mana")
            70 -> rangeOrSigned("Spellcasting")
            71 -> if (value != 0) "Confusion ($value)" else "Confusion"
            72 -> withRange("Damage Shield")
            73 -> "Dispel Magic"
            74 -> if (value != 0) "Hold Person ($value)" else "Hold Person"
            75 -> if (value != 0) "Paralyze ($value)" else "Paralyze"
            76 -> "Mute"
            77 -> rangeOrSigned("Perception")
            79 -> "Magebind"
            81 -> "Freedom"
            82 -> "Curse"
            83 -> "Major Curse"
            84 -> "Remove Curse"
            85 -> "Shatter"
            87 -> rangeOrSigned("Energy Cost")
            88 -> rangeOrSigned("Max HP")
            95 -> "Slay"
            96 -> rangeOrSigned("Encumbrance")
            99 -> rangeOrSigned("DR%")
            104 -> rangeOrSigned("Defence")
            107 -> "Blind"
            122 -> "Remove Spell"
            123 -> rangeOrSigned("HP Regen")
            139 -> "Spell Immunity"
            140, 141 -> "Teleport"
            145 -> rangeOrSigned("Mana Regen")
            147 -> rangeOrSigned("Resist Water")
            150 -> withRange("Heal Mana", "MP")
            153 -> "Terminate Spell"
            159 -> "Kai Bind"
            165 -> rangeOrSigned("Spell Dmg")
            170 -> "Sleep"
            171 -> "Invisibility"
            172 -> "See Invisible"
            173 -> "Scry"
            174 -> withRange("Steal Mana", "MP")
            175 -> withRange("HP to Mana")
            176 -> withRange("Mana to HP")
            178 -> "Shadowform"
            else -> null
        }
    }

    private fun buildMonsterCatalog(): List<AlmanacMonsterSummary> {
        val byKey = LinkedHashMap<String, MonsterAccumulator>()

        for (room in worldRepository.allRooms()) {
            for (entity in room.entities) {
                val key = "${entity.entityId}:${entity.name.lowercase()}"
                val existing = byKey[key]
                if (existing != null) {
                    existing.spawnRoomCount++
                    continue
                }

                val lower = entity.name.lowercase()
                val isBoss = isBossName(lower)
                val isElite = !isBoss && isEliteName(lower)
                val level = computeEntityLevel(room.mapNumber, entity.entityId, lower, isBoss, isElite)
                val maxHp = BASE_MONSTER_HP + level * HP_PER_LEVEL + (abs(entity.entityId) % HP_ENTITY_MOD)
                val ac = BASE_MONSTER_AC + level * AC_PER_LEVEL
                val minDmg = (BASE_MIN_DMG + level).coerceAtLeast(MIN_MONSTER_DAMAGE)
                val maxDmg = BASE_MAX_DMG + level * MAX_DMG_PER_LEVEL
                val exp = BASE_EXP + level * EXP_PER_LEVEL
                val mobType = MobType.infer(entity.name, room.biome).displayName
                val accuracy = 45 + level * 4
                val magicResist = level * 2
                val defaultSwings = if (isBoss || isElite || level >= 8) 2 else 1

                byKey[key] = MonsterAccumulator(
                    summary = AlmanacMonsterSummary(
                        entityId = entity.entityId,
                        name = entity.name,
                        mobType = mobType,
                        level = level,
                        maxHp = maxHp,
                        armorClass = ac,
                        minDamage = minDmg,
                        maxDamage = maxDmg,
                        expReward = exp,
                        hostile = entity.hostile,
                        isBoss = isBoss,
                        isElite = isElite,
                        mapNumber = room.mapNumber,
                        sampleRoomId = room.id,
                        spawnRoomCount = 1,
                        accuracy = accuracy,
                        magicResist = magicResist,
                        swingsPerRound = defaultSwings,
                        undead = mobType.equals("Undead", ignoreCase = true),
                    ),
                    spawnRoomCount = 1,
                )
            }
        }

        val dbById = cachedDatabaseMonsters.associateBy { it.entityId }
        val worldMonsters = byKey.values.map { acc ->
            val base = acc.summary.copy(spawnRoomCount = acc.spawnRoomCount)
            val db = dbById[base.entityId]
            if (db != null) {
                db.copy(
                    mapNumber = base.mapNumber,
                    sampleRoomId = base.sampleRoomId,
                    spawnRoomCount = base.spawnRoomCount,
                )
            } else {
                base
            }
        }
        if (cachedDatabaseMonsters.isEmpty()) {
            return worldMonsters
        }

        // Merge DB monster definitions that are not already represented by room spawns
        val existingIds = worldMonsters.mapTo(HashSet()) { it.entityId }
        val merged = ArrayList<AlmanacMonsterSummary>(worldMonsters.size + cachedDatabaseMonsters.size)
        merged.addAll(worldMonsters)
        for (dbMonster in cachedDatabaseMonsters) {
            if (dbMonster.entityId !in existingIds) {
                merged.add(dbMonster)
            }
        }
        return merged
    }

    private fun loadMonstersFromDatabase(): List<AlmanacMonsterSummary> {
        val provider = dataSourceProvider ?: return emptyList()
        return runCatching {
            provider.getConnection().use { conn ->
                // Load spell metadata from content.spells so monster spells resolve to real names + rich tooltips
                data class DbSpellMeta(
                    val id: Int,
                    val name: String,
                    val shortName: String,
                    val level: Int,
                    val mana: Int,
                    val minValue: Int,
                    val maxValue: Int,
                    val energy: Int,
                    val duration: Int,
                    val target: Int,
                    val description: String,
                )
                val dbSpells = mutableMapOf<Int, DbSpellMeta>()
                runCatching {
                    conn.prepareStatement(
                        """
                        SELECT id, name,
                               COALESCE(short_name, '') AS short_name,
                               COALESCE(level, 0) AS level,
                               COALESCE(mana, 0) AS mana,
                               COALESCE(min_value, 0) AS min_value,
                               COALESCE(max_value, 0) AS max_value,
                               COALESCE(energy, 0) AS energy,
                               COALESCE(duration, 0) AS duration,
                               COALESCE(target, -1) AS target,
                               COALESCE(description, '') AS description
                        FROM content.spells
                        """.trimIndent(),
                    ).use { stmt ->
                        stmt.executeQuery().use { rs ->
                            while (rs.next()) {
                                val sId = rs.getInt("id")
                                val sName = rs.getString("name")?.trim()
                                if (!sName.isNullOrEmpty()) {
                                    dbSpells[sId] = DbSpellMeta(
                                        id = sId,
                                        name = sName,
                                        shortName = rs.getString("short_name")?.trim().orEmpty(),
                                        level = rs.getInt("level"),
                                        mana = rs.getInt("mana"),
                                        minValue = rs.getInt("min_value"),
                                        maxValue = rs.getInt("max_value"),
                                        energy = rs.getInt("energy"),
                                        duration = rs.getInt("duration"),
                                        target = rs.getInt("target"),
                                        description = rs.getString("description")?.trim().orEmpty(),
                                    )
                                }
                            }
                        }
                    }
                }.onFailure { ex -> logger.warn("Failed to load content.spells for monster tooltips", ex) }

                fun resolveSpellName(spellId: Int): String? =
                    spellCatalog.getById(spellId)?.name?.takeIf { it.isNotBlank() }
                        ?: dbSpells[spellId]?.name?.takeIf { it.isNotBlank() }

                fun buildSpellTooltip(spellId: Int): String? {
                    val cat = spellCatalog.getById(spellId)
                    val db = dbSpells[spellId]
                    val name = cat?.name?.takeIf { it.isNotBlank() } ?: db?.name ?: return null
                    val short = cat?.shortName?.takeIf { it.isNotBlank() } ?: db?.shortName.orEmpty()
                    val header = if (short.isNotEmpty()) "$name ($short)" else name
                    val stats = mutableListOf<String>()
                    val lvl = cat?.minLevel?.takeIf { it > 0 } ?: db?.level ?: 0
                    val mana = cat?.manaCost?.takeIf { it > 0 } ?: db?.mana ?: 0
                    val minV = cat?.minBase?.takeIf { it != 0 } ?: db?.minValue ?: 0
                    val maxV = cat?.maxBase?.takeIf { it != 0 } ?: db?.maxValue ?: 0
                    val dur = cat?.durationTicks?.takeIf { it > 0 } ?: db?.duration ?: 0
                    if (cat != null) {
                        stats += cat.school.displayName
                        if (cat.element.name != "NONE") stats += cat.element.name.lowercase().replaceFirstChar { it.uppercase() }
                    }
                    if (lvl > 0) stats += "Lvl $lvl"
                    if (mana > 0) stats += "Mana $mana"
                    if (minV != 0 || maxV != 0) stats += "Power $minV..$maxV"
                    if (dur > 0) stats += "Dur $dur"
                    val abilities = formatSpellAbilities(spellId, minV, maxV)
                    val targetLabel = formatSpellTargetLabel(db?.target, cat?.targetType)
                    val desc = db?.description?.takeIf { it.isNotBlank() }
                        ?: cat?.castMessage?.takeIf { it.isNotBlank() }
                        ?: ""
                    return buildString {
                        append(header)
                        if (stats.isNotEmpty()) {
                            append('\n')
                            append(stats.joinToString(" • "))
                        }
                        if (targetLabel != null) {
                            append("\nTarget: ")
                            append(targetLabel)
                        }
                        if (abilities.isNotEmpty()) {
                            append("\nEffects: ")
                            append(abilities.joinToString(", "))
                        }
                        if (desc.isNotEmpty()) {
                            append('\n')
                            append(desc)
                        }
                        append("\n(Click to view in Spells Almanac)")
                    }
                }

                // Load monster attacks (melee accuracy/damage/energy + in-round combat spells + on-hit procs)
                data class AttackSummary(
                    var bestAccuracy: Int = 0,
                    var minDamage: Int = Int.MAX_VALUE,
                    var maxDamage: Int = 0,
                    var minMeleeEnergy: Int = Int.MAX_VALUE,
                    val combatSpells: LinkedHashSet<String> = linkedSetOf(),
                    val spellTooltips: MutableMap<String, String> = linkedMapOf(),
                )
                val attacksByMonster = mutableMapOf<Int, AttackSummary>()
                runCatching {
                    conn.prepareStatement(
                        """
                        SELECT monster_id,
                               COALESCE(attack_type, 0) AS attack_type,
                               COALESCE(accuracy_spell, 0) AS accuracy_spell,
                               COALESCE(min_hit_cast_percent, 0) AS min_hit,
                               COALESCE(max_hit_cast_level, 0) AS max_hit,
                               COALESCE(energy, 0) AS atk_energy,
                               COALESCE(hit_spell_id, 0) AS hit_spell_id
                        FROM content.monster_attacks
                        ORDER BY monster_id, slot_index
                        """.trimIndent(),
                    ).use { stmt ->
                        stmt.executeQuery().use { rs ->
                            while (rs.next()) {
                                val mobId = rs.getInt("monster_id")
                                val atkType = rs.getInt("attack_type")
                                val accOrSpell = rs.getInt("accuracy_spell")
                                val minHit = rs.getInt("min_hit")
                                val maxHit = rs.getInt("max_hit")
                                val atkEnergy = rs.getInt("atk_energy")
                                val hitSpellId = rs.getInt("hit_spell_id")
                                val summary = attacksByMonster.getOrPut(mobId) { AttackSummary() }
                                when (atkType) {
                                    1 -> { // Melee
                                        if (accOrSpell > summary.bestAccuracy) summary.bestAccuracy = accOrSpell
                                        if (minHit > 0 && minHit < summary.minDamage) summary.minDamage = minHit
                                        if (maxHit > summary.maxDamage) summary.maxDamage = maxHit
                                        if (atkEnergy > 0 && atkEnergy < summary.minMeleeEnergy) summary.minMeleeEnergy = atkEnergy
                                    }
                                    2 -> { // In-round combat spell
                                        if (accOrSpell > 0) {
                                            val sName = resolveSpellName(accOrSpell)
                                            if (sName != null) {
                                                summary.combatSpells.add(sName)
                                                buildSpellTooltip(accOrSpell)?.let { summary.spellTooltips[sName] = it }
                                            }
                                        }
                                    }
                                }
                                if (hitSpellId > 0) {
                                    val procName = resolveSpellName(hitSpellId)
                                    if (procName != null) {
                                        summary.combatSpells.add("$procName::on-hit")
                                        buildSpellTooltip(hitSpellId)?.let { summary.spellTooltips[procName] = it }
                                    }
                                }
                            }
                        }
                    }
                }.onFailure { ex -> logger.warn("Failed to load content.monster_attacks for Almanac", ex) }

                // Load off-round monster spells from content.monster_spells
                val offRoundSpellsByMonster = mutableMapOf<Int, LinkedHashSet<String>>()
                val offRoundTooltipsByMonster = mutableMapOf<Int, MutableMap<String, String>>()
                runCatching {
                    conn.prepareStatement(
                        """
                        SELECT monster_id,
                               COALESCE(spell_id, 0) AS spell_id,
                               COALESCE(cast_percent, 0) AS cast_percent
                        FROM content.monster_spells
                        ORDER BY monster_id, slot_index
                        """.trimIndent(),
                    ).use { stmt ->
                        stmt.executeQuery().use { rs ->
                            while (rs.next()) {
                                val mobId = rs.getInt("monster_id")
                                val spellId = rs.getInt("spell_id")
                                val castPct = rs.getInt("cast_percent")
                                if (spellId > 0) {
                                    val sName = resolveSpellName(spellId)
                                    if (sName != null) {
                                        val entry = if (castPct > 0) "$sName::$castPct%" else sName
                                        offRoundSpellsByMonster.getOrPut(mobId) { linkedSetOf() }.add(entry)
                                        buildSpellTooltip(spellId)?.let {
                                            offRoundTooltipsByMonster.getOrPut(mobId) { linkedMapOf() }[sName] = it
                                        }
                                    }
                                }
                            }
                        }
                    }
                }.onFailure { ex -> logger.warn("Failed to load content.monster_spells for Almanac", ex) }

                val result = mutableListOf<AlmanacMonsterSummary>()
                conn.prepareStatement(
                    """
                    SELECT id, name,
                           COALESCE(hit_points, 20) AS hit_points,
                           COALESCE(ac, 10) AS ac,
                           COALESCE(dr, 0) AS dr,
                           COALESCE(mr, 0) AS mr,
                           COALESCE(energy, 1000) AS energy,
                           COALESCE(hp_regen, 0) AS hp_regen,
                           COALESCE(follow, 0) AS follow_pct,
                           COALESCE(undead, 0) AS undead,
                           COALESCE(exp, 50) AS exp,
                           COALESCE(alignment, 1) AS alignment,
                           COALESCE(death_spell_id, 0) AS death_spell_id,
                           COALESCE(create_spell_id, 0) AS create_spell_id,
                           COALESCE(description, '') AS description
                    FROM content.monsters
                    ORDER BY id
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.executeQuery().use { rs ->
                        while (rs.next()) {
                            val id = rs.getInt("id")
                            val name = rs.getString("name")?.takeIf { it.isNotBlank() } ?: continue
                            val hp = rs.getInt("hit_points").coerceAtLeast(1)
                            val ac = rs.getInt("ac")
                            val dr = rs.getInt("dr")
                            val mr = rs.getInt("mr")
                            val energy = rs.getInt("energy").coerceAtLeast(0)
                            val hpRegen = rs.getInt("hp_regen")
                            val followPct = rs.getInt("follow_pct")
                            val undead = rs.getInt("undead") != 0
                            val exp = rs.getLong("exp").coerceAtLeast(0L)
                            val align = rs.getInt("alignment")
                            val deathSpellId = rs.getInt("death_spell_id")
                            val createSpellId = rs.getInt("create_spell_id")
                            val desc = rs.getString("description") ?: ""

                            val lower = name.lowercase()
                            val isBoss = isBossName(lower)
                            val isElite = !isBoss && isEliteName(lower)
                            val level = ((hp - BASE_MONSTER_HP) / HP_PER_LEVEL).coerceAtLeast(MIN_MONSTER_LEVEL)
                            val atk = attacksByMonster[id]
                            val minDmg = atk?.minDamage?.takeIf { it != Int.MAX_VALUE }
                                ?: (BASE_MIN_DMG + level).coerceAtLeast(MIN_MONSTER_DAMAGE)
                            val maxDmg = atk?.maxDamage?.takeIf { it > 0 }
                                ?: (BASE_MAX_DMG + level * MAX_DMG_PER_LEVEL)
                            val accuracy = atk?.bestAccuracy?.takeIf { it > 0 } ?: (45 + level * 4)
                            val meleeCost = atk?.minMeleeEnergy?.takeIf { it != Int.MAX_VALUE && it > 0 }
                            val swingsPerRound = if (energy > 0 && meleeCost != null) {
                                (energy / meleeCost).coerceIn(1, 10)
                            } else {
                                1
                            }

                            val combatSpells = linkedSetOf<String>()
                            val spellTooltips = linkedMapOf<String, String>()
                            if (atk != null) {
                                combatSpells.addAll(atk.combatSpells)
                                spellTooltips.putAll(atk.spellTooltips)
                            }

                            val offRoundSpells = linkedSetOf<String>()
                            offRoundSpellsByMonster[id]?.let { offRoundSpells.addAll(it) }
                            offRoundTooltipsByMonster[id]?.let { spellTooltips.putAll(it) }
                            if (deathSpellId > 0) {
                                val dName = resolveSpellName(deathSpellId)
                                if (dName != null) {
                                    offRoundSpells.add("$dName::on-death")
                                    buildSpellTooltip(deathSpellId)?.let { spellTooltips[dName] = it }
                                }
                            }
                            if (createSpellId > 0) {
                                val cName = resolveSpellName(createSpellId)
                                if (cName != null) {
                                    offRoundSpells.add("$cName::on-spawn")
                                    buildSpellTooltip(createSpellId)?.let { spellTooltips[cName] = it }
                                }
                            }

                            result.add(
                                AlmanacMonsterSummary(
                                    entityId = id,
                                    name = name,
                                    mobType = if (undead) "Undead" else MobType.infer(name, DEFAULT_BIOME).displayName,
                                    level = level,
                                    maxHp = hp,
                                    armorClass = ac,
                                    minDamage = minDmg,
                                    maxDamage = maxDmg,
                                    expReward = exp,
                                    hostile = align == ALIGNMENT_HOSTILE || align == ALIGNMENT_HOSTILE_ALT,
                                    isBoss = isBoss,
                                    isElite = isElite,
                                    mapNumber = DEFAULT_MAP_NUMBER,
                                    sampleRoomId = "",
                                    spawnRoomCount = 0,
                                    damageResist = dr,
                                    magicResist = mr,
                                    accuracy = accuracy,
                                    swingsPerRound = swingsPerRound,
                                    hpRegen = hpRegen,
                                    followPercent = followPct,
                                    undead = undead,
                                    combatSpells = combatSpells.toList(),
                                    offRoundSpells = offRoundSpells.toList(),
                                    spellTooltips = spellTooltips,
                                    description = desc,
                                ),
                            )
                        }
                    }
                }
                result
            }
        }.onFailure { ex ->
            logger.warn("Failed to load content.monsters for Almanac", ex)
        }.getOrDefault(emptyList())
    }

    private fun formatSpellTargetLabel(dbTarget: Int?, catTarget: SpellTargetType?): String? = when (dbTarget) {
        0 -> "Single Target"
        1 -> "Self Only"
        2 -> "Single Target (Self/Ally)"
        4 -> "Single Monster"
        6 -> "Room / Area"
        7 -> "Item"
        8 -> "Single Target Attack"
        12 -> "Room Attack (AoE)"
        13 -> "Room / Party Buff"
        else -> when (catTarget) {
            SpellTargetType.SELF -> "Self Only"
            SpellTargetType.BENEFICIAL_SINGLE -> "Single Target (Beneficial)"
            SpellTargetType.OFFENSIVE_SINGLE -> "Single Target Attack"
            SpellTargetType.OFFENSIVE_ROOM_AOE -> "Room Attack (AoE)"
            null -> null
        }
    }

    private fun computeRoomRecommendedLevel(room: RoomData): Int {
        if (room.entities.isEmpty()) {
            return defaultMapTierLevel(room.mapNumber)
        }
        val maxMobLevel = room.entities.maxOf { ent ->
            val lower = ent.name.lowercase()
            val isBoss = isBossName(lower)
            val isElite = !isBoss && isEliteName(lower)
            computeEntityLevel(room.mapNumber, ent.entityId, lower, isBoss, isElite)
        }
        return maxMobLevel.coerceAtLeast(MIN_MONSTER_LEVEL)
    }

    private fun computeEntityLevel(
        mapNumber: Int,
        entityId: Int,
        lowerName: String,
        isBoss: Boolean,
        isElite: Boolean,
    ): Int {
        val baseTier = when (mapNumber) {
            1 -> 1 + (abs(entityId) % MAP_ONE_TIER_SPREAD)
            2, 3, 9 -> MID_MAP_BASE_LEVEL + (abs(entityId) % MID_MAP_TIER_SPREAD)
            else -> (mapNumber.coerceIn(1, MAP_TIER_CAP) / MAP_TIER_DIVISOR) + OUTER_MAP_BASE_OFFSET +
                (abs(entityId) % MID_MAP_TIER_SPREAD)
        }
        return when {
            isBoss -> baseTier + BOSS_LEVEL_BONUS
            isElite -> baseTier + ELITE_LEVEL_BONUS
            else -> baseTier.coerceAtLeast(MIN_MONSTER_LEVEL)
        }
    }

    private fun defaultMapTierLevel(mapNumber: Int): Int = when (mapNumber) {
        1 -> MIN_MONSTER_LEVEL
        2, 3, 9 -> MID_MAP_BASE_LEVEL
        else -> (mapNumber.coerceIn(1, MAP_TIER_CAP) / MAP_TIER_DIVISOR) + OUTER_MAP_BASE_OFFSET
    }

    private fun isBossName(lowerName: String): Boolean =
        BOSS_KEYWORDS.any { lowerName.contains(it) }

    private fun isEliteName(lowerName: String): Boolean =
        ELITE_KEYWORDS.any { lowerName.contains(it) }

    private fun matchesLevelBounds(level: Int, minLevel: Int?, maxLevel: Int?): Boolean {
        if (minLevel != null && level < minLevel) return false
        if (maxLevel != null && level > maxLevel) return false
        return true
    }

    /**
     * Checks whether [searchTerm] matches any of [fields] via case-insensitive substring,
     * multi-token match, or ordered character-subsequence fuzzy match.
     */
    private fun matchesItemName(searchTerm: String, itemName: String): Boolean {
        if (searchTerm.isBlank()) return true
        val lowerQuery = searchTerm.trim().lowercase()
        val lowerName = itemName.lowercase()
        if (lowerName.contains(lowerQuery)) return true
        val tokens = lowerQuery.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        return tokens.size > 1 && tokens.all { lowerName.contains(it) }
    }

    internal fun matchesSearch(searchTerm: String, vararg fields: String): Boolean {
        if (searchTerm.isBlank()) return true
        val lowerQuery = searchTerm.trim().lowercase()
        val tokens = lowerQuery.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }

        for (field in fields) {
            if (field.isBlank()) continue
            val lowerField = field.lowercase()
            if (lowerField.contains(lowerQuery)) return true
            if (tokens.size > 1 && tokens.all { lowerField.contains(it) }) return true
            if (lowerQuery.length >= MIN_FUZZY_QUERY_LENGTH && isFuzzySubsequence(lowerQuery, lowerField)) {
                return true
            }
        }
        return false
    }

    private fun isFuzzySubsequence(needle: String, haystack: String): Boolean {
        var needleIdx = 0
        for (ch in haystack) {
            if (ch == needle[needleIdx]) {
                needleIdx++
                if (needleIdx == needle.length) return true
            }
        }
        return false
    }

    private fun sortItems(
        items: List<AlmanacItemSummary>,
        sortBy: AlmanacSortField,
        sortDir: SortDirection,
    ): List<AlmanacItemSummary> {
        val comparator = when (sortBy) {
            AlmanacSortField.NAME -> compareBy<AlmanacItemSummary> { it.name.lowercase() }
            AlmanacSortField.LEVEL -> compareBy<AlmanacItemSummary> { it.level }
            AlmanacSortField.VALUE -> compareBy<AlmanacItemSummary> { it.priceCopper }
            AlmanacSortField.WEIGHT -> compareBy<AlmanacItemSummary> { it.weight }
            AlmanacSortField.DAMAGE -> compareBy<AlmanacItemSummary> { it.maxDamage }.thenBy { it.minDamage }
            AlmanacSortField.AC -> compareBy<AlmanacItemSummary> { it.armorClass }.thenBy { it.damageResist }
            AlmanacSortField.MANA_COST, AlmanacSortField.MAP_NUMBER -> compareBy<AlmanacItemSummary> { it.name.lowercase() }
        }.thenBy { it.name.lowercase() }.thenBy { it.id }

        return if (sortDir == SortDirection.DESC) items.sortedWith(comparator.reversed()) else items.sortedWith(comparator)
    }

    private fun sortRooms(
        rooms: List<AlmanacRoomSummary>,
        sortBy: AlmanacSortField,
        sortDir: SortDirection,
    ): List<AlmanacRoomSummary> {
        val comparator = when (sortBy) {
            AlmanacSortField.NAME -> compareBy<AlmanacRoomSummary> { it.name.lowercase() }
            AlmanacSortField.LEVEL -> compareBy<AlmanacRoomSummary> { it.recommendedLevel }
            AlmanacSortField.MAP_NUMBER -> compareBy<AlmanacRoomSummary> { it.mapNumber }.thenBy { it.roomNumber }
            AlmanacSortField.VALUE -> compareBy<AlmanacRoomSummary> { it.roomNumber }
            else -> compareBy<AlmanacRoomSummary> { it.name.lowercase() }
        }.thenBy { it.mapNumber }.thenBy { it.roomNumber }

        return if (sortDir == SortDirection.DESC) rooms.sortedWith(comparator.reversed()) else rooms.sortedWith(comparator)
    }

    private fun sortMonsters(
        monsters: List<AlmanacMonsterSummary>,
        sortBy: AlmanacSortField,
        sortDir: SortDirection,
    ): List<AlmanacMonsterSummary> {
        val comparator = when (sortBy) {
            AlmanacSortField.NAME -> compareBy<AlmanacMonsterSummary> { it.name.lowercase() }
            AlmanacSortField.LEVEL -> compareBy<AlmanacMonsterSummary> { it.level }
            AlmanacSortField.VALUE -> compareBy<AlmanacMonsterSummary> { it.expReward }
            AlmanacSortField.DAMAGE -> compareBy<AlmanacMonsterSummary> { it.maxDamage }.thenBy { it.minDamage }
            AlmanacSortField.AC -> compareBy<AlmanacMonsterSummary> { it.armorClass }
            AlmanacSortField.MAP_NUMBER -> compareBy<AlmanacMonsterSummary> { it.mapNumber }
            AlmanacSortField.WEIGHT, AlmanacSortField.MANA_COST -> compareBy<AlmanacMonsterSummary> { it.maxHp }
        }.thenBy { it.name.lowercase() }.thenBy { it.entityId }

        return if (sortDir == SortDirection.DESC) monsters.sortedWith(comparator.reversed()) else monsters.sortedWith(comparator)
    }

    private fun sortSpells(
        spells: List<AlmanacSpellSummary>,
        sortBy: AlmanacSortField,
        sortDir: SortDirection,
    ): List<AlmanacSpellSummary> {
        val comparator = when (sortBy) {
            AlmanacSortField.NAME -> compareBy<AlmanacSpellSummary> { it.name.lowercase() }
            AlmanacSortField.LEVEL -> compareBy<AlmanacSpellSummary> { it.minLevel }
            AlmanacSortField.MANA_COST -> compareBy<AlmanacSpellSummary> { it.manaCost }
            AlmanacSortField.DAMAGE -> compareBy<AlmanacSpellSummary> { it.maxBase }.thenBy { it.minBase }
            AlmanacSortField.VALUE -> compareBy<AlmanacSpellSummary> { it.difficulty }
            else -> compareBy<AlmanacSpellSummary> { it.name.lowercase() }
        }.thenBy { it.name.lowercase() }.thenBy { it.id }

        return if (sortDir == SortDirection.DESC) spells.sortedWith(comparator.reversed()) else spells.sortedWith(comparator)
    }

    private fun <T> paginate(all: List<T>, requestedPage: Int, requestedPageSize: Int): AlmanacPage<T> {
        val pageSize = requestedPageSize.coerceIn(AlmanacQuery.MIN_PAGE_SIZE, AlmanacQuery.MAX_PAGE_SIZE)
        val totalItems = all.size
        val totalPages = if (totalItems == 0) 0 else ceil(totalItems.toDouble() / pageSize.toDouble()).toInt()
        val page = requestedPage.coerceAtLeast(AlmanacQuery.DEFAULT_PAGE)
        val startIndex = (page - 1) * pageSize
        val slice = if (startIndex >= totalItems) {
            emptyList()
        } else {
            all.subList(startIndex, (startIndex + pageSize).coerceAtMost(totalItems))
        }
        return AlmanacPage(
            items = slice,
            page = page,
            pageSize = pageSize,
            totalItems = totalItems,
            totalPages = totalPages,
        )
    }

    private fun <T> buildSearchResponse(
        category: AlmanacCategory,
        query: String,
        page: AlmanacPage<T>,
        mapper: (T) -> AlmanacEntryProto,
    ): AlmanacSearchResponse = almanacSearchResponse {
        this.category = category.name
        this.query = query
        this.page = page.page
        this.pageSize = page.pageSize
        this.totalItems = page.totalItems
        this.totalPages = page.totalPages
        entries.addAll(page.items.map(mapper))
    }

    private fun toItemProto(item: AlmanacItemSummary): AlmanacEntryProto = almanacEntryProto {
        id = item.id.toString()
        category = AlmanacCategory.ITEMS.name
        name = item.name
        val subParts = mutableListOf(item.itemType)
        if (item.weaponStyle.isNotEmpty()) subParts.add(item.weaponStyle)
        if (item.armorType.isNotEmpty()) subParts.add(item.armorType)
        if (item.twoHanded) subParts.add("2H")
        if (item.wearSlot.isNotEmpty() && item.wearSlot != SLOT_NONE) subParts.add(item.wearSlot)
        subtitle = subParts.joinToString(" • ")
        description = item.description
        level = item.level
        value = item.priceCopper
        weight = item.weight
        minDamage = item.minDamage
        maxDamage = item.maxDamage
        armorClass = item.armorClass
        attributes["wearSlot"] = item.wearSlot
        attributes["damageResist"] = item.damageResist.toString()
        attributes["strReq"] = item.strReq.toString()
        attributes["isRanged"] = item.isRanged.toString()
        attributes["isJunk"] = item.isJunk.toString()
        attributes["isLoyal"] = item.isLoyal.toString()
        if (item.speed > 0) attributes["speed"] = item.speed.toString()
        if (item.accuracy != 0) attributes["accuracy"] = item.accuracy.toString()
        if (item.twoHanded) attributes["twoHanded"] = "true"
        if (item.weaponStyle.isNotEmpty()) attributes["weaponStyle"] = item.weaponStyle
        if (item.armorType.isNotEmpty()) attributes["armorType"] = item.armorType
        if (item.canBackstab) attributes["canBackstab"] = "true"
        if (item.isNotDroppable) attributes["isNotDroppable"] = "true"
        if (item.maxUses > 0) attributes["maxUses"] = item.maxUses.toString()
        if (item.lightBonus > 0) attributes["lightBonus"] = item.lightBonus.toString()
        if (item.healAmount > 0) attributes["healAmount"] = item.healAmount.toString()
        if (item.manaAmount > 0) attributes["manaAmount"] = item.manaAmount.toString()
        if (item.curesPoison) attributes["curesPoison"] = "true"
        if (item.teachesSpell.isNotEmpty()) attributes["teachesSpell"] = item.teachesSpell
        if (item.statBonuses.isNotEmpty()) {
            attributes["statBonuses"] = item.statBonuses.entries
                .joinToString(", ") { (k, v) -> "$k ${if (v >= 0) "+$v" else "$v"}" }
        }
        if (item.allowedClasses.isNotEmpty()) {
            attributes["allowedClasses"] = item.allowedClasses.joinToString(", ")
        }
        if (item.allowedRaces.isNotEmpty()) {
            attributes["allowedRaces"] = item.allowedRaces.joinToString(", ")
        }
        if (item.maxRangeRooms > 0) attributes["maxRangeRooms"] = item.maxRangeRooms.toString()
        if (item.ammoType.isNotEmpty()) attributes["ammoType"] = item.ammoType
        if (item.containerCapacityWeight > 0) attributes["containerCapacity"] = item.containerCapacityWeight.toString()
    }

    private fun toRoomProto(room: AlmanacRoomSummary): AlmanacEntryProto = almanacEntryProto {
        id = room.roomId
        category = AlmanacCategory.ROOMS.name
        name = room.name
        subtitle = room.biome
        description = "Map ${room.mapNumber}, Room ${room.roomNumber} (${room.biome})"
        level = room.recommendedLevel
        value = room.roomNumber.toLong()
        mapNumber = room.mapNumber
        attributes["biome"] = room.biome
        attributes["light"] = room.light.toString()
        attributes["shopId"] = room.shopId.toString()
        attributes["npcId"] = room.npcId.toString()
        attributes["exitCount"] = room.exitCount.toString()
        attributes["monsterCount"] = room.monsterCount.toString()
        attributes["map_name"] = resolveMapDisplayName(room.mapNumber)
    }

    private fun toMonsterProto(mob: AlmanacMonsterSummary): AlmanacEntryProto = almanacEntryProto {
        id = mob.entityId.toString()
        category = AlmanacCategory.MONSTERS.name
        name = mob.name
        val tags = mutableListOf(mob.mobType)
        tags.add(if (mob.hostile) "Hostile" else "Peaceful")
        if (mob.isBoss) tags.add("Boss") else if (mob.isElite) tags.add("Elite")
        if (mob.undead && !mob.mobType.equals("Undead", ignoreCase = true)) tags.add("Undead")
        subtitle = tags.joinToString(" • ")
        description = mob.description.ifBlank { "Level ${mob.level} ${mob.mobType} (${mob.maxHp} HP)" }
        level = mob.level
        value = mob.expReward
        minDamage = mob.minDamage
        maxDamage = mob.maxDamage
        armorClass = mob.armorClass
        mapNumber = mob.mapNumber
        attributes["maxHp"] = mob.maxHp.toString()
        attributes["damageResist"] = mob.damageResist.toString()
        attributes["magicResist"] = mob.magicResist.toString()
        attributes["accuracy"] = mob.accuracy.toString()
        attributes["swingsPerRound"] = mob.swingsPerRound.toString()
        attributes["hpRegen"] = mob.hpRegen.toString()
        attributes["followPercent"] = mob.followPercent.toString()
        attributes["undead"] = mob.undead.toString()
        attributes["hostile"] = mob.hostile.toString()
        attributes["isBoss"] = mob.isBoss.toString()
        attributes["isElite"] = mob.isElite.toString()
        attributes["sampleRoomId"] = mob.sampleRoomId
        attributes["spawnRoomCount"] = mob.spawnRoomCount.toString()
        if (mob.combatSpells.isNotEmpty()) {
            attributes["combatSpells"] = mob.combatSpells.joinToString("|")
        }
        if (mob.offRoundSpells.isNotEmpty()) {
            attributes["offRoundSpells"] = mob.offRoundSpells.joinToString("|")
        }
        for ((spellName, tip) in mob.spellTooltips) {
            attributes["spellTip:$spellName"] = tip
        }
    }

    private fun toSpellProto(spell: AlmanacSpellSummary): AlmanacEntryProto = almanacEntryProto {
        id = spell.id.toString()
        category = AlmanacCategory.SPELLS.name
        name = spell.name
        subtitle = spell.school
        description = spell.castMessage
        level = spell.minLevel
        value = spell.difficulty.toLong()
        minDamage = spell.minBase
        maxDamage = spell.maxBase
        manaCost = spell.manaCost
        attributes["shortName"] = spell.shortName
        attributes["element"] = spell.element
        attributes["effectKind"] = spell.effectKind
        attributes["targetType"] = spell.targetType
        attributes["energyCost"] = spell.energyCost.toString()
        attributes["durationTicks"] = spell.durationTicks.toString()
        if (spell.abilities.isNotEmpty()) {
            attributes["abilities"] = spell.abilities.joinToString(", ")
        }
    }

    private data class MonsterAccumulator(
        val summary: AlmanacMonsterSummary,
        var spawnRoomCount: Int,
    )

    companion object {
        private val logger = LoggerFactory.getLogger(DefaultAlmanacService::class.java)
        private const val TENTHS_DIVISOR = 10
        private const val SLOT_NONE = "None"
        private const val STR_REQ_LEVEL_DIVISOR = 10
        private const val MIN_ITEM_LEVEL = 1
        private const val MID_TIER_ITEM_COPPER = 150L
        private const val MID_TIER_ITEM_LEVEL = 3
        private const val HIGH_TIER_ITEM_COPPER = 400L
        private const val HIGH_TIER_ITEM_LEVEL = 6

        private const val MIN_MONSTER_LEVEL = 1
        private const val MIN_MONSTER_DAMAGE = 1
        private const val MAP_ONE_TIER_SPREAD = 3
        private const val MID_MAP_BASE_LEVEL = 3
        private const val MID_MAP_TIER_SPREAD = 4
        private const val MAP_TIER_CAP = 15
        private const val MAP_TIER_DIVISOR = 2
        private const val OUTER_MAP_BASE_OFFSET = 2
        private const val BOSS_LEVEL_BONUS = 6
        private const val ELITE_LEVEL_BONUS = 3
        private const val BASE_MONSTER_HP = 14
        private const val HP_PER_LEVEL = 11
        private const val HP_ENTITY_MOD = 8
        private const val BASE_MONSTER_AC = 10
        private const val AC_PER_LEVEL = 3
        private const val BASE_MIN_DMG = 2
        private const val BASE_MAX_DMG = 5
        private const val MAX_DMG_PER_LEVEL = 2
        private const val BASE_EXP = 45L
        private const val EXP_PER_LEVEL = 45L
        private const val DEFAULT_BIOME = "dungeon"
        private const val DEFAULT_MAP_NUMBER = 1
        private const val ALIGNMENT_HOSTILE = 1
        private const val ALIGNMENT_HOSTILE_ALT = 2
        private const val MIN_FUZZY_QUERY_LENGTH = 3

        private const val FILTER_HOSTILE = "hostile"
        private const val FILTER_ROOM_MAP_GROUPS = "__maps__"

        private val IGNORED_SPELL_ABILITY_IDS: Set<Int> = setOf(
            42, // Link to Spell (chained follow-on)
            43, // One Time Cast
            50, // Quest
            97, 98, 110, 111, 112, 113, // Alignment restriction flags
            101, // Confuse Message
            115, // Descriptive Message
            119, 121, 149, 154, // Cleanup flags
            120, // Starting Message
            125, 126, 127, 128, 129, 130, 131, 132, 133, 134, // Quest types
            137, // Shockshield Message
            144, // Non Magical Spell
            148, // Trigger Text Block
            151, 164, // Cast on ending / chance (chained follow-on)
            155, // Death text block
            163, // Spell Component
            177, // Spell Colours
        )

        fun resolveMapDisplayName(mapNumber: Int): String = when (mapNumber) {
            1 -> "Silvermere"
            2 -> "Highlands & Mountains"
            3 -> "Mossy Caverns"
            4 -> "Tournament Arena"
            5 -> "Shadowmere"
            6 -> "Volcanic Crater"
            7 -> "Stone Passages"
            8 -> "Black Caves"
            9 -> "Sewers"
            10 -> "Frozen Caverns"
            11 -> "Crimson Sanctum"
            12 -> "Scorching Desert"
            13 -> "Ancient Temple"
            14 -> "Albion"
            15 -> "Deep Passages"
            16 -> "Tasloi Jungle"
            17 -> "Wildlands"
            else -> "Map $mapNumber"
        }

        private fun inferBiomeFromMapNumber(mapNumber: Int): String = when (mapNumber) {
            1 -> "town"
            2 -> "mountain"
            3, 7, 8, 15 -> "cave"
            4 -> "arena"
            5 -> "shadowmere"
            6 -> "volcanic"
            9 -> "sewer"
            10 -> "tundra"
            11, 13 -> "dungeon"
            12 -> "desert"
            14 -> "city"
            16 -> "forest"
            17 -> "plains"
            else -> "wilderness"
        }
        private const val FILTER_PEACEFUL = "peaceful"
        private const val FILTER_BOSS = "boss"
        private const val FILTER_ELITE = "elite"

        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val BOSS_KEYWORDS = listOf("dragon", "demon", "lord", "lich", "overlord", "boss", "ancient", "titan")
        private val ELITE_KEYWORDS = listOf("guard", "captain", "troll", "ogre", "chief", "warden", "champion")
    }
}
