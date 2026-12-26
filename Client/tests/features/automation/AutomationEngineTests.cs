using MudReimagined.Features.Automation;
using Xunit;

namespace MudReimagined.Client.Tests.Features.Automation;

/// <summary>
/// Unit tests for <see cref="AutomationEngine"/> and <see cref="AutomationProfile"/> (F-037):
/// verifies strict priority ordering, item filter rules, encumbrance town-run trigger,
/// master toggle behavior, and profile serialization.
/// </summary>
public sealed class AutomationEngineTests
{
    private readonly AutomationEngine _engine = new();

    private static AutomationProfile CreateActiveProfile()
    {
        var profile = new AutomationProfile
        {
            ProfileName = "DungeonGrind",
            CharacterName = "Kaelen",
            MasterEnabled = true,
        };
        profile.Combat.FleeHpPercent = 20;
        profile.Combat.AttackCommand = "bs";
        profile.Combat.TargetPriorityList = new List<string> { "shaman", "orc" };
        profile.Combat.IgnoreTargetList = new List<string> { "guard" };

        profile.Spells.AutoHealEnabled = true;
        profile.Spells.HealSpellName = "cure";
        profile.Spells.HealHpPercent = 45;
        profile.Spells.AutoCurePoisonEnabled = true;
        profile.Spells.CurePoisonSpellName = "cpoi";
        profile.Spells.RequiredBuffs = new List<string> { "shield", "bless" };
        profile.Spells.AutoCombatSpellEnabled = true;
        profile.Spells.CombatSpellName = "mmis";
        profile.Spells.CombatSpellMinManaPercent = 30;

        profile.Recovery.AutoRestEnabled = true;
        profile.Recovery.RestBelowHpPercent = 70;
        profile.Recovery.AutoMeditateEnabled = true;
        profile.Recovery.MeditateBelowManaPercent = 60;

        profile.Loot.AutoGetCoins = true;
        profile.Loot.KeepList = new List<string> { "ruby", "mithril" };
        profile.Loot.IgnoreList = new List<string> { "cursed", "pebble" };
        profile.Loot.JunkList = new List<string> { "rusty dagger", "torn cloak" };

        profile.Loop.Enabled = true;
        profile.Loop.PauseOnDanger = true;
        profile.Loop.RestBetweenRooms = true;
        profile.Loop.RestUntilHpPercent = 90;
        profile.Loop.RestUntilManaPercent = 85;
        profile.Loop.TownRunOnEncumbrance = true;
        profile.Loop.TownRunEncumbrancePercent = 85;
        profile.Loop.LoopDirections = new List<string> { "n", "e", "s", "w" };
        return profile;
    }

    [Fact]
    public void EvaluateTick_MasterToggleOff_ReturnsNoneEvenInCriticalCombat()
    {
        var profile = CreateActiveProfile();
        profile.MasterEnabled = false;

        var state = new AutomationSnapshot
        {
            CurrentHp = 5,
            MaxHp = 100,
            InCombat = true,
            IsPoisoned = true,
            RoomTargets = new[] { new AutomationRoomTarget("orc", IsHostile: true) },
        };

        var decision = _engine.EvaluateTick(state, profile);

        Assert.Equal(AutomationActionKind.None, decision.ActionKind);
        Assert.False(decision.HasAction);
    }

    [Fact]
    public void EvaluateTick_EnforcesStrictPriority_FleeBeatsHealCureBuffCombat()
    {
        var profile = CreateActiveProfile();
        profile.Combat.FleeDirection = "s";

        var state = new AutomationSnapshot
        {
            CurrentHp = 15,
            MaxHp = 100,
            CurrentMana = 100,
            MaxMana = 100,
            InCombat = true,
            IsPoisoned = true,
            RoomTargets = new[] { new AutomationRoomTarget("orc shaman", IsHostile: true) },
            GroundCopper = 50,
        };

        var decision = _engine.EvaluateTick(state, profile);

        Assert.Equal(AutomationActionKind.Flee, decision.ActionKind);
        Assert.Equal("flee s", decision.Command);
    }

    [Fact]
    public void EvaluateTick_RetreatToSafeRoomOverridesStandardFleeWhenEnabled()
    {
        var profile = CreateActiveProfile();
        profile.Recovery.RetreatToSafeRoomOnDanger = true;
        profile.Recovery.SafeRoomDirection = "out";

        var state = new AutomationSnapshot
        {
            CurrentHp = 18,
            MaxHp = 100,
            InCombat = true,
            RoomTargets = new[] { new AutomationRoomTarget("orc", IsHostile: true) },
        };

        var decision = _engine.EvaluateTick(state, profile);

        Assert.Equal(AutomationActionKind.RetreatSafeRoom, decision.ActionKind);
        Assert.Equal("out", decision.Command);
    }

    [Fact]
    public void EvaluateTick_PriorityOrder_HealBeatsCurePoisonBeatsBuffBeatsCombat()
    {
        var profile = CreateActiveProfile();

        // 1. Above flee (20%), at/below heal (45%) => EmergencyHeal
        var healState = new AutomationSnapshot
        {
            CurrentHp = 40,
            MaxHp = 100,
            CurrentMana = 80,
            MaxMana = 100,
            IsPoisoned = true,
            RoomTargets = new[] { new AutomationRoomTarget("orc", IsHostile: true) },
        };
        var healDecision = _engine.EvaluateTick(healState, profile);
        Assert.Equal(AutomationActionKind.EmergencyHeal, healDecision.ActionKind);
        Assert.Equal("cast cure", healDecision.Command);

        // 2. Above heal (80%), poisoned, missing buffs, hostile present => CurePoison
        var poisonState = new AutomationSnapshot
        {
            CurrentHp = 80,
            MaxHp = 100,
            CurrentMana = 80,
            MaxMana = 100,
            IsPoisoned = true,
            RoomTargets = new[] { new AutomationRoomTarget("orc", IsHostile: true) },
        };
        var poisonDecision = _engine.EvaluateTick(poisonState, profile);
        Assert.Equal(AutomationActionKind.CurePoison, poisonDecision.ActionKind);
        Assert.Equal("cast cpoi", poisonDecision.Command);

        // 3. Healthy, not poisoned, missing "bless" buff, hostile present => CastBuff
        var buffState = new AutomationSnapshot
        {
            CurrentHp = 95,
            MaxHp = 100,
            CurrentMana = 80,
            MaxMana = 100,
            ActiveBuffs = new[] { "shield" },
            RoomTargets = new[] { new AutomationRoomTarget("orc", IsHostile: true) },
        };
        var buffDecision = _engine.EvaluateTick(buffState, profile);
        Assert.Equal(AutomationActionKind.CastBuff, buffDecision.ActionKind);
        Assert.Equal("cast bless", buffDecision.Command);

        // 4. All buffs active, mana >= 30%, hostile targets present => CastCombatSpell on priority target ("shaman")
        var spellCombatState = new AutomationSnapshot
        {
            CurrentHp = 95,
            MaxHp = 100,
            CurrentMana = 50,
            MaxMana = 100,
            ActiveBuffs = new[] { "shield", "bless" },
            RoomTargets = new[]
            {
                new AutomationRoomTarget("town guard", IsHostile: true),
                new AutomationRoomTarget("orc warrior", IsHostile: true),
                new AutomationRoomTarget("orc shaman", IsHostile: true),
            },
        };
        var spellCombatDecision = _engine.EvaluateTick(spellCombatState, profile);
        Assert.Equal(AutomationActionKind.CastCombatSpell, spellCombatDecision.ActionKind);
        Assert.Equal("cast mmis orc shaman", spellCombatDecision.Command);

        // 5. Mana below CombatSpellMinManaPercent => falls back to configured melee attack command ("bs")
        var meleeCombatState = new AutomationSnapshot
        {
            CurrentHp = 95,
            MaxHp = 100,
            CurrentMana = 15,
            MaxMana = 100,
            ActiveBuffs = new[] { "shield", "bless" },
            RoomTargets = new[]
            {
                new AutomationRoomTarget("town guard", IsHostile: true),
                new AutomationRoomTarget("orc warrior", IsHostile: true),
            },
        };
        var meleeDecision = _engine.EvaluateTick(meleeCombatState, profile);
        Assert.Equal(AutomationActionKind.Attack, meleeDecision.ActionKind);
        Assert.Equal("bs orc warrior", meleeDecision.Command);
    }

    [Fact]
    public void EvaluateTick_PriorityOrder_LootBeatsRestMeditateBeatsLoop()
    {
        var profile = CreateActiveProfile();

        // 1. Out of combat, coins on ground + low HP => LootCoins first
        var coinState = new AutomationSnapshot
        {
            CurrentHp = 60,
            MaxHp = 100,
            CurrentMana = 40,
            MaxMana = 100,
            ActiveBuffs = new[] { "shield", "bless" },
            GroundCopper = 120,
            GroundItems = new[] { "sparkling ruby" },
        };
        var coinDecision = _engine.EvaluateTick(coinState, profile);
        Assert.Equal(AutomationActionKind.LootCoins, coinDecision.ActionKind);
        Assert.Equal("get coins", coinDecision.Command);

        // 2. No coins, keep-listed item on ground => LootItem
        var itemState = new AutomationSnapshot
        {
            CurrentHp = 60,
            MaxHp = 100,
            CurrentMana = 40,
            MaxMana = 100,
            ActiveBuffs = new[] { "shield", "bless" },
            GroundItems = new[] { "rusty dagger", "cursed ruby", "sparkling ruby" },
        };
        var itemDecision = _engine.EvaluateTick(itemState, profile);
        Assert.Equal(AutomationActionKind.LootItem, itemDecision.ActionKind);
        Assert.Equal("get sparkling ruby", itemDecision.Command);

        // 3. No loot, HP < 70% => Rest
        var restState = new AutomationSnapshot
        {
            CurrentHp = 60,
            MaxHp = 100,
            CurrentMana = 40,
            MaxMana = 100,
            ActiveBuffs = new[] { "shield", "bless" },
        };
        var restDecision = _engine.EvaluateTick(restState, profile);
        Assert.Equal(AutomationActionKind.Rest, restDecision.ActionKind);
        Assert.Equal("rest", restDecision.Command);

        // 4. HP full, Mana < 60% => Meditate
        var medState = new AutomationSnapshot
        {
            CurrentHp = 100,
            MaxHp = 100,
            CurrentMana = 40,
            MaxMana = 100,
            ActiveBuffs = new[] { "shield", "bless" },
        };
        var medDecision = _engine.EvaluateTick(medState, profile);
        Assert.Equal(AutomationActionKind.Meditate, medDecision.ActionKind);
        Assert.Equal("meditate", medDecision.Command);

        // 5. Healthy, full mana, low encumbrance => AdvanceLoop
        var loopState = new AutomationSnapshot
        {
            CurrentHp = 100,
            MaxHp = 100,
            CurrentMana = 100,
            MaxMana = 100,
            Encumbrance = 30,
            MaxEncumbrance = 100,
            ActiveBuffs = new[] { "shield", "bless" },
        };
        var loopDecision = _engine.EvaluateTick(loopState, profile);
        Assert.Equal(AutomationActionKind.AdvanceLoop, loopDecision.ActionKind);
        Assert.Equal("n", loopDecision.Command);
    }

    [Fact]
    public void EvaluateTick_EncumbranceThresholdTriggersTownRunBeforeAdvancingLoop()
    {
        var profile = CreateActiveProfile();

        var state = new AutomationSnapshot
        {
            CurrentHp = 100,
            MaxHp = 100,
            CurrentMana = 100,
            MaxMana = 100,
            Encumbrance = 90,
            MaxEncumbrance = 100,
            ActiveBuffs = new[] { "shield", "bless" },
        };

        var decision = _engine.EvaluateTick(state, profile);

        Assert.Equal(AutomationActionKind.TownRun, decision.ActionKind);
        Assert.Equal(AutomationEngine.DefaultTownRunCommand, decision.Command);
    }

    [Fact]
    public void ItemFilters_RespectIgnoreKeepJunkAndSellAllJunkCommands()
    {
        var loot = new AutoLootSettings
        {
            KeepList = new List<string> { "ruby", "mithril" },
            IgnoreList = new List<string> { "cursed" },
            JunkList = new List<string> { "rusty", "torn cloak" },
        };

        Assert.True(AutomationEngine.ShouldLootItem("Flawless Ruby", loot));
        Assert.False(AutomationEngine.ShouldLootItem("Cursed Ruby", loot));
        Assert.False(AutomationEngine.ShouldLootItem("Rusty Sword", loot));
        Assert.False(AutomationEngine.ShouldLootItem("Ordinary Stick", loot));

        var sellCommands = AutomationEngine.BuildSellAllJunkCommands(
            new[] { "Rusty Sword", "Torn Cloak", "Rusty Mithril Ring", "Flawless Ruby" },
            loot);

        Assert.Equal(new[] { "sell Rusty Sword", "sell Torn Cloak" }, sellCommands);
    }

    [Fact]
    public void AutomationProfile_JsonRoundTripAndStorePreserveSettings()
    {
        var original = CreateActiveProfile();
        string json = original.ToJson();
        var restored = AutomationProfile.FromJson(json);

        Assert.Equal(original.ProfileName, restored.ProfileName);
        Assert.Equal(original.CharacterName, restored.CharacterName);
        Assert.Equal(original.MasterEnabled, restored.MasterEnabled);
        Assert.Equal(original.Combat.AttackCommand, restored.Combat.AttackCommand);
        Assert.Equal(original.Loop.TownRunEncumbrancePercent, restored.Loop.TownRunEncumbrancePercent);
        Assert.Equal(original.Spells.RequiredBuffs, restored.Spells.RequiredBuffs);

        var store = new InMemoryAutomationProfileStore();
        store.SaveProfile(original);
        var loaded = store.LoadProfile("Kaelen", "DungeonGrind");
        Assert.NotNull(loaded);
        Assert.Equal("DungeonGrind", loaded!.ProfileName);
    }
}
