package com.mudreimagined.features.economy

import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.ItemCatalogRepository
import com.mudreimagined.features.items.ItemInstance
import com.mudreimagined.features.items.ItemTemplate
import com.mudreimagined.features.reputation.ReputationService
import kotlin.math.roundToLong

/**
 * Domain service governing merchant shops, live stock tracking, charm/reputation pricing,
 * lawful shop refusal, appraisal, and atomic Sell All Junk (F-015).
 */
interface ShopService {
    /**
     * Returns the catalog listing with live stock and personalized buy prices for [shopId].
     *
     * @param player Viewing player character.
     * @param shopId Target shop identifier.
     * @return [Result.success] with list of [ShopListingEntry], or [Result.failure] if shop is missing or access is refused.
     */
    fun listStock(player: PlayerCharacter, shopId: Int): Result<List<ShopListingEntry>>

    /**
     * Purchases one unit of an item matching [itemQuery] from [shopId], enforcing stock limits,
     * lawful reputation access, and 6-tier currency deduction.
     *
     * @param player Purchasing player character.
     * @param shopId Target shop identifier.
     * @param itemQuery Exact or partial item name.
     * @return [Result.success] with [ShopBuyResult], or [Result.failure] with a player-facing reason.
     */
    fun buyItem(player: PlayerCharacter, shopId: Int, itemQuery: String): Result<ShopBuyResult>

    /**
     * Sells one unequipped, non-loyal item matching [itemQuery] from the player's inventory to [shopId].
     *
     * @param player Selling player character.
     * @param shopId Target shop identifier.
     * @param itemQuery Exact or partial item name in inventory.
     * @return [Result.success] with [ShopSellResult], or [Result.failure] with a player-facing reason.
     */
    fun sellItem(player: PlayerCharacter, shopId: Int, itemQuery: String): Result<ShopSellResult>

    /**
     * Atomically sells all unequipped, non-loyal items marked as junk (`isJunk == true`)
     * from the player's inventory to [shopId] (F-015.3).
     *
     * @param player Selling player character.
     * @param shopId Target shop identifier.
     * @return [Result.success] with [SellAllJunkResult], or [Result.failure] if refused or no sellable junk exists.
     */
    fun sellAllJunk(player: PlayerCharacter, shopId: Int): Result<SellAllJunkResult>

    /**
     * Appraises an item matching [itemQuery] (in inventory, equipped, or shop catalog),
     * reporting base value and effective buy/sell prices adjusted by Charm and Reputation.
     *
     * @param player Appraising player character.
     * @param itemQuery Exact or partial item name.
     * @param shopId Optional shop ID for markup/payout context (defaults to standard rates when null).
     * @return [Result.success] with [ShopAppraiseResult], or [Result.failure] if not found.
     */
    fun appraiseItem(player: PlayerCharacter, itemQuery: String, shopId: Int? = null): Result<ShopAppraiseResult>

    /**
     * Computes the effective buy price in copper for [item] at [shop] for [player].
     */
    fun calculateBuyPriceCopper(player: PlayerCharacter, item: ItemTemplate, shop: ShopDefinition? = null): Long

    /**
     * Computes the effective sell payout in copper for [item] at [shop] for [player].
     */
    fun calculateSellPayoutCopper(player: PlayerCharacter, item: ItemTemplate, shop: ShopDefinition? = null): Long
}

/**
 * Default implementation of [ShopService] wired via DI to [ShopRepository],
 * [ItemCatalogRepository], and [ReputationService].
 */
class DefaultShopService(
    private val shopRepository: ShopRepository,
    private val itemCatalog: ItemCatalogRepository,
    private val reputationService: ReputationService,
) : ShopService {

    companion object {
        const val BASELINE_CHARM = 50
        const val CHARM_BUY_STEP_PER_POINT = 0.004
        const val CHARM_SELL_STEP_PER_POINT = 0.004
        const val MIN_CHARM_BUY_MULTIPLIER = 0.75
        const val MAX_CHARM_BUY_MULTIPLIER = 1.25
        const val MIN_CHARM_SELL_MULTIPLIER = 0.75
        const val MAX_CHARM_SELL_MULTIPLIER = 1.25
        const val PERCENT_DIVISOR = 100.0
        const val MIN_TRANSACTION_COPPER = 1L
    }

    override fun listStock(player: PlayerCharacter, shopId: Int): Result<List<ShopListingEntry>> {
        val shop = resolveAndAuthorizeShop(player, shopId).getOrElse { return Result.failure(it) }
        val entries = synchronized(shop) {
            shop.stock.values.mapNotNull { entry ->
                val template = itemCatalog.getById(entry.itemId) ?: return@mapNotNull null
                ShopListingEntry(
                    item = template,
                    currentStock = entry.currentStock,
                    maxStock = entry.maxStock,
                    buyPriceCopper = calculateBuyPriceCopper(player, template, shop.definition),
                )
            }
        }
        return Result.success(entries)
    }

    override fun buyItem(player: PlayerCharacter, shopId: Int, itemQuery: String): Result<ShopBuyResult> {
        val cleanQuery = itemQuery.trim()
        if (cleanQuery.isEmpty()) {
            return Result.failure(IllegalArgumentException("Buy what? Specify an item name."))
        }

        val shop = resolveAndAuthorizeShop(player, shopId).getOrElse { return Result.failure(it) }

        return synchronized(shop) {
            val matched = findShopStockEntry(shop, cleanQuery)
                ?: return@synchronized Result.failure(
                    IllegalArgumentException("${shop.definition.name} does not carry '$itemQuery'."),
                )
            val (stockEntry, template) = matched

            if (stockEntry.currentStock <= 0) {
                return@synchronized Result.failure(
                    IllegalStateException("${shop.definition.name} is currently out of stock on ${template.name}."),
                )
            }

            val priceCopper = calculateBuyPriceCopper(player, template, shop.definition)
            if (player.totalCopper < priceCopper) {
                return@synchronized Result.failure(
                    IllegalStateException(
                        "${template.name} costs ${CurrencyHelper.breakdown(priceCopper).formatText()}, which you cannot afford.",
                    ),
                )
            }

            val instance = itemCatalog.createInstance(template.id)
                ?: return@synchronized Result.failure(
                    IllegalStateException("Unable to conjure item #${template.id} from catalog."),
                )

            player.totalCopper -= priceCopper
            val updatedStock = stockEntry.currentStock - 1
            stockEntry.currentStock = updatedStock
            shopRepository.updateStock(shopId, template.id, updatedStock)
            player.inventory.add(instance)

            Result.success(
                ShopBuyResult(
                    shopId = shopId,
                    shopName = shop.definition.name,
                    item = instance,
                    pricePaidCopper = priceCopper,
                    remainingStock = updatedStock,
                ),
            )
        }
    }

    override fun sellItem(player: PlayerCharacter, shopId: Int, itemQuery: String): Result<ShopSellResult> {
        val cleanQuery = itemQuery.trim()
        if (cleanQuery.isEmpty()) {
            return Result.failure(IllegalArgumentException("Sell what? Specify an item name."))
        }

        val shop = resolveAndAuthorizeShop(player, shopId).getOrElse { return Result.failure(it) }

        val idx = findPlayerInventoryIndex(player.inventory, cleanQuery)
        if (idx < 0) {
            return Result.failure(
                IllegalArgumentException("You aren't carrying '$itemQuery' in your pack (unequip worn gear first)."),
            )
        }

        val item = player.inventory[idx]
        if (item.isLoyal) {
            return Result.failure(
                IllegalStateException("${item.template.name} is loyal to you and cannot be sold."),
            )
        }

        val payoutCopper = calculateSellPayoutCopper(player, item.template, shop.definition)
        player.inventory.removeAt(idx)
        player.totalCopper += payoutCopper

        synchronized(shop) {
            val stockEntry = shop.stock[item.template.id]
            if (stockEntry != null && stockEntry.currentStock < stockEntry.maxStock) {
                stockEntry.currentStock += 1
                shopRepository.updateStock(shopId, item.template.id, stockEntry.currentStock)
            }
        }

        return Result.success(
            ShopSellResult(
                shopId = shopId,
                shopName = shop.definition.name,
                item = item,
                payoutCopper = payoutCopper,
            ),
        )
    }

    override fun sellAllJunk(player: PlayerCharacter, shopId: Int): Result<SellAllJunkResult> {
        val shop = resolveAndAuthorizeShop(player, shopId).getOrElse { return Result.failure(it) }

        // Partition unequipped inventory junk into sellable vs loyal-protected items
        val junkItems = player.inventory.filter { it.isJunk }
        val loyalJunkCount = junkItems.count { it.isLoyal }
        val sellableJunk = junkItems.filter { !it.isLoyal }

        if (sellableJunk.isEmpty()) {
            val reason = if (loyalJunkCount > 0) {
                "You have no sellable junk ($loyalJunkCount loyal junk item(s) were protected)."
            } else {
                "You have no unequipped junk items to sell."
            }
            return Result.failure(IllegalStateException(reason))
        }

        val soldLines = mutableListOf<SoldJunkLine>()
        var totalEarned = 0L

        // Compute all payouts first, then commit inventory removal and currency payout atomically
        for (item in sellableJunk) {
            val payout = calculateSellPayoutCopper(player, item.template, shop.definition)
            soldLines += SoldJunkLine(
                itemId = item.template.id,
                itemName = item.template.name,
                payoutCopper = payout,
            )
            totalEarned += payout
        }

        val soldIds = sellableJunk.map { it.instanceId }.toSet()
        player.inventory.removeAll { it.instanceId in soldIds }
        player.totalCopper += totalEarned

        return Result.success(
            SellAllJunkResult(
                shopId = shopId,
                shopName = shop.definition.name,
                soldItems = soldLines,
                totalEarnedCopper = totalEarned,
                skippedLoyalCount = loyalJunkCount,
            ),
        )
    }

    override fun appraiseItem(
        player: PlayerCharacter,
        itemQuery: String,
        shopId: Int?,
    ): Result<ShopAppraiseResult> {
        val cleanQuery = itemQuery.trim()
        if (cleanQuery.isEmpty()) {
            return Result.failure(IllegalArgumentException("Appraise what? Specify an item name."))
        }

        val shopDef = shopId?.let { shopRepository.getShop(it)?.definition }
        val template = findItemTemplateForAppraisal(player, cleanQuery)
            ?: return Result.failure(IllegalArgumentException("Could not find '$itemQuery' to appraise."))

        val charmBuyMult = computeCharmBuyMultiplier(player.effectiveStats().charm)
        val repMult = reputationService.shopPriceMultiplier(reputationService.getTier(player))
        val buyPrice = calculateBuyPriceCopper(player, template, shopDef)
        val sellPayout = calculateSellPayoutCopper(player, template, shopDef)

        return Result.success(
            ShopAppraiseResult(
                item = template,
                baseValueCopper = template.priceCopper,
                buyPriceCopper = buyPrice,
                sellPayoutCopper = sellPayout,
                charmBuyMultiplier = charmBuyMult,
                reputationMultiplier = repMult,
            ),
        )
    }

    override fun calculateBuyPriceCopper(
        player: PlayerCharacter,
        item: ItemTemplate,
        shop: ShopDefinition?,
    ): Long {
        val markupFactor = (shop?.buyMarkupPercent ?: ShopDefinition.DEFAULT_BUY_MARKUP_PERCENT) / PERCENT_DIVISOR
        val charmMult = computeCharmBuyMultiplier(player.effectiveStats().charm)
        val repMult = reputationService.shopPriceMultiplier(reputationService.getTier(player))
        val raw = item.priceCopper * markupFactor * charmMult * repMult
        return raw.roundToLong().coerceAtLeast(MIN_TRANSACTION_COPPER)
    }

    override fun calculateSellPayoutCopper(
        player: PlayerCharacter,
        item: ItemTemplate,
        shop: ShopDefinition?,
    ): Long {
        val sellRatio = (shop?.sellPayoutPercent ?: ShopDefinition.DEFAULT_SELL_PAYOUT_PERCENT) / PERCENT_DIVISOR
        val charmMult = computeCharmSellMultiplier(player.effectiveStats().charm)
        val repMult = reputationService.shopPriceMultiplier(reputationService.getTier(player))
        // Better reputation (lower repMult) yields higher sell payout; worse reputation yields lower payout
        val repSellFactor = 1.0 / repMult
        val buyPrice = calculateBuyPriceCopper(player, item, shop)
        val raw = item.priceCopper * sellRatio * charmMult * repSellFactor
        return raw.roundToLong().coerceIn(MIN_TRANSACTION_COPPER, buyPrice)
    }

    private fun resolveAndAuthorizeShop(player: PlayerCharacter, shopId: Int): Result<ShopState> {
        val shop = shopRepository.getShop(shopId)
            ?: return Result.failure(IllegalArgumentException("There is no merchant shop #$shopId here."))

        val tier = reputationService.getTier(player)
        if (shop.definition.isLawful && reputationService.isLawfulShopRefused(tier)) {
            return Result.failure(
                IllegalStateException(
                    "The merchant at ${shop.definition.name} refuses to trade with a ${tier.displayName}!",
                ),
            )
        }

        if (shop.definition.minLevel > 0 && player.level < shop.definition.minLevel) {
            return Result.failure(
                IllegalStateException(
                    "${shop.definition.name} only serves adventurers of level ${shop.definition.minLevel} or higher.",
                ),
            )
        }

        if (shop.definition.classLimit > 0 && player.charClass.id != shop.definition.classLimit) {
            return Result.failure(
                IllegalStateException("${shop.definition.name} only serves members of its guild class."),
            )
        }

        return Result.success(shop)
    }

    private fun computeCharmBuyMultiplier(charm: Int): Double {
        val delta = charm - BASELINE_CHARM
        return (1.0 - delta * CHARM_BUY_STEP_PER_POINT)
            .coerceIn(MIN_CHARM_BUY_MULTIPLIER, MAX_CHARM_BUY_MULTIPLIER)
    }

    private fun computeCharmSellMultiplier(charm: Int): Double {
        val delta = charm - BASELINE_CHARM
        return (1.0 + delta * CHARM_SELL_STEP_PER_POINT)
            .coerceIn(MIN_CHARM_SELL_MULTIPLIER, MAX_CHARM_SELL_MULTIPLIER)
    }

    private fun findShopStockEntry(shop: ShopState, query: String): Pair<ShopStockEntry, ItemTemplate>? {
        val resolved = shop.stock.values.mapNotNull { entry ->
            itemCatalog.getById(entry.itemId)?.let { entry to it }
        }
        return resolved.firstOrNull { (_, t) -> t.name.equals(query, ignoreCase = true) }
            ?: resolved.firstOrNull { (_, t) -> t.name.contains(query, ignoreCase = true) }
    }

    private fun findPlayerInventoryIndex(inventory: List<ItemInstance>, query: String): Int {
        val exact = inventory.indexOfFirst { it.template.name.equals(query, ignoreCase = true) }
        if (exact >= 0) return exact
        return inventory.indexOfFirst { it.template.name.contains(query, ignoreCase = true) }
    }

    private fun findItemTemplateForAppraisal(player: PlayerCharacter, query: String): ItemTemplate? {
        val owned = (player.inventory + player.equipped.values).map { it.template }
        return owned.firstOrNull { it.name.equals(query, ignoreCase = true) }
            ?: owned.firstOrNull { it.name.contains(query, ignoreCase = true) }
            ?: itemCatalog.findByName(query)
    }
}
