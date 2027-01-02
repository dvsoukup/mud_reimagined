using MudReimagined.Protocol;

namespace MudReimagined.Features.Automation;

/// <summary>
/// Sustainability verdict comparing required buff mana burn against the caster's mana regen tick rate.
/// </summary>
public enum BuffSustainabilityStatus
{
    /// <summary>No party buffs are currently configured.</summary>
    None = 0,

    /// <summary>Current mana regen comfortably sustains all configured party buffs with surplus.</summary>
    Sustainable = 1,

    /// <summary>Current mana regen barely sustains all configured party buffs (within 15% margin).</summary>
    Tight = 2,

    /// <summary>Current mana regen is insufficient to reliably sustain all configured party buffs.</summary>
    Unsustainable = 3,
}

/// <summary>
/// Input metadata for a single party buff spell evaluated by <see cref="PartyBuffSustainabilityCalculator"/>.
/// </summary>
public readonly record struct PartyBuffSpellInfo(
    string ShortName,
    string Name,
    int ManaCost,
    int BaseDurationSeconds,
    bool IsPartyWide,
    int MinLevel = 1,
    int LevelCap = 30)
{
    /// <summary>Builds a <see cref="PartyBuffSpellInfo"/> from a Protobuf <see cref="SpellSummaryProto"/>.</summary>
    public static PartyBuffSpellInfo FromProto(SpellSummaryProto proto) => new(
        ShortName: proto.ShortName ?? string.Empty,
        Name: proto.Name ?? string.Empty,
        ManaCost: Math.Max(0, proto.ManaCost),
        BaseDurationSeconds: proto.DurationSeconds > 0
            ? proto.DurationSeconds
            : PartyBuffSustainabilityCalculator.FallbackBuffDurationSeconds,
        IsPartyWide: proto.IsPartyWide,
        MinLevel: Math.Max(1, proto.MinLevel),
        LevelCap: proto.LevelCap > 0 ? proto.LevelCap : 30);
}

/// <summary>
/// Per-spell mana burn breakdown for a single configured party buff.
/// </summary>
public readonly record struct PartyBuffSpellBreakdown(
    string ShortName,
    string Name,
    bool IsPartyWide,
    int ManaCost,
    int EffectiveDurationSeconds,
    int TargetsPerCycle,
    int ManaPerFullCycle,
    double ManaPerRegenTick,
    double ManaPerMinute,
    bool MeetsLevelRequirement);

/// <summary>
/// Aggregate mana sustainability report for all configured party buffs at a given caster level,
/// mana regen tick rate, and party size.
/// </summary>
public sealed class PartyBuffSustainabilityReport
{
    public int CasterLevel { get; init; }
    public int PartySize { get; init; }
    public double RegenTickIntervalSeconds { get; init; }
    public int CurrentRegenPerTick { get; init; }
    public double ExactRequiredRegenPerTick { get; init; }
    public int MinimumReliableRegenPerTick { get; init; }
    public double TotalManaPerMinute { get; init; }
    public double SurplusOrDeficitPerTick { get; init; }
    public int MaxSustainablePartySize { get; init; }
    public BuffSustainabilityStatus Status { get; init; }
    public IReadOnlyList<PartyBuffSpellBreakdown> SpellBreakdowns { get; init; } = Array.Empty<PartyBuffSpellBreakdown>();
}

/// <summary>
/// Pure C# calculator that computes per-spell and aggregate mana regen tick rates required to
/// reliably sustain configured party buffs based on caster level, spell duration, mana cost,
/// party size, and server slow-tick mana regeneration cadence (30s per tick).
/// </summary>
public static class PartyBuffSustainabilityCalculator
{
    /// <summary>Authoritative server slow-tick interval in seconds (matches WorldTickEngine 30s slow tick).</summary>
    public const double DefaultRegenTickIntervalSeconds = 30.0;

    /// <summary>Minimum buff duration enforced by the server (10 medium ticks * 3s = 30s).</summary>
    public const int MinimumBuffDurationSeconds = 30;

    /// <summary>Fallback duration used if a spell summary has no duration populated.</summary>
    public const int FallbackBuffDurationSeconds = 120;

    /// <summary>
    /// Computes effective buff duration in seconds for a caster at <paramref name="casterLevel"/>.
    /// Uses the server's authoritative base duration (clamped to at least 30s) and ensures
    /// non-zero positive duration for sustainability math.
    /// </summary>
    public static int CalculateEffectiveDurationSeconds(PartyBuffSpellInfo spell, int casterLevel)
    {
        int baseSec = spell.BaseDurationSeconds > 0
            ? spell.BaseDurationSeconds
            : FallbackBuffDurationSeconds;
        return Math.Max(MinimumBuffDurationSeconds, baseSec);
    }

    /// <summary>
    /// Evaluates total mana cost per regen tick and minimum required regen tick rate for the given
    /// party buff spells, caster level, current regen rate, and party size.
    /// </summary>
    public static PartyBuffSustainabilityReport Evaluate(
        IEnumerable<PartyBuffSpellInfo> selectedBuffs,
        int casterLevel,
        int currentRegenPerTick,
        int partySize,
        bool includeSelf = true,
        double regenTickIntervalSeconds = DefaultRegenTickIntervalSeconds)
    {
        int clampedLevel = Math.Max(1, casterLevel);
        int clampedPartySize = Math.Clamp(partySize, 1, 10);
        int clampedRegen = Math.Max(0, currentRegenPerTick);
        double tickSec = regenTickIntervalSeconds > 0 ? regenTickIntervalSeconds : DefaultRegenTickIntervalSeconds;

        var breakdowns = new List<PartyBuffSpellBreakdown>();
        double totalPerTick = 0.0;
        double totalPerMinute = 0.0;
        double singleTargetCostPerMemberPerTick = 0.0;
        double partyWideCostPerTick = 0.0;

        foreach (var spell in selectedBuffs)
        {
            int durationSec = CalculateEffectiveDurationSeconds(spell, clampedLevel);
            int targets = spell.IsPartyWide
                ? 1
                : (includeSelf ? clampedPartySize : Math.Max(1, clampedPartySize - 1));
            int manaPerCycle = spell.ManaCost * targets;
            double manaPerTick = manaPerCycle * (tickSec / durationSec);
            double manaPerMin = manaPerCycle * (60.0 / durationSec);

            totalPerTick += manaPerTick;
            totalPerMinute += manaPerMin;

            if (spell.IsPartyWide)
            {
                partyWideCostPerTick += spell.ManaCost * (tickSec / durationSec);
            }
            else
            {
                singleTargetCostPerMemberPerTick += spell.ManaCost * (tickSec / durationSec);
            }

            breakdowns.Add(new PartyBuffSpellBreakdown(
                ShortName: spell.ShortName,
                Name: spell.Name,
                IsPartyWide: spell.IsPartyWide,
                ManaCost: spell.ManaCost,
                EffectiveDurationSeconds: durationSec,
                TargetsPerCycle: targets,
                ManaPerFullCycle: manaPerCycle,
                ManaPerRegenTick: manaPerTick,
                ManaPerMinute: manaPerMin,
                MeetsLevelRequirement: clampedLevel >= spell.MinLevel));
        }

        if (breakdowns.Count == 0)
        {
            return new PartyBuffSustainabilityReport
            {
                CasterLevel = clampedLevel,
                PartySize = clampedPartySize,
                RegenTickIntervalSeconds = tickSec,
                CurrentRegenPerTick = clampedRegen,
                ExactRequiredRegenPerTick = 0.0,
                MinimumReliableRegenPerTick = 0,
                TotalManaPerMinute = 0.0,
                SurplusOrDeficitPerTick = clampedRegen,
                MaxSustainablePartySize = 10,
                Status = BuffSustainabilityStatus.None,
                SpellBreakdowns = breakdowns,
            };
        }

        // Minimum integer regen tick rate needed to reliably sustain all buffs without net mana drain.
        int minReliableRegen = (int)Math.Ceiling(totalPerTick - 1e-9);
        double surplus = clampedRegen - totalPerTick;

        BuffSustainabilityStatus status;
        if (clampedRegen < totalPerTick - 1e-9)
        {
            status = BuffSustainabilityStatus.Unsustainable;
        }
        else if (totalPerTick > 0 && clampedRegen < totalPerTick * 1.15)
        {
            status = BuffSustainabilityStatus.Tight;
        }
        else
        {
            status = BuffSustainabilityStatus.Sustainable;
        }

        int maxParty = ComputeMaxSustainablePartySize(
            clampedRegen,
            partyWideCostPerTick,
            singleTargetCostPerMemberPerTick,
            includeSelf);

        return new PartyBuffSustainabilityReport
        {
            CasterLevel = clampedLevel,
            PartySize = clampedPartySize,
            RegenTickIntervalSeconds = tickSec,
            CurrentRegenPerTick = clampedRegen,
            ExactRequiredRegenPerTick = totalPerTick,
            MinimumReliableRegenPerTick = minReliableRegen,
            TotalManaPerMinute = totalPerMinute,
            SurplusOrDeficitPerTick = surplus,
            MaxSustainablePartySize = maxParty,
            Status = status,
            SpellBreakdowns = breakdowns,
        };
    }

    /// <summary>Formats a duration in seconds as e.g. <c>2m 30s</c> or <c>45s</c>.</summary>
    public static string FormatDuration(int totalSeconds)
    {
        if (totalSeconds <= 0) return "0s";
        int mins = totalSeconds / 60;
        int secs = totalSeconds % 60;
        if (mins == 0) return $"{secs}s";
        return secs == 0 ? $"{mins}m" : $"{mins}m {secs}s";
    }

    private static int ComputeMaxSustainablePartySize(
        int currentRegen,
        double partyWideCostPerTick,
        double singleTargetCostPerMemberPerTick,
        bool includeSelf)
    {
        double remainingRegen = currentRegen - partyWideCostPerTick;
        if (remainingRegen < -1e-9) return 0;
        if (singleTargetCostPerMemberPerTick <= 1e-9) return 10;

        int sustainableTargets = (int)Math.Floor((remainingRegen + 1e-9) / singleTargetCostPerMemberPerTick);
        int maxParty = includeSelf ? sustainableTargets : sustainableTargets + 1;
        return Math.Clamp(maxParty, 0, 10);
    }
}
