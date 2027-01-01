package com.mudreimagined.features.commands

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.RoomGroundRepository
import com.mudreimagined.features.magic.SpellEffectKind
import com.mudreimagined.features.monsters.MonsterService
import com.mudreimagined.features.world.navigation.RoomData
import com.mudreimagined.features.world.navigation.RoomSecretsService
import com.mudreimagined.features.world.navigation.WorldRepository

class RoomFormatter(
    private val worldRepository: WorldRepository,
    private val monsterService: MonsterService,
    private val groundRepository: RoomGroundRepository,
    private val characterService: CharacterService,
    private val terminal: TerminalEmitter,
    private val roomSecretsService: RoomSecretsService? = null,
) {
    companion object {
        private val DIRECTION_FULL_NAMES = mapOf(
            "N" to "north",
            "NE" to "northeast",
            "E" to "east",
            "SE" to "southeast",
            "S" to "south",
            "SW" to "southwest",
            "W" to "west",
            "NW" to "northwest",
            "U" to "up",
            "D" to "down",
        )

        fun buildDescription(room: RoomData): String {
            val base = when (room.biome) {
                "silvermere" -> "Weathered flagstones and timber-framed guildhalls line this ward of Silvermere, where lanterns sway softly above the street."
                "shadowmere" -> "Damp cobblestones vanish into curling fog beneath the brooding silhouettes of Shadowmere's crooked eaves."
                "newhaven" -> "Sea-salted breezes drift between tidy stone cottages and bustling trade stalls in the harbor town of Newhaven."
                "town" -> "Sturdy timber buildings and worn stone paving mark a well-traveled settlement crossroads."
                "darkwood" -> "Towering ancient oaks knit their canopy overhead, casting dappled shadows over moss-covered roots and tangled undergrowth."
                "blue_tower" -> "Smooth sapphire-veined masonry hums with faint arcane resonance along the corridors of the Blue Tower."
                "road" -> "A rutted dirt thoroughfare winds between low stone walls and wind-swept grasses."
                "river" -> "Cool rushing water murmurs over smooth river stones beside a narrow crossing."
                "ocean", "beach" -> "Rolling surf washes against coarse sand while gulls wheel overhead in the salt air."
                "graveyard" -> "Leaning headstones and mossy mausoleums stand in silent rows beneath a pale chill."
                "desert" -> "Shifting waves of sun-baked sand stretch out beneath a dry, shimmering sky."
                "tundra" -> "Biting wind scours the frost-crusted ground and jagged ridges of packed snow."
                "mountain" -> "Steep granite ledges and loose scree climb upward through thin, crisp mountain air."
                "swamp" -> "Murky standing water and gnarled cypress roots breathe a heavy, earthy mist."
                "jungle" -> "Thick emerald vines and broad-leafed ferns crowd the humid trail from every side."
                "temple" -> "Carved pillars and vaulted stonework rise into hushed shadow, scented faintly with old incense."
                "sewer" -> "Slick brick tunnels echo with trickling runoff and the distant drip of subterranean water."
                "volcanic" -> "Cracked basalt and glowing fissures radiate dry heat beneath drifts of gray ash."
                "cave" -> "Rough-hewn cavern walls glisten with mineral dampness, narrowing into echoing darkness."
                "planar" -> "Reality shimmers along strange crystalline edges where starlit mist drifts without wind."
                else -> "Chiseled stone walls and cold flagstones stretch into the gloom of this ancient passage."
            }
            val shopNote = if (room.shopId > 0) " A weathered merchant sign hangs beside a doorway here." else ""
            return base + shopNote
        }
    }

    suspend fun emitRoomLook(player: PlayerCharacter, forceVerbose: Boolean = true) {
        val room = worldRepository.getRoom(player.roomId) ?: return
        val sessionId = player.sessionId

        // 1. Effective lighting check
        val lightSpellBonus = player.activeSpells
            .filter { it.effectKind == SpellEffectKind.BUFF_LIGHT }
            .sumOf { it.magnitude }
        val torchBonus = player.equipped.values
            .filter { it.isLit }
            .sumOf { it.template.lightBonus }
        val effectiveLight = room.light + player.race.nightVision + lightSpellBonus + torchBonus

        // 2. Room Name (BrightCyan)
        terminal.sendLineToSession(sessionId, room.name, MudColorRole.ROOM_NAME, "room")

        if (effectiveLight < -150) {
            val darkDesc = CharacterFormulas.getLightDescription(effectiveLight) ?: "The room is pitch black - you can't see anything."
            terminal.sendLineToSession(sessionId, darkDesc, MudColorRole.DEFAULT, "room")
            terminal.sendPrompt(player)
            return
        }

        // 3. Room Description (Default / White) — omitted during brief movement if briefMode is enabled
        if (forceVerbose || !player.briefMode) {
            terminal.sendLineToSession(sessionId, buildDescription(room), MudColorRole.DEFAULT, "room")
        }

        // 4. Ground Items & Coins ("You notice ... here." in Cyan)
        val ground = groundRepository.get(room.id)
        if (ground != null) {
            val notices = mutableListOf<String>()
            synchronized(ground) {
                if (ground.copper > 0L) {
                    notices += CurrencyHelper.breakdown(ground.copper).formatText()
                }
                val grouped = ground.items.groupingBy { it.template.name }.eachCount()
                for ((itemName, count) in grouped) {
                    notices += if (count > 1) "$count $itemName" else itemName
                }
            }
            if (notices.isNotEmpty()) {
                terminal.sendLineToSession(
                    sessionId,
                    "You notice ${notices.joinToString(", ")} here.",
                    MudColorRole.ROOM_NOTICE,
                    "room",
                )
            }
        }

        // 5. "Also here:" (Players first, then Monsters colored by alignment)
        val otherPlayers = characterService.charactersInRoom(room.id, player.realmId)
            .filter { it.sessionId != player.sessionId && !it.isSneaking && !it.isSysopInvisible }
        val monsters = monsterService.getMonstersInRoom(room.id)
        if (otherPlayers.isNotEmpty() || monsters.isNotEmpty()) {
            val segs = mutableListOf<Pair<String, String>>()
            segs += "Also here: " to MudColorRole.ALSO_HERE_LABEL
            var first = true
            for (other in otherPlayers) {
                if (!first) segs += ", " to MudColorRole.ALSO_HERE_LABEL
                segs += other.name to MudColorRole.ALSO_HERE_PLAYER
                first = false
            }
            for (m in monsters) {
                if (!first) segs += ", " to MudColorRole.ALSO_HERE_LABEL
                val role = when {
                    m.alignment == 4 -> MudColorRole.MONSTER_GUARD
                    m.hostile -> MudColorRole.MONSTER_HOSTILE
                    else -> MudColorRole.MONSTER_PEACEFUL
                }
                segs += m.name to role
                first = false
            }
            segs += "." to MudColorRole.ALSO_HERE_LABEL
            terminal.sendToSession(sessionId, segs, category = "room", newline = true)
        }

        // 6. "Obvious exits:" (Green) — includes normal exits + any revealed hidden exits
        val visibleDirs = linkedSetOf<String>()
        visibleDirs.addAll(room.exits.keys)
        roomSecretsService?.getRevealedHiddenExits(player.sessionId, room.id)?.forEach { visibleDirs.add(it.direction) }
        val exitNames = visibleDirs.map { DIRECTION_FULL_NAMES[it] ?: it.lowercase() }
        val exitsText = if (exitNames.isEmpty()) "Obvious exits: NONE!!!" else "Obvious exits: ${exitNames.joinToString(", ")}"
        terminal.sendLineToSession(sessionId, exitsText, MudColorRole.EXITS, "room")

        // 7. Light note if dimly lit / blinded
        val lightDesc = CharacterFormulas.getLightDescription(effectiveLight)
        if (lightDesc != null) {
            terminal.sendLineToSession(sessionId, lightDesc, MudColorRole.DEFAULT, "room")
        }

        // 8. MajorMUD status prompt
        terminal.sendPrompt(player)
    }
}
