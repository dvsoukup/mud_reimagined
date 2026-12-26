using MudReimagined.Features.Hub;
using Xunit;

namespace MudReimagined.Client.Tests.Features.Hub;

/// <summary>
/// Unit tests for Swing Calculator, Casting Calculator, Personal XP/hr Tracker,
/// and 6-tier 100:1 Currency Logic (F-038.2, F-038.4, F-030.2).
/// </summary>
public sealed class CombatCalculatorLogicTests
{
    [Fact]
    public void CalculateSwing_ComputesEnergySwingsPerRoundAndExpectedDps()
    {
        var input = new SwingCalculationInput(
            WeaponWeight: 10,
            WeaponMinDamage: 10,
            WeaponMaxDamage: 20,
            Level: 10,
            Strength: 60,
            Agility: 60,
            EncumbrancePercent: 20.0,
            TargetArmorClass: 10);

        var result = CombatCalculatorLogic.CalculateSwing(input);

        // Energy = 260 + 45 - 22 - 8 = 275 => 1000 / 275 = 3 swings per 4s round
        Assert.Equal(275, result.EnergyPerSwing);
        Assert.Equal(3, result.SwingsPerRound);
        Assert.InRange(result.EstimatedHitChancePercent, 50.0, 95.0);
        Assert.Equal(17.5, result.AverageDamagePerHit, precision: 2);
        Assert.Equal(
            Math.Round(result.ExpectedDamagePerRound / CombatCalculatorLogic.RoundDurationSeconds, 2),
            result.ExpectedDps,
            precision: 2);
    }

    [Fact]
    public void CalculateSwing_LighterWeaponAndHigherAgilityIncreaseSwingsPerRound()
    {
        var slowBuild = CombatCalculatorLogic.CalculateSwing(new SwingCalculationInput(
            WeaponWeight: 40,
            WeaponMinDamage: 15,
            WeaponMaxDamage: 25,
            Level: 15,
            Strength: 50,
            Agility: 35,
            EncumbrancePercent: 10.0));

        var fastBuild = CombatCalculatorLogic.CalculateSwing(new SwingCalculationInput(
            WeaponWeight: 4,
            WeaponMinDamage: 15,
            WeaponMaxDamage: 25,
            Level: 15,
            Strength: 50,
            Agility: 90,
            EncumbrancePercent: 10.0));

        Assert.True(fastBuild.EnergyPerSwing < slowBuild.EnergyPerSwing);
        Assert.True(fastBuild.SwingsPerRound > slowBuild.SwingsPerRound);
        Assert.True(fastBuild.ExpectedDps > slowBuild.ExpectedDps);
    }

    [Fact]
    public void CalculateSwing_HeavyEncumbranceIncreasesSwingEnergyAndReducesHitChance()
    {
        var unencumbered = CombatCalculatorLogic.CalculateSwing(new SwingCalculationInput(
            WeaponWeight: 12,
            WeaponMinDamage: 8,
            WeaponMaxDamage: 16,
            Level: 10,
            Strength: 55,
            Agility: 55,
            EncumbrancePercent: 30.0));

        var heavyEncumbered = CombatCalculatorLogic.CalculateSwing(new SwingCalculationInput(
            WeaponWeight: 12,
            WeaponMinDamage: 8,
            WeaponMaxDamage: 16,
            Level: 10,
            Strength: 55,
            Agility: 55,
            EncumbrancePercent: 100.0));

        Assert.True(heavyEncumbered.EnergyPerSwing > unencumbered.EnergyPerSwing);
        Assert.True(heavyEncumbered.EstimatedHitChancePercent < unencumbered.EstimatedHitChancePercent);
    }

    [Fact]
    public void CalculateCasting_ComputesSuccessFizzleRangeAndSustainability()
    {
        var result = CombatCalculatorLogic.CalculateCasting(new CastingCalculationInput(
            Intellect: 75,
            Willpower: 65,
            Level: 12,
            BaseManaCost: 14,
            SpellMinPower: 20,
            SpellMaxPower: 40,
            SpellDifficulty: 20,
            CurrentMana: 140,
            MaxMana: 140,
            ManaRegenPerRound: 4.0));

        Assert.Equal(14, result.EffectiveManaCost);
        Assert.Equal(100.0, result.CastSuccessPercent + result.FizzleChancePercent, precision: 1);
        Assert.True(result.EstimatedMinEffect > 20);
        Assert.True(result.EstimatedMaxEffect > result.EstimatedMinEffect);
        Assert.Equal(10, result.SustainableCastsFromPool);
        Assert.False(result.IsManaSelfSustaining);
        // Net drain = 10/round, 140 / 10 = 14 rounds * 4s = 56s
        Assert.Equal(56.0, result.SustainabilityDurationSeconds, precision: 1);
    }

    [Fact]
    public void CalculateCasting_MarksSelfSustainingWhenRegenMeetsOrExceedsManaCost()
    {
        var result = CombatCalculatorLogic.CalculateCasting(new CastingCalculationInput(
            Intellect: 60,
            Willpower: 60,
            Level: 5,
            BaseManaCost: 5,
            SpellMinPower: 10,
            SpellMaxPower: 15,
            SpellDifficulty: 5,
            CurrentMana: 50,
            MaxMana: 50,
            ManaRegenPerRound: 6.0));

        Assert.True(result.IsManaSelfSustaining);
        Assert.True(double.IsPositiveInfinity(result.SustainabilityDurationSeconds));
    }

    [Fact]
    public void XpRateTracker_ComputesSessionRollingRatesAndTimeToLevel()
    {
        var t0 = new DateTimeOffset(2026, 1, 1, 12, 0, 0, TimeSpan.Zero);
        DateTimeOffset now = t0;
        var tracker = new XpRateTracker(TimeSpan.FromMinutes(15), () => now);

        // Initial observation establishes baseline
        var initial = tracker.RecordXp(currentTotalXp: 10_000, nextLevelXp: 20_000);
        Assert.Equal(0, initial.SessionXpGained);
        Assert.Equal(0.0, initial.SessionXpPerHour);
        Assert.Null(initial.EstimatedTimeToNextLevel);

        // Gain 3,000 XP after 30 minutes => 6,000 XP/hr session rate
        now = t0.AddMinutes(30);
        var snap1 = tracker.RecordXp(currentTotalXp: 13_000, nextLevelXp: 20_000);
        Assert.Equal(3_000, snap1.SessionXpGained);
        Assert.Equal(6_000.0, snap1.SessionXpPerHour, precision: 1);
        // Rolling window is 15m, sample of 3,000 fell inside 15m => 12,000 XP/hr rolling
        Assert.Equal(12_000.0, snap1.RollingXpPerHour, precision: 1);
        Assert.Equal(7_000, snap1.XpRemainingToNextLevel);
        Assert.NotNull(snap1.EstimatedTimeToNextLevel);
        // 7,000 remaining at 12,000 XP/hr => 35 minutes
        Assert.Equal(35.0, snap1.EstimatedTimeToNextLevel!.Value.TotalMinutes, precision: 1);

        // Advance 20 minutes with no new XP: rolling sample expires, session rate drops to 3,600 XP/hr
        now = t0.AddMinutes(50);
        var snap2 = tracker.GetSnapshot(currentTotalXp: 13_000, nextLevelXp: 20_000);
        Assert.Equal(0.0, snap2.RollingXpPerHour);
        Assert.Equal(3_600.0, snap2.SessionXpPerHour, precision: 1);
    }

    [Fact]
    public void XpRateTracker_ResetClearsAccumulatedXpAndFormatsDuration()
    {
        var t0 = new DateTimeOffset(2026, 1, 1, 12, 0, 0, TimeSpan.Zero);
        DateTimeOffset now = t0;
        var tracker = new XpRateTracker(clock: () => now);

        tracker.RecordXp(5_000, 10_000);
        now = t0.AddMinutes(10);
        tracker.RecordXp(7_000, 10_000);

        tracker.Reset(7_000, now);
        var resetSnap = tracker.GetSnapshot(7_000, 10_000, now);
        Assert.Equal(0, resetSnap.SessionXpGained);
        Assert.Equal(0.0, resetSnap.SessionXpPerHour);

        Assert.Equal("--", XpRateTracker.FormatDuration(null));
        Assert.Equal("1h 30m", XpRateTracker.FormatDuration(TimeSpan.FromMinutes(90)));
        Assert.Equal("4m 15s", XpRateTracker.FormatDuration(TimeSpan.FromSeconds(255)));
    }

    [Fact]
    public void CurrencyLogic_DecomposesSixTiersAndConvertsAtHundredToOne()
    {
        long total =
            (2L * CurrencyLogic.IridiumUnit) +
            (3L * CurrencyLogic.RunicUnit) +
            (4L * CurrencyLogic.PlatinumUnit) +
            (5L * CurrencyLogic.GoldUnit) +
            (6L * CurrencyLogic.SilverUnit) +
            7L;

        var breakdown = CurrencyLogic.Decompose(total);

        Assert.Equal(2L, breakdown.Iridium);
        Assert.Equal(3L, breakdown.Runic);
        Assert.Equal(4L, breakdown.Platinum);
        Assert.Equal(5L, breakdown.Gold);
        Assert.Equal(6L, breakdown.Silver);
        Assert.Equal(7L, breakdown.Copper);
        Assert.Equal("2i 3r 4p 5g 6s 7c", CurrencyLogic.FormatCompact(total));
        Assert.Equal(1m, CurrencyLogic.Convert(100m, CurrencyTier.Silver, CurrencyTier.Gold));
        Assert.Equal(10_000m, CurrencyLogic.Convert(1m, CurrencyTier.Platinum, CurrencyTier.Silver));
    }
}
