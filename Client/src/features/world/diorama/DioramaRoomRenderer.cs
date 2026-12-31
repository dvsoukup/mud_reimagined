using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Continuous Painterly Open-World Renderer (Silvermere, Newhaven, Sewers & Darkwood):
/// Renders an unbroken painterly landscape with context-aware seamless non-exit boundaries
/// (half-timbered townhouses, stone walls, barred sewer grates, interlocking gnarled oaks,
/// fallen logs & brambles) and a toggleable luminous antique-gold node-and-edge overlay.
/// </summary>
public sealed class DioramaRoomRenderer
{
    public const float RoomSpacing = 16.0f;
    public const float VerticalSpacing = 9.0f;

    private static readonly string[] AllEightDirs = { "N", "NE", "E", "SE", "S", "SW", "W", "NW" };
    private static readonly Dictionary<string, Vector3> DirVectors = new(StringComparer.OrdinalIgnoreCase)
    {
        ["N"]  = new(0, 0, -1),
        ["NE"] = new(1, 0, -1),
        ["E"]  = new(1, 0, 0),
        ["SE"] = new(1, 0, 1),
        ["S"]  = new(0, 0, 1),
        ["SW"] = new(-1, 0, 1),
        ["W"]  = new(-1, 0, 0),
        ["NW"] = new(-1, 0, -1),
        ["U"]  = new(0, 1, 0),
        ["D"]  = new(0, -1, 0),
    };

    private readonly IArtAssetRegistry _art;

    public List<AnimatedEntityCutout> Entities { get; } = new();
    public List<(Sprite3D Sprite, float BaseX, float Phase)> MistPuffs { get; } = new();
    public Node3D? NodeOverlayRoot { get; private set; }
    private readonly List<(Node3D Node, Vector3 RoomCenter, Vector3 OutwardNormal)> _occludableBoundaries = new();

    public DioramaRoomRenderer(IArtAssetRegistry art)
    {
        _art = art;
    }

    public static Vector3 RelativePos(RoomNodeProto r)
        => new(r.RelX * RoomSpacing, r.RelY * VerticalSpacing, r.RelZ * RoomSpacing);

    public static Vector3 DirectionStep(string dir)
    {
        if (!DirVectors.TryGetValue(dir, out var v)) return Vector3.Zero;
        return new Vector3(v.X * RoomSpacing, v.Y * VerticalSpacing, v.Z * RoomSpacing);
    }

    public void RenderSnapshot(Node3D worldRoot, WorldSnapshotPayload snapshot, RoomNodeProto currentRoom, bool showNodes = true)
    {
        foreach (Node child in worldRoot.GetChildren())
        {
            child.QueueFree();
        }
        Entities.Clear();
        MistPuffs.Clear();
        _occludableBoundaries.Clear();

        var texGround = _art.Get(ArtCategory.Terrain, "ground_floor");
        var texGroundNormal = _art.Get(ArtCategory.Terrain, "ground_floor_normal");
        var texCobble = _art.TryGet(ArtCategory.Terrain, "city_cobble") ?? texGround;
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
        var texCityHouse = _art.TryGet(ArtCategory.Landmarks, "city_house") ?? texGate;
        var texSewerWall = _art.TryGet(ArtCategory.Landmarks, "sewer_wall") ?? texRuinArch;
        var texSewerGrate = _art.TryGet(ArtCategory.Landmarks, "sewer_grate");
        var fallbackMobTex = _art.Get(ArtCategory.Monsters, "shadow_wolf");

        var currentProfile = BiomeVisualProfile.ForBiome(currentRoom.Biome);
        bool isCityZone = IsCityBiome(currentRoom.Biome, currentRoom.Name);
        bool isSewerZone = IsSewerBiome(currentRoom.Biome, currentRoom.Name);

        // 1. CONTINUOUS UNBROKEN PAINTERLY GROUND ECOSYSTEM (Zero floating tile gaps!)
        var baseGroundMat = new StandardMaterial3D
        {
            AlbedoTexture = (isCityZone || isSewerZone) ? texCobble : texGround,
            AlbedoColor = isSewerZone
                ? new Color(0.54f, 0.64f, 0.62f)
                : isCityZone
                    ? new Color(0.86f, 0.84f, 0.80f)
                    : currentProfile.GroundTint,
            NormalEnabled = !isCityZone && !isSewerZone,
            NormalTexture = texGroundNormal,
            NormalScale = 1.15f,
            Roughness = isSewerZone ? 0.68f : 0.94f,
            Uv1Scale = new Vector3(44, 44, 1),
            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
        };
        worldRoot.AddChild(new MeshInstance3D
        {
            Mesh = new PlaneMesh { Size = new Vector2(260, 260) },
            MaterialOverride = baseGroundMat,
            Position = Vector3.Zero,
        });

        // Dedicated toggleable layer for the glowing antique-gold node-and-edge overlay
        NodeOverlayRoot = new Node3D { Name = "NodeOverlayLayer", Visible = showNodes };
        worldRoot.AddChild(NodeOverlayRoot);

        var nodeGoldMat = new StandardMaterial3D
        {
            AlbedoColor = new Color(0.98f, 0.85f, 0.48f, 0.92f),
            EmissionEnabled = true,
            Emission = new Color(0.98f, 0.82f, 0.42f),
            EmissionEnergyMultiplier = 1.75f,
            Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
            ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
            CullMode = BaseMaterial3D.CullModeEnum.Disabled,
        };
        var nodeDimMat = new StandardMaterial3D
        {
            AlbedoColor = new Color(0.92f, 0.78f, 0.44f, 0.62f),
            EmissionEnabled = true,
            Emission = new Color(0.92f, 0.76f, 0.40f),
            EmissionEnergyMultiplier = 1.15f,
            Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
            ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
            CullMode = BaseMaterial3D.CullModeEnum.Disabled,
        };

        var roadShader = ResourceLoader.Load<Shader>("res://src/features/world/diorama/road_blend.gdshader");
        ShaderMaterial MakeRoadMaterial(float repeatV, float fadeStartV = 0f, float fadeEndV = 0f, bool radial = false, Color? tint = null)
        {
            var sm = new ShaderMaterial { Shader = roadShader };
            sm.SetShaderParameter("albedo_tex", texTrail);
            sm.SetShaderParameter("normal_tex", texTrailNormal);
            sm.SetShaderParameter("tint_color", tint ?? currentProfile.TrailTint);
            sm.SetShaderParameter("normal_strength", 1.30f);
            sm.SetShaderParameter("uv_repeat_v", repeatV);
            sm.SetShaderParameter("fade_start_v", fadeStartV);
            sm.SetShaderParameter("fade_end_v", fadeEndV);
            sm.SetShaderParameter("radial_mode", radial);
            return sm;
        }

        // Render all streamed rooms on the current elevation plane (depth <= 2 for continuous horizon)
        var planeRooms = snapshot.VisibleRooms
            .Where(r => r.RelY == 0 && (Math.Abs(r.RelX) + Math.Abs(r.RelZ) <= 3))
            .ToList();
        var roomLookup = planeRooms.ToDictionary(r => r.RoomId, StringComparer.OrdinalIgnoreCase);

        var segments = new List<(Vector3 A, Vector3 B)>();
        var drawnOverlayEdges = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        // 2. CONTINUOUS FLUID ROADS + SEWER CANALS + TOGGLEABLE GOLDEN NODE/EDGE OVERLAY
        foreach (var room in planeRooms)
        {
            var center = RelativePos(room);
            bool isCurrent = room.RoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase);
            bool roomIsCity = IsCityBiome(room.Biome, room.Name);
            bool roomIsSewer = IsSewerBiome(room.Biome, room.Name);

            // Toggleable antique-gold circular room node resting gently on the ground
            float outerR = isCurrent ? 1.55f : 1.15f;
            float innerR = isCurrent ? 1.35f : 0.98f;
            NodeOverlayRoot.AddChild(new MeshInstance3D
            {
                Mesh = new TorusMesh { InnerRadius = innerR, OuterRadius = outerR, Rings = 36, RingSegments = 6 },
                MaterialOverride = isCurrent ? nodeGoldMat : nodeDimMat,
                Position = center + new Vector3(0, 0.08f, 0),
                Scale = new Vector3(1f, 0.16f, 1f),
            });

            var exitMidpoints = new List<(Vector3 MidWorld, bool Connected)>();

            foreach (var exit in room.Exits)
            {
                if (exit.Direction is "U" or "D") continue;

                Vector3 targetPos;
                bool connected = false;
                if (roomLookup.TryGetValue(exit.TargetRoomId, out var targetRoom))
                {
                    targetPos = RelativePos(targetRoom);
                    connected = true;

                    // Draw toggleable golden path edge ONCE per connected pair
                    string edgeKey = string.CompareOrdinal(room.RoomId, targetRoom.RoomId) < 0
                        ? $"{room.RoomId}|{targetRoom.RoomId}"
                        : $"{targetRoom.RoomId}|{room.RoomId}";
                    if (drawnOverlayEdges.Add(edgeKey))
                    {
                        var lineMesh = BuildQuadraticBezierRoadMesh(center, (center + targetPos) * 0.5f, targetPos, width: 0.16f, steps: 6);
                        NodeOverlayRoot.AddChild(new MeshInstance3D
                        {
                            Mesh = lineMesh,
                            MaterialOverride = nodeDimMat,
                            Position = new Vector3(0, 0.075f, 0),
                        });
                    }
                }
                else
                {
                    if (!DirVectors.TryGetValue(exit.Direction, out var dv)) continue;
                    var dirNorm = new Vector3(dv.X, 0f, dv.Z).Normalized();
                    targetPos = center + dirNorm * (RoomSpacing * 0.85f);
                }

                var mid = (center + targetPos) * 0.5f;
                if (connected)
                {
                    var d = mid - center;
                    if (d.LengthSquared() > 0.01f) mid += d.Normalized() * 0.45f;
                }
                exitMidpoints.Add((mid, connected));
                segments.Add((center, mid));
            }

            // Fluid Bezier dirt-and-cobble road for outdoor rooms (Darkwood, Main Road, Newhaven)
            if (!roomIsCity && !roomIsSewer && exitMidpoints.Count > 0)
            {
                if (exitMidpoints.Count == 2)
                {
                    var p0 = exitMidpoints[0].MidWorld;
                    var p2 = exitMidpoints[1].MidWorld;
                    float len = p0.DistanceTo(center) + center.DistanceTo(p2);
                    var curve = BuildQuadraticBezierRoadMesh(p0, center, p2, width: 6.4f, steps: 16);
                    worldRoot.AddChild(new MeshInstance3D
                    {
                        Mesh = curve,
                        MaterialOverride = MakeRoadMaterial(
                            MathF.Max(1.0f, len / 7.2f),
                            exitMidpoints[0].Connected ? 0f : 0.45f,
                            exitMidpoints[1].Connected ? 0f : 0.45f),
                        Position = new Vector3(0, 0.035f, 0),
                    });
                }
                else
                {
                    float yOff = 0.032f;
                    foreach (var (mid, connected) in exitMidpoints)
                    {
                        var branch = BuildQuadraticBezierRoadMesh(center, (center + mid) * 0.5f, mid, width: 6.0f, steps: 8);
                        worldRoot.AddChild(new MeshInstance3D
                        {
                            Mesh = branch,
                            MaterialOverride = MakeRoadMaterial(MathF.Max(0.8f, center.DistanceTo(mid) / 7.2f), 0.30f, connected ? 0f : 0.55f),
                            Position = new Vector3(0, yOff, 0),
                        });
                        yOff += 0.002f;
                    }
                    worldRoot.AddChild(new MeshInstance3D
                    {
                        Mesh = new PlaneMesh { Size = new Vector2(7.6f, 7.6f) },
                        MaterialOverride = MakeRoadMaterial(1.0f, radial: true),
                        Position = center + new Vector3(0, yOff + 0.004f, 0),
                    });
                }
            }
            // Emerald-slate murky water canal strips beside Sewer walkways
            else if (roomIsSewer)
            {
                var waterMat = new StandardMaterial3D
                {
                    AlbedoColor = new Color(0.11f, 0.25f, 0.24f, 0.88f),
                    Roughness = 0.16f,
                    Metallic = 0.18f,
                    Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
                };
                worldRoot.AddChild(new MeshInstance3D
                {
                    Mesh = new PlaneMesh { Size = new Vector2(3.6f, RoomSpacing) },
                    MaterialOverride = waterMat,
                    Position = center + new Vector3(-5.2f, 0.025f, 0),
                });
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

        // 3. CONTEXT-AWARE SEAMLESS NON-EXIT BOUNDARIES + LANDMARKS + ENTITIES
        foreach (var room in planeRooms)
        {
            var center = RelativePos(room);
            var profile = BiomeVisualProfile.ForBiome(room.Biome);
            int seed = StableHash(room.RoomId);
            var rng = new Random(seed);
            int manhattan = Math.Abs(room.RelX) + Math.Abs(room.RelZ);
            bool roomIsCity = IsCityBiome(room.Biome, room.Name);
            bool roomIsSewer = IsSewerBiome(room.Biome, room.Name);

            var openDirs = new HashSet<string>(room.Exits.Select(e => e.Direction), StringComparer.OrdinalIgnoreCase);

            // Inlaid Circular Wrought-Iron Sewer Grate on ANY city room with a 'D' exit (Town Square 1/224, alleys, Slum St!)
            if (openDirs.Contains("D") && texSewerGrate is not null && !roomIsSewer)
            {
                var grateMat = new StandardMaterial3D
                {
                    AlbedoTexture = texSewerGrate,
                    Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
                    Roughness = 0.72f,
                    Metallic = 0.45f,
                };
                worldRoot.AddChild(new MeshInstance3D
                {
                    Mesh = new PlaneMesh { Size = new Vector2(3.1f, 3.1f) },
                    MaterialOverride = grateMat,
                    Position = center + new Vector3(0, 0.055f, 0),
                });
            }

            // Glowing overhead moonlight shaft on ANY sewer room with an 'U' exit back up to Silvermere streets!
            if (openDirs.Contains("U") && roomIsSewer)
            {
                var shaftMat = new StandardMaterial3D
                {
                    AlbedoTexture = texGodRay,
                    Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
                    BlendMode = BaseMaterial3D.BlendModeEnum.Add,
                    ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
                    DepthDrawMode = BaseMaterial3D.DepthDrawModeEnum.Disabled,
                    CullMode = BaseMaterial3D.CullModeEnum.Disabled,
                    AlbedoColor = new Color(0.82f, 0.92f, 1.0f, 0.65f),
                };
                worldRoot.AddChild(new MeshInstance3D
                {
                    Mesh = new PlaneMesh { Size = new Vector2(3.4f, 12.0f) },
                    MaterialOverride = shaftMat,
                    Position = center + new Vector3(0, 5.8f, -1.2f),
                    RotationDegrees = new Vector3(85, 0, 0),
                });
                worldRoot.AddChild(new OmniLight3D
                {
                    LightColor = new Color(0.75f, 0.88f, 1.0f),
                    LightEnergy = 4.2f,
                    OmniRange = 16f,
                    Position = center + new Vector3(0, 4.8f, -0.8f),
                });
            }

            // Iconic Landmarks (East Gate, Forest Entry Ruin Arch, Blue Tower)
            PlaceLandmarksForRoom(worldRoot, room, center, profile, texGate, texRuinArch, texBlueTower);

            // SEAMLESS NON-EXIT BOUNDARIES AROUND ALL 8 DIRECTIONS
            foreach (var dir in AllEightDirs)
            {
                if (openDirs.Contains(dir)) continue;
                var dv = DirVectors[dir];
                var dirNorm = new Vector3(dv.X, 0f, dv.Z).Normalized();
                bool isSouthForeground = dir is "S" or "SE" or "SW";

                if (roomIsCity)
                {
                    // Seal non-exit city directions with Half-Timbered Townhouses (dynamically occluded when camera-facing!)
                    if (dir is "N" or "W" or "E" or "S" or "NW" or "NE")
                    {
                        var hPos = center + dirNorm * 7.6f;
                        if (DistToRoad(hPos.X, hPos.Z) > 4.0f)
                        {
                            var house = CreateCutoutSprite(
                                texCityHouse, hPos,
                                heightMeters: 8.6f + (float)rng.NextDouble() * 1.8f,
                                billboard: true, flipH: rng.Next(2) == 0);
                            worldRoot.AddChild(house);
                            _occludableBoundaries.Add((house, center, dirNorm));
                        }
                    }
                }
                else if (roomIsSewer)
                {
                    // Seal non-exit sewer tunnels with Mossy Brick Barred Sewer Grate Walls + flickering torchlight!
                    if (dir is "N" or "W" or "E" or "S")
                    {
                        var wPos = center + dirNorm * 6.8f;
                        float rotY = dir == "N" ? 0f : dir == "S" ? Mathf.Pi : dir == "W" ? Mathf.Pi * 0.5f : -Mathf.Pi * 0.5f;
                        var wall = CreateCutoutSprite(texSewerWall, wPos, heightMeters: 6.4f, billboard: false, rotY: rotY);
                        wall.DoubleSided = true;
                        worldRoot.AddChild(wall);
                        _occludableBoundaries.Add((wall, center, dirNorm));
                        if (!isSouthForeground && manhattan <= 1)
                        {
                            worldRoot.AddChild(new OmniLight3D
                            {
                                LightColor = new Color(1.0f, 0.62f, 0.24f),
                                LightEnergy = 2.6f,
                                OmniRange = 13f,
                                Position = wPos - dirNorm * 1.4f + new Vector3(0, 3.2f, 0),
                            });
                        }
                    }
                }
                else
                {
                    // Outdoor Darkwood / Main Road / Newhaven: interlocking gnarled oaks + fallen logs/brambles sealing gaps!
                    var bPos = center + dirNorm * 6.4f;
                    if (DistToRoad(bPos.X, bPos.Z) > 3.2f)
                    {
                        // Tall oaks on back/sides (occluded if camera orbits in front); low undergrowth always frames cleanly!
                        if (profile.PrimaryPropCount > 0)
                        {
                            float h = 9.4f + (float)rng.NextDouble() * 3.0f;
                            var oak = CreateCutoutSprite(
                                texOak, bPos + dirNorm * 1.4f, h,
                                billboard: true, flipH: rng.Next(2) == 0, modulate: profile.TreeTint);
                            worldRoot.AddChild(oak);
                            _occludableBoundaries.Add((oak, center, dirNorm));
                        }
                        if (profile.SecondaryPropCount > 0)
                        {
                            worldRoot.AddChild(CreateCutoutSprite(
                                texUndergrowth, bPos - dirNorm * 0.6f,
                                2.4f + (float)rng.NextDouble() * 1.1f,
                                billboard: true, flipH: rng.Next(2) == 0, modulate: profile.BushTint));
                        }
                        if (profile.HasGrassTufts)
                        {
                            worldRoot.AddChild(CreateCutoutSprite(
                                texGrassTuft, bPos - dirNorm * 1.8f,
                                0.95f + (float)rng.NextDouble() * 0.35f,
                                billboard: true, flipH: rng.Next(2) == 0, modulate: profile.BushTint));
                        }
                    }
                }
            }

            // Warm streetlamps in Silvermere, dappled sunbeams in Darkwood
            if (roomIsCity && manhattan <= 1)
            {
                worldRoot.AddChild(new OmniLight3D
                {
                    LightColor = new Color(1.0f, 0.74f, 0.38f),
                    LightEnergy = 3.2f,
                    OmniRange = 17f,
                    Position = center + new Vector3(2.8f, 4.4f, -2.6f),
                });
            }
            else if (profile.HasGodRays && manhattan <= 1)
            {
                var rayMat = new StandardMaterial3D
                {
                    AlbedoTexture = texGodRay,
                    Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
                    BlendMode = BaseMaterial3D.BlendModeEnum.Add,
                    ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
                    DepthDrawMode = BaseMaterial3D.DepthDrawModeEnum.Disabled,
                    CullMode = BaseMaterial3D.CullModeEnum.Disabled,
                    AlbedoColor = new Color(profile.SunColor.R, profile.SunColor.G, profile.SunColor.B, 0.36f),
                };
                worldRoot.AddChild(new MeshInstance3D
                {
                    Mesh = new PlaneMesh { Size = new Vector2(4.4f, 14.0f) },
                    MaterialOverride = rayMat,
                    Position = center + new Vector3(0.5f, 6.0f, -0.8f),
                    RotationDegrees = new Vector3(68, 25, 22),
                });
            }

            // Drifting mist puffs
            if (profile.MistCount > 0 && manhattan <= 2)
            {
                float mx = center.X + (float)(rng.NextDouble() - 0.5) * 7f;
                float mz = center.Z + (float)(rng.NextDouble() - 0.5) * 7f;
                var mist = new Sprite3D
                {
                    Texture = texMist,
                    PixelSize = 0.032f,
                    Billboard = BaseMaterial3D.BillboardModeEnum.FixedY,
                    Shaded = false,
                    Modulate = profile.MistTint,
                    Position = new Vector3(mx, 0.9f, mz),
                };
                worldRoot.AddChild(mist);
                MistPuffs.Add((mist, mx, (float)(rng.NextDouble() * Mathf.Tau)));
            }

            // Monsters & NPCs (current + adjacent shadow figures)
            if (room.Entities.Count > 0 && manhattan <= 2)
            {
                PlaceRoomEntities(worldRoot, room, center, fallbackMobTex);
            }
        }
    }

    private static bool IsCityBiome(string biome, string name)
    {
        if (biome is "silvermere" or "newhaven" or "town") return true;
        string n = name.ToLowerInvariant();
        return n.Contains("town square") || n.Contains("street") || n.Contains("alley") || n.Contains("silvermere") || n.Contains("newhaven");
    }

    private static bool IsSewerBiome(string biome, string name)
    {
        if (biome is "sewer" or "sewers") return true;
        string n = name.ToLowerInvariant();
        return n.Contains("sewer") || n.Contains("filthy passage");
    }

    private void PlaceLandmarksForRoom(
        Node3D worldRoot, RoomNodeProto room, Vector3 center, BiomeVisualProfile profile,
        Texture2D texGate, Texture2D texRuinArch, Texture2D texBlueTower)
    {
        string lowerName = room.Name.ToLowerInvariant();

        if (room.RoomId is "1/1382" or "1/1381" || lowerName.Contains("gate"))
        {
            var gatePos = center + new Vector3(-5.2f, 0, -2.0f);
            worldRoot.AddChild(CreateCutoutSprite(texGate, gatePos, heightMeters: 11.5f, billboard: false, rotY: Mathf.Pi * 0.25f));
            worldRoot.AddChild(new OmniLight3D { LightColor = new Color(1.0f, 0.68f, 0.30f), LightEnergy = 4.0f, OmniRange = 20f, Position = gatePos + new Vector3(1.8f, 4.2f, 1.8f) });
            return;
        }

        if (room.Biome == "blue_tower" || lowerName.Contains("blue tower"))
        {
            var towerPos = center + new Vector3(-2.6f, 0, -2.6f);
            worldRoot.AddChild(CreateCutoutSprite(texBlueTower, towerPos, heightMeters: 18.0f, billboard: true));
            worldRoot.AddChild(new OmniLight3D { LightColor = new Color(0.38f, 0.74f, 1.0f), LightEnergy = 6.0f, OmniRange = 30f, Position = towerPos + new Vector3(2.5f, 6.5f, 2.5f) });
            return;
        }

        if (room.RoomId == "1/1396" || lowerName.Contains("forest entry") || lowerName.Contains("ruin"))
        {
            var archPos = center + new Vector3(0.4f, 0, -3.2f);
            worldRoot.AddChild(CreateCutoutSprite(texRuinArch, archPos, heightMeters: 7.8f, billboard: false, rotY: 0f));
            worldRoot.AddChild(new OmniLight3D { LightColor = new Color(1.0f, 0.66f, 0.28f), LightEnergy = 4.0f, OmniRange = 18f, Position = archPos + new Vector3(0.8f, 2.5f, 1.2f) });
        }
    }

    private void PlaceRoomEntities(Node3D worldRoot, RoomNodeProto room, Vector3 center, Texture2D fallbackMobTex)
    {
        int count = room.Entities.Count;
        int roomSeed = StableHash(room.RoomId);

        for (int i = 0; i < count; i++)
        {
            var ent = room.Entities[i];
            float spreadRad = count == 1 ? 0f : Mathf.DegToRad(Mathf.Min(85f, 34f * (count - 1)));
            float t = count == 1 ? 0.5f : i / (float)(count - 1);
            float angle = -Mathf.Pi * 0.28f + Mathf.Lerp(-spreadRad * 0.5f, spreadRad * 0.5f, t);
            float radius = 3.1f + (i % 2) * 0.85f;

            var pos = center + new Vector3(MathF.Cos(angle) * radius, 0.04f, MathF.Sin(angle) * radius);
            var tex = _art.TryGet(ArtCategory.Monsters, ent.ArtKey) ?? fallbackMobTex;
            float height = ent.ArtKey == "orc_rogue" ? 2.55f : 2.25f;

            var cutout = new AnimatedEntityCutout
            {
                RoomId = room.RoomId,
                InstanceId = ent.InstanceId,
                EntityName = ent.Name,
                Hostile = ent.Hostile,
                Alignment = ent.Alignment,
                Level = ent.Level,
                MobType = string.IsNullOrEmpty(ent.MobType) ? "humanoid" : ent.MobType,
                Position = pos,
            };
            int maxHp = ent.MaxHp > 0 ? ent.MaxHp : 25;
            int curHp = ent.MaxHp > 0 ? ent.CurrentHp : maxHp;
            cutout.Setup(tex, height, flipH: i % 2 == 1, seed: roomSeed + i * 37, currentHp: curHp, maxHp: maxHp);
            worldRoot.AddChild(cutout);
            Entities.Add(cutout);
        }
    }

    public void UpdateCameraOcclusion(Vector3 cameraWorldPos)
    {
        foreach (var (node, roomCenter, outwardNormal) in _occludableBoundaries)
        {
            if (!GodotObject.IsInstanceValid(node)) continue;
            var toCam = (cameraWorldPos - roomCenter) with { Y = 0f };
            if (toCam.LengthSquared() < 0.01f) continue;
            toCam = toCam.Normalized();
            // Hide tall foreground walls/houses/trees that sit directly between the camera and the room floor
            node.Visible = outwardNormal.Dot(toCam) < 0.36f;
        }
    }

    public AnimatedEntityCutout? SpawnLiveActor(Node3D worldRoot, RoomNodeProto currentRoom, RoomActorEvent actor)
    {
        Entities.RemoveAll(e => !GodotObject.IsInstanceValid(e) || e.IsDeadRemoved);

        int existingInRoom = Entities.Count(e => !e.IsDying && e.RoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase));
        int slotIndex = existingInRoom;
        float spreadRad = Mathf.DegToRad(Mathf.Min(110f, 36f * Math.Max(1, slotIndex)));
        float angle = -Mathf.Pi * 0.28f + ((slotIndex % 2 == 0 ? 1f : -1f) * (slotIndex == 0 ? 0f : spreadRad * 0.45f));
        float radius = 3.1f + (slotIndex % 2) * 0.85f;

        var center = RelativePos(currentRoom);
        var targetPos = center + new Vector3(MathF.Cos(angle) * radius, 0.04f, MathF.Sin(angle) * radius);

        if (!string.IsNullOrEmpty(actor.InstanceId))
        {
            var existing = Entities.FirstOrDefault(e =>
                !e.IsDying && e.InstanceId.Equals(actor.InstanceId, StringComparison.OrdinalIgnoreCase));
            if (existing is not null)
            {
                bool alreadyInCurrentRoom = existing.RoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase);
                existing.RoomId = currentRoom.RoomId;
                if (actor.MaxHp > 0)
                {
                    existing.SetHealth(actor.CurrentHp, actor.MaxHp, animateTrail: false);
                }
                if (!alreadyInCurrentRoom)
                {
                    var fromDir = existing.Position - center;
                    fromDir.Y = 0f;
                    var startPos = fromDir.Length() > 6.8f
                        ? center + fromDir.Normalized() * 6.8f + new Vector3(0f, 0.04f, 0f)
                        : existing.Position;
                    existing.StartWalkIn(startPos, targetPos, durationSec: 0.58f);
                }
                return existing;
            }
        }

        bool isPlayer = actor.ActorType.Equals("player", StringComparison.OrdinalIgnoreCase);
        Texture2D tex;
        float height;
        if (isPlayer)
        {
            tex = _art.TryGet(ArtCategory.Npcs, "player_hero") ?? _art.Get(ArtCategory.Monsters, "orc_rogue");
            height = 2.65f;
        }
        else
        {
            tex = _art.TryGet(ArtCategory.Monsters, actor.ArtKey) ?? _art.Get(ArtCategory.Monsters, "shadow_wolf");
            height = actor.ArtKey == "orc_rogue" ? 2.55f : 2.25f;
        }

        var radialDir = new Vector3(MathF.Cos(angle), 0f, MathF.Sin(angle)).Normalized();
        var entryPos = center + radialDir * 6.2f + new Vector3(0f, 0.04f, 0f);

        var cutout = new AnimatedEntityCutout
        {
            RoomId = currentRoom.RoomId,
            InstanceId = actor.InstanceId,
            EntityName = actor.Name,
            Hostile = actor.Hostile,
            IsPlayer = isPlayer,
            Alignment = actor.Alignment,
            Level = actor.Level > 0 ? actor.Level : 1,
            MobType = isPlayer ? "humanoid" : (string.IsNullOrEmpty(actor.MobType) ? "humanoid" : actor.MobType),
            Position = entryPos,
        };
        int maxHp = actor.MaxHp > 0 ? actor.MaxHp : 25;
        int curHp = actor.MaxHp > 0 ? actor.CurrentHp : maxHp;
        cutout.Setup(tex, height, flipH: slotIndex % 2 == 1, seed: StableHash(actor.InstanceId + actor.Name), currentHp: curHp, maxHp: maxHp);
        worldRoot.AddChild(cutout);
        cutout.StartWalkIn(entryPos, targetPos, durationSec: 0.55f);
        Entities.Add(cutout);
        return cutout;
    }

    public void RemoveLiveActor(string instanceId, string name)
    {
        for (int i = Entities.Count - 1; i >= 0; i--)
        {
            var e = Entities[i];
            if (!GodotObject.IsInstanceValid(e))
            {
                Entities.RemoveAt(i);
                continue;
            }
            bool match = (!string.IsNullOrEmpty(instanceId) && e.InstanceId.Equals(instanceId, StringComparison.OrdinalIgnoreCase))
                         || (string.IsNullOrEmpty(instanceId) && e.EntityName.Equals(name, StringComparison.OrdinalIgnoreCase));
            if (match)
            {
                e.QueueFree();
                Entities.RemoveAt(i);
            }
        }
    }

    private static ArrayMesh BuildQuadraticBezierRoadMesh(Vector3 p0, Vector3 control, Vector3 p2, float width, int steps)
    {
        var st = new SurfaceTool();
        st.Begin(Mesh.PrimitiveType.Triangles);

        var leftPts = new Vector3[steps + 1];
        var rightPts = new Vector3[steps + 1];
        float halfW = width * 0.5f;

        for (int i = 0; i <= steps; i++)
        {
            float t = i / (float)steps;
            float omt = 1f - t;
            Vector3 pos = omt * omt * p0 + 2f * omt * t * control + t * t * p2;
            Vector3 tan = 2f * omt * (control - p0) + 2f * t * (p2 - control);
            tan.Y = 0f;
            if (tan.LengthSquared() < 0.0001f) tan = (p2 - p0) with { Y = 0f };
            tan = tan.Normalized();

            Vector3 perp = new Vector3(-tan.Z, 0f, tan.X);
            leftPts[i] = pos - perp * halfW;
            rightPts[i] = pos + perp * halfW;
        }

        for (int i = 0; i < steps; i++)
        {
            float v0 = i / (float)steps;
            float v1 = (i + 1) / (float)steps;

            st.SetNormal(Vector3.Up);
            st.SetUV(new Vector2(0f, v0)); st.AddVertex(leftPts[i]);
            st.SetUV(new Vector2(1f, v1)); st.AddVertex(rightPts[i + 1]);
            st.SetUV(new Vector2(1f, v0)); st.AddVertex(rightPts[i]);

            st.SetNormal(Vector3.Up);
            st.SetUV(new Vector2(0f, v0)); st.AddVertex(leftPts[i]);
            st.SetUV(new Vector2(0f, v1)); st.AddVertex(leftPts[i + 1]);
            st.SetUV(new Vector2(1f, v1)); st.AddVertex(rightPts[i + 1]);
        }

        st.GenerateTangents();
        return st.Commit();
    }

    private static Sprite3D CreateCutoutSprite(Texture2D tex, Vector3 groundPos, float heightMeters, bool billboard, float rotY = 0f, bool flipH = false, Color? modulate = null)
    {
        float pixelSize = heightMeters / Math.Max(1, tex.GetHeight());
        var sprite = new Sprite3D
        {
            Texture = tex,
            PixelSize = pixelSize,
            Centered = true,
            Offset = new Vector2(0, tex.GetHeight() * 0.5f),
            Position = groundPos,
            Rotation = new Vector3(0, rotY, 0),
            FlipH = flipH,
            Shaded = true,
            AlphaCut = SpriteBase3D.AlphaCutMode.OpaquePrepass,
            AlphaScissorThreshold = 0.42f,
            Billboard = billboard ? BaseMaterial3D.BillboardModeEnum.FixedY : BaseMaterial3D.BillboardModeEnum.Disabled,
        };
        if (modulate.HasValue) sprite.Modulate = modulate.Value;
        return sprite;
    }

    private static int StableHash(string s)
    {
        unchecked
        {
            int hash = (int)2166136261;
            foreach (char c in s) { hash ^= c; hash *= 16777619; }
            return hash & 0x7FFFFFFF;
        }
    }
}
