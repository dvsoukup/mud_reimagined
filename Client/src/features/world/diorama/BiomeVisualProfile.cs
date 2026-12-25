using Godot;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Defines the visual atmosphere, palette, foliage density, and lighting profile
/// for each of the 22 world biomes across all 55,808 rooms.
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
    int OakCount,
    int BushCount,
    bool HasGrassTufts,
    bool HasGodRays,
    int MistCount,
    Color MistTint,
    bool PlaceRuinArches,
    Color? AccentLightColor,
    float AccentLightEnergy
)
{
    private static readonly Dictionary<string, BiomeVisualProfile> Profiles = new(StringComparer.OrdinalIgnoreCase)
    {
        ["silvermere"] = new(
            "Silvermere",
            new Color(0.10f, 0.17f, 0.28f), new Color(0.32f, 0.29f, 0.30f),
            new Color(0.15f, 0.20f, 0.27f), 0.011f, 0.008f,
            new Color(1.0f, 0.88f, 0.70f), 1.25f, 0.98f,
            new Color(0.86f, 0.84f, 0.80f), new Color(0.95f, 0.92f, 0.86f),
            new Color(0.92f, 0.96f, 0.88f), new Color(0.88f, 0.92f, 0.84f),
            2, 3, true, false, 0, new Color(0.8f, 0.85f, 0.92f, 0.25f),
            true, new Color(1.0f, 0.76f, 0.42f), 2.8f
        ),
        ["newhaven"] = new(
            "Newhaven Village",
            new Color(0.12f, 0.20f, 0.34f), new Color(0.36f, 0.33f, 0.30f),
            new Color(0.17f, 0.22f, 0.28f), 0.010f, 0.007f,
            new Color(1.0f, 0.90f, 0.74f), 1.30f, 1.02f,
            new Color(0.92f, 0.95f, 0.86f), new Color(1.0f, 0.94f, 0.84f),
            new Color(0.96f, 1.0f, 0.90f), new Color(0.94f, 0.98f, 0.88f),
            4, 5, true, false, 0, new Color(0.85f, 0.90f, 0.95f, 0.22f),
            false, new Color(1.0f, 0.78f, 0.45f), 2.5f
        ),
        ["shadowmere"] = new(
            "Shadowmere",
            new Color(0.05f, 0.05f, 0.09f), new Color(0.14f, 0.11f, 0.18f),
            new Color(0.09f, 0.08f, 0.14f), 0.022f, 0.018f,
            new Color(0.72f, 0.68f, 0.90f), 0.80f, 0.76f,
            new Color(0.58f, 0.56f, 0.66f), new Color(0.65f, 0.62f, 0.72f),
            new Color(0.55f, 0.54f, 0.68f), new Color(0.52f, 0.52f, 0.64f),
            3, 4, true, false, 1, new Color(0.56f, 0.52f, 0.76f, 0.34f),
            true, new Color(0.76f, 0.50f, 1.0f), 2.6f
        ),
        ["town"] = new(
            "Settlement",
            new Color(0.11f, 0.18f, 0.30f), new Color(0.32f, 0.30f, 0.28f),
            new Color(0.16f, 0.20f, 0.26f), 0.012f, 0.008f,
            new Color(1.0f, 0.88f, 0.72f), 1.22f, 0.96f,
            new Color(0.84f, 0.82f, 0.76f), new Color(0.94f, 0.90f, 0.84f),
            new Color(0.90f, 0.94f, 0.86f), new Color(0.86f, 0.90f, 0.82f),
            2, 3, true, false, 0, new Color(0.8f, 0.86f, 0.92f, 0.24f),
            true, new Color(1.0f, 0.74f, 0.40f), 2.4f
        ),
        ["road"] = new(
            "Main Road",
            new Color(0.09f, 0.15f, 0.24f), new Color(0.28f, 0.26f, 0.27f),
            new Color(0.14f, 0.19f, 0.26f), 0.013f, 0.010f,
            new Color(1.0f, 0.85f, 0.65f), 1.20f, 0.94f,
            new Color(0.96f, 0.96f, 0.92f), new Color(1.0f, 0.96f, 0.90f),
            new Color(0.94f, 0.96f, 0.90f), new Color(0.94f, 0.96f, 0.90f),
            4, 5, true, false, 0, new Color(0.75f, 0.84f, 0.92f, 0.26f),
            false, null, 0f
        ),
        ["darkwood"] = new(
            "Darkwood Forest",
            new Color(0.04f, 0.08f, 0.12f), new Color(0.11f, 0.19f, 0.24f),
            new Color(0.09f, 0.17f, 0.22f), 0.023f, 0.019f,
            new Color(0.75f, 0.88f, 0.95f), 0.95f, 0.88f,
            new Color(0.82f, 0.90f, 0.84f), new Color(0.88f, 0.86f, 0.80f),
            new Color(0.92f, 0.96f, 0.94f), new Color(0.88f, 0.94f, 0.88f),
            12, 10, true, true, 2, new Color(0.70f, 0.84f, 0.94f, 0.34f),
            false, new Color(0.95f, 0.84f, 0.60f), 1.6f
        ),
        ["blue_tower"] = new(
            "Blue Tower",
            new Color(0.04f, 0.08f, 0.18f), new Color(0.12f, 0.22f, 0.38f),
            new Color(0.09f, 0.17f, 0.32f), 0.016f, 0.014f,
            new Color(0.72f, 0.86f, 1.0f), 1.05f, 0.95f,
            new Color(0.68f, 0.78f, 0.94f), new Color(0.74f, 0.84f, 1.0f),
            new Color(0.76f, 0.86f, 1.0f), new Color(0.74f, 0.84f, 0.96f),
            5, 5, true, true, 1, new Color(0.55f, 0.80f, 1.0f, 0.34f),
            false, new Color(0.38f, 0.76f, 1.0f), 4.2f
        ),
        ["river"] = new(
            "Waterway & Shores",
            new Color(0.07f, 0.15f, 0.26f), new Color(0.18f, 0.30f, 0.38f),
            new Color(0.12f, 0.22f, 0.30f), 0.016f, 0.013f,
            new Color(0.86f, 0.94f, 1.0f), 1.12f, 0.96f,
            new Color(0.42f, 0.66f, 0.82f), new Color(0.76f, 0.82f, 0.84f),
            new Color(0.84f, 0.94f, 0.88f), new Color(0.78f, 0.92f, 0.86f),
            4, 5, true, false, 2, new Color(0.72f, 0.88f, 0.98f, 0.32f),
            false, new Color(0.50f, 0.82f, 1.0f), 1.8f
        ),
        ["ocean"] = new(
            "Open Sea & Depths",
            new Color(0.03f, 0.10f, 0.22f), new Color(0.09f, 0.24f, 0.38f),
            new Color(0.06f, 0.18f, 0.30f), 0.022f, 0.018f,
            new Color(0.68f, 0.88f, 1.0f), 1.00f, 0.90f,
            new Color(0.24f, 0.48f, 0.72f), new Color(0.32f, 0.58f, 0.80f),
            new Color(0.45f, 0.74f, 0.78f), new Color(0.38f, 0.68f, 0.72f),
            0, 2, false, true, 2, new Color(0.48f, 0.80f, 0.98f, 0.34f),
            false, new Color(0.34f, 0.74f, 0.96f), 2.2f
        ),
        ["beach"] = new(
            "Sandy Shoreline",
            new Color(0.14f, 0.24f, 0.38f), new Color(0.42f, 0.38f, 0.34f),
            new Color(0.22f, 0.28f, 0.34f), 0.011f, 0.008f,
            new Color(1.0f, 0.94f, 0.80f), 1.32f, 1.05f,
            new Color(1.0f, 0.92f, 0.72f), new Color(0.96f, 0.88f, 0.68f),
            new Color(0.88f, 0.94f, 0.78f), new Color(0.86f, 0.90f, 0.72f),
            2, 3, true, false, 1, new Color(0.82f, 0.90f, 0.96f, 0.24f),
            false, null, 0f
        ),
        ["graveyard"] = new(
            "Graveyard & Crypts",
            new Color(0.04f, 0.05f, 0.08f), new Color(0.11f, 0.12f, 0.16f),
            new Color(0.08f, 0.10f, 0.14f), 0.026f, 0.022f,
            new Color(0.68f, 0.74f, 0.86f), 0.76f, 0.72f,
            new Color(0.56f, 0.60f, 0.62f), new Color(0.62f, 0.64f, 0.66f),
            new Color(0.52f, 0.56f, 0.60f), new Color(0.48f, 0.54f, 0.56f),
            5, 6, true, false, 3, new Color(0.66f, 0.74f, 0.84f, 0.42f),
            true, new Color(0.56f, 0.84f, 0.76f), 2.0f
        ),
        ["desert"] = new(
            "Scorching Desert",
            new Color(0.24f, 0.20f, 0.16f), new Color(0.56f, 0.42f, 0.26f),
            new Color(0.42f, 0.32f, 0.20f), 0.014f, 0.011f,
            new Color(1.0f, 0.88f, 0.62f), 1.45f, 1.08f,
            new Color(1.0f, 0.86f, 0.58f), new Color(0.95f, 0.78f, 0.50f),
            new Color(0.88f, 0.80f, 0.56f), new Color(0.84f, 0.74f, 0.48f),
            1, 2, false, false, 1, new Color(0.92f, 0.78f, 0.52f, 0.28f),
            true, new Color(1.0f, 0.74f, 0.36f), 2.0f
        ),
        ["tundra"] = new(
            "Frozen Tundra",
            new Color(0.12f, 0.18f, 0.28f), new Color(0.36f, 0.44f, 0.54f),
            new Color(0.30f, 0.38f, 0.48f), 0.017f, 0.014f,
            new Color(0.88f, 0.94f, 1.0f), 1.24f, 1.06f,
            new Color(0.86f, 0.94f, 1.0f), new Color(0.78f, 0.88f, 0.98f),
            new Color(0.80f, 0.90f, 1.0f), new Color(0.76f, 0.86f, 0.96f),
            3, 2, false, false, 2, new Color(0.86f, 0.94f, 1.0f, 0.38f),
            false, new Color(0.72f, 0.88f, 1.0f), 1.8f
        ),
        ["mountain"] = new(
            "Highlands & Mountains",
            new Color(0.09f, 0.14f, 0.22f), new Color(0.26f, 0.28f, 0.32f),
            new Color(0.16f, 0.19f, 0.24f), 0.015f, 0.012f,
            new Color(0.96f, 0.90f, 0.78f), 1.18f, 0.94f,
            new Color(0.72f, 0.70f, 0.66f), new Color(0.78f, 0.74f, 0.68f),
            new Color(0.72f, 0.78f, 0.72f), new Color(0.68f, 0.72f, 0.66f),
            4, 4, true, false, 1, new Color(0.76f, 0.82f, 0.88f, 0.30f),
            false, null, 0f
        ),
        ["swamp"] = new(
            "Hazy Swamp",
            new Color(0.05f, 0.09f, 0.07f), new Color(0.14f, 0.20f, 0.15f),
            new Color(0.10f, 0.16f, 0.12f), 0.026f, 0.022f,
            new Color(0.76f, 0.88f, 0.72f), 0.88f, 0.84f,
            new Color(0.56f, 0.68f, 0.52f), new Color(0.60f, 0.64f, 0.50f),
            new Color(0.66f, 0.78f, 0.58f), new Color(0.62f, 0.76f, 0.54f),
            8, 10, true, true, 3, new Color(0.60f, 0.78f, 0.58f, 0.40f),
            false, new Color(0.68f, 0.92f, 0.54f), 1.8f
        ),
        ["jungle"] = new(
            "Lush Jungle",
            new Color(0.05f, 0.12f, 0.09f), new Color(0.14f, 0.26f, 0.18f),
            new Color(0.10f, 0.20f, 0.14f), 0.021f, 0.017f,
            new Color(0.90f, 0.98f, 0.78f), 1.06f, 0.94f,
            new Color(0.68f, 0.88f, 0.62f), new Color(0.84f, 0.78f, 0.60f),
            new Color(0.78f, 1.0f, 0.68f), new Color(0.74f, 0.98f, 0.64f),
            13, 12, true, true, 2, new Color(0.66f, 0.90f, 0.72f, 0.30f),
            false, new Color(0.95f, 0.92f, 0.60f), 1.6f
        ),
        ["temple"] = new(
            "Temple & Sanctum",
            new Color(0.07f, 0.07f, 0.12f), new Color(0.18f, 0.16f, 0.22f),
            new Color(0.12f, 0.11f, 0.16f), 0.018f, 0.014f,
            new Color(0.96f, 0.86f, 0.72f), 0.92f, 0.84f,
            new Color(0.76f, 0.74f, 0.70f), new Color(0.86f, 0.82f, 0.76f),
            new Color(0.74f, 0.74f, 0.78f), new Color(0.72f, 0.72f, 0.74f),
            0, 1, false, true, 1, new Color(0.82f, 0.78f, 0.92f, 0.28f),
            true, new Color(1.0f, 0.74f, 0.42f), 3.4f
        ),
        ["sewer"] = new(
            "Sewers & Drains",
            new Color(0.02f, 0.04f, 0.03f), new Color(0.06f, 0.10f, 0.07f),
            new Color(0.05f, 0.09f, 0.06f), 0.030f, 0.024f,
            new Color(0.56f, 0.72f, 0.56f), 0.52f, 0.60f,
            new Color(0.42f, 0.50f, 0.40f), new Color(0.48f, 0.54f, 0.44f),
            new Color(0.45f, 0.56f, 0.44f), new Color(0.46f, 0.58f, 0.42f),
            0, 3, false, false, 3, new Color(0.52f, 0.70f, 0.48f, 0.40f),
            true, new Color(0.62f, 0.84f, 0.44f), 2.4f
        ),
        ["volcanic"] = new(
            "Volcanic Craters",
            new Color(0.10f, 0.03f, 0.02f), new Color(0.32f, 0.11f, 0.06f),
            new Color(0.22f, 0.08f, 0.05f), 0.022f, 0.018f,
            new Color(1.0f, 0.62f, 0.34f), 1.05f, 0.78f,
            new Color(0.46f, 0.34f, 0.30f), new Color(0.68f, 0.38f, 0.24f),
            new Color(0.52f, 0.38f, 0.34f), new Color(0.56f, 0.36f, 0.28f),
            0, 1, false, false, 2, new Color(0.92f, 0.46f, 0.24f, 0.36f),
            true, new Color(1.0f, 0.42f, 0.16f), 3.8f
        ),
        ["cave"] = new(
            "Caverns & Mines",
            new Color(0.02f, 0.03f, 0.05f), new Color(0.07f, 0.08f, 0.11f),
            new Color(0.05f, 0.06f, 0.09f), 0.028f, 0.022f,
            new Color(0.66f, 0.72f, 0.84f), 0.55f, 0.62f,
            new Color(0.48f, 0.48f, 0.52f), new Color(0.58f, 0.54f, 0.50f),
            new Color(0.50f, 0.52f, 0.56f), new Color(0.48f, 0.52f, 0.50f),
            0, 2, false, false, 2, new Color(0.56f, 0.64f, 0.74f, 0.32f),
            true, new Color(1.0f, 0.68f, 0.34f), 2.8f
        ),
        ["dungeon"] = new(
            "Stone Dungeon",
            new Color(0.03f, 0.03f, 0.05f), new Color(0.09f, 0.08f, 0.12f),
            new Color(0.06f, 0.06f, 0.09f), 0.026f, 0.020f,
            new Color(0.76f, 0.72f, 0.68f), 0.58f, 0.64f,
            new Color(0.54f, 0.52f, 0.54f), new Color(0.64f, 0.60f, 0.56f),
            new Color(0.54f, 0.54f, 0.58f), new Color(0.50f, 0.52f, 0.52f),
            0, 1, false, false, 1, new Color(0.62f, 0.62f, 0.72f, 0.30f),
            true, new Color(1.0f, 0.64f, 0.28f), 3.2f
        ),
        ["planar"] = new(
            "Planar Rift",
            new Color(0.10f, 0.02f, 0.14f), new Color(0.28f, 0.08f, 0.32f),
            new Color(0.18f, 0.05f, 0.22f), 0.022f, 0.018f,
            new Color(0.92f, 0.56f, 1.0f), 1.02f, 0.86f,
            new Color(0.58f, 0.42f, 0.72f), new Color(0.76f, 0.48f, 0.86f),
            new Color(0.72f, 0.46f, 0.88f), new Color(0.68f, 0.42f, 0.82f),
            2, 2, false, true, 2, new Color(0.86f, 0.46f, 1.0f, 0.38f),
            true, new Color(0.90f, 0.36f, 1.0f), 4.0f
        ),
    };

    public static BiomeVisualProfile ForBiome(string biome)
    {
        if (!string.IsNullOrWhiteSpace(biome) && Profiles.TryGetValue(biome, out var profile))
        {
            return profile;
        }
        return Profiles["road"];
    }
}
