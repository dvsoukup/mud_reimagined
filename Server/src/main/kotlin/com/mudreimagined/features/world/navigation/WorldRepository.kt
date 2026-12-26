package com.mudreimagined.features.world.navigation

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
)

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

class ResourceWorldRepository : WorldRepository {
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
                            artKey = inferArtKey(ename, hostile),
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
                )
            }
        }
        return result
    }

    private fun inferArtKey(name: String, hostile: Boolean): String {
        val lower = name.lowercase()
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
