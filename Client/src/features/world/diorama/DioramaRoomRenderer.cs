using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Approach A — 3/4 Isometric 2.5D Cutaway Diorama Renderer.
/// Renders each streamed room as a floating, sculpted earth-cutaway diorama slab linked by
/// solid dirt/cobblestone path bridges, populated with hand-painted 2.5D cutouts and
/// 1-room-away shadow figures (matching example_1_25d_diorama_in_3d_v3_1798137297364.jpg).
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

    public sealed class RoomChunkVisual
    {
        public string RoomId { get; init; } = "";
        public Node3D Root { get; init; } = null!;
        public Vector3 BasePos { get; init; }
        public List<Sprite3D> Sprites { get; } = new();
        public List<Color> SpriteBaseModulates { get; } = new();
        public List<OmniLight3D> Lights { get; } = new();
        public List<float> LightBaseEnergies { get; } = new();
        public float Reveal { get; set; } // 0 = hidden in mist, 1 = fully visible

        public void SetReveal(float value)
        {
            Reveal = Mathf.Clamp(value, 0f, 1f);
            bool vis = Reveal > 0.01f;
            Root.Visible = vis;
            if (!vis) return;

            // Smooth cubic ease-out emergence out of the twilight mist (no harsh pop!)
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

        var texGround = _art.Get(ArtCategory.Terrain, "ground_floor");
        var texGroundNormal = _art.Get(ArtCategory.Terrain, "ground_floor_normal");
        var texTrail = _art.Get(ArtCategory.Terrain, "dirt_trail");
        var texTrailNormal = _art.Get(ArtCategory.Terrain, "dirt_trail_normal");
        var texEarthEdge = _art.TryGet(ArtCategory.Terrain, "diorama_earth_edge") ?? texGround;
        var texGrassTuft = _art.Get(ArtCategory.Environment, "grass_tuft");
        var texOak = _art.Get(ArtCategory.Environment, "oak_1");
        var texUndergrowth = _art.Get(ArtCategory.Environment, "undergrowth");
        var texMist = _art.Get(ArtCategory.Environment, "ground_mist");
        var texGodRay = _art.Get(ArtCategory.Environment, "god_ray");
        var texGate = _art.Get(ArtCategory.Landmarks, "silvermere_gate");
        var texRuinArch = _art.Get(ArtCategory.Landmarks, "ruin_arch");
        var texBlueTower = _art.Get(ArtCategory.Landmarks, "blue_tower");
        var fallbackMobTex = _art.Get(ArtCategory.Monsters, "shadow_wolf");

        // Pre-build depth <= 2 rooms IN MEMORY so incoming rooms when moving NEVER snap in!
        // Initially depth <= 1 (current + adjacent) are revealed (1.0), while depth 2 rooms sit pre-built at 0.0
        // and smoothly emerge as you walk toward them!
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

        // Shared cutaway earth-and-stone side material for all diorama islands & bridges
        var earthSideMat = new StandardMaterial3D
        {
            AlbedoTexture = texEarthEdge,
            Roughness = 0.96f,
            Uv1Scale = new Vector3(2.2f, 1.0f, 1.0f),
            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
        };

        var currentProfile = BiomeVisualProfile.ForBiome(currentRoom.Biome);
        var roadShader = ResourceLoader.Load<Shader>("res://src/features/world/diorama/road_blend.gdshader");

        ShaderMaterial MakeRoadMaterial(float repeatV, float fadeStartV = 0f, float fadeEndV = 0f, bool radial = false)
        {
            var sm = new ShaderMaterial { Shader = roadShader };
            sm.SetShaderParameter("albedo_tex", texTrail);
            sm.SetShaderParameter("normal_tex", texTrailNormal);
            sm.SetShaderParameter("tint_color", currentProfile.TrailTint);
            sm.SetShaderParameter("normal_strength", 1.30f);
            sm.SetShaderParameter("uv_repeat_v", repeatV);
            sm.SetShaderParameter("fade_start_v", fadeStartV);
            sm.SetShaderParameter("fade_end_v", fadeEndV);
            sm.SetShaderParameter("radial_mode", radial);
            return sm;
        }

        // 1. Pre-build Floating Cutaway Diorama Slabs (depth <= 2 in memory; each room owns its own Node3D chunk!)
        foreach (var room in preloadedRooms)
        {
            var center = RelativePos(room);
            var profile = BiomeVisualProfile.ForBiome(room.Biome);
            bool isCurrent = room.RoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase);

            var chunkRoot = new Node3D { Name = $"RoomChunk_{room.RoomId.Replace('/', '_')}", Position = center };
            worldRoot.AddChild(chunkRoot);

            BuildCutawayRoomSlab(chunkRoot, Vector3.Zero, profile, texGround, texGroundNormal, earthSideMat, isCurrent);

            RoomVisuals[room.RoomId] = new RoomChunkVisual
            {
                RoomId = room.RoomId,
                Root = chunkRoot,
                BasePos = center,
                Reveal = (isCurrent || adjacentIds.Contains(room.RoomId)) ? 1f : 0f,
            };
        }

        // 2. Build Solid 3D Cutaway Bridges + Fluid Roads (each bridge tracked by its two endpoint rooms!)
        var segments = new List<(Vector3 A, Vector3 B)>();
        var drawnBridges = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        foreach (var room in preloadedRooms)
        {
            var center = RelativePos(room);
            var chunkRoot = RoomVisuals[room.RoomId].Root;
            var profile = BiomeVisualProfile.ForBiome(room.Biome);
            var tuftRng = new Random(StableHash(room.RoomId) ^ 777);

            var exitMidpoints = new List<(Vector3 LocalMidpoint, bool Connected)>();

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

                        // Solid cutaway earth bridge body + continuous painted grassy top surface (no bare grey/brown gap!)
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
                            NormalEnabled = true,
                            NormalTexture = texGroundNormal,
                            NormalScale = 1.15f,
                            Roughness = 0.94f,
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
                // Slightly extend connected ends past the exact midpoint so meeting road ribbons seal with zero seam/gap!
                if (connected && localMid.LengthSquared() > 0.01f)
                {
                    localMid += localMid.Normalized() * 0.45f;
                }
                exitMidpoints.Add((localMid, connected));
                segments.Add((center, edgeMidWorld));
            }

            // Road ribbon lives inside chunkRoot (in room-local coordinates!) so it animates smoothly with the room!
            if (exitMidpoints.Count == 2)
            {
                var pStart = exitMidpoints[0].LocalMidpoint;
                var pEnd = exitMidpoints[1].LocalMidpoint;
                float approxLen = pStart.Length() + pEnd.Length();
                var curveMesh = BuildQuadraticBezierRoadMesh(pStart, Vector3.Zero, pEnd, width: 6.2f, steps: 16);
                // Zero fade on connected bridge ends so ground/road texture never breaks into grey matter!
                float fadeStart = exitMidpoints[0].Connected ? 0.0f : 0.48f;
                float fadeEnd = exitMidpoints[1].Connected ? 0.0f : 0.48f;

                chunkRoot.AddChild(new MeshInstance3D
                {
                    Mesh = curveMesh,
                    MaterialOverride = MakeRoadMaterial(MathF.Max(1.0f, approxLen / 7.2f), fadeStart, fadeEnd, radial: false),
                    Position = new Vector3(0, 0.04f, 0),
                });
            }
            else if (exitMidpoints.Count > 0)
            {
                float yOffset = 0.036f;
                foreach (var (localMid, connected) in exitMidpoints)
                {
                    var branchMesh = BuildQuadraticBezierRoadMesh(Vector3.Zero, localMid * 0.5f, localMid, width: 6.0f, steps: 8);
                    float len = localMid.Length();
                    chunkRoot.AddChild(new MeshInstance3D
                    {
                        Mesh = branchMesh,
                        MaterialOverride = MakeRoadMaterial(
                            MathF.Max(0.8f, len / 7.2f),
                            fadeStartV: 0.30f,
                            fadeEndV: connected ? 0.0f : 0.65f,
                            radial: false),
                        Position = new Vector3(0, yOffset, 0),
                    });
                    yOffset += 0.002f;
                }

                chunkRoot.AddChild(new MeshInstance3D
                {
                    Mesh = new PlaneMesh { Size = new Vector2(7.6f, 7.6f) },
                    MaterialOverride = MakeRoadMaterial(1.0f, radial: true),
                    Position = new Vector3(0, yOffset + 0.004f, 0),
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

        // 3. Populate all preloaded room chunks (local to chunkRoot so reveal/fade animations move everything together!)
        foreach (var room in preloadedRooms)
        {
            var center = RelativePos(room);
            var visual = RoomVisuals[room.RoomId];
            var chunkRoot = visual.Root;
            var profile = BiomeVisualProfile.ForBiome(room.Biome);
            int seed = StableHash(room.RoomId);
            var rng = new Random(seed);
            int manhattan = Math.Abs(room.RelX) + Math.Abs(room.RelZ);
            float densityScale = manhattan <= 1 ? 1.0f : 0.78f;

            // Iconic Landmarks (parented to chunkRoot at local Vector3.Zero!)
            PlaceLandmarksForRoom(chunkRoot, room, Vector3.Zero, profile, texGate, texRuinArch, texBlueTower);

            bool hasUp = room.Exits.Any(e => e.Direction == "U");
            bool hasDown = room.Exits.Any(e => e.Direction == "D");
            if (hasUp || hasDown)
            {
                var markerPos = new Vector3(0, 0, -4.4f);
                chunkRoot.AddChild(CreateCutoutSprite(
                    texRuinArch, markerPos, heightMeters: 6.8f, billboard: false, rotY: 0f,
                    modulate: hasUp ? new Color(0.85f, 0.94f, 1.0f) : new Color(1.0f, 0.80f, 0.58f)));
                chunkRoot.AddChild(new OmniLight3D
                {
                    LightColor = hasUp ? new Color(0.55f, 0.86f, 1.0f) : new Color(1.0f, 0.64f, 0.28f),
                    LightEnergy = 3.2f,
                    OmniRange = 14f,
                    Position = markerPos + new Vector3(0, 2.8f, 0.6f),
                });
            }

            int oakCount = Math.Min(6, (int)MathF.Round(profile.OakCount * 0.45f * densityScale));
            for (int i = 0; i < oakCount; i++)
            {
                float ang = Mathf.Lerp(Mathf.Pi * 0.92f, Mathf.Pi * 2.08f, (i + 0.5f) / Math.Max(1, oakCount))
                            + (float)(rng.NextDouble() - 0.5) * 0.25f;
                float dist = 4.6f + (float)rng.NextDouble() * 1.4f;
                float lx = MathF.Cos(ang) * dist;
                float lz = MathF.Sin(ang) * dist;
                float wx = center.X + lx;
                float wz = center.Z + lz;

                if (DistToRoad(wx, wz) > 3.2f)
                {
                    float h = 8.4f + (float)rng.NextDouble() * 2.6f;
                    float shade = lz < -2.0f ? 0.86f : 1.0f;
                    var tint = new Color(profile.TreeTint.R * shade, profile.TreeTint.G * shade, profile.TreeTint.B * shade);
                    chunkRoot.AddChild(CreateCutoutSprite(
                        texOak, new Vector3(lx, 0, lz), h,
                        billboard: true, flipH: rng.Next(2) == 0, modulate: tint));
                }
            }

            int bushCount = Math.Min(6, (int)MathF.Round(profile.BushCount * 0.5f * densityScale));
            for (int i = 0; i < bushCount; i++)
            {
                float ang = (i / (float)Math.Max(1, bushCount)) * Mathf.Tau + (float)rng.NextDouble() * 0.35f;
                float dist = 4.1f + (float)rng.NextDouble() * 1.7f;
                float lx = MathF.Cos(ang) * dist;
                float lz = MathF.Sin(ang) * dist;
                if (DistToRoad(center.X + lx, center.Z + lz) > 2.8f)
                {
                    chunkRoot.AddChild(CreateCutoutSprite(
                        texUndergrowth, new Vector3(lx, 0, lz),
                        2.1f + (float)rng.NextDouble() * 0.9f,
                        billboard: true, flipH: rng.Next(2) == 0, modulate: profile.BushTint));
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
            foreach (Node child in chunkRoot.GetChildren())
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
            }

            // Apply initial reveal state (1.0 for current & adjacent; 0.0 for preloaded depth-2 rooms!)
            visual.SetReveal(visual.Reveal);
        }

        // Sync initial bridge visibility (only show bridges where BOTH connected rooms are revealed)
        UpdateBridgeVisibility();
    }

    /// <summary>
    /// Smoothly paints incoming rooms (depth 2 -> depth 1) and fades outgoing rooms during the walk glide
    /// so new adjacent rooms emerge fluidly instead of snapping into existence after arrival!
    /// </summary>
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
                (false, true) => glideT,       // Incoming room smoothly emerges as you walk!
                (true, false) => 1f - glideT,  // Outgoing room behind you smoothly fades out!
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
        Texture2D texGroundNormal,
        Material earthSideMat,
        bool isCurrent)
    {
        // Thick stratified earth/rock cross-section base slab
        worldRoot.AddChild(new MeshInstance3D
        {
            Mesh = new BoxMesh { Size = new Vector3(SlabSize, SlabThickness, SlabSize) },
            MaterialOverride = earthSideMat,
            Position = center + new Vector3(0, -SlabThickness * 0.5f - 0.01f, 0),
        });

        // Rich hand-painted top surface of the diorama tile
        var topMat = new StandardMaterial3D
        {
            AlbedoTexture = texGround,
            AlbedoColor = profile.GroundTint,
            NormalEnabled = true,
            NormalTexture = texGroundNormal,
            NormalScale = 1.15f,
            Roughness = 0.94f,
            Uv1Scale = new Vector3(2.4f, 2.4f, 1),
            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
        };
        worldRoot.AddChild(new MeshInstance3D
        {
            Mesh = new PlaneMesh { Size = new Vector2(SlabSize + 0.04f, SlabSize + 0.04f) },
            MaterialOverride = topMat,
            Position = center + new Vector3(0, 0.01f, 0),
        });

        // Subtle glowing gold corner L-brackets (so NO straight line ever cuts across a road opening!)
        if (isCurrent)
        {
            var rimColor = new Color(0.92f, 0.78f, 0.42f, 0.65f);
            var rimMat = new StandardMaterial3D
            {
                AlbedoColor = rimColor,
                EmissionEnabled = true,
                Emission = rimColor,
                EmissionEnergyMultiplier = 1.3f,
                Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
                ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
            };

            float half = SlabSize * 0.5f - 0.12f;
            float arm = 2.1f;
            float thick = 0.13f;
            foreach (float sx in new[] { -1f, 1f })
            {
                foreach (float sz in new[] { -1f, 1f })
                {
                    worldRoot.AddChild(new MeshInstance3D
                    {
                        Mesh = new BoxMesh { Size = new Vector3(arm, 0.03f, thick) },
                        MaterialOverride = rimMat,
                        Position = center + new Vector3(sx * (half - arm * 0.5f), 0.055f, sz * half),
                    });
                    worldRoot.AddChild(new MeshInstance3D
                    {
                        Mesh = new BoxMesh { Size = new Vector3(thick, 0.03f, arm) },
                        MaterialOverride = rimMat,
                        Position = center + new Vector3(sx * half, 0.055f, sz * (half - arm * 0.5f)),
                    });
                }
            }
        }
    }

    /// <summary>
    /// Lofts a single continuous, smoothly curved road strip along a Quadratic Bezier spline
    /// (p0 -> control -> p2) so room-to-room bends curve fluidly with zero straight seam lines!
    /// </summary>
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

            // Quadratic Bezier position & analytic tangent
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

    private void PlaceLandmarksForRoom(
        Node3D worldRoot,
        RoomNodeProto room,
        Vector3 center,
        BiomeVisualProfile profile,
        Texture2D texGate,
        Texture2D texRuinArch,
        Texture2D texBlueTower)
    {
        string lowerName = room.Name.ToLowerInvariant();

        if (room.RoomId is "1/1382" or "1/1" or "5/1" or "5/2" || lowerName.Contains("gate"))
        {
            var gatePos = center + new Vector3(-5.0f, 0, -1.6f);
            var tint = room.Biome == "shadowmere" ? new Color(0.62f, 0.58f, 0.78f) : Colors.White;
            worldRoot.AddChild(CreateCutoutSprite(texGate, gatePos, heightMeters: 10.5f, billboard: false, rotY: Mathf.Pi * 0.25f, modulate: tint));
            worldRoot.AddChild(new OmniLight3D { LightColor = new Color(1.0f, 0.68f, 0.30f), LightEnergy = 3.8f, OmniRange = 18f, Position = gatePos + new Vector3(1.8f, 4.0f, 1.8f) });
            return;
        }

        if (room.Biome == "blue_tower" || lowerName.Contains("blue tower"))
        {
            var towerPos = center + new Vector3(-2.6f, 0, -2.6f);
            worldRoot.AddChild(CreateCutoutSprite(texBlueTower, towerPos, heightMeters: 17.5f, billboard: true));
            worldRoot.AddChild(new OmniLight3D { LightColor = new Color(0.38f, 0.74f, 1.0f), LightEnergy = 5.5f, OmniRange = 28f, Position = towerPos + new Vector3(2.5f, 6.5f, 2.5f) });
            return;
        }

        bool isEntryArch = room.RoomId == "1/1396"
            || lowerName.Contains("entry")
            || lowerName.Contains("entrance")
            || lowerName.Contains("arch")
            || lowerName.Contains("ruin")
            || (profile.PlaceRuinArches && (StableHash(room.RoomId) % 3 == 0));

        if (isEntryArch)
        {
            var archOffset = new Vector3(0.4f, 0, -3.2f);
            worldRoot.AddChild(CreateCutoutSprite(texRuinArch, center + archOffset, heightMeters: 7.2f, billboard: false, rotY: 0f, modulate: profile.GroundTint));
            worldRoot.AddChild(new OmniLight3D { LightColor = new Color(1.0f, 0.66f, 0.28f), LightEnergy = 3.6f, OmniRange = 16f, Position = center + archOffset + new Vector3(0.8f, 2.5f, 1.2f) });
        }
    }

    private void PlaceRoomEntities(
        Node3D worldRoot,
        RoomNodeProto room,
        Vector3 center,
        Texture2D fallbackMobTex)
    {
        int count = room.Entities.Count;
        int roomSeed = StableHash(room.RoomId);

        // Place monsters/NPCs on the far/side edge of the diorama tile (3.2m - 4.2m from center)
        // so they stand clearly opposite the Player Hero Avatar in 3/4 view!
        for (int i = 0; i < count; i++)
        {
            var ent = room.Entities[i];
            float spreadRad = count == 1 ? 0f : Mathf.DegToRad(Mathf.Min(85f, 34f * (count - 1)));
            float t = count == 1 ? 0.5f : i / (float)(count - 1);
            // Center arc along the North-East / back-right edge of the tile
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

    /// <summary>
    /// Dynamically spawns a newly appeared monster, NPC, or player into the current room
    /// when a live "room.actor" event arrives from the server.
    /// </summary>
    public AnimatedEntityCutout? SpawnLiveActor(Node3D worldRoot, RoomNodeProto currentRoom, RoomActorEvent actor)
    {
        // Prune any already-freed dead cutouts first
        Entities.RemoveAll(e => !GodotObject.IsInstanceValid(e) || e.IsDeadRemoved);

        // Avoid duplicate spawn if this instance is already present and alive
        if (!string.IsNullOrEmpty(actor.InstanceId) &&
            Entities.Any(e => !e.IsDying && e.InstanceId.Equals(actor.InstanceId, StringComparison.OrdinalIgnoreCase)))
        {
            return null;
        }

        int existingInRoom = Entities.Count(e => !e.IsDying && e.RoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase));
        int slotIndex = existingInRoom;
        float spreadRad = Mathf.DegToRad(Mathf.Min(110f, 36f * Math.Max(1, slotIndex)));
        float angle = -Mathf.Pi * 0.28f + ((slotIndex % 2 == 0 ? 1f : -1f) * (slotIndex == 0 ? 0f : spreadRad * 0.45f));
        float radius = 3.1f + (slotIndex % 2) * 0.85f;

        var center = RelativePos(currentRoom);
        var pos = center + new Vector3(MathF.Cos(angle) * radius, 0.04f, MathF.Sin(angle) * radius);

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
            Position = pos,
        };
        int maxHp = actor.MaxHp > 0 ? actor.MaxHp : 25;
        int curHp = actor.MaxHp > 0 ? actor.CurrentHp : maxHp;
        cutout.Setup(tex, height, flipH: slotIndex % 2 == 1, seed: StableHash(actor.InstanceId + actor.Name), currentHp: curHp, maxHp: maxHp);
        worldRoot.AddChild(cutout);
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
