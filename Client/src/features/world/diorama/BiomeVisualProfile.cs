using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.World.Diorama;

public enum BorderBarrierStyle
{
    None,
    ForestEdge,
    MountainCliff,
    DesertCanyon,
    IceRidge,
    CityWall,
    TownBuildings,
    CavernWall,
    VolcanicWall,
    Riverbank,
}

/// <summary>
/// Defines the visual atmosphere, palette, dedicated biome asset set, biome-specific walkway/trail,
/// barrier style, verticality treatment, and lighting profile for every world biome.
/// </summary>
public sealed record BiomeVisualProfile(
    string DisplayName,
    Color SkyTop,
    Color SkyHorizon,
    Color FogColor,
    float FogDensity,
    float VolumetricFogDensity,
    Color SunColor,
    float SunEnergy,
    float AmbientEnergy,
    Color GroundTint,
    Color TrailTint,
    Color TreeTint,
    Color BushTint,
    int PrimaryPropCount,
    int SecondaryPropCount,
    bool HasGrassTufts,
    bool HasGodRays,
    int MistCount,
    Color MistTint,
    bool PlaceRuinArches,
    Color? AccentLightColor,
    float AccentLightEnergy,
    string GroundAsset,
    string TrailAsset,
    float TrailWidth,
    float TrailRoughness,
    string? PrimaryPropAsset,
    string? SecondaryPropAsset,
    float PrimaryPropHeight,
    float SecondaryPropHeight,
    BorderBarrierStyle BarrierStyle,
    bool IsOutdoorVertical
)
{
    private static readonly Dictionary<string, BiomeVisualProfile> Profiles = new(StringComparer.OrdinalIgnoreCase)
    {
        ["silvermere"] = new(
            "Silvermere",
            new Color(0.10f, 0.17f, 0.28f), new Color(0.32f, 0.29f, 0.30f),
            new Color(0.15f, 0.20f, 0.27f), 0.011f, 0.008f,
            new Color(1.0f, 0.88f, 0.70f), 1.25f, 0.98f,
            new Color(0.95f, 0.93f, 0.90f), new Color(0.96f, 0.94f, 0.90f),
            new Color(0.92f, 0.96f, 0.88f), new Color(0.88f, 0.92f, 0.84f),
            2, 2, false, false, 0, new Color(0.8f, 0.85f, 0.92f, 0.25f),
            false, new Color(1.0f, 0.76f, 0.42f), 2.8f,
            "stone_cobble_floor", "town_cobble_walkway", 5.8f, 0.86f,
            "oak_1", "undergrowth", 7.8f, 1.9f,
            BorderBarrierStyle.TownBuildings, false
        ),
        ["newhaven"] = new(
            "Newhaven Village",
            new Color(0.12f, 0.20f, 0.34f), new Color(0.36f, 0.33f, 0.30f),
            new Color(0.17f, 0.22f, 0.28f), 0.010f, 0.007f,
            new Color(1.0f, 0.90f, 0.74f), 1.30f, 1.02f,
            new Color(0.96f, 0.94f, 0.88f), new Color(0.96f, 0.93f, 0.86f),
            new Color(0.96f, 1.0f, 0.90f), new Color(0.94f, 0.98f, 0.88f),
            3, 3, true, false, 0, new Color(0.85f, 0.90f, 0.95f, 0.22f),
            false, new Color(1.0f, 0.78f, 0.45f), 2.5f,
            "stone_cobble_floor", "town_cobble_walkway", 5.4f, 0.88f,
            "oak_1", "undergrowth", 8.0f, 2.0f,
            BorderBarrierStyle.TownBuildings, false
        ),
        ["rhudaur"] = new(
            "Rhudaur",
            new Color(0.05f, 0.06f, 0.06f), new Color(0.14f, 0.14f, 0.13f),
            new Color(0.09f, 0.10f, 0.09f), 0.024f, 0.019f,
            new Color(0.76f, 0.80f, 0.72f), 0.82f, 0.76f,
            new Color(0.62f, 0.64f, 0.58f), new Color(0.88f, 0.90f, 0.84f),
            new Color(0.54f, 0.58f, 0.50f), new Color(0.50f, 0.56f, 0.46f),
            1, 2, false, false, 2, new Color(0.54f, 0.60f, 0.50f, 0.36f),
            false, new Color(0.88f, 0.66f, 0.34f), 2.2f,
            "stone_cobble_floor", "rhuduar_grungy_road", 5.6f, 0.58f,
            "oak_1", "undergrowth", 7.6f, 1.8f,
            BorderBarrierStyle.TownBuildings, false
        ),
        ["shadowmere"] = new(
            "Shadowmere",
            new Color(0.05f, 0.05f, 0.09f), new Color(0.14f, 0.11f, 0.18f),
            new Color(0.09f, 0.08f, 0.14f), 0.022f, 0.018f,
            new Color(0.72f, 0.68f, 0.90f), 0.80f, 0.76f,
            new Color(0.68f, 0.66f, 0.78f), new Color(0.82f, 0.80f, 0.94f),
            new Color(0.55f, 0.54f, 0.68f), new Color(0.52f, 0.52f, 0.64f),
            2, 2, false, false, 1, new Color(0.56f, 0.52f, 0.76f, 0.34f),
            false, new Color(0.76f, 0.50f, 1.0f), 2.6f,
            "stone_cobble_floor", "rhuduar_grungy_road", 5.6f, 0.62f,
            "oak_1", "undergrowth", 7.8f, 1.9f,
            BorderBarrierStyle.TownBuildings, false
        ),
        ["town"] = new(
            "Settlement",
            new Color(0.11f, 0.18f, 0.30f), new Color(0.32f, 0.30f, 0.28f),
            new Color(0.16f, 0.20f, 0.26f), 0.012f, 0.008f,
            new Color(1.0f, 0.88f, 0.72f), 1.22f, 0.96f,
            new Color(0.92f, 0.90f, 0.84f), new Color(0.94f, 0.90f, 0.84f),
            new Color(0.90f, 0.94f, 0.86f), new Color(0.86f, 0.90f, 0.82f),
            2, 2, false, false, 0, new Color(0.8f, 0.86f, 0.92f, 0.24f),
            false, new Color(1.0f, 0.74f, 0.40f), 2.4f,
            "stone_cobble_floor", "town_cobble_walkway", 5.5f, 0.88f,
            "oak_1", "undergrowth", 7.6f, 1.9f,
            BorderBarrierStyle.TownBuildings, false
        ),
        ["road"] = new(
            "Main Road",
            new Color(0.09f, 0.15f, 0.24f), new Color(0.28f, 0.26f, 0.27f),
            new Color(0.14f, 0.19f, 0.26f), 0.013f, 0.010f,
            new Color(1.0f, 0.85f, 0.65f), 1.20f, 0.94f,
            new Color(0.96f, 0.96f, 0.92f), new Color(1.0f, 0.96f, 0.90f),
            new Color(0.94f, 0.96f, 0.90f), new Color(0.94f, 0.96f, 0.90f),
            4, 5, true, false, 0, new Color(0.75f, 0.84f, 0.92f, 0.26f),
            false, null, 0f,
            "ground_floor", "dirt_trail", 5.8f, 0.94f,
            "oak_1", "undergrowth", 8.6f, 2.2f,
            BorderBarrierStyle.None, true
        ),
        ["darkwood"] = new(
            "Darkwood Forest",
            new Color(0.04f, 0.08f, 0.12f), new Color(0.11f, 0.19f, 0.24f),
            new Color(0.09f, 0.17f, 0.22f), 0.023f, 0.019f,
            new Color(0.75f, 0.88f, 0.95f), 0.95f, 0.88f,
            new Color(0.84f, 0.92f, 0.86f), new Color(0.88f, 0.86f, 0.80f),
            new Color(0.92f, 0.96f, 0.94f), new Color(0.88f, 0.94f, 0.88f),
            11, 9, true, true, 2, new Color(0.70f, 0.84f, 0.94f, 0.34f),
            false, new Color(0.95f, 0.84f, 0.60f), 1.6f,
            "ground_floor", "dirt_trail", 5.2f, 0.94f,
            "oak_1", "undergrowth", 9.2f, 2.4f,
            BorderBarrierStyle.ForestEdge, true
        ),
        ["blue_tower"] = new(
            "Blue Tower",
            new Color(0.04f, 0.08f, 0.18f), new Color(0.12f, 0.22f, 0.38f),
            new Color(0.09f, 0.17f, 0.32f), 0.016f, 0.014f,
            new Color(0.72f, 0.86f, 1.0f), 1.05f, 0.95f,
            new Color(0.72f, 0.82f, 0.98f), new Color(0.80f, 0.90f, 1.0f),
            new Color(0.76f, 0.86f, 1.0f), new Color(0.74f, 0.84f, 0.96f),
            0, 0, false, true, 1, new Color(0.55f, 0.80f, 1.0f, 0.34f),
            false, new Color(0.38f, 0.76f, 1.0f), 4.2f,
            "stone_cobble_floor", "town_cobble_walkway", 5.2f, 0.72f,
            null, null, 0f, 0f,
            BorderBarrierStyle.CavernWall, false
        ),
        ["river"] = new(
            "Waterway & Shores",
            new Color(0.07f, 0.15f, 0.26f), new Color(0.18f, 0.30f, 0.38f),
            new Color(0.12f, 0.22f, 0.30f), 0.016f, 0.013f,
            new Color(0.86f, 0.94f, 1.0f), 1.12f, 0.96f,
            new Color(0.92f, 0.98f, 1.0f), new Color(0.78f, 0.74f, 0.66f),
            new Color(0.84f, 0.94f, 0.88f), new Color(0.78f, 0.92f, 0.86f),
            2, 4, true, false, 1, new Color(0.72f, 0.88f, 0.98f, 0.30f),
            false, new Color(0.50f, 0.82f, 1.0f), 1.8f,
            "water_surface", "swamp_boardwalk_trail", 4.2f, 0.86f,
            "oak_1", "undergrowth", 7.4f, 2.0f,
            BorderBarrierStyle.Riverbank, true
        ),
        ["ocean"] = new(
            "Open Sea & Depths",
            new Color(0.03f, 0.10f, 0.22f), new Color(0.09f, 0.24f, 0.38f),
            new Color(0.06f, 0.18f, 0.30f), 0.020f, 0.016f,
            new Color(0.68f, 0.88f, 1.0f), 1.05f, 0.92f,
            new Color(0.82f, 0.94f, 1.0f), new Color(0.45f, 0.72f, 0.88f),
            new Color(0.45f, 0.74f, 0.78f), new Color(0.38f, 0.68f, 0.72f),
            0, 0, false, true, 2, new Color(0.48f, 0.80f, 0.98f, 0.30f),
            false, new Color(0.34f, 0.74f, 0.96f), 2.2f,
            "water_surface", "desert_footprints_trail", 3.6f, 0.90f,
            null, null, 0f, 0f,
            BorderBarrierStyle.None, true
        ),
        ["beach"] = new(
            "Sandy Shoreline",
            new Color(0.14f, 0.24f, 0.38f), new Color(0.42f, 0.38f, 0.34f),
            new Color(0.22f, 0.28f, 0.34f), 0.011f, 0.008f,
            new Color(1.0f, 0.94f, 0.80f), 1.32f, 1.05f,
            new Color(1.0f, 0.96f, 0.88f), new Color(1.0f, 0.96f, 0.88f),
            new Color(0.92f, 0.88f, 0.78f), new Color(0.88f, 0.86f, 0.72f),
            2, 2, false, false, 1, new Color(0.82f, 0.90f, 0.96f, 0.24f),
            false, null, 0f,
            "sand_floor", "desert_footprints_trail", 4.0f, 0.95f,
            "desert_rock_spire", "grass_tuft", 3.4f, 1.3f,
            BorderBarrierStyle.None, true
        ),
        ["graveyard"] = new(
            "Graveyard & Crypts",
            new Color(0.04f, 0.05f, 0.08f), new Color(0.11f, 0.12f, 0.16f),
            new Color(0.08f, 0.10f, 0.14f), 0.026f, 0.022f,
            new Color(0.68f, 0.74f, 0.86f), 0.76f, 0.72f,
            new Color(0.62f, 0.66f, 0.68f), new Color(0.76f, 0.78f, 0.82f),
            new Color(0.46f, 0.50f, 0.56f), new Color(0.48f, 0.54f, 0.56f),
            4, 4, true, false, 3, new Color(0.66f, 0.74f, 0.84f, 0.42f),
            true, new Color(0.56f, 0.84f, 0.76f), 2.0f,
            "ground_floor", "rhuduar_grungy_road", 4.4f, 0.76f,
            "oak_1", "undergrowth", 8.2f, 1.9f,
            BorderBarrierStyle.CityWall, false
        ),
        ["desert"] = new(
            "Scorching Desert",
            new Color(0.24f, 0.20f, 0.16f), new Color(0.56f, 0.42f, 0.26f),
            new Color(0.42f, 0.32f, 0.20f), 0.013f, 0.010f,
            new Color(1.0f, 0.88f, 0.62f), 1.45f, 1.08f,
            new Color(1.0f, 0.96f, 0.88f), new Color(1.0f, 0.95f, 0.86f),
            new Color(1.0f, 0.96f, 0.88f), new Color(1.0f, 0.94f, 0.86f),
            5, 4, false, false, 1, new Color(0.92f, 0.78f, 0.52f, 0.24f),
            false, new Color(1.0f, 0.74f, 0.36f), 2.0f,
            "sand_floor", "desert_footprints_trail", 3.8f, 0.95f,
            "desert_cactus", "desert_rock_spire", 4.6f, 4.2f,
            BorderBarrierStyle.DesertCanyon, true
        ),
        ["tundra"] = new(
            "Frozen Tundra",
            new Color(0.12f, 0.18f, 0.28f), new Color(0.36f, 0.44f, 0.54f),
            new Color(0.30f, 0.38f, 0.48f), 0.016f, 0.013f,
            new Color(0.88f, 0.94f, 1.0f), 1.24f, 1.06f,
            new Color(0.96f, 0.98f, 1.0f), new Color(0.96f, 0.98f, 1.0f),
            new Color(0.96f, 0.98f, 1.0f), new Color(0.76f, 0.86f, 0.98f),
            7, 3, false, false, 2, new Color(0.86f, 0.94f, 1.0f, 0.36f),
            false, new Color(0.72f, 0.88f, 1.0f), 1.8f,
            "snow_floor", "tundra_sled_tracks", 4.4f, 0.62f,
            "tundra_pine", "desert_rock_spire", 8.4f, 3.2f,
            BorderBarrierStyle.IceRidge, true
        ),
        ["mountain"] = new(
            "Highlands & Mountains",
            new Color(0.09f, 0.14f, 0.22f), new Color(0.26f, 0.28f, 0.32f),
            new Color(0.16f, 0.19f, 0.24f), 0.015f, 0.012f,
            new Color(0.96f, 0.90f, 0.78f), 1.20f, 0.96f,
            new Color(0.94f, 0.92f, 0.88f), new Color(0.96f, 0.94f, 0.90f),
            new Color(0.94f, 0.96f, 0.92f), new Color(0.78f, 0.78f, 0.76f),
            6, 3, false, false, 1, new Color(0.76f, 0.82f, 0.88f, 0.28f),
            false, null, 0f,
            "rocky_mountain_floor", "mountain_hiking_trail", 4.1f, 0.94f,
            "mountain_pine", "desert_rock_spire", 7.6f, 3.4f,
            BorderBarrierStyle.MountainCliff, true
        ),
        ["swamp"] = new(
            "Hazy Swamp",
            new Color(0.05f, 0.09f, 0.07f), new Color(0.14f, 0.20f, 0.15f),
            new Color(0.10f, 0.16f, 0.12f), 0.026f, 0.022f,
            new Color(0.76f, 0.88f, 0.72f), 0.88f, 0.84f,
            new Color(0.92f, 0.96f, 0.88f), new Color(0.88f, 0.92f, 0.82f),
            new Color(0.66f, 0.78f, 0.58f), new Color(0.62f, 0.76f, 0.54f),
            7, 9, true, true, 3, new Color(0.60f, 0.78f, 0.58f, 0.40f),
            false, new Color(0.68f, 0.92f, 0.54f), 1.8f,
            "swamp_mud_floor", "swamp_boardwalk_trail", 4.3f, 0.84f,
            "oak_1", "undergrowth", 8.4f, 2.3f,
            BorderBarrierStyle.ForestEdge, true
        ),
        ["jungle"] = new(
            "Lush Jungle",
            new Color(0.05f, 0.12f, 0.09f), new Color(0.14f, 0.26f, 0.18f),
            new Color(0.10f, 0.20f, 0.14f), 0.021f, 0.017f,
            new Color(0.90f, 0.98f, 0.78f), 1.06f, 0.94f,
            new Color(0.74f, 0.94f, 0.66f), new Color(0.90f, 0.94f, 0.80f),
            new Color(0.72f, 1.0f, 0.64f), new Color(0.70f, 0.98f, 0.62f),
            11, 11, true, true, 2, new Color(0.66f, 0.90f, 0.72f, 0.30f),
            false, new Color(0.95f, 0.92f, 0.60f), 1.6f,
            "swamp_mud_floor", "swamp_boardwalk_trail", 4.2f, 0.88f,
            "oak_1", "undergrowth", 9.4f, 2.6f,
            BorderBarrierStyle.ForestEdge, true
        ),
        ["temple"] = new(
            "Temple & Sanctum",
            new Color(0.07f, 0.07f, 0.12f), new Color(0.18f, 0.16f, 0.22f),
            new Color(0.12f, 0.11f, 0.16f), 0.018f, 0.014f,
            new Color(0.96f, 0.86f, 0.72f), 0.92f, 0.84f,
            new Color(0.88f, 0.84f, 0.78f), new Color(0.92f, 0.88f, 0.80f),
            new Color(0.84f, 0.80f, 0.74f), new Color(0.78f, 0.74f, 0.70f),
            0, 0, false, true, 1, new Color(0.82f, 0.78f, 0.92f, 0.28f),
            true, new Color(1.0f, 0.74f, 0.42f), 3.4f,
            "stone_cobble_floor", "town_cobble_walkway", 5.2f, 0.80f,
            null, null, 0f, 0f,
            BorderBarrierStyle.CavernWall, false
        ),
        ["sewer"] = new(
            "Sewers & Drains",
            new Color(0.02f, 0.04f, 0.03f), new Color(0.06f, 0.10f, 0.07f),
            new Color(0.05f, 0.09f, 0.06f), 0.030f, 0.024f,
            new Color(0.56f, 0.72f, 0.56f), 0.52f, 0.60f,
            new Color(0.64f, 0.74f, 0.60f), new Color(0.72f, 0.84f, 0.68f),
            new Color(0.48f, 0.58f, 0.46f), new Color(0.48f, 0.58f, 0.46f),
            0, 2, false, false, 3, new Color(0.52f, 0.70f, 0.48f, 0.40f),
            false, new Color(0.62f, 0.84f, 0.44f), 2.4f,
            "cave_stone_floor", "rhuduar_grungy_road", 4.6f, 0.48f,
            null, "undergrowth", 0f, 1.6f,
            BorderBarrierStyle.CavernWall, false
        ),
        ["volcanic"] = new(
            "Volcanic Craters",
            new Color(0.10f, 0.03f, 0.02f), new Color(0.32f, 0.11f, 0.06f),
            new Color(0.22f, 0.08f, 0.05f), 0.022f, 0.018f,
            new Color(1.0f, 0.62f, 0.34f), 1.05f, 0.78f,
            new Color(0.95f, 0.90f, 0.86f), new Color(0.98f, 0.92f, 0.88f),
            new Color(0.42f, 0.30f, 0.26f), new Color(0.48f, 0.32f, 0.26f),
            4, 2, false, false, 2, new Color(0.92f, 0.46f, 0.24f, 0.36f),
            false, new Color(1.0f, 0.42f, 0.16f), 3.8f,
            "volcanic_basalt_floor", "volcanic_ash_trail", 4.5f, 0.92f,
            "desert_rock_spire", null, 5.2f, 0f,
            BorderBarrierStyle.VolcanicWall, true
        ),
        ["cave"] = new(
            "Caverns & Mines",
            new Color(0.02f, 0.03f, 0.05f), new Color(0.07f, 0.08f, 0.11f),
            new Color(0.05f, 0.06f, 0.09f), 0.028f, 0.022f,
            new Color(0.66f, 0.72f, 0.84f), 0.55f, 0.62f,
            new Color(0.84f, 0.86f, 0.90f), new Color(0.86f, 0.88f, 0.92f),
            new Color(0.50f, 0.54f, 0.60f), new Color(0.48f, 0.52f, 0.56f),
            3, 0, false, false, 2, new Color(0.56f, 0.64f, 0.74f, 0.32f),
            false, new Color(1.0f, 0.68f, 0.34f), 2.8f,
            "cave_stone_floor", "cave_worn_flagstones", 4.6f, 0.88f,
            "desert_rock_spire", null, 4.4f, 0f,
            BorderBarrierStyle.CavernWall, false
        ),
        ["dungeon"] = new(
            "Stone Dungeon",
            new Color(0.03f, 0.03f, 0.05f), new Color(0.09f, 0.08f, 0.12f),
            new Color(0.06f, 0.06f, 0.09f), 0.026f, 0.020f,
            new Color(0.76f, 0.72f, 0.68f), 0.58f, 0.64f,
            new Color(0.76f, 0.76f, 0.80f), new Color(0.82f, 0.82f, 0.86f),
            new Color(0.54f, 0.54f, 0.58f), new Color(0.50f, 0.52f, 0.52f),
            0, 0, false, false, 1, new Color(0.62f, 0.62f, 0.72f, 0.30f),
            true, new Color(1.0f, 0.64f, 0.28f), 3.2f,
            "cave_stone_floor", "cave_worn_flagstones", 4.8f, 0.86f,
            null, null, 0f, 0f,
            BorderBarrierStyle.CavernWall, false
        ),
        ["planar"] = new(
            "Planar Rift",
            new Color(0.10f, 0.02f, 0.14f), new Color(0.28f, 0.08f, 0.32f),
            new Color(0.18f, 0.05f, 0.22f), 0.022f, 0.018f,
            new Color(0.92f, 0.56f, 1.0f), 1.02f, 0.86f,
            new Color(0.62f, 0.44f, 0.78f), new Color(0.96f, 0.84f, 1.0f),
            new Color(0.78f, 0.48f, 0.96f), new Color(0.68f, 0.42f, 0.82f),
            4, 0, false, true, 2, new Color(0.86f, 0.46f, 1.0f, 0.38f),
            true, new Color(0.90f, 0.36f, 1.0f), 4.0f,
            "cave_stone_floor", "planar_runic_path", 4.8f, 0.55f,
            "desert_rock_spire", null, 5.0f, 0f,
            BorderBarrierStyle.CavernWall, false
        ),
    };

    /// <summary>
    /// Normalizes a room's effective biome so map aesthetics stay cohesive
    /// (e.g. Scorching Desert entrance on Map 12 uses desert assets, Rhudaur gets its own
    /// grungy dark-town palette & roads, and Silvermere streets aren't misclassified by stray substrings).
    /// </summary>
    public static string ResolveEffectiveBiome(RoomNodeProto room)
    {
        string biome = room.Biome ?? "road";
        string name = room.Name ?? "";

        if (name.Contains("Rhudaur", StringComparison.OrdinalIgnoreCase)
            || (room.MapNumber == 2 && room.RoomNumber >= 2519 && room.RoomNumber <= 2585))
        {
            return "rhudaur";
        }

        if (room.MapNumber == 12 && (name.Contains("Desert", StringComparison.OrdinalIgnoreCase)
            || name.Contains("Dusty", StringComparison.OrdinalIgnoreCase)
            || name.Contains("Dune", StringComparison.OrdinalIgnoreCase)))
        {
            return "desert";
        }

        if (biome.Equals("volcanic", StringComparison.OrdinalIgnoreCase)
            && name.Contains("Lavatory", StringComparison.OrdinalIgnoreCase))
        {
            return "town";
        }

        if (room.MapNumber == 1 && biome.Equals("tundra", StringComparison.OrdinalIgnoreCase)
            && (name.Contains("Office", StringComparison.OrdinalIgnoreCase)
                || name.Contains("Arena", StringComparison.OrdinalIgnoreCase)
                || name.Contains("St.", StringComparison.OrdinalIgnoreCase)))
        {
            return "silvermere";
        }

        if (room.MapNumber == 1 && biome.Equals("dungeon", StringComparison.OrdinalIgnoreCase)
            && name.Contains("St.", StringComparison.OrdinalIgnoreCase))
        {
            return "silvermere";
        }

        return biome;
    }

    public static BiomeVisualProfile ForBiome(string biome)
    {
        if (!string.IsNullOrWhiteSpace(biome) && Profiles.TryGetValue(biome, out var profile))
        {
            return profile;
        }
        return Profiles["road"];
    }

    public static BiomeVisualProfile ForRoom(RoomNodeProto room)
        => ForBiome(ResolveEffectiveBiome(room));
}
