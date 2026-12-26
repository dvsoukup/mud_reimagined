using Godot;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Spawns self-animating 3D combat VFX on the diorama:
/// - Painterly curved reddish crescent slash arcs & expanding crimson shockwaves
///   tailored to each weapon style (sword, dagger, mace, axe, staff, unarmed, spell).
/// - Floating damage numbers popping alternately left & right of the target.
/// - Dramatic "WOW" CRIT banners with elastic scale-in and verb callout.
/// </summary>
public static partial class CombatVfxOverlay
{
    private static Shader? _sharedSlashShader;
    private static readonly Dictionary<string, (ulong LastMs, int Slot)> TargetBurstSlots = new(StringComparer.OrdinalIgnoreCase);

    private static int NextBranchSlot(string targetKey)
    {
        ulong now = Time.GetTicksMsec();
        if (TargetBurstSlots.TryGetValue(targetKey, out var entry) && (now - entry.LastMs) < 1350)
        {
            int next = (entry.Slot + 1) % 8;
            TargetBurstSlots[targetKey] = (now, next);
            return next;
        }
        TargetBurstSlots[targetKey] = (now, 0);
        return 0;
    }

    public static void SpawnWeaponImpactVfx(
        Node parent,
        Vector3 attackerPos,
        Vector3 targetPos,
        string weaponStyle,
        string outcome,
        bool isCrit)
    {
        var fx = new WeaponImpactNode();
        fx.Configure(attackerPos, targetPos, weaponStyle, outcome, isCrit);
        parent.AddChild(fx);
    }

    public static void SpawnFloatingDamageNumber(
        Node parent,
        Vector3 targetPos,
        string outcome,
        string swingVerb,
        int damage,
        int swingIndex,
        bool isPlayerTarget,
        string targetKey = "")
    {
        string key = string.IsNullOrEmpty(targetKey)
            ? (isPlayerTarget ? "local_player" : $"{MathF.Round(targetPos.X)}:{MathF.Round(targetPos.Z)}")
            : targetKey;
        int branchSlot = NextBranchSlot(key);
        var popup = new FloatingCombatTextNode();
        popup.Configure(targetPos, outcome, swingVerb, damage, branchSlot, isPlayerTarget);
        parent.AddChild(popup);
    }

    private partial class WeaponImpactNode : Node3D
    {
        private readonly List<(MeshInstance3D Mesh, ShaderMaterial Mat, float Delay, float Speed)> _arcs = new();
        private OmniLight3D? _flashLight;
        private float _age;
        private float _duration = 0.42f;
        private bool _isCrit;

        public void Configure(Vector3 attackerPos, Vector3 targetPos, string weaponStyle, string outcome, bool isCrit)
        {
            string style = weaponStyle.ToLowerInvariant();
            _isCrit = isCrit;
            _duration = isCrit ? 0.56f : 0.40f;

            Position = targetPos + new Vector3(0f, 1.32f, 0f);
            _sharedSlashShader ??= GD.Load<Shader>("res://src/features/world/diorama/combat_slash_arc.gdshader");

            bool isMiss = outcome is "miss" or "dodged" or "glanced";
            var (coreCol, edgeCol) = GetArcColors(style, isCrit, isMiss);

            switch (style)
            {
                case "mace":
                case "staff":
                    // Expanding reddish-amber shockwave ring + heavy downward smash arc
                    AddArcQuad(size: isCrit ? 3.8f : 2.9f, span: Mathf.Tau, innerR: 0.22f, outerR: 0.46f, isRing: true,
                        rotDeg: new Vector3(68f, 0f, 0f), coreCol, edgeCol, delay: 0f, speed: 1.0f);
                    AddArcQuad(size: isCrit ? 3.2f : 2.5f, span: 2.2f, innerR: 0.20f, outerR: 0.46f, isRing: false,
                        rotDeg: new Vector3(0f, 0f, -65f), coreCol, edgeCol, delay: 0.04f, speed: 1.15f);
                    break;

                case "dagger":
                    // Rapid twin ruby-crimson flick crescents
                    AddArcQuad(size: 2.35f, span: 1.55f, innerR: 0.30f, outerR: 0.47f, isRing: false,
                        rotDeg: new Vector3(0f, 0f, 28f), coreCol, edgeCol, delay: 0f, speed: 1.35f);
                    AddArcQuad(size: 2.15f, span: 1.45f, innerR: 0.31f, outerR: 0.47f, isRing: false,
                        rotDeg: new Vector3(0f, 0f, 152f), coreCol, edgeCol, delay: 0.07f, speed: 1.35f);
                    break;

                case "axe":
                    // Wide, thick blood-crimson heavy cleave arc
                    AddArcQuad(size: isCrit ? 4.0f : 3.3f, span: 2.75f, innerR: 0.18f, outerR: 0.48f, isRing: false,
                        rotDeg: new Vector3(0f, 0f, -35f), coreCol, edgeCol, delay: 0f, speed: 1.0f);
                    if (isCrit)
                    {
                        AddArcQuad(size: 3.6f, span: 2.55f, innerR: 0.20f, outerR: 0.47f, isRing: false,
                            rotDeg: new Vector3(0f, 0f, 145f), coreCol, edgeCol, delay: 0.08f, speed: 1.05f);
                    }
                    break;

                case "spell":
                    // Glowing arcane energy ring + sweeping outer arc
                    AddArcQuad(size: 3.4f, span: Mathf.Tau, innerR: 0.24f, outerR: 0.46f, isRing: true,
                        rotDeg: new Vector3(0f, 0f, 0f), coreCol, edgeCol, delay: 0f, speed: 1.0f);
                    break;

                case "unarmed":
                    // Crisp curved scarlet-amber strike arc
                    AddArcQuad(size: 2.5f, span: 1.95f, innerR: 0.26f, outerR: 0.46f, isRing: false,
                        rotDeg: new Vector3(0f, 0f, 18f), coreCol, edgeCol, delay: 0f, speed: 1.25f);
                    break;

                default: // "sword"
                    // Lush sweeping crimson crescent slash (and dramatic double-cross crimson-gold slash on CRIT!)
                    AddArcQuad(size: isCrit ? 3.8f : 3.05f, span: 2.45f, innerR: 0.23f, outerR: 0.47f, isRing: false,
                        rotDeg: new Vector3(0f, 0f, 24f), coreCol, edgeCol, delay: 0f, speed: 1.1f);
                    if (isCrit)
                    {
                        AddArcQuad(size: 3.7f, span: 2.45f, innerR: 0.23f, outerR: 0.47f, isRing: false,
                            rotDeg: new Vector3(0f, 0f, 156f), coreCol, edgeCol, delay: 0.07f, speed: 1.15f);
                    }
                    break;
            }

            if (!isMiss)
            {
                _flashLight = new OmniLight3D
                {
                    LightColor = edgeCol,
                    LightEnergy = isCrit ? 6.0f : 3.0f,
                    OmniRange = isCrit ? 8.5f : 5.2f,
                };
                AddChild(_flashLight);
            }
        }

        private void AddArcQuad(
            float size,
            float span,
            float innerR,
            float outerR,
            bool isRing,
            Vector3 rotDeg,
            Color coreCol,
            Color edgeCol,
            float delay,
            float speed)
        {
            var mat = new ShaderMaterial
            {
                Shader = _sharedSlashShader,
                RenderPriority = 18,
            };
            mat.SetShaderParameter("progress", 0.0f);
            mat.SetShaderParameter("arc_span", span);
            mat.SetShaderParameter("inner_radius", innerR);
            mat.SetShaderParameter("outer_radius", outerR);
            mat.SetShaderParameter("is_ring", isRing ? 1.0f : 0.0f);
            mat.SetShaderParameter("core_color", coreCol);
            mat.SetShaderParameter("edge_color", edgeCol);

            var mesh = new MeshInstance3D
            {
                Mesh = new QuadMesh { Size = new Vector2(size, size) },
                MaterialOverride = mat,
                RotationDegrees = rotDeg,
            };
            AddChild(mesh);
            _arcs.Add((mesh, mat, delay, speed));
        }

        public override void _Process(double delta)
        {
            _age += (float)delta;

            // Keep slash plane oriented cleanly toward the camera so arcs always read dramatically in 3/4 view!
            var cam = GetViewport()?.GetCamera3D();
            if (cam is not null)
            {
                GlobalBasis = cam.GlobalBasis;
            }

            foreach (var (mesh, mat, delay, speed) in _arcs)
            {
                float localAge = _age - delay;
                if (localAge < 0f)
                {
                    mesh.Visible = false;
                    continue;
                }
                mesh.Visible = true;
                float p = Mathf.Clamp((localAge / _duration) * speed, 0f, 1f);
                mat.SetShaderParameter("progress", p);
            }

            if (_flashLight is not null)
            {
                float t = Mathf.Clamp(_age / _duration, 0f, 1f);
                _flashLight.LightEnergy = (_isCrit ? 6.0f : 3.0f) * (1f - t * t);
            }

            if (_age >= _duration + 0.10f) QueueFree();
        }

        private static (Color Core, Color Edge) GetArcColors(string style, bool isCrit, bool isMiss)
        {
            if (isMiss)
                return (new Color(0.75f, 0.90f, 1.0f), new Color(0.35f, 0.62f, 0.85f));
            if (isCrit)
                return (new Color(1.0f, 0.95f, 0.55f), new Color(1.0f, 0.14f, 0.12f));
            return style switch
            {
                "sword" => (new Color(1.0f, 0.78f, 0.68f), new Color(0.92f, 0.10f, 0.16f)),
                "dagger" => (new Color(1.0f, 0.68f, 0.72f), new Color(0.88f, 0.06f, 0.22f)),
                "mace" => (new Color(1.0f, 0.80f, 0.42f), new Color(0.94f, 0.22f, 0.08f)),
                "axe" => (new Color(1.0f, 0.62f, 0.36f), new Color(0.84f, 0.06f, 0.08f)),
                "staff" => (new Color(1.0f, 0.86f, 0.52f), new Color(0.88f, 0.28f, 0.12f)),
                "spell" => (new Color(0.76f, 0.96f, 1.0f), new Color(0.22f, 0.62f, 1.0f)),
                _ => (new Color(1.0f, 0.82f, 0.62f), new Color(0.90f, 0.18f, 0.16f)),
            };
        }
    }

    private partial class FloatingCombatTextNode : Node3D
    {
        private Label3D _mainLabel = null!;
        private Label3D? _subLabel;
        private Vector3 _velocity;
        private float _gravity = 4.8f;
        private float _age;
        private float _duration = 1.05f;
        private bool _isCrit;

        public void Configure(
            Vector3 targetPos,
            string outcome,
            string swingVerb,
            int damage,
            int branchSlot,
            bool isPlayerTarget)
        {
            string norm = outcome.ToLowerInvariant();
            _isCrit = norm == "critical";
            _duration = _isCrit ? 1.55f : 1.15f;

            // Fan out in distinct alternating left/right branching arcs + vertical tiers so multiple
            // simultaneous hits/misses/glances NEVER stack on top of each other!
            float side = (branchSlot % 2 == 0) ? 1.0f : -1.0f;
            int tier = (branchSlot / 2) % 4; // 0..3 fanning outward and upward
            float horizSpeed = (_isCrit ? 1.75f : 2.10f) + tier * 0.72f;
            float startY = (_isCrit ? 2.55f : 1.90f) + tier * 0.42f;
            float startX = side * (0.48f + tier * 0.24f);
            float upVel = (_isCrit ? 2.75f : 3.15f) + (tier % 2) * 0.55f;

            Position = targetPos + new Vector3(startX, startY, (tier - 1.5f) * 0.10f);
            _velocity = new Vector3(side * horizSpeed, upVel, 0f);
            _gravity = _isCrit ? 2.6f : 4.8f;

            string text;
            Color color;
            Color outlineColor;
            int fontSize;

            if (_isCrit)
            {
                text = $"★ CRIT! {damage}! ★";
                color = new Color(1.0f, 0.90f, 0.22f, 1.0f);
                outlineColor = new Color(0.68f, 0.06f, 0.06f, 1.0f);
                fontSize = 64;
            }
            else if (norm == "hit")
            {
                text = isPlayerTarget ? $"-{damage}" : $"{damage}";
                color = isPlayerTarget
                    ? new Color(1.0f, 0.34f, 0.34f, 1.0f)
                    : new Color(1.0f, 0.96f, 0.88f, 1.0f);
                outlineColor = new Color(0.15f, 0.05f, 0.05f, 1.0f);
                fontSize = 42;
            }
            else
            {
                text = norm switch
                {
                    "dodged" => "DODGE",
                    "glanced" => "GLANCE",
                    _ => "MISS",
                };
                color = new Color(0.56f, 0.84f, 0.98f, 0.95f);
                outlineColor = new Color(0.06f, 0.12f, 0.20f, 1.0f);
                fontSize = 28;
            }

            _mainLabel = new Label3D
            {
                Text = text,
                FontSize = fontSize,
                PixelSize = 0.0115f,
                Modulate = color,
                OutlineModulate = outlineColor,
                OutlineSize = _isCrit ? 14 : 8,
                Billboard = BaseMaterial3D.BillboardModeEnum.Enabled,
                NoDepthTest = true,
                RenderPriority = _isCrit ? 25 : 20,
            };
            AddChild(_mainLabel);

            if (_isCrit && !string.IsNullOrWhiteSpace(swingVerb))
            {
                _subLabel = new Label3D
                {
                    Text = $"{swingVerb.ToUpperInvariant()}!",
                    FontSize = 30,
                    PixelSize = 0.011f,
                    Position = new Vector3(0f, -0.46f, 0f),
                    Modulate = new Color(1.0f, 0.45f, 0.18f, 1.0f),
                    OutlineModulate = new Color(0.18f, 0.02f, 0.02f, 1.0f),
                    OutlineSize = 8,
                    Billboard = BaseMaterial3D.BillboardModeEnum.Enabled,
                    NoDepthTest = true,
                    RenderPriority = 24,
                };
                AddChild(_subLabel);
            }
        }

        public override void _Process(double delta)
        {
            float dt = (float)delta;
            _age += dt;
            float t = Mathf.Clamp(_age / _duration, 0f, 1f);

            Position += _velocity * dt;
            _velocity.Y -= _gravity * dt;
            _velocity.X *= MathF.Max(0.82f, 1f - dt * 2.2f);

            float scale;
            if (_isCrit)
            {
                scale = t < 0.14f
                    ? Mathf.Lerp(0.30f, 1.50f, t / 0.14f)
                    : t < 0.28f
                        ? Mathf.Lerp(1.50f, 1.15f, (t - 0.14f) / 0.14f)
                        : 1.15f;
            }
            else
            {
                scale = t < 0.12f ? Mathf.Lerp(0.55f, 1.15f, t / 0.12f) : 1.0f;
            }
            Scale = new Vector3(scale, scale, scale);

            float alpha = t > 0.68f ? Mathf.Clamp(1f - ((t - 0.68f) / 0.32f), 0f, 1f) : 1f;
            var mc = _mainLabel.Modulate;
            _mainLabel.Modulate = new Color(mc.R, mc.G, mc.B, alpha);
            var mo = _mainLabel.OutlineModulate;
            _mainLabel.OutlineModulate = new Color(mo.R, mo.G, mo.B, alpha);

            if (_subLabel is not null)
            {
                var sc = _subLabel.Modulate;
                _subLabel.Modulate = new Color(sc.R, sc.G, sc.B, alpha);
                var so = _subLabel.OutlineModulate;
                _subLabel.OutlineModulate = new Color(so.R, so.G, so.B, alpha);
            }

            if (_age >= _duration) QueueFree();
        }
    }
}
