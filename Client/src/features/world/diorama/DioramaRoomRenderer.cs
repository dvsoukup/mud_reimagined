using Godot;
using MudReimagined.Features.UI;
using MudReimagined.Protocol;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Minimalist Void & Ley-Line World Renderer:
/// Renders a clean, uncluttered faint-grey void with very faint luminous ley lines
/// extending in each available exit direction — starting away from the character and
/// gradually fading into a delicate line, then dissolving back into the void.
/// Uses zero terrain/environment art assets.
/// </summary>
public sealed class DioramaRoomRenderer
{
    public const float RoomSpacing = 16.0f;
    public const float VerticalSpacing = 9.0f;

    private static readonly Dictionary<string, Vector3> FlatDirVectors = new(StringComparer.OrdinalIgnoreCase)
    {
        ["N"]  = new(0f, 0f, -1f),
        ["NE"] = new(0.70710678f, 0f, -0.70710678f),
        ["E"]  = new(1f, 0f, 0f),
        ["SE"] = new(0.70710678f, 0f, 0.70710678f),
        ["S"]  = new(0f, 0f, 1f),
        ["SW"] = new(-0.70710678f, 0f, 0.70710678f),
        ["W"]  = new(-1f, 0f, 0f),
        ["NW"] = new(-0.70710678f, 0f, -0.70710678f),
    };

    private static readonly Dictionary<string, Vector3> AllDirVectors = new(StringComparer.OrdinalIgnoreCase)
    {
        ["N"]  = new(0f, 0f, -1f),
        ["NE"] = new(1f, 0f, -1f),
        ["E"]  = new(1f, 0f, 0f),
        ["SE"] = new(1f, 0f, 1f),
        ["S"]  = new(0f, 0f, 1f),
        ["SW"] = new(-1f, 0f, 1f),
        ["W"]  = new(-1f, 0f, 0f),
        ["NW"] = new(-1f, 0f, -1f),
        ["U"]  = new(0f, 1f, 0f),
        ["D"]  = new(0f, -1f, 0f),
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
        if (!AllDirVectors.TryGetValue(dir, out var v)) return Vector3.Zero;
        return new Vector3(v.X * RoomSpacing, v.Y * VerticalSpacing, v.Z * RoomSpacing);
    }

    public void RenderSnapshot(
        Node3D worldRoot,
        WorldSnapshotPayload snapshot,
        RoomNodeProto currentRoom,
        string localPlayerName = "",
        IReadOnlyList<PartySlotPosition>? partySlots = null)
    {
        foreach (Node child in worldRoot.GetChildren())
        {
            child.QueueFree();
        }
        Entities.Clear();
        MistPuffs.Clear();

        var center = RelativePos(currentRoom);

        // 1. Faint ley lines radiating in each visible horizontal exit direction from the current room:
        //    starts away from the character (alpha 0), gradually fades into a thin delicate line,
        //    then gently dissolves into the faint-grey void.
        var leyMat = new StandardMaterial3D
        {
            VertexColorUseAsAlbedo = true,
            Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
            BlendMode = BaseMaterial3D.BlendModeEnum.Add,
            ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
            CullMode = BaseMaterial3D.CullModeEnum.Disabled,
            DepthDrawMode = BaseMaterial3D.DepthDrawModeEnum.Disabled,
            RenderPriority = 2,
        };

        foreach (var ex in currentRoom.Exits)
        {
            if (ex.IsHidden && !ex.IsRevealed) continue;

            if (FlatDirVectors.TryGetValue(ex.Direction, out var dirVec))
            {
                bool isSecret = ex.IsHidden && ex.IsRevealed;
                var coreColor = isSecret
                    ? new Color(0.45f, 0.90f, 0.85f)
                    : new Color(0.76f, 0.82f, 0.90f);

                // Soft wide outer glow (very faint)
                var glowMesh = BuildFadingLeyLineMesh(
                    center, dirVec,
                    startDist: 3.4f, fadeInEnd: 8.2f, fadeOutStart: 15.0f, endDist: 26.0f,
                    halfWidth: 0.24f,
                    color: coreColor,
                    peakAlpha: isSecret ? 0.14f : 0.08f,
                    yHeight: 0.02f);
                worldRoot.AddChild(new MeshInstance3D
                {
                    Mesh = glowMesh,
                    MaterialOverride = leyMat,
                });

                // Crisp delicate inner ley thread
                var coreMesh = BuildFadingLeyLineMesh(
                    center, dirVec,
                    startDist: 3.6f, fadeInEnd: 8.0f, fadeOutStart: 16.5f, endDist: 27.5f,
                    halfWidth: 0.045f,
                    color: coreColor,
                    peakAlpha: isSecret ? 0.38f : 0.24f,
                    yHeight: 0.025f);
                worldRoot.AddChild(new MeshInstance3D
                {
                    Mesh = coreMesh,
                    MaterialOverride = leyMat,
                });
            }
        }

        // 2. Room entities & other players (current room + adjacent shadow presence)
        var fallbackMobTex = _art.TryGet(ArtCategory.Monsters, "shadow_wolf");
        var playerTex = _art.TryGet(ArtCategory.Npcs, "player_hero")
                        ?? _art.TryGet(ArtCategory.Monsters, "orc_rogue")
                        ?? fallbackMobTex;
        if (fallbackMobTex is not null || playerTex is not null)
        {
            var adjacentIds = new HashSet<string>(
                currentRoom.Exits
                    .Where(e => !e.IsHidden || e.IsRevealed)
                    .Select(e => e.TargetRoomId),
                StringComparer.OrdinalIgnoreCase);

            foreach (var room in snapshot.VisibleRooms)
            {
                bool isCurrent = room.RoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase);
                if (!isCurrent && !adjacentIds.Contains(room.RoomId)) continue;

                var otherPlayers = room.PlayerNames
                    .Where(name => !string.IsNullOrWhiteSpace(name) &&
                                   (string.IsNullOrWhiteSpace(localPlayerName) ||
                                    !name.Equals(localPlayerName, StringComparison.OrdinalIgnoreCase)))
                    .Distinct(StringComparer.OrdinalIgnoreCase)
                    .ToList();

                if (room.Entities.Count == 0 && otherPlayers.Count == 0) continue;
                PlaceRoomEntities(
                    worldRoot,
                    room,
                    RelativePos(room),
                    fallbackMobTex,
                    playerTex,
                    otherPlayers,
                    isCurrent ? partySlots : null);
            }
        }
    }

    /// <summary>
    /// Builds a flat procedural ribbon along <paramref name="dir"/> on the XZ plane with smooth
    /// per-vertex alpha fade-in (starting away from the character) and fade-out into the void.
    /// </summary>
    private static ArrayMesh BuildFadingLeyLineMesh(
        Vector3 origin,
        Vector3 dir,
        float startDist,
        float fadeInEnd,
        float fadeOutStart,
        float endDist,
        float halfWidth,
        Color color,
        float peakAlpha,
        float yHeight)
    {
        var st = new SurfaceTool();
        st.Begin(Mesh.PrimitiveType.Triangles);

        var perp = new Vector3(-dir.Z, 0f, dir.X);
        const int steps = 20;

        var leftPts = new Vector3[steps + 1];
        var rightPts = new Vector3[steps + 1];
        var colors = new Color[steps + 1];

        for (int i = 0; i <= steps; i++)
        {
            float t = i / (float)steps;
            float d = Mathf.Lerp(startDist, endDist, t);

            float alpha;
            if (d <= fadeInEnd)
            {
                float u = Mathf.Clamp((d - startDist) / MathF.Max(0.001f, fadeInEnd - startDist), 0f, 1f);
                // Smoothstep ease-in from 0 so the line emerges gently out of the void
                alpha = peakAlpha * (u * u * (3f - 2f * u));
            }
            else if (d >= fadeOutStart)
            {
                float u = Mathf.Clamp((d - fadeOutStart) / MathF.Max(0.001f, endDist - fadeOutStart), 0f, 1f);
                alpha = peakAlpha * (1f - (u * u * (3f - 2f * u)));
            }
            else
            {
                alpha = peakAlpha;
            }

            var p = origin + dir * d + new Vector3(0f, yHeight, 0f);
            leftPts[i] = p - perp * halfWidth;
            rightPts[i] = p + perp * halfWidth;
            colors[i] = new Color(color.R, color.G, color.B, alpha);
        }

        for (int i = 0; i < steps; i++)
        {
            st.SetNormal(Vector3.Up);
            st.SetColor(colors[i]);     st.AddVertex(leftPts[i]);
            st.SetColor(colors[i + 1]); st.AddVertex(rightPts[i + 1]);
            st.SetColor(colors[i]);     st.AddVertex(rightPts[i]);

            st.SetNormal(Vector3.Up);
            st.SetColor(colors[i]);     st.AddVertex(leftPts[i]);
            st.SetColor(colors[i + 1]); st.AddVertex(leftPts[i + 1]);
            st.SetColor(colors[i + 1]); st.AddVertex(rightPts[i + 1]);
        }

        return st.Commit();
    }

    public void UpdateCameraOcclusion(Vector3 cameraWorldPos)
    {
        // Void world has no occluding walls or environment props.
    }

    private void PlaceRoomEntities(
        Node3D worldRoot,
        RoomNodeProto room,
        Vector3 center,
        Texture2D? fallbackMobTex,
        Texture2D? playerTex,
        IReadOnlyList<string> otherPlayers,
        IReadOnlyList<PartySlotPosition>? partySlots = null)
    {
        var partySlotMap = partySlots is { Count: > 0 }
            ? partySlots.GroupBy(s => s.Name, StringComparer.OrdinalIgnoreCase)
                .ToDictionary(g => g.Key, g => g.First(), StringComparer.OrdinalIgnoreCase)
            : null;

        var partyTeammates = new List<(string Name, PartySlotPosition Slot)>();
        var nonPartyPlayers = new List<string>();
        foreach (string pName in otherPlayers)
        {
            if (partySlotMap is not null && partySlotMap.TryGetValue(pName, out var slotPos))
                partyTeammates.Add((pName, slotPos));
            else
                nonPartyPlayers.Add(pName);
        }

        int mobCount = fallbackMobTex is not null ? room.Entities.Count : 0;
        int nonPartyPlayerCount = playerTex is not null ? nonPartyPlayers.Count : 0;
        int arcCount = mobCount + nonPartyPlayerCount;
        if (arcCount == 0 && (playerTex is null || partyTeammates.Count == 0)) return;

        int roomSeed = StableHash(room.RoomId);
        int slot = 0;

        if (fallbackMobTex is not null)
        {
            for (int i = 0; i < room.Entities.Count; i++, slot++)
            {
                var ent = room.Entities[i];
                var pos = ComputeRoomSlotPosition(center, slot, arcCount);
                string? resolvedKey = MonsterArtResolver.ResolveAssetKey(ent);
                var tex = (resolvedKey is not null ? _art.TryGet(ArtCategory.Monsters, resolvedKey) : null)
                          ?? _art.TryGet(ArtCategory.Monsters, ent.ArtKey)
                          ?? fallbackMobTex;
                float height = MonsterArtResolver.ResolveWorldHeightMeters(ent.MobType, ent.Name, resolvedKey ?? ent.ArtKey);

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
                cutout.Setup(tex, height, flipH: slot % 2 == 1, seed: roomSeed + slot * 37, currentHp: curHp, maxHp: maxHp);
                worldRoot.AddChild(cutout);
                Entities.Add(cutout);
            }
        }

        if (playerTex is not null)
        {
            for (int i = 0; i < nonPartyPlayers.Count; i++, slot++)
            {
                string playerName = nonPartyPlayers[i];
                var pos = ComputeRoomSlotPosition(center, slot, arcCount);

                var cutout = new AnimatedEntityCutout
                {
                    RoomId = room.RoomId,
                    InstanceId = "",
                    EntityName = playerName,
                    Hostile = false,
                    IsPlayer = true,
                    Alignment = 4,
                    Level = 0,
                    MobType = "humanoid",
                    Position = pos,
                };
                cutout.Setup(playerTex, heightMeters: 2.65f, flipH: slot % 2 == 1, seed: StableHash(room.RoomId + ":" + playerName), currentHp: 0, maxHp: 0);
                worldRoot.AddChild(cutout);
                Entities.Add(cutout);
            }

            foreach (var (playerName, slotPos) in partyTeammates)
            {
                var pos = center + new Vector3(slotPos.X, 0.04f, slotPos.Z);
                var cutout = new AnimatedEntityCutout
                {
                    RoomId = room.RoomId,
                    InstanceId = slotPos.SessionId,
                    EntityName = playerName,
                    Hostile = false,
                    IsPlayer = true,
                    Alignment = 4,
                    Level = 0,
                    MobType = "humanoid",
                    Position = pos,
                };
                cutout.Setup(playerTex, heightMeters: 2.65f, flipH: false, seed: StableHash(room.RoomId + ":" + playerName), currentHp: 0, maxHp: 0);
                worldRoot.AddChild(cutout);
                Entities.Add(cutout);
            }
        }
    }

    public void ApplyPartyFormationPositions(
        string currentRoomId,
        Vector3 roomCenter,
        IReadOnlyList<PartySlotPosition> partySlots)
    {
        if (string.IsNullOrEmpty(currentRoomId) || partySlots.Count == 0) return;

        var slotByName = partySlots
            .GroupBy(s => s.Name, StringComparer.OrdinalIgnoreCase)
            .ToDictionary(g => g.Key, g => g.First(), StringComparer.OrdinalIgnoreCase);

        foreach (var cutout in Entities)
        {
            if (!GodotObject.IsInstanceValid(cutout) || cutout.IsDying || cutout.IsDeadRemoved) continue;
            if (!cutout.IsPlayer || !cutout.RoomId.Equals(currentRoomId, StringComparison.OrdinalIgnoreCase)) continue;
            if (!slotByName.TryGetValue(cutout.EntityName, out var slot)) continue;

            var targetPos = roomCenter + new Vector3(slot.X, 0.04f, slot.Z);
            if (cutout.Position.DistanceTo(targetPos) > 0.05f)
            {
                cutout.StartWalkIn(cutout.Position, targetPos, durationSec: 0.25f);
            }
        }
    }

    private static Vector3 ComputeRoomSlotPosition(Vector3 center, int slotIndex, int totalCount)
    {
        float spreadRad = totalCount == 1 ? 0f : Mathf.DegToRad(Mathf.Min(85f, 34f * (totalCount - 1)));
        float t = totalCount == 1 ? 0.5f : slotIndex / (float)(totalCount - 1);
        float angle = -Mathf.Pi * 0.28f + Mathf.Lerp(-spreadRad * 0.5f, spreadRad * 0.5f, t);
        float radius = 3.1f + (slotIndex % 2) * 0.85f;
        return center + new Vector3(MathF.Cos(angle) * radius, 0.04f, MathF.Sin(angle) * radius);
    }

    public AnimatedEntityCutout? SpawnLiveActor(
        Node3D worldRoot,
        RoomNodeProto currentRoom,
        RoomActorEvent actor,
        Vector3? explicitTargetPos = null)
    {
        Entities.RemoveAll(e => !GodotObject.IsInstanceValid(e) || e.IsDeadRemoved);

        int existingInRoom = Entities.Count(e => !e.IsDying && e.RoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase));
        int slotIndex = existingInRoom;
        float spreadRad = Mathf.DegToRad(Mathf.Min(110f, 36f * Math.Max(1, slotIndex)));
        float angle = -Mathf.Pi * 0.28f + ((slotIndex % 2 == 0 ? 1f : -1f) * (slotIndex == 0 ? 0f : spreadRad * 0.45f));
        float radius = 3.1f + (slotIndex % 2) * 0.85f;

        var center = RelativePos(currentRoom);
        var targetPos = explicitTargetPos ?? (center + new Vector3(MathF.Cos(angle) * radius, 0.04f, MathF.Sin(angle) * radius));

        bool isPlayer = actor.ActorType.Equals("player", StringComparison.OrdinalIgnoreCase);

        AnimatedEntityCutout? existing = null;
        if (!string.IsNullOrEmpty(actor.InstanceId))
        {
            existing = Entities.FirstOrDefault(e =>
                !e.IsDying && !string.IsNullOrEmpty(e.InstanceId) &&
                e.InstanceId.Equals(actor.InstanceId, StringComparison.OrdinalIgnoreCase));
        }
        if (existing is null && isPlayer && !string.IsNullOrEmpty(actor.Name))
        {
            existing = Entities.FirstOrDefault(e =>
                !e.IsDying && e.IsPlayer &&
                e.EntityName.Equals(actor.Name, StringComparison.OrdinalIgnoreCase));
        }

        if (existing is not null)
        {
            bool alreadyInCurrentRoom = existing.RoomId.Equals(currentRoom.RoomId, StringComparison.OrdinalIgnoreCase);
            existing.RoomId = currentRoom.RoomId;
            if (string.IsNullOrEmpty(existing.InstanceId) && !string.IsNullOrEmpty(actor.InstanceId))
            {
                existing.InstanceId = actor.InstanceId;
            }
            if (actor.Level > 0)
            {
                existing.UpdateIdentity(actor.Name, actor.Level);
            }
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
        Texture2D tex;
        float height;
        if (isPlayer)
        {
            tex = _art.TryGet(ArtCategory.Npcs, "player_hero") ?? _art.Get(ArtCategory.Monsters, "orc_rogue");
            height = 2.65f;
        }
        else
        {
            string? resolvedKey = MonsterArtResolver.ResolveAssetKey(actor);
            tex = (resolvedKey is not null ? _art.TryGet(ArtCategory.Monsters, resolvedKey) : null)
                  ?? _art.TryGet(ArtCategory.Monsters, actor.ArtKey)
                  ?? _art.Get(ArtCategory.Monsters, "shadow_wolf");
            height = MonsterArtResolver.ResolveWorldHeightMeters(actor.MobType, actor.Name, resolvedKey ?? actor.ArtKey);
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
            bool match = (!string.IsNullOrEmpty(instanceId) && !string.IsNullOrEmpty(e.InstanceId) && e.InstanceId.Equals(instanceId, StringComparison.OrdinalIgnoreCase))
                         || ((string.IsNullOrEmpty(instanceId) || string.IsNullOrEmpty(e.InstanceId)) && !string.IsNullOrEmpty(name) && e.EntityName.Equals(name, StringComparison.OrdinalIgnoreCase));
            if (match)
            {
                e.QueueFree();
                Entities.RemoveAt(i);
            }
        }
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
