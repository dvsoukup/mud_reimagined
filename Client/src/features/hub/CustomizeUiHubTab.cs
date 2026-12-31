using Godot;
using MudReimagined.Features.UI;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Adventurer Hub tab for live UI theme switching (5 built-in themes) and
/// customizable snap-to-grid dashboard card layout controls.
/// </summary>
public sealed class CustomizeUiHubTab : IHubTab
{
    private readonly IObsidianGlassTheme _theme;
    private readonly Control _root;
    private readonly Dictionary<UiThemePreset, (PanelContainer Card, Label StatusLabel, Label NameLabel, Label DescLabel)> _themeCards = new();
    private CheckBox _lockLayoutCheck = null!;
    private Label _activeThemeSummary = null!;
    private Label _layoutHintLabel = null!;

    public string TabId => "customize_ui";
    public string DisplayTitle => "Customize UI";
    public string IconGlyph => "🎨";
    public int SortOrder => 60;
    public Control View => _root;

    /// <summary>Raised when the user clicks a theme preset card.</summary>
    public event Action<UiThemePreset>? ThemeSelected;

    /// <summary>Raised when the user clicks "Reset Default Layout".</summary>
    public event Action? ResetLayoutRequested;

    /// <summary>Raised when the user toggles card drag/resize locking.</summary>
    public event Action<bool>? LayoutLockChanged;

    public CustomizeUiHubTab(IObsidianGlassTheme theme)
    {
        _theme = theme;
        _root = BuildView();
        _theme.ThemeChanged += OnThemeChanged;
        RefreshThemeCardStates();
    }

    public void OnTabActivated()
    {
        RefreshThemeCardStates();
    }

    /// <summary>Synchronizes the lock checkbox with persisted layout preferences.</summary>
    public void SetLayoutLocked(bool locked)
    {
        if (_lockLayoutCheck is not null && GodotObject.IsInstanceValid(_lockLayoutCheck))
        {
            _lockLayoutCheck.SetPressedNoSignal(locked);
        }
    }

    private Control BuildView()
    {
        var scroll = new ScrollContainer
        {
            Name = "CustomizeUiScroll",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };

        var vbox = new VBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        vbox.AddThemeConstantOverride("separation", 10);
        scroll.AddChild(vbox);

        // Section 1: Theme Picker
        var themeHeader = new HBoxContainer { SizeFlagsHorizontal = Control.SizeFlags.ExpandFill };
        var themeTitle = new Label
        {
            Text = "UI STYLING THEME",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        themeTitle.AddThemeFontSizeOverride("font_size", 11);
        themeHeader.AddChild(themeTitle);

        _activeThemeSummary = new Label
        {
            Text = _theme.ActivePalette.DisplayName,
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        _activeThemeSummary.AddThemeFontSizeOverride("font_size", 11);
        themeHeader.AddChild(_activeThemeSummary);
        vbox.AddChild(themeHeader);

        var grid = new GridContainer
        {
            Columns = 2,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        grid.AddThemeConstantOverride("h_separation", 8);
        grid.AddThemeConstantOverride("v_separation", 8);
        vbox.AddChild(grid);

        foreach (var preset in UiThemeCatalog.AllPresets)
        {
            var palette = UiThemeCatalog.Get(preset);
            grid.AddChild(BuildThemeCard(palette));
        }

        vbox.AddChild(_theme.CreateDivider());

        // Section 2: Customizable Card Grid Layout
        var layoutTitle = new Label
        {
            Text = "DASHBOARD CARD LAYOUT",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        layoutTitle.AddThemeFontSizeOverride("font_size", 11);
        vbox.AddChild(layoutTitle);

        _layoutHintLabel = new Label
        {
            Text = "Drag any card's header bar to reposition it on the snap grid (neighboring cards shift automatically). Drag any card's edges or bottom-right corner to resize.",
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        _layoutHintLabel.AddThemeFontSizeOverride("font_size", 11);
        vbox.AddChild(_layoutHintLabel);

        var actionsRow = new HBoxContainer { SizeFlagsHorizontal = Control.SizeFlags.ExpandFill };
        actionsRow.AddThemeConstantOverride("separation", 10);
        vbox.AddChild(actionsRow);

        _lockLayoutCheck = new CheckBox
        {
            Text = "Lock Card Positions & Sizes",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        _lockLayoutCheck.AddThemeFontSizeOverride("font_size", 12);
        _lockLayoutCheck.Toggled += pressed => LayoutLockChanged?.Invoke(pressed);
        actionsRow.AddChild(_lockLayoutCheck);

        var resetBtn = new Button
        {
            Text = "Reset Default Layout",
            CustomMinimumSize = new Vector2(150, 28),
        };
        resetBtn.AddThemeFontSizeOverride("font_size", 11);
        _theme.StyleButton(resetBtn, primary: false);
        resetBtn.Pressed += () => ResetLayoutRequested?.Invoke();
        actionsRow.AddChild(resetBtn);

        return scroll;
    }

    private Control BuildThemeCard(UiThemePalette palette)
    {
        var card = new PanelContainer
        {
            Name = $"ThemeCard_{palette.Preset}",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Stop,
            MouseDefaultCursorShape = Control.CursorShape.PointingHand,
        };

        // Live GPU material texture preview locked to this theme's palette & shader material
        var previewBackdrop = new ObsidianGlassBackdrop(palette, customCornerRadiusPx: palette.ControlCornerRadiusPx)
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
        };
        card.AddChild(previewBackdrop);

        var cardMargin = new MarginContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        cardMargin.AddThemeConstantOverride("margin_left", 9);
        cardMargin.AddThemeConstantOverride("margin_right", 9);
        cardMargin.AddThemeConstantOverride("margin_top", 8);
        cardMargin.AddThemeConstantOverride("margin_bottom", 8);
        card.AddChild(cardMargin);

        var cardVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        cardVBox.AddThemeConstantOverride("separation", 4);
        cardMargin.AddChild(cardVBox);

        var topRow = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        topRow.AddThemeConstantOverride("separation", 6);
        cardVBox.AddChild(topRow);

        var nameLbl = new Label
        {
            Text = palette.DisplayName,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        nameLbl.AddThemeFontSizeOverride("font_size", 12);
        topRow.AddChild(nameLbl);

        var statusLbl = new Label
        {
            Text = palette.Badge,
            HorizontalAlignment = HorizontalAlignment.Right,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        statusLbl.AddThemeFontSizeOverride("font_size", 10);
        topRow.AddChild(statusLbl);

        var descLbl = new Label
        {
            Text = palette.Tagline,
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        descLbl.AddThemeFontSizeOverride("font_size", 10);
        cardVBox.AddChild(descLbl);

        var swatchRow = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        swatchRow.AddThemeConstantOverride("separation", 4);
        foreach (var swatchColor in palette.Swatches)
        {
            var swatch = new ColorRect
            {
                Color = swatchColor,
                CustomMinimumSize = new Vector2(0, 10),
                SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
                MouseFilter = Control.MouseFilterEnum.Ignore,
            };
            swatchRow.AddChild(swatch);
        }
        cardVBox.AddChild(swatchRow);

        var capturedPreset = palette.Preset;
        card.GuiInput += @event =>
        {
            if (@event is InputEventMouseButton mb && mb.Pressed && mb.ButtonIndex == MouseButton.Left)
            {
                _theme.SetTheme(capturedPreset);
                ThemeSelected?.Invoke(capturedPreset);
            }
        };

        _themeCards[palette.Preset] = (card, statusLbl, nameLbl, descLbl);
        return card;
    }

    private void OnThemeChanged(UiThemePreset _)
    {
        RefreshThemeCardStates();
    }

    private void RefreshThemeCardStates()
    {
        var active = _theme.ActivePalette;
        if (_activeThemeSummary is not null && GodotObject.IsInstanceValid(_activeThemeSummary))
        {
            _activeThemeSummary.Text = active.DisplayName;
            _activeThemeSummary.AddThemeColorOverride("font_color", active.AccentPrimary);
        }

        if (_layoutHintLabel is not null && GodotObject.IsInstanceValid(_layoutHintLabel))
        {
            _layoutHintLabel.AddThemeColorOverride("font_color", active.TextDim);
        }

        foreach (var (preset, tuple) in _themeCards)
        {
            if (!GodotObject.IsInstanceValid(tuple.Card)) continue;
            bool isSelected = preset == _theme.ActivePreset;
            var presetPalette = UiThemeCatalog.Get(preset);

            tuple.Card.AddThemeStyleboxOverride("panel", new StyleBoxFlat
            {
                DrawCenter = false,
                BorderColor = isSelected ? active.AccentPrimary : presetPalette.PaneBorder,
                BorderWidthTop = isSelected ? 2 : 1,
                BorderWidthBottom = isSelected ? 2 : 1,
                BorderWidthLeft = isSelected ? 2 : 1,
                BorderWidthRight = isSelected ? 2 : 1,
                CornerRadiusTopLeft = presetPalette.ControlCornerRadiusPx,
                CornerRadiusTopRight = presetPalette.ControlCornerRadiusPx,
                CornerRadiusBottomLeft = presetPalette.ControlCornerRadiusPx,
                CornerRadiusBottomRight = presetPalette.ControlCornerRadiusPx,
                AntiAliasing = true,
            });

            // Use each card's own theme text colors so light parchment & dark cards are always legible
            tuple.NameLabel.AddThemeColorOverride("font_color", presetPalette.TextMain);
            tuple.DescLabel.AddThemeColorOverride("font_color", presetPalette.TextDim);
            tuple.StatusLabel.Text = isSelected ? "✓ Active" : presetPalette.Badge;
            tuple.StatusLabel.AddThemeColorOverride("font_color", isSelected ? presetPalette.AccentPrimary : presetPalette.TextDim);
        }
    }
}
