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
    /// <summary>Default duration in seconds for multi-mob AoE target highlights (F-012.3).</summary>
    public const float DefaultAoeHighlightDurationSec = 1.2f;

    private const ulong MillisecondsPerSecond = 1000UL;
    private const float MinAoeHighlightDurationSec = 0.1f;

    private static Shader? _sharedSlashShader;
    private static Node? _defaultVfxParent;
    private static readonly Dictionary<string, (ulong LastMs, int Slot)> TargetBurstSlots = new(StringComparer.OrdinalIgnoreCase);
    private static readonly Dictionary<string, ulong> ActiveAoeHighlightsUntilMs = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>
    /// Raised whenever a room AoE spell highlights one or more monster targets simultaneously (F-012.3).
    /// Diorama controllers subscribe to apply synchronized visual highlights across all affected mob cutouts.
    /// </summary>
    public static event Action<IReadOnlyList<string>, float>? AoeHighlightTriggered;

    /// <summary>
    /// Registers a default 3D parent node used by overload methods such as
    /// <see cref="SpawnFloatingXpPopup(Vector3, long)"/> when no explicit parent is supplied.
    /// </summary>
    public static void SetDefaultParent(Node? parent)
    {
        _defaultVfxParent = parent;
    }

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
        bool isCrit,
        string swingVerb = "")
    {
        var fx = new WeaponImpactNode();
        fx.Configure(attackerPos, targetPos, weaponStyle, outcome, isCrit, swingVerb);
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

    /// <summary>
    /// Spawns a golden/cyan floating <c>+{xpAmount:N0} XP</c> popup rising over the player's avatar
    /// in the 2.5D diorama scene (F-016.2) using the registered default VFX parent node.
    /// </summary>
    public static void SpawnFloatingXpPopup(Vector3 worldPos, long xpAmount)
    {
        if (_defaultVfxParent is null) return;
        SpawnFloatingXpPopup(_defaultVfxParent, worldPos, xpAmount);
    }

    /// <summary>
    /// Spawns a golden/cyan floating <c>+{xpAmount:N0} XP</c> popup rising over the player's avatar
    /// under the specified 3D parent node (F-016.2).
    /// </summary>
    public static void SpawnFloatingXpPopup(Node parent, Vector3 worldPos, long xpAmount)
    {
        if (parent is null || xpAmount <= 0) return;

        var popup = new FloatingXpPopupNode();
        popup.Configure(worldPos, xpAmount);
        parent.AddChild(popup);
    }

    /// <summary>
    /// Triggers synchronized multi-mob AoE highlighting for all affected monster instance IDs (F-012.3),
    /// recording active highlight expiry timestamps and notifying subscribed diorama renderers via
    /// <see cref="AoeHighlightTriggered"/>.
    /// </summary>
    public static void TriggerAoeHighlight(
        IEnumerable<string> targetInstanceIds,
        float durationSec = DefaultAoeHighlightDurationSec)
    {
        if (targetInstanceIds is null) return;

        var targets = targetInstanceIds
            .Where(id => !string.IsNullOrWhiteSpace(id))
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToList();

        if (targets.Count == 0) return;

        float clampedDuration = MathF.Max(MinAoeHighlightDurationSec, durationSec);
        ulong nowMs = Time.GetTicksMsec();
        ulong expiresAtMs = nowMs + (ulong)MathF.Round(clampedDuration * MillisecondsPerSecond);

        PruneExpiredAoeHighlights(nowMs);
        foreach (string id in targets)
        {
            ActiveAoeHighlightsUntilMs[id] = expiresAtMs;
        }

        AoeHighlightTriggered?.Invoke(targets, clampedDuration);
    }

    /// <summary>
    /// Returns true when the given monster instance ID is currently highlighted by an active AoE spell.
    /// </summary>
    public static bool IsTargetAoeHighlighted(string targetInstanceId)
    {
        if (string.IsNullOrWhiteSpace(targetInstanceId)) return false;

        ulong nowMs = Time.GetTicksMsec();
        if (ActiveAoeHighlightsUntilMs.TryGetValue(targetInstanceId, out ulong expiresAtMs))
        {
            if (nowMs < expiresAtMs) return true;
            ActiveAoeHighlightsUntilMs.Remove(targetInstanceId);
        }

        return false;
    }

    /// <summary>
    /// Returns all currently active AoE-highlighted monster instance IDs.
    /// </summary>
    public static IReadOnlyCollection<string> GetActiveAoeHighlightedTargets()
    {
        PruneExpiredAoeHighlights(Time.GetTicksMsec());
        return ActiveAoeHighlightsUntilMs.Keys.ToList();
    }

    /// <summary>Clears all tracked AoE target highlight timers.</summary>
    public static void ClearAoeHighlights()
    {
        ActiveAoeHighlightsUntilMs.Clear();
    }

    /// <summary>
    /// Spawns a luminous arcane AoE highlight ring at the target monster's feet for the given duration (F-012.3).
    /// </summary>
    public static void SpawnAoeGroundRing(
        Node parent,
        Vector3 worldPos,
        float durationSec = DefaultAoeHighlightDurationSec)
    {
        if (parent is null) return;
        var ring = new AoeGroundRingNode();
        ring.Configure(worldPos, MathF.Max(MinAoeHighlightDurationSec, durationSec));
        parent.AddChild(ring);
    }

    private static void PruneExpiredAoeHighlights(ulong nowMs)
    {
        var expired = ActiveAoeHighlightsUntilMs
            .Where(kv => nowMs >= kv.Value)
            .Select(kv => kv.Key)
            .ToList();

        foreach (string key in expired)
        {
            ActiveAoeHighlightsUntilMs.Remove(key);
        }
    }

    private partial class WeaponImpactNode : Node3D
    {
        private readonly List<(MeshInstance3D Mesh, ShaderMaterial Mat, float Delay, float Speed)> _arcs = new();
        private OmniLight3D? _flashLight;
        private float _age;
        private float _duration = 0.42f;
        private bool _isCrit;

        public void Configure(Vector3 attackerPos, Vector3 targetPos, string weaponStyle, string outcome, bool isCrit, string swingVerb = "")
        {
            string style = weaponStyle.ToLowerInvariant();
            string verb = (swingVerb ?? "").Trim().ToLowerInvariant();
            _isCrit = isCrit;
            _duration = verb == "jumpkick" ? (isCrit ? 0.62f : 0.48f) : (isCrit ? 0.56f : 0.40f);

            Position = targetPos + new Vector3(0f, verb == "jumpkick" ? 1.55f : 1.32f, 0f);
            _sharedSlashShader ??= GD.Load<Shader>("res://src/features/world/diorama/combat_slash_arc.gdshader");

            bool isMiss = outcome is "miss" or "dodged" or "glanced";
            string colorKey = verb is "punch" or "jab" or "palm-strike" or "kick" or "jumpkick" or "bash" or "smash" or "backstab"
                ? verb
                : style;
            var (coreCol, edgeCol) = GetArcColors(colorKey, isCrit, isMiss);

            if (verb == "jumpkick")
            {
                // Explosive soaring flying-kick shockwave ring + sweeping diagonal dive arc + slam follow-through
                AddArcQuad(size: isCrit ? 4.1f : 3.3f, span: Mathf.Tau, innerR: 0.20f, outerR: 0.48f, isRing: true,
                    rotDeg: new Vector3(58f, 0f, -18f), coreCol, edgeCol, delay: 0f, speed: 1.05f);
                AddArcQuad(size: isCrit ? 3.8f : 3.1f, span: 2.65f, innerR: 0.19f, outerR: 0.47f, isRing: false,
                    rotDeg: new Vector3(0f, 0f, -52f), coreCol, edgeCol, delay: 0.03f, speed: 1.2f);
                AddArcQuad(size: isCrit ? 3.4f : 2.7f, span: 2.2f, innerR: 0.22f, outerR: 0.46f, isRing: false,
                    rotDeg: new Vector3(0f, 0f, 132f), coreCol, edgeCol, delay: 0.08f, speed: 1.25f);
            }
            else if (verb == "kick")
            {
                // Sweeping horizontal roundhouse crescent arc + crisp shockwave burst ring
                AddArcQuad(size: isCrit ? 3.6f : 2.95f, span: 2.45f, innerR: 0.22f, outerR: 0.47f, isRing: false,
                    rotDeg: new Vector3(48f, 0f, -14f), coreCol, edgeCol, delay: 0f, speed: 1.25f);
                AddArcQuad(size: isCrit ? 3.1f : 2.45f, span: Mathf.Tau, innerR: 0.26f, outerR: 0.46f, isRing: true,
                    rotDeg: new Vector3(64f, 0f, 0f), coreCol, edgeCol, delay: 0.04f, speed: 1.3f);
            }
            else if (verb is "punch" or "jab" or "palm-strike" || style == "unarmed")
            {
                // High-speed concussive fist impact ring + crisp jab/cross burst arcs
                AddArcQuad(size: isCrit ? 2.85f : 2.15f, span: Mathf.Tau, innerR: 0.24f, outerR: 0.47f, isRing: true,
                    rotDeg: new Vector3(12f, 0f, 0f), coreCol, edgeCol, delay: 0f, speed: 1.5f);
                AddArcQuad(size: isCrit ? 2.9f : 2.35f, span: 1.75f, innerR: 0.28f, outerR: 0.47f, isRing: false,
                    rotDeg: new Vector3(0f, 0f, 14f), coreCol, edgeCol, delay: 0.03f, speed: 1.45f);
                if (isCrit)
                {
                    AddArcQuad(size: 3.1f, span: 2.1f, innerR: 0.24f, outerR: 0.47f, isRing: false,
                        rotDeg: new Vector3(0f, 0f, 166f), coreCol, edgeCol, delay: 0.07f, speed: 1.35f);
                }
            }
            else if (verb is "bash" or "smash")
            {
                // Heavy concussive bash/smash shockwave + downward impact arc
                AddArcQuad(size: isCrit ? 4.0f : 3.2f, span: Mathf.Tau, innerR: 0.20f, outerR: 0.48f, isRing: true,
                    rotDeg: new Vector3(72f, 0f, 0f), coreCol, edgeCol, delay: 0f, speed: 1.0f);
                AddArcQuad(size: isCrit ? 3.5f : 2.8f, span: 2.35f, innerR: 0.19f, outerR: 0.47f, isRing: false,
                    rotDeg: new Vector3(0f, 0f, -72f), coreCol, edgeCol, delay: 0.04f, speed: 1.15f);
            }
            else if (verb == "backstab")
            {
                // Razor-sharp twin X-cross stealth strike arcs
                AddArcQuad(size: isCrit ? 3.4f : 2.75f, span: 1.85f, innerR: 0.28f, outerR: 0.48f, isRing: false,
                    rotDeg: new Vector3(0f, 0f, 38f), coreCol, edgeCol, delay: 0f, speed: 1.45f);
                AddArcQuad(size: isCrit ? 3.4f : 2.75f, span: 1.85f, innerR: 0.28f, outerR: 0.48f, isRing: false,
                    rotDeg: new Vector3(0f, 0f, 142f), coreCol, edgeCol, delay: 0.05f, speed: 1.45f);
            }
            else switch (style)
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
                "jumpkick" => (new Color(1.0f, 0.92f, 0.52f), new Color(1.0f, 0.36f, 0.08f)),
                "kick" => (new Color(1.0f, 0.86f, 0.48f), new Color(0.96f, 0.30f, 0.10f)),
                "punch" or "jab" or "palm-strike" or "unarmed" => (new Color(1.0f, 0.84f, 0.58f), new Color(0.94f, 0.24f, 0.14f)),
                "bash" or "smash" => (new Color(1.0f, 0.78f, 0.38f), new Color(0.92f, 0.20f, 0.06f)),
                "backstab" => (new Color(0.95f, 0.55f, 0.78f), new Color(0.72f, 0.04f, 0.28f)),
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

    /// <summary>
    /// Self-animating 3D floating XP gain popup rising smoothly above the player's avatar (F-016.2).
    /// Renders golden-amber text with a crisp cyan specular outline.
    /// </summary>
    private partial class FloatingXpPopupNode : Node3D
    {
        private const float DurationSec = 1.65f;
        private const float StartOffsetY = 2.65f;
        private const float RiseSpeedY = 1.30f;
        private const float SwayAmplitudeX = 0.14f;
        private const float SwayFrequencyRad = 3.2f;
        private const float PopInEndFraction = 0.16f;
        private const float FadeStartFraction = 0.65f;
        private const float MinScale = 0.45f;
        private const float PeakScale = 1.18f;
        private const float RestScale = 1.0f;
        private const int FontSizePx = 46;
        private const int OutlineSizePx = 10;
        private const float LabelPixelSize = 0.0115f;
        private const int LabelRenderPriority = 26;

        private static readonly Color GoldFillColor = new(1.0f, 0.86f, 0.30f, 1.0f);
        private static readonly Color CyanOutlineColor = new(0.14f, 0.68f, 0.88f, 1.0f);

        private Label3D _xpLabel = null!;
        private Vector3 _origin;
        private float _age;

        public void Configure(Vector3 worldPos, long xpAmount)
        {
            _origin = worldPos + new Vector3(0f, StartOffsetY, 0f);
            Position = _origin;

            _xpLabel = new Label3D
            {
                Text = $"+{xpAmount:N0} XP",
                FontSize = FontSizePx,
                PixelSize = LabelPixelSize,
                Modulate = GoldFillColor,
                OutlineModulate = CyanOutlineColor,
                OutlineSize = OutlineSizePx,
                Billboard = BaseMaterial3D.BillboardModeEnum.Enabled,
                NoDepthTest = true,
                RenderPriority = LabelRenderPriority,
            };
            AddChild(_xpLabel);
        }

        public override void _Process(double delta)
        {
            _age += (float)delta;
            float t = Mathf.Clamp(_age / DurationSec, 0f, 1f);

            float swayX = MathF.Sin(_age * SwayFrequencyRad) * SwayAmplitudeX * (1f - t);
            Position = _origin + new Vector3(swayX, RiseSpeedY * _age, 0f);

            float scale = t < PopInEndFraction
                ? Mathf.Lerp(MinScale, PeakScale, t / PopInEndFraction)
                : Mathf.Lerp(PeakScale, RestScale, Mathf.Clamp((t - PopInEndFraction) / PopInEndFraction, 0f, 1f));
            Scale = new Vector3(scale, scale, scale);

            float alpha = t > FadeStartFraction
                ? Mathf.Clamp(1f - ((t - FadeStartFraction) / (1f - FadeStartFraction)), 0f, 1f)
                : 1f;

            _xpLabel.Modulate = new Color(GoldFillColor.R, GoldFillColor.G, GoldFillColor.B, alpha);
            _xpLabel.OutlineModulate = new Color(CyanOutlineColor.R, CyanOutlineColor.G, CyanOutlineColor.B, alpha);

            if (_age >= DurationSec) QueueFree();
        }
    }

    /// <summary>
    /// Luminous pulsing ground ring displayed beneath each monster struck by a room AoE spell (F-012.3).
    /// </summary>
    private partial class AoeGroundRingNode : Node3D
    {
        private const float GroundOffsetY = 0.08f;
        private const float RingOuterRadius = 1.25f;
        private const float RingInnerRadius = 0.92f;
        private const float PulseFrequencyRad = 9.0f;
        private const float BaseEmissionEnergy = 2.4f;
        private const float PulseEmissionDelta = 0.9f;

        private static readonly Color RingColor = new(0.22f, 0.74f, 0.97f, 0.85f);

        private StandardMaterial3D _material = null!;
        private float _age;
        private float _duration = DefaultAoeHighlightDurationSec;

        public void Configure(Vector3 worldPos, float durationSec)
        {
            _duration = durationSec;
            Position = worldPos + new Vector3(0f, GroundOffsetY, 0f);

            _material = new StandardMaterial3D
            {
                AlbedoColor = RingColor,
                EmissionEnabled = true,
                Emission = RingColor,
                EmissionEnergyMultiplier = BaseEmissionEnergy,
                Transparency = BaseMaterial3D.TransparencyEnum.Alpha,
                ShadingMode = BaseMaterial3D.ShadingModeEnum.Unshaded,
                CullMode = BaseMaterial3D.CullModeEnum.Disabled,
            };

            var mesh = new MeshInstance3D
            {
                Mesh = new TorusMesh
                {
                    InnerRadius = RingInnerRadius,
                    OuterRadius = RingOuterRadius,
                },
                MaterialOverride = _material,
            };
            AddChild(mesh);
        }

        public override void _Process(double delta)
        {
            _age += (float)delta;
            float t = Mathf.Clamp(_age / _duration, 0f, 1f);
            float pulse = MathF.Sin(_age * PulseFrequencyRad) * PulseEmissionDelta;
            float alpha = RingColor.A * (1f - t * t);

            _material.AlbedoColor = new Color(RingColor.R, RingColor.G, RingColor.B, alpha);
            _material.EmissionEnergyMultiplier = MathF.Max(0f, (BaseEmissionEnergy + pulse) * (1f - t));

            if (_age >= _duration) QueueFree();
        }
    }
}
