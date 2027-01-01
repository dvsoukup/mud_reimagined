using Godot;
using MudReimagined.Features.UI;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Reusable living-cutout wrapper for all Monster, NPC, and Player 2.5D sprites.
/// Supports organic idle breathing, 1-room-away shadow-to-solid materialization,
/// overhead nameplate + layered HP bar with a 0.5s trailing yellow damage slide,
/// combat target highlighting, visible weapon-styled swing animations, hit recoil/flash,
/// and smooth death dissolve/removal.
/// </summary>
public partial class AnimatedEntityCutout : Node3D
{
    public string RoomId { get; set; } = "";
    public string InstanceId { get; set; } = "";
    public string EntityName { get; set; } = "";
    public bool Hostile { get; init; } = true;
    public bool IsPlayer { get; init; } = false;
    public int Alignment { get; init; } = 1;
    public int Level { get; set; } = 1;
    public string MobType { get; init; } = "humanoid";

    public bool IsDying { get; private set; }
    public bool IsDeadRemoved { get; private set; }

    private static Shader? _sharedDegradationShader;
    private Sprite3D _sprite = null!;
    private ShaderMaterial _spriteMat = null!;
    private bool _isTargeted;

    // Overhead Nameplate + Glassy Rounded Capsule HP Bar (camera-aligned anchor)
    private static Shader? _sharedHpBarShader;
    private Node3D _overheadAnchor = null!;
    private Label3D _nameLabel = null!;
    private Label3D _hpTextLabel = null!;
    private MeshInstance3D _hpBarMesh = null!;
    private ShaderMaterial _hpBarMat = null!;

    private const float BarWidth = 1.72f;
    private const float BarHeight = 0.20f;
    private const float BarGlowMargin = 0.14f;

    private int _currentHp = 100;
    private int _maxHp = 100;
    private readonly VitalBarAnimator _hpBarAnimator = new();

    private float _phase;
    private float _breathSpeed;
    private float _swayAmount;
    private float _materialize;
    private Vector3 _baseLocalPos;

    // Swing animation state
    private float _swingTimer;
    private float _swingDuration = 0.34f;
    private Vector3 _swingDir = Vector3.Forward;
    private string _swingStyle = "sword";
    private bool _swingCrit;

    // Hit reaction state
    private float _hitTimer;
    private float _hitDuration = 0.28f;
    private string _hitStyle = "sword";
    private string _hitOutcome = "hit";

    // Death dissolve state (includes short beat so player sees the bar hit 0 + yellow trail)
    private float _deathDelayTimer;
    private float _deathTimer;
    private const float DeathDelayDuration = 0.28f;
    private const float DeathDuration = 0.55f;

    // Smooth walk-in transition when an actor enters the current room
    private bool _isWalkingIn;
    private Vector3 _walkFrom;
    private Vector3 _walkTo;
    private float _walkElapsed;
    private float _walkDuration = 0.55f;
    private const float WalkHopHeightMeters = 0.18f;

    public void Setup(Texture2D texture, float heightMeters, bool flipH, int seed, int currentHp = 100, int maxHp = 100)
    {
        var rng = new Random(seed);
        _phase = (float)(rng.NextDouble() * Mathf.Tau);
        _breathSpeed = 2.1f + (float)rng.NextDouble() * 0.9f;
        _swayAmount = 0.028f + (float)rng.NextDouble() * 0.018f;

        float pixelSize = heightMeters / Math.Max(1, texture.GetHeight());
        _sharedDegradationShader ??= GD.Load<Shader>("res://src/features/world/diorama/entity_degradation.gdshader");
        _spriteMat = new ShaderMaterial { Shader = _sharedDegradationShader };
        _spriteMat.SetShaderParameter("albedo_tex", texture);
        _spriteMat.SetShaderParameter("flip_h", flipH ? 1.0f : 0.0f);
        _spriteMat.SetShaderParameter("materialize", 0.0f);
        _spriteMat.SetShaderParameter("hp_ratio", 1.0f);
        _spriteMat.SetShaderParameter("mob_type_id", MobTypeToShaderId(MobType));
        _spriteMat.SetShaderParameter("tint_color", Colors.White);
        _spriteMat.SetShaderParameter("target_highlight", 0.0f);
        _spriteMat.SetShaderParameter("death_fade", 0.0f);
        _spriteMat.SetShaderParameter("seed_offset", (float)(rng.NextDouble() * 17.0));

        _sprite = new Sprite3D
        {
            Texture = texture,
            PixelSize = pixelSize,
            Centered = true,
            Offset = new Vector2(0, texture.GetHeight() * 0.5f),
            FlipH = false, // Handled cleanly inside entity_degradation.gdshader
            MaterialOverride = _spriteMat,
        };
        _baseLocalPos = Vector3.Zero;
        AddChild(_sprite);

        BuildOverheadNameplateAndHpBar(heightMeters);
        SetHealth(currentHp, maxHp, animateTrail: false);

        Visible = false;
    }

    private void BuildOverheadNameplateAndHpBar(float heightMeters)
    {
        _overheadAnchor = new Node3D
        {
            Position = new Vector3(0f, heightMeters + 0.36f, 0f),
            Visible = false,
        };
        AddChild(_overheadAnchor);

        float quadWidth = BarWidth + 2f * BarGlowMargin;
        float quadHeight = BarHeight + 2f * BarGlowMargin;

        _sharedHpBarShader ??= GD.Load<Shader>("res://src/features/world/diorama/glass_hp_bar.gdshader");
        _hpBarMat = new ShaderMaterial
        {
            Shader = _sharedHpBarShader,
            RenderPriority = 12,
        };
        _hpBarMat.SetShaderParameter("aspect", BarWidth / BarHeight);
        _hpBarMat.SetShaderParameter("quad_extent", new Vector2(quadWidth / BarHeight, quadHeight / BarHeight));
        _hpBarMat.SetShaderParameter("hp_ratio", 1.0f);
        _hpBarMat.SetShaderParameter("trail_ratio", 1.0f);
        _hpBarMat.SetShaderParameter("heal_ratio", 1.0f);
        _hpBarMat.SetShaderParameter("critical_intensity", 0.0f);

        _hpBarMesh = new MeshInstance3D
        {
            Mesh = new QuadMesh { Size = new Vector2(quadWidth, quadHeight) },
            MaterialOverride = _hpBarMat,
            Position = new Vector3(0f, 0f, 0.002f),
        };
        _overheadAnchor.AddChild(_hpBarMesh);

        // Crisp HP numeric readout centered on the glassy pill bar
        _hpTextLabel = new Label3D
        {
            Text = "",
            FontSize = 18,
            PixelSize = 0.0075f,
            Position = new Vector3(0f, 0.004f, 0.009f),
            Modulate = new Color(1f, 1f, 1f, 0.98f),
            OutlineModulate = new Color(0.05f, 0.05f, 0.08f, 1f),
            OutlineSize = 6,
            NoDepthTest = true,
            RenderPriority = 14,
        };
        _overheadAnchor.AddChild(_hpTextLabel);

        // Actor Nameplate above the HP bar
        _nameLabel = new Label3D
        {
            Text = FormatNameplateText(),
            FontSize = 26,
            PixelSize = 0.009f,
            Position = new Vector3(0f, 0.25f, 0.009f),
            Modulate = GetNameplateColor(),
            OutlineModulate = new Color(0.04f, 0.05f, 0.08f, 1f),
            OutlineSize = 7,
            NoDepthTest = true,
            RenderPriority = 14,
        };
        _overheadAnchor.AddChild(_nameLabel);
    }

    public void UpdateIdentity(string name, int level)
    {
        EntityName = name;
        Level = level;
        if (_nameLabel is not null)
        {
            _nameLabel.Text = FormatNameplateText();
            _nameLabel.Modulate = GetNameplateColor();
        }
    }

    public void SetHealth(int currentHp, int maxHp, bool animateTrail = true)
    {
        if (maxHp <= 0)
        {
            _maxHp = 1;
            _currentHp = 1;
            _hpBarAnimator.SetValue(1f, animate: animateTrail);
            if (_hpTextLabel is not null)
            {
                _hpTextLabel.Text = "";
            }
            ApplyBarMeshes();
            return;
        }

        _maxHp = maxHp;
        _currentHp = Math.Clamp(currentHp, 0, _maxHp);
        float newRatio = (float)_currentHp / _maxHp;

        _hpBarAnimator.SetValue(newRatio, animate: animateTrail);

        if (_hpTextLabel is not null)
        {
            _hpTextLabel.Text = $"{_currentHp}/{_maxHp}";
        }
        ApplyBarMeshes();
    }

    private void ApplyBarMeshes()
    {
        if (_hpBarMat is null) return;

        float hp = Mathf.Clamp(_hpBarAnimator.FillRatio, 0f, 1f);
        float tr = Mathf.Clamp(_hpBarAnimator.DamageTrailRatio, 0f, 1f);
        float heal = Mathf.Clamp(_hpBarAnimator.HealPreviewRatio, 0f, 1f);
        float target = Mathf.Clamp(_hpBarAnimator.TargetRatio, 0f, 1f);
        var grad = GetCurrentHpGradient(target);
        float critIntensity = (IsPlayer && ObsidianGlassTokens.IsCriticalHp(target)) ? 1.0f : 0.0f;

        _hpBarMat.SetShaderParameter("hp_ratio", hp);
        _hpBarMat.SetShaderParameter("trail_ratio", tr);
        _hpBarMat.SetShaderParameter("heal_ratio", heal);
        _hpBarMat.SetShaderParameter("critical_intensity", critIntensity);
        _hpBarMat.SetShaderParameter("fill_top_color", grad.Top);
        _hpBarMat.SetShaderParameter("fill_mid_color", grad.Mid);
        _hpBarMat.SetShaderParameter("fill_bottom_color", grad.Bottom);
        _spriteMat?.SetShaderParameter("hp_ratio", target);
    }

    private static int MobTypeToShaderId(string mobType) => mobType.ToLowerInvariant() switch
    {
        "beast" => 1,
        "undead" => 2,
        "spirit" => 3,
        "construct" => 4,
        "elemental" => 5,
        "demon" => 6,
        "insectoid" => 7,
        _ => 0,
    };

    private string FormatNameplateText()
    {
        if (IsPlayer) return Level > 0 ? $"{EntityName} (Lv {Level})" : EntityName;
        return Level > 0 ? $"{EntityName} [Lv {Level}]" : EntityName;
    }

    private Color GetNameplateColor()
    {
        if (IsPlayer) return new Color(0.98f, 0.86f, 0.42f, 1f);      // Hero Gold
        if (Alignment == 4) return new Color(0.95f, 0.97f, 1.0f, 1f); // Guard White
        if (Hostile) return new Color(1.0f, 0.58f, 0.62f, 1f);        // Hostile Coral-Red
        return new Color(0.42f, 0.90f, 0.98f, 1f);                    // Peaceful NPC Cyan
    }

    private VitalBarGradient GetCurrentHpGradient(float ratio)
    {
        if (IsPlayer)
        {
            return ObsidianGlassTokens.HpGradientForRatio(ratio);
        }
        if (!Hostile)
        {
            if (ratio > ObsidianGlassTokens.HpWarningThreshold)
                return ObsidianGlassTokens.HpHealPreviewGradient;
            if (ratio > ObsidianGlassTokens.HpCriticalThreshold)
                return ObsidianGlassTokens.HpWarningGradient;
            return ObsidianGlassTokens.HpCriticalGradient;
        }
        return ObsidianGlassTokens.HpLiquidGradient;
    }

    public void SetTargeted(bool targeted)
    {
        if (IsDying || IsDeadRemoved) targeted = false;
        _isTargeted = targeted;
        _spriteMat?.SetShaderParameter("target_highlight", targeted ? 1.0f : 0.0f);
    }

    private string _swingVerb = "";

    public void PlaySwingAnimation(Vector3 directionTowardTarget, string weaponStyle, bool isCrit, string swingVerb = "")
    {
        if (IsDying || IsDeadRemoved) return;
        _swingStyle = weaponStyle.ToLowerInvariant();
        _swingVerb = (swingVerb ?? "").Trim().ToLowerInvariant();
        _swingCrit = isCrit;
        _swingDuration = _swingVerb switch
        {
            "jumpkick" => 0.46f,
            "kick" => 0.34f,
            "punch" or "jab" or "palm-strike" => 0.24f,
            "smash" or "bash" => 0.42f,
            "backstab" => 0.24f,
            _ => _swingStyle == "dagger" ? 0.24f : _swingStyle is "mace" or "axe" ? 0.40f : 0.32f,
        };
        _swingTimer = _swingDuration;
        var flat = new Vector3(directionTowardTarget.X, 0f, directionTowardTarget.Z);
        _swingDir = flat.LengthSquared() > 0.001f ? flat.Normalized() : new Vector3(0.5f, 0f, -0.5f).Normalized();
    }

    public void PlayHitReaction(string weaponStyle, string outcome)
    {
        if (IsDying || IsDeadRemoved) return;
        _hitStyle = weaponStyle.ToLowerInvariant();
        _hitOutcome = outcome.ToLowerInvariant();
        _hitDuration = _hitOutcome == "critical" ? 0.40f : 0.26f;
        _hitTimer = _hitDuration;
    }

    public void PlayDeathAndRemove()
    {
        if (IsDying || IsDeadRemoved) return;
        IsDying = true;
        _isWalkingIn = false;
        SetTargeted(false);
        _deathDelayTimer = DeathDelayDuration;
        _deathTimer = DeathDuration;
    }

    /// <summary>
    /// Smoothly walks this actor cutout from <paramref name="fromPos"/> (e.g. an adjacent room or room edge)
    /// into <paramref name="toPos"/> with a subtle step bounce.
    /// </summary>
    public void StartWalkIn(Vector3 fromPos, Vector3 toPos, float durationSec = 0.55f)
    {
        if (IsDying || IsDeadRemoved) return;
        _walkFrom = fromPos;
        _walkTo = toPos;
        _walkDuration = MathF.Max(0.12f, durationSec);
        _walkElapsed = 0f;
        _isWalkingIn = true;
        Position = fromPos;
        Visible = true;
    }

    public void UpdatePresenceAndAnimation(bool inRoom, bool isAdjacent, float time, float dt)
    {
        if (IsDeadRemoved) return;

        // Smooth walk-in glide + subtle step hop when entering the room
        if (_isWalkingIn && !IsDying)
        {
            _walkElapsed += dt;
            float t = Math.Clamp(_walkElapsed / _walkDuration, 0f, 1f);
            float eased = 1f - MathF.Pow(1f - t, 3f);
            float hopY = MathF.Abs(MathF.Sin(t * MathF.PI * 2f)) * WalkHopHeightMeters * (1f - t * 0.25f);
            Position = _walkFrom.Lerp(_walkTo, eased) + new Vector3(0f, hopY, 0f);
            if (t >= 1f)
            {
                _isWalkingIn = false;
                Position = _walkTo;
            }
        }

        // Always update the animated damage trail / inverse green heal preview even during brief death delay
        if (_hpBarAnimator.Tick(dt))
        {
            ApplyBarMeshes();
        }

        // Orient overhead nameplate + HP bar cleanly to match the active camera
        if (_overheadAnchor is not null)
        {
            _overheadAnchor.Visible = inRoom && (!IsDying || _deathDelayTimer > 0f);
            if (_overheadAnchor.Visible)
            {
                var cam = GetViewport()?.GetCamera3D();
                if (cam is not null)
                {
                    _overheadAnchor.GlobalBasis = cam.GlobalBasis;
                }
            }
        }

        if (IsDying)
        {
            if (_deathDelayTimer > 0f)
            {
                _deathDelayTimer -= dt;
                return;
            }
            _deathTimer -= dt;
            float t = Mathf.Clamp(1f - (_deathTimer / DeathDuration), 0f, 1f);
            float ease = t * t;
            _sprite.Scale = new Vector3(1f + ease * 0.18f, Mathf.Lerp(1f, 0.08f, ease), 1f);
            _sprite.Position = _baseLocalPos + new Vector3(0f, -ease * 0.35f, 0f);
            _spriteMat.SetShaderParameter("tint_color", new Color(0.95f, 0.32f, 0.25f, 1f));
            _spriteMat.SetShaderParameter("death_fade", ease);

            if (_deathTimer <= 0f)
            {
                IsDeadRemoved = true;
                Visible = false;
                QueueFree();
            }
            return;
        }

        Visible = inRoom || isAdjacent;
        if (!Visible) return;

        // Smooth shadow silhouette (1 room away) -> full painted existence (in room)
        float targetMat = inRoom ? 1f : 0f;
        _materialize = Mathf.Lerp(_materialize, targetMat, Mathf.Min(1f, dt * 3.0f));
        var tint = new Color(1f, 1f, 1f, 1f);

        // Thin yellow silhouette outline + faint inward hue handled cleanly in entity_degradation.gdshader
        _spriteMat.SetShaderParameter("target_highlight", (_isTargeted && inRoom) ? 1.0f : 0.0f);

        // Organic idle breathing + ragged wounded posture when below 45% HP
        float woundFactor = MathF.Max(0f, 1f - (_hpBarAnimator.TargetRatio / 0.45f));
        float breathRate = _breathSpeed * (1f + woundFactor * 0.85f);
        float breath = MathF.Sin(time * breathRate + _phase);
        float sway = MathF.Sin(time * (breathRate * 0.55f) + _phase * 1.3f);
        float slouch = 1f - woundFactor * 0.06f;
        float scaleY = slouch + breath * (0.026f + woundFactor * 0.018f);
        float scaleX = (1f + woundFactor * 0.03f) - breath * 0.012f;
        var offsetPos = new Vector3(sway * (_swayAmount + woundFactor * 0.04f), MathF.Max(0f, breath) * 0.02f, 0f);

        // Active attacker swing animation (lunge + weapon/unarmed-specific squash/stretch/hop)
        if (_swingTimer > 0f)
        {
            _swingTimer = MathF.Max(0f, _swingTimer - dt);
            float p = 1f - (_swingTimer / _swingDuration);

            if (_swingVerb == "jumpkick")
            {
                // High soaring flying-kick leap toward target with dramatic hang-time and amber flash
                float leapLunge = p < 0.18f
                    ? -MathF.Sin((p / 0.18f) * Mathf.Pi * 0.5f) * 0.36f
                    : MathF.Sin(((p - 0.18f) / 0.82f) * Mathf.Pi) * (_swingCrit ? 1.75f : 1.38f);
                offsetPos += _swingDir * leapLunge;
                offsetPos.Y += MathF.Sin(p * Mathf.Pi) * 1.15f;
                scaleX *= 1.0f + MathF.Sin(p * Mathf.Pi) * 0.24f;
                scaleY *= 1.0f - MathF.Sin(p * Mathf.Pi) * 0.14f;
                tint = tint.Lerp(new Color(1.25f, 0.96f, 0.52f, 1f), MathF.Sin(p * Mathf.Pi) * 0.45f);
            }
            else if (_swingVerb == "kick")
            {
                // Snappy whipping roundhouse kick with crisp mid-air hop and forward snap
                float kickLunge = p < 0.26f
                    ? -MathF.Sin((p / 0.26f) * Mathf.Pi * 0.5f) * 0.24f
                    : MathF.Sin(((p - 0.26f) / 0.74f) * Mathf.Pi) * (_swingCrit ? 1.42f : 1.08f);
                offsetPos += _swingDir * kickLunge;
                offsetPos.Y += MathF.Sin(p * Mathf.Pi) * 0.44f;
                scaleX *= 1.0f + MathF.Sin(p * Mathf.Pi) * 0.22f;
                scaleY *= p < 0.4f ? 1.08f : 0.94f;
            }
            else if (_swingVerb is "punch" or "jab" or "palm-strike" || (_swingStyle == "unarmed" && _swingVerb is "strike" or ""))
            {
                // Fast, crisp forward boxing jab/punch snap
                float jabLunge = p < 0.20f
                    ? -MathF.Sin((p / 0.20f) * Mathf.Pi * 0.5f) * 0.16f
                    : MathF.Sin(((p - 0.20f) / 0.80f) * Mathf.Pi) * (_swingCrit ? 1.25f : 0.94f);
                offsetPos += _swingDir * jabLunge;
                offsetPos.Y += MathF.Sin(p * Mathf.Pi) * 0.10f;
                scaleX *= 1.0f + MathF.Sin(p * Mathf.Pi) * 0.20f;
                scaleY *= 1.0f - MathF.Sin(p * Mathf.Pi) * 0.06f;
            }
            else if (_swingVerb is "bash" or "smash")
            {
                // Heavy charging shoulder/weapon slam
                float slamLunge = p < 0.36f
                    ? -MathF.Sin((p / 0.36f) * Mathf.Pi * 0.5f) * 0.38f
                    : MathF.Sin(((p - 0.36f) / 0.64f) * Mathf.Pi) * (_swingCrit ? 1.55f : 1.18f);
                offsetPos += _swingDir * slamLunge;
                offsetPos.Y += MathF.Sin(p * Mathf.Pi) * 0.48f;
                scaleY *= p < 0.45f ? 1.15f : 0.88f;
                scaleX *= p < 0.45f ? 0.90f : 1.18f;
            }
            else
            {
                float lunge = p < 0.32f
                    ? -MathF.Sin((p / 0.32f) * Mathf.Pi * 0.5f) * 0.28f
                    : MathF.Sin(((p - 0.32f) / 0.68f) * Mathf.Pi) * (_swingCrit ? 1.35f : 0.92f);

                offsetPos += _swingDir * lunge;
                if (_swingStyle is "mace" or "axe" or "staff")
                {
                    float hop = MathF.Sin(p * Mathf.Pi) * 0.42f;
                    offsetPos.Y += hop;
                    scaleY *= p < 0.45f ? 1.12f : 0.92f;
                    scaleX *= p < 0.45f ? 0.92f : 1.12f;
                }
                else if (_swingStyle == "dagger" || _swingVerb == "backstab")
                {
                    scaleX *= 1.0f + MathF.Sin(p * Mathf.Pi) * 0.16f;
                }
                else if (_swingStyle == "spell")
                {
                    offsetPos.Y += MathF.Sin(p * Mathf.Pi) * 0.35f;
                    tint = tint.Lerp(new Color(0.65f, 0.88f, 1.35f, 1f), MathF.Sin(p * Mathf.Pi) * 0.55f);
                }
                else
                {
                    scaleX *= 1.0f + MathF.Sin(p * Mathf.Pi) * 0.12f;
                    offsetPos.Y += MathF.Sin(p * Mathf.Pi) * 0.14f;
                }
            }
        }

        // Active defender hit reaction
        if (_hitTimer > 0f)
        {
            _hitTimer = MathF.Max(0f, _hitTimer - dt);
            float p = 1f - (_hitTimer / _hitDuration);
            float env = MathF.Sin(p * Mathf.Pi);

            if (_hitOutcome is "miss" or "dodged")
            {
                offsetPos.X += env * 0.48f;
            }
            else if (_hitOutcome == "glanced")
            {
                offsetPos.X += MathF.Sin(p * Mathf.Pi * 4f) * 0.12f * (1f - p);
                tint = tint.Lerp(new Color(0.75f, 0.90f, 1.0f, 1f), env * 0.45f);
            }
            else
            {
                bool crit = _hitOutcome == "critical";
                float shakeAmp = crit ? 0.32f : (_hitStyle is "mace" or "axe" ? 0.24f : 0.15f);
                offsetPos.X += MathF.Sin(p * Mathf.Pi * 6f) * shakeAmp * (1f - p);
                if (_hitStyle is "mace" or "staff")
                {
                    scaleY *= 1f - env * (crit ? 0.28f : 0.18f);
                    scaleX *= 1f + env * (crit ? 0.26f : 0.16f);
                }
                else
                {
                    scaleY *= 1f + env * 0.08f;
                }
                var flashCol = crit
                    ? new Color(1.6f, 1.15f, 0.35f, 1f)
                    : _hitStyle == "spell"
                        ? new Color(0.65f, 0.95f, 1.6f, 1f)
                        : new Color(1.5f, 0.38f, 0.32f, 1f);
                tint = tint.Lerp(flashCol, env * 0.80f);
            }
        }

        _spriteMat.SetShaderParameter("materialize", _materialize);
        _spriteMat.SetShaderParameter("tint_color", tint);
        _sprite.Scale = new Vector3(scaleX, scaleY, 1.0f);
        _sprite.Position = _baseLocalPos + offsetPos;
    }
}
