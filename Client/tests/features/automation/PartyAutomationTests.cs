using MudReimagined.Features.Automation;
using MudReimagined.Features.UI;
using MudReimagined.Protocol;
using Xunit;

namespace MudReimagined.Client.Tests.Features.Automation;

public sealed class PartyAutomationTests
{
    private readonly AutomationEngine _engine = new();

    // =========================================================================
    // PartyBuffSustainabilityCalculator
    // =========================================================================

    [Fact]
    public void SustainabilityCalculator_ComputesExactAndMinimumReliableRegenForSingleTargetBuffs()
    {
        // Arcane Shield: 4 MP, 120s duration -> 4 * (30/120) = 1.0 MP/tick per member.
        // Bless: 5 MP, 150s duration -> 5 * (30/150) = 1.0 MP/tick per member.
        // For 4 party members (including self): 4 * 1.0 + 4 * 1.0 = 8.0 MP/tick.
        var buffs = new[]
        {
            new PartyBuffSpellInfo("shld", "Arcane Shield", ManaCost: 4, BaseDurationSeconds: 120, IsPartyWide: false, MinLevel: 1),
            new PartyBuffSpellInfo("blss", "Bless", ManaCost: 5, BaseDurationSeconds: 150, IsPartyWide: false, MinLevel: 1),
        };

        var report = PartyBuffSustainabilityCalculator.Evaluate(
            buffs,
            casterLevel: 10,
            currentRegenPerTick: 10,
            partySize: 4,
            includeSelf: true);

        Assert.Equal(8.0, report.ExactRequiredRegenPerTick, precision: 3);
        Assert.Equal(8, report.MinimumReliableRegenPerTick);
        Assert.Equal(16.0, report.TotalManaPerMinute, precision: 3);
        Assert.Equal(2.0, report.SurplusOrDeficitPerTick, precision: 3);
        Assert.Equal(5, report.MaxSustainablePartySize);
        Assert.Equal(BuffSustainabilityStatus.Sustainable, report.Status);
        Assert.Equal(2, report.SpellBreakdowns.Count);
        Assert.All(report.SpellBreakdowns, b => Assert.True(b.MeetsLevelRequirement));
    }

    [Fact]
    public void SustainabilityCalculator_FlagsUnsustainableAndCalculatesDeficit()
    {
        // Haste: 8 MP, 90s duration -> 8 * (30/90) = 2.6667 MP/tick per member.
        // For 3 members -> 8.0 MP/tick required, caster only has 5 MP/tick.
        var buffs = new[]
        {
            new PartyBuffSpellInfo("hast", "Haste", ManaCost: 8, BaseDurationSeconds: 90, IsPartyWide: false, MinLevel: 4),
        };

        var report = PartyBuffSustainabilityCalculator.Evaluate(
            buffs,
            casterLevel: 3,
            currentRegenPerTick: 5,
            partySize: 3,
            includeSelf: true);

        Assert.Equal(8.0, report.ExactRequiredRegenPerTick, precision: 3);
        Assert.Equal(8, report.MinimumReliableRegenPerTick);
        Assert.Equal(-3.0, report.SurplusOrDeficitPerTick, precision: 3);
        Assert.Equal(1, report.MaxSustainablePartySize);
        Assert.Equal(BuffSustainabilityStatus.Unsustainable, report.Status);
        Assert.False(report.SpellBreakdowns[0].MeetsLevelRequirement);
    }

    [Fact]
    public void SustainabilityCalculator_RoomWideBuffCountsAsSingleCastRegardlessOfPartySize()
    {
        // Party-wide buff: 12 MP, 120s duration -> 12 * (30/120) = 3.0 MP/tick total even for 8 members.
        var buffs = new[]
        {
            new PartyBuffSpellInfo("aegis", "Party Aegis", ManaCost: 12, BaseDurationSeconds: 120, IsPartyWide: true, MinLevel: 5),
        };

        var report = PartyBuffSustainabilityCalculator.Evaluate(
            buffs,
            casterLevel: 12,
            currentRegenPerTick: 3,
            partySize: 8,
            includeSelf: true);

        Assert.Equal(1, report.SpellBreakdowns[0].TargetsPerCycle);
        Assert.Equal(3.0, report.ExactRequiredRegenPerTick, precision: 3);
        Assert.Equal(3, report.MinimumReliableRegenPerTick);
        Assert.Equal(10, report.MaxSustainablePartySize);
        Assert.Equal(BuffSustainabilityStatus.Tight, report.Status);
    }

    // =========================================================================
    // PartySpellClassifier
    // =========================================================================

    [Fact]
    public void SpellClassifier_CategorizesBuffsHealsAndCurePoisonCorrectly()
    {
        var shield = new SpellSummaryProto { ShortName = "shld", Name = "Arcane Shield", TargetType = "BENEFICIAL_SINGLE", EffectKind = "BUFF_AC" };
        var selfLight = new SpellSummaryProto { ShortName = "illu", Name = "Illumination", TargetType = "SELF", EffectKind = "BUFF_LIGHT" };
        var cure = new SpellSummaryProto { ShortName = "cure", Name = "Cure Light Wounds", TargetType = "BENEFICIAL_SINGLE", EffectKind = "HEAL" };
        var cpoi = new SpellSummaryProto { ShortName = "cpoi", Name = "Cure Poison", TargetType = "BENEFICIAL_SINGLE", EffectKind = "CURE_POISON" };
        var mmis = new SpellSummaryProto { ShortName = "mmis", Name = "Magic Missile", TargetType = "OFFENSIVE_SINGLE", EffectKind = "DAMAGE" };
        var partyAura = new SpellSummaryProto { ShortName = "aura", Name = "Aura of Valor", TargetType = "BENEFICIAL_PARTY", EffectKind = "BUFF_BLESS", IsPartyWide = true };

        Assert.True(PartySpellClassifier.IsPartyBuffSpell(shield));
        Assert.True(PartySpellClassifier.IsPartyBuffSpell(partyAura));
        Assert.False(PartySpellClassifier.IsPartyBuffSpell(selfLight));
        Assert.False(PartySpellClassifier.IsPartyBuffSpell(cure));
        Assert.False(PartySpellClassifier.IsPartyBuffSpell(cpoi));
        Assert.False(PartySpellClassifier.IsPartyBuffSpell(mmis));

        Assert.True(PartySpellClassifier.IsPartyHealSpell(cure));
        Assert.False(PartySpellClassifier.IsPartyHealSpell(shield));
        Assert.False(PartySpellClassifier.IsPartyHealSpell(cpoi));

        Assert.True(PartySpellClassifier.IsPartyCurePoisonSpell(cpoi));
        Assert.False(PartySpellClassifier.IsPartyCurePoisonSpell(cure));
    }

    // =========================================================================
    // PartyInviteEvaluator
    // =========================================================================

    [Fact]
    public void PartyInviteEvaluator_HandlesAllowListAndAllowAnyoneOverride()
    {
        string line = "Aldric has invited you to join their party. Type 'party accept' or 'party decline'.";
        Assert.True(PartyInviteEvaluator.TryExtractInviterName(line, out string inviter));
        Assert.Equal("Aldric", inviter);

        var settings = new PartyAutomationSettings
        {
            AutoJoinOnInvite = false,
            AutoJoinAllowList = new List<string> { "Aldric" },
        };
        Assert.Null(PartyInviteEvaluator.EvaluateInvite(inviter, settings));

        settings.AutoJoinOnInvite = true;
        Assert.Equal("party accept", PartyInviteEvaluator.EvaluateInvite("aldric", settings));
        Assert.Null(PartyInviteEvaluator.EvaluateInvite("Stranger", settings));

        settings.AutoDeclineUnlistedInvites = true;
        Assert.Equal("party decline", PartyInviteEvaluator.EvaluateInvite("Stranger", settings));

        settings.AllowJoinAnyone = true;
        Assert.Equal("party accept", PartyInviteEvaluator.EvaluateInvite("Stranger", settings));
    }

    // =========================================================================
    // AutomationEngine — Party Combat Rules
    // =========================================================================

    [Fact]
    public void EvaluateTick_AttackLeaderTarget_TargetsLeadersEnemy()
    {
        var profile = CreateEnabledPartyProfile();
        profile.Party.AttackLeaderTarget = true;

        var state = CreatePartySnapshot(
            localName: "Lyra",
            targets: new[]
            {
                new AutomationRoomTarget("Goblin", IsHostile: true, CurrentHp: 30, InstanceId: "mob-1"),
                new AutomationRoomTarget("Orc", IsHostile: true, CurrentHp: 50, InstanceId: "mob-2"),
            },
            members: new[]
            {
                CreateMember("Aldric", isLeader: true, inCombat: true, combatTargetName: "Orc", combatTargetId: "mob-2"),
                CreateMember("Lyra", isLeader: false, inCombat: false),
            });

        var decision = _engine.EvaluateTick(state, profile);

        Assert.Equal(AutomationActionKind.Attack, decision.ActionKind);
        Assert.Equal("attack Orc", decision.Command);
    }

    [Fact]
    public void EvaluateTick_AttackLastInParty_HoldsFireUntilTeammatesEngage()
    {
        var profile = CreateEnabledPartyProfile();
        profile.Party.AttackLeaderTarget = false;
        profile.Party.AttackLastInParty = true;

        var waitingState = CreatePartySnapshot(
            localName: "Lyra",
            targets: new[] { new AutomationRoomTarget("Wolf", IsHostile: true, CurrentHp: 25) },
            members: new[]
            {
                CreateMember("Aldric", isLeader: true, inCombat: true),
                CreateMember("Bram", isLeader: false, inCombat: false),
                CreateMember("Lyra", isLeader: false, inCombat: false),
            });

        var holdDecision = _engine.EvaluateTick(waitingState, profile);
        Assert.Equal(AutomationActionKind.None, holdDecision.ActionKind);
        Assert.Contains("Attack-last-in-party", holdDecision.Reason);

        var readyState = CreatePartySnapshot(
            localName: "Lyra",
            targets: new[] { new AutomationRoomTarget("Wolf", IsHostile: true, CurrentHp: 25) },
            members: new[]
            {
                CreateMember("Aldric", isLeader: true, inCombat: true),
                CreateMember("Bram", isLeader: false, inCombat: true),
                CreateMember("Lyra", isLeader: false, inCombat: false),
            });

        var attackDecision = _engine.EvaluateTick(readyState, profile);
        Assert.Equal(AutomationActionKind.Attack, attackDecision.ActionKind);
        Assert.Equal("attack Wolf", attackDecision.Command);
    }

    [Fact]
    public void EvaluateTick_AttackLastListedEnemy_SelectsLastEnemy()
    {
        var profile = CreateEnabledPartyProfile();
        profile.Party.AttackLeaderTarget = false;
        profile.Party.AttackLastListedEnemy = true;

        var state = CreatePartySnapshot(
            localName: "Lyra",
            targets: new[]
            {
                new AutomationRoomTarget("Goblin", IsHostile: true, CurrentHp: 20),
                new AutomationRoomTarget("Orc", IsHostile: true, CurrentHp: 40),
                new AutomationRoomTarget("Troll", IsHostile: true, CurrentHp: 80),
            },
            members: new[]
            {
                CreateMember("Aldric", isLeader: true),
                CreateMember("Lyra", isLeader: false),
            });

        var decision = _engine.EvaluateTick(state, profile);

        Assert.Equal(AutomationActionKind.Attack, decision.ActionKind);
        Assert.Equal("attack Troll", decision.Command);
    }

    [Fact]
    public void EvaluateTick_AttackDifferentEnemy_AvoidsTeammateTarget()
    {
        var profile = CreateEnabledPartyProfile();
        profile.Party.AttackLeaderTarget = false;
        profile.Party.AttackDifferentEnemy = true;

        var state = CreatePartySnapshot(
            localName: "Lyra",
            targets: new[]
            {
                new AutomationRoomTarget("Goblin", IsHostile: true, CurrentHp: 20, InstanceId: "mob-1"),
                new AutomationRoomTarget("Orc", IsHostile: true, CurrentHp: 40, InstanceId: "mob-2"),
            },
            members: new[]
            {
                CreateMember("Aldric", isLeader: true, inCombat: true, combatTargetName: "Goblin", combatTargetId: "mob-1"),
                CreateMember("Lyra", isLeader: false),
            });

        var decision = _engine.EvaluateTick(state, profile);

        Assert.Equal(AutomationActionKind.Attack, decision.ActionKind);
        Assert.Equal("attack Orc", decision.Command);
    }

    [Fact]
    public void EvaluateTick_AttackInReverseOrder_ReversesTargetOrder()
    {
        var profile = CreateEnabledPartyProfile();
        profile.Party.AttackLeaderTarget = false;
        profile.Party.AttackInReverseOrder = true;

        var state = CreatePartySnapshot(
            localName: "Lyra",
            targets: new[]
            {
                new AutomationRoomTarget("Goblin", IsHostile: true, CurrentHp: 20),
                new AutomationRoomTarget("Troll", IsHostile: true, CurrentHp: 80),
            },
            members: new[]
            {
                CreateMember("Aldric", isLeader: true),
                CreateMember("Lyra", isLeader: false),
            });

        var decision = _engine.EvaluateTick(state, profile);

        Assert.Equal(AutomationActionKind.Attack, decision.ActionKind);
        Assert.Equal("attack Troll", decision.Command);
    }

    // =========================================================================
    // AutomationEngine — Party Healing & Buffs
    // =========================================================================

    [Fact]
    public void EvaluateTick_CriticalPartyHeal_PrioritizesCriticalTeammateOverStandardHealAndCombat()
    {
        var profile = CreateEnabledPartyProfile();
        profile.Party.AutoHealPartyEnabled = true;
        profile.Party.PartyHealSpellName = "cure";
        profile.Party.PartyHealThresholdPercent = 75;
        profile.Party.CriticalPartyHealEnabled = true;
        profile.Party.CriticalPartyHealSpellName = "mheal";
        profile.Party.CriticalPartyHealThresholdPercent = 35;

        var state = CreatePartySnapshot(
            localName: "Lyra",
            targets: new[] { new AutomationRoomTarget("Orc", IsHostile: true, CurrentHp: 50) },
            members: new[]
            {
                CreateMember("Aldric", isLeader: true, currentHp: 25, maxHp: 100),
                CreateMember("Bram", isLeader: false, currentHp: 60, maxHp: 100),
                CreateMember("Lyra", isLeader: false, currentHp: 100, maxHp: 100),
            });

        var decision = _engine.EvaluateTick(state, profile);

        Assert.Equal(AutomationActionKind.PartyCriticalHeal, decision.ActionKind);
        Assert.Equal("cast mheal Aldric", decision.Command);
    }

    [Fact]
    public void EvaluateTick_PartyBuffUpkeep_CastsMissingBuffOnTeammateAndRespectsManaReserve()
    {
        var profile = CreateEnabledPartyProfile();
        profile.Party.PartyBuffSpells = new List<string> { "shld" };
        profile.Party.BuffMinManaPercent = 30;
        profile.Party.IncludeSelfInPartyBuffs = true;

        var state = new AutomationSnapshot
        {
            CurrentHp = 100,
            MaxHp = 100,
            CurrentMana = 50,
            MaxMana = 100,
            LocalPlayerName = "Lyra",
            CurrentRoomId = "room-1",
            KnownPartyBuffSpells = new[]
            {
                new PartyBuffSpellInfo("shld", "Arcane Shield", 4, 120, IsPartyWide: false),
            },
            PartyMembers = new[]
            {
                CreateMember("Aldric", isLeader: true, activeBuffs: Array.Empty<string>()),
                CreateMember("Lyra", isLeader: false, activeBuffs: new[] { "Arcane Shield" }),
            },
        };

        var buffDecision = _engine.EvaluateTick(state, profile);
        Assert.Equal(AutomationActionKind.PartyBuff, buffDecision.ActionKind);
        Assert.Equal("cast shld Aldric", buffDecision.Command);

        // Below mana reserve (20% < 30%) -> should not cast party buff
        var lowManaState = new AutomationSnapshot
        {
            CurrentHp = 100,
            MaxHp = 100,
            CurrentMana = 20,
            MaxMana = 100,
            LocalPlayerName = "Lyra",
            CurrentRoomId = "room-1",
            KnownPartyBuffSpells = state.KnownPartyBuffSpells,
            PartyMembers = state.PartyMembers,
        };

        var lowManaDecision = _engine.EvaluateTick(lowManaState, profile);
        Assert.NotEqual(AutomationActionKind.PartyBuff, lowManaDecision.ActionKind);
    }

    [Fact]
    public void AutomationProfile_JsonRoundTrip_PreservesPartySettings()
    {
        var profile = CreateEnabledPartyProfile();
        profile.Party.PreferredRank = PartyFormationRank.Back;
        profile.Party.AttackLastInParty = true;
        profile.Party.AttackDifferentEnemy = true;
        profile.Party.PartyBuffSpells = new List<string> { "shld", "blss" };
        profile.Party.AutoJoinOnInvite = true;
        profile.Party.AutoJoinAllowList = new List<string> { "Aldric", "Bram" };
        profile.Party.AllowJoinAnyone = true;

        var restored = AutomationProfile.FromJson(profile.ToJson());

        Assert.Equal(PartyFormationRank.Back, restored.Party.PreferredRank);
        Assert.True(restored.Party.AttackLastInParty);
        Assert.True(restored.Party.AttackDifferentEnemy);
        Assert.Equal(new[] { "shld", "blss" }, restored.Party.PartyBuffSpells);
        Assert.True(restored.Party.AutoJoinOnInvite);
        Assert.Equal(new[] { "Aldric", "Bram" }, restored.Party.AutoJoinAllowList);
        Assert.True(restored.Party.AllowJoinAnyone);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static AutomationProfile CreateEnabledPartyProfile() => new()
    {
        MasterEnabled = true,
        Combat = new AutoCombatSettings { Enabled = true, AttackCommand = "attack", FleeHpPercent = 15 },
        Spells = new AutoSpellSettings { Enabled = false },
        Recovery = new AutoRecoverySettings { Enabled = false },
        Loot = new AutoLootSettings { Enabled = false },
        Loop = new AutoLoopSettings { Enabled = false },
        Party = new PartyAutomationSettings
        {
            OnlyAttackInLeaderRoom = true,
            WaitForLeaderToEngage = false,
        },
    };

    private static AutomationSnapshot CreatePartySnapshot(
        string localName,
        IReadOnlyList<AutomationRoomTarget> targets,
        IReadOnlyList<AutomationPartyMember> members) => new()
        {
            CurrentHp = 100,
            MaxHp = 100,
            CurrentMana = 100,
            MaxMana = 100,
            LocalPlayerName = localName,
            CurrentRoomId = "room-1",
            RoomTargets = targets,
            PartyMembers = members,
        };

    private static AutomationPartyMember CreateMember(
        string name,
        bool isLeader,
        string rank = "FRONT",
        int currentHp = 100,
        int maxHp = 100,
        bool inCombat = false,
        string combatTargetName = "",
        string combatTargetId = "",
        bool isPoisoned = false,
        bool isUnconscious = false,
        IReadOnlyList<string>? activeBuffs = null) => new(
            Name: name,
            Rank: rank,
            IsLeader: isLeader,
            RoomId: "room-1",
            CurrentHp: currentHp,
            MaxHp: maxHp,
            InCombat: inCombat,
            CombatTargetName: combatTargetName,
            CombatTargetInstanceId: combatTargetId,
            IsPoisoned: isPoisoned,
            IsUnconscious: isUnconscious,
            ActiveBuffs: activeBuffs ?? Array.Empty<string>());
}
