package com.mudreimagined.features.commands

/**
 * Describes how a raw command verb matched an entry in [CommandRegistry].
 */
enum class CommandMatchKind {
    /** Matched the canonical command name verbatim. */
    EXACT,

    /** Matched an explicitly registered alias verbatim. */
    ALIAS,

    /** Matched a single canonical command via unambiguous prefix abbreviation. */
    PREFIX,
}

/**
 * Outcome of resolving a raw command verb through [CommandRegistry.resolve].
 */
sealed class CommandResolution {
    /**
     * Verb resolved cleanly to [canonicalCommand].
     *
     * @property canonicalCommand Canonical command name for dispatch.
     * @property matchKind Strategy by which the command was resolved.
     */
    data class Resolved(
        val canonicalCommand: String,
        val matchKind: CommandMatchKind,
    ) : CommandResolution()

    /**
     * Prefix matched multiple canonical commands; caller should prompt the user to disambiguate.
     *
     * @property input Original lowercased verb entered by the player.
     * @property candidates Sorted list of matching canonical command names.
     */
    data class Ambiguous(
        val input: String,
        val candidates: List<String>,
    ) : CommandResolution()

    /**
     * Verb did not match any registered command, alias, or prefix.
     *
     * @property input Original lowercased verb entered by the player.
     */
    data class Unknown(
        val input: String,
    ) : CommandResolution()
}

/**
 * Registration record for a canonical command and its explicit aliases.
 *
 * @property canonicalName Primary lowercase command name (e.g., `"equip"`, `"inventory"`).
 * @property aliases Explicit lowercase shortcuts (e.g., `"eq"`, `"wear"`, `"wield"`).
 * @property description Brief human-readable summary of the command.
 */
data class CommandDefinition(
    val canonicalName: String,
    val aliases: Set<String> = emptySet(),
    val description: String = "",
)

/**
 * Canonical command registry supporting exact matches, explicit aliases, and shortest
 * unambiguous prefix abbreviations (e.g., `equ` -> `equip`, `exi` -> `exits`, `loo` -> `look`).
 *
 * Resolution precedence:
 * 1. Exact canonical command name match
 * 2. Exact explicit alias match
 * 3. Shortest unambiguous prefix match across canonical command names (length >= [MIN_PREFIX_LENGTH])
 */
class CommandRegistry {
    private val definitions = LinkedHashMap<String, CommandDefinition>()
    private val aliasToCanonical = LinkedHashMap<String, String>()

    /**
     * Registers a [CommandDefinition] and all of its explicit aliases.
     *
     * @param definition Command definition to register.
     */
    fun register(definition: CommandDefinition) {
        val canonical = definition.canonicalName.trim().lowercase()
        require(canonical.isNotEmpty()) { "Canonical command name must not be blank." }

        val normalizedAliases = definition.aliases
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it != canonical }
            .toSet()

        definitions[canonical] = definition.copy(
            canonicalName = canonical,
            aliases = normalizedAliases,
        )
        for (alias in normalizedAliases) {
            aliasToCanonical[alias] = canonical
        }
    }

    /**
     * Resolves a raw player command verb to a canonical command, ambiguity list, or unknown result.
     *
     * @param rawVerb First whitespace-delimited token entered by the player.
     * @return [CommandResolution] describing the match result.
     */
    fun resolve(rawVerb: String): CommandResolution {
        val normalized = rawVerb.trim().lowercase()
        if (normalized.isEmpty()) return CommandResolution.Unknown(normalized)

        // 1. Exact canonical command match
        if (definitions.containsKey(normalized)) {
            return CommandResolution.Resolved(normalized, CommandMatchKind.EXACT)
        }

        // 2. Exact explicit alias match
        aliasToCanonical[normalized]?.let { canonical ->
            return CommandResolution.Resolved(canonical, CommandMatchKind.ALIAS)
        }

        // 3. Unambiguous prefix match on canonical command names
        if (normalized.length >= MIN_PREFIX_LENGTH) {
            val prefixMatches = definitions.keys
                .filter { it.startsWith(normalized) }
                .sorted()
            return when (prefixMatches.size) {
                SINGLE_MATCH_COUNT -> CommandResolution.Resolved(prefixMatches.first(), CommandMatchKind.PREFIX)
                NO_MATCH_COUNT -> CommandResolution.Unknown(normalized)
                else -> CommandResolution.Ambiguous(normalized, prefixMatches)
            }
        }

        return CommandResolution.Unknown(normalized)
    }

    /**
     * Returns all registered [CommandDefinition]s in registration order.
     */
    fun allCommands(): List<CommandDefinition> = definitions.values.toList()

    companion object {
        const val MIN_PREFIX_LENGTH = 2
        private const val NO_MATCH_COUNT = 0
        private const val SINGLE_MATCH_COUNT = 1

        /**
         * Builds the default [CommandRegistry] populated with all standard MUD: Reimagined commands and aliases.
         *
         * @return Populated [CommandRegistry].
         */
        fun createDefault(): CommandRegistry = CommandRegistry().apply {
            // Exploration & World
            register(CommandDefinition("look", setOf("l", "ex", "exam", "examine"), "Inspect current room or target"))
            register(CommandDefinition("exits", emptySet(), "List obvious and revealed exits"))
            register(CommandDefinition("search", setOf("sea"), "Search for hidden passages"))
            register(CommandDefinition("picklock", setOf("pick", "unlock"), "Pick a lock on a door or chest"))
            register(CommandDefinition("disarm", emptySet(), "Disarm a trap"))
            register(CommandDefinition("push", setOf("press", "pull", "open"), "Interact with buttons, levers, or doors"))
            register(CommandDefinition("close", emptySet(), "Close an open door or mechanism"))
            register(CommandDefinition("lock", emptySet(), "Lock a door or chest with a key"))
            register(CommandDefinition("go", setOf("enter", "borrow", "row", "climb", "crawl"), "Move in a specified direction or text exit"))
            register(CommandDefinition("follow", emptySet(), "Follow another adventurer"))
            register(CommandDefinition("drag", emptySet(), "Drag an unconscious adventurer to an adjacent room"))
            register(CommandDefinition("home", emptySet(), "Return to Newhaven Village Entrance"))
            register(CommandDefinition("room", emptySet(), "Show current room ID and metadata"))
            register(CommandDefinition("flee", setOf("run"), "Attempt to flee from combat"))
            register(CommandDefinition("track", emptySet(), "Scan adjacent rooms for monster tracks"))
            register(CommandDefinition("map", emptySet(), "Display ASCII map of current room"))
            register(CommandDefinition("brief", emptySet(), "Enable brief room descriptions"))
            register(CommandDefinition("verbose", emptySet(), "Enable full room descriptions"))
            register(CommandDefinition("aid", emptySet(), "Stabilize an unconscious adventurer"))
            register(CommandDefinition("version", emptySet(), "Display server version information"))

            // Combat
            register(CommandDefinition("attack", setOf("a", "att", "k", "kill"), "Engage a target in combat"))
            register(CommandDefinition("backstab", setOf("bs"), "Attempt a stealth backstab"))
            register(CommandDefinition("bash", setOf("aa"), "Bash an enemy"))
            register(CommandDefinition("smash", emptySet(), "Smash an enemy for knockdown"))
            register(CommandDefinition("punch", setOf("p"), "Unarmed punch attack"))
            register(CommandDefinition("kick", emptySet(), "Unarmed kick attack"))
            register(CommandDefinition("jumpkick", emptySet(), "Flying jumpkick attack"))
            register(CommandDefinition("guard", emptySet(), "Toggle defensive guard stance"))
            register(CommandDefinition("rob", emptySet(), "Attempt to pickpocket a target"))
            register(CommandDefinition("break", setOf("stop"), "Disengage from combat"))
            register(CommandDefinition("consider", setOf("con"), "Assess a monster's relative strength"))

            // Magic
            register(CommandDefinition("cast", setOf("c", "invoke"), "Cast a known spell"))
            register(CommandDefinition("spells", setOf("sp", "powers"), "List known spells"))
            register(CommandDefinition("purge", emptySet(), "Dispel active spell effects"))

            // Items, Shops & Banking
            register(CommandDefinition("get", setOf("g", "take"), "Pick up items or coins"))
            register(CommandDefinition("put", emptySet(), "Put an item into a container"))
            register(CommandDefinition("drop", emptySet(), "Drop an item or coins onto the ground"))
            register(CommandDefinition("give", emptySet(), "Give an item or coins to another player"))
            register(CommandDefinition("share", emptySet(), "Split coins evenly with nearby party members"))
            register(CommandDefinition("equip", setOf("eq", "wear", "wield", "arm", "ready"), "Equip an item"))
            register(CommandDefinition("remove", setOf("rem", "unequip"), "Unequip a worn item"))
            register(CommandDefinition("use", setOf("drink", "eat", "read"), "Consume or activate an item"))
            register(CommandDefinition("light", emptySet(), "Light a carried light source"))
            register(CommandDefinition("extinguish", setOf("unlight"), "Extinguish a lit light source"))
            register(CommandDefinition("appraise", setOf("app"), "Estimate an item's value"))
            register(CommandDefinition("inventory", setOf("i", "inv", "inve"), "Display inventory and encumbrance"))
            register(CommandDefinition("keys", emptySet(), "Display keys on keyring"))
            register(CommandDefinition("list", emptySet(), "List merchant stock"))
            register(CommandDefinition("buy", emptySet(), "Purchase an item or service"))
            register(CommandDefinition("sell", emptySet(), "Sell an item to a merchant"))
            register(CommandDefinition("stock", emptySet(), "Stock an item in a gang shop"))
            register(CommandDefinition("unstock", emptySet(), "Remove an item from a gang shop"))
            register(CommandDefinition("markup", emptySet(), "Set gang shop price markup"))
            register(CommandDefinition("deposit", setOf("dep"), "Deposit coins into the bank"))
            register(CommandDefinition("withdraw", setOf("with"), "Withdraw coins from the bank"))
            register(CommandDefinition("balance", setOf("bal", "bankbook"), "Check bank balance"))

            // Character Info, Stealth, Rest & Progression
            register(CommandDefinition("stat", setOf("st", "sta", "stats", "status"), "Show character stats"))
            register(CommandDefinition("health", setOf("he"), "Show character health"))
            register(CommandDefinition("wealth", setOf("we"), "Show character wealth"))
            register(CommandDefinition("abilities", setOf("ab", "skills"), "Show combat abilities"))
            register(CommandDefinition("profile", setOf("pr"), "Show character profile"))
            register(CommandDefinition("experience", setOf("exp"), "Show experience progress"))
            register(CommandDefinition("rest", setOf("r"), "Toggle resting for faster HP recovery"))
            register(CommandDefinition("meditate", setOf("med"), "Toggle meditation for mana recovery"))
            register(CommandDefinition("sneak", emptySet(), "Toggle sneaking"))
            register(CommandDefinition("hide", setOf("stash"), "Hide in the shadows or hide/stash an item or coins on the ground"))
            register(CommandDefinition("train", setOf("tra"), "Train to gain a level"))
            register(CommandDefinition("allocate", setOf("alloc"), "Allocate character points to stats"))
            register(CommandDefinition("reroll", emptySet(), "Reroll character race and class"))
            register(CommandDefinition("races", emptySet(), "List available races"))
            register(CommandDefinition("classes", emptySet(), "List available classes"))
            register(CommandDefinition("set", emptySet(), "View or change player preferences"))
            register(CommandDefinition("suicide", emptySet(), "End current character life"))
            register(CommandDefinition("logout", setOf("x", "exit", "quit"), "Kneel down for 10 seconds to exit the realm"))

            // Social, Quests & Utilities
            register(CommandDefinition("who", setOf("scan"), "List online adventurers (realm or map)"))
            register(CommandDefinition("xprate", emptySet(), "Show personal XP-per-hour statistics"))
            register(CommandDefinition("party", emptySet(), "Manage party invitations, ranks, and members"))
            register(CommandDefinition("join", emptySet(), "Accept a pending party invitation"))
            register(CommandDefinition("invite", emptySet(), "Invite a player to your party"))
            register(CommandDefinition("uninvite", emptySet(), "Remove a player from your party"))
            register(CommandDefinition("leave", emptySet(), "Leave your current party"))
            register(CommandDefinition("frontrank", emptySet(), "Move to the front rank of your party"))
            register(CommandDefinition("midrank", emptySet(), "Move to the middle rank of your party"))
            register(CommandDefinition("backrank", emptySet(), "Move to the back rank of your party"))
            register(CommandDefinition("ptell", setOf("psay"), "Send a message to your party"))
            register(CommandDefinition("gang", emptySet(), "Manage gang membership and rank hierarchy"))
            register(CommandDefinition("create", emptySet(), "Create a new gang"))
            register(CommandDefinition("disband", emptySet(), "Disband your gang"))
            register(CommandDefinition("promote", emptySet(), "Promote a gang member"))
            register(CommandDefinition("demote", emptySet(), "Demote a gang member"))
            register(CommandDefinition("ignore", setOf("forget"), "Ignore chat messages from a player"))
            register(CommandDefinition("unignore", emptySet(), "Stop ignoring a player"))
            register(CommandDefinition("ignores", emptySet(), "List ignored players"))
            register(CommandDefinition("forgive", emptySet(), "Forgive a player for hostile actions"))
            register(CommandDefinition("toggle", emptySet(), "Toggle gossip, telepath, auction, or broadcast channels"))
            register(CommandDefinition("topten", setOf("top", "hall", "halloffame"), "Show top adventurers"))
            register(CommandDefinition("say", emptySet(), "Speak to the current room"))
            register(CommandDefinition("yell", emptySet(), "Shout to nearby rooms"))
            register(CommandDefinition("gossip", setOf("gos"), "Send a gossip message"))
            register(CommandDefinition("auction", setOf("auc"), "Send an auction message"))
            register(CommandDefinition("broadcast", setOf("br"), "Send a realm-wide broadcast"))
            register(CommandDefinition("gangpath", setOf("bg", "gb", "broadgang"), "Send a gang message"))
            register(CommandDefinition("telepath", setOf("tell", "whisper"), "Send a private message"))
            register(CommandDefinition("greet", emptySet(), "Greet an NPC or wave to a player"))
            register(CommandDefinition("ask", emptySet(), "Ask an NPC about a topic"))
            register(CommandDefinition("action", emptySet(), "List or perform social emotes"))
            register(CommandDefinition("quests", setOf("quest"), "Manage active quests"))
            register(CommandDefinition("accept", emptySet(), "Accept an available quest"))
            register(CommandDefinition("complete", emptySet(), "Complete a quest"))
            register(CommandDefinition("abandon", emptySet(), "Abandon an active quest"))
            register(CommandDefinition("reputation", setOf("rep"), "Show faction reputation"))
            register(CommandDefinition("help", setOf("?"), "Display command help"))

            // Command Aliases & Queue
            register(CommandDefinition("alias", emptySet(), "Define a personal command alias or macro"))
            register(CommandDefinition("unalias", emptySet(), "Remove a personal command alias"))
            register(CommandDefinition("aliases", emptySet(), "List personal command aliases"))
            register(CommandDefinition("queue", emptySet(), "Inspect or clear queued commands"))

            // Admin / Sysop Commands
            register(CommandDefinition("sysop", setOf("sys"), "Execute a sysop administration command"))
        }
    }
}
