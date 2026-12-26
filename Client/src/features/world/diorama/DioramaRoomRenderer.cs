using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Approach A — 3/4 Isometric 2.5D Cutaway Diorama Renderer.
/// Renders each streamed room as a floating, sculpted diorama slab with biome-specific terrain,
/// dedicated biome props, map-layout-aware city walls/gates/cliffs/rivers, and clear 3D upward
/// and downward mountain trail inclines & stone staircases.
/// </summary>
public sealed class DioramaRoomRenderer
{
    public const float RoomSpacing = 17.5f;
    public const float SlabSize = 13.4f;
    public const float SlabThickness = 2.1f;
    public const float VerticalSpacing = 9.0f;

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

    private static readonly (string Dir, Vector3 Normal, float WallRotY)[] CardinalSides =
    {
        ("N", new Vector3(0, 0, -1), 0f),
        ("E", new Vector3(1, 0, 0), Mathf.Pi * 0.5f),
        ("S", new Vector3(0, 0, 1), Mathf.Pi),
        ("W", new Vector3(-1, 0, 0), -Mathf.Pi * 0.5f),
    };

    public sealed class BorderBarrierRef
    {
        public Node3D Node { get; init; } = null!;
        public Vector3 OutwardNormal { get; init; }
        public bool KeepVisible { get; init; } // Gatehouses stay visible from both sides!
    }

    public sealed class RoomChunkVisual
    {
        public string RoomId { get; init; } = "";
        public Node3D Root { get; init; } = null!;
        public Vector3 BasePos { get; init; }
        public List<Sprite3D> Sprites { get; } = new();
        public List<Color> SpriteBaseModulates { get; } = new();
        public List<OmniLight3D> Lights { get; } = new();
        public List<float> LightBaseEnergies { get; } = new();
        public List<BorderBarrierRef> BorderBarriers { get; } = new();
        public float Reveal { get; set; } // 0 = hidden in mist, 1 = fully visible

        public void SetReveal(float value)
        {
            Reveal = Mathf.Clamp(value, 0f, 1f);
            bool vis = Reveal > 0.01f;
            Root.Visible = vis;
            if (!vis) return;

            float eased = 1f - MathF.Pow(1f - Reveal, 3f);
            Root.Position = BasePos + new Vector3(0f, (1f - eased) * -1.35f, 0f);
            float sc = Mathf.Lerp(0.90f, 1.0f, eased);
            Root.Scale = new Vector3(sc, sc, sc);

            for (int i = 0; i < Sprites.Count; i++)
            {
                if (!GodotObject.IsInstanceValid(Sprites[i])) continue;
                var c = SpriteBaseModulates[i];
                Sprites[i].Modulate = new Color(c.R, c.G, c.B, c.A * eased);
            }
            for (int i = 0; i < Lights.Count; i++)
            {
                if (!GodotObject.IsInstanceValid(Lights[i])) continue;
                Lights[i].LightEnergy = LightBaseEnergies[i] * eased;
            }
        }
    }

    private readonly IArtAssetRegistry _art;

    public List<AnimatedEntityCutout> Entities { get; } = new();
    public List<(Sprite3D Sprite, float BaseX, float Phase)> MistPuffs { get; } = new();
    public Dictionary<string, RoomChunkVisual> RoomVisuals { get; } = new(StringComparer.OrdinalIgnoreCase);
    public List<(string RoomA, string RoomB, Node3D BridgeNode)> Bridges { get; } = new();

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

    public void RenderSnapshot(Node3D worldRoot, WorldSnapshotPayload snapshot, RoomNodeProto currentRoom)
    {
        foreach (Node child in worldRoot.GetChildren())
        {
            child.QueueFree();
        }
        Entities.Clear();
        MistPuffs.Clear();
        RoomVisuals.Clear();
        Bridges.Clear();

        var texGroundDefault = _art.Get(ArtCategory.Terrain, "ground_floor");
        var texGroundNormal = _art.Get(ArtCategory.Terrain, "ground_floor_normal");
        var texTrail = _art.Get(ArtCategory.Terrain, "dirt_trail");
        var texTrailNormal = _art.Get(ArtCategory.Terrain, "dirt_trail_normal");
        var texEarthEdge = _art.TryGet(ArtCategory.Terrain, "diorama_earth_edge") ?? texGroundDefault;
        var texCobble = _art.TryGet(ArtCategory.Terrain, "stone_cobble_floor") ?? texGroundDefault;
        var texMountainRock = _art.TryGet(ArtCategory.Terrain, "rocky_mountain_floor") ?? texGroundDefault;
        var texCaveStone = _art.TryGet(ArtCategory.Terrain, "cave_stone_floor") ?? texGroundDefault;

        var texGrassTuft = _art.Get(ArtCategory.Environment, "grass_tuft");
        var texMist = _art.Get(ArtCategory.Environment, "ground_mist");
        var texGodRay = _art.Get(ArtCategory.Environment, "god_ray");
        var texCliffWall = _art.TryGet(ArtCategory.Environment, "mountain_cliff_wall");
        var texGate = _art.Get(ArtCategory.Landmarks, "silvermere_gate");
        var texRuinArch = _art.Get(ArtCategory.Landmarks, "ruin_arch");
        var texBlueTower = _art.Get(ArtCategory.Landmarks, "blue_tower");
        var fallbackMobTex = _art.Get(ArtCategory.Monsters, "shadow_wolf");

        Texture2D GetGroundTex(BiomeVisualProfile p)
            => _art.TryGet(ArtCategory.Terrain, p.GroundAsset) ?? texGroundDefault;

        var adjacentIds = new HashSet<string>(
            currentRoom.Exits.Select(e => e.TargetRoomId),
            StringComparer.OrdinalIgnoreCase);

        var allPlaneLookup = snapshot.VisibleRooms
            .Where(r => r.RelY == 0)
            .ToDictionary(r => r.RoomId, StringComparer.OrdinalIgnoreCase);

        var depth2Ids = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var adjId in adjacentIds)
        {
            if (allPlaneLookup.TryGetValue(adjId, out var adjRoom))
            {
                foreach (var ex in adjRoom.Exits)
                {
                    if (!ex.TargetRoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase)
                        && !adjacentIds.Contains(ex.TargetRoomId)
                        && allPlaneLookup.ContainsKey(ex.TargetRoomId))
                    {
                        depth2Ids.Add(ex.TargetRoomId);
                    }
                }
            }
        }

        var preloadedRooms = snapshot.VisibleRooms
            .Where(r => r.RelY == 0 && (
                r.RoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase)
                || adjacentIds.Contains(r.RoomId)
                || depth2Ids.Contains(r.RoomId)))
            .ToList();
        var roomLookup = preloadedRooms.ToDictionary(r => r.RoomId, StringComparer.OrdinalIgnoreCase);

        var earthSideMat = new StandardMaterial3D
        {
            AlbedoTexture = texEarthEdge,
            Roughness = 0.96f,
            Uv1Scale = new Vector3(2.2f, 1.0f, 1.0f),
            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
        };

        var stoneWallMat = new StandardMaterial3D
        {
            AlbedoTexture = texCobble,
            AlbedoColor = new Color(0.84f, 0.82f, 0.78f),
            Roughness = 0.92f,
            Uv1Scale = new Vector3(2.4f, 1.2f, 1.0f),
            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
        };

        var roadShader = ResourceLoader.Load<Shader>("res://src/features/world/diorama/road_blend.gdshader");

        ShaderMaterial MakeRoadMaterial(BiomeVisualProfile p, float repeatV, float fadeStartV = 0f, float fadeEndV = 0f, bool radial = false)
        {
            var tAlbedo = _art.TryGet(ArtCategory.Terrain, p.TrailAsset) ?? texTrail;
            var tNormal = _art.TryGet(ArtCategory.Terrain, $"{p.TrailAsset}_normal") ?? texTrailNormal;
            var sm = new ShaderMaterial { Shader = roadShader };
            sm.SetShaderParameter("albedo_tex", tAlbedo);
            sm.SetShaderParameter("normal_tex", tNormal);
            sm.SetShaderParameter("tint_color", p.TrailTint);
            sm.SetShaderParameter("normal_strength", 1.25f);
            sm.SetShaderParameter("trail_roughness", p.TrailRoughness);
            sm.SetShaderParameter("uv_repeat_v", repeatV);
            sm.SetShaderParameter("fade_start_v", fadeStartV);
            sm.SetShaderParameter("fade_end_v", fadeEndV);
            sm.SetShaderParameter("radial_mode", radial);
            return sm;
        }

        // 1. Pre-build Floating Cutaway Diorama Slabs
        foreach (var room in preloadedRooms)
        {
            var center = RelativePos(room);
            var profile = BiomeVisualProfile.ForRoom(room);
            var texGround = GetGroundTex(profile);
            bool useGroundNormal = profile.GroundAsset == "ground_floor";
            bool isWater = profile.GroundAsset == "water_surface";
            bool isCurrent = room.RoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase);

            var chunkRoot = new Node3D { Name = $"RoomChunk_{room.RoomId.Replace('/', '_')}", Position = center };
            worldRoot.AddChild(chunkRoot);

            BuildCutawayRoomSlab(chunkRoot, Vector3.Zero, profile, texGround, useGroundNormal ? texGroundNormal : null, earthSideMat, isWater);

            RoomVisuals[room.RoomId] = new RoomChunkVisual
            {
                RoomId = room.RoomId,
                Root = chunkRoot,
                BasePos = center,
                Reveal = (isCurrent || adjacentIds.Contains(room.RoomId)) ? 1f : 0f,
            };
        }

        // 2. Build Solid 3D Cutaway Bridges + Biome-Coherent Roads / River Bridges
        var segments = new List<(Vector3 A, Vector3 B)>();
        var drawnBridges = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        foreach (var room in preloadedRooms)
        {
            var center = RelativePos(room);
            var chunkRoot = RoomVisuals[room.RoomId].Root;
            var profile = BiomeVisualProfile.ForRoom(room);
            var texGround = GetGroundTex(profile);
            bool useGroundNormal = profile.GroundAsset == "ground_floor";
            bool isWater = profile.GroundAsset == "water_surface";
            string lowerName = room.Name.ToLowerInvariant();
            bool isBridgeOrDock = isWater && (lowerName.Contains("bridge") || lowerName.Contains("dock") || lowerName.Contains("pier") || lowerName.Contains("crossing") || lowerName.Contains("wharf"));
            var tuftRng = new Random(StableHash(room.RoomId) ^ 777);

            var exitMidpoints = new List<(Vector3 LocalMidpoint, bool Connected, string Direction)>();

            foreach (var exit in room.Exits)
            {
                if (exit.Direction is "U" or "D") continue;

                Vector3 targetPos;
                bool connected = false;
                if (roomLookup.TryGetValue(exit.TargetRoomId, out var targetRoom))
                {
                    targetPos = RelativePos(targetRoom);
                    connected = true;

                    string key = string.CompareOrdinal(room.RoomId, targetRoom.RoomId) < 0
                        ? $"{room.RoomId}|{targetRoom.RoomId}"
                        : $"{targetRoom.RoomId}|{room.RoomId}";
                    if (drawnBridges.Add(key))
                    {
                        var bridgeNode = new Node3D { Name = $"Bridge_{key}" };
                        var delta = targetPos - center;
                        float len = delta.Length();
                        float rotY = Mathf.Atan2(delta.X, delta.Z);
                        var mid = (center + targetPos) * 0.5f;

                        bridgeNode.AddChild(new MeshInstance3D
                        {
                            Mesh = new BoxMesh { Size = new Vector3(5.8f, SlabThickness * 0.88f, len) },
                            MaterialOverride = earthSideMat,
                            Position = mid + new Vector3(0, -SlabThickness * 0.45f, 0),
                            Rotation = new Vector3(0, rotY, 0),
                        });

                        var bridgeTopMat = new StandardMaterial3D
                        {
                            AlbedoTexture = texGround,
                            AlbedoColor = profile.GroundTint,
                            NormalEnabled = useGroundNormal,
                            NormalTexture = useGroundNormal ? texGroundNormal : null,
                            NormalScale = 1.15f,
                            Roughness = isWater ? 0.38f : 0.94f,
                            Uv1Scale = new Vector3(1.1f, MathF.Max(1.2f, len / 5.5f), 1f),
                            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
                        };
                        bridgeNode.AddChild(new MeshInstance3D
                        {
                            Mesh = new PlaneMesh { Size = new Vector2(5.84f, len + 0.2f) },
                            MaterialOverride = bridgeTopMat,
                            Position = mid + new Vector3(0, 0.014f, 0),
                            Rotation = new Vector3(0, rotY, 0),
                        });

                        if (profile.HasGrassTufts)
                        {
                            var dirNorm = delta.Normalized();
                            var perp = new Vector3(-dirNorm.Z, 0, dirNorm.X);
                            for (int t = 1; t <= 3; t++)
                            {
                                var along = center.Lerp(targetPos, t / 4f);
                                foreach (float side in new[] { -1f, 1f })
                                {
                                    bridgeNode.AddChild(CreateCutoutSprite(
                                        texGrassTuft, along + perp * (side * 2.75f),
                                        heightMeters: 0.9f + (float)tuftRng.NextDouble() * 0.35f,
                                        billboard: true, flipH: tuftRng.Next(2) == 0, modulate: profile.BushTint));
                                }
                            }
                        }

                        worldRoot.AddChild(bridgeNode);
                        Bridges.Add((room.RoomId, targetRoom.RoomId, bridgeNode));
                    }
                }
                else
                {
                    if (!DirVectors.TryGetValue(exit.Direction, out var dv)) continue;
                    var dirNorm = new Vector3(dv.X, 0f, dv.Z).Normalized();
                    targetPos = center + dirNorm * (SlabSize * 1.48f);
                }

                var edgeMidWorld = (center + targetPos) * 0.5f;
                var localMid = edgeMidWorld - center;
                if (connected && localMid.LengthSquared() > 0.01f)
                {
                    localMid += localMid.Normalized() * 0.45f;
                }
                exitMidpoints.Add((localMid, connected, exit.Direction));
                segments.Add((center, edgeMidWorld));
            }

            // Wooden bridge/dock decking over water rooms that are bridges/docks
            if (isBridgeOrDock)
            {
                BuildWoodenBridgeDeck(chunkRoot, exitMidpoints, lowerName.Contains("dock") || lowerName.Contains("pier"));
            }
            else if (!isWater)
            {
                // Biome-specific walkway / trail ribbon (footprints in desert, sled tracks in tundra,
                // rocky hiking trail in mountains, cobblestones in towns, grungy roads in Rhudaur, etc.)
                float roadW = profile.TrailWidth;
                bool isTransparentTrack = profile.TrailAsset is "desert_footprints_trail" or "tundra_sled_tracks" or "swamp_boardwalk_trail";
                if (exitMidpoints.Count == 2)
                {
                    var pStart = exitMidpoints[0].LocalMidpoint;
                    var pEnd = exitMidpoints[1].LocalMidpoint;
                    float approxLen = pStart.Length() + pEnd.Length();
                    var curveMesh = BuildQuadraticBezierRoadMesh(pStart, Vector3.Zero, pEnd, width: roadW, steps: 16);
                    float fadeStart = exitMidpoints[0].Connected ? 0.0f : 0.48f;
                    float fadeEnd = exitMidpoints[1].Connected ? 0.0f : 0.48f;

                    chunkRoot.AddChild(new MeshInstance3D
                    {
                        Mesh = curveMesh,
                        MaterialOverride = MakeRoadMaterial(profile, MathF.Max(1.0f, approxLen / 6.2f), fadeStart, fadeEnd, radial: false),
                        Position = new Vector3(0, 0.04f, 0),
                    });
                }
                else if (exitMidpoints.Count > 0)
                {
                    float yOffset = 0.036f;
                    foreach (var (localMid, connected, _) in exitMidpoints)
                    {
                        var branchMesh = BuildQuadraticBezierRoadMesh(Vector3.Zero, localMid * 0.5f, localMid, width: roadW * 0.96f, steps: 8);
                        float len = localMid.Length();
                        chunkRoot.AddChild(new MeshInstance3D
                        {
                            Mesh = branchMesh,
                            MaterialOverride = MakeRoadMaterial(
                                profile,
                                MathF.Max(0.8f, len / 6.2f),
                                fadeStartV: isTransparentTrack ? 0.18f : 0.30f,
                                fadeEndV: connected ? 0.0f : 0.65f,
                                radial: false),
                            Position = new Vector3(0, yOffset, 0),
                        });
                        yOffset += 0.002f;
                    }

                    // Only stamp a circular hub clearing for solid road surfaces (skip for footprints/sled tracks/boardwalks)
                    if (!isTransparentTrack)
                    {
                        chunkRoot.AddChild(new MeshInstance3D
                        {
                            Mesh = new PlaneMesh { Size = new Vector2(roadW * 1.25f, roadW * 1.25f) },
                            MaterialOverride = MakeRoadMaterial(profile, 1.0f, radial: true),
                            Position = new Vector3(0, yOffset + 0.004f, 0),
                        });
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

        // 3. Populate all preloaded room chunks with biome-accurate props, walls, cliffs, and vertical inclines
        foreach (var room in preloadedRooms)
        {
            var center = RelativePos(room);
            var visual = RoomVisuals[room.RoomId];
            var chunkRoot = visual.Root;
            string effectiveBiome = BiomeVisualProfile.ResolveEffectiveBiome(room);
            var profile = BiomeVisualProfile.ForBiome(effectiveBiome);
            int seed = StableHash(room.RoomId);
            var rng = new Random(seed);
            int manhattan = Math.Abs(room.RelX) + Math.Abs(room.RelZ);
            float densityScale = manhattan <= 1 ? 1.0f : 0.78f;

            var reservedSides = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

            // A) Iconic Landmarks & Gatehouses (layout-aware orientation!)
            PlaceLandmarksForRoom(visual, room, effectiveBiome, profile, roomLookup, reservedSides, texGate, texRuinArch, texBlueTower, stoneWallMat);

            // B) Vertical Exits (U / D): Clear 3D Inclined Mountain Trails or Carved Stone Staircases!
            bool hasUp = room.Exits.Any(e => e.Direction == "U");
            bool hasDown = room.Exits.Any(e => e.Direction == "D");
            if (hasUp || hasDown)
            {
                var roomTrailTex = _art.TryGet(ArtCategory.Terrain, profile.TrailAsset) ?? texTrail;
                PlaceVerticalPassages(chunkRoot, room, profile, hasUp, hasDown, reservedSides, roomTrailTex, texMountainRock, texCaveStone, earthSideMat);
            }

            // C) Map-Layout-Aware Closed-Border Walls, Cliffs, Canyon Ridges & Riverbanks
            PlaceBorderBarriers(visual, room, effectiveBiome, profile, roomLookup, reservedSides, texCliffWall, texGrassTuft, stoneWallMat, texCaveStone, rng);

            // D) Dedicated Biome Primary Props (never wrong-biome assets!)
            Texture2D? primaryTex = string.IsNullOrEmpty(profile.PrimaryPropAsset)
                ? null
                : _art.TryGet(ArtCategory.Environment, profile.PrimaryPropAsset);
            if (primaryTex is not null && profile.PrimaryPropCount > 0)
            {
                int count = Math.Min(6, (int)MathF.Round(profile.PrimaryPropCount * 0.48f * densityScale));
                for (int i = 0; i < count; i++)
                {
                    float ang = Mathf.Lerp(Mathf.Pi * 0.85f, Mathf.Pi * 2.15f, (i + 0.5f) / Math.Max(1, count))
                                + (float)(rng.NextDouble() - 0.5) * 0.30f;
                    float dist = 4.3f + (float)rng.NextDouble() * 1.5f;
                    float lx = MathF.Cos(ang) * dist;
                    float lz = MathF.Sin(ang) * dist;
                    float wx = center.X + lx;
                    float wz = center.Z + lz;

                    if (DistToRoad(wx, wz) > 3.1f)
                    {
                        float h = profile.PrimaryPropHeight * (0.86f + (float)rng.NextDouble() * 0.28f);
                        float shade = lz < -2.0f ? 0.88f : 1.0f;
                        var tint = new Color(profile.TreeTint.R * shade, profile.TreeTint.G * shade, profile.TreeTint.B * shade);
                        chunkRoot.AddChild(CreateCutoutSprite(
                            primaryTex, new Vector3(lx, 0, lz), h,
                            billboard: true, flipH: rng.Next(2) == 0, modulate: tint));
                    }
                }
            }

            // E) Dedicated Biome Secondary Props
            Texture2D? secondaryTex = string.IsNullOrEmpty(profile.SecondaryPropAsset)
                ? null
                : _art.TryGet(ArtCategory.Environment, profile.SecondaryPropAsset);
            if (secondaryTex is not null && profile.SecondaryPropCount > 0)
            {
                int count = Math.Min(5, (int)MathF.Round(profile.SecondaryPropCount * 0.5f * densityScale));
                for (int i = 0; i < count; i++)
                {
                    float ang = (i / (float)Math.Max(1, count)) * Mathf.Tau + (float)rng.NextDouble() * 0.35f;
                    float dist = 3.9f + (float)rng.NextDouble() * 1.8f;
                    float lx = MathF.Cos(ang) * dist;
                    float lz = MathF.Sin(ang) * dist;
                    if (DistToRoad(center.X + lx, center.Z + lz) > 2.8f)
                    {
                        float h = profile.SecondaryPropHeight * (0.82f + (float)rng.NextDouble() * 0.36f);
                        chunkRoot.AddChild(CreateCutoutSprite(
                            secondaryTex, new Vector3(lx, 0, lz), h,
                            billboard: true, flipH: rng.Next(2) == 0, modulate: profile.BushTint));
                    }
                }
            }

            if (profile.HasGodRays && manhattan <= 1)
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
                chunkRoot.AddChild(new MeshInstance3D
                {
                    Mesh = new PlaneMesh { Size = new Vector2(4.2f, 13.0f) },
                    MaterialOverride = rayMat,
                    Position = new Vector3(0.5f, 5.8f, -0.8f),
                    RotationDegrees = new Vector3(68, 25, 22),
                });
            }

            if (profile.AccentLightColor.HasValue && manhattan <= 1)
            {
                chunkRoot.AddChild(new OmniLight3D
                {
                    LightColor = profile.AccentLightColor.Value,
                    LightEnergy = profile.AccentLightEnergy * 1.15f,
                    OmniRange = 16f,
                    Position = new Vector3(0, 4.5f, 0),
                });
            }

            if (profile.MistCount > 0 && manhattan <= 2)
            {
                for (int m = 0; m < Math.Min(2, profile.MistCount); m++)
                {
                    float mx = m == 0 ? -5.8f : 5.8f;
                    float mz = (float)(rng.NextDouble() - 0.5) * 6f;
                    var mist = new Sprite3D
                    {
                        Texture = texMist,
                        PixelSize = 0.032f,
                        Billboard = BaseMaterial3D.BillboardModeEnum.FixedY,
                        Shaded = false,
                        Modulate = profile.MistTint,
                        Position = new Vector3(mx, 0.85f, mz),
                    };
                    chunkRoot.AddChild(mist);
                    MistPuffs.Add((mist, mx, (float)(rng.NextDouble() * Mathf.Tau)));
                }
            }

            if (room.Entities.Count > 0)
            {
                PlaceRoomEntities(chunkRoot, room, Vector3.Zero, fallbackMobTex);
            }

            // Index sprites & lights for smooth fade-in / fade-out during room-to-room glides
            IndexVisualChildren(chunkRoot, visual);

            visual.SetReveal(visual.Reveal);
        }

        UpdateBridgeVisibility();
    }

    private static void IndexVisualChildren(Node node, RoomChunkVisual visual)
    {
        foreach (Node child in node.GetChildren())
        {
            if (child is Sprite3D sp)
            {
                visual.Sprites.Add(sp);
                visual.SpriteBaseModulates.Add(sp.Modulate);
            }
            else if (child is OmniLight3D ol)
            {
                visual.Lights.Add(ol);
                visual.LightBaseEnergies.Add(ol.LightEnergy);
            }
            else if (child is Node3D && child is not AnimatedEntityCutout)
            {
                IndexVisualChildren(child, visual);
            }
        }
    }

    /// <summary>
    /// Hides any tall border barrier that sits directly between the camera and the room center
    /// so the 3/4 cutaway diorama view always stays clear as the player orbits the camera.
    /// Gatehouses and city-gate walls stay visible so you can admire them from both sides!
    /// </summary>
    public void UpdateCameraOcclusion(Vector3 cameraWorldPos)
    {
        foreach (var (_, visual) in RoomVisuals)
        {
            if (visual.Reveal <= 0.01f || visual.BorderBarriers.Count == 0) continue;
            var toCam = (cameraWorldPos - visual.BasePos) with { Y = 0f };
            if (toCam.LengthSquared() < 0.01f) continue;
            toCam = toCam.Normalized();

            foreach (var barrier in visual.BorderBarriers)
            {
                if (!GodotObject.IsInstanceValid(barrier.Node)) continue;
                if (barrier.KeepVisible)
                {
                    barrier.Node.Visible = true;
                    continue;
                }
                // If this border wall faces strongly toward the camera (foreground edge), hide it
                // so the player hero & room floor remain unobstructed.
                float dot = barrier.OutwardNormal.Dot(toCam);
                barrier.Node.Visible = dot < 0.42f;
            }
        }
    }

    public void AnimateRoomTransitions(string fromRoomId, string? toRoomId, float glideT, HashSet<string> fromAdjIds, HashSet<string> toAdjIds)
    {
        foreach (var (roomId, visual) in RoomVisuals)
        {
            bool visibleAtStart = roomId.Equals(fromRoomId, StringComparison.OrdinalIgnoreCase) || fromAdjIds.Contains(roomId);
            bool visibleAtEnd = toRoomId is null
                ? visibleAtStart
                : roomId.Equals(toRoomId, StringComparison.OrdinalIgnoreCase) || toAdjIds.Contains(roomId);

            float target = (visibleAtStart, visibleAtEnd) switch
            {
                (true, true) => 1f,
                (false, false) => 0f,
                (false, true) => glideT,
                (true, false) => 1f - glideT,
            };
            visual.SetReveal(target);
        }
        UpdateBridgeVisibility();
    }

    private void UpdateBridgeVisibility()
    {
        foreach (var (roomA, roomB, bridgeNode) in Bridges)
        {
            if (!GodotObject.IsInstanceValid(bridgeNode)) continue;
            float rA = RoomVisuals.TryGetValue(roomA, out var vA) ? vA.Reveal : 0f;
            float rB = RoomVisuals.TryGetValue(roomB, out var vB) ? vB.Reveal : 0f;
            float vis = MathF.Min(rA, rB);
            bridgeNode.Visible = vis > 0.05f;
        }
    }

    private static void BuildCutawayRoomSlab(
        Node3D worldRoot,
        Vector3 center,
        BiomeVisualProfile profile,
        Texture2D texGround,
        Texture2D? texGroundNormal,
        Material earthSideMat,
        bool isWater)
    {
        worldRoot.AddChild(new MeshInstance3D
        {
            Mesh = new BoxMesh { Size = new Vector3(SlabSize, SlabThickness, SlabSize) },
            MaterialOverride = earthSideMat,
            Position = center + new Vector3(0, -SlabThickness * 0.5f - 0.01f, 0),
        });

        var topMat = new StandardMaterial3D
        {
            AlbedoTexture = texGround,
            AlbedoColor = profile.GroundTint,
            NormalEnabled = texGroundNormal is not null,
            NormalTexture = texGroundNormal,
            NormalScale = 1.15f,
            Roughness = isWater ? 0.36f : 0.94f,
            Metallic = isWater ? 0.12f : 0.0f,
            Uv1Scale = new Vector3(2.4f, 2.4f, 1),
            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
        };
        worldRoot.AddChild(new MeshInstance3D
        {
            Mesh = new PlaneMesh { Size = new Vector2(SlabSize + 0.04f, SlabSize + 0.04f) },
            MaterialOverride = topMat,
            Position = center + new Vector3(0, 0.01f, 0),
        });
    }

    private static void BuildWoodenBridgeDeck(
        Node3D chunkRoot,
        List<(Vector3 LocalMidpoint, bool Connected, string Direction)> exitMidpoints,
        bool isDock)
    {
        var plankMat = new StandardMaterial3D
        {
            AlbedoColor = new Color(0.46f, 0.32f, 0.20f),
            Roughness = 0.90f,
        };
        var postMat = new StandardMaterial3D
        {
            AlbedoColor = new Color(0.32f, 0.22f, 0.13f),
            Roughness = 0.92f,
        };

        // Central wooden platform over the river/water
        float centerSize = isDock ? 7.8f : 4.6f;
        chunkRoot.AddChild(new MeshInstance3D
        {
            Mesh = new BoxMesh { Size = new Vector3(centerSize, 0.28f, centerSize) },
            MaterialOverride = plankMat,
            Position = new Vector3(0, 0.20f, 0),
        });

        // Corner timber pilings
        float pOff = centerSize * 0.45f;
        foreach (float sx in new[] { -1f, 1f })
        {
            foreach (float sz in new[] { -1f, 1f })
            {
                chunkRoot.AddChild(new MeshInstance3D
                {
                    Mesh = new CylinderMesh { TopRadius = 0.22f, BottomRadius = 0.25f, Height = 1.4f },
                    MaterialOverride = postMat,
                    Position = new Vector3(sx * pOff, 0.55f, sz * pOff),
                });
            }
        }

        // Extend timber spans toward each horizontal exit
        foreach (var (localMid, _, _) in exitMidpoints)
        {
            float len = MathF.Min(localMid.Length(), SlabSize * 0.58f);
            if (len < 0.5f) continue;
            float rotY = Mathf.Atan2(localMid.X, localMid.Z);
            var dirNorm = localMid.Normalized();
            var mid = dirNorm * (len * 0.5f);

            chunkRoot.AddChild(new MeshInstance3D
            {
                Mesh = new BoxMesh { Size = new Vector3(3.8f, 0.26f, len) },
                MaterialOverride = plankMat,
                Position = mid + new Vector3(0, 0.20f, 0),
                Rotation = new Vector3(0, rotY, 0),
            });

            // Side bridge railings
            var perp = new Vector3(-dirNorm.Z, 0, dirNorm.X);
            foreach (float side in new[] { -1.82f, 1.82f })
            {
                chunkRoot.AddChild(new MeshInstance3D
                {
                    Mesh = new BoxMesh { Size = new Vector3(0.16f, 0.14f, len) },
                    MaterialOverride = postMat,
                    Position = mid + perp * side + new Vector3(0, 0.92f, 0),
                    Rotation = new Vector3(0, rotY, 0),
                });
            }
        }
    }

    private void PlaceLandmarksForRoom(
        RoomChunkVisual visual,
        RoomNodeProto room,
        string effectiveBiome,
        BiomeVisualProfile profile,
        Dictionary<string, RoomNodeProto> roomLookup,
        HashSet<string> reservedSides,
        Texture2D texGate,
        Texture2D texRuinArch,
        Texture2D texBlueTower,
        Material stoneWallMat)
    {
        var chunkRoot = visual.Root;
        string lowerName = room.Name.ToLowerInvariant();
        bool isShadowmere = effectiveBiome == "shadowmere";
        var wallTint = isShadowmere ? new Color(0.62f, 0.58f, 0.78f) : Colors.White;

        // 1. Silvermere / Shadowmere Fortified City Gates (layout-aware wall orientation!)
        if (room.RoomId is "1/1382" or "1/1381" or "1/1" or "5/1" or "5/2" || lowerName.Contains("gate"))
        {
            // Determine which cardinal border the city wall runs along
            string wallSide = DetermineGateWallSide(room, roomLookup);
            reservedSides.Add(wallSide);

            if (room.RoomId is "1/1381" or "5/1" || lowerName.Contains("inner bailey"))
            {
                // Inside the gatehouse bailey passage: twin fortified stone walls flank the passage
                bool ewPassage = room.Exits.Any(e => e.Direction is "E" or "W");
                if (ewPassage)
                {
                    AddCityWallBorder(visual, "N", stoneWallMat, wallTint, keepVisible: false);
                    AddCityWallBorder(visual, "S", stoneWallMat, wallTint, keepVisible: false);
                    reservedSides.Add("N");
                    reservedSides.Add("S");
                }
                else
                {
                    AddCityWallBorder(visual, "E", stoneWallMat, wallTint, keepVisible: false);
                    AddCityWallBorder(visual, "W", stoneWallMat, wallTint, keepVisible: false);
                    reservedSides.Add("E");
                    reservedSides.Add("W");
                }
            }

            PlaceCityWallWithGate(visual, wallSide, texGate, stoneWallMat, wallTint);
            return;
        }

        // 2. Blue Tower landmark
        if (effectiveBiome == "blue_tower" || lowerName.Contains("blue tower"))
        {
            var towerPos = new Vector3(-2.6f, 0, -2.6f);
            chunkRoot.AddChild(CreateCutoutSprite(texBlueTower, towerPos, heightMeters: 17.5f, billboard: true));
            chunkRoot.AddChild(new OmniLight3D
            {
                LightColor = new Color(0.38f, 0.74f, 1.0f),
                LightEnergy = 5.5f,
                OmniRange = 28f,
                Position = towerPos + new Vector3(2.5f, 6.5f, 2.5f),
            });
            return;
        }

        // 3. Ruin / Temple Entry Archways
        bool isEntryArch = room.RoomId == "1/1396"
            || lowerName.Contains("entry")
            || lowerName.Contains("entrance")
            || lowerName.Contains("arch")
            || lowerName.Contains("ruin")
            || (profile.PlaceRuinArches && (StableHash(room.RoomId) % 3 == 0));

        if (isEntryArch)
        {
            var archOffset = new Vector3(0.4f, 0, -3.2f);
            chunkRoot.AddChild(CreateCutoutSprite(texRuinArch, archOffset, heightMeters: 7.2f, billboard: false, rotY: 0f, modulate: profile.GroundTint));
            chunkRoot.AddChild(new OmniLight3D
            {
                LightColor = new Color(1.0f, 0.66f, 0.28f),
                LightEnergy = 3.6f,
                OmniRange = 16f,
                Position = archOffset + new Vector3(0.8f, 2.5f, 1.2f),
            });
        }
    }

    private static string DetermineGateWallSide(RoomNodeProto room, Dictionary<string, RoomNodeProto> roomLookup)
    {
        // Explicit known landmarks for Silvermere & Shadowmere East/Main Gates:
        // 1/1382 is OUTSIDE Silvermere East Gate -> wall runs N-S along the West border!
        if (room.RoomId == "1/1382") return "W";
        // 1/1 is INSIDE Silvermere Town Gates -> wall runs N-S along the East border (seen from inside!)
        if (room.RoomId == "1/1") return "E";
        // 1/1381 is Inner Bailey between 1/1 (W) and 1/1382 (E) -> outer gate stands on East border
        if (room.RoomId == "1/1381") return "E";

        // Infer from any door exit or biome-transition exit
        foreach (var ex in room.Exits)
        {
            if (ex.Direction is not ("N" or "E" or "S" or "W")) continue;
            if (ex.IsDoor) return ex.Direction;
            if (roomLookup.TryGetValue(ex.TargetRoomId, out var target))
            {
                string bA = BiomeVisualProfile.ResolveEffectiveBiome(room);
                string bB = BiomeVisualProfile.ResolveEffectiveBiome(target);
                if (!bA.Equals(bB, StringComparison.OrdinalIgnoreCase))
                {
                    return ex.Direction;
                }
            }
        }

        // Default to West or North border
        return room.Exits.Any(e => e.Direction == "W") ? "W" : "N";
    }

    /// <summary>
    /// Places the medieval stone city gate centered on the given cardinal border (e.g. West border
    /// running North-South for Silvermere East Gate) flanked by 3D crenellated stone city wall segments
    /// running all the way to both corners of the room. Double-sided so it reads cleanly from outside & inside!
    /// </summary>
    private static void PlaceCityWallWithGate(
        RoomChunkVisual visual,
        string sideDir,
        Texture2D texGate,
        Material stoneWallMat,
        Color tint)
    {
        var (normal, rotY) = GetCardinalTransform(sideDir);
        float edgeDist = SlabSize * 0.47f;
        var borderCenter = normal * edgeDist;

        var group = new Node3D
        {
            Name = $"CityGateWall_{sideDir}",
            Position = borderCenter,
            Rotation = new Vector3(0, rotY, 0),
        };

        // Gatehouse sprite centered on the border, running parallel to the wall (double-sided!)
        var gateSprite = CreateCutoutSprite(texGate, Vector3.Zero, heightMeters: 7.4f, billboard: false, rotY: 0f, modulate: tint);
        gateSprite.DoubleSided = true;
        group.AddChild(gateSprite);

        // Flanking 3D crenellated stone city wall wings extending left and right to the room corners!
        var wallMat = stoneWallMat;
        if (tint != Colors.White)
        {
            var tinted = (StandardMaterial3D)stoneWallMat.Duplicate();
            tinted.AlbedoColor = tinted.AlbedoColor * tint;
            wallMat = tinted;
        }

        foreach (float sideSign in new[] { -1f, 1f })
        {
            float wingCenterX = sideSign * 4.85f;
            float wingWidth = 3.9f;
            BuildCrenellatedWallSegment(group, new Vector3(wingCenterX, 0, 0), wingWidth, height: 4.5f, depth: 1.05f, wallMat);
        }

        // Warm gatehouse sconces on BOTH sides of the wall (outside & inside!)
        foreach (float zOff in new[] { -1.4f, 1.4f })
        {
            group.AddChild(new OmniLight3D
            {
                LightColor = new Color(1.0f, 0.70f, 0.32f),
                LightEnergy = 3.2f,
                OmniRange = 14f,
                Position = new Vector3(0, 3.6f, zOff),
            });
        }

        visual.Root.AddChild(group);
        visual.BorderBarriers.Add(new BorderBarrierRef
        {
            Node = group,
            OutwardNormal = normal,
            KeepVisible = true, // Gate & its wall stay visible from both outside and inside!
        });
    }

    private static void AddCityWallBorder(RoomChunkVisual visual, string sideDir, Material stoneWallMat, Color tint, bool keepVisible)
    {
        var (normal, rotY) = GetCardinalTransform(sideDir);
        float edgeDist = SlabSize * 0.47f;

        var wallMat = stoneWallMat;
        if (tint != Colors.White)
        {
            var tinted = (StandardMaterial3D)stoneWallMat.Duplicate();
            tinted.AlbedoColor = tinted.AlbedoColor * tint;
            wallMat = tinted;
        }

        var group = new Node3D
        {
            Name = $"CityWall_{sideDir}",
            Position = normal * edgeDist,
            Rotation = new Vector3(0, rotY, 0),
        };
        BuildCrenellatedWallSegment(group, Vector3.Zero, width: SlabSize + 0.2f, height: 4.4f, depth: 1.05f, wallMat);

        visual.Root.AddChild(group);
        visual.BorderBarriers.Add(new BorderBarrierRef
        {
            Node = group,
            OutwardNormal = normal,
            KeepVisible = keepVisible,
        });
    }

    private static void BuildCrenellatedWallSegment(Node3D parent, Vector3 localPos, float width, float height, float depth, Material mat)
    {
        // Main stone wall body
        parent.AddChild(new MeshInstance3D
        {
            Mesh = new BoxMesh { Size = new Vector3(width, height, depth) },
            MaterialOverride = mat,
            Position = localPos + new Vector3(0, height * 0.5f, 0),
        });

        // Stone parapet ledge
        parent.AddChild(new MeshInstance3D
        {
            Mesh = new BoxMesh { Size = new Vector3(width + 0.12f, 0.28f, depth + 0.22f) },
            MaterialOverride = mat,
            Position = localPos + new Vector3(0, height + 0.14f, 0),
        });

        // Battlement merlons along the top
        int merlonCount = Math.Max(2, (int)(width / 1.55f));
        float step = width / merlonCount;
        float startX = -width * 0.5f + step * 0.5f;
        for (int i = 0; i < merlonCount; i++)
        {
            parent.AddChild(new MeshInstance3D
            {
                Mesh = new BoxMesh { Size = new Vector3(step * 0.58f, 0.68f, depth * 0.92f) },
                MaterialOverride = mat,
                Position = localPos + new Vector3(startX + i * step, height + 0.62f, 0),
            });
        }
    }

    /// <summary>
    /// Builds clear 3D upward and downward inclinations for U / D exits:
    /// - Outdoor biomes (e.g. Storm Mountain): steeply sloped rocky mountain trail ramp with stone steps & cairns
    /// - Indoor biomes (dungeons, caves, temples, towns): carved 3D ascending/descending stone staircases
    /// </summary>
    private static void PlaceVerticalPassages(
        Node3D chunkRoot,
        RoomNodeProto room,
        BiomeVisualProfile profile,
        bool hasUp,
        bool hasDown,
        HashSet<string> reservedSides,
        Texture2D texTrail,
        Texture2D texMountainRock,
        Texture2D texCaveStone,
        Material earthSideMat)
    {
        var openHorizontal = new HashSet<string>(
            room.Exits.Where(e => e.Direction is not ("U" or "D")).Select(e => e.Direction),
            StringComparer.OrdinalIgnoreCase);

        string PickFreeSide(params string[] preferred)
        {
            foreach (var dir in preferred)
            {
                if (!openHorizontal.Contains(dir) && !reservedSides.Contains(dir))
                {
                    reservedSides.Add(dir);
                    return dir;
                }
            }
            foreach (var dir in new[] { "N", "W", "E", "S" })
            {
                if (!reservedSides.Contains(dir))
                {
                    reservedSides.Add(dir);
                    return dir;
                }
            }
            return "N";
        }

        if (hasUp)
        {
            string upSide = PickFreeSide("N", "W", "E", "S");
            if (profile.IsOutdoorVertical)
                BuildOutdoorInclinedTrail(chunkRoot, upSide, goingUp: true, profile, texTrail, texMountainRock, earthSideMat);
            else
                BuildIndoorStoneStairs(chunkRoot, upSide, goingUp: true, texCaveStone);
        }

        if (hasDown)
        {
            string downSide = PickFreeSide("W", "S", "E", "N");
            if (profile.IsOutdoorVertical)
                BuildOutdoorInclinedTrail(chunkRoot, downSide, goingUp: false, profile, texTrail, texMountainRock, earthSideMat);
            else
                BuildIndoorStoneStairs(chunkRoot, downSide, goingUp: false, texCaveStone);
        }
    }

    private static void BuildOutdoorInclinedTrail(
        Node3D chunkRoot,
        string sideDir,
        bool goingUp,
        BiomeVisualProfile profile,
        Texture2D texTrail,
        Texture2D texMountainRock,
        Material earthSideMat)
    {
        var (normal, rotY) = GetCardinalTransform(sideDir);
        // Orient local -Z along `normal` so local Z = -1.6 -> -6.8 runs outward toward the room edge!
        float yaw = Mathf.Atan2(-normal.X, -normal.Z);
        var group = new Node3D
        {
            Name = goingUp ? $"UpMountainTrail_{sideDir}" : $"DownMountainTrail_{sideDir}",
            Rotation = new Vector3(0, yaw, 0),
        };

        var rockMat = new StandardMaterial3D
        {
            AlbedoTexture = texMountainRock,
            AlbedoColor = profile.GroundTint * 0.92f,
            Roughness = 0.94f,
            Uv1Scale = new Vector3(1.5f, 1.5f, 1f),
        };
        var trailMat = new StandardMaterial3D
        {
            AlbedoTexture = texTrail,
            AlbedoColor = profile.TrailTint,
            Roughness = 0.92f,
            Uv1Scale = new Vector3(1.0f, 2.2f, 1f),
        };

        if (goingUp)
        {
            // Clearly inclined 3D rocky trail climbing UPWARD from z=-1.5 (y=0.05) to z=-6.7 (y=+4.1)
            float startZ = -1.5f;
            float endZ = -6.7f;
            float topY = 4.1f;
            float width = 3.5f;

            // Sloped solid rock ramp wedge mesh
            group.AddChild(new MeshInstance3D
            {
                Mesh = BuildSlopedWedgeMesh(width, startZ, 0.04f, endZ, topY, baseBottomY: 0.0f),
                MaterialOverride = rockMat,
            });

            // Stepped stone ledges climbing up the slope for unmistakable upward readability!
            int steps = 7;
            for (int i = 0; i < steps; i++)
            {
                float t = (i + 0.5f) / steps;
                float z = Mathf.Lerp(startZ, endZ, t);
                float y = Mathf.Lerp(0.12f, topY - 0.15f, t);
                group.AddChild(new MeshInstance3D
                {
                    Mesh = new BoxMesh { Size = new Vector3(width - 0.35f, 0.24f, 0.72f) },
                    MaterialOverride = trailMat,
                    Position = new Vector3(0, y, z),
                });
            }

            // Upper rocky landing ledge at the crest
            group.AddChild(new MeshInstance3D
            {
                Mesh = new BoxMesh { Size = new Vector3(width + 0.9f, 0.65f, 1.6f) },
                MaterialOverride = rockMat,
                Position = new Vector3(0, topY - 0.25f, endZ - 0.5f),
            });

            // Flanking cliff-shoulder boulders framing the climb
            foreach (float sx in new[] { -2.25f, 2.25f })
            {
                group.AddChild(new MeshInstance3D
                {
                    Mesh = new BoxMesh { Size = new Vector3(1.2f, 2.4f, 2.6f) },
                    MaterialOverride = rockMat,
                    Position = new Vector3(sx, 1.2f, -4.4f),
                    RotationDegrees = new Vector3(0, sx > 0 ? -12 : 12, sx > 0 ? 8 : -8),
                });
            }

            // Sky-blue upward trail beacon cairn at the summit
            var cairnMat = new StandardMaterial3D
            {
                AlbedoColor = new Color(0.58f, 0.88f, 1.0f),
                EmissionEnabled = true,
                Emission = new Color(0.45f, 0.82f, 1.0f),
                EmissionEnergyMultiplier = 2.0f,
            };
            group.AddChild(new MeshInstance3D
            {
                Mesh = new CylinderMesh { TopRadius = 0.04f, BottomRadius = 0.36f, Height = 0.95f },
                MaterialOverride = cairnMat,
                Position = new Vector3(0, topY + 0.52f, endZ - 0.2f),
            });
            group.AddChild(new OmniLight3D
            {
                LightColor = new Color(0.55f, 0.86f, 1.0f),
                LightEnergy = 3.2f,
                OmniRange = 13f,
                Position = new Vector3(0, topY + 1.2f, endZ + 0.5f),
            });
        }
        else
        {
            // Clearly inclined 3D rocky descent sloping DOWNWARD from z=-2.2 (y=0.04) to z=-7.4 (y=-3.4)
            float startZ = -2.2f;
            float endZ = -7.4f;
            float bottomY = -3.4f;
            float width = 3.4f;

            // Descending solid rock ramp extending off the slab edge
            group.AddChild(new MeshInstance3D
            {
                Mesh = BuildSlopedWedgeMesh(width, startZ, 0.04f, endZ, bottomY, baseBottomY: bottomY - 1.1f),
                MaterialOverride = earthSideMat,
            });

            int steps = 6;
            for (int i = 0; i < steps; i++)
            {
                float t = (i + 0.5f) / steps;
                float z = Mathf.Lerp(startZ, endZ, t);
                float y = Mathf.Lerp(-0.08f, bottomY + 0.15f, t);
                group.AddChild(new MeshInstance3D
                {
                    Mesh = new BoxMesh { Size = new Vector3(width - 0.3f, 0.22f, 0.78f) },
                    MaterialOverride = trailMat,
                    Position = new Vector3(0, y, z),
                });
            }

            // Warm amber descent trail cairn at the rim
            var cairnMat = new StandardMaterial3D
            {
                AlbedoColor = new Color(1.0f, 0.72f, 0.34f),
                EmissionEnabled = true,
                Emission = new Color(1.0f, 0.62f, 0.22f),
                EmissionEnergyMultiplier = 2.0f,
            };
            group.AddChild(new MeshInstance3D
            {
                Mesh = new CylinderMesh { TopRadius = 0.32f, BottomRadius = 0.06f, Height = 0.85f },
                MaterialOverride = cairnMat,
                Position = new Vector3(1.85f, 0.52f, startZ - 0.4f),
            });
            group.AddChild(new OmniLight3D
            {
                LightColor = new Color(1.0f, 0.68f, 0.30f),
                LightEnergy = 3.0f,
                OmniRange = 13f,
                Position = new Vector3(0, 0.8f, startZ - 1.8f),
            });
        }

        chunkRoot.AddChild(group);
    }

    private static void BuildIndoorStoneStairs(Node3D chunkRoot, string sideDir, bool goingUp, Texture2D texStone)
    {
        var (normal, _) = GetCardinalTransform(sideDir);
        float yaw = Mathf.Atan2(-normal.X, -normal.Z);
        var group = new Node3D
        {
            Name = goingUp ? $"UpStairs_{sideDir}" : $"DownStairs_{sideDir}",
            Rotation = new Vector3(0, yaw, 0),
        };

        var stoneMat = new StandardMaterial3D
        {
            AlbedoTexture = texStone,
            AlbedoColor = new Color(0.84f, 0.82f, 0.80f),
            Roughness = 0.90f,
        };

        if (goingUp)
        {
            int steps = 8;
            for (int i = 0; i < steps; i++)
            {
                float h = (i + 1) * 0.44f;
                float z = -1.8f - i * 0.56f;
                group.AddChild(new MeshInstance3D
                {
                    Mesh = new BoxMesh { Size = new Vector3(2.9f, h, 0.58f) },
                    MaterialOverride = stoneMat,
                    Position = new Vector3(0, h * 0.5f, z),
                });
            }
            group.AddChild(new OmniLight3D
            {
                LightColor = new Color(0.62f, 0.88f, 1.0f),
                LightEnergy = 3.0f,
                OmniRange = 12f,
                Position = new Vector3(0, 4.2f, -5.8f),
            });
        }
        else
        {
            // Dark framed stairwell opening + descending stone steps
            var pitMat = new StandardMaterial3D
            {
                AlbedoColor = new Color(0.04f, 0.04f, 0.06f),
                ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
            };
            group.AddChild(new MeshInstance3D
            {
                Mesh = new PlaneMesh { Size = new Vector2(2.8f, 3.6f) },
                MaterialOverride = pitMat,
                Position = new Vector3(0, 0.06f, -4.3f),
            });
            for (int i = 0; i < 5; i++)
            {
                group.AddChild(new MeshInstance3D
                {
                    Mesh = new BoxMesh { Size = new Vector3(2.7f, 0.22f, 0.55f) },
                    MaterialOverride = stoneMat,
                    Position = new Vector3(0, -0.25f - i * 0.36f, -2.6f - i * 0.55f),
                });
            }
            // Low stone curb around stairwell
            foreach (float sx in new[] { -1.55f, 1.55f })
            {
                group.AddChild(new MeshInstance3D
                {
                    Mesh = new BoxMesh { Size = new Vector3(0.30f, 0.65f, 3.8f) },
                    MaterialOverride = stoneMat,
                    Position = new Vector3(sx, 0.32f, -4.3f),
                });
            }
            group.AddChild(new OmniLight3D
            {
                LightColor = new Color(1.0f, 0.68f, 0.30f),
                LightEnergy = 3.0f,
                OmniRange = 12f,
                Position = new Vector3(0, 1.1f, -3.5f),
            });
        }

        chunkRoot.AddChild(group);
    }

    private static ArrayMesh BuildSlopedWedgeMesh(float width, float z0, float y0, float z1, float y1, float baseBottomY)
    {
        var st = new SurfaceTool();
        st.Begin(Mesh.PrimitiveType.Triangles);

        float hw = width * 0.5f;
        var bl0 = new Vector3(-hw, baseBottomY, z0);
        var br0 = new Vector3(hw, baseBottomY, z0);
        var tl0 = new Vector3(-hw, y0, z0);
        var tr0 = new Vector3(hw, y0, z0);

        var bl1 = new Vector3(-hw, baseBottomY, z1);
        var br1 = new Vector3(hw, baseBottomY, z1);
        var tl1 = new Vector3(-hw, y1, z1);
        var tr1 = new Vector3(hw, y1, z1);

        void Quad(Vector3 a, Vector3 b, Vector3 c, Vector3 d)
        {
            var n = (b - a).Cross(c - a).Normalized();
            st.SetNormal(n); st.SetUV(new Vector2(0, 0)); st.AddVertex(a);
            st.SetNormal(n); st.SetUV(new Vector2(1, 0)); st.AddVertex(b);
            st.SetNormal(n); st.SetUV(new Vector2(1, 1)); st.AddVertex(c);

            st.SetNormal(n); st.SetUV(new Vector2(0, 0)); st.AddVertex(a);
            st.SetNormal(n); st.SetUV(new Vector2(1, 1)); st.AddVertex(c);
            st.SetNormal(n); st.SetUV(new Vector2(0, 1)); st.AddVertex(d);
        }

        // Top sloped surface
        Quad(tl0, tr0, tr1, tl1);
        // Left side
        Quad(bl1, bl0, tl0, tl1);
        // Right side
        Quad(br0, br1, tr1, tr0);
        // Back vertical face
        Quad(br1, bl1, tl1, tr1);

        st.GenerateNormals();
        return st.Commit();
    }

    /// <summary>
    /// Places biome-appropriate impassable barriers (cliffs, city walls, building facades,
    /// cavern walls, riverbanks, dense forest edges) along closed cardinal borders!
    /// </summary>
    private void PlaceBorderBarriers(
        RoomChunkVisual visual,
        RoomNodeProto room,
        string effectiveBiome,
        BiomeVisualProfile profile,
        Dictionary<string, RoomNodeProto> roomLookup,
        HashSet<string> reservedSides,
        Texture2D? texCliffWall,
        Texture2D texGrassTuft,
        Material stoneWallMat,
        Texture2D texCaveStone,
        Random rng)
    {
        var openDirs = new HashSet<string>(
            room.Exits.Where(e => !e.IsHidden || e.IsRevealed).Select(e => e.Direction),
            StringComparer.OrdinalIgnoreCase);

        bool SideIsBlockedByExit(string dir) => dir switch
        {
            "N" => openDirs.Contains("N") || openDirs.Contains("NE") || openDirs.Contains("NW"),
            "E" => openDirs.Contains("E") || openDirs.Contains("NE") || openDirs.Contains("SE"),
            "S" => openDirs.Contains("S") || openDirs.Contains("SE") || openDirs.Contains("SW"),
            "W" => openDirs.Contains("W") || openDirs.Contains("NW") || openDirs.Contains("SW"),
            _ => false,
        };

        // Check if this room runs along the exterior of Silvermere/Shadowmere's city wall
        // (e.g. rooms immediately N or S of 1/1382 Silvermere East Gate!)
        string? exteriorCityWallSide = DetectAdjacentCityWallSide(room, effectiveBiome, roomLookup);

        foreach (var (dir, normal, rotY) in CardinalSides)
        {
            if (reservedSides.Contains(dir) || SideIsBlockedByExit(dir)) continue;

            if (exteriorCityWallSide is not null && exteriorCityWallSide.Equals(dir, StringComparison.OrdinalIgnoreCase))
            {
                AddCityWallBorder(visual, dir, stoneWallMat, Colors.White, keepVisible: false);
                continue;
            }

            switch (profile.BarrierStyle)
            {
                case BorderBarrierStyle.MountainCliff:
                    if (texCliffWall is not null)
                        AddCliffSpriteBorder(visual, dir, normal, rotY, texCliffWall, height: 5.0f, tint: new Color(0.92f, 0.90f, 0.88f));
                    break;

                case BorderBarrierStyle.DesertCanyon:
                    // Keep open desert plains spacious; add sandstone canyon ridges on tighter corridors
                    if (texCliffWall is not null && room.Exits.Count <= 2)
                        AddCliffSpriteBorder(visual, dir, normal, rotY, texCliffWall, height: 4.3f, tint: new Color(1.0f, 0.72f, 0.44f));
                    break;

                case BorderBarrierStyle.IceRidge:
                    if (texCliffWall is not null)
                        AddCliffSpriteBorder(visual, dir, normal, rotY, texCliffWall, height: 4.5f, tint: new Color(0.84f, 0.94f, 1.0f));
                    break;

                case BorderBarrierStyle.VolcanicWall:
                    if (texCliffWall is not null)
                        AddCliffSpriteBorder(visual, dir, normal, rotY, texCliffWall, height: 4.9f, tint: new Color(0.36f, 0.24f, 0.22f));
                    break;

                case BorderBarrierStyle.CavernWall:
                    AddCavernWallBorder(visual, dir, normal, rotY, texCliffWall, texCaveStone, profile.GroundTint);
                    break;

                case BorderBarrierStyle.CityWall:
                    AddCityWallBorder(visual, dir, stoneWallMat, profile.GroundTint, keepVisible: false);
                    break;

                case BorderBarrierStyle.TownBuildings:
                    AddTownFacadeBorder(visual, dir, normal, rotY, stoneWallMat, effectiveBiome == "shadowmere", rng);
                    break;

                case BorderBarrierStyle.Riverbank:
                    AddRiverbankBorder(visual, dir, normal, rotY, texGrassTuft, profile);
                    break;

                case BorderBarrierStyle.ForestEdge:
                    // Dense treeline along closed forest borders (natural forest wall, no stone!)
                    var treeTex = !string.IsNullOrEmpty(profile.PrimaryPropAsset)
                        ? _art.TryGet(ArtCategory.Environment, profile.PrimaryPropAsset)
                        : null;
                    if (treeTex is not null)
                    {
                        var group = new Node3D { Name = $"ForestEdge_{dir}" };
                        var tangent = new Vector3(-normal.Z, 0, normal.X);
                        foreach (float offset in new[] { -3.4f, 0.0f, 3.4f })
                        {
                            var pos = normal * (SlabSize * 0.45f) + tangent * offset;
                            group.AddChild(CreateCutoutSprite(
                                treeTex, pos,
                                heightMeters: profile.PrimaryPropHeight * (0.85f + (float)rng.NextDouble() * 0.22f),
                                billboard: true, flipH: rng.Next(2) == 0, modulate: profile.TreeTint * 0.92f));
                        }
                        visual.Root.AddChild(group);
                        visual.BorderBarriers.Add(new BorderBarrierRef { Node = group, OutwardNormal = normal, KeepVisible = false });
                    }
                    break;
            }
        }
    }

    private static string? DetectAdjacentCityWallSide(RoomNodeProto room, string effectiveBiome, Dictionary<string, RoomNodeProto> roomLookup)
    {
        if (effectiveBiome is "silvermere" or "shadowmere") return null;
        foreach (var ex in room.Exits)
        {
            if (ex.TargetRoomId == "1/1382") return "W";
            if (roomLookup.TryGetValue(ex.TargetRoomId, out var adj))
            {
                if (adj.RoomId == "1/1382") return "W";
            }
        }
        return null;
    }

    private static void AddCliffSpriteBorder(RoomChunkVisual visual, string dir, Vector3 normal, float rotY, Texture2D texCliff, float height, Color tint)
    {
        var group = new Node3D
        {
            Name = $"CliffBorder_{dir}",
            Position = normal * (SlabSize * 0.46f),
            Rotation = new Vector3(0, rotY, 0),
        };
        var sp = CreateCutoutSprite(texCliff, Vector3.Zero, heightMeters: height, billboard: false, rotY: 0f, modulate: tint);
        sp.DoubleSided = true;
        group.AddChild(sp);

        visual.Root.AddChild(group);
        visual.BorderBarriers.Add(new BorderBarrierRef { Node = group, OutwardNormal = normal, KeepVisible = false });
    }

    private static void AddCavernWallBorder(RoomChunkVisual visual, string dir, Vector3 normal, float rotY, Texture2D? texCliff, Texture2D texCaveStone, Color tint)
    {
        var group = new Node3D
        {
            Name = $"CavernBorder_{dir}",
            Position = normal * (SlabSize * 0.47f),
            Rotation = new Vector3(0, rotY, 0),
        };

        if (texCliff is not null)
        {
            var sp = CreateCutoutSprite(texCliff, Vector3.Zero, heightMeters: 4.5f, billboard: false, rotY: 0f, modulate: tint * 0.72f);
            sp.DoubleSided = true;
            group.AddChild(sp);
        }
        else
        {
            var mat = new StandardMaterial3D { AlbedoTexture = texCaveStone, AlbedoColor = tint * 0.78f, Roughness = 0.95f };
            group.AddChild(new MeshInstance3D
            {
                Mesh = new BoxMesh { Size = new Vector3(SlabSize, 4.0f, 0.9f) },
                MaterialOverride = mat,
                Position = new Vector3(0, 2.0f, 0),
            });
        }

        visual.Root.AddChild(group);
        visual.BorderBarriers.Add(new BorderBarrierRef { Node = group, OutwardNormal = normal, KeepVisible = false });
    }

    private static void AddTownFacadeBorder(RoomChunkVisual visual, string dir, Vector3 normal, float rotY, Material stoneWallMat, bool isShadowmere, Random rng)
    {
        var group = new Node3D
        {
            Name = $"TownBuilding_{dir}",
            Position = normal * (SlabSize * 0.45f),
            Rotation = new Vector3(0, rotY, 0),
        };

        var wallColor = isShadowmere ? new Color(0.42f, 0.40f, 0.52f) : new Color(0.84f, 0.80f, 0.72f);
        var roofColor = isShadowmere ? new Color(0.18f, 0.16f, 0.26f) : new Color(0.36f, 0.22f, 0.18f);
        var winGlow = isShadowmere ? new Color(0.74f, 0.52f, 1.0f) : new Color(1.0f, 0.78f, 0.36f);

        var facadeMat = (StandardMaterial3D)stoneWallMat.Duplicate();
        facadeMat.AlbedoColor = wallColor;
        var roofMat = new StandardMaterial3D { AlbedoColor = roofColor, Roughness = 0.88f };
        var winMat = new StandardMaterial3D
        {
            AlbedoColor = winGlow,
            EmissionEnabled = true,
            Emission = winGlow,
            EmissionEnergyMultiplier = 1.6f,
        };

        float bWidth = 5.4f + (float)rng.NextDouble() * 2.2f;
        float bHeight = 3.8f + (float)rng.NextDouble() * 1.1f;

        // Stone/timber cottage body
        group.AddChild(new MeshInstance3D
        {
            Mesh = new BoxMesh { Size = new Vector3(bWidth, bHeight, 1.8f) },
            MaterialOverride = facadeMat,
            Position = new Vector3(0, bHeight * 0.5f, 0),
        });
        // Pitched slate/shingle roof overhang
        group.AddChild(new MeshInstance3D
        {
            Mesh = new BoxMesh { Size = new Vector3(bWidth + 0.5f, 0.55f, 2.3f) },
            MaterialOverride = roofMat,
            Position = new Vector3(0, bHeight + 0.25f, 0),
        });
        // Warm glowing windows on both faces
        foreach (float wx in new[] { -bWidth * 0.24f, bWidth * 0.24f })
        {
            foreach (float wz in new[] { -0.92f, 0.92f })
            {
                group.AddChild(new MeshInstance3D
                {
                    Mesh = new BoxMesh { Size = new Vector3(0.75f, 0.95f, 0.06f) },
                    MaterialOverride = winMat,
                    Position = new Vector3(wx, bHeight * 0.55f, wz),
                });
            }
        }

        visual.Root.AddChild(group);
        visual.BorderBarriers.Add(new BorderBarrierRef { Node = group, OutwardNormal = normal, KeepVisible = false });
    }

    private static void AddRiverbankBorder(RoomChunkVisual visual, string dir, Vector3 normal, float rotY, Texture2D texGrassTuft, BiomeVisualProfile profile)
    {
        var group = new Node3D
        {
            Name = $"Riverbank_{dir}",
            Position = normal * (SlabSize * 0.45f),
            Rotation = new Vector3(0, rotY, 0),
        };

        var bankMat = new StandardMaterial3D
        {
            AlbedoColor = new Color(0.32f, 0.44f, 0.28f),
            Roughness = 0.94f,
        };
        group.AddChild(new MeshInstance3D
        {
            Mesh = new BoxMesh { Size = new Vector3(SlabSize * 0.94f, 0.48f, 1.25f) },
            MaterialOverride = bankMat,
            Position = new Vector3(0, 0.20f, 0),
        });

        foreach (float x in new[] { -4.2f, -1.6f, 1.6f, 4.2f })
        {
            group.AddChild(CreateCutoutSprite(
                texGrassTuft, new Vector3(x, 0.35f, 0),
                heightMeters: 1.5f, billboard: true, modulate: profile.BushTint));
        }

        visual.Root.AddChild(group);
        visual.BorderBarriers.Add(new BorderBarrierRef { Node = group, OutwardNormal = normal, KeepVisible = true });
    }

    private static (Vector3 Normal, float RotY) GetCardinalTransform(string dir) => dir.ToUpperInvariant() switch
    {
        "N" => (new Vector3(0, 0, -1), 0f),
        "E" => (new Vector3(1, 0, 0), Mathf.Pi * 0.5f),
        "S" => (new Vector3(0, 0, 1), Mathf.Pi),
        "W" => (new Vector3(-1, 0, 0), -Mathf.Pi * 0.5f),
        _ => (new Vector3(0, 0, -1), 0f),
    };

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
            if (tan.LengthSquared() < 0.0001f)
                tan = (p2 - p0) with { Y = 0f };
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

    private void PlaceRoomEntities(
        Node3D worldRoot,
        RoomNodeProto room,
        Vector3 center,
        Texture2D fallbackMobTex)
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

        // If this actor is already rendered in an adjacent room (shadow cutout), smoothly walk it into the current room!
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
                    // Start walk-in from its adjacent-room threshold position so the player visibly sees it enter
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

        // Start slightly outside the room edge along the slot's radial direction and walk smoothly into place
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
        if (modulate.HasValue)
        {
            sprite.Modulate = modulate.Value;
        }
        return sprite;
    }

    private static int StableHash(string s)
    {
        unchecked
        {
            int hash = (int)2166136261;
            foreach (char c in s)
            {
                hash ^= c;
                hash *= 16777619;
            }
            return hash & 0x7FFFFFFF;
        }
    }
}
