using Godot;

namespace MudReimagined.Features.UI;

/// <summary>
/// Reusable pill-rounded, glossy 3-stop liquid-gradient bar for HP, Mana/Kai, and XP
/// in the Obsidian Glass theme (F-048.1), with optional animated damage trail, inverse
/// green heal preview fill-in, and pulsing critical-HP red outline + outer halo glow.
/// </summary>
public partial class GlassyVitalBar : Control
{
    private static Shader? _sharedShader;

    private Panel _criticalHalo = null!;
    private StyleBoxFlat _criticalHaloStyle = null!;
    private ColorRect _surface = null!;
    private ShaderMaterial _mat = null!;
    private Label _overlayLabel = null!;

    private readonly VitalBarAnimator _animator = new();
    private float _criticalIntensity;
    private float _criticalPulseTime;

    private const float MinBarHeightPx = 10f;
    private const float DefaultBarHeightPx = 22f;
    private const int OverlayFontSizePx = 11;

    /// <summary>Top highlight stop of the 3-stop liquid gradient.</summary>
    public Color TopColor { get; set; } = ObsidianGlassTokens.HpLiquidGradient.Top;

    /// <summary>Midtone stop (55%) of the 3-stop liquid gradient.</summary>
    public Color MidColor { get; set; } = ObsidianGlassTokens.HpLiquidGradient.Mid;

    /// <summary>Deep bottom stop of the 3-stop liquid gradient.</summary>
    public Color BottomColor { get; set; } = ObsidianGlassTokens.HpLiquidGradient.Bottom;

    /// <summary>Enables the animated amber damage trail and inverse green heal preview.</summary>
    public bool EnableDamageTrail { get; set; } = false;

    /// <summary>Enables pulsing bright red outline + outer halo glow when at or below critical HP.</summary>
    public bool EnableCriticalGlow { get; set; } = false;

    public override void _Ready()
    {
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        if (CustomMinimumSize.Y < MinBarHeightPx)
            CustomMinimumSize = new Vector2(0, DefaultBarHeightPx);

        // Soft pulsing red outer halo behind the pill when health drops to critical threshold
        _criticalHaloStyle = new StyleBoxFlat
        {
            DrawCenter = false,
            BorderWidthLeft = 2,
            BorderWidthRight = 2,
            BorderWidthTop = 2,
            BorderWidthBottom = 2,
            BorderColor = new Color(1.0f, 0.18f, 0.24f, 0.0f),
            ShadowColor = new Color(0.95f, 0.10f, 0.18f, 0.0f),
            ShadowSize = 14,
            ShadowOffset = Vector2.Zero,
            CornerRadiusTopLeft = 11,
            CornerRadiusTopRight = 11,
            CornerRadiusBottomLeft = 11,
            CornerRadiusBottomRight = 11,
            AntiAliasing = true,
        };
        _criticalHalo = new Panel
        {
            AnchorRight = 1,
            AnchorBottom = 1,
            MouseFilter = MouseFilterEnum.Ignore,
            Visible = false,
        };
        _criticalHalo.AddThemeStyleboxOverride("panel", _criticalHaloStyle);
        AddChild(_criticalHalo);

        _sharedShader ??= GD.Load<Shader>("res://src/features/ui/glass_vital_bar_2d.gdshader");
        _mat = new ShaderMaterial { Shader = _sharedShader };
        ApplyGradientToShader();
        ApplyShaderParams();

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
        _overlayLabel.AddThemeFontSizeOverride("font_size", OverlayFontSizePx);
        _overlayLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        _overlayLabel.AddThemeColorOverride("font_shadow_color", new Color(0f, 0f, 0f, 0.88f));
        _overlayLabel.AddThemeConstantOverride("shadow_offset_x", 1);
        _overlayLabel.AddThemeConstantOverride("shadow_offset_y", 1);
        AddChild(_overlayLabel);
    }

    /// <summary>Updates the vital bar to a 3-stop Obsidian Glass liquid gradient.</summary>
    public void SetGradient(VitalBarGradient gradient)
    {
        TopColor = gradient.Top;
        MidColor = gradient.Mid;
        BottomColor = gradient.Bottom;
        ApplyGradientToShader();
    }

    /// <summary>Updates the vital bar using two colors, automatically interpolating the midtone stop.</summary>
    public void SetColors(Color top, Color bottom)
    {
        TopColor = top;
        MidColor = top.Lerp(bottom, 0.55f);
        BottomColor = bottom;
        ApplyGradientToShader();
    }

    /// <summary>Sets the normalized progress ratio [0..1] and centered overlay text.</summary>
    public void SetProgress(float ratio, string labelText, bool animateTrail = true)
    {
        _animator.SetValue(ratio, animate: EnableDamageTrail && animateTrail);
        _criticalIntensity = EnableCriticalGlow && ObsidianGlassTokens.IsCriticalHp(_animator.TargetRatio)
            ? 1.0f
            : 0.0f;

        if (_overlayLabel is not null) _overlayLabel.Text = labelText;
        UpdateCriticalHaloVisuals();
        ApplyShaderParams();
    }

    public override void _Process(double delta)
    {
        float dt = (float)delta;
        if (_mat is not null && Size.Y > 1f)
        {
            _mat.SetShaderParameter("aspect", MathF.Max(1.5f, Size.X / Size.Y));
        }

        if (EnableDamageTrail && _animator.Tick(dt))
        {
            ApplyShaderParams();
        }

        if (_criticalIntensity > 0.001f)
        {
            _criticalPulseTime += dt;
            UpdateCriticalHaloVisuals();
        }
    }

    private void UpdateCriticalHaloVisuals()
    {
        if (_criticalHalo is null) return;
        bool active = _criticalIntensity > 0.001f;
        _criticalHalo.Visible = active;
        if (!active) return;

        float pulse = 0.72f + 0.28f * MathF.Sin(_criticalPulseTime * 5.2f);
        _criticalHaloStyle.BorderColor = new Color(1.0f, 0.22f, 0.28f, 0.85f * pulse);
        _criticalHaloStyle.ShadowColor = new Color(0.95f, 0.10f, 0.18f, 0.62f * pulse);
        _criticalHaloStyle.ShadowSize = (int)MathF.Round(12f + 5f * pulse);
        _criticalHalo.QueueRedraw();
    }

    private void ApplyGradientToShader()
    {
        if (_mat is null) return;
        _mat.SetShaderParameter("fill_top_color", TopColor);
        _mat.SetShaderParameter("fill_mid_color", MidColor);
        _mat.SetShaderParameter("fill_bottom_color", BottomColor);
    }

    private void ApplyShaderParams()
    {
        if (_mat is null) return;
        _mat.SetShaderParameter("fill_ratio", _animator.FillRatio);
        _mat.SetShaderParameter("trail_ratio", _animator.DamageTrailRatio);
        _mat.SetShaderParameter("heal_ratio", _animator.HealPreviewRatio);
        _mat.SetShaderParameter("critical_intensity", _criticalIntensity);
    }
}
