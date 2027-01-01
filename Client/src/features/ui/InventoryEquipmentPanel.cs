using System.Text;
using Godot;
using MudReimagined.Features.World.Diorama;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Adjustable (draggable &amp; 4-corner resizable) Obsidian Glass floating window displaying:
/// 1. A central wireframe human figure with callout leader lines pointing to every equippable body part slot
///    (with L/R Wrists grouped, L/R Fingers grouped, and Main Hand / Off-Hand along the bottom).
/// 2. Always-visible Bag grid first, followed by Ground items directly underneath, with no wasted bottom space.
/// 3. Floating hover tooltips showing item name, stats, and description — plus a side-by-side
///    "Currently Equipped" comparison tooltip to the right when hovering a bag item with equipped gear in that slot.
/// Supports full drag-and-drop between Bag, Body Slots (including exact Left/Right wrist &amp; finger targeting),
/// and Ground (including dragging equipped gear directly to Ground).
/// </summary>
public partial class InventoryEquipmentPanel : Control
{
    /// <summary>Raised when the player drags, drops, or clicks an item to issue a server command.</summary>
    public event Action<string>? CommandRequested;

    /// <summary>Raised when the player closes the window via the close button.</summary>
    public event Action? Closed;

    private const float DefaultWidthPx = 530f;
    private const float MinWidthPx = 400f;
    private const float MinHeightPx = 300f;
    private const float PaperDollHeightPx = 286f;
    private const float TileWidthEstimatePx = 98f;
    private const float TileHeightPx = 86f;
    private const float GridRowGapPx = 6f;
    private const int MaxVisibleGridRows = 3;
    private const float CornerGripSizePx = 16f;
    private const int SectionSeparationPx = 6;
    private const int EncumbranceBarHeightPx = 14;
    private const float EncumbranceWarningRatio = 0.55f;
    private const float EncumbranceHeavyRatio = 0.80f;

    private const string DragSourceEquipped = "equipped";
    private const string DragSourceBag = "bag";
    private const string DragSourceGround = "ground";

    private enum ResizeCorner
    {
        None,
        TopLeft,
        TopRight,
        BottomLeft,
        BottomRight,
    }

    private readonly IObsidianGlassTheme _theme;
    private readonly IArtAssetRegistry? _art;
    private readonly List<InventoryItemProto> _inventory = new();
    private readonly List<GroundItemProto> _groundItems = new();
    private CharacterStateEvent? _lastCharacterState;
    private long _groundCopper;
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
    private VBoxContainer _bodyVBox = null!;
    private Label _wealthBadge = null!;
    private GlassyVitalBar _encumbranceBar = null!;
    private RichTextLabel _encumSummaryLabel = null!;
    private PaperDollEquipmentView _paperDoll = null!;
    private Label _bagHeaderLabel = null!;
    private Label _groundHeaderLabel = null!;
    private ScrollContainer _bagGridScroll = null!;
    private ScrollContainer _groundGridScroll = null!;
    private GridContainer _bagGrid = null!;
    private GridContainer _groundGrid = null!;
    private int _bagTileCount;
    private int _groundTileCount;
    private ItemHoverTooltipPopup _tooltipPopup = null!;

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public InventoryEquipmentPanel() : this(ObsidianGlassStyleFactory.Default, null) { }

    /// <summary>Creates the Inventory &amp; Equipment window with injected theme and optional art registry.</summary>
    public InventoryEquipmentPanel(IObsidianGlassTheme theme, IArtAssetRegistry? art = null)
    {
        _theme = theme;
        _art = art;
    }

    public override void _Ready()
    {
        Size = new Vector2(DefaultWidthPx, 510f);
        CustomMinimumSize = new Vector2(MinWidthPx, MinHeightPx);
        MouseFilter = MouseFilterEnum.Stop;

        // Inner Obsidian Glass PanelContainer fills this Control edge-to-edge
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
        rootVBox.AddThemeConstantOverride("separation", SectionSeparationPx);
        contentHost.AddChild(rootVBox);

        // Draggable window header bar with wealth badge and close button
        var headerRow = _theme.CreatePaneHeader("INVENTORY & EQUIPMENT", out var badge, "0c", ObsidianSpecularAccent.Cyan);
        headerRow.MouseFilter = MouseFilterEnum.Stop;
        headerRow.MouseDefaultCursorShape = CursorShape.Move;
        headerRow.GuiInput += OnHeaderGuiInput;
        _wealthBadge = badge!;
        _wealthBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);

        var closeBtn = new Button
        {
            Text = "×",
            CustomMinimumSize = new Vector2(24, 22),
            TooltipText = "Close Inventory",
            MouseDefaultCursorShape = CursorShape.PointingHand,
        };
        closeBtn.AddThemeFontSizeOverride("font_size", 14);
        _theme.StyleButton(closeBtn, primary: false);
        closeBtn.Pressed += CloseWindow;
        headerRow.AddChild(closeBtn);
        rootVBox.AddChild(headerRow);

        // Encumbrance row: liquid bar + dark-cyan % and tier-colored status label (None/Light/Medium/Heavy)
        var encumRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        encumRow.AddThemeConstantOverride("separation", 8);
        rootVBox.AddChild(encumRow);

        _encumbranceBar = new GlassyVitalBar
        {
            CustomMinimumSize = new Vector2(0, EncumbranceBarHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            EnableDamageTrail = false,
        };
        _encumbranceBar.SetGradient(ObsidianGlassTokens.HpHealPreviewGradient);
        _encumbranceBar.SetProgress(0f, "ENCUM  0 / 0", animateTrail: false);
        encumRow.AddChild(_encumbranceBar);

        _encumSummaryLabel = new RichTextLabel
        {
            BbcodeEnabled = true,
            FitContent = true,
            ScrollActive = false,
            CustomMinimumSize = new Vector2(96, 0),
            Text = "[right][color=#0891b2]0%[/color] [color=#e6edf7]None[/color][/right]",
        };
        _encumSummaryLabel.AddThemeFontSizeOverride("normal_font_size", 11);
        encumRow.AddChild(_encumSummaryLabel);

        // Main scrollable body (Wireframe Paper-Doll -> Your Bag -> On The Ground)
        // Window ends cleanly right at the bottom of Ground items; scrolls smoothly if shrunk smaller.
        var bodyScroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, 100),
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
            VerticalScrollMode = ScrollContainer.ScrollMode.Auto,
        };
        rootVBox.AddChild(bodyScroll);

        _bodyVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _bodyVBox.AddThemeConstantOverride("separation", 6);
        bodyScroll.AddChild(_bodyVBox);

        // TOP: Wireframe Person + Body Part Equipment Slots
        var paperDollCard = new PanelContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, PaperDollHeightPx),
        };
        paperDollCard.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, cornerRadius: 8, padH: 6, padV: 6));
        _bodyVBox.AddChild(paperDollCard);

        _paperDoll = new PaperDollEquipmentView(_theme, _art);
        _paperDoll.EquipRequested += OnPaperDollEquipRequested;
        _paperDoll.UnequipRequested += itemName => EmitCommand($"unequip {itemName}");
        _paperDoll.SlotHovered += ShowEquippedItemTooltip;
        _paperDoll.LockedOffHandHovered += ShowLockedOffHandTooltip;
        _paperDoll.SlotHoverExited += HideTooltip;
        paperDollCard.AddChild(_paperDoll);

        // --- SECTION 1: Inventory ---
        var bagDropPanel = new DropZonePanelContainer(_theme, acceptedSources: new[] { DragSourceEquipped, DragSourceGround })
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        bagDropPanel.ItemDropped += OnItemDroppedIntoBagArea;
        _bodyVBox.AddChild(bagDropPanel);

        var bagSectionVBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        bagSectionVBox.AddThemeConstantOverride("separation", 5);
        bagDropPanel.AddChild(bagSectionVBox);

        var bagHeaderRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        bagSectionVBox.AddChild(bagHeaderRow);

        _bagHeaderLabel = new Label
        {
            Text = "Inventory (0)",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _bagHeaderLabel.AddThemeFontSizeOverride("font_size", 10);
        _bagHeaderLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        bagHeaderRow.AddChild(_bagHeaderLabel);

        var bagHint = new Label
        {
            Text = "Drag to body to equip • Drag off body here to unequip",
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        bagHint.AddThemeFontSizeOverride("font_size", 9);
        bagHint.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        bagHeaderRow.AddChild(bagHint);

        _bagGridScroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, ComputeGridSectionHeight(1)),
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
            VerticalScrollMode = ScrollContainer.ScrollMode.Auto,
        };
        bagSectionVBox.AddChild(_bagGridScroll);

        _bagGrid = new GridContainer
        {
            Columns = 4,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _bagGrid.AddThemeConstantOverride("h_separation", 6);
        _bagGrid.AddThemeConstantOverride("v_separation", (int)GridRowGapPx);
        _bagGridScroll.AddChild(_bagGrid);

        // --- SECTION 2: Ground (accepts drops from BOTH Inventory and Equipped!) ---
        var groundDropPanel = new DropZonePanelContainer(_theme, acceptedSources: new[] { DragSourceBag, DragSourceEquipped })
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        groundDropPanel.ItemDropped += OnItemDroppedOntoGroundArea;
        _bodyVBox.AddChild(groundDropPanel);

        var groundSectionVBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        groundSectionVBox.AddThemeConstantOverride("separation", 5);
        groundDropPanel.AddChild(groundSectionVBox);

        var groundHeaderRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        groundSectionVBox.AddChild(groundHeaderRow);

        _groundHeaderLabel = new Label
        {
            Text = "Ground (0)",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _groundHeaderLabel.AddThemeFontSizeOverride("font_size", 10);
        _groundHeaderLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        groundHeaderRow.AddChild(_groundHeaderLabel);

        var groundHint = new Label
        {
            Text = "Right-click to pick up • Double-click to equip • Shift for stack",
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        groundHint.AddThemeFontSizeOverride("font_size", 9);
        groundHint.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        groundHeaderRow.AddChild(groundHint);

        _groundGridScroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, ComputeGridSectionHeight(1)),
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
            VerticalScrollMode = ScrollContainer.ScrollMode.Auto,
        };
        groundSectionVBox.AddChild(_groundGridScroll);

        _groundGrid = new GridContainer
        {
            Columns = 4,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _groundGrid.AddThemeConstantOverride("h_separation", 6);
        _groundGrid.AddThemeConstantOverride("v_separation", (int)GridRowGapPx);
        _groundGridScroll.AddChild(_groundGrid);

        // 4 Corner Resize Handles (siblings of _windowFrame, never stretched by PanelContainer!)
        AddCornerResizeGrip(ResizeCorner.TopLeft);
        AddCornerResizeGrip(ResizeCorner.TopRight);
        AddCornerResizeGrip(ResizeCorner.BottomLeft);
        AddCornerResizeGrip(ResizeCorner.BottomRight);

        // Floating dual-card hover tooltip overlay (TopLevel so it can extend freely outside window bounds)
        _tooltipPopup = new ItemHoverTooltipPopup(_theme)
        {
            Visible = false,
            TopLevel = true,
            ZIndex = 120,
        };
        AddChild(_tooltipPopup);

        Resized += UpdateGridColumnCount;
        RebuildBagGrid();
        RebuildGroundGrid();
    }

    public override void _Process(double delta)
    {
        if (_tooltipPopup is not null && _tooltipPopup.Visible)
        {
            _tooltipPopup.PositionNear(GetGlobalMousePosition(), GetViewportRect().Size);
        }
    }

    public override void _Notification(int what)
    {
        if (what == (int)NotificationDragEnd)
        {
            _paperDoll?.ClearDragHint();
        }
    }

    /// <summary>Opens or closes the inventory window, fitting tightly to its content height on first open.</summary>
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
            // Compute tight natural height ending right at the bottom of Ground items, capped at 74% viewport height
            float bodyHeight = _bodyVBox is not null ? _bodyVBox.GetCombinedMinimumSize().Y : 440f;
            float naturalH = bodyHeight + 76f;
            float maxInitialH = MathF.Max(MinHeightPx, vp.Y * 0.74f);
            float h = Mathf.Clamp(naturalH, MinHeightPx, maxInitialH);
            Size = new Vector2(w, h);
            Position = new Vector2(
                MathF.Max(24f, (vp.X - w) * 0.5f),
                MathF.Max(44f, (vp.Y - h) * 0.5f));
            _hasInitialPosition = true;
        }
        else
        {
            ClampToViewport();
        }

        Visible = true;
        MoveToFront();
        UpdateGridColumnCount();
    }

    private void CloseWindow()
    {
        Visible = false;
        _draggingWindow = false;
        _activeResizeCorner = ResizeCorner.None;
        _paperDoll?.ClearDragHint();
        HideTooltip();
        Closed?.Invoke();
    }

    /// <summary>Updates equipped items, carried bag items, encumbrance bar, and 6-tier wealth from server state.</summary>
    public void ApplyCharacterState(CharacterStateEvent state)
    {
        if (state is null) return;

        _lastCharacterState = state;
        _inventory.Clear();
        _inventory.AddRange(state.Inventory);

        if (_wealthBadge is not null)
        {
            _wealthBadge.Text = ItemComparisonFormatter.FormatCurrency(state.TotalCopper);
        }

        if (_encumbranceBar is not null)
        {
            float ratio = state.MaxEncumbrance > 0
                ? Mathf.Clamp((float)state.Encumbrance / state.MaxEncumbrance, 0f, 1f)
                : 0f;
            int pct = (int)MathF.Round(ratio * 100f);
            string tier = CharacterStatsPanel.ResolveEncumbranceTier(pct, state.EncumbranceTier);
            string tierHex = CharacterStatsPanel.EncumbranceTierColorHex(tier);
            var grad = pct >= 67
                ? ObsidianGlassTokens.HpCriticalGradient
                : pct >= 33
                    ? ObsidianGlassTokens.HpWarningGradient
                    : ObsidianGlassTokens.HpHealPreviewGradient;
            _encumbranceBar.SetGradient(grad);
            _encumbranceBar.SetProgress(ratio, $"ENCUM  {state.Encumbrance} / {state.MaxEncumbrance}", animateTrail: false);
            if (_encumSummaryLabel is not null)
            {
                _encumSummaryLabel.Text = $"[right][color=#0891b2]{pct}%[/color] [color={tierHex}]{tier}[/color][/right]";
            }
        }

        _paperDoll?.ApplyEquippedItems(_inventory.Where(i => i.Equipped));
        RebuildBagGrid();
    }

    /// <summary>Updates the current room's ground items and loose currency pile.</summary>
    public void ApplyGroundItems(IEnumerable<GroundItemProto> groundItems, long groundCopper = 0)
    {
        _groundItems.Clear();
        if (groundItems is not null)
        {
            _groundItems.AddRange(groundItems);
        }
        _groundCopper = Math.Max(0L, groundCopper);
        RebuildGroundGrid();
    }

    private void AddCornerResizeGrip(ResizeCorner corner)
    {
        var grip = new CornerResizeGrip(corner)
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

            // Horizontal resize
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

            // Vertical resize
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
            UpdateGridColumnCount();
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

    private void UpdateGridColumnCount()
    {
        float availW = MathF.Max(Size.X - 64f, MinWidthPx - 64f);
        int cols = Math.Clamp((int)MathF.Floor(availW / TileWidthEstimatePx), 3, 8);
        if (_bagGrid is not null && _bagGrid.Columns != cols)
            _bagGrid.Columns = cols;
        if (_groundGrid is not null && _groundGrid.Columns != cols)
            _groundGrid.Columns = cols;
        UpdateSectionScrollHeights(cols);
    }

    private void UpdateSectionScrollHeights(int cols)
    {
        int safeCols = Math.Max(1, cols);
        if (_bagGridScroll is not null)
        {
            int bagRows = Math.Clamp((int)MathF.Ceiling(Math.Max(1, _bagTileCount) / (float)safeCols), 1, MaxVisibleGridRows);
            _bagGridScroll.CustomMinimumSize = new Vector2(0, ComputeGridSectionHeight(bagRows));
        }
        if (_groundGridScroll is not null)
        {
            int groundRows = Math.Clamp((int)MathF.Ceiling(Math.Max(1, _groundTileCount) / (float)safeCols), 1, MaxVisibleGridRows);
            _groundGridScroll.CustomMinimumSize = new Vector2(0, ComputeGridSectionHeight(groundRows));
        }
    }

    private static float ComputeGridSectionHeight(int rows)
    {
        int clamped = Math.Clamp(rows, 1, MaxVisibleGridRows);
        return (clamped * TileHeightPx) + ((clamped - 1) * GridRowGapPx) + 4f;
    }

    private void RebuildBagGrid()
    {
        if (_bagGrid is null) return;
        foreach (Node child in _bagGrid.GetChildren()) child.QueueFree();

        var bagItems = _inventory.Where(i => !i.Equipped).ToList();
        if (_bagHeaderLabel is not null)
        {
            _bagHeaderLabel.Text = $"Inventory ({bagItems.Count})";
        }

        if (bagItems.Count == 0)
        {
            _bagTileCount = 0;
            AddGridNotice(_bagGrid, "Your inventory is empty.");
            UpdateSectionScrollHeights(_bagGrid.Columns);
            return;
        }

        var stacks = ItemStackingHelper.StackBagItems(bagItems);
        _bagTileCount = stacks.Count;
        foreach (var stack in stacks)
        {
            _bagGrid.AddChild(CreateBagItemTile(stack));
        }
        UpdateSectionScrollHeights(_bagGrid.Columns);
    }

    private void RebuildGroundGrid()
    {
        if (_groundGrid is null) return;
        foreach (Node child in _groundGrid.GetChildren()) child.QueueFree();

        int groundCount = _groundItems.Sum(g => Math.Max(1, g.Quantity)) + (_groundCopper > 0 ? 1 : 0);
        if (_groundHeaderLabel is not null)
        {
            _groundHeaderLabel.Text = $"Ground ({groundCount})";
        }

        int tileCount = 0;
        if (_groundCopper > 0)
        {
            _groundGrid.AddChild(CreateCoinGroundTile(_groundCopper));
            tileCount++;
        }

        if (_groundItems.Count == 0 && _groundCopper <= 0)
        {
            _groundTileCount = 0;
            AddGridNotice(_groundGrid, "Nothing lies on the ground here.");
            UpdateSectionScrollHeights(_groundGrid.Columns);
            return;
        }

        var stacks = ItemStackingHelper.StackGroundItems(_groundItems);
        foreach (var stack in stacks)
        {
            _groundGrid.AddChild(CreateGroundItemTile(stack));
            tileCount++;
        }
        _groundTileCount = tileCount;
        UpdateSectionScrollHeights(_groundGrid.Columns);
    }

    private Control CreateBagItemTile(StackedInventoryEntry stack)
    {
        var item = stack.Representative;
        string? assetKey = ItemArtResolver.ResolveAssetKey(item);
        Texture2D? iconTex = assetKey is not null ? _art?.TryGet(ArtCategory.Items, assetKey) : null;

        var tile = new DraggableItemTile(
            _theme,
            dragSource: DragSourceBag,
            itemName: item.Name,
            wornSlot: item.WornSlot,
            iconTexture: iconTex,
            stackCount: stack.Count,
            durationBadge: stack.DurationText);

        tile.MouseEntered += () => ShowBagItemTooltip(item);
        tile.MouseExited += HideTooltip;
        tile.DragHintStarted += wornSlot =>
        {
            HideTooltip();
            _paperDoll?.SetDragHintSlot(wornSlot);
        };
        tile.DragHintEnded += () => _paperDoll?.ClearDragHint();
        tile.DoubleClicked += () =>
        {
            HideTooltip();
            if (!string.IsNullOrWhiteSpace(item.WornSlot))
                EmitCommand($"equip {item.Name}");
            else
                EmitCommand($"use {item.Name}");
        };
        tile.RightClicked += shiftHeld =>
        {
            HideTooltip();
            if (shiftHeld && stack.Count > 1)
                EmitCommand($"drop {stack.Count} {item.Name}");
            else
                EmitCommand($"drop {item.Name}");
        };
        return tile;
    }

    private Control CreateCoinGroundTile(long copper)
    {
        string displayName = $"Coins ({ItemComparisonFormatter.FormatCurrency(copper)})";
        var tile = new DraggableItemTile(
            _theme,
            dragSource: DragSourceGround,
            itemName: "coins",
            wornSlot: "",
            iconTexture: null,
            displayLabelOverride: displayName);

        tile.DoubleClicked += () =>
        {
            HideTooltip();
            EmitCommand("get coins");
        };
        tile.RightClicked += _ =>
        {
            HideTooltip();
            EmitCommand("get coins");
        };
        tile.MouseEntered += () =>
        {
            string primary =
                $"[color={ObsidianGlassTokens.TextMainHex}][b]{MudColorPalette.EscapeBbcode(displayName)}[/b][/color]\n" +
                $"[color={ObsidianGlassTokens.TextDimHex}]Currency • On Ground[/color]\n" +
                $"[color={ObsidianGlassTokens.AccentEmeraldHex}]Right-click, double-click, or drag to Your Bag to pick up.[/color]";
            _tooltipPopup?.ShowSingle(primary, GetGlobalMousePosition(), GetViewportRect().Size);
        };
        tile.MouseExited += HideTooltip;
        return tile;
    }

    private Control CreateGroundItemTile(StackedGroundEntry stack)
    {
        var ground = stack.Representative;
        string? assetKey = ItemArtResolver.ResolveAssetKey(ground.ItemId, ground.Name);
        var tex = assetKey is not null ? _art?.TryGet(ArtCategory.Items, assetKey) : null;
        var itemProto = ItemStackingHelper.ToInventoryItemProto(ground);

        var tile = new DraggableItemTile(
            _theme,
            dragSource: DragSourceGround,
            itemName: ground.Name,
            wornSlot: ground.WornSlot,
            iconTexture: tex,
            stackCount: stack.Count,
            durationBadge: stack.DurationText,
            isHidden: stack.IsHidden);

        tile.DragHintStarted += wornSlot =>
        {
            HideTooltip();
            _paperDoll?.SetDragHintSlot(wornSlot);
        };
        tile.DragHintEnded += () => _paperDoll?.ClearDragHint();
        tile.DoubleClicked += () =>
        {
            HideTooltip();
            EmitCommand($"get {ground.Name}");
            if (!string.IsNullOrWhiteSpace(ground.WornSlot))
            {
                EmitCommand($"equip {ground.Name}");
            }
        };
        tile.RightClicked += shiftHeld =>
        {
            HideTooltip();
            if (shiftHeld && stack.Count > 1)
                EmitCommand($"get {stack.Count} {ground.Name}");
            else
                EmitCommand($"get {ground.Name}");
        };
        tile.MouseEntered += () => ShowBagItemTooltip(itemProto, isFromGround: true, isHidden: stack.IsHidden);
        tile.MouseExited += HideTooltip;
        return tile;
    }

    private static void AddGridNotice(GridContainer grid, string text)
    {
        var lbl = new Label
        {
            Text = text,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
        };
        lbl.AddThemeFontSizeOverride("font_size", 11);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        grid.AddChild(lbl);
    }

    private void OnPaperDollEquipRequested(string source, string itemName, string? targetSlotKey)
    {
        HideTooltip();
        if (source == DragSourceGround)
        {
            EmitCommand($"get {itemName}");
        }

        if (targetSlotKey is ItemComparisonFormatter.SlotWristLeft
            or ItemComparisonFormatter.SlotWristRight
            or ItemComparisonFormatter.SlotFingerLeft
            or ItemComparisonFormatter.SlotFingerRight)
        {
            EmitCommand($"equip {itemName} {targetSlotKey}");
        }
        else
        {
            EmitCommand($"equip {itemName}");
        }
    }

    private void OnItemDroppedIntoBagArea(string source, string itemName, int stackCount, bool moveWholeStack)
    {
        HideTooltip();
        if (string.IsNullOrWhiteSpace(itemName)) return;
        if (source == DragSourceEquipped)
        {
            EmitCommand($"unequip {itemName}");
        }
        else if (source == DragSourceGround)
        {
            if (moveWholeStack && stackCount > 1 && !itemName.Equals("coins", StringComparison.OrdinalIgnoreCase))
                EmitCommand($"get {stackCount} {itemName}");
            else
                EmitCommand($"get {itemName}");
        }
    }

    private void OnItemDroppedOntoGroundArea(string source, string itemName, int stackCount, bool moveWholeStack)
    {
        HideTooltip();
        if (string.IsNullOrWhiteSpace(itemName)) return;
        if (source == DragSourceBag)
        {
            if (moveWholeStack && stackCount > 1)
                EmitCommand($"drop {stackCount} {itemName}");
            else
                EmitCommand($"drop {itemName}");
        }
        else if (source == DragSourceEquipped)
        {
            // Directly drag from equipped slot to Ground: unequip then drop cleanly in order
            EmitCommand($"unequip {itemName}");
            EmitCommand($"drop {itemName}");
        }
    }

    private void ShowBagItemTooltip(InventoryItemProto item, bool isFromGround = false, bool isHidden = false)
    {
        if (_tooltipPopup is null) return;

        string primaryBbcode = BuildItemTooltipBbcode(item, isEquippedHeader: false, includeDeltasAgainstInventory: true, isFromGround: isFromGround, isHidden: isHidden);
        var matchingEquipped = !string.IsNullOrWhiteSpace(item.WornSlot)
            ? ItemComparisonFormatter.FindMatchingEquippedItems(item, _inventory)
            : Array.Empty<InventoryItemProto>();

        if (matchingEquipped.Count > 0)
        {
            var sb = new StringBuilder();
            sb.Append($"[color={ObsidianGlassTokens.AccentEmeraldHex}][b]CURRENTLY EQUIPPED[/b][/color]\n");
            for (int i = 0; i < matchingEquipped.Count; i++)
            {
                if (i > 0) sb.Append("\n");
                sb.Append(BuildItemTooltipBbcode(matchingEquipped[i], isEquippedHeader: true, includeDeltasAgainstInventory: false));
            }
            _tooltipPopup.ShowWithComparison(primaryBbcode, sb.ToString(), GetGlobalMousePosition(), GetViewportRect().Size);
        }
        else
        {
            _tooltipPopup.ShowSingle(primaryBbcode, GetGlobalMousePosition(), GetViewportRect().Size);
        }
    }

    private void ShowEquippedItemTooltip(InventoryItemProto item)
    {
        if (_tooltipPopup is null) return;
        string bbcode = BuildItemTooltipBbcode(item, isEquippedHeader: true, includeDeltasAgainstInventory: false);
        _tooltipPopup.ShowSingle(bbcode, GetGlobalMousePosition(), GetViewportRect().Size);
    }

    private void ShowLockedOffHandTooltip(string? twoHandedWeaponName)
    {
        if (_tooltipPopup is null) return;
        string weapon = string.IsNullOrWhiteSpace(twoHandedWeaponName) ? "a two-handed weapon" : twoHandedWeaponName;
        string bbcode =
            $"[color={ObsidianGlassTokens.TextDimHex}][b]Off-Hand (Locked)[/b][/color]\n" +
            $"[color={ObsidianGlassTokens.AccentAmberHex}]Unavailable while wielding {MudColorPalette.EscapeBbcode(weapon)}.\nUnequip it to use your off-hand.[/color]";
        _tooltipPopup.ShowSingle(bbcode, GetGlobalMousePosition(), GetViewportRect().Size);
    }

    private void HideTooltip()
    {
        if (_tooltipPopup is not null)
        {
            _tooltipPopup.Visible = false;
        }
    }

    private string BuildItemTooltipBbcode(InventoryItemProto item, bool isEquippedHeader, bool includeDeltasAgainstInventory, bool isFromGround = false, bool isHidden = false)
    {
        var sb = new StringBuilder();
        string slotLabel = ItemComparisonFormatter.FormatSlotDisplayName(item.WornSlot);
        string typeTag = string.IsNullOrWhiteSpace(item.ItemType) ? "Item" : item.ItemType;
        string twoHandTag = item.TwoHanded ? " • 2H" : "";
        string groundTag = isFromGround ? (isHidden ? " • Ground (Hidden)" : " • Ground") : "";
        string? duration = ItemStackingHelper.FormatDurationEstimate(item.RemainingUses, item.MaxUses, item.ItemType);
        string durationTag = duration is not null ? $" ({duration}{(item.IsLit ? ", lit" : "")})" : "";
        string badgeColor = isEquippedHeader ? ObsidianGlassTokens.AccentEmeraldHex : ObsidianGlassTokens.TextDimHex;
        string badgePrefix = isEquippedHeader ? "Equipped • " : $"{typeTag} • ";

        sb.Append($"[color={ObsidianGlassTokens.TextMainHex}][b]{MudColorPalette.EscapeBbcode(item.Name)}{MudColorPalette.EscapeBbcode(durationTag)}[/b][/color]\n");
        sb.Append($"[color={badgeColor}]{MudColorPalette.EscapeBbcode(badgePrefix + slotLabel + twoHandTag + groundTag)}[/color]\n");
        sb.Append(FormatItemStatsLine(item));

        var reqList = new List<string>(item.Requirements);
        if (reqList.Count == 0 && item.StrReq > 0)
        {
            reqList.Add($"Strength {item.StrReq}");
        }
        if (reqList.Count > 0)
        {
            sb.Append($"\n[color={ObsidianGlassTokens.TextMainHex}][b]Required:[/b][/color]");
            foreach (string req in reqList)
            {
                bool? met = ItemStackingHelper.IsRequirementMet(req, _lastCharacterState);
                string textColor = met == false ? "#fda4af" : ObsidianGlassTokens.TextDimHex;
                string mark = met switch
                {
                    true => " [color=#34d399][b]✓[/b][/color]",
                    false => " [color=#f43f5e][b]✗[/b][/color]",
                    _ => "",
                };
                sb.Append($"\n  [color={textColor}]• {MudColorPalette.EscapeBbcode(req)}[/color]{mark}");
            }
        }

        if (!string.IsNullOrWhiteSpace(item.Description))
        {
            sb.Append($"\n[color={ObsidianGlassTokens.TextDimHex}][i]{MudColorPalette.EscapeBbcode(item.Description)}[/i][/color]");
        }

        if (includeDeltasAgainstInventory && !string.IsNullOrWhiteSpace(item.WornSlot))
        {
            var results = ItemComparisonFormatter.CompareAgainstEquipped(item, _inventory);
            foreach (var r in results)
            {
                if (r.Deltas.Count == 0) continue;
                sb.Append('\n');
                string vsName = string.IsNullOrEmpty(r.ComparedToName) ? "Empty Slot" : r.ComparedToName;
                sb.Append($"[color={ObsidianGlassTokens.TextDimHex}]vs {MudColorPalette.EscapeBbcode(vsName)}: [/color]");
                for (int i = 0; i < r.Deltas.Count; i++)
                {
                    var d = r.Deltas[i];
                    string hex = d.Sentiment switch
                    {
                        DeltaSentiment.Better => "#34d399",
                        DeltaSentiment.Worse => "#f43f5e",
                        _ => "#8da2bf",
                    };
                    sb.Append($"[color={hex}]{MudColorPalette.EscapeBbcode(d.FormattedText)}[/color]");
                    if (i < r.Deltas.Count - 1) sb.Append("  •  ");
                }
            }
        }

        return sb.ToString();
    }

    private static string FormatItemStatsLine(InventoryItemProto item)
    {
        var parts = new List<string>(5);
        if (item.MaxDamage > 0) parts.Add($"DMG {item.MinDamage}-{item.MaxDamage}");
        if (item.Accuracy != 0) parts.Add($"ACC {(item.Accuracy > 0 ? "+" : "")}{item.Accuracy}");
        if (item.ArmorClass != 0) parts.Add($"AC {item.ArmorClass}");
        if (item.DamageResist != 0) parts.Add($"DR {item.DamageResist}");
        parts.Add($"Wt {item.Weight}");
        return $"[color={ObsidianGlassTokens.AccentCyanHex}]{string.Join("  •  ", parts)}[/color]";
    }

    private void EmitCommand(string command) => CommandRequested?.Invoke(command);

    // =========================================================================
    // Helper Control: Floating Dual-Card Item Hover Tooltip
    // =========================================================================
    private partial class ItemHoverTooltipPopup : HBoxContainer
    {
        private const float CardWidthPx = 250f;
        private readonly PanelContainer _primaryCard;
        private readonly RichTextLabel _primaryLabel;
        private readonly PanelContainer _compareCard;
        private readonly RichTextLabel _compareLabel;

        public ItemHoverTooltipPopup(IObsidianGlassTheme theme)
        {
            MouseFilter = MouseFilterEnum.Ignore;
            AddThemeConstantOverride("separation", 6);

            _primaryCard = CreateTooltipCard(theme, ObsidianGlassTokens.AccentCyan, out _primaryLabel);
            AddChild(_primaryCard);

            _compareCard = CreateTooltipCard(theme, ObsidianGlassTokens.AccentEmerald, out _compareLabel);
            _compareCard.Visible = false;
            AddChild(_compareCard);
        }

        public void ShowSingle(string primaryBbcode, Vector2 mousePos, Vector2 viewportSize)
        {
            _primaryLabel.Text = primaryBbcode;
            _compareCard.Visible = false;
            Visible = true;
            ResetSize();
            PositionNear(mousePos, viewportSize);
        }

        public void ShowWithComparison(string primaryBbcode, string compareBbcode, Vector2 mousePos, Vector2 viewportSize)
        {
            _primaryLabel.Text = primaryBbcode;
            _compareLabel.Text = compareBbcode;
            _compareCard.Visible = true;
            Visible = true;
            ResetSize();
            PositionNear(mousePos, viewportSize);
        }

        public void PositionNear(Vector2 mousePos, Vector2 viewportSize)
        {
            Vector2 tipSize = GetCombinedMinimumSize();
            float x = mousePos.X + 16f;
            float y = mousePos.Y + 14f;

            if (x + tipSize.X > viewportSize.X - 8f)
                x = MathF.Max(8f, mousePos.X - tipSize.X - 14f);
            if (y + tipSize.Y > viewportSize.Y - 8f)
                y = MathF.Max(8f, viewportSize.Y - tipSize.Y - 8f);

            Position = new Vector2(x, y);
        }

        private static PanelContainer CreateTooltipCard(IObsidianGlassTheme theme, Color borderAccent, out RichTextLabel label)
        {
            var card = new PanelContainer
            {
                CustomMinimumSize = new Vector2(CardWidthPx, 0),
                SizeFlagsVertical = SizeFlags.ShrinkBegin,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            var style = new StyleBoxFlat
            {
                BgColor = new Color(0.045f, 0.068f, 0.115f, 0.96f),
                BorderColor = new Color(borderAccent.R, borderAccent.G, borderAccent.B, 0.72f),
                BorderWidthTop = 1,
                BorderWidthBottom = 1,
                BorderWidthLeft = 1,
                BorderWidthRight = 1,
                CornerRadiusTopLeft = 8,
                CornerRadiusTopRight = 8,
                CornerRadiusBottomLeft = 8,
                CornerRadiusBottomRight = 8,
                ContentMarginLeft = 10,
                ContentMarginRight = 10,
                ContentMarginTop = 8,
                ContentMarginBottom = 8,
                ShadowSize = 10,
                ShadowColor = new Color(0f, 0f, 0f, 0.55f),
            };
            card.AddThemeStyleboxOverride("panel", style);

            label = new RichTextLabel
            {
                BbcodeEnabled = true,
                FitContent = true,
                ScrollActive = false,
                CustomMinimumSize = new Vector2(CardWidthPx - 20f, 0),
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            label.AddThemeFontSizeOverride("normal_font_size", 11);
            label.AddThemeFontSizeOverride("bold_font_size", 12);
            label.AddThemeFontSizeOverride("italics_font_size", 10);
            label.AddThemeColorOverride("default_color", ObsidianGlassTokens.TextDim);
            card.AddChild(label);
            return card;
        }
    }

    // =========================================================================
    // Helper Control: PanelContainer Drop Zone for Bag / Ground sections
    // =========================================================================
    private partial class DropZonePanelContainer : PanelContainer
    {
        public event Action<string, string, int, bool>? ItemDropped;
        private readonly HashSet<string> _acceptedSources;

        public DropZonePanelContainer(IObsidianGlassTheme theme, IEnumerable<string> acceptedSources)
        {
            _acceptedSources = new HashSet<string>(acceptedSources, StringComparer.OrdinalIgnoreCase);
            AddThemeStyleboxOverride("panel", theme.CreateInsetCardStyle(focused: false, cornerRadius: 8, padH: 8, padV: 6));
        }

        public override bool _CanDropData(Vector2 atPosition, Variant data)
        {
            if (data.VariantType != Variant.Type.Dictionary) return false;
            var dict = data.AsGodotDictionary();
            if (!dict.ContainsKey("source") || !dict.ContainsKey("name")) return false;
            return _acceptedSources.Contains(dict["source"].AsString());
        }

        public override void _DropData(Vector2 atPosition, Variant data)
        {
            if (data.VariantType != Variant.Type.Dictionary) return;
            var dict = data.AsGodotDictionary();
            int stackCount = dict.ContainsKey("stack_count") ? Math.Max(1, dict["stack_count"].AsInt32()) : 1;
            bool shiftAtStart = dict.ContainsKey("shift_held") && dict["shift_held"].AsBool();
            bool moveWholeStack = shiftAtStart || Input.IsKeyPressed(Key.Shift);
            ItemDropped?.Invoke(dict["source"].AsString(), dict["name"].AsString(), stackCount, moveWholeStack);
        }
    }

    // =========================================================================
    // Helper Control: Draggable Square Grid Tile for Bag / Ground items
    // =========================================================================
    private partial class DraggableItemTile : PanelContainer
    {
        public event Action? DoubleClicked;
        public event Action<bool>? RightClicked;
        public event Action<string>? DragHintStarted;
        public event Action? DragHintEnded;

        private readonly string _dragSource;
        private readonly string _itemName;
        private readonly string _wornSlot;
        private readonly Texture2D? _iconTexture;
        private readonly int _stackCount;
        private bool _isDragging;

        public DraggableItemTile(
            IObsidianGlassTheme theme,
            string dragSource,
            string itemName,
            string wornSlot,
            Texture2D? iconTexture,
            string? displayLabelOverride = null,
            int stackCount = 1,
            string? durationBadge = null,
            bool isHidden = false)
        {
            _dragSource = dragSource;
            _itemName = itemName;
            _wornSlot = wornSlot;
            _iconTexture = iconTexture;
            _stackCount = Math.Max(1, stackCount);

            CustomMinimumSize = new Vector2(88, 86);
            SizeFlagsHorizontal = SizeFlags.ExpandFill;
            MouseDefaultCursorShape = CursorShape.PointingHand;
            AddThemeStyleboxOverride("panel", theme.CreateInsetCardStyle(focused: false, cornerRadius: 8, padH: 4, padV: 4));

            var vbox = new VBoxContainer
            {
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                SizeFlagsVertical = SizeFlags.ExpandFill,
                Alignment = BoxContainer.AlignmentMode.Center,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            vbox.AddThemeConstantOverride("separation", 3);
            AddChild(vbox);

            // Portrait container with optional top-right duration badge and bottom-right stack count badge
            var portraitBox = new Control
            {
                CustomMinimumSize = new Vector2(54, 48),
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            vbox.AddChild(portraitBox);

            var iconHost = new CenterContainer
            {
                MouseFilter = MouseFilterEnum.Ignore,
            };
            iconHost.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
            portraitBox.AddChild(iconHost);

            if (iconTexture is not null)
            {
                var texRect = new TextureRect
                {
                    Texture = iconTexture,
                    CustomMinimumSize = new Vector2(44, 44),
                    ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                    StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                    MouseFilter = MouseFilterEnum.Ignore,
                };
                iconHost.AddChild(texRect);
            }
            else
            {
                var placeholder = new Label
                {
                    Text = "X",
                    HorizontalAlignment = HorizontalAlignment.Center,
                    VerticalAlignment = VerticalAlignment.Center,
                    CustomMinimumSize = new Vector2(42, 42),
                    MouseFilter = MouseFilterEnum.Ignore,
                };
                placeholder.AddThemeFontSizeOverride("font_size", 22);
                placeholder.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
                iconHost.AddChild(placeholder);
            }

            if (isHidden)
            {
                var hiddenLbl = new Label
                {
                    Text = "(Hidden)",
                    HorizontalAlignment = HorizontalAlignment.Left,
                    MouseFilter = MouseFilterEnum.Ignore,
                };
                hiddenLbl.SetAnchorsPreset(LayoutPreset.TopLeft);
                hiddenLbl.OffsetLeft = 1;
                hiddenLbl.OffsetRight = 56;
                hiddenLbl.OffsetTop = 0;
                hiddenLbl.OffsetBottom = 14;
                hiddenLbl.AddThemeFontSizeOverride("font_size", 8);
                hiddenLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentViolet);
                hiddenLbl.AddThemeColorOverride("font_outline_color", new Color(0f, 0f, 0f, 0.92f));
                hiddenLbl.AddThemeConstantOverride("outline_size", 3);
                portraitBox.AddChild(hiddenLbl);
            }

            if (!string.IsNullOrEmpty(durationBadge))
            {
                var durLbl = new Label
                {
                    Text = durationBadge,
                    HorizontalAlignment = HorizontalAlignment.Right,
                    MouseFilter = MouseFilterEnum.Ignore,
                };
                durLbl.SetAnchorsPreset(LayoutPreset.TopRight);
                durLbl.OffsetLeft = -52;
                durLbl.OffsetRight = -1;
                durLbl.OffsetTop = 0;
                durLbl.OffsetBottom = 14;
                durLbl.AddThemeFontSizeOverride("font_size", 9);
                durLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
                durLbl.AddThemeColorOverride("font_outline_color", new Color(0f, 0f, 0f, 0.9f));
                durLbl.AddThemeConstantOverride("outline_size", 3);
                portraitBox.AddChild(durLbl);
            }

            if (stackCount > 1)
            {
                var countLbl = new Label
                {
                    Text = $"x{stackCount}",
                    HorizontalAlignment = HorizontalAlignment.Right,
                    VerticalAlignment = VerticalAlignment.Bottom,
                    MouseFilter = MouseFilterEnum.Ignore,
                };
                countLbl.SetAnchorsPreset(LayoutPreset.BottomRight);
                countLbl.OffsetLeft = -36;
                countLbl.OffsetRight = -1;
                countLbl.OffsetTop = -14;
                countLbl.OffsetBottom = 0;
                countLbl.AddThemeFontSizeOverride("font_size", 10);
                countLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
                countLbl.AddThemeColorOverride("font_outline_color", new Color(0f, 0f, 0f, 0.9f));
                countLbl.AddThemeConstantOverride("outline_size", 3);
                portraitBox.AddChild(countLbl);
            }

            var nameLbl = new Label
            {
                Text = displayLabelOverride ?? itemName,
                HorizontalAlignment = HorizontalAlignment.Center,
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
                MaxLinesVisible = 2,
                ClipText = true,
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            nameLbl.AddThemeFontSizeOverride("font_size", 10);
            nameLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
            vbox.AddChild(nameLbl);
        }

        public override void _GuiInput(InputEvent @event)
        {
            if (@event is InputEventMouseButton mb)
            {
                if (mb.ButtonIndex == MouseButton.Left)
                {
                    if (mb.Pressed)
                    {
                        if (mb.DoubleClick)
                        {
                            DragHintEnded?.Invoke();
                            DoubleClicked?.Invoke();
                            AcceptEvent();
                        }
                        else if ((_dragSource is DragSourceBag or DragSourceGround) && !string.IsNullOrWhiteSpace(_wornSlot))
                        {
                            DragHintStarted?.Invoke(_wornSlot);
                        }
                    }
                    else if (!_isDragging)
                    {
                        DragHintEnded?.Invoke();
                    }
                }
                else if (mb.Pressed && mb.ButtonIndex == MouseButton.Right)
                {
                    RightClicked?.Invoke(mb.ShiftPressed || Input.IsKeyPressed(Key.Shift));
                    AcceptEvent();
                }
            }
        }

        public override void _Notification(int what)
        {
            if (what == (int)NotificationDragEnd && _isDragging)
            {
                _isDragging = false;
                DragHintEnded?.Invoke();
            }
        }

        public override Variant _GetDragData(Vector2 atPosition)
        {
            if (string.IsNullOrEmpty(_dragSource) || string.IsNullOrEmpty(_itemName))
            {
                return default;
            }

            _isDragging = true;
            if ((_dragSource is DragSourceBag or DragSourceGround) && !string.IsNullOrWhiteSpace(_wornSlot))
            {
                DragHintStarted?.Invoke(_wornSlot);
            }

            bool shiftHeld = Input.IsKeyPressed(Key.Shift);
            string previewText = (shiftHeld && _stackCount > 1) ? $"{_itemName} (x{_stackCount})" : _itemName;
            SetDragPreview(BuildDragPreview(previewText, _iconTexture));
            return new Godot.Collections.Dictionary
            {
                ["source"] = _dragSource,
                ["name"] = _itemName,
                ["worn_slot"] = _wornSlot,
                ["stack_count"] = _stackCount,
                ["shift_held"] = shiftHeld,
            };
        }
    }

    // =========================================================================
    // Helper Control: Wireframe Person Paper-Doll with Callout Lines & Slots
    // =========================================================================
    private partial class PaperDollEquipmentView : Control
    {
        public event Action<string, string, string?>? EquipRequested;
        public event Action<string>? UnequipRequested;
        public event Action<InventoryItemProto>? SlotHovered;
        public event Action<string?>? LockedOffHandHovered;
        public event Action? SlotHoverExited;

        private enum SlotRegion
        {
            LeftColumn,
            RightColumn,
            BottomLeft,
            BottomRight,
        }

        private readonly record struct SlotLayoutDef(
            string SlotKey,
            string ShortLabel,
            SlotRegion Region,
            int RowIndex,
            Vector2 BodyAnchorNorm,
            string? PairGroup = null);

        private static readonly SlotLayoutDef[] SlotDefs =
        {
            // Left column (8 rows: head-to-wrist, with L/R Wrist grouped at rows 6-7)
            new("head", "Head", SlotRegion.LeftColumn, 0, new Vector2(0.475f, 0.085f)),
            new("ears", "Ears", SlotRegion.LeftColumn, 1, new Vector2(0.448f, 0.135f)),
            new("neck", "Neck", SlotRegion.LeftColumn, 2, new Vector2(0.482f, 0.205f)),
            new("back", "Back", SlotRegion.LeftColumn, 3, new Vector2(0.422f, 0.258f)),
            new("arms", "Arms", SlotRegion.LeftColumn, 4, new Vector2(0.382f, 0.365f)),
            new("hands", "Hands", SlotRegion.LeftColumn, 5, new Vector2(0.348f, 0.515f)),
            new(ItemComparisonFormatter.SlotWristLeft, "L. Wrist", SlotRegion.LeftColumn, 6, new Vector2(0.362f, 0.455f), PairGroup: "wrists"),
            new(ItemComparisonFormatter.SlotWristRight, "R. Wrist", SlotRegion.LeftColumn, 7, new Vector2(0.638f, 0.455f), PairGroup: "wrists"),

            // Right column (8 rows: eyes-to-feet, with L/R Finger grouped at rows 4-5)
            new("eyes", "Eyes", SlotRegion.RightColumn, 0, new Vector2(0.525f, 0.118f)),
            new("face", "Face", SlotRegion.RightColumn, 1, new Vector2(0.530f, 0.160f)),
            new("chest", "Chest", SlotRegion.RightColumn, 2, new Vector2(0.535f, 0.305f)),
            new("waist", "Waist", SlotRegion.RightColumn, 3, new Vector2(0.530f, 0.460f)),
            new(ItemComparisonFormatter.SlotFingerLeft, "L. Finger", SlotRegion.RightColumn, 4, new Vector2(0.342f, 0.555f), PairGroup: "fingers"),
            new(ItemComparisonFormatter.SlotFingerRight, "R. Finger", SlotRegion.RightColumn, 5, new Vector2(0.658f, 0.555f), PairGroup: "fingers"),
            new("legs", "Legs", SlotRegion.RightColumn, 6, new Vector2(0.552f, 0.705f)),
            new("feet", "Feet", SlotRegion.RightColumn, 7, new Vector2(0.562f, 0.915f)),

            // Bottom weapon row
            new("main_hand", "Main Hand", SlotRegion.BottomLeft, 0, new Vector2(0.340f, 0.575f)),
            new("off_hand", "Off-Hand", SlotRegion.BottomRight, 0, new Vector2(0.660f, 0.575f)),
        };

        private const int SideRowsPerColumn = 8;
        private const float BottomWeaponsRowHeightPx = 34f;

        private readonly IObsidianGlassTheme _theme;
        private readonly IArtAssetRegistry? _art;
        private readonly Dictionary<string, EquipmentSlotBox> _slotBoxes = new(StringComparer.OrdinalIgnoreCase);
        private string? _hoveredSlotKey;
        private bool _twoHandedEquipped;
        private string? _twoHandedWeaponName;
        private string? _dragHintWornSlot;
        private float _dragHintTime;
        private float _dragHintPulse;

        private Rect2 _wristsGroupRect;
        private Rect2 _fingersGroupRect;

        public PaperDollEquipmentView(IObsidianGlassTheme theme, IArtAssetRegistry? art)
        {
            _theme = theme;
            _art = art;
            SizeFlagsHorizontal = SizeFlags.ExpandFill;
            SizeFlagsVertical = SizeFlags.ExpandFill;
            MouseFilter = MouseFilterEnum.Pass;
        }

        public override void _Ready()
        {
            foreach (var def in SlotDefs)
            {
                var box = new EquipmentSlotBox(_theme, _art, def.SlotKey, def.ShortLabel);
                box.EquipDropped += (source, itemName, slotKey) => EquipRequested?.Invoke(source, itemName, slotKey);
                box.UnequipRequested += itemName => UnequipRequested?.Invoke(itemName);
                box.Hovered += item =>
                {
                    _hoveredSlotKey = def.SlotKey;
                    QueueRedraw();
                    if (def.SlotKey == "off_hand" && _twoHandedEquipped)
                    {
                        LockedOffHandHovered?.Invoke(_twoHandedWeaponName);
                    }
                    else if (item is not null)
                    {
                        SlotHovered?.Invoke(item);
                    }
                };
                box.HoverExited += () =>
                {
                    if (_hoveredSlotKey == def.SlotKey) _hoveredSlotKey = null;
                    QueueRedraw();
                    SlotHoverExited?.Invoke();
                };
                AddChild(box);
                _slotBoxes[def.SlotKey] = box;
            }

            Resized += LayoutSlots;
            LayoutSlots();
        }

        public void ApplyEquippedItems(IEnumerable<InventoryItemProto> equippedItems)
        {
            var bySlot = new Dictionary<string, InventoryItemProto>(StringComparer.OrdinalIgnoreCase);
            foreach (var item in equippedItems)
            {
                string key = ItemComparisonFormatter.NormalizeSlotKey(item.WornSlot);
                if (!string.IsNullOrEmpty(key) && !bySlot.ContainsKey(key))
                {
                    bySlot[key] = item;
                }
            }

            bySlot.TryGetValue("main_hand", out var mainHandItem);
            _twoHandedEquipped = mainHandItem is not null && mainHandItem.TwoHanded;
            _twoHandedWeaponName = _twoHandedEquipped ? mainHandItem!.Name : null;

            foreach (var (slotKey, box) in _slotBoxes)
            {
                if (slotKey == "off_hand")
                {
                    if (_twoHandedEquipped)
                    {
                        box.SetLockedByTwoHanded(true, _twoHandedWeaponName);
                    }
                    else
                    {
                        box.SetLockedByTwoHanded(false, null);
                        bySlot.TryGetValue(slotKey, out var offItem);
                        box.SetEquippedItem(offItem);
                    }
                    continue;
                }

                bySlot.TryGetValue(slotKey, out var item);
                box.SetEquippedItem(item);
            }
            QueueRedraw();
        }

        public void SetDragHintSlot(string? wornSlot)
        {
            string normalized = ItemComparisonFormatter.NormalizeSlotKey(wornSlot);
            if (string.IsNullOrEmpty(normalized))
            {
                ClearDragHint();
                return;
            }

            if (string.Equals(_dragHintWornSlot, normalized, StringComparison.OrdinalIgnoreCase))
                return;

            _dragHintWornSlot = normalized;
            _dragHintTime = 0f;
            _dragHintPulse = 0f;
            UpdateDragHintVisuals();
        }

        public void ClearDragHint()
        {
            if (_dragHintWornSlot is null) return;
            _dragHintWornSlot = null;
            _dragHintTime = 0f;
            _dragHintPulse = 0f;
            foreach (var box in _slotBoxes.Values)
            {
                box.ClearDragHint();
            }
            QueueRedraw();
        }

        public override void _Process(double delta)
        {
            if (_dragHintWornSlot is null) return;
            _dragHintTime += (float)delta;
            _dragHintPulse = 0.5f + 0.5f * MathF.Sin(_dragHintTime * 2.6f - MathF.PI * 0.5f);
            UpdateDragHintVisuals();
        }

        private void UpdateDragHintVisuals()
        {
            if (_dragHintWornSlot is null) return;
            foreach (var (slotKey, box) in _slotBoxes)
            {
                bool compatible = !box.IsLocked && ItemComparisonFormatter.AreSlotsCompatible(slotKey, _dragHintWornSlot);
                if (compatible)
                {
                    box.SetDragHintPulse(_dragHintPulse);
                }
                else
                {
                    box.ClearDragHint();
                }
            }
            QueueRedraw();
        }

        public override bool _CanDropData(Vector2 atPosition, Variant data)
        {
            if (data.VariantType != Variant.Type.Dictionary) return false;
            var dict = data.AsGodotDictionary();
            if (!dict.ContainsKey("source")) return false;
            string source = dict["source"].AsString();
            if (source is not (DragSourceBag or DragSourceGround)) return false;
            if (!dict.ContainsKey("name") || !dict.ContainsKey("worn_slot")) return false;
            string wornSlot = dict["worn_slot"].AsString();
            if (string.IsNullOrWhiteSpace(wornSlot)) return false;

            if (_twoHandedEquipped && ItemComparisonFormatter.NormalizeSlotKey(wornSlot) == "off_hand")
            {
                return false;
            }
            return true;
        }

        public override void _DropData(Vector2 atPosition, Variant data)
        {
            if (data.VariantType != Variant.Type.Dictionary) return;
            var dict = data.AsGodotDictionary();
            string source = dict["source"].AsString();
            string itemName = dict["name"].AsString();
            if (!string.IsNullOrWhiteSpace(itemName))
            {
                EquipRequested?.Invoke(source, itemName, null);
            }
        }

        private void LayoutSlots()
        {
            if (_slotBoxes.Count == 0) return;

            float w = Size.X;
            float h = Size.Y;
            if (w <= 10f || h <= 10f) return;

            float slotW = Mathf.Clamp(w * 0.28f, 118f, 174f);
            float padTop = 3f;
            float padBottom = 3f;
            float bottomBandH = BottomWeaponsRowHeightPx + 7f;
            float sideAreaH = MathF.Max(150f, h - padTop - padBottom - bottomBandH);
            float gapY = 3f;
            float slotH = MathF.Max(22f, (sideAreaH - gapY * (SideRowsPerColumn - 1)) / SideRowsPerColumn);

            float weaponW = Mathf.Clamp(w * 0.36f, 140f, 205f);
            float weaponY = h - BottomWeaponsRowHeightPx - padBottom;
            float weaponGap = 14f;
            float mainX = (w * 0.5f) - weaponW - (weaponGap * 0.5f);
            float offX = (w * 0.5f) + (weaponGap * 0.5f);

            foreach (var def in SlotDefs)
            {
                if (!_slotBoxes.TryGetValue(def.SlotKey, out var box)) continue;
                switch (def.Region)
                {
                    case SlotRegion.LeftColumn:
                        box.Position = new Vector2(4f, padTop + def.RowIndex * (slotH + gapY));
                        box.Size = new Vector2(slotW, slotH);
                        break;
                    case SlotRegion.RightColumn:
                        box.Position = new Vector2(w - slotW - 4f, padTop + def.RowIndex * (slotH + gapY));
                        box.Size = new Vector2(slotW, slotH);
                        break;
                    case SlotRegion.BottomLeft:
                        box.Position = new Vector2(mainX, weaponY);
                        box.Size = new Vector2(weaponW, BottomWeaponsRowHeightPx);
                        break;
                    case SlotRegion.BottomRight:
                        box.Position = new Vector2(offX, weaponY);
                        box.Size = new Vector2(weaponW, BottomWeaponsRowHeightPx);
                        break;
                }
            }

            if (_slotBoxes.TryGetValue(ItemComparisonFormatter.SlotWristLeft, out var wl) &&
                _slotBoxes.TryGetValue(ItemComparisonFormatter.SlotWristRight, out var wr))
            {
                _wristsGroupRect = new Rect2(
                    wl.Position.X - 3f,
                    wl.Position.Y - 3f,
                    wl.Size.X + 6f,
                    (wr.Position.Y + wr.Size.Y) - wl.Position.Y + 6f);
            }
            if (_slotBoxes.TryGetValue(ItemComparisonFormatter.SlotFingerLeft, out var fl) &&
                _slotBoxes.TryGetValue(ItemComparisonFormatter.SlotFingerRight, out var fr))
            {
                _fingersGroupRect = new Rect2(
                    fl.Position.X - 3f,
                    fl.Position.Y - 3f,
                    fl.Size.X + 6f,
                    (fr.Position.Y + fr.Size.Y) - fl.Position.Y + 6f);
            }

            QueueRedraw();
        }

        public override void _Draw()
        {
            float w = Size.X;
            float h = Size.Y;
            if (w <= 20f || h <= 20f) return;

            Color groupBg = new(ObsidianGlassTokens.AccentCyan.R, ObsidianGlassTokens.AccentCyan.G, ObsidianGlassTokens.AccentCyan.B, 0.05f);
            Color groupBorder = new(ObsidianGlassTokens.AccentCyan.R, ObsidianGlassTokens.AccentCyan.G, ObsidianGlassTokens.AccentCyan.B, 0.30f);
            if (_wristsGroupRect.Size.X > 0)
            {
                DrawRect(_wristsGroupRect, groupBg, filled: true);
                DrawRect(_wristsGroupRect, groupBorder, filled: false, width: 1.0f);
            }
            if (_fingersGroupRect.Size.X > 0)
            {
                DrawRect(_fingersGroupRect, groupBg, filled: true);
                DrawRect(_fingersGroupRect, groupBorder, filled: false, width: 1.0f);
            }

            float bodyAreaH = MathF.Max(140f, h - BottomWeaponsRowHeightPx - 12f);
            float cx = w * 0.5f;
            float bodyH = bodyAreaH * 0.92f;
            float bodyTop = bodyAreaH * 0.04f;
            float bodyW = MathF.Min(w * 0.34f, bodyH * 0.52f);

            Vector2 P(float nx, float ny) => new(cx + (nx - 0.5f) * (bodyW / 0.34f), bodyTop + ny * bodyH);

            Color wireDim = new(ObsidianGlassTokens.AccentCyan.R, ObsidianGlassTokens.AccentCyan.G, ObsidianGlassTokens.AccentCyan.B, 0.28f);
            Color wireMain = new(ObsidianGlassTokens.AccentCyan.R, ObsidianGlassTokens.AccentCyan.G, ObsidianGlassTokens.AccentCyan.B, 0.62f);
            Color wireFill = new(ObsidianGlassTokens.AccentCyan.R, ObsidianGlassTokens.AccentCyan.G, ObsidianGlassTokens.AccentCyan.B, 0.07f);

            // Head oval
            Vector2 headCenter = P(0.50f, 0.125f);
            float headRx = bodyW * 0.165f;
            float headRy = bodyH * 0.068f;
            var headPts = new Vector2[25];
            for (int i = 0; i <= 24; i++)
            {
                float a = i / 24f * Mathf.Tau;
                headPts[i] = new Vector2(headCenter.X + Mathf.Cos(a) * headRx, headCenter.Y + Mathf.Sin(a) * headRy);
            }
            DrawColoredPolygon(headPts[..24], wireFill);
            DrawPolyline(headPts, wireMain, 1.5f, antialiased: true);

            // Neck
            DrawLine(P(0.478f, 0.193f), P(0.475f, 0.235f), wireMain, 1.4f, antialiased: true);
            DrawLine(P(0.522f, 0.193f), P(0.525f, 0.235f), wireMain, 1.4f, antialiased: true);

            // Torso & Pelvis wireframe
            Vector2[] torsoOutline =
            {
                P(0.475f, 0.235f),
                P(0.405f, 0.258f),
                P(0.432f, 0.455f),
                P(0.418f, 0.545f),
                P(0.500f, 0.570f),
                P(0.582f, 0.545f),
                P(0.568f, 0.455f),
                P(0.595f, 0.258f),
                P(0.525f, 0.235f),
            };
            DrawColoredPolygon(torsoOutline, wireFill);
            DrawPolyline(torsoOutline, wireMain, 1.5f, antialiased: true);

            DrawLine(P(0.50f, 0.235f), P(0.50f, 0.565f), wireDim, 1.0f, antialiased: true);
            DrawLine(P(0.422f, 0.315f), P(0.578f, 0.315f), wireDim, 1.0f, antialiased: true);
            DrawLine(P(0.432f, 0.455f), P(0.568f, 0.455f), wireDim, 1.0f, antialiased: true);

            // Arms
            DrawPolyline(new[] { P(0.405f, 0.258f), P(0.378f, 0.385f), P(0.358f, 0.495f), P(0.342f, 0.565f) }, wireMain, 1.6f, antialiased: true);
            DrawPolyline(new[] { P(0.422f, 0.300f), P(0.398f, 0.390f), P(0.378f, 0.495f) }, wireDim, 1.1f, antialiased: true);

            DrawPolyline(new[] { P(0.595f, 0.258f), P(0.622f, 0.385f), P(0.642f, 0.495f), P(0.658f, 0.565f) }, wireMain, 1.6f, antialiased: true);
            DrawPolyline(new[] { P(0.578f, 0.300f), P(0.602f, 0.390f), P(0.622f, 0.495f) }, wireDim, 1.1f, antialiased: true);

            // Legs
            DrawPolyline(new[] { P(0.418f, 0.545f), P(0.435f, 0.725f), P(0.432f, 0.895f), P(0.405f, 0.945f) }, wireMain, 1.6f, antialiased: true);
            DrawPolyline(new[] { P(0.492f, 0.568f), P(0.478f, 0.725f), P(0.468f, 0.895f) }, wireDim, 1.1f, antialiased: true);

            DrawPolyline(new[] { P(0.582f, 0.545f), P(0.565f, 0.725f), P(0.568f, 0.895f), P(0.595f, 0.945f) }, wireMain, 1.6f, antialiased: true);
            DrawPolyline(new[] { P(0.508f, 0.568f), P(0.522f, 0.725f), P(0.532f, 0.895f) }, wireDim, 1.1f, antialiased: true);

            Vector2[] joints =
            {
                P(0.405f, 0.258f), P(0.595f, 0.258f),
                P(0.378f, 0.385f), P(0.622f, 0.385f),
                P(0.435f, 0.725f), P(0.565f, 0.725f),
            };
            foreach (var j in joints)
            {
                DrawCircle(j, 2.5f, wireMain);
            }

            foreach (var def in SlotDefs)
            {
                if (!_slotBoxes.TryGetValue(def.SlotKey, out var box)) continue;
                Vector2 anchor = P(def.BodyAnchorNorm.X, def.BodyAnchorNorm.Y);

                bool isHovered = string.Equals(_hoveredSlotKey, def.SlotKey, StringComparison.OrdinalIgnoreCase);
                bool hasItem = box.HasEquippedItem;
                bool isLocked = box.IsLocked;
                bool isDragHinted = !isLocked && _dragHintWornSlot is not null &&
                                    ItemComparisonFormatter.AreSlotsCompatible(def.SlotKey, _dragHintWornSlot);

                Color lineCol = isLocked
                    ? new Color(0.42f, 0.46f, 0.54f, 0.28f)
                    : isDragHinted
                        ? new Color(
                            ObsidianGlassTokens.AccentAmber.R,
                            ObsidianGlassTokens.AccentAmber.G,
                            ObsidianGlassTokens.AccentAmber.B,
                            0.30f + 0.68f * _dragHintPulse)
                        : isHovered
                            ? ObsidianGlassTokens.AccentAmber
                            : hasItem
                                ? new Color(ObsidianGlassTokens.AccentEmerald.R, ObsidianGlassTokens.AccentEmerald.G, ObsidianGlassTokens.AccentEmerald.B, 0.78f)
                                : new Color(ObsidianGlassTokens.AccentCyan.R, ObsidianGlassTokens.AccentCyan.G, ObsidianGlassTokens.AccentCyan.B, 0.34f);

                float lineW = isDragHinted ? (1.3f + 1.1f * _dragHintPulse) : isHovered ? 2.0f : hasItem ? 1.5f : 1.0f;

                if (def.Region is SlotRegion.BottomLeft or SlotRegion.BottomRight)
                {
                    Vector2 slotTop = new(box.Position.X + box.Size.X * 0.5f, box.Position.Y);
                    Vector2 elbow = new(slotTop.X, Mathf.Lerp(slotTop.Y, anchor.Y, 0.35f));
                    DrawLine(slotTop, elbow, lineCol, lineW, antialiased: true);
                    DrawLine(elbow, anchor, lineCol, lineW, antialiased: true);
                    DrawCircle(anchor, isHovered ? 3.5f : hasItem ? 3.0f : 2.2f, lineCol);
                }
                else
                {
                    float slotEdgeX = def.Region == SlotRegion.LeftColumn ? (box.Position.X + box.Size.X) : box.Position.X;
                    float slotMidY = box.Position.Y + box.Size.Y * 0.5f;
                    Vector2 slotEdge = new(slotEdgeX, slotMidY);
                    float elbowX = Mathf.Lerp(slotEdge.X, anchor.X, 0.32f);
                    Vector2 elbow = new(elbowX, slotMidY);
                    DrawLine(slotEdge, elbow, lineCol, lineW, antialiased: true);
                    DrawLine(elbow, anchor, lineCol, lineW, antialiased: true);
                    DrawCircle(anchor, isHovered ? 3.5f : hasItem ? 3.0f : 2.2f, lineCol);
                }
            }
        }
    }

    // =========================================================================
    // Helper Control: Single Body-Part Equipment Slot Box (Drag & Drop + 2H Lock)
    // =========================================================================
    private partial class EquipmentSlotBox : PanelContainer
    {
        public event Action<string, string, string>? EquipDropped;
        public event Action<string>? UnequipRequested;
        public event Action<InventoryItemProto?>? Hovered;
        public event Action? HoverExited;

        public bool HasEquippedItem => _equippedItem is not null;
        public bool IsLocked => _lockedByTwoHanded;

        private readonly IArtAssetRegistry? _art;
        private readonly string _slotKey;
        private readonly string _slotLabel;

        private InventoryItemProto? _equippedItem;
        private Texture2D? _equippedTexture;
        private bool _lockedByTwoHanded;
        private TextureRect _iconRect = null!;
        private Label _placeholderX = null!;
        private Label _titleLabel = null!;
        private StyleBoxFlat _normalStyle = null!;
        private StyleBoxFlat _equippedStyle = null!;
        private StyleBoxFlat _lockedStyle = null!;
        private StyleBoxFlat _hintStyle = null!;
        private bool _hintActive;

        public EquipmentSlotBox(IObsidianGlassTheme theme, IArtAssetRegistry? art, string slotKey, string slotLabel)
        {
            _art = art;
            _slotKey = slotKey;
            _slotLabel = slotLabel;
            MouseDefaultCursorShape = CursorShape.PointingHand;

            _normalStyle = theme.CreateInsetCardStyle(focused: false, cornerRadius: 6, padH: 5, padV: 2);
            _equippedStyle = theme.CreateInsetCardStyle(focused: true, cornerRadius: 6, padH: 5, padV: 2);
            _equippedStyle.BorderColor = new Color(
                ObsidianGlassTokens.AccentEmerald.R,
                ObsidianGlassTokens.AccentEmerald.G,
                ObsidianGlassTokens.AccentEmerald.B,
                0.78f);

            _lockedStyle = new StyleBoxFlat
            {
                BgColor = new Color(0.08f, 0.09f, 0.11f, 0.65f),
                BorderColor = new Color(0.32f, 0.36f, 0.42f, 0.45f),
                BorderWidthTop = 1,
                BorderWidthBottom = 1,
                BorderWidthLeft = 1,
                BorderWidthRight = 1,
                CornerRadiusTopLeft = 6,
                CornerRadiusTopRight = 6,
                CornerRadiusBottomLeft = 6,
                CornerRadiusBottomRight = 6,
                ContentMarginLeft = 5,
                ContentMarginRight = 5,
                ContentMarginTop = 2,
                ContentMarginBottom = 2,
            };

            _hintStyle = theme.CreateInsetCardStyle(focused: true, cornerRadius: 6, padH: 5, padV: 2);
            _hintStyle.BorderWidthTop = 2;
            _hintStyle.BorderWidthBottom = 2;
            _hintStyle.BorderWidthLeft = 2;
            _hintStyle.BorderWidthRight = 2;
            _hintStyle.ShadowSize = 6;

            AddThemeStyleboxOverride("panel", _normalStyle);

            var hbox = new HBoxContainer
            {
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                SizeFlagsVertical = SizeFlags.ExpandFill,
                Alignment = BoxContainer.AlignmentMode.Begin,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            hbox.AddThemeConstantOverride("separation", 5);
            AddChild(hbox);

            var iconBox = new CenterContainer
            {
                CustomMinimumSize = new Vector2(22, 22),
                MouseFilter = MouseFilterEnum.Ignore,
            };
            hbox.AddChild(iconBox);

            _iconRect = new TextureRect
            {
                CustomMinimumSize = new Vector2(20, 20),
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                Visible = false,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            iconBox.AddChild(_iconRect);

            _placeholderX = new Label
            {
                Text = "·",
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
                CustomMinimumSize = new Vector2(20, 20),
                MouseFilter = MouseFilterEnum.Ignore,
            };
            _placeholderX.AddThemeFontSizeOverride("font_size", 12);
            _placeholderX.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            iconBox.AddChild(_placeholderX);

            _titleLabel = new Label
            {
                Text = slotLabel,
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                VerticalAlignment = VerticalAlignment.Center,
                ClipText = true,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            _titleLabel.AddThemeFontSizeOverride("font_size", 10);
            _titleLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            hbox.AddChild(_titleLabel);

            MouseEntered += () => Hovered?.Invoke(_equippedItem);
            MouseExited += () => HoverExited?.Invoke();
        }

        public void SetDragHintPulse(float pulse)
        {
            if (_lockedByTwoHanded) return;
            _hintActive = true;
            float borderAlpha = 0.22f + 0.78f * pulse;
            float shadowAlpha = 0.06f + 0.36f * pulse;
            _hintStyle.BorderColor = new Color(
                ObsidianGlassTokens.AccentAmber.R,
                ObsidianGlassTokens.AccentAmber.G,
                ObsidianGlassTokens.AccentAmber.B,
                borderAlpha);
            _hintStyle.ShadowColor = new Color(
                ObsidianGlassTokens.AccentAmber.R,
                ObsidianGlassTokens.AccentAmber.G,
                ObsidianGlassTokens.AccentAmber.B,
                shadowAlpha);
            AddThemeStyleboxOverride("panel", _hintStyle);
        }

        public void ClearDragHint()
        {
            if (!_hintActive) return;
            _hintActive = false;
            if (_lockedByTwoHanded)
                AddThemeStyleboxOverride("panel", _lockedStyle);
            else if (_equippedItem is not null)
                AddThemeStyleboxOverride("panel", _equippedStyle);
            else
                AddThemeStyleboxOverride("panel", _normalStyle);
        }

        public void SetLockedByTwoHanded(bool locked, string? weaponName)
        {
            _lockedByTwoHanded = locked;
            if (!locked)
            {
                MouseDefaultCursorShape = CursorShape.PointingHand;
                TooltipText = "";
                return;
            }

            _equippedItem = null;
            _equippedTexture = null;
            _iconRect.Texture = null;
            _iconRect.Visible = false;
            _placeholderX.Text = "—";
            _placeholderX.Visible = true;
            _placeholderX.AddThemeColorOverride("font_color", new Color(0.45f, 0.49f, 0.56f, 0.70f));
            _titleLabel.Text = "Off-Hand (2H Locked)";
            _titleLabel.AddThemeColorOverride("font_color", new Color(0.48f, 0.52f, 0.58f, 0.75f));
            AddThemeStyleboxOverride("panel", _lockedStyle);
            MouseDefaultCursorShape = CursorShape.Forbidden;
            TooltipText = string.IsNullOrWhiteSpace(weaponName)
                ? "Off-Hand locked while wielding a two-handed weapon."
                : $"Off-Hand locked while wielding {weaponName}.";
        }

        public void SetEquippedItem(InventoryItemProto? item)
        {
            if (_lockedByTwoHanded) return;

            _equippedItem = item;
            if (item is null)
            {
                _equippedTexture = null;
                _iconRect.Texture = null;
                _iconRect.Visible = false;
                _placeholderX.Text = "·";
                _placeholderX.Visible = true;
                _placeholderX.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
                _titleLabel.Text = _slotLabel;
                _titleLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
                AddThemeStyleboxOverride("panel", _normalStyle);
                return;
            }

            string? assetKey = ItemArtResolver.ResolveAssetKey(item);
            _equippedTexture = assetKey is not null ? _art?.TryGet(ArtCategory.Items, assetKey) : null;
            if (_equippedTexture is not null)
            {
                _iconRect.Texture = _equippedTexture;
                _iconRect.Visible = true;
                _placeholderX.Visible = false;
            }
            else
            {
                _iconRect.Texture = null;
                _iconRect.Visible = false;
                _placeholderX.Text = "X";
                _placeholderX.Visible = true;
                _placeholderX.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
            }

            _titleLabel.Text = item.Name;
            _titleLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
            AddThemeStyleboxOverride("panel", _equippedStyle);
        }

        public override void _GuiInput(InputEvent @event)
        {
            if (_lockedByTwoHanded || _equippedItem is null) return;
            if (@event is InputEventMouseButton mb && mb.Pressed &&
                ((mb.ButtonIndex == MouseButton.Left && mb.DoubleClick) || mb.ButtonIndex == MouseButton.Right))
            {
                UnequipRequested?.Invoke(_equippedItem.Name);
                AcceptEvent();
            }
        }

        public override Variant _GetDragData(Vector2 atPosition)
        {
            if (_lockedByTwoHanded || _equippedItem is null) return default;
            SetDragPreview(BuildDragPreview(_equippedItem.Name, _equippedTexture));
            return new Godot.Collections.Dictionary
            {
                ["source"] = DragSourceEquipped,
                ["name"] = _equippedItem.Name,
                ["worn_slot"] = _slotKey,
            };
        }

        public override bool _CanDropData(Vector2 atPosition, Variant data)
        {
            if (_lockedByTwoHanded) return false;
            if (data.VariantType != Variant.Type.Dictionary) return false;
            var dict = data.AsGodotDictionary();
            if (!dict.ContainsKey("source")) return false;
            string source = dict["source"].AsString();
            if (source is not (DragSourceBag or DragSourceGround)) return false;
            if (!dict.ContainsKey("name") || !dict.ContainsKey("worn_slot")) return false;
            string draggedSlot = dict["worn_slot"].AsString();
            return ItemComparisonFormatter.AreSlotsCompatible(_slotKey, draggedSlot);
        }

        public override void _DropData(Vector2 atPosition, Variant data)
        {
            if (_lockedByTwoHanded) return;
            if (data.VariantType != Variant.Type.Dictionary) return;
            var dict = data.AsGodotDictionary();
            string source = dict["source"].AsString();
            string itemName = dict["name"].AsString();
            if (!string.IsNullOrWhiteSpace(itemName))
            {
                EquipDropped?.Invoke(source, itemName, _slotKey);
            }
        }
    }

    // =========================================================================
    // Helper Control: Corner Resize Grip (supports all 4 corners)
    // =========================================================================
    private partial class CornerResizeGrip : Control
    {
        private readonly ResizeCorner _corner;

        public CornerResizeGrip(ResizeCorner corner)
        {
            _corner = corner;
        }

        public override void _Draw()
        {
            Color col = new(ObsidianGlassTokens.AccentCyan.R, ObsidianGlassTokens.AccentCyan.G, ObsidianGlassTokens.AccentCyan.B, 0.55f);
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

    private static Control BuildDragPreview(string itemName, Texture2D? iconTexture)
    {
        var preview = new PanelContainer();
        preview.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = new Color(0.06f, 0.10f, 0.16f, 0.92f),
            BorderColor = ObsidianGlassTokens.AccentCyan,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            CornerRadiusTopLeft = 6,
            CornerRadiusTopRight = 6,
            CornerRadiusBottomLeft = 6,
            CornerRadiusBottomRight = 6,
            ContentMarginLeft = 6,
            ContentMarginRight = 8,
            ContentMarginTop = 4,
            ContentMarginBottom = 4,
        });

        var row = new HBoxContainer();
        row.AddThemeConstantOverride("separation", 6);
        preview.AddChild(row);

        if (iconTexture is not null)
        {
            row.AddChild(new TextureRect
            {
                Texture = iconTexture,
                CustomMinimumSize = new Vector2(24, 24),
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
            });
        }
        else
        {
            var xLbl = new Label { Text = "X" };
            xLbl.AddThemeFontSizeOverride("font_size", 14);
            xLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
            row.AddChild(xLbl);
        }

        var nameLbl = new Label { Text = itemName };
        nameLbl.AddThemeFontSizeOverride("font_size", 12);
        nameLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        row.AddChild(nameLbl);

        return preview;
    }
}
