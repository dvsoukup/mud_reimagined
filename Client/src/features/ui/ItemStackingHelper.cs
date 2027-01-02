using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Grouped stack entry for displaying Bag or Ground items without clutter while keeping
/// partially used or lit timed items (e.g., torches/lanterns) as separate unique entries.
/// </summary>
public sealed record StackedInventoryEntry(
    InventoryItemProto Representative,
    int Count,
    bool IsUniqueTimed,
    string? DurationText);

/// <summary>
/// Grouped stack entry for displaying Room Ground items with full equip/stat metadata.
/// </summary>
public sealed record StackedGroundEntry(
    GroundItemProto Representative,
    int Count,
    bool IsUniqueTimed,
    string? DurationText,
    bool IsHidden = false);

/// <summary>
/// Pure C# helper for item stacking, unique timed-item detection, and hours/minutes duration formatting.
/// </summary>
public static class ItemStackingHelper
{
    /// <summary>
    /// Returns true when an item has a usage timer/fuel (<paramref name="maxUses"/> &gt; 1)
    /// and has been partially used or is currently lit, making it unique for stacking purposes.
    /// </summary>
    public static bool IsUniqueTimedItem(int remainingUses, int maxUses, bool isLit) =>
        maxUses > 1 && (isLit || remainingUses < maxUses);

    /// <summary>
    /// Formats remaining usage ticks (10 ticks ≈ 1 minute) into a concise hours/minutes estimate
    /// (e.g., <c>"1h 20m"</c>, <c>"45m"</c>, <c>"1h"</c>, <c>"&lt;1m"</c>).
    /// Returns <c>null</c> for items without a multi-use duration timer.
    /// </summary>
    public static string? FormatDurationEstimate(int remainingUses, int maxUses, string? itemType = null)
    {
        bool isTimed = maxUses > 1 &&
                       (string.Equals(itemType, "Light", StringComparison.OrdinalIgnoreCase) || maxUses >= 60);
        if (!isTimed) return null;

        int totalMinutes = Math.Max(0, remainingUses / 10);
        if (totalMinutes <= 0) return "<1m";
        int hours = totalMinutes / 60;
        int mins = totalMinutes % 60;
        if (hours > 0 && mins > 0) return $"{hours}h {mins}m";
        if (hours > 0) return $"{hours}h";
        return $"{mins}m";
    }

    /// <summary>
    /// Groups carried bag items into stacks, keeping partially used or lit timed items unstacked.
    /// </summary>
    public static List<StackedInventoryEntry> StackBagItems(IEnumerable<InventoryItemProto> bagItems)
    {
        var result = new List<StackedInventoryEntry>();
        var stackIndexByKey = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);

        foreach (var item in bagItems)
        {
            bool uniqueTimed = IsUniqueTimedItem(item.RemainingUses, item.MaxUses, item.IsLit);
            string? duration = FormatDurationEstimate(item.RemainingUses, item.MaxUses, item.ItemType);

            if (uniqueTimed)
            {
                result.Add(new StackedInventoryEntry(item, 1, true, duration));
                continue;
            }

            string key = item.ItemId > 0
                ? $"id:{item.ItemId}:{item.RemainingUses}:{item.MaxUses}"
                : $"name:{item.Name}:{item.RemainingUses}:{item.MaxUses}";

            if (stackIndexByKey.TryGetValue(key, out int existingIdx))
            {
                var existing = result[existingIdx];
                result[existingIdx] = existing with { Count = existing.Count + 1 };
            }
            else
            {
                stackIndexByKey[key] = result.Count;
                result.Add(new StackedInventoryEntry(item, 1, false, duration));
            }
        }

        return result;
    }

    /// <summary>
    /// Groups room ground items into stacks, keeping partially used or lit timed items unstacked.
    /// </summary>
    public static List<StackedGroundEntry> StackGroundItems(IEnumerable<GroundItemProto> groundItems)
    {
        var result = new List<StackedGroundEntry>();
        var stackIndexByKey = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);

        foreach (var item in groundItems)
        {
            int qty = Math.Max(1, item.Quantity);
            bool uniqueTimed = IsUniqueTimedItem(item.RemainingUses, item.MaxUses, item.IsLit);
            string? duration = FormatDurationEstimate(item.RemainingUses, item.MaxUses, item.ItemType);

            if (uniqueTimed)
            {
                result.Add(new StackedGroundEntry(item, qty, true, duration, item.IsHidden));
                continue;
            }

            string hiddenPrefix = item.IsHidden ? "hidden:" : "vis:";
            string key = item.ItemId > 0
                ? $"{hiddenPrefix}id:{item.ItemId}:{item.RemainingUses}:{item.MaxUses}"
                : $"{hiddenPrefix}name:{item.Name}:{item.RemainingUses}:{item.MaxUses}";

            if (stackIndexByKey.TryGetValue(key, out int existingIdx))
            {
                var existing = result[existingIdx];
                result[existingIdx] = existing with { Count = existing.Count + qty };
            }
            else
            {
                stackIndexByKey[key] = result.Count;
                result.Add(new StackedGroundEntry(item, qty, false, duration, item.IsHidden));
            }
        }

        return result;
    }

    /// <summary>
    /// Converts a <see cref="GroundItemProto"/> into an <see cref="InventoryItemProto"/> for
    /// unified stat inspection and side-by-side comparison tooltips.
    /// </summary>
    public static InventoryItemProto ToInventoryItemProto(GroundItemProto ground)
    {
        var proto = new InventoryItemProto
        {
            InstanceId = ground.InstanceId,
            ItemId = ground.ItemId,
            Name = ground.Name,
            ItemType = ground.ItemType,
            WornSlot = ground.WornSlot,
            Weight = ground.Weight,
            ArmorClass = ground.ArmorClass,
            DamageResist = ground.DamageResist,
            MinDamage = ground.MinDamage,
            MaxDamage = ground.MaxDamage,
            Equipped = false,
            Description = ground.Description,
            TwoHanded = ground.TwoHanded,
            StrReq = ground.StrReq,
            RemainingUses = ground.RemainingUses,
            MaxUses = ground.MaxUses,
            IsLit = ground.IsLit,
            WeaponType = ground.WeaponType,
            ArmorType = ground.ArmorType,
        };
        proto.Requirements.AddRange(ground.Requirements);
        return proto;
    }

    /// <summary>
    /// Evaluates whether a single requirement line (e.g. <c>"Strength 60"</c>, <c>"Class: Warrior, Priest"</c>,
    /// <c>"Race: Elf"</c>, <c>"Level: 12"</c>, <c>"Alignment: Good"</c>) is satisfied by <paramref name="character"/>.
    /// Returns <c>null</c> when character state is unavailable or the requirement format is unrecognized.
    /// </summary>
    public static bool? IsRequirementMet(string? requirement, CharacterStateEvent? character)
    {
        if (string.IsNullOrWhiteSpace(requirement) || character is null) return null;
        string trimmed = requirement.Trim();

        if (trimmed.StartsWith("Strength", StringComparison.OrdinalIgnoreCase))
        {
            string numPart = trimmed.Substring("Strength".Length).TrimStart(':', ' ');
            if (int.TryParse(numPart, out int reqStr))
                return character.Strength >= reqStr;
        }
        else if (trimmed.StartsWith("Level", StringComparison.OrdinalIgnoreCase))
        {
            string numPart = trimmed.Substring("Level".Length).TrimStart(':', ' ');
            if (int.TryParse(numPart, out int reqLvl))
                return character.Level >= reqLvl;
        }
        else if (trimmed.StartsWith("Class:", StringComparison.OrdinalIgnoreCase))
        {
            string listPart = trimmed.Substring("Class:".Length);
            var allowed = listPart.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
            return allowed.Any(c => c.Equals(character.ClassName, StringComparison.OrdinalIgnoreCase));
        }
        else if (trimmed.StartsWith("Race:", StringComparison.OrdinalIgnoreCase))
        {
            string listPart = trimmed.Substring("Race:".Length);
            var allowed = listPart.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
            return allowed.Any(r => r.Equals(character.RaceName, StringComparison.OrdinalIgnoreCase));
        }
        else if (trimmed.StartsWith("Alignment:", StringComparison.OrdinalIgnoreCase))
        {
            string reqAlign = trimmed.Substring("Alignment:".Length).Trim();
            return !string.IsNullOrWhiteSpace(reqAlign) &&
                   character.AlignmentName.Contains(reqAlign, StringComparison.OrdinalIgnoreCase);
        }

        return null;
    }
}
