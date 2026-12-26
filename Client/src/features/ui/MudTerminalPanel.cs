using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Bottom-left traditional MajorMUD colored terminal pane (occupies ~20% of left side height).
/// Displays server-styled room descriptions, ground notices, NPCs/mobs, exits, combat logs,
/// and provides a classic MUD command prompt input with command history.
/// </summary>
public partial class MudTerminalPanel : PanelContainer
{
    public event Action<string>? CommandSubmitted;
    public event Action<string>? ExitDirectionClicked;

    private RichTextLabel _log = null!;
    private LineEdit _input = null!;
    private HBoxContainer _exitsBar = null!;
    private readonly List<string> _history = new();
    private int _historyIndex = -1;

    public bool HasInputFocus => _input is not null && _input.HasFocus();

    public override void _Ready()
    {
        var panelStyle = new StyleBoxFlat
        {
            BgColor = new Color(0.035f, 0.047f, 0.07f, 0.98f),
            BorderColor = new Color(0.2f, 0.28f, 0.38f, 0.9f),
            BorderWidthTop = 2,
            BorderWidthBottom = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            ContentMarginLeft = 10,
            ContentMarginRight = 10,
            ContentMarginTop = 6,
            ContentMarginBottom = 6,
        };
        AddThemeStyleboxOverride("panel", panelStyle);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill, SizeFlagsVertical = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 4);
        AddChild(vbox);

        // Compact clickable exits strip at top of terminal
        _exitsBar = new HBoxContainer();
        _exitsBar.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(_exitsBar);

        // Scrolling colored MUD terminal output
        _log = new RichTextLabel
        {
            BbcodeEnabled = true,
            ScrollFollowing = true,
            SelectionEnabled = true,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        _log.AddThemeFontSizeOverride("normal_font_size", 13);
        _log.AddThemeFontSizeOverride("bold_font_size", 13);
        vbox.AddChild(_log);

        // Command input bar
        var inputRow = new HBoxContainer();
        inputRow.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(inputRow);

        var promptLbl = new Label { Text = ">" };
        promptLbl.AddThemeColorOverride("font_color", new Color(0.29f, 0.87f, 0.50f));
        promptLbl.AddThemeFontSizeOverride("font_size", 14);
        inputRow.AddChild(promptLbl);

        _input = new LineEdit
        {
            PlaceholderText = "Type MUD command (look, n/s/e/w, attack <mob>, cast <spell>, get all, inv, stat, rest, help)...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CaretBlink = true,
        };
        _input.TextSubmitted += OnTextSubmitted;
        _input.GuiInput += OnInputGuiEvent;
        inputRow.AddChild(_input);

        var sendBtn = new Button { Text = "Send" };
        sendBtn.Pressed += () => OnTextSubmitted(_input.Text);
        inputRow.AddChild(sendBtn);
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
        lbl.AddThemeFontSizeOverride("font_size", 12);
        lbl.AddThemeColorOverride("font_color", new Color(0.29f, 0.87f, 0.50f));
        _exitsBar.AddChild(lbl);

        var roomLookup = snapshot.VisibleRooms.ToDictionary(r => r.RoomId, StringComparer.OrdinalIgnoreCase);
        foreach (var ex in currentRoom.Exits.Where(e => !e.IsHidden || e.IsRevealed))
        {
            string destName = roomLookup.TryGetValue(ex.TargetRoomId, out var target)
                ? target.Name
                : ex.TargetRoomId;
            if (destName.Length > 18) destName = destName[..17] + "…";

            var btn = new Button { Text = $"{ex.Direction}: {destName}" };
            btn.AddThemeFontSizeOverride("font_size", 11);
            btn.AddThemeColorOverride("font_color", ex.IsHidden
                ? new Color(0.22f, 0.94f, 0.86f)
                : ex.Direction is "U" or "D"
                    ? new Color(0.55f, 0.86f, 1.0f)
                    : new Color(0.94f, 0.8f, 0.46f));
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
            _log.AppendText($"[color=#64748b]> {MudColorPalette.EscapeBbcode(cmd)}[/color]\n");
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
