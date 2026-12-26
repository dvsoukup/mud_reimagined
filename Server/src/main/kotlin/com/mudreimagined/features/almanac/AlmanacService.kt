package com.mudreimagined.features.almanac

import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemTemplate
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.features.magic.SpellDefinition
import com.mudreimagined.features.monsters.MobType
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.WorldRepository
import com.mudreimagined.protocol.AlmanacEntryProto
import com.mudreimagined.protocol.AlmanacSearchRequest
import com.mudreimagined.protocol.AlmanacSearchResponse
import com.mudreimagined.protocol.almanacEntryProto
import com.mudreimagined.protocol.almanacSearchResponse
import com.mudreimagined.shared.database.DataSourceProvider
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
) : AlmanacService {

    private val cachedDatabaseMonsters: List<AlmanacMonsterSummary> by lazy { loadMonstersFromDatabase() }

    override fun searchItems(query: AlmanacQuery): AlmanacPage<AlmanacItemSummary> {
        val searchTerm = query.query.trim()
        val filterType = query.filterType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val filtered = itemCatalog.allItems()
            .asSequence()
            .map { toItemSummary(it) }
            .filter { item ->
                matchesSearch(searchTerm, item.name, item.description, item.itemType, item.wearSlot, item.id.toString())
            }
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

        val filtered = worldRepository.allRooms()
            .asSequence()
            .map { toRoomSummary(it) }
            .filter { room ->
                matchesSearch(searchTerm, room.name, room.roomId, room.biome, room.mapNumber.toString())
            }
            .filter { room ->
                filterType == null ||
                    room.biome.lowercase() == filterType ||
                    room.mapNumber.toString() == filterType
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

        val filtered = spellCatalog.allSpells()
            .asSequence()
            .map { toSpellSummary(it) }
            .filter { spell ->
                matchesSearch(
                    searchTerm,
                    spell.name,
                    spell.shortName,
                    spell.school,
                    spell.element,
                    spell.effectKind,
                    spell.castMessage,
                )
            }
            .filter { spell ->
                filterType == null ||
                    spell.school.lowercase() == filterType ||
                    spell.element.lowercase() == filterType ||
                    spell.effectKind.lowercase() == filterType
            }
            .filter { spell -> matchesLevelBounds(spell.minLevel, query.minLevel, query.maxLevel) }
            .toList()

        val sorted = sortSpells(filtered, query.sortBy, query.sortDir)
        return paginate(sorted, query.page, query.pageSize)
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
                val page = searchRooms(query)
                buildSearchResponse(category, query.query, page) { room -> toRoomProto(room) }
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
    )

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
                    ),
                    spawnRoomCount = 1,
                )
            }
        }

        val worldMonsters = byKey.values.map { acc ->
            acc.summary.copy(spawnRoomCount = acc.spawnRoomCount)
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
            val result = mutableListOf<AlmanacMonsterSummary>()
            provider.getConnection().use { conn ->
                conn.prepareStatement(
                    """
                    SELECT id, name, COALESCE(hp, 20) AS hp, COALESCE(ac, 10) AS ac,
                           COALESCE(exp, 50) AS exp, COALESCE(align, 1) AS align
                    FROM content.monsters
                    ORDER BY id
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.executeQuery().use { rs ->
                        while (rs.next()) {
                            val id = rs.getInt("id")
                            val name = rs.getString("name")?.takeIf { it.isNotBlank() } ?: continue
                            val hp = rs.getInt("hp").coerceAtLeast(1)
                            val ac = rs.getInt("ac")
                            val exp = rs.getLong("exp").coerceAtLeast(0L)
                            val align = rs.getInt("align")
                            val lower = name.lowercase()
                            val isBoss = isBossName(lower)
                            val isElite = !isBoss && isEliteName(lower)
                            val level = ((hp - BASE_MONSTER_HP) / HP_PER_LEVEL).coerceAtLeast(MIN_MONSTER_LEVEL)
                            result.add(
                                AlmanacMonsterSummary(
                                    entityId = id,
                                    name = name,
                                    mobType = MobType.infer(name, DEFAULT_BIOME).displayName,
                                    level = level,
                                    maxHp = hp,
                                    armorClass = ac,
                                    minDamage = (BASE_MIN_DMG + level).coerceAtLeast(MIN_MONSTER_DAMAGE),
                                    maxDamage = BASE_MAX_DMG + level * MAX_DMG_PER_LEVEL,
                                    expReward = exp,
                                    hostile = align == ALIGNMENT_HOSTILE || align == ALIGNMENT_HOSTILE_ALT,
                                    isBoss = isBoss,
                                    isElite = isElite,
                                    mapNumber = DEFAULT_MAP_NUMBER,
                                    sampleRoomId = "",
                                    spawnRoomCount = 0,
                                ),
                            )
                        }
                    }
                }
            }
            result
        }.getOrDefault(emptyList())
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
        subtitle = item.itemType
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
    }

    private fun toMonsterProto(mob: AlmanacMonsterSummary): AlmanacEntryProto = almanacEntryProto {
        id = mob.entityId.toString()
        category = AlmanacCategory.MONSTERS.name
        name = mob.name
        subtitle = mob.mobType
        description = "Level ${mob.level} ${mob.mobType} (${mob.maxHp} HP)"
        level = mob.level
        value = mob.expReward
        minDamage = mob.minDamage
        maxDamage = mob.maxDamage
        armorClass = mob.armorClass
        mapNumber = mob.mapNumber
        attributes["maxHp"] = mob.maxHp.toString()
        attributes["hostile"] = mob.hostile.toString()
        attributes["isBoss"] = mob.isBoss.toString()
        attributes["isElite"] = mob.isElite.toString()
        attributes["sampleRoomId"] = mob.sampleRoomId
        attributes["spawnRoomCount"] = mob.spawnRoomCount.toString()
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
    }

    private data class MonsterAccumulator(
        val summary: AlmanacMonsterSummary,
        var spawnRoomCount: Int,
    )

    companion object {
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
        private const val FILTER_PEACEFUL = "peaceful"
        private const val FILTER_BOSS = "boss"
        private const val FILTER_ELITE = "elite"

        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val BOSS_KEYWORDS = listOf("dragon", "demon", "lord", "lich", "overlord", "boss", "ancient", "titan")
        private val ELITE_KEYWORDS = listOf("guard", "captain", "troll", "ogre", "chief", "warden", "champion")
    }
}
