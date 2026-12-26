using Godot;
using MudReimagined.Features.UI;
using MudReimagined.Protocol;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Lightweight entry for a player displayed in the Map-local or Realm-wide Who list (F-030.1).
/// </summary>
public readonly record struct WhoPlayerEntry(
    string Name,
    int Level,
    string ClassName,
    string LocationName,
    int MapNumber = 0);

/// <summary>
/// High-level realm telemetry displayed in the Realm Stats card (F-038.5).
/// </summary>
public readonly record struct RealmStatsSnapshot(
    string RealmName,
    int OnlinePlayers,
    int TotalWorldRooms,
    string CurrentZoneName,
    int CurrentMapNumber);

/// <summary>
/// Realm Stats, Map-local vs Realm-wide "Who" list, and Personal XP/hr tracker tab
/// (F-038.5 &amp; F-030).
/// </summary>
public partial class RealmStatsHubTab : VBoxContainer, IHubTab
{
    public const string Id = "realm_stats";

    private const int SectionGapPx = 8;

    private readonly IObsidianGlassTheme _theme;
    private readonly XpRateTracker _xpTracker;

    private Label _realmStatsLabel = null!;
    private Label _xpStatsLabel = null!;
    private Button _whoMapBtn = null!;
    private Button _whoRealmBtn = null!;
    private Label _whoScopeBadge = null!;
    private VBoxContainer _whoListBox = null!;

    private bool _isMapLocalScope = true;
    private long _lastXp;
    private long _lastNextLevelXp;
    private RealmStatsSnapshot _realmStats = new("Silvermere Realm", 1, 0, "Unknown", 1);
    private IReadOnlyList<WhoPlayerEntry> _whoEntries = Array.Empty<WhoPlayerEntry>();
    private bool _uiBuilt;

    /// <summary>Emitted when the user toggles or refreshes the Who list (<c>who map</c> / <c>who</c>).</summary>
    public event Action<string>? CommandRequested;

    /// <inheritdoc />
    public string TabId => Id;

    /// <inheritdoc />
    public string DisplayTitle => "Realm & Who";

    /// <inheritdoc />
    public string IconGlyph => "✦";

    /// <inheritdoc />
    public int SortOrder => 40;

    /// <inheritdoc />
    public Control View => this;

    /// <summary>Exposes the underlying <see cref="XpRateTracker"/> for telemetry inspection.</summary>
    public XpRateTracker XpTracker => _xpTracker;

    /// <summary>Parameterless constructor required by Godot.</summary>
    public RealmStatsHubTab() : this(ObsidianGlassStyleFactory.Default, new XpRateTracker()) { }

    /// <summary>Creates the Realm Stats &amp; Who tab with injected theme and XP rate tracker.</summary>
    public RealmStatsHubTab(IObsidianGlassTheme theme, XpRateTracker xpTracker)
    {
        _theme = theme;
        _xpTracker = xpTracker;
        Name = "RealmStatsHubTab";
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        SizeFlagsVertical = SizeFlags.ExpandFill;
    }

    public override void _Ready()
    {
        if (_uiBuilt) return;
        _uiBuilt = true;

        AddThemeConstantOverride("separation", SectionGapPx);

        var scroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        AddChild(scroll);

        var pad = new MarginContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        pad.AddThemeConstantOverride("margin_left", 8);
        pad.AddThemeConstantOverride("margin_right", 10);
        pad.AddThemeConstantOverride("margin_top", 6);
        pad.AddThemeConstantOverride("margin_bottom", 8);
        scroll.AddChild(pad);

        var content = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        content.AddThemeConstantOverride("separation", SectionGapPx);
        pad.AddChild(content);

        BuildRealmStatsCard(content);
        BuildXpRateCard(content);
        content.AddChild(_theme.CreateDivider());
        BuildWhoListSection(content);

        RefreshRealmStats();
        RefreshXpDisplay();
        RefreshWhoList();
    }

    /// <inheritdoc />
    public void OnTabActivated()
    {
        if (_uiBuilt)
        {
            RefreshXpDisplay();
            RequestWhoRefresh();
        }
    }

    /// <summary>Records latest character XP and updates the Personal XP/hr &amp; Time-to-Level readout.</summary>
    public void ApplyCharacterState(CharacterStateEvent state)
    {
        _lastXp = state.Experience;
        _lastNextLevelXp = state.NextLevelExperience;
        _xpTracker.RecordXp(_lastXp, _lastNextLevelXp);
        if (_uiBuilt)
        {
            RefreshXpDisplay();
        }
    }

    /// <summary>Updates realm-wide metadata shown in the top stats card.</summary>
    public void ApplyRealmStats(RealmStatsSnapshot stats)
    {
        _realmStats = stats;
        if (_uiBuilt)
        {
            RefreshRealmStats();
        }
    }

    /// <summary>Populates the Who list with players from either map-local or realm-wide queries.</summary>
    public void ApplyWhoList(IReadOnlyList<WhoPlayerEntry> players, bool isMapLocal)
    {
        _isMapLocalScope = isMapLocal;
        _whoEntries = players;
        if (_uiBuilt)
        {
            UpdateScopeButtons();
            RefreshWhoList();
        }
    }

    private void BuildRealmStatsCard(VBoxContainer parent)
    {
        var card = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        card.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 10, padV: 8));
        parent.AddChild(card);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 4);
        card.AddChild(vbox);

        var title = new Label { Text = "REALM OVERVIEW" };
        title.AddThemeFontSizeOverride("font_size", 11);
        title.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        vbox.AddChild(title);

        _realmStatsLabel = new Label { AutowrapMode = TextServer.AutowrapMode.WordSmart };
        _realmStatsLabel.AddThemeFontSizeOverride("font_size", 12);
        _realmStatsLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        vbox.AddChild(_realmStatsLabel);
    }

    private void BuildXpRateCard(VBoxContainer parent)
    {
        var card = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        card.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: true, padH: 10, padV: 8));
        parent.AddChild(card);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 6);
        card.AddChild(vbox);

        var headerRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddChild(headerRow);

        var title = new Label
        {
            Text = "PERSONAL XP / HR & TIME TO LEVEL",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        title.AddThemeFontSizeOverride("font_size", 11);
        title.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        headerRow.AddChild(title);

        var resetBtn = new Button { Text = "Reset Session" };
        _theme.StyleButton(resetBtn, primary: false);
        resetBtn.Pressed += () =>
        {
            _xpTracker.Reset(_lastXp);
            RefreshXpDisplay();
        };
        headerRow.AddChild(resetBtn);

        _xpStatsLabel = new Label { AutowrapMode = TextServer.AutowrapMode.WordSmart };
        _xpStatsLabel.AddThemeFontSizeOverride("font_size", 12);
        _xpStatsLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        vbox.AddChild(_xpStatsLabel);
    }

    private void BuildWhoListSection(VBoxContainer parent)
    {
        var controls = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        controls.AddThemeConstantOverride("separation", 6);
        parent.AddChild(controls);

        _whoMapBtn = new Button { Text = "Who (Map)", SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _whoMapBtn.Pressed += () =>
        {
            _isMapLocalScope = true;
            UpdateScopeButtons();
            RequestWhoRefresh();
        };
        controls.AddChild(_whoMapBtn);

        _whoRealmBtn = new Button { Text = "Who (Realm)", SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _whoRealmBtn.Pressed += () =>
        {
            _isMapLocalScope = false;
            UpdateScopeButtons();
            RequestWhoRefresh();
        };
        controls.AddChild(_whoRealmBtn);

        var refreshBtn = new Button { Text = "↻" };
        _theme.StyleButton(refreshBtn, primary: false);
        refreshBtn.Pressed += RequestWhoRefresh;
        controls.AddChild(refreshBtn);

        _whoScopeBadge = new Label { Text = "Showing Map-Local Adventurers (0)" };
        _whoScopeBadge.AddThemeFontSizeOverride("font_size", 11);
        _whoScopeBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        parent.AddChild(_whoScopeBadge);

        _whoListBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _whoListBox.AddThemeConstantOverride("separation", 4);
        parent.AddChild(_whoListBox);

        UpdateScopeButtons();
    }

    private void UpdateScopeButtons()
    {
        _theme.StyleButton(_whoMapBtn, primary: _isMapLocalScope);
        _theme.StyleButton(_whoRealmBtn, primary: !_isMapLocalScope);
    }

    private void RequestWhoRefresh()
    {
        CommandRequested?.Invoke(_isMapLocalScope ? "who map" : "who");
    }

    private void RefreshRealmStats()
    {
        _realmStatsLabel.Text =
            $"Realm: {_realmStats.RealmName}\n" +
            $"Online Players: {_realmStats.OnlinePlayers}  •  World Rooms: {_realmStats.TotalWorldRooms:N0}\n" +
            $"Current Zone: {_realmStats.CurrentZoneName} (Map {_realmStats.CurrentMapNumber})";
    }

    private void RefreshXpDisplay()
    {
        var snap = _xpTracker.GetSnapshot(_lastXp, _lastNextLevelXp);
        string eta = XpRateTracker.FormatDuration(snap.EstimatedTimeToNextLevel);
        string elapsed = XpRateTracker.FormatDuration(snap.SessionElapsed);
        _xpStatsLabel.Text =
            $"Session XP Gained: {snap.SessionXpGained:N0}  (Elapsed: {elapsed})\n" +
            $"Session Rate: {snap.SessionXpPerHour:N0} XP/hr  •  Rolling (15m): {snap.RollingXpPerHour:N0} XP/hr\n" +
            $"Remaining to Next Level: {snap.XpRemainingToNextLevel:N0} XP  •  ETA: {eta}";
    }

    private void RefreshWhoList()
    {
        foreach (Node child in _whoListBox.GetChildren())
        {
            child.QueueFree();
        }

        string scopeLabel = _isMapLocalScope ? "Map-Local" : "Realm-Wide";
        _whoScopeBadge.Text = $"Showing {scopeLabel} Adventurers ({_whoEntries.Count})";

        if (_whoEntries.Count == 0)
        {
            var empty = new Label { Text = "No players reported yet. Click refresh to query the realm." };
            empty.AddThemeFontSizeOverride("font_size", 11);
            empty.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            _whoListBox.AddChild(empty);
            return;
        }

        foreach (var entry in _whoEntries)
        {
            var rowCard = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            rowCard.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 8, padV: 5));

            var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            row.AddThemeConstantOverride("separation", 8);
            rowCard.AddChild(row);

            var nameLbl = new Label
            {
                Text = $"{entry.Name}  (Lvl {entry.Level} {entry.ClassName})",
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                ClipText = true,
            };
            nameLbl.AddThemeFontSizeOverride("font_size", 12);
            nameLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
            row.AddChild(nameLbl);

            var locLbl = new Label { Text = entry.LocationName };
            locLbl.AddThemeFontSizeOverride("font_size", 11);
            locLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
            row.AddChild(locLbl);

            _whoListBox.AddChild(rowCard);
        }
    }
}
