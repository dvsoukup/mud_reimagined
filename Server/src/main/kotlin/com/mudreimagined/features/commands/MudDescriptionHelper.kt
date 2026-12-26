package com.mudreimagined.features.commands

import com.mudreimagined.features.monsters.MobType
import com.mudreimagined.features.monsters.MonsterInstance

/**
 * Generates rich, authentic MajorMUD-style actor descriptions and social emote lines.
 */
object MudDescriptionHelper {

    fun describeMonster(m: MonsterInstance): List<String> {
        val typeDesc = when (m.mobType) {
            MobType.HUMANOID -> when {
                m.alignment == 4 -> "Clad in polished ward-plate and bearing the insignia of the town watch, ${m.name} surveys the area with steady vigilance."
                m.hostile -> "Scarred and alert, ${m.name} grips weathered gear and eyes passersby with unmistakable hostility."
                else -> "${m.name} goes about local business here, wearing practical travel-worn attire."
            }
            MobType.BEAST -> "Lean muscles ripple beneath coarse fur and hide as ${m.name} prowls low to the ground, nostrils flaring."
            MobType.UNDEAD -> "Pale, desiccated remains held together by dark necromantic will, ${m.name} radiates an unnatural graveyard chill."
            MobType.SPIRIT -> "A translucent, wavering silhouette of pale mist and cold light, ${m.name} drifts silently inches above the ground."
            MobType.CONSTRUCT -> "Carved from heavy rune-etched stone and bound iron, ${m.name} moves with grinding, relentless precision."
            MobType.ELEMENTAL -> "Crackling raw elemental force swirls into a shifting, unstable form that hums with primal energy."
            MobType.DEMON -> "Wreathed in sulfurous heat and jagged obsidian shadows, ${m.name} radiates malevolent abyssal fury."
            MobType.INSECTOID -> "Segmented chitin plates click softly as ${m.name} shifts on barbed legs, mandibles glistening."
        }

        val demeanor = when {
            m.alignment == 4 -> "Lawful Guard"
            m.hostile -> "Hostile"
            else -> "Peaceful"
        }

        val condition = "${m.name} is ${m.healthConditionText()}."
        return listOf(
            "${m.name} — Level ${m.level} ${m.mobType.displayName} ($demeanor)",
            typeDesc,
            condition,
        )
    }

    data class SocialTemplate(
        val selfNoTarget: String,
        val roomNoTarget: String,
        val selfTarget: String,
        val roomTarget: String,
    )

    val SOCIALS: Map<String, SocialTemplate> = mapOf(
        "wave" to SocialTemplate("You wave warmly.", "{actor} waves warmly.", "You wave at {target}.", "{actor} waves at {target}."),
        "bow" to SocialTemplate("You bow deeply.", "{actor} bows deeply.", "You bow respectfully to {target}.", "{actor} bows respectfully to {target}."),
        "smile" to SocialTemplate("You smile happily.", "{actor} smiles happily.", "You smile warmly at {target}.", "{actor} smiles warmly at {target}."),
        "laugh" to SocialTemplate("You burst out laughing!", "{actor} bursts out laughing!", "You laugh heartily at {target}.", "{actor} laughs heartily at {target}."),
        "cheer" to SocialTemplate("You let out a triumphant cheer!", "{actor} lets out a triumphant cheer!", "You cheer enthusiastically for {target}!", "{actor} cheers enthusiastically for {target}!"),
        "nod" to SocialTemplate("You nod solemnly.", "{actor} nods solemnly.", "You nod in agreement with {target}.", "{actor} nods at {target}."),
        "shrug" to SocialTemplate("You shrug helplessly.", "{actor} shrugs helplessly.", "You shrug at {target}.", "{actor} shrugs at {target}."),
        "dance" to SocialTemplate("You break into a lively jig!", "{actor} breaks into a lively jig!", "You dance around {target}!", "{actor} dances around {target}!"),
        "salute" to SocialTemplate("You snap a crisp salute.", "{actor} snaps a crisp salute.", "You salute {target} smartly.", "{actor} salutes {target} smartly."),
        "sigh" to SocialTemplate("You let out a weary sigh.", "{actor} lets out a weary sigh.", "You sigh heavily at {target}.", "{actor} sighs heavily at {target}."),
        "grin" to SocialTemplate("You grin mischievously.", "{actor} grins mischievously.", "You flash a wide grin at {target}.", "{actor} flashes a wide grin at {target}."),
        "taunt" to SocialTemplate("You issue a bold challenge to the room!", "{actor} issues a bold challenge!", "You taunt {target} mercilessly!", "{actor} taunts {target} mercilessly!"),
        "thank" to SocialTemplate("You express your gratitude.", "{actor} expresses gratitude.", "You thank {target} sincerely.", "{actor} thanks {target} sincerely."),
        "hug" to SocialTemplate("You hug yourself warmly.", "{actor} hugs themselves.", "You give {target} a hearty hug.", "{actor} gives {target} a hearty hug."),
        "poke" to SocialTemplate("You poke the air idly.", "{actor} pokes the air idly.", "You poke {target} in the ribs.", "{actor} pokes {target} in the ribs."),
    )
}
