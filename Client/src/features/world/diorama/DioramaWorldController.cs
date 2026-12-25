using Godot;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Approach A Prototype: 2.5D Hand-Painted Painterly Cutouts Placed in a Real 3D Room Graph.
/// Exact 21-room route from Silvermere East Gate (1/1382) -> Main Road -> Darkwood Forest -> Blue Tower (1/2327).
/// </summary>
public partial class DioramaWorldController : Node3D
{
    private const float RoomSpacing = 16.0f;
    private const float EyeHeight = 2.05f;

    private static readonly string[] EightDirs = { "N", "NE", "E", "SE", "S", "SW", "W", "NW" };
    private static readonly float[] EightDirYawsDeg = { 0f, -45f, -90f, -135f, 180f, 135f, 90f, 45f };
    private static readonly float[] ThreePitchDeg = { -15f, 0f, 15f };
    private static readonly string[] PitchLabels = { "Looking Down", "Eye Level", "Looking Up" };

    private sealed record RoomDef(
        int Index, string Id, string Name, string Biome, int Gx, int Gz,
        Dictionary<string, int> Exits, string Desc
    );

    private static readonly RoomDef[] Rooms =
    {
        new(0,  "1/1382", "Main Road, Silvermere Gates",     "gate",     0,  0, new() { ["E"] = 1 },               "The weathered limestone towers of Silvermere's East Gate rise behind you as the dirt trail stretches east."),
        new(1,  "1/1383", "Main Road",                       "road",     1,  0, new() { ["W"] = 0, ["E"] = 2 },    "A broad cart-rutted dirt road runs east across open twilight fields."),
        new(2,  "1/1388", "Main Road",                       "road",     2,  0, new() { ["W"] = 1, ["E"] = 3 },    "Mossy cobblestones peek through damp earth along the eastern highway."),
        new(3,  "1/1389", "Main Road",                       "road",     3,  0, new() { ["W"] = 2, ["E"] = 4 },    "Far to the east, the dark silhouette of Darkwood Forest gathers on the horizon."),
        new(4,  "1/1390", "Main Road",                       "road",     4,  0, new() { ["W"] = 3, ["E"] = 5 },    "Cool evening air drifts across the road from the approaching woods."),
        new(5,  "1/1391", "Main Road",                       "road",     5,  0, new() { ["W"] = 4, ["E"] = 6 },    "Mossy boulders and wild ferns creep closer as the road nears a sharp bend."),
        new(6,  "1/1392", "Main Road",                       "road",     6,  0, new() { ["W"] = 5, ["SE"] = 7 },   "The dirt road curves southeast around dense undergrowth."),
        new(7,  "1/1393", "Main Road",                       "road",     7,  1, new() { ["NW"] = 6, ["E"] = 8 },   "Emerging from the bend, the trail straightens east toward the eaves of Darkwood."),
        new(8,  "1/1394", "Main Road",                       "road",     8,  1, new() { ["W"] = 7, ["E"] = 9 },    "Ancient oaks cast long shadows across the rutted trail."),
        new(9,  "1/1395", "Main Road",                       "road",     9,  1, new() { ["W"] = 8, ["SE"] = 10 },  "Wisps of cool blue forest mist curl across the dirt toward a ruined stone archway ahead."),
        new(10, "1/1396", "Main Road, Forest Entry",         "entry",   10,  2, new() { ["NW"] = 9, ["SE"] = 11 }, "An ancient mossy stone archway and flickering brazier mark the threshold of Darkwood Forest."),
        new(11, "1/1397", "Darkwood Forest, Main Road",      "forest",  11,  3, new() { ["NW"] = 10, ["E"] = 12 }, "Towering gnarled oaks arch overhead while pale god rays pierce the misty canopy."),
        new(12, "1/1398", "Darkwood Forest, Main Road",      "forest",  12,  3, new() { ["W"] = 11, ["SE"] = 13 }, "Low-lying mist curls around mossy roots, ferns, and fallen hollow logs."),
        new(13, "1/1399", "Darkwood Forest, Main Road",      "forest",  13,  4, new() { ["NW"] = 12, ["SE"] = 14 },"Lush ferns and thick darkwood undergrowth close tightly around the winding path."),
        new(14, "1/1400", "Darkwood Forest, Main Road",      "forest",  14,  5, new() { ["NW"] = 13, ["E"] = 15 }, "Lichen hangs in tattered veils from twisted boughs overhead."),
        new(15, "1/1401", "Darkwood Forest, Main Road",      "forest",  15,  5, new() { ["W"] = 14, ["SE"] = 16 }, "A cold draft drifts down the southeast trail. Something stirs in the mist ahead..."),
        new(16, "1/1402", "Darkwood Forest, Main Road",      "forest",  16,  6, new() { ["NW"] = 15, ["SE"] = 17 },"A shadowed hollow beneath ancient oaks where Darkwood wolves stalk travelers."),
        new(17, "1/1403", "Darkwood Forest, Main Road",      "forest",  17,  7, new() { ["NW"] = 16, ["S"] = 18 }, "The trail turns south. Faint sapphire light glimmers through gaps in the distant trees."),
        new(18, "1/1404", "Darkwood Forest, Fork",           "forest",  17,  8, new() { ["N"] = 17, ["SW"] = 19 }, "A mossy fork in the Darkwood trail leads southwest toward a moonlit clearing."),
        new(19, "1/2326", "Darkwood Forest, Small Clearing", "clearing",16,  9, new() { ["NE"] = 18, ["W"] = 20 }, "The ancient canopy parts! Directly west rises the soaring sapphire spire of the Blue Tower."),
        new(20, "1/2327", "Blue Tower, Bottom Floor",        "tower",   15,  9, new() { ["E"] = 19 },              "You stand before the glowing arcane doorway of the Blue Tower, bathed in cool sapphire light."),
    };

    // Centralized O(1) art registry
    private readonly IArtAssetRegistry _art = new ArtAssetRegistry();

    // Scene nodes
    private Camera3D _camera = null!;
    private OmniLight3D _playerLantern = null!;
    private WorldEnvironment _worldEnv = null!;
    private DirectionalLight3D _sunLight = null!;
    private readonly List<AnimatedEntityCutout> _entities = new();
    private readonly List<(Sprite3D Sprite, float BaseX, float Phase)> _mistPuffs = new();

    // HUD
    private Label _roomTitleLabel = null!;
    private Label _roomMetaLabel = null!;
    private Label _pitchBadge = null!;
    private RichTextLabel _mudLog = null!;
    private HBoxContainer _exitsBar = null!;
    private DioramaCompassControl _compass = null!;

    // Player navigation state
    private int _currentRoomIndex = 0;
    private int _dirIndex = 2; // East
    private int _pitchLevel = 1; // Eye Level
    private float _currentYawRad;
    private float _currentPitchRad;

    private Vector3 _playerPos;
    private Vector3 _glideFrom;
    private Vector3 _glideTo;
    private float _glideProgress = 1f;
    private int _pendingDestRoom = -1;

    private bool _isDragging;
    private Vector2 _dragAccum;
    private float _time;

    public override void _Ready()
    {
        LoadTextures();
        BuildEnvironmentAndRig();
        Build25DWorld();
        BuildHud();

        TeleportToRoom(0);
    }

    private void LoadTextures()
    {
        _art.Preload(
            (ArtCategory.Terrain, "ground_floor"),
            (ArtCategory.Terrain, "ground_floor_normal"),
            (ArtCategory.Terrain, "dirt_trail"),
            (ArtCategory.Terrain, "dirt_trail_normal"),
            (ArtCategory.Environment, "oak_1"),
            (ArtCategory.Environment, "undergrowth"),
            (ArtCategory.Environment, "grass_tuft"),
            (ArtCategory.Environment, "ground_mist"),
            (ArtCategory.Environment, "god_ray"),
            (ArtCategory.Landmarks, "silvermere_gate"),
            (ArtCategory.Landmarks, "ruin_arch"),
            (ArtCategory.Landmarks, "blue_tower"),
            (ArtCategory.Monsters, "shadow_wolf"),
            (ArtCategory.Monsters, "orc_rogue"),
            (ArtCategory.Npcs, "jorah_mage")
        );
    }

    private void BuildEnvironmentAndRig()
    {
        var skyMat = new ProceduralSkyMaterial
        {
            SkyTopColor = new Color(0.05f, 0.09f, 0.15f),
            SkyHorizonColor = new Color(0.14f, 0.23f, 0.29f),
            GroundBottomColor = new Color(0.04f, 0.06f, 0.06f),
            GroundHorizonColor = new Color(0.11f, 0.17f, 0.21f),
        };
        var env = new Godot.Environment
        {
            BackgroundMode = Godot.Environment.BGMode.Sky,
            Sky = new Sky { SkyMaterial = skyMat },
            AmbientLightSource = Godot.Environment.AmbientSource.Sky,
            AmbientLightSkyContribution = 0.7f,
            AmbientLightColor = new Color(0.55f, 0.7f, 0.78f),
            AmbientLightEnergy = 0.92f,
            FogEnabled = true,
            FogMode = Godot.Environment.FogModeEnum.Exponential,
            FogLightColor = new Color(0.11f, 0.18f, 0.23f),
            FogDensity = 0.02f,
            VolumetricFogEnabled = true,
            VolumetricFogDensity = 0.015f,
            VolumetricFogAlbedo = new Color(0.56f, 0.74f, 0.85f),
            GlowEnabled = true,
            GlowIntensity = 0.55f,
            GlowBloom = 0.16f,
            TonemapMode = Godot.Environment.ToneMapper.Aces,
            TonemapExposure = 1.08f,
        };
        _worldEnv = new WorldEnvironment { Environment = env };
        AddChild(_worldEnv);

        _sunLight = new DirectionalLight3D
        {
            LightColor = new Color(0.96f, 0.86f, 0.72f),
            LightEnergy = 1.15f,
            RotationDegrees = new Vector3(-42, 32, 0),
        };
        AddChild(_sunLight);

        _camera = new Camera3D { Fov = 62f, Near = 0.1f, Far = 200f };
        AddChild(_camera);
        _camera.MakeCurrent();

        _playerLantern = new OmniLight3D
        {
            LightColor = new Color(1.0f, 0.84f, 0.58f),
            LightEnergy = 1.6f,
            OmniRange = 16.0f,
        };
        AddChild(_playerLantern);
    }

    private static Vector3 RoomPos(RoomDef r) => new(r.Gx * RoomSpacing, 0f, r.Gz * RoomSpacing);

    private void Build25DWorld()
    {
        var texGround = _art.Get(ArtCategory.Terrain, "ground_floor");
        var texGroundNormal = _art.Get(ArtCategory.Terrain, "ground_floor_normal");
        var texTrail = _art.Get(ArtCategory.Terrain, "dirt_trail");
        var texTrailNormal = _art.Get(ArtCategory.Terrain, "dirt_trail_normal");
        var texGrassTuft = _art.Get(ArtCategory.Environment, "grass_tuft");
        var texOak = _art.Get(ArtCategory.Environment, "oak_1");
        var texUndergrowth = _art.Get(ArtCategory.Environment, "undergrowth");
        var texMist = _art.Get(ArtCategory.Environment, "ground_mist");
        var texGodRay = _art.Get(ArtCategory.Environment, "god_ray");
        var texGate = _art.Get(ArtCategory.Landmarks, "silvermere_gate");
        var texRuinArch = _art.Get(ArtCategory.Landmarks, "ruin_arch");
        var texBlueTower = _art.Get(ArtCategory.Landmarks, "blue_tower");

        // 1. Single unbroken continuous painted forest/meadow ground plane with normal map
        var groundMat = new StandardMaterial3D
        {
            AlbedoTexture = texGround,
            NormalEnabled = true,
            NormalTexture = texGroundNormal,
            NormalScale = 1.15f,
            Roughness = 0.94f,
            Uv1Scale = new Vector3(48, 48, 1),
            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
        };
        var ground = new MeshInstance3D
        {
            Mesh = new PlaneMesh { Size = new Vector2(560, 420) },
            MaterialOverride = groundMat,
            Position = new Vector3(140, 0f, 75),
        };
        AddChild(ground);

        // Collect all road segments for trail rendering & clearance checks
        var segments = new List<(Vector3 A, Vector3 B)>();
        var drawn = new HashSet<string>();

        var trailMat = new StandardMaterial3D
        {
            AlbedoTexture = texTrail,
            NormalEnabled = true,
            NormalTexture = texTrailNormal,
            NormalScale = 1.35f,
            Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
            Roughness = 0.92f,
            Uv1Scale = new Vector3(1, 2.2f, 1),
            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
        };

        var tuftRng = new Random(777);
        foreach (var r in Rooms)
        {
            var p1 = RoomPos(r);
            foreach (var destIdx in r.Exits.Values)
            {
                string key = $"{Math.Min(r.Index, destIdx)}-{Math.Max(r.Index, destIdx)}";
                if (!drawn.Add(key)) continue;
                var p2 = RoomPos(Rooms[destIdx]);
                segments.Add((p1, p2));

                // Wide feathered hand-painted dirt & cobblestone trail ribbon connecting p1 -> p2
                var delta = p2 - p1;
                float len = delta.Length() + 3.6f;
                var seg = new MeshInstance3D
                {
                    Mesh = new PlaneMesh { Size = new Vector2(8.2f, len) },
                    MaterialOverride = trailMat,
                    Position = (p1 + p2) * 0.5f + new Vector3(0, 0.03f, 0),
                    Rotation = new Vector3(0, Mathf.Atan2(delta.X, delta.Z), 0),
                };
                AddChild(seg);

                // Scatter static 2.5D crossed wild grass tufts hugging both borders of the dirt trail!
                var dirNorm = delta.Normalized();
                var perp = new Vector3(-dirNorm.Z, 0, dirNorm.X);
                int tufts = 5;
                for (int t = 1; t <= tufts; t++)
                {
                    float frac = t / (float)(tufts + 1);
                    var along = p1.Lerp(p2, frac);
                    foreach (float side in new[] { -1f, 1f })
                    {
                        float lateral = 2.65f + (float)tuftRng.NextDouble() * 1.45f;
                        var tPos = along + perp * (side * lateral);
                        float h = 0.85f + (float)tuftRng.NextDouble() * 0.5f;
                        AddChild(CreateStaticCrossedCutout(texGrassTuft, tPos, heightMeters: h, rotY: (float)(tuftRng.NextDouble() * Mathf.Pi), flipH: tuftRng.Next(2) == 0));
                    }
                }
            }
        }

        float DistToRoad(float x, float z)
        {
            float best = float.MaxValue;
            foreach (var (a, b) in segments)
            {
                var ab = new Vector2(b.X - a.X, b.Z - a.Z);
                var ap = new Vector2(x - a.X, z - a.Z);
                float lenSq = ab.LengthSquared();
                float t = lenSq > 0.001f ? Mathf.Clamp(ap.Dot(ab) / lenSq, 0f, 1f) : 0f;
                float d = (ap - ab * t).Length();
                if (d < best) best = d;
            }
            return best;
        }

        // 2. LANDMARK 1: Monumental Hand-Painted Silvermere East Gate (West of Room 0)
        var gatePos = RoomPos(Rooms[0]) + new Vector3(-8.5f, 0, 0);
        var gateSprite = CreateCutoutSprite(texGate, gatePos, heightMeters: 15.5f, billboard: false, rotY: Mathf.Pi * 0.5f);
        AddChild(gateSprite);
        AddChild(new OmniLight3D { LightColor = new Color(1.0f, 0.68f, 0.3f), LightEnergy = 4.0f, OmniRange = 22f, Position = gatePos + new Vector3(2.5f, 5.0f, -3.2f) });
        AddChild(new OmniLight3D { LightColor = new Color(1.0f, 0.68f, 0.3f), LightEnergy = 4.0f, OmniRange = 22f, Position = gatePos + new Vector3(2.5f, 5.0f, 3.2f) });

        // 3. LANDMARK 2: Hand-Painted Mossy Ruin Archway at Forest Entry (Room 10: 1/1396) — walk straight THROUGH it!
        var entryPos = RoomPos(Rooms[10]);
        var archSprite = CreateCutoutSprite(texRuinArch, entryPos + new Vector3(2.2f, 0, 2.2f), heightMeters: 9.8f, billboard: false, rotY: -Mathf.Pi * 0.25f);
        AddChild(archSprite);
        AddChild(new OmniLight3D { LightColor = new Color(1.0f, 0.64f, 0.24f), LightEnergy = 4.8f, OmniRange = 19f, Position = entryPos + new Vector3(2.8f, 2.4f, 2.8f) });

        // 4. LANDMARK 3: Soaring Hand-Painted Blue Tower (Room 20: 1/2327, facing East toward Small Clearing 1/2326!)
        var towerPos = RoomPos(Rooms[20]) + new Vector3(-5.5f, 0, 0);
        var towerSprite = CreateCutoutSprite(texBlueTower, towerPos, heightMeters: 26.0f, billboard: false, rotY: Mathf.Pi * 0.5f);
        AddChild(towerSprite);
        AddChild(new OmniLight3D { LightColor = new Color(0.38f, 0.74f, 1.0f), LightEnergy = 6.5f, OmniRange = 36f, Position = towerPos + new Vector3(4.5f, 8.5f, 0) });
        AddChild(new OmniLight3D { LightColor = new Color(0.42f, 0.82f, 1.0f), LightEnergy = 4.0f, OmniRange = 18f, Position = towerPos + new Vector3(3.5f, 2.2f, 0) });

        // 5. Populate Lush 2.5D Painterly Cutouts Along Every Room & Corridor!
        var rng = new Random(4242);
        foreach (var r in Rooms)
        {
            var center = RoomPos(r);

            if (r.Biome is "gate" or "road")
            {
                int bushCount = 6;
                for (int i = 0; i < bushCount; i++)
                {
                    float ang = (i / (float)bushCount) * Mathf.Tau + (float)rng.NextDouble() * 0.4f;
                    float dist = 4.6f + (float)rng.NextDouble() * 5.0f;
                    float x = center.X + MathF.Cos(ang) * dist;
                    float z = center.Z + MathF.Sin(ang) * dist;
                    if (DistToRoad(x, z) > 3.6f && x > -4f)
                    {
                        var bush = CreateStaticCrossedCutout(texUndergrowth, new Vector3(x, 0, z), 2.5f + (float)rng.NextDouble() * 1.1f, rotY: (float)(rng.NextDouble() * Mathf.Pi), flipH: rng.Next(2) == 0);
                        AddChild(bush);
                    }
                }

                int oakCount = r.Index >= 7 ? 7 : 3;
                float minDist = r.Index >= 8 ? 6.8f : 11.5f;
                for (int i = 0; i < oakCount; i++)
                {
                    float ang = (float)(rng.NextDouble() * Mathf.Tau);
                    float dist = minDist + (float)rng.NextDouble() * 12.0f;
                    float x = center.X + MathF.Cos(ang) * dist;
                    float z = center.Z + MathF.Sin(ang) * dist;
                    if (DistToRoad(x, z) > 5.0f && x > 2f)
                    {
                        var oak = CreateStaticCrossedCutout(texOak, new Vector3(x, 0, z), 10.5f + (float)rng.NextDouble() * 3.5f, rotY: (float)(rng.NextDouble() * Mathf.Pi), flipH: rng.Next(2) == 0);
                        AddChild(oak);
                    }
                }
            }
            else if (r.Biome is "entry" or "forest" or "clearing")
            {
                bool isClearing = r.Biome == "clearing";

                int oakCount = isClearing ? 9 : 16;
                for (int i = 0; i < oakCount; i++)
                {
                    float ang = (i / (float)oakCount) * Mathf.Tau + (float)rng.NextDouble() * 0.35f;
                    float ring = (i % 3) switch { 0 => 5.6f, 1 => 9.5f, _ => 14.5f };
                    float dist = (isClearing ? ring + 3.5f : ring) + (float)rng.NextDouble() * 2.5f;
                    float x = center.X + MathF.Cos(ang) * dist;
                    float z = center.Z + MathF.Sin(ang) * dist;
                    if (DistToRoad(x, z) > 4.2f)
                    {
                        float h = 11.0f + (float)rng.NextDouble() * 4.2f;
                        float shade = (i % 3) == 2 ? 0.72f : (i % 3) == 1 ? 0.86f : 1.0f;
                        var tint = new Color(shade, shade * 1.02f, shade * 1.05f);
                        var oak = CreateStaticCrossedCutout(texOak, new Vector3(x, 0, z), h, rotY: (float)(rng.NextDouble() * Mathf.Pi), flipH: rng.Next(2) == 0, modulate: tint);
                        AddChild(oak);
                    }
                }

                int bushCount = isClearing ? 8 : 14;
                for (int i = 0; i < bushCount; i++)
                {
                    float ang = (i / (float)bushCount) * Mathf.Tau + (float)rng.NextDouble() * 0.3f;
                    float dist = 4.2f + (float)rng.NextDouble() * 5.8f;
                    float x = center.X + MathF.Cos(ang) * dist;
                    float z = center.Z + MathF.Sin(ang) * dist;
                    if (DistToRoad(x, z) > 3.2f)
                    {
                        var bush = CreateStaticCrossedCutout(texUndergrowth, new Vector3(x, 0, z), 2.7f + (float)rng.NextDouble() * 1.3f, rotY: (float)(rng.NextDouble() * Mathf.Pi), flipH: rng.Next(2) == 0);
                        AddChild(bush);
                    }
                }

                if (!isClearing && r.Index % 2 == 0)
                {
                    var rayMat = new StandardMaterial3D
                    {
                        AlbedoTexture = texGodRay,
                        Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
                        BlendMode = BaseMaterial3D.BlendModeEnum.Add,
                        ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
                        DepthDrawMode = BaseMaterial3D.DepthDrawModeEnum.Disabled,
                        CullMode = BaseMaterial3D.CullModeEnum.Disabled,
                        AlbedoColor = new Color(0.82f, 0.94f, 1.0f, 0.5f),
                    };
                    var ray = new MeshInstance3D
                    {
                        Mesh = new PlaneMesh { Size = new Vector2(5.2f, 16.5f) },
                        MaterialOverride = rayMat,
                        Position = center + new Vector3((float)(rng.NextDouble() - 0.5) * 3f, 7.2f, (float)(rng.NextDouble() - 0.5) * 3f),
                        RotationDegrees = new Vector3(70, (float)(rng.NextDouble() * 180), 22),
                    };
                    AddChild(ray);

                    AddChild(new OmniLight3D
                    {
                        LightColor = new Color(1.0f, 0.84f, 0.58f),
                        LightEnergy = 2.2f,
                        OmniRange = 13f,
                        Position = center + new Vector3(0, 4.2f, 0),
                    });
                }

                for (int m = 0; m < 2; m++)
                {
                    float mx = center.X + (float)(rng.NextDouble() - 0.5) * 9f;
                    float mz = center.Z + (float)(rng.NextDouble() - 0.5) * 9f;
                    var mist = new Sprite3D
                    {
                        Texture = texMist,
                        PixelSize = 0.036f,
                        Billboard = BaseMaterial3D.BillboardModeEnum.FixedY,
                        Shaded = false,
                        NoDepthTest = false,
                        Modulate = new Color(0.7f, 0.84f, 0.94f, 0.36f),
                        Position = new Vector3(mx, 1.15f, mz),
                    };
                    AddChild(mist);
                    _mistPuffs.Add((mist, mx, (float)(rng.NextDouble() * Mathf.Tau)));
                }
            }
        }

        // 6. Also flank midpoints of all DIAGONAL road segments with oaks & undergrowth so diagonal corridors feel lush!
        foreach (var (a, b) in segments)
        {
            if (MathF.Abs(b.X - a.X) > 1f && MathF.Abs(b.Z - a.Z) > 1f)
            {
                var mid = (a + b) * 0.5f;
                var dir = (b - a).Normalized();
                var perp = new Vector3(-dir.Z, 0, dir.X);
                foreach (float side in new[] { -1f, 1f })
                {
                    AddChild(CreateStaticCrossedCutout(texUndergrowth, mid + perp * (side * 4.8f), 3.1f, rotY: 0.4f, flipH: side < 0));
                    if (mid.X > 130f)
                    {
                        AddChild(CreateStaticCrossedCutout(texOak, mid + perp * (side * 7.2f), 12.2f, rotY: 0.6f, flipH: side > 0));
                    }
                }
            }
        }

        // 7. Place Monsters & NPCs along a comfortable ROOM-EDGE ARC (4.8m - 5.8m from room center)
        //    Supports multiple overlapping monsters/NPCs per room cleanly!
        var roster = new (int RoomIdx, string Name, ArtCategory Cat, string ArtKey, bool Hostile, float Height)[]
        {
            // Room 6 (1/1392): Two-mob roadside ambush (Orc Rogue + Shadow Wolf!)
            (6,  "Orc Rogue",   ArtCategory.Monsters, "orc_rogue",   true,  2.35f),
            (6,  "Shadow Wolf", ArtCategory.Monsters, "shadow_wolf", true,  2.05f),
            // Room 12 (1/1398): Single prowling Shadow Wolf on forest edge
            (12, "Shadow Wolf", ArtCategory.Monsters, "shadow_wolf", true,  2.15f),
            // Room 16 (1/1402): Multi-mob Darkwood Lair pack (3 overlapping creatures!)
            (16, "Orc Rogue",   ArtCategory.Monsters, "orc_rogue",   true,  2.35f),
            (16, "Shadow Wolf", ArtCategory.Monsters, "shadow_wolf", true,  2.1f),
            (16, "Shadow Wolf", ArtCategory.Monsters, "shadow_wolf", true,  1.95f),
            // Room 18 (1/1404): Two-wolf pack at the Darkwood Fork
            (18, "Shadow Wolf", ArtCategory.Monsters, "shadow_wolf", true,  2.15f),
            (18, "Shadow Wolf", ArtCategory.Monsters, "shadow_wolf", true,  2.0f),
        };

        var fallbackMobTex = _art.Get(ArtCategory.Monsters, "shadow_wolf");
        foreach (var group in roster.GroupBy(e => e.RoomIdx))
        {
            var room = Rooms[group.Key];
            var center = RoomPos(room);
            var list = group.ToList();

            // Aim the room-edge arc along the room's primary forward direction (toward next room or tower)
            Vector3 forwardDir = new Vector3(1, 0, 0);
            foreach (var kv in room.Exits)
            {
                if (kv.Value > room.Index)
                {
                    forwardDir = (RoomPos(Rooms[kv.Value]) - center).Normalized();
                    break;
                }
            }
            if (room.Index == 20) forwardDir = new Vector3(-1, 0, 0); // Face toward Blue Tower doorway

            float baseAngle = Mathf.Atan2(forwardDir.Z, forwardDir.X);
            int count = list.Count;

            for (int i = 0; i < count; i++)
            {
                var item = list[i];
                // Fan out near the outer edge of the room (4.9m - 5.7m radius) with slight depth stagger so overlapping sprites layer naturally!
                float spreadRad = count == 1 ? 0.14f : Mathf.DegToRad(Mathf.Min(68f, 26f * (count - 1)));
                float t = count == 1 ? 0.5f : i / (float)(count - 1);
                float angle = baseAngle + Mathf.Lerp(-spreadRad * 0.5f, spreadRad * 0.5f, t);
                float radius = 4.95f + (i % 2) * 0.65f; // Staggered front/back depth avoids Z-fighting!

                var pos = center + new Vector3(MathF.Cos(angle) * radius, 0f, MathF.Sin(angle) * radius);
                var tex = _art.TryGet(item.Cat, item.ArtKey) ?? fallbackMobTex;
                var entity = new AnimatedEntityCutout
                {
                    RoomIndex = item.RoomIdx,
                    EntityName = item.Name,
                    Hostile = item.Hostile,
                    Position = pos,
                };
                entity.Setup(tex, item.Height, flipH: i % 2 == 1, seed: item.RoomIdx * 101 + i * 37);
                AddChild(entity);
                _entities.Add(entity);
            }
        }
    }

    /// <summary>
    /// Creates a completely static 2-plane crossed 2.5D cutout so trees/bushes/grass NEVER rotate
    /// or swap foreground/background depth when the player turns, while looking full from all angles!
    /// </summary>
    private static Node3D CreateStaticCrossedCutout(Texture2D tex, Vector3 groundPos, float heightMeters, float rotY = 0f, bool flipH = false, Color? modulate = null)
    {
        var holder = new Node3D { Position = groundPos, Rotation = new Vector3(0, rotY, 0) };
        var cardA = CreateCutoutSprite(tex, Vector3.Zero, heightMeters, billboard: false, rotY: 0f, flipH: flipH);
        var cardB = CreateCutoutSprite(tex, Vector3.Zero, heightMeters, billboard: false, rotY: Mathf.Pi * 0.5f, flipH: !flipH);
        if (modulate.HasValue)
        {
            cardA.Modulate = modulate.Value;
            cardB.Modulate = modulate.Value;
        }
        holder.AddChild(cardA);
        holder.AddChild(cardB);
        return holder;
    }

    private static Sprite3D CreateCutoutSprite(Texture2D tex, Vector3 groundPos, float heightMeters, bool billboard, float rotY = 0f, bool flipH = false)
    {
        float pixelSize = heightMeters / Math.Max(1, tex.GetHeight());
        return new Sprite3D
        {
            Texture = tex,
            PixelSize = pixelSize,
            Centered = true,
            Offset = new Vector2(0, tex.GetHeight() * 0.5f), // Ground anchor at exact bottom of sprite!
            Position = groundPos,
            Rotation = new Vector3(0, rotY, 0),
            FlipH = flipH,
            Shaded = true,
            AlphaCut = SpriteBase3D.AlphaCutMode.OpaquePrepass,
            AlphaScissorThreshold = 0.42f,
            Billboard = billboard ? BaseMaterial3D.BillboardModeEnum.FixedY : BaseMaterial3D.BillboardModeEnum.Disabled,
        };
    }

    private void BuildHud()
    {
        var canvas = new CanvasLayer();
        AddChild(canvas);

        var root = new Control { AnchorRight = 1, AnchorBottom = 1, MouseFilter = Control.MouseFilterEnum.Ignore };
        canvas.AddChild(root);

        // Top Bar
        var topPanel = new PanelContainer { AnchorRight = 1, OffsetLeft = 14, OffsetTop = 12, OffsetRight = -14, OffsetBottom = 72 };
        var topBox = new HBoxContainer();
        topBox.AddThemeConstantOverride("separation", 10);
        topPanel.AddChild(topBox);

        var titleCol = new VBoxContainer { SizeFlagsHorizontal = Control.SizeFlags.ExpandFill };
        _roomTitleLabel = new Label { Text = "Main Road, Silvermere Gates" };
        _roomTitleLabel.AddThemeFontSizeOverride("font_size", 18);
        _roomTitleLabel.AddThemeColorOverride("font_color", new Color(0.94f, 0.8f, 0.46f));
        titleCol.AddChild(_roomTitleLabel);

        _roomMetaLabel = new Label { Text = "Approach A: 2.5D Painterly Cutouts in 3D" };
        _roomMetaLabel.AddThemeFontSizeOverride("font_size", 12);
        _roomMetaLabel.AddThemeColorOverride("font_color", new Color(0.65f, 0.74f, 0.84f));
        titleCol.AddChild(_roomMetaLabel);
        topBox.AddChild(titleCol);

        var jumps = new (string Label, int Idx)[]
        {
            ("Silvermere Gate", 0),
            ("Mid Road", 5),
            ("Forest Entry", 10),
            ("Darkwood Lair", 15),
            ("Tower Clearing", 19),
            ("Blue Tower", 20),
        };
        foreach (var (lbl, idx) in jumps)
        {
            var btn = new Button { Text = lbl };
            btn.Pressed += () => TeleportToRoom(idx);
            topBox.AddChild(btn);
        }
        root.AddChild(topPanel);

        // 3D North Compass
        _compass = new DioramaCompassControl
        {
            AnchorLeft = 1, AnchorRight = 1,
            OffsetLeft = -108, OffsetTop = 86, OffsetRight = -16, OffsetBottom = 186,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        root.AddChild(_compass);

        _pitchBadge = new Label
        {
            AnchorLeft = 1, AnchorRight = 1,
            OffsetLeft = -260, OffsetTop = 192, OffsetRight = -16, OffsetBottom = 236,
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        _pitchBadge.AddThemeFontSizeOverride("font_size", 12);
        _pitchBadge.AddThemeColorOverride("font_color", new Color(0.86f, 0.9f, 0.96f));
        root.AddChild(_pitchBadge);

        // Bottom Panel: Exits + MUD Log
        var bottomPanel = new PanelContainer { AnchorTop = 1, AnchorRight = 1, AnchorBottom = 1, OffsetLeft = 14, OffsetTop = -172, OffsetRight = -14, OffsetBottom = -12 };
        var bottomCol = new VBoxContainer();
        bottomCol.AddThemeConstantOverride("separation", 6);
        bottomPanel.AddChild(bottomCol);

        _exitsBar = new HBoxContainer();
        _exitsBar.AddThemeConstantOverride("separation", 8);
        bottomCol.AddChild(_exitsBar);

        _mudLog = new RichTextLabel { BbcodeEnabled = true, ScrollFollowing = true, SizeFlagsVertical = Control.SizeFlags.ExpandFill, CustomMinimumSize = new Vector2(0, 102) };
        bottomCol.AddChild(_mudLog);
        root.AddChild(bottomPanel);
    }

    private void TeleportToRoom(int idx)
    {
        _currentRoomIndex = idx;
        _glideProgress = 1f;
        _pendingDestRoom = -1;
        _playerPos = RoomPos(Rooms[idx]) + new Vector3(0, EyeHeight, 0);

        // Face forward along the route automatically
        var r = Rooms[idx];
        foreach (var kv in r.Exits)
        {
            if (kv.Value > idx || r.Exits.Count == 1)
            {
                int found = Array.IndexOf(EightDirs, kv.Key);
                if (found >= 0) _dirIndex = found;
                break;
            }
        }
        _currentYawRad = Mathf.DegToRad(EightDirYawsDeg[_dirIndex]);
        _currentPitchRad = Mathf.DegToRad(ThreePitchDeg[_pitchLevel]);
        OnEnteredRoom(idx);
    }

    private void TryStep(string dir, bool silentIfNoExit = false)
    {
        if (_glideProgress < 1f) return;
        var r = Rooms[_currentRoomIndex];
        if (!r.Exits.TryGetValue(dir, out int destIdx))
        {
            if (!silentIfNoExit)
                _mudLog.AppendText($"[color=#94a3b8]There is no path leading {dir}.[/color]\n");
            return;
        }

        _glideFrom = _playerPos;
        _glideTo = RoomPos(Rooms[destIdx]) + new Vector3(0, EyeHeight, 0);
        _glideProgress = 0f;
        _pendingDestRoom = destIdx;
    }

    private void OnEnteredRoom(int idx)
    {
        var r = Rooms[idx];
        _roomTitleLabel.Text = $"{r.Name}  [{r.Id}]";
        _roomMetaLabel.Text = $"Approach A (2.5D Painterly Cutouts in 3D)  •  Room {idx + 1} of {Rooms.Length}";

        ApplyBiomeMood(r.Biome);

        foreach (Node child in _exitsBar.GetChildren()) child.QueueFree();
        var lbl = new Label { Text = "Exits:" };
        lbl.AddThemeColorOverride("font_color", new Color(0.75f, 0.8f, 0.88f));
        _exitsBar.AddChild(lbl);

        foreach (var kv in r.Exits)
        {
            var dest = Rooms[kv.Value];
            var btn = new Button { Text = $"{kv.Key} → {dest.Name}" };
            btn.AddThemeColorOverride("font_color", new Color(0.94f, 0.8f, 0.46f));
            string d = kv.Key;
            btn.Pressed += () =>
            {
                int di = Array.IndexOf(EightDirs, d);
                if (di >= 0) _dirIndex = di;
                TryStep(d);
            };
            _exitsBar.AddChild(btn);
        }

        _mudLog.AppendText($"[color=#e2be6d][b]{r.Name}[/b][/color] [color=#94a3b8]({r.Id})[/color] — {r.Desc}\n");

        // Announce materialized monsters/NPCs in this room or 1-room-away shadow figures!
        var adjSet = new HashSet<int>(r.Exits.Values);
        var inRoom = _entities.Where(e => e.RoomIndex == idx).ToList();
        foreach (var e in inRoom)
        {
            if (e.Hostile)
                _mudLog.AppendText($"[color=#f87171]A {e.EntityName} emerges along the edge of the room![/color]\n");
            else
                _mudLog.AppendText($"[color=#60a5fa]{e.EntityName} stands calmly near the edge of the clearing.[/color]\n");
        }
        int adjShadows = _entities.Count(e => adjSet.Contains(e.RoomIndex));
        if (adjShadows > 0)
        {
            string plural = adjShadows == 1 ? "A dark shadowy figure stirs" : $"{adjShadows} dark shadowy figures stir";
            _mudLog.AppendText($"[color=#c4b5fd][i]{plural} along the trail one room ahead...[/i][/color]\n");
        }
    }

    private void ApplyBiomeMood(string biome)
    {
        var env = _worldEnv.Environment;
        var sky = env.Sky?.SkyMaterial as ProceduralSkyMaterial;
        switch (biome)
        {
            case "forest":
            case "entry":
                if (sky is not null) { sky.SkyTopColor = new Color(0.04f, 0.08f, 0.12f); sky.SkyHorizonColor = new Color(0.11f, 0.19f, 0.24f); }
                env.FogLightColor = new Color(0.09f, 0.17f, 0.22f);
                env.FogDensity = 0.024f;
                env.VolumetricFogDensity = 0.02f;
                _sunLight.LightColor = new Color(0.75f, 0.88f, 0.95f);
                _sunLight.LightEnergy = 0.95f;
                break;
            case "clearing":
            case "tower":
                if (sky is not null) { sky.SkyTopColor = new Color(0.04f, 0.08f, 0.18f); sky.SkyHorizonColor = new Color(0.12f, 0.22f, 0.38f); }
                env.FogLightColor = new Color(0.09f, 0.17f, 0.32f);
                env.FogDensity = 0.016f;
                env.VolumetricFogDensity = 0.014f;
                _sunLight.LightColor = new Color(0.72f, 0.86f, 1.0f);
                _sunLight.LightEnergy = 1.05f;
                break;
            default:
                if (sky is not null) { sky.SkyTopColor = new Color(0.09f, 0.15f, 0.24f); sky.SkyHorizonColor = new Color(0.28f, 0.26f, 0.27f); }
                env.FogLightColor = new Color(0.14f, 0.19f, 0.26f);
                env.FogDensity = 0.013f;
                env.VolumetricFogDensity = 0.01f;
                _sunLight.LightColor = new Color(1.0f, 0.85f, 0.65f);
                _sunLight.LightEnergy = 1.2f;
                break;
        }
    }

    public override void _Input(InputEvent @event)
    {
        if (@event is InputEventKey key && key.Pressed && !key.Echo)
        {
            switch (key.Keycode)
            {
                // Q/E: 8-way snapped rotation
                case Key.Q: _dirIndex = (_dirIndex + 7) % 8; break;
                case Key.E: _dirIndex = (_dirIndex + 1) % 8; break;

                // R/F or PageUp/PageDown: 3-level pitch snapping
                case Key.R: case Key.Pageup:   _pitchLevel = Math.Min(2, _pitchLevel + 1); break;
                case Key.F: case Key.Pagedown: _pitchLevel = Math.Max(0, _pitchLevel - 1); break;

                // W/S/Up/Down: Step forward/back; A/D/Left/Right: Strafe left/right (silent no-op if no exit)
                case Key.W: case Key.Up:    TryStep(EightDirs[_dirIndex], silentIfNoExit: true); break;
                case Key.S: case Key.Down:  TryStep(EightDirs[(_dirIndex + 4) % 8], silentIfNoExit: true); break;
                case Key.A: case Key.Left:  TryStep(EightDirs[(_dirIndex + 6) % 8], silentIfNoExit: true); break;
                case Key.D: case Key.Right: TryStep(EightDirs[(_dirIndex + 2) % 8], silentIfNoExit: true); break;
            }
        }
        else if (@event is InputEventMouseButton mb)
        {
            if (mb.ButtonIndex == MouseButton.Left || mb.ButtonIndex == MouseButton.Right)
            {
                _isDragging = mb.Pressed;
                _dragAccum = Vector2.Zero;
            }
            else if (mb.Pressed && mb.ButtonIndex == MouseButton.WheelUp) _pitchLevel = Math.Min(2, _pitchLevel + 1);
            else if (mb.Pressed && mb.ButtonIndex == MouseButton.WheelDown) _pitchLevel = Math.Max(0, _pitchLevel - 1);
        }
        else if (@event is InputEventMouseMotion mm && _isDragging)
        {
            _dragAccum += mm.Relative;
            if (_dragAccum.X > 55f) { _dirIndex = (_dirIndex + 1) % 8; _dragAccum.X = 0; }
            else if (_dragAccum.X < -55f) { _dirIndex = (_dirIndex + 7) % 8; _dragAccum.X = 0; }
            if (_dragAccum.Y < -50f) { _pitchLevel = Math.Min(2, _pitchLevel + 1); _dragAccum.Y = 0; }
            else if (_dragAccum.Y > 50f) { _pitchLevel = Math.Max(0, _pitchLevel - 1); _dragAccum.Y = 0; }
        }
    }

    public override void _Process(double delta)
    {
        float dt = (float)delta;
        _time += dt;

        // Smooth snapped 8-way yaw & 3-level pitch
        float targetYaw = Mathf.DegToRad(EightDirYawsDeg[_dirIndex]);
        float targetPitch = Mathf.DegToRad(ThreePitchDeg[_pitchLevel]);
        _currentYawRad = Mathf.LerpAngle(_currentYawRad, targetYaw, Mathf.Min(1f, dt * 14f));
        _currentPitchRad = Mathf.Lerp(_currentPitchRad, targetPitch, Mathf.Min(1f, dt * 14f));

        // Smooth Underkeep step glide with subtle footstep head-bob
        float bobY = 0f;
        if (_glideProgress < 1f)
        {
            _glideProgress = Mathf.Min(1f, _glideProgress + dt / 0.52f);
            float t = _glideProgress;
            float eased = t < 0.5f ? 4f * t * t * t : 1f - MathF.Pow(-2f * t + 2f, 3f) / 2f;
            _playerPos = _glideFrom.Lerp(_glideTo, eased);
            bobY = MathF.Sin(t * MathF.PI * 2f) * 0.09f;

            if (_glideProgress >= 1f && _pendingDestRoom >= 0)
            {
                _currentRoomIndex = _pendingDestRoom;
                _pendingDestRoom = -1;
                OnEnteredRoom(_currentRoomIndex);
            }
        }

        _camera.Position = _playerPos + new Vector3(0, bobY, 0);
        _camera.Rotation = new Vector3(_currentPitchRad, _currentYawRad, 0);
        _playerLantern.Position = _camera.Position + new Vector3(0, 0.25f, 0);

        // Animate drifting ground mist
        foreach (var (sprite, baseX, phase) in _mistPuffs)
        {
            var p = sprite.Position;
            p.X = baseX + MathF.Sin(_time * 0.35f + phase) * 1.4f;
            sprite.Position = p;
        }

        // Update 1-Room-Away Shadow Figures + organic idle breathing/sway animation on every monster/NPC!
        var adjSet = new HashSet<int>(Rooms[_currentRoomIndex].Exits.Values);
        foreach (var e in _entities)
        {
            e.UpdatePresenceAndAnimation(
                inRoom: e.RoomIndex == _currentRoomIndex,
                isAdjacent: adjSet.Contains(e.RoomIndex),
                time: _time,
                dt: dt
            );
        }

        _compass.SetHeading(_currentYawRad, EightDirs[_dirIndex]);
        _pitchBadge.Text = $"Facing {EightDirs[_dirIndex]} • {PitchLabels[_pitchLevel]}\nWASD/Arrows Move & Strafe • Q/E Turn • R/F Pitch";
    }
}
