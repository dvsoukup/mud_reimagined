using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Strictly maps each catalog item 1-to-1 to its own unique painterly item art asset under
/// <c>res://assets/art/items/&lt;key&gt;.png</c>. Never reuses generic archetype icons across
/// unrelated items: returns <c>null</c> for any item that does not yet have its own dedicated
/// art asset so the UI renders an explicit "X" placeholder.
/// </summary>
public static partial class ItemArtResolver
{
    /// <summary>Asset key for the clickable shining bag icon in the Character pane.</summary>
    public const string ShiningBagAssetKey = "shining_bag";

    /// <summary>Asset key for the clickable stats &amp; abilities icon in the Character pane.</summary>
    public const string StatsIconAssetKey = "stats_icon";

    /// <summary>Asset key for the holographic wireframe warrior silhouette in the Equipment UI.</summary>
    public const string PaperDollSilhouetteAssetKey = "paperdoll_silhouette";

    /// <summary>
    /// Exact-name mapping for the initial hand-crafted painterly item assets.
    /// </summary>
    private static readonly Dictionary<string, string> ByExactName = new(StringComparer.OrdinalIgnoreCase)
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
        StatsIconAssetKey,
        PaperDollSilhouetteAssetKey,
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
    /// Resolves the unique painterly art asset key for an <see cref="InventoryItemProto"/>, or <c>null</c>
    /// when no dedicated art asset has been created for this item yet.
    /// </summary>
    public static string? ResolveAssetKey(InventoryItemProto? item)
    {
        if (item is null) return null;
        return ResolveAssetKey(item.ItemId, item.Name);
    }

    /// <summary>
    /// Resolves the unique painterly art asset key for a <see cref="GroundItemProto"/>, or <c>null</c>
    /// when no dedicated art asset has been created for this item yet.
    /// </summary>
    public static string? ResolveAssetKey(GroundItemProto? ground)
    {
        if (ground is null) return null;
        return ResolveAssetKey(ground.ItemId, ground.Name);
    }

    /// <summary>
    /// Resolves the unique painterly art asset key strictly by PostgreSQL item ID or exact item name,
    /// returning <c>null</c> when no dedicated asset exists yet.
    /// </summary>
    public static string? ResolveAssetKey(int itemId, string? itemName)
    {
        if (!string.IsNullOrWhiteSpace(itemName))
        {
            string trimmed = itemName.Trim();
            if (ByExactName.TryGetValue(trimmed, out string? byExactName))
            {
                return byExactName;
            }
        }

        if (itemId > 0 && ByPostgresItemId.TryGetValue(itemId, out string? byId))
        {
            return byId;
        }

        return null;
    }
}
