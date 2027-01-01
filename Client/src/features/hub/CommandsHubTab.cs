using Godot;
using MudReimagined.Features.UI;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Global Menu Hub "Commands" tab displaying a searchable, categorized reference of all
/// MUD: Reimagined terminal commands, syntax, aliases/shortcuts, and descriptions.
/// </summary>
public sealed class CommandsHubTab : IHubTab
{
    public const string Id = "commands";

    private readonly IObsidianGlassTheme _theme;
    private readonly Control _root;
    private LineEdit _searchInput = null!;
    private Label _countLabel = null!;
    private VBoxContainer _listContainer = null!;
    private readonly Dictionary<string, Button> _categoryButtons = new(StringComparer.OrdinalIgnoreCase);
    private string _selectedCategory = CommandsCatalog.CategoryAll;

    public string TabId => Id;
    public string DisplayTitle => "Commands";
    public string IconGlyph => "⌨";
    public int SortOrder => 30;
    public Control View => _root;

    /// <summary>Emitted when the user clicks a quick-run button on an argumentless command.</summary>
    public event Action<string>? CommandRequested;

    public CommandsHubTab(IObsidianGlassTheme theme)
    {
        _theme = theme;
        _root = BuildView();
        _theme.ThemeChanged += OnThemeChanged;
        RebuildList();
    }

    public void OnTabActivated()
    {
        ApplyCategoryButtonStyles();
    }

    private Control BuildView()
    {
        var root = new VBoxContainer
        {
            Name = "CommandsHubTabRoot",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
        };
        root.AddThemeConstantOverride("separation", 8);

        // Header + Search Row
        var headerRow = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        headerRow.AddThemeConstantOverride("separation", 8);
        root.AddChild(headerRow);

        var titleLabel = new Label
        {
            Text = "GAME COMMANDS",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        titleLabel.AddThemeFontSizeOverride("font_size", 11);
        titleLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        headerRow.AddChild(titleLabel);

        _countLabel = new Label
        {
            Text = $"{CommandsCatalog.All.Count} commands",
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        _countLabel.AddThemeFontSizeOverride("font_size", 11);
        _countLabel.AddThemeColorOverride("font_color", _theme.ActivePalette.TextDim);
        headerRow.AddChild(_countLabel);

        _searchInput = new LineEdit
        {
            PlaceholderText = "Search commands, aliases, or descriptions (e.g. jumpkick, follow, /tell)...",
            ClearButtonEnabled = true,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, 30),
        };
        _searchInput.AddThemeFontSizeOverride("font_size", 12);
        _searchInput.TextChanged += _ => RebuildList();
        root.AddChild(_searchInput);

        // Category Filter Pills (wrapping flow)
        var categoryFlow = new HFlowContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        categoryFlow.AddThemeConstantOverride("h_separation", 4);
        categoryFlow.AddThemeConstantOverride("v_separation", 4);
        root.AddChild(categoryFlow);

        foreach (string cat in CommandsCatalog.Categories)
        {
            string capturedCat = cat;
            var btn = new Button
            {
                Text = cat,
                CustomMinimumSize = new Vector2(0, 24),
            };
            btn.AddThemeFontSizeOverride("font_size", 11);
            btn.Pressed += () =>
            {
                _selectedCategory = capturedCat;
                ApplyCategoryButtonStyles();
                RebuildList();
            };
            categoryFlow.AddChild(btn);
            _categoryButtons[cat] = btn;
        }

        root.AddChild(_theme.CreateDivider());

        // Scrollable Command List
        var scroll = new ScrollContainer
        {
            Name = "CommandsScroll",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        root.AddChild(scroll);

        _listContainer = new VBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        _listContainer.AddThemeConstantOverride("separation", 6);
        scroll.AddChild(_listContainer);

        ApplyCategoryButtonStyles();
        return root;
    }

    private void RebuildList()
    {
        foreach (Node child in _listContainer.GetChildren())
        {
            child.QueueFree();
        }

        var items = CommandsCatalog.Filter(_selectedCategory, _searchInput.Text);
        _countLabel.Text = items.Count == CommandsCatalog.All.Count
            ? $"{items.Count} commands"
            : $"{items.Count} of {CommandsCatalog.All.Count} commands";

        if (items.Count == 0)
        {
            var empty = new Label
            {
                Text = "No commands match your search.",
                HorizontalAlignment = HorizontalAlignment.Center,
                SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            };
            empty.AddThemeFontSizeOverride("font_size", 12);
            empty.AddThemeColorOverride("font_color", _theme.ActivePalette.TextDim);
            _listContainer.AddChild(empty);
            return;
        }

        foreach (var entry in items)
        {
            _listContainer.AddChild(CreateCommandCard(entry));
        }
    }

    private Control CreateCommandCard(CommandDocEntry entry)
    {
        var card = new PanelContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        var bg = _theme.ActivePalette.PaneBgFallback;
        var cardStyle = new StyleBoxFlat
        {
            BgColor = new Color(bg.R, bg.G, bg.B, 0.55f),
            BorderColor = new Color(_theme.ActivePalette.PaneBorder.R, _theme.ActivePalette.PaneBorder.G, _theme.ActivePalette.PaneBorder.B, 0.55f),
            BorderWidthLeft = 1,
            BorderWidthTop = 1,
            BorderWidthRight = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 6,
            CornerRadiusTopRight = 6,
            CornerRadiusBottomLeft = 6,
            CornerRadiusBottomRight = 6,
            ContentMarginLeft = 10,
            ContentMarginRight = 10,
            ContentMarginTop = 7,
            ContentMarginBottom = 7,
        };
        card.AddThemeStyleboxOverride("panel", cardStyle);

        var vbox = new VBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        vbox.AddThemeConstantOverride("separation", 3);
        card.AddChild(vbox);

        // Top row: Syntax + Category badge (+ optional Run button)
        var topRow = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        topRow.AddThemeConstantOverride("separation", 8);
        vbox.AddChild(topRow);

        var syntaxLabel = new Label
        {
            Text = entry.Syntax,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
        };
        syntaxLabel.AddThemeFontSizeOverride("font_size", 12);
        syntaxLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        topRow.AddChild(syntaxLabel);

        var catBadge = new Label
        {
            Text = entry.Category.ToUpperInvariant(),
            VerticalAlignment = VerticalAlignment.Center,
        };
        catBadge.AddThemeFontSizeOverride("font_size", 10);
        catBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        topRow.AddChild(catBadge);

        if (!string.IsNullOrEmpty(entry.QuickRunCommand))
        {
            string cmdToRun = entry.QuickRunCommand;
            var runBtn = new Button
            {
                Text = "Run",
                TooltipText = $"Run '{cmdToRun}' on the active character",
                CustomMinimumSize = new Vector2(42, 20),
            };
            runBtn.AddThemeFontSizeOverride("font_size", 10);
            runBtn.Pressed += () => CommandRequested?.Invoke(cmdToRun);
            topRow.AddChild(runBtn);
        }

        // Aliases row (when present)
        if (!string.IsNullOrWhiteSpace(entry.Aliases))
        {
            var aliasLabel = new Label
            {
                Text = $"Aliases: {entry.Aliases}",
                SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
            };
            aliasLabel.AddThemeFontSizeOverride("font_size", 11);
            aliasLabel.AddThemeColorOverride("font_color", _theme.ActivePalette.TextDim);
            vbox.AddChild(aliasLabel);
        }

        // Description row
        var descLabel = new Label
        {
            Text = entry.Description,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
        };
        descLabel.AddThemeFontSizeOverride("font_size", 12);
        descLabel.AddThemeColorOverride("font_color", _theme.ActivePalette.TextMain);
        vbox.AddChild(descLabel);

        return card;
    }

    private void ApplyCategoryButtonStyles()
    {
        foreach (var (cat, btn) in _categoryButtons)
        {
            bool active = cat.Equals(_selectedCategory, StringComparison.OrdinalIgnoreCase);
            btn.AddThemeColorOverride("font_color", active ? ObsidianGlassTokens.AccentCyan : _theme.ActivePalette.TextDim);
            btn.Flat = !active;
        }
    }

    private void OnThemeChanged(UiThemePreset _)
    {
        if (!GodotObject.IsInstanceValid(_root)) return;
        ApplyCategoryButtonStyles();
        RebuildList();
    }
}
