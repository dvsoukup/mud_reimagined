using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Adjustable (draggable &amp; 4-corner resizable) Obsidian Glass floating window displaying
/// ALL accumulated character stat and ability bonuses/debuffs combined from every active source
/// (equipped gear, active spells/buffs/debuffs, racial bonuses, permanent/quest rewards) —
/// organized cleanly into 3 borderless sections without source clutter.
/// Consumes all clicks and scroll wheel events so background cards never activate or scroll.
/// </summary>
public partial class CharacterAbilitiesPanel : Control
{
    /// <summary>Raised when the player closes the window via the close button.</summary>
    public event Action? Closed;

    private const float DefaultWidthPx = 580f;
    private const float DefaultHeightPx = 310f;
    private const float MinWidthPx = 420f;
    private const float MinHeightPx = 210f;
    private const float CornerGripSizePx = 16f;

    private enum ResizeCorner
    {
        None,
        TopLeft,
        TopRight,
        BottomLeft,
        BottomRight,
    }

    private readonly IObsidianGlassTheme _theme;
    private readonly List<AccumulatedStatProto> _lastBonuses = new();
    private bool _hasInitialPosition;

    // Floating window drag & 4-corner resize state
    private bool _draggingWindow;
    private Vector2 _dragOffset;
    private ResizeCorner _activeResizeCorner = ResizeCorner.None;
    private Vector2 _resizeStartMouse;
    private Vector2 _resizeStartPos;
    private Vector2 _resizeStartSize;

    // UI controls
    private PanelContainer _windowFrame = null!;
    private Label _summaryBadge = null!;
    private ScrollContainer _bodyScroll = null!;
    private VBoxContainer _combatList = null!;
    private VBoxContainer _attributesList = null!;
    private VBoxContainer _skillsList = null!;
    private Label _combatHeader = null!;
    private Label _attributesHeader = null!;
    private Label _skillsHeader = null!;
    private Label _emptyNotice = null!;
    private HBoxContainer _columnsRow = null!;

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public CharacterAbilitiesPanel() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the Character Stats &amp; Abilities window with injected Obsidian Glass theme.</summary>
    public CharacterAbilitiesPanel(IObsidianGlassTheme theme)
    {
        _theme = theme;
    }

    public override void _Ready()
    {
        Size = new Vector2(DefaultWidthPx, DefaultHeightPx);
        CustomMinimumSize = new Vector2(MinWidthPx, MinHeightPx);
        MouseFilter = MouseFilterEnum.Stop;

        _windowFrame = new PanelContainer
        {
            MouseFilter = MouseFilterEnum.Stop,
        };
        _windowFrame.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        AddChild(_windowFrame);

        var contentHost = _theme.ApplyFloatingPane(
            _windowFrame,
            accent: ObsidianSpecularAccent.Cyan,
            headerHeightPx: ObsidianGlassTokens.PaneHeaderHeightPx + 4);

        var rootVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        rootVBox.AddThemeConstantOverride("separation", 8);
        contentHost.AddChild(rootVBox);

        // Draggable window header bar
        var headerRow = _theme.CreatePaneHeader("CHARACTER STATS & ABILITIES", out var badge, "0 Active", ObsidianSpecularAccent.Cyan);
        headerRow.MouseFilter = MouseFilterEnum.Stop;
        headerRow.MouseDefaultCursorShape = CursorShape.Move;
        headerRow.GuiInput += OnHeaderGuiInput;
        _summaryBadge = badge!;

        var closeBtn = new Button
        {
            Text = "×",
            CustomMinimumSize = new Vector2(24, 22),
            TooltipText = "Close Stats & Abilities",
            MouseDefaultCursorShape = CursorShape.PointingHand,
        };
        closeBtn.AddThemeFontSizeOverride("font_size", 14);
        _theme.StyleButton(closeBtn, primary: false);
        closeBtn.Pressed += CloseWindow;
        headerRow.AddChild(closeBtn);
        rootVBox.AddChild(headerRow);

        // Scrollable 3-column body (captures wheel scroll cleanly without passing through)
        _bodyScroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
            VerticalScrollMode = ScrollContainer.ScrollMode.Auto,
            MouseFilter = MouseFilterEnum.Stop,
        };
        _bodyScroll.GuiInput += OnScrollSurfaceGuiInput;
        rootVBox.AddChild(_bodyScroll);

        var bodyPad = new MarginContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        bodyPad.AddThemeConstantOverride("margin_left", 6);
        bodyPad.AddThemeConstantOverride("margin_right", 6);
        bodyPad.AddThemeConstantOverride("margin_top", 4);
        bodyPad.AddThemeConstantOverride("margin_bottom", 6);
        _bodyScroll.AddChild(bodyPad);

        var bodyStack = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        bodyStack.AddThemeConstantOverride("separation", 8);
        bodyPad.AddChild(bodyStack);

        _emptyNotice = new Label
        {
            Text = "No active stat or ability modifiers from gear, spells, or effects.",
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            Visible = true,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        _emptyNotice.AddThemeFontSizeOverride("font_size", 11);
        _emptyNotice.AddThemeColorOverride("font_color", _theme.ActivePalette.TextDim);
        bodyStack.AddChild(_emptyNotice);

        _columnsRow = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Visible = false,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        _columnsRow.AddThemeConstantOverride("separation", 20);
        bodyStack.AddChild(_columnsRow);

        _combatList = CreateCategoryColumn("COMBAT & DEFENSE", out _combatHeader);
        _attributesList = CreateCategoryColumn("ATTRIBUTES & VITALS", out _attributesHeader);
        _skillsList = CreateCategoryColumn("SKILLS & RESISTANCES", out _skillsHeader);

        // 4 Corner Resize Handles
        AddCornerResizeGrip(ResizeCorner.TopLeft);
        AddCornerResizeGrip(ResizeCorner.TopRight);
        AddCornerResizeGrip(ResizeCorner.BottomLeft);
        AddCornerResizeGrip(ResizeCorner.BottomRight);

        _theme.ThemeChanged += OnThemeChanged;
    }

    public override void _ExitTree()
    {
        _theme.ThemeChanged -= OnThemeChanged;
    }

    public override void _GuiInput(InputEvent @event)
    {
        // Consume all mouse clicks and wheel events on this floating window so background cards never react
        if (@event is InputEventMouseButton)
        {
            AcceptEvent();
        }
    }

    private void OnScrollSurfaceGuiInput(InputEvent @event)
    {
        // Prevent wheel-up/down from bubbling past the ScrollContainer to background cards when at top/bottom
        if (@event is InputEventMouseButton mb)
        {
            if (mb.ButtonIndex is MouseButton.Left or MouseButton.Right or MouseButton.Middle)
            {
                MoveToFront();
                AcceptEvent();
            }
            else if (mb.ButtonIndex is MouseButton.WheelUp or MouseButton.WheelDown)
            {
                // Let the ScrollContainer adjust its own scroll bar, then consume the event
                if (_bodyScroll is not null)
                {
                    int delta = mb.ButtonIndex == MouseButton.WheelDown ? 28 : -28;
                    _bodyScroll.ScrollVertical = Math.Max(0, _bodyScroll.ScrollVertical + delta);
                }
                AcceptEvent();
            }
        }
    }

    /// <summary>Opens or closes the Character Stats &amp; Abilities window.</summary>
    public void ToggleWindow()
    {
        if (Visible)
        {
            CloseWindow();
            return;
        }

        if (!_hasInitialPosition)
        {
            Vector2 vp = GetViewportRect().Size;
            float w = Mathf.Clamp(DefaultWidthPx, MinWidthPx, MathF.Max(MinWidthPx, vp.X - 48f));
            float h = Mathf.Clamp(DefaultHeightPx, MinHeightPx, MathF.Max(MinHeightPx, vp.Y * 0.65f));
            Size = new Vector2(w, h);
            Position = new Vector2(
                MathF.Max(24f, (vp.X - w) * 0.5f + 24f),
                MathF.Max(56f, (vp.Y - h) * 0.5f - 24f));
            _hasInitialPosition = true;
        }
        else
        {
            ClampToViewport();
        }

        Visible = true;
        MoveToFront();
    }

    /// <summary>Hides the window immediately without emitting a toggle command.</summary>
    public void CloseWindow()
    {
        Visible = false;
        _draggingWindow = false;
        _activeResizeCorner = ResizeCorner.None;
        Closed?.Invoke();
    }

    /// <summary>Updates the 3-column combined ability/stat display from server state.</summary>
    public void ApplyCharacterState(CharacterStateEvent state)
    {
        if (state is null) return;
        _lastBonuses.Clear();
        _lastBonuses.AddRange(state.TotalAbilityBonuses.Where(b => b.Value != 0));
        RenderBonuses();
    }

    private void RenderBonuses()
    {
        if (_combatList is null || _attributesList is null || _skillsList is null) return;

        ClearChildren(_combatList);
        ClearChildren(_attributesList);
        ClearChildren(_skillsList);

        if (_summaryBadge is not null)
        {
            _summaryBadge.Text = _lastBonuses.Count == 1 ? "1 Active" : $"{_lastBonuses.Count} Active";
        }

        if (_lastBonuses.Count == 0)
        {
            _emptyNotice.Visible = true;
            _columnsRow.Visible = false;
            return;
        }

        _emptyNotice.Visible = false;
        _columnsRow.Visible = true;

        var pal = _theme.ActivePalette;
        int combatCount = 0;
        int attrCount = 0;
        int skillCount = 0;

        foreach (var stat in _lastBonuses)
        {
            VBoxContainer target = stat.Category.ToUpperInvariant() switch
            {
                "COMBAT" => _combatList,
                "ATTRIBUTES" => _attributesList,
                _ => _skillsList,
            };

            if (target == _combatList) combatCount++;
            else if (target == _attributesList) attrCount++;
            else skillCount++;

            target.AddChild(CreateStatRow(stat, pal));
        }

        if (combatCount == 0) _combatList.AddChild(CreateDashRow(pal));
        if (attrCount == 0) _attributesList.AddChild(CreateDashRow(pal));
        if (skillCount == 0) _skillsList.AddChild(CreateDashRow(pal));
    }

    private VBoxContainer CreateCategoryColumn(string title, out Label headerLabel)
    {
        var col = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        col.AddThemeConstantOverride("separation", 5);
        _columnsRow.AddChild(col);

        headerLabel = new Label
        {
            Text = title,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        headerLabel.AddThemeFontSizeOverride("font_size", 10);
        headerLabel.AddThemeColorOverride("font_color", _theme.ActivePalette.AccentPrimary);
        col.AddChild(headerLabel);

        col.AddChild(_theme.CreateDivider());

        var list = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        list.AddThemeConstantOverride("separation", 4);
        col.AddChild(list);
        return list;
    }

    private static HBoxContainer CreateStatRow(AccumulatedStatProto stat, UiThemePalette pal)
    {
        var row = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        row.AddThemeConstantOverride("separation", 8);

        var nameLbl = new Label
        {
            Text = stat.Label,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            ClipText = true,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        nameLbl.AddThemeFontSizeOverride("font_size", 11);
        nameLbl.AddThemeColorOverride("font_color", pal.TextMain);
        row.AddChild(nameLbl);

        string sign = stat.Value > 0 ? "+" : "";
        string suffix = stat.IsPercent ? "%" : "";
        var valLbl = new Label
        {
            Text = $"{sign}{stat.Value}{suffix}",
            HorizontalAlignment = HorizontalAlignment.Right,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        valLbl.AddThemeFontSizeOverride("font_size", 11);
        valLbl.AddThemeColorOverride("font_color", stat.Value > 0 ? pal.AccentEmerald : pal.AccentRose);
        row.AddChild(valLbl);

        return row;
    }

    private static Label CreateDashRow(UiThemePalette pal)
    {
        var lbl = new Label
        {
            Text = "—",
            MouseFilter = MouseFilterEnum.Ignore,
        };
        lbl.AddThemeFontSizeOverride("font_size", 11);
        lbl.AddThemeColorOverride("font_color", pal.TextDim);
        return lbl;
    }

    private static void ClearChildren(Node parent)
    {
        foreach (Node child in parent.GetChildren())
        {
            child.QueueFree();
        }
    }

    private void OnThemeChanged(UiThemePreset _)
    {
        if (!IsInstanceValid(this)) return;
        var pal = _theme.ActivePalette;
        if (_combatHeader is not null && IsInstanceValid(_combatHeader))
            _combatHeader.AddThemeColorOverride("font_color", pal.AccentPrimary);
        if (_attributesHeader is not null && IsInstanceValid(_attributesHeader))
            _attributesHeader.AddThemeColorOverride("font_color", pal.AccentPrimary);
        if (_skillsHeader is not null && IsInstanceValid(_skillsHeader))
            _skillsHeader.AddThemeColorOverride("font_color", pal.AccentPrimary);
        if (_emptyNotice is not null && IsInstanceValid(_emptyNotice))
            _emptyNotice.AddThemeColorOverride("font_color", pal.TextDim);
        RenderBonuses();
    }

    private void AddCornerResizeGrip(ResizeCorner corner)
    {
        var grip = new CornerResizeGrip(corner, _theme)
        {
            MouseFilter = MouseFilterEnum.Stop,
            TooltipText = "Drag corner to resize",
            MouseDefaultCursorShape = corner is ResizeCorner.TopLeft or ResizeCorner.BottomRight
                ? CursorShape.Fdiagsize
                : CursorShape.Bdiagsize,
        };

        switch (corner)
        {
            case ResizeCorner.TopLeft:
                grip.SetAnchorsPreset(LayoutPreset.TopLeft);
                grip.OffsetLeft = 0;
                grip.OffsetTop = 0;
                grip.OffsetRight = CornerGripSizePx;
                grip.OffsetBottom = CornerGripSizePx;
                break;
            case ResizeCorner.TopRight:
                grip.SetAnchorsPreset(LayoutPreset.TopRight);
                grip.OffsetLeft = -CornerGripSizePx;
                grip.OffsetTop = 0;
                grip.OffsetRight = 0;
                grip.OffsetBottom = CornerGripSizePx;
                break;
            case ResizeCorner.BottomLeft:
                grip.SetAnchorsPreset(LayoutPreset.BottomLeft);
                grip.OffsetLeft = 0;
                grip.OffsetTop = -CornerGripSizePx;
                grip.OffsetRight = CornerGripSizePx;
                grip.OffsetBottom = 0;
                break;
            case ResizeCorner.BottomRight:
                grip.SetAnchorsPreset(LayoutPreset.BottomRight);
                grip.OffsetLeft = -CornerGripSizePx;
                grip.OffsetTop = -CornerGripSizePx;
                grip.OffsetRight = 0;
                grip.OffsetBottom = 0;
                break;
        }

        grip.GuiInput += ev => OnCornerResizeGuiInput(corner, ev);
        AddChild(grip);
    }

    private void OnHeaderGuiInput(InputEvent @event)
    {
        if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left)
        {
            if (mb.Pressed)
            {
                _draggingWindow = true;
                _dragOffset = GetGlobalMousePosition() - Position;
                MoveToFront();
            }
            else
            {
                _draggingWindow = false;
            }
            AcceptEvent();
        }
        else if (@event is InputEventMouseMotion && _draggingWindow)
        {
            Position = GetGlobalMousePosition() - _dragOffset;
            ClampToViewport();
            AcceptEvent();
        }
    }

    private void OnCornerResizeGuiInput(ResizeCorner corner, InputEvent @event)
    {
        if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left)
        {
            if (mb.Pressed)
            {
                _activeResizeCorner = corner;
                _resizeStartMouse = GetGlobalMousePosition();
                _resizeStartPos = Position;
                _resizeStartSize = Size;
                MoveToFront();
            }
            else if (_activeResizeCorner == corner)
            {
                _activeResizeCorner = ResizeCorner.None;
            }
            AcceptEvent();
        }
        else if (@event is InputEventMouseMotion && _activeResizeCorner == corner)
        {
            Vector2 delta = GetGlobalMousePosition() - _resizeStartMouse;
            Vector2 vp = GetViewportRect().Size;

            float newX = _resizeStartPos.X;
            float newY = _resizeStartPos.Y;
            float newW = _resizeStartSize.X;
            float newH = _resizeStartSize.Y;

            if (corner is ResizeCorner.TopLeft or ResizeCorner.BottomLeft)
            {
                float rightEdge = _resizeStartPos.X + _resizeStartSize.X;
                float clampedX = Mathf.Clamp(_resizeStartPos.X + delta.X, 4f, rightEdge - MinWidthPx);
                newX = clampedX;
                newW = rightEdge - clampedX;
            }
            else
            {
                float maxW = MathF.Max(MinWidthPx, vp.X - _resizeStartPos.X - 4f);
                newW = Mathf.Clamp(_resizeStartSize.X + delta.X, MinWidthPx, maxW);
            }

            if (corner is ResizeCorner.TopLeft or ResizeCorner.TopRight)
            {
                float bottomEdge = _resizeStartPos.Y + _resizeStartSize.Y;
                float clampedY = Mathf.Clamp(_resizeStartPos.Y + delta.Y, 4f, bottomEdge - MinHeightPx);
                newY = clampedY;
                newH = bottomEdge - clampedY;
            }
            else
            {
                float maxH = MathF.Max(MinHeightPx, vp.Y - _resizeStartPos.Y - 4f);
                newH = Mathf.Clamp(_resizeStartSize.Y + delta.Y, MinHeightPx, maxH);
            }

            Position = new Vector2(newX, newY);
            Size = new Vector2(newW, newH);
            AcceptEvent();
        }
    }

    private void ClampToViewport()
    {
        Vector2 vp = GetViewportRect().Size;
        if (vp.X <= 0 || vp.Y <= 0) return;
        float maxX = MathF.Max(0f, vp.X - MathF.Min(Size.X, vp.X));
        float maxY = MathF.Max(0f, vp.Y - MathF.Min(Size.Y, vp.Y));
        Position = new Vector2(
            Mathf.Clamp(Position.X, 0f, maxX),
            Mathf.Clamp(Position.Y, 0f, maxY));
    }

    private partial class CornerResizeGrip : Control
    {
        private readonly ResizeCorner _corner;
        private readonly IObsidianGlassTheme _theme;

        public CornerResizeGrip(ResizeCorner corner, IObsidianGlassTheme theme)
        {
            _corner = corner;
            _theme = theme;
        }

        public override void _Draw()
        {
            var c = _theme.ActivePalette.AccentPrimary;
            Color col = new(c.R, c.G, c.B, 0.55f);
            float w = Size.X;
            float h = Size.Y;

            switch (_corner)
            {
                case ResizeCorner.BottomRight:
                    DrawLine(new Vector2(w - 11, h - 2), new Vector2(w - 2, h - 11), col, 1.3f, antialiased: true);
                    DrawLine(new Vector2(w - 6, h - 2), new Vector2(w - 2, h - 6), col, 1.3f, antialiased: true);
                    break;
                case ResizeCorner.BottomLeft:
                    DrawLine(new Vector2(2, h - 11), new Vector2(11, h - 2), col, 1.3f, antialiased: true);
                    DrawLine(new Vector2(2, h - 6), new Vector2(6, h - 2), col, 1.3f, antialiased: true);
                    break;
                case ResizeCorner.TopRight:
                    DrawLine(new Vector2(w - 11, 2), new Vector2(w - 2, 11), col, 1.3f, antialiased: true);
                    DrawLine(new Vector2(w - 6, 2), new Vector2(w - 2, 6), col, 1.3f, antialiased: true);
                    break;
                case ResizeCorner.TopLeft:
                    DrawLine(new Vector2(2, 11), new Vector2(11, 2), col, 1.3f, antialiased: true);
                    DrawLine(new Vector2(2, 6), new Vector2(6, 2), col, 1.3f, antialiased: true);
                    break;
            }
        }
    }
}
