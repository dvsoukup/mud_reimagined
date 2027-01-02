using MudReimagined.Protocol;

namespace MudReimagined.Features.Automation;

/// <summary>
/// Prioritized action categories produced by <see cref="AutomationEngine"/>.
/// </summary>
public enum AutomationActionKind
{
    None = 0,
    Flee = 1,
    RetreatSafeRoom = 2,
    EmergencyHeal = 3,
    DrinkHealthPotion = 4,
    CurePoison = 5,
    DrinkManaPotion = 6,
    CastBuff = 7,
    CastCombatSpell = 8,
    Attack = 9,
    LootCoins = 10,
    LootItem = 11,
    PickLock = 12,
    SearchRoom = 13,
    SellJunk = 14,
    Rest = 15,
    Meditate = 16,
    TownRun = 17,
    AdvanceLoop = 18,
    PartyRank = 19,
    PartyCriticalHeal = 20,
    PartyHeal = 21,
    PartyCurePoison = 22,
    PartyBuff = 23,
}

/// <summary>
/// A lightweight representation of an entity present in the player's current room.
/// </summary>
public readonly record struct AutomationRoomTarget(
    string Name,
    bool IsHostile,
    int Level = 1,
    int CurrentHp = 1,
    string InstanceId = "");

/// <summary>
/// Lightweight snapshot of a single party member used by party automation rules.
/// </summary>
public readonly record struct AutomationPartyMember(
    string Name,
    string Rank,
    bool IsLeader,
    string RoomId,
    int CurrentHp,
    int MaxHp,
    bool InCombat,
    string CombatTargetName,
    string CombatTargetInstanceId,
    bool IsPoisoned,
    bool IsUnconscious,
    IReadOnlyList<string> ActiveBuffs)
{
    /// <summary>Member HP as a percentage [0..100].</summary>
    public double HpPercent => MaxHp > 0 ? Math.Clamp((CurrentHp * 100.0) / MaxHp, 0.0, 100.0) : 0.0;
}

/// <summary>
/// Immutable snapshot of character and room state evaluated on each automation tick.
/// </summary>
public sealed class AutomationSnapshot
{
    public int CurrentHp { get; init; } = 100;
    public int MaxHp { get; init; } = 100;
    public int CurrentMana { get; init; } = 100;
    public int MaxMana { get; init; } = 100;
    public int Encumbrance { get; init; }
    public int MaxEncumbrance { get; init; } = 100;

    public bool InCombat { get; init; }
    public bool IsResting { get; init; }
    public bool IsMeditating { get; init; }
    public bool IsUnconscious { get; init; }
    public bool IsPoisoned { get; init; }
    public bool IsInDanger { get; init; }
    public bool IsInShopRoom { get; init; }

    public bool HasHealthPotion { get; init; }
    public bool HasManaPotion { get; init; }
    public bool HasHiddenExitOrSecret { get; init; }
    public bool HasLockedDoor { get; init; }
    public string LockedDoorDirection { get; init; } = string.Empty;

    public long GroundCopper { get; init; }
    public IReadOnlyList<string> ActiveBuffs { get; init; } = Array.Empty<string>();
    public IReadOnlyList<AutomationRoomTarget> RoomTargets { get; init; } = Array.Empty<AutomationRoomTarget>();
    public IReadOnlyList<string> GroundItems { get; init; } = Array.Empty<string>();
    public IReadOnlyList<string> InventoryItems { get; init; } = Array.Empty<string>();
    public IReadOnlyList<string> AvailableExits { get; init; } = Array.Empty<string>();

    public string LocalPlayerName { get; init; } = string.Empty;
    public string CurrentRoomId { get; init; } = string.Empty;
    public IReadOnlyList<AutomationPartyMember> PartyMembers { get; init; } = Array.Empty<AutomationPartyMember>();
    public IReadOnlyList<PartyBuffSpellInfo> KnownPartyBuffSpells { get; init; } = Array.Empty<PartyBuffSpellInfo>();

    /// <summary>True when the character is currently in a multi-member party.</summary>
    public bool IsInParty => PartyMembers.Count > 1;

    /// <summary>Current HP as a percentage [0..100].</summary>
    public double HpPercent => MaxHp > 0 ? Math.Clamp((CurrentHp * 100.0) / MaxHp, 0.0, 100.0) : 0.0;

    /// <summary>Current Mana as a percentage [0..100].</summary>
    public double ManaPercent => MaxMana > 0 ? Math.Clamp((CurrentMana * 100.0) / MaxMana, 0.0, 100.0) : 0.0;

    /// <summary>Current encumbrance as a percentage [0..200].</summary>
    public double EncumbrancePercent => MaxEncumbrance > 0
        ? Math.Clamp((Encumbrance * 100.0) / MaxEncumbrance, 0.0, 200.0)
        : 0.0;

    /// <summary>
    /// Builds an <see cref="AutomationSnapshot"/> from live Protobuf character and room payloads.
    /// </summary>
    public static AutomationSnapshot FromProto(
        CharacterStateEvent character,
        RoomNodeProto? currentRoom = null,
        AutomationProfile? profile = null,
        PartyStateEvent? partyState = null)
    {
        var activeBuffs = character.ActiveBuffs
            .Where(b => b.Beneficial)
            .Select(b => b.Name)
            .ToList();

        var inventoryNames = character.Inventory
            .Select(i => i.Name)
            .ToList();

        string healthPotionName = profile?.Recovery.HealthPotionName ?? AutoRecoverySettings.DefaultHealthPotionName;
        string manaPotionName = profile?.Recovery.ManaPotionName ?? AutoRecoverySettings.DefaultManaPotionName;

        bool hasHealthPotion = inventoryNames.Any(n => ContainsIgnoreCase(n, healthPotionName));
        bool hasManaPotion = inventoryNames.Any(n => ContainsIgnoreCase(n, manaPotionName));

        var targets = currentRoom is null
            ? new List<AutomationRoomTarget>()
            : currentRoom.Entities
                .Where(e => e.CurrentHp > 0)
                .Select(e => new AutomationRoomTarget(e.Name, e.Hostile, e.Level, e.CurrentHp, e.InstanceId ?? string.Empty))
                .ToList();

        var groundItems = currentRoom is null
            ? new List<string>()
            : currentRoom.GroundItems.Select(g => g.Name).ToList();

        var exits = currentRoom is null
            ? new List<string>()
            : currentRoom.Exits.Select(e => e.Direction).ToList();

        var partyMembers = partyState is null
            ? new List<AutomationPartyMember>()
            : partyState.Members
                .Select(m => new AutomationPartyMember(
                    Name: m.Name,
                    Rank: m.Rank,
                    IsLeader: m.IsLeader,
                    RoomId: m.RoomId,
                    CurrentHp: m.CurrentHp,
                    MaxHp: m.MaxHp,
                    InCombat: m.InCombat,
                    CombatTargetName: m.CombatTargetName,
                    CombatTargetInstanceId: m.CombatTargetInstanceId,
                    IsPoisoned: m.IsPoisoned,
                    IsUnconscious: m.IsUnconscious,
                    ActiveBuffs: m.ActiveBuffNames.ToList()))
                .ToList();

        var knownPartyBuffs = character.KnownSpells
            .Where(PartySpellClassifier.IsPartyBuffSpell)
            .Select(PartyBuffSpellInfo.FromProto)
            .ToList();

        var lockedDoor = currentRoom?.Exits.FirstOrDefault(e => e.IsDoor && !e.IsRevealed);
        bool hasHidden = currentRoom?.Exits.Any(e => e.IsHidden && !e.IsRevealed) ?? false;

        double hpPct = character.MaxHp > 0 ? (character.CurrentHp * 100.0) / character.MaxHp : 0.0;
        int fleeThreshold = profile?.Combat.FleeHpPercent ?? AutoCombatSettings.DefaultFleeHpPercent;

        return new AutomationSnapshot
        {
            CurrentHp = character.CurrentHp,
            MaxHp = character.MaxHp,
            CurrentMana = character.CurrentMana,
            MaxMana = character.MaxMana,
            Encumbrance = character.Encumbrance,
            MaxEncumbrance = character.MaxEncumbrance,
            InCombat = character.InCombat,
            IsResting = character.IsResting,
            IsMeditating = character.IsMeditating,
            IsUnconscious = character.IsUnconscious,
            IsPoisoned = character.PoisonLevel > 0,
            IsInDanger = hpPct <= fleeThreshold,
            IsInShopRoom = (currentRoom?.ShopId ?? 0) > 0,
            HasHealthPotion = hasHealthPotion,
            HasManaPotion = hasManaPotion,
            HasHiddenExitOrSecret = hasHidden,
            HasLockedDoor = lockedDoor is not null,
            LockedDoorDirection = lockedDoor?.Direction ?? string.Empty,
            GroundCopper = currentRoom?.GroundCopper ?? 0L,
            ActiveBuffs = activeBuffs,
            RoomTargets = targets,
            GroundItems = groundItems,
            InventoryItems = inventoryNames,
            AvailableExits = exits,
            LocalPlayerName = character.Name ?? string.Empty,
            CurrentRoomId = currentRoom?.RoomId ?? string.Empty,
            PartyMembers = partyMembers,
            KnownPartyBuffSpells = knownPartyBuffs,
        };
    }

    private static bool ContainsIgnoreCase(string source, string token) =>
        !string.IsNullOrWhiteSpace(token) &&
        source.Contains(token.Trim(), StringComparison.OrdinalIgnoreCase);
}

/// <summary>
/// Result of evaluating a single automation tick, including the MUD command to execute and reason.
/// </summary>
public readonly record struct AutomationDecision(
    AutomationActionKind ActionKind,
    string Command,
    string Reason)
{
    /// <summary>Returns true when the decision requires issuing a MUD command.</summary>
    public bool HasAction => ActionKind != AutomationActionKind.None && !string.IsNullOrWhiteSpace(Command);

    /// <summary>Creates a no-op decision with an explanatory reason.</summary>
    public static AutomationDecision None(string reason) => new(AutomationActionKind.None, string.Empty, reason);
}

/// <summary>
/// Pure C# MegaMUD-style priority decision engine (F-037).
/// Evaluates a tick in strict survival-first priority order:
/// Flee/Retreat &gt; Emergency Heal/Potion &gt; Cure Poison &gt; Mana Potion &gt; Buff Upkeep &gt;
/// Combat Spell/Attack &gt; Loot/Utility/Sell Junk &gt; Rest/Meditate &gt; Town-Run / Advance Loop.
/// </summary>
public sealed class AutomationEngine
{
    /// <summary>Default MUD command issued when encumbrance triggers a town run.</summary>
    public const string DefaultTownRunCommand = "recall";

    /// <summary>
    /// Evaluates the current character &amp; room snapshot against the active profile and returns
    /// the highest-priority <see cref="AutomationDecision"/>.
    /// </summary>
    public AutomationDecision EvaluateTick(AutomationSnapshot state, AutomationProfile profile)
    {
        if (!profile.MasterEnabled)
        {
            return AutomationDecision.None("Automation master toggle is off.");
        }

        if (state.IsUnconscious)
        {
            return AutomationDecision.None("Character is unconscious.");
        }

        // 1. Flee / Retreat to Safe Room (highest survival priority)
        if (TryEvaluateFleeOrRetreat(state, profile, out var fleeDecision))
        {
            return fleeDecision;
        }

        // 2a. Critical Party Heal (emergency teammate rescue)
        if (TryEvaluatePartyHeal(state, profile, criticalOnly: true, out var critPartyHealDecision))
        {
            return critPartyHealDecision;
        }

        // 2b. Emergency Heal Spell or Healing Potion (self)
        if (TryEvaluateEmergencyHeal(state, profile, out var healDecision))
        {
            return healDecision;
        }

        // 2c. Standard Party Heal
        if (TryEvaluatePartyHeal(state, profile, criticalOnly: false, out var partyHealDecision))
        {
            return partyHealDecision;
        }

        // 3a. Cure Poison (self)
        if (TryEvaluateCurePoison(state, profile, out var cureDecision))
        {
            return cureDecision;
        }

        // 3b. Cure Poison (party teammates)
        if (TryEvaluatePartyCurePoison(state, profile, out var partyCureDecision))
        {
            return partyCureDecision;
        }

        // 4. Mana Potion when critically low on mana
        if (TryEvaluateManaPotion(state, profile, out var manaPotionDecision))
        {
            return manaPotionDecision;
        }

        // 5a. Buff Upkeep (self)
        if (TryEvaluateBuffUpkeep(state, profile, out var buffDecision))
        {
            return buffDecision;
        }

        // 5b. Party Buff Upkeep
        if (TryEvaluatePartyBuffUpkeep(state, profile, out var partyBuffDecision))
        {
            return partyBuffDecision;
        }

        // 6. Combat Spell or Melee Attack
        if (TryEvaluateCombat(state, profile, out var combatDecision))
        {
            return combatDecision;
        }

        // 7. Auto-Loot, Coin Pickup, Lockpicking, Searching & Shop Junk Selling (out of combat)
        if (!state.InCombat && TryEvaluateLootAndUtility(state, profile, out var lootDecision))
        {
            return lootDecision;
        }

        // 8. Auto-Rest & Auto-Meditate (out of combat)
        if (!state.InCombat && TryEvaluateRecovery(state, profile, out var recoveryDecision))
        {
            return recoveryDecision;
        }

        // 9. Integrated Auto-Looping & Encumbrance Town-Run
        if (!state.InCombat && TryEvaluateLoop(state, profile, out var loopDecision))
        {
            return loopDecision;
        }

        return AutomationDecision.None("No automation action required this tick.");
    }

    /// <summary>
    /// Determines whether a ground item should be picked up according to Keep, Ignore, and Junk filters.
    /// </summary>
    public static bool ShouldLootItem(string itemName, AutoLootSettings loot)
    {
        if (string.IsNullOrWhiteSpace(itemName)) return false;

        if (MatchesAny(itemName, loot.IgnoreList))
        {
            return false;
        }

        if (MatchesAny(itemName, loot.KeepList))
        {
            return true;
        }

        if (MatchesAny(itemName, loot.JunkList))
        {
            return false;
        }

        // When a KeepList is explicitly defined, only keep-listed items are looted.
        return loot.KeepList.Count == 0;
    }

    /// <summary>
    /// Generates the list of <c>sell &lt;item&gt;</c> commands for all inventory items matching the Junk List
    /// (excluding anything explicitly protected by the Keep List).
    /// </summary>
    public static IReadOnlyList<string> BuildSellAllJunkCommands(
        IEnumerable<string> inventoryItems,
        AutoLootSettings loot)
    {
        var commands = new List<string>();
        if (loot.JunkList.Count == 0) return commands;

        foreach (string item in inventoryItems)
        {
            if (string.IsNullOrWhiteSpace(item)) continue;
            if (MatchesAny(item, loot.KeepList)) continue;
            if (MatchesAny(item, loot.JunkList))
            {
                commands.Add($"sell {item.Trim()}");
            }
        }

        return commands;
    }

    private static bool TryEvaluateFleeOrRetreat(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        bool hostilePresent = state.RoomTargets.Any(t => t.IsHostile && t.CurrentHp > 0);
        bool belowFleeHp = state.HpPercent <= profile.Combat.FleeHpPercent;

        if (profile.Combat.Enabled && belowFleeHp && (state.InCombat || hostilePresent))
        {
            if (profile.Recovery.Enabled
                && profile.Recovery.RetreatToSafeRoomOnDanger
                && !string.IsNullOrWhiteSpace(profile.Recovery.SafeRoomDirection))
            {
                string safeDir = profile.Recovery.SafeRoomDirection.Trim();
                decision = new AutomationDecision(
                    AutomationActionKind.RetreatSafeRoom,
                    safeDir,
                    $"HP ({state.HpPercent:0.#}%) at or below flee threshold ({profile.Combat.FleeHpPercent}%): retreating to safe room via '{safeDir}'.");
                return true;
            }

            string dir = profile.Combat.FleeDirection?.Trim() ?? AutoCombatSettings.RandomFleeDirection;
            string cmd = string.IsNullOrEmpty(dir)
                || string.Equals(dir, AutoCombatSettings.RandomFleeDirection, StringComparison.OrdinalIgnoreCase)
                ? "flee"
                : $"flee {dir}";

            decision = new AutomationDecision(
                AutomationActionKind.Flee,
                cmd,
                $"HP ({state.HpPercent:0.#}%) at or below flee threshold ({profile.Combat.FleeHpPercent}%): fleeing.");
            return true;
        }

        decision = default;
        return false;
    }

    private static bool TryEvaluateEmergencyHeal(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        if (profile.Spells.Enabled
            && profile.Spells.AutoHealEnabled
            && !string.IsNullOrWhiteSpace(profile.Spells.HealSpellName)
            && state.HpPercent <= profile.Spells.HealHpPercent
            && state.CurrentMana > 0)
        {
            string spell = profile.Spells.HealSpellName.Trim();
            decision = new AutomationDecision(
                AutomationActionKind.EmergencyHeal,
                $"cast {spell}",
                $"HP ({state.HpPercent:0.#}%) at or below heal threshold ({profile.Spells.HealHpPercent}%): casting '{spell}'.");
            return true;
        }

        if (profile.Recovery.Enabled
            && profile.Recovery.AutoDrinkHealthPotionEnabled
            && !string.IsNullOrWhiteSpace(profile.Recovery.HealthPotionName)
            && state.HpPercent <= profile.Recovery.DrinkHealthPotionHpPercent
            && state.HasHealthPotion)
        {
            string potion = profile.Recovery.HealthPotionName.Trim();
            decision = new AutomationDecision(
                AutomationActionKind.DrinkHealthPotion,
                $"drink {potion}",
                $"HP ({state.HpPercent:0.#}%) at or below potion threshold ({profile.Recovery.DrinkHealthPotionHpPercent}%): drinking '{potion}'.");
            return true;
        }

        decision = default;
        return false;
    }

    private static bool TryEvaluateCurePoison(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        if (profile.Spells.Enabled
            && profile.Spells.AutoCurePoisonEnabled
            && state.IsPoisoned
            && !string.IsNullOrWhiteSpace(profile.Spells.CurePoisonSpellName)
            && state.CurrentMana > 0)
        {
            string spell = profile.Spells.CurePoisonSpellName.Trim();
            decision = new AutomationDecision(
                AutomationActionKind.CurePoison,
                $"cast {spell}",
                $"Character is poisoned: casting '{spell}'.");
            return true;
        }

        decision = default;
        return false;
    }

    private static bool TryEvaluateManaPotion(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        if (profile.Recovery.Enabled
            && profile.Recovery.AutoDrinkManaPotionEnabled
            && !string.IsNullOrWhiteSpace(profile.Recovery.ManaPotionName)
            && state.MaxMana > 0
            && state.ManaPercent <= profile.Recovery.DrinkManaPotionManaPercent
            && state.HasManaPotion)
        {
            string potion = profile.Recovery.ManaPotionName.Trim();
            decision = new AutomationDecision(
                AutomationActionKind.DrinkManaPotion,
                $"drink {potion}",
                $"Mana ({state.ManaPercent:0.#}%) at or below potion threshold ({profile.Recovery.DrinkManaPotionManaPercent}%): drinking '{potion}'.");
            return true;
        }

        decision = default;
        return false;
    }

    private static bool TryEvaluateBuffUpkeep(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        if (profile.Spells.Enabled && profile.Spells.RequiredBuffs.Count > 0 && state.CurrentMana > 0)
        {
            foreach (string requiredBuff in profile.Spells.RequiredBuffs)
            {
                if (string.IsNullOrWhiteSpace(requiredBuff)) continue;
                string trimmed = requiredBuff.Trim();
                bool isActive = state.ActiveBuffs.Any(active =>
                    active.Contains(trimmed, StringComparison.OrdinalIgnoreCase));

                if (!isActive)
                {
                    decision = new AutomationDecision(
                        AutomationActionKind.CastBuff,
                        $"cast {trimmed}",
                        $"Required buff '{trimmed}' is not active: refreshing buff.");
                    return true;
                }
            }
        }

        decision = default;
        return false;
    }

    private static bool TryEvaluateCombat(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        if (state.IsInParty && ShouldHoldFireForParty(state, profile.Party, out string holdReason))
        {
            decision = AutomationDecision.None(holdReason);
            return true;
        }

        var target = SelectBestTarget(state, profile);
        if (target is null)
        {
            decision = default;
            return false;
        }

        if (profile.Spells.Enabled
            && profile.Spells.AutoCombatSpellEnabled
            && !string.IsNullOrWhiteSpace(profile.Spells.CombatSpellName)
            && state.MaxMana > 0
            && state.ManaPercent >= profile.Spells.CombatSpellMinManaPercent)
        {
            string spell = profile.Spells.CombatSpellName.Trim();
            decision = new AutomationDecision(
                AutomationActionKind.CastCombatSpell,
                $"cast {spell} {target.Value.Name}",
                $"Casting combat spell '{spell}' at '{target.Value.Name}' (Mana {state.ManaPercent:0.#}%).");
            return true;
        }

        if (profile.Combat.Enabled)
        {
            // Server-authoritative melee auto-combat already swings each 4s round once engaged;
            // do not re-send attack commands every tick while already in combat.
            if (state.InCombat)
            {
                decision = AutomationDecision.None($"Continuing combat against '{target.Value.Name}'.");
                return true;
            }

            string cmdVerb = string.IsNullOrWhiteSpace(profile.Combat.AttackCommand)
                ? AutoCombatSettings.DefaultAttackCommand
                : profile.Combat.AttackCommand.Trim();

            decision = new AutomationDecision(
                AutomationActionKind.Attack,
                $"{cmdVerb} {target.Value.Name}",
                $"Engaging target '{target.Value.Name}' using '{cmdVerb}'.");
            return true;
        }

        decision = default;
        return false;
    }

    private static bool TryEvaluateLootAndUtility(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        if (!profile.Loot.Enabled)
        {
            decision = default;
            return false;
        }

        if (profile.Loot.AutoGetCoins && state.GroundCopper > 0)
        {
            decision = new AutomationDecision(
                AutomationActionKind.LootCoins,
                "get coins",
                $"Picking up {state.GroundCopper} copper from the room floor.");
            return true;
        }

        foreach (string item in state.GroundItems)
        {
            if (ShouldLootItem(item, profile.Loot))
            {
                decision = new AutomationDecision(
                    AutomationActionKind.LootItem,
                    $"get {item.Trim()}",
                    $"Auto-looting '{item.Trim()}' per item filter rules.");
                return true;
            }
        }

        if (profile.Loot.AutoPickLocksEnabled && state.HasLockedDoor)
        {
            string targetDoor = string.IsNullOrWhiteSpace(state.LockedDoorDirection)
                ? "door"
                : state.LockedDoorDirection.Trim();
            decision = new AutomationDecision(
                AutomationActionKind.PickLock,
                $"pick {targetDoor}",
                $"Attempting to pick locked door '{targetDoor}'.");
            return true;
        }

        if (profile.Loot.AutoSearchEnabled && state.HasHiddenExitOrSecret)
        {
            decision = new AutomationDecision(
                AutomationActionKind.SearchRoom,
                "search",
                "Auto-searching room for hidden exits or secrets.");
            return true;
        }

        if (state.IsInShopRoom && profile.Loot.JunkList.Count > 0)
        {
            var junkCommands = BuildSellAllJunkCommands(state.InventoryItems, profile.Loot);
            if (junkCommands.Count > 0)
            {
                decision = new AutomationDecision(
                    AutomationActionKind.SellJunk,
                    junkCommands[0],
                    $"In shop room: selling junk item ('{junkCommands[0]}').");
                return true;
            }
        }

        decision = default;
        return false;
    }

    private static bool TryEvaluateRecovery(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        if (!profile.Recovery.Enabled)
        {
            decision = default;
            return false;
        }

        if (profile.Recovery.AutoRestEnabled
            && state.HpPercent < profile.Recovery.RestBelowHpPercent
            && !state.IsResting)
        {
            decision = new AutomationDecision(
                AutomationActionKind.Rest,
                "rest",
                $"HP ({state.HpPercent:0.#}%) below rest threshold ({profile.Recovery.RestBelowHpPercent}%): resting.");
            return true;
        }

        if (profile.Recovery.AutoMeditateEnabled
            && state.MaxMana > 0
            && state.ManaPercent < profile.Recovery.MeditateBelowManaPercent
            && !state.IsMeditating)
        {
            decision = new AutomationDecision(
                AutomationActionKind.Meditate,
                "meditate",
                $"Mana ({state.ManaPercent:0.#}%) below meditate threshold ({profile.Recovery.MeditateBelowManaPercent}%): meditating.");
            return true;
        }

        decision = default;
        return false;
    }

    private static bool TryEvaluateLoop(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        if (!profile.Loop.Enabled || profile.Loop.IsLoopPaused)
        {
            decision = default;
            return false;
        }

        if (profile.Loop.PauseOnDanger && state.IsInDanger)
        {
            decision = AutomationDecision.None("Auto-loop paused because character is in danger.");
            return true;
        }

        if (profile.Loop.TownRunOnEncumbrance
            && state.EncumbrancePercent >= profile.Loop.TownRunEncumbrancePercent)
        {
            decision = new AutomationDecision(
                AutomationActionKind.TownRun,
                DefaultTownRunCommand,
                $"Encumbrance ({state.EncumbrancePercent:0.#}%) reached town-run threshold ({profile.Loop.TownRunEncumbrancePercent}%).");
            return true;
        }

        if (profile.Loop.RestBetweenRooms)
        {
            if (state.HpPercent < profile.Loop.RestUntilHpPercent)
            {
                decision = !state.IsResting
                    ? new AutomationDecision(
                        AutomationActionKind.Rest,
                        "rest",
                        $"Resting between loop rooms until HP reaches {profile.Loop.RestUntilHpPercent}%.")
                    : AutomationDecision.None(
                        $"Waiting for HP ({state.HpPercent:0.#}%) to reach {profile.Loop.RestUntilHpPercent}% before advancing loop.");
                return true;
            }

            if (state.MaxMana > 0 && state.ManaPercent < profile.Loop.RestUntilManaPercent)
            {
                decision = !state.IsMeditating
                    ? new AutomationDecision(
                        AutomationActionKind.Meditate,
                        "meditate",
                        $"Meditating between loop rooms until Mana reaches {profile.Loop.RestUntilManaPercent}%.")
                    : AutomationDecision.None(
                        $"Waiting for Mana ({state.ManaPercent:0.#}%) to reach {profile.Loop.RestUntilManaPercent}% before advancing loop.");
                return true;
            }
        }

        if (profile.Loop.LoopDirections.Count > 0)
        {
            int idx = Math.Abs(profile.Loop.CurrentLoopIndex) % profile.Loop.LoopDirections.Count;
            string nextDir = profile.Loop.LoopDirections[idx].Trim();
            if (!string.IsNullOrEmpty(nextDir))
            {
                decision = new AutomationDecision(
                    AutomationActionKind.AdvanceLoop,
                    nextDir,
                    $"Advancing auto-loop step {idx + 1}/{profile.Loop.LoopDirections.Count}: '{nextDir}'.");
                return true;
            }
        }

        decision = default;
        return false;
    }

    private static bool TryEvaluatePartyHeal(
        AutomationSnapshot state,
        AutomationProfile profile,
        bool criticalOnly,
        out AutomationDecision decision)
    {
        decision = default;
        var party = profile.Party;
        if (!state.IsInParty || state.CurrentMana <= 0) return false;

        bool enabled = criticalOnly ? party.CriticalPartyHealEnabled : party.AutoHealPartyEnabled;
        string spell = (criticalOnly ? party.CriticalPartyHealSpellName : party.PartyHealSpellName)?.Trim() ?? string.Empty;
        int threshold = criticalOnly ? party.CriticalPartyHealThresholdPercent : party.PartyHealThresholdPercent;

        if (!enabled || string.IsNullOrWhiteSpace(spell)) return false;

        var candidates = GetSameRoomPartyMembers(state, includeSelf: true)
            .Where(m => !m.IsUnconscious && m.MaxHp > 0 && m.HpPercent <= threshold)
            .OrderBy(m => m.HpPercent)
            .ThenByDescending(m => party.PrioritizeLeaderHealing && m.IsLeader)
            .ThenByDescending(m => party.PrioritizeLeaderHealing && string.Equals(m.Rank, "FRONT", StringComparison.OrdinalIgnoreCase))
            .ToList();

        if (candidates.Count == 0) return false;

        var target = candidates[0];
        bool isSelf = IsLocalPlayer(target.Name, state.LocalPlayerName);
        string cmd = isSelf ? $"cast {spell}" : $"cast {spell} {target.Name}";
        string label = criticalOnly ? "Critical party heal" : "Party heal";
        decision = new AutomationDecision(
            criticalOnly ? AutomationActionKind.PartyCriticalHeal : AutomationActionKind.PartyHeal,
            cmd,
            $"{label}: {target.Name} at {target.HpPercent:0.#}% HP (≤ {threshold}%) — casting '{spell}'.");
        return true;
    }

    private static bool TryEvaluatePartyCurePoison(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        decision = default;
        var party = profile.Party;
        if (!state.IsInParty
            || !party.AutoCurePartyPoisonEnabled
            || string.IsNullOrWhiteSpace(party.PartyCurePoisonSpellName)
            || state.CurrentMana <= 0)
        {
            return false;
        }

        var poisoned = GetSameRoomPartyMembers(state, includeSelf: false)
            .Where(m => m.IsPoisoned && !m.IsUnconscious)
            .OrderByDescending(m => party.PrioritizeLeaderHealing && m.IsLeader)
            .ThenBy(m => m.HpPercent)
            .ToList();

        if (poisoned.Count == 0) return false;

        string spell = party.PartyCurePoisonSpellName.Trim();
        var target = poisoned[0];
        decision = new AutomationDecision(
            AutomationActionKind.PartyCurePoison,
            $"cast {spell} {target.Name}",
            $"Party member '{target.Name}' is poisoned: casting '{spell}'.");
        return true;
    }

    private static bool TryEvaluatePartyBuffUpkeep(
        AutomationSnapshot state,
        AutomationProfile profile,
        out AutomationDecision decision)
    {
        decision = default;
        var party = profile.Party;
        if (!state.IsInParty || party.PartyBuffSpells.Count == 0 || state.CurrentMana <= 0)
        {
            return false;
        }

        if (state.MaxMana > 0 && state.ManaPercent < party.BuffMinManaPercent)
        {
            return false;
        }

        if (party.SkipBuffsInCombat && state.InCombat)
        {
            return false;
        }

        var members = GetSameRoomPartyMembers(state, includeSelf: party.IncludeSelfInPartyBuffs)
            .Where(m => !m.IsUnconscious)
            .OrderByDescending(m => m.IsLeader)
            .ToList();

        if (members.Count == 0) return false;

        foreach (string rawBuff in party.PartyBuffSpells)
        {
            if (string.IsNullOrWhiteSpace(rawBuff)) continue;
            string buffToken = rawBuff.Trim();

            var knownMeta = state.KnownPartyBuffSpells.FirstOrDefault(s =>
                string.Equals(s.ShortName, buffToken, StringComparison.OrdinalIgnoreCase)
                || string.Equals(s.Name, buffToken, StringComparison.OrdinalIgnoreCase));

            string castToken = !string.IsNullOrWhiteSpace(knownMeta.ShortName) ? knownMeta.ShortName : buffToken;
            string matchName = !string.IsNullOrWhiteSpace(knownMeta.Name) ? knownMeta.Name : buffToken;
            bool isPartyWide = knownMeta.IsPartyWide;

            foreach (var member in members)
            {
                bool hasBuff = member.ActiveBuffs.Any(b =>
                    b.Contains(matchName, StringComparison.OrdinalIgnoreCase)
                    || b.Contains(castToken, StringComparison.OrdinalIgnoreCase));

                if (!hasBuff)
                {
                    bool isSelf = IsLocalPlayer(member.Name, state.LocalPlayerName);
                    string cmd = (isPartyWide || isSelf)
                        ? $"cast {castToken}"
                        : $"cast {castToken} {member.Name}";
                    decision = new AutomationDecision(
                        AutomationActionKind.PartyBuff,
                        cmd,
                        isPartyWide
                            ? $"Party buff '{matchName}' missing on {member.Name}: casting room-wide '{castToken}'."
                            : $"Party buff '{matchName}' missing on {member.Name}: casting '{castToken}'.");
                    return true;
                }
            }
        }

        return false;
    }

    private static bool ShouldHoldFireForParty(
        AutomationSnapshot state,
        PartyAutomationSettings party,
        out string reason)
    {
        reason = string.Empty;
        var leader = state.PartyMembers.FirstOrDefault(m => m.IsLeader);
        bool isSelfLeader = !string.IsNullOrEmpty(leader.Name) && IsLocalPlayer(leader.Name, state.LocalPlayerName);

        if (party.OnlyAttackInLeaderRoom
            && !isSelfLeader
            && !string.IsNullOrEmpty(leader.Name)
            && !string.IsNullOrWhiteSpace(leader.RoomId)
            && !string.IsNullOrWhiteSpace(state.CurrentRoomId)
            && !string.Equals(leader.RoomId, state.CurrentRoomId, StringComparison.OrdinalIgnoreCase))
        {
            reason = $"Waiting for party leader '{leader.Name}' (currently in another room).";
            return true;
        }

        if (party.WaitForLeaderToEngage
            && !isSelfLeader
            && !state.InCombat
            && !string.IsNullOrEmpty(leader.Name)
            && !leader.InCombat)
        {
            reason = $"Holding fire until party leader '{leader.Name}' engages.";
            return true;
        }

        if (party.AttackLastInParty && !state.InCombat)
        {
            var otherSameRoomMembers = GetSameRoomPartyMembers(state, includeSelf: false)
                .Where(m => !m.IsUnconscious)
                .ToList();

            if (otherSameRoomMembers.Any(m => !m.InCombat))
            {
                reason = "Attack-last-in-party: waiting for teammates to engage first.";
                return true;
            }
        }

        return false;
    }

    private static AutomationRoomTarget? SelectBestTarget(
        AutomationSnapshot state,
        AutomationProfile profile)
    {
        var combat = profile.Combat;
        var party = profile.Party;

        var eligible = state.RoomTargets
            .Where(t => t.IsHostile && t.CurrentHp > 0 && !MatchesAny(t.Name, combat.IgnoreTargetList))
            .ToList();

        if (eligible.Count == 0)
        {
            return null;
        }

        if (state.IsInParty && party.AttackInReverseOrder)
        {
            eligible.Reverse();
        }

        // 1. Attack what party leader attacks
        if (state.IsInParty && party.AttackLeaderTarget)
        {
            var leader = state.PartyMembers.FirstOrDefault(m => m.IsLeader);
            if (!string.IsNullOrEmpty(leader.Name)
                && !IsLocalPlayer(leader.Name, state.LocalPlayerName)
                && IsSameRoom(leader.RoomId, state.CurrentRoomId))
            {
                if (!string.IsNullOrWhiteSpace(leader.CombatTargetInstanceId))
                {
                    var byId = eligible.FirstOrDefault(t =>
                        string.Equals(t.InstanceId, leader.CombatTargetInstanceId, StringComparison.OrdinalIgnoreCase));
                    if (!string.IsNullOrEmpty(byId.Name)) return byId;
                }
                if (!string.IsNullOrWhiteSpace(leader.CombatTargetName))
                {
                    var byName = eligible.FirstOrDefault(t =>
                        string.Equals(t.Name, leader.CombatTargetName, StringComparison.OrdinalIgnoreCase));
                    if (!string.IsNullOrEmpty(byName.Name)) return byName;
                }
            }
        }

        // 2. Attack different enemy (prefer hostiles not currently targeted by any other party member)
        var candidates = eligible;
        if (state.IsInParty && party.AttackDifferentEnemy)
        {
            var otherMembers = GetSameRoomPartyMembers(state, includeSelf: false).ToList();
            var targetedIds = new HashSet<string>(
                otherMembers.Where(m => !string.IsNullOrWhiteSpace(m.CombatTargetInstanceId)).Select(m => m.CombatTargetInstanceId),
                StringComparer.OrdinalIgnoreCase);
            var targetedNames = new HashSet<string>(
                otherMembers.Where(m => string.IsNullOrWhiteSpace(m.CombatTargetInstanceId) && !string.IsNullOrWhiteSpace(m.CombatTargetName)).Select(m => m.CombatTargetName),
                StringComparer.OrdinalIgnoreCase);

            var untargeted = eligible.Where(t =>
            {
                if (!string.IsNullOrWhiteSpace(t.InstanceId) && targetedIds.Contains(t.InstanceId)) return false;
                if (string.IsNullOrWhiteSpace(t.InstanceId) && targetedNames.Contains(t.Name)) return false;
                if (targetedNames.Count > 0 && targetedIds.Count == 0 && targetedNames.Contains(t.Name)) return false;
                return true;
            }).ToList();

            if (untargeted.Count > 0)
            {
                candidates = untargeted;
            }
        }

        // 3. Priority list matching (reversed if AttackInReverseOrder)
        IEnumerable<string> priorities = (state.IsInParty && party.AttackInReverseOrder)
            ? combat.TargetPriorityList.AsEnumerable().Reverse()
            : combat.TargetPriorityList;

        foreach (string priorityToken in priorities)
        {
            if (string.IsNullOrWhiteSpace(priorityToken)) continue;
            var match = candidates.FirstOrDefault(t =>
                t.Name.Contains(priorityToken.Trim(), StringComparison.OrdinalIgnoreCase));
            if (!string.IsNullOrEmpty(match.Name))
            {
                return match;
            }
        }

        // 4. Attack last listed enemy vs first listed enemy
        if (state.IsInParty && party.AttackLastListedEnemy)
        {
            return candidates[^1];
        }

        return candidates[0];
    }

    private static IEnumerable<AutomationPartyMember> GetSameRoomPartyMembers(
        AutomationSnapshot state,
        bool includeSelf)
    {
        foreach (var member in state.PartyMembers)
        {
            if (!includeSelf && IsLocalPlayer(member.Name, state.LocalPlayerName)) continue;
            if (!IsSameRoom(member.RoomId, state.CurrentRoomId)) continue;
            yield return member;
        }
    }

    private static bool IsSameRoom(string memberRoomId, string currentRoomId) =>
        string.IsNullOrWhiteSpace(memberRoomId)
        || string.IsNullOrWhiteSpace(currentRoomId)
        || string.Equals(memberRoomId, currentRoomId, StringComparison.OrdinalIgnoreCase);

    private static bool IsLocalPlayer(string memberName, string localPlayerName) =>
        !string.IsNullOrWhiteSpace(localPlayerName)
        && string.Equals(memberName, localPlayerName, StringComparison.OrdinalIgnoreCase);

    private static bool MatchesAny(string value, IReadOnlyList<string> patterns)
    {
        foreach (string pattern in patterns)
        {
            if (string.IsNullOrWhiteSpace(pattern)) continue;
            if (value.Contains(pattern.Trim(), StringComparison.OrdinalIgnoreCase))
            {
                return true;
            }
        }

        return false;
    }
}
