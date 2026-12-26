package com.mudreimagined.features.items

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.PlayerCharacter

/**
 * Result of moving an item into or out of a container.
 *
 * @property item The item that was transferred.
 * @property container The container that received or released the item.
 * @property containerUsedWeight Total weight of items inside [container] after the transfer.
 * @property containerCapacityWeight Maximum weight [container] can hold.
 * @property playerEncumbrance Updated total character encumbrance after the transfer.
 */
data class ContainerTransferResult(
    val item: ItemInstance,
    val container: ItemInstance,
    val containerUsedWeight: Int,
    val containerCapacityWeight: Int,
    val playerEncumbrance: Int,
)

/**
 * Snapshot of a container's contents and weight utilization for `look in <bag>`.
 *
 * @property container The inspected container instance.
 * @property contents Immutable snapshot of items inside the container.
 * @property usedWeight Combined weight of all contained items.
 * @property capacityWeight Maximum weight capacity of the container.
 * @property playerEncumbrance Current total character encumbrance.
 */
data class ContainerInspectResult(
    val container: ItemInstance,
    val contents: List<ItemInstance>,
    val usedWeight: Int,
    val capacityWeight: Int,
    val playerEncumbrance: Int,
)

/**
 * Domain service governing bag and container interactions (F-014):
 * `put <item> in <bag>`, `get <item> from <bag>`, and `look in <bag>`.
 */
interface ContainerService {
    /**
     * Moves an unequipped inventory item matching [itemQuery] into a carried or worn container
     * matching [containerQuery], enforcing container capacity and cycle rules.
     *
     * @param player Acting player character.
     * @param itemQuery Exact or partial name of the item to store.
     * @param containerQuery Exact or partial name of the target container.
     * @return [Result.success] with [ContainerTransferResult], or [Result.failure] with a reason.
     */
    fun putInContainer(
        player: PlayerCharacter,
        itemQuery: String,
        containerQuery: String,
    ): Result<ContainerTransferResult>

    /**
     * Retrieves an item matching [itemQuery] from a carried or worn container matching
     * [containerQuery] back into the player's top-level inventory.
     *
     * @param player Acting player character.
     * @param itemQuery Exact or partial name of the item inside the container.
     * @param containerQuery Exact or partial name of the source container.
     * @return [Result.success] with [ContainerTransferResult], or [Result.failure] with a reason.
     */
    fun getFromContainer(
        player: PlayerCharacter,
        itemQuery: String,
        containerQuery: String,
    ): Result<ContainerTransferResult>

    /**
     * Inspects the contents and remaining weight capacity of a carried or worn container
     * matching [containerQuery].
     *
     * @param player Acting player character.
     * @param containerQuery Exact or partial name of the container to inspect.
     * @return [Result.success] with [ContainerInspectResult], or [Result.failure] with a reason.
     */
    fun inspectContainer(
        player: PlayerCharacter,
        containerQuery: String,
    ): Result<ContainerInspectResult>
}

/**
 * Default stateless implementation of [ContainerService].
 */
class DefaultContainerService : ContainerService {

    override fun putInContainer(
        player: PlayerCharacter,
        itemQuery: String,
        containerQuery: String,
    ): Result<ContainerTransferResult> {
        val cleanItemQuery = itemQuery.trim()
        val cleanContainerQuery = containerQuery.trim()
        if (cleanItemQuery.isEmpty() || cleanContainerQuery.isEmpty()) {
            return Result.failure(IllegalArgumentException("Usage: put <item> in <container>"))
        }

        val container = findContainer(player, cleanContainerQuery)
            ?: return Result.failure(
                IllegalArgumentException("You don't have a container matching '$containerQuery'."),
            )

        if (!container.isContainer) {
            return Result.failure(
                IllegalArgumentException("${container.template.name} is not a container."),
            )
        }

        val itemIndex = findInventoryItemIndex(player.inventory, cleanItemQuery, excludeInstanceId = container.instanceId)
        if (itemIndex < 0) {
            // Check whether the player tried to put the container inside itself
            val selfMatch = player.inventory.any {
                it.instanceId == container.instanceId &&
                    it.template.name.contains(cleanItemQuery, ignoreCase = true)
            }
            if (selfMatch) {
                return Result.failure(
                    IllegalArgumentException("You cannot put ${container.template.name} inside itself."),
                )
            }
            return Result.failure(
                IllegalArgumentException("You aren't carrying '$itemQuery' in your pack."),
            )
        }

        val item = player.inventory[itemIndex]
        if (item.instanceId == container.instanceId || containsInstance(item, container.instanceId)) {
            return Result.failure(
                IllegalArgumentException("You cannot put ${item.template.name} inside ${container.template.name}."),
            )
        }

        val currentWeight = container.contentsWeight()
        val itemWeight = item.totalWeight()
        val capacity = container.template.containerCapacityWeight
        if (currentWeight + itemWeight > capacity) {
            val remaining = (capacity - currentWeight).coerceAtLeast(0)
            return Result.failure(
                IllegalArgumentException(
                    "${container.template.name} cannot hold ${item.template.name} (needs $itemWeight weight, only $remaining/$capacity capacity left).",
                ),
            )
        }

        player.inventory.removeAt(itemIndex)
        container.contents.add(item)

        return Result.success(
            ContainerTransferResult(
                item = item,
                container = container,
                containerUsedWeight = container.contentsWeight(),
                containerCapacityWeight = capacity,
                playerEncumbrance = CharacterFormulas.calculateCurrentEncumbrance(player),
            ),
        )
    }

    override fun getFromContainer(
        player: PlayerCharacter,
        itemQuery: String,
        containerQuery: String,
    ): Result<ContainerTransferResult> {
        val cleanItemQuery = itemQuery.trim()
        val cleanContainerQuery = containerQuery.trim()
        if (cleanItemQuery.isEmpty() || cleanContainerQuery.isEmpty()) {
            return Result.failure(IllegalArgumentException("Usage: get <item> from <container>"))
        }

        val container = findContainer(player, cleanContainerQuery)
            ?: return Result.failure(
                IllegalArgumentException("You don't have a container matching '$containerQuery'."),
            )

        if (!container.isContainer) {
            return Result.failure(
                IllegalArgumentException("${container.template.name} is not a container."),
            )
        }

        val itemIndex = findInventoryItemIndex(container.contents, cleanItemQuery)
        if (itemIndex < 0) {
            return Result.failure(
                IllegalArgumentException("You don't see '$itemQuery' inside ${container.template.name}."),
            )
        }

        val item = container.contents.removeAt(itemIndex)
        player.inventory.add(item)

        return Result.success(
            ContainerTransferResult(
                item = item,
                container = container,
                containerUsedWeight = container.contentsWeight(),
                containerCapacityWeight = container.template.containerCapacityWeight,
                playerEncumbrance = CharacterFormulas.calculateCurrentEncumbrance(player),
            ),
        )
    }

    override fun inspectContainer(
        player: PlayerCharacter,
        containerQuery: String,
    ): Result<ContainerInspectResult> {
        val cleanQuery = containerQuery.trim()
        if (cleanQuery.isEmpty()) {
            return Result.failure(IllegalArgumentException("Look in which container?"))
        }

        val container = findContainer(player, cleanQuery)
            ?: return Result.failure(
                IllegalArgumentException("You don't have a container matching '$containerQuery'."),
            )

        if (!container.isContainer) {
            return Result.failure(
                IllegalArgumentException("${container.template.name} is not a container."),
            )
        }

        return Result.success(
            ContainerInspectResult(
                container = container,
                contents = container.contents.toList(),
                usedWeight = container.contentsWeight(),
                capacityWeight = container.template.containerCapacityWeight,
                playerEncumbrance = CharacterFormulas.calculateCurrentEncumbrance(player),
            ),
        )
    }

    private fun findContainer(player: PlayerCharacter, query: String): ItemInstance? {
        val allCandidates = player.inventory + player.equipped.values
        val containers = allCandidates.filter { it.isContainer }
        return containers.firstOrNull { it.template.name.equals(query, ignoreCase = true) }
            ?: containers.firstOrNull { it.template.name.contains(query, ignoreCase = true) }
            ?: allCandidates.firstOrNull { it.template.name.equals(query, ignoreCase = true) }
            ?: allCandidates.firstOrNull { it.template.name.contains(query, ignoreCase = true) }
    }

    private fun findInventoryItemIndex(
        items: List<ItemInstance>,
        query: String,
        excludeInstanceId: String? = null,
    ): Int {
        val exact = items.indexOfFirst {
            it.instanceId != excludeInstanceId && it.template.name.equals(query, ignoreCase = true)
        }
        if (exact >= 0) return exact
        return items.indexOfFirst {
            it.instanceId != excludeInstanceId && it.template.name.contains(query, ignoreCase = true)
        }
    }

    private fun containsInstance(root: ItemInstance, targetInstanceId: String): Boolean {
        for (child in root.contents) {
            if (child.instanceId == targetInstanceId || containsInstance(child, targetInstanceId)) {
                return true
            }
        }
        return false
    }
}
