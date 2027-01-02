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

        // Incrementing 10 points above racial base costs 10 CP (1 CP each for points 1..10)
        Assert.True(_logic.TryIncrementStat(race.Id, stats, PrimaryStatKind.Strength, out stats, step: 10));
        Assert.Equal(race.MinStats.Strength + 10, stats.Strength);
        Assert.Equal(race.BaseCp - 10, _logic.CalculateRemainingCp(race, stats));

        // 11th point above base costs 2 CP; points 11..20 cost 20 CP (total 30 CP for +20)
        Assert.True(_logic.TryIncrementStat(race.Id, stats, PrimaryStatKind.Strength, out stats, step: 1));
        Assert.Equal(race.BaseCp - 12, _logic.CalculateRemainingCp(race, stats));
        Assert.True(_logic.TryDecrementStat(race.Id, stats, PrimaryStatKind.Strength, out stats, step: 1));
        Assert.Equal(race.BaseCp - 10, _logic.CalculateRemainingCp(race, stats));

        // Spend remaining 90 CP completely across stats (Intellect +20 = 30 CP, Willpower +20 = 30 CP, Agility +20 = 30 CP)
        Assert.True(_logic.TryIncrementStat(race.Id, stats, PrimaryStatKind.Intellect, out stats, step: 20));
        Assert.True(_logic.TryIncrementStat(race.Id, stats, PrimaryStatKind.Willpower, out stats, step: 20));
        Assert.True(_logic.TryIncrementStat(race.Id, stats, PrimaryStatKind.Agility, out stats, step: 20));
        Assert.Equal(0, _logic.CalculateRemainingCp(race, stats));

        // Cannot increment when CP budget is exhausted
        Assert.False(_logic.TryIncrementStat(race.Id, stats, PrimaryStatKind.Health, out _));

        // Decrementing 5 points within tier 1 refunds 5 CP
        Assert.True(_logic.TryDecrementStat(race.Id, stats, PrimaryStatKind.Strength, out stats, step: 5));
        Assert.Equal(5, _logic.CalculateRemainingCp(race, stats));
    }

    [Fact]
    public void ProgressiveCpCostTiersFollowTenPointBrackets()
    {
        // Base 40 -> 50 (+10 pts): 10 CP (1 CP/pt)
        Assert.Equal(10, CharacterCreationLogic.CalculateStatCpCost(50, 40));
        // 50 -> 51 (11th pt): +2 CP => 12 CP total
        Assert.Equal(2, CharacterCreationLogic.CalculateStatIncrementCpCost(50, 40, 1));
        Assert.Equal(12, CharacterCreationLogic.CalculateStatCpCost(51, 40));
        // 40 -> 60 (+20 pts): 10 + 20 = 30 CP
        Assert.Equal(30, CharacterCreationLogic.CalculateStatCpCost(60, 40));
        // 60 -> 61 (21st pt): +3 CP => 33 CP total
        Assert.Equal(3, CharacterCreationLogic.CalculateStatIncrementCpCost(60, 40, 1));
        Assert.Equal(33, CharacterCreationLogic.CalculateStatCpCost(61, 40));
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

            int spent = _logic.CalculateSpentCp(race, randomized);
            int remaining = _logic.CalculateRemainingCp(race, randomized);
            Assert.InRange(spent, race.BaseCp - 3, race.BaseCp);
            Assert.InRange(remaining, 0, 3);

            // Verify no eligible stat can be raised further with the leftover CP
            foreach (var stat in CharacterCreationLogic.AllStats)
            {
                Assert.False(_logic.TryIncrementStat(race.Id, randomized, stat, out _));
            }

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

        // CP overflow while each individual stat stays within bounds (40 + 40 + 30 = 110 > 100 CP)
        var overBudget = validStats with
        {
            Strength = human.MinStats.Strength + 40,
            Intellect = human.MinStats.Intellect + 40,
            Willpower = human.MinStats.Willpower + 30,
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
        Assert.Equal(3, logic.Realms.Count);
    }

    [Fact]
    public void DefaultRacesStartWith100CreationPoints()
    {
        var logic = new CharacterCreationLogic();
        foreach (var race in logic.Races)
        {
            Assert.Equal(CharacterCreationLogic.DefaultStartingCp, race.BaseCp);
        }
    }

    [Theory]
    [InlineData("Aldric", "Ironforge", true)]
    [InlineData("Elara", "", true)]
    [InlineData("Cassian", "Assassin", true)]
    [InlineData("", "Ironforge", false)]
    [InlineData("F4ck", "Hero", false)]
    [InlineData("Aldric", "Sh1thead", false)]
    [InlineData("A", "Ironforge", false)]
    public void ValidateCharacterNamesEnforcesFirstLastFormatAndProfanity(string first, string last, bool expectedValid)
    {
        var result = CharacterCreationLogic.ValidateCharacterNames(first, last);
        Assert.Equal(expectedValid, result.IsValid);
    }

    [Fact]
    public void ValidateEmailRejectsOffensiveLocalPart()
    {
        Assert.False(CharacterCreationLogic.ValidateEmail("fuckthis@example.com").IsValid);
        Assert.False(CharacterCreationLogic.ValidateEmail("b1tch99@example.com").IsValid);
        Assert.True(CharacterCreationLogic.ValidateEmail("adventurer@example.com").IsValid);
    }

    [Fact]
    public void DerivedStartingStatsComputeHpManaCombatAndSpellLevels()
    {
        var logic = new CharacterCreationLogic();
        var human = logic.GetRace(CharacterCreationLogic.RaceIdHuman)!;
        var mage = logic.GetClass(2)!; // Mage: Combat 2, MAGE Lvl 3
        var stats = logic.ResetStats(human.Id);

        var derived = CharacterCreationLogic.CalculateDerivedStats(human, mage, stats);
        Assert.True(derived.StartingHp > 0);
        Assert.Equal(12, derived.StartingMana); // 6 + 2 * (3 * 1)
        Assert.Equal("MA", derived.ResourceLabel);
        Assert.Equal(2, derived.CombatLevel);
        Assert.Equal("MAGE", derived.MagerySchool);
        Assert.Equal(3, derived.SpellLevel);
        Assert.True(derived.Spellcasting > 0);
        Assert.True(derived.MaxEncumbrance > 0);
    }

    [Fact]
    public void DefaultRealmsExposePurposeAndActiveSettingsAndValidateRealmSelection()
    {
        var logic = new CharacterCreationLogic();
        Assert.Equal(3, logic.Realms.Count);

        var silvermere = logic.GetRealm(CharacterCreationLogic.RealmIdSilvermere)!;
        var khazarad = logic.GetRealm(CharacterCreationLogic.RealmIdKhazarad)!;
        var rhuduar = logic.GetRealm(CharacterCreationLogic.RealmIdRhuduar)!;

        Assert.Contains("PvE", silvermere.Purpose, StringComparison.OrdinalIgnoreCase);
        Assert.True(silvermere.ChatCensored);
        Assert.False(silvermere.CorpseRobbingEnabled);
        Assert.True(silvermere.CanBuyLives);

        Assert.Equal("LEVEL_BRACKET", khazarad.PvpMode);
        Assert.Equal(5, khazarad.PvpLevelGap);
        Assert.False(khazarad.ChatCensored);

        Assert.Equal("UNCAPPED", rhuduar.PvpMode);
        Assert.True(rhuduar.CorpseRobbingEnabled);
        Assert.False(rhuduar.CanBuyLives);
        Assert.Equal(9, rhuduar.MaxLives);
        Assert.Equal(4, rhuduar.GetActiveSettingsSummary().Count);

        var stats = logic.ResetStats(CharacterCreationLogic.RaceIdHuman);
        Assert.True(logic.ValidateCreation("Aldric", "Ironforge", CharacterCreationLogic.RaceIdHuman, 1, CharacterCreationLogic.RealmIdKhazarad, stats).IsValid);
        Assert.False(logic.ValidateCreation("Aldric", "Ironforge", CharacterCreationLogic.RaceIdHuman, 1, 999, stats).IsValid);
    }

    [Theory]
    [InlineData("+1 (555) 123-4567", true)]
    [InlineData("555-123-4567", true)]
    [InlineData("+44 7700 900077", true)]
    [InlineData("", false)]
    [InlineData("12345", false)]
    [InlineData("555-ABC-1234", false)]
    public void ValidatePhoneNumberEnforcesDigitsAndAllowedFormatting(string phone, bool expectedValid)
    {
        var result = CharacterCreationLogic.ValidatePhoneNumber(phone);
        Assert.Equal(expectedValid, result.IsValid);
    }

    [Theory]
    [InlineData("123456", true, true)]
    [InlineData("", false, true)]
    [InlineData("", true, false)]
    [InlineData("12345", true, false)]
    [InlineData("12ab56", true, false)]
    public void ValidatePhoneCodeEnforcesSixDigits(string code, bool required, bool expectedValid)
    {
        var result = CharacterCreationLogic.ValidatePhoneCode(code, required);
        Assert.Equal(expectedValid, result.IsValid);
    }

    [Fact]
    public void ValidateRegistrationWithPhoneRequiresValidPhoneNumber()
    {
        Assert.True(CharacterCreationLogic.ValidateRegistration("hero@example.com", "+1 555-123-4567", "Aldric", "StrongPass1", "StrongPass1").IsValid);
        Assert.False(CharacterCreationLogic.ValidateRegistration("hero@example.com", "", "Aldric", "StrongPass1", "StrongPass1").IsValid);
        Assert.False(CharacterCreationLogic.ValidateRegistration("hero@example.com", "123", "Aldric", "StrongPass1", "StrongPass1").IsValid);
    }

    [Fact]
    public void PartitionCharactersByRealmGroupsAndFormatsRosterEntries()
    {
        var logic = new CharacterCreationLogic();
        var characters = new[]
        {
            new MudReimagined.Protocol.AccountCharacterSummaryProto
            {
                PlayerId = "00000000-0000-0000-0000-000000000010",
                FullName = "vesper",
                RaceId = CharacterCreationLogic.RaceIdElf,
                ClassId = 2,
                Level = 12,
                RealmId = 2,
                RealmName = "Ironveil",
            },
            new MudReimagined.Protocol.AccountCharacterSummaryProto
            {
                PlayerId = "00000000-0000-0000-0000-000000000011",
                FullName = "holfgar",
                RaceId = CharacterCreationLogic.RaceIdHuman,
                ClassId = 1,
                Level = 34,
                RealmId = CharacterCreationLogic.RealmIdSilvermere,
                RealmName = "Silvermere",
            },
            new MudReimagined.Protocol.AccountCharacterSummaryProto
            {
                PlayerId = "00000000-0000-0000-0000-000000000012",
                FullName = "lyra",
                RaceId = CharacterCreationLogic.RaceIdHuman,
                ClassId = 1,
                Level = 5,
                RealmId = CharacterCreationLogic.RealmIdSilvermere,
                RealmName = "",
            },
        };

        var groups = logic.PartitionCharactersByRealm(characters);

        Assert.Equal(2, groups.Count);
        Assert.Equal("Silvermere", groups[0].RealmName);
        Assert.Equal(2, groups[0].Characters.Count);
        Assert.Equal(1, groups[0].Characters[0].Index);
        Assert.Equal("holfgar - lvl 34 Human Warrior", groups[0].Characters[0].DisplayText);
        Assert.Equal(2, groups[0].Characters[1].Index);
        Assert.Equal("lyra - lvl 5 Human Warrior", groups[0].Characters[1].DisplayText);

        Assert.Equal("Ironveil", groups[1].RealmName);
        Assert.Single(groups[1].Characters);
        Assert.Equal(0, groups[1].Characters[0].Index);
        Assert.StartsWith("vesper - lvl 12 Elf ", groups[1].Characters[0].DisplayText);
    }
}
