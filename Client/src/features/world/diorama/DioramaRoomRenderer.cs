using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Dynamically builds the 2.5D painterly diorama neighborhood around the player
/// from a streamed WorldSnapshotPayload (sliding window across all 55,808 rooms).
/// </summary>
public sealed class DioramaRoomRenderer
{
    public const float RoomSpacing = 16.0f;
    public const float VerticalSpacing = 9.0f;

    private static readonly Dictionary<string, Vector3> DirVectors = new(StringComparer.OrdinalIgnoreCase)
    {
        ["N"] = new(0, 0, -1),
        ["NE"] = new(1, 0, -1),
        ["E"] = new(1, 0, 0),
        ["SE"] = new(1, 0, 1),
        ["S"] = new(0, 0, 1),
        ["SW"] = new(-1, 0, 1),
        ["W"] = new(-1, 0, 0),
        ["NW"] = new(-1, 0, -1),
        ["U"] = new(0, 1, 0),
        ["D"] = new(0, -1, 0),
    };

    private readonly IArtAssetRegistry _art;

    public List<AnimatedEntityCutout> Entities { get; } = new();
    public List<(Sprite3D Sprite, float BaseX, float Phase)> MistPuffs { get; } = new();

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
        var fallbackMobTex = _art.Get(ArtCategory.Monsters, "shadow_wolf");

        var currentProfile = BiomeVisualProfile.ForBiome(currentRoom.Biome);
        var roomLookup = snapshot.VisibleRooms.ToDictionary(r => r.RoomId, StringComparer.OrdinalIgnoreCase);

        // 1. Continuous painted ground plane centered on the current room
        var groundMat = new StandardMaterial3D
        {
            AlbedoTexture = texGround,
            AlbedoColor = currentProfile.GroundTint,
            NormalEnabled = true,
            NormalTexture = texGroundNormal,
            NormalScale = 1.15f,
            Roughness = 0.94f,
            Uv1Scale = new Vector3(36, 36, 1),
            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
        };
        worldRoot.AddChild(new MeshInstance3D
        {
            Mesh = new PlaneMesh { Size = new Vector2(360, 360) },
            MaterialOverride = groundMat,
            Position = Vector3.Zero,
        });

        // 2. Collect horizontal trail segments connecting visible rooms (and horizon stubs)
        var segments = new List<(Vector3 A, Vector3 B)>();
        var drawnEdges = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        var trailMat = new StandardMaterial3D
        {
            AlbedoTexture = texTrail,
            AlbedoColor = currentProfile.TrailTint,
            NormalEnabled = true,
            NormalTexture = texTrailNormal,
            NormalScale = 1.30f,
            Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
            Roughness = 0.92f,
            Uv1Scale = new Vector3(1, 2.2f, 1),
            TextureFilter = BaseMaterial3D.TextureFilterEnum.LinearWithMipmapsAnisotropic,
        };

        foreach (var room in snapshot.VisibleRooms)
        {
            // Render horizontal ground trails on the player's current elevation plane
            if (room.RelY != 0) continue;

            var p1 = RelativePos(room);
            var profile = BiomeVisualProfile.ForBiome(room.Biome);
            var tuftRng = new Random(StableHash(room.RoomId) ^ 777);

            foreach (var exit in room.Exits)
            {
                if (exit.Direction is "U" or "D") continue;

                Vector3 p2;
                if (roomLookup.TryGetValue(exit.TargetRoomId, out var targetRoom) && targetRoom.RelY == 0)
                {
                    string key = string.CompareOrdinal(room.RoomId, targetRoom.RoomId) < 0
                        ? $"{room.RoomId}|{targetRoom.RoomId}"
                        : $"{targetRoom.RoomId}|{room.RoomId}";
                    if (!drawnEdges.Add(key)) continue;
                    p2 = RelativePos(targetRoom);
                }
                else
                {
                    // Horizon stub extending out toward unstreamed neighbor beyond 4 hops
                    if (!DirVectors.TryGetValue(exit.Direction, out var dv)) continue;
                    p2 = p1 + new Vector3(dv.X * RoomSpacing * 0.72f, 0f, dv.Z * RoomSpacing * 0.72f);
                }

                segments.Add((p1, p2));

                var delta = p2 - p1;
                float len = delta.Length() + 3.4f;
                worldRoot.AddChild(new MeshInstance3D
                {
                    Mesh = new PlaneMesh { Size = new Vector2(8.0f, len) },
                    MaterialOverride = trailMat,
                    Position = (p1 + p2) * 0.5f + new Vector3(0, 0.03f, 0),
                    Rotation = new Vector3(0, Mathf.Atan2(delta.X, delta.Z), 0),
                });

                if (profile.HasGrassTufts)
                {
                    var dirNorm = delta.Normalized();
                    var perp = new Vector3(-dirNorm.Z, 0, dirNorm.X);
                    int tufts = 4;
                    for (int t = 1; t <= tufts; t++)
                    {
                        float frac = t / (float)(tufts + 1);
                        var along = p1.Lerp(p2, frac);
                        foreach (float side in new[] { -1f, 1f })
                        {
                            float lateral = 2.75f + (float)tuftRng.NextDouble() * 1.4f;
                            var tPos = along + perp * (side * lateral);
                            float h = 0.82f + (float)tuftRng.NextDouble() * 0.45f;
                            worldRoot.AddChild(CreateStaticCrossedCutout(
                                texGrassTuft, tPos, h,
                                rotY: (float)(tuftRng.NextDouble() * Mathf.Pi),
                                flipH: tuftRng.Next(2) == 0,
                                modulate: profile.BushTint));
                        }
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

        // 3. Populate each visible room on the current plane with 2.5D cutouts, landmarks, lights, and entities
        foreach (var room in snapshot.VisibleRooms)
        {
            if (room.RelY != 0) continue;

            var center = RelativePos(room);
            var profile = BiomeVisualProfile.ForBiome(room.Biome);
            int seed = StableHash(room.RoomId);
            var rng = new Random(seed);
            int manhattan = Math.Abs(room.RelX) + Math.Abs(room.RelZ);

            // Reduce density gently on distant ring (depth 3-4) for crisp 60fps performance
            float densityScale = manhattan <= 2 ? 1.0f : 0.55f;

            // Iconic Landmarks
            PlaceLandmarksForRoom(worldRoot, room, center, profile, texGate, texRuinArch, texBlueTower);

            // Vertical exit markers (Up / Down stairs or portals)
            bool hasUp = room.Exits.Any(e => e.Direction == "U");
            bool hasDown = room.Exits.Any(e => e.Direction == "D");
            if (hasUp || hasDown)
            {
                var markerPos = center + new Vector3(0, 0, -4.6f);
                worldRoot.AddChild(CreateCutoutSprite(
                    texRuinArch, markerPos, heightMeters: 7.4f, billboard: false, rotY: 0f,
                    modulate: hasUp ? new Color(0.85f, 0.94f, 1.0f) : new Color(1.0f, 0.80f, 0.58f)));
                worldRoot.AddChild(new OmniLight3D
                {
                    LightColor = hasUp ? new Color(0.55f, 0.86f, 1.0f) : new Color(1.0f, 0.64f, 0.28f),
                    LightEnergy = 3.2f,
                    OmniRange = 14f,
                    Position = markerPos + new Vector3(0, 2.8f, 0.6f),
                });
            }

            // Trees (crossed 2.5D cutouts)
            int oakCount = (int)MathF.Round(profile.OakCount * densityScale);
            for (int i = 0; i < oakCount; i++)
            {
                float ang = (i / (float)Math.Max(1, oakCount)) * Mathf.Tau + (float)rng.NextDouble() * 0.4f;
                float ring = (i % 3) switch { 0 => 5.8f, 1 => 9.8f, _ => 14.2f };
                float dist = ring + (float)rng.NextDouble() * 2.4f;
                float x = center.X + MathF.Cos(ang) * dist;
                float z = center.Z + MathF.Sin(ang) * dist;
                if (DistToRoad(x, z) > 4.3f)
                {
                    float h = 10.6f + (float)rng.NextDouble() * 4.0f;
                    float shade = (i % 3) == 2 ? 0.74f : (i % 3) == 1 ? 0.87f : 1.0f;
                    var tint = new Color(
                        profile.TreeTint.R * shade,
                        profile.TreeTint.G * shade,
                        profile.TreeTint.B * shade);
                    worldRoot.AddChild(CreateStaticCrossedCutout(
                        texOak, new Vector3(x, 0, z), h,
                        rotY: (float)(rng.NextDouble() * Mathf.Pi),
                        flipH: rng.Next(2) == 0,
                        modulate: tint));
                }
            }

            // Undergrowth / Bushes
            int bushCount = (int)MathF.Round(profile.BushCount * densityScale);
            for (int i = 0; i < bushCount; i++)
            {
                float ang = (i / (float)Math.Max(1, bushCount)) * Mathf.Tau + (float)rng.NextDouble() * 0.35f;
                float dist = 4.3f + (float)rng.NextDouble() * 5.6f;
                float x = center.X + MathF.Cos(ang) * dist;
                float z = center.Z + MathF.Sin(ang) * dist;
                if (DistToRoad(x, z) > 3.3f)
                {
                    worldRoot.AddChild(CreateStaticCrossedCutout(
                        texUndergrowth, new Vector3(x, 0, z),
                        2.4f + (float)rng.NextDouble() * 1.2f,
                        rotY: (float)(rng.NextDouble() * Mathf.Pi),
                        flipH: rng.Next(2) == 0,
                        modulate: profile.BushTint));
                }
            }

            // God rays on select rooms
            if (profile.HasGodRays && manhattan <= 2 && (seed & 1) == 0)
            {
                var rayMat = new StandardMaterial3D
                {
                    AlbedoTexture = texGodRay,
                    Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
                    BlendMode = BaseMaterial3D.BlendModeEnum.Add,
                    ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
                    DepthDrawMode = BaseMaterial3D.DepthDrawModeEnum.Disabled,
                    CullMode = BaseMaterial3D.CullModeEnum.Disabled,
                    AlbedoColor = new Color(profile.SunColor.R, profile.SunColor.G, profile.SunColor.B, 0.44f),
                };
                worldRoot.AddChild(new MeshInstance3D
                {
                    Mesh = new PlaneMesh { Size = new Vector2(5.0f, 16.0f) },
                    MaterialOverride = rayMat,
                    Position = center + new Vector3((float)(rng.NextDouble() - 0.5) * 3f, 7.2f, (float)(rng.NextDouble() - 0.5) * 3f),
                    RotationDegrees = new Vector3(70, (float)(rng.NextDouble() * 180), 22),
                });
            }

            // Ambient torch / arcane / cave accent light on nearby rooms
            if (profile.AccentLightColor.HasValue && manhattan <= 2 && (manhattan == 0 || (seed % 2 == 0)))
            {
                worldRoot.AddChild(new OmniLight3D
                {
                    LightColor = profile.AccentLightColor.Value,
                    LightEnergy = profile.AccentLightEnergy,
                    OmniRange = 16f,
                    Position = center + new Vector3(0, 4.0f, 0),
                });
            }

            // Drifting ground mist
            if (profile.MistCount > 0 && manhattan <= 2)
            {
                for (int m = 0; m < profile.MistCount; m++)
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
                        Modulate = profile.MistTint,
                        Position = new Vector3(mx, 1.15f, mz),
                    };
                    worldRoot.AddChild(mist);
                    MistPuffs.Add((mist, mx, (float)(rng.NextDouble() * Mathf.Tau)));
                }
            }

            // Monsters & NPCs along room-edge arc (only needed for current + adjacent rooms!)
            if (room.Entities.Count > 0 && manhattan <= 2)
            {
                PlaceRoomEntities(worldRoot, room, center, roomLookup, fallbackMobTex);
            }
        }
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

        // Silvermere East Gate & Town Gates
        if (room.RoomId is "1/1382" or "1/1" or "5/1" or "5/2" || lowerName.Contains("gate"))
        {
            var gatePos = center + new Vector3(-7.8f, 0, 0);
            var tint = room.Biome == "shadowmere" ? new Color(0.62f, 0.58f, 0.78f) : Colors.White;
            worldRoot.AddChild(CreateCutoutSprite(texGate, gatePos, heightMeters: 15.0f, billboard: false, rotY: Mathf.Pi * 0.5f, modulate: tint));
            worldRoot.AddChild(new OmniLight3D { LightColor = new Color(1.0f, 0.68f, 0.30f), LightEnergy = 3.8f, OmniRange = 20f, Position = gatePos + new Vector3(2.4f, 5.0f, -3.0f) });
            worldRoot.AddChild(new OmniLight3D { LightColor = new Color(1.0f, 0.68f, 0.30f), LightEnergy = 3.8f, OmniRange = 20f, Position = gatePos + new Vector3(2.4f, 5.0f, 3.0f) });
            return;
        }

        // Blue Tower spire
        if (room.Biome == "blue_tower" || lowerName.Contains("blue tower"))
        {
            var towerPos = center + new Vector3(-5.5f, 0, 0);
            worldRoot.AddChild(CreateCutoutSprite(texBlueTower, towerPos, heightMeters: 25.0f, billboard: false, rotY: Mathf.Pi * 0.5f));
            worldRoot.AddChild(new OmniLight3D { LightColor = new Color(0.38f, 0.74f, 1.0f), LightEnergy = 6.0f, OmniRange = 34f, Position = towerPos + new Vector3(4.5f, 8.5f, 0) });
            return;
        }

        // Forest Entry / Ruined Stone Archways (also used on dungeons, caves, temples, crypts, ruins)
        bool isEntryArch = room.RoomId == "1/1396"
            || lowerName.Contains("entry")
            || lowerName.Contains("entrance")
            || lowerName.Contains("arch")
            || lowerName.Contains("ruin")
            || (profile.PlaceRuinArches && (StableHash(room.RoomId) % 3 == 0));

        if (isEntryArch)
        {
            var archOffset = room.RoomId == "1/1396" ? new Vector3(2.2f, 0, 2.2f) : new Vector3(0, 0, -5.8f);
            float archRot = room.RoomId == "1/1396" ? -Mathf.Pi * 0.25f : 0f;
            worldRoot.AddChild(CreateCutoutSprite(texRuinArch, center + archOffset, heightMeters: 9.4f, billboard: false, rotY: archRot, modulate: profile.GroundTint));
            worldRoot.AddChild(new OmniLight3D { LightColor = new Color(1.0f, 0.66f, 0.28f), LightEnergy = 3.6f, OmniRange = 17f, Position = center + archOffset + new Vector3(0.8f, 2.5f, 0.8f) });
        }
    }

    private void PlaceRoomEntities(
        Node3D worldRoot,
        RoomNodeProto room,
        Vector3 center,
        Dictionary<string, RoomNodeProto> roomLookup,
        Texture2D fallbackMobTex)
    {
        // Aim entity arc toward primary exit
        var forwardDir = new Vector3(1, 0, 0);
        foreach (var ex in room.Exits)
        {
            if (DirVectors.TryGetValue(ex.Direction, out var dv) && (dv.X != 0 || dv.Z != 0))
            {
                forwardDir = new Vector3(dv.X, 0, dv.Z).Normalized();
                break;
            }
        }

        float baseAngle = Mathf.Atan2(forwardDir.Z, forwardDir.X);
        int count = room.Entities.Count;
        int roomSeed = StableHash(room.RoomId);

        for (int i = 0; i < count; i++)
        {
            var ent = room.Entities[i];
            float spreadRad = count == 1 ? 0.14f : Mathf.DegToRad(Mathf.Min(68f, 26f * (count - 1)));
            float t = count == 1 ? 0.5f : i / (float)(count - 1);
            float angle = baseAngle + Mathf.Lerp(-spreadRad * 0.5f, spreadRad * 0.5f, t);
            float radius = 4.95f + (i % 2) * 0.65f;

            var pos = center + new Vector3(MathF.Cos(angle) * radius, 0f, MathF.Sin(angle) * radius);
            var tex = _art.TryGet(ArtCategory.Monsters, ent.ArtKey) ?? fallbackMobTex;
            float height = ent.ArtKey == "orc_rogue" ? 2.30f : 2.05f;

            var cutout = new AnimatedEntityCutout
            {
                RoomId = room.RoomId,
                EntityName = ent.Name,
                Hostile = ent.Hostile,
                Position = pos,
            };
            cutout.Setup(tex, height, flipH: i % 2 == 1, seed: roomSeed + i * 37);
            worldRoot.AddChild(cutout);
            Entities.Add(cutout);
        }
    }

    private static Node3D CreateStaticCrossedCutout(Texture2D tex, Vector3 groundPos, float heightMeters, float rotY = 0f, bool flipH = false, Color? modulate = null)
    {
        var holder = new Node3D { Position = groundPos, Rotation = new Vector3(0, rotY, 0) };
        var cardA = CreateCutoutSprite(tex, Vector3.Zero, heightMeters, billboard: false, rotY: 0f, flipH: flipH, modulate: modulate);
        var cardB = CreateCutoutSprite(tex, Vector3.Zero, heightMeters, billboard: false, rotY: Mathf.Pi * 0.5f, flipH: !flipH, modulate: modulate);
        holder.AddChild(cardA);
        holder.AddChild(cardB);
        return holder;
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
