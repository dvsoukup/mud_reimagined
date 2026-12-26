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
    private const int MenuButtonHeightPx = 34;
    private const int DrawerWidthPx = 560;
    private const int DrawerHeightPx = 540;
    private const int DrawerTopOffsetPx = 44;
    private const int TabBarGapPx = 4;

    private readonly IObsidianGlassTheme _theme;
    private readonly List<IHubTab> _tabs = new();
    private readonly Dictionary<string, Button> _tabButtons = new(StringComparer.OrdinalIgnoreCase);

    private Button _menuButton = null!;
    private PanelContainer _drawerPanel = null!;
    private HBoxContainer _tabBar = null!;
    private Control _tabContentHost = null!;

    private string? _activeTabId;
    private bool _isExpanded;
    private bool _uiBuilt;

    /// <summary>Emitted when any hub tab requests executing a MUD command (bank, who, sell junk, etc.).</summary>
    public event Action<string>? CommandRequested;

    /// <summary>Emitted when the Content Almanac requests a server search or pagination update.</summary>
    public event Action<AlmanacSearchRequest>? OnAlmanacSearchRequested;

    /// <summary>Emitted when the user updates or toggles the MegaMUD automation profile.</summary>
    public event Action<AutomationProfile>? AutomationProfileChanged;

    /// <summary>Emitted whenever the hub drawer is expanded or collapsed.</summary>
    public event Action<bool>? HubExpandedChanged;

    /// <summary>Built-in Currency tab (F-038.2).</summary>
    public CurrencyHubTab CurrencyTab { get; }

    /// <summary>Built-in Automation Suite tab (F-038.3 &amp; F-037.1).</summary>
    public AutomationHubTab AutomationTab { get; }

    /// <summary>Built-in Swing &amp; Casting Calculators tab (F-038.4).</summary>
    public CalculatorsHubTab CalculatorsTab { get; }

    /// <summary>Built-in Realm Stats, Who List &amp; Personal XP/hr tab (F-038.5 &amp; F-030).</summary>
    public RealmStatsHubTab RealmStatsTab { get; }

    /// <summary>Built-in Content Almanac tab (F-038.6 &amp; F-025).</summary>
    public AlmanacHubTab AlmanacTab { get; }

    /// <summary>Whether the hub drawer overlay is currently expanded.</summary>
    public bool IsExpanded => _isExpanded;

    /// <summary>Registered tabs in display order.</summary>
    public IReadOnlyList<IHubTab> RegisteredTabs => _tabs;

    /// <summary>Parameterless constructor required by Godot.</summary>
    public TopLeftMenuHub()
        : this(
            ObsidianGlassStyleFactory.Default,
            new CurrencyHubTab(ObsidianGlassStyleFactory.Default),
            new AutomationHubTab(ObsidianGlassStyleFactory.Default, new InMemoryAutomationProfileStore()),
            new CalculatorsHubTab(ObsidianGlassStyleFactory.Default),
            new RealmStatsHubTab(ObsidianGlassStyleFactory.Default, new XpRateTracker()),
            new AlmanacHubTab(ObsidianGlassStyleFactory.Default))
    {
    }

    /// <summary>
    /// Creates the Top-Left Menu Hub with injected Obsidian Glass theme and built-in tabs.
    /// </summary>
    public TopLeftMenuHub(
        IObsidianGlassTheme theme,
        CurrencyHubTab currencyTab,
        AutomationHubTab automationTab,
        CalculatorsHubTab calculatorsTab,
        RealmStatsHubTab realmStatsTab,
        AlmanacHubTab almanacTab)
    {
        _theme = theme;
        CurrencyTab = currencyTab;
        AutomationTab = automationTab;
        CalculatorsTab = calculatorsTab;
        RealmStatsTab = realmStatsTab;
        AlmanacTab = almanacTab;

        Name = "TopLeftMenuHub";
        MouseFilter = MouseFilterEnum.Ignore;

        WireBuiltInTabEvents();
        RegisterTab(CurrencyTab);
        RegisterTab(AutomationTab);
        RegisterTab(CalculatorsTab);
        RegisterTab(RealmStatsTab);
        RegisterTab(AlmanacTab);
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
            if (_tabButtons.TryGetValue(tab.TabId, out var btn))
            {
                _theme.StyleButton(btn, primary: active);
            }
        }

        target.OnTabActivated();
    }

    /// <summary>Expands or collapses the floating hub drawer overlay.</summary>
    public void SetExpanded(bool expanded)
    {
        _isExpanded = expanded;
        if (_uiBuilt)
        {
            _drawerPanel.Visible = _isExpanded;
            _menuButton.Text = _isExpanded ? "✕ Menu" : "☰ Menu";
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
        CalculatorsTab.ApplyCharacterState(state);
        RealmStatsTab.ApplyCharacterState(state);
    }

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
        RealmStatsTab.CommandRequested += cmd => CommandRequested?.Invoke(cmd);
        AlmanacTab.OnAlmanacSearchRequested += req => OnAlmanacSearchRequested?.Invoke(req);
    }

    private void BuildMenuToggleButton()
    {
        _menuButton = new Button
        {
            Name = "TopLeftMenuButton",
            Text = "☰ Menu",
            Position = new Vector2(AnchorMarginPx, AnchorMarginPx),
            CustomMinimumSize = new Vector2(96, MenuButtonHeightPx),
            MouseFilter = MouseFilterEnum.Stop,
        };
        _theme.StyleButton(_menuButton, primary: false);
        _menuButton.Pressed += ToggleExpanded;
        AddChild(_menuButton);
    }

    private void BuildDrawerOverlay()
    {
        _drawerPanel = new PanelContainer
        {
            Name = "TopLeftMenuHubDrawer",
            Position = new Vector2(AnchorMarginPx, AnchorMarginPx + DrawerTopOffsetPx),
            Size = new Vector2(DrawerWidthPx, DrawerHeightPx),
            CustomMinimumSize = new Vector2(DrawerWidthPx, DrawerHeightPx),
            MouseFilter = MouseFilterEnum.Stop,
        };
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

        var headerRow = _theme.CreatePaneHeader("ADVENTURER HUB", out _, "F-038", ObsidianSpecularAccent.Cyan);
        var closeBtn = new Button { Text = "✕" };
        _theme.StyleButton(closeBtn, primary: false);
        closeBtn.Pressed += () => SetExpanded(false);
        headerRow.AddChild(closeBtn);
        rootVBox.AddChild(headerRow);

        _tabBar = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _tabBar.AddThemeConstantOverride("separation", TabBarGapPx);
        rootVBox.AddChild(_tabBar);

        rootVBox.AddChild(_theme.CreateDivider());

        _tabContentHost = new MarginContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        rootVBox.AddChild(_tabContentHost);
    }

    private void RebuildTabBarAndViews()
    {
        foreach (Node child in _tabBar.GetChildren())
        {
            child.QueueFree();
        }
        _tabButtons.Clear();

        foreach (var tab in _tabs)
        {
            var btn = new Button
            {
                Text = $"{tab.IconGlyph} {tab.DisplayTitle}",
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            string capturedId = tab.TabId;
            btn.Pressed += () => SelectTab(capturedId);
            _tabButtons[tab.TabId] = btn;
            _tabBar.AddChild(btn);

            if (tab.View.GetParent() != _tabContentHost)
            {
                tab.View.GetParent()?.RemoveChild(tab.View);
                _tabContentHost.AddChild(tab.View);
            }

            bool isActive = string.Equals(tab.TabId, _activeTabId, StringComparison.OrdinalIgnoreCase);
            tab.View.Visible = isActive;
            _theme.StyleButton(btn, primary: isActive);
        }
    }
}
