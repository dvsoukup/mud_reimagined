package com.mudreimagined.features.items

import com.mudreimagined.shared.database.DataSourceProvider
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicReference

/**
 * PostgreSQL-backed [ItemCatalogRepository] reading item definitions from `content.items`,
 * `content.item_allowed_classes`, and `content.item_allowed_races`, with graceful fallback to
 * [InMemoryItemCatalogRepository] when PostgreSQL is unavailable or `content.items` is empty.
 */
class PostgresItemCatalogRepository(
    private val dataSourceProvider: DataSourceProvider,
    private val fallback: ItemCatalogRepository = InMemoryItemCatalogRepository(),
) : ItemCatalogRepository {

    private val logger = LoggerFactory.getLogger(PostgresItemCatalogRepository::class.java)
    private val cache = AtomicReference<Map<Int, ItemTemplate>?>(null)

    private fun itemsMap(): Map<Int, ItemTemplate> {
        cache.get()?.let { return it }
        val loaded = loadItemsOrFallback()
        cache.compareAndSet(null, loaded)
        return cache.get() ?: loaded
    }

    /**
     * Reloads the item catalog from `content.items`, replacing the cached snapshot atomically.
     */
    fun reload() {
        cache.set(loadItemsOrFallback())
    }

    override fun getById(id: Int): ItemTemplate? = itemsMap()[id]

    override fun findByName(query: String): ItemTemplate? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        val values = itemsMap().values
        return values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: values.firstOrNull { it.name.contains(q, ignoreCase = true) }
    }

    override fun allItems(): List<ItemTemplate> = itemsMap().values.toList()

    override fun createInstance(itemId: Int): ItemInstance? {
        val template = getById(itemId) ?: return null
        return ItemInstance(template = template)
    }

    private fun loadItemsOrFallback(): Map<Int, ItemTemplate> {
        val loaded = runCatching { loadItemsFromDb() }
            .onFailure { ex ->
                logger.warn(
                    "Could not load content.items from PostgreSQL (falling back to InMemoryItemCatalogRepository): {}",
                    ex.message,
                )
            }
            .getOrDefault(emptyMap())
        return loaded.ifEmpty { fallback.allItems().associateBy { it.id } }
    }

    private fun loadItemsFromDb(): Map<Int, ItemTemplate> {
        val allowedClasses = mutableMapOf<Int, MutableSet<Int>>()
        val allowedRaces = mutableMapOf<Int, MutableSet<Int>>()
        val result = linkedMapOf<Int, ItemTemplate>()

        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(
                "SELECT item_id, class_id FROM content.item_allowed_classes",
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        allowedClasses.computeIfAbsent(rs.getInt("item_id")) { linkedSetOf() }
                            .add(rs.getInt("class_id"))
                    }
                }
            }

            conn.prepareStatement(
                "SELECT item_id, race_id FROM content.item_allowed_races",
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        allowedRaces.computeIfAbsent(rs.getInt("item_id")) { linkedSetOf() }
                            .add(rs.getInt("race_id"))
                    }
                }
            }

            conn.prepareStatement(
                """
                SELECT
                    id,
                    COALESCE(name, '') AS name,
                    COALESCE(description, '') AS description,
                    type,
                    worn_on,
                    weight,
                    cost,
                    cost_type,
                    min_hit,
                    max_hit,
                    ac,
                    dr,
                    weapon,
                    weapon_type,
                    armour,
                    armour_type,
                    accuracy,
                    req_str,
                    speed,
                    uses,
                    not_droppable
                FROM content.items
                ORDER BY id
                """.trimIndent(),
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        val name = rs.getString("name")?.trim().orEmpty().ifEmpty { "Item #$id" }
                        val description = rs.getString("description")?.trim().orEmpty()
                        val rawType = rs.getInt("type")
                        val wornOn = rs.getInt("worn_on")
                        val weaponCode = rs.getInt("weapon")
                        val dbWeaponType = rs.getString("weapon_type")?.trim().orEmpty()
                        val armourCode = rs.getInt("armour")
                        val dbArmourType = rs.getString("armour_type")?.trim().orEmpty()
                        val itemType = mapItemType(rawType, wornOn, weaponCode, name)
                        val wearSlot = mapWearSlot(wornOn, weaponCode)
                        val twoHanded = rawType == DB_TYPE_WEAPON &&
                            (weaponCode == DB_WEAPON_TWO_HANDED_BLUNT || weaponCode == DB_WEAPON_TWO_HANDED_SHARP)
                        val weaponTypeLabel = dbWeaponType.ifEmpty { mapWeaponTypeLabel(rawType, weaponCode) }
                        val weaponStyle = mapWeaponStyle(rawType, weaponCode, name)
                        val speed = rs.getInt("speed").takeIf { it > 0 } ?: DEFAULT_SPEED
                        val uses = rs.getInt("uses").coerceAtLeast(0)
                        val priceCopper = toCopper(rs.getInt("cost"), rs.getInt("cost_type"))
                        val isRanged = weaponStyle == WeaponStyle.BOW ||
                            weaponStyle == WeaponStyle.CROSSBOW ||
                            weaponStyle == WeaponStyle.THROWN

                        result[id] = ItemTemplate(
                            id = id,
                            name = name,
                            description = description,
                            itemType = itemType,
                            wearSlot = wearSlot,
                            weight = rs.getInt("weight").coerceAtLeast(0),
                            priceCopper = priceCopper,
                            minDamage = rs.getInt("min_hit").coerceAtLeast(0),
                            maxDamage = rs.getInt("max_hit").coerceAtLeast(0),
                            accuracy = rs.getInt("accuracy"),
                            speed = speed,
                            strReq = rs.getInt("req_str").coerceAtLeast(0),
                            twoHanded = twoHanded,
                            weaponStyle = weaponStyle,
                            armorClassTenths = rs.getInt("ac"),
                            damageResistTenths = rs.getInt("dr"),
                            armorType = armourCode.coerceAtLeast(0),
                            canBackstab = weaponStyle == WeaponStyle.DAGGER ||
                                (itemType == ItemType.EDGED && !twoHanded),
                            maxUses = uses,
                            lightBonus = if (itemType == ItemType.LIGHT) DEFAULT_LIGHT_BONUS else 0,
                            isRanged = isRanged,
                            maxRangeRooms = if (isRanged) 1 else 0,
                            isNotDroppable = rs.getInt("not_droppable") != 0,
                            allowedClassIds = allowedClasses[id]?.toSet() ?: emptySet(),
                            allowedRaceIds = allowedRaces[id]?.toSet() ?: emptySet(),
                            containerCapacityWeight = if (itemType == ItemType.CONTAINER) DEFAULT_CONTAINER_CAPACITY else 0,
                            weaponType = weaponTypeLabel,
                            armorTypeLabel = dbArmourType,
                        )
                    }
                }
            }
        }

        return result
    }

    private fun mapItemType(rawType: Int, wornOn: Int, weaponCode: Int, name: String): ItemType {
        val lower = name.lowercase()
        return when (rawType) {
            DB_TYPE_ARMOR -> if (wornOn == DB_WORN_OFF_HAND && lower.contains("shield")) ItemType.SHIELD else ItemType.ARMOR
            DB_TYPE_WEAPON -> {
                if (weaponCode == DB_WEAPON_ONE_HAND_EDGED ||
                    lower.contains("dagger") || lower.contains("knife") || lower.contains("dirk") || lower.contains("rapier")
                ) {
                    ItemType.EDGED
                } else {
                    ItemType.WEAPON
                }
            }
            DB_TYPE_PROJECTILE -> if (lower.contains("arrow") || lower.contains("bolt")) ItemType.AMMO else ItemType.WEAPON
            DB_TYPE_FOOD -> ItemType.FOOD
            DB_TYPE_POTION -> if (lower.contains("ale") || lower.contains("wine") || lower.contains("water")) ItemType.DRINK else ItemType.POTION
            DB_TYPE_LIGHT -> ItemType.LIGHT
            DB_TYPE_KEY -> ItemType.KEY
            DB_TYPE_CONTAINER -> ItemType.CONTAINER
            DB_TYPE_SCROLL -> ItemType.SCROLL
            else -> ItemType.KEY
        }
    }

    private fun mapWearSlot(wornOn: Int, weaponCode: Int): WearSlot? = when (wornOn) {
        1 -> if (weaponCode == DB_WEAPON_TWO_HANDED_BLUNT || weaponCode == DB_WEAPON_TWO_HANDED_SHARP) WearSlot.TWO_HANDED else WearSlot.WEAPON
        2 -> WearSlot.HEAD
        3 -> WearSlot.HANDS
        4 -> WearSlot.FINGER
        5 -> WearSlot.FEET
        6 -> WearSlot.ARMS
        7 -> WearSlot.BACK
        8 -> WearSlot.NECK
        9 -> WearSlot.LEGS
        10 -> WearSlot.WAIST
        11 -> WearSlot.TORSO
        12, 16, 17 -> WearSlot.OFF_HAND
        14 -> WearSlot.WRIST
        15 -> WearSlot.EARS
        18 -> WearSlot.EYES
        19 -> WearSlot.FACE
        else -> null
    }

    private fun mapWeaponStyle(rawType: Int, weaponCode: Int, name: String): WeaponStyle {
        if (rawType != DB_TYPE_WEAPON && rawType != DB_TYPE_PROJECTILE && weaponCode == 0) {
            return WeaponStyle.UNARMED
        }
        val lower = name.lowercase()
        return when {
            lower.contains("crossbow") -> WeaponStyle.CROSSBOW
            lower.contains("bow") -> WeaponStyle.BOW
            lower.contains("dagger") || lower.contains("knife") || lower.contains("dirk") || lower.contains("stiletto") -> WeaponStyle.DAGGER
            lower.contains("axe") || lower.contains("halberd") || lower.contains("cleaver") -> WeaponStyle.AXE
            lower.contains("mace") || lower.contains("hammer") || lower.contains("flail") || lower.contains("club") || lower.contains("maul") -> WeaponStyle.MACE
            lower.contains("staff") || lower.contains("quarterstaff") || lower.contains("pole") -> WeaponStyle.STAFF
            lower.contains("dart") || lower.contains("sling") || lower.contains("javelin") || lower.contains("shuriken") -> WeaponStyle.THROWN
            lower.contains("sword") || lower.contains("blade") || lower.contains("scimitar") || lower.contains("katana") || lower.contains("rapier") || lower.contains("sabre") -> WeaponStyle.SWORD
            weaponCode == DB_WEAPON_ONE_HAND_BLUNT || weaponCode == DB_WEAPON_TWO_HANDED_BLUNT -> WeaponStyle.MACE
            weaponCode == DB_WEAPON_ONE_HAND_EDGED || weaponCode == DB_WEAPON_TWO_HANDED_SHARP -> WeaponStyle.SWORD
            else -> WeaponStyle.UNARMED
        }
    }

    private fun mapWeaponTypeLabel(rawType: Int, weaponCode: Int): String = when (rawType) {
        DB_TYPE_PROJECTILE -> "Projectile"
        DB_TYPE_WEAPON -> when (weaponCode) {
            DB_WEAPON_ONE_HAND_BLUNT -> "1H Blunt"
            DB_WEAPON_TWO_HANDED_BLUNT -> "2H Blunt"
            DB_WEAPON_ONE_HAND_EDGED -> "1H Sharp"
            DB_WEAPON_TWO_HANDED_SHARP -> "2H Sharp"
            else -> "Weapon"
        }
        else -> ""
    }

    private fun toCopper(cost: Int, costType: Int): Long {
        val amount = cost.coerceAtLeast(0).toLong()
        return when (costType) {
            DB_COST_COPPER -> amount * CurrencyHelper.COPPER_PER_COPPER
            DB_COST_SILVER -> amount * CurrencyHelper.COPPER_PER_SILVER
            DB_COST_GOLD -> amount * CurrencyHelper.COPPER_PER_GOLD
            DB_COST_PLATINUM -> amount * CurrencyHelper.COPPER_PER_PLATINUM
            DB_COST_RUNIC -> amount * CurrencyHelper.COPPER_PER_RUNIC
            DB_COST_IRIDIUM -> amount * CurrencyHelper.COPPER_PER_IRIDIUM
            else -> amount
        }
    }

    companion object {
        private const val DEFAULT_SPEED = 1200
        private const val DEFAULT_LIGHT_BONUS = 150
        private const val DEFAULT_CONTAINER_CAPACITY = 200

        private const val DB_TYPE_ARMOR = 0
        private const val DB_TYPE_WEAPON = 1
        private const val DB_TYPE_PROJECTILE = 2
        private const val DB_TYPE_FOOD = 4
        private const val DB_TYPE_POTION = 5
        private const val DB_TYPE_LIGHT = 6
        private const val DB_TYPE_KEY = 7
        private const val DB_TYPE_CONTAINER = 8
        private const val DB_TYPE_SCROLL = 9

        private const val DB_WORN_OFF_HAND = 12

        private const val DB_WEAPON_ONE_HAND_BLUNT = 0
        private const val DB_WEAPON_TWO_HANDED_BLUNT = 1
        private const val DB_WEAPON_ONE_HAND_EDGED = 2
        private const val DB_WEAPON_TWO_HANDED_SHARP = 3

        private const val DB_COST_COPPER = 0
        private const val DB_COST_SILVER = 1
        private const val DB_COST_GOLD = 2
        private const val DB_COST_PLATINUM = 3
        private const val DB_COST_RUNIC = 4
        private const val DB_COST_IRIDIUM = 5
    }
}
