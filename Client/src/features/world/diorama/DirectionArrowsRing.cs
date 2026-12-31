using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Bold, solid-yellow clickable 3D directional arrows arranged around the player character.
/// Only displays arrows for obvious exits (!IsHidden) or exits that have been unlocked/revealed
/// (IsRevealed == true, e.g. via searching or pushing a hidden button).
/// </summary>
public partial class DirectionArrowsRing : Node3D
{
    private sealed class ArrowVisual
    {
        public string Direction { get; init; } = "";
        public bool IsVertical { get; init; }
        public bool IsSecretUnlocked { get; init; }
        public Node3D Root { get; init; } = null!;
        public Node3D? FacingHolder { get; init; }
        public Vector3 BaseLocalPos { get; init; }
        public StandardMaterial3D Material { get; init; } = null!;
        public Label3D Label { get; init; } = null!;
        public Color BaseColor { get; init; }
        public float PopInProgress { get; set; } = 1f;
    }

    private static readonly Dictionary<string, Vector3> FlatDirs = new(StringComparer.OrdinalIgnoreCase)
    {
        ["N"]  = new(0f, 0f, -1f),
        ["NE"] = new(0.7071f, 0f, -0.7071f),
        ["E"]  = new(1f, 0f, 0f),
        ["SE"] = new(0.7071f, 0f, 0.7071f),
        ["S"]  = new(0f, 0f, 1f),
        ["SW"] = new(-0.7071f, 0f, 0.7071f),
        ["W"]  = new(-1f, 0f, 0f),
        ["NW"] = new(-0.7071f, 0f, -0.7071f),
    };

    private const float RingRadius = 2.65f;
    private const float ArrowHitRadius = 1.05f;

    private static ArrayMesh? _sharedFlatArrowMesh;
    private readonly List<ArrowVisual> _arrows = new();
    private string? _hoveredDirection;

    public string? HoveredDirection => _hoveredDirection;

    public void SetRoomExits(IEnumerable<RoomExitProto> exits)
    {
        foreach (Node child in GetChildren()) child.QueueFree();
        _arrows.Clear();
        _hoveredDirection = null;

        foreach (var ex in exits)
        {
            if (ex.IsHidden && !ex.IsRevealed) continue;
            AddArrowInternal(ex, animatePopIn: false);
        }
    }

    public void RevealNewExit(RoomExitProto ex)
    {
        if (_arrows.Any(a => a.Direction.Equals(ex.Direction, StringComparison.OrdinalIgnoreCase)))
            return;
        AddArrowInternal(ex, animatePopIn: true);
    }

    private void AddArrowInternal(RoomExitProto ex, bool animatePopIn)
    {
        string dir = ex.Direction.ToUpperInvariant();
        bool isSecret = ex.IsHidden && ex.IsRevealed;
        bool isVertical = dir is "U" or "D";

        Vector3 localPos;
        float yawRad = 0f;
        if (FlatDirs.TryGetValue(dir, out var flat))
        {
            localPos = new Vector3(flat.X * RingRadius, 0.34f, flat.Z * RingRadius);
            yawRad = MathF.Atan2(flat.X, flat.Z);
        }
        else if (dir == "U")
        {
            // Directly above the character, clear of head/HP bar and all horizontal/diagonal exits (N/NW/NE)
            localPos = new Vector3(0f, 4.25f, 0f);
        }
        else if (dir == "D")
        {
            // Directly beneath the character, clear of feet and all horizontal/diagonal exits (S/SE/SW)
            localPos = new Vector3(0f, -2.55f, 0f);
        }
        else
        {
            return;
        }

        // Solid, high-visibility golden yellow for obvious exits; vivid cyan-emerald for unlocked secrets
        var baseColor = isSecret
            ? new Color(0.14f, 0.96f, 0.84f, 1.0f)
            : new Color(1.0f, 0.88f, 0.12f, 1.0f);

        var mat = new StandardMaterial3D
        {
            AlbedoColor = baseColor,
            EmissionEnabled = true,
            Emission = baseColor,
            EmissionEnergyMultiplier = 0.85f,
            ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
            CullMode = BaseMaterial3D.CullModeEnum.Disabled,
            RenderPriority = 6,
        };

        var outlineMat = new StandardMaterial3D
        {
            AlbedoColor = new Color(0.06f, 0.05f, 0.04f, 0.92f),
            Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
            ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
            CullMode = BaseMaterial3D.CullModeEnum.Disabled,
            RenderPriority = 5,
        };

        var root = new Node3D { Position = localPos };
        Node3D? facingHolder = null;
        _sharedFlatArrowMesh ??= BuildSolid3DArrowMesh();

        if (isVertical)
        {
            // Crisp extruded 3D arrow matching horizontal arrows, standing vertically and facing camera around Y
            facingHolder = new Node3D();
            root.AddChild(facingHolder);

            // Pitch the +Z arrow mesh to point straight UP (+Y) or straight DOWN (-Y)
            float pitchX = dir == "U" ? -Mathf.Pi * 0.5f : Mathf.Pi * 0.5f;
            var pitchHolder = new Node3D { Rotation = new Vector3(pitchX, 0f, 0f) };
            facingHolder.AddChild(pitchHolder);

            var outlineMesh = new MeshInstance3D
            {
                Mesh = _sharedFlatArrowMesh,
                MaterialOverride = outlineMat,
                Position = new Vector3(0f, -0.04f, 0f),
                Scale = new Vector3(1.16f, 0.85f, 1.16f),
            };
            pitchHolder.AddChild(outlineMesh);

            var arrowMesh = new MeshInstance3D
            {
                Mesh = _sharedFlatArrowMesh,
                MaterialOverride = mat,
            };
            pitchHolder.AddChild(arrowMesh);
        }
        else
        {
            var holder = new Node3D { Rotation = new Vector3(0f, yawRad, 0f) };
            root.AddChild(holder);

            // Dark contrasting base silhouette slightly larger underneath so the solid yellow arrow pops
            var outlineMesh = new MeshInstance3D
            {
                Mesh = _sharedFlatArrowMesh,
                MaterialOverride = outlineMat,
                Position = new Vector3(0f, -0.04f, 0f),
                Scale = new Vector3(1.14f, 0.85f, 1.14f),
            };
            holder.AddChild(outlineMesh);

            // Bold solid yellow arrow pointing outward in +Z (rotated by yawRad toward the exit!)
            var arrowMesh = new MeshInstance3D
            {
                Mesh = _sharedFlatArrowMesh,
                MaterialOverride = mat,
            };
            holder.AddChild(arrowMesh);
        }

        string labelText = dir switch
        {
            "U" => "UP",
            "D" => isSecret ? "SECRET ▼" : "DOWN",
            _ => isSecret ? $"★ {dir}" : dir,
        };
        float labelY = dir switch
        {
            "U" => 0.82f,
            "D" => -0.82f,
            _ => 0.42f,
        };
        var label = new Label3D
        {
            Text = labelText,
            FontSize = 30,
            PixelSize = 0.009f,
            Position = new Vector3(0f, labelY, 0f),
            Modulate = new Color(1.0f, 0.98f, 0.82f, 1.0f),
            OutlineModulate = new Color(0.05f, 0.04f, 0.02f, 1.0f),
            OutlineSize = 9,
            Billboard = BaseMaterial3D.BillboardModeEnum.Enabled,
            NoDepthTest = true,
            RenderPriority = 16,
        };
        root.AddChild(label);

        AddChild(root);
        _arrows.Add(new ArrowVisual
        {
            Direction = dir,
            IsVertical = isVertical,
            IsSecretUnlocked = isSecret,
            Root = root,
            FacingHolder = facingHolder,
            BaseLocalPos = localPos,
            Material = mat,
            Label = label,
            BaseColor = baseColor,
            PopInProgress = animatePopIn ? 0f : 1f,
        });
    }

    /// <summary>
    /// Builds a clean extruded 3D solid arrow pointing along +Z:
    /// wide pointed triangular head + solid rectangular tail shaft.
    /// </summary>
    private static ArrayMesh BuildSolid3DArrowMesh()
    {
        // 7-vertex arrow polygon in XZ plane pointing toward +Z
        Vector2[] poly =
        {
            new(0.00f,  0.64f), // 0: sharp tip
            new(0.46f,  0.04f), // 1: right wing tip
            new(0.18f,  0.04f), // 2: right inner notch
            new(0.18f, -0.52f), // 3: right shaft tail
            new(-0.18f, -0.52f), // 4: left shaft tail
            new(-0.18f,  0.04f), // 5: left inner notch
            new(-0.46f,  0.04f), // 6: left wing tip
        };

        // Triangulation of arrow polygon (3 triangles: head + 2 shaft tris)
        int[] tris =
        {
            0, 1, 6,
            2, 3, 4,
            2, 4, 5,
        };

        float halfH = 0.065f;
        var st = new SurfaceTool();
        st.Begin(Mesh.PrimitiveType.Triangles);

        // Top face (y = +halfH)
        for (int i = 0; i < tris.Length; i += 3)
        {
            var a = poly[tris[i]];
            var b = poly[tris[i + 1]];
            var c = poly[tris[i + 2]];
            st.SetNormal(Vector3.Up);
            st.AddVertex(new Vector3(a.X, halfH, a.Y));
            st.AddVertex(new Vector3(b.X, halfH, b.Y));
            st.AddVertex(new Vector3(c.X, halfH, c.Y));
        }

        // Bottom face (y = -halfH)
        for (int i = 0; i < tris.Length; i += 3)
        {
            var a = poly[tris[i]];
            var b = poly[tris[i + 1]];
            var c = poly[tris[i + 2]];
            st.SetNormal(Vector3.Down);
            st.AddVertex(new Vector3(a.X, -halfH, a.Y));
            st.AddVertex(new Vector3(c.X, -halfH, c.Y));
            st.AddVertex(new Vector3(b.X, -halfH, b.Y));
        }

        // Extruded side walls around perimeter
        for (int i = 0; i < poly.Length; i++)
        {
            var p0 = poly[i];
            var p1 = poly[(i + 1) % poly.Length];
            var v0Top = new Vector3(p0.X, halfH, p0.Y);
            var v1Top = new Vector3(p1.X, halfH, p1.Y);
            var v0Bot = new Vector3(p0.X, -halfH, p0.Y);
            var v1Bot = new Vector3(p1.X, -halfH, p1.Y);

            var edge = v1Top - v0Top;
            var normal = new Vector3(edge.Z, 0f, -edge.X).Normalized();
            st.SetNormal(normal);
            st.AddVertex(v0Top);
            st.AddVertex(v0Bot);
            st.AddVertex(v1Top);

            st.AddVertex(v1Top);
            st.AddVertex(v0Bot);
            st.AddVertex(v1Bot);
        }

        return st.Commit();
    }

    public string? UpdateHover(Camera3D camera, Vector2 viewportMousePos)
    {
        _hoveredDirection = TryPickDirection(camera, viewportMousePos);
        return _hoveredDirection;
    }

    public string? TryPickDirection(Camera3D camera, Vector2 viewportMousePos)
    {
        if (!Visible || _arrows.Count == 0) return null;

        var rayOrigin = camera.ProjectRayOrigin(viewportMousePos);
        var rayDir = camera.ProjectRayNormal(viewportMousePos);

        string? bestDir = null;
        float bestDist = ArrowHitRadius;

        foreach (var arrow in _arrows)
        {
            if (!IsInstanceValid(arrow.Root)) continue;
            var center = arrow.Root.GlobalPosition + new Vector3(0f, arrow.IsVertical ? 0f : 0.12f, 0f);
            var toPoint = center - rayOrigin;
            float along = toPoint.Dot(rayDir);
            if (along < 0f) continue;

            var closest = rayOrigin + rayDir * along;
            float dist = closest.DistanceTo(center);
            if (dist < bestDist)
            {
                bestDist = dist;
                bestDir = arrow.Direction;
            }
        }
        return bestDir;
    }

    public void UpdateAnimation(float time, float dt, float cameraOrbitYawRad = 0f)
    {
        if (!Visible) return;

        foreach (var a in _arrows)
        {
            if (!IsInstanceValid(a.Root)) continue;

            if (a.FacingHolder is not null && IsInstanceValid(a.FacingHolder))
            {
                a.FacingHolder.Rotation = new Vector3(0f, cameraOrbitYawRad, 0f);
            }

            if (a.PopInProgress < 1f)
            {
                a.PopInProgress = MathF.Min(1f, a.PopInProgress + dt * 2.4f);
            }

            bool hovered = _hoveredDirection is not null &&
                           a.Direction.Equals(_hoveredDirection, StringComparison.OrdinalIgnoreCase);

            float popScale = a.PopInProgress < 1f
                ? (a.PopInProgress < 0.65f
                    ? Mathf.Lerp(0.1f, 1.38f, a.PopInProgress / 0.65f)
                    : Mathf.Lerp(1.38f, 1.0f, (a.PopInProgress - 0.65f) / 0.35f))
                : 1f;

            float pulse = 0.5f + 0.5f * MathF.Sin(time * (a.IsSecretUnlocked ? 4.8f : 2.8f));
            float targetScale = (hovered ? 1.28f : (a.IsSecretUnlocked ? 1.04f + pulse * 0.10f : 1.0f)) * popScale;
            a.Root.Scale = a.Root.Scale.Lerp(new Vector3(targetScale, targetScale, targetScale), MathF.Min(1f, dt * 14f));

            float bobY = MathF.Sin(time * 2.6f) * 0.05f + (hovered ? 0.16f : 0f);
            a.Root.Position = a.BaseLocalPos + new Vector3(0f, bobY, 0f);

            var col = hovered ? new Color(1.0f, 0.98f, 0.55f, 1.0f) : a.BaseColor;
            a.Material.AlbedoColor = col;
            a.Material.Emission = col;
            a.Material.EmissionEnergyMultiplier = hovered ? 1.85f : (a.IsSecretUnlocked ? 1.25f + pulse * 0.6f : 0.75f + pulse * 0.25f);
        }
    }
}
