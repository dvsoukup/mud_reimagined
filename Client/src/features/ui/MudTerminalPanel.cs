using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Bottom-left traditional MajorMUD colored terminal pane styled with the Obsidian Glass
/// floating pane theme (F-048.1 &amp; F-048.2). Displays server-styled room descriptions,
/// combat logs, clickable exits, and a recessed glass command prompt with history.
/// </summary>
public partial class MudTerminalPanel : PanelContainer, IDashboardCardControl
{
    public event Action<string>? CommandSubmitted;
    public event Action<string>? ExitDirectionClicked;
    public event Action? ToggleWorldViewRequested;

    private const int TerminalFontSizePx = 13;
    private const int ExitPillCornerRadiusPx = 6;
    private const int MaxExitLabelLength = 18;

    private readonly IObsidianGlassTheme _theme;

    private RichTextLabel _log = null!;
    private PanelContainer _logInset = null!;
    private Label _promptLabel = null!;
    private LineEdit _input = null!;
    private HBoxContainer _exitsBar = null!;
    private Button _worldToggleBtn = null!;
    public Control? DragHandleControl { get; private set; }
    private readonly List<string> _history = new();
    private int _historyIndex = -1;
    private string _draftBeforeHistory = string.Empty;

    public bool HasInputFocus => _input is not null && _input.HasFocus();
    public bool HasSelectedLogText => _log is not null && !string.IsNullOrEmpty(_log.GetSelectedText());

    public void FocusInput()
    {
        if (_input is not null && !_input.HasFocus())
        {
            _input.GrabFocus();
        }
    }

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public MudTerminalPanel() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the World Terminal panel with injected Obsidian Glass theme service.</summary>
    public MudTerminalPanel(IObsidianGlassTheme theme)
    {
        _theme = theme;
    }

    public override void _Ready()
    {
        var contentHost = _theme.ApplyFloatingPane(
            this,
            accent: ObsidianSpecularAccent.Cyan,
            headerHeightPx: ObsidianGlassTokens.PaneHeaderHeightPx + 4);

        var vbox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        vbox.AddThemeConstantOverride("separation", 6);
        contentHost.AddChild(vbox);

        // Frosted Pane Header with inline clickable exits strip
        var headerRow = _theme.CreatePaneHeader("WORLD TERMINAL", out _, null, ObsidianSpecularAccent.Cyan);
        DragHandleControl = headerRow;
        vbox.AddChild(headerRow);

        _exitsBar = new HBoxContainer();
        _exitsBar.AddThemeConstantOverride("separation", 5);
        headerRow.AddChild(_exitsBar);

        _worldToggleBtn = new Button
        {
            Text = "Hide World",
            TooltipText = "Collapse or expand the 2.5D world view",
        };
        _worldToggleBtn.AddThemeFontSizeOverride("font_size", 10);
        _theme.StyleButton(_worldToggleBtn, primary: false);
        _worldToggleBtn.Pressed += () => ToggleWorldViewRequested?.Invoke();
        headerRow.AddChild(_worldToggleBtn);

        // Scrolling colored MUD terminal output (monospace for aligned stat sheets & tables)
        _log = new RichTextLabel
        {
            BbcodeEnabled = true,
            ScrollFollowing = true,
            SelectionEnabled = true,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        var monoFont = new SystemFont
        {
            FontNames = new[] { "Cascadia Mono", "Consolas", "Courier New", "DejaVu Sans Mono", "monospace" },
            Antialiasing = TextServer.FontAntialiasing.Gray,
        };
        var monoBoldFont = new SystemFont
        {
            FontNames = new[] { "Cascadia Mono", "Consolas", "Courier New", "DejaVu Sans Mono", "monospace" },
            FontWeight = 700,
            Antialiasing = TextServer.FontAntialiasing.Gray,
        };
        _log.AddThemeFontOverride("normal_font", monoFont);
        _log.AddThemeFontOverride("bold_font", monoBoldFont);
        _log.AddThemeFontOverride("mono_font", monoFont);
        _log.AddThemeFontSizeOverride("normal_font_size", TerminalFontSizePx);
        _log.AddThemeFontSizeOverride("bold_font_size", TerminalFontSizePx);
        _log.AddThemeColorOverride("default_color", Color.FromHtml("#e6edf7"));
        _log.AddThemeStyleboxOverride("focus", new StyleBoxEmpty());

        _logInset = new PanelContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        _logInset.AddChild(_log);
        vbox.AddChild(_logInset);

        // Recessed glass command input bar
        var inputRow = new HBoxContainer();
        inputRow.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(inputRow);

        _promptLabel = new Label { Text = "❯" };
        _promptLabel.AddThemeFontSizeOverride("font_size", 13);
        inputRow.AddChild(_promptLabel);

        _input = new LineEdit
        {
            PlaceholderText = "Enter command (look, n/s/e/w, attack <mob>, cast <spell>, get all, inv, stat, rest, help)...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CaretBlink = true,
            FocusNeighborTop = new NodePath("."),
            FocusNeighborBottom = new NodePath("."),
        };
        _input.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleLineEdit(_input);
        _input.TextSubmitted += OnTextSubmitted;
        _input.GuiInput += OnInputGuiEvent;
        inputRow.AddChild(_input);

        var sendBtn = new Button { Text = "Send", CustomMinimumSize = new Vector2(58, 0) };
        sendBtn.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleButton(sendBtn, primary: true);
        sendBtn.Pressed += () => OnTextSubmitted(_input.Text);
        inputRow.AddChild(sendBtn);

        ApplyActiveTheme(_theme.ActivePreset);
        _theme.ThemeChanged += ApplyActiveTheme;
    }

    public override void _ExitTree()
    {
        _theme.ThemeChanged -= ApplyActiveTheme;
    }

    private void ApplyActiveTheme(UiThemePreset _)
    {
        if (!IsInstanceValid(this)) return;
        var p = _theme.ActivePalette;
        if (_logInset is not null && IsInstanceValid(_logInset))
        {
            _logInset.AddThemeStyleboxOverride("panel", new StyleBoxFlat
            {
                BgColor = p.TerminalInsetBg,
                BorderColor = p.PaneBorder,
                BorderWidthTop = 1,
                BorderWidthBottom = 1,
                BorderWidthLeft = 1,
                BorderWidthRight = 1,
                CornerRadiusTopLeft = p.ControlCornerRadiusPx,
                CornerRadiusTopRight = p.ControlCornerRadiusPx,
                CornerRadiusBottomLeft = p.ControlCornerRadiusPx,
                CornerRadiusBottomRight = p.ControlCornerRadiusPx,
                ContentMarginLeft = 8,
                ContentMarginRight = 8,
                ContentMarginTop = 6,
                ContentMarginBottom = 6,
                AntiAliasing = true,
            });
        }
        if (_promptLabel is not null && IsInstanceValid(_promptLabel))
        {
            _promptLabel.AddThemeColorOverride("font_color", p.AccentPrimary);
        }
    }

    public void SetWorldViewVisible(bool worldVisible)
    {
        if (_worldToggleBtn is not null)
        {
            _worldToggleBtn.Text = worldVisible ? "Hide World" : "Show World";
            _theme.StyleButton(_worldToggleBtn, primary: !worldVisible);
        }
    }

    public void AppendTerminalEvent(TerminalOutputEvent evt)
    {
        _log.AppendText(MudColorPalette.FormatTerminalEvent(evt));
    }

    public void AppendBbcodeLine(string bbcode)
    {
        _log.AppendText(bbcode + "\n");
    }

    public void UpdateExits(WorldSnapshotPayload snapshot, RoomNodeProto currentRoom)
    {
        foreach (Node child in _exitsBar.GetChildren()) child.QueueFree();

        var lbl = new Label { Text = "Exits:" };
        lbl.AddThemeFontSizeOverride("font_size", 11);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        _exitsBar.AddChild(lbl);

        var roomLookup = snapshot.VisibleRooms.ToDictionary(r => r.RoomId, StringComparer.OrdinalIgnoreCase);
        foreach (var ex in currentRoom.Exits.Where(e => !e.IsHidden || e.IsRevealed))
        {
            string destName = roomLookup.TryGetValue(ex.TargetRoomId, out var target)
                ? target.Name
                : ex.TargetRoomId;
            if (destName.Length > MaxExitLabelLength) destName = destName[..(MaxExitLabelLength - 1)] + "…";

            var btn = new Button { Text = $"{ex.Direction}: {destName}" };
            btn.AddThemeFontSizeOverride("font_size", 10);
            btn.AddThemeStyleboxOverride("normal", _theme.CreateButtonStyle(active: false, hovered: false, cornerRadius: ExitPillCornerRadiusPx));
            btn.AddThemeStyleboxOverride("hover", _theme.CreateButtonStyle(active: true, hovered: true, cornerRadius: ExitPillCornerRadiusPx));
            btn.AddThemeStyleboxOverride("pressed", _theme.CreateButtonStyle(active: true, hovered: true, cornerRadius: ExitPillCornerRadiusPx));
            btn.AddThemeColorOverride("font_color", ex.IsHidden
                ? ObsidianGlassTokens.AccentEmerald
                : ex.Direction is "U" or "D"
                    ? ObsidianGlassTokens.AccentCyan
                    : ObsidianGlassTokens.AccentAmber);

            string dir = ex.Direction;
            btn.Pressed += () => ExitDirectionClicked?.Invoke(dir);
            _exitsBar.AddChild(btn);
        }
    }

    public void ReleaseInputFocus()
    {
        _input?.ReleaseFocus();
    }

    private void OnTextSubmitted(string raw)
    {
        string cmd = raw.Trim();
        _input.Text = "";
        _draftBeforeHistory = string.Empty;
        if (!string.IsNullOrEmpty(cmd))
        {
            if (_history.Count == 0 || _history[^1] != cmd)
                _history.Add(cmd);
            _historyIndex = _history.Count;
            _log.AppendText($"[color={ObsidianGlassTokens.TextDimHex}]❯ {MudColorPalette.EscapeBbcode(cmd)}[/color]\n");
        }
        CommandSubmitted?.Invoke(cmd);
        if (_input is not null && IsInstanceValid(_input) && _input.IsVisibleInTree())
        {
            _input.GrabFocus();
        }
    }

    private void OnInputGuiEvent(InputEvent @event)
    {
        if (@event is not InputEventKey key || !key.Pressed) return;
        if (key.Keycode == Key.Escape)
        {
            _input.AcceptEvent();
            _input.ReleaseFocus();
            GetViewport().SetInputAsHandled();
        }
        else if (key.Keycode == Key.Up)
        {
            _input.AcceptEvent();
            GetViewport().SetInputAsHandled();
            if (_history.Count > 0)
            {
                if (_historyIndex >= _history.Count || _historyIndex < 0)
                {
                    _draftBeforeHistory = _input.Text;
                    _historyIndex = _history.Count;
                }
                _historyIndex = Math.Max(0, _historyIndex - 1);
                _input.Text = _history[_historyIndex];
                _input.CaretColumn = _input.Text.Length;
            }
            if (!_input.HasFocus()) _input.GrabFocus();
        }
        else if (key.Keycode == Key.Down)
        {
            _input.AcceptEvent();
            GetViewport().SetInputAsHandled();
            if (_history.Count > 0 && _historyIndex >= 0 && _historyIndex < _history.Count)
            {
                _historyIndex = Math.Min(_history.Count, _historyIndex + 1);
                _input.Text = _historyIndex < _history.Count ? _history[_historyIndex] : _draftBeforeHistory;
                _input.CaretColumn = _input.Text.Length;
            }
            if (!_input.HasFocus()) _input.GrabFocus();
        }
    }
}
