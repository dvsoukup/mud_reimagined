using Godot;
using MudReimagined.Features.UI;
using MudReimagined.Features.World.Diorama;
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
    private readonly IArtAssetRegistry? _art;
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
    private int? _expandedRoomMapNumber;
    private readonly HashSet<int> _collapsedSearchMaps = new();
    private bool _sortAscending = true;
    private int _currentPage = 1;
    private int _totalPages = 1;
    private bool _uiBuilt;
    private bool _searchPending;
    private double _searchDebounceSec;
    private const double SearchDebounceDelaySec = 0.12;

    /// <summary>Emitted whenever the user searches, switches categories, changes sorting, or paginates.</summary>
    public event Action<AlmanacSearchRequest>? OnAlmanacSearchRequested;

    /// <inheritdoc />
    public string TabId => Id;

    /// <inheritdoc />
    public string DisplayTitle => "Atlas";

    /// <inheritdoc />
    public string IconGlyph => "🧭";

    /// <inheritdoc />
    public int SortOrder => 10;

    /// <inheritdoc />
    public Control View => this;

    /// <summary>Parameterless constructor required by Godot.</summary>
    public AlmanacHubTab() : this(ObsidianGlassStyleFactory.Default, null) { }

    /// <summary>Creates the Content Almanac tab with injected Obsidian Glass theme and optional art registry.</summary>
    public AlmanacHubTab(IObsidianGlassTheme theme, IArtAssetRegistry? art = null)
    {
        _theme = theme;
        _art = art;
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

    public override void _Process(double delta)
    {
        if (!_searchPending) return;
        _searchDebounceSec -= delta;
        if (_searchDebounceSec <= 0.0)
        {
            _searchPending = false;
            EmitSearchRequest(resetPage: true);
        }
    }

    private void ScheduleLiveSearch()
    {
        _searchPending = true;
        _searchDebounceSec = SearchDebounceDelaySec;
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

        string query = _uiBuilt ? _searchInput.Text.Trim() : string.Empty;
        string filterType = _uiBuilt ? _filterTypeInput.Text.Trim() : string.Empty;
        int pageSize = DefaultPageSize;

        if (_activeCategory.Equals("ROOMS", StringComparison.OrdinalIgnoreCase))
        {
            if (string.IsNullOrEmpty(query) && string.IsNullOrEmpty(filterType))
            {
                if (_expandedRoomMapNumber.HasValue)
                {
                    filterType = _expandedRoomMapNumber.Value.ToString();
                    pageSize = 40;
                }
                else
                {
                    filterType = "__MAPS__";
                    pageSize = 50;
                }
            }
            else
            {
                // Cross-map search returns up to 80 matching rooms grouped by map number
                pageSize = 80;
            }
        }

        return new AlmanacSearchRequest
        {
            Category = _activeCategory,
            Query = query,
            FilterType = filterType,
            SortBy = SortColumns[selectedSortIdx].SortKey,
            SortDir = _sortAscending ? "ASC" : "DESC",
            MinLevel = _uiBuilt ? (int)_minLevelSpin.Value : 0,
            MaxLevel = _uiBuilt ? (int)_maxLevelSpin.Value : 0,
            Page = Math.Max(1, _currentPage),
            PageSize = pageSize,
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

        bool isRoomsCategory = response.Category.Equals("ROOMS", StringComparison.OrdinalIgnoreCase);
        bool isMapGroupOverview = isRoomsCategory &&
                                  response.Entries.Count > 0 &&
                                  response.Entries.All(e => e.Attributes.TryGetValue("is_map_group", out string? flag) && flag == "true");

        if (isMapGroupOverview)
        {
            _summaryLabel.Text = $"ROOMS • {response.Entries.Count} maps • {response.TotalItems:N0} total rooms — click a map to expand";
            foreach (var mapEntry in response.Entries.OrderBy(e => e.MapNumber))
            {
                _resultsList.AddChild(CreateMapGroupHeaderButton(
                    mapNumber: mapEntry.MapNumber,
                    mapName: mapEntry.Name,
                    countText: mapEntry.Subtitle,
                    expanded: false,
                    onClick: () =>
                    {
                        _expandedRoomMapNumber = mapEntry.MapNumber;
                        EmitSearchRequest(resetPage: true);
                    }));
            }
            UpdatePaginationButtons();
            return;
        }

        _summaryLabel.Text =
            $"{response.Category} • {response.TotalItems:N0} result(s) • Page {_currentPage} of {_totalPages}";

        if (response.Entries.Count == 0)
        {
            if (isRoomsCategory && _expandedRoomMapNumber.HasValue)
            {
                _resultsList.AddChild(CreateMapGroupHeaderButton(
                    mapNumber: _expandedRoomMapNumber.Value,
                    mapName: $"Map {_expandedRoomMapNumber.Value}",
                    countText: "0 rooms (click to return to all maps)",
                    expanded: true,
                    onClick: () =>
                    {
                        _expandedRoomMapNumber = null;
                        EmitSearchRequest(resetPage: true);
                    }));
            }
            var empty = new Label { Text = "No matching entries found. Adjust your search query or filters." };
            empty.AddThemeFontSizeOverride("font_size", 12);
            empty.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            _resultsList.AddChild(empty);
        }
        else if (isRoomsCategory)
        {
            RenderGroupedRoomEntries(response.Entries);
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

    private void RenderGroupedRoomEntries(IEnumerable<AlmanacEntryProto> entries)
    {
        var groups = entries
            .GroupBy(e => e.MapNumber)
            .OrderBy(g => g.Key);

        bool browsingSingleExpandedMap = _expandedRoomMapNumber.HasValue &&
                                         string.IsNullOrWhiteSpace(_searchInput?.Text) &&
                                         string.IsNullOrWhiteSpace(_filterTypeInput?.Text);

        foreach (var group in groups)
        {
            int mapNum = group.Key;
            var first = group.First();
            string mapName = first.Attributes.TryGetValue("map_name", out string? mn) && !string.IsNullOrWhiteSpace(mn)
                ? mn
                : $"Map {mapNum}";
            int count = group.Count();
            bool isCollapsed = !browsingSingleExpandedMap && _collapsedSearchMaps.Contains(mapNum);

            var childrenBox = new VBoxContainer
            {
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                Visible = !isCollapsed,
            };
            childrenBox.AddThemeConstantOverride("separation", 4);

            var indentMargin = new MarginContainer
            {
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                Visible = !isCollapsed,
            };
            indentMargin.AddThemeConstantOverride("margin_left", 16);
            indentMargin.AddChild(childrenBox);

            Button? headerBtn = null;
            string countSuffix = browsingSingleExpandedMap
                ? $"{count} shown on page {_currentPage}/{_totalPages}"
                : $"{count} match{(count == 1 ? "" : "es")}";

            headerBtn = CreateMapGroupHeaderButton(
                mapNumber: mapNum,
                mapName: mapName,
                countText: countSuffix,
                expanded: !isCollapsed,
                onClick: () =>
                {
                    if (browsingSingleExpandedMap)
                    {
                        _expandedRoomMapNumber = null;
                        EmitSearchRequest(resetPage: true);
                        return;
                    }

                    bool nowCollapsed = !_collapsedSearchMaps.Contains(mapNum);
                    if (nowCollapsed) _collapsedSearchMaps.Add(mapNum);
                    else _collapsedSearchMaps.Remove(mapNum);

                    indentMargin.Visible = !nowCollapsed;
                    childrenBox.Visible = !nowCollapsed;
                    if (headerBtn is not null)
                    {
                        headerBtn.Text = $"{(nowCollapsed ? "▸" : "▾")}  Map {mapNum} — {mapName}   ({countSuffix})";
                    }
                });

            _resultsList.AddChild(headerBtn);
            foreach (var entry in group)
            {
                childrenBox.AddChild(CreateEntryCard(entry));
            }
            _resultsList.AddChild(indentMargin);
        }
    }

    private Button CreateMapGroupHeaderButton(
        int mapNumber,
        string mapName,
        string countText,
        bool expanded,
        Action onClick)
    {
        string chevron = expanded ? "▾" : "▸";
        var btn = new Button
        {
            Text = $"{chevron}  Map {mapNumber} — {mapName}   ({countText})",
            Alignment = HorizontalAlignment.Left,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseDefaultCursorShape = CursorShape.PointingHand,
        };
        btn.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleButton(btn, primary: expanded);
        btn.Pressed += onClick;
        return btn;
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
                _expandedRoomMapNumber = null;
                _collapsedSearchMaps.Clear();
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
            PlaceholderText = "Type to filter by name...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _theme.StyleLineEdit(_searchInput);
        _searchInput.TextChanged += _ => ScheduleLiveSearch();
        _searchInput.TextSubmitted += _ =>
        {
            _searchPending = false;
            EmitSearchRequest(resetPage: true);
        };
        searchRow.AddChild(_searchInput);

        var filterRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        filterRow.AddThemeConstantOverride("separation", RowGapPx);
        AddChild(filterRow);

        _filterTypeInput = new LineEdit
        {
            PlaceholderText = "Type / Biome / School",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _theme.StyleLineEdit(_filterTypeInput);
        _filterTypeInput.TextChanged += _ => ScheduleLiveSearch();
        _filterTypeInput.TextSubmitted += _ =>
        {
            _searchPending = false;
            EmitSearchRequest(resetPage: true);
        };
        filterRow.AddChild(_filterTypeInput);

        _minLevelSpin = new SpinBox
        {
            MinValue = 0,
            MaxValue = MaxFilterLevel,
            Step = 1,
            Prefix = "Min Lvl ",
            CustomMinimumSize = new Vector2(92, 0),
        };
        _minLevelSpin.ValueChanged += _ => ScheduleLiveSearch();
        filterRow.AddChild(_minLevelSpin);

        _maxLevelSpin = new SpinBox
        {
            MinValue = 0,
            MaxValue = MaxFilterLevel,
            Step = 1,
            Prefix = "Max Lvl ",
            CustomMinimumSize = new Vector2(92, 0),
        };
        _maxLevelSpin.ValueChanged += _ => ScheduleLiveSearch();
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
        vbox.AddThemeConstantOverride("separation", 4);
        card.AddChild(vbox);

        bool isItem = string.Equals(entry.Category, "ITEMS", StringComparison.OrdinalIgnoreCase);
        bool isMonster = string.Equals(entry.Category, "MONSTERS", StringComparison.OrdinalIgnoreCase);

        VBoxContainer detailsBox = vbox;
        if (isItem || isMonster)
        {
            var topRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            topRow.AddThemeConstantOverride("separation", 10);
            vbox.AddChild(topRow);

            Texture2D? iconTex = isItem
                ? ResolveItemIcon(entry)
                : ResolveMonsterIcon(entry);
            topRow.AddChild(BuildEntryIconBox(iconTex));

            detailsBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            detailsBox.AddThemeConstantOverride("separation", 3);
            topRow.AddChild(detailsBox);
        }

        var headerRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        headerRow.AddThemeConstantOverride("separation", 6);
        detailsBox.AddChild(headerRow);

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
            detailsBox.AddChild(subLbl);
        }

        var metrics = BuildMetricSummary(entry);
        if (!string.IsNullOrEmpty(metrics))
        {
            var metricsLbl = new Label
            {
                Text = metrics,
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
            };
            metricsLbl.AddThemeFontSizeOverride("font_size", 11);
            metricsLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentEmerald);
            detailsBox.AddChild(metricsLbl);
        }

        var extraDetails = BuildExtraDetails(entry);
        if (!string.IsNullOrEmpty(extraDetails))
        {
            var extraLbl = new Label
            {
                Text = extraDetails,
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
            };
            extraLbl.AddThemeFontSizeOverride("font_size", 11);
            extraLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
            detailsBox.AddChild(extraLbl);
        }

        // Clickable spell links (for Monsters: Combat Spells & Off-Round Spells; for Items: Teaches Spell)
        if (isMonster)
        {
            if (entry.Attributes.TryGetValue("combatSpells", out var combatSpellsRaw) && !string.IsNullOrWhiteSpace(combatSpellsRaw))
            {
                detailsBox.AddChild(BuildSpellLinksRow("Combat Spells:", combatSpellsRaw, entry.Attributes));
            }
            if (entry.Attributes.TryGetValue("offRoundSpells", out var offRoundRaw) && !string.IsNullOrWhiteSpace(offRoundRaw))
            {
                detailsBox.AddChild(BuildSpellLinksRow("Off-Round Spells:", offRoundRaw, entry.Attributes));
            }
        }
        else if (isItem &&
                 entry.Attributes.TryGetValue("teachesSpell", out var teachesRaw) &&
                 !string.IsNullOrWhiteSpace(teachesRaw))
        {
            detailsBox.AddChild(BuildSpellLinksRow("Teaches Spell:", teachesRaw, entry.Attributes));
        }

        if (!string.IsNullOrWhiteSpace(entry.Description))
        {
            var descLbl = new Label
            {
                Text = entry.Description,
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            descLbl.AddThemeFontSizeOverride("font_size", 11);
            descLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            vbox.AddChild(descLbl);
        }

        return card;
    }

    private Texture2D? ResolveItemIcon(AlmanacEntryProto entry)
    {
        if (_art is null) return null;
        int.TryParse(entry.Id, out int itemId);
        string? assetKey = ItemArtResolver.ResolveAssetKey(itemId, entry.Name);
        return assetKey is not null ? _art.TryGet(ArtCategory.Items, assetKey) : null;
    }

    private Texture2D? ResolveMonsterIcon(AlmanacEntryProto entry)
    {
        if (_art is null) return null;
        int.TryParse(entry.Id, out int monsterId);
        string? assetKey = MonsterArtResolver.ResolveAssetKey(monsterId, entry.Name);
        if (assetKey is not null)
        {
            return _art.TryGet(ArtCategory.Monsters, assetKey);
        }
        return null;
    }

    private static string ToAssetKey(string name)
    {
        var sb = new global::System.Text.StringBuilder(name.Length);
        bool prevUnderscore = false;
        foreach (char c in name.Trim().ToLowerInvariant())
        {
            if (char.IsLetterOrDigit(c))
            {
                sb.Append(c);
                prevUnderscore = false;
            }
            else if (!prevUnderscore && sb.Length > 0)
            {
                sb.Append('_');
                prevUnderscore = true;
            }
        }
        return sb.ToString().TrimEnd('_');
    }

    private PanelContainer BuildEntryIconBox(Texture2D? iconTex)
    {
        const int IconBoxPx = 56;
        var frame = new PanelContainer
        {
            CustomMinimumSize = new Vector2(IconBoxPx, IconBoxPx),
            SizeFlagsHorizontal = SizeFlags.ShrinkBegin,
            SizeFlagsVertical = SizeFlags.ShrinkBegin,
        };
        frame.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 3, padV: 3));

        if (iconTex is not null)
        {
            var rect = new TextureRect
            {
                Texture = iconTex,
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                SizeFlagsVertical = SizeFlags.ExpandFill,
            };
            frame.AddChild(rect);
        }
        else
        {
            var placeholder = new Label
            {
                Text = "X",
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                SizeFlagsVertical = SizeFlags.ExpandFill,
            };
            placeholder.AddThemeFontSizeOverride("font_size", 20);
            placeholder.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            frame.AddChild(placeholder);
        }

        return frame;
    }

    private static string BuildMetricSummary(AlmanacEntryProto entry)
    {
        var attrs = entry.Attributes;
        var parts = new List<string>(10);

        if (string.Equals(entry.Category, "MONSTERS", StringComparison.OrdinalIgnoreCase))
        {
            if (attrs.TryGetValue("maxHp", out var hp) && hp != "0") parts.Add($"HP {hp}");
            if (entry.MaxDamage > 0) parts.Add($"DMG {entry.MinDamage}-{entry.MaxDamage}");
            if (attrs.TryGetValue("swingsPerRound", out var swings) && swings != "0")
            {
                parts.Add(swings == "1" ? "1 swing/rd" : $"{swings} swings/rd");
            }
            if (attrs.TryGetValue("accuracy", out var acc) && acc != "0") parts.Add($"Acc {acc}");
            if (entry.ArmorClass > 0) parts.Add($"AC {entry.ArmorClass}");
            if (attrs.TryGetValue("damageResist", out var dr) && dr != "0") parts.Add($"DR {dr}");
            if (attrs.TryGetValue("magicResist", out var mr) && mr != "0") parts.Add($"MR {mr}");
            if (entry.Value > 0) parts.Add($"XP {entry.Value:N0}");
            return string.Join("  •  ", parts);
        }

        if (entry.MaxDamage > 0) parts.Add($"DMG {entry.MinDamage}-{entry.MaxDamage}");
        if (attrs.TryGetValue("speed", out var spd) && spd != "0") parts.Add($"Spd {spd}");
        if (attrs.TryGetValue("accuracy", out var itemAcc) && itemAcc != "0")
        {
            string signed = itemAcc.StartsWith('-') ? itemAcc : $"+{itemAcc}";
            parts.Add($"Acc {signed}");
        }
        if (entry.ArmorClass > 0) parts.Add($"AC {entry.ArmorClass}");
        if (attrs.TryGetValue("damageResist", out var itemDr) && itemDr != "0") parts.Add($"DR {itemDr}");
        if (entry.ManaCost > 0) parts.Add($"Mana {entry.ManaCost}");
        if (entry.Weight > 0) parts.Add($"Wt {entry.Weight}");
        if (entry.Value > 0) parts.Add($"Val {CurrencyLogic.FormatCompact(entry.Value)}");
        if (entry.MapNumber > 0) parts.Add($"Map {entry.MapNumber}");
        return string.Join("  •  ", parts);
    }

    private static string BuildExtraDetails(AlmanacEntryProto entry)
    {
        var attrs = entry.Attributes;
        var parts = new List<string>(10);

        if (string.Equals(entry.Category, "ITEMS", StringComparison.OrdinalIgnoreCase))
        {
            if (attrs.TryGetValue("strReq", out var strReq) && strReq != "0") parts.Add($"Req STR {strReq}");
            if (attrs.TryGetValue("allowedClasses", out var classes) && !string.IsNullOrWhiteSpace(classes)) parts.Add($"Classes: {classes}");
            if (attrs.TryGetValue("allowedRaces", out var races) && !string.IsNullOrWhiteSpace(races)) parts.Add($"Races: {races}");
            if (attrs.TryGetValue("statBonuses", out var bonuses) && !string.IsNullOrWhiteSpace(bonuses)) parts.Add($"Bonuses: {bonuses}");
            if (attrs.TryGetValue("canBackstab", out var bs) && bs == "true") parts.Add("Backstab");
            if (attrs.TryGetValue("isRanged", out var ranged) && ranged == "true")
            {
                attrs.TryGetValue("maxRangeRooms", out var rng);
                attrs.TryGetValue("ammoType", out var ammo);
                string rangedText = !string.IsNullOrWhiteSpace(ammo) ? $"Ranged ({rng} rm, {ammo})" : $"Ranged ({rng} rm)";
                parts.Add(rangedText);
            }
            if (attrs.TryGetValue("healAmount", out var heal) && heal != "0") parts.Add($"Heals {heal} HP");
            if (attrs.TryGetValue("manaAmount", out var mana) && mana != "0") parts.Add($"Restores {mana} MP");
            if (attrs.TryGetValue("curesPoison", out var cure) && cure == "true") parts.Add("Cures Poison");
            if (attrs.TryGetValue("lightBonus", out var light) && light != "0") parts.Add($"Light +{light}");
            if (attrs.TryGetValue("maxUses", out var uses) && uses != "0") parts.Add($"Uses: {uses}");
            if (attrs.TryGetValue("containerCapacity", out var cap) && cap != "0") parts.Add($"Capacity: {cap} wt");
            if (attrs.TryGetValue("isLoyal", out var loyal) && loyal == "true") parts.Add("Loyal");
            if (attrs.TryGetValue("isNotDroppable", out var nodrop) && nodrop == "true") parts.Add("No-Drop");
        }
        else if (string.Equals(entry.Category, "MONSTERS", StringComparison.OrdinalIgnoreCase))
        {
            if (attrs.TryGetValue("hpRegen", out var regen) && regen != "0") parts.Add($"Regen {regen}");
            if (attrs.TryGetValue("followPercent", out var follow) && follow != "0") parts.Add($"Follow {follow}%");
            if (attrs.TryGetValue("spawnRoomCount", out var spawns) && spawns != "0") parts.Add($"Spawns: {spawns} room(s)");
        }
        else if (string.Equals(entry.Category, "SPELLS", StringComparison.OrdinalIgnoreCase))
        {
            if (attrs.TryGetValue("abilities", out var abilities) && !string.IsNullOrWhiteSpace(abilities))
                parts.Add($"Effects: {abilities}");
            if (attrs.TryGetValue("durationTicks", out var dur) && dur != "0")
                parts.Add($"Duration {dur}");
            if (attrs.TryGetValue("targetType", out var target) && !string.IsNullOrWhiteSpace(target))
                parts.Add($"Target: {target.Replace('_', ' ')}");
        }

        return string.Join("  •  ", parts);
    }

    private HFlowContainer BuildSpellLinksRow(
        string labelText,
        string encodedSpells,
        Google.Protobuf.Collections.MapField<string, string> attributes)
    {
        var flow = new HFlowContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        flow.AddThemeConstantOverride("h_separation", 6);
        flow.AddThemeConstantOverride("v_separation", 3);

        var lbl = new Label
        {
            Text = labelText,
            VerticalAlignment = VerticalAlignment.Center,
        };
        lbl.AddThemeFontSizeOverride("font_size", 11);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        flow.AddChild(lbl);

        foreach (var rawToken in encodedSpells.Split('|', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
        {
            string[] split = rawToken.Split("::", 2, StringSplitOptions.None);
            string spellName = split[0].Trim();
            string tag = split.Length > 1 ? split[1].Trim() : string.Empty;
            string caption = string.IsNullOrEmpty(tag) ? spellName : $"{spellName} ({tag})";
            string tooltip = attributes.TryGetValue($"spellTip:{spellName}", out var tip) && !string.IsNullOrWhiteSpace(tip)
                ? tip
                : $"{spellName}\n(Click to view in Spells Almanac)";

            var linkBtn = new LinkButton
            {
                Text = caption,
                Underline = LinkButton.UnderlineMode.OnHover,
                TooltipText = tooltip,
            };
            linkBtn.AddThemeFontSizeOverride("font_size", 11);
            linkBtn.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
            linkBtn.AddThemeColorOverride("font_hover_color", ObsidianGlassTokens.TextMain);
            string capturedSpell = spellName;
            linkBtn.Pressed += () => NavigateToSpell(capturedSpell);
            flow.AddChild(linkBtn);
        }

        return flow;
    }

    private void NavigateToSpell(string spellName)
    {
        _searchPending = false;
        _activeCategory = "SPELLS";
        UpdateCategoryButtonStyles();
        if (_uiBuilt)
        {
            _searchInput.Text = spellName;
            _filterTypeInput.Text = string.Empty;
            _minLevelSpin.Value = 0;
            _maxLevelSpin.Value = 0;
        }
        _currentPage = 1;
        var req = BuildCurrentRequest();
        req.Query = spellName;
        req.FilterType = "EXACT";
        OnAlmanacSearchRequested?.Invoke(req);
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
