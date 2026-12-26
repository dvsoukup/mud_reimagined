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
    public const int MinCharacterNameLength = 2;
    public const int MaxCharacterNameLength = 24;
    public const int MaxDisplayNameLength = 32;
    public const int DefaultStatStep = 1;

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
    /// Canonical 11 playable races matching the server's <c>InMemoryCharacterCatalogRepository</c>.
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
            BaseCp: 40),
        new PlayableRaceDefinition(
            Id: RaceIdElf,
            Name: "Elf",
            MinStats: new PrimaryStatAllocation(35, 55, 50, 55, 35, 55),
            MaxStats: new PrimaryStatAllocation(85, 115, 105, 115, 85, 115),
            HpPerLevel: -1,
            ExpTablePercent: 15,
            BaseCp: 35,
            HasRaceStealth: true,
            NightVision: 80),
        new PlayableRaceDefinition(
            Id: RaceIdHalfElf,
            Name: "Half-Elf",
            MinStats: new PrimaryStatAllocation(40, 50, 45, 50, 40, 50),
            MaxStats: new PrimaryStatAllocation(95, 110, 100, 110, 95, 110),
            HpPerLevel: 0,
            ExpTablePercent: 10,
            BaseCp: 38,
            NightVision: 50),
        new PlayableRaceDefinition(
            Id: RaceIdOrc,
            Name: "Orc",
            MinStats: new PrimaryStatAllocation(65, 25, 30, 40, 60, 20),
            MaxStats: new PrimaryStatAllocation(125, 75, 80, 90, 120, 65),
            HpPerLevel: 2,
            ExpTablePercent: 15,
            BaseCp: 32,
            NaturalAc: 1,
            NightVision: 80),
        new PlayableRaceDefinition(
            Id: RaceIdOgre,
            Name: "Ogre",
            MinStats: new PrimaryStatAllocation(75, 20, 25, 25, 70, 15),
            MaxStats: new PrimaryStatAllocation(135, 65, 70, 75, 130, 60),
            HpPerLevel: 4,
            ExpTablePercent: 25,
            BaseCp: 28,
            NaturalAc: 3),
        new PlayableRaceDefinition(
            Id: RaceIdNightElf,
            Name: "Night-Elf",
            MinStats: new PrimaryStatAllocation(40, 60, 55, 60, 35, 35),
            MaxStats: new PrimaryStatAllocation(90, 120, 110, 120, 85, 90),
            HpPerLevel: -1,
            ExpTablePercent: 25,
            BaseCp: 30,
            HasRaceStealth: true,
            NightVision: 140),
        new PlayableRaceDefinition(
            Id: RaceIdGnome,
            Name: "Gnome",
            MinStats: new PrimaryStatAllocation(30, 60, 55, 50, 40, 45),
            MaxStats: new PrimaryStatAllocation(80, 120, 115, 100, 90, 95),
            HpPerLevel: -1,
            ExpTablePercent: 10,
            BaseCp: 35,
            NightVision: 80),
        new PlayableRaceDefinition(
            Id: RaceIdDwarf,
            Name: "Dwarf",
            MinStats: new PrimaryStatAllocation(55, 35, 50, 35, 60, 35),
            MaxStats: new PrimaryStatAllocation(110, 85, 105, 85, 120, 85),
            HpPerLevel: 2,
            ExpTablePercent: 10,
            BaseCp: 35,
            NaturalAc: 2,
            NightVision: 100),
        new PlayableRaceDefinition(
            Id: RaceIdGauntOne,
            Name: "Gaunt-One",
            MinStats: new PrimaryStatAllocation(35, 65, 60, 45, 30, 30),
            MaxStats: new PrimaryStatAllocation(85, 125, 120, 95, 80, 80),
            HpPerLevel: -1,
            ExpTablePercent: 25,
            BaseCp: 32,
            NightVision: 100),
        new PlayableRaceDefinition(
            Id: RaceIdNekojin,
            Name: "Nekojin",
            MinStats: new PrimaryStatAllocation(40, 45, 40, 65, 40, 50),
            MaxStats: new PrimaryStatAllocation(95, 100, 95, 125, 90, 105),
            HpPerLevel: 0,
            ExpTablePercent: 15,
            BaseCp: 34,
            HasRaceStealth: true,
            NightVision: 100),
        new PlayableRaceDefinition(
            Id: RaceIdHalfOrc,
            Name: "Half-Orc",
            MinStats: new PrimaryStatAllocation(60, 30, 35, 45, 55, 25),
            MaxStats: new PrimaryStatAllocation(120, 80, 85, 95, 115, 75),
            HpPerLevel: 2,
            ExpTablePercent: 10,
            BaseCp: 35,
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

    private List<PlayableRaceDefinition> _races;
    private List<PlayableClassDefinition> _classes;

    /// <summary>
    /// Initializes character creation logic with the default 11 races and 9 starter classes.
    /// </summary>
    public CharacterCreationLogic()
    {
        _races = new List<PlayableRaceDefinition>(DefaultRaces);
        _classes = new List<PlayableClassDefinition>(DefaultClasses);
    }

    /// <summary>All currently loaded playable races.</summary>
    public IReadOnlyList<PlayableRaceDefinition> Races => _races;

    /// <summary>All currently loaded playable classes.</summary>
    public IReadOnlyList<PlayableClassDefinition> Classes => _classes;

    /// <summary>
    /// Hydrates the race and class catalog from a live server <see cref="CharacterCreationCatalogResponse"/>.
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
    }

    /// <summary>Looks up a playable race by its numeric identifier.</summary>
    public PlayableRaceDefinition? GetRace(int raceId) => _races.FirstOrDefault(r => r.Id == raceId);

    /// <summary>Looks up a playable class by its numeric identifier.</summary>
    public PlayableClassDefinition? GetClass(int classId) => _classes.FirstOrDefault(c => c.Id == classId);

    /// <summary>
    /// Computes how many creation CP points have been allocated above <paramref name="race"/>'s minimums.
    /// </summary>
    public int CalculateSpentCp(PlayableRaceDefinition race, PrimaryStatAllocation stats)
    {
        return (stats.Strength - race.MinStats.Strength)
            + (stats.Intellect - race.MinStats.Intellect)
            + (stats.Willpower - race.MinStats.Willpower)
            + (stats.Agility - race.MinStats.Agility)
            + (stats.Health - race.MinStats.Health)
            + (stats.Charm - race.MinStats.Charm);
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
    /// racial maximum bounds and remaining creation CP budget.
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
        int maxValue = race.MaxStats.Get(stat);

        if (remainingCp < step || currentValue + step > maxValue)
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
            var eligible = new List<PrimaryStatKind>(AllStats.Count);
            foreach (var stat in AllStats)
            {
                if (current.Get(stat) < race.MaxStats.Get(stat))
                {
                    eligible.Add(stat);
                }
            }

            if (eligible.Count == 0)
            {
                break;
            }

            var chosen = eligible[random.Next(eligible.Count)];
            current = current.With(chosen, current.Get(chosen) + 1);
            remaining--;
        }

        return current;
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
    /// Performs client-side pre-validation of an account email address.
    /// </summary>
    public static ValidationResult ValidateEmail(string? email)
    {
        string trimmed = (email ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(trimmed) || !EmailRegex.IsMatch(trimmed))
        {
            return ValidationResult.Fail("A valid email address is required.");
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
}
