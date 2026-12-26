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

enum class WearSlot(val slotId: String, val displayName: String) {
    WEAPON("weapon", "Weapon Hand"),
    TWO_HANDED("weapon", "Two Handed"),
    HEAD("worn-2", "Head"),
    HANDS("worn-3", "Hands"),
    FINGER("worn-4", "Finger"),
    FEET("worn-5", "Feet"),
    ARMS("worn-6", "Arms"),
    BACK("worn-7", "Back"),
    NECK("worn-8", "Neck"),
    LEGS("worn-9", "Legs"),
    WAIST("worn-10", "Waist"),
    TORSO("worn-11", "Torso"),
    OFF_HAND("worn-12", "Off-Hand"),
    WRIST("worn-14", "Wrist"),
    EARS("worn-15", "Ears"),
    EYES("worn-18", "Eyes"),
    FACE("worn-19", "Face"),
}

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
    val isLoyal: Boolean = false,
    val isNotDroppable: Boolean = false,
)

data class ItemInstance(
    val instanceId: String = UUID.randomUUID().toString().take(8),
    val template: ItemTemplate,
    var remainingUses: Int = template.maxUses,
    var isLit: Boolean = false,
    val isPermanent: Boolean = false,
    var droppedAtMs: Long = 0L,
)

object CurrencyHelper {
    const val COPPER_PER_SILVER = 10L
    const val COPPER_PER_GOLD = 100L
    const val COPPER_PER_PLATINUM = 10_000L
    const val COPPER_PER_RUNIC = 1_000_000L

    data class Coins(
        val runic: Long,
        val platinum: Long,
        val gold: Long,
        val silver: Long,
        val copper: Long,
    ) {
        val totalCopper: Long
            get() = runic * COPPER_PER_RUNIC +
                platinum * COPPER_PER_PLATINUM +
                gold * COPPER_PER_GOLD +
                silver * COPPER_PER_SILVER +
                copper

        val weight: Int
            get() = ((runic / 3) + (platinum / 3) + (gold / 3) + (silver / 3) + (copper / 3)).toInt()

        fun formatText(): String {
            val parts = mutableListOf<String>()
            if (runic > 0) parts += "$runic runic coin${if (runic == 1L) "" else "s"}"
            if (platinum > 0) parts += "$platinum platinum piece${if (platinum == 1L) "" else "s"}"
            if (gold > 0) parts += "$gold gold crown${if (gold == 1L) "" else "s"}"
            if (silver > 0) parts += "$silver silver noble${if (silver == 1L) "" else "s"}"
            if (copper > 0) parts += "$copper copper farthing${if (copper == 1L) "" else "s"}"
            return if (parts.isEmpty()) "nothing" else parts.joinToString(", ")
        }

        fun formatShort(): String {
            val parts = mutableListOf<String>()
            if (runic > 0) parts += "${runic}R"
            if (platinum > 0) parts += "${platinum}P"
            if (gold > 0) parts += "${gold}G"
            if (silver > 0) parts += "${silver}S"
            if (copper > 0 || parts.isEmpty()) parts += "${copper}C"
            return parts.joinToString(" ")
        }
    }

    fun breakdown(totalCopper: Long): Coins {
        var rem = totalCopper.coerceAtLeast(0L)
        val r = rem / COPPER_PER_RUNIC; rem %= COPPER_PER_RUNIC
        val p = rem / COPPER_PER_PLATINUM; rem %= COPPER_PER_PLATINUM
        val g = rem / COPPER_PER_GOLD; rem %= COPPER_PER_GOLD
        val s = rem / COPPER_PER_SILVER; rem %= COPPER_PER_SILVER
        return Coins(r, p, g, s, rem)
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
    var copper: Long = 0L,
)

class RoomGroundRepository(
    private val itemCatalog: ItemCatalogRepository,
) {
    private val groundByRoom = ConcurrentHashMap<String, RoomGroundState>()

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

    fun takeItem(roomId: String, query: String): ItemInstance? {
        val state = groundByRoom[roomId] ?: return null
        val q = query.trim().lowercase()
        synchronized(state) {
            val idx = state.items.indexOfFirst { it.template.name.equals(q, ignoreCase = true) }
                .takeIf { it >= 0 }
                ?: state.items.indexOfFirst { it.template.name.contains(q, ignoreCase = true) }
            if (idx < 0) return null
            return state.items.removeAt(idx)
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
}
