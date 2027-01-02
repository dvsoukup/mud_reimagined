using Godot;

namespace MudReimagined.Features.UI;

/// <summary>
/// Abstraction for creating themed UI styles, connected tab styles, and floating pane decorations.
/// Supports instant live theme switching across all mounted panels and controls.
/// </summary>
public interface IObsidianGlassTheme
{
    /// <summary>Currently active visual theme preset.</summary>
    UiThemePreset ActivePreset { get; }

    /// <summary>Resolved palette tokens for <see cref="ActivePreset"/>.</summary>
    UiThemePalette ActivePalette { get; }

    /// <summary>Raised immediately after <see cref="SetTheme"/> switches the active theme.</summary>
    event Action<UiThemePreset>? ThemeChanged;

    /// <summary>Switches the active theme and immediately refreshes all live themed controls.</summary>
    void SetTheme(UiThemePreset preset);

    /// <summary>Creates a Floating Pane StyleBoxFlat with rounded corners and ambient drop shadow.</summary>
    StyleBoxFlat CreateFloatingPaneStyle(
        ObsidianSpecularAccent accent = ObsidianSpecularAccent.Cyan,
        int contentMarginH = ObsidianGlassTokens.PanePaddingHorizontalPx,
        int contentMarginV = ObsidianGlassTokens.PanePaddingVerticalPx,
        int cornerRadius = -1,
        bool transparentFillForShader = true);

    /// <summary>Creates a recessed inset StyleBoxFlat for inputs, cards, and map canvas.</summary>
    StyleBoxFlat CreateInsetCardStyle(
        bool focused = false,
        int cornerRadius = -1,
        int padH = 8,
        int padV = 6);

    /// <summary>Creates a styled button StyleBoxFlat for normal, hover, pressed, or active states.</summary>
    StyleBoxFlat CreateButtonStyle(bool active = false, bool hovered = false, int cornerRadius = -1);

    /// <summary>Creates a connected folder-style tab StyleBoxFlat (flat bottom, top accent when active).</summary>
    StyleBoxFlat CreateTabStyle(bool active = false, bool hovered = false, bool isUpperRow = false);

    /// <summary>Creates a floating overlay pill StyleBoxFlat for HUD elements over the 3D world viewport.</summary>
    StyleBoxFlat CreateWorldOverlayPillStyle(int cornerRadius = ObsidianGlassTokens.PillCornerRadiusPx);

    /// <summary>
    /// Applies themed floating pane styling and edge-to-edge shader backdrop to a
    /// PanelContainer, returning a padded MarginContainer host for the panel's inner content.
    /// </summary>
    MarginContainer ApplyFloatingPane(
        PanelContainer panel,
        ObsidianSpecularAccent accent = ObsidianSpecularAccent.Cyan,
        float headerHeightPx = ObsidianGlassTokens.PaneHeaderHeightPx,
        int contentMarginH = ObsidianGlassTokens.PanePaddingHorizontalPx,
        int contentMarginV = ObsidianGlassTokens.PanePaddingVerticalPx,
        int cornerRadius = -1);

    /// <summary>Applies active theme styling to a LineEdit input control.</summary>
    void StyleLineEdit(LineEdit input);

    /// <summary>Applies active theme styling to a Button (primary/active or standard).</summary>
    void StyleButton(Button button, bool primary = false);

    /// <summary>Applies connected folder-tab styling to a tab Button.</summary>
    void StyleTabButton(Button tab, bool active = false, bool isUpperRow = false);

    /// <summary>Applies connected content-card styling directly beneath a folder-style tab bar.</summary>
    void StyleTabContentCard(PanelContainer card, int padH = 10, int padV = 10);

    /// <summary>Applies active theme styling to an OptionButton dropdown and its expanded PopupMenu.</summary>
    void StyleOptionButton(OptionButton option);

    /// <summary>Applies active theme styling to a MenuButton and its expanded PopupMenu.</summary>
    void StyleMenuButton(MenuButton button);

    /// <summary>Applies active theme styling to any PopupMenu dropdown.</summary>
    void StylePopupMenu(PopupMenu popup);

    /// <summary>Creates a root Godot Theme applying dropdown, popup, and control styles globally.</summary>
    Theme CreateGlobalTheme();

    /// <summary>Creates a subtle themed horizontal divider line.</summary>
    HSeparator CreateDivider();

    /// <summary>Creates a styled pane header bar with uppercase title and optional right-side badge.</summary>
    HBoxContainer CreatePaneHeader(string title, out Label? rightBadge, string? rightBadgeText = null, ObsidianSpecularAccent accent = ObsidianSpecularAccent.Cyan);

    /// <summary>Registers the outer stage background ColorRect so it updates live on theme change.</summary>
    void RegisterStageBackground(ColorRect bgRect);

    /// <summary>Registers a root Control whose Godot <see cref="Theme"/> is refreshed on theme change.</summary>
    void RegisterThemedRoot(Control root);

    /// <summary>Registers the 3D World viewport frame, clip mask, and border overlay for live restyling.</summary>
    void RegisterWorldFrame(PanelContainer frame, PanelContainer clip, Panel borderOverlay);
}

/// <summary>
/// Renders the themed pane vertical gradient and specular top-edge rim highlight
/// behind a PanelContainer's children, automatically keeping shader panel_size and palette synced.
/// </summary>
public partial class ObsidianGlassBackdrop : ColorRect
{
    private static Shader? _sharedPaneShader;
    private ShaderMaterial _material = null!;

    private readonly ObsidianSpecularAccent _accent;
    private readonly int _customCornerRadiusPx;
    private readonly float _headerHeightPx;
    private readonly IObsidianGlassTheme? _theme;
    private readonly UiThemePalette? _staticPalette;

    public ObsidianGlassBackdrop() : this(ObsidianGlassStyleFactory.Default, ObsidianSpecularAccent.Cyan, -1, ObsidianGlassTokens.PaneHeaderHeightPx)
    {
    }

    public ObsidianGlassBackdrop(ObsidianSpecularAccent accent, float cornerRadiusPx, float headerHeightPx)
        : this(ObsidianGlassStyleFactory.Default, accent, (int)cornerRadiusPx, headerHeightPx)
    {
    }

    public ObsidianGlassBackdrop(IObsidianGlassTheme theme, ObsidianSpecularAccent accent, int customCornerRadiusPx, float headerHeightPx)
    {
        _theme = theme;
        _accent = accent;
        _customCornerRadiusPx = customCornerRadiusPx;
        _headerHeightPx = headerHeightPx;
    }

    /// <summary>Creates a static material preview backdrop locked to a specific theme palette.</summary>
    public ObsidianGlassBackdrop(UiThemePalette staticPreviewPalette, int customCornerRadiusPx = -1, float headerHeightPx = 0f)
    {
        _staticPalette = staticPreviewPalette;
        _accent = ObsidianSpecularAccent.Cyan;
        _customCornerRadiusPx = customCornerRadiusPx;
        _headerHeightPx = headerHeightPx;
    }

    public override void _Ready()
    {
        SetAnchorsPreset(LayoutPreset.FullRect);
        MouseFilter = MouseFilterEnum.Ignore;
        ShowBehindParent = false;
        Color = Colors.White;

        _sharedPaneShader ??= GD.Load<Shader>("res://src/features/ui/obsidian_glass_pane.gdshader");
        _material = new ShaderMaterial { Shader = _sharedPaneShader };
        ApplyPalette(_staticPalette ?? _theme!.ActivePalette);

        Material = _material;
        Resized += SyncPanelSize;
        if (_theme is not null)
        {
            _theme.ThemeChanged += OnThemeChanged;
        }
        CallDeferred(nameof(SyncPanelSize));
    }

    public override void _ExitTree()
    {
        if (_theme is not null)
        {
            _theme.ThemeChanged -= OnThemeChanged;
        }
    }

    private void OnThemeChanged(UiThemePreset _)
    {
        if (!IsInstanceValid(this) || _material is null || _theme is null) return;
        ApplyPalette(_theme.ActivePalette);
    }

    public void ApplyPalette(UiThemePalette palette)
    {
        if (_material is null) return;
        float radius = _customCornerRadiusPx >= 0 ? _customCornerRadiusPx : palette.PaneCornerRadiusPx;
        _material.SetShaderParameter("corner_radius_px", radius);
        _material.SetShaderParameter("border_width_px", (float)palette.PaneBorderWidthPx);
        _material.SetShaderParameter("header_height_px", _headerHeightPx);
        _material.SetShaderParameter("material_style", (int)palette.Preset);
        _material.SetShaderParameter("top_color", palette.PaneBgTop);
        _material.SetShaderParameter("bottom_color", palette.PaneBgBottom);
        _material.SetShaderParameter("border_color", palette.BorderFor(_accent));
        _material.SetShaderParameter("specular_rim_color", palette.SpecularRimFor(_accent));
        _material.SetShaderParameter("header_tint", palette.PaneHeaderBgTop);
    }

    private void SyncPanelSize()
    {
        if (_material is null) return;
        var sz = Size;
        if (sz.X > 1f && sz.Y > 1f)
        {
            _material.SetShaderParameter("panel_size", sz);
        }
    }
}

/// <summary>
/// Default implementation of <see cref="IObsidianGlassTheme"/> producing consistent themed
/// StyleBoxes, shader backdrops, connected tabs, and live theme restyling across all client panes.
/// </summary>
public sealed class ObsidianGlassStyleFactory : IObsidianGlassTheme
{
    /// <summary>Shared default instance used across DI and standalone Godot controls so theme switches stay unified.</summary>
    public static IObsidianGlassTheme Default { get; } = new ObsidianGlassStyleFactory();

    private static readonly Dictionary<UiThemePreset, Theme> GlobalThemeCache = new();

    private UiThemePreset _activePreset = UiThemePreset.ObsidianGlass;
    private UiThemePalette _palette = UiThemeCatalog.ObsidianGlass;

    private readonly List<(PanelContainer Panel, ObsidianSpecularAccent Accent, int CustomCornerRadius)> _floatingPanes = new();
    private readonly List<(Button Button, bool Primary)> _buttons = new();
    private readonly List<(Button Tab, bool Active, bool IsUpperRow)> _tabButtons = new();
    private readonly List<(PanelContainer Card, int PadH, int PadV)> _tabContentCards = new();
    private readonly List<LineEdit> _lineEdits = new();
    private readonly List<OptionButton> _optionButtons = new();
    private readonly List<MenuButton> _menuButtons = new();
    private readonly List<PopupMenu> _popupMenus = new();
    private readonly List<HSeparator> _dividers = new();
    private readonly List<(ColorRect Dot, Label Title, Label? Badge, ObsidianSpecularAccent Accent)> _headers = new();
    private readonly List<ColorRect> _stageBackgrounds = new();
    private readonly List<Control> _themedRoots = new();
    private readonly List<(PanelContainer Frame, PanelContainer Clip, Panel BorderOverlay)> _worldFrames = new();

    /// <inheritdoc />
    public UiThemePreset ActivePreset => _activePreset;

    /// <inheritdoc />
    public UiThemePalette ActivePalette => _palette;

    /// <inheritdoc />
    public event Action<UiThemePreset>? ThemeChanged;

    /// <inheritdoc />
    public void SetTheme(UiThemePreset preset)
    {
        if (preset == _activePreset) return;
        _activePreset = preset;
        _palette = UiThemeCatalog.Get(preset);
        RefreshAllLiveControls();
        ThemeChanged?.Invoke(_activePreset);
    }

    /// <inheritdoc />
    public StyleBoxFlat CreateFloatingPaneStyle(
        ObsidianSpecularAccent accent = ObsidianSpecularAccent.Cyan,
        int contentMarginH = ObsidianGlassTokens.PanePaddingHorizontalPx,
        int contentMarginV = ObsidianGlassTokens.PanePaddingVerticalPx,
        int cornerRadius = -1,
        bool transparentFillForShader = true)
    {
        int r = cornerRadius >= 0 ? cornerRadius : _palette.PaneCornerRadiusPx;
        int bw = transparentFillForShader ? 0 : _palette.PaneBorderWidthPx;
        return new StyleBoxFlat
        {
            BgColor = transparentFillForShader ? new Color(0f, 0f, 0f, 0.005f) : _palette.PaneBgFallback,
            BorderColor = _palette.BorderFor(accent),
            BorderWidthTop = bw,
            BorderWidthBottom = bw,
            BorderWidthLeft = bw,
            BorderWidthRight = bw,
            CornerRadiusTopLeft = r,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = r,
            CornerRadiusBottomRight = r,
            ShadowColor = _palette.PaneShadowColor,
            ShadowSize = _palette.PaneShadowSizePx,
            ShadowOffset = new Vector2(0, _palette.PaneShadowOffsetYPx),
            ContentMarginLeft = contentMarginH,
            ContentMarginRight = contentMarginH,
            ContentMarginTop = contentMarginV,
            ContentMarginBottom = contentMarginV,
            AntiAliasing = true,
            AntiAliasingSize = 1.0f,
        };
    }

    /// <inheritdoc />
    public StyleBoxFlat CreateInsetCardStyle(
        bool focused = false,
        int cornerRadius = -1,
        int padH = 8,
        int padV = 6)
    {
        int r = cornerRadius >= 0 ? cornerRadius : _palette.ControlCornerRadiusPx;
        return new StyleBoxFlat
        {
            BgColor = focused ? _palette.InputFocusBg : _palette.InputBg,
            BorderColor = focused ? _palette.TabActiveBorder : _palette.PaneBorder,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            CornerRadiusTopLeft = r,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = r,
            CornerRadiusBottomRight = r,
            ContentMarginLeft = padH,
            ContentMarginRight = padH,
            ContentMarginTop = padV,
            ContentMarginBottom = padV,
            AntiAliasing = true,
        };
    }

    /// <inheritdoc />
    public StyleBoxFlat CreateButtonStyle(
        bool active = false,
        bool hovered = false,
        int cornerRadius = -1)
    {
        int r = cornerRadius >= 0 ? cornerRadius : _palette.ControlCornerRadiusPx;
        Color bg = active
            ? (hovered ? _palette.ButtonPressedBg : _palette.TabActiveBg)
            : (hovered ? _palette.ButtonHoverBg : _palette.ButtonBg);

        Color border = (active || hovered)
            ? _palette.TabActiveBorder
            : _palette.PaneBorder;

        return new StyleBoxFlat
        {
            BgColor = bg,
            BorderColor = border,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            CornerRadiusTopLeft = r,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = r,
            CornerRadiusBottomRight = r,
            ContentMarginLeft = 10,
            ContentMarginRight = 10,
            ContentMarginTop = 4,
            ContentMarginBottom = 4,
            AntiAliasing = true,
        };
    }

    private Color ResolveConnectedTabBg()
    {
        var baseCol = new Color(_palette.InputBg.R, _palette.InputBg.G, _palette.InputBg.B, 1.0f);
        var tintCol = new Color(_palette.TabActiveBg.R, _palette.TabActiveBg.G, _palette.TabActiveBg.B, 1.0f);
        float blend = Math.Clamp(_palette.TabActiveBg.A * 0.45f, 0.08f, 0.35f);
        return baseCol.Lerp(tintCol, blend);
    }

    /// <inheritdoc />
    public StyleBoxFlat CreateTabStyle(bool active = false, bool hovered = false, bool isUpperRow = false)
    {
        int r = Math.Max(0, _palette.ControlCornerRadiusPx);
        Color bg = active
            ? ResolveConnectedTabBg()
            : (hovered ? _palette.ButtonHoverBg : _palette.TabInactiveBg);

        Color border = active
            ? _palette.TabActiveBorder
            : (hovered ? _palette.TabActiveBorder : _palette.PaneBorder);

        return new StyleBoxFlat
        {
            BgColor = bg,
            BorderColor = border,
            BorderWidthTop = active ? 2 : 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthBottom = isUpperRow ? 1 : 0,
            ExpandMarginBottom = active && !isUpperRow ? 2 : 0,
            CornerRadiusTopLeft = r,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = 0,
            CornerRadiusBottomRight = 0,
            ContentMarginLeft = 10,
            ContentMarginRight = 10,
            ContentMarginTop = isUpperRow ? 6 : (active ? 5 : 4),
            ContentMarginBottom = isUpperRow ? 5 : (active ? 6 : 4),
            AntiAliasing = true,
        };
    }

    private StyleBoxFlat CreateTabContentCardStyle(int padH, int padV)
    {
        int r = Math.Max(0, _palette.ControlCornerRadiusPx);
        return new StyleBoxFlat
        {
            BgColor = ResolveConnectedTabBg(),
            BorderColor = _palette.TabActiveBorder,
            BorderWidthTop = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 0,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = r,
            CornerRadiusBottomRight = r,
            ContentMarginLeft = padH,
            ContentMarginRight = padH,
            ContentMarginTop = padV,
            ContentMarginBottom = padV,
            AntiAliasing = true,
        };
    }

    /// <inheritdoc />
    public StyleBoxFlat CreateWorldOverlayPillStyle(int cornerRadius = ObsidianGlassTokens.PillCornerRadiusPx)
    {
        int r = _palette.PaneCornerRadiusPx <= 4 ? _palette.PaneCornerRadiusPx : cornerRadius;
        return new StyleBoxFlat
        {
            BgColor = _palette.WorldOverlayBg,
            BorderColor = _palette.PaneBorder,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            CornerRadiusTopLeft = r,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = r,
            CornerRadiusBottomRight = r,
            ShadowColor = _palette.PaneShadowColor,
            ShadowSize = Math.Min(10, _palette.PaneShadowSizePx),
            ShadowOffset = new Vector2(0, 3),
            ContentMarginLeft = 12,
            ContentMarginRight = 12,
            ContentMarginTop = 6,
            ContentMarginBottom = 6,
            AntiAliasing = true,
        };
    }

    /// <inheritdoc />
    public MarginContainer ApplyFloatingPane(
        PanelContainer panel,
        ObsidianSpecularAccent accent = ObsidianSpecularAccent.Cyan,
        float headerHeightPx = ObsidianGlassTokens.PaneHeaderHeightPx,
        int contentMarginH = ObsidianGlassTokens.PanePaddingHorizontalPx,
        int contentMarginV = ObsidianGlassTokens.PanePaddingVerticalPx,
        int cornerRadius = -1)
    {
        var style = CreateFloatingPaneStyle(accent, contentMarginH: 0, contentMarginV: 0, cornerRadius: cornerRadius);
        panel.AddThemeStyleboxOverride("panel", style);
        TrackFloatingPane(panel, accent, cornerRadius);

        var backdrop = new ObsidianGlassBackdrop(this, accent, cornerRadius, headerHeightPx)
        {
            Name = "ObsidianGlassBackdrop",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
        };
        panel.AddChild(backdrop);

        var contentHost = new MarginContainer
        {
            Name = "ObsidianGlassContent",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
        };
        contentHost.AddThemeConstantOverride("margin_left", contentMarginH);
        contentHost.AddThemeConstantOverride("margin_right", contentMarginH);
        contentHost.AddThemeConstantOverride("margin_top", contentMarginV);
        contentHost.AddThemeConstantOverride("margin_bottom", contentMarginV);
        panel.AddChild(contentHost);

        return contentHost;
    }

    /// <inheritdoc />
    public void StyleLineEdit(LineEdit input)
    {
        ApplyLineEditStyle(input);
        if (!_lineEdits.Contains(input)) _lineEdits.Add(input);
    }

    /// <inheritdoc />
    public void StyleButton(Button button, bool primary = false)
    {
        ApplyButtonStyle(button, primary);
        TrackButton(button, primary);
    }

    /// <inheritdoc />
    public void StyleTabButton(Button tab, bool active = false, bool isUpperRow = false)
    {
        ApplyTabButtonStyle(tab, active, isUpperRow);
        TrackTabButton(tab, active, isUpperRow);
    }

    /// <inheritdoc />
    public void StyleTabContentCard(PanelContainer card, int padH = 10, int padV = 10)
    {
        card.AddThemeStyleboxOverride("panel", CreateTabContentCardStyle(padH, padV));
        int idx = _tabContentCards.FindIndex(c => c.Card == card);
        if (idx >= 0) _tabContentCards[idx] = (card, padH, padV);
        else _tabContentCards.Add((card, padH, padV));
    }

    /// <inheritdoc />
    public void StyleOptionButton(OptionButton option)
    {
        ApplyButtonStyle(option, primary: false);
        option.AddThemeConstantOverride("arrow_margin", 6);
        if (!_optionButtons.Contains(option)) _optionButtons.Add(option);
        var popup = option.GetPopup();
        if (popup is not null)
        {
            StylePopupMenu(popup);
        }
    }

    /// <inheritdoc />
    public void StyleMenuButton(MenuButton button)
    {
        ApplyButtonStyle(button, primary: false);
        if (!_menuButtons.Contains(button)) _menuButtons.Add(button);
        var popup = button.GetPopup();
        if (popup is not null)
        {
            StylePopupMenu(popup);
        }
    }

    /// <inheritdoc />
    public void StylePopupMenu(PopupMenu popup)
    {
        ApplyPopupMenuStyle(popup);
        if (!_popupMenus.Contains(popup)) _popupMenus.Add(popup);

        foreach (Node child in popup.GetChildren())
        {
            if (child is PopupMenu subMenu)
            {
                StylePopupMenu(subMenu);
            }
        }
    }

    /// <inheritdoc />
    public Theme CreateGlobalTheme()
    {
        if (GlobalThemeCache.TryGetValue(_activePreset, out var cached) && GodotObject.IsInstanceValid(cached))
        {
            return cached;
        }

        var theme = new Theme();

        var popupPanel = CreatePopupPanelStyle();
        var popupHover = CreatePopupHoverStyle();
        var popupSep = new StyleBoxLine
        {
            Color = _palette.DividerColor,
            Thickness = 1,
            GrowBegin = -4,
            GrowEnd = -4,
        };

        theme.SetStylebox("panel", "PopupMenu", popupPanel);
        theme.SetStylebox("hover", "PopupMenu", popupHover);
        theme.SetStylebox("separator", "PopupMenu", popupSep);
        theme.SetStylebox("labeled_separator_left", "PopupMenu", popupSep);
        theme.SetStylebox("labeled_separator_right", "PopupMenu", popupSep);
        theme.SetColor("font_color", "PopupMenu", _palette.TextMain);
        theme.SetColor("font_hover_color", "PopupMenu", _palette.IsLightSurface ? _palette.TextMain : _palette.TextOnActive);
        theme.SetColor("font_disabled_color", "PopupMenu", _palette.TextDim);
        theme.SetColor("font_separator_color", "PopupMenu", _palette.AccentPrimary);
        theme.SetConstant("v_separation", "PopupMenu", 6);
        theme.SetConstant("h_separation", "PopupMenu", 8);
        theme.SetFontSize("font_size", "PopupMenu", 12);

        var btnNormal = CreateButtonStyle(active: false, hovered: false);
        var btnHover = CreateButtonStyle(active: false, hovered: true);
        var btnPressed = CreateButtonStyle(active: true, hovered: true);
        var btnDisabled = CreateButtonStyle(active: false, hovered: false);
        btnDisabled.BgColor = new Color(btnDisabled.BgColor.R, btnDisabled.BgColor.G, btnDisabled.BgColor.B, btnDisabled.BgColor.A * 0.55f);
        var btnFocus = CreateFocusRingStyle(padH: 10, padV: 4);

        foreach (string typeName in new[] { "OptionButton", "MenuButton", "Button" })
        {
            theme.SetStylebox("normal", typeName, btnNormal);
            theme.SetStylebox("hover", typeName, btnHover);
            theme.SetStylebox("pressed", typeName, btnPressed);
            theme.SetStylebox("hover_pressed", typeName, btnPressed);
            theme.SetStylebox("disabled", typeName, btnDisabled);
            theme.SetStylebox("focus", typeName, btnFocus);
            theme.SetColor("font_color", typeName, _palette.TextMain);
            theme.SetColor("font_hover_color", typeName, _palette.IsLightSurface ? _palette.TextMain : _palette.TextOnActive);
            theme.SetColor("font_pressed_color", typeName, _palette.TextOnActive);
            theme.SetColor("font_hover_pressed_color", typeName, _palette.TextOnActive);
            theme.SetColor("font_disabled_color", typeName, _palette.TextDim);
            theme.SetConstant("h_separation", typeName, 6);
        }

        // CheckBox & CheckButton inherit from Button in Godot 4: give them dedicated, uniform
        // StyleBoxes across every state (normal/hover/pressed/hover_pressed/disabled/focus)
        // with identical margins so clicking or hovering never shifts text into the icon.
        var checkIdle = CreateCheckControlStyle(hovered: false);
        var checkHover = CreateCheckControlStyle(hovered: true);
        var checkFocus = new StyleBoxEmpty
        {
            ContentMarginLeft = 4,
            ContentMarginRight = 6,
            ContentMarginTop = 3,
            ContentMarginBottom = 3,
        };
        foreach (string checkType in new[] { "CheckBox", "CheckButton" })
        {
            theme.SetStylebox("normal", checkType, checkIdle);
            theme.SetStylebox("hover", checkType, checkHover);
            theme.SetStylebox("pressed", checkType, checkIdle);
            theme.SetStylebox("hover_pressed", checkType, checkHover);
            theme.SetStylebox("disabled", checkType, checkIdle);
            theme.SetStylebox("focus", checkType, checkFocus);
            theme.SetColor("font_color", checkType, _palette.TextMain);
            theme.SetColor("font_hover_color", checkType, _palette.TextMain);
            theme.SetColor("font_pressed_color", checkType, _palette.TextMain);
            theme.SetColor("font_hover_pressed_color", checkType, _palette.TextMain);
            theme.SetColor("font_focus_color", checkType, _palette.TextMain);
            theme.SetColor("font_disabled_color", checkType, _palette.TextDim);
            theme.SetConstant("h_separation", checkType, 6);
        }

        // Consistent LineEdit styling globally (covers standalone LineEdits and SpinBox inner LineEdits)
        var lineNormal = CreateInsetCardStyle(focused: false, padH: 10, padV: 5);
        var lineReadOnly = CreateInsetCardStyle(focused: false, padH: 10, padV: 5);
        lineReadOnly.BgColor = new Color(lineReadOnly.BgColor.R, lineReadOnly.BgColor.G, lineReadOnly.BgColor.B, lineReadOnly.BgColor.A * 0.65f);
        var lineFocus = CreateFocusRingStyle(padH: 10, padV: 5);
        theme.SetStylebox("normal", "LineEdit", lineNormal);
        theme.SetStylebox("read_only", "LineEdit", lineReadOnly);
        theme.SetStylebox("focus", "LineEdit", lineFocus);
        theme.SetColor("font_color", "LineEdit", _palette.TextMain);
        theme.SetColor("font_placeholder_color", "LineEdit", _palette.TextDim);
        theme.SetColor("font_uneditable_color", "LineEdit", _palette.TextDim);
        theme.SetColor("caret_color", "LineEdit", _palette.AccentPrimary);

        theme.SetColor("font_color", "Label", _palette.TextMain);
        theme.SetColor("default_color", "RichTextLabel", _palette.TextMain);
        theme.SetStylebox("focus", "RichTextLabel", new StyleBoxEmpty());

        // Opaque themed hover tooltips (TooltipPanel + TooltipLabel)
        var tooltipPanel = new StyleBoxFlat
        {
            BgColor = new Color(_palette.PopupBg.R, _palette.PopupBg.G, _palette.PopupBg.B, 0.97f),
            BorderColor = _palette.TabActiveBorder,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            CornerRadiusTopLeft = Math.Min(8, _palette.PaneCornerRadiusPx),
            CornerRadiusTopRight = Math.Min(8, _palette.PaneCornerRadiusPx),
            CornerRadiusBottomLeft = Math.Min(8, _palette.PaneCornerRadiusPx),
            CornerRadiusBottomRight = Math.Min(8, _palette.PaneCornerRadiusPx),
            ShadowColor = _palette.PaneShadowColor,
            ShadowSize = Math.Min(12, _palette.PaneShadowSizePx),
            ShadowOffset = new Vector2(0, 4),
            ContentMarginLeft = 10,
            ContentMarginRight = 10,
            ContentMarginTop = 7,
            ContentMarginBottom = 7,
            AntiAliasing = true,
        };
        theme.SetStylebox("panel", "TooltipPanel", tooltipPanel);
        theme.SetColor("font_color", "TooltipLabel", _palette.TextMain);
        theme.SetColor("font_shadow_color", "TooltipLabel", new Color(0f, 0f, 0f, 0f));
        theme.SetFontSize("font_size", "TooltipLabel", 12);

        GlobalThemeCache[_activePreset] = theme;
        return theme;
    }

    /// <inheritdoc />
    public HSeparator CreateDivider()
    {
        var sep = new HSeparator();
        ApplyDividerStyle(sep);
        _dividers.Add(sep);
        return sep;
    }

    /// <inheritdoc />
    public HBoxContainer CreatePaneHeader(
        string title,
        out Label? rightBadge,
        string? rightBadgeText = null,
        ObsidianSpecularAccent accent = ObsidianSpecularAccent.Cyan)
    {
        var row = new HBoxContainer
        {
            Name = "PaneHeaderRow",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, ObsidianGlassTokens.PaneHeaderHeightPx - 8),
        };
        row.AddThemeConstantOverride("separation", 6);

        var accentDot = new ColorRect
        {
            CustomMinimumSize = new Vector2(6, 6),
            SizeFlagsVertical = Control.SizeFlags.ShrinkCenter,
            Color = _palette.AccentDotFor(accent),
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        row.AddChild(accentDot);

        var titleLbl = new Label
        {
            Text = title,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            VerticalAlignment = VerticalAlignment.Center,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        titleLbl.AddThemeFontSizeOverride("font_size", 11);
        titleLbl.AddThemeColorOverride("font_color", _palette.TextMain);
        row.AddChild(titleLbl);

        if (rightBadgeText is not null)
        {
            rightBadge = new Label
            {
                Text = rightBadgeText,
                VerticalAlignment = VerticalAlignment.Center,
                MouseFilter = Control.MouseFilterEnum.Ignore,
            };
            rightBadge.AddThemeFontSizeOverride("font_size", 11);
            rightBadge.AddThemeColorOverride("font_color", _palette.TextDim);
            row.AddChild(rightBadge);
        }
        else
        {
            rightBadge = null;
        }

        _headers.Add((accentDot, titleLbl, rightBadge, accent));
        return row;
    }

    /// <inheritdoc />
    public void RegisterStageBackground(ColorRect bgRect)
    {
        bgRect.Color = _palette.StageBg;
        if (!_stageBackgrounds.Contains(bgRect)) _stageBackgrounds.Add(bgRect);
    }

    /// <inheritdoc />
    public void RegisterThemedRoot(Control root)
    {
        root.Theme = CreateGlobalTheme();
        if (!_themedRoots.Contains(root)) _themedRoots.Add(root);
    }

    /// <inheritdoc />
    public void RegisterWorldFrame(PanelContainer frame, PanelContainer clip, Panel borderOverlay)
    {
        ApplyWorldFrameStyle(frame, clip, borderOverlay);
        _worldFrames.Add((frame, clip, borderOverlay));
    }

    private void RefreshAllLiveControls()
    {
        var globalTheme = CreateGlobalTheme();

        _stageBackgrounds.RemoveAll(bg => !GodotObject.IsInstanceValid(bg));
        foreach (var bg in _stageBackgrounds)
        {
            bg.Color = _palette.StageBg;
        }

        _themedRoots.RemoveAll(root => !GodotObject.IsInstanceValid(root));
        foreach (var root in _themedRoots)
        {
            root.Theme = globalTheme;
        }

        _worldFrames.RemoveAll(w => !GodotObject.IsInstanceValid(w.Frame) || !GodotObject.IsInstanceValid(w.Clip) || !GodotObject.IsInstanceValid(w.BorderOverlay));
        foreach (var (frame, clip, borderOverlay) in _worldFrames)
        {
            ApplyWorldFrameStyle(frame, clip, borderOverlay);
        }

        _floatingPanes.RemoveAll(p => !GodotObject.IsInstanceValid(p.Panel));
        foreach (var (panel, accent, customRadius) in _floatingPanes)
        {
            panel.AddThemeStyleboxOverride("panel", CreateFloatingPaneStyle(accent, contentMarginH: 0, contentMarginV: 0, cornerRadius: customRadius));
        }

        _buttons.RemoveAll(b => !GodotObject.IsInstanceValid(b.Button));
        foreach (var (btn, primary) in _buttons)
        {
            ApplyButtonStyle(btn, primary);
        }

        _tabButtons.RemoveAll(t => !GodotObject.IsInstanceValid(t.Tab));
        foreach (var (tab, active, isUpperRow) in _tabButtons)
        {
            ApplyTabButtonStyle(tab, active, isUpperRow);
        }

        _tabContentCards.RemoveAll(c => !GodotObject.IsInstanceValid(c.Card));
        foreach (var (card, padH, padV) in _tabContentCards)
        {
            card.AddThemeStyleboxOverride("panel", CreateTabContentCardStyle(padH, padV));
        }

        _lineEdits.RemoveAll(le => !GodotObject.IsInstanceValid(le));
        foreach (var le in _lineEdits)
        {
            ApplyLineEditStyle(le);
        }

        _optionButtons.RemoveAll(ob => !GodotObject.IsInstanceValid(ob));
        foreach (var ob in _optionButtons)
        {
            ApplyButtonStyle(ob, primary: false);
            var popup = ob.GetPopup();
            if (popup is not null && GodotObject.IsInstanceValid(popup)) ApplyPopupMenuStyle(popup);
        }

        _menuButtons.RemoveAll(mb => !GodotObject.IsInstanceValid(mb));
        foreach (var mb in _menuButtons)
        {
            ApplyButtonStyle(mb, primary: false);
            var popup = mb.GetPopup();
            if (popup is not null && GodotObject.IsInstanceValid(popup)) ApplyPopupMenuStyle(popup);
        }

        _popupMenus.RemoveAll(pm => !GodotObject.IsInstanceValid(pm));
        foreach (var pm in _popupMenus)
        {
            ApplyPopupMenuStyle(pm);
        }

        _dividers.RemoveAll(d => !GodotObject.IsInstanceValid(d));
        foreach (var sep in _dividers)
        {
            ApplyDividerStyle(sep);
        }

        _headers.RemoveAll(h => !GodotObject.IsInstanceValid(h.Dot) || !GodotObject.IsInstanceValid(h.Title));
        foreach (var (dot, title, badge, accent) in _headers)
        {
            dot.Color = _palette.AccentDotFor(accent);
            title.AddThemeColorOverride("font_color", _palette.TextMain);
            if (badge is not null && GodotObject.IsInstanceValid(badge))
            {
                badge.AddThemeColorOverride("font_color", _palette.TextDim);
            }
        }
    }

    private void ApplyWorldFrameStyle(PanelContainer frame, PanelContainer clip, Panel borderOverlay)
    {
        int r = _palette.PaneCornerRadiusPx;
        frame.AddThemeStyleboxOverride("panel", CreateFloatingPaneStyle(
            accent: ObsidianSpecularAccent.Cyan,
            contentMarginH: 0,
            contentMarginV: 0,
            cornerRadius: r,
            transparentFillForShader: false));

        clip.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = _palette.StageBg,
            CornerRadiusTopLeft = r,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = r,
            CornerRadiusBottomRight = r,
            AntiAliasing = true,
        });

        borderOverlay.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            DrawCenter = false,
            BorderColor = _palette.PaneBorder,
            BorderWidthTop = _palette.PaneBorderWidthPx,
            BorderWidthBottom = _palette.PaneBorderWidthPx,
            BorderWidthLeft = _palette.PaneBorderWidthPx,
            BorderWidthRight = _palette.PaneBorderWidthPx,
            CornerRadiusTopLeft = r,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = r,
            CornerRadiusBottomRight = r,
            AntiAliasing = true,
        });
    }

    private void ApplyLineEditStyle(LineEdit input)
    {
        var normal = CreateInsetCardStyle(focused: false, padH: 10, padV: 5);
        var readOnly = CreateInsetCardStyle(focused: false, padH: 10, padV: 5);
        readOnly.BgColor = new Color(readOnly.BgColor.R, readOnly.BgColor.G, readOnly.BgColor.B, readOnly.BgColor.A * 0.65f);
        input.AddThemeStyleboxOverride("normal", normal);
        input.AddThemeStyleboxOverride("read_only", readOnly);
        input.AddThemeStyleboxOverride("focus", CreateFocusRingStyle(padH: 10, padV: 5));
        input.AddThemeColorOverride("font_color", _palette.TextMain);
        input.AddThemeColorOverride("font_placeholder_color", _palette.TextDim);
        input.AddThemeColorOverride("font_uneditable_color", _palette.TextDim);
        input.AddThemeColorOverride("caret_color", _palette.AccentPrimary);
    }

    private void ApplyButtonStyle(Button button, bool primary)
    {
        var normal = CreateButtonStyle(active: primary, hovered: false);
        var hover = CreateButtonStyle(active: primary, hovered: true);
        var pressed = CreateButtonStyle(active: true, hovered: true);
        var disabled = CreateButtonStyle(active: primary, hovered: false);
        disabled.BgColor = new Color(disabled.BgColor.R, disabled.BgColor.G, disabled.BgColor.B, disabled.BgColor.A * 0.55f);

        button.AddThemeStyleboxOverride("normal", normal);
        button.AddThemeStyleboxOverride("hover", hover);
        button.AddThemeStyleboxOverride("pressed", pressed);
        button.AddThemeStyleboxOverride("hover_pressed", pressed);
        button.AddThemeStyleboxOverride("disabled", disabled);
        button.AddThemeStyleboxOverride("focus", CreateFocusRingStyle(padH: 10, padV: 4));

        Color normalFg = primary && !_palette.IsLightSurface ? _palette.TextOnActive : _palette.TextMain;
        Color hoverFg = _palette.IsLightSurface ? _palette.TextMain : _palette.TextOnActive;
        button.AddThemeColorOverride("font_color", normalFg);
        button.AddThemeColorOverride("font_hover_color", hoverFg);
        button.AddThemeColorOverride("font_pressed_color", _palette.TextOnActive);
        button.AddThemeColorOverride("font_hover_pressed_color", _palette.TextOnActive);
        button.AddThemeColorOverride("font_disabled_color", _palette.TextDim);
        button.AddThemeConstantOverride("h_separation", 6);
    }

    private void ApplyTabButtonStyle(Button tab, bool active, bool isUpperRow = false)
    {
        var normal = CreateTabStyle(active: active, hovered: false, isUpperRow: isUpperRow);
        var hover = CreateTabStyle(active: active, hovered: true, isUpperRow: isUpperRow);
        var pressed = CreateTabStyle(active: true, hovered: true, isUpperRow: isUpperRow);
        tab.AddThemeStyleboxOverride("normal", normal);
        tab.AddThemeStyleboxOverride("hover", hover);
        tab.AddThemeStyleboxOverride("pressed", pressed);
        tab.AddThemeStyleboxOverride("hover_pressed", pressed);
        tab.AddThemeStyleboxOverride("focus", new StyleBoxEmpty());
        Color fg = active
            ? (_palette.IsLightSurface ? _palette.TextMain : _palette.TextOnActive)
            : _palette.TextDim;
        Color hoverFg = _palette.IsLightSurface ? _palette.TextMain : _palette.TextOnActive;
        tab.AddThemeColorOverride("font_color", fg);
        tab.AddThemeColorOverride("font_hover_color", hoverFg);
        tab.AddThemeColorOverride("font_pressed_color", hoverFg);
        tab.AddThemeColorOverride("font_hover_pressed_color", hoverFg);
    }

    private StyleBoxFlat CreateCheckControlStyle(bool hovered)
    {
        int r = Math.Min(6, _palette.ControlCornerRadiusPx);
        Color bg = hovered
            ? new Color(_palette.ButtonHoverBg.R, _palette.ButtonHoverBg.G, _palette.ButtonHoverBg.B, MathF.Min(0.35f, _palette.ButtonHoverBg.A))
            : new Color(0f, 0f, 0f, 0f);
        return new StyleBoxFlat
        {
            BgColor = bg,
            DrawCenter = hovered,
            BorderColor = new Color(0f, 0f, 0f, 0f),
            BorderWidthTop = 0,
            BorderWidthBottom = 0,
            BorderWidthLeft = 0,
            BorderWidthRight = 0,
            CornerRadiusTopLeft = r,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = r,
            CornerRadiusBottomRight = r,
            ContentMarginLeft = 4,
            ContentMarginRight = 6,
            ContentMarginTop = 3,
            ContentMarginBottom = 3,
            AntiAliasing = true,
        };
    }

    private StyleBoxFlat CreateFocusRingStyle(int padH, int padV)
    {
        int r = _palette.ControlCornerRadiusPx;
        return new StyleBoxFlat
        {
            DrawCenter = false,
            BgColor = new Color(0f, 0f, 0f, 0f),
            BorderColor = _palette.TabActiveBorder,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            CornerRadiusTopLeft = r,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = r,
            CornerRadiusBottomRight = r,
            ContentMarginLeft = padH,
            ContentMarginRight = padH,
            ContentMarginTop = padV,
            ContentMarginBottom = padV,
            AntiAliasing = true,
        };
    }

    private void ApplyPopupMenuStyle(PopupMenu popup)
    {
        var panelStyle = CreatePopupPanelStyle();
        var hoverStyle = CreatePopupHoverStyle();
        var sepStyle = new StyleBoxLine
        {
            Color = _palette.DividerColor,
            Thickness = 1,
            GrowBegin = -4,
            GrowEnd = -4,
        };

        popup.AddThemeStyleboxOverride("panel", panelStyle);
        popup.AddThemeStyleboxOverride("hover", hoverStyle);
        popup.AddThemeStyleboxOverride("separator", sepStyle);
        popup.AddThemeStyleboxOverride("labeled_separator_left", sepStyle);
        popup.AddThemeStyleboxOverride("labeled_separator_right", sepStyle);
        popup.AddThemeColorOverride("font_color", _palette.TextMain);
        popup.AddThemeColorOverride("font_hover_color", _palette.IsLightSurface ? _palette.TextMain : _palette.TextOnActive);
        popup.AddThemeColorOverride("font_disabled_color", _palette.TextDim);
        popup.AddThemeColorOverride("font_accelerator_color", _palette.AccentPrimary);
        popup.AddThemeColorOverride("font_separator_color", _palette.AccentPrimary);
        popup.AddThemeConstantOverride("v_separation", 6);
        popup.AddThemeConstantOverride("h_separation", 8);
        popup.AddThemeConstantOverride("item_start_padding", 6);
        popup.AddThemeConstantOverride("item_end_padding", 8);
        popup.AddThemeFontSizeOverride("font_size", 12);
    }

    private void ApplyDividerStyle(HSeparator sep)
    {
        sep.AddThemeStyleboxOverride("separator", new StyleBoxLine
        {
            Color = _palette.DividerColor,
            Thickness = 1,
        });
    }

    private void TrackFloatingPane(PanelContainer panel, ObsidianSpecularAccent accent, int customCornerRadius)
    {
        int idx = _floatingPanes.FindIndex(p => p.Panel == panel);
        if (idx >= 0) _floatingPanes[idx] = (panel, accent, customCornerRadius);
        else _floatingPanes.Add((panel, accent, customCornerRadius));
    }

    private void TrackButton(Button button, bool primary)
    {
        int idx = _buttons.FindIndex(b => b.Button == button);
        if (idx >= 0) _buttons[idx] = (button, primary);
        else _buttons.Add((button, primary));
    }

    private void TrackTabButton(Button tab, bool active, bool isUpperRow)
    {
        int idx = _tabButtons.FindIndex(t => t.Tab == tab);
        if (idx >= 0) _tabButtons[idx] = (tab, active, isUpperRow);
        else _tabButtons.Add((tab, active, isUpperRow));
    }

    private StyleBoxFlat CreatePopupPanelStyle() => new()
    {
        BgColor = _palette.PopupBg,
        BorderColor = _palette.TabActiveBorder,
        BorderWidthTop = 1,
        BorderWidthBottom = 1,
        BorderWidthLeft = 1,
        BorderWidthRight = 1,
        CornerRadiusTopLeft = Math.Min(10, _palette.PaneCornerRadiusPx),
        CornerRadiusTopRight = Math.Min(10, _palette.PaneCornerRadiusPx),
        CornerRadiusBottomLeft = Math.Min(10, _palette.PaneCornerRadiusPx),
        CornerRadiusBottomRight = Math.Min(10, _palette.PaneCornerRadiusPx),
        ShadowColor = _palette.PaneShadowColor,
        ShadowSize = Math.Min(14, _palette.PaneShadowSizePx),
        ShadowOffset = new Vector2(0, 5),
        ContentMarginLeft = 6,
        ContentMarginRight = 6,
        ContentMarginTop = 6,
        ContentMarginBottom = 6,
        AntiAliasing = true,
    };

    private StyleBoxFlat CreatePopupHoverStyle() => new()
    {
        BgColor = _palette.TabActiveBg,
        BorderColor = _palette.TabActiveBorder,
        BorderWidthTop = 1,
        BorderWidthBottom = 1,
        BorderWidthLeft = 1,
        BorderWidthRight = 1,
        CornerRadiusTopLeft = Math.Min(6, _palette.ControlCornerRadiusPx),
        CornerRadiusTopRight = Math.Min(6, _palette.ControlCornerRadiusPx),
        CornerRadiusBottomLeft = Math.Min(6, _palette.ControlCornerRadiusPx),
        CornerRadiusBottomRight = Math.Min(6, _palette.ControlCornerRadiusPx),
        ContentMarginLeft = 6,
        ContentMarginRight = 6,
        ContentMarginTop = 3,
        ContentMarginBottom = 3,
        AntiAliasing = true,
    };

    /// <summary>
    /// Renders a crisp 16x16 exit-door-with-arrow icon so Logout buttons always display a clean
    /// exit glyph regardless of platform font coverage.
    /// </summary>
    public static ImageTexture CreateExitIconTexture()
    {
        const int size = 16;
        var img = Image.CreateEmpty(size, size, false, Image.Format.Rgba8);
        var fg = ObsidianGlassTokens.TextMain;

        void Px(int x, int y)
        {
            if (x >= 0 && x < size && y >= 0 && y < size) img.SetPixel(x, y, fg);
        }

        // Left door frame (open on right side)
        for (int y = 2; y <= 13; y++) { Px(2, y); Px(3, y); }
        for (int x = 2; x <= 9; x++) { Px(x, 2); Px(x, 3); Px(x, 12); Px(x, 13); }
        Px(9, 4); Px(9, 11);

        // Right-pointing exit arrow
        for (int x = 6; x <= 13; x++) { Px(x, 7); Px(x, 8); }
        Px(11, 5); Px(11, 6); Px(12, 6);
        Px(11, 9); Px(11, 10); Px(12, 9);
        Px(14, 7); Px(14, 8);

        return ImageTexture.CreateFromImage(img);
    }
}
