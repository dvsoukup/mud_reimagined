package com.mudreimagined.features.messages

import com.mudreimagined.shared.database.DataSourceProvider
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * Read-only catalog of normalized game text messages backed by `content.messages_combat`,
 * `content.messages_monsters`, `content.messages_spells`, and `content.messages_items`.
 */
interface MessageCatalogRepository {
    fun reload()
    fun getCombatMessage(id: Int): CombatMessageEntry?
    fun getMonsterMessage(id: Int): MonsterMessageEntry?
    fun getSpellMessage(id: Int): SpellMessageEntry?
    fun getItemMessage(id: Int): ItemMessageEntry?
    fun getMonsterBinding(monsterId: Int): MonsterMessageBinding?
    fun getItemBinding(itemId: Int): ItemMessageBinding?
    fun findItemBindingByName(itemName: String): ItemMessageBinding?
    fun getSpellBinding(spellId: Int): SpellMessageBinding?
    fun findSpellBindingByName(spellName: String): SpellMessageBinding?
}

/**
 * In-memory implementation of [MessageCatalogRepository] for fast unit testing and offline fallback.
 */
class InMemoryMessageCatalogRepository(
    combatMessages: List<CombatMessageEntry> = emptyList(),
    monsterMessages: List<MonsterMessageEntry> = emptyList(),
    spellMessages: List<SpellMessageEntry> = emptyList(),
    itemMessages: List<ItemMessageEntry> = emptyList(),
    monsterBindings: List<MonsterMessageBinding> = emptyList(),
    itemBindings: List<ItemMessageBinding> = emptyList(),
    spellBindings: List<SpellMessageBinding> = emptyList(),
) : MessageCatalogRepository {
    private val combatById = combatMessages.associateBy { it.id }
    private val monsterById = monsterMessages.associateBy { it.id }
    private val spellById = spellMessages.associateBy { it.id }
    private val itemById = itemMessages.associateBy { it.id }
    private val monsterBindingsById = monsterBindings.associateBy { it.monsterId }
    private val itemBindingsById = itemBindings.associateBy { it.itemId }
    private val itemBindingsByName = itemBindings
        .filter { it.itemName.isNotBlank() }
        .associateBy { it.itemName.trim().lowercase() }
    private val spellBindingsById = spellBindings.associateBy { it.spellId }
    private val spellBindingsByName = spellBindings
        .filter { it.spellName.isNotBlank() }
        .associateBy { it.spellName.trim().lowercase() }

    override fun reload() = Unit
    override fun getCombatMessage(id: Int): CombatMessageEntry? = combatById[id]
    override fun getMonsterMessage(id: Int): MonsterMessageEntry? = monsterById[id]
    override fun getSpellMessage(id: Int): SpellMessageEntry? = spellById[id]
    override fun getItemMessage(id: Int): ItemMessageEntry? = itemById[id]
    override fun getMonsterBinding(monsterId: Int): MonsterMessageBinding? = monsterBindingsById[monsterId]
    override fun getItemBinding(itemId: Int): ItemMessageBinding? = itemBindingsById[itemId]
    override fun findItemBindingByName(itemName: String): ItemMessageBinding? =
        itemBindingsByName[itemName.trim().lowercase()]
    override fun getSpellBinding(spellId: Int): SpellMessageBinding? = spellBindingsById[spellId]
    override fun findSpellBindingByName(spellName: String): SpellMessageBinding? =
        spellBindingsByName[spellName.trim().lowercase()]
}

/**
 * PostgreSQL-backed [MessageCatalogRepository] that caches normalized `content.messages_*`
 * tables and entity message bindings in memory, supporting live hot-reload via [reload].
 */
class PostgresMessageCatalogRepository(
    private val dataSourceProvider: DataSourceProvider,
) : MessageCatalogRepository {
    private val logger = LoggerFactory.getLogger(PostgresMessageCatalogRepository::class.java)

    private val combatById = ConcurrentHashMap<Int, CombatMessageEntry>()
    private val monsterById = ConcurrentHashMap<Int, MonsterMessageEntry>()
    private val spellById = ConcurrentHashMap<Int, SpellMessageEntry>()
    private val itemById = ConcurrentHashMap<Int, ItemMessageEntry>()
    private val monsterBindingsById = ConcurrentHashMap<Int, MonsterMessageBinding>()
    private val itemBindingsById = ConcurrentHashMap<Int, ItemMessageBinding>()
    private val itemBindingsByName = ConcurrentHashMap<String, ItemMessageBinding>()
    private val spellBindingsById = ConcurrentHashMap<Int, SpellMessageBinding>()
    private val spellBindingsByName = ConcurrentHashMap<String, SpellMessageBinding>()

    init {
        runCatching { reload() }
            .onFailure { ex ->
                logger.warn("Could not preload normalized message tables from PostgreSQL (falling back to defaults): {}", ex.message)
            }
    }

    /**
     * Reloads all normalized `content.messages_*` tables and entity bindings from PostgreSQL.
     */
    override fun reload() {
        dataSourceProvider.getConnection().use { conn ->
            val newCombat = HashMap<Int, CombatMessageEntry>()
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT id, source_legacy_id, message_kind, first_person_text, target_text, room_observer_text FROM content.messages_combat",
                ).use { rs ->
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        newCombat[id] = CombatMessageEntry(
                            id = id,
                            sourceLegacyId = rs.getInt("source_legacy_id"),
                            kind = CombatMessageKind.fromDb(rs.getString("message_kind")),
                            firstPersonText = rs.getString("first_person_text") ?: "",
                            targetText = rs.getString("target_text") ?: "",
                            roomObserverText = rs.getString("room_observer_text") ?: "",
                        )
                    }
                }
            }

            val newMonsters = HashMap<Int, MonsterMessageEntry>()
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT id, source_legacy_id, message_kind, enter_room_text, leave_room_text, chase_text, death_text FROM content.messages_monsters",
                ).use { rs ->
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        newMonsters[id] = MonsterMessageEntry(
                            id = id,
                            sourceLegacyId = rs.getInt("source_legacy_id"),
                            kind = MonsterMessageKind.fromDb(rs.getString("message_kind")),
                            enterRoomText = rs.getString("enter_room_text") ?: "",
                            leaveRoomText = rs.getString("leave_room_text") ?: "",
                            chaseText = rs.getString("chase_text") ?: "",
                            deathText = rs.getString("death_text") ?: "",
                        )
                    }
                }
            }

            val newSpells = HashMap<Int, SpellMessageEntry>()
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT id, source_legacy_id, message_kind, caster_text, target_text, room_observer_text FROM content.messages_spells",
                ).use { rs ->
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        newSpells[id] = SpellMessageEntry(
                            id = id,
                            sourceLegacyId = rs.getInt("source_legacy_id"),
                            kind = SpellMessageKind.fromDb(rs.getString("message_kind")),
                            casterText = rs.getString("caster_text") ?: "",
                            targetText = rs.getString("target_text") ?: "",
                            roomObserverText = rs.getString("room_observer_text") ?: "",
                        )
                    }
                }
            }

            val newItems = HashMap<Int, ItemMessageEntry>()
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT id, source_legacy_id, message_kind, user_text, target_text, room_observer_text FROM content.messages_items",
                ).use { rs ->
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        newItems[id] = ItemMessageEntry(
                            id = id,
                            sourceLegacyId = rs.getInt("source_legacy_id"),
                            kind = ItemMessageKind.fromDb(rs.getString("message_kind")),
                            userText = rs.getString("user_text") ?: "",
                            targetText = rs.getString("target_text") ?: "",
                            roomObserverText = rs.getString("room_observer_text") ?: "",
                        )
                    }
                }
            }

            val newMonsterBindings = HashMap<Int, MonsterMessageBinding>()
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    """
                    SELECT
                        m.id AS monster_id,
                        m.move_msg_id,
                        m.death_msg_id,
                        ma.hit_msg_id,
                        ma.miss_msg_id,
                        ma.dodge_msg_id,
                        w.name AS weapon_name,
                        w.hit_msg_id AS weapon_hit_msg_id,
                        w.miss_msg_id AS weapon_miss_msg_id
                    FROM content.monsters m
                    LEFT JOIN content.items w ON w.id = m.weapon_number AND m.weapon_number > 0
                    LEFT JOIN LATERAL (
                        SELECT hit_msg_id, miss_msg_id, dodge_msg_id
                        FROM content.monster_attacks a
                        WHERE a.monster_id = m.id
                        ORDER BY a.slot_index ASC
                        LIMIT 1
                    ) ma ON true
                    """.trimIndent(),
                ).use { rs ->
                    while (rs.next()) {
                        val monsterId = rs.getInt("monster_id")
                        newMonsterBindings[monsterId] = MonsterMessageBinding(
                            monsterId = monsterId,
                            moveMsgId = rs.getObject("move_msg_id")?.let { (it as Number).toInt() },
                            deathMsgId = rs.getObject("death_msg_id")?.let { (it as Number).toInt() },
                            attackHitMsgId = rs.getObject("hit_msg_id")?.let { (it as Number).toInt() },
                            attackMissMsgId = rs.getObject("miss_msg_id")?.let { (it as Number).toInt() },
                            attackDodgeMsgId = rs.getObject("dodge_msg_id")?.let { (it as Number).toInt() },
                            weaponName = rs.getString("weapon_name")?.trim()?.takeIf { it.isNotEmpty() },
                            weaponHitMsgId = rs.getObject("weapon_hit_msg_id")?.let { (it as Number).toInt() },
                            weaponMissMsgId = rs.getObject("weapon_miss_msg_id")?.let { (it as Number).toInt() },
                        )
                    }
                }
            }

            val newItemBindings = HashMap<Int, ItemMessageBinding>()
            val newItemBindingsByName = HashMap<String, ItemMessageBinding>()
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT id, name, hit_msg_id, miss_msg_id, read_msg_id, destruct_msg_id FROM content.items",
                ).use { rs ->
                    while (rs.next()) {
                        val itemId = rs.getInt("id")
                        val itemName = rs.getString("name")?.trim().orEmpty()
                        val binding = ItemMessageBinding(
                            itemId = itemId,
                            itemName = itemName,
                            hitMsgId = rs.getObject("hit_msg_id")?.let { (it as Number).toInt() },
                            missMsgId = rs.getObject("miss_msg_id")?.let { (it as Number).toInt() },
                            readMsgId = rs.getObject("read_msg_id")?.let { (it as Number).toInt() },
                            destructMsgId = rs.getObject("destruct_msg_id")?.let { (it as Number).toInt() },
                        )
                        newItemBindings[itemId] = binding
                        if (itemName.isNotEmpty()) {
                            newItemBindingsByName.putIfAbsent(itemName.lowercase(), binding)
                        }
                    }
                }
            }

            val newSpellBindings = HashMap<Int, SpellMessageBinding>()
            val newSpellBindingsByName = HashMap<String, SpellMessageBinding>()
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT id, name, cast_msg_a_id, cast_msg_b_id FROM content.spells",
                ).use { rs ->
                    while (rs.next()) {
                        val spellId = rs.getInt("id")
                        val spellName = rs.getString("name")?.trim().orEmpty()
                        val binding = SpellMessageBinding(
                            spellId = spellId,
                            spellName = spellName,
                            castMsgAId = rs.getObject("cast_msg_a_id")?.let { (it as Number).toInt() },
                            castMsgBId = rs.getObject("cast_msg_b_id")?.let { (it as Number).toInt() },
                        )
                        newSpellBindings[spellId] = binding
                        if (spellName.isNotEmpty()) {
                            newSpellBindingsByName.putIfAbsent(spellName.lowercase(), binding)
                        }
                    }
                }
            }

            combatById.clear(); combatById.putAll(newCombat)
            monsterById.clear(); monsterById.putAll(newMonsters)
            spellById.clear(); spellById.putAll(newSpells)
            itemById.clear(); itemById.putAll(newItems)
            monsterBindingsById.clear(); monsterBindingsById.putAll(newMonsterBindings)
            itemBindingsById.clear(); itemBindingsById.putAll(newItemBindings)
            itemBindingsByName.clear(); itemBindingsByName.putAll(newItemBindingsByName)
            spellBindingsById.clear(); spellBindingsById.putAll(newSpellBindings)
            spellBindingsByName.clear(); spellBindingsByName.putAll(newSpellBindingsByName)

            logger.info(
                "Loaded normalized message catalogs: combat={}, monsters={}, spells={}, items={}",
                combatById.size,
                monsterById.size,
                spellById.size,
                itemById.size,
            )
        }
    }

    override fun getCombatMessage(id: Int): CombatMessageEntry? = combatById[id]
    override fun getMonsterMessage(id: Int): MonsterMessageEntry? = monsterById[id]
    override fun getSpellMessage(id: Int): SpellMessageEntry? = spellById[id]
    override fun getItemMessage(id: Int): ItemMessageEntry? = itemById[id]
    override fun getMonsterBinding(monsterId: Int): MonsterMessageBinding? = monsterBindingsById[monsterId]
    override fun getItemBinding(itemId: Int): ItemMessageBinding? = itemBindingsById[itemId]
    override fun findItemBindingByName(itemName: String): ItemMessageBinding? =
        itemBindingsByName[itemName.trim().lowercase()]
    override fun getSpellBinding(spellId: Int): SpellMessageBinding? = spellBindingsById[spellId]
    override fun findSpellBindingByName(spellName: String): SpellMessageBinding? =
        spellBindingsByName[spellName.trim().lowercase()]
}
