using Godot;
using MudReimagined.Features.Automation;
using MudReimagined.Features.UI;
using MudReimagined.Protocol;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Persistent top-left Obsidian Glass Menu &amp; Settings Hub (F-038.1).
/// Renders an always-accessible <c>☰ Menu</c> button that expands/collapses a modular multi-tabbed
/// floating drawer supporting extensible <see cref="IHubTab"/> registration.
/// </summary>
public partial class TopLeftMenuHub : Control
{
    private const int AnchorMarginPx = 12;
    private const int MenuButtonHeightPx = 32;
    private const int DrawerWidthPx = 620;
    private const int DrawerHeightPx = 560;
    private const int MinDrawerWidthPx = 480;
    private const int MinDrawerHeightPx = 380;
    private const int DrawerTopOffsetPx = 46;
    private const int TabBarGapPx = 4;
    private const int ResizeEdgePx = 10;
    private const int ResizeCornerPx = 18;

    private readonly IObsidianGlassTheme _theme;
    private readonly List<IHubTab> _tabs = new();
    private readonly Dictionary<string, Button> _tabButtons = new(StringComparer.OrdinalIgnoreCase);

    private HBoxContainer _topButtonBar = null!;
    private Button _menuButton = null!;
    private Button? _devToolsButton;
    private Button _logoutButton = null!;
    private PanelContainer _drawerPanel = null!;
    private PanelContainer? _devToolsDrawer;
    private Control? _externalButtonBarHost;
    private Control? _attachedDevTools;
    private ConnectedTabBar _tabBar = null!;
    private Control _tabContentHost = null!;
    private bool _isResizingRight;
    private bool _isResizingBottom;
    private Vector2 _resizeStartMouse;
    private Vector2 _resizeStartSize;

    private string? _activeTabId;
    private bool _isExpanded;
    private bool _isDevToolsExpanded;
    private bool _uiBuilt;

    /// <summary>Emitted when any hub tab requests executing a MUD command (bank, who, sell junk, etc.).</summary>
    public event Action<string>? CommandRequested;

    /// <summary>Emitted when the Content Almanac requests a server search or pagination update.</summary>
    public event Action<AlmanacSearchRequest>? OnAlmanacSearchRequested;

    /// <summary>Emitted when the user updates or toggles the MegaMUD automation profile.</summary>
    public event Action<AutomationProfile>? AutomationProfileChanged;

    /// <summary>Emitted when the user updates per-character Party automation settings.</summary>
    public event Action<PartyAutomationSettings>? PartySettingsChanged;

    /// <summary>Emitted whenever the hub drawer is expanded or collapsed.</summary>
    public event Action<bool>? HubExpandedChanged;

    /// <summary>Raised when the user clicks the Logout button to return to character selection.</summary>
    public event Action? LogoutRequested;

    /// <summary>Raised when the user picks a new UI styling theme in the Customize UI tab.</summary>
    public event Action<UiThemePreset>? ThemeSelected;

    /// <summary>Raised when the user clicks "Reset Default Layout" in the Customize UI tab.</summary>
    public event Action? ResetLayoutRequested;

    /// <summary>Raised when the user toggles the dashboard card layout lock.</summary>
    public event Action<bool>? LayoutLockChanged;

    /// <summary>Built-in Currency tab (F-038.2).</summary>
    public CurrencyHubTab CurrencyTab { get; }

    /// <summary>Built-in Automation Suite tab (F-038.3 &amp; F-037.1).</summary>
    public AutomationHubTab AutomationTab { get; }

    /// <summary>Built-in Party automation &amp; formation settings tab.</summary>
    public PartyHubTab PartyTab { get; }

    /// <summary>Built-in Swing &amp; Casting Calculators tab (F-038.4).</summary>
    public CalculatorsHubTab CalculatorsTab { get; }

    /// <summary>Built-in Realm Stats, Who List &amp; Personal XP/hr tab (F-038.5 &amp; F-030).</summary>
    public RealmStatsHubTab RealmStatsTab { get; }

    /// <summary>Built-in Content Almanac tab (F-038.6 &amp; F-025).</summary>
    public AlmanacHubTab AlmanacTab { get; }

    /// <summary>Built-in Customize UI tab (themes &amp; customizable card grid layout).</summary>
    public CustomizeUiHubTab CustomizeUiTab { get; }

    /// <summary>Whether the hub drawer overlay is currently expanded.</summary>
    public bool IsExpanded => _isExpanded;

    /// <summary>Whether the expandable Dev Tools drawer is currently expanded.</summary>
    public bool IsDevToolsExpanded => _isDevToolsExpanded;

    /// <summary>
    /// Hosts the top-left Menu and Dev Tools buttons inside an external layout container
    /// (e.g., directly above the world view) rather than overlaying them on top of the 2.5D viewport.
    /// </summary>
    public void MountTopButtonBarInto(Control host)
    {
        _externalButtonBarHost = host;
        if (_uiBuilt && _topButtonBar is not null && _topButtonBar.GetParent() != host)
        {
            _topButtonBar.GetParent()?.RemoveChild(_topButtonBar);
            _topButtonBar.Position = Vector2.Zero;
            host.AddChild(_topButtonBar);
        }
    }

    /// <summary>
    /// Attaches a Dev Tools panel to an expandable "Dev Tools" button right next to the "Menu" button.
    /// </summary>
    public void AttachDevTools(Control devToolsContent)
    {
        _attachedDevTools = devToolsContent;
        if (_uiBuilt)
        {
            MountDevToolsButtonAndDrawer();
        }
    }

    /// <summary>Expands or collapses the floating Dev Tools drawer overlay.</summary>
    public void SetDevToolsExpanded(bool expanded)
    {
        _isDevToolsExpanded = expanded;
        if (_isDevToolsExpanded && _isExpanded)
        {
            SetExpanded(false);
        }

        if (_devToolsDrawer is not null)
        {
            if (_isDevToolsExpanded) PositionDrawerBelowButtons(_devToolsDrawer);
            _devToolsDrawer.Visible = _isDevToolsExpanded;
        }
        if (_devToolsButton is not null)
        {
            _devToolsButton.Text = _isDevToolsExpanded ? "✕ Dev Tools" : "🛠 Dev Tools";
            _theme.StyleButton(_devToolsButton, primary: _isDevToolsExpanded);
        }
    }

    /// <summary>Toggles the Dev Tools drawer between expanded and collapsed states.</summary>
    public void ToggleDevToolsExpanded() => SetDevToolsExpanded(!_isDevToolsExpanded);

    /// <summary>Returns true when <paramref name="globalPos"/> lies over the top-left buttons or any open drawer.</summary>
    public bool IsPointInsideInteractiveUi(Vector2 globalPos)
    {
        if (_topButtonBar is not null && _topButtonBar.Visible && _topButtonBar.GetGlobalRect().HasPoint(globalPos))
            return true;
        if (_drawerPanel is not null && _drawerPanel.Visible && _drawerPanel.GetGlobalRect().HasPoint(globalPos))
            return true;
        if (_devToolsDrawer is not null && _devToolsDrawer.Visible && _devToolsDrawer.GetGlobalRect().HasPoint(globalPos))
            return true;
        return false;
    }

    /// <summary>Returns true when any text input control inside the Menu Hub or Dev Tools drawer has keyboard focus.</summary>
    public bool HasAnyInputFocus() =>
        HasFocusedTextInputRecursive(_drawerPanel) || HasFocusedTextInputRecursive(_devToolsDrawer);

    /// <summary>Returns true when any dropdown PopupMenu inside the Menu Hub or Dev Tools drawer is open.</summary>
    public bool IsAnyPopupVisible() =>
        HasVisiblePopupRecursive(_drawerPanel) || HasVisiblePopupRecursive(_devToolsDrawer);

    /// <summary>Releases keyboard focus from any focused text input inside the Menu Hub or Dev Tools drawer.</summary>
    public void ReleaseAllInputFocus()
    {
        ReleaseTextInputFocusRecursive(_drawerPanel);
        ReleaseTextInputFocusRecursive(_devToolsDrawer);
    }

    /// <summary>Registered tabs in display order.</summary>
    public IReadOnlyList<IHubTab> RegisteredTabs => _tabs;

    /// <summary>Parameterless constructor required by Godot.</summary>
    public TopLeftMenuHub() : this(ObsidianGlassStyleFactory.Default)
    {
    }

    /// <summary>Creates the Top-Left Menu Hub bound to a dedicated per-tab theme instance.</summary>
    public TopLeftMenuHub(IObsidianGlassTheme theme)
        : this(
            theme,
            new CurrencyHubTab(theme),
            new AutomationHubTab(theme, new InMemoryAutomationProfileStore()),
            new CalculatorsHubTab(theme),
            new RealmStatsHubTab(theme, new XpRateTracker()),
            new AlmanacHubTab(theme),
            new CustomizeUiHubTab(theme))
    {
    }

    /// <summary>
    /// Creates the Top-Left Menu Hub with injected UI theme and built-in tabs.
    /// </summary>
    public TopLeftMenuHub(
        IObsidianGlassTheme theme,
        CurrencyHubTab currencyTab,
        AutomationHubTab automationTab,
        CalculatorsHubTab calculatorsTab,
        RealmStatsHubTab realmStatsTab,
        AlmanacHubTab almanacTab,
        CustomizeUiHubTab? customizeUiTab = null,
        PartyHubTab? partyTab = null)
    {
        _theme = theme;
        CurrencyTab = currencyTab;
        AutomationTab = automationTab;
        PartyTab = partyTab ?? new PartyHubTab(theme);
        CalculatorsTab = calculatorsTab;
        RealmStatsTab = realmStatsTab;
        AlmanacTab = almanacTab;
        CustomizeUiTab = customizeUiTab ?? new CustomizeUiHubTab(theme);

        Name = "TopLeftMenuHub";
        MouseFilter = MouseFilterEnum.Ignore;

        WireBuiltInTabEvents();
        RegisterTab(CurrencyTab);
        RegisterTab(AutomationTab);
        RegisterTab(PartyTab);
        RegisterTab(CalculatorsTab);
        RegisterTab(RealmStatsTab);
        RegisterTab(CustomizeUiTab);
    }

    public override void _Ready()
    {
        if (_uiBuilt) return;
        _uiBuilt = true;

        SetAnchorsPreset(LayoutPreset.FullRect);
        MouseFilter = MouseFilterEnum.Ignore;

        BuildMenuToggleButton();
        BuildDrawerOverlay();
        RebuildTabBarAndViews();

        SetExpanded(false);
        if (_tabs.Count > 0)
        {
            SelectTab(_tabs[0].TabId);
        }
    }

    /// <summary>
    /// Registers an extensible <see cref="IHubTab"/> into the hub drawer, ordered by <see cref="IHubTab.SortOrder"/>.
    /// </summary>
    public void RegisterTab(IHubTab tab)
    {
        if (_tabs.Any(t => string.Equals(t.TabId, tab.TabId, StringComparison.OrdinalIgnoreCase)))
        {
            return;
        }

        _tabs.Add(tab);
        _tabs.Sort((a, b) => a.SortOrder.CompareTo(b.SortOrder));

        if (_uiBuilt)
        {
            RebuildTabBarAndViews();
        }
    }

    /// <summary>Activates a registered tab by <paramref name="tabId"/>.</summary>
    public void SelectTab(string tabId)
    {
        var target = _tabs.FirstOrDefault(t => string.Equals(t.TabId, tabId, StringComparison.OrdinalIgnoreCase));
        if (target is null) return;

        _activeTabId = target.TabId;
        foreach (var tab in _tabs)
        {
            bool active = string.Equals(tab.TabId, _activeTabId, StringComparison.OrdinalIgnoreCase);
            tab.View.Visible = active;
        }
        if (_uiBuilt)
        {
            _tabBar.SetActiveTab(_activeTabId);
        }

        target.OnTabActivated();
    }

    /// <summary>Expands or collapses the floating hub drawer overlay.</summary>
    public void SetExpanded(bool expanded)
    {
        _isExpanded = expanded;
        if (_isExpanded && _isDevToolsExpanded)
        {
            SetDevToolsExpanded(false);
        }
        if (_uiBuilt)
        {
            if (_isExpanded) PositionDrawerBelowButtons(_drawerPanel);
            _drawerPanel.Visible = _isExpanded;
            _menuButton.Text = _isExpanded ? "✕ Settings" : "⚙ Settings";
            _theme.StyleButton(_menuButton, primary: _isExpanded);
        }

        HubExpandedChanged?.Invoke(_isExpanded);
    }

    /// <summary>Toggles the hub drawer between expanded and collapsed states.</summary>
    public void ToggleExpanded() => SetExpanded(!_isExpanded);

    /// <summary>Pushes an authoritative character state update into all relevant hub tabs.</summary>
    public void ApplyCharacterState(CharacterStateEvent state)
    {
        CurrencyTab.ApplyCarriedCopper(state.TotalCopper);
        AutomationTab.SetCharacterContext(state.Name);
        PartyTab.ApplyCharacterState(state);
        CalculatorsTab.ApplyCharacterState(state);
        RealmStatsTab.ApplyCharacterState(state);
    }

    /// <summary>Pushes an authoritative party state update into the Party settings tab.</summary>
    public void ApplyPartyState(PartyStateEvent? state, string? localPlayerName) =>
        PartyTab.ApplyPartyState(state, localPlayerName);

    /// <summary>Loads saved per-character party settings into the Party settings tab.</summary>
    public void ApplyPartySettings(PartyAutomationSettings? settings) =>
        PartyTab.ApplySettings(settings);

    /// <summary>Updates the bank balance readout on the Currency tab.</summary>
    public void ApplyBankBalance(long bankCopper) => CurrencyTab.ApplyBankCopper(bankCopper);

    /// <summary>Updates the Who list on the Realm Stats &amp; Who tab.</summary>
    public void ApplyWhoList(IReadOnlyList<WhoPlayerEntry> players, bool isMapLocal) =>
        RealmStatsTab.ApplyWhoList(players, isMapLocal);

    /// <summary>Updates the realm overview readout on the Realm Stats &amp; Who tab.</summary>
    public void ApplyRealmStats(RealmStatsSnapshot stats) => RealmStatsTab.ApplyRealmStats(stats);

    /// <summary>Applies server search results to the Content Almanac tab.</summary>
    public void ApplyAlmanacSearchResults(AlmanacSearchResponse response) =>
        AlmanacTab.ApplySearchResults(response);

    /// <summary>Displays the latest automation tick decision in the Automation tab footer.</summary>
    public void ApplyAutomationDecision(AutomationDecision decision) =>
        AutomationTab.ApplyLastDecision(decision);

    private void WireBuiltInTabEvents()
    {
        CurrencyTab.CommandRequested += cmd => CommandRequested?.Invoke(cmd);
        AutomationTab.CommandRequested += cmd => CommandRequested?.Invoke(cmd);
        AutomationTab.ProfileChanged += profile => AutomationProfileChanged?.Invoke(profile);
        PartyTab.CommandRequested += cmd => CommandRequested?.Invoke(cmd);
        PartyTab.SettingsChanged += settings => PartySettingsChanged?.Invoke(settings);
        RealmStatsTab.CommandRequested += cmd => CommandRequested?.Invoke(cmd);
        AlmanacTab.OnAlmanacSearchRequested += req => OnAlmanacSearchRequested?.Invoke(req);
        CustomizeUiTab.ThemeSelected += preset => ThemeSelected?.Invoke(preset);
        CustomizeUiTab.ResetLayoutRequested += () => ResetLayoutRequested?.Invoke();
        CustomizeUiTab.LayoutLockChanged += locked => LayoutLockChanged?.Invoke(locked);
    }

    private void BuildMenuToggleButton()
    {
        _topButtonBar = new HBoxContainer
        {
            Name = "TopLeftMenuButtonBar",
            Position = _externalButtonBarHost is null ? new Vector2(AnchorMarginPx, AnchorMarginPx) : Vector2.Zero,
            MouseFilter = MouseFilterEnum.Pass,
        };
        _topButtonBar.AddThemeConstantOverride("separation", 6);
        if (_externalButtonBarHost is not null)
        {
            _externalButtonBarHost.AddChild(_topButtonBar);
        }
        else
        {
            AddChild(_topButtonBar);
        }

        _menuButton = new Button
        {
            Name = "TopLeftMenuButton",
            Text = "⚙ Settings",
            CustomMinimumSize = new Vector2(100, MenuButtonHeightPx),
            MouseFilter = MouseFilterEnum.Stop,
        };
        _theme.StyleButton(_menuButton, primary: false);
        _menuButton.Pressed += ToggleExpanded;
        _topButtonBar.AddChild(_menuButton);

        if (_attachedDevTools is not null)
        {
            MountDevToolsButtonAndDrawer();
        }

        MountLogoutButton();
    }

    private void MountLogoutButton()
    {
        if (_logoutButton is not null) return;

        _logoutButton = new Button
        {
            Name = "TopLeftLogoutButton",
            Text = "Logout",
            Icon = ObsidianGlassStyleFactory.CreateExitIconTexture(),
            CustomMinimumSize = new Vector2(96, MenuButtonHeightPx),
            MouseFilter = MouseFilterEnum.Stop,
            TooltipText = "Leave realm and return to Character Select",
        };
        _theme.StyleButton(_logoutButton, primary: false);
        _logoutButton.Pressed += () =>
        {
            SetExpanded(false);
            SetDevToolsExpanded(false);
            LogoutRequested?.Invoke();
        };
        _topButtonBar.AddChild(_logoutButton);
    }

    private void PositionDrawerBelowButtons(Control drawer)
    {
        if (_topButtonBar is not null && _topButtonBar.IsInsideTree())
        {
            var barRect = _topButtonBar.GetGlobalRect();
            drawer.Position = new Vector2(barRect.Position.X, barRect.End.Y + 6f);
        }
        else
        {
            drawer.Position = new Vector2(AnchorMarginPx, AnchorMarginPx + DrawerTopOffsetPx);
        }
    }

    private void MountDevToolsButtonAndDrawer()
    {
        if (_attachedDevTools is null || _devToolsButton is not null) return;

        _devToolsButton = new Button
        {
            Name = "TopLeftDevToolsButton",
            Text = "🛠 Dev Tools",
            CustomMinimumSize = new Vector2(106, MenuButtonHeightPx),
            MouseFilter = MouseFilterEnum.Stop,
        };
        _theme.StyleButton(_devToolsButton, primary: false);
        _devToolsButton.Pressed += ToggleDevToolsExpanded;
        _topButtonBar.AddChild(_devToolsButton);
        if (_logoutButton is not null && _logoutButton.GetParent() == _topButtonBar)
        {
            _topButtonBar.MoveChild(_logoutButton, _topButtonBar.GetChildCount() - 1);
        }

        _devToolsDrawer = new PanelContainer
        {
            Name = "TopLeftDevToolsDrawer",
            Position = new Vector2(AnchorMarginPx, AnchorMarginPx + DrawerTopOffsetPx),
            CustomMinimumSize = new Vector2(780, 68),
            Visible = false,
            MouseFilter = MouseFilterEnum.Stop,
        };
        AddChild(_devToolsDrawer);

        var contentHost = _theme.ApplyFloatingPane(
            _devToolsDrawer,
            accent: ObsidianSpecularAccent.Amber,
            headerHeightPx: ObsidianGlassTokens.PaneHeaderHeightPx,
            contentMarginH: 10,
            contentMarginV: 8);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 6);
        contentHost.AddChild(vbox);

        var headerRow = _theme.CreatePaneHeader("DEVELOPER TOOLS", out _, "Debug", ObsidianSpecularAccent.Amber);
        var closeBtn = new Button { Text = "✕" };
        _theme.StyleButton(closeBtn, primary: false);
        closeBtn.Pressed += () => SetDevToolsExpanded(false);
        headerRow.AddChild(closeBtn);
        vbox.AddChild(headerRow);

        _attachedDevTools.GetParent()?.RemoveChild(_attachedDevTools);
        vbox.AddChild(_attachedDevTools);
    }

    private static bool HasFocusedTextInputRecursive(Node? root)
    {
        if (root is null || !IsInstanceValid(root)) return false;
        if (root is Control c && !c.Visible) return false;
        if (root is LineEdit le && le.HasFocus()) return true;
        if (root is TextEdit te && te.HasFocus()) return true;
        if (root is SpinBox sb && sb.GetLineEdit().HasFocus()) return true;
        foreach (Node child in root.GetChildren())
        {
            if (HasFocusedTextInputRecursive(child)) return true;
        }
        return false;
    }

    private static bool HasVisiblePopupRecursive(Node? root)
    {
        if (root is null || !IsInstanceValid(root)) return false;
        if (root is OptionButton ob && ob.GetPopup().Visible) return true;
        if (root is MenuButton mb && mb.GetPopup().Visible) return true;
        if (root is PopupMenu pm && pm.Visible) return true;
        foreach (Node child in root.GetChildren())
        {
            if (HasVisiblePopupRecursive(child)) return true;
        }
        return false;
    }

    private static void ReleaseTextInputFocusRecursive(Node? root)
    {
        if (root is null || !IsInstanceValid(root)) return;
        if (root is LineEdit le && le.HasFocus()) le.ReleaseFocus();
        else if (root is TextEdit te && te.HasFocus()) te.ReleaseFocus();
        else if (root is SpinBox sb && sb.GetLineEdit().HasFocus()) sb.GetLineEdit().ReleaseFocus();
        foreach (Node child in root.GetChildren())
        {
            ReleaseTextInputFocusRecursive(child);
        }
    }

    private void BuildDrawerOverlay()
    {
        _drawerPanel = new PanelContainer
        {
            Name = "TopLeftMenuHubDrawer",
            Position = new Vector2(AnchorMarginPx, AnchorMarginPx + DrawerTopOffsetPx),
            Size = new Vector2(DrawerWidthPx, DrawerHeightPx),
            CustomMinimumSize = new Vector2(MinDrawerWidthPx, MinDrawerHeightPx),
            MouseFilter = MouseFilterEnum.Stop,
        };
        _drawerPanel.GuiInput += OnDrawerGuiInput;
        AddChild(_drawerPanel);

        var contentHost = _theme.ApplyFloatingPane(
            _drawerPanel,
            accent: ObsidianSpecularAccent.Cyan,
            headerHeightPx: ObsidianGlassTokens.PaneHeaderHeightPx + 4);

        var rootVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        rootVBox.AddThemeConstantOverride("separation", 8);
        contentHost.AddChild(rootVBox);

        var headerRow = _theme.CreatePaneHeader("ADVENTURER HUB", out _, null, ObsidianSpecularAccent.Cyan);
        var closeBtn = new Button { Text = "✕" };
        _theme.StyleButton(closeBtn, primary: false);
        closeBtn.Pressed += () => SetExpanded(false);
        headerRow.AddChild(closeBtn);
        rootVBox.AddChild(headerRow);

        var tabGroup = new VBoxContainer
        {
            Name = "CharacterHubTabGroup",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        tabGroup.AddThemeConstantOverride("separation", 0);
        rootVBox.AddChild(tabGroup);

        _tabBar = new ConnectedTabBar(_theme)
        {
            Name = "CharacterHubTabBar",
        };
        tabGroup.AddChild(_tabBar);

        var tabContentCard = new PanelContainer
        {
            Name = "CharacterHubTabContentCard",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            ZIndex = 0,
        };
        _theme.StyleTabContentCard(tabContentCard, padH: 10, padV: 10);
        tabGroup.AddChild(tabContentCard);

        _tabContentHost = new MarginContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        tabContentCard.AddChild(_tabContentHost);

        // Subtle bottom-right resize grip indicator so players know the hub is drag-resizable
        var footerRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        var spacer = new Control { SizeFlagsHorizontal = SizeFlags.ExpandFill, MouseFilter = MouseFilterEnum.Ignore };
        footerRow.AddChild(spacer);
        var gripLabel = new Label
        {
            Text = "◢",
            TooltipText = "Drag corner or edges to resize",
            MouseFilter = MouseFilterEnum.Stop,
            MouseDefaultCursorShape = CursorShape.Fdiagsize,
        };
        gripLabel.AddThemeFontSizeOverride("font_size", 11);
        gripLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        gripLabel.GuiInput += OnCornerGripGuiInput;
        footerRow.AddChild(gripLabel);
        rootVBox.AddChild(footerRow);
    }

    private void OnCornerGripGuiInput(InputEvent @event)
    {
        if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left)
        {
            if (mb.Pressed)
            {
                _isResizingRight = true;
                _isResizingBottom = true;
                _resizeStartMouse = GetViewport().GetMousePosition();
                _resizeStartSize = _drawerPanel.Size;
                GetViewport().SetInputAsHandled();
            }
            else
            {
                _isResizingRight = false;
                _isResizingBottom = false;
            }
        }
        else if (@event is InputEventMouseMotion && (_isResizingRight || _isResizingBottom))
        {
            ApplyDrawerResize(GetViewport().GetMousePosition());
            GetViewport().SetInputAsHandled();
        }
    }

    private void OnDrawerGuiInput(InputEvent @event)
    {
        if (_drawerPanel is null || !_drawerPanel.Visible) return;

        if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left)
        {
            if (mb.Pressed)
            {
                Vector2 local = mb.Position;
                Vector2 sz = _drawerPanel.Size;
                bool nearRight = local.X >= sz.X - ResizeEdgePx;
                bool nearBottom = local.Y >= sz.Y - ResizeEdgePx;
                bool nearCorner = local.X >= sz.X - ResizeCornerPx && local.Y >= sz.Y - ResizeCornerPx;

                if (nearCorner || nearRight || nearBottom)
                {
                    _isResizingRight = nearCorner || nearRight;
                    _isResizingBottom = nearCorner || nearBottom;
                    _resizeStartMouse = GetViewport().GetMousePosition();
                    _resizeStartSize = sz;
                    GetViewport().SetInputAsHandled();
                }
            }
            else if (_isResizingRight || _isResizingBottom)
            {
                _isResizingRight = false;
                _isResizingBottom = false;
                GetViewport().SetInputAsHandled();
            }
        }
        else if (@event is InputEventMouseMotion mm)
        {
            if (_isResizingRight || _isResizingBottom)
            {
                ApplyDrawerResize(GetViewport().GetMousePosition());
                GetViewport().SetInputAsHandled();
            }
            else
            {
                Vector2 local = mm.Position;
                Vector2 sz = _drawerPanel.Size;
                bool nearRight = local.X >= sz.X - ResizeEdgePx;
                bool nearBottom = local.Y >= sz.Y - ResizeEdgePx;
                bool nearCorner = local.X >= sz.X - ResizeCornerPx && local.Y >= sz.Y - ResizeCornerPx;
                _drawerPanel.MouseDefaultCursorShape = nearCorner
                    ? CursorShape.Fdiagsize
                    : nearRight
                        ? CursorShape.Hsize
                        : nearBottom
                            ? CursorShape.Vsize
                            : CursorShape.Arrow;
            }
        }
    }

    private void ApplyDrawerResize(Vector2 currentMouseGlobal)
    {
        Vector2 delta = currentMouseGlobal - _resizeStartMouse;
        Vector2 vpSize = GetViewportRect().Size;
        float maxW = MathF.Max(MinDrawerWidthPx, vpSize.X - _drawerPanel.Position.X - AnchorMarginPx);
        float maxH = MathF.Max(MinDrawerHeightPx, vpSize.Y - _drawerPanel.Position.Y - AnchorMarginPx);

        float newW = _isResizingRight
            ? Math.Clamp(_resizeStartSize.X + delta.X, MinDrawerWidthPx, maxW)
            : _drawerPanel.Size.X;
        float newH = _isResizingBottom
            ? Math.Clamp(_resizeStartSize.Y + delta.Y, MinDrawerHeightPx, maxH)
            : _drawerPanel.Size.Y;

        _drawerPanel.Size = new Vector2(newW, newH);
        _tabBar.QueueRelayout();
    }

    private void RebuildTabBarAndViews()
    {
        _tabBar.ClearTabs();
        _tabButtons.Clear();

        foreach (var tab in _tabs)
        {
            var btn = new Button
            {
                Text = $"{tab.IconGlyph} {tab.DisplayTitle}",
                FocusMode = FocusModeEnum.None,
            };
            btn.AddThemeFontSizeOverride("font_size", 11);
            string capturedId = tab.TabId;
            btn.Pressed += () => SelectTab(capturedId);
            _tabButtons[tab.TabId] = btn;
            _tabBar.AddTabButton(tab.TabId, btn);

            if (tab.View.GetParent() != _tabContentHost)
            {
                tab.View.GetParent()?.RemoveChild(tab.View);
                _tabContentHost.AddChild(tab.View);
            }

            bool isActive = string.Equals(tab.TabId, _activeTabId, StringComparison.OrdinalIgnoreCase);
            tab.View.Visible = isActive;
        }

        if (!string.IsNullOrEmpty(_activeTabId))
        {
            _tabBar.SetActiveTab(_activeTabId);
        }
    }
}
