namespace MudReimagined.Features.Hub;

/// <summary>
/// Immutable documentation entry for a single MUD: Reimagined terminal command.
/// </summary>
public sealed record CommandDocEntry(
    string Command,
    string Syntax,
    string Aliases,
    string Category,
    string Description,
    string? QuickRunCommand = null);

/// <summary>
/// Pure C# catalog of all player-facing MUD: Reimagined game commands, syntax, aliases,
/// and descriptions used by the Global Menu Hub "Commands" tab.
/// </summary>
public static class CommandsCatalog
{
    public const string CategoryAll = "All";
    public const string CategoryMovement = "Movement";
    public const string CategoryCombat = "Combat";
    public const string CategoryMagic = "Magic";
    public const string CategoryItems = "Items";
    public const string CategoryCharacter = "Character";
    public const string CategorySocial = "Social";
    public const string CategoryPartyGang = "Party & Gang";
    public const string CategoryUtilities = "Utilities";

    public static IReadOnlyList<string> Categories { get; } =
    [
        CategoryAll,
        CategoryMovement,
        CategoryCombat,
        CategoryMagic,
        CategoryItems,
        CategoryCharacter,
        CategorySocial,
        CategoryPartyGang,
        CategoryUtilities,
    ];

    public static IReadOnlyList<CommandDocEntry> All { get; } =
    [
        // Movement & Exploration
        new("n / s / e / w / ne / nw / se / sw / u / d", "<direction>", "north, south, east, west, up, down", CategoryMovement,
            "Move one room in the specified cardinal, diagonal, or vertical direction."),
        new("go", "go <dir|exit>", "enter, borrow, row, climb, crawl", CategoryMovement,
            "Move through a compass direction or a named room exit/passage."),
        new("look", "look [dir|mob|player|item|spell]", "l, ex, exam, examine", CategoryMovement,
            "Inspect the current room, peek in a direction, or examine a creature, player, item, or spell.", "look"),
        new("exits", "exits", "exi", CategoryMovement,
            "List all obvious and revealed exits from your current room.", "exits"),
        new("map", "map", "ma", CategoryMovement,
            "Display an ASCII map of the surrounding rooms.", "map"),
        new("room", "room", "roo", CategoryMovement,
            "Display the current room ID, biome, safe-room status, and exits.", "room"),
        new("search", "search", "sea", CategoryMovement,
            "Search the room carefully for hidden passages, secret doors, or concealed targets.", "search"),
        new("push", "push [target]", "press, pull, open", CategoryMovement,
            "Interact with buttons, levers, or doors to reveal or open passages."),
        new("close", "close [door]", "cl", CategoryMovement,
            "Close an open door or mechanism in the current room."),
        new("lock", "lock [door]", "loc", CategoryMovement,
            "Lock a door using a key from your inventory."),
        new("picklock", "picklock [dir|target]", "pick, unlock, pi", CategoryMovement,
            "Attempt to pick a locked door or chest using your Picklocks skill."),
        new("disarm", "disarm [target]", "dis", CategoryMovement,
            "Attempt to disarm a trap in the current room."),
        new("track", "track [target]", "trac", CategoryMovement,
            "Scan adjacent rooms for monster or adventurer tracks.", "track"),
        new("follow", "follow <player|off>", "fol", CategoryMovement,
            "Automatically follow another adventurer as they move between rooms (use 'follow off' to stop)."),
        new("drag", "drag <player> <dir>", "dra", CategoryMovement,
            "Drag an unconscious or resting adventurer into an adjacent room."),
        new("home", "home", "", CategoryMovement,
            "Return to Newhaven, Village Entrance when out of combat.", "home"),
        new("aid", "aid [player]", "ai", CategoryMovement,
            "Stabilize an unconscious adventurer so they stop bleeding out."),
        new("brief", "brief", "bri", CategoryMovement,
            "Switch to brief room descriptions while traveling.", "brief"),
        new("verbose", "verbose", "verb", CategoryMovement,
            "Switch to full room descriptions when entering rooms.", "verbose"),

        // Combat
        new("attack", "attack <target>", "a, att, k, kill", CategoryCombat,
            "Engage a monster or target in melee or ranged combat."),
        new("backstab", "backstab <target>", "bs", CategoryCombat,
            "Strike from stealth for high critical damage (Thief/stealth classes)."),
        new("bash", "bash <target>", "aa, bas", CategoryCombat,
            "Deliver a heavy bashing blow to stagger an enemy."),
        new("smash", "smash <target>", "sm", CategoryCombat,
            "Deliver a crushing smash that can knock an enemy off their feet."),
        new("punch", "punch <target>", "p", CategoryCombat,
            "Fast unarmed martial arts punch attack (Mystic, unarmed)."),
        new("kick", "kick <target>", "ki", CategoryCombat,
            "Sweeping unarmed martial arts kick for +33% damage (Mystic Lv 2+, unarmed)."),
        new("jumpkick", "jumpkick <target>", "ju", CategoryCombat,
            "Soaring flying kick for +66% damage (Mystic Lv 5+, unarmed)."),
        new("guard", "guard", "gu", CategoryCombat,
            "Toggle a defensive guard stance until you move or lower guard.", "guard"),
        new("rob", "rob <target>", "ro", CategoryCombat,
            "Attempt to pickpocket copper from a creature using your Thievery skill."),
        new("consider", "consider <target>", "con", CategoryCombat,
            "Assess a creature's relative level and threat compared to you."),
        new("flee", "flee", "run", CategoryCombat,
            "Attempt to break free from combat and run through a random exit.", "flee"),
        new("break", "break", "stop, bre", CategoryCombat,
            "Disengage and toggle off auto-combat.", "break"),

        // Magic
        new("cast", "cast <spell> [target]", "c, invoke, <shortname>", CategoryMagic,
            "Cast a known spell (you can also type a spell's 4-letter shortname directly)."),
        new("spells", "spells", "sp, powers", CategoryMagic,
            "List all spells you know along with their shortnames and mana/kai cost.", "spells"),
        new("purge", "purge [spell|all]", "", CategoryMagic,
            "Dispel one or all active spell effects currently on yourself."),
        new("meditate", "meditate", "med", CategoryMagic,
            "Enter or leave deep meditation to rapidly recover Mana or Kai.", "meditate"),

        // Items, Shops & Banking
        new("inventory", "inventory", "i, inv, inve", CategoryItems,
            "Show equipped gear, carried items, coins, and encumbrance.", "inv"),
        new("keys", "keys", "ke", CategoryItems,
            "List all keys currently carried on your keyring.", "keys"),
        new("get", "get <item|coins|all>", "g, take", CategoryItems,
            "Pick up an item, coins, or everything from the room floor."),
        new("put", "put <item> in <container>", "", CategoryItems,
            "Place a carried item into a container."),
        new("drop", "drop <item|coins>", "dro", CategoryItems,
            "Drop an item or coins onto the ground."),
        new("give", "give <item|coins> <player>", "gi", CategoryItems,
            "Hand an item or coins to another adventurer in the room."),
        new("share", "share <copper>", "sha", CategoryItems,
            "Split an amount of copper evenly with other adventurers in the room."),
        new("equip", "equip <item>", "eq, wear, wield, arm, ready", CategoryItems,
            "Equip a weapon, shield, armor piece, or accessory from your inventory."),
        new("remove", "remove <item>", "rem, unequip", CategoryItems,
            "Unequip a worn item and return it to your inventory."),
        new("use", "use <item>", "eat, drink, read", CategoryItems,
            "Consume food/potions, read a scroll, or activate a usable item."),
        new("light", "light <item>", "lig", CategoryItems,
            "Light a carried torch, lantern, or other light source."),
        new("extinguish", "extinguish <item>", "unlight, ext", CategoryItems,
            "Extinguish a lit light source to conserve fuel."),
        new("appraise", "appraise <item>", "app", CategoryItems,
            "Estimate the market value of an item."),
        new("list", "list", "lis", CategoryItems,
            "List items and services offered by a merchant in the room.", "list"),
        new("buy", "buy <item|healing|cure poison>", "", CategoryItems,
            "Purchase an item or healing service from a shop or temple."),
        new("sell", "sell <item>", "sel", CategoryItems,
            "Sell an item from your inventory to a merchant."),
        new("stock / unstock / markup", "stock|unstock|markup <args>", "sto, unst, mar", CategoryItems,
            "Manage inventory and pricing inside a gang-owned shop."),
        new("deposit", "deposit <amount>", "dep", CategoryItems,
            "Deposit copper into your bank account while at a bank."),
        new("withdraw", "withdraw <amount>", "with", CategoryItems,
            "Withdraw copper from your bank account while at a bank."),
        new("balance", "balance", "bal, bankbook", CategoryItems,
            "Check your stored bank balance.", "balance"),

        // Character & Progression
        new("stat", "stat [target]", "st, sta, stats, status", CategoryCharacter,
            "Display your full character sheet (or inspect another adventurer/mob in the room).", "stat"),
        new("health", "health", "he", CategoryCharacter,
            "Display your current Hit Points, Mana/Kai, and status effects.", "health"),
        new("wealth", "wealth", "we", CategoryCharacter,
            "Display your carried coins and banked wealth.", "wealth"),
        new("experience", "experience", "exp", CategoryCharacter,
            "Display current XP and experience needed for the next level.", "exp"),
        new("abilities", "abilities", "ab, skills", CategoryCharacter,
            "Display your class abilities, combat skills, and passive bonuses.", "abilities"),
        new("profile", "profile", "pr", CategoryCharacter,
            "Display your character's race, class, title, lives, and alignment.", "profile"),
        new("rest", "rest", "r", CategoryCharacter,
            "Sit down or stand up to accelerate Hit Point recovery out of combat.", "rest"),
        new("sneak", "sneak", "sn", CategoryCharacter,
            "Toggle stealth movement so you enter and leave rooms unseen.", "sneak"),
        new("hide", "hide", "hid, stash", CategoryCharacter,
            "Hide in the shadows of the current room.", "hide"),
        new("train", "train", "tra", CategoryCharacter,
            "Train at a trainer when you have enough XP to advance a level."),
        new("allocate", "allocate <stat> [points]", "alloc", CategoryCharacter,
            "Spend Character Points (CP) to raise a primary stat."),
        new("reroll", "reroll <name> <race> <class>", "rer", CategoryCharacter,
            "Reroll your character with a new name, race, and class in Newhaven."),
        new("races", "races", "", CategoryCharacter,
            "List all playable races and their IDs.", "races"),
        new("classes", "classes", "", CategoryCharacter,
            "List all playable classes and their IDs.", "classes"),
        new("set", "set [key] [value]", "", CategoryCharacter,
            "View or change player preferences (brief, look, talk, receive, warning, keep, etc.).", "set"),
        new("suicide", "suicide", "suic", CategoryCharacter,
            "End your current character life (costs a life and returns you to spawn)."),
        new("logout", "logout", "quit, exit, x", CategoryCharacter,
            "Kneel down for 10 seconds to safely exit the realm."),

        // Social & Chat
        new("say", "say <message>", ".<message>", CategorySocial,
            "Speak aloud to everyone in the current room."),
        new("yell", "yell <message>", "\"<message>", CategorySocial,
            "Shout a message to your room and adjacent rooms."),
        new("telepath", "telepath <player> <msg>", "tell, whisper, /<p> <msg>, ><p> <msg>", CategorySocial,
            "Send a private telepathic message to another online adventurer."),
        new("gossip", "gossip <message>", "gos", CategorySocial,
            "Send a chat message to the realm-wide Gossip channel."),
        new("auction", "auction <message>", "auc", CategorySocial,
            "Post an item or trade offer to the realm-wide Auction channel."),
        new("broadcast", "broadcast <message>", "br, '<msg>, -<msg>", CategorySocial,
            "Send an announcement across the entire realm."),
        new("who", "who [map]", "wh, scan", CategorySocial,
            "List online adventurers in your realm (or 'who map' for your current map).", "who"),
        new("topten", "topten [count] [class]", "top, hall, halloffame", CategorySocial,
            "Display the top adventurers in the realm, optionally filtered by count or class.", "top"),
        new("greet", "greet [target]", "gre", CategorySocial,
            "Greet an NPC for dialogue hints, or wave to another adventurer."),
        new("ask", "ask <npc> [topic]", "as", CategorySocial,
            "Ask an NPC in the room about a topic or rumor."),
        new("action", "action [emote] [target]", "", CategorySocial,
            "List all available social emotes or perform one (e.g., wave, bow, smile, cheer).", "action"),
        new("ignore", "ignore <player>", "ign, forget", CategorySocial,
            "Mute chat messages from a specific player."),
        new("unignore", "unignore <player>", "", CategorySocial,
            "Stop ignoring a previously muted player."),
        new("ignores", "ignores", "", CategorySocial,
            "List all players currently on your ignore list.", "ignores"),
        new("forgive", "forgive <player>", "forg", CategorySocial,
            "Forgive an adventurer for past PvP or hostile actions."),
        new("toggle", "toggle <channel>", "", CategorySocial,
            "Toggle Gossip, Auction, Broadcast, or Telepath chat channels on/off."),

        // Party & Gang
        new("party", "party [status|invite|accept|decline|kick|leave|rank|leader|say]", "par", CategoryPartyGang,
            "Inspect or manage your adventuring party.", "party"),
        new("invite / join / leave / uninvite", "invite <p> | join | leave | uninvite <p>", "inv, jo, le, uni", CategoryPartyGang,
            "Quick top-level shortcuts for inviting, joining, leaving, or kicking from a party."),
        new("frontrank / midrank / backrank", "frontrank | midrank | backrank", "fr, mid, backr", CategoryPartyGang,
            "Move yourself to the front, middle, or back combat formation rank in your party."),
        new("ptell", "ptell <message>", "psay", CategoryPartyGang,
            "Send a private message to everyone in your party."),
        new("gang", "gang [status|create|invite|join|leave|promote|demote|disband]", "", CategoryPartyGang,
            "Inspect or manage your gang membership and ranks.", "gang"),
        new("gangpath", "gangpath <message>", "bg, gb, broadgang", CategoryPartyGang,
            "Send a message to all online members of your gang."),
        new("create / disband / promote / demote", "create <name> | disband | promote <p> | demote <p>", "cr, disb, prom, dem", CategoryPartyGang,
            "Top-level shortcuts for creating/disbanding a gang and managing member ranks."),

        // Quests & Utilities
        new("quests", "quests [list|active|info]", "quest", CategoryUtilities,
            "View active quests, available quests, and quest progress.", "quests"),
        new("accept / complete / abandon", "accept|complete|abandon <quest>", "", CategoryUtilities,
            "Accept a new quest, turn in a completed quest, or abandon an active quest."),
        new("reputation", "reputation", "rep", CategoryUtilities,
            "Display your standing and reputation with realm factions.", "rep"),
        new("xprate", "xprate", "", CategoryUtilities,
            "Show your personal XP-per-hour grind rate and session progress.", "xprate"),
        new("alias / unalias / aliases", "alias <name> <cmd> | unalias <name> | aliases", "", CategoryUtilities,
            "Create, remove, or list personal command aliases and multi-command macros.", "aliases"),
        new("queue / clearqueue", "queue | clearqueue", "cq", CategoryUtilities,
            "Inspect or immediately flush your queued command buffer.", "queue"),
        new("help", "help [topic] | ? exp | ? expr <rate>", "?", CategoryUtilities,
            "Display in-game command help, XP summary ('? exp'), or time-to-level ('? expr <rate>').", "help"),
        new("version", "version", "ve", CategoryUtilities,
            "Display the server version banner and active realm.", "version"),
    ];

    /// <summary>
    /// Filters the catalog by optional category (or "All") and optional case-insensitive substring query
    /// matching command name, syntax, aliases, category, or description.
    /// </summary>
    public static IReadOnlyList<CommandDocEntry> Filter(string? category, string? query)
    {
        bool filterCategory = !string.IsNullOrWhiteSpace(category)
            && !category.Equals(CategoryAll, StringComparison.OrdinalIgnoreCase);
        string trimmedQuery = (query ?? string.Empty).Trim();
        bool filterQuery = trimmedQuery.Length > 0;

        var results = new List<CommandDocEntry>(All.Count);
        foreach (var entry in All)
        {
            if (filterCategory && !entry.Category.Equals(category, StringComparison.OrdinalIgnoreCase))
                continue;

            if (filterQuery)
            {
                bool matches = entry.Command.Contains(trimmedQuery, StringComparison.OrdinalIgnoreCase)
                    || entry.Syntax.Contains(trimmedQuery, StringComparison.OrdinalIgnoreCase)
                    || entry.Aliases.Contains(trimmedQuery, StringComparison.OrdinalIgnoreCase)
                    || entry.Category.Contains(trimmedQuery, StringComparison.OrdinalIgnoreCase)
                    || entry.Description.Contains(trimmedQuery, StringComparison.OrdinalIgnoreCase);
                if (!matches) continue;
            }

            results.Add(entry);
        }

        return results;
    }
}
