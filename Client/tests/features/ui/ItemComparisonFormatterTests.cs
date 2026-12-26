using MudReimagined.Features.UI;
using MudReimagined.Protocol;
using Xunit;

namespace MudReimagined.Client.Tests.Features.UI;

public sealed class ItemComparisonFormatterTests
{
    [Fact]
    public void CompareComputesPositiveAndNegativeStatDeltasWithCorrectSentiment()
    {
        var equipped = new InventoryItemProto
        {
            InstanceId = "eq-1",
            Name = "Leather Jerkin",
            WornSlot = "chest",
            ArmorClass = 4,
            DamageResist = 1,
            MinDamage = 0,
            MaxDamage = 0,
            Weight = 10,
            Equipped = true,
        };

        var candidate = new InventoryItemProto
        {
            InstanceId = "cand-1",
            Name = "Mithril Chainmail",
            WornSlot = "chest",
            ArmorClass = 7,
            DamageResist = 3,
            MinDamage = 0,
            MaxDamage = 0,
            Weight = 8,
            Equipped = false,
        };

        var result = ItemComparisonFormatter.Compare(candidate, equipped);

        Assert.Equal("Mithril Chainmail", result.CandidateName);
        Assert.Equal("Leather Jerkin", result.ComparedToName);
        Assert.Equal("Chest", result.SlotDisplayName);

        Assert.Contains(result.Deltas, d => d.Label == "AC" && d.Delta == 3 && d.FormattedText == "+3 AC" && d.Sentiment == DeltaSentiment.Better);
        Assert.Contains(result.Deltas, d => d.Label == "DR" && d.Delta == 2 && d.FormattedText == "+2 DR" && d.Sentiment == DeltaSentiment.Better);
        Assert.Contains(result.Deltas, d => d.Label == "Weight" && d.Delta == -2 && d.FormattedText == "-2 Weight" && d.Sentiment == DeltaSentiment.Better);
    }

    [Fact]
    public void CompareWeaponReportsDamageDowngradeAndHeavierWeightAsWorse()
    {
        var equipped = new InventoryItemProto
        {
            InstanceId = "eq-w",
            Name = "Runic Longsword",
            WornSlot = "main_hand",
            MinDamage = 12,
            MaxDamage = 20,
            Weight = 6,
            Equipped = true,
        };

        var candidate = new InventoryItemProto
        {
            InstanceId = "cand-w",
            Name = "Rusty Iron Mace",
            WornSlot = "weapon",
            MinDamage = 8,
            MaxDamage = 15,
            Weight = 11,
            Equipped = false,
        };

        var result = ItemComparisonFormatter.Compare(candidate, equipped);

        Assert.Contains(result.Deltas, d => d.Label == "Min DMG" && d.Delta == -4 && d.FormattedText == "-4 Min DMG" && d.Sentiment == DeltaSentiment.Worse);
        Assert.Contains(result.Deltas, d => d.Label == "Max DMG" && d.Delta == -5 && d.FormattedText == "-5 Max DMG" && d.Sentiment == DeltaSentiment.Worse);
        Assert.Contains(result.Deltas, d => d.Label == "Weight" && d.Delta == 5 && d.FormattedText == "+5 Weight" && d.Sentiment == DeltaSentiment.Worse);
    }

    [Fact]
    public void PairedFingerAndWristSlotsMatchExactAndGenericSlots()
    {
        var leftRing = new InventoryItemProto
        {
            InstanceId = "ring-l",
            Name = "Silver Band",
            WornSlot = "finger_left",
            ArmorClass = 1,
            Equipped = true,
        };
        var rightRing = new InventoryItemProto
        {
            InstanceId = "ring-r",
            Name = "Ruby Signet",
            WornSlot = "finger_right",
            ArmorClass = 2,
            Equipped = true,
        };
        var leftWrist = new InventoryItemProto
        {
            InstanceId = "wrist-l",
            Name = "Steel Bracer",
            WornSlot = "wrist_left",
            ArmorClass = 3,
            Equipped = true,
        };
        var inventory = new[] { leftRing, rightRing, leftWrist };

        // Generic finger ring compares against BOTH finger_left and finger_right in order
        var genericRing = new InventoryItemProto
        {
            InstanceId = "ring-new",
            Name = "Iridium Ring",
            WornSlot = "finger",
            ArmorClass = 4,
            Equipped = false,
        };
        var ringComparisons = ItemComparisonFormatter.CompareAgainstEquipped(genericRing, inventory);
        Assert.Equal(2, ringComparisons.Count);
        Assert.Equal("Silver Band", ringComparisons[0].ComparedToName);
        Assert.Equal("Ruby Signet", ringComparisons[1].ComparedToName);

        // Specific wrist_right falls back to wrist_left when wrist_right is empty
        var rightBracer = new InventoryItemProto
        {
            InstanceId = "wrist-new",
            Name = "Gold Bracer",
            WornSlot = "wrist_right",
            ArmorClass = 5,
            Equipped = false,
        };
        var wristComparisons = ItemComparisonFormatter.CompareAgainstEquipped(rightBracer, inventory);
        Assert.Single(wristComparisons);
        Assert.Equal("Steel Bracer", wristComparisons[0].ComparedToName);
        Assert.Contains(wristComparisons[0].Deltas, d => d.Label == "AC" && d.Delta == 2);
    }

    [Fact]
    public void CurrencyFormatterSupportsExactSixTier100To1Hierarchy()
    {
        Assert.Equal("0c", ItemComparisonFormatter.FormatCurrency(0));
        Assert.Equal("0 Copper", ItemComparisonFormatter.FormatCurrency(0, verbose: true));
        Assert.Equal("0c", ItemComparisonFormatter.FormatCurrency(-50));

        // Exact 100:1 tier boundaries
        Assert.Equal("1s", ItemComparisonFormatter.FormatCurrency(ItemComparisonFormatter.CopperPerSilver));
        Assert.Equal("1g", ItemComparisonFormatter.FormatCurrency(ItemComparisonFormatter.CopperPerGold));
        Assert.Equal("1p", ItemComparisonFormatter.FormatCurrency(ItemComparisonFormatter.CopperPerPlatinum));
        Assert.Equal("1r", ItemComparisonFormatter.FormatCurrency(ItemComparisonFormatter.CopperPerRunic));
        Assert.Equal("1i", ItemComparisonFormatter.FormatCurrency(ItemComparisonFormatter.CopperPerIridium));

        long combined =
            (2 * ItemComparisonFormatter.CopperPerIridium) +
            (3 * ItemComparisonFormatter.CopperPerRunic) +
            (4 * ItemComparisonFormatter.CopperPerPlatinum) +
            (5 * ItemComparisonFormatter.CopperPerGold) +
            (6 * ItemComparisonFormatter.CopperPerSilver) +
            7;

        var breakdown = ItemComparisonFormatter.DecomposeCurrency(combined);
        Assert.Equal(2, breakdown.Iridium);
        Assert.Equal(3, breakdown.Runic);
        Assert.Equal(4, breakdown.Platinum);
        Assert.Equal(5, breakdown.Gold);
        Assert.Equal(6, breakdown.Silver);
        Assert.Equal(7, breakdown.Copper);

        Assert.Equal("2i 3r 4p 5g 6s 7c", ItemComparisonFormatter.FormatCurrency(combined));
        Assert.Equal(
            "2 Iridium, 3 Runic, 4 Platinum, 5 Gold, 6 Silver, 7 Copper",
            ItemComparisonFormatter.FormatCurrency(combined, verbose: true));
    }

    [Fact]
    public void FormatComparisonBbcodeRendersUpgradeAndEmptySlotCleanly()
    {
        var candidate = new InventoryItemProto
        {
            InstanceId = "helm-1",
            Name = "Iron Helm",
            WornSlot = "head",
            ArmorClass = 3,
            Weight = 4,
        };

        var result = ItemComparisonFormatter.Compare(candidate, null);
        string bbcode = ItemComparisonFormatter.FormatComparisonBbcode(result);

        Assert.Contains("Iron Helm", bbcode);
        Assert.Contains("vs. Empty Slot", bbcode);
        Assert.Contains("+3 AC", bbcode);
        Assert.Contains("+4 Weight", bbcode);
    }
}
