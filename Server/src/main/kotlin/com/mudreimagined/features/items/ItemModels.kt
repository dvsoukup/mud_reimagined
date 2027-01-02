package com.mudreimagined.features.items

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class WeaponStyle(
    val wireKey: String,
    val normalVerbs: List<String>,
    val critVerbs: List<String>,
) {
    SWORD("sword", listOf("slash", "slice", "carve", "cleave", "hew"), listOf("eviscerate", "rend", "sunder")),
    DAGGER("dagger", listOf("stab", "pierce", "skewer", "lunge at", "nick"), listOf("impale", "gut", "puncture")),
    MACE("mace", listOf("smash", "bludgeon", "clobber", "crush", "pummel"), listOf("shatter", "obliterate", "pulverize")),
    AXE("axe", listOf("chop", "hack", "cleave", "hew", "split"), listOf("bisect", "decimate", "maul")),
    STAFF("staff", listOf("crack", "whack", "sweep", "thwack", "strike"), listOf("shatter", "wallop", "stagger")),
    UNARMED("unarmed", listOf("punch", "strike", "jab", "kick", "palm-strike"), listOf("devastate", "flatten", "shatter")),
    BOW("bow", listOf("shoot", "loose an arrow at", "pierce", "nick", "strike"), listOf("skewer", "impale", "pierce the heart of")),
    CROSSBOW("crossbow", listOf("shoot", "bolt", "pierce", "punch through", "strike"), listOf("impale", "shatter", "skewer")),
    THROWN("thrown", listOf("hurl at", "pelts", "strike", "nick", "pierce"), listOf("impale", "skewer", "decimate"));

    fun pickVerb(isCrit: Boolean, rng: kotlin.random.Random = kotlin.random.Random): String =
        if (isCrit) critVerbs.random(rng) else normalVerbs.random(rng)
}

enum class ItemType(val displayName: String) {
    ARMOR("Armor"),
    WEAPON("Weapon"),
    SHIELD("Shield"),
    SCROLL("Scroll"),
    POTION("Potion"),
    EDGED("Edged"),
    LIGHT("Light"),
    KEY("Key"),
    CONTAINER("Container"),
    FOOD("Food"),
    DRINK("Drink"),
    AMMO("Ammunition"),
}

/**
 * Authoritative storage location discriminator for persisted `<realm_schema>.item_locations` rows,
 * matching PostgreSQL enum type `content.item_location_type`.
 *
 * @property dbValue Exact PostgreSQL enum literal stored in `<realm_schema>.item_locations.location_type`.
 */
enum class ItemLocationType(val dbValue: String) {
    /** Visible item resting on a room floor (`location_id` -> `<realm>.rooms.id`). */
    ROOM_FLOOR("ROOM_FLOOR"),

    /** Item carried by a player (`location_id` -> `<realm>.players.id`; worn slots tracked in `<realm>.player_worn_items`). */
    PLAYER_INVENTORY("PLAYER_INVENTORY"),

    /** Hidden item concealed in a room (`location_id` -> `<realm>.rooms.id`). */
    ROOM_HIDDEN("ROOM_HIDDEN"),

    /** Item carried or held by a live mob (`location_id` -> `<realm>.mobs.id`). */
    MOB_INVENTORY("MOB_INVENTORY"),

    /** Item resting on a player or mob corpse (`location_id` -> `<realm>.corpses.id`). */
    CORPSE("CORPSE"),

    /** Live item stock inside a shop (`location_id` -> `<realm>.shops.id`). */
    SHOP_STOCK("SHOP_STOCK"),

    /** Item stored inside another container/chest item (`location_id` -> `<realm>.item_locations.id`). */
    CONTAINER("CONTAINER");

    companion object {
        /**
         * Parses a PostgreSQL `content.item_location_type` literal into an [ItemLocationType].
         *
         * @throws IllegalArgumentException if [raw] does not match any known enum literal.
         */
        fun fromDbValue(raw: String): ItemLocationType =
            entries.firstOrNull { it.dbValue.equals(raw.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("Unknown ItemLocationType: '$raw'.")
    }
}

enum class WearSlot(val slotId: String, val displayName: String) {
    WEAPON("weapon", "Weapon Hand"),
    TWO_HANDED("weapon", "Two Handed"),
    HEAD("worn-2", "Head"),
    HANDS("worn-3", "Hands"),
    FINGER("finger_left", "Finger"),
    FEET("worn-5", "Feet"),
    ARMS("worn-6", "Arms"),
    BACK("worn-7", "Back"),
    NECK("worn-8", "Neck"),
    LEGS("worn-9", "Legs"),
    WAIST("worn-10", "Waist"),
    TORSO("worn-11", "Torso"),
    OFF_HAND("worn-12", "Off-Hand"),
    WRIST("wrist_left", "Wrist"),
    EARS("worn-15", "Ears"),
    EYES("worn-18", "Eyes"),
    FACE("worn-19", "Face");

    companion object {
        const val SLOT_FINGER_LEFT = "finger_left"
        const val SLOT_FINGER_RIGHT = "finger_right"
        const val SLOT_WRIST_LEFT = "wrist_left"
        const val SLOT_WRIST_RIGHT = "wrist_right"

        val FINGER_SLOTS: List<String> = listOf(SLOT_FINGER_LEFT, SLOT_FINGER_RIGHT)
        val WRIST_SLOTS: List<String> = listOf(SLOT_WRIST_LEFT, SLOT_WRIST_RIGHT)

        /**
         * Returns the candidate equipment slot keys for a [WearSlot] in fill order.
         *
         * @param slot Target wear slot.
         * @return Ordered list of slot keys (two entries for multi-slot rings and wrists).
         */
        fun candidateSlotKeys(slot: WearSlot): List<String> = when (slot) {
            FINGER -> FINGER_SLOTS
            WRIST -> WRIST_SLOTS
            else -> listOf(slot.slotId)
        }

        /**
         * Returns a player-friendly display label for a concrete equipment slot key.
         *
         * @param slotKey Concrete slot key stored in `PlayerCharacter.equipped`.
         * @return Human-readable slot label (e.g. `"Left Finger"`, `"Right Wrist"`).
         */
        fun resolveSlotDisplayName(slotKey: String): String = when (slotKey) {
            SLOT_FINGER_LEFT -> "Left Finger"
            SLOT_FINGER_RIGHT -> "Right Finger"
            SLOT_WRIST_LEFT -> "Left Wrist"
            SLOT_WRIST_RIGHT -> "Right Wrist"
            else -> entries.firstOrNull { it.slotId == slotKey }?.displayName ?: slotKey
        }
    }
}

/**
 * Immutable static definition of an item in the game catalog.
 */
data class ItemTemplate(
    val id: Int,
    val name: String,
    val description: String,
    val itemType: ItemType,
    val wearSlot: WearSlot? = null,
    val weight: Int = 10,
    val priceCopper: Long = 10,
    val minDamage: Int = 0,
    val maxDamage: Int = 0,
    val accuracy: Int = 0,
    val speed: Int = 1200,
    val strReq: Int = 0,
    val twoHanded: Boolean = false,
    val weaponStyle: WeaponStyle = WeaponStyle.UNARMED,
    val armorClassTenths: Int = 0,   // MajorMUD stores AC in tenths (sum / 10)
    val damageResistTenths: Int = 0, // MajorMUD stores DR in tenths (sum / 10)
    val armorType: Int = 0,          // 0=none, 1-2=cloth/leather, 3-6=chain, 7-8=scale, 9=plate
    val canBackstab: Boolean = false,
    val maxUses: Int = 0,            // e.g. torch fuel or potion uses
    val lightBonus: Int = 0,
    val healAmount: Int = 0,
    val manaAmount: Int = 0,
    val curesPoison: Boolean = false,
    val teachesSpellId: Int? = null,
    val statBonuses: Map<String, Int> = emptyMap(), // "STR", "INT", "WIL", "AGI", "HLT", "CHM", "AC", "MR", "MAX_HP"
    val isRanged: Boolean = false,
    val maxRangeRooms: Int = 0,
    val ammoType: String? = null,
    val isJunk: Boolean = false,
    val isLoyal: Boolean = false,
    val isNotDroppable: Boolean = false,
    val allowedClassIds: Set<Int> = emptySet(),
    val allowedRaceIds: Set<Int> = emptySet(),
    val containerCapacityWeight: Int = 0,
    val weaponType: String = "",
    val armorTypeLabel: String = "",
) {
    /**
     * Returns the human-readable weapon type label (`"1H Blunt"`, `"2H Blunt"`, `"1H Sharp"`,
     * `"2H Sharp"`, or `"Projectile"`), falling back to a deterministic mapping from
     * [itemType], [weaponStyle], and [twoHanded] for in-memory catalog items.
     */
    fun resolvedWeaponType(): String {
        if (weaponType.isNotBlank()) return weaponType
        if (itemType != ItemType.WEAPON && itemType != ItemType.EDGED) return ""
        return when (weaponStyle) {
            WeaponStyle.BOW, WeaponStyle.CROSSBOW -> "2H Sharp"
            WeaponStyle.THROWN -> "Projectile"
            WeaponStyle.MACE, WeaponStyle.STAFF -> if (twoHanded) "2H Blunt" else "1H Blunt"
            WeaponStyle.SWORD, WeaponStyle.DAGGER, WeaponStyle.AXE -> if (twoHanded) "2H Sharp" else "1H Sharp"
            WeaponStyle.UNARMED -> if (twoHanded) "2H Blunt" else "1H Blunt"
        }
    }

    /**
     * Returns the human-readable armour type label (`"Cloth"`, `"Padded"`, `"Soft Leather"`,
     * `"Light Leather"`, `"Rigid Leather"`, `"Studded Leather"`, `"Chainmail"`, `"Scalemail"`,
     * or `"Platemail"`) for armored items (`armorType` 1..9), or `""` for unarmored/non-armor items.
     */
    fun resolvedArmorType(): String {
        if (armorTypeLabel.isNotBlank()) return armorTypeLabel
        return when (armorType) {
            1 -> "Cloth"
            2 -> "Padded"
            3 -> "Soft Leather"
            4 -> "Light Leather"
            5 -> "Rigid Leather"
            6 -> "Studded Leather"
            7 -> "Chainmail"
            8 -> "Scalemail"
            9 -> "Platemail"
            else -> ""
        }
    }
}

/**
 * Live runtime instance of an item carried by a player, worn, stored in a container, or resting on the ground.
 */
data class ItemInstance(
    val instanceId: String = UUID.randomUUID().toString().take(8),
    val template: ItemTemplate,
    var remainingUses: Int = template.maxUses,
    var isLit: Boolean = false,
    val isPermanent: Boolean = false,
    var droppedAtMs: Long = 0L,
    var isLoyal: Boolean = template.isLoyal,
    val contents: MutableList<ItemInstance> = mutableListOf(),
) {
    /** Returns `true` when this item is classified as vendor junk. */
    val isJunk: Boolean get() = template.isJunk

    /** Returns `true` when this item is a usable container with positive weight capacity. */
    val isContainer: Boolean get() = template.itemType == ItemType.CONTAINER && template.containerCapacityWeight > 0

    /**
     * Returns the combined weight of all items currently stored inside this container.
     */
    fun contentsWeight(): Int = contents.sumOf { it.totalWeight() }

    /**
     * Returns this item's own weight plus the recursive weight of any items contained inside it.
     */
    fun totalWeight(): Int = template.weight + contentsWeight()
}

/**
 * The 6 currency denominations of MUD: Reimagined (F-014.4), scaling at exactly 100:1 per tier.
 *
 * @property key Canonical lowercase key for persistence and parsing.
 * @property shortCode Single-letter shorthand used in compact currency readouts.
 * @property singularName Singular prose label.
 * @property pluralName Plural prose label.
 * @property copperValue Value of 1 coin of this tier in copper.
 */
enum class CurrencyTier(
    val key: String,
    val shortCode: String,
    val singularName: String,
    val pluralName: String,
    val copperValue: Long,
) {
    COPPER("copper", "C", "copper farthing", "copper farthings", CurrencyHelper.COPPER_PER_COPPER),
    SILVER("silver", "S", "silver noble", "silver nobles", CurrencyHelper.COPPER_PER_SILVER),
    GOLD("gold", "G", "gold crown", "gold crowns", CurrencyHelper.COPPER_PER_GOLD),
    PLATINUM("platinum", "P", "platinum piece", "platinum pieces", CurrencyHelper.COPPER_PER_PLATINUM),
    RUNIC("runic", "R", "runic coin", "runic coins", CurrencyHelper.COPPER_PER_RUNIC),
    IRIDIUM("iridium", "I", "iridium sovereign", "iridium sovereigns", CurrencyHelper.COPPER_PER_IRIDIUM);

    companion object {
        /**
         * Resolves a [CurrencyTier] from its key, short code, or prefix (case-insensitive).
         *
         * @param token Raw denomination token such as `"g"`, `"gold"`, `"iridium"`, `"r"`, or `"c"`.
         * @return Matching [CurrencyTier], or `null` if unrecognized.
         */
        fun parse(token: String): CurrencyTier? {
            val normalized = token.trim().lowercase()
            if (normalized.isEmpty()) return null
            return entries.firstOrNull {
                it.key == normalized ||
                    it.shortCode.equals(normalized, ignoreCase = true) ||
                    it.singularName == normalized ||
                    it.pluralName == normalized
            } ?: when (normalized) {
                "cu", "cp", "cop", "farthing", "farthings" -> COPPER
                "ag", "sp", "sil", "silv", "noble", "nobles" -> SILVER
                "au", "gp", "gol", "crown", "crowns" -> GOLD
                "pt", "pp", "pla", "plat", "piece", "pieces" -> PLATINUM
                "ru", "rp", "run", "rune", "runes" -> RUNIC
                "ir", "ip", "iri", "irid", "sovereign", "sovereigns" -> IRIDIUM
                else -> null
            }
        }
    }
}

/**
 * 6-tier 100:1 currency conversion, formatting, and parsing utility (F-014.4).
 *
 * Denominations:
 * 1. Copper (`1L`)
 * 2. Silver (`100L`)
 * 3. Gold (`10_000L`)
 * 4. Platinum (`1_000_000L`)
 * 5. Runic (`100_000_000L`)
 * 6. Iridium (`10_000_000_000L`)
 */
object CurrencyHelper {
    const val TIER_RATIO = 100L
    const val COPPER_PER_COPPER = 1L
    const val COPPER_PER_SILVER = 100L
    const val COPPER_PER_GOLD = 10_000L
    const val COPPER_PER_PLATINUM = 1_000_000L
    const val COPPER_PER_RUNIC = 100_000_000L
    const val COPPER_PER_IRIDIUM = 10_000_000_000L
    private const val COINS_PER_WEIGHT_UNIT = 3L

    private val CURRENCY_TOKEN_REGEX = Regex(
        """(\d+)\s*([a-zA-Z]+(?:\s+(?:farthing|farthings|noble|nobles|crown|crowns|piece|pieces|coin|coins|sovereign|sovereigns))?)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Structured result of parsing a player coinage argument for commands such as
     * `drop`, `hide`/`stash`, `get`, `give`, `share`, `deposit`, and `withdraw`.
     */
    sealed class CoinCommandQuery {
        /** Refers to all carried/ground coins (`"coins"`, `"coin"`, `"money"`). */
        data object AllCoins : CoinCommandQuery()

        /** Refers to all coins of a single denomination without a numeric count (e.g. `"gold"`, `"silver"`). */
        data class AllOfTier(val tier: CurrencyTier) : CoinCommandQuery()

        /**
         * Refers to an explicit coin amount (e.g. `"5 gold"`, `"10s"`, `"2g 50s"`, `"100 copper"`).
         * When a single denomination was specified, [tier] and [tierCount] are populated.
         */
        data class ExactAmount(
            val totalCopper: Long,
            val tier: CurrencyTier? = null,
            val tierCount: Long? = null,
        ) : CoinCommandQuery()
    }

    /**
     * Breakdown of a total copper amount across all 6 currency tiers.
     */
    data class Coins(
        val iridium: Long = 0L,
        val runic: Long = 0L,
        val platinum: Long = 0L,
        val gold: Long = 0L,
        val silver: Long = 0L,
        val copper: Long = 0L,
    ) {
        val totalCopper: Long
            get() = iridium * COPPER_PER_IRIDIUM +
                runic * COPPER_PER_RUNIC +
                platinum * COPPER_PER_PLATINUM +
                gold * COPPER_PER_GOLD +
                silver * COPPER_PER_SILVER +
                copper

        val weight: Int
            get() = ((iridium / COINS_PER_WEIGHT_UNIT) +
                (runic / COINS_PER_WEIGHT_UNIT) +
                (platinum / COINS_PER_WEIGHT_UNIT) +
                (gold / COINS_PER_WEIGHT_UNIT) +
                (silver / COINS_PER_WEIGHT_UNIT) +
                (copper / COINS_PER_WEIGHT_UNIT)).toInt()

        /**
         * Formats the coin breakdown in human-readable prose (e.g., `"1 gold crown, 2 silver nobles"`).
         */
        fun formatText(): String {
            val parts = mutableListOf<String>()
            if (iridium > 0) parts += formatTierText(iridium, CurrencyTier.IRIDIUM)
            if (runic > 0) parts += formatTierText(runic, CurrencyTier.RUNIC)
            if (platinum > 0) parts += formatTierText(platinum, CurrencyTier.PLATINUM)
            if (gold > 0) parts += formatTierText(gold, CurrencyTier.GOLD)
            if (silver > 0) parts += formatTierText(silver, CurrencyTier.SILVER)
            if (copper > 0) parts += formatTierText(copper, CurrencyTier.COPPER)
            return if (parts.isEmpty()) "nothing" else parts.joinToString(", ")
        }

        /**
         * Formats the coin breakdown in compact shorthand (e.g., `"1I 2R 3P 4G 5S 6C"`).
         */
        fun formatShort(): String {
            val parts = mutableListOf<String>()
            if (iridium > 0) parts += "${iridium}${CurrencyTier.IRIDIUM.shortCode}"
            if (runic > 0) parts += "${runic}${CurrencyTier.RUNIC.shortCode}"
            if (platinum > 0) parts += "${platinum}${CurrencyTier.PLATINUM.shortCode}"
            if (gold > 0) parts += "${gold}${CurrencyTier.GOLD.shortCode}"
            if (silver > 0) parts += "${silver}${CurrencyTier.SILVER.shortCode}"
            if (copper > 0 || parts.isEmpty()) parts += "${copper}${CurrencyTier.COPPER.shortCode}"
            return parts.joinToString(" ")
        }

        fun countOf(tier: CurrencyTier): Long = when (tier) {
            CurrencyTier.IRIDIUM -> iridium
            CurrencyTier.RUNIC -> runic
            CurrencyTier.PLATINUM -> platinum
            CurrencyTier.GOLD -> gold
            CurrencyTier.SILVER -> silver
            CurrencyTier.COPPER -> copper
        }

        private fun formatTierText(amount: Long, tier: CurrencyTier): String =
            "$amount ${if (amount == 1L) tier.singularName else tier.pluralName}"
    }

    /**
     * Breaks a raw copper total into normalized 6-tier [Coins] (clamping negatives to zero).
     *
     * @param totalCopper Raw amount in copper.
     * @return Normalized [Coins] breakdown across Iridium, Runic, Platinum, Gold, Silver, and Copper.
     */
    fun breakdown(totalCopper: Long): Coins {
        var rem = totalCopper.coerceAtLeast(0L)
        val i = rem / COPPER_PER_IRIDIUM; rem %= COPPER_PER_IRIDIUM
        val r = rem / COPPER_PER_RUNIC; rem %= COPPER_PER_RUNIC
        val p = rem / COPPER_PER_PLATINUM; rem %= COPPER_PER_PLATINUM
        val g = rem / COPPER_PER_GOLD; rem %= COPPER_PER_GOLD
        val s = rem / COPPER_PER_SILVER; rem %= COPPER_PER_SILVER
        return Coins(iridium = i, runic = r, platinum = p, gold = g, silver = s, copper = rem)
    }

    /**
     * Converts [amount] coins of a specific [tier] into copper.
     *
     * @param amount Non-negative coin count.
     * @param tier Source [CurrencyTier].
     * @return Equivalent copper value.
     */
    fun toCopper(amount: Long, tier: CurrencyTier): Long =
        amount.coerceAtLeast(0L) * tier.copperValue

    /**
     * Converts [amount] coins from [from] tier into whole coins of [to] tier (integer floor)
     * plus any remainder in copper.
     *
     * @param amount Coin count in [from] denomination.
     * @param from Source denomination.
     * @param to Target denomination.
     * @return Pair of `(convertedWholeCoins, remainderCopper)`.
     */
    fun convert(amount: Long, from: CurrencyTier, to: CurrencyTier): Pair<Long, Long> {
        val totalCopper = toCopper(amount, from)
        val whole = totalCopper / to.copperValue
        val remainderCopper = totalCopper % to.copperValue
        return whole to remainderCopper
    }

    /**
     * Parses a human-entered currency string (e.g. `"2g 50s"`, `"1I 3R"`, `"500"`, `"3 platinum 10 copper"`)
     * into a total copper value.
     *
     * @param input Raw currency string.
     * @return Total copper amount, or `null` if the string is blank or contains invalid tokens.
     */
    fun parseCurrency(input: String): Long? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        // Plain integer defaults to copper
        trimmed.toLongOrNull()?.let { plain ->
            return if (plain >= 0L) plain else null
        }

        val cleaned = trimmed.replace(",", " ")
        val matches = CURRENCY_TOKEN_REGEX.findAll(cleaned).toList()
        if (matches.isEmpty()) return null

        // Ensure no stray unparsed non-whitespace text remains
        val leftover = CURRENCY_TOKEN_REGEX.replace(cleaned, "").trim()
        if (leftover.isNotEmpty()) return null

        var total = 0L
        for (match in matches) {
            val amount = match.groupValues[1].toLongOrNull() ?: return null
            val tier = CurrencyTier.parse(match.groupValues[2]) ?: return null
            if (amount > Long.MAX_VALUE / tier.copperValue) return null
            val addition = toCopper(amount, tier)
            if (total > Long.MAX_VALUE - addition) return null
            total += addition
        }
        return total
    }

    /**
     * Parses a player command argument as a coinage reference.
     *
     * Supports:
     * - `"coins"`, `"coin"`, `"money"`, `"all coins"`, `"all money"` -> [CoinCommandQuery.AllCoins]
     * - `"gold"`, `"silver"`, `"plat"`, `"gold crowns"`, `"g"` -> [CoinCommandQuery.AllOfTier]
     * - `"5 gold"`, `"5g"`, `"2g 50s"`, `"10 copper farthings"` -> [CoinCommandQuery.ExactAmount]
     * - Plain numbers (e.g. `"100"`) when [allowPlainNumber] is `true` -> [CoinCommandQuery.ExactAmount] in copper.
     */
    fun parseCoinCommand(input: String, allowPlainNumber: Boolean = false): CoinCommandQuery? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val normalized = trimmed.replace(Regex("\\s+"), " ").lowercase()

        if (normalized in setOf("coin", "coins", "money", "all coin", "all coins", "all money")) {
            return CoinCommandQuery.AllCoins
        }

        // Plain number (only when caller explicitly allows bare copper counts, e.g. deposit/withdraw/share)
        trimmed.toLongOrNull()?.let { plain ->
            return if (allowPlainNumber && plain > 0L) {
                CoinCommandQuery.ExactAmount(plain, CurrencyTier.COPPER, plain)
            } else {
                null
            }
        }

        // Lone denomination word/phrase without numeric count (e.g. "gold", "silver", "gold crowns")
        CurrencyTier.parse(normalized)?.let { tier ->
            return CoinCommandQuery.AllOfTier(tier)
        }

        // Counted currency expression (e.g. "5 gold", "2g 50s", "10 copper farthings")
        val cleaned = trimmed.replace(",", " ")
        val matches = CURRENCY_TOKEN_REGEX.findAll(cleaned).toList()
        if (matches.isEmpty()) return null

        val leftover = CURRENCY_TOKEN_REGEX.replace(cleaned, "").trim()
        if (leftover.isNotEmpty()) return null

        var total = 0L
        var singleTier: CurrencyTier? = null
        var singleCount: Long? = null
        for (match in matches) {
            val amount = match.groupValues[1].toLongOrNull() ?: return null
            if (amount <= 0L) return null
            val tier = CurrencyTier.parse(match.groupValues[2]) ?: return null
            if (amount > Long.MAX_VALUE / tier.copperValue) return null
            val addition = toCopper(amount, tier)
            if (total > Long.MAX_VALUE - addition) return null
            total += addition
            if (matches.size == 1) {
                singleTier = tier
                singleCount = amount
            }
        }
        return if (total > 0L) CoinCommandQuery.ExactAmount(total, singleTier, singleCount) else null
    }
}

interface ItemCatalogRepository {
    fun getById(id: Int): ItemTemplate?
    fun findByName(query: String): ItemTemplate?
    fun allItems(): List<ItemTemplate>
    fun createInstance(itemId: Int): ItemInstance?
}

class InMemoryItemCatalogRepository : ItemCatalogRepository {
    private val items: Map<Int, ItemTemplate> = listOf(
        // Weapons
        ItemTemplate(1, "rusty short sword", "A worn iron short sword with a nicked blade.", ItemType.WEAPON, WearSlot.WEAPON, weight = 35, priceCopper = 45, minDamage = 3, maxDamage = 8, accuracy = 3, speed = 950, strReq = 35, weaponStyle = WeaponStyle.SWORD, canBackstab = true),
        ItemTemplate(2, "iron longsword", "A sturdy forged iron longsword balanced for knights and mercenaries.", ItemType.WEAPON, WearSlot.WEAPON, weight = 55, priceCopper = 180, minDamage = 5, maxDamage = 13, accuracy = 5, speed = 1050, strReq = 50, weaponStyle = WeaponStyle.SWORD),
        ItemTemplate(3, "steel broadsword", "A gleaming steel broadsword etched with Silvermere runes.", ItemType.WEAPON, WearSlot.WEAPON, weight = 65, priceCopper = 450, minDamage = 8, maxDamage = 18, accuracy = 8, speed = 1100, strReq = 60, weaponStyle = WeaponStyle.SWORD),
        ItemTemplate(4, "keen dagger", "A razor-thin dagger ideal for silent backstabs.", ItemType.EDGED, WearSlot.WEAPON, weight = 15, priceCopper = 60, minDamage = 2, maxDamage = 7, accuracy = 6, speed = 750, strReq = 25, weaponStyle = WeaponStyle.DAGGER, canBackstab = true),
        ItemTemplate(5, "oak quarterstaff", "A gnarled oak staff favored by mages and travelers.", ItemType.WEAPON, WearSlot.TWO_HANDED, weight = 40, priceCopper = 40, minDamage = 3, maxDamage = 9, accuracy = 4, speed = 1000, strReq = 30, twoHanded = true, weaponStyle = WeaponStyle.STAFF),
        ItemTemplate(6, "iron mace", "A heavy flanged mace prized by priests and paladins.", ItemType.WEAPON, WearSlot.WEAPON, weight = 60, priceCopper = 150, minDamage = 5, maxDamage = 12, accuracy = 4, speed = 1120, strReq = 50, weaponStyle = WeaponStyle.MACE),
        ItemTemplate(7, "battle axe", "A brutal two-handed battle axe capable of cleaving shields.", ItemType.WEAPON, WearSlot.TWO_HANDED, weight = 95, priceCopper = 520, minDamage = 11, maxDamage = 24, accuracy = 4, speed = 1350, strReq = 70, twoHanded = true, weaponStyle = WeaponStyle.AXE),
        ItemTemplate(8, "elven rapier", "A slender silvered blade that strikes with blinding speed.", ItemType.EDGED, WearSlot.WEAPON, weight = 28, priceCopper = 650, minDamage = 6, maxDamage = 15, accuracy = 10, speed = 820, strReq = 40, weaponStyle = WeaponStyle.DAGGER, canBackstab = true),
        // Armor & Shields
        ItemTemplate(10, "leather jerkin", "Supple tanned leather armor offering light protection.", ItemType.ARMOR, WearSlot.TORSO, weight = 45, priceCopper = 80, armorClassTenths = 30, damageResistTenths = 10, armorType = 2),
        ItemTemplate(11, "studded leather armor", "Reinforced leather studded with iron rivets.", ItemType.ARMOR, WearSlot.TORSO, weight = 65, priceCopper = 220, armorClassTenths = 50, damageResistTenths = 20, armorType = 2),
        ItemTemplate(12, "chainmail hauberk", "Interlocking steel rings that turn aside blades.", ItemType.ARMOR, WearSlot.TORSO, weight = 110, priceCopper = 600, armorClassTenths = 80, damageResistTenths = 35, armorType = 4),
        ItemTemplate(13, "wooden buckler", "A small round shield strapped to the off-hand.", ItemType.SHIELD, WearSlot.OFF_HAND, weight = 30, priceCopper = 65, armorClassTenths = 25, damageResistTenths = 10, armorType = 2),
        ItemTemplate(14, "iron kite shield", "A stout iron shield bearing the crest of Silvermere.", ItemType.SHIELD, WearSlot.OFF_HAND, weight = 60, priceCopper = 300, armorClassTenths = 50, damageResistTenths = 20, armorType = 6),
        ItemTemplate(15, "cloth robe", "A woven apprentice robe inscribed with minor wards.", ItemType.ARMOR, WearSlot.TORSO, weight = 20, priceCopper = 50, armorClassTenths = 15, damageResistTenths = 5, armorType = 1, statBonuses = mapOf("INT" to 2)),
        ItemTemplate(16, "leather boots", "Sturdy travelling boots worn down from long roads.", ItemType.ARMOR, WearSlot.FEET, weight = 20, priceCopper = 40, armorClassTenths = 15, damageResistTenths = 5, armorType = 2),
        ItemTemplate(17, "iron helm", "A dented steel helm protecting the skull.", ItemType.ARMOR, WearSlot.HEAD, weight = 35, priceCopper = 140, armorClassTenths = 25, damageResistTenths = 10, armorType = 5),
        ItemTemplate(18, "wolf pelt cloak", "A warm cloak stitched from darkwood wolf fur.", ItemType.ARMOR, WearSlot.BACK, weight = 25, priceCopper = 120, armorClassTenths = 20, damageResistTenths = 10, armorType = 1),
        ItemTemplate(19, "silver ring of warding", "A delicate ring that shimmers with protective magic.", ItemType.ARMOR, WearSlot.FINGER, weight = 2, priceCopper = 500, armorClassTenths = 15, damageResistTenths = 5, statBonuses = mapOf("MR" to 5)),
        // Consumables & Lights
        ItemTemplate(20, "torch", "A pitch-soaked wooden torch that illuminates dark passages.", ItemType.LIGHT, WearSlot.OFF_HAND, weight = 12, priceCopper = 10, maxUses = 800, lightBonus = 150),
        ItemTemplate(21, "minor healing potion", "A crimson vial that restores 25 hit points.", ItemType.POTION, weight = 8, priceCopper = 50, maxUses = 1, healAmount = 25),
        ItemTemplate(22, "greater healing potion", "A glowing ruby elixir that restores 70 hit points.", ItemType.POTION, weight = 10, priceCopper = 200, maxUses = 1, healAmount = 70),
        ItemTemplate(23, "mana crystal draught", "A shimmering blue phial that restores 20 mana.", ItemType.POTION, weight = 8, priceCopper = 90, maxUses = 1, manaAmount = 20),
        ItemTemplate(24, "antidote vial", "A bitter herbal tonic that neutralizes venom.", ItemType.POTION, weight = 6, priceCopper = 60, maxUses = 1, curesPoison = true),
        ItemTemplate(25, "ration pack", "Dried venison and hardtack bread.", ItemType.FOOD, weight = 12, priceCopper = 15, maxUses = 1, healAmount = 10),
        // Scrolls
        ItemTemplate(30, "scroll of fireball", "A scorched parchment detailing the Fireball incantation.", ItemType.SCROLL, weight = 4, priceCopper = 350, maxUses = 1, teachesSpellId = 3),
        ItemTemplate(31, "scroll of haste", "A crackling scroll containing the Haste enchantment.", ItemType.SCROLL, weight = 4, priceCopper = 400, maxUses = 1, teachesSpellId = 8),
        // Ranged Weapons & Ammunition
        ItemTemplate(40, "hunting shortbow", "A supple ash shortbow suited for quick skirmish volleys.", ItemType.WEAPON, WearSlot.TWO_HANDED, weight = 25, priceCopper = 120, minDamage = 4, maxDamage = 10, accuracy = 6, speed = 950, strReq = 30, twoHanded = true, weaponStyle = WeaponStyle.BOW, isRanged = true, maxRangeRooms = 1, ammoType = "arrow"),
        ItemTemplate(41, "heavy crossbow", "A windlass-cranked steel crossbow that drives bolts through plate.", ItemType.WEAPON, WearSlot.TWO_HANDED, weight = 55, priceCopper = 380, minDamage = 8, maxDamage = 18, accuracy = 8, speed = 1350, strReq = 45, twoHanded = true, weaponStyle = WeaponStyle.CROSSBOW, isRanged = true, maxRangeRooms = 1, ammoType = "bolt"),
        ItemTemplate(42, "balanced throwing knives", "A bandolier of weighted steel throwing knives.", ItemType.WEAPON, WearSlot.WEAPON, weight = 18, priceCopper = 95, minDamage = 3, maxDamage = 8, accuracy = 5, speed = 800, strReq = 25, weaponStyle = WeaponStyle.THROWN, maxUses = 10, isRanged = true, maxRangeRooms = 1),
        ItemTemplate(43, "quiver of iron arrows", "A leather quiver packed with twenty fletched iron arrows.", ItemType.AMMO, weight = 12, priceCopper = 30, maxUses = 20, ammoType = "arrow"),
        ItemTemplate(44, "case of steel bolts", "A waxed leather bolt case holding twenty steel crossbow bolts.", ItemType.AMMO, weight = 15, priceCopper = 45, maxUses = 20, ammoType = "bolt"),
        // Loyal Heirloom
        ItemTemplate(45, "loyal signet ring", "A soulbound family signet that refuses to leave its bearer even in death.", ItemType.ARMOR, WearSlot.FINGER, weight = 1, priceCopper = 0, armorClassTenths = 5, isLoyal = true),
        // Vendor Junk
        ItemTemplate(50, "chipped goblin fang", "A jagged yellow fang prized only by scrap peddlers.", ItemType.KEY, weight = 2, priceCopper = 16, isJunk = true),
        ItemTemplate(51, "tarnished copper trinket", "A bent decorative clasp corroded with verdigris.", ItemType.KEY, weight = 4, priceCopper = 30, isJunk = true),
        ItemTemplate(52, "frayed rat tail", "A matted tail tossed into a hunter's pouch for bounty coin.", ItemType.KEY, weight = 1, priceCopper = 10, isJunk = true),
        // Containers & Accessories
        ItemTemplate(60, "leather backpack", "A roomy stitched-leather pack with sturdy shoulder straps.", ItemType.CONTAINER, WearSlot.BACK, weight = 15, priceCopper = 120, containerCapacityWeight = 200),
        ItemTemplate(61, "belt pouch", "A compact waxed-canvas pouch clipped to a waist belt.", ItemType.CONTAINER, WearSlot.WAIST, weight = 5, priceCopper = 45, containerCapacityWeight = 60),
        ItemTemplate(62, "bronze bracer", "A hammered bronze vambrace that guards the wrist.", ItemType.ARMOR, WearSlot.WRIST, weight = 12, priceCopper = 110, armorClassTenths = 15, damageResistTenths = 5, armorType = 3),
        ItemTemplate(63, "emerald signet ring", "A polished gold band set with a deep green emerald.", ItemType.ARMOR, WearSlot.FINGER, weight = 2, priceCopper = 450, armorClassTenths = 10, statBonuses = mapOf("CHM" to 2)),
        ItemTemplate(64, "brown leather boots", "Supple enchanted brown leather boots imbued with quickness.", ItemType.ARMOR, WearSlot.FEET, weight = 8, priceCopper = 650, armorClassTenths = 15, statBonuses = mapOf("AGI" to 3, "QUICKNESS" to 15)),
    ).associateBy { it.id }

    override fun getById(id: Int): ItemTemplate? = items[id]

    override fun findByName(query: String): ItemTemplate? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return items.values.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: items.values.firstOrNull { it.name.contains(q, ignoreCase = true) }
    }

    override fun allItems(): List<ItemTemplate> = items.values.toList()

    override fun createInstance(itemId: Int): ItemInstance? {
        val template = items[itemId] ?: return null
        return ItemInstance(template = template)
    }
}

data class RoomGroundState(
    val items: MutableList<ItemInstance> = mutableListOf(),
    val hiddenItems: MutableList<ItemInstance> = mutableListOf(),
    var copper: Long = 0L,
    var hiddenCopper: Long = 0L,
)

class RoomGroundRepository(
    private val itemCatalog: ItemCatalogRepository,
) {
    private val groundByRoom = ConcurrentHashMap<String, RoomGroundState>()
    private val revealedHiddenBySession = ConcurrentHashMap<String, MutableSet<String>>()
    private val revealedHiddenCopperRoomsBySession = ConcurrentHashMap<String, MutableSet<String>>()

    init {
        // Seed a couple of atmospheric starter items at Silvermere East Gate so players can immediately test get/equip/drop
        val startState = getOrCreate("1/1382")
        itemCatalog.createInstance(20)?.let { startState.items.add(it.copy(isPermanent = true)) } // torch
        itemCatalog.createInstance(21)?.let { startState.items.add(it.copy(isPermanent = true)) } // minor healing potion
        startState.copper = 35L
    }

    fun getOrCreate(roomId: String): RoomGroundState =
        groundByRoom.computeIfAbsent(roomId) { RoomGroundState() }

    fun get(roomId: String): RoomGroundState? = groundByRoom[roomId]

    /**
     * Returns all room IDs currently tracked with ground state.
     */
    fun allRoomIds(): Set<String> = groundByRoom.keys.toSet()

    fun addItem(roomId: String, item: ItemInstance, nowMs: Long = System.currentTimeMillis()) {
        if (!item.isPermanent && item.droppedAtMs == 0L) {
            item.droppedAtMs = nowMs
        }
        val state = getOrCreate(roomId)
        synchronized(state) {
            if (state.items.size < MAX_GROUND_ITEMS_PER_ROOM) {
                state.items.add(item)
            }
        }
    }

    /**
     * Removes expired temporary (non-permanent) ground items across all rooms.
     *
     * @param nowMs Current epoch timestamp in milliseconds.
     * @param maxAgeMs Maximum lifetime in milliseconds before a temporary item decays.
     * @return Map of room ID to the list of decayed items removed from that room.
     */
    fun removeExpiredTemporaryItems(nowMs: Long, maxAgeMs: Long): Map<String, List<ItemInstance>> {
        val removedByRoom = LinkedHashMap<String, List<ItemInstance>>()
        for ((roomId, state) in groundByRoom) {
            val expired = mutableListOf<ItemInstance>()
            synchronized(state) {
                val iterator = state.items.iterator()
                while (iterator.hasNext()) {
                    val item = iterator.next()
                    if (!item.isPermanent && item.droppedAtMs > 0L && (nowMs - item.droppedAtMs) >= maxAgeMs) {
                        expired.add(item)
                        iterator.remove()
                    }
                }
            }
            if (expired.isNotEmpty()) {
                removedByRoom[roomId] = expired
            }
        }
        return removedByRoom
    }

    companion object {
        const val MAX_GROUND_ITEMS_PER_ROOM = 17
    }

    fun addCopper(roomId: String, copper: Long) {
        if (copper <= 0L) return
        val state = getOrCreate(roomId)
        synchronized(state) {
            state.copper += copper
        }
    }

    fun addHiddenCopper(roomId: String, copper: Long) {
        if (copper <= 0L) return
        val state = getOrCreate(roomId)
        synchronized(state) {
            state.hiddenCopper += copper
        }
    }

    fun getHiddenCopper(roomId: String): Long {
        val state = groundByRoom[roomId] ?: return 0L
        synchronized(state) {
            return state.hiddenCopper
        }
    }

    /**
     * Reveals hidden coins in [roomId] for [sessionId] if any exist and have not yet been revealed this visit.
     *
     * @return The hidden copper amount newly revealed, or `0L` if none or already revealed.
     */
    fun revealHiddenCopper(sessionId: String, roomId: String): Long {
        val state = groundByRoom[roomId] ?: return 0L
        val revealedRooms = revealedHiddenCopperRoomsBySession.computeIfAbsent(sessionId) { ConcurrentHashMap.newKeySet() }
        synchronized(state) {
            if (state.hiddenCopper <= 0L) return 0L
            return if (revealedRooms.add(roomId)) state.hiddenCopper else 0L
        }
    }

    fun hasRevealedHiddenCopper(sessionId: String, roomId: String): Boolean =
        revealedHiddenCopperRoomsBySession[sessionId]?.contains(roomId) == true

    fun addHiddenItem(roomId: String, item: ItemInstance, nowMs: Long = System.currentTimeMillis()) {
        if (!item.isPermanent && item.droppedAtMs == 0L) {
            item.droppedAtMs = nowMs
        }
        val state = getOrCreate(roomId)
        synchronized(state) {
            if (state.hiddenItems.size < MAX_GROUND_ITEMS_PER_ROOM) {
                state.hiddenItems.add(item)
            }
        }
    }

    /**
     * Reveals up to [maxToReveal] not-yet-seen hidden items in [roomId] for [sessionId].
     * Calling this across multiple searches progressively reveals additional hidden items.
     */
    fun revealNextHiddenItems(sessionId: String, roomId: String, maxToReveal: Int = 1): List<ItemInstance> {
        val state = groundByRoom[roomId] ?: return emptyList()
        val revealedSet = revealedHiddenBySession.computeIfAbsent(sessionId) { ConcurrentHashMap.newKeySet() }
        val newlyRevealed = mutableListOf<ItemInstance>()
        synchronized(state) {
            for (item in state.hiddenItems) {
                if (newlyRevealed.size >= maxToReveal) break
                if (revealedSet.add(item.instanceId)) {
                    newlyRevealed.add(item)
                }
            }
        }
        return newlyRevealed
    }

    /**
     * Marks a specific hidden item instance as revealed for [sessionId].
     */
    fun markHiddenItemRevealed(sessionId: String, instanceId: String) {
        revealedHiddenBySession.computeIfAbsent(sessionId) { ConcurrentHashMap.newKeySet() }.add(instanceId)
    }

    /**
     * Returns all hidden items currently in [roomId] that [sessionId] has revealed during this visit.
     */
    fun getRevealedHiddenItems(sessionId: String, roomId: String): List<ItemInstance> {
        val state = groundByRoom[roomId] ?: return emptyList()
        val revealedSet = revealedHiddenBySession[sessionId] ?: return emptyList()
        synchronized(state) {
            return state.hiddenItems.filter { it.instanceId in revealedSet }
        }
    }

    /**
     * Clears all revealed hidden items for [sessionId] (called when leaving a room or disconnecting).
     */
    fun clearRevealedHiddenForSession(sessionId: String) {
        revealedHiddenBySession.remove(sessionId)
        revealedHiddenCopperRoomsBySession.remove(sessionId)
    }

    fun takeItem(roomId: String, query: String, sessionId: String? = null): ItemInstance? {
        val state = groundByRoom[roomId] ?: return null
        val q = query.trim().lowercase()
        synchronized(state) {
            val idx = state.items.indexOfFirst { it.template.name.equals(q, ignoreCase = true) }
                .takeIf { it >= 0 }
                ?: state.items.indexOfFirst { it.template.name.contains(q, ignoreCase = true) }
            if (idx >= 0) return state.items.removeAt(idx)

            if (sessionId != null) {
                val revealedSet = revealedHiddenBySession[sessionId]
                if (!revealedSet.isNullOrEmpty()) {
                    val hIdx = state.hiddenItems.indexOfFirst {
                        it.instanceId in revealedSet && it.template.name.equals(q, ignoreCase = true)
                    }.takeIf { it >= 0 }
                        ?: state.hiddenItems.indexOfFirst {
                            it.instanceId in revealedSet && it.template.name.contains(q, ignoreCase = true)
                        }
                    if (hIdx >= 0) {
                        val taken = state.hiddenItems.removeAt(hIdx)
                        revealedSet.remove(taken.instanceId)
                        return taken
                    }
                }
            }
            return null
        }
    }

    fun takeCopper(roomId: String, maxCopper: Long): Long {
        if (maxCopper <= 0L) return 0L
        val state = groundByRoom[roomId] ?: return 0L
        synchronized(state) {
            val taken = minOf(state.copper, maxCopper)
            state.copper -= taken
            return taken
        }
    }

    fun takeAllCopper(roomId: String): Long {
        val state = groundByRoom[roomId] ?: return 0L
        synchronized(state) {
            val amount = state.copper
            state.copper = 0L
            return amount
        }
    }

    fun takeHiddenCopper(roomId: String, maxCopper: Long): Long {
        if (maxCopper <= 0L) return 0L
        val state = groundByRoom[roomId] ?: return 0L
        synchronized(state) {
            val taken = minOf(state.hiddenCopper, maxCopper)
            state.hiddenCopper -= taken
            if (state.hiddenCopper <= 0L) {
                for (rooms in revealedHiddenCopperRoomsBySession.values) {
                    rooms.remove(roomId)
                }
            }
            return taken
        }
    }

    fun takeAllHiddenCopper(roomId: String): Long {
        val state = groundByRoom[roomId] ?: return 0L
        synchronized(state) {
            val amount = state.hiddenCopper
            state.hiddenCopper = 0L
            for (rooms in revealedHiddenCopperRoomsBySession.values) {
                rooms.remove(roomId)
            }
            return amount
        }
    }

    /**
     * Clears ground items and copper from [roomId].
     *
     * @param roomId Target room identifier.
     * @param includePermanent When `false`, preserves permanent placed room items.
     * @return Pair of `(removedItemCount, removedCopper)`.
     */
    fun clearRoom(roomId: String, includePermanent: Boolean = false): Pair<Int, Long> {
        val state = groundByRoom[roomId] ?: return 0 to 0L
        synchronized(state) {
            val beforeCount = state.items.size
            if (includePermanent) {
                state.items.clear()
            } else {
                state.items.removeIf { !it.isPermanent }
            }
            val removedItems = beforeCount - state.items.size
            val removedCopper = state.copper
            state.copper = 0L
            return removedItems to removedCopper
        }
    }
}
