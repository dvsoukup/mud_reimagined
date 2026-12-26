namespace MudReimagined.Features.Hub;

/// <summary>
/// Six-tier MajorMUD-style currency denominations scaled at 100:1 per tier (F-038.2).
/// </summary>
public enum CurrencyTier
{
    Copper = 0,
    Silver = 1,
    Gold = 2,
    Platinum = 3,
    Runic = 4,
    Iridium = 5,
}

/// <summary>
/// Decomposed 6-tier coin balance derived from a total copper value.
/// </summary>
public readonly record struct CurrencyBreakdown(
    long Iridium,
    long Runic,
    long Platinum,
    long Gold,
    long Silver,
    long Copper,
    long TotalCopper);

/// <summary>
/// Pure C# 6-tier currency decomposition and 100:1 conversion utilities (F-038.2).
/// </summary>
public static class CurrencyLogic
{
    /// <summary>Conversion ratio between adjacent currency tiers (100:1).</summary>
    public const long TierRatio = 100L;

    /// <summary>Copper value of 1 Copper coin.</summary>
    public const long CopperUnit = 1L;

    /// <summary>Copper value of 1 Silver coin (100 Copper).</summary>
    public const long SilverUnit = CopperUnit * TierRatio;

    /// <summary>Copper value of 1 Gold coin (100 Silver).</summary>
    public const long GoldUnit = SilverUnit * TierRatio;

    /// <summary>Copper value of 1 Platinum coin (100 Gold).</summary>
    public const long PlatinumUnit = GoldUnit * TierRatio;

    /// <summary>Copper value of 1 Runic coin (100 Platinum).</summary>
    public const long RunicUnit = PlatinumUnit * TierRatio;

    /// <summary>Copper value of 1 Iridium coin (100 Runic).</summary>
    public const long IridiumUnit = RunicUnit * TierRatio;

    /// <summary>Returns the copper value of a single coin of the given <paramref name="tier"/>.</summary>
    public static long CopperValueOf(CurrencyTier tier) => tier switch
    {
        CurrencyTier.Copper => CopperUnit,
        CurrencyTier.Silver => SilverUnit,
        CurrencyTier.Gold => GoldUnit,
        CurrencyTier.Platinum => PlatinumUnit,
        CurrencyTier.Runic => RunicUnit,
        CurrencyTier.Iridium => IridiumUnit,
        _ => CopperUnit,
    };

    /// <summary>Returns the canonical display name for a <see cref="CurrencyTier"/>.</summary>
    public static string DisplayNameOf(CurrencyTier tier) => tier switch
    {
        CurrencyTier.Copper => "Copper",
        CurrencyTier.Silver => "Silver",
        CurrencyTier.Gold => "Gold",
        CurrencyTier.Platinum => "Platinum",
        CurrencyTier.Runic => "Runic",
        CurrencyTier.Iridium => "Iridium",
        _ => "Copper",
    };

    /// <summary>Returns the lowercase MUD command token for a <see cref="CurrencyTier"/>.</summary>
    public static string CommandTokenOf(CurrencyTier tier) => DisplayNameOf(tier).ToLowerInvariant();

    /// <summary>Decomposes a total copper balance into the 6 currency tiers at 100:1.</summary>
    public static CurrencyBreakdown Decompose(long totalCopper)
    {
        long remaining = Math.Max(0L, totalCopper);

        long iridium = remaining / IridiumUnit;
        remaining %= IridiumUnit;

        long runic = remaining / RunicUnit;
        remaining %= RunicUnit;

        long platinum = remaining / PlatinumUnit;
        remaining %= PlatinumUnit;

        long gold = remaining / GoldUnit;
        remaining %= GoldUnit;

        long silver = remaining / SilverUnit;
        long copper = remaining % SilverUnit;

        return new CurrencyBreakdown(
            Iridium: iridium,
            Runic: runic,
            Platinum: platinum,
            Gold: gold,
            Silver: silver,
            Copper: copper,
            TotalCopper: Math.Max(0L, totalCopper));
    }

    /// <summary>
    /// Converts <paramref name="amount"/> from <paramref name="fromTier"/> to <paramref name="toTier"/>
    /// using exact 100:1 scaling.
    /// </summary>
    public static decimal Convert(decimal amount, CurrencyTier fromTier, CurrencyTier toTier)
    {
        if (amount <= 0m) return 0m;
        if (fromTier == toTier) return amount;

        decimal copperValue = amount * CopperValueOf(fromTier);
        return copperValue / CopperValueOf(toTier);
    }

    /// <summary>Formats a compact non-zero summary of a 6-tier currency breakdown.</summary>
    public static string FormatCompact(long totalCopper)
    {
        var b = Decompose(totalCopper);
        var parts = new List<string>(6);
        if (b.Iridium > 0) parts.Add($"{b.Iridium}i");
        if (b.Runic > 0) parts.Add($"{b.Runic}r");
        if (b.Platinum > 0) parts.Add($"{b.Platinum}p");
        if (b.Gold > 0) parts.Add($"{b.Gold}g");
        if (b.Silver > 0) parts.Add($"{b.Silver}s");
        if (b.Copper > 0 || parts.Count == 0) parts.Add($"{b.Copper}c");
        return string.Join(" ", parts);
    }
}
