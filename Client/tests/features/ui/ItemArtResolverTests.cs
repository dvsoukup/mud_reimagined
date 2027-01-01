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
    [InlineData(5, "oak quarterstaff", "oak_quarterstaff")]
    [InlineData(6, "iron mace", "iron_mace")]
    [InlineData(20, "torch", "torch")]
    [InlineData(40, "hunting shortbow", "hunting_shortbow")]
    public void ResolveAssetKeyMatchesPainterlyItemsByIdAndName(int itemId, string name, string expectedKey)
    {
        var proto = new InventoryItemProto { ItemId = itemId, Name = name };
        Assert.Equal(expectedKey, ItemArtResolver.ResolveAssetKey(proto));
        Assert.Equal(expectedKey, ItemArtResolver.ResolveAssetKey(0, name.ToUpperInvariant()));
    }

    [Theory]
    [InlineData(10, "leather jerkin")]
    [InlineData(16, "leather boots")]
    [InlineData(21, "minor healing potion")]
    [InlineData(999, "unknown artifact")]
    public void ResolveAssetKeyReturnsNullForUncreatedAssets(int itemId, string name)
    {
        var proto = new InventoryItemProto { ItemId = itemId, Name = name };
        Assert.Null(ItemArtResolver.ResolveAssetKey(proto));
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
    public void NormalizeCharacterPillOrderPlacesBagFirstByDefaultAndPreservesCustomOrder()
    {
        var def = UiPreferencesStore.NormalizeCharacterPillOrder(null);
        Assert.Equal(new[] { "bag", "wealth", "encum", "lives" }, def);

        var custom = UiPreferencesStore.NormalizeCharacterPillOrder(new[] { "wealth", "bag", "lives", "encum" });
        Assert.Equal(new[] { "wealth", "bag", "lives", "encum" }, custom);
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
}
