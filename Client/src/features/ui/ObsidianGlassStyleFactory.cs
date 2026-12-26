using Godot;

namespace MudReimagined.Features.UI;

/// <summary>
/// Abstraction for creating Obsidian Glass theme styles and floating pane decorations.
/// Registered via DI so UI panels receive consistent styling without duplicating magic numbers.
/// </summary>
public interface IObsidianGlassTheme
{
    /// <summary>Creates a Floating Glass StyleBoxFlat with rounded corners and ambient drop shadow.</summary>
    StyleBoxFlat CreateFloatingPaneStyle(
        ObsidianSpecularAccent accent = ObsidianSpecularAccent.Cyan,
        int contentMarginH = ObsidianGlassTokens.PanePaddingHorizontalPx,
        int contentMarginV = ObsidianGlassTokens.PanePaddingVerticalPx,
        int cornerRadius = ObsidianGlassTokens.PaneCornerRadiusPx,
        bool transparentFillForShader = true);

    /// <summary>Creates a recessed dark-glass inset StyleBoxFlat for inputs, cards, and map canvas.</summary>
    StyleBoxFlat CreateInsetCardStyle(
        bool focused = false,
        int cornerRadius = ObsidianGlassTokens.ControlCornerRadiusPx,
        int padH = 8,
        int padV = 6);

    /// <summary>Creates a frosted glass button StyleBoxFlat for normal, hover, pressed, or active states.</summary>
    StyleBoxFlat CreateButtonStyle(bool active = false, bool hovered = false, int cornerRadius = ObsidianGlassTokens.ControlCornerRadiusPx);

    /// <summary>Creates a floating overlay pill StyleBoxFlat for HUD elements over the 3D world viewport.</summary>
    StyleBoxFlat CreateWorldOverlayPillStyle(int cornerRadius = ObsidianGlassTokens.PillCornerRadiusPx);

    /// <summary>
    /// Applies Obsidian Glass floating pane styling and edge-to-edge frosted shader backdrop to a
    /// PanelContainer, returning a padded MarginContainer host for the panel's inner content.
    /// </summary>
    MarginContainer ApplyFloatingPane(
        PanelContainer panel,
        ObsidianSpecularAccent accent = ObsidianSpecularAccent.Cyan,
        float headerHeightPx = ObsidianGlassTokens.PaneHeaderHeightPx,
        int contentMarginH = ObsidianGlassTokens.PanePaddingHorizontalPx,
        int contentMarginV = ObsidianGlassTokens.PanePaddingVerticalPx,
        int cornerRadius = ObsidianGlassTokens.PaneCornerRadiusPx);

    /// <summary>Applies Obsidian Glass styling to a LineEdit input control.</summary>
    void StyleLineEdit(LineEdit input);

    /// <summary>Applies Obsidian Glass styling to a Button (primary/active or standard frosted).</summary>
    void StyleButton(Button button, bool primary = false);

    /// <summary>Applies Obsidian Glass styling to an OptionButton dropdown and its expanded PopupMenu.</summary>
    void StyleOptionButton(OptionButton option);

    /// <summary>Applies Obsidian Glass styling to a MenuButton and its expanded PopupMenu.</summary>
    void StyleMenuButton(MenuButton button);

    /// <summary>Applies Obsidian Glass styling to any PopupMenu dropdown.</summary>
    void StylePopupMenu(PopupMenu popup);

    /// <summary>Creates a root Godot Theme applying Obsidian Glass dropdown, popup, and control styles globally.</summary>
    Theme CreateGlobalTheme();

    /// <summary>Creates a subtle Obsidian Glass horizontal divider line.</summary>
    HSeparator CreateDivider();

    /// <summary>Creates a styled pane header bar with uppercase title and optional right-side badge.</summary>
    HBoxContainer CreatePaneHeader(string title, out Label? rightBadge, string? rightBadgeText = null, ObsidianSpecularAccent accent = ObsidianSpecularAccent.Cyan);
}

/// <summary>
/// Renders the Obsidian Glass frosted vertical gradient and 1px specular top-edge rim highlight
/// behind a PanelContainer's children, automatically keeping shader panel_size synced on resize.
/// </summary>
public partial class ObsidianGlassBackdrop : ColorRect
{
    private static Shader? _sharedPaneShader;
    private ShaderMaterial _material = null!;

    private readonly ObsidianSpecularAccent _accent;
    private readonly float _cornerRadiusPx;
    private readonly float _headerHeightPx;

    public ObsidianGlassBackdrop() : this(ObsidianSpecularAccent.Cyan, ObsidianGlassTokens.PaneCornerRadiusPx, ObsidianGlassTokens.PaneHeaderHeightPx)
    {
    }

    public ObsidianGlassBackdrop(ObsidianSpecularAccent accent, float cornerRadiusPx, float headerHeightPx)
    {
        _accent = accent;
        _cornerRadiusPx = cornerRadiusPx;
        _headerHeightPx = headerHeightPx;
    }

    public override void _Ready()
    {
        SetAnchorsPreset(LayoutPreset.FullRect);
        MouseFilter = MouseFilterEnum.Ignore;
        ShowBehindParent = true;
        Color = Colors.White;

        _sharedPaneShader ??= GD.Load<Shader>("res://src/features/ui/obsidian_glass_pane.gdshader");
        _material = new ShaderMaterial { Shader = _sharedPaneShader };
        _material.SetShaderParameter("corner_radius_px", _cornerRadiusPx);
        _material.SetShaderParameter("border_width_px", (float)ObsidianGlassTokens.PaneBorderWidthPx);
        _material.SetShaderParameter("header_height_px", _headerHeightPx);
        _material.SetShaderParameter("top_color", ObsidianGlassTokens.PaneBgTop);
        _material.SetShaderParameter("bottom_color", ObsidianGlassTokens.PaneBgBottom);
        _material.SetShaderParameter("border_color", ObsidianGlassTokens.BorderFor(_accent));
        _material.SetShaderParameter("specular_rim_color", ObsidianGlassTokens.SpecularRimFor(_accent));
        _material.SetShaderParameter("header_tint", ObsidianGlassTokens.PaneHeaderBgTop);

        Material = _material;
        Resized += SyncPanelSize;
        CallDeferred(nameof(SyncPanelSize));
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
/// Default implementation of <see cref="IObsidianGlassTheme"/> producing consistent Obsidian Glass
/// StyleBoxes, frosted backdrops, and control themes across all client panes.
/// </summary>
public sealed class ObsidianGlassStyleFactory : IObsidianGlassTheme
{
    /// <summary>Shared default instance for standalone Godot controls that do not receive constructor DI.</summary>
    public static IObsidianGlassTheme Default { get; } = new ObsidianGlassStyleFactory();

    /// <inheritdoc />
    public StyleBoxFlat CreateFloatingPaneStyle(
        ObsidianSpecularAccent accent = ObsidianSpecularAccent.Cyan,
        int contentMarginH = ObsidianGlassTokens.PanePaddingHorizontalPx,
        int contentMarginV = ObsidianGlassTokens.PanePaddingVerticalPx,
        int cornerRadius = ObsidianGlassTokens.PaneCornerRadiusPx,
        bool transparentFillForShader = true)
    {
        return new StyleBoxFlat
        {
            BgColor = transparentFillForShader ? ObsidianGlassTokens.PaneBgBottom : ObsidianGlassTokens.PaneBgFallback,
            BorderColor = ObsidianGlassTokens.BorderFor(accent),
            BorderWidthTop = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthBottom = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthLeft = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthRight = ObsidianGlassTokens.PaneBorderWidthPx,
            CornerRadiusTopLeft = cornerRadius,
            CornerRadiusTopRight = cornerRadius,
            CornerRadiusBottomLeft = cornerRadius,
            CornerRadiusBottomRight = cornerRadius,
            ShadowColor = ObsidianGlassTokens.PaneShadowColor,
            ShadowSize = ObsidianGlassTokens.PaneShadowSizePx,
            ShadowOffset = new Vector2(0, ObsidianGlassTokens.PaneShadowOffsetYPx),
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
        int cornerRadius = ObsidianGlassTokens.ControlCornerRadiusPx,
        int padH = 8,
        int padV = 6)
    {
        return new StyleBoxFlat
        {
            BgColor = focused ? ObsidianGlassTokens.InputFocusBg : ObsidianGlassTokens.InputBg,
            BorderColor = focused ? ObsidianGlassTokens.TabActiveBorder : ObsidianGlassTokens.PaneBorder,
            BorderWidthTop = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthBottom = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthLeft = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthRight = ObsidianGlassTokens.PaneBorderWidthPx,
            CornerRadiusTopLeft = cornerRadius,
            CornerRadiusTopRight = cornerRadius,
            CornerRadiusBottomLeft = cornerRadius,
            CornerRadiusBottomRight = cornerRadius,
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
        int cornerRadius = ObsidianGlassTokens.ControlCornerRadiusPx)
    {
        Color bg = active
            ? (hovered ? ObsidianGlassTokens.ButtonPressedBg : ObsidianGlassTokens.TabActiveBg)
            : (hovered ? ObsidianGlassTokens.ButtonHoverBg : ObsidianGlassTokens.ButtonBg);

        Color border = (active || hovered)
            ? ObsidianGlassTokens.TabActiveBorder
            : ObsidianGlassTokens.PaneBorder;

        return new StyleBoxFlat
        {
            BgColor = bg,
            BorderColor = border,
            BorderWidthTop = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthBottom = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthLeft = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthRight = ObsidianGlassTokens.PaneBorderWidthPx,
            CornerRadiusTopLeft = cornerRadius,
            CornerRadiusTopRight = cornerRadius,
            CornerRadiusBottomLeft = cornerRadius,
            CornerRadiusBottomRight = cornerRadius,
            ContentMarginLeft = 10,
            ContentMarginRight = 10,
            ContentMarginTop = 4,
            ContentMarginBottom = 4,
            AntiAliasing = true,
        };
    }

    /// <inheritdoc />
    public StyleBoxFlat CreateWorldOverlayPillStyle(int cornerRadius = ObsidianGlassTokens.PillCornerRadiusPx)
    {
        return new StyleBoxFlat
        {
            BgColor = ObsidianGlassTokens.WorldOverlayBg,
            BorderColor = ObsidianGlassTokens.PaneBorder,
            BorderWidthTop = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthBottom = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthLeft = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthRight = ObsidianGlassTokens.PaneBorderWidthPx,
            CornerRadiusTopLeft = cornerRadius,
            CornerRadiusTopRight = cornerRadius,
            CornerRadiusBottomLeft = cornerRadius,
            CornerRadiusBottomRight = cornerRadius,
            ShadowColor = ObsidianGlassTokens.PaneShadowColor,
            ShadowSize = 10,
            ShadowOffset = new Vector2(0, 4),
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
        int cornerRadius = ObsidianGlassTokens.PaneCornerRadiusPx)
    {
        // Zero content margins on the outer PanelContainer so the shader backdrop spans edge-to-edge
        // while StyleBoxFlat renders the ambient floating drop shadow cleanly behind the pane.
        var style = CreateFloatingPaneStyle(accent, contentMarginH: 0, contentMarginV: 0, cornerRadius: cornerRadius);
        panel.AddThemeStyleboxOverride("panel", style);

        var backdrop = new ObsidianGlassBackdrop(accent, cornerRadius, headerHeightPx)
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
        input.AddThemeStyleboxOverride("normal", CreateInsetCardStyle(focused: false, padH: 10, padV: 5));
        input.AddThemeStyleboxOverride("focus", CreateInsetCardStyle(focused: true, padH: 10, padV: 5));
        input.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        input.AddThemeColorOverride("font_placeholder_color", ObsidianGlassTokens.TextDim);
        input.AddThemeColorOverride("caret_color", ObsidianGlassTokens.AccentCyan);
    }

    /// <inheritdoc />
    public void StyleButton(Button button, bool primary = false)
    {
        button.AddThemeStyleboxOverride("normal", CreateButtonStyle(active: primary, hovered: false));
        button.AddThemeStyleboxOverride("hover", CreateButtonStyle(active: primary, hovered: true));
        button.AddThemeStyleboxOverride("pressed", CreateButtonStyle(active: true, hovered: true));
        button.AddThemeStyleboxOverride("focus", CreateButtonStyle(active: primary, hovered: true));
        button.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        button.AddThemeColorOverride("font_hover_color", Colors.White);
        button.AddThemeColorOverride("font_pressed_color", Colors.White);
    }

    /// <inheritdoc />
    public void StyleOptionButton(OptionButton option)
    {
        StyleButton(option, primary: false);
        option.AddThemeConstantOverride("arrow_margin", 6);
        var popup = option.GetPopup();
        if (popup is not null)
        {
            StylePopupMenu(popup);
        }
    }

    /// <inheritdoc />
    public void StyleMenuButton(MenuButton button)
    {
        StyleButton(button, primary: false);
        var popup = button.GetPopup();
        if (popup is not null)
        {
            StylePopupMenu(popup);
        }
    }

    /// <inheritdoc />
    public void StylePopupMenu(PopupMenu popup)
    {
        var panelStyle = CreatePopupPanelStyle();
        var hoverStyle = CreatePopupHoverStyle();
        var sepStyle = new StyleBoxLine
        {
            Color = ObsidianGlassTokens.DividerColor,
            Thickness = 1,
            GrowBegin = -4,
            GrowEnd = -4,
        };

        popup.AddThemeStyleboxOverride("panel", panelStyle);
        popup.AddThemeStyleboxOverride("hover", hoverStyle);
        popup.AddThemeStyleboxOverride("separator", sepStyle);
        popup.AddThemeStyleboxOverride("labeled_separator_left", sepStyle);
        popup.AddThemeStyleboxOverride("labeled_separator_right", sepStyle);
        popup.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        popup.AddThemeColorOverride("font_hover_color", Colors.White);
        popup.AddThemeColorOverride("font_disabled_color", ObsidianGlassTokens.TextDim);
        popup.AddThemeColorOverride("font_accelerator_color", ObsidianGlassTokens.AccentCyan);
        popup.AddThemeColorOverride("font_separator_color", ObsidianGlassTokens.AccentCyan);
        popup.AddThemeConstantOverride("v_separation", 6);
        popup.AddThemeConstantOverride("h_separation", 8);
        popup.AddThemeConstantOverride("item_start_padding", 6);
        popup.AddThemeConstantOverride("item_end_padding", 8);
        popup.AddThemeFontSizeOverride("font_size", 12);

        // Recursively style any child submenus attached to this popup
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
        var theme = new Theme();

        var popupPanel = CreatePopupPanelStyle();
        var popupHover = CreatePopupHoverStyle();
        var popupSep = new StyleBoxLine
        {
            Color = ObsidianGlassTokens.DividerColor,
            Thickness = 1,
            GrowBegin = -4,
            GrowEnd = -4,
        };

        theme.SetStylebox("panel", "PopupMenu", popupPanel);
        theme.SetStylebox("hover", "PopupMenu", popupHover);
        theme.SetStylebox("separator", "PopupMenu", popupSep);
        theme.SetStylebox("labeled_separator_left", "PopupMenu", popupSep);
        theme.SetStylebox("labeled_separator_right", "PopupMenu", popupSep);
        theme.SetColor("font_color", "PopupMenu", ObsidianGlassTokens.TextMain);
        theme.SetColor("font_hover_color", "PopupMenu", Colors.White);
        theme.SetColor("font_disabled_color", "PopupMenu", ObsidianGlassTokens.TextDim);
        theme.SetColor("font_separator_color", "PopupMenu", ObsidianGlassTokens.AccentCyan);
        theme.SetConstant("v_separation", "PopupMenu", 6);
        theme.SetConstant("h_separation", "PopupMenu", 8);
        theme.SetFontSize("font_size", "PopupMenu", 12);

        var btnNormal = CreateButtonStyle(active: false, hovered: false);
        var btnHover = CreateButtonStyle(active: false, hovered: true);
        var btnPressed = CreateButtonStyle(active: true, hovered: true);
        foreach (string typeName in new[] { "OptionButton", "MenuButton" })
        {
            theme.SetStylebox("normal", typeName, btnNormal);
            theme.SetStylebox("hover", typeName, btnHover);
            theme.SetStylebox("pressed", typeName, btnPressed);
            theme.SetStylebox("focus", typeName, btnHover);
            theme.SetColor("font_color", typeName, ObsidianGlassTokens.TextMain);
            theme.SetColor("font_hover_color", typeName, Colors.White);
            theme.SetColor("font_pressed_color", typeName, Colors.White);
        }

        return theme;
    }

    private static StyleBoxFlat CreatePopupPanelStyle() => new()
    {
        BgColor = new Color(0.055f, 0.082f, 0.145f, 0.97f),
        BorderColor = ObsidianGlassTokens.TabActiveBorder,
        BorderWidthTop = 1,
        BorderWidthBottom = 1,
        BorderWidthLeft = 1,
        BorderWidthRight = 1,
        CornerRadiusTopLeft = 10,
        CornerRadiusTopRight = 10,
        CornerRadiusBottomLeft = 10,
        CornerRadiusBottomRight = 10,
        ShadowColor = ObsidianGlassTokens.PaneShadowColor,
        ShadowSize = 14,
        ShadowOffset = new Vector2(0, 6),
        ContentMarginLeft = 6,
        ContentMarginRight = 6,
        ContentMarginTop = 6,
        ContentMarginBottom = 6,
        AntiAliasing = true,
    };

    private static StyleBoxFlat CreatePopupHoverStyle() => new()
    {
        BgColor = ObsidianGlassTokens.TabActiveBg,
        BorderColor = ObsidianGlassTokens.TabActiveBorder,
        BorderWidthTop = 1,
        BorderWidthBottom = 1,
        BorderWidthLeft = 1,
        BorderWidthRight = 1,
        CornerRadiusTopLeft = 6,
        CornerRadiusTopRight = 6,
        CornerRadiusBottomLeft = 6,
        CornerRadiusBottomRight = 6,
        ContentMarginLeft = 6,
        ContentMarginRight = 6,
        ContentMarginTop = 3,
        ContentMarginBottom = 3,
        AntiAliasing = true,
    };

    /// <inheritdoc />
    public HSeparator CreateDivider()
    {
        var sep = new HSeparator();
        sep.AddThemeStyleboxOverride("separator", new StyleBoxLine
        {
            Color = ObsidianGlassTokens.DividerColor,
            Thickness = 1,
        });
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
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, ObsidianGlassTokens.PaneHeaderHeightPx - 8),
        };
        row.AddThemeConstantOverride("separation", 6);

        var accentDot = new ColorRect
        {
            CustomMinimumSize = new Vector2(6, 6),
            SizeFlagsVertical = Control.SizeFlags.ShrinkCenter,
            Color = accent == ObsidianSpecularAccent.Amber
                ? ObsidianGlassTokens.AccentAmber
                : ObsidianGlassTokens.AccentCyan,
        };
        row.AddChild(accentDot);

        var titleLbl = new Label
        {
            Text = title,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            VerticalAlignment = VerticalAlignment.Center,
        };
        titleLbl.AddThemeFontSizeOverride("font_size", 11);
        titleLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        row.AddChild(titleLbl);

        if (rightBadgeText is not null)
        {
            rightBadge = new Label
            {
                Text = rightBadgeText,
                VerticalAlignment = VerticalAlignment.Center,
            };
            rightBadge.AddThemeFontSizeOverride("font_size", 11);
            rightBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            row.AddChild(rightBadge);
        }
        else
        {
            rightBadge = null;
        }

        return row;
    }
}
