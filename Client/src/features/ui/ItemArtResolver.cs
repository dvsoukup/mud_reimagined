using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Maps catalog item IDs and display names to painterly item art asset keys under
/// <c>res://assets/art/items/&lt;key&gt;.png</c>. Returns <c>null</c> for items that do not
/// yet have dedicated art assets so the UI renders an explicit "X" placeholder.
/// </summary>
public static class ItemArtResolver
{
    /// <summary>Asset key for the clickable shining bag icon in the Character pane.</summary>
    public const string ShiningBagAssetKey = "shining_bag";

    private static readonly Dictionary<int, string> ByItemId = new()
    {
        [1] = "rusty_short_sword",
        [2] = "iron_longsword",
        [3] = "steel_broadsword",
        [5] = "oak_quarterstaff",
        [6] = "iron_mace",
        [20] = "torch",
        [40] = "hunting_shortbow",
    };

    private static readonly Dictionary<string, string> ByItemName = new(StringComparer.OrdinalIgnoreCase)
    {
        ["rusty short sword"] = "rusty_short_sword",
        ["iron longsword"] = "iron_longsword",
        ["steel broadsword"] = "steel_broadsword",
        ["oak quarterstaff"] = "oak_quarterstaff",
        ["iron mace"] = "iron_mace",
        ["torch"] = "torch",
        ["hunting shortbow"] = "hunting_shortbow",
    };

    /// <summary>
    /// All painterly item asset keys (including the shining bag UI icon) for preloading.
    /// </summary>
    public static readonly string[] AllAssetKeys =
    {
        ShiningBagAssetKey,
        "rusty_short_sword",
        "iron_longsword",
        "steel_broadsword",
        "hunting_shortbow",
        "oak_quarterstaff",
        "iron_mace",
        "torch",
    };

    /// <summary>
    /// Resolves the painterly art asset key for an <see cref="InventoryItemProto"/>, or <c>null</c>
    /// when no dedicated art asset has been created yet.
    /// </summary>
    public static string? ResolveAssetKey(InventoryItemProto? item)
    {
        if (item is null) return null;
        return ResolveAssetKey(item.ItemId, item.Name);
    }

    /// <summary>
    /// Resolves the painterly art asset key by item catalog ID or item name, or <c>null</c>
    /// when no dedicated art asset exists.
    /// </summary>
    public static string? ResolveAssetKey(int itemId, string? itemName)
    {
        if (itemId > 0 && ByItemId.TryGetValue(itemId, out string? byId))
        {
            return byId;
        }

        if (!string.IsNullOrWhiteSpace(itemName))
        {
            string trimmed = itemName.Trim();
            if (ByItemName.TryGetValue(trimmed, out string? byExactName))
            {
                return byExactName;
            }
        }

        return null;
    }
}
