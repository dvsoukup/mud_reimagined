using Godot;

namespace MudReimagined.Features.UI;

/// <summary>
/// Reusable pill-rounded, glassy vertical-gradient bar for HP, Mana/Kai, and XP
/// in the Character Information panel, with optional 0.5s trailing yellow damage slide.
/// </summary>
public partial class GlassyVitalBar : Control
{
    private static Shader? _sharedShader;

    private ColorRect _surface = null!;
    private ShaderMaterial _mat = null!;
    private Label _overlayLabel = null!;

    private float _fillRatio = 1f;
    private float _trailRatio = 1f;
    private float _trailStartRatio = 1f;
    private float _trailHoldTimer;
    private float _trailSlideTimer;

    private const float TrailHoldSeconds = 0.12f;
    private const float TrailSlideSeconds = 0.50f;

    public Color TopColor { get; set; } = new(0.30f, 0.92f, 0.48f);
    public Color BottomColor { get; set; } = new(0.08f, 0.54f, 0.24f);
    public bool EnableDamageTrail { get; set; } = false;

    public override void _Ready()
    {
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        if (CustomMinimumSize.Y < 10f) CustomMinimumSize = new Vector2(0, 22);

        _sharedShader ??= GD.Load<Shader>("res://src/features/ui/glass_vital_bar_2d.gdshader");
        _mat = new ShaderMaterial { Shader = _sharedShader };
        _mat.SetShaderParameter("fill_top_color", TopColor);
        _mat.SetShaderParameter("fill_bottom_color", BottomColor);
        _mat.SetShaderParameter("fill_ratio", _fillRatio);
        _mat.SetShaderParameter("trail_ratio", _trailRatio);

        _surface = new ColorRect
        {
            AnchorRight = 1,
            AnchorBottom = 1,
            Color = Colors.White,
            Material = _mat,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        AddChild(_surface);

        _overlayLabel = new Label
        {
            AnchorRight = 1,
            AnchorBottom = 1,
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        _overlayLabel.AddThemeFontSizeOverride("font_size", 12);
        _overlayLabel.AddThemeColorOverride("font_color", new Color(1f, 1f, 1f, 0.98f));
        _overlayLabel.AddThemeColorOverride("font_shadow_color", new Color(0f, 0f, 0f, 0.85f));
        _overlayLabel.AddThemeConstantOverride("shadow_offset_x", 1);
        _overlayLabel.AddThemeConstantOverride("shadow_offset_y", 1);
        AddChild(_overlayLabel);
    }

    public void SetColors(Color top, Color bottom)
    {
        TopColor = top;
        BottomColor = bottom;
        if (_mat is not null)
        {
            _mat.SetShaderParameter("fill_top_color", top);
            _mat.SetShaderParameter("fill_bottom_color", bottom);
        }
    }

    public void SetProgress(float ratio, string labelText, bool animateTrail = true)
    {
        float clamped = Mathf.Clamp(ratio, 0f, 1f);
        if (EnableDamageTrail && animateTrail && clamped < _fillRatio)
        {
            _trailRatio = MathF.Max(_trailRatio, _fillRatio);
            _trailStartRatio = _trailRatio;
            _fillRatio = clamped;
            _trailHoldTimer = TrailHoldSeconds;
            _trailSlideTimer = TrailSlideSeconds;
        }
        else
        {
            _fillRatio = clamped;
            if (!EnableDamageTrail || !animateTrail || _trailRatio < clamped)
            {
                _trailRatio = clamped;
                _trailStartRatio = clamped;
                _trailHoldTimer = 0f;
                _trailSlideTimer = 0f;
            }
        }

        if (_overlayLabel is not null) _overlayLabel.Text = labelText;
        ApplyShaderParams();
    }

    public override void _Process(double delta)
    {
        float dt = (float)delta;
        if (_mat is not null && Size.Y > 1f)
        {
            _mat.SetShaderParameter("aspect", MathF.Max(1.5f, Size.X / Size.Y));
        }

        if (EnableDamageTrail && _trailRatio > _fillRatio + 0.001f)
        {
            if (_trailHoldTimer > 0f)
            {
                _trailHoldTimer = MathF.Max(0f, _trailHoldTimer - dt);
            }
            else if (_trailSlideTimer > 0f)
            {
                _trailSlideTimer = MathF.Max(0f, _trailSlideTimer - dt);
                float t = 1f - (_trailSlideTimer / TrailSlideSeconds);
                float eased = 1f - MathF.Pow(1f - t, 3f);
                _trailRatio = Mathf.Lerp(_trailStartRatio, _fillRatio, eased);
                ApplyShaderParams();
            }
            else
            {
                _trailRatio = _fillRatio;
                ApplyShaderParams();
            }
        }
    }

    private void ApplyShaderParams()
    {
        if (_mat is null) return;
        _mat.SetShaderParameter("fill_ratio", _fillRatio);
        _mat.SetShaderParameter("trail_ratio", _trailRatio);
    }
}
