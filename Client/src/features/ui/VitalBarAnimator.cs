using Godot;

namespace MudReimagined.Features.UI;

/// <summary>
/// Shared animation state machine for HP bars (both 2D Character pane and 3D overhead bars).
/// - On damage (target decreases): main fill drops immediately while an amber damage trail holds
///   briefly and slides down smoothly to the new value.
/// - On heal (target increases): inverse behavior — a green heal preview jumps immediately up to
///   the new target while the main fill holds briefly and smoothly animates up to fill it in.
/// </summary>
public sealed class VitalBarAnimator
{
    public const float DefaultHoldSeconds = 0.12f;
    public const float DefaultSlideSeconds = 0.50f;
    private const float Epsilon = 0.0001f;

    private enum Mode
    {
        None,
        Damage,
        Heal,
    }

    private readonly float _holdSeconds;
    private readonly float _slideSeconds;

    private Mode _mode = Mode.None;
    private float _startRatio = 1f;
    private float _holdTimer;
    private float _slideTimer;

    public float TargetRatio { get; private set; } = 1f;
    public float FillRatio { get; private set; } = 1f;
    public float DamageTrailRatio { get; private set; } = 1f;
    public float HealPreviewRatio { get; private set; } = 1f;

    public bool IsAnimating => _mode != Mode.None;
    public bool IsHealing => _mode == Mode.Heal;
    public bool IsDamaging => _mode == Mode.Damage;

    public VitalBarAnimator(
        float holdSeconds = DefaultHoldSeconds,
        float slideSeconds = DefaultSlideSeconds)
    {
        _holdSeconds = MathF.Max(0f, holdSeconds);
        _slideSeconds = MathF.Max(0.01f, slideSeconds);
    }

    public void SetValue(float ratio, bool animate)
    {
        float clamped = Mathf.Clamp(ratio, 0f, 1f);
        if (!animate)
        {
            TargetRatio = clamped;
            FillRatio = clamped;
            DamageTrailRatio = clamped;
            HealPreviewRatio = clamped;
            _startRatio = clamped;
            _holdTimer = 0f;
            _slideTimer = 0f;
            _mode = Mode.None;
            return;
        }

        // Ignore duplicate server state updates with the same logical ratio so
        // in-progress heal or damage animations are never restarted.
        if (MathF.Abs(clamped - TargetRatio) <= Epsilon)
            return;

        if (clamped < TargetRatio)
        {
            // Damage: keep amber trail at the highest visible point, drop main fill immediately.
            DamageTrailRatio = MathF.Max(DamageTrailRatio, FillRatio);
            TargetRatio = clamped;
            FillRatio = clamped;
            HealPreviewRatio = clamped;
            _startRatio = DamageTrailRatio;
            _holdTimer = _holdSeconds;
            _slideTimer = _slideSeconds;
            _mode = DamageTrailRatio > FillRatio + Epsilon ? Mode.Damage : Mode.None;
        }
        else
        {
            // Heal (inverse): green preview jumps immediately to new target, main fill slides up.
            TargetRatio = clamped;
            HealPreviewRatio = clamped;
            DamageTrailRatio = FillRatio;
            _startRatio = FillRatio;
            _holdTimer = _holdSeconds;
            _slideTimer = _slideSeconds;
            _mode = HealPreviewRatio > FillRatio + Epsilon ? Mode.Heal : Mode.None;
        }
    }

    public bool Tick(float dt)
    {
        if (_mode == Mode.None || dt <= 0f)
            return false;

        if (_holdTimer > 0f)
        {
            _holdTimer = MathF.Max(0f, _holdTimer - dt);
            return false;
        }

        if (_slideTimer > 0f)
        {
            _slideTimer = MathF.Max(0f, _slideTimer - dt);
            float t = 1f - (_slideTimer / _slideSeconds);
            float eased = 1f - MathF.Pow(1f - t, 3f); // smooth cubic ease-out

            if (_mode == Mode.Damage)
            {
                DamageTrailRatio = Mathf.Lerp(_startRatio, TargetRatio, eased);
            }
            else if (_mode == Mode.Heal)
            {
                FillRatio = Mathf.Lerp(_startRatio, TargetRatio, eased);
                DamageTrailRatio = FillRatio;
            }

            if (_slideTimer <= 0f)
            {
                FinishAnimation();
            }
            return true;
        }

        FinishAnimation();
        return true;
    }

    private void FinishAnimation()
    {
        FillRatio = TargetRatio;
        DamageTrailRatio = TargetRatio;
        HealPreviewRatio = TargetRatio;
        _mode = Mode.None;
    }
}
