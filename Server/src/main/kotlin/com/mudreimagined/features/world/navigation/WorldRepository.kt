package com.mudreimagined.features.world.navigation

import com.mudreimagined.shared.database.DataSourceProvider
import org.slf4j.LoggerFactory

/**
 * MajorMUD room attribute bitmask flags stored in `content.rooms.attributes`
 * (matching `reference/mmudreborn_open` `RoomAttributes`).
 */
object RoomAttributes {
    const val NONE = 0
    /** Bit 0: Protected / safe room where combat is prohibited and players in combat cannot enter. */
    const val PROTECTED = 1 shl 0
    const val PATROL = 1 shl 1
    const val OWNABLE = 1 shl 2
    const val CLEAR = 1 shl 4
    const val GANG_HOUSE = 1 shl 6
}

data class RoomExitData(
    val direction: String,
    val targetRoomId: String,
    val targetMapNumber: Int,
    val isDoor: Boolean,
)

data class RoomEntityData(
    val entityId: Int,
    val name: String,
    val hostile: Boolean,
    val artKey: String,
    val regenTimeSeconds: Int = DEFAULT_REGEN_TIME_SECONDS,
) {
    companion object {
        const val DEFAULT_REGEN_TIME_SECONDS = 90
    }
}

data class RoomData(
    val id: String,
    val mapNumber: Int,
    val roomNumber: Int,
    val name: String,
    val biome: String,
    val light: Int,
    val shopId: Int,
    val npcId: Int,
    val entities: List<RoomEntityData>,
    val exits: Map<String, RoomExitData>,
    val attributes: Int = RoomAttributes.NONE,
) {
    /** Returns `true` when `RoomAttributes.PROTECTED` (bit 0) is set on this room. */
    val isProtected: Boolean
        get() = (attributes and RoomAttributes.PROTECTED) != 0
}

interface WorldRepository {
    fun getRoom(roomId: String): RoomData?
    fun getRoomCount(): Int
    fun getBiomeCounts(): Map<String, Int>
    fun searchRooms(query: String, maxResults: Int = 20): List<RoomData>

    /**
     * Returns all rooms loaded in the world repository.
     */
    fun allRooms(): Collection<RoomData> = emptyList()
}

class ResourceWorldRepository(
    private val dataSourceProvider: DataSourceProvider? = null,
) : WorldRepository {
    private val logger = LoggerFactory.getLogger(ResourceWorldRepository::class.java)
    private val rooms: Map<String, RoomData> by lazy { loadFromResource() }
    private val cachedBiomeCounts: Map<String, Int> by lazy {
        rooms.values.groupingBy { it.biome }.eachCount()
    }

    override fun getRoom(roomId: String): RoomData? = rooms[roomId]

    override fun getRoomCount(): Int = rooms.size

    override fun getBiomeCounts(): Map<String, Int> = cachedBiomeCounts

    override fun allRooms(): Collection<RoomData> = rooms.values

    override fun searchRooms(query: String, maxResults: Int): List<RoomData> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val limit = maxResults.coerceIn(1, 50)

        // Exact room ID match comes first
        val exact = rooms[trimmed]
        if (exact != null) return listOf(exact)

        val lower = trimmed.lowercase()
        val results = ArrayList<RoomData>(limit)
        for (room in rooms.values) {
            if (room.id.equals(trimmed, ignoreCase = true) ||
                room.name.lowercase().contains(lower) ||
                room.biome.lowercase().contains(lower)
            ) {
                results.add(room)
                if (results.size >= limit) break
            }
        }
        return results
    }

    private fun loadFromResource(): Map<String, RoomData> {
        val stream = this::class.java.classLoader.getResourceAsStream("world/world_rooms.tsv")
            ?: error("Missing world/world_rooms.tsv on classpath")

        val roomAttributesById = loadRoomAttributesFromDatabase()
        val result = LinkedHashMap<String, RoomData>(65536)
        stream.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val parts = line.split('\t')
                if (parts.size < 10) continue

                val id = parts[0]
                val mapNumber = parts[1].toIntOrNull() ?: continue
                val roomNumber = parts[2].toIntOrNull() ?: continue
                val name = parts[3]
                val biome = parts[4]
                val light = parts[5].toIntOrNull() ?: 0
                val shopId = parts[6].toIntOrNull() ?: 0
                val npcId = parts[7].toIntOrNull() ?: 0

                val entitiesRaw = parts[8]
                val entities = if (entitiesRaw.isEmpty()) {
                    emptyList()
                } else {
                    entitiesRaw.split('|').mapNotNull { token ->
                        val fields = token.split(':')
                        if (fields.size < 3) return@mapNotNull null
                        val eid = fields[0].toIntOrNull() ?: 0
                        val ename = fields[1]
                        val hostile = fields[2] == "1"
                        RoomEntityData(
                            entityId = eid,
                            name = ename,
                            hostile = hostile,
                            artKey = inferArtKey(eid, ename, hostile),
                        )
                    }
                }

                val exits = LinkedHashMap<String, RoomExitData>()
                val exitsRaw = parts[9]
                if (exitsRaw.isNotEmpty()) {
                    for (entry in exitsRaw.split(';')) {
                        val eqIdx = entry.indexOf('=')
                        if (eqIdx <= 0) continue
                        val dir = entry.substring(0, eqIdx)
                        val fields = entry.substring(eqIdx + 1).split(':')
                        if (fields.size < 3) continue
                        val targetId = fields[0]
                        val targetMap = fields[1].toIntOrNull() ?: mapNumber
                        val isDoor = fields[2] == "1"
                        exits[dir] = RoomExitData(
                            direction = dir,
                            targetRoomId = targetId,
                            targetMapNumber = targetMap,
                            isDoor = isDoor,
                        )
                    }
                }

                result[id] = RoomData(
                    id = id,
                    mapNumber = mapNumber,
                    roomNumber = roomNumber,
                    name = name,
                    biome = biome,
                    light = light,
                    shopId = shopId,
                    npcId = npcId,
                    entities = entities,
                    exits = exits,
                    attributes = roomAttributesById[id] ?: RoomAttributes.NONE,
                )
            }
        }
        return result
    }

    private fun loadRoomAttributesFromDatabase(): Map<String, Int> {
        val provider = dataSourceProvider ?: return emptyMap()
        val attrs = HashMap<String, Int>(4096)
        try {
            provider.dataSource.connection.use { conn ->
                // Prefer the normalized human-readable `content.rooms_attributes` table (V015+)
                val loadedNormalized = try {
                    conn.prepareStatement(
                        """
                        SELECT r.map_number, r.room_number, t.bit_mask
                        FROM content.rooms_attributes ra
                        JOIN content.rooms r ON r.id = ra.room_id
                        JOIN content.room_attribute_types t ON t.code = ra.attribute_code
                        """.trimIndent(),
                    ).use { stmt ->
                        stmt.executeQuery().use { rs ->
                            while (rs.next()) {
                                val key = "${rs.getInt("map_number")}/${rs.getInt("room_number")}"
                                val mask = rs.getInt("bit_mask")
                                attrs[key] = (attrs[key] ?: RoomAttributes.NONE) or mask
                            }
                        }
                    }
                    true
                } catch (_: Exception) {
                    false
                }

                // Fallback to legacy `content.rooms.attributes` bitmask if V015 has not been applied yet
                if (!loadedNormalized) {
                    conn.prepareStatement(
                        """
                        SELECT map_number, room_number, COALESCE(attributes, 0) AS attributes
                        FROM content.rooms
                        WHERE COALESCE(attributes, 0) <> 0
                        """.trimIndent(),
                    ).use { stmt ->
                        stmt.executeQuery().use { rs ->
                            while (rs.next()) {
                                val mapNum = rs.getInt("map_number")
                                val roomNum = rs.getInt("room_number")
                                val attr = rs.getInt("attributes")
                                if (attr != 0) {
                                    attrs["$mapNum/$roomNum"] = attr
                                }
                            }
                        }
                    }
                }
            }
            val protectedCount = attrs.values.count { (it and RoomAttributes.PROTECTED) != 0 }
            logger.info("Loaded {} room attribute records ({} protected safe rooms).", attrs.size, protectedCount)
        } catch (ex: Exception) {
            logger.warn("Could not load room attributes from database (safe room flags unavailable): {}", ex.message)
        }
        return attrs
    }

    private fun inferArtKey(entityId: Int, name: String, hostile: Boolean): String {
        val lower = name.trim().lowercase()
        if (lower == "orc rogue") return "orc_rogue"
        if (lower == "shadow wolf") return "shadow_wolf"
        if (entityId > 0) return "monster_$entityId"
        return when {
            lower.contains("wolf") || lower.contains("hound") || lower.contains("dog") ||
                lower.contains("rat") || lower.contains("spider") || lower.contains("bear") ||
                lower.contains("cat") || lower.contains("boar") || lower.contains("snake") ||
                lower.contains("bat") || lower.contains("beast") || lower.contains("worm") ||
                lower.contains("bug") || lower.contains("dragon") || lower.contains("drake") -> "shadow_wolf"
            else -> "orc_rogue"
        }
    }
}
