package com.mudreimagined.features.commands

/**
 * A single command syntax entry inside a [HelpTopicCard].
 *
 * @property syntax Bold white command form (e.g., `"look <target>"`).
 * @property description White explanation of what that form does.
 */
data class HelpCommandUsage(
    val syntax: String,
    val description: String,
)

/**
 * An additional labeled section inside a [HelpTopicCard] (e.g., `Notes`, `Requirements`, `Targetable`).
 *
 * @property header Section title rendered in dark green with a trailing colon.
 * @property bullets Optional bullet items rendered in white.
 * @property rows Optional two-column bold-white / white rows (e.g., category index).
 */
data class HelpTopicSection(
    val header: String,
    val bullets: List<String> = emptyList(),
    val rows: List<HelpCommandUsage> = emptyList(),
)

/**
 * Structured text-based topic card displayed when a player runs `? <topic>` or `help <topic>`.
 *
 * @property key Canonical lookup key (matches [CommandDefinition.canonicalName] for commands).
 * @property title Display title shown in yellow at the top-left of the card.
 * @property aliases Explicit aliases/shortcuts shown under `Aliases:`.
 * @property usages One or more command syntax forms shown under `Commands:`.
 * @property sections Optional trailing sections (`Notes`, `Targetable`, `Requirements`, etc.).
 * @property summary Optional one-line overview placed directly beneath the header divider.
 */
data class HelpTopicCard(
    val key: String,
    val title: String,
    val aliases: List<String> = emptyList(),
    val usages: List<HelpCommandUsage> = emptyList(),
    val sections: List<HelpTopicSection> = emptyList(),
    val summary: String? = null,
)

/**
 * Resolution result for `? <topic>` / `help <topic>` lookups.
 */
sealed class HelpTopicResolution {
    /** Resolved to a specific [HelpTopicCard]. */
    data class Found(val card: HelpTopicCard) : HelpTopicResolution()

    /** Prefix matched multiple commands; caller should prompt the user to disambiguate. */
    data class Ambiguous(val input: String, val candidates: List<String>) : HelpTopicResolution()

    /** No matching command, alias, direction, or category topic was found. */
    data class NotFound(val input: String) : HelpTopicResolution()
}

/**
 * Complete catalog and renderer for all `? <topic>` text-based help topic cards.
 *
 * Covers every canonical command registered in [CommandRegistry.createDefault], plus
 * directional movement, chat prefix shortcuts, `expr`, `clearqueue`, category overviews,
 * and the bare `?` help index.
 */
object HelpTopicCatalog {
    const val CARD_WIDTH = 76
    const val TOPIC_BADGE = "Topic"
    private const val MIN_COMMAND_COL_WIDTH = 24
    private const val MAX_COMMAND_COL_WIDTH = 34

    private val extraTopicAliases: Map<String, String> = mapOf(
        // Directional movement
        "n" to "move",
        "s" to "move",
        "e" to "move",
        "w" to "move",
        "ne" to "move",
        "nw" to "move",
        "se" to "move",
        "sw" to "move",
        "u" to "move",
        "d" to "move",
        "north" to "move",
        "south" to "move",
        "east" to "move",
        "west" to "move",
        "northeast" to "move",
        "northwest" to "move",
        "southeast" to "move",
        "southwest" to "move",
        "up" to "move",
        "down" to "move",
        "movement" to "move",
        "directions" to "move",
        // Queue shortcuts
        "clearqueue" to "queue",
        "cq" to "queue",
        // Chat prefix shortcuts
        "." to "say",
        "\"" to "yell",
        "/" to "telepath",
        ">" to "telepath",
        "'" to "broadcast",
        "-" to "broadcast",
        // Category aliases
        "explore" to "world",
        "exploration" to "world",
        "shop" to "items",
        "shops" to "items",
        "bank" to "items",
        "banking" to "items",
        "hero" to "character",
        "char" to "character",
        "chat" to "social",
        "util" to "utilities",
        "utility" to "utilities",
    )

    private val cardsByKey: Map<String, HelpTopicCard> = buildCards().associateBy { it.key }

    /**
     * Returns all registered [HelpTopicCard]s keyed by canonical topic key.
     */
    fun allCards(): Map<String, HelpTopicCard> = cardsByKey

    /**
     * Looks up a topic card directly by canonical key.
     */
    fun getCard(key: String): HelpTopicCard? = cardsByKey[key.trim().lowercase()]

    /**
     * Resolves a raw `? <topic>` query using direct topic keys, extra aliases (directions,
     * chat prefixes, category aliases), and [CommandRegistry] exact/alias/prefix resolution.
     */
    fun resolve(rawTopic: String, commandRegistry: CommandRegistry): HelpTopicResolution {
        val normalized = rawTopic.trim().lowercase()
        if (normalized.isEmpty()) {
            return HelpTopicResolution.Found(cardsByKey.getValue("help"))
        }

        // 1. Direct card key match (canonical command, category, move, expr, help)
        cardsByKey[normalized]?.let { return HelpTopicResolution.Found(it) }

        // 2. Extra alias match (directions, chat prefixes, category aliases, clearqueue)
        extraTopicAliases[normalized]?.let { targetKey ->
            cardsByKey[targetKey]?.let { return HelpTopicResolution.Found(it) }
        }

        // 3. CommandRegistry resolution (exact, explicit alias, or unambiguous prefix)
        return when (val cmdRes = commandRegistry.resolve(normalized)) {
            is CommandResolution.Resolved -> {
                val card = cardsByKey[cmdRes.canonicalCommand]
                if (card != null) {
                    HelpTopicResolution.Found(card)
                } else {
                    HelpTopicResolution.NotFound(normalized)
                }
            }
            is CommandResolution.Ambiguous -> HelpTopicResolution.Ambiguous(normalized, cmdRes.candidates)
            is CommandResolution.Unknown -> HelpTopicResolution.NotFound(normalized)
        }
    }

    /**
     * Builds the styled header and divider lines for a topic card:
     * yellow bold title on the left, light purple `"Topic"` flush right, followed by a dark green divider.
     */
    fun renderHeaderLines(title: String): List<List<Pair<String, String>>> {
        val gap = (CARD_WIDTH - title.length - TOPIC_BADGE.length).coerceAtLeast(2)
        val headerLine = listOf(
            title to MudColorRole.HELP_TOPIC,
            " ".repeat(gap) to MudColorRole.HELP_TEXT,
            TOPIC_BADGE to MudColorRole.HELP_BADGE,
        )
        val dividerLine = listOf("-".repeat(CARD_WIDTH) to MudColorRole.HELP_DIVIDER)
        return listOf(headerLine, dividerLine)
    }

    /**
     * Renders a [HelpTopicCard] into styled terminal output lines (`List<Pair<text, role>>`).
     */
    fun renderCard(card: HelpTopicCard): List<List<Pair<String, String>>> {
        val lines = mutableListOf<List<Pair<String, String>>>()
        lines.addAll(renderHeaderLines(card.title))

        if (!card.summary.isNullOrBlank()) {
            lines.add(listOf(card.summary to MudColorRole.HELP_TEXT))
        }

        if (card.aliases.isNotEmpty()) {
            lines.add(listOf("" to MudColorRole.HELP_TEXT))
            lines.add(
                listOf(
                    "Aliases: " to MudColorRole.HELP_LABEL,
                    card.aliases.joinToString(", ") to MudColorRole.HELP_TEXT,
                ),
            )
        }

        if (card.usages.isNotEmpty()) {
            lines.add(listOf("" to MudColorRole.HELP_TEXT))
            lines.add(listOf("Commands:" to MudColorRole.HELP_LABEL))
            val colWidth = computeColumnWidth(card.usages)
            for (usage in card.usages) {
                lines.add(formatUsageRow(usage, colWidth))
            }
        }

        for (section in card.sections) {
            lines.add(listOf("" to MudColorRole.HELP_TEXT))
            lines.add(listOf("${section.header}:" to MudColorRole.HELP_LABEL))
            for (bullet in section.bullets) {
                lines.add(listOf("  - $bullet" to MudColorRole.HELP_TEXT))
            }
            if (section.rows.isNotEmpty()) {
                val colWidth = computeColumnWidth(section.rows)
                for (row in section.rows) {
                    lines.add(formatUsageRow(row, colWidth))
                }
            }
        }

        return lines
    }

    private fun computeColumnWidth(rows: List<HelpCommandUsage>): Int {
        val longest = rows.maxOfOrNull { it.syntax.length } ?: MIN_COMMAND_COL_WIDTH
        return (longest + 2).coerceIn(MIN_COMMAND_COL_WIDTH, MAX_COMMAND_COL_WIDTH)
    }

    private fun formatUsageRow(usage: HelpCommandUsage, colWidth: Int): List<Pair<String, String>> {
        val padded = if (usage.syntax.length + 2 <= colWidth) {
            "  " + usage.syntax.padEnd(colWidth)
        } else {
            "  ${usage.syntax}  "
        }
        return listOf(
            padded to MudColorRole.HELP_COMMAND,
            usage.description to MudColorRole.HELP_TEXT,
        )
    }

    private fun buildCards(): List<HelpTopicCard> = listOf(
        // =====================================================================
        // Help Index & Category Overview Cards
        // =====================================================================
        HelpTopicCard(
            key = "help",
            title = "Help",
            aliases = listOf("help", "?"),
            usages = listOf(
                HelpCommandUsage("? <command>", "Show the topic card for any command or alias"),
                HelpCommandUsage("? <category>", "Browse commands grouped by category"),
                HelpCommandUsage("? exp", "Show your XP summary and upcoming level table"),
                HelpCommandUsage("? expr <rate>", "Estimate time to next level at an XP/hr rate"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Categories",
                    rows = listOf(
                        HelpCommandUsage("world", "Movement, doors, searching, tracking, maps"),
                        HelpCommandUsage("combat", "Melee attacks, martial arts, guard, flee, rob"),
                        HelpCommandUsage("magic", "Casting, spells, purging, meditation"),
                        HelpCommandUsage("items", "Inventory, gear, shops, gang shops, banking"),
                        HelpCommandUsage("character", "Stats, rest, stealth, training, preferences"),
                        HelpCommandUsage("social", "Chat channels, who, topten, NPCs, emotes, party, gang"),
                        HelpCommandUsage("utilities", "Quests, reputation, aliases, command queue, xprate"),
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "world",
            title = "World & Exploration",
            aliases = listOf("world", "explore"),
            summary = "Type '? <command>' for full syntax and details on any command below.",
            sections = listOf(
                HelpTopicSection(
                    header = "Commands",
                    rows = listOf(
                        HelpCommandUsage("n/s/e/w/ne/nw/se/sw/u/d", "Move in a cardinal, diagonal, or vertical direction"),
                        HelpCommandUsage("go, look, exits, map, room", "Navigate passages and inspect your surroundings"),
                        HelpCommandUsage("search, track", "Find hidden passages, items, and nearby tracks"),
                        HelpCommandUsage("push, close, lock", "Operate buttons, levers, and doors"),
                        HelpCommandUsage("picklock, disarm", "Pick locked doors/chests and disarm traps"),
                        HelpCommandUsage("follow, drag, aid, home", "Travel with allies, rescue downed players, return home"),
                        HelpCommandUsage("brief, verbose, version", "Toggle room description length and view server version"),
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "combat",
            title = "Combat",
            aliases = listOf("combat"),
            summary = "Type '? <command>' for full syntax and details on any command below.",
            sections = listOf(
                HelpTopicSection(
                    header = "Commands",
                    rows = listOf(
                        HelpCommandUsage("attack, break, flee", "Engage a target, disengage combat, or run away"),
                        HelpCommandUsage("backstab, bash, smash", "Special melee strikes (stealth, stagger, knockdown)"),
                        HelpCommandUsage("punch, kick, jumpkick", "Unarmed Mystic martial arts attacks"),
                        HelpCommandUsage("guard, rob, consider", "Defensive stance, pickpocket copper, gauge enemy strength"),
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "magic",
            title = "Magic & Spells",
            aliases = listOf("magic"),
            summary = "Type '? <command>' for full syntax and details on any command below.",
            sections = listOf(
                HelpTopicSection(
                    header = "Commands",
                    rows = listOf(
                        HelpCommandUsage("cast, <shortname>", "Cast a known spell (or type its 4-letter shortname)"),
                        HelpCommandUsage("spells", "List all spells you know with shortnames and costs"),
                        HelpCommandUsage("purge", "Dispel active spell effects on yourself"),
                        HelpCommandUsage("meditate", "Enter deep meditation to rapidly recover Mana or Kai"),
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "items",
            title = "Items, Shops & Banking",
            aliases = listOf("items", "shop", "bank"),
            summary = "Type '? <command>' for full syntax and details on any command below.",
            sections = listOf(
                HelpTopicSection(
                    header = "Commands",
                    rows = listOf(
                        HelpCommandUsage("inventory, keys", "Inspect carried gear, coins, encumbrance, and keys"),
                        HelpCommandUsage("get, put, drop, give, share", "Pick up, store, drop, hand over, or split items/coins"),
                        HelpCommandUsage("equip, remove, use", "Wear/wield gear, unequip items, or consume/read items"),
                        HelpCommandUsage("light, extinguish, appraise", "Toggle light sources and estimate item market value"),
                        HelpCommandUsage("list, buy, sell", "Browse and trade with merchants or temples"),
                        HelpCommandUsage("stock, unstock, markup", "Manage inventory and pricing in a gang-owned shop"),
                        HelpCommandUsage("deposit, withdraw, balance", "Manage your banked copper at a bank"),
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "character",
            title = "Character & Progression",
            aliases = listOf("character", "hero"),
            summary = "Type '? <command>' for full syntax and details on any command below.",
            sections = listOf(
                HelpTopicSection(
                    header = "Commands",
                    rows = listOf(
                        HelpCommandUsage("stat, health, wealth", "Inspect character sheet, vitals, and coins"),
                        HelpCommandUsage("experience, abilities, profile", "View XP progress, skills, and character profile"),
                        HelpCommandUsage("rest, meditate", "Accelerate HP or Mana/Kai recovery out of combat"),
                        HelpCommandUsage("sneak, hide", "Move unseen or hide in shadows / stash items on ground"),
                        HelpCommandUsage("train, allocate", "Advance levels at a trainer and spend Character Points"),
                        HelpCommandUsage("reroll, races, classes", "View races/classes or reroll a fresh character"),
                        HelpCommandUsage("set, suicide, logout", "Configure preferences, end a life, or safely log out"),
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "social",
            title = "Social, Party & Gang",
            aliases = listOf("social", "chat"),
            summary = "Type '? <command>' for full syntax and details on any command below.",
            sections = listOf(
                HelpTopicSection(
                    header = "Commands",
                    rows = listOf(
                        HelpCommandUsage("say, yell, telepath", "Speak to the room, shout nearby, or message a player"),
                        HelpCommandUsage("gossip, auction, broadcast", "Send realm-wide chat, trade posts, or announcements"),
                        HelpCommandUsage("who, topten, greet, ask, action", "Find online players, rankings, talk to NPCs, or emote"),
                        HelpCommandUsage("ignore, unignore, ignores", "Mute or unmute chat from specific players"),
                        HelpCommandUsage("forgive, toggle", "Forgive PvP actions and toggle chat channels"),
                        HelpCommandUsage("party, ptell, invite, join, leave", "Form parties, manage combat ranks, and party chat"),
                        HelpCommandUsage("gang, gangpath, create, disband", "Manage gang membership, ranks, and gang chat"),
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "utilities",
            title = "Quests & Utilities",
            aliases = listOf("utilities", "util"),
            summary = "Type '? <command>' for full syntax and details on any command below.",
            sections = listOf(
                HelpTopicSection(
                    header = "Commands",
                    rows = listOf(
                        HelpCommandUsage("quests, accept, complete, abandon", "Browse, accept, turn in, or abandon quests"),
                        HelpCommandUsage("reputation", "Check your standing with realm factions"),
                        HelpCommandUsage("xprate, ? exp, ? expr", "Track personal XP/hr and estimate time to level"),
                        HelpCommandUsage("alias, unalias, aliases", "Create, remove, or list personal command macros"),
                        HelpCommandUsage("queue, clearqueue", "Inspect or flush your pending command queue"),
                        HelpCommandUsage("sysop", "Execute sysop administration commands (staff only)"),
                    ),
                ),
            ),
        ),

        // =====================================================================
        // Exploration & World Commands
        // =====================================================================
        HelpTopicCard(
            key = "move",
            title = "Movement",
            aliases = listOf("n", "s", "e", "w", "ne", "nw", "se", "sw", "u", "d"),
            usages = listOf(
                HelpCommandUsage("n / north", "Move one room north"),
                HelpCommandUsage("s / south", "Move one room south"),
                HelpCommandUsage("e / east", "Move one room east"),
                HelpCommandUsage("w / west", "Move one room west"),
                HelpCommandUsage("ne / nw / se / sw", "Move one room diagonally"),
                HelpCommandUsage("u / up, d / down", "Move up or down stairs, ladders, or shafts"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf(
                        "You can chain movement or commands using semicolons (e.g., n;n;e).",
                        "Use 'go <exit>' for named exits or passages that are not compass directions.",
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "look",
            title = "Look",
            aliases = listOf("l", "ex", "exam", "examine"),
            usages = listOf(
                HelpCommandUsage("look", "Look at the room around you"),
                HelpCommandUsage("look <direction>", "Peek into the adjacent room in that direction"),
                HelpCommandUsage("look <target>", "Inspect a target to get a description of it"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Targetable",
                    bullets = listOf("Players, monsters, NPCs, items, and known spells"),
                ),
            ),
        ),
        HelpTopicCard(
            key = "exits",
            title = "Exits",
            usages = listOf(
                HelpCommandUsage("exits", "List all obvious and revealed exits from your current room"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Hidden passages only appear after you discover them with 'search' or 'push'."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "search",
            title = "Search",
            aliases = listOf("sea"),
            usages = listOf(
                HelpCommandUsage("search", "Search the room for hidden exits, secret caches, or concealed items"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Revealed hidden items and coins become visible on the room floor so you can 'get' them."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "picklock",
            title = "Picklock",
            aliases = listOf("pick", "unlock"),
            usages = listOf(
                HelpCommandUsage("picklock <direction>", "Attempt to pick a locked door in that direction"),
                HelpCommandUsage("picklock <target>", "Attempt to pick a locked chest or mechanism"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Success scales with your Picklocks skill and Agility."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "disarm",
            title = "Disarm",
            usages = listOf(
                HelpCommandUsage("disarm [target]", "Attempt to disarm a detected trap in the current room"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Success depends on your Traps skill; failing may trigger the trap."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "push",
            title = "Push",
            aliases = listOf("press", "pull", "open"),
            usages = listOf(
                HelpCommandUsage("push [target]", "Press a button, pull a lever, or open a door/passage"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Also triggers room mechanisms and secret switches when present."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "close",
            title = "Close",
            usages = listOf(
                HelpCommandUsage("close [door|direction]", "Close an open door or mechanism in the current room"),
            ),
        ),
        HelpTopicCard(
            key = "lock",
            title = "Lock",
            usages = listOf(
                HelpCommandUsage("lock [door|direction]", "Lock a closed door or chest using a matching key"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("You must carry the required key in your inventory or keyring."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "go",
            title = "Go",
            aliases = listOf("enter", "borrow", "row", "climb", "crawl"),
            usages = listOf(
                HelpCommandUsage("go <direction>", "Move one room in a compass or vertical direction"),
                HelpCommandUsage("go <exit>", "Enter a named room exit, portal, or special passage"),
            ),
        ),
        HelpTopicCard(
            key = "follow",
            title = "Follow",
            usages = listOf(
                HelpCommandUsage("follow <player>", "Automatically follow another adventurer as they move"),
                HelpCommandUsage("follow off", "Stop following your current leader"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("The target player must be in your current room when you start following."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "drag",
            title = "Drag",
            usages = listOf(
                HelpCommandUsage("drag <player> <direction>", "Drag an unconscious or resting adventurer into an adjacent room"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Useful for pulling a fallen party member out of danger to heal or stabilize them."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "home",
            title = "Home",
            usages = listOf(
                HelpCommandUsage("home", "Return to Newhaven, Village Entrance when out of combat"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Requirements",
                    bullets = listOf("You must not be engaged in combat."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "room",
            title = "Room",
            usages = listOf(
                HelpCommandUsage("room", "Display the current room ID, biome, safe-room flag, and exits"),
            ),
        ),
        HelpTopicCard(
            key = "flee",
            title = "Flee",
            aliases = listOf("run"),
            usages = listOf(
                HelpCommandUsage("flee", "Attempt to break free from combat and escape through an exit"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Fleeing can fail against faster or blocking enemies; try again if blocked."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "track",
            title = "Track",
            usages = listOf(
                HelpCommandUsage("track", "Scan adjacent rooms for nearby monster or adventurer tracks"),
                HelpCommandUsage("track <target>", "Search for tracks belonging to a specific creature or player"),
            ),
        ),
        HelpTopicCard(
            key = "map",
            title = "Map",
            usages = listOf(
                HelpCommandUsage("map", "Display an ASCII map of your current room and nearby connections"),
            ),
        ),
        HelpTopicCard(
            key = "brief",
            title = "Brief",
            usages = listOf(
                HelpCommandUsage("brief", "Switch to brief room descriptions while traveling"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Type 'look' anytime for the full room description, or 'verbose' to turn full descriptions back on."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "verbose",
            title = "Verbose",
            usages = listOf(
                HelpCommandUsage("verbose", "Switch to full room descriptions whenever you enter a room"),
            ),
        ),
        HelpTopicCard(
            key = "aid",
            title = "Aid",
            usages = listOf(
                HelpCommandUsage("aid [player]", "Stabilize an unconscious adventurer so they stop bleeding out"),
            ),
        ),
        HelpTopicCard(
            key = "version",
            title = "Version",
            usages = listOf(
                HelpCommandUsage("version", "Display the server version banner and active realm information"),
            ),
        ),

        // =====================================================================
        // Combat Commands
        // =====================================================================
        HelpTopicCard(
            key = "attack",
            title = "Attack",
            aliases = listOf("a", "att", "k", "kill"),
            usages = listOf(
                HelpCommandUsage("attack <target>", "Engage a monster or target in melee or ranged combat"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf(
                        "Auto-combat continues each round until the target dies, flees, or you type 'break' or 'flee'.",
                        "Combat is disabled inside safe rooms.",
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "backstab",
            title = "Backstab",
            aliases = listOf("bs"),
            usages = listOf(
                HelpCommandUsage("backstab <target>", "Strike from stealth for high critical damage"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Requirements",
                    bullets = listOf(
                        "Requires a stealth-capable class (e.g., Thief / Ninja) and a suitable weapon.",
                        "Must be hidden or sneaking before initiating the strike.",
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "bash",
            title = "Bash",
            aliases = listOf("aa"),
            usages = listOf(
                HelpCommandUsage("bash <target>", "Deliver a heavy bashing blow that can stagger an enemy"),
            ),
        ),
        HelpTopicCard(
            key = "smash",
            title = "Smash",
            usages = listOf(
                HelpCommandUsage("smash <target>", "Deliver a crushing smash that can knock an enemy off their feet"),
            ),
        ),
        HelpTopicCard(
            key = "punch",
            title = "Punch",
            aliases = listOf("p"),
            usages = listOf(
                HelpCommandUsage("punch <target>", "Fast unarmed martial arts punch attack"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Requirements",
                    bullets = listOf("Class: Mystic, fighting unarmed (no weapon equipped)."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "kick",
            title = "Kick",
            usages = listOf(
                HelpCommandUsage("kick <target>", "Sweeping unarmed martial arts kick for +33% damage"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Requirements",
                    bullets = listOf("Class: Mystic (Level 2+), fighting unarmed."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "jumpkick",
            title = "Jumpkick",
            usages = listOf(
                HelpCommandUsage("jumpkick <target>", "Soaring flying kick for +66% unarmed damage"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Requirements",
                    bullets = listOf("Class: Mystic (Level 5+), fighting unarmed."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "guard",
            title = "Guard",
            usages = listOf(
                HelpCommandUsage("guard", "Toggle a defensive guard stance to raise AC until you move"),
            ),
        ),
        HelpTopicCard(
            key = "rob",
            title = "Rob",
            usages = listOf(
                HelpCommandUsage("rob <target>", "Attempt to pickpocket copper from a creature in the room"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Uses your Thievery skill; getting caught may provoke the target."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "break",
            title = "Break",
            aliases = listOf("stop"),
            usages = listOf(
                HelpCommandUsage("break", "Disengage and toggle off auto-combat"),
            ),
        ),
        HelpTopicCard(
            key = "consider",
            title = "Consider",
            aliases = listOf("con"),
            usages = listOf(
                HelpCommandUsage("consider <target>", "Assess a creature's relative level and threat compared to you"),
            ),
        ),

        // =====================================================================
        // Magic Commands
        // =====================================================================
        HelpTopicCard(
            key = "cast",
            title = "Cast",
            aliases = listOf("c", "invoke"),
            usages = listOf(
                HelpCommandUsage("cast <spell>", "Cast a known self or room-wide spell"),
                HelpCommandUsage("cast <spell> <target>", "Cast a known spell at a monster, player, or item"),
                HelpCommandUsage("<shortname> [target]", "Cast directly using a spell's 4-letter shortname"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf(
                        "Consumes Mana or Kai depending on your class.",
                        "Type 'spells' to list all spells you know and their shortnames.",
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "spells",
            title = "Spells",
            aliases = listOf("sp", "powers"),
            usages = listOf(
                HelpCommandUsage("spells", "List all spells you know along with shortnames and Mana/Kai cost"),
            ),
        ),
        HelpTopicCard(
            key = "purge",
            title = "Purge",
            usages = listOf(
                HelpCommandUsage("purge", "Dispel active spell effects on yourself"),
                HelpCommandUsage("purge <spell|all>", "Dispel a specific active buff/effect or all effects"),
            ),
        ),

        // =====================================================================
        // Items, Shops & Banking Commands
        // =====================================================================
        HelpTopicCard(
            key = "get",
            title = "Get",
            aliases = listOf("g", "take"),
            usages = listOf(
                HelpCommandUsage("get <item>", "Pick up a named item from the room floor"),
                HelpCommandUsage("get <amount> <coin>", "Pick up a specific amount of copper, silver, gold, or platinum"),
                HelpCommandUsage("get coins", "Pick up all visible coins from the room floor"),
                HelpCommandUsage("get all", "Pick up all visible items and coins in the room"),
            ),
        ),
        HelpTopicCard(
            key = "put",
            title = "Put",
            usages = listOf(
                HelpCommandUsage("put <item> in <container>", "Place a carried item into a container"),
            ),
        ),
        HelpTopicCard(
            key = "drop",
            title = "Drop",
            usages = listOf(
                HelpCommandUsage("drop <item>", "Drop a carried item onto the room floor"),
                HelpCommandUsage("drop <amount> <coin>", "Drop coins (copper, silver, gold, platinum, or runic) on the ground"),
            ),
        ),
        HelpTopicCard(
            key = "give",
            title = "Give",
            usages = listOf(
                HelpCommandUsage("give <item> <player>", "Hand a carried item to another adventurer in the room"),
                HelpCommandUsage("give <amount> <coin> <player>", "Give coins to another adventurer in the room"),
            ),
        ),
        HelpTopicCard(
            key = "share",
            title = "Share",
            usages = listOf(
                HelpCommandUsage("share <amount> [coin]", "Split coins evenly with other adventurers in the room"),
            ),
        ),
        HelpTopicCard(
            key = "equip",
            title = "Equip",
            aliases = listOf("eq", "wear", "wield", "arm", "ready"),
            usages = listOf(
                HelpCommandUsage("equip <item>", "Equip a weapon, shield, armor piece, or accessory from inventory"),
                HelpCommandUsage("equip <item> <slot>", "Equip an item into a specific slot (e.g., finger1, finger2)"),
            ),
        ),
        HelpTopicCard(
            key = "remove",
            title = "Remove",
            aliases = listOf("rem", "unequip"),
            usages = listOf(
                HelpCommandUsage("remove <item>", "Unequip a worn or wielded item and return it to your inventory"),
            ),
        ),
        HelpTopicCard(
            key = "use",
            title = "Use",
            aliases = listOf("drink", "eat", "read"),
            usages = listOf(
                HelpCommandUsage("use <item>", "Consume food/potions, read a scroll, or activate a usable item"),
            ),
        ),
        HelpTopicCard(
            key = "light",
            title = "Light",
            usages = listOf(
                HelpCommandUsage("light <item>", "Light a carried torch, lantern, or other light source"),
            ),
        ),
        HelpTopicCard(
            key = "extinguish",
            title = "Extinguish",
            aliases = listOf("unlight"),
            usages = listOf(
                HelpCommandUsage("extinguish <item>", "Extinguish a lit light source to conserve fuel"),
            ),
        ),
        HelpTopicCard(
            key = "appraise",
            title = "Appraise",
            aliases = listOf("app"),
            usages = listOf(
                HelpCommandUsage("appraise <item>", "Estimate the market value of an item"),
            ),
        ),
        HelpTopicCard(
            key = "inventory",
            title = "Inventory",
            aliases = listOf("i", "inv", "inve"),
            usages = listOf(
                HelpCommandUsage("inventory", "Show equipped gear, carried items, coins, and encumbrance"),
            ),
        ),
        HelpTopicCard(
            key = "keys",
            title = "Keys",
            usages = listOf(
                HelpCommandUsage("keys", "List all keys currently carried on your keyring"),
            ),
        ),
        HelpTopicCard(
            key = "list",
            title = "List",
            usages = listOf(
                HelpCommandUsage("list", "List items and services offered by a merchant or temple in the room"),
            ),
        ),
        HelpTopicCard(
            key = "buy",
            title = "Buy",
            usages = listOf(
                HelpCommandUsage("buy <item>", "Purchase an item from a merchant in the room"),
                HelpCommandUsage("buy healing", "Purchase HP restoration at a temple"),
                HelpCommandUsage("buy cure poison", "Purchase poison removal at a temple"),
            ),
        ),
        HelpTopicCard(
            key = "sell",
            title = "Sell",
            usages = listOf(
                HelpCommandUsage("sell <item>", "Sell a carried item to a merchant in the room"),
            ),
        ),
        HelpTopicCard(
            key = "stock",
            title = "Stock",
            usages = listOf(
                HelpCommandUsage("stock <item>", "Stock a carried item for sale in your gang-owned shop"),
            ),
        ),
        HelpTopicCard(
            key = "unstock",
            title = "Unstock",
            usages = listOf(
                HelpCommandUsage("unstock <item>", "Remove an item from your gang-owned shop inventory"),
            ),
        ),
        HelpTopicCard(
            key = "markup",
            title = "Markup",
            usages = listOf(
                HelpCommandUsage("markup <percent>", "Set the price markup percentage for your gang-owned shop"),
            ),
        ),
        HelpTopicCard(
            key = "deposit",
            title = "Deposit",
            aliases = listOf("dep"),
            usages = listOf(
                HelpCommandUsage("deposit <amount> [coin]", "Deposit coins into your bank account while at a bank"),
                HelpCommandUsage("deposit all", "Deposit all carried coins into your bank account"),
            ),
        ),
        HelpTopicCard(
            key = "withdraw",
            title = "Withdraw",
            aliases = listOf("with"),
            usages = listOf(
                HelpCommandUsage("withdraw <amount> [coin]", "Withdraw coins from your bank account while at a bank"),
            ),
        ),
        HelpTopicCard(
            key = "balance",
            title = "Balance",
            aliases = listOf("bal", "bankbook"),
            usages = listOf(
                HelpCommandUsage("balance", "Check your stored bank balance"),
            ),
        ),

        // =====================================================================
        // Character Info, Stealth, Rest & Progression Commands
        // =====================================================================
        HelpTopicCard(
            key = "stat",
            title = "Stat",
            aliases = listOf("st", "sta", "stats", "status"),
            usages = listOf(
                HelpCommandUsage("stat", "Display your full character sheet, stats, AC, and combat values"),
                HelpCommandUsage("stat <target>", "Inspect another adventurer or monster in the room"),
            ),
        ),
        HelpTopicCard(
            key = "health",
            title = "Health",
            aliases = listOf("he"),
            usages = listOf(
                HelpCommandUsage("health", "Display your current Hit Points, Mana/Kai, and active effects"),
            ),
        ),
        HelpTopicCard(
            key = "wealth",
            title = "Wealth",
            aliases = listOf("we"),
            usages = listOf(
                HelpCommandUsage("wealth", "Display your carried coins and banked wealth"),
            ),
        ),
        HelpTopicCard(
            key = "abilities",
            title = "Abilities",
            aliases = listOf("ab", "skills"),
            usages = listOf(
                HelpCommandUsage("abilities", "Display your class abilities, combat skills, and passive bonuses"),
            ),
        ),
        HelpTopicCard(
            key = "profile",
            title = "Profile",
            aliases = listOf("pr"),
            usages = listOf(
                HelpCommandUsage("profile", "Display your character's race, class, title, lives, and alignment"),
            ),
        ),
        HelpTopicCard(
            key = "experience",
            title = "Experience",
            aliases = listOf("exp", "experience"),
            usages = listOf(
                HelpCommandUsage("exp", "Show your current XP and progress to the next level"),
                HelpCommandUsage("? exp", "Show your XP summary and upcoming level table"),
                HelpCommandUsage("? expr <xp_per_hour>", "Estimate time to next level at a given XP/hr rate"),
            ),
        ),
        HelpTopicCard(
            key = "expr",
            title = "Experience Rate Calculator",
            aliases = listOf("? expr"),
            usages = listOf(
                HelpCommandUsage("? expr <xp_per_hour>", "Calculate time to next level at a given XP-per-hour rate"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Examples",
                    bullets = listOf(
                        "? expr 5000   Estimate hours and minutes to next level at 5,000 XP/hr",
                        "Use 'xprate' or '? exp' to see your live session XP/hr rate.",
                    ),
                ),
            ),
        ),
        HelpTopicCard(
            key = "rest",
            title = "Rest",
            aliases = listOf("r"),
            usages = listOf(
                HelpCommandUsage("rest", "Sit down or stand up to accelerate Hit Point recovery"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Requirements",
                    bullets = listOf("You must be out of combat to sit down and rest."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "meditate",
            title = "Meditate",
            aliases = listOf("med"),
            usages = listOf(
                HelpCommandUsage("meditate", "Enter or leave deep meditation to rapidly recover Mana or Kai"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Requirements",
                    bullets = listOf("Requires a Mana or Kai pool and you must be out of combat."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "sneak",
            title = "Sneak",
            usages = listOf(
                HelpCommandUsage("sneak", "Toggle stealth movement so you enter and leave rooms unseen"),
            ),
        ),
        HelpTopicCard(
            key = "hide",
            title = "Hide",
            aliases = listOf("stash"),
            usages = listOf(
                HelpCommandUsage("hide", "Hide in the shadows of the current room"),
                HelpCommandUsage("hide <item>", "Conceal an item from your inventory on the room floor"),
                HelpCommandUsage("hide <amount> <coin>", "Stash coins on the room floor out of plain sight"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Hidden items and stashed coins can be found with 'search' or picked up directly if you know their name."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "train",
            title = "Train",
            aliases = listOf("tra"),
            usages = listOf(
                HelpCommandUsage("train", "Train at a class trainer when you have enough XP to level up"),
            ),
        ),
        HelpTopicCard(
            key = "allocate",
            title = "Allocate",
            aliases = listOf("alloc"),
            usages = listOf(
                HelpCommandUsage("allocate <stat> [points]", "Spend Character Points (CP) to permanently raise a primary stat"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Stats",
                    bullets = listOf("str, int, wis, agi, hea, cha"),
                ),
            ),
        ),
        HelpTopicCard(
            key = "reroll",
            title = "Reroll",
            usages = listOf(
                HelpCommandUsage("reroll <name> <race> <class>", "Reroll your character with a new name, race, and class in Newhaven"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Type 'races' and 'classes' to see all valid race and class IDs."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "races",
            title = "Races",
            usages = listOf(
                HelpCommandUsage("races", "List all playable races and their IDs"),
            ),
        ),
        HelpTopicCard(
            key = "classes",
            title = "Classes",
            usages = listOf(
                HelpCommandUsage("classes", "List all playable classes and their IDs"),
            ),
        ),
        HelpTopicCard(
            key = "set",
            title = "Set",
            usages = listOf(
                HelpCommandUsage("set", "View all of your current player preference settings"),
                HelpCommandUsage("set <key> <value>", "Change a player preference (e.g., brief, look, talk, receive, warning, keep)"),
            ),
        ),
        HelpTopicCard(
            key = "suicide",
            title = "Suicide",
            usages = listOf(
                HelpCommandUsage("suicide", "End your current character life and return to spawn"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Costs one character life just like dying in combat."),
                ),
            ),
        ),
        HelpTopicCard(
            key = "logout",
            title = "Logout",
            aliases = listOf("x", "exit", "quit"),
            usages = listOf(
                HelpCommandUsage("logout", "Kneel down for 10 seconds to safely exit the realm"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("Moving or entering combat cancels the logout countdown."),
                ),
            ),
        ),

        // =====================================================================
        // Social, Chat, Party & Gang Commands
        // =====================================================================
        HelpTopicCard(
            key = "who",
            title = "Who",
            aliases = listOf("scan"),
            usages = listOf(
                HelpCommandUsage("who", "List all online adventurers in your realm"),
                HelpCommandUsage("who map", "List online adventurers currently in your map area"),
            ),
        ),
        HelpTopicCard(
            key = "xprate",
            title = "XP Rate",
            usages = listOf(
                HelpCommandUsage("xprate", "Display your personal XP-per-hour grind rate and session progress"),
            ),
        ),
        HelpTopicCard(
            key = "party",
            title = "Party",
            usages = listOf(
                HelpCommandUsage("party", "Show current party members, combat ranks, and HP"),
                HelpCommandUsage("party invite <player>", "Invite an adventurer to join your party"),
                HelpCommandUsage("party accept / decline", "Respond to a pending party invitation"),
                HelpCommandUsage("party kick <player>", "Remove a member from your party (leader only)"),
                HelpCommandUsage("party leave", "Leave your current party"),
                HelpCommandUsage("party rank <front|mid|back>", "Set your combat formation rank"),
                HelpCommandUsage("party leader <player>", "Transfer party leadership to another member"),
                HelpCommandUsage("party say <message>", "Send a message to party chat"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Shortcuts",
                    bullets = listOf("invite, join, leave, uninvite, frontrank, midrank, backrank, ptell"),
                ),
            ),
        ),
        HelpTopicCard(
            key = "join",
            title = "Join",
            usages = listOf(
                HelpCommandUsage("join [player]", "Accept a pending party invitation"),
            ),
        ),
        HelpTopicCard(
            key = "invite",
            title = "Invite",
            usages = listOf(
                HelpCommandUsage("invite <player>", "Invite another adventurer to join your party"),
            ),
        ),
        HelpTopicCard(
            key = "uninvite",
            title = "Uninvite",
            usages = listOf(
                HelpCommandUsage("uninvite <player>", "Remove a member from your party (leader only)"),
            ),
        ),
        HelpTopicCard(
            key = "leave",
            title = "Leave",
            usages = listOf(
                HelpCommandUsage("leave", "Leave your current adventuring party"),
            ),
        ),
        HelpTopicCard(
            key = "frontrank",
            title = "Frontrank",
            usages = listOf(
                HelpCommandUsage("frontrank", "Move yourself to the front combat rank of your party"),
            ),
        ),
        HelpTopicCard(
            key = "midrank",
            title = "Midrank",
            usages = listOf(
                HelpCommandUsage("midrank", "Move yourself to the middle combat rank of your party"),
            ),
        ),
        HelpTopicCard(
            key = "backrank",
            title = "Backrank",
            usages = listOf(
                HelpCommandUsage("backrank", "Move yourself to the back combat rank of your party"),
            ),
        ),
        HelpTopicCard(
            key = "ptell",
            title = "Ptell",
            aliases = listOf("psay"),
            usages = listOf(
                HelpCommandUsage("ptell <message>", "Send a private chat message to everyone in your party"),
            ),
        ),
        HelpTopicCard(
            key = "gang",
            title = "Gang",
            usages = listOf(
                HelpCommandUsage("gang", "Inspect your gang roster, ranks, and status"),
                HelpCommandUsage("gang create <name>", "Found a new gang"),
                HelpCommandUsage("gang invite <player>", "Invite an adventurer to your gang"),
                HelpCommandUsage("gang join / leave", "Accept a gang invite or leave your current gang"),
                HelpCommandUsage("gang promote <player>", "Promote a gang member to a higher rank"),
                HelpCommandUsage("gang demote <player>", "Demote a gang member"),
                HelpCommandUsage("gang disband", "Disband your gang (leader only)"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Shortcuts",
                    bullets = listOf("create, disband, promote, demote, gangpath (bg/gb)"),
                ),
            ),
        ),
        HelpTopicCard(
            key = "create",
            title = "Create",
            usages = listOf(
                HelpCommandUsage("create <gang name>", "Shortcut for 'gang create <name>' to found a new gang"),
            ),
        ),
        HelpTopicCard(
            key = "disband",
            title = "Disband",
            usages = listOf(
                HelpCommandUsage("disband", "Shortcut for 'gang disband' to dissolve your gang"),
            ),
        ),
        HelpTopicCard(
            key = "promote",
            title = "Promote",
            usages = listOf(
                HelpCommandUsage("promote <player>", "Shortcut for 'gang promote <player>'"),
            ),
        ),
        HelpTopicCard(
            key = "demote",
            title = "Demote",
            usages = listOf(
                HelpCommandUsage("demote <player>", "Shortcut for 'gang demote <player>'"),
            ),
        ),
        HelpTopicCard(
            key = "ignore",
            title = "Ignore",
            aliases = listOf("forget"),
            usages = listOf(
                HelpCommandUsage("ignore <player>", "Mute chat messages from a specific adventurer"),
            ),
        ),
        HelpTopicCard(
            key = "unignore",
            title = "Unignore",
            usages = listOf(
                HelpCommandUsage("unignore <player>", "Stop ignoring a previously muted adventurer"),
            ),
        ),
        HelpTopicCard(
            key = "ignores",
            title = "Ignores",
            usages = listOf(
                HelpCommandUsage("ignores", "List all adventurers currently on your ignore list"),
            ),
        ),
        HelpTopicCard(
            key = "forgive",
            title = "Forgive",
            usages = listOf(
                HelpCommandUsage("forgive <player>", "Forgive an adventurer for past PvP or hostile actions"),
            ),
        ),
        HelpTopicCard(
            key = "toggle",
            title = "Toggle",
            usages = listOf(
                HelpCommandUsage("toggle <channel>", "Toggle a chat channel on or off"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Channels",
                    bullets = listOf("gossip, auction, broadcast, telepath"),
                ),
            ),
        ),
        HelpTopicCard(
            key = "topten",
            title = "Top Ten",
            aliases = listOf("top", "hall", "halloffame"),
            usages = listOf(
                HelpCommandUsage("topten", "Display the top 10 adventurers in the realm"),
                HelpCommandUsage("topten <count> [class]", "Display top N adventurers, optionally filtered by class"),
            ),
        ),
        HelpTopicCard(
            key = "say",
            title = "Say",
            aliases = listOf(".<message>"),
            usages = listOf(
                HelpCommandUsage("say <message>", "Speak aloud to everyone in the current room"),
                HelpCommandUsage(".<message>", "Quick prefix shortcut for speaking to the room"),
            ),
        ),
        HelpTopicCard(
            key = "yell",
            title = "Yell",
            aliases = listOf("\"<message>"),
            usages = listOf(
                HelpCommandUsage("yell <message>", "Shout a message to your current room and adjacent rooms"),
                HelpCommandUsage("\"<message>", "Quick prefix shortcut for yelling"),
            ),
        ),
        HelpTopicCard(
            key = "gossip",
            title = "Gossip",
            aliases = listOf("gos"),
            usages = listOf(
                HelpCommandUsage("gossip <message>", "Send a chat message to the realm-wide Gossip channel"),
            ),
        ),
        HelpTopicCard(
            key = "auction",
            title = "Auction",
            aliases = listOf("auc"),
            usages = listOf(
                HelpCommandUsage("auction <message>", "Post an item or trade offer to the realm-wide Auction channel"),
            ),
        ),
        HelpTopicCard(
            key = "broadcast",
            title = "Broadcast",
            aliases = listOf("br", "'<msg>", "-<msg>"),
            usages = listOf(
                HelpCommandUsage("broadcast <message>", "Send an announcement across the entire realm"),
                HelpCommandUsage("'<message> / -<message>", "Quick prefix shortcuts for broadcasting"),
            ),
        ),
        HelpTopicCard(
            key = "gangpath",
            title = "Gangpath",
            aliases = listOf("bg", "gb", "broadgang"),
            usages = listOf(
                HelpCommandUsage("gangpath <message>", "Send a private message to all online members of your gang"),
            ),
        ),
        HelpTopicCard(
            key = "telepath",
            title = "Telepath",
            aliases = listOf("tell", "whisper", "/<p> <msg>", "><p> <msg>"),
            usages = listOf(
                HelpCommandUsage("telepath <player> <msg>", "Send a private telepathic message to an online adventurer"),
                HelpCommandUsage("/<player> <msg>", "Quick prefix shortcut for telepath"),
                HelpCommandUsage("><player> <msg>", "Alternate quick prefix shortcut for telepath"),
            ),
        ),
        HelpTopicCard(
            key = "greet",
            title = "Greet",
            usages = listOf(
                HelpCommandUsage("greet [target]", "Greet an NPC for dialogue hints, or wave to another adventurer"),
            ),
        ),
        HelpTopicCard(
            key = "ask",
            title = "Ask",
            usages = listOf(
                HelpCommandUsage("ask <npc> [topic]", "Ask an NPC in the room about a topic, quest, or rumor"),
            ),
        ),
        HelpTopicCard(
            key = "action",
            title = "Action",
            usages = listOf(
                HelpCommandUsage("action", "List all available social emotes"),
                HelpCommandUsage("action <emote> [target]", "Perform a social emote (e.g., wave, bow, smile, cheer)"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Notes",
                    bullets = listOf("You can also type any emote name directly as a command (e.g., 'bow guard')."),
                ),
            ),
        ),

        // =====================================================================
        // Quests, Aliases, Queue & Admin Commands
        // =====================================================================
        HelpTopicCard(
            key = "quests",
            title = "Quests",
            aliases = listOf("quest"),
            usages = listOf(
                HelpCommandUsage("quests", "Show your active quests and objective progress"),
                HelpCommandUsage("quests list", "List available quests in your current area"),
                HelpCommandUsage("quests info <quest>", "View detailed objectives and rewards for a quest"),
            ),
        ),
        HelpTopicCard(
            key = "accept",
            title = "Accept",
            usages = listOf(
                HelpCommandUsage("accept <quest>", "Accept an available quest from an NPC or quest board"),
            ),
        ),
        HelpTopicCard(
            key = "complete",
            title = "Complete",
            usages = listOf(
                HelpCommandUsage("complete <quest>", "Turn in a completed quest to claim its rewards"),
            ),
        ),
        HelpTopicCard(
            key = "abandon",
            title = "Abandon",
            usages = listOf(
                HelpCommandUsage("abandon <quest>", "Abandon an active quest from your quest log"),
            ),
        ),
        HelpTopicCard(
            key = "reputation",
            title = "Reputation",
            aliases = listOf("rep"),
            usages = listOf(
                HelpCommandUsage("reputation", "Display your standing and reputation with realm factions"),
            ),
        ),
        HelpTopicCard(
            key = "alias",
            title = "Alias",
            usages = listOf(
                HelpCommandUsage("alias <name> <command>", "Create a personal command alias or semicolon-separated macro"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Examples",
                    bullets = listOf("alias buff cast armor;cast bless"),
                ),
            ),
        ),
        HelpTopicCard(
            key = "unalias",
            title = "Unalias",
            usages = listOf(
                HelpCommandUsage("unalias <name>", "Remove a previously defined personal command alias"),
            ),
        ),
        HelpTopicCard(
            key = "aliases",
            title = "Aliases",
            usages = listOf(
                HelpCommandUsage("aliases", "List all of your personal command aliases and macros"),
            ),
        ),
        HelpTopicCard(
            key = "queue",
            title = "Queue",
            aliases = listOf("clearqueue", "cq"),
            usages = listOf(
                HelpCommandUsage("queue", "Inspect commands waiting in your pending command queue"),
                HelpCommandUsage("queue clear", "Immediately flush all pending queued commands"),
            ),
        ),
        HelpTopicCard(
            key = "sysop",
            title = "Sysop",
            aliases = listOf("sys"),
            usages = listOf(
                HelpCommandUsage("sysop <subcommand> [args]", "Execute a sysop administration command"),
            ),
            sections = listOf(
                HelpTopicSection(
                    header = "Requirements",
                    bullets = listOf("Requires Sysop privileges on the server."),
                ),
            ),
        ),
    )
}
