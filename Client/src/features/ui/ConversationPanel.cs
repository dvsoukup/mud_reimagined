using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Bottom pane on the right side of the game window.
/// Renders MajorMUD chat channels (gossip, telepath, say, yell, auction, broadcast, gangpath)
/// according to the reference color conventions, with a quick channel composer.
/// </summary>
public partial class ConversationPanel : PanelContainer
{
    public event Action<string, string, string>? ChatSubmitted; // (channel, target, message)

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

    public override void _Ready()
    {
        var panelStyle = new StyleBoxFlat
        {
            BgColor = new Color(0.042f, 0.055f, 0.082f, 0.98f),
            BorderColor = new Color(0.22f, 0.30f, 0.42f, 0.9f),
            BorderWidthTop = 2,
            BorderWidthBottom = 1,
            BorderWidthLeft = 2,
            BorderWidthRight = 1,
            ContentMarginLeft = 10,
            ContentMarginRight = 10,
            ContentMarginTop = 6,
            ContentMarginBottom = 6,
        };
        AddThemeStyleboxOverride("panel", panelStyle);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill, SizeFlagsVertical = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 5);
        AddChild(vbox);

        var header = new Label { Text = "CONVERSATIONS  (Gossip • Telepath • Say • Yell • Auction)" };
        header.AddThemeFontSizeOverride("font_size", 11);
        header.AddThemeColorOverride("font_color", new Color(0.58f, 0.68f, 0.80f));
        vbox.AddChild(header);

        _chatLog = new RichTextLabel
        {
            BbcodeEnabled = true,
            ScrollFollowing = true,
            SelectionEnabled = true,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        _chatLog.AddThemeFontSizeOverride("normal_font_size", 13);
        _chatLog.AddThemeFontSizeOverride("bold_font_size", 13);
        _chatLog.AppendText("[color=#64748b]Realm channels connected. Gossips, telepaths, says, and yells appear here.[/color]\n");
        vbox.AddChild(_chatLog);

        var composer = new HBoxContainer();
        composer.AddThemeConstantOverride("separation", 5);
        vbox.AddChild(composer);

        _channelPicker = new OptionButton { CustomMinimumSize = new Vector2(92, 0) };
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
        composer.AddChild(_targetInput);

        _messageInput = new LineEdit
        {
            PlaceholderText = "Send message...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _messageInput.TextSubmitted += _ => SubmitCurrentChat();
        composer.AddChild(_messageInput);

        var sendBtn = new Button { Text = "Send" };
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
