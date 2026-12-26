using Microsoft.Extensions.DependencyInjection;
using MudReimagined.Features.Authentication;
using MudReimagined.Shared.DI;
using Xunit;

namespace MudReimagined.Client.Tests.Features.Authentication;

/// <summary>
/// Unit tests verifying F-004 &amp; F-005 pure C# character creation logic:
/// all 11 playable races, stat min/max bounds, CP pool accounting, randomization,
/// validation errors, appearance options, and email/password/2FA TOTP validation.
/// </summary>
public sealed class CharacterCreationLogicTests
{
    private readonly CharacterCreationLogic _logic = new();

    [Fact]
    public void CatalogContainsAllElevenPlayableRacesWithValidBoundsAndCp()
    {
        string[] expectedRaces =
        {
            "Human",
            "Elf",
            "Half-Elf",
            "Orc",
            "Ogre",
            "Night-Elf",
            "Gnome",
            "Dwarf",
            "Gaunt-One",
            "Nekojin",
            "Half-Orc",
        };

        Assert.Equal(expectedRaces.Length, _logic.Races.Count);

        foreach (string expectedName in expectedRaces)
        {
            var race = Assert.Single(_logic.Races, r => r.Name == expectedName);
            Assert.True(race.BaseCp > 0, $"{race.Name} should have a positive CP pool.");

            foreach (var stat in CharacterCreationLogic.AllStats)
            {
                int min = race.MinStats.Get(stat);
                int max = race.MaxStats.Get(stat);
                Assert.True(min > 0, $"{race.Name} {stat} min should be positive.");
                Assert.True(max > min, $"{race.Name} {stat} max ({max}) must exceed min ({min}).");
            }
        }
    }

    [Fact]
    public void ResetStatsSetsAllStatsToRacialMinimumsWithFullCpRemaining()
    {
        foreach (var race in _logic.Races)
        {
            var stats = _logic.ResetStats(race.Id);
            Assert.Equal(race.MinStats, stats);
            Assert.Equal(0, _logic.CalculateSpentCp(race, stats));
            Assert.Equal(race.BaseCp, _logic.CalculateRemainingCp(race, stats));
        }
    }

    [Fact]
    public void TryIncrementAndDecrementRespectMinMaxBoundsAndCpBudget()
    {
        var race = _logic.GetRace(CharacterCreationLogic.RaceIdHuman)!;
        var stats = _logic.ResetStats(race.Id);

        // Cannot decrement below racial minimum
        Assert.False(_logic.TryDecrementStat(race.Id, stats, PrimaryStatKind.Strength, out var unchanged));
        Assert.Equal(stats, unchanged);

        // Incrementing consumes CP
        Assert.True(_logic.TryIncrementStat(race.Id, stats, PrimaryStatKind.Strength, out stats, step: 10));
        Assert.Equal(race.MinStats.Strength + 10, stats.Strength);
        Assert.Equal(race.BaseCp - 10, _logic.CalculateRemainingCp(race, stats));

        // Spend remaining CP completely
        Assert.True(_logic.TryIncrementStat(race.Id, stats, PrimaryStatKind.Intellect, out stats, step: race.BaseCp - 10));
        Assert.Equal(0, _logic.CalculateRemainingCp(race, stats));

        // Cannot increment when CP budget is exhausted
        Assert.False(_logic.TryIncrementStat(race.Id, stats, PrimaryStatKind.Agility, out _));

        // Decrementing refunds CP
        Assert.True(_logic.TryDecrementStat(race.Id, stats, PrimaryStatKind.Strength, out stats, step: 5));
        Assert.Equal(5, _logic.CalculateRemainingCp(race, stats));
    }

    [Fact]
    public void TryIncrementRejectsExceedingRacialMaxBound()
    {
        var ogre = _logic.GetRace(CharacterCreationLogic.RaceIdOgre)!;
        var nearMax = ogre.MinStats with { Strength = ogre.MaxStats.Strength };

        Assert.False(_logic.TryIncrementStat(ogre.Id, nearMax, PrimaryStatKind.Strength, out _));
    }

    [Fact]
    public void RandomizeStatsSpendsFullCpWithinBoundsForAllElevenRaces()
    {
        var rng = new Random(42);

        foreach (var race in _logic.Races)
        {
            var randomized = _logic.RandomizeStats(race.Id, rng);

            Assert.Equal(race.BaseCp, _logic.CalculateSpentCp(race, randomized));
            Assert.Equal(0, _logic.CalculateRemainingCp(race, randomized));

            var validation = _logic.ValidateCreation("Aldric", race.Id, classId: 1, randomized);
            Assert.True(validation.IsValid, $"Randomized stats for {race.Name} failed validation: {validation.ErrorMessage}");
        }
    }

    [Fact]
    public void ValidateCreationRejectsInvalidNamesRacesClassesBoundsAndCpOverflow()
    {
        var human = _logic.GetRace(CharacterCreationLogic.RaceIdHuman)!;
        var validStats = _logic.ResetStats(human.Id);

        Assert.False(_logic.ValidateCreation("", human.Id, 1, validStats).IsValid);
        Assert.False(_logic.ValidateCreation("   ", human.Id, 1, validStats).IsValid);
        Assert.False(_logic.ValidateCreation("A", human.Id, 1, validStats).IsValid);
        Assert.False(_logic.ValidateCreation(new string('X', CharacterCreationLogic.MaxCharacterNameLength + 1), human.Id, 1, validStats).IsValid);

        Assert.False(_logic.ValidateCreation("Aldric", raceId: 999, classId: 1, validStats).IsValid);
        Assert.False(_logic.ValidateCreation("Aldric", human.Id, classId: 999, validStats).IsValid);

        // Stat below minimum
        var belowMin = validStats with { Strength = human.MinStats.Strength - 1 };
        Assert.False(_logic.ValidateCreation("Aldric", human.Id, 1, belowMin).IsValid);

        // Stat above maximum
        var aboveMax = validStats with { Strength = human.MaxStats.Strength + 1 };
        Assert.False(_logic.ValidateCreation("Aldric", human.Id, 1, aboveMax).IsValid);

        // CP overflow while each individual stat stays within bounds
        var overBudget = validStats with
        {
            Strength = human.MinStats.Strength + 25,
            Intellect = human.MinStats.Intellect + 25,
        };
        Assert.False(_logic.ValidateCreation("Aldric", human.Id, 1, overBudget).IsValid);

        // Valid creation passes
        var ok = _logic.ValidateCreation("Aldric", human.Id, 1, validStats);
        Assert.True(ok.IsValid);
        Assert.Null(ok.ErrorMessage);
    }

    [Theory]
    [InlineData("hero@mudreimagined.com", true)]
    [InlineData("  player.one+test@example.org  ", true)]
    [InlineData("", false)]
    [InlineData("not-an-email", false)]
    [InlineData("missing@domain", false)]
    [InlineData("spaces in@email.com", false)]
    public void ValidateEmailEnforcesFormat(string email, bool expectedValid)
    {
        var result = CharacterCreationLogic.ValidateEmail(email);
        Assert.Equal(expectedValid, result.IsValid);
    }

    [Theory]
    [InlineData("StrongPass123", true)]
    [InlineData("12345678", true)]
    [InlineData("short", false)]
    [InlineData("", false)]
    public void ValidatePasswordEnforcesMinimumLength(string password, bool expectedValid)
    {
        var result = CharacterCreationLogic.ValidatePassword(password);
        Assert.Equal(expectedValid, result.IsValid);
    }

    [Fact]
    public void ValidateRegistrationChecksPasswordConfirmationMatch()
    {
        Assert.True(CharacterCreationLogic.ValidateRegistration("hero@example.com", "Aldric", "StrongPass1", "StrongPass1").IsValid);
        Assert.False(CharacterCreationLogic.ValidateRegistration("hero@example.com", "Aldric", "StrongPass1", "DifferentPass").IsValid);
    }

    [Theory]
    [InlineData("", false, true)]
    [InlineData("   ", false, true)]
    [InlineData("", true, false)]
    [InlineData("123456", false, true)]
    [InlineData("000000", true, true)]
    [InlineData("12345", true, false)]
    [InlineData("1234567", true, false)]
    [InlineData("12ab56", true, false)]
    public void ValidateTotpCodeEnforcesSixDigitFormat(string code, bool required, bool expectedValid)
    {
        var result = CharacterCreationLogic.ValidateTotpCode(code, required);
        Assert.Equal(expectedValid, result.IsValid);
    }

    [Fact]
    public void AppearanceOptionsProvideCuratedDefaultsAndProtoConversion()
    {
        Assert.Contains(CharacterAppearanceOptions.DefaultGender, CharacterAppearanceOptions.Genders);
        Assert.Contains(CharacterAppearanceOptions.DefaultHairStyle, CharacterAppearanceOptions.HairStyles);
        Assert.Contains(CharacterAppearanceOptions.DefaultHairColor, CharacterAppearanceOptions.HairColors);
        Assert.Contains(CharacterAppearanceOptions.DefaultEyeColor, CharacterAppearanceOptions.EyeColors);
        Assert.Contains(CharacterAppearanceOptions.DefaultSkinTone, CharacterAppearanceOptions.SkinTones);
        Assert.Contains(CharacterAppearanceOptions.DefaultBuild, CharacterAppearanceOptions.Builds);

        var appearance = new CharacterAppearanceSelection("Female", "Braided", "Silver", "Violet", "Pale", "Athletic");
        var proto = appearance.ToProto();

        Assert.Equal("Female", proto.Gender);
        Assert.Equal("Braided", proto.HairStyle);
        Assert.Equal("Silver", proto.HairColor);
        Assert.Equal("Violet", proto.EyeColor);
        Assert.Equal("Pale", proto.SkinTone);
        Assert.Equal("Athletic", proto.Build);
    }

    [Theory]
    [InlineData("ws://localhost:8085/ws", "http://localhost:8085/")]
    [InlineData("wss://play.mudreimagined.com:8443/ws", "https://play.mudreimagined.com:8443/")]
    public void AuthClientDerivesHttpBaseUriFromWebSocketUrl(string wsUrl, string expectedHttp)
    {
        var uri = AuthClient.DeriveHttpBaseUri(wsUrl);
        Assert.Equal(expectedHttp, uri.ToString());
    }

    [Fact]
    public async Task ServiceCompositionRootResolvesAuthClientAndCreationLogic()
    {
        await using var provider = ServiceCompositionRoot.Build();
        var authClient = provider.GetRequiredService<IAuthClient>();
        var logic = provider.GetRequiredService<CharacterCreationLogic>();

        Assert.NotNull(authClient);
        Assert.NotNull(logic);
        Assert.Equal(11, logic.Races.Count);
    }
}
