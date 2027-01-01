package com.mudreimagined.features.economy

import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.ItemLocationType
import com.mudreimagined.features.items.ItemTemplate
import com.mudreimagined.features.realm.RealmSchemaResolver
import com.mudreimagined.shared.database.DataSourceProvider
import java.util.concurrent.ConcurrentHashMap

/**
 * Static metadata describing a merchant shop in the realm (F-015).
 *
 * @property id Unique shop identifier matching `content.shops.id` and `RoomData.shopId`.
 * @property name Display name of the shop.
 * @property description Short flavor description shown when listing or entering the shop.
 * @property shopTypeId Legacy/normalized shop category identifier (`content.shops.shoptype` / `state.shops.shop_type_id`).
 * @property isLawful When `true`, lawful town rules apply and Criminal/Evil players are refused service.
 * @property minLevel Optional minimum character level required to trade (0 = unrestricted).
 * @property maxLevel Optional maximum character level allowed to trade (0 = unrestricted).
 * @property classLimit Optional class ID restriction (0 = unrestricted).
 * @property buyMarkupPercent Percentage multiplier applied to item base price when buying (100 = 1.0x).
 * @property sellPayoutPercent Percentage of item base price paid to players when selling (50 = 0.5x).
 */
data class ShopDefinition(
    val id: Int,
    val name: String,
    val description: String,
    val shopTypeId: Int = 0,
    val isLawful: Boolean = true,
    val minLevel: Int = 0,
    val maxLevel: Int = 0,
    val classLimit: Int = 0,
    val buyMarkupPercent: Int = DEFAULT_BUY_MARKUP_PERCENT,
    val sellPayoutPercent: Int = DEFAULT_SELL_PAYOUT_PERCENT,
) {
    companion object {
        const val DEFAULT_BUY_MARKUP_PERCENT = 100
        const val DEFAULT_SELL_PAYOUT_PERCENT = 50
        const val SHOP_TYPE_TRAINING = 8
    }
}

/**
 * Live inventory stock entry for a single item sold by a shop.
 *
 * @property itemId Catalog item template ID (`content.items.id`).
 * @property maxStock Maximum stock the shop can hold.
 * @property normalStock Baseline target stock quantity.
 * @property currentStock Current live quantity available for purchase.
 * @property regenTimeSeconds Interval in seconds between restock rolls.
 * @property regenNumber Number of units regenerated per successful restock roll.
 * @property regenPercent Percentage chance (0..100) to restock on each interval.
 */
data class ShopStockEntry(
    val itemId: Int,
    val maxStock: Int,
    val normalStock: Int,
    var currentStock: Int,
    val regenTimeSeconds: Int = DEFAULT_REGEN_TIME_SECONDS,
    val regenNumber: Int = DEFAULT_REGEN_NUMBER,
    val regenPercent: Int = DEFAULT_REGEN_PERCENT,
) {
    companion object {
        const val DEFAULT_REGEN_TIME_SECONDS = 300
        const val DEFAULT_REGEN_NUMBER = 1
        const val DEFAULT_REGEN_PERCENT = 100
    }
}

/**
 * Live runtime state of a shop, combining its static [definition] with mutable [stock] keyed by item ID.
 */
data class ShopState(
    val definition: ShopDefinition,
    val stock: MutableMap<Int, ShopStockEntry>,
)

/**
 * Player-facing shop listing line including live stock and personalized buy price.
 */
data class ShopListingEntry(
    val item: ItemTemplate,
    val currentStock: Int,
    val maxStock: Int,
    val buyPriceCopper: Long,
)

/**
 * Result of purchasing an item from a shop.
 */
data class ShopBuyResult(
    val shopId: Int,
    val shopName: String,
    val item: ItemInstance,
    val pricePaidCopper: Long,
    val remainingStock: Int,
)

/**
 * Result of selling a single item to a shop.
 */
data class ShopSellResult(
    val shopId: Int,
    val shopName: String,
    val item: ItemInstance,
    val payoutCopper: Long,
)

/**
 * Result of appraising an item for a player, exposing base value and effective buy/sell prices.
 */
data class ShopAppraiseResult(
    val item: ItemTemplate,
    val baseValueCopper: Long,
    val buyPriceCopper: Long,
    val sellPayoutCopper: Long,
    val charmBuyMultiplier: Double,
    val reputationMultiplier: Double,
)

/**
 * Single sold item line included in a [SellAllJunkResult] summary.
 */
data class SoldJunkLine(
    val itemId: Int,
    val itemName: String,
    val payoutCopper: Long,
)

/**
 * Atomic summary returned by `ShopService.sellAllJunk` (F-015.3).
 *
 * @property shopId Shop where the junk was sold.
 * @property shopName Name of the shop.
 * @property soldItems Itemized list of sold junk items and individual payouts.
 * @property totalEarnedCopper Total copper credited to the player.
 * @property skippedLoyalCount Number of junk-flagged items skipped because they are loyal/soulbound.
 */
data class SellAllJunkResult(
    val shopId: Int,
    val shopName: String,
    val soldItems: List<SoldJunkLine>,
    val totalEarnedCopper: Long,
    val skippedLoyalCount: Int,
)

/**
 * Repository contract providing shop definitions and live per-shop stock state (F-015).
 */
interface ShopRepository {
    /**
     * Retrieves the live [ShopState] for [shopId], or `null` if no such shop exists.
     */
    fun getShop(shopId: Int): ShopState?

    /**
     * Returns all known shops in the realm.
     */
    fun allShops(): List<ShopState>

    /**
     * Persists an updated live stock count for [itemId] in [shopId].
     */
    fun updateStock(shopId: Int, itemId: Int, newStock: Int)
}

/**
 * In-memory [ShopRepository] seeded with distinct Newhaven shops:
 * Weaponry, Armory, Apothecary, and General Store.
 */
class InMemoryShopRepository(
    seedShops: List<ShopState> = defaultNewhavenShops(),
) : ShopRepository {

    private val shopsById = ConcurrentHashMap<Int, ShopState>().apply {
        for (shop in seedShops) {
            put(shop.definition.id, shop)
        }
    }

    override fun getShop(shopId: Int): ShopState? = shopsById[shopId]

    override fun allShops(): List<ShopState> = shopsById.values.toList()

    override fun updateStock(shopId: Int, itemId: Int, newStock: Int) {
        val state = shopsById[shopId] ?: return
        synchronized(state) {
            val entry = state.stock[itemId] ?: return
            entry.currentStock = newStock.coerceIn(0, entry.maxStock)
        }
    }

    companion object {
        const val SHOP_ID_WEAPONRY = 1
        const val SHOP_ID_ARMORY = 2
        const val SHOP_ID_APOTHECARY = 3
        const val SHOP_ID_GENERAL_STORE = 4

        const val SHOP_TYPE_WEAPONRY = 1
        const val SHOP_TYPE_ARMORY = 2
        const val SHOP_TYPE_APOTHECARY = 3
        const val SHOP_TYPE_GENERAL = 4

        private const val STOCK_COMMON = 10
        private const val STOCK_STANDARD = 5
        private const val STOCK_UNCOMMON = 3
        private const val STOCK_RARE = 2

        /**
         * Builds the default seeded Newhaven merchant shops with distinct catalogs and live stock.
         */
        fun defaultNewhavenShops(): List<ShopState> = listOf(
            ShopState(
                definition = ShopDefinition(
                    id = SHOP_ID_WEAPONRY,
                    name = "Newhaven Weaponry",
                    description = "Racks of forged blades, maces, axes, and daggers line the smithy walls.",
                    shopTypeId = SHOP_TYPE_WEAPONRY,
                    isLawful = true,
                ),
                stock = linkedMapOf(
                    1 to ShopStockEntry(itemId = 1, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    2 to ShopStockEntry(itemId = 2, maxStock = STOCK_STANDARD, normalStock = STOCK_STANDARD, currentStock = STOCK_STANDARD),
                    3 to ShopStockEntry(itemId = 3, maxStock = STOCK_UNCOMMON, normalStock = STOCK_UNCOMMON, currentStock = STOCK_UNCOMMON),
                    4 to ShopStockEntry(itemId = 4, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    5 to ShopStockEntry(itemId = 5, maxStock = STOCK_STANDARD, normalStock = STOCK_STANDARD, currentStock = STOCK_STANDARD),
                    6 to ShopStockEntry(itemId = 6, maxStock = STOCK_STANDARD, normalStock = STOCK_STANDARD, currentStock = STOCK_STANDARD),
                    7 to ShopStockEntry(itemId = 7, maxStock = STOCK_RARE, normalStock = STOCK_RARE, currentStock = STOCK_RARE),
                    8 to ShopStockEntry(itemId = 8, maxStock = STOCK_RARE, normalStock = STOCK_RARE, currentStock = STOCK_RARE),
                ),
            ),
            ShopState(
                definition = ShopDefinition(
                    id = SHOP_ID_ARMORY,
                    name = "Newhaven Armory",
                    description = "Polished shields, mail hauberks, leather jerkins, and iron helms stand on wooden forms.",
                    shopTypeId = SHOP_TYPE_ARMORY,
                    isLawful = true,
                ),
                stock = linkedMapOf(
                    10 to ShopStockEntry(itemId = 10, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    11 to ShopStockEntry(itemId = 11, maxStock = STOCK_STANDARD, normalStock = STOCK_STANDARD, currentStock = STOCK_STANDARD),
                    12 to ShopStockEntry(itemId = 12, maxStock = STOCK_UNCOMMON, normalStock = STOCK_UNCOMMON, currentStock = STOCK_UNCOMMON),
                    13 to ShopStockEntry(itemId = 13, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    14 to ShopStockEntry(itemId = 14, maxStock = STOCK_UNCOMMON, normalStock = STOCK_UNCOMMON, currentStock = STOCK_UNCOMMON),
                    15 to ShopStockEntry(itemId = 15, maxStock = STOCK_STANDARD, normalStock = STOCK_STANDARD, currentStock = STOCK_STANDARD),
                    16 to ShopStockEntry(itemId = 16, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    17 to ShopStockEntry(itemId = 17, maxStock = STOCK_STANDARD, normalStock = STOCK_STANDARD, currentStock = STOCK_STANDARD),
                    18 to ShopStockEntry(itemId = 18, maxStock = STOCK_STANDARD, normalStock = STOCK_STANDARD, currentStock = STOCK_STANDARD),
                    62 to ShopStockEntry(itemId = 62, maxStock = STOCK_STANDARD, normalStock = STOCK_STANDARD, currentStock = STOCK_STANDARD),
                ),
            ),
            ShopState(
                definition = ShopDefinition(
                    id = SHOP_ID_APOTHECARY,
                    name = "Newhaven Apothecary",
                    description = "Shelves of crimson healing phials, blue mana draughts, antidotes, and arcane scrolls.",
                    shopTypeId = SHOP_TYPE_APOTHECARY,
                    isLawful = true,
                ),
                stock = linkedMapOf(
                    21 to ShopStockEntry(itemId = 21, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    22 to ShopStockEntry(itemId = 22, maxStock = STOCK_STANDARD, normalStock = STOCK_STANDARD, currentStock = STOCK_STANDARD),
                    23 to ShopStockEntry(itemId = 23, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    24 to ShopStockEntry(itemId = 24, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    30 to ShopStockEntry(itemId = 30, maxStock = STOCK_RARE, normalStock = STOCK_RARE, currentStock = STOCK_RARE),
                    31 to ShopStockEntry(itemId = 31, maxStock = STOCK_RARE, normalStock = STOCK_RARE, currentStock = STOCK_RARE),
                ),
            ),
            ShopState(
                definition = ShopDefinition(
                    id = SHOP_ID_GENERAL_STORE,
                    name = "Newhaven General Store",
                    description = "An all-purpose outfitter stocked with torches, rations, packs, pouches, and travelling sundries.",
                    shopTypeId = SHOP_TYPE_GENERAL,
                    isLawful = true,
                ),
                stock = linkedMapOf(
                    20 to ShopStockEntry(itemId = 20, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    25 to ShopStockEntry(itemId = 25, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    60 to ShopStockEntry(itemId = 60, maxStock = STOCK_STANDARD, normalStock = STOCK_STANDARD, currentStock = STOCK_STANDARD),
                    61 to ShopStockEntry(itemId = 61, maxStock = STOCK_COMMON, normalStock = STOCK_COMMON, currentStock = STOCK_COMMON),
                    19 to ShopStockEntry(itemId = 19, maxStock = STOCK_RARE, normalStock = STOCK_RARE, currentStock = STOCK_RARE),
                    63 to ShopStockEntry(itemId = 63, maxStock = STOCK_RARE, normalStock = STOCK_RARE, currentStock = STOCK_RARE),
                ),
            ),
        )
    }
}

/**
 * PostgreSQL-backed [ShopRepository] reading `content.shops`, `<realm_schema>.shops`,
 * `<realm_schema>.shop_items` (falling back to `content.shop_items`), and persisting live stock updates
 * back to `<realm_schema>.shop_items` and `<realm_schema>.item_locations`.
 */
class PostgresShopRepository(
    private val dataSourceProvider: DataSourceProvider,
    private val realmSchemaResolver: RealmSchemaResolver? = null,
) : ShopRepository {

    private val shopsById: ConcurrentHashMap<Int, ShopState> by lazy { loadShopsOrFallback() }

    private fun targetSchema(): String =
        realmSchemaResolver?.defaultRealmSchema() ?: RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA

    override fun getShop(shopId: Int): ShopState? = shopsById[shopId]

    override fun allShops(): List<ShopState> = shopsById.values.toList()

    override fun updateStock(shopId: Int, itemId: Int, newStock: Int) {
        val state = shopsById[shopId] ?: return
        val clamped = synchronized(state) {
            val entry = state.stock[itemId] ?: return
            val updated = newStock.coerceIn(0, entry.maxStock)
            entry.currentStock = updated
            updated
        }
        persistStockUpdate(shopId, itemId, clamped)
    }

    private fun persistStockUpdate(shopTypeId: Int, itemId: Int, newStock: Int) {
        val schema = targetSchema()
        runCatching {
            dataSourceProvider.getConnection().use { conn ->
                val realmShopId = conn.prepareStatement(
                    "SELECT id FROM $schema.shops WHERE shop_type_id = ? LIMIT 1",
                ).use { stmt ->
                    stmt.setInt(1, shopTypeId)
                    stmt.executeQuery().use { rs -> if (rs.next()) rs.getInt("id") else null }
                } ?: return

                conn.prepareStatement(
                    """
                    UPDATE $schema.shop_items
                    SET current_stock = ?, last_restocked_at = now()
                    WHERE shop_id = ? AND item_id = ?
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.setInt(1, newStock)
                    stmt.setInt(2, realmShopId)
                    stmt.setInt(3, itemId)
                    stmt.executeUpdate()
                }

                if (newStock <= 0) {
                    conn.prepareStatement(
                        """
                        DELETE FROM $schema.item_locations
                        WHERE location_type = '${ItemLocationType.SHOP_STOCK.dbValue}'::content.item_location_type
                          AND location_id = ?
                          AND item_type_id = ?
                        """.trimIndent(),
                    ).use { stmt ->
                        stmt.setString(1, realmShopId.toString())
                        stmt.setInt(2, itemId)
                        stmt.executeUpdate()
                    }
                } else {
                    conn.prepareStatement(
                        """
                        INSERT INTO $schema.item_locations (
                            item_type_id, uses_left, location_type, location_id, created_by_player_id, delete_at_maint
                        )
                        SELECT ci.id, GREATEST(ci.uses, 0), '${ItemLocationType.SHOP_STOCK.dbValue}'::content.item_location_type, ?, NULL, false
                        FROM content.items ci
                        WHERE ci.id = ?
                          AND NOT EXISTS (
                              SELECT 1 FROM $schema.item_locations il
                              WHERE il.location_type = '${ItemLocationType.SHOP_STOCK.dbValue}'::content.item_location_type
                                AND il.location_id = ?
                                AND il.item_type_id = ci.id
                          )
                        """.trimIndent(),
                    ).use { stmt ->
                        stmt.setString(1, realmShopId.toString())
                        stmt.setInt(2, itemId)
                        stmt.setString(3, realmShopId.toString())
                        stmt.executeUpdate()
                    }
                }
            }
        }
    }

    private fun loadShopsOrFallback(): ConcurrentHashMap<Int, ShopState> {
        val loaded = runCatching { loadFromDatabase() }.getOrDefault(emptyMap())
        val map = ConcurrentHashMap<Int, ShopState>()
        if (loaded.isEmpty()) {
            for (shop in InMemoryShopRepository.defaultNewhavenShops()) {
                map[shop.definition.id] = shop
            }
        } else {
            map.putAll(loaded)
        }
        return map
    }

    private fun loadFromDatabase(): Map<Int, ShopState> {
        val schema = targetSchema()
        val definitions = linkedMapOf<Int, ShopDefinition>()
        val stockByShop = mutableMapOf<Int, MutableMap<Int, ShopStockEntry>>()

        dataSourceProvider.getConnection().use { conn ->
            conn.prepareStatement(
                """
                SELECT id, name, COALESCE(desc_a, '') AS desc_a,
                       COALESCE(type, 0) AS shop_type,
                       COALESCE(min_level, 0) AS min_level,
                       COALESCE(max_level, 0) AS max_level,
                       COALESCE(class_limit, 0) AS class_limit,
                       COALESCE(markup, 100) AS markup
                FROM content.shops
                ORDER BY id
                """.trimIndent(),
            ).use { stmt ->
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        val markup = rs.getInt("markup").takeIf { it > 0 }
                            ?: ShopDefinition.DEFAULT_BUY_MARKUP_PERCENT
                        definitions[id] = ShopDefinition(
                            id = id,
                            name = rs.getString("name")?.takeIf { it.isNotBlank() } ?: "Shop #$id",
                            description = rs.getString("desc_a") ?: "",
                            shopTypeId = rs.getInt("shop_type"),
                            isLawful = true,
                            minLevel = rs.getInt("min_level"),
                            maxLevel = rs.getInt("max_level"),
                            classLimit = rs.getInt("class_limit"),
                            buyMarkupPercent = markup,
                            sellPayoutPercent = ShopDefinition.DEFAULT_SELL_PAYOUT_PERCENT,
                        )
                    }
                }
            }

            // Prefer live realm `<schema>.shop_items` joined with `<schema>.shops`
            runCatching {
                conn.prepareStatement(
                    """
                    SELECT ss.shop_type_id AS content_shop_id,
                           si.item_id,
                           si.current_stock,
                           si.max_stock,
                           si.normal_stock,
                           si.regen_time,
                           si.regen_number,
                           si.regen_percent
                    FROM $schema.shop_items si
                    JOIN $schema.shops ss ON ss.id = si.shop_id
                    ORDER BY ss.shop_type_id, si.item_id
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.executeQuery().use { rs ->
                        while (rs.next()) {
                            val shopId = rs.getInt("content_shop_id")
                            val itemId = rs.getInt("item_id")
                            val maxStock = rs.getInt("max_stock").coerceAtLeast(1)
                            val normalStock = rs.getInt("normal_stock").coerceIn(0, maxStock)
                            val currentStock = rs.getInt("current_stock").coerceIn(0, maxStock)
                            val map = stockByShop.computeIfAbsent(shopId) { linkedMapOf() }
                            map[itemId] = ShopStockEntry(
                                itemId = itemId,
                                maxStock = maxStock,
                                normalStock = normalStock,
                                currentStock = currentStock,
                                regenTimeSeconds = rs.getInt("regen_time").coerceAtLeast(1),
                                regenNumber = rs.getInt("regen_number").coerceAtLeast(1),
                                regenPercent = rs.getInt("regen_percent").coerceIn(0, 100),
                            )
                        }
                    }
                }
            }

            // Fallback to static `content.shop_items` if realm shop_items has not yet been hydrated
            if (stockByShop.isEmpty()) {
                conn.prepareStatement(
                    """
                    SELECT shop_id, item_id, max_stock, normal_stock, regen_time, regen_number, regen_percent
                    FROM content.shop_items
                    ORDER BY shop_id, item_id
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.executeQuery().use { rs ->
                        while (rs.next()) {
                            val shopId = rs.getInt("shop_id")
                            val itemId = rs.getInt("item_id")
                            val maxStock = rs.getInt("max_stock").coerceAtLeast(1)
                            val normalStock = rs.getInt("normal_stock").coerceIn(0, maxStock)
                            val map = stockByShop.computeIfAbsent(shopId) { linkedMapOf() }
                            map[itemId] = ShopStockEntry(
                                itemId = itemId,
                                maxStock = maxStock,
                                normalStock = normalStock,
                                currentStock = normalStock,
                                regenTimeSeconds = rs.getInt("regen_time").coerceAtLeast(1),
                                regenNumber = rs.getInt("regen_number").coerceAtLeast(1),
                                regenPercent = rs.getInt("regen_percent").coerceIn(0, 100),
                            )
                        }
                    }
                }
            }
        }

        return definitions.mapValues { (id, def) ->
            ShopState(
                definition = def,
                stock = stockByShop[id] ?: linkedMapOf(),
            )
        }
    }
}
