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
        [4] = "keen_dagger",
        [5] = "oak_quarterstaff",
        [6] = "iron_mace",
        [7] = "battle_axe",
        [8] = "elven_rapier",
        [10] = "leather_jerkin",
        [11] = "studded_leather_armor",
        [12] = "chainmail_hauberk",
        [13] = "wooden_buckler",
        [14] = "iron_kite_shield",
        [15] = "cloth_robe",
        [16] = "leather_boots",
        [17] = "iron_helm",
        [18] = "wolf_pelt_cloak",
        [19] = "silver_ring_of_warding",
        [20] = "torch",
        [21] = "minor_healing_potion",
        [40] = "hunting_shortbow",
    };

    private static readonly Dictionary<string, string> ByItemName = new(StringComparer.OrdinalIgnoreCase)
    {
        ["rusty short sword"] = "rusty_short_sword",
        ["iron longsword"] = "iron_longsword",
        ["steel broadsword"] = "steel_broadsword",
        ["keen dagger"] = "keen_dagger",
        ["oak quarterstaff"] = "oak_quarterstaff",
        ["iron mace"] = "iron_mace",
        ["battle axe"] = "battle_axe",
        ["elven rapier"] = "elven_rapier",
        ["leather jerkin"] = "leather_jerkin",
        ["studded leather armor"] = "studded_leather_armor",
        ["chainmail hauberk"] = "chainmail_hauberk",
        ["wooden buckler"] = "wooden_buckler",
        ["iron kite shield"] = "iron_kite_shield",
        ["cloth robe"] = "cloth_robe",
        ["leather boots"] = "leather_boots",
        ["iron helm"] = "iron_helm",
        ["wolf pelt cloak"] = "wolf_pelt_cloak",
        ["silver ring of warding"] = "silver_ring_of_warding",
        ["torch"] = "torch",
        ["minor healing potion"] = "minor_healing_potion",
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
        "keen_dagger",
        "oak_quarterstaff",
        "iron_mace",
        "battle_axe",
        "elven_rapier",
        "leather_jerkin",
        "studded_leather_armor",
        "chainmail_hauberk",
        "wooden_buckler",
        "iron_kite_shield",
        "cloth_robe",
        "leather_boots",
        "iron_helm",
        "wolf_pelt_cloak",
        "silver_ring_of_warding",
        "torch",
        "minor_healing_potion",
        "hunting_shortbow",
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
