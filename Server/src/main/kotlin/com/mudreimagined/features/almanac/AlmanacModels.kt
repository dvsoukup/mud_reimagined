package com.mudreimagined.features.almanac

/**
 * Top-level content categories supported by the F-025 Content Almanac.
 */
enum class AlmanacCategory {
    ITEMS,
    ROOMS,
    MONSTERS,
    SPELLS;

    companion object {
        /**
         * Parses a raw category string (case-insensitive) into an [AlmanacCategory],
         * returning `null` if the value is not recognized.
         *
         * @param raw Category name such as `"items"`, `"rooms"`, `"monsters"`, or `"spells"`.
         * @return Matching [AlmanacCategory], or `null` if invalid.
         */
        fun parse(raw: String?): AlmanacCategory? {
            val normalized = raw?.trim()?.uppercase() ?: return null
            return entries.firstOrNull { it.name == normalized }
        }
    }
}

/**
 * Sortable fields supported across Content Almanac queries.
 */
enum class AlmanacSortField {
    NAME,
    LEVEL,
    VALUE,
    WEIGHT,
    DAMAGE,
    AC,
    MANA_COST,
    MAP_NUMBER;

    companion object {
        /**
         * Parses a raw sort field string (case-insensitive, supporting camelCase or snake_case)
         * into an [AlmanacSortField], defaulting to [NAME] when blank or unrecognized.
         *
         * @param raw Sort field name.
         * @return Resolved [AlmanacSortField].
         */
        fun parseOrDefault(raw: String?): AlmanacSortField {
            val normalized = raw?.trim()
                ?.replace("-", "_")
                ?.replace(Regex("([a-z])([A-Z])"), "$1_$2")
                ?.uppercase()
                ?: return NAME
            if (normalized.isEmpty()) return NAME
            return entries.firstOrNull { it.name == normalized } ?: NAME
        }
    }
}

/**
 * Sort ordering direction for Content Almanac queries.
 */
enum class SortDirection {
    ASC,
    DESC;

    companion object {
        /**
         * Parses a raw direction token into [SortDirection], defaulting to [ASC].
         *
         * @param raw Direction token (`"asc"` or `"desc"`).
         * @return Resolved [SortDirection].
         */
        fun parseOrDefault(raw: String?): SortDirection = when (raw?.trim()?.uppercase()) {
            "DESC", "DESCENDING" -> DESC
            else -> ASC
        }
    }
}

/**
 * Unified query specification for searching, filtering, sorting, and paginating Almanac entries.
 *
 * @property category Target content category.
 * @property query Optional substring or fuzzy search text.
 * @property filterType Optional secondary filter (itemType, biome, mobType, or spell school/element).
 * @property sortBy Primary sort field.
 * @property sortDir Sort direction ([SortDirection.ASC] or [SortDirection.DESC]).
 * @property minLevel Optional inclusive minimum level filter.
 * @property maxLevel Optional inclusive maximum level filter.
 * @property page 1-based page index.
 * @property pageSize Number of items per page (clamped to `[MIN_PAGE_SIZE, MAX_PAGE_SIZE]`).
 */
data class AlmanacQuery(
    val category: AlmanacCategory,
    val query: String = "",
    val filterType: String? = null,
    val sortBy: AlmanacSortField = AlmanacSortField.NAME,
    val sortDir: SortDirection = SortDirection.ASC,
    val minLevel: Int? = null,
    val maxLevel: Int? = null,
    val page: Int = DEFAULT_PAGE,
    val pageSize: Int = DEFAULT_PAGE_SIZE,
) {
    companion object {
        const val DEFAULT_PAGE = 1
        const val DEFAULT_PAGE_SIZE = 25
        const val MIN_PAGE_SIZE = 1
        const val MAX_PAGE_SIZE = 100
    }
}

/**
 * Paginated slice of Almanac results returned by [AlmanacService].
 *
 * @property items Entries on the requested page.
 * @property page Current 1-based page number.
 * @property pageSize Applied page size.
 * @property totalItems Total matching entries across all pages.
 * @property totalPages Total available pages (0 when [totalItems] is 0).
 */
data class AlmanacPage<T>(
    val items: List<T>,
    val page: Int,
    val pageSize: Int,
    val totalItems: Int,
    val totalPages: Int,
)

/**
 * Clean summary DTO for an item entry in the Content Almanac.
 */
data class AlmanacItemSummary(
    val id: Int,
    val name: String,
    val description: String,
    val itemType: String,
    val wearSlot: String,
    val level: Int,
    val weight: Int,
    val priceCopper: Long,
    val minDamage: Int,
    val maxDamage: Int,
    val armorClass: Int,
    val damageResist: Int,
    val strReq: Int,
    val isRanged: Boolean,
    val isJunk: Boolean,
    val isLoyal: Boolean,
    val accuracy: Int = 0,
    val speed: Int = 0,
    val twoHanded: Boolean = false,
    val weaponStyle: String = "",
    val armorType: String = "",
    val canBackstab: Boolean = false,
    val isNotDroppable: Boolean = false,
    val maxUses: Int = 0,
    val lightBonus: Int = 0,
    val healAmount: Int = 0,
    val manaAmount: Int = 0,
    val curesPoison: Boolean = false,
    val teachesSpell: String = "",
    val statBonuses: Map<String, Int> = emptyMap(),
    val allowedClasses: List<String> = emptyList(),
    val allowedRaces: List<String> = emptyList(),
    val maxRangeRooms: Int = 0,
    val ammoType: String = "",
    val containerCapacityWeight: Int = 0,
)

/**
 * Clean summary DTO for a room entry in the Content Almanac.
 */
data class AlmanacRoomSummary(
    val roomId: String,
    val mapNumber: Int,
    val roomNumber: Int,
    val name: String,
    val biome: String,
    val light: Int,
    val shopId: Int,
    val npcId: Int,
    val exitCount: Int,
    val monsterCount: Int,
    val recommendedLevel: Int,
)

/**
 * Clean summary DTO for a monster entry in the Content Almanac.
 */
data class AlmanacMonsterSummary(
    val entityId: Int,
    val name: String,
    val mobType: String,
    val level: Int,
    val maxHp: Int,
    val armorClass: Int,
    val minDamage: Int,
    val maxDamage: Int,
    val expReward: Long,
    val hostile: Boolean,
    val isBoss: Boolean,
    val isElite: Boolean,
    val mapNumber: Int,
    val sampleRoomId: String,
    val spawnRoomCount: Int,
    val damageResist: Int = 0,
    val magicResist: Int = 0,
    val accuracy: Int = 0,
    val swingsPerRound: Int = 1,
    val hpRegen: Int = 0,
    val followPercent: Int = 0,
    val undead: Boolean = false,
    val combatSpells: List<String> = emptyList(),
    val offRoundSpells: List<String> = emptyList(),
    val spellTooltips: Map<String, String> = emptyMap(),
    val description: String = "",
)

/**
 * Clean summary DTO for a spell entry in the Content Almanac.
 */
data class AlmanacSpellSummary(
    val id: Int,
    val shortName: String,
    val name: String,
    val school: String,
    val minLevel: Int,
    val manaCost: Int,
    val difficulty: Int,
    val energyCost: Int,
    val targetType: String,
    val effectKind: String,
    val element: String,
    val minBase: Int,
    val maxBase: Int,
    val durationTicks: Int,
    val castMessage: String,
    val abilities: List<String> = emptyList(),
)
