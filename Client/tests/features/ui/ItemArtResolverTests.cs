using MudReimagined.Features.UI;
using MudReimagined.Protocol;
using Xunit;

namespace MudReimagined.Client.Tests.Features.UI;

public sealed class ItemArtResolverTests
{
    [Theory]
    [InlineData(1, "rusty short sword", "rusty_short_sword")]
    [InlineData(2, "iron longsword", "iron_longsword")]
    [InlineData(3, "steel broadsword", "steel_broadsword")]
    [InlineData(4, "keen dagger", "keen_dagger")]
    [InlineData(5, "oak quarterstaff", "oak_quarterstaff")]
    [InlineData(6, "iron mace", "iron_mace")]
    [InlineData(7, "battle axe", "battle_axe")]
    [InlineData(8, "elven rapier", "elven_rapier")]
    [InlineData(10, "leather jerkin", "leather_jerkin")]
    [InlineData(11, "studded leather armor", "studded_leather_armor")]
    [InlineData(12, "chainmail hauberk", "chainmail_hauberk")]
    [InlineData(13, "wooden buckler", "wooden_buckler")]
    [InlineData(14, "iron kite shield", "iron_kite_shield")]
    [InlineData(15, "cloth robe", "cloth_robe")]
    [InlineData(16, "leather boots", "leather_boots")]
    [InlineData(17, "iron helm", "iron_helm")]
    [InlineData(18, "wolf pelt cloak", "wolf_pelt_cloak")]
    [InlineData(19, "silver ring of warding", "silver_ring_of_warding")]
    [InlineData(20, "torch", "torch")]
    [InlineData(21, "minor healing potion", "minor_healing_potion")]
    [InlineData(40, "hunting shortbow", "hunting_shortbow")]
    public void ResolveAssetKeyMatchesPainterlyItemsByIdAndName(int itemId, string name, string expectedKey)
    {
        var proto = new InventoryItemProto { ItemId = itemId, Name = name };
        Assert.Equal(expectedKey, ItemArtResolver.ResolveAssetKey(proto));
        Assert.Equal(expectedKey, ItemArtResolver.ResolveAssetKey(0, name.ToUpperInvariant()));
    }

    [Theory]
    [InlineData(9, "grey robes", "item_9")]
    [InlineData(12, "rigid leather tunic", "item_12")]
    [InlineData(13, "studded leather tunic", "item_13")]
    [InlineData(15, "scalemail tunic", "item_15")]
    [InlineData(16, "brigandine leather tunic", "item_16")]
    public void ResolveAssetKeyMatchesGeneratedPostgresItemsById(int itemId, string name, string expectedKey)
    {
        var proto = new InventoryItemProto { ItemId = itemId, Name = name };
        Assert.Equal(expectedKey, ItemArtResolver.ResolveAssetKey(proto));
    }

    [Theory]
    [InlineData(99901, "uncreated test item")]
    [InlineData(99902, "unknown artifact")]
    public void ResolveAssetKeyReturnsNullForUncreatedAssetsWithoutIdCollisions(int itemId, string name)
    {
        var proto = new InventoryItemProto { ItemId = itemId, Name = name };
        Assert.Null(ItemArtResolver.ResolveAssetKey(proto));
    }

    [Fact]
    public void ResolveAssetKeyReturnsNullForNullOrEmptyInputs()
    {
        Assert.Null(ItemArtResolver.ResolveAssetKey((InventoryItemProto?)null));
        Assert.Null(ItemArtResolver.ResolveAssetKey((GroundItemProto?)null));
        Assert.Null(ItemArtResolver.ResolveAssetKey(0, ""));
    }

    [Theory]
    [InlineData("Weapon Hand", "main_hand")]
    [InlineData("Two Handed", "main_hand")]
    [InlineData("Off-Hand", "off_hand")]
    [InlineData("Torso", "chest")]
    [InlineData("Left Finger", "finger_left")]
    [InlineData("Right Finger", "finger_right")]
    [InlineData("Left Wrist", "wrist_left")]
    [InlineData("Right Wrist", "wrist_right")]
    [InlineData("Eyes", "eyes")]
    [InlineData("Ears", "ears")]
    [InlineData("Face", "face")]
    public void NormalizeSlotKeyMapsServerWearSlotDisplayNames(string serverSlot, string expectedCanonical)
    {
        Assert.Equal(expectedCanonical, ItemComparisonFormatter.NormalizeSlotKey(serverSlot));
    }

    [Fact]
    public void EscapeBbcodeEscapesOpeningBracketWithoutCorruptingLbTag()
    {
        string escaped = MudColorPalette.EscapeBbcode("[ Aldric ] — [Neutral]");
        Assert.Equal("[lb] Aldric ] — [lb]Neutral]", escaped);
        Assert.DoesNotContain("[lb[rb]", escaped);
    }

    [Fact]
    public void StackBagItemsGroupsIdenticalItemsAndKeepsUsedTimedItemsUnique()
    {
        var items = new[]
        {
            new InventoryItemProto { InstanceId = "s1", ItemId = 2, Name = "iron longsword" },
            new InventoryItemProto { InstanceId = "s2", ItemId = 2, Name = "iron longsword" },
            new InventoryItemProto { InstanceId = "t1", ItemId = 20, Name = "torch", ItemType = "Light", RemainingUses = 800, MaxUses = 800, IsLit = false },
            new InventoryItemProto { InstanceId = "t2", ItemId = 20, Name = "torch", ItemType = "Light", RemainingUses = 800, MaxUses = 800, IsLit = false },
            new InventoryItemProto { InstanceId = "t3", ItemId = 20, Name = "torch", ItemType = "Light", RemainingUses = 450, MaxUses = 800, IsLit = false },
        };

        var stacks = ItemStackingHelper.StackBagItems(items);
        Assert.Equal(3, stacks.Count);

        var swordStack = Assert.Single(stacks, s => s.Representative.ItemId == 2);
        Assert.Equal(2, swordStack.Count);
        Assert.Null(swordStack.DurationText);

        var unusedTorchStack = Assert.Single(stacks, s => s.Representative.ItemId == 20 && !s.IsUniqueTimed);
        Assert.Equal(2, unusedTorchStack.Count);
        Assert.Equal("1h 20m", unusedTorchStack.DurationText);

        var usedTorch = Assert.Single(stacks, s => s.Representative.ItemId == 20 && s.IsUniqueTimed);
        Assert.Equal(1, usedTorch.Count);
        Assert.Equal("45m", usedTorch.DurationText);
    }

    [Fact]
    public void NormalizeCharacterPillOrderPlacesBagAndStatsFirstByDefaultAndPreservesCustomOrder()
    {
        var def = UiPreferencesStore.NormalizeCharacterPillOrder(null);
        Assert.Equal(new[] { "bag", "stats", "wealth", "encum", "lives" }, def);

        var custom = UiPreferencesStore.NormalizeCharacterPillOrder(new[] { "wealth", "bag", "stats", "lives", "encum" });
        Assert.Equal(new[] { "wealth", "bag", "stats", "lives", "encum" }, custom);

        var legacy = UiPreferencesStore.NormalizeCharacterPillOrder(new[] { "wealth", "bag", "lives", "encum" });
        Assert.Equal(new[] { "wealth", "bag", "lives", "encum", "stats" }, legacy);
    }

    [Theory]
    [InlineData(0, "None", "#e6edf7")]
    [InlineData(14, "None", "#e6edf7")]
    [InlineData(15, "Light", "#34d399")]
    [InlineData(32, "Light", "#34d399")]
    [InlineData(33, "Medium", "#fbbf24")]
    [InlineData(66, "Medium", "#fbbf24")]
    [InlineData(67, "Heavy", "#f43f5e")]
    public void EncumbranceTierAndColorMatchReferenceThresholds(int pct, string expectedTier, string expectedHex)
    {
        string tier = CharacterStatsPanel.ResolveEncumbranceTier(pct);
        Assert.Equal(expectedTier, tier);
        Assert.Equal(expectedHex, CharacterStatsPanel.EncumbranceTierColorHex(tier));
    }

    [Fact]
    public void IsRequirementMetEvaluatesStrengthClassRaceLevelAndAlignment()
    {
        var hero = new CharacterStateEvent
        {
            Strength = 60,
            Level = 12,
            ClassName = "Warrior",
            RaceName = "Human",
            AlignmentName = "Lawful Good",
        };

        Assert.True(ItemStackingHelper.IsRequirementMet("Strength 60", hero));
        Assert.False(ItemStackingHelper.IsRequirementMet("Strength 65", hero));
        Assert.True(ItemStackingHelper.IsRequirementMet("Class: Warrior, Priest, Mage", hero));
        Assert.False(ItemStackingHelper.IsRequirementMet("Class: Mage, Priest", hero));
        Assert.True(ItemStackingHelper.IsRequirementMet("Race: Human, Elf", hero));
        Assert.False(ItemStackingHelper.IsRequirementMet("Race: Elf", hero));
        Assert.True(ItemStackingHelper.IsRequirementMet("Level: 12", hero));
        Assert.False(ItemStackingHelper.IsRequirementMet("Level: 15", hero));
        Assert.True(ItemStackingHelper.IsRequirementMet("Alignment: Good", hero));
        Assert.False(ItemStackingHelper.IsRequirementMet("Alignment: Evil", hero));
    }
}
