using System.Text.Json;

namespace MudReimagined.Features.Automation;

/// <summary>
/// Auto-Combat settings for MegaMUD-style automation (F-037.2).
/// </summary>
public sealed class AutoCombatSettings
{
    /// <summary>Default combat initiation command.</summary>
    public const string DefaultAttackCommand = "attack";

    /// <summary>Default flee HP percentage threshold.</summary>
    public const int DefaultFleeHpPercent = 20;

    /// <summary>Default flee direction token indicating any available exit.</summary>
    public const string RandomFleeDirection = "random";

    public bool Enabled { get; set; } = true;
    public List<string> TargetPriorityList { get; set; } = new();
    public List<string> IgnoreTargetList { get; set; } = new();
    public string AttackCommand { get; set; } = DefaultAttackCommand;
    public int FleeHpPercent { get; set; } = DefaultFleeHpPercent;
    public string FleeDirection { get; set; } = RandomFleeDirection;
}

/// <summary>
/// Auto-Spells and Buff Maintenance settings (F-037.3).
/// </summary>
public sealed class AutoSpellSettings
{
    public const int DefaultCombatSpellMinManaPercent = 25;
    public const int DefaultHealHpPercent = 45;
    public const string DefaultHealSpellName = "cure";
    public const string DefaultCurePoisonSpellName = "cpoi";

    public bool Enabled { get; set; } = true;
    public bool AutoCombatSpellEnabled { get; set; }
    public string CombatSpellName { get; set; } = string.Empty;
    public int CombatSpellMinManaPercent { get; set; } = DefaultCombatSpellMinManaPercent;
    public bool AutoHealEnabled { get; set; } = true;
    public string HealSpellName { get; set; } = DefaultHealSpellName;
    public int HealHpPercent { get; set; } = DefaultHealHpPercent;
    public bool AutoCurePoisonEnabled { get; set; } = true;
    public string CurePoisonSpellName { get; set; } = DefaultCurePoisonSpellName;
    public List<string> RequiredBuffs { get; set; } = new();
}

/// <summary>
/// Auto-Health, Rest, Meditate, Potion, and Safe-Room Retreat settings (F-037.4).
/// </summary>
public sealed class AutoRecoverySettings
{
    public const int DefaultRestBelowHpPercent = 70;
    public const int DefaultMeditateBelowManaPercent = 60;
    public const int DefaultDrinkHealthPotionHpPercent = 30;
    public const int DefaultDrinkManaPotionManaPercent = 20;
    public const string DefaultHealthPotionName = "healing potion";
    public const string DefaultManaPotionName = "mana potion";
    public const string DefaultSafeRoomDirection = "out";

    public bool Enabled { get; set; } = true;
    public bool AutoRestEnabled { get; set; } = true;
    public int RestBelowHpPercent { get; set; } = DefaultRestBelowHpPercent;
    public bool AutoMeditateEnabled { get; set; } = true;
    public int MeditateBelowManaPercent { get; set; } = DefaultMeditateBelowManaPercent;
    public bool AutoDrinkHealthPotionEnabled { get; set; }
    public string HealthPotionName { get; set; } = DefaultHealthPotionName;
    public int DrinkHealthPotionHpPercent { get; set; } = DefaultDrinkHealthPotionHpPercent;
    public bool AutoDrinkManaPotionEnabled { get; set; }
    public string ManaPotionName { get; set; } = DefaultManaPotionName;
    public int DrinkManaPotionManaPercent { get; set; } = DefaultDrinkManaPotionManaPercent;
    public bool RetreatToSafeRoomOnDanger { get; set; }
    public string SafeRoomDirection { get; set; } = DefaultSafeRoomDirection;
}

/// <summary>
/// Auto-Pick, Auto-Loot, Item Filters, and Junk Selling settings (F-037.5).
/// </summary>
public sealed class AutoLootSettings
{
    public bool Enabled { get; set; } = true;
    public bool AutoGetCoins { get; set; } = true;
    public List<string> KeepList { get; set; } = new();
    public List<string> IgnoreList { get; set; } = new();
    public List<string> JunkList { get; set; } = new();
    public bool AutoSearchEnabled { get; set; }
    public bool AutoPickLocksEnabled { get; set; }
}

/// <summary>
/// Integrated Auto-Looping controls for room-to-room grinding and town-run triggers (F-037.6).
/// </summary>
public sealed class AutoLoopSettings
{
    public const int DefaultRestUntilHpPercent = 90;
    public const int DefaultRestUntilManaPercent = 85;
    public const int DefaultTownRunEncumbrancePercent = 85;

    public bool Enabled { get; set; }
    public bool PauseOnDanger { get; set; } = true;
    public bool RestBetweenRooms { get; set; } = true;
    public int RestUntilHpPercent { get; set; } = DefaultRestUntilHpPercent;
    public int RestUntilManaPercent { get; set; } = DefaultRestUntilManaPercent;
    public bool TownRunOnEncumbrance { get; set; } = true;
    public int TownRunEncumbrancePercent { get; set; } = DefaultTownRunEncumbrancePercent;
    public bool IsLoopPaused { get; set; }
    public List<string> LoopDirections { get; set; } = new();
    public int CurrentLoopIndex { get; set; }
}

/// <summary>
/// Saveable per-character MegaMUD-style automation configuration profile (F-037.1).
/// </summary>
public sealed class AutomationProfile
{
    public const string DefaultProfileName = "Default";

    private static readonly JsonSerializerOptions SerializerOptions = new()
    {
        WriteIndented = true,
        PropertyNameCaseInsensitive = true,
    };

    public string ProfileName { get; set; } = DefaultProfileName;
    public string CharacterName { get; set; } = string.Empty;
    public bool MasterEnabled { get; set; }

    public AutoCombatSettings Combat { get; set; } = new();
    public AutoSpellSettings Spells { get; set; } = new();
    public AutoRecoverySettings Recovery { get; set; } = new();
    public AutoLootSettings Loot { get; set; } = new();
    public AutoLoopSettings Loop { get; set; } = new();
    public PartyAutomationSettings Party { get; set; } = new();

    /// <summary>Serializes this automation profile to JSON for per-character persistence.</summary>
    public string ToJson() => JsonSerializer.Serialize(this, SerializerOptions);

    /// <summary>Deserializes a JSON string into an <see cref="AutomationProfile"/>.</summary>
    public static AutomationProfile FromJson(string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            return new AutomationProfile();
        }

        return JsonSerializer.Deserialize<AutomationProfile>(json, SerializerOptions)
            ?? new AutomationProfile();
    }

    /// <summary>Creates a deep copy of this profile via JSON round-trip.</summary>
    public AutomationProfile Clone() => FromJson(ToJson());
}

/// <summary>
/// Abstraction for persisting and loading per-character automation profiles.
/// </summary>
public interface IAutomationProfileStore
{
    IReadOnlyList<AutomationProfile> ListProfiles(string characterName);
    AutomationProfile? LoadProfile(string characterName, string profileName);
    void SaveProfile(AutomationProfile profile);
}

/// <summary>
/// In-memory <see cref="IAutomationProfileStore"/> for runtime defaults and deterministic unit tests.
/// </summary>
public sealed class InMemoryAutomationProfileStore : IAutomationProfileStore
{
    private readonly Dictionary<string, AutomationProfile> _profiles = new(StringComparer.OrdinalIgnoreCase);

    /// <inheritdoc />
    public IReadOnlyList<AutomationProfile> ListProfiles(string characterName)
    {
        return _profiles.Values
            .Where(p => string.Equals(p.CharacterName, characterName, StringComparison.OrdinalIgnoreCase))
            .Select(p => p.Clone())
            .OrderBy(p => p.ProfileName, StringComparer.OrdinalIgnoreCase)
            .ToList();
    }

    /// <inheritdoc />
    public AutomationProfile? LoadProfile(string characterName, string profileName)
    {
        return _profiles.TryGetValue(BuildKey(characterName, profileName), out var profile)
            ? profile.Clone()
            : null;
    }

    /// <inheritdoc />
    public void SaveProfile(AutomationProfile profile)
    {
        string key = BuildKey(profile.CharacterName, profile.ProfileName);
        _profiles[key] = profile.Clone();
    }

    private static string BuildKey(string characterName, string profileName) =>
        $"{characterName.Trim()}::{profileName.Trim()}";
}
