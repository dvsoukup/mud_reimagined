using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Bottom pane on the right side of the game window styled with the Obsidian Glass floating
/// pane theme (F-048.1 &amp; F-048.2). Renders MajorMUD chat channels (gossip, telepath, say,
/// yell, auction, broadcast, gangpath) with a recessed glass channel composer.
/// </summary>
public partial class ConversationPanel : PanelContainer, IDashboardCardControl
{
    public event Action<string, string, string>? ChatSubmitted; // (channel, target, message)

    private const int ChatFontSizePx = 13;
    private const int FilterButtonFontSizePx = 11;
    private const int MaxHistoryEntries = 500;
    private const int FilterEnableAllId = 100;
    private const int FilterMuteAllId = 101;

    /// <summary>Per-channel filter options preserving full underlying chat history (F-021).</summary>
    public enum ChatFilterTab
    {
        All,
        Room,
        Party,
        Gang,
        Gossip,
        Auction,
        Tell,
        Broadcast,
    }

    private readonly IObsidianGlassTheme _theme;
    private readonly List<ChatMessageEvent> _history = new();
    private readonly HashSet<ChatFilterTab> _enabledFilters = new()
    {
        ChatFilterTab.Room,
        ChatFilterTab.Party,
        ChatFilterTab.Gang,
        ChatFilterTab.Gossip,
        ChatFilterTab.Auction,
        ChatFilterTab.Tell,
        ChatFilterTab.Broadcast,
    };

    private RichTextLabel _chatLog = null!;
    private PanelContainer _chatLogInset = null!;
    private MenuButton _filterMenuButton = null!;
    private OptionButton _channelPicker = null!;
    private LineEdit _targetInput = null!;
    private LineEdit _messageInput = null!;
    private string _localPlayerName = "";
    public Control? DragHandleControl { get; private set; }

    private static readonly (string Label, string Channel)[] Channels =
    {
        ("Gossip", "gossip"),
        ("Say", "say"),
        ("Yell", "yell"),
        ("Party", "party"),
        ("Telepath", "telepath"),
        ("Auction", "auction"),
        ("Broadcast", "broadcast"),
        ("Gangpath", "gangpath"),
    };

    private static readonly (int Id, string Label, ChatFilterTab Tab)[] FilterCheckItems =
    {
        (0, "Room (Say / Yell)", ChatFilterTab.Room),
        (1, "Party", ChatFilterTab.Party),
        (2, "Gang", ChatFilterTab.Gang),
        (3, "Gossip", ChatFilterTab.Gossip),
        (4, "Auction", ChatFilterTab.Auction),
        (5, "Tell (Telepath)", ChatFilterTab.Tell),
        (6, "Broadcast", ChatFilterTab.Broadcast),
    };

    public bool HasInputFocus =>
        (_messageInput is not null && _messageInput.HasFocus()) ||
        (_targetInput is not null && _targetInput.HasFocus());

    public bool HasSelectedChatText =>
        _chatLog is not null && !string.IsNullOrEmpty(_chatLog.GetSelectedText());

    public bool IsChannelPopupVisible =>
        (_channelPicker is not null && _channelPicker.GetPopup().Visible) ||
        (_filterMenuButton is not null && _filterMenuButton.GetPopup().Visible);

    public bool IsInteractiveComposerControlAt(Vector2 globalPos) =>
        (_targetInput is not null && _targetInput.Visible && _targetInput.GetGlobalRect().HasPoint(globalPos)) ||
        (_channelPicker is not null && _channelPicker.GetGlobalRect().HasPoint(globalPos)) ||
        (_filterMenuButton is not null && _filterMenuButton.GetGlobalRect().HasPoint(globalPos));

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

        // Frosted Pane Header with integrated Checkbox Filter Dropdown (F-021)
        var headerRow = _theme.CreatePaneHeader("CONVERSATIONS", out _, null, ObsidianSpecularAccent.Cyan);
        DragHandleControl = headerRow;
        vbox.AddChild(headerRow);

        _filterMenuButton = new MenuButton
        {
            Text = "Filter ▾",
            Flat = false,
        };
        _filterMenuButton.AddThemeFontSizeOverride("font_size", FilterButtonFontSizePx);
        var filterPopup = _filterMenuButton.GetPopup();
        filterPopup.HideOnCheckableItemSelection = false;
        foreach (var (id, label, tab) in FilterCheckItems)
        {
            filterPopup.AddCheckItem(label, id);
            int idx = filterPopup.GetItemIndex(id);
            filterPopup.SetItemChecked(idx, _enabledFilters.Contains(tab));
        }
        filterPopup.AddSeparator();
        filterPopup.AddItem("Enable All Channels", FilterEnableAllId);
        filterPopup.AddItem("Mute All Channels", FilterMuteAllId);
        filterPopup.IdPressed += OnFilterMenuIdPressed;
        _theme.StyleMenuButton(_filterMenuButton);
        headerRow.AddChild(_filterMenuButton);
        UpdateFilterButtonLabel();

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
        _chatLog.AddThemeColorOverride("default_color", Color.FromHtml("#e6edf7"));
        _chatLog.AddThemeStyleboxOverride("focus", new StyleBoxEmpty());
        _chatLog.AppendText($"[color={ObsidianGlassTokens.TextDimHex}]Realm channels connected. Gossips, telepaths, says, and yells appear here.[/color]\n");
        _chatLogInset = new PanelContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        _chatLogInset.AddChild(_chatLog);
        vbox.AddChild(_chatLogInset);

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
        if (_chatLogInset is not null && IsInstanceValid(_chatLogInset))
        {
            _chatLogInset.AddThemeStyleboxOverride("panel", new StyleBoxFlat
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
    }

    public void SetLocalPlayerName(string name)
    {
        _localPlayerName = name;
    }

    public void AppendChatEvent(ChatMessageEvent evt)
    {
        if (evt is null) return;
        _history.Add(evt);
        if (_history.Count > MaxHistoryEntries)
        {
            _history.RemoveAt(0);
        }

        if (_chatLog is not null && MatchesEnabledFilters(evt.Channel))
        {
            _chatLog.AppendText(MudColorPalette.FormatChatEvent(evt, _localPlayerName));
        }
    }

    /// <summary>Toggles a single channel filter on or off and re-renders from retained history.</summary>
    public void SetChannelFilterEnabled(ChatFilterTab filter, bool enabled)
    {
        if (filter == ChatFilterTab.All)
        {
            SetAllFiltersEnabled(enabled);
            return;
        }

        if (enabled) _enabledFilters.Add(filter);
        else _enabledFilters.Remove(filter);

        SyncFilterPopupCheckmarks();
        UpdateFilterButtonLabel();
        RebuildFilteredLog();
    }

    /// <summary>Returns true when the given channel name matches the currently enabled checkbox filters.</summary>
    public bool MatchesEnabledFilters(string? channel)
    {
        string norm = (channel ?? string.Empty).Trim().ToLowerInvariant();
        foreach (var filter in _enabledFilters)
        {
            if (MatchesFilter(norm, filter)) return true;
        }
        return false;
    }

    /// <summary>Returns true when the given channel name belongs to the specified filter category.</summary>
    public static bool MatchesFilter(string? channel, ChatFilterTab filter)
    {
        if (filter == ChatFilterTab.All) return true;
        string norm = (channel ?? string.Empty).Trim().ToLowerInvariant();
        return filter switch
        {
            ChatFilterTab.Room => norm is "say" or "yell" or "npc",
            ChatFilterTab.Party => norm == "party",
            ChatFilterTab.Gang => norm == "gangpath",
            ChatFilterTab.Gossip => norm == "gossip",
            ChatFilterTab.Auction => norm == "auction",
            ChatFilterTab.Tell => norm is "telepath" or "telepath_sent",
            ChatFilterTab.Broadcast => norm == "broadcast",
            _ => true,
        };
    }

    private void OnFilterMenuIdPressed(long id)
    {
        int itemId = (int)id;
        if (itemId == FilterEnableAllId)
        {
            SetAllFiltersEnabled(true);
            return;
        }
        if (itemId == FilterMuteAllId)
        {
            SetAllFiltersEnabled(false);
            return;
        }

        foreach (var (checkId, _, tab) in FilterCheckItems)
        {
            if (checkId == itemId)
            {
                bool nowEnabled = !_enabledFilters.Contains(tab);
                SetChannelFilterEnabled(tab, nowEnabled);
                return;
            }
        }
    }

    private void SetAllFiltersEnabled(bool enabled)
    {
        _enabledFilters.Clear();
        if (enabled)
        {
            foreach (var (_, _, tab) in FilterCheckItems)
            {
                _enabledFilters.Add(tab);
            }
        }

        SyncFilterPopupCheckmarks();
        UpdateFilterButtonLabel();
        RebuildFilteredLog();
    }

    private void SyncFilterPopupCheckmarks()
    {
        if (_filterMenuButton is null) return;
        var popup = _filterMenuButton.GetPopup();
        foreach (var (id, _, tab) in FilterCheckItems)
        {
            int idx = popup.GetItemIndex(id);
            if (idx >= 0)
            {
                popup.SetItemChecked(idx, _enabledFilters.Contains(tab));
            }
        }
    }

    private void UpdateFilterButtonLabel()
    {
        if (_filterMenuButton is null) return;
        int total = FilterCheckItems.Length;
        int active = _enabledFilters.Count;
        _filterMenuButton.Text = active == total ? "Filter: All ▾" : $"Filter ({active}/{total}) ▾";
    }

    private void RebuildFilteredLog()
    {
        if (_chatLog is null) return;
        _chatLog.Clear();
        if (_history.Count == 0)
        {
            _chatLog.AppendText($"[color={ObsidianGlassTokens.TextDimHex}]Realm channels connected. Gossips, telepaths, party, says, and yells appear here.[/color]\n");
            return;
        }

        foreach (var evt in _history)
        {
            if (MatchesEnabledFilters(evt.Channel))
            {
                _chatLog.AppendText(MudColorPalette.FormatChatEvent(evt, _localPlayerName));
            }
        }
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
