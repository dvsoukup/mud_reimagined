using Godot;
using MudReimagined.Features.UI;
using MudReimagined.Features.World.Diorama;
using MudReimagined.Protocol;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Top-right account-wide Global Menu Hub (independent of any individual character).
/// Anchors below the top-right <c>🌐</c> icon button, supports drag-resizing from its edges
/// and bottom corners, and hosts global tabs such as <see cref="AlmanacHubTab"/> ("Atlas")
/// and <see cref="GlobalUiHubTab"/> ("UI").
/// </summary>
public partial class GlobalMenuHub : Control
{
    private const int AnchorMarginPx = 12;
    private const int DefaultDrawerWidthPx = 620;
    private const int DefaultDrawerHeightPx = 540;
    private const int MinDrawerWidthPx = 420;
    private const int MinDrawerHeightPx = 320;
    private const int TabBarGapPx = 4;
    private const int ResizeEdgePx = 10;
    private const int ResizeCornerPx = 18;

    private readonly IObsidianGlassTheme _theme;
    private readonly List<IHubTab> _tabs = new();
    private readonly Dictionary<string, Button> _tabButtons = new(StringComparer.OrdinalIgnoreCase);

    private Control? _anchorButton;
    private PanelContainer _drawerPanel = null!;
    private ConnectedTabBar _tabBar = null!;
    private Control _tabContentHost = null!;
    private string? _activeTabId;
    private bool _isExpanded;
    private bool _uiBuilt;

    // Drag-resize state (top-right anchored drawer supports left, right, bottom, and bottom corners)
    private bool _hasCustomSize;
    private Vector2 _preferredSize = new(DefaultDrawerWidthPx, DefaultDrawerHeightPx);
    private bool _isResizingLeft;
    private bool _isResizingRight;
    private bool _isResizingBottom;
    private Vector2 _resizeStartMouse;
    private Vector2 _resizeStartPos;
    private Vector2 _resizeStartSize;

    /// <summary>Emitted when the Atlas (Almanac) tab requests a live server search or pagination update.</summary>
    public event Action<AlmanacSearchRequest>? OnAlmanacSearchRequested;

    /// <summary>Emitted when the user updates character tab display options in the UI tab.</summary>
    public event Action<CharacterTabDisplayOptions>? TabDisplayOptionsChanged;

    /// <summary>Emitted whenever the global drawer expands or collapses.</summary>
    public event Action<bool>? ExpandedChanged;

    /// <summary>Emitted when a global tab (such as Commands) requests executing a terminal command on the active character.</summary>
    public event Action<string>? CommandRequested;

    /// <summary>Built-in Atlas (Almanac) tab.</summary>
    public AlmanacHubTab AtlasTab { get; }

    /// <summary>Built-in Global UI configuration tab.</summary>
    public GlobalUiHubTab UiTab { get; }

    /// <summary>Built-in Game Commands reference tab.</summary>
    public CommandsHubTab CommandsTab { get; }

    /// <summary>Whether the global menu drawer is currently expanded.</summary>
    public bool IsExpanded => _isExpanded;

    /// <summary>Registered global tabs in display order.</summary>
    public IReadOnlyList<IHubTab> RegisteredTabs => _tabs;

    public GlobalMenuHub() : this(ObsidianGlassStyleFactory.Default) { }

    public GlobalMenuHub(
        IObsidianGlassTheme theme,
        AlmanacHubTab? atlasTab = null,
        GlobalUiHubTab? uiTab = null,
        CommandsHubTab? commandsTab = null,
        IArtAssetRegistry? art = null)
    {
        _theme = theme;
        AtlasTab = atlasTab ?? new AlmanacHubTab(theme, art);
        UiTab = uiTab ?? new GlobalUiHubTab(theme);
        CommandsTab = commandsTab ?? new CommandsHubTab(theme);

        Name = "GlobalMenuHub";
        MouseFilter = MouseFilterEnum.Ignore;

        AtlasTab.OnAlmanacSearchRequested += req => OnAlmanacSearchRequested?.Invoke(req);
        UiTab.TabDisplayOptionsChanged += opts => TabDisplayOptionsChanged?.Invoke(opts);
        CommandsTab.CommandRequested += cmd => CommandRequested?.Invoke(cmd);

        RegisterTab(AtlasTab);
        RegisterTab(UiTab);
        RegisterTab(CommandsTab);
    }

    /// <summary>Sets the top-right button control beneath which the floating drawer anchors.</summary>
    public void SetAnchorButton(Control anchorButton)
    {
        _anchorButton = anchorButton;
    }

    public override void _Ready()
    {
        if (_uiBuilt) return;
        _uiBuilt = true;

        SetAnchorsPreset(LayoutPreset.FullRect);
        MouseFilter = MouseFilterEnum.Ignore;

        BuildDrawerOverlay();
        RebuildTabBarAndViews();
        SetExpanded(false);

        if (_tabs.Count > 0)
        {
            SelectTab(_tabs[0].TabId);
        }
    }

    public void RegisterTab(IHubTab tab)
    {
        if (_tabs.Any(t => string.Equals(t.TabId, tab.TabId, StringComparison.OrdinalIgnoreCase)))
        {
            return;
        }

        _tabs.Add(tab);
        _tabs.Sort((a, b) => a.SortOrder.CompareTo(b.SortOrder));

        if (_uiBuilt)
        {
            RebuildTabBarAndViews();
        }
    }

    public void SelectTab(string tabId)
    {
        var target = _tabs.FirstOrDefault(t => string.Equals(t.TabId, tabId, StringComparison.OrdinalIgnoreCase));
        if (target is null) return;

        _activeTabId = target.TabId;
        foreach (var tab in _tabs)
        {
            bool active = string.Equals(tab.TabId, _activeTabId, StringComparison.OrdinalIgnoreCase);
            tab.View.Visible = active;
        }
        if (_uiBuilt)
        {
            _tabBar.SetActiveTab(_activeTabId);
        }

        target.OnTabActivated();
    }

    public void SetExpanded(bool expanded)
    {
        _isExpanded = expanded;
        if (_uiBuilt)
        {
            if (_isExpanded) PositionDrawerBelowAnchor();
            _drawerPanel.Visible = _isExpanded;
        }
        ExpandedChanged?.Invoke(_isExpanded);
    }

    public void ToggleExpanded() => SetExpanded(!_isExpanded);

    public void ApplyAlmanacSearchResults(AlmanacSearchResponse response) =>
        AtlasTab.ApplySearchResults(response);

    public bool IsPointInsideInteractiveUi(Vector2 globalPos)
    {
        if (_anchorButton is not null && IsInstanceValid(_anchorButton) && _anchorButton.Visible &&
            _anchorButton.GetGlobalRect().HasPoint(globalPos))
        {
            return true;
        }
        if (_drawerPanel is not null && _drawerPanel.Visible && _drawerPanel.GetGlobalRect().HasPoint(globalPos))
        {
            return true;
        }
        return false;
    }

    public bool HasAnyInputFocus() => HasFocusedTextInputRecursive(_drawerPanel);

    public bool IsAnyPopupVisible() => HasVisiblePopupRecursive(_drawerPanel);

    public void ReleaseAllInputFocus() => ReleaseTextInputFocusRecursive(_drawerPanel);

    private void BuildDrawerOverlay()
    {
        _drawerPanel = new PanelContainer
        {
            Name = "GlobalMenuDrawer",
            Size = _preferredSize,
            CustomMinimumSize = new Vector2(MinDrawerWidthPx, MinDrawerHeightPx),
            Visible = false,
            MouseFilter = MouseFilterEnum.Stop,
        };
        _drawerPanel.GuiInput += OnDrawerGuiInput;
        AddChild(_drawerPanel);

        var contentHost = _theme.ApplyFloatingPane(
            _drawerPanel,
            accent: ObsidianSpecularAccent.Cyan,
            headerHeightPx: ObsidianGlassTokens.PaneHeaderHeightPx,
            contentMarginH: 12,
            contentMarginV: 10);

        var rootVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        rootVBox.AddThemeConstantOverride("separation", 8);
        contentHost.AddChild(rootVBox);

        var headerRow = _theme.CreatePaneHeader("GLOBAL HUB", out _, "Account-Wide", ObsidianSpecularAccent.Cyan);
        var closeBtn = new Button
        {
            Text = "✕",
            CustomMinimumSize = new Vector2(26, 24),
        };
        closeBtn.AddThemeFontSizeOverride("font_size", 11);
        _theme.StyleButton(closeBtn, primary: false);
        closeBtn.Pressed += () => SetExpanded(false);
        headerRow.AddChild(closeBtn);
        rootVBox.AddChild(headerRow);

        var tabGroup = new VBoxContainer
        {
            Name = "GlobalHubTabGroup",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        tabGroup.AddThemeConstantOverride("separation", 0);
        rootVBox.AddChild(tabGroup);

        _tabBar = new ConnectedTabBar(_theme)
        {
            Name = "GlobalHubTabBar",
        };
        tabGroup.AddChild(_tabBar);

        var tabContentCard = new PanelContainer
        {
            Name = "GlobalHubTabContentCard",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            ZIndex = 0,
        };
        _theme.StyleTabContentCard(tabContentCard, padH: 10, padV: 10);
        tabGroup.AddChild(tabContentCard);

        _tabContentHost = new Control
        {
            Name = "GlobalHubTabContentHost",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            ClipContents = true,
        };
        tabContentCard.AddChild(_tabContentHost);

        // Bottom-left and bottom-right resize grips (top-right anchored drawer is naturally dragged left/down)
        var footerRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        var leftGrip = new Label
        {
            Text = "◣",
            TooltipText = "Drag corner or edges to resize",
            MouseFilter = MouseFilterEnum.Stop,
            MouseDefaultCursorShape = CursorShape.Bdiagsize,
        };
        leftGrip.AddThemeFontSizeOverride("font_size", 11);
        leftGrip.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        leftGrip.GuiInput += evt => OnCornerGripGuiInput(evt, resizeLeft: true, resizeRight: false);
        footerRow.AddChild(leftGrip);

        footerRow.AddChild(new Control { SizeFlagsHorizontal = SizeFlags.ExpandFill, MouseFilter = MouseFilterEnum.Ignore });

        var rightGrip = new Label
        {
            Text = "◢",
            TooltipText = "Drag corner or edges to resize",
            MouseFilter = MouseFilterEnum.Stop,
            MouseDefaultCursorShape = CursorShape.Fdiagsize,
        };
        rightGrip.AddThemeFontSizeOverride("font_size", 11);
        rightGrip.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        rightGrip.GuiInput += evt => OnCornerGripGuiInput(evt, resizeLeft: false, resizeRight: true);
        footerRow.AddChild(rightGrip);

        rootVBox.AddChild(footerRow);
    }

    private void OnCornerGripGuiInput(InputEvent @event, bool resizeLeft, bool resizeRight)
    {
        if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left)
        {
            if (mb.Pressed)
            {
                _isResizingLeft = resizeLeft;
                _isResizingRight = resizeRight;
                _isResizingBottom = true;
                _resizeStartMouse = GetViewport().GetMousePosition();
                _resizeStartPos = _drawerPanel.Position;
                _resizeStartSize = _drawerPanel.Size;
                GetViewport().SetInputAsHandled();
            }
            else
            {
                _isResizingLeft = false;
                _isResizingRight = false;
                _isResizingBottom = false;
            }
        }
        else if (@event is InputEventMouseMotion && (_isResizingLeft || _isResizingRight || _isResizingBottom))
        {
            ApplyDrawerResize(GetViewport().GetMousePosition());
            GetViewport().SetInputAsHandled();
        }
    }

    private void OnDrawerGuiInput(InputEvent @event)
    {
        if (_drawerPanel is null || !_drawerPanel.Visible) return;

        if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left)
        {
            if (mb.Pressed)
            {
                Vector2 local = mb.Position;
                Vector2 sz = _drawerPanel.Size;
                bool nearLeft = local.X <= ResizeEdgePx;
                bool nearRight = local.X >= sz.X - ResizeEdgePx;
                bool nearBottom = local.Y >= sz.Y - ResizeEdgePx;
                bool nearBottomLeft = local.X <= ResizeCornerPx && local.Y >= sz.Y - ResizeCornerPx;
                bool nearBottomRight = local.X >= sz.X - ResizeCornerPx && local.Y >= sz.Y - ResizeCornerPx;

                if (nearBottomLeft || nearBottomRight || nearLeft || nearRight || nearBottom)
                {
                    _isResizingLeft = nearBottomLeft || nearLeft;
                    _isResizingRight = nearBottomRight || (!nearLeft && nearRight);
                    _isResizingBottom = nearBottomLeft || nearBottomRight || nearBottom;
                    _resizeStartMouse = GetViewport().GetMousePosition();
                    _resizeStartPos = _drawerPanel.Position;
                    _resizeStartSize = sz;
                    GetViewport().SetInputAsHandled();
                }
            }
            else if (_isResizingLeft || _isResizingRight || _isResizingBottom)
            {
                _isResizingLeft = false;
                _isResizingRight = false;
                _isResizingBottom = false;
                GetViewport().SetInputAsHandled();
            }
        }
        else if (@event is InputEventMouseMotion mm)
        {
            if (_isResizingLeft || _isResizingRight || _isResizingBottom)
            {
                ApplyDrawerResize(GetViewport().GetMousePosition());
                GetViewport().SetInputAsHandled();
            }
            else
            {
                Vector2 local = mm.Position;
                Vector2 sz = _drawerPanel.Size;
                bool nearLeft = local.X <= ResizeEdgePx;
                bool nearRight = local.X >= sz.X - ResizeEdgePx;
                bool nearBottom = local.Y >= sz.Y - ResizeEdgePx;
                bool nearBottomLeft = local.X <= ResizeCornerPx && local.Y >= sz.Y - ResizeCornerPx;
                bool nearBottomRight = local.X >= sz.X - ResizeCornerPx && local.Y >= sz.Y - ResizeCornerPx;

                _drawerPanel.MouseDefaultCursorShape = nearBottomLeft
                    ? CursorShape.Bdiagsize
                    : nearBottomRight
                        ? CursorShape.Fdiagsize
                        : (nearLeft || nearRight)
                            ? CursorShape.Hsize
                            : nearBottom
                                ? CursorShape.Vsize
                                : CursorShape.Arrow;
            }
        }
    }

    private void ApplyDrawerResize(Vector2 currentMouseGlobal)
    {
        Vector2 delta = currentMouseGlobal - _resizeStartMouse;
        Vector2 vpSize = GetViewportRect().Size;

        float newX = _resizeStartPos.X;
        float newW = _resizeStartSize.X;
        float newH = _resizeStartSize.Y;

        if (_isResizingLeft)
        {
            float rightEdge = _resizeStartPos.X + _resizeStartSize.X;
            float maxW = MathF.Max(MinDrawerWidthPx, rightEdge - AnchorMarginPx);
            newW = Math.Clamp(_resizeStartSize.X - delta.X, MinDrawerWidthPx, maxW);
            newX = rightEdge - newW;
        }
        else if (_isResizingRight)
        {
            float maxW = MathF.Max(MinDrawerWidthPx, vpSize.X - _resizeStartPos.X - AnchorMarginPx);
            newW = Math.Clamp(_resizeStartSize.X + delta.X, MinDrawerWidthPx, maxW);
        }

        if (_isResizingBottom)
        {
            float maxH = MathF.Max(MinDrawerHeightPx, vpSize.Y - _resizeStartPos.Y - AnchorMarginPx);
            newH = Math.Clamp(_resizeStartSize.Y + delta.Y, MinDrawerHeightPx, maxH);
        }

        _drawerPanel.Position = new Vector2(newX, _resizeStartPos.Y);
        _drawerPanel.Size = new Vector2(newW, newH);
        _preferredSize = _drawerPanel.Size;
        _hasCustomSize = true;
        _tabBar.QueueRelayout();
    }

    private void RebuildTabBarAndViews()
    {
        if (!_uiBuilt) return;

        _tabBar.ClearTabs();
        _tabButtons.Clear();

        foreach (var tab in _tabs)
        {
            var btn = new Button
            {
                Text = string.IsNullOrWhiteSpace(tab.IconGlyph)
                    ? tab.DisplayTitle
                    : $"{tab.IconGlyph} {tab.DisplayTitle}",
                CustomMinimumSize = new Vector2(0, 28),
                FocusMode = FocusModeEnum.None,
            };
            btn.AddThemeFontSizeOverride("font_size", 12);
            string capturedId = tab.TabId;
            btn.Pressed += () => SelectTab(capturedId);
            _tabBar.AddTabButton(tab.TabId, btn);
            _tabButtons[tab.TabId] = btn;

            if (tab.View.GetParent() != _tabContentHost)
            {
                tab.View.GetParent()?.RemoveChild(tab.View);
                tab.View.SetAnchorsPreset(LayoutPreset.FullRect);
                tab.View.Visible = string.Equals(tab.TabId, _activeTabId, StringComparison.OrdinalIgnoreCase);
                _tabContentHost.AddChild(tab.View);
            }
        }

        if (!string.IsNullOrEmpty(_activeTabId))
        {
            _tabBar.SetActiveTab(_activeTabId);
        }
    }

    private void PositionDrawerBelowAnchor()
    {
        var vpSize = GetViewportRect().Size;
        float desiredW = _hasCustomSize ? _preferredSize.X : DefaultDrawerWidthPx;
        float desiredH = _hasCustomSize ? _preferredSize.Y : DefaultDrawerHeightPx;
        float drawerW = MathF.Min(desiredW, MathF.Max(MinDrawerWidthPx, vpSize.X - AnchorMarginPx * 2f));
        float drawerH = MathF.Min(desiredH, MathF.Max(MinDrawerHeightPx, vpSize.Y - 96f));
        _drawerPanel.Size = new Vector2(drawerW, drawerH);

        if (_anchorButton is not null && IsInstanceValid(_anchorButton) && _anchorButton.IsInsideTree())
        {
            var anchorRect = _anchorButton.GetGlobalRect();
            float x = Math.Clamp(anchorRect.End.X - drawerW, AnchorMarginPx, MathF.Max(AnchorMarginPx, vpSize.X - drawerW - AnchorMarginPx));
            float y = anchorRect.End.Y + 6f;
            _drawerPanel.Position = new Vector2(x, y);
        }
        else
        {
            _drawerPanel.Position = new Vector2(MathF.Max(AnchorMarginPx, vpSize.X - drawerW - AnchorMarginPx), AnchorMarginPx + 42f);
        }
    }

    private static bool HasFocusedTextInputRecursive(Node? node)
    {
        if (node is null || !GodotObject.IsInstanceValid(node)) return false;
        if (node is CanvasItem ci && !ci.Visible) return false;
        if ((node is LineEdit || node is TextEdit) && node is Control ctrl && ctrl.HasFocus()) return true;
        foreach (Node child in node.GetChildren())
        {
            if (HasFocusedTextInputRecursive(child)) return true;
        }
        return false;
    }

    private static bool HasVisiblePopupRecursive(Node? node)
    {
        if (node is null || !GodotObject.IsInstanceValid(node)) return false;
        if (node is PopupMenu pm && pm.Visible) return true;
        if (node is OptionButton ob && ob.GetPopup().Visible) return true;
        if (node is MenuButton mb && mb.GetPopup().Visible) return true;
        foreach (Node child in node.GetChildren())
        {
            if (HasVisiblePopupRecursive(child)) return true;
        }
        return false;
    }

    private static void ReleaseTextInputFocusRecursive(Node? node)
    {
        if (node is null || !GodotObject.IsInstanceValid(node)) return;
        if ((node is LineEdit || node is TextEdit) && node is Control ctrl && ctrl.HasFocus())
        {
            ctrl.ReleaseFocus();
        }
        foreach (Node child in node.GetChildren())
        {
            ReleaseTextInputFocusRecursive(child);
        }
    }
}
