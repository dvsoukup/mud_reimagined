using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Bottom pane on the right side of the game window styled with the Obsidian Glass floating
/// pane theme (F-048.1 &amp; F-048.2). Renders MajorMUD chat channels (gossip, telepath, say,
/// yell, auction, broadcast, gangpath) with a recessed glass channel composer.
/// </summary>
public partial class ConversationPanel : PanelContainer
{
    public event Action<string, string, string>? ChatSubmitted; // (channel, target, message)

    private const int ChatFontSizePx = 13;

    private readonly IObsidianGlassTheme _theme;

    private RichTextLabel _chatLog = null!;
    private OptionButton _channelPicker = null!;
    private LineEdit _targetInput = null!;
    private LineEdit _messageInput = null!;
    private string _localPlayerName = "";

    private static readonly (string Label, string Channel)[] Channels =
    {
        ("Gossip", "gossip"),
        ("Say", "say"),
        ("Yell", "yell"),
        ("Telepath", "telepath"),
        ("Auction", "auction"),
        ("Broadcast", "broadcast"),
        ("Gangpath", "gangpath"),
    };

    public bool HasInputFocus =>
        (_messageInput is not null && _messageInput.HasFocus()) ||
        (_targetInput is not null && _targetInput.HasFocus());

    public bool HasSelectedChatText =>
        _chatLog is not null && !string.IsNullOrEmpty(_chatLog.GetSelectedText());

    public bool IsChannelPopupVisible =>
        _channelPicker is not null && _channelPicker.GetPopup().Visible;

    public bool IsInteractiveComposerControlAt(Vector2 globalPos) =>
        (_targetInput is not null && _targetInput.Visible && _targetInput.GetGlobalRect().HasPoint(globalPos)) ||
        (_channelPicker is not null && _channelPicker.GetGlobalRect().HasPoint(globalPos));

    public void FocusMessageInput()
    {
        if (_messageInput is not null && !_messageInput.HasFocus())
        {
            _messageInput.GrabFocus();
        }
    }

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public ConversationPanel() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the Conversations panel with injected Obsidian Glass theme service.</summary>
    public ConversationPanel(IObsidianGlassTheme theme)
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

        // Frosted Pane Header
        var headerRow = _theme.CreatePaneHeader("CONVERSATIONS", out _, "Realm Channels", ObsidianSpecularAccent.Cyan);
        vbox.AddChild(headerRow);

        _chatLog = new RichTextLabel
        {
            BbcodeEnabled = true,
            ScrollFollowing = true,
            SelectionEnabled = true,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        _chatLog.AddThemeFontSizeOverride("normal_font_size", ChatFontSizePx);
        _chatLog.AddThemeFontSizeOverride("bold_font_size", ChatFontSizePx);
        _chatLog.AddThemeColorOverride("default_color", ObsidianGlassTokens.TextMain);
        _chatLog.AppendText($"[color={ObsidianGlassTokens.TextDimHex}]Realm channels connected. Gossips, telepaths, says, and yells appear here.[/color]\n");
        vbox.AddChild(_chatLog);

        var composer = new HBoxContainer();
        composer.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(composer);

        _channelPicker = new OptionButton { CustomMinimumSize = new Vector2(96, 0) };
        _channelPicker.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleOptionButton(_channelPicker);
        foreach (var (lbl, _) in Channels) _channelPicker.AddItem(lbl);
        _channelPicker.ItemSelected += idx =>
        {
            _targetInput.Visible = Channels[idx].Channel == "telepath";
        };
        composer.AddChild(_channelPicker);

        _targetInput = new LineEdit
        {
            PlaceholderText = "Target",
            CustomMinimumSize = new Vector2(88, 0),
            Visible = false,
        };
        _targetInput.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleLineEdit(_targetInput);
        composer.AddChild(_targetInput);

        _messageInput = new LineEdit
        {
            PlaceholderText = "Message channel...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _messageInput.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleLineEdit(_messageInput);
        _messageInput.TextSubmitted += _ => SubmitCurrentChat();
        composer.AddChild(_messageInput);

        var sendBtn = new Button { Text = "Send", CustomMinimumSize = new Vector2(56, 0) };
        sendBtn.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleButton(sendBtn, primary: true);
        sendBtn.Pressed += SubmitCurrentChat;
        composer.AddChild(sendBtn);
    }

    public void SetLocalPlayerName(string name)
    {
        _localPlayerName = name;
    }

    public void AppendChatEvent(ChatMessageEvent evt)
    {
        _chatLog.AppendText(MudColorPalette.FormatChatEvent(evt, _localPlayerName));
    }

    public void ReleaseInputFocus()
    {
        _messageInput?.ReleaseFocus();
        _targetInput?.ReleaseFocus();
    }

    private void SubmitCurrentChat()
    {
        string msg = _messageInput.Text.Trim();
        if (string.IsNullOrEmpty(msg)) return;
        int idx = Math.Clamp(_channelPicker.Selected, 0, Channels.Length - 1);
        string channel = Channels[idx].Channel;
        string target = _targetInput.Text.Trim();
        _messageInput.Text = "";
        ChatSubmitted?.Invoke(channel, target, msg);
    }
}
