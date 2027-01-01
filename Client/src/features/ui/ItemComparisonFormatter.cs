using System.Text;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Semantic sentiment of an item stat comparison delta from the player's perspective.
/// </summary>
public enum DeltaSentiment
{
    /// <summary>Upgrade compared to the currently equipped item (e.g., higher AC/DR/damage or lower weight).</summary>
    Better,

    /// <summary>Downgrade compared to the currently equipped item.</summary>
    Worse,

    /// <summary>No difference or purely informational.</summary>
    Neutral,
}

/// <summary>
/// Single structured stat difference line emitted by <see cref="ItemComparisonFormatter"/>.
/// </summary>
/// <param name="Label">Short stat label (e.g., "AC", "DR", "Min DMG", "Max DMG", "Weight").</param>
/// <param name="Delta">Signed numeric difference (candidate minus equipped).</param>
/// <param name="FormattedText">Human-readable signed diff text (e.g., "+3 AC", "-2 Weight").</param>
/// <param name="Sentiment">Whether this delta represents an upgrade or downgrade.</param>
public readonly record struct ItemStatDelta(
    string Label,
    int Delta,
    string FormattedText,
    DeltaSentiment Sentiment);

/// <summary>
/// Complete comparison result comparing a hovered/candidate item against an equipped item (or empty slot).
/// </summary>
/// <param name="CandidateName">Display name of the hovered/candidate item.</param>
/// <param name="ComparedToName">Display name of the currently equipped item, or null if the slot is empty.</param>
/// <param name="SlotDisplayName">Human-readable slot name (e.g., "Finger Left", "Chest").</param>
/// <param name="Deltas">Ordered list of non-zero stat deltas.</param>
public sealed record ItemComparisonResult(
    string CandidateName,
    string? ComparedToName,
    string SlotDisplayName,
    IReadOnlyList<ItemStatDelta> Deltas);

/// <summary>
/// Exact 6-tier 100:1 currency decomposition (Copper, Silver, Gold, Platinum, Runic, Iridium).
/// </summary>
public readonly record struct CurrencyBreakdown(
    long Iridium,
    long Runic,
    long Platinum,
    long Gold,
    long Silver,
    long Copper);

/// <summary>
/// Pure C# formatter for item comparison tooltips (F-014.3) and 6-tier 100:1 realm currency (F-014/F-015).
/// Supports paired equipment slots (<c>finger_left</c>/<c>finger_right</c> and <c>wrist_left</c>/<c>wrist_right</c>)
/// and produces structured deltas suitable for both unit testing and Obsidian Glass BBCode tooltips.
/// </summary>
public static class ItemComparisonFormatter
{
    /// <summary>1 Silver = 100 Copper.</summary>
    public const long CopperPerSilver = 100L;

    /// <summary>1 Gold = 100 Silver (10,000 Copper).</summary>
    public const long CopperPerGold = CopperPerSilver * 100L;

    /// <summary>1 Platinum = 100 Gold (1,000,000 Copper).</summary>
    public const long CopperPerPlatinum = CopperPerGold * 100L;

    /// <summary>1 Runic = 100 Platinum (100,000,000 Copper).</summary>
    public const long CopperPerRunic = CopperPerPlatinum * 100L;

    /// <summary>1 Iridium = 100 Runic (10,000,000,000 Copper).</summary>
    public const long CopperPerIridium = CopperPerRunic * 100L;

    public const string SlotFingerLeft = "finger_left";
    public const string SlotFingerRight = "finger_right";
    public const string SlotFingerGeneric = "finger";
    public const string SlotWristLeft = "wrist_left";
    public const string SlotWristRight = "wrist_right";
    public const string SlotWristGeneric = "wrist";

    private const string BetterHex = "#34d399";
    private const string WorseHex = "#f43f5e";
    private const string NeutralHex = "#8da2bf";
    private const string HeaderHex = "#e6edf7";

    private static readonly Dictionary<string, string> SlotAliases = new(StringComparer.OrdinalIgnoreCase)
    {
        ["finger_left"] = SlotFingerLeft,
        ["fingerleft"] = SlotFingerLeft,
        ["left_finger"] = SlotFingerLeft,
        ["ring_left"] = SlotFingerLeft,
        ["finger_l"] = SlotFingerLeft,
        ["finger_right"] = SlotFingerRight,
        ["fingerright"] = SlotFingerRight,
        ["right_finger"] = SlotFingerRight,
        ["ring_right"] = SlotFingerRight,
        ["finger_r"] = SlotFingerRight,
        ["finger"] = SlotFingerGeneric,
        ["ring"] = SlotFingerGeneric,

        ["wrist_left"] = SlotWristLeft,
        ["wristleft"] = SlotWristLeft,
        ["left_wrist"] = SlotWristLeft,
        ["bracer_left"] = SlotWristLeft,
        ["wrist_l"] = SlotWristLeft,
        ["wrist_right"] = SlotWristRight,
        ["wristright"] = SlotWristRight,
        ["right_wrist"] = SlotWristRight,
        ["bracer_right"] = SlotWristRight,
        ["wrist_r"] = SlotWristRight,
        ["wrist"] = SlotWristGeneric,
        ["bracer"] = SlotWristGeneric,

        ["weapon"] = "main_hand",
        ["weapon_hand"] = "main_hand",
        ["two_handed"] = "main_hand",
        ["twohanded"] = "main_hand",
        ["mainhand"] = "main_hand",
        ["main_hand"] = "main_hand",
        ["shield"] = "off_hand",
        ["offhand"] = "off_hand",
        ["off_hand"] = "off_hand",
        ["torso"] = "chest",
        ["body"] = "chest",
        ["chest"] = "chest",
        ["cloak"] = "back",
        ["back"] = "back",
        ["ear"] = "ears",
        ["ears"] = "ears",
        ["eye"] = "eyes",
        ["eyes"] = "eyes",
        ["face"] = "face",
    };

    private static readonly Dictionary<string, string> SlotDisplayNames = new(StringComparer.OrdinalIgnoreCase)
    {
        ["head"] = "Head",
        ["eyes"] = "Eyes",
        ["ears"] = "Ears",
        ["face"] = "Face",
        ["neck"] = "Neck",
        ["chest"] = "Chest",
        ["back"] = "Back",
        ["arms"] = "Arms",
        ["hands"] = "Hands",
        ["waist"] = "Waist",
        ["legs"] = "Legs",
        ["feet"] = "Feet",
        [SlotFingerLeft] = "Finger (Left)",
        [SlotFingerRight] = "Finger (Right)",
        [SlotFingerGeneric] = "Finger",
        [SlotWristLeft] = "Wrist (Left)",
        [SlotWristRight] = "Wrist (Right)",
        [SlotWristGeneric] = "Wrist",
        ["main_hand"] = "Main Hand",
        ["off_hand"] = "Off Hand",
        ["held"] = "Held",
    };

    /// <summary>
    /// Normalizes a raw worn-slot string into a canonical lowercase snake_case slot key.
    /// </summary>
    public static string NormalizeSlotKey(string? rawSlot)
    {
        if (string.IsNullOrWhiteSpace(rawSlot)) return string.Empty;
        string trimmed = rawSlot.Trim().Replace(' ', '_').Replace('-', '_').ToLowerInvariant();
        return SlotAliases.TryGetValue(trimmed, out string? canonical) ? canonical : trimmed;
    }

    /// <summary>
    /// Returns a clean human-readable display name for a worn slot key.
    /// </summary>
    public static string FormatSlotDisplayName(string? rawSlot)
    {
        string normalized = NormalizeSlotKey(rawSlot);
        if (string.IsNullOrEmpty(normalized)) return "Unequippable";
        if (SlotDisplayNames.TryGetValue(normalized, out string? label)) return label;

        var parts = normalized.Split('_', StringSplitOptions.RemoveEmptyEntries);
        for (int i = 0; i < parts.Length; i++)
        {
            parts[i] = char.ToUpperInvariant(parts[i][0]) + parts[i][1..];
        }
        return string.Join(' ', parts);
    }

    /// <summary>
    /// Returns true when two slot keys belong to the same equipment slot or paired slot family
    /// (<c>finger_left</c>/<c>finger_right</c> or <c>wrist_left</c>/<c>wrist_right</c>).
    /// </summary>
    public static bool AreSlotsCompatible(string? slotA, string? slotB)
    {
        string normA = NormalizeSlotKey(slotA);
        string normB = NormalizeSlotKey(slotB);
        if (string.IsNullOrEmpty(normA) || string.IsNullOrEmpty(normB)) return false;
        if (normA.Equals(normB, StringComparison.OrdinalIgnoreCase)) return true;

        if (IsFingerSlot(normA) && IsFingerSlot(normB)) return true;
        if (IsWristSlot(normA) && IsWristSlot(normB)) return true;

        return false;
    }

    /// <summary>
    /// Finds the currently equipped item(s) matching a candidate item's slot.
    /// For paired slots (<c>finger_left</c>/<c>finger_right</c>, <c>wrist_left</c>/<c>wrist_right</c>):
    /// - A generic slot (<c>finger</c> / <c>wrist</c>) returns all equipped items in that pair (left then right).
    /// - A specific side (e.g., <c>finger_left</c>) prioritizes the exact slot first, falling back to its sibling
    ///   slot if the exact side is empty.
    /// </summary>
    public static IReadOnlyList<InventoryItemProto> FindMatchingEquippedItems(
        InventoryItemProto candidate,
        IEnumerable<InventoryItemProto> equippedItems)
    {
        if (candidate is null || equippedItems is null) return Array.Empty<InventoryItemProto>();

        string candidateSlot = NormalizeSlotKey(candidate.WornSlot);
        if (string.IsNullOrEmpty(candidateSlot)) return Array.Empty<InventoryItemProto>();

        var equippedList = equippedItems
            .Where(item => item is not null && item.Equipped && item.InstanceId != candidate.InstanceId)
            .ToList();

        if (candidateSlot is SlotFingerGeneric or SlotWristGeneric)
        {
            string leftKey = candidateSlot == SlotFingerGeneric ? SlotFingerLeft : SlotWristLeft;
            string rightKey = candidateSlot == SlotFingerGeneric ? SlotFingerRight : SlotWristRight;

            return equippedList
                .Where(item => AreSlotsCompatible(candidateSlot, item.WornSlot))
                .OrderBy(item =>
                {
                    string key = NormalizeSlotKey(item.WornSlot);
                    if (key == leftKey) return 0;
                    if (key == rightKey) return 1;
                    return 2;
                })
                .ToList();
        }

        var exact = equippedList
            .Where(item => NormalizeSlotKey(item.WornSlot).Equals(candidateSlot, StringComparison.OrdinalIgnoreCase))
            .ToList();
        if (exact.Count > 0) return exact;

        if (IsFingerSlot(candidateSlot) || IsWristSlot(candidateSlot))
        {
            return equippedList
                .Where(item => AreSlotsCompatible(candidateSlot, item.WornSlot))
                .ToList();
        }

        return Array.Empty<InventoryItemProto>();
    }

    /// <summary>
    /// Computes structured stat deltas comparing <paramref name="candidate"/> against <paramref name="equipped"/>
    /// (or against zeroed baselines when <paramref name="equipped"/> is null / slot empty).
    /// </summary>
    public static ItemComparisonResult Compare(InventoryItemProto candidate, InventoryItemProto? equipped)
    {
        ArgumentNullException.ThrowIfNull(candidate);

        int eqAc = equipped?.ArmorClass ?? 0;
        int eqDr = equipped?.DamageResist ?? 0;
        int eqMinDmg = equipped?.MinDamage ?? 0;
        int eqMaxDmg = equipped?.MaxDamage ?? 0;
        int eqWeight = equipped?.Weight ?? 0;

        var deltas = new List<ItemStatDelta>();

        AddDelta(deltas, "AC", candidate.ArmorClass - eqAc, higherIsBetter: true);
        AddDelta(deltas, "DR", candidate.DamageResist - eqDr, higherIsBetter: true);
        AddDelta(deltas, "Min DMG", candidate.MinDamage - eqMinDmg, higherIsBetter: true);
        AddDelta(deltas, "Max DMG", candidate.MaxDamage - eqMaxDmg, higherIsBetter: true);
        AddDelta(deltas, "Weight", candidate.Weight - eqWeight, higherIsBetter: false);

        string slotDisplay = FormatSlotDisplayName(equipped is not null && !string.IsNullOrWhiteSpace(equipped.WornSlot)
            ? equipped.WornSlot
            : candidate.WornSlot);

        return new ItemComparisonResult(
            CandidateName: candidate.Name,
            ComparedToName: equipped?.Name,
            SlotDisplayName: slotDisplay,
            Deltas: deltas);
    }

    /// <summary>
    /// Compares a hovered candidate item against all matching currently equipped items in the player's inventory.
    /// If no matching item is equipped, returns a single comparison against an empty slot.
    /// </summary>
    public static IReadOnlyList<ItemComparisonResult> CompareAgainstEquipped(
        InventoryItemProto candidate,
        IEnumerable<InventoryItemProto> equippedItems)
    {
        ArgumentNullException.ThrowIfNull(candidate);

        var matches = FindMatchingEquippedItems(candidate, equippedItems);
        if (matches.Count == 0)
        {
            return new[] { Compare(candidate, null) };
        }

        return matches.Select(eq => Compare(candidate, eq)).ToList();
    }

    /// <summary>
    /// Formats a comparison result into a colored BBCode tooltip string for Obsidian Glass UI controls.
    /// </summary>
    public static string FormatComparisonBbcode(ItemComparisonResult result)
    {
        ArgumentNullException.ThrowIfNull(result);

        var sb = new StringBuilder();
        sb.Append($"[color={HeaderHex}][b]{MudColorPalette.EscapeBbcode(result.CandidateName)}[/b][/color]");
        sb.Append($" [color={NeutralHex}]({MudColorPalette.EscapeBbcode(result.SlotDisplayName)})[/color]\n");

        if (string.IsNullOrEmpty(result.ComparedToName))
        {
            sb.Append($"[color={NeutralHex}]vs. Empty Slot[/color]\n");
        }
        else
        {
            sb.Append($"[color={NeutralHex}]vs. Equipped: {MudColorPalette.EscapeBbcode(result.ComparedToName)}[/color]\n");
        }

        if (result.Deltas.Count == 0)
        {
            sb.Append($"[color={NeutralHex}]No stat change[/color]");
            return sb.ToString();
        }

        for (int i = 0; i < result.Deltas.Count; i++)
        {
            var delta = result.Deltas[i];
            string colorHex = delta.Sentiment switch
            {
                DeltaSentiment.Better => BetterHex,
                DeltaSentiment.Worse => WorseHex,
                _ => NeutralHex,
            };
            sb.Append($"[color={colorHex}]{MudColorPalette.EscapeBbcode(delta.FormattedText)}[/color]");
            if (i < result.Deltas.Count - 1) sb.Append("  •  ");
        }

        return sb.ToString();
    }

    /// <summary>
    /// Decomposes a total copper amount into the 6-tier 100:1 MajorMUD currency hierarchy:
    /// Iridium, Runic, Platinum, Gold, Silver, Copper.
    /// </summary>
    public static CurrencyBreakdown DecomposeCurrency(long totalCopper)
    {
        long rem = Math.Max(0L, totalCopper);
        long iridium = rem / CopperPerIridium;
        rem %= CopperPerIridium;
        long runic = rem / CopperPerRunic;
        rem %= CopperPerRunic;
        long platinum = rem / CopperPerPlatinum;
        rem %= CopperPerPlatinum;
        long gold = rem / CopperPerGold;
        rem %= CopperPerGold;
        long silver = rem / CopperPerSilver;
        rem %= CopperPerSilver;

        return new CurrencyBreakdown(iridium, runic, platinum, gold, silver, rem);
    }

    /// <summary>
    /// Formats a total copper value into 6-tier 100:1 currency display text.
    /// </summary>
    /// <param name="totalCopper">Total value in base copper units (clamped to 0 if negative).</param>
    /// <param name="verbose">When true, uses full names (e.g., "1 Iridium, 2 Gold"); otherwise compact suffixes ("1i 2g").</param>
    public static string FormatCurrency(long totalCopper, bool verbose = false)
    {
        var c = DecomposeCurrency(totalCopper);
        var parts = new List<string>(6);

        if (verbose)
        {
            if (c.Iridium > 0) parts.Add($"{c.Iridium:N0} Iridium");
            if (c.Runic > 0) parts.Add($"{c.Runic:N0} Runic");
            if (c.Platinum > 0) parts.Add($"{c.Platinum:N0} Platinum");
            if (c.Gold > 0) parts.Add($"{c.Gold:N0} Gold");
            if (c.Silver > 0) parts.Add($"{c.Silver:N0} Silver");
            if (c.Copper > 0 || parts.Count == 0) parts.Add($"{c.Copper:N0} Copper");
            return string.Join(", ", parts);
        }

        if (c.Iridium > 0) parts.Add($"{c.Iridium}i");
        if (c.Runic > 0) parts.Add($"{c.Runic}r");
        if (c.Platinum > 0) parts.Add($"{c.Platinum}p");
        if (c.Gold > 0) parts.Add($"{c.Gold}g");
        if (c.Silver > 0) parts.Add($"{c.Silver}s");
        if (c.Copper > 0 || parts.Count == 0) parts.Add($"{c.Copper}c");
        return string.Join(' ', parts);
    }

    private static void AddDelta(List<ItemStatDelta> deltas, string label, int delta, bool higherIsBetter)
    {
        if (delta == 0) return;

        string sign = delta > 0 ? "+" : "";
        string formatted = $"{sign}{delta} {label}";
        DeltaSentiment sentiment = (delta > 0 == higherIsBetter)
            ? DeltaSentiment.Better
            : DeltaSentiment.Worse;

        deltas.Add(new ItemStatDelta(label, delta, formatted, sentiment));
    }

    private static bool IsFingerSlot(string normalizedSlot) =>
        normalizedSlot is SlotFingerLeft or SlotFingerRight or SlotFingerGeneric;

    private static bool IsWristSlot(string normalizedSlot) =>
        normalizedSlot is SlotWristLeft or SlotWristRight or SlotWristGeneric;
}
