namespace MudReimagined.Features.Hub;

/// <summary>
/// Input parameters for the MajorMUD-style melee Swing Calculator (F-038.4).
/// </summary>
public readonly record struct SwingCalculationInput(
    int WeaponWeight,
    int WeaponMinDamage,
    int WeaponMaxDamage,
    int Level,
    int Strength,
    int Agility,
    double EncumbrancePercent,
    int TargetArmorClass = 0);

/// <summary>
/// Computed output of the melee Swing Calculator for a 4-second combat round.
/// </summary>
public readonly record struct SwingCalculationResult(
    int EnergyPerSwing,
    int SwingsPerRound,
    double EstimatedHitChancePercent,
    double AverageDamagePerHit,
    double ExpectedDamagePerRound,
    double ExpectedDps);

/// <summary>
/// Input parameters for the Spells &amp; Casting Calculator (F-038.4).
/// </summary>
public readonly record struct CastingCalculationInput(
    int Intellect,
    int Willpower,
    int Level,
    int BaseManaCost,
    int SpellMinPower,
    int SpellMaxPower,
    int SpellDifficulty,
    int CurrentMana,
    int MaxMana,
    double ManaRegenPerRound = CombatCalculatorLogic.DefaultManaRegenPerRound);

/// <summary>
/// Computed output of the Spells &amp; Casting Calculator.
/// </summary>
public readonly record struct CastingCalculationResult(
    int EffectiveManaCost,
    double CastSuccessPercent,
    double FizzleChancePercent,
    int EstimatedMinEffect,
    int EstimatedMaxEffect,
    double ExpectedEffectPerCast,
    int SustainableCastsFromPool,
    bool IsManaSelfSustaining,
    double SustainabilityDurationSeconds);

/// <summary>
/// Snapshot of personal experience gain rate and time-to-level projections (F-030.2).
/// </summary>
public readonly record struct XpRateSnapshot(
    long SessionXpGained,
    TimeSpan SessionElapsed,
    double SessionXpPerHour,
    double RollingXpPerHour,
    long XpRemainingToNextLevel,
    TimeSpan? EstimatedTimeToNextLevel);

/// <summary>
/// Pure C# combat swing calculator and spell casting calculator formulas (F-038.4).
/// Contains no Godot dependencies so every formula is 100% unit-testable.
/// </summary>
public static class CombatCalculatorLogic
{
    /// <summary>Duration of one classic MUD combat round in seconds.</summary>
    public const double RoundDurationSeconds = 4.0;

    /// <summary>Total action energy available to a combatant each 4-second round.</summary>
    public const int RoundEnergyBudget = 1000;

    /// <summary>Baseline energy cost of a single melee swing before weapon/stat modifiers.</summary>
    public const int BaseSwingEnergy = 260;

    /// <summary>Minimum energy cost per swing (caps extreme speed builds).</summary>
    public const int MinSwingEnergy = 100;

    /// <summary>Maximum energy cost per swing (ensures at least one swing per round).</summary>
    public const int MaxSwingEnergy = 1000;

    /// <summary>Minimum number of swings per combat round.</summary>
    public const int MinSwingsPerRound = 1;

    /// <summary>Maximum number of swings per combat round.</summary>
    public const int MaxSwingsPerRound = 10;

    /// <summary>Neutral baseline stat value used for attribute bonus calculations.</summary>
    public const int NeutralStatBaseline = 50;

    /// <summary>Energy penalty added per unit of weapon weight.</summary>
    public const double EnergyPerWeaponWeight = 4.5;

    /// <summary>Energy reduction per point of agility above baseline.</summary>
    public const double AgilityEnergyReductionFactor = 2.2;

    /// <summary>Energy reduction per point of strength above baseline.</summary>
    public const double StrengthEnergyReductionFactor = 0.8;

    /// <summary>Encumbrance percentage threshold above which swing energy and accuracy degrade.</summary>
    public const double EncumbrancePenaltyThresholdPercent = 50.0;

    /// <summary>Energy added per percentage point of encumbrance above the penalty threshold.</summary>
    public const double EncumbranceEnergyPenaltyPerPercent = 3.0;

    /// <summary>Base melee hit chance percentage before stats, level, and target AC.</summary>
    public const double BaseHitChancePercent = 65.0;

    /// <summary>Hit chance percentage gained per character level.</summary>
    public const double HitChancePerLevel = 0.75;

    /// <summary>Hit chance percentage gained per point of agility above baseline.</summary>
    public const double HitChancePerAgilityDelta = 0.35;

    /// <summary>Hit chance percentage gained per point of strength above baseline.</summary>
    public const double HitChancePerStrengthDelta = 0.20;

    /// <summary>Hit chance percentage lost per point of target armor class.</summary>
    public const double HitChancePenaltyPerArmorClass = 0.45;

    /// <summary>Hit chance percentage lost per percentage point of encumbrance above threshold.</summary>
    public const double HitChancePenaltyPerEncumbrancePercent = 0.35;

    /// <summary>Minimum melee hit chance percentage.</summary>
    public const double MinHitChancePercent = 5.0;

    /// <summary>Maximum melee hit chance percentage.</summary>
    public const double MaxHitChancePercent = 95.0;

    /// <summary>Bonus melee damage per point of strength above baseline.</summary>
    public const double StrengthDamageBonusFactor = 0.25;

    /// <summary>Default mana regenerated per 4-second round when estimating casting sustainability.</summary>
    public const double DefaultManaRegenPerRound = 4.0;

    /// <summary>Base spell cast success percentage before stat/level/difficulty modifiers.</summary>
    public const double BaseCastSuccessPercent = 72.0;

    /// <summary>Cast success percentage gained per point of intellect above baseline.</summary>
    public const double CastSuccessPerIntellectDelta = 0.45;

    /// <summary>Cast success percentage gained per point of willpower above baseline.</summary>
    public const double CastSuccessPerWillpowerDelta = 0.30;

    /// <summary>Cast success percentage gained per character level.</summary>
    public const double CastSuccessPerLevel = 0.80;

    /// <summary>Cast success percentage lost per point of spell difficulty.</summary>
    public const double CastSuccessPenaltyPerDifficulty = 1.15;

    /// <summary>Minimum spell cast success percentage.</summary>
    public const double MinCastSuccessPercent = 5.0;

    /// <summary>Maximum spell cast success percentage.</summary>
    public const double MaxCastSuccessPercent = 99.0;

    /// <summary>Spell power scaling multiplier per point of intellect above baseline.</summary>
    public const double SpellPowerIntellectScale = 0.008;

    /// <summary>Spell power scaling multiplier per point of willpower above baseline.</summary>
    public const double SpellPowerWillpowerScale = 0.005;

    /// <summary>Spell power scaling multiplier per character level.</summary>
    public const double SpellPowerLevelScale = 0.015;

    /// <summary>Minimum spell power multiplier floor so low stats never invert spell output.</summary>
    public const double MinSpellPowerMultiplier = 0.50;

    /// <summary>
    /// Computes melee energy per swing, swings per 4-second round (1,000 energy budget),
    /// estimated hit chance, and expected DPS.
    /// </summary>
    public static SwingCalculationResult CalculateSwing(SwingCalculationInput input)
    {
        int clampedWeight = Math.Max(0, input.WeaponWeight);
        int clampedLevel = Math.Max(1, input.Level);
        double clampedEncumbrance = Math.Clamp(input.EncumbrancePercent, 0.0, 200.0);
        int minDmg = Math.Max(0, Math.Min(input.WeaponMinDamage, input.WeaponMaxDamage));
        int maxDmg = Math.Max(minDmg, Math.Max(input.WeaponMinDamage, input.WeaponMaxDamage));

        double excessEncumbrance = Math.Max(0.0, clampedEncumbrance - EncumbrancePenaltyThresholdPercent);

        double rawEnergy = BaseSwingEnergy
            + (clampedWeight * EnergyPerWeaponWeight)
            - ((input.Agility - NeutralStatBaseline) * AgilityEnergyReductionFactor)
            - ((input.Strength - NeutralStatBaseline) * StrengthEnergyReductionFactor)
            + (excessEncumbrance * EncumbranceEnergyPenaltyPerPercent);

        int energyPerSwing = Math.Clamp((int)Math.Round(rawEnergy), MinSwingEnergy, MaxSwingEnergy);
        int swingsPerRound = Math.Clamp(RoundEnergyBudget / energyPerSwing, MinSwingsPerRound, MaxSwingsPerRound);

        double rawHitChance = BaseHitChancePercent
            + (clampedLevel * HitChancePerLevel)
            + ((input.Agility - NeutralStatBaseline) * HitChancePerAgilityDelta)
            + ((input.Strength - NeutralStatBaseline) * HitChancePerStrengthDelta)
            - (Math.Max(0, input.TargetArmorClass) * HitChancePenaltyPerArmorClass)
            - (excessEncumbrance * HitChancePenaltyPerEncumbrancePercent);

        double hitChance = Math.Clamp(Math.Round(rawHitChance, 1), MinHitChancePercent, MaxHitChancePercent);

        double baseWeaponAvg = (minDmg + maxDmg) / 2.0;
        double strBonus = Math.Max(0.0, (input.Strength - NeutralStatBaseline) * StrengthDamageBonusFactor);
        double avgDamagePerHit = Math.Round(baseWeaponAvg + strBonus, 2);

        double expectedDamagePerRound = Math.Round(swingsPerRound * (hitChance / 100.0) * avgDamagePerHit, 2);
        double expectedDps = Math.Round(expectedDamagePerRound / RoundDurationSeconds, 2);

        return new SwingCalculationResult(
            EnergyPerSwing: energyPerSwing,
            SwingsPerRound: swingsPerRound,
            EstimatedHitChancePercent: hitChance,
            AverageDamagePerHit: avgDamagePerHit,
            ExpectedDamagePerRound: expectedDamagePerRound,
            ExpectedDps: expectedDps);
    }

    /// <summary>
    /// Computes effective mana cost, cast success and fizzle percentages, estimated spell
    /// damage/heal range, and mana pool sustainability.
    /// </summary>
    public static CastingCalculationResult CalculateCasting(CastingCalculationInput input)
    {
        int clampedLevel = Math.Max(1, input.Level);
        int effectiveManaCost = Math.Max(1, input.BaseManaCost);
        int minPower = Math.Max(0, Math.Min(input.SpellMinPower, input.SpellMaxPower));
        int maxPower = Math.Max(minPower, Math.Max(input.SpellMinPower, input.SpellMaxPower));
        int currentMana = Math.Max(0, input.CurrentMana);
        double manaRegen = Math.Max(0.0, input.ManaRegenPerRound);

        double rawSuccess = BaseCastSuccessPercent
            + ((input.Intellect - NeutralStatBaseline) * CastSuccessPerIntellectDelta)
            + ((input.Willpower - NeutralStatBaseline) * CastSuccessPerWillpowerDelta)
            + (clampedLevel * CastSuccessPerLevel)
            - (Math.Max(0, input.SpellDifficulty) * CastSuccessPenaltyPerDifficulty);

        double castSuccess = Math.Clamp(Math.Round(rawSuccess, 1), MinCastSuccessPercent, MaxCastSuccessPercent);
        double fizzleChance = Math.Round(100.0 - castSuccess, 1);

        double powerMultiplier = Math.Max(
            MinSpellPowerMultiplier,
            1.0
            + ((input.Intellect - NeutralStatBaseline) * SpellPowerIntellectScale)
            + ((input.Willpower - NeutralStatBaseline) * SpellPowerWillpowerScale)
            + ((clampedLevel - 1) * SpellPowerLevelScale));

        int estMin = (int)Math.Round(minPower * powerMultiplier);
        int estMax = Math.Max(estMin, (int)Math.Round(maxPower * powerMultiplier));
        double expectedEffect = Math.Round(((estMin + estMax) / 2.0) * (castSuccess / 100.0), 2);

        int castsFromPool = currentMana / effectiveManaCost;
        double netDrainPerRound = effectiveManaCost - manaRegen;
        bool selfSustaining = netDrainPerRound <= 0.0;
        double sustainabilitySeconds = selfSustaining
            ? double.PositiveInfinity
            : Math.Round((currentMana / netDrainPerRound) * RoundDurationSeconds, 1);

        return new CastingCalculationResult(
            EffectiveManaCost: effectiveManaCost,
            CastSuccessPercent: castSuccess,
            FizzleChancePercent: fizzleChance,
            EstimatedMinEffect: estMin,
            EstimatedMaxEffect: estMax,
            ExpectedEffectPerCast: expectedEffect,
            SustainableCastsFromPool: castsFromPool,
            IsManaSelfSustaining: selfSustaining,
            SustainabilityDurationSeconds: sustainabilitySeconds);
    }
}

/// <summary>
/// Tracks personal session and rolling XP-per-hour rates and estimates time to next level (F-030.2).
/// Uses an injectable clock delegate for deterministic unit testing.
/// </summary>
public sealed class XpRateTracker
{
    /// <summary>Default rolling window duration used for recent XP/hr calculation.</summary>
    public static readonly TimeSpan DefaultRollingWindow = TimeSpan.FromMinutes(15);

    private const double SecondsPerHour = 3600.0;
    private const double MinElapsedSecondsForRate = 1.0;

    private readonly TimeSpan _rollingWindow;
    private readonly Func<DateTimeOffset> _clock;
    private readonly Queue<(DateTimeOffset Timestamp, long DeltaXp)> _rollingSamples = new();

    private bool _initialized;
    private DateTimeOffset _sessionStart;
    private long _lastObservedTotalXp;
    private long _sessionXpGained;
    private long _rollingXpSum;

    /// <summary>
    /// Creates an <see cref="XpRateTracker"/> with optional rolling window duration and clock provider.
    /// </summary>
    public XpRateTracker(TimeSpan? rollingWindow = null, Func<DateTimeOffset>? clock = null)
    {
        _rollingWindow = rollingWindow ?? DefaultRollingWindow;
        _clock = clock ?? (() => DateTimeOffset.UtcNow);
    }

    /// <summary>Resets session baseline and clears rolling samples.</summary>
    public void Reset(long currentTotalXp, DateTimeOffset? now = null)
    {
        var timestamp = now ?? _clock();
        _initialized = true;
        _sessionStart = timestamp;
        _lastObservedTotalXp = Math.Max(0L, currentTotalXp);
        _sessionXpGained = 0L;
        _rollingXpSum = 0L;
        _rollingSamples.Clear();
    }

    /// <summary>
    /// Records the latest total character XP and returns an updated <see cref="XpRateSnapshot"/>.
    /// The first call initializes the session baseline without counting historical XP as gained.
    /// </summary>
    public XpRateSnapshot RecordXp(long currentTotalXp, long nextLevelXp, DateTimeOffset? now = null)
    {
        var timestamp = now ?? _clock();
        long sanitizedXp = Math.Max(0L, currentTotalXp);

        if (!_initialized)
        {
            Reset(sanitizedXp, timestamp);
            return GetSnapshot(sanitizedXp, nextLevelXp, timestamp);
        }

        if (sanitizedXp > _lastObservedTotalXp)
        {
            long delta = sanitizedXp - _lastObservedTotalXp;
            _sessionXpGained += delta;
            _rollingSamples.Enqueue((timestamp, delta));
            _rollingXpSum += delta;
        }

        _lastObservedTotalXp = sanitizedXp;
        PruneExpiredSamples(timestamp);
        return GetSnapshot(sanitizedXp, nextLevelXp, timestamp);
    }

    /// <summary>
    /// Computes the current session XP/hr, rolling XP/hr, and estimated time to next level.
    /// </summary>
    public XpRateSnapshot GetSnapshot(long currentTotalXp, long nextLevelXp, DateTimeOffset? now = null)
    {
        var timestamp = now ?? _clock();
        if (!_initialized)
        {
            Reset(currentTotalXp, timestamp);
        }

        PruneExpiredSamples(timestamp);

        TimeSpan elapsed = timestamp > _sessionStart ? timestamp - _sessionStart : TimeSpan.Zero;
        double sessionXpPerHour = elapsed.TotalSeconds >= MinElapsedSecondsForRate && _sessionXpGained > 0
            ? Math.Round((_sessionXpGained / elapsed.TotalSeconds) * SecondsPerHour, 1)
            : 0.0;

        double rollingWindowSeconds = Math.Min(elapsed.TotalSeconds, _rollingWindow.TotalSeconds);
        double rollingXpPerHour = rollingWindowSeconds >= MinElapsedSecondsForRate && _rollingXpSum > 0
            ? Math.Round((_rollingXpSum / rollingWindowSeconds) * SecondsPerHour, 1)
            : 0.0;

        long remaining = Math.Max(0L, nextLevelXp - Math.Max(0L, currentTotalXp));
        double effectiveRate = rollingXpPerHour > 0.0 ? rollingXpPerHour : sessionXpPerHour;
        TimeSpan? eta = remaining > 0 && effectiveRate > 0.0
            ? TimeSpan.FromHours(remaining / effectiveRate)
            : null;

        return new XpRateSnapshot(
            SessionXpGained: _sessionXpGained,
            SessionElapsed: elapsed,
            SessionXpPerHour: sessionXpPerHour,
            RollingXpPerHour: rollingXpPerHour,
            XpRemainingToNextLevel: remaining,
            EstimatedTimeToNextLevel: eta);
    }

    /// <summary>Formats a nullable time-to-level duration as a compact readable string.</summary>
    public static string FormatDuration(TimeSpan? duration)
    {
        if (duration is null) return "--";
        if (duration.Value.TotalDays >= 1.0)
        {
            return $"{(int)duration.Value.TotalDays}d {duration.Value.Hours}h";
        }
        if (duration.Value.TotalHours >= 1.0)
        {
            return $"{(int)duration.Value.TotalHours}h {duration.Value.Minutes}m";
        }
        if (duration.Value.TotalMinutes >= 1.0)
        {
            return $"{duration.Value.Minutes}m {duration.Value.Seconds}s";
        }
        return $"{Math.Max(1, duration.Value.Seconds)}s";
    }

    private void PruneExpiredSamples(DateTimeOffset now)
    {
        DateTimeOffset cutoff = now - _rollingWindow;
        while (_rollingSamples.Count > 0 && _rollingSamples.Peek().Timestamp < cutoff)
        {
            var expired = _rollingSamples.Dequeue();
            _rollingXpSum = Math.Max(0L, _rollingXpSum - expired.DeltaXp);
        }
    }
}
