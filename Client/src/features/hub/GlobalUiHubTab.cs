using Godot;
using MudReimagined.Features.UI;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Global Menu Hub "UI" tab for account-wide UI configuration, starting with
/// Character Tabs display presets (Condensed vs Expanded) and granular toggles
/// for Name, Level, Class, HP/MP Bars, and HP/MP Numbers.
/// </summary>
public sealed class GlobalUiHubTab : IHubTab
{
    public const string Id = "global_ui";

    private readonly IObsidianGlassTheme _theme;
    private readonly Control _root;
    private CharacterTabDisplayOptions _options = CharacterTabDisplayOptions.CreateExpanded();

    private Button _expandedPresetBtn = null!;
    private Button _condensedPresetBtn = null!;
    private CheckBox _showNameCheck = null!;
    private CheckBox _showLevelCheck = null!;
    private CheckBox _showClassCheck = null!;
    private CheckBox _showBarsCheck = null!;
    private CheckBox _showNumbersCheck = null!;
    private Label _previewSummaryLabel = null!;

    public string TabId => Id;
    public string DisplayTitle => "UI";
    public string IconGlyph => "🎛";
    public int SortOrder => 20;
    public Control View => _root;

    /// <summary>Raised whenever any character tab preset or toggle changes.</summary>
    public event Action<CharacterTabDisplayOptions>? TabDisplayOptionsChanged;

    public GlobalUiHubTab(IObsidianGlassTheme theme)
    {
        _theme = theme;
        _root = BuildView();
        _theme.ThemeChanged += OnThemeChanged;
        SyncControlsFromOptions();
    }

    public void OnTabActivated()
    {
        SyncControlsFromOptions();
    }

    /// <summary>Loads persisted or external options into the UI controls without emitting a change event.</summary>
    public void SetDisplayOptions(CharacterTabDisplayOptions options)
    {
        _options = (options ?? CharacterTabDisplayOptions.CreateExpanded()).Clone();
        SyncControlsFromOptions();
    }

    private Control BuildView()
    {
        var scroll = new ScrollContainer
        {
            Name = "GlobalUiScroll",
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

        // Section Header: Character Tabs
        var sectionHeader = new Label
        {
            Text = "CHARACTER TABS",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        sectionHeader.AddThemeFontSizeOverride("font_size", 11);
        sectionHeader.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        vbox.AddChild(sectionHeader);

        var hintLabel = new Label
        {
            Text = "Choose Condensed (compact, no HP/MP bars) or Expanded (shows HP/MP bars), or customize individual elements shown on each character tab.",
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        hintLabel.AddThemeFontSizeOverride("font_size", 11);
        hintLabel.AddThemeColorOverride("font_color", _theme.ActivePalette.TextDim);
        vbox.AddChild(hintLabel);

        // Preset Row: Expanded vs Condensed
        var presetRow = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        presetRow.AddThemeConstantOverride("separation", 8);
        vbox.AddChild(presetRow);

        _expandedPresetBtn = new Button
        {
            Text = "Expanded (HP / MP Bars)",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, 32),
        };
        _expandedPresetBtn.AddThemeFontSizeOverride("font_size", 12);
        _expandedPresetBtn.Pressed += () => ApplyPreset(expanded: true);
        presetRow.AddChild(_expandedPresetBtn);

        _condensedPresetBtn = new Button
        {
            Text = "Condensed (No Bars)",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, 32),
        };
        _condensedPresetBtn.AddThemeFontSizeOverride("font_size", 12);
        _condensedPresetBtn.Pressed += () => ApplyPreset(expanded: false);
        presetRow.AddChild(_condensedPresetBtn);

        vbox.AddChild(_theme.CreateDivider());

        // Granular toggles section
        var togglesHeader = new Label
        {
            Text = "VISIBLE TAB ELEMENTS",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        togglesHeader.AddThemeFontSizeOverride("font_size", 11);
        togglesHeader.AddThemeColorOverride("font_color", _theme.ActivePalette.TextDim);
        vbox.AddChild(togglesHeader);

        var togglesGrid = new GridContainer
        {
            Columns = 2,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        togglesGrid.AddThemeConstantOverride("h_separation", 12);
        togglesGrid.AddThemeConstantOverride("v_separation", 6);
        vbox.AddChild(togglesGrid);

        _showNameCheck = CreateToggle(togglesGrid, "Show Character Name", pressed =>
        {
            _options.ShowName = pressed;
            NotifyOptionsChanged();
        });

        _showLevelCheck = CreateToggle(togglesGrid, "Show Level", pressed =>
        {
            _options.ShowLevel = pressed;
            NotifyOptionsChanged();
        });

        _showClassCheck = CreateToggle(togglesGrid, "Show Class", pressed =>
        {
            _options.ShowClass = pressed;
            NotifyOptionsChanged();
        });

        _showBarsCheck = CreateToggle(togglesGrid, "Show HP / MP Bars", pressed =>
        {
            _options.ShowHpMpBars = pressed;
            _options.ExpandedMode = _options.ShowHpMpBars;
            NotifyOptionsChanged();
        });

        _showNumbersCheck = CreateToggle(togglesGrid, "Show HP / MP Numbers", pressed =>
        {
            _options.ShowHpMpNumbers = pressed;
            NotifyOptionsChanged();
        });

        vbox.AddChild(_theme.CreateDivider());

        // Live preview card
        var previewCard = new PanelContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        previewCard.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 10, padV: 8));
        vbox.AddChild(previewCard);

        var previewVBox = new VBoxContainer { SizeFlagsHorizontal = Control.SizeFlags.ExpandFill };
        previewVBox.AddThemeConstantOverride("separation", 4);
        previewCard.AddChild(previewVBox);

        var previewTitle = new Label { Text = "PREVIEW" };
        previewTitle.AddThemeFontSizeOverride("font_size", 10);
        previewTitle.AddThemeColorOverride("font_color", _theme.ActivePalette.TextDim);
        previewVBox.AddChild(previewTitle);

        _previewSummaryLabel = new Label
        {
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        _previewSummaryLabel.AddThemeFontSizeOverride("font_size", 12);
        _previewSummaryLabel.AddThemeColorOverride("font_color", _theme.ActivePalette.TextMain);
        previewVBox.AddChild(_previewSummaryLabel);

        return scroll;
    }

    private static CheckBox CreateToggle(Control parent, string label, Action<bool> onToggled)
    {
        var check = new CheckBox
        {
            Text = label,
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        check.AddThemeFontSizeOverride("font_size", 12);
        check.Toggled += pressed => onToggled(pressed);
        parent.AddChild(check);
        return check;
    }

    private void ApplyPreset(bool expanded)
    {
        _options.ApplyPreset(expanded);
        NotifyOptionsChanged();
    }

    private void NotifyOptionsChanged()
    {
        SyncControlsFromOptions();
        TabDisplayOptionsChanged?.Invoke(_options.Clone());
    }

    private void SyncControlsFromOptions()
    {
        if (_expandedPresetBtn is null || !GodotObject.IsInstanceValid(_expandedPresetBtn)) return;

        bool isExpanded = _options.ShowHpMpBars;
        _theme.StyleButton(_expandedPresetBtn, primary: isExpanded);
        _theme.StyleButton(_condensedPresetBtn, primary: !isExpanded);

        _showNameCheck.SetPressedNoSignal(_options.ShowName);
        _showLevelCheck.SetPressedNoSignal(_options.ShowLevel);
        _showClassCheck.SetPressedNoSignal(_options.ShowClass);
        _showBarsCheck.SetPressedNoSignal(_options.ShowHpMpBars);
        _showNumbersCheck.SetPressedNoSignal(_options.ShowHpMpNumbers);

        var sample = new CharacterTabSession
        {
            CharacterKey = "sample",
            Name = "Kael",
            RealmName = "Silvermere",
            ClassName = "Warrior",
            Level = 14,
            CurrentHp = 164,
            MaxHp = 200,
            CurrentMp = 36,
            MaxMp = 60,
        };

        string identity = RealmCharacterTabBarLogic.FormatIdentityLabel(sample, _options);
        string vitals = (_options.ShowHpMpBars, _options.ShowHpMpNumbers) switch
        {
            (true, true) => "  [████░] 164/200   [███░░] 36/60",
            (true, false) => "  [████░]   [███░░]",
            (false, true) => "  HP 164/200 · MP 36/60",
            (false, false) => "",
        };

        _previewSummaryLabel.Text = $"[ {identity}{vitals} ]";
    }

    private void OnThemeChanged(UiThemePreset _)
    {
        SyncControlsFromOptions();
    }
}
