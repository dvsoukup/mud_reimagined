using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Bottom-left traditional MajorMUD colored terminal pane styled with the Obsidian Glass
/// floating pane theme (F-048.1 &amp; F-048.2). Displays server-styled room descriptions,
/// combat logs, clickable exits, and a recessed glass command prompt with history.
/// </summary>
public partial class MudTerminalPanel : PanelContainer
{
    public event Action<string>? CommandSubmitted;
    public event Action<string>? ExitDirectionClicked;
    public event Action? ToggleWorldViewRequested;

    private const int TerminalFontSizePx = 13;
    private const int ExitPillCornerRadiusPx = 6;
    private const int MaxExitLabelLength = 18;

    private readonly IObsidianGlassTheme _theme;

    private RichTextLabel _log = null!;
    private LineEdit _input = null!;
    private HBoxContainer _exitsBar = null!;
    private Button _worldToggleBtn = null!;
    private readonly List<string> _history = new();
    private int _historyIndex = -1;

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

        // Scrolling colored MUD terminal output
        _log = new RichTextLabel
        {
            BbcodeEnabled = true,
            ScrollFollowing = true,
            SelectionEnabled = true,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        _log.AddThemeFontSizeOverride("normal_font_size", TerminalFontSizePx);
        _log.AddThemeFontSizeOverride("bold_font_size", TerminalFontSizePx);
        _log.AddThemeColorOverride("default_color", ObsidianGlassTokens.TextMain);
        vbox.AddChild(_log);

        // Recessed glass command input bar
        var inputRow = new HBoxContainer();
        inputRow.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(inputRow);

        var promptLbl = new Label { Text = "❯" };
        promptLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        promptLbl.AddThemeFontSizeOverride("font_size", 13);
        inputRow.AddChild(promptLbl);

        _input = new LineEdit
        {
            PlaceholderText = "Enter command (look, n/s/e/w, attack <mob>, cast <spell>, get all, inv, stat, rest, help)...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CaretBlink = true,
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
        if (!string.IsNullOrEmpty(cmd))
        {
            if (_history.Count == 0 || _history[^1] != cmd)
                _history.Add(cmd);
            _historyIndex = _history.Count;
            _log.AppendText($"[color={ObsidianGlassTokens.TextDimHex}]❯ {MudColorPalette.EscapeBbcode(cmd)}[/color]\n");
        }
        CommandSubmitted?.Invoke(cmd);
    }

    private void OnInputGuiEvent(InputEvent @event)
    {
        if (@event is not InputEventKey key || !key.Pressed) return;
        if (key.Keycode == Key.Escape)
        {
            _input.ReleaseFocus();
        }
        else if (key.Keycode == Key.Up && _history.Count > 0)
        {
            _historyIndex = Math.Max(0, _historyIndex - 1);
            _input.Text = _history[_historyIndex];
            _input.CaretColumn = _input.Text.Length;
            GetViewport().SetInputAsHandled();
        }
        else if (key.Keycode == Key.Down && _history.Count > 0)
        {
            _historyIndex = Math.Min(_history.Count, _historyIndex + 1);
            _input.Text = _historyIndex < _history.Count ? _history[_historyIndex] : "";
            _input.CaretColumn = _input.Text.Length;
            GetViewport().SetInputAsHandled();
        }
    }
}
