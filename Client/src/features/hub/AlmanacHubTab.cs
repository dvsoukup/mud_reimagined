using Godot;
using MudReimagined.Features.UI;
using MudReimagined.Protocol;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Visually appealing, searchable, filterable, and sortable Content Almanac tab (F-038.6 &amp; F-025).
/// Supports category tabs (Items, Rooms, Monsters, Spells), sort column and ASC/DESC controls,
/// pagination, and live server query emission via <see cref="OnAlmanacSearchRequested"/>.
/// </summary>
public partial class AlmanacHubTab : VBoxContainer, IHubTab
{
    public const string Id = "almanac";

    public const int DefaultPageSize = 20;

    private const int SectionGapPx = 7;
    private const int RowGapPx = 6;
    private const int MaxFilterLevel = 200;

    private static readonly (string CategoryKey, string Label)[] Categories =
    {
        ("ITEMS", "Items"),
        ("ROOMS", "Rooms"),
        ("MONSTERS", "Monsters"),
        ("SPELLS", "Spells"),
    };

    private static readonly (string SortKey, string Label)[] SortColumns =
    {
        ("NAME", "Name"),
        ("LEVEL", "Level"),
        ("VALUE", "Value"),
        ("WEIGHT", "Weight"),
        ("DAMAGE", "Damage"),
        ("AC", "Armor Class"),
        ("MANA_COST", "Mana Cost"),
        ("MAP_NUMBER", "Map #"),
    };

    private readonly IObsidianGlassTheme _theme;
    private readonly Dictionary<string, Button> _categoryButtons = new(StringComparer.OrdinalIgnoreCase);

    private LineEdit _searchInput = null!;
    private LineEdit _filterTypeInput = null!;
    private SpinBox _minLevelSpin = null!;
    private SpinBox _maxLevelSpin = null!;
    private OptionButton _sortByOption = null!;
    private Button _sortDirButton = null!;
    private Label _summaryLabel = null!;
    private VBoxContainer _resultsList = null!;
    private Button _prevPageBtn = null!;
    private Button _nextPageBtn = null!;
    private Label _pageLabel = null!;

    private string _activeCategory = "ITEMS";
    private bool _sortAscending = true;
    private int _currentPage = 1;
    private int _totalPages = 1;
    private bool _uiBuilt;

    /// <summary>Emitted whenever the user searches, switches categories, changes sorting, or paginates.</summary>
    public event Action<AlmanacSearchRequest>? OnAlmanacSearchRequested;

    /// <inheritdoc />
    public string TabId => Id;

    /// <inheritdoc />
    public string DisplayTitle => "Almanac";

    /// <inheritdoc />
    public string IconGlyph => "📖";

    /// <inheritdoc />
    public int SortOrder => 50;

    /// <inheritdoc />
    public Control View => this;

    /// <summary>Parameterless constructor required by Godot.</summary>
    public AlmanacHubTab() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the Content Almanac tab with injected Obsidian Glass theme.</summary>
    public AlmanacHubTab(IObsidianGlassTheme theme)
    {
        _theme = theme;
        Name = "AlmanacHubTab";
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        SizeFlagsVertical = SizeFlags.ExpandFill;
    }

    public override void _Ready()
    {
        if (_uiBuilt) return;
        _uiBuilt = true;

        AddThemeConstantOverride("separation", SectionGapPx);

        BuildCategoryBar();
        BuildSearchAndFilterControls();
        BuildResultsRegion();
        BuildPaginationBar();

        UpdateCategoryButtonStyles();
        UpdatePaginationButtons();
    }

    /// <inheritdoc />
    public void OnTabActivated()
    {
        if (_uiBuilt)
        {
            EmitSearchRequest(resetPage: false);
        }
    }

    /// <summary>Builds a Protobuf <see cref="AlmanacSearchRequest"/> from the current UI filter state.</summary>
    public AlmanacSearchRequest BuildCurrentRequest()
    {
        int selectedSortIdx = _uiBuilt && _sortByOption.Selected >= 0 && _sortByOption.Selected < SortColumns.Length
            ? _sortByOption.Selected
            : 0;

        return new AlmanacSearchRequest
        {
            Category = _activeCategory,
            Query = _uiBuilt ? _searchInput.Text.Trim() : string.Empty,
            FilterType = _uiBuilt ? _filterTypeInput.Text.Trim() : string.Empty,
            SortBy = SortColumns[selectedSortIdx].SortKey,
            SortDir = _sortAscending ? "ASC" : "DESC",
            MinLevel = _uiBuilt ? (int)_minLevelSpin.Value : 0,
            MaxLevel = _uiBuilt ? (int)_maxLevelSpin.Value : 0,
            Page = Math.Max(1, _currentPage),
            PageSize = DefaultPageSize,
        };
    }

    /// <summary>Renders the server's <see cref="AlmanacSearchResponse"/> into the Obsidian Glass results list.</summary>
    public void ApplySearchResults(AlmanacSearchResponse response)
    {
        _currentPage = Math.Max(1, response.Page);
        _totalPages = Math.Max(1, response.TotalPages);

        if (!_uiBuilt) return;

        foreach (Node child in _resultsList.GetChildren())
        {
            child.QueueFree();
        }

        _summaryLabel.Text =
            $"{response.Category} • {response.TotalItems:N0} result(s) • Page {_currentPage} of {_totalPages}";

        if (response.Entries.Count == 0)
        {
            var empty = new Label { Text = "No matching entries found. Adjust your search query or filters." };
            empty.AddThemeFontSizeOverride("font_size", 12);
            empty.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            _resultsList.AddChild(empty);
        }
        else
        {
            foreach (var entry in response.Entries)
            {
                _resultsList.AddChild(CreateEntryCard(entry));
            }
        }

        UpdatePaginationButtons();
    }

    private void BuildCategoryBar()
    {
        var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddThemeConstantOverride("separation", RowGapPx);
        AddChild(row);

        foreach (var (key, label) in Categories)
        {
            var btn = new Button
            {
                Text = label,
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            string capturedKey = key;
            btn.Pressed += () =>
            {
                _activeCategory = capturedKey;
                UpdateCategoryButtonStyles();
                EmitSearchRequest(resetPage: true);
            };
            _categoryButtons[key] = btn;
            row.AddChild(btn);
        }
    }

    private void BuildSearchAndFilterControls()
    {
        var searchRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        searchRow.AddThemeConstantOverride("separation", RowGapPx);
        AddChild(searchRow);

        _searchInput = new LineEdit
        {
            PlaceholderText = "Search items, rooms, monsters, or spells...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _theme.StyleLineEdit(_searchInput);
        _searchInput.TextSubmitted += _ => EmitSearchRequest(resetPage: true);
        searchRow.AddChild(_searchInput);

        var searchBtn = new Button { Text = "Search" };
        _theme.StyleButton(searchBtn, primary: true);
        searchBtn.Pressed += () => EmitSearchRequest(resetPage: true);
        searchRow.AddChild(searchBtn);

        var filterRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        filterRow.AddThemeConstantOverride("separation", RowGapPx);
        AddChild(filterRow);

        _filterTypeInput = new LineEdit
        {
            PlaceholderText = "Type / Biome / School",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _theme.StyleLineEdit(_filterTypeInput);
        _filterTypeInput.TextSubmitted += _ => EmitSearchRequest(resetPage: true);
        filterRow.AddChild(_filterTypeInput);

        _minLevelSpin = new SpinBox
        {
            MinValue = 0,
            MaxValue = MaxFilterLevel,
            Step = 1,
            Prefix = "Min Lvl ",
            CustomMinimumSize = new Vector2(92, 0),
        };
        filterRow.AddChild(_minLevelSpin);

        _maxLevelSpin = new SpinBox
        {
            MinValue = 0,
            MaxValue = MaxFilterLevel,
            Step = 1,
            Prefix = "Max Lvl ",
            CustomMinimumSize = new Vector2(92, 0),
        };
        filterRow.AddChild(_maxLevelSpin);

        var sortRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        sortRow.AddThemeConstantOverride("separation", RowGapPx);
        AddChild(sortRow);

        var sortLbl = new Label { Text = "Sort:", VerticalAlignment = VerticalAlignment.Center };
        sortLbl.AddThemeFontSizeOverride("font_size", 11);
        sortLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        sortRow.AddChild(sortLbl);

        _sortByOption = new OptionButton { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        for (int i = 0; i < SortColumns.Length; i++)
        {
            _sortByOption.AddItem(SortColumns[i].Label, i);
        }
        _sortByOption.Selected = 0;
        _theme.StyleOptionButton(_sortByOption);
        _sortByOption.ItemSelected += _ => EmitSearchRequest(resetPage: true);
        sortRow.AddChild(_sortByOption);

        _sortDirButton = new Button { Text = "ASC ▲", CustomMinimumSize = new Vector2(76, 0) };
        _theme.StyleButton(_sortDirButton, primary: false);
        _sortDirButton.Pressed += () =>
        {
            _sortAscending = !_sortAscending;
            _sortDirButton.Text = _sortAscending ? "ASC ▲" : "DESC ▼";
            EmitSearchRequest(resetPage: true);
        };
        sortRow.AddChild(_sortDirButton);

        _summaryLabel = new Label { Text = "Enter a query or pick a category to browse the Almanac." };
        _summaryLabel.AddThemeFontSizeOverride("font_size", 11);
        _summaryLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        AddChild(_summaryLabel);
    }

    private void BuildResultsRegion()
    {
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

        _resultsList = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _resultsList.AddThemeConstantOverride("separation", 6);
        pad.AddChild(_resultsList);
    }

    private void BuildPaginationBar()
    {
        var bar = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        bar.AddThemeConstantOverride("separation", RowGapPx);
        AddChild(bar);

        _prevPageBtn = new Button { Text = "◀ Prev" };
        _theme.StyleButton(_prevPageBtn, primary: false);
        _prevPageBtn.Pressed += () =>
        {
            if (_currentPage > 1)
            {
                _currentPage--;
                EmitSearchRequest(resetPage: false);
            }
        };
        bar.AddChild(_prevPageBtn);

        _pageLabel = new Label
        {
            Text = "Page 1 / 1",
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _pageLabel.AddThemeFontSizeOverride("font_size", 11);
        _pageLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        bar.AddChild(_pageLabel);

        _nextPageBtn = new Button { Text = "Next ▶" };
        _theme.StyleButton(_nextPageBtn, primary: false);
        _nextPageBtn.Pressed += () =>
        {
            if (_currentPage < _totalPages)
            {
                _currentPage++;
                EmitSearchRequest(resetPage: false);
            }
        };
        bar.AddChild(_nextPageBtn);
    }

    private PanelContainer CreateEntryCard(AlmanacEntryProto entry)
    {
        var card = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        card.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 10, padV: 7));

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 3);
        card.AddChild(vbox);

        var headerRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        headerRow.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(headerRow);

        var nameLbl = new Label
        {
            Text = entry.Name,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            ClipText = true,
        };
        nameLbl.AddThemeFontSizeOverride("font_size", 13);
        nameLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        headerRow.AddChild(nameLbl);

        if (entry.Level > 0)
        {
            var lvlLbl = new Label { Text = $"Lvl {entry.Level}" };
            lvlLbl.AddThemeFontSizeOverride("font_size", 11);
            lvlLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
            headerRow.AddChild(lvlLbl);
        }

        if (!string.IsNullOrWhiteSpace(entry.Subtitle))
        {
            var subLbl = new Label { Text = entry.Subtitle };
            subLbl.AddThemeFontSizeOverride("font_size", 11);
            subLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
            vbox.AddChild(subLbl);
        }

        var metrics = BuildMetricSummary(entry);
        if (!string.IsNullOrEmpty(metrics))
        {
            var metricsLbl = new Label { Text = metrics };
            metricsLbl.AddThemeFontSizeOverride("font_size", 11);
            metricsLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentEmerald);
            vbox.AddChild(metricsLbl);
        }

        if (!string.IsNullOrWhiteSpace(entry.Description))
        {
            var descLbl = new Label
            {
                Text = entry.Description,
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
            };
            descLbl.AddThemeFontSizeOverride("font_size", 11);
            descLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            vbox.AddChild(descLbl);
        }

        return card;
    }

    private static string BuildMetricSummary(AlmanacEntryProto entry)
    {
        var parts = new List<string>(6);
        if (entry.MaxDamage > 0) parts.Add($"DMG {entry.MinDamage}-{entry.MaxDamage}");
        if (entry.ArmorClass > 0) parts.Add($"AC {entry.ArmorClass}");
        if (entry.ManaCost > 0) parts.Add($"Mana {entry.ManaCost}");
        if (entry.Weight > 0) parts.Add($"Wt {entry.Weight}");
        if (entry.Value > 0) parts.Add($"Val {CurrencyLogic.FormatCompact(entry.Value)}");
        if (entry.MapNumber > 0) parts.Add($"Map {entry.MapNumber}");
        return string.Join("  •  ", parts);
    }

    private void EmitSearchRequest(bool resetPage)
    {
        if (resetPage)
        {
            _currentPage = 1;
        }
        OnAlmanacSearchRequested?.Invoke(BuildCurrentRequest());
    }

    private void UpdateCategoryButtonStyles()
    {
        foreach (var (key, btn) in _categoryButtons)
        {
            _theme.StyleButton(btn, primary: string.Equals(key, _activeCategory, StringComparison.OrdinalIgnoreCase));
        }
    }

    private void UpdatePaginationButtons()
    {
        _pageLabel.Text = $"Page {_currentPage} / {_totalPages}";
        _prevPageBtn.Disabled = _currentPage <= 1;
        _nextPageBtn.Disabled = _currentPage >= _totalPages;
    }
}
