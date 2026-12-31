using Godot;

namespace MudReimagined.Features.UI;

/// <summary>
/// Nested tabular Realm &amp; Character container mounted at the top of the game workspace:
/// - Row 1: Folder-style Realm tabs on the left (active tab matches the Realm Card surface and
///   overlaps its top border with zero bottom seam) + top-right Global icon-only button (<c>🌐</c>).
/// - Outer Realm Card: Hosts Row 2 (folder-style Character tabs + single <c>+</c> tab) where the
///   active Character tab matches the Character Card surface and overlaps its top border seamlessly.
/// - Inner Character Session Card (<see cref="CharacterContentHost"/>): Wraps the active character's
///   Settings/Logout bar and all 5 dashboard cards.
/// </summary>
public partial class RealmCharacterTabBar : VBoxContainer
{
    private const int RealmTabHeightPx = 30;
    private const int CharTabHeightExpandedPx = 34;
    private const int CharTabHeightCondensedPx = 28;
    private const int BarWidthPx = 46;
    private const int BarHeightPx = 6;

    private readonly IObsidianGlassTheme _theme;
    private readonly RealmCharacterTabBarLogic _logic = new();
    private CharacterTabDisplayOptions _displayOptions = CharacterTabDisplayOptions.CreateExpanded();

    private HBoxContainer _realmRow = null!;
    private HBoxContainer _realmTabsHost = null!;
    private Button _globalButton = null!;
    private PanelContainer _realmCard = null!;
    private HBoxContainer _charRow = null!;
    private HBoxContainer _charTabsHost = null!;
    private PanelContainer _characterCard = null!;
    private Control _characterContentHost = null!;
    private bool _globalMenuOpen;
    private bool _uiBuilt;

    /// <summary>Raised when the user selects a character tab (either directly or by switching realm tabs).</summary>
    public event Action<CharacterTabSession>? CharacterTabSelected;

    /// <summary>Raised when the user clicks the '+' tab to create/add a new character.</summary>
    public event Action? AddCharacterRequested;

    /// <summary>Raised when the user clicks the top-right Global icon button.</summary>
    public event Action? GlobalMenuToggled;

    /// <summary>Underlying pure grouping/state logic.</summary>
    public RealmCharacterTabBarLogic Logic => _logic;

    /// <summary>Current display options applied to character tabs.</summary>
    public CharacterTabDisplayOptions DisplayOptions => _displayOptions;

    /// <summary>Global icon button control, used to anchor the top-right Global Menu drawer.</summary>
    public Button GlobalMenuButton => _globalButton;

    /// <summary>
    /// Inner container inside the active Character Card where the active character's
    /// Settings/Logout bar and dashboard cards are mounted.
    /// </summary>
    public Control CharacterContentHost => _characterContentHost;

    public RealmCharacterTabBar() : this(ObsidianGlassStyleFactory.Default) { }

    public RealmCharacterTabBar(IObsidianGlassTheme theme)
    {
        _theme = theme;
        Name = "RealmCharacterTabBar";
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        SizeFlagsVertical = SizeFlags.ExpandFill;
        // 0px vertical separation so Realm tabs sit flush on top of the Realm Card
        AddThemeConstantOverride("separation", 0);
    }

    public override void _Ready()
    {
        if (_uiBuilt) return;
        _uiBuilt = true;

        BuildLayout();
        ApplyCardStyles();
        _theme.ThemeChanged += OnThemeChanged;
        RebuildTabs();
    }

    public override void _ExitTree()
    {
        _theme.ThemeChanged -= OnThemeChanged;
    }

    /// <summary>Adds or updates a logged-in character session and refreshes the tab strips.</summary>
    public CharacterTabSession UpsertCharacterSession(CharacterTabSession session, bool activate = true)
    {
        var result = _logic.UpsertSession(session, activate);
        RebuildTabs();
        return result;
    }

    /// <summary>Removes a logged-out character session and refreshes the tab strips.</summary>
    public CharacterTabSession? RemoveCharacterSession(string characterKey)
    {
        var next = _logic.RemoveSession(characterKey);
        RebuildTabs();
        return next;
    }

    /// <summary>Updates live HP/MP/Level/Class for a character and refreshes the character tab strip.</summary>
    public void UpdateCharacterVitals(
        string characterKey,
        int currentHp,
        int maxHp,
        int currentMp,
        int maxMp,
        int level = 0,
        string? className = null)
    {
        if (_logic.UpdateVitals(characterKey, currentHp, maxHp, currentMp, maxMp, level, className))
        {
            RebuildCharacterRow();
        }
    }

    /// <summary>Applies new character tab display options (Condensed vs Expanded and individual field toggles).</summary>
    public void ApplyDisplayOptions(CharacterTabDisplayOptions options)
    {
        _displayOptions = (options ?? CharacterTabDisplayOptions.CreateExpanded()).Clone();
        RebuildCharacterRow();
    }

    /// <summary>Syncs visual active state of the top-right Global icon button.</summary>
    public void SetGlobalMenuOpen(bool open)
    {
        _globalMenuOpen = open;
        if (_globalButton is not null && IsInstanceValid(_globalButton))
        {
            _theme.StyleButton(_globalButton, primary: _globalMenuOpen);
        }
    }

    private Color GetRealmCardBg() => _theme.ActivePalette.PaneBgTop.Lerp(_theme.ActivePalette.StageBg, 0.28f);

    private Color GetCharacterCardBg() => _theme.ActivePalette.StageBg.Lerp(_theme.ActivePalette.PaneBgBottom, 0.18f);

    private StyleBoxFlat CreateConnectedTabStyle(Color cardBg, bool active, bool hovered, int padH = 12, int padV = 5)
    {
        var palette = _theme.ActivePalette;
        int r = Math.Max(4, palette.ControlCornerRadiusPx);

        Color bg = active
            ? cardBg
            : hovered
                ? cardBg.Lerp(palette.TabInactiveBg, 0.45f)
                : palette.TabInactiveBg;

        Color borderColor = active ? palette.PaneBorder : palette.PaneBorder.Darkened(0.25f);

        return new StyleBoxFlat
        {
            BgColor = bg,
            BorderColor = borderColor,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthTop = active ? 2 : 1,
            BorderWidthBottom = 0,
            CornerRadiusTopLeft = r,
            CornerRadiusTopRight = r,
            CornerRadiusBottomLeft = 0,
            CornerRadiusBottomRight = 0,
            ContentMarginLeft = padH,
            ContentMarginRight = padH,
            ContentMarginTop = padV,
            ContentMarginBottom = padV,
            // Active tab extends 2px downward to cleanly cover the card's 1px top border
            ExpandMarginBottom = active ? 2f : 0f,
        };
    }

    private void BuildLayout()
    {
        // =====================================================================
        // ROW 1: Realm Folder-Tabs (Left) + Global Icon-Only Button (Top-Right)
        // Drawn at ZIndex = 1 so the active tab seamlessly covers the Realm Card's top border.
        // =====================================================================
        _realmRow = new HBoxContainer
        {
            Name = "RealmTabsRow",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            ZIndex = 1,
            ClipContents = false,
        };
        _realmRow.AddThemeConstantOverride("separation", 6);
        AddChild(_realmRow);

        _realmTabsHost = new HBoxContainer
        {
            Name = "RealmTabsHost",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Alignment = AlignmentMode.Begin,
            ClipContents = false,
        };
        _realmTabsHost.AddThemeConstantOverride("separation", 3);
        _realmRow.AddChild(_realmTabsHost);

        var globalWrap = new MarginContainer
        {
            SizeFlagsVertical = SizeFlags.ShrinkEnd,
        };
        globalWrap.AddThemeConstantOverride("margin_bottom", 4);
        _realmRow.AddChild(globalWrap);

        _globalButton = new Button
        {
            Name = "TopRightGlobalMenuButton",
            Text = "🌐",
            TooltipText = "Global Menu (Atlas & UI)",
            CustomMinimumSize = new Vector2(34, RealmTabHeightPx - 2),
            MouseFilter = MouseFilterEnum.Stop,
        };
        _globalButton.AddThemeFontSizeOverride("font_size", 15);
        _theme.StyleButton(_globalButton, primary: _globalMenuOpen);
        _globalButton.Pressed += () => GlobalMenuToggled?.Invoke();
        globalWrap.AddChild(_globalButton);

        // =====================================================================
        // OUTER REALM CARD: Active Realm tab merges seamlessly into this card
        // =====================================================================
        _realmCard = new PanelContainer
        {
            Name = "RealmTabContentCard",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            ZIndex = 0,
        };
        AddChild(_realmCard);

        var realmCardVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        // 0px separation so Character folder-tabs sit flush on top of the Character Session Card
        realmCardVBox.AddThemeConstantOverride("separation", 0);
        _realmCard.AddChild(realmCardVBox);

        // =====================================================================
        // ROW 2: Character Folder-Tabs + single '+' tab on the right
        // Drawn at ZIndex = 1 so the active character tab covers the Character Card's top border.
        // =====================================================================
        _charRow = new HBoxContainer
        {
            Name = "CharacterTabsRow",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            ZIndex = 1,
            ClipContents = false,
        };
        _charRow.AddThemeConstantOverride("separation", 4);
        realmCardVBox.AddChild(_charRow);

        _charTabsHost = new HBoxContainer
        {
            Name = "CharacterTabsHost",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Alignment = AlignmentMode.Begin,
            ClipContents = false,
        };
        _charTabsHost.AddThemeConstantOverride("separation", 3);
        _charRow.AddChild(_charTabsHost);

        // =====================================================================
        // INNER CHARACTER SESSION CARD: Wraps Settings/Logout + Dashboard Cards
        // =====================================================================
        _characterCard = new PanelContainer
        {
            Name = "CharacterTabContentCard",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            ZIndex = 0,
        };
        realmCardVBox.AddChild(_characterCard);

        _characterContentHost = new Control
        {
            Name = "CharacterContentHost",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        _characterCard.AddChild(_characterContentHost);
    }

    private void ApplyCardStyles()
    {
        if (!_uiBuilt) return;

        var palette = _theme.ActivePalette;
        int radius = Math.Max(4, palette.ControlCornerRadiusPx);

        // Outer Realm Card: merges with Row 1 Realm tabs (flat top-left corner)
        var realmCardStyle = new StyleBoxFlat
        {
            BgColor = GetRealmCardBg(),
            BorderColor = palette.PaneBorder,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 0,
            CornerRadiusTopRight = radius,
            CornerRadiusBottomLeft = radius,
            CornerRadiusBottomRight = radius,
            ContentMarginLeft = 8,
            ContentMarginRight = 8,
            ContentMarginTop = 7,
            ContentMarginBottom = 8,
        };
        _realmCard.AddThemeStyleboxOverride("panel", realmCardStyle);

        // Inner Character Card: merges with Row 2 Character tabs (flat top-left corner)
        var charCardStyle = new StyleBoxFlat
        {
            BgColor = GetCharacterCardBg(),
            BorderColor = palette.PaneBorder,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 0,
            CornerRadiusTopRight = radius,
            CornerRadiusBottomLeft = radius,
            CornerRadiusBottomRight = radius,
            ContentMarginLeft = 8,
            ContentMarginRight = 8,
            ContentMarginTop = 8,
            ContentMarginBottom = 8,
        };
        _characterCard.AddThemeStyleboxOverride("panel", charCardStyle);
    }

    private void RebuildTabs()
    {
        if (!_uiBuilt) return;
        RebuildRealmRow();
        RebuildCharacterRow();
    }

    private void RebuildRealmRow()
    {
        if (!_uiBuilt || _realmTabsHost is null) return;

        foreach (Node child in _realmTabsHost.GetChildren())
        {
            _realmTabsHost.RemoveChild(child);
            child.QueueFree();
        }

        Color realmBg = GetRealmCardBg();
        var palette = _theme.ActivePalette;
        var groups = _logic.GetRealmGroups();
        foreach (var group in groups)
        {
            bool active = string.Equals(group.RealmName, _logic.ActiveRealmName, StringComparison.OrdinalIgnoreCase);
            string label = group.Characters.Count > 1
                ? $"{group.RealmName} ({group.Characters.Count})"
                : group.RealmName;

            var btn = new Button
            {
                Text = label,
                CustomMinimumSize = new Vector2(0, RealmTabHeightPx),
                SizeFlagsVertical = SizeFlags.ShrinkEnd,
                MouseFilter = MouseFilterEnum.Stop,
                FocusMode = FocusModeEnum.None,
                TooltipText = $"{group.RealmName} — {group.Characters.Count} logged-in character{(group.Characters.Count == 1 ? "" : "s")}",
            };
            btn.AddThemeFontSizeOverride("font_size", 12);
            btn.AddThemeStyleboxOverride("normal", CreateConnectedTabStyle(realmBg, active, hovered: false));
            btn.AddThemeStyleboxOverride("hover", CreateConnectedTabStyle(realmBg, active, hovered: true));
            btn.AddThemeStyleboxOverride("pressed", CreateConnectedTabStyle(realmBg, active: true, hovered: true));
            btn.AddThemeColorOverride("font_color", active ? palette.TextMain : palette.TextDim);
            btn.AddThemeColorOverride("font_hover_color", palette.TextMain);
            btn.AddThemeColorOverride("font_pressed_color", palette.TextMain);

            string capturedRealm = group.RealmName;
            btn.Pressed += () =>
            {
                var selected = _logic.SelectRealm(capturedRealm);
                RebuildTabs();
                if (selected is not null)
                {
                    CharacterTabSelected?.Invoke(selected);
                }
            };
            _realmTabsHost.AddChild(btn);
        }
    }

    private void RebuildCharacterRow()
    {
        if (!_uiBuilt || _charTabsHost is null) return;

        foreach (Node child in _charTabsHost.GetChildren())
        {
            _charTabsHost.RemoveChild(child);
            child.QueueFree();
        }

        Color charBg = GetCharacterCardBg();
        var palette = _theme.ActivePalette;
        var chars = _logic.GetActiveRealmCharacters();
        bool showBars = _displayOptions.ShowHpMpBars;
        bool showNumbers = _displayOptions.ShowHpMpNumbers;
        int tabHeight = (showBars || showNumbers) ? CharTabHeightExpandedPx : CharTabHeightCondensedPx;

        foreach (var session in chars)
        {
            bool active = string.Equals(session.CharacterKey, _logic.ActiveCharacterKey, StringComparison.OrdinalIgnoreCase);
            _charTabsHost.AddChild(BuildCharacterTabControl(session, active, tabHeight, showBars, showNumbers, charBg));
        }

        // Single '+' folder-tab directly to the right of the last character
        var plusBtn = new Button
        {
            Name = "AddCharacterTabButton",
            Text = "+",
            TooltipText = "Log in another character or create a new character",
            CustomMinimumSize = new Vector2(32, tabHeight),
            SizeFlagsVertical = SizeFlags.ShrinkEnd,
            MouseFilter = MouseFilterEnum.Stop,
            FocusMode = FocusModeEnum.None,
        };
        plusBtn.AddThemeFontSizeOverride("font_size", 14);
        plusBtn.AddThemeStyleboxOverride("normal", CreateConnectedTabStyle(charBg, active: false, hovered: false, padH: 10, padV: 4));
        plusBtn.AddThemeStyleboxOverride("hover", CreateConnectedTabStyle(charBg, active: false, hovered: true, padH: 10, padV: 4));
        plusBtn.AddThemeStyleboxOverride("pressed", CreateConnectedTabStyle(charBg, active: true, hovered: true, padH: 10, padV: 4));
        plusBtn.AddThemeColorOverride("font_color", palette.TextDim);
        plusBtn.AddThemeColorOverride("font_hover_color", palette.TextMain);
        plusBtn.Pressed += () => AddCharacterRequested?.Invoke();
        _charTabsHost.AddChild(plusBtn);
    }

    private Control BuildCharacterTabControl(
        CharacterTabSession session,
        bool active,
        int tabHeight,
        bool showBars,
        bool showNumbers,
        Color charCardBg)
    {
        var panel = new PanelContainer
        {
            CustomMinimumSize = new Vector2(0, tabHeight),
            SizeFlagsVertical = SizeFlags.ShrinkEnd,
            MouseFilter = MouseFilterEnum.Stop,
            MouseDefaultCursorShape = CursorShape.PointingHand,
            TooltipText = $"{session.Name} ({session.RealmName}) — HP {session.CurrentHp}/{session.MaxHp}" +
                          (session.MaxMp > 0 ? $" · MP {session.CurrentMp}/{session.MaxMp}" : ""),
        };

        // Seamless folder-tab style: active tab matches Character Card fill and covers its top border
        var style = CreateConnectedTabStyle(charCardBg, active: active, hovered: false, padH: 12, padV: 4);
        panel.AddThemeStyleboxOverride("panel", style);

        var row = new HBoxContainer
        {
            MouseFilter = MouseFilterEnum.Ignore,
            Alignment = AlignmentMode.Center,
        };
        row.AddThemeConstantOverride("separation", 8);
        panel.AddChild(row);

        var nameLbl = new Label
        {
            Text = RealmCharacterTabBarLogic.FormatIdentityLabel(session, _displayOptions),
            VerticalAlignment = VerticalAlignment.Center,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        nameLbl.AddThemeFontSizeOverride("font_size", 12);
        nameLbl.AddThemeColorOverride("font_color", active ? _theme.ActivePalette.TextMain : _theme.ActivePalette.TextDim);
        row.AddChild(nameLbl);

        if (showBars || showNumbers)
        {
            var vitalsBox = new HBoxContainer
            {
                MouseFilter = MouseFilterEnum.Ignore,
                Alignment = AlignmentMode.Center,
            };
            vitalsBox.AddThemeConstantOverride("separation", 6);
            row.AddChild(vitalsBox);

            vitalsBox.AddChild(BuildVitalSnippet(
                session.CurrentHp,
                Math.Max(1, session.MaxHp),
                ObsidianGlassTokens.AccentRose,
                "HP",
                showBars,
                showNumbers));

            if (session.MaxMp > 0)
            {
                vitalsBox.AddChild(BuildVitalSnippet(
                    session.CurrentMp,
                    session.MaxMp,
                    ObsidianGlassTokens.AccentCyan,
                    "MP",
                    showBars,
                    showNumbers));
            }
        }

        string capturedKey = session.CharacterKey;
        panel.GuiInput += @event =>
        {
            if (@event is InputEventMouseButton mb && mb.Pressed && mb.ButtonIndex == MouseButton.Left)
            {
                var selected = _logic.SelectCharacter(capturedKey);
                RebuildTabs();
                if (selected is not null)
                {
                    CharacterTabSelected?.Invoke(selected);
                }
            }
        };

        return panel;
    }

    private Control BuildVitalSnippet(
        int current,
        int max,
        Color fillColor,
        string prefix,
        bool showBar,
        bool showNumbers)
    {
        var box = new HBoxContainer
        {
            MouseFilter = MouseFilterEnum.Ignore,
            Alignment = AlignmentMode.Center,
        };
        box.AddThemeConstantOverride("separation", 4);

        if (showBar)
        {
            var bar = new ProgressBar
            {
                MinValue = 0,
                MaxValue = Math.Max(1, max),
                Value = Math.Clamp(current, 0, Math.Max(1, max)),
                ShowPercentage = false,
                CustomMinimumSize = new Vector2(BarWidthPx, BarHeightPx),
                SizeFlagsVertical = SizeFlags.ShrinkCenter,
                MouseFilter = MouseFilterEnum.Ignore,
            };

            var bgStyle = new StyleBoxFlat
            {
                BgColor = new Color(0.08f, 0.10f, 0.14f, 0.85f),
                CornerRadiusTopLeft = 3,
                CornerRadiusTopRight = 3,
                CornerRadiusBottomLeft = 3,
                CornerRadiusBottomRight = 3,
            };
            var fillStyle = new StyleBoxFlat
            {
                BgColor = fillColor,
                CornerRadiusTopLeft = 3,
                CornerRadiusTopRight = 3,
                CornerRadiusBottomLeft = 3,
                CornerRadiusBottomRight = 3,
            };
            bar.AddThemeStyleboxOverride("background", bgStyle);
            bar.AddThemeStyleboxOverride("fill", fillStyle);
            box.AddChild(bar);
        }

        if (showNumbers)
        {
            var lbl = new Label
            {
                Text = showBar ? $"{current}/{max}" : $"{prefix} {current}/{max}",
                VerticalAlignment = VerticalAlignment.Center,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            lbl.AddThemeFontSizeOverride("font_size", 10);
            lbl.AddThemeColorOverride("font_color", _theme.ActivePalette.TextDim);
            box.AddChild(lbl);
        }

        return box;
    }

    private void OnThemeChanged(UiThemePreset _)
    {
        if (_globalButton is not null && IsInstanceValid(_globalButton))
        {
            _theme.StyleButton(_globalButton, primary: _globalMenuOpen);
        }
        ApplyCardStyles();
        RebuildTabs();
    }
}
