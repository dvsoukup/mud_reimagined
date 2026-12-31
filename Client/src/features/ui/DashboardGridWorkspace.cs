using Godot;

namespace MudReimagined.Features.UI;

/// <summary>
/// Implemented by dashboard card panels to expose their header drag handle after <c>_Ready()</c>.
/// </summary>
public interface IDashboardCardControl
{
    Control? DragHandleControl { get; }
}

/// <summary>
/// Interactive 10×10 snap-to-grid workspace hosting the 5 main MUD: Reimagined dashboard cards.
/// Supports dragging card headers to reposition (with live grid square overlay, snap preview,
/// and automatic neighbor shifting/swapping) as well as edge/corner resizing.
/// </summary>
public partial class DashboardGridWorkspace : Control
{
    private const int GutterPx = ObsidianGlassTokens.PaneGutterPx;
    private const int ResizeEdgePx = 7;
    private const int ResizeCornerPx = 16;
    private const float DragThresholdPx = 5f;

    private enum InteractionMode
    {
        None,
        PendingMove,
        Moving,
        Resizing,
    }

    [Flags]
    private enum ResizeEdges
    {
        None = 0,
        Left = 1,
        Right = 2,
        Top = 4,
        Bottom = 8,
    }

    private sealed class CardEntry
    {
        public required string CardId { get; init; }
        public required Control CardControl { get; init; }
        public Control? DragHandle { get; set; }
        public Control? ResizeGrip { get; set; }
    }

    private readonly IObsidianGlassTheme _theme;
    private readonly Dictionary<string, CardEntry> _cards = new(StringComparer.OrdinalIgnoreCase);
    private Dictionary<string, DashboardCardRect> _committedLayout = DashboardGridLayoutLogic.CreateDefaultLayout();
    private Dictionary<string, DashboardCardRect>? _previewLayout;

    private GridOverlayCanvas _overlay = null!;
    private bool _isLocked;
    private bool _worldCardHidden;

    // Active drag/resize state
    private InteractionMode _mode = InteractionMode.None;
    private string? _activeCardId;
    private ResizeEdges _activeResizeEdges = ResizeEdges.None;
    private Vector2 _dragStartMouseGlobal;
    private Vector2 _dragCardStartPos;
    private DashboardCardRect _dragStartRect;
    private DashboardCardRect _currentSnapRect;

    /// <summary>Raised whenever a user commits a card move, resize, or layout reset.</summary>
    public event Action<IReadOnlyDictionary<string, DashboardCardRect>>? LayoutChanged;

    /// <summary>Whether dragging and resizing cards is currently locked.</summary>
    public bool IsLocked
    {
        get => _isLocked;
        set
        {
            _isLocked = value;
            UpdateResizeGripVisibility();
            if (_isLocked && _mode != InteractionMode.None)
            {
                CancelActiveInteraction();
            }
        }
    }

    /// <summary>Current committed card layout on the 10×10 grid.</summary>
    public IReadOnlyDictionary<string, DashboardCardRect> CurrentLayout => _committedLayout;

    public DashboardGridWorkspace() : this(ObsidianGlassStyleFactory.Default) { }

    public DashboardGridWorkspace(IObsidianGlassTheme theme)
    {
        _theme = theme;
        Name = "DashboardGridWorkspace";
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        SizeFlagsVertical = SizeFlags.ExpandFill;
        ClipContents = false;
    }

    public override void _Ready()
    {
        _overlay = new GridOverlayCanvas(_theme)
        {
            Name = "DashboardGridOverlay",
            Visible = false,
            MouseFilter = MouseFilterEnum.Ignore,
            ZIndex = 50,
        };
        _overlay.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        AddChild(_overlay);

        Resized += ApplyVisualLayout;
        _theme.ThemeChanged += OnThemeChanged;
        CallDeferred(nameof(ApplyVisualLayout));
    }

    public override void _ExitTree()
    {
        _theme.ThemeChanged -= OnThemeChanged;
    }

    /// <summary>
    /// Registers a dashboard card control with the workspace and binds its header drag handle
    /// and bottom-right resize grip.
    /// </summary>
    public void RegisterCard(string cardId, Control cardControl, Control? dragHandleControl = null)
    {
        cardControl.SetAnchorsPreset(LayoutPreset.TopLeft);
        AddChild(cardControl);

        var resolvedHandle = dragHandleControl ?? (cardControl as IDashboardCardControl)?.DragHandleControl;
        var entry = new CardEntry
        {
            CardId = cardId,
            CardControl = cardControl,
            DragHandle = resolvedHandle,
        };

        // Add a subtle bottom-right resize corner grip directly on the card
        var grip = new Label
        {
            Name = $"ResizeGrip_{cardId}",
            Text = "◢",
            TooltipText = "Drag corner to resize card on grid",
            MouseFilter = MouseFilterEnum.Stop,
            MouseDefaultCursorShape = CursorShape.Fdiagsize,
            AnchorLeft = 1,
            AnchorTop = 1,
            AnchorRight = 1,
            AnchorBottom = 1,
            OffsetLeft = -ResizeCornerPx,
            OffsetTop = -ResizeCornerPx,
            OffsetRight = -2,
            OffsetBottom = -1,
            HorizontalAlignment = HorizontalAlignment.Right,
            VerticalAlignment = VerticalAlignment.Bottom,
            ZIndex = 5,
            Visible = !_isLocked,
        };
        grip.AddThemeFontSizeOverride("font_size", 10);
        grip.AddThemeColorOverride("font_color", _theme.ActivePalette.TextDim);
        grip.GuiInput += @event => OnCardGripGuiInput(cardId, @event);
        cardControl.AddChild(grip);
        entry.ResizeGrip = grip;

        // Wire drag-to-move on the header handle
        if (resolvedHandle is not null)
        {
            BindDragHandle(cardId, resolvedHandle);
        }
        else if (cardControl is IDashboardCardControl)
        {
            CallDeferred(nameof(BindDeferredDragHandle), cardId);
        }

        // Wire edge resize on the card perimeter
        cardControl.GuiInput += @event => OnCardBorderGuiInput(cardId, @event);

        _cards[cardId] = entry;

        if (_overlay is not null && IsInstanceValid(_overlay))
        {
            MoveChild(_overlay, GetChildCount() - 1);
        }

        CallDeferred(nameof(ApplyVisualLayout));
    }

    private void BindDeferredDragHandle(string cardId)
    {
        if (!_cards.TryGetValue(cardId, out var entry) || entry.DragHandle is not null) return;
        if (entry.CardControl is IDashboardCardControl card && card.DragHandleControl is not null)
        {
            entry.DragHandle = card.DragHandleControl;
            BindDragHandle(cardId, card.DragHandleControl);
        }
    }

    private void BindDragHandle(string cardId, Control handle)
    {
        handle.MouseFilter = MouseFilterEnum.Stop;
        handle.MouseDefaultCursorShape = _isLocked ? CursorShape.Arrow : CursorShape.Move;
        handle.TooltipText = "Drag header to move card on grid";
        handle.GuiInput += @event => OnHeaderHandleGuiInput(cardId, @event);
    }

    /// <summary>Applies a persisted or preset layout if valid, snapping all cards immediately.</summary>
    public void SetLayout(IReadOnlyDictionary<string, DashboardCardRect> layout, bool notify = false)
    {
        if (!DashboardGridLayoutLogic.IsValidLayout(layout)) return;
        if (!notify && _previewLayout is null && LayoutsEqual(_committedLayout, layout)) return;
        _committedLayout = new Dictionary<string, DashboardCardRect>(layout, StringComparer.OrdinalIgnoreCase);
        _previewLayout = null;
        ApplyVisualLayout();
        if (notify)
        {
            LayoutChanged?.Invoke(_committedLayout);
        }
    }

    /// <summary>Resets all cards back to the default 5-pane layout.</summary>
    public void ResetToDefaultLayout()
    {
        SetLayout(DashboardGridLayoutLogic.CreateDefaultLayout(), notify: true);
    }

    /// <summary>Hides or restores the World Scenery card, expanding Terminal to fill its space when hidden.</summary>
    public void SetWorldCardHidden(bool hidden)
    {
        _worldCardHidden = hidden;
        if (_cards.TryGetValue(DashboardGridLayoutLogic.WorldCardId, out var worldEntry))
        {
            worldEntry.CardControl.Visible = !hidden;
        }
        ApplyVisualLayout();
    }

    public override void _Input(InputEvent @event)
    {
        if (_mode == InteractionMode.None || _activeCardId is null) return;

        if (@event is InputEventMouseMotion)
        {
            Vector2 mouseGlobal = GetViewport().GetMousePosition();
            if (_mode == InteractionMode.PendingMove)
            {
                if (mouseGlobal.DistanceTo(_dragStartMouseGlobal) >= DragThresholdPx)
                {
                    BeginActiveMove();
                    UpdateActiveMove(mouseGlobal);
                    GetViewport().SetInputAsHandled();
                }
            }
            else if (_mode == InteractionMode.Moving)
            {
                UpdateActiveMove(mouseGlobal);
                GetViewport().SetInputAsHandled();
            }
            else if (_mode == InteractionMode.Resizing)
            {
                UpdateActiveResize(mouseGlobal);
                GetViewport().SetInputAsHandled();
            }
        }
        else if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left && !mb.Pressed)
        {
            CommitActiveInteraction();
            GetViewport().SetInputAsHandled();
        }
        else if (@event is InputEventKey key && key.Pressed && key.Keycode == Key.Escape)
        {
            CancelActiveInteraction();
            GetViewport().SetInputAsHandled();
        }
    }

    private void OnHeaderHandleGuiInput(string cardId, InputEvent @event)
    {
        if (_isLocked || _mode != InteractionMode.None) return;
        if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left && mb.Pressed)
        {
            if (!_committedLayout.TryGetValue(cardId, out var rect)) return;
            if (!_cards.TryGetValue(cardId, out var entry)) return;

            _mode = InteractionMode.PendingMove;
            _activeCardId = cardId;
            _dragStartMouseGlobal = GetViewport().GetMousePosition();
            _dragCardStartPos = entry.CardControl.Position;
            _dragStartRect = rect;
            _currentSnapRect = rect;
        }
    }

    private void OnCardGripGuiInput(string cardId, InputEvent @event)
    {
        if (_isLocked || _mode != InteractionMode.None) return;
        if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left && mb.Pressed)
        {
            StartResize(cardId, ResizeEdges.Right | ResizeEdges.Bottom);
            GetViewport().SetInputAsHandled();
        }
    }

    private void OnCardBorderGuiInput(string cardId, InputEvent @event)
    {
        if (_isLocked || _mode != InteractionMode.None) return;
        if (!_cards.TryGetValue(cardId, out var entry)) return;

        if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left && mb.Pressed)
        {
            var edges = DetectResizeEdges(mb.Position, entry.CardControl.Size);
            if (edges != ResizeEdges.None)
            {
                StartResize(cardId, edges);
                GetViewport().SetInputAsHandled();
            }
        }
        else if (@event is InputEventMouseMotion mm)
        {
            var edges = DetectResizeEdges(mm.Position, entry.CardControl.Size);
            entry.CardControl.MouseDefaultCursorShape = CursorForEdges(edges);
        }
    }

    private void StartResize(string cardId, ResizeEdges edges)
    {
        if (!_committedLayout.TryGetValue(cardId, out var rect)) return;
        if (!_cards.TryGetValue(cardId, out var entry)) return;

        _mode = InteractionMode.Resizing;
        _activeCardId = cardId;
        _activeResizeEdges = edges;
        _dragStartMouseGlobal = GetViewport().GetMousePosition();
        _dragCardStartPos = entry.CardControl.Position;
        _dragStartRect = rect;
        _currentSnapRect = rect;
        _previewLayout = new Dictionary<string, DashboardCardRect>(_committedLayout, StringComparer.OrdinalIgnoreCase);

        entry.CardControl.ZIndex = 25;
        ShowGridOverlay(rect);
    }

    private void BeginActiveMove()
    {
        _mode = InteractionMode.Moving;
        _previewLayout = new Dictionary<string, DashboardCardRect>(_committedLayout, StringComparer.OrdinalIgnoreCase);
        if (_activeCardId is not null && _cards.TryGetValue(_activeCardId, out var entry))
        {
            entry.CardControl.ZIndex = 30;
            entry.CardControl.Modulate = new Color(1f, 1f, 1f, 0.86f);
        }
        ShowGridOverlay(_dragStartRect);
    }

    private void UpdateActiveMove(Vector2 mouseGlobal)
    {
        if (_activeCardId is null || !_cards.TryGetValue(_activeCardId, out var entry)) return;

        Vector2 delta = mouseGlobal - _dragStartMouseGlobal;
        Vector2 floatingPos = _dragCardStartPos + delta;
        entry.CardControl.Position = floatingPos;

        // Determine target grid cell from the dragged card's top-left corner + half-cell rounding
        var (cellW, cellH) = GetCellStride();
        if (cellW <= 1f || cellH <= 1f) return;

        int targetCol = (int)MathF.Round(floatingPos.X / cellW);
        int targetRow = (int)MathF.Round(floatingPos.Y / cellH);

        _previewLayout = DashboardGridLayoutLogic.ComputeMoveLayout(
            _committedLayout,
            _activeCardId,
            targetCol,
            targetRow);

        if (_previewLayout.TryGetValue(_activeCardId, out var snapRect))
        {
            _currentSnapRect = snapRect;
        }

        // Shift all OTHER cards into their live preview slots so user sees neighbors rearrange!
        ApplyVisualLayout(excludeCardId: _activeCardId);
        UpdateOverlayPreview(_currentSnapRect);
    }

    private void UpdateActiveResize(Vector2 mouseGlobal)
    {
        if (_activeCardId is null) return;

        var (cellW, cellH) = GetCellStride();
        if (cellW <= 1f || cellH <= 1f) return;

        Vector2 delta = mouseGlobal - _dragStartMouseGlobal;
        int dCols = (int)MathF.Round(delta.X / cellW);
        int dRows = (int)MathF.Round(delta.Y / cellH);

        int newCol = _dragStartRect.Col;
        int newRow = _dragStartRect.Row;
        int newColSpan = _dragStartRect.ColSpan;
        int newRowSpan = _dragStartRect.RowSpan;

        if (_activeResizeEdges.HasFlag(ResizeEdges.Right))
        {
            newColSpan = _dragStartRect.ColSpan + dCols;
        }
        if (_activeResizeEdges.HasFlag(ResizeEdges.Bottom))
        {
            newRowSpan = _dragStartRect.RowSpan + dRows;
        }
        if (_activeResizeEdges.HasFlag(ResizeEdges.Left))
        {
            int maxShift = _dragStartRect.ColSpan - DashboardGridLayoutLogic.MinColSpan;
            int shift = Math.Clamp(dCols, -_dragStartRect.Col, maxShift);
            newCol = _dragStartRect.Col + shift;
            newColSpan = _dragStartRect.ColSpan - shift;
        }
        if (_activeResizeEdges.HasFlag(ResizeEdges.Top))
        {
            int maxShift = _dragStartRect.RowSpan - DashboardGridLayoutLogic.MinRowSpan;
            int shift = Math.Clamp(dRows, -_dragStartRect.Row, maxShift);
            newRow = _dragStartRect.Row + shift;
            newRowSpan = _dragStartRect.RowSpan - shift;
        }

        _previewLayout = DashboardGridLayoutLogic.ComputeResizeLayout(
            _committedLayout,
            _activeCardId,
            newCol,
            newRow,
            newColSpan,
            newRowSpan);

        if (_previewLayout.TryGetValue(_activeCardId, out var snapRect))
        {
            _currentSnapRect = snapRect;
        }

        ApplyVisualLayout();
        UpdateOverlayPreview(_currentSnapRect);
    }

    private void CommitActiveInteraction()
    {
        bool wasDraggingOrResizing = _mode is InteractionMode.Moving or InteractionMode.Resizing;

        if (_activeCardId is not null && _cards.TryGetValue(_activeCardId, out var entry))
        {
            entry.CardControl.ZIndex = 0;
            entry.CardControl.Modulate = Colors.White;
        }

        bool changed = false;
        if (wasDraggingOrResizing && _previewLayout is not null && DashboardGridLayoutLogic.IsValidLayout(_previewLayout))
        {
            changed = !LayoutsEqual(_committedLayout, _previewLayout);
            _committedLayout = _previewLayout;
        }

        _mode = InteractionMode.None;
        _activeCardId = null;
        _activeResizeEdges = ResizeEdges.None;
        _previewLayout = null;
        HideGridOverlay();
        ApplyVisualLayout();

        if (changed)
        {
            LayoutChanged?.Invoke(_committedLayout);
        }
    }

    private void CancelActiveInteraction()
    {
        if (_activeCardId is not null && _cards.TryGetValue(_activeCardId, out var entry))
        {
            entry.CardControl.ZIndex = 0;
            entry.CardControl.Modulate = Colors.White;
        }

        _mode = InteractionMode.None;
        _activeCardId = null;
        _activeResizeEdges = ResizeEdges.None;
        _previewLayout = null;
        HideGridOverlay();
        ApplyVisualLayout();
    }

    private void ShowGridOverlay(DashboardCardRect snapRect)
    {
        if (_overlay is null || !IsInstanceValid(_overlay)) return;
        _overlay.Visible = true;
        UpdateOverlayPreview(snapRect);
    }

    private void UpdateOverlayPreview(DashboardCardRect snapRect)
    {
        if (_overlay is null || !IsInstanceValid(_overlay)) return;
        _overlay.SetPreview(snapRect, RectToPixels(snapRect));
    }

    private void HideGridOverlay()
    {
        if (_overlay is null || !IsInstanceValid(_overlay)) return;
        _overlay.Visible = false;
    }

    private void ApplyVisualLayout() => ApplyVisualLayout(excludeCardId: null);

    private void ApplyVisualLayout(string? excludeCardId)
    {
        if (Size.X <= 10f || Size.Y <= 10f) return;
        var activeLayout = _previewLayout ?? _committedLayout;

        foreach (var (cardId, entry) in _cards)
        {
            if (excludeCardId is not null && string.Equals(cardId, excludeCardId, StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }
            if (!activeLayout.TryGetValue(cardId, out var gridRect)) continue;

            // If World card is collapsed, let Terminal expand across both World & Terminal cells
            if (_worldCardHidden &&
                string.Equals(cardId, DashboardGridLayoutLogic.TerminalCardId, StringComparison.OrdinalIgnoreCase) &&
                activeLayout.TryGetValue(DashboardGridLayoutLogic.WorldCardId, out var worldRect))
            {
                int minC = Math.Min(gridRect.Col, worldRect.Col);
                int minR = Math.Min(gridRect.Row, worldRect.Row);
                int maxC = Math.Max(gridRect.Right, worldRect.Right);
                int maxR = Math.Max(gridRect.Bottom, worldRect.Bottom);
                gridRect = new DashboardCardRect(cardId, minC, minR, maxC - minC, maxR - minR);
            }

            Rect2 px = RectToPixels(gridRect);
            entry.CardControl.Position = px.Position;
            entry.CardControl.Size = px.Size;
        }
    }

    private (float CellStrideX, float CellStrideY) GetCellStride()
    {
        float cols = DashboardGridLayoutLogic.GridColumns;
        float rows = DashboardGridLayoutLogic.GridRows;
        float cellW = (Size.X - GutterPx * (cols - 1f)) / cols;
        float cellH = (Size.Y - GutterPx * (rows - 1f)) / rows;
        return (cellW + GutterPx, cellH + GutterPx);
    }

    private Rect2 RectToPixels(DashboardCardRect r)
    {
        float cols = DashboardGridLayoutLogic.GridColumns;
        float rows = DashboardGridLayoutLogic.GridRows;
        float cellW = MathF.Max(8f, (Size.X - GutterPx * (cols - 1f)) / cols);
        float cellH = MathF.Max(8f, (Size.Y - GutterPx * (rows - 1f)) / rows);

        float x = r.Col * (cellW + GutterPx);
        float y = r.Row * (cellH + GutterPx);
        float w = r.ColSpan * cellW + (r.ColSpan - 1) * GutterPx;
        float h = r.RowSpan * cellH + (r.RowSpan - 1) * GutterPx;
        return new Rect2(x, y, w, h);
    }

    private static ResizeEdges DetectResizeEdges(Vector2 localPos, Vector2 size)
    {
        ResizeEdges edges = ResizeEdges.None;
        if (localPos.X <= ResizeEdgePx) edges |= ResizeEdges.Left;
        else if (localPos.X >= size.X - ResizeEdgePx) edges |= ResizeEdges.Right;

        if (localPos.Y <= ResizeEdgePx) edges |= ResizeEdges.Top;
        else if (localPos.Y >= size.Y - ResizeEdgePx) edges |= ResizeEdges.Bottom;

        return edges;
    }

    private static CursorShape CursorForEdges(ResizeEdges edges) => edges switch
    {
        ResizeEdges.Left | ResizeEdges.Top or ResizeEdges.Right | ResizeEdges.Bottom => CursorShape.Fdiagsize,
        ResizeEdges.Right | ResizeEdges.Top or ResizeEdges.Left | ResizeEdges.Bottom => CursorShape.Bdiagsize,
        ResizeEdges.Left or ResizeEdges.Right => CursorShape.Hsize,
        ResizeEdges.Top or ResizeEdges.Bottom => CursorShape.Vsize,
        _ => CursorShape.Arrow,
    };

    private static bool LayoutsEqual(
        IReadOnlyDictionary<string, DashboardCardRect> a,
        IReadOnlyDictionary<string, DashboardCardRect> b)
    {
        if (a.Count != b.Count) return false;
        foreach (var kv in a)
        {
            if (!b.TryGetValue(kv.Key, out var other) || other != kv.Value) return false;
        }
        return true;
    }

    private void UpdateResizeGripVisibility()
    {
        foreach (var entry in _cards.Values)
        {
            if (entry.ResizeGrip is not null && IsInstanceValid(entry.ResizeGrip))
            {
                entry.ResizeGrip.Visible = !_isLocked;
            }
            if (entry.DragHandle is not null && IsInstanceValid(entry.DragHandle))
            {
                entry.DragHandle.MouseDefaultCursorShape = _isLocked ? CursorShape.Arrow : CursorShape.Move;
            }
        }
    }

    private void OnThemeChanged(UiThemePreset _)
    {
        if (!IsInstanceValid(this)) return;
        var dim = _theme.ActivePalette.TextDim;
        foreach (var entry in _cards.Values)
        {
            if (entry.ResizeGrip is not null && IsInstanceValid(entry.ResizeGrip))
            {
                entry.ResizeGrip.AddThemeColorOverride("font_color", dim);
            }
        }
        if (_overlay is not null && IsInstanceValid(_overlay))
        {
            _overlay.QueueRedraw();
        }
    }

    /// <summary>
    /// Draws the translucent 10×10 grid squares and the glowing snap-target preview rectangle
    /// whenever the user is dragging or resizing a card.
    /// </summary>
    private partial class GridOverlayCanvas : Control
    {
        private readonly IObsidianGlassTheme _theme;
        private DashboardCardRect _snapRect;
        private Rect2 _snapPixels;

        public GridOverlayCanvas(IObsidianGlassTheme theme)
        {
            _theme = theme;
        }

        public void SetPreview(DashboardCardRect snapRect, Rect2 snapPixels)
        {
            _snapRect = snapRect;
            _snapPixels = snapPixels;
            QueueRedraw();
        }

        public override void _Draw()
        {
            if (Size.X <= 10f || Size.Y <= 10f) return;

            var accent = _theme.ActivePalette.AccentPrimary;
            Color cellFill = new(accent.R, accent.G, accent.B, 0.05f);
            Color cellBorder = new(accent.R, accent.G, accent.B, 0.24f);

            float cols = DashboardGridLayoutLogic.GridColumns;
            float rows = DashboardGridLayoutLogic.GridRows;
            float cellW = MathF.Max(8f, (Size.X - GutterPx * (cols - 1f)) / cols);
            float cellH = MathF.Max(8f, (Size.Y - GutterPx * (rows - 1f)) / rows);

            // Draw every grid square across the workspace
            for (int r = 0; r < DashboardGridLayoutLogic.GridRows; r++)
            {
                for (int c = 0; c < DashboardGridLayoutLogic.GridColumns; c++)
                {
                    var cellRect = new Rect2(c * (cellW + GutterPx), r * (cellH + GutterPx), cellW, cellH);
                    DrawRect(cellRect, cellFill, filled: true);
                    DrawRect(cellRect, cellBorder, filled: false, width: 1.0f);
                }
            }

            // Draw glowing snap-target preview box
            if (_snapPixels.Size.X > 1f && _snapPixels.Size.Y > 1f)
            {
                Color previewFill = new(accent.R, accent.G, accent.B, 0.22f);
                Color previewBorder = new(accent.R, accent.G, accent.B, 0.92f);
                DrawRect(_snapPixels, previewFill, filled: true);
                DrawRect(_snapPixels, previewBorder, filled: false, width: 2.5f);

                var font = ThemeDB.FallbackFont;
                if (font is not null)
                {
                    string label = $"Snap: ({_snapRect.Col}, {_snapRect.Row}) · {_snapRect.ColSpan}×{_snapRect.RowSpan}";
                    Vector2 textPos = _snapPixels.Position + new Vector2(12, 22);
                    DrawString(font, textPos + new Vector2(1, 1), label, HorizontalAlignment.Left, -1, 12, new Color(0, 0, 0, 0.8f));
                    DrawString(font, textPos, label, HorizontalAlignment.Left, -1, 12, Colors.White);
                }
            }
        }
    }
}
