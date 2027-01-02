using System.Text.RegularExpressions;
using MudReimagined.Protocol;

namespace MudReimagined.Features.Authentication;

/// <summary>
/// Enumerates the six primary character attributes allocated during character creation.
/// </summary>
public enum PrimaryStatKind
{
    Strength,
    Intellect,
    Willpower,
    Agility,
    Health,
    Charm,
}

/// <summary>
/// Immutable snapshot of a character's six primary attributes.
/// </summary>
public readonly record struct PrimaryStatAllocation(
    int Strength,
    int Intellect,
    int Willpower,
    int Agility,
    int Health,
    int Charm)
{
    /// <summary>
    /// Returns the numeric value for the requested <paramref name="stat"/>.
    /// </summary>
    public int Get(PrimaryStatKind stat) => stat switch
    {
        PrimaryStatKind.Strength => Strength,
        PrimaryStatKind.Intellect => Intellect,
        PrimaryStatKind.Willpower => Willpower,
        PrimaryStatKind.Agility => Agility,
        PrimaryStatKind.Health => Health,
        PrimaryStatKind.Charm => Charm,
        _ => throw new ArgumentOutOfRangeException(nameof(stat), stat, "Unknown primary stat."),
    };

    /// <summary>
    /// Returns a copy of this allocation with <paramref name="stat"/> set to <paramref name="value"/>.
    /// </summary>
    public PrimaryStatAllocation With(PrimaryStatKind stat, int value) => stat switch
    {
        PrimaryStatKind.Strength => this with { Strength = value },
        PrimaryStatKind.Intellect => this with { Intellect = value },
        PrimaryStatKind.Willpower => this with { Willpower = value },
        PrimaryStatKind.Agility => this with { Agility = value },
        PrimaryStatKind.Health => this with { Health = value },
        PrimaryStatKind.Charm => this with { Charm = value },
        _ => throw new ArgumentOutOfRangeException(nameof(stat), stat, "Unknown primary stat."),
    };

    /// <summary>
    /// Converts this allocation into the generated Protobuf wire representation.
    /// </summary>
    public PrimaryStatsProto ToProto() => new()
    {
        Strength = Strength,
        Intellect = Intellect,
        Willpower = Willpower,
        Agility = Agility,
        Health = Health,
        Charm = Charm,
    };

    /// <summary>
    /// Constructs a <see cref="PrimaryStatAllocation"/> from a Protobuf message.
    /// </summary>
    public static PrimaryStatAllocation FromProto(PrimaryStatsProto proto) => new(
        proto.Strength,
        proto.Intellect,
        proto.Willpower,
        proto.Agility,
        proto.Health,
        proto.Charm);
}

/// <summary>
/// Playable race metadata including stat bounds, creation CP pool, and racial traits.
/// </summary>
public sealed record PlayableRaceDefinition(
    int Id,
    string Name,
    PrimaryStatAllocation MinStats,
    PrimaryStatAllocation MaxStats,
    int HpPerLevel,
    int ExpTablePercent,
    int BaseCp,
    bool HasRaceStealth = false,
    int NaturalAc = 0,
    int NightVision = 0)
{
    /// <summary>
    /// Maps a server <see cref="RaceCatalogEntryProto"/> into a client <see cref="PlayableRaceDefinition"/>.
    /// </summary>
    public static PlayableRaceDefinition FromProto(RaceCatalogEntryProto proto) => new(
        Id: proto.Id,
        Name: proto.Name,
        MinStats: proto.MinStats is not null ? PrimaryStatAllocation.FromProto(proto.MinStats) : default,
        MaxStats: proto.MaxStats is not null ? PrimaryStatAllocation.FromProto(proto.MaxStats) : default,
        HpPerLevel: proto.HpPerLevel,
        ExpTablePercent: proto.ExpTablePercent,
        BaseCp: proto.BaseCp,
        HasRaceStealth: proto.HasRaceStealth,
        NaturalAc: proto.NaturalAc,
        NightVision: proto.NightVision);
}

/// <summary>
/// Playable class metadata displayed during character creation.
/// </summary>
public sealed record PlayableClassDefinition(
    int Id,
    string Name,
    int MinHits,
    int HitDelta,
    int ExpTablePercent,
    string MagerySchool,
    int MageryLevel,
    int CombatLevel,
    bool HasClassStealth = false,
    bool IsMartialArtist = false)
{
    /// <summary>
    /// Maps a server <see cref="ClassCatalogEntryProto"/> into a client <see cref="PlayableClassDefinition"/>.
    /// </summary>
    public static PlayableClassDefinition FromProto(ClassCatalogEntryProto proto) => new(
        Id: proto.Id,
        Name: proto.Name,
        MinHits: proto.MinHits,
        HitDelta: proto.HitDelta,
        ExpTablePercent: proto.ExpTablePercent,
        MagerySchool: proto.MagerySchool,
        MageryLevel: proto.MageryLevel,
        CombatLevel: proto.CombatLevel,
        HasClassStealth: proto.HasClassStealth,
        IsMartialArtist: proto.IsMartialArtist);
}

/// <summary>
/// Playable realm metadata and active gameplay ruleset displayed during character creation (F-049).
/// </summary>
public sealed record PlayableRealmDefinition(
    int Id,
    string Slug,
    string Name,
    string Purpose,
    string Description,
    string PvpMode,
    int PvpLevelGap,
    bool ChatCensored,
    bool CorpseRobbingEnabled,
    bool CanBuyLives,
    int MaxLives)
{
    /// <summary>
    /// Maps a server <see cref="RealmCatalogEntryProto"/> into a client <see cref="PlayableRealmDefinition"/>.
    /// </summary>
    public static PlayableRealmDefinition FromProto(RealmCatalogEntryProto proto) => new(
        Id: proto.Id,
        Slug: proto.Slug,
        Name: proto.Name,
        Purpose: proto.Purpose,
        Description: proto.Description,
        PvpMode: proto.PvpMode,
        PvpLevelGap: proto.PvpLevelGap,
        ChatCensored: proto.ChatCensored,
        CorpseRobbingEnabled: proto.CorpseRobbingEnabled,
        CanBuyLives: proto.CanBuyLives,
        MaxLives: proto.MaxLives);

    /// <summary>
    /// Formats all active realm settings into readable bullet lines for the creation UI.
    /// </summary>
    public IReadOnlyList<string> GetActiveSettingsSummary()
    {
        string pvpLine = PvpMode.ToUpperInvariant() switch
        {
            "LEVEL_BRACKET" => $"PvP: Enabled (within {PvpLevelGap} levels)",
            "UNCAPPED" => "PvP: Uncapped (Full Anarchy)",
            _ => "PvP: Disabled (Pure PvE)",
        };
        string chatLine = ChatCensored
            ? "Chat Filter: Censored (Profanity masked)"
            : "Chat Filter: Uncensored";
        string corpseLine = CorpseRobbingEnabled
            ? "Corpse Robbing: Enabled (Death piles can be looted)"
            : "Corpse Robbing: Disabled (Death piles protected)";
        string livesLine = CanBuyLives
            ? "Lives: Extra lives can be purchased in town shops"
            : $"Lives: Hardcore {MaxLives}-life cap (Cannot buy lives in shops)";

        return new[] { pvpLine, chatLine, corpseLine, livesLine };
    }
}

/// <summary>
/// Live preview of derived starting stats computed from selected race, class, and allocated primary stats.
/// </summary>
public readonly record struct DerivedCreationStats(
    int StartingHp,
    int StartingMana,
    string ResourceLabel,
    int CombatLevel,
    string MagerySchool,
    int SpellLevel,
    int Spellcasting,
    int MagicResist,
    int Perception,
    int Stealth,
    int MaxEncumbrance,
    int NaturalAc,
    int NightVision,
    int HpPerLevelBonus,
    int CombinedExpPercent);

/// <summary>
/// Selected 2.5D character cosmetic appearance traits persisted in <c>state.player_characteristics</c>.
/// </summary>
public sealed record CharacterAppearanceSelection(
    string Gender = CharacterAppearanceOptions.DefaultGender,
    string HairStyle = CharacterAppearanceOptions.DefaultHairStyle,
    string HairColor = CharacterAppearanceOptions.DefaultHairColor,
    string EyeColor = CharacterAppearanceOptions.DefaultEyeColor,
    string SkinTone = CharacterAppearanceOptions.DefaultSkinTone,
    string Build = CharacterAppearanceOptions.DefaultBuild)
{
    /// <summary>
    /// Converts this appearance selection to the generated Protobuf wire representation.
    /// </summary>
    public CharacterAppearanceProto ToProto() => new()
    {
        Gender = Gender,
        HairStyle = HairStyle,
        HairColor = HairColor,
        EyeColor = EyeColor,
        SkinTone = SkinTone,
        Build = Build,
    };
}

/// <summary>
/// Curated cosmetic appearance options available for 2.5D character customization (F-005).
/// </summary>
public static class CharacterAppearanceOptions
{
    public const string DefaultGender = "Unspecified";
    public const string DefaultHairStyle = "Short";
    public const string DefaultHairColor = "Brown";
    public const string DefaultEyeColor = "Hazel";
    public const string DefaultSkinTone = "Fair";
    public const string DefaultBuild = "Average";

    public static readonly IReadOnlyList<string> Genders = new[]
    {
        "Unspecified",
        "Female",
        "Male",
        "Non-Binary",
    };

    public static readonly IReadOnlyList<string> HairStyles = new[]
    {
        "Short",
        "Long",
        "Braided",
        "Ponytail",
        "Shaved",
        "Wavy",
    };

    public static readonly IReadOnlyList<string> HairColors = new[]
    {
        "Brown",
        "Black",
        "Blonde",
        "Auburn",
        "Silver",
        "White",
        "Emerald",
        "Obsidian",
    };

    public static readonly IReadOnlyList<string> EyeColors = new[]
    {
        "Hazel",
        "Blue",
        "Green",
        "Brown",
        "Amber",
        "Violet",
        "Silver",
    };

    public static readonly IReadOnlyList<string> SkinTones = new[]
    {
        "Fair",
        "Warm",
        "Olive",
        "Tan",
        "Deep",
        "Pale",
        "Ashen",
        "Emerald",
    };

    public static readonly IReadOnlyList<string> Builds = new[]
    {
        "Average",
        "Slender",
        "Athletic",
        "Broad",
        "Stout",
    };
}

/// <summary>
/// Result of a client-side validation check.
/// </summary>
public readonly record struct ValidationResult(bool IsValid, string? ErrorMessage = null)
{
    public static ValidationResult Ok() => new(true, null);

    public static ValidationResult Fail(string errorMessage) => new(false, errorMessage);
}

/// <summary>
/// Pure C# character creation and authentication pre-validation logic (F-004 &amp; F-005).
/// Contains no Godot runtime dependencies so all race bounds, CP accounting, randomization,
/// and credential checks can be unit-tested deterministically.
/// </summary>
public sealed class CharacterCreationLogic
{
    public const int MaxCharactersPerAccount = 20;
    public const int MinPasswordLength = 8;
    public const int TotpCodeLength = 6;
    public const int PhoneCodeLength = 6;
    public const int MinPhoneDigits = 10;
    public const int MaxPhoneDigits = 15;
    public const int MinCharacterNameLength = 2;
    public const int MaxCharacterNameLength = 24;
    public const int MaxSingleNamePartLength = 16;
    public const int MaxDisplayNameLength = 32;
    public const int DefaultStatStep = 1;
    public const int DefaultStartingCp = 100;

    public const int RealmIdSilvermere = 1;
    public const int RealmIdKhazarad = 2;
    public const int RealmIdRhuduar = 3;

    public const int RaceIdHuman = 1;
    public const int RaceIdElf = 2;
    public const int RaceIdHalfElf = 3;
    public const int RaceIdOrc = 4;
    public const int RaceIdOgre = 5;
    public const int RaceIdNightElf = 6;
    public const int RaceIdGnome = 7;
    public const int RaceIdDwarf = 8;
    public const int RaceIdGauntOne = 9;
    public const int RaceIdNekojin = 10;
    public const int RaceIdHalfOrc = 11;

    private static readonly Regex EmailRegex = new(@"^[^@\s]+@[^@\s]+\.[^@\s]+$", RegexOptions.Compiled);
    private static readonly Regex NamePartRegex = new(@"^[A-Za-z][A-Za-z'\-]*$", RegexOptions.Compiled);
    private static readonly Regex TokenSeparatorRegex = new(@"[^A-Za-z0-9@$]+", RegexOptions.Compiled);

    private static readonly Dictionary<char, char> LeetspeakMap = new()
    {
        ['0'] = 'o',
        ['1'] = 'i',
        ['3'] = 'e',
        ['4'] = 'a',
        ['5'] = 's',
        ['7'] = 't',
        ['@'] = 'a',
        ['$'] = 's',
        ['!'] = 'i',
    };

    private static readonly string[] BlockedProfanityRoots =
    {
        "fuck", "shit", "bitch", "asshole", "bastard", "cunt",
        "dickhead", "motherfucker", "nigger", "faggot", "slut",
        "whore", "nazi", "hitler", "retard", "porn",
    };

    private static readonly HashSet<string> BlockedExactTokens = new(StringComparer.Ordinal)
    {
        "ass", "dick", "cock", "piss", "tits", "crap",
    };

    public static readonly IReadOnlyList<PrimaryStatKind> AllStats = new[]
    {
        PrimaryStatKind.Strength,
        PrimaryStatKind.Intellect,
        PrimaryStatKind.Willpower,
        PrimaryStatKind.Agility,
        PrimaryStatKind.Health,
        PrimaryStatKind.Charm,
    };

    /// <summary>
    /// Canonical 11 playable races matching the server's <c>InMemoryCharacterCatalogRepository</c>
    /// with 100 starting creation points (CP).
    /// </summary>
    public static readonly IReadOnlyList<PlayableRaceDefinition> DefaultRaces = new[]
    {
        new PlayableRaceDefinition(
            Id: RaceIdHuman,
            Name: "Human",
            MinStats: new PrimaryStatAllocation(45, 45, 45, 45, 45, 45),
            MaxStats: new PrimaryStatAllocation(100, 100, 100, 100, 100, 100),
            HpPerLevel: 0,
            ExpTablePercent: 0,
            BaseCp: DefaultStartingCp),
        new PlayableRaceDefinition(
            Id: RaceIdElf,
            Name: "Elf",
            MinStats: new PrimaryStatAllocation(35, 55, 50, 55, 35, 55),
            MaxStats: new PrimaryStatAllocation(85, 115, 105, 115, 85, 115),
            HpPerLevel: -1,
            ExpTablePercent: 15,
            BaseCp: DefaultStartingCp,
            HasRaceStealth: true,
            NightVision: 80),
        new PlayableRaceDefinition(
            Id: RaceIdHalfElf,
            Name: "Half-Elf",
            MinStats: new PrimaryStatAllocation(40, 50, 45, 50, 40, 50),
            MaxStats: new PrimaryStatAllocation(95, 110, 100, 110, 95, 110),
            HpPerLevel: 0,
            ExpTablePercent: 10,
            BaseCp: DefaultStartingCp,
            NightVision: 50),
        new PlayableRaceDefinition(
            Id: RaceIdOrc,
            Name: "Orc",
            MinStats: new PrimaryStatAllocation(65, 25, 30, 40, 60, 20),
            MaxStats: new PrimaryStatAllocation(125, 75, 80, 90, 120, 65),
            HpPerLevel: 2,
            ExpTablePercent: 15,
            BaseCp: DefaultStartingCp,
            NaturalAc: 1,
            NightVision: 80),
        new PlayableRaceDefinition(
            Id: RaceIdOgre,
            Name: "Ogre",
            MinStats: new PrimaryStatAllocation(75, 20, 25, 25, 70, 15),
            MaxStats: new PrimaryStatAllocation(135, 65, 70, 75, 130, 60),
            HpPerLevel: 4,
            ExpTablePercent: 25,
            BaseCp: DefaultStartingCp,
            NaturalAc: 3),
        new PlayableRaceDefinition(
            Id: RaceIdNightElf,
            Name: "Night-Elf",
            MinStats: new PrimaryStatAllocation(40, 60, 55, 60, 35, 35),
            MaxStats: new PrimaryStatAllocation(90, 120, 110, 120, 85, 90),
            HpPerLevel: -1,
            ExpTablePercent: 25,
            BaseCp: DefaultStartingCp,
            HasRaceStealth: true,
            NightVision: 140),
        new PlayableRaceDefinition(
            Id: RaceIdGnome,
            Name: "Gnome",
            MinStats: new PrimaryStatAllocation(30, 60, 55, 50, 40, 45),
            MaxStats: new PrimaryStatAllocation(80, 120, 115, 100, 90, 95),
            HpPerLevel: -1,
            ExpTablePercent: 10,
            BaseCp: DefaultStartingCp,
            NightVision: 80),
        new PlayableRaceDefinition(
            Id: RaceIdDwarf,
            Name: "Dwarf",
            MinStats: new PrimaryStatAllocation(55, 35, 50, 35, 60, 35),
            MaxStats: new PrimaryStatAllocation(110, 85, 105, 85, 120, 85),
            HpPerLevel: 2,
            ExpTablePercent: 10,
            BaseCp: DefaultStartingCp,
            NaturalAc: 2,
            NightVision: 100),
        new PlayableRaceDefinition(
            Id: RaceIdGauntOne,
            Name: "Gaunt-One",
            MinStats: new PrimaryStatAllocation(35, 65, 60, 45, 30, 30),
            MaxStats: new PrimaryStatAllocation(85, 125, 120, 95, 80, 80),
            HpPerLevel: -1,
            ExpTablePercent: 25,
            BaseCp: DefaultStartingCp,
            NightVision: 100),
        new PlayableRaceDefinition(
            Id: RaceIdNekojin,
            Name: "Nekojin",
            MinStats: new PrimaryStatAllocation(40, 45, 40, 65, 40, 50),
            MaxStats: new PrimaryStatAllocation(95, 100, 95, 125, 90, 105),
            HpPerLevel: 0,
            ExpTablePercent: 15,
            BaseCp: DefaultStartingCp,
            HasRaceStealth: true,
            NightVision: 100),
        new PlayableRaceDefinition(
            Id: RaceIdHalfOrc,
            Name: "Half-Orc",
            MinStats: new PrimaryStatAllocation(60, 30, 35, 45, 55, 25),
            MaxStats: new PrimaryStatAllocation(120, 80, 85, 95, 115, 75),
            HpPerLevel: 2,
            ExpTablePercent: 10,
            BaseCp: DefaultStartingCp,
            NightVision: 80),
    };

    /// <summary>
    /// Canonical 9 starter classes matching the server's <c>InMemoryCharacterCatalogRepository</c>.
    /// </summary>
    public static readonly IReadOnlyList<PlayableClassDefinition> DefaultClasses = new[]
    {
        new PlayableClassDefinition(1, "Warrior", 7, 4, 0, "NONE", 0, 5),
        new PlayableClassDefinition(2, "Mage", 3, 3, 25, "MAGE", 3, 2),
        new PlayableClassDefinition(3, "Priest", 5, 3, 15, "PRIEST", 3, 3),
        new PlayableClassDefinition(4, "Thief", 4, 4, 5, "NONE", 0, 4, HasClassStealth: true),
        new PlayableClassDefinition(5, "Ranger", 6, 4, 20, "DRUID", 2, 4, HasClassStealth: true),
        new PlayableClassDefinition(6, "Paladin", 7, 3, 30, "PRIEST", 2, 5),
        new PlayableClassDefinition(7, "Mystic", 5, 4, 20, "KAI", 1, 5, IsMartialArtist: true),
        new PlayableClassDefinition(8, "Bard", 5, 3, 15, "BARD", 2, 3),
        new PlayableClassDefinition(9, "Druid", 4, 4, 20, "DRUID", 3, 3),
    };

    /// <summary>
    /// Canonical initial realms matching the server's <c>RealmCatalogRepository.INITIAL_REALMS</c> (F-049.3).
    /// </summary>
    public static readonly IReadOnlyList<PlayableRealmDefinition> DefaultRealms = new[]
    {
        new PlayableRealmDefinition(
            Id: RealmIdSilvermere,
            Slug: "silvermere",
            Name: "Silvermere",
            Purpose: "Peaceful PvE Realm — Cooperative adventuring, dungeon delving, and moderated community play.",
            Description: "Ideal for explorers and party adventurers who prefer pure PvE without player killing or corpse robbing. Chat is moderated and extra lives can be purchased in town shops.",
            PvpMode: "NONE",
            PvpLevelGap: 0,
            ChatCensored: true,
            CorpseRobbingEnabled: false,
            CanBuyLives: true,
            MaxLives: 0),
        new PlayableRealmDefinition(
            Id: RealmIdKhazarad,
            Slug: "khazarad",
            Name: "Khazarad",
            Purpose: "Balanced PvP Realm — Competitive player-vs-player combat within a fair 5-level bracket.",
            Description: "Built for players who want thrilling PvP skirmishes against peers within 5 levels and uncensored tavern banter, while keeping death-pile gear safe from corpse robbing.",
            PvpMode: "LEVEL_BRACKET",
            PvpLevelGap: 5,
            ChatCensored: false,
            CorpseRobbingEnabled: false,
            CanBuyLives: true,
            MaxLives: 0),
        new PlayableRealmDefinition(
            Id: RealmIdRhuduar,
            Slug: "rhuduar",
            Name: "Rhuduar",
            Purpose: "Hardcore PvP Realm — Uncapped PvP, full corpse robbing, and a strict 9-life mortal cap.",
            Description: "High-stakes classic anarchy where anyone can attack anyone, fallen adventurers can have their death piles looted, chat is uncensored, and every character has at most 9 lives with no shop life purchases.",
            PvpMode: "UNCAPPED",
            PvpLevelGap: 0,
            ChatCensored: false,
            CorpseRobbingEnabled: true,
            CanBuyLives: false,
            MaxLives: 9),
    };

    private List<PlayableRaceDefinition> _races;
    private List<PlayableClassDefinition> _classes;
    private List<PlayableRealmDefinition> _realms;

    /// <summary>
    /// Initializes character creation logic with the default playable races, classes, and realms.
    /// </summary>
    public CharacterCreationLogic()
    {
        _races = new List<PlayableRaceDefinition>(DefaultRaces);
        _classes = new List<PlayableClassDefinition>(DefaultClasses);
        _realms = new List<PlayableRealmDefinition>(DefaultRealms);
    }

    /// <summary>All currently loaded playable races.</summary>
    public IReadOnlyList<PlayableRaceDefinition> Races => _races;

    /// <summary>All currently loaded playable classes.</summary>
    public IReadOnlyList<PlayableClassDefinition> Classes => _classes;

    /// <summary>All currently loaded playable realms (F-049).</summary>
    public IReadOnlyList<PlayableRealmDefinition> Realms => _realms;

    /// <summary>
    /// Hydrates the race, class, and realm catalog from a live server <see cref="CharacterCreationCatalogResponse"/>.
    /// </summary>
    public void UpdateCatalog(CharacterCreationCatalogResponse catalog)
    {
        if (catalog.Races.Count > 0)
        {
            _races = catalog.Races.Select(PlayableRaceDefinition.FromProto).ToList();
        }

        if (catalog.Classes.Count > 0)
        {
            _classes = catalog.Classes.Select(PlayableClassDefinition.FromProto).ToList();
        }

        if (catalog.Realms.Count > 0)
        {
            _realms = catalog.Realms.Select(PlayableRealmDefinition.FromProto).ToList();
        }
    }

    /// <summary>Looks up a playable race by its numeric identifier.</summary>
    public PlayableRaceDefinition? GetRace(int raceId) => _races.FirstOrDefault(r => r.Id == raceId);

    /// <summary>Looks up a playable class by its numeric identifier.</summary>
    public PlayableClassDefinition? GetClass(int classId) => _classes.FirstOrDefault(c => c.Id == classId);

    /// <summary>Looks up a playable realm by its numeric identifier.</summary>
    public PlayableRealmDefinition? GetRealm(int realmId) => _realms.FirstOrDefault(r => r.Id == realmId);

    /// <summary>
    /// Computes derived starting stats (HP, Mana/Kai, Combat Level, Spell Level, Spellcasting,
    /// Magic Resist, Perception, Stealth, Encumbrance, AC, Night Vision) from the chosen race,
    /// class, and primary stat allocation using the same formulas as the server.
    /// </summary>
    public static DerivedCreationStats CalculateDerivedStats(
        PlayableRaceDefinition race,
        PlayableClassDefinition charClass,
        PrimaryStatAllocation stats)
    {
        const int startingLevel = 1;
        int startHp = Math.Max(
            1,
            (stats.Health / 2) + charClass.MinHits + Math.Max(0, charClass.HitDelta)
                + race.HpPerLevel + ((stats.Health - 50) / 16));

        string school = (charClass.MagerySchool ?? "NONE").ToUpperInvariant();
        int startMana = school == "KAI"
            ? Math.Max(0, startingLevel - 1)
            : (charClass.MageryLevel > 0 ? 6 + 2 * (charClass.MageryLevel * startingLevel) : 0);

        string resourceLabel = school == "KAI"
            ? "KAI"
            : (charClass.MageryLevel > 0 ? "MA" : "None");

        int spellcasting = 0;
        if (school != "NONE" && charClass.MageryLevel > 0)
        {
            int statBase = school switch
            {
                "MAGE" => (3 * stats.Intellect + stats.Willpower) / 6,
                "PRIEST" => (3 * stats.Willpower + stats.Intellect) / 6,
                "DRUID" => (stats.Intellect + stats.Willpower) / 3,
                "BARD" => (3 * stats.Charm + stats.Willpower) / 6,
                "KAI" => (stats.Willpower + stats.Agility) / 3,
                _ => 0,
            };
            spellcasting = (2 * startingLevel) + statBase + (5 * charClass.MageryLevel);
        }

        int magicResist = ((3 * stats.Willpower) + stats.Intellect) / 4;
        int perception = ((5 * stats.Intellect) + (2 * stats.Willpower) + stats.Charm) / 8;

        int stealth = 0;
        if (race.HasRaceStealth || charClass.HasClassStealth)
        {
            int stealthLvl = startingLevel * 2;
            int rawStealth = (stats.Charm / 6) + (stats.Agility / 4) + stealthLvl + (stats.Intellect / 8) + 20;
            if (race.HasRaceStealth && !charClass.HasClassStealth) rawStealth -= 15;
            if (race.HasRaceStealth && charClass.HasClassStealth) rawStealth += 10;
            stealth = Math.Max(0, rawStealth);
        }

        int maxEncumbrance = stats.Strength <= 100
            ? 48 * stats.Strength
            : (84 * stats.Strength) - 3600;

        return new DerivedCreationStats(
            StartingHp: startHp,
            StartingMana: startMana,
            ResourceLabel: resourceLabel,
            CombatLevel: charClass.CombatLevel,
            MagerySchool: school,
            SpellLevel: charClass.MageryLevel,
            Spellcasting: spellcasting,
            MagicResist: magicResist,
            Perception: perception,
            Stealth: stealth,
            MaxEncumbrance: maxEncumbrance,
            NaturalAc: race.NaturalAc,
            NightVision: race.NightVision,
            HpPerLevelBonus: race.HpPerLevel,
            CombinedExpPercent: race.ExpTablePercent + charClass.ExpTablePercent);
    }

    /// <summary>
    /// Computes the CP cost for a single point above racial base (<paramref name="pointNumber"/> is 1-based).
    /// Points 1–10 cost 1 CP each, 11–20 cost 2 CP each, 21–30 cost 3 CP each, etc.
    /// </summary>
    public static int GetPointCpCost(int pointNumber) => pointNumber <= 0 ? 0 : ((pointNumber - 1) / 10) + 1;

    /// <summary>
    /// Computes total CP spent to raise a single stat from <paramref name="raceMin"/> to <paramref name="statValue"/>
    /// using progressive 10-point tiers (+1 CP per point every 10 points above racial base).
    /// </summary>
    public static int CalculateStatCpCost(int statValue, int raceMin)
    {
        int pointsAboveBase = statValue - raceMin;
        if (pointsAboveBase <= 0)
        {
            return 0;
        }

        int total = 0;
        for (int i = 1; i <= pointsAboveBase; i++)
        {
            total += GetPointCpCost(i);
        }
        return total;
    }

    /// <summary>
    /// Computes the incremental CP cost to raise a stat from <paramref name="currentValue"/>
    /// by <paramref name="step"/> points above <paramref name="raceMin"/>.
    /// </summary>
    public static int CalculateStatIncrementCpCost(int currentValue, int raceMin, int step = DefaultStatStep)
    {
        if (step <= 0)
        {
            return 0;
        }
        return CalculateStatCpCost(currentValue + step, raceMin) - CalculateStatCpCost(currentValue, raceMin);
    }

    /// <summary>
    /// Computes how many creation CP points have been allocated above <paramref name="race"/>'s minimums
    /// using progressive 10-point cost tiers.
    /// </summary>
    public int CalculateSpentCp(PlayableRaceDefinition race, PrimaryStatAllocation stats)
    {
        return CalculateStatCpCost(stats.Strength, race.MinStats.Strength)
            + CalculateStatCpCost(stats.Intellect, race.MinStats.Intellect)
            + CalculateStatCpCost(stats.Willpower, race.MinStats.Willpower)
            + CalculateStatCpCost(stats.Agility, race.MinStats.Agility)
            + CalculateStatCpCost(stats.Health, race.MinStats.Health)
            + CalculateStatCpCost(stats.Charm, race.MinStats.Charm);
    }

    /// <summary>
    /// Computes the remaining unspent creation CP points for <paramref name="race"/>.
    /// </summary>
    public int CalculateRemainingCp(PlayableRaceDefinition race, PrimaryStatAllocation stats)
    {
        return race.BaseCp - CalculateSpentCp(race, stats);
    }

    /// <summary>
    /// Resets all primary stats to the racial minimum for <paramref name="raceId"/>, restoring the full CP pool.
    /// </summary>
    public PrimaryStatAllocation ResetStats(int raceId)
    {
        var race = GetRace(raceId)
            ?? throw new ArgumentException($"Unknown race ID: {raceId}.", nameof(raceId));
        return race.MinStats;
    }

    /// <summary>
    /// Attempts to increment a single primary stat by <paramref name="step"/> while respecting
    /// racial maximum bounds and progressive tiered creation CP budget.
    /// </summary>
    public bool TryIncrementStat(
        int raceId,
        PrimaryStatAllocation current,
        PrimaryStatKind stat,
        out PrimaryStatAllocation updated,
        int step = DefaultStatStep)
    {
        updated = current;
        if (step <= 0)
        {
            return false;
        }

        var race = GetRace(raceId);
        if (race is null)
        {
            return false;
        }

        int remainingCp = CalculateRemainingCp(race, current);
        int currentValue = current.Get(stat);
        int minValue = race.MinStats.Get(stat);
        int maxValue = race.MaxStats.Get(stat);
        int cost = CalculateStatIncrementCpCost(currentValue, minValue, step);

        if (remainingCp < cost || currentValue + step > maxValue)
        {
            return false;
        }

        updated = current.With(stat, currentValue + step);
        return true;
    }

    /// <summary>
    /// Attempts to decrement a single primary stat by <paramref name="step"/> while respecting
    /// racial minimum bounds.
    /// </summary>
    public bool TryDecrementStat(
        int raceId,
        PrimaryStatAllocation current,
        PrimaryStatKind stat,
        out PrimaryStatAllocation updated,
        int step = DefaultStatStep)
    {
        updated = current;
        if (step <= 0)
        {
            return false;
        }

        var race = GetRace(raceId);
        if (race is null)
        {
            return false;
        }

        int currentValue = current.Get(stat);
        int minValue = race.MinStats.Get(stat);

        if (currentValue - step < minValue)
        {
            return false;
        }

        updated = current.With(stat, currentValue - step);
        return true;
    }

    /// <summary>
    /// Randomly distributes the entire creation CP pool for <paramref name="raceId"/> across
    /// primary stats while strictly respecting racial min/max bounds.
    /// </summary>
    public PrimaryStatAllocation RandomizeStats(int raceId, Random? rng = null)
    {
        var race = GetRace(raceId)
            ?? throw new ArgumentException($"Unknown race ID: {raceId}.", nameof(raceId));

        var random = rng ?? Random.Shared;
        var current = race.MinStats;
        int remaining = race.BaseCp;

        while (remaining > 0)
        {
            var eligible = new List<(PrimaryStatKind Stat, int Cost)>(AllStats.Count);
            foreach (var stat in AllStats)
            {
                int curVal = current.Get(stat);
                if (curVal < race.MaxStats.Get(stat))
                {
                    int nextCost = CalculateStatIncrementCpCost(curVal, race.MinStats.Get(stat), 1);
                    if (nextCost <= remaining)
                    {
                        eligible.Add((stat, nextCost));
                    }
                }
            }

            if (eligible.Count == 0)
            {
                break;
            }

            var (chosen, cost) = eligible[random.Next(eligible.Count)];
            current = current.With(chosen, current.Get(chosen) + 1);
            remaining -= cost;
        }

        return current;
    }

    /// <summary>
    /// Checks whether <paramref name="text"/> contains prohibited profanity or offensive language,
    /// including leetspeak and separator obfuscation (mirroring server <c>ConfigurableProfanityFilter</c>).
    /// </summary>
    public static bool ContainsProfanity(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
        {
            return false;
        }

        string compact = NormalizeCompact(text);
        foreach (string root in BlockedProfanityRoots)
        {
            if (compact.Contains(root, StringComparison.Ordinal))
            {
                return true;
            }
        }

        foreach (string rawToken in TokenSeparatorRegex.Split(text))
        {
            string normalizedToken = NormalizeCompact(rawToken);
            if (normalizedToken.Length > 0 && BlockedExactTokens.Contains(normalizedToken))
            {
                return true;
            }
        }

        return false;
    }

    private static string NormalizeCompact(string input)
    {
        var chars = new char[input.Length];
        int count = 0;
        foreach (char raw in input.ToLowerInvariant())
        {
            char mapped = LeetspeakMap.TryGetValue(raw, out char sub) ? sub : raw;
            if (mapped >= 'a' && mapped <= 'z')
            {
                chars[count++] = mapped;
            }
        }

        return new string(chars, 0, count);
    }

    /// <summary>
    /// Validates separate character first name (required) and last name (optional) for length,
    /// allowed characters, and profanity rules.
    /// </summary>
    public static ValidationResult ValidateCharacterNames(string? firstName, string? lastName)
    {
        string trimmedFirst = (firstName ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(trimmedFirst))
        {
            return ValidationResult.Fail("First name is required.");
        }

        if (trimmedFirst.Length < MinCharacterNameLength)
        {
            return ValidationResult.Fail($"First name must be at least {MinCharacterNameLength} characters.");
        }

        if (trimmedFirst.Length > MaxSingleNamePartLength)
        {
            return ValidationResult.Fail($"First name cannot exceed {MaxSingleNamePartLength} characters.");
        }

        if (!NamePartRegex.IsMatch(trimmedFirst))
        {
            return ValidationResult.Fail("First name may only contain letters, hyphens, or apostrophes.");
        }

        if (ContainsProfanity(trimmedFirst))
        {
            return ValidationResult.Fail("First name contains prohibited or offensive language.");
        }

        string trimmedLast = (lastName ?? string.Empty).Trim();
        if (!string.IsNullOrEmpty(trimmedLast))
        {
            if (trimmedLast.Length < MinCharacterNameLength)
            {
                return ValidationResult.Fail($"Last name must be at least {MinCharacterNameLength} characters.");
            }

            if (trimmedLast.Length > MaxSingleNamePartLength)
            {
                return ValidationResult.Fail($"Last name cannot exceed {MaxSingleNamePartLength} characters.");
            }

            if (!NamePartRegex.IsMatch(trimmedLast))
            {
                return ValidationResult.Fail("Last name may only contain letters, hyphens, or apostrophes.");
            }

            if (ContainsProfanity(trimmedLast))
            {
                return ValidationResult.Fail("Last name contains prohibited or offensive language.");
            }
        }

        string combined = string.IsNullOrEmpty(trimmedLast) ? trimmedFirst : $"{trimmedFirst} {trimmedLast}";
        if (ContainsProfanity(combined))
        {
            return ValidationResult.Fail("Character name contains prohibited or offensive language.");
        }

        return ValidationResult.Ok();
    }

    /// <summary>
    /// Validates a complete character creation submission including first/last name, race, class,
    /// realm, stat bounds, and 100 CP budget rules.
    /// </summary>
    public ValidationResult ValidateCreation(
        string? firstName,
        string? lastName,
        int raceId,
        int classId,
        int realmId,
        PrimaryStatAllocation stats)
    {
        var nameCheck = ValidateCharacterNames(firstName, lastName);
        if (!nameCheck.IsValid)
        {
            return nameCheck;
        }

        var realm = GetRealm(realmId);
        if (realm is null)
        {
            return ValidationResult.Fail("Please select a valid realm.");
        }

        string combinedName = string.IsNullOrWhiteSpace(lastName)
            ? firstName!.Trim()
            : $"{firstName!.Trim()} {lastName.Trim()}";
        return ValidateCreation(combinedName, raceId, classId, stats);
    }

    /// <summary>
    /// Validates a complete character creation submission against name, race, class, stat bounds,
    /// and creation CP budget rules.
    /// </summary>
    public ValidationResult ValidateCreation(
        string? name,
        int raceId,
        int classId,
        PrimaryStatAllocation stats)
    {
        string trimmedName = (name ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(trimmedName))
        {
            return ValidationResult.Fail("Character name is required.");
        }

        if (trimmedName.Length < MinCharacterNameLength)
        {
            return ValidationResult.Fail($"Character name must be at least {MinCharacterNameLength} characters.");
        }

        if (trimmedName.Length > MaxCharacterNameLength)
        {
            return ValidationResult.Fail($"Character name cannot exceed {MaxCharacterNameLength} characters.");
        }

        if (ContainsProfanity(trimmedName))
        {
            return ValidationResult.Fail("Character name contains prohibited or offensive language.");
        }

        var race = GetRace(raceId);
        if (race is null)
        {
            return ValidationResult.Fail("Please select a valid playable race.");
        }

        var charClass = GetClass(classId);
        if (charClass is null)
        {
            return ValidationResult.Fail("Please select a valid playable class.");
        }

        foreach (var stat in AllStats)
        {
            int val = stats.Get(stat);
            int min = race.MinStats.Get(stat);
            int max = race.MaxStats.Get(stat);
            if (val < min || val > max)
            {
                return ValidationResult.Fail($"{stat} ({val}) must be between {min} and {max} for {race.Name}.");
            }
        }

        int spentCp = CalculateSpentCp(race, stats);
        if (spentCp < 0 || spentCp > race.BaseCp)
        {
            return ValidationResult.Fail($"Allocated {spentCp} CP exceeds {race.Name}'s creation pool of {race.BaseCp} CP.");
        }

        return ValidationResult.Ok();
    }

    /// <summary>
    /// Performs client-side pre-validation of an account email address, including profanity filtering
    /// on the email local-part (before <c>@</c>).
    /// </summary>
    public static ValidationResult ValidateEmail(string? email)
    {
        string trimmed = (email ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(trimmed) || !EmailRegex.IsMatch(trimmed))
        {
            return ValidationResult.Fail("A valid email address is required.");
        }

        int atIdx = trimmed.IndexOf('@');
        if (atIdx > 0 && ContainsProfanity(trimmed[..atIdx]))
        {
            return ValidationResult.Fail("Account email contains prohibited or offensive language.");
        }

        return ValidationResult.Ok();
    }

    /// <summary>
    /// Performs client-side pre-validation of an account password.
    /// </summary>
    public static ValidationResult ValidatePassword(string? password)
    {
        if (string.IsNullOrEmpty(password) || password.Length < MinPasswordLength)
        {
            return ValidationResult.Fail($"Password must be at least {MinPasswordLength} characters long.");
        }

        return ValidationResult.Ok();
    }

    /// <summary>
    /// Validates a phone number for 2FA registration (10 to 15 digits; supports +, spaces, dashes, parens).
    /// </summary>
    public static ValidationResult ValidatePhoneNumber(string? phoneNumber)
    {
        string trimmed = (phoneNumber ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(trimmed))
        {
            return ValidationResult.Fail("A valid phone number is required for 2FA authentication.");
        }

        int digits = 0;
        foreach (char ch in trimmed)
        {
            if (ch >= '0' && ch <= '9')
            {
                digits++;
            }
            else if (ch != '+' && ch != '-' && ch != ' ' && ch != '(' && ch != ')' && ch != '.')
            {
                return ValidationResult.Fail("Phone number contains invalid characters.");
            }
        }

        if (digits < MinPhoneDigits || digits > MaxPhoneDigits)
        {
            return ValidationResult.Fail($"Phone number must contain between {MinPhoneDigits} and {MaxPhoneDigits} digits.");
        }

        return ValidationResult.Ok();
    }

    /// <summary>
    /// Validates a 6-digit SMS/phone 2FA verification code.
    /// </summary>
    public static ValidationResult ValidatePhoneCode(string? phoneCode, bool required = false)
    {
        string trimmed = (phoneCode ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(trimmed))
        {
            return required
                ? ValidationResult.Fail("Enter the 6-digit phone verification code.")
                : ValidationResult.Ok();
        }

        if (trimmed.Length != PhoneCodeLength)
        {
            return ValidationResult.Fail($"Phone verification code must be exactly {PhoneCodeLength} digits.");
        }

        foreach (char ch in trimmed)
        {
            if (ch < '0' || ch > '9')
            {
                return ValidationResult.Fail("Phone verification code must contain only digits (0-9).");
            }
        }

        return ValidationResult.Ok();
    }

    /// <summary>
    /// Performs client-side pre-validation of a registration form submission including required phone number.
    /// </summary>
    public static ValidationResult ValidateRegistration(
        string? email,
        string? phoneNumber,
        string? displayName,
        string? password,
        string? confirmPassword)
    {
        var baseResult = ValidateRegistration(email, displayName, password, confirmPassword);
        if (!baseResult.IsValid)
        {
            return baseResult;
        }

        return ValidatePhoneNumber(phoneNumber);
    }

    /// <summary>
    /// Performs client-side pre-validation of a registration form submission.
    /// </summary>
    public static ValidationResult ValidateRegistration(
        string? email,
        string? displayName,
        string? password,
        string? confirmPassword)
    {
        var emailResult = ValidateEmail(email);
        if (!emailResult.IsValid)
        {
            return emailResult;
        }

        string trimmedDisplay = (displayName ?? string.Empty).Trim();
        if (trimmedDisplay.Length > MaxDisplayNameLength)
        {
            return ValidationResult.Fail($"Display name cannot exceed {MaxDisplayNameLength} characters.");
        }

        if (!string.IsNullOrEmpty(trimmedDisplay) && ContainsProfanity(trimmedDisplay))
        {
            return ValidationResult.Fail("Display name contains prohibited or offensive language.");
        }

        var passwordResult = ValidatePassword(password);
        if (!passwordResult.IsValid)
        {
            return passwordResult;
        }

        if (!string.Equals(password, confirmPassword, StringComparison.Ordinal))
        {
            return ValidationResult.Fail("Passwords do not match.");
        }

        return ValidationResult.Ok();
    }

    /// <summary>
    /// Validates a 6-digit TOTP two-factor authentication code format.
    /// When <paramref name="required"/> is <c>false</c>, an empty/whitespace value is accepted.
    /// </summary>
    public static ValidationResult ValidateTotpCode(string? totpCode, bool required = false)
    {
        string trimmed = (totpCode ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(trimmed))
        {
            return required
                ? ValidationResult.Fail("A 6-digit two-factor authentication code is required.")
                : ValidationResult.Ok();
        }

        if (trimmed.Length != TotpCodeLength)
        {
            return ValidationResult.Fail($"Two-factor code must be exactly {TotpCodeLength} digits.");
        }

        foreach (char ch in trimmed)
        {
            if (ch < '0' || ch > '9')
            {
                return ValidationResult.Fail("Two-factor code must contain only digits (0-9).");
            }
        }

        return ValidationResult.Ok();
    }

    /// <summary>
    /// Formats a character summary line for the character selection list (e.g. <c>holfgar - lvl 34 Human Warrior</c>).
    /// </summary>
    public string FormatCharacterRosterLabel(AccountCharacterSummaryProto character)
    {
        ArgumentNullException.ThrowIfNull(character);
        string raceName = GetRace(character.RaceId)?.Name ?? $"Race #{character.RaceId}";
        string className = GetClass(character.ClassId)?.Name ?? $"Class #{character.ClassId}";
        return $"{character.FullName} - lvl {character.Level} {raceName} {className}";
    }

    /// <summary>
    /// Partitions account characters into realm groups ordered by realm ID then realm name,
    /// preserving each character's original index in <paramref name="characters"/>.
    /// </summary>
    public IReadOnlyList<CharacterRealmGroup> PartitionCharactersByRealm(IReadOnlyList<AccountCharacterSummaryProto> characters)
    {
        ArgumentNullException.ThrowIfNull(characters);
        if (characters.Count == 0)
        {
            return Array.Empty<CharacterRealmGroup>();
        }

        var groups = new Dictionary<string, (int SortRealmId, string RealmName, List<CharacterRosterEntry> Entries)>(
            StringComparer.OrdinalIgnoreCase);

        for (int i = 0; i < characters.Count; i++)
        {
            var ch = characters[i];
            string realmName = !string.IsNullOrWhiteSpace(ch.RealmName)
                ? ch.RealmName.Trim()
                : (GetRealm(ch.RealmId)?.Name ?? "Silvermere");
            int sortRealmId = ch.RealmId > 0 ? ch.RealmId : int.MaxValue;

            if (!groups.TryGetValue(realmName, out var bucket))
            {
                bucket = (sortRealmId, realmName, new List<CharacterRosterEntry>());
                groups[realmName] = bucket;
            }
            else if (sortRealmId < bucket.SortRealmId)
            {
                bucket = (sortRealmId, bucket.RealmName, bucket.Entries);
                groups[realmName] = bucket;
            }

            bucket.Entries.Add(new CharacterRosterEntry(
                Index: i,
                Character: ch,
                DisplayText: FormatCharacterRosterLabel(ch)));
        }

        return groups.Values
            .OrderBy(g => g.SortRealmId)
            .ThenBy(g => g.RealmName, StringComparer.OrdinalIgnoreCase)
            .Select(g => new CharacterRealmGroup(
                RealmId: g.SortRealmId == int.MaxValue ? 0 : g.SortRealmId,
                RealmName: g.RealmName,
                Characters: g.Entries))
            .ToList();
    }
}

/// <summary>
/// Single formatted character entry within a realm partition on the character selection screen.
/// </summary>
public sealed record CharacterRosterEntry(
    int Index,
    AccountCharacterSummaryProto Character,
    string DisplayText);

/// <summary>
/// Realm partition containing all account characters belonging to that realm.
/// </summary>
public sealed record CharacterRealmGroup(
    int RealmId,
    string RealmName,
    IReadOnlyList<CharacterRosterEntry> Characters);
