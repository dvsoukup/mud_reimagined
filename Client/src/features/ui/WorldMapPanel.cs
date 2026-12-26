using Godot;
using MudReimagined.Features.World.Navigation;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Always-visible Interactive Realm &amp; Local Map pane (F-026, F-048.3).
/// Styled with Obsidian Glass framing: supports Local (player-following) and Global (interconnected realm)
/// views with smooth zoom (0.25x–2.0x), click-drag panning, rich POI &amp; teleport-link rendering,
/// room inspection, and direct triggers for F-027 Auto-Navigation and XP Grinding Loops.
/// </summary>
public partial class WorldMapPanel : PanelContainer
{
    /// <summary>Raised when the player clicks an adjacent room step button to move in that direction.</summary>
    public event Action<string>? AdjacentExitClicked;

    /// <summary>Raised when the player clicks "Auto-Navigate Here" for the selected room ID.</summary>
    public event Action<string>? OnAutoNavigateRequested;

    /// <summary>Raised when the player clicks "Add to Grind Loop" for the selected room ID.</summary>
    public event Action<string>? OnLoopWaypointAdded;

    /// <summary>Raised when the map view mode toggles (true = Global realm view, false = Local view).</summary>
    public event Action<bool>? OnViewModeChanged;

    private const float MinZoomScale = 0.25f;
    private const float MaxZoomScale = 2.00f;
    private const float DefaultLocalZoom = 1.00f;
    private const float DefaultGlobalZoom = 0.65f;
    private const float ZoomStep = 0.20f;
    private const float WheelZoomFactor = 0.50f;
    private const float DragThresholdPx = 5.0f;
    private const float ViewportCullMarginPx = 48.0f;
    private const float BaseCellMinPx = 20.0f;
    private const float BaseCellMaxPx = 38.0f;
    private const float BaseCellDivisor = 8.2f;
    private const float NodeSizeRatio = 0.56f;
    private const float NodeSizeMinPx = 8.0f;
    private const float NodeSizeMaxPx = 26.0f;
    private const float HitRectPaddingPx = 3.0f;
    private const float TeleportDistanceThresholdCells = 1.65f;
    private const float TeleportDashLengthPx = 5.0f;
    private const float SecretDotLengthPx = 2.5f;
    private const float MinCellSizeForLevelBadgePx = 22.0f;
    private const int DetailFooterCornerRadiusPx = 10;
    private const int LevelBadgeFontSizePx = 8;
    private const int MaxDisplayedSpawns = 3;
    private const int MaxDisplayedExits = 6;
    private const int LocalGridHalfExtent = 10;

    private static readonly Color BossCrimsonColor = Color.FromHtml("#e11d48");
    private static readonly Color SecretPurpleColor = Color.FromHtml("#a855f7");
    private static readonly Color TeleportLinkColor = new(0.220f, 0.741f, 0.973f, 0.82f);
    private static readonly Color SpecialArcaneColor = Color.FromHtml("#818cf8");
    private static readonly Color DoorCorridorColor = new(0.961f, 0.620f, 0.043f, 0.85f);
    private static readonly Color NormalCorridorColor = new(0.392f, 0.455f, 0.545f, 0.80f);
    private static readonly Color StubCorridorColor = new(0.392f, 0.455f, 0.545f, 0.45f);
    private static readonly Color GridLineColor = new(0.490f, 0.827f, 0.988f, 0.08f);
    private static readonly Color CurrentGlowColor = new(0.220f, 0.741f, 0.973f, 0.25f);
    private static readonly Color DefaultNodeBorderColor = new(0.490f, 0.827f, 0.988f, 0.35f);

    private readonly IObsidianGlassTheme _theme;
    private readonly AutoNavigator _navigator;
    private readonly Dictionary<string, MapRoomPoiProto> _globalPoiByRoomId = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, List<MapEdgeProto>> _globalEdgesByRoomId = new(StringComparer.OrdinalIgnoreCase);

    private MapCanvas _canvas = null!;
    private Button _viewToggleButton = null!;
    private Label _roomNameLabel = null!;
    private Label _roomZoneLabel = null!;
    private Label _roomPoiLabel = null!;
    private Button _stepButton = null!;
    private Button _autoNavButton = null!;
    private Button _addLoopButton = null!;

    private WorldSnapshotPayload? _snapshot;
    private GlobalMapResponse? _globalMap;
    private string? _selectedRoomId;
    private string? _selectedAdjacentDirection;

    /// <summary>Client-side pathfinder &amp; auto-navigator synchronized with map snapshots and global map data.</summary>
    public AutoNavigator Navigator => _navigator;

    /// <summary>True when displaying the interconnected Global realm map; false when in Local player-centered view.</summary>
    public bool IsGlobalView { get; private set; }

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public WorldMapPanel() : this(ObsidianGlassStyleFactory.Default, new AutoNavigator()) { }

    /// <summary>Creates the Interactive Map panel with an injected Obsidian Glass theme service.</summary>
    public WorldMapPanel(IObsidianGlassTheme theme) : this(theme, new AutoNavigator()) { }

    /// <summary>Creates the Interactive Map panel with injected theme and pathfinder/navigator services.</summary>
    public WorldMapPanel(IObsidianGlassTheme theme, AutoNavigator navigator)
    {
        _theme = theme;
        _navigator = navigator;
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
        vbox.AddThemeConstantOverride("separation", 5);
        contentHost.AddChild(vbox);

        // Frosted Pane Header with Local/Global toggle, recenter, and zoom controls
        var headerRow = _theme.CreatePaneHeader("INTERACTIVE MAP", out _, null, ObsidianSpecularAccent.Cyan);
        vbox.AddChild(headerRow);

        _viewToggleButton = new Button
        {
            Text = "Local",
            TooltipText = "Switch between Local player view and Global realm map",
            CustomMinimumSize = new Vector2(52, 20),
        };
        _viewToggleButton.AddThemeFontSizeOverride("font_size", 10);
        _theme.StyleButton(_viewToggleButton, primary: false);
        _viewToggleButton.Pressed += () => SetViewMode(!IsGlobalView);
        headerRow.AddChild(_viewToggleButton);

        var recenterBtn = CreateMiniButton("⌖", "Recenter map view");
        recenterBtn.Pressed += () => _canvas.ResetPan();
        headerRow.AddChild(recenterBtn);

        var zoomOutBtn = CreateMiniButton("−", "Zoom out map (0.25x–2.0x)");
        zoomOutBtn.Pressed += () => _canvas.AdjustZoom(-ZoomStep);
        headerRow.AddChild(zoomOutBtn);

        var zoomInBtn = CreateMiniButton("+", "Zoom in map (0.25x–2.0x)");
        zoomInBtn.Pressed += () => _canvas.AdjustZoom(ZoomStep);
        headerRow.AddChild(zoomInBtn);

        // Compact wrapping POI legend strip
        var legendFlow = new HFlowContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        legendFlow.AddThemeConstantOverride("h_separation", 8);
        legendFlow.AddThemeConstantOverride("v_separation", 2);
        vbox.AddChild(legendFlow);

        AddLegendChip(legendFlow, ObsidianGlassTokens.AccentCyan, "You");
        AddLegendChip(legendFlow, ObsidianGlassTokens.AccentEmerald, "Shop");
        AddLegendChip(legendFlow, ObsidianGlassTokens.AccentAmber, "Gang");
        AddLegendChip(legendFlow, BossCrimsonColor, "Boss");
        AddLegendChip(legendFlow, SecretPurpleColor, "Secret");
        AddLegendChip(legendFlow, TeleportLinkColor, "Teleport");
        AddLegendChip(legendFlow, SpecialArcaneColor, "Special");

        // Recessed rounded glass map canvas container
        var canvasFrame = new PanelContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            ClipChildren = ClipChildrenMode.AndDraw,
        };
        canvasFrame.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(
            focused: false,
            cornerRadius: DetailFooterCornerRadiusPx,
            padH: 0,
            padV: 0));
        vbox.AddChild(canvasFrame);

        _canvas = new MapCanvas
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            ClipContents = true,
        };
        _canvas.RoomSelected += OnCanvasRoomSelected;
        canvasFrame.AddChild(_canvas);

        // Upgraded Room Detail Inspector card below the map canvas
        var inspectorCard = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        inspectorCard.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(
            focused: false,
            cornerRadius: DetailFooterCornerRadiusPx,
            padH: 8,
            padV: 6));
        vbox.AddChild(inspectorCard);

        var inspectorCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        inspectorCol.AddThemeConstantOverride("separation", 3);
        inspectorCard.AddChild(inspectorCol);

        _roomNameLabel = new Label
        {
            Text = "Waiting for world...",
            ClipText = true,
        };
        _roomNameLabel.AddThemeFontSizeOverride("font_size", 11);
        _roomNameLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        inspectorCol.AddChild(_roomNameLabel);

        _roomZoneLabel = new Label
        {
            Text = "Click any room node to inspect",
            ClipText = true,
        };
        _roomZoneLabel.AddThemeFontSizeOverride("font_size", 10);
        _roomZoneLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        inspectorCol.AddChild(_roomZoneLabel);

        _roomPoiLabel = new Label
        {
            Text = "",
            ClipText = true,
            Visible = false,
        };
        _roomPoiLabel.AddThemeFontSizeOverride("font_size", 10);
        _roomPoiLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        inspectorCol.AddChild(_roomPoiLabel);

        // Action row: Step (if adjacent), Auto-Navigate Here, Add to Grind Loop
        var actionsRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        actionsRow.AddThemeConstantOverride("separation", 5);
        inspectorCol.AddChild(actionsRow);

        _stepButton = new Button
        {
            Text = "Step",
            Visible = false,
            CustomMinimumSize = new Vector2(48, 22),
        };
        _stepButton.AddThemeFontSizeOverride("font_size", 10);
        _theme.StyleButton(_stepButton, primary: false);
        _stepButton.Pressed += OnStepButtonPressed;
        actionsRow.AddChild(_stepButton);

        _autoNavButton = new Button
        {
            Text = "Auto-Navigate Here",
            Disabled = true,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, 22),
        };
        _autoNavButton.AddThemeFontSizeOverride("font_size", 10);
        _theme.StyleButton(_autoNavButton, primary: true);
        _autoNavButton.Pressed += OnAutoNavigatePressed;
        actionsRow.AddChild(_autoNavButton);

        _addLoopButton = new Button
        {
            Text = "Add to Grind Loop",
            Disabled = true,
            CustomMinimumSize = new Vector2(106, 22),
        };
        _addLoopButton.AddThemeFontSizeOverride("font_size", 10);
        _theme.StyleButton(_addLoopButton, primary: false);
        _addLoopButton.Pressed += OnAddLoopWaypointPressed;
        actionsRow.AddChild(_addLoopButton);
    }

    /// <summary>Updates the map canvas, pathfinder graph, and inspector when a new world snapshot arrives.</summary>
    public void UpdateSnapshot(WorldSnapshotPayload snapshot)
    {
        ArgumentNullException.ThrowIfNull(snapshot);

        _snapshot = snapshot;
        _selectedRoomId = snapshot.CurrentRoomId;
        _navigator.SyncFromSnapshot(snapshot);

        if (_canvas is not null)
        {
            _canvas.SetSnapshot(snapshot, _selectedRoomId, resetLocalPan: true);
            RefreshDetailInspector(snapshot.CurrentRoomId);
        }
    }

    /// <summary>Backward-compatible alias for <see cref="UpdateSnapshot(WorldSnapshotPayload)"/>.</summary>
    public void ApplySnapshot(WorldSnapshotPayload snapshot) => UpdateSnapshot(snapshot);

    /// <summary>
    /// Populates the Global realm map view, POI overlay index, and client-side pathfinder graph
    /// from a <see cref="GlobalMapResponse"/> payload.
    /// </summary>
    public void ApplyGlobalMap(GlobalMapResponse response)
    {
        ArgumentNullException.ThrowIfNull(response);

        _globalMap = response;
        _globalPoiByRoomId.Clear();
        _globalEdgesByRoomId.Clear();

        foreach (var room in response.Rooms)
        {
            if (!string.IsNullOrWhiteSpace(room.RoomId))
            {
                _globalPoiByRoomId[room.RoomId] = room;
            }
        }

        foreach (var edge in response.Edges)
        {
            if (string.IsNullOrWhiteSpace(edge.FromRoomId)) continue;
            if (!_globalEdgesByRoomId.TryGetValue(edge.FromRoomId, out var list))
            {
                list = new List<MapEdgeProto>();
                _globalEdgesByRoomId[edge.FromRoomId] = list;
            }
            list.Add(edge);
        }

        _navigator.SyncFromGlobalMap(response);

        if (_canvas is not null)
        {
            _canvas.SetGlobalMap(response, _globalPoiByRoomId);
            if (!string.IsNullOrWhiteSpace(_selectedRoomId))
            {
                RefreshDetailInspector(_selectedRoomId);
            }
        }
    }

    /// <summary>Switches between Local player-centered view and Global interconnected realm view.</summary>
    public void SetViewMode(bool globalView)
    {
        if (IsGlobalView == globalView) return;

        IsGlobalView = globalView;
        if (_viewToggleButton is not null)
        {
            _viewToggleButton.Text = IsGlobalView ? "Global" : "Local";
            _theme.StyleButton(_viewToggleButton, primary: IsGlobalView);
        }

        if (_canvas is not null)
        {
            _canvas.SetGlobalViewMode(IsGlobalView);
        }

        OnViewModeChanged?.Invoke(IsGlobalView);
    }

    private void OnCanvasRoomSelected(string roomId)
    {
        _selectedRoomId = roomId;
        _canvas.SetSelectedRoom(roomId);
        RefreshDetailInspector(roomId);
    }

    private void OnStepButtonPressed()
    {
        if (!string.IsNullOrEmpty(_selectedAdjacentDirection))
        {
            AdjacentExitClicked?.Invoke(_selectedAdjacentDirection);
        }
    }

    private void OnAutoNavigatePressed()
    {
        if (!string.IsNullOrWhiteSpace(_selectedRoomId))
        {
            OnAutoNavigateRequested?.Invoke(_selectedRoomId);
        }
    }

    private void OnAddLoopWaypointPressed()
    {
        if (!string.IsNullOrWhiteSpace(_selectedRoomId))
        {
            OnLoopWaypointAdded?.Invoke(_selectedRoomId);
        }
    }

    private void RefreshDetailInspector(string roomId)
    {
        var snapshotRoom = _snapshot?.VisibleRooms.FirstOrDefault(r =>
            r.RoomId.Equals(roomId, StringComparison.OrdinalIgnoreCase));
        _globalPoiByRoomId.TryGetValue(roomId, out var poiRoom);

        if (snapshotRoom is null && poiRoom is null) return;

        string displayName = !string.IsNullOrWhiteSpace(snapshotRoom?.Name)
            ? snapshotRoom.Name
            : poiRoom?.Name ?? roomId;
        int mapNumber = snapshotRoom?.MapNumber ?? poiRoom?.MapNumber ?? 0;
        string biome = !string.IsNullOrWhiteSpace(snapshotRoom?.Biome)
            ? snapshotRoom.Biome
            : poiRoom?.Biome ?? "unknown";
        int zoneLevel = poiRoom?.RecommendedZoneLevel ?? 0;

        bool isCurrent = _snapshot is not null &&
                         roomId.Equals(_snapshot.CurrentRoomId, StringComparison.OrdinalIgnoreCase);

        _roomNameLabel.Text = isCurrent
            ? $"{displayName} (Current) [{roomId}]"
            : $"{displayName} [{roomId}]";

        string zoneLevelTag = zoneLevel > 0 ? $" • Zone Lv.{zoneLevel}" : "";
        _roomZoneLabel.Text = $"Map {mapNumber} • {biome}{zoneLevelTag}";

        // Assemble POI tags, spawns, and exit summary
        var details = new List<string>();

        int shopId = snapshotRoom?.ShopId > 0 ? snapshotRoom.ShopId : (poiRoom?.ShopId ?? 0);
        if (poiRoom?.IsGangShop == true)
        {
            details.Add("Gang Shop");
        }
        else if (shopId > 0 || poiRoom?.IsShop == true)
        {
            details.Add(shopId > 0 ? $"Shop #{shopId}" : "Shop");
        }

        if (poiRoom?.IsBossRoom == true) details.Add("Boss");
        if (poiRoom?.HasSecretExit == true) details.Add("Secret Exit");
        if (poiRoom?.HasSpecialCommand == true) details.Add("Special Cmd");
        if (poiRoom?.HasRoomSpell == true) details.Add("Room Spell");

        if (snapshotRoom is not null && snapshotRoom.Entities.Count > 0)
        {
            var spawnNames = snapshotRoom.Entities
                .Select(e => e.Name)
                .Where(n => !string.IsNullOrWhiteSpace(n))
                .Distinct(StringComparer.OrdinalIgnoreCase)
                .Take(MaxDisplayedSpawns)
                .ToList();
            int extraSpawns = Math.Max(0, snapshotRoom.Entities.Count - spawnNames.Count);
            string spawnSummary = spawnNames.Count > 0
                ? $"Spawns: {string.Join(", ", spawnNames)}{(extraSpawns > 0 ? $" +{extraSpawns}" : "")}"
                : $"Spawns: {snapshotRoom.Entities.Count}";
            details.Add(spawnSummary);
        }

        var exitDirs = CollectExitDirections(roomId, snapshotRoom);
        if (exitDirs.Count > 0)
        {
            var shown = exitDirs.Take(MaxDisplayedExits);
            string suffix = exitDirs.Count > MaxDisplayedExits ? "…" : "";
            details.Add($"Exits: {string.Join(", ", shown)}{suffix}");
        }

        if (details.Count > 0)
        {
            _roomPoiLabel.Text = string.Join(" • ", details);
            _roomPoiLabel.Visible = true;
        }
        else
        {
            _roomPoiLabel.Visible = false;
        }

        // Determine if selected room is directly reachable via an exit from current room
        _selectedAdjacentDirection = null;
        if (!isCurrent && _snapshot is not null)
        {
            var currentRoom = _snapshot.VisibleRooms.FirstOrDefault(r =>
                r.RoomId.Equals(_snapshot.CurrentRoomId, StringComparison.OrdinalIgnoreCase));
            var directExit = currentRoom?.Exits.FirstOrDefault(e =>
                (!e.IsHidden || e.IsRevealed) &&
                e.TargetRoomId.Equals(roomId, StringComparison.OrdinalIgnoreCase));
            if (directExit is not null)
            {
                _selectedAdjacentDirection = directExit.Direction;
            }
        }

        if (!string.IsNullOrEmpty(_selectedAdjacentDirection))
        {
            _stepButton.Text = $"Go {_selectedAdjacentDirection}";
            _stepButton.Visible = true;
        }
        else
        {
            _stepButton.Visible = false;
        }

        _autoNavButton.Disabled = isCurrent;
        _addLoopButton.Disabled = false;
    }

    private List<string> CollectExitDirections(string roomId, RoomNodeProto? snapshotRoom)
    {
        var dirs = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        if (snapshotRoom is not null)
        {
            foreach (var ex in snapshotRoom.Exits)
            {
                if ((!ex.IsHidden || ex.IsRevealed) && seen.Add(ex.Direction))
                {
                    dirs.Add(ex.Direction);
                }
            }
        }

        if (_globalEdgesByRoomId.TryGetValue(roomId, out var edges))
        {
            foreach (var edge in edges)
            {
                if (!edge.IsHidden && seen.Add(edge.Direction))
                {
                    dirs.Add(edge.Direction);
                }
            }
        }

        return dirs;
    }

    private Button CreateMiniButton(string text, string tooltip)
    {
        var btn = new Button
        {
            Text = text,
            TooltipText = tooltip,
            CustomMinimumSize = new Vector2(22, 20),
        };
        btn.AddThemeFontSizeOverride("font_size", 11);
        _theme.StyleButton(btn, primary: false);
        return btn;
    }

    private static void AddLegendChip(Container row, Color dotColor, string caption)
    {
        var chip = new HBoxContainer();
        chip.AddThemeConstantOverride("separation", 3);

        var dot = new ColorRect
        {
            CustomMinimumSize = new Vector2(6, 6),
            SizeFlagsVertical = SizeFlags.ShrinkCenter,
            Color = dotColor,
        };
        chip.AddChild(dot);

        var lbl = new Label { Text = caption };
        lbl.AddThemeFontSizeOverride("font_size", 9);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        chip.AddChild(lbl);

        row.AddChild(chip);
    }

    private partial class MapCanvas : Control
    {
        public event Action<string>? RoomSelected;

        private WorldSnapshotPayload? _snapshot;
        private GlobalMapResponse? _globalMap;
        private IReadOnlyDictionary<string, MapRoomPoiProto>? _poiLookup;
        private string? _selectedRoomId;
        private string? _hoveredRoomId;
        private bool _isGlobalView;
        private float _zoomScale = DefaultLocalZoom;
        private Vector2 _panOffset = Vector2.Zero;
        private bool _isPointerDown;
        private bool _isDragging;
        private Vector2 _dragStartPos;
        private Vector2 _panStartOffset;

        private readonly Dictionary<string, Rect2> _nodeHitRects = new(StringComparer.OrdinalIgnoreCase);

        public void SetSnapshot(WorldSnapshotPayload snapshot, string? selectedRoomId, bool resetLocalPan)
        {
            _snapshot = snapshot;
            _selectedRoomId = selectedRoomId;
            if (resetLocalPan && !_isGlobalView)
            {
                _panOffset = Vector2.Zero;
            }
            QueueRedraw();
        }

        public void SetGlobalMap(GlobalMapResponse response, IReadOnlyDictionary<string, MapRoomPoiProto> poiLookup)
        {
            _globalMap = response;
            _poiLookup = poiLookup;
            QueueRedraw();
        }

        public void SetGlobalViewMode(bool globalView)
        {
            _isGlobalView = globalView;
            _panOffset = Vector2.Zero;
            _zoomScale = globalView ? DefaultGlobalZoom : DefaultLocalZoom;
            QueueRedraw();
        }

        public void SetSelectedRoom(string roomId)
        {
            _selectedRoomId = roomId;
            QueueRedraw();
        }

        public void ResetPan()
        {
            _panOffset = Vector2.Zero;
            QueueRedraw();
        }

        public void AdjustZoom(float delta)
        {
            _zoomScale = Math.Clamp(_zoomScale + delta, MinZoomScale, MaxZoomScale);
            QueueRedraw();
        }

        public override void _GuiInput(InputEvent @event)
        {
            if (@event is InputEventMouseMotion motion)
            {
                if (_isPointerDown)
                {
                    var delta = motion.Position - _dragStartPos;
                    if (!_isDragging && delta.Length() >= DragThresholdPx)
                    {
                        _isDragging = true;
                        MouseDefaultCursorShape = CursorShape.Drag;
                    }

                    if (_isDragging)
                    {
                        _panOffset = _panStartOffset + delta;
                        QueueRedraw();
                        return;
                    }
                }

                string? hit = HitTestRoom(motion.Position);
                if (!string.Equals(hit, _hoveredRoomId, StringComparison.OrdinalIgnoreCase))
                {
                    _hoveredRoomId = hit;
                    MouseDefaultCursorShape = hit is not null ? CursorShape.PointingHand : CursorShape.Arrow;
                    QueueRedraw();
                }
            }
            else if (@event is InputEventMouseButton btn)
            {
                if (btn.ButtonIndex == MouseButton.Left || btn.ButtonIndex == MouseButton.Middle)
                {
                    if (btn.Pressed)
                    {
                        _isPointerDown = true;
                        _isDragging = false;
                        _dragStartPos = btn.Position;
                        _panStartOffset = _panOffset;
                    }
                    else
                    {
                        bool wasDragging = _isDragging;
                        _isPointerDown = false;
                        _isDragging = false;
                        MouseDefaultCursorShape = CursorShape.Arrow;

                        if (!wasDragging && btn.ButtonIndex == MouseButton.Left)
                        {
                            string? hit = HitTestRoom(btn.Position);
                            if (hit is not null)
                            {
                                RoomSelected?.Invoke(hit);
                            }
                        }
                    }
                }
                else if (btn.Pressed && btn.ButtonIndex == MouseButton.WheelUp)
                {
                    AdjustZoom(ZoomStep * WheelZoomFactor);
                }
                else if (btn.Pressed && btn.ButtonIndex == MouseButton.WheelDown)
                {
                    AdjustZoom(-ZoomStep * WheelZoomFactor);
                }
            }
        }

        private string? HitTestRoom(Vector2 localPos)
        {
            foreach (var (roomId, rect) in _nodeHitRects)
            {
                if (rect.Grow(HitRectPaddingPx).HasPoint(localPos))
                {
                    return roomId;
                }
            }
            return null;
        }

        public override void _Draw()
        {
            _nodeHitRects.Clear();
            var viewport = new Rect2(Vector2.Zero, Size);
            DrawRect(viewport, ObsidianGlassTokens.InputBg);

            float baseCell = Math.Clamp(MathF.Min(Size.X, Size.Y) / BaseCellDivisor, BaseCellMinPx, BaseCellMaxPx);
            float cell = baseCell * _zoomScale;
            var center = Size * 0.5f + _panOffset;

            DrawCartographicGrid(cell, center);

            if (_isGlobalView && _globalMap is not null && _globalMap.Rooms.Count > 0)
            {
                DrawGlobalMap(cell, center, viewport);
            }
            else
            {
                DrawLocalMap(cell, center);
            }
        }

        private void DrawCartographicGrid(float cell, Vector2 center)
        {
            if (cell < 6f) return;

            float offsetX = ((center.X % cell) + cell) % cell;
            for (float x = offsetX; x <= Size.X; x += cell)
            {
                DrawLine(new Vector2(x, 0), new Vector2(x, Size.Y), GridLineColor, 1f);
            }

            float offsetY = ((center.Y % cell) + cell) % cell;
            for (float y = offsetY; y <= Size.Y; y += cell)
            {
                DrawLine(new Vector2(0, y), new Vector2(Size.X, y), GridLineColor, 1f);
            }

            // Fallback subtle crosshairs when grid spacing is wide
            if (cell > Size.X / LocalGridHalfExtent)
            {
                DrawLine(new Vector2(center.X, 0), new Vector2(center.X, Size.Y), GridLineColor, 1f);
                DrawLine(new Vector2(0, center.Y), new Vector2(Size.X, center.Y), GridLineColor, 1f);
            }
        }

        private void DrawLocalMap(float cell, Vector2 center)
        {
            if (_snapshot is null || _snapshot.VisibleRooms.Count == 0) return;

            var planeRooms = _snapshot.VisibleRooms.Where(r => r.RelY == 0).ToList();
            var posByRoomId = new Dictionary<string, Vector2>(StringComparer.OrdinalIgnoreCase);
            foreach (var r in planeRooms)
            {
                posByRoomId[r.RoomId] = center + new Vector2(r.RelX * cell, r.RelZ * cell);
            }

            float teleportDistPx = cell * TeleportDistanceThresholdCells;

            // 1. Draw exit corridors, secret dotted exits, and dashed teleport lines
            foreach (var r in planeRooms)
            {
                var p1 = posByRoomId[r.RoomId];
                foreach (var ex in r.Exits)
                {
                    if (ex.Direction is "U" or "D") continue;

                    bool isSecret = ex.IsHidden;
                    if (posByRoomId.TryGetValue(ex.TargetRoomId, out var p2))
                    {
                        bool isCrossMap = ex.TargetMapNumber != 0 && ex.TargetMapNumber != r.MapNumber;
                        bool isTeleport = isCrossMap || p1.DistanceTo(p2) > teleportDistPx;

                        DrawEdgeLine(p1, p2, ex.IsDoor, isSecret, isTeleport);
                    }
                    else
                    {
                        var dirVec = Dir2D(ex.Direction);
                        if (dirVec != Vector2.Zero)
                        {
                            var stubEnd = p1 + dirVec * (cell * 0.44f);
                            if (isSecret)
                            {
                                DrawDashedLine(p1, stubEnd, SecretPurpleColor, 1.6f, SecretDotLengthPx, aligned: true);
                            }
                            else
                            {
                                DrawLine(p1, stubEnd, StubCorridorColor, 1.5f, antialiased: true);
                            }
                        }
                    }
                }
            }

            // 2. Draw interactive room nodes with POI overlays
            float nodeSize = Math.Clamp(cell * NodeSizeRatio, NodeSizeMinPx, NodeSizeMaxPx);
            foreach (var r in planeRooms)
            {
                var pos = posByRoomId[r.RoomId];
                MapRoomPoiProto? poi = null;
                _poiLookup?.TryGetValue(r.RoomId, out poi);

                bool isCurrent = r.RoomId.Equals(_snapshot.CurrentRoomId, StringComparison.OrdinalIgnoreCase);
                bool hasHostile = r.Entities.Any(e => e.Hostile);
                bool hasUp = r.Exits.Any(e => e.Direction == "U");
                bool hasDown = r.Exits.Any(e => e.Direction == "D");
                bool isShop = r.ShopId > 0 || poi?.IsShop == true;
                bool isGangShop = poi?.IsGangShop == true;
                bool isBoss = poi?.IsBossRoom == true;
                bool hasSecret = poi?.HasSecretExit == true || r.Exits.Any(e => e.IsHidden);
                bool hasSpecial = poi?.HasSpecialCommand == true || poi?.HasRoomSpell == true;
                int zoneLevel = poi?.RecommendedZoneLevel ?? 0;

                DrawRoomNode(
                    roomId: r.RoomId,
                    pos: pos,
                    nodeSize: nodeSize,
                    cell: cell,
                    biome: r.Biome,
                    isCurrent: isCurrent,
                    hasHostile: hasHostile,
                    isShop: isShop,
                    isGangShop: isGangShop,
                    isBoss: isBoss,
                    hasSecret: hasSecret,
                    hasSpecial: hasSpecial,
                    hasUp: hasUp,
                    hasDown: hasDown,
                    zoneLevel: zoneLevel);
            }
        }

        private void DrawGlobalMap(float cell, Vector2 center, Rect2 viewport)
        {
            if (_globalMap is null || _globalMap.Rooms.Count == 0) return;

            // Anchor global origin on player's current room if available, else centroid of rooms.
            Vector2 originGrid = ComputeGlobalAnchorGrid();
            var culledBounds = viewport.Grow(ViewportCullMarginPx);

            var posByRoomId = new Dictionary<string, Vector2>(_globalMap.Rooms.Count, StringComparer.OrdinalIgnoreCase);
            foreach (var room in _globalMap.Rooms)
            {
                var p = center + new Vector2((room.GridX - originGrid.X) * cell, (room.GridZ - originGrid.Y) * cell);
                posByRoomId[room.RoomId] = p;
            }

            // 1. Draw global edges (normal, door, purple dotted secret, and dashed teleport/cross-map links)
            foreach (var edge in _globalMap.Edges)
            {
                if (!posByRoomId.TryGetValue(edge.FromRoomId, out var p1) ||
                    !posByRoomId.TryGetValue(edge.ToRoomId, out var p2))
                {
                    continue;
                }

                if (!culledBounds.HasPoint(p1) && !culledBounds.HasPoint(p2))
                {
                    continue;
                }

                bool isTeleport = edge.IsTeleportLink || edge.IsCrossMap;
                DrawEdgeLine(p1, p2, edge.IsDoor, edge.IsHidden, isTeleport);
            }

            // 2. Draw visible global room nodes with full POI badges
            float nodeSize = Math.Clamp(cell * NodeSizeRatio, NodeSizeMinPx, NodeSizeMaxPx);
            string? currentRoomId = _snapshot?.CurrentRoomId;

            foreach (var room in _globalMap.Rooms)
            {
                var pos = posByRoomId[room.RoomId];
                if (!culledBounds.HasPoint(pos)) continue;

                bool isCurrent = !string.IsNullOrEmpty(currentRoomId) &&
                                 room.RoomId.Equals(currentRoomId, StringComparison.OrdinalIgnoreCase);

                DrawRoomNode(
                    roomId: room.RoomId,
                    pos: pos,
                    nodeSize: nodeSize,
                    cell: cell,
                    biome: room.Biome,
                    isCurrent: isCurrent,
                    hasHostile: false,
                    isShop: room.IsShop || room.ShopId > 0,
                    isGangShop: room.IsGangShop,
                    isBoss: room.IsBossRoom,
                    hasSecret: room.HasSecretExit,
                    hasSpecial: room.HasSpecialCommand || room.HasRoomSpell,
                    hasUp: false,
                    hasDown: false,
                    zoneLevel: room.RecommendedZoneLevel);
            }
        }

        private Vector2 ComputeGlobalAnchorGrid()
        {
            if (_globalMap is null || _globalMap.Rooms.Count == 0)
            {
                return Vector2.Zero;
            }

            if (_snapshot is not null &&
                _poiLookup is not null &&
                _poiLookup.TryGetValue(_snapshot.CurrentRoomId, out var currentPoi))
            {
                return new Vector2(currentPoi.GridX, currentPoi.GridZ);
            }

            float sumX = 0f;
            float sumZ = 0f;
            foreach (var room in _globalMap.Rooms)
            {
                sumX += room.GridX;
                sumZ += room.GridZ;
            }

            return new Vector2(sumX / _globalMap.Rooms.Count, sumZ / _globalMap.Rooms.Count);
        }

        private void DrawEdgeLine(Vector2 p1, Vector2 p2, bool isDoor, bool isSecret, bool isTeleport)
        {
            if (isTeleport)
            {
                DrawDashedLine(p1, p2, TeleportLinkColor, 1.8f, TeleportDashLengthPx, aligned: true);
                return;
            }

            if (isSecret)
            {
                DrawDashedLine(p1, p2, SecretPurpleColor, 1.8f, SecretDotLengthPx, aligned: true);
                return;
            }

            Color lineColor = isDoor ? DoorCorridorColor : NormalCorridorColor;
            DrawLine(p1, p2, lineColor, 2.0f, antialiased: true);
        }

        private void DrawRoomNode(
            string roomId,
            Vector2 pos,
            float nodeSize,
            float cell,
            string biome,
            bool isCurrent,
            bool hasHostile,
            bool isShop,
            bool isGangShop,
            bool isBoss,
            bool hasSecret,
            bool hasSpecial,
            bool hasUp,
            bool hasDown,
            int zoneLevel)
        {
            float half = nodeSize * 0.5f;
            bool isSelected = !string.IsNullOrEmpty(_selectedRoomId) &&
                              roomId.Equals(_selectedRoomId, StringComparison.OrdinalIgnoreCase);
            bool isHovered = !string.IsNullOrEmpty(_hoveredRoomId) &&
                             roomId.Equals(_hoveredRoomId, StringComparison.OrdinalIgnoreCase);

            var fill = BiomeMapColor(biome);
            var nodeRect = new Rect2(pos.X - half, pos.Y - half, nodeSize, nodeSize);
            _nodeHitRects[roomId] = nodeRect;

            if (isCurrent)
            {
                DrawRect(nodeRect.Grow(2.5f), CurrentGlowColor, filled: true);
            }
            else if (isBoss)
            {
                DrawRect(nodeRect.Grow(1.8f), new Color(BossCrimsonColor.R, BossCrimsonColor.G, BossCrimsonColor.B, 0.25f), filled: true);
            }

            DrawRect(nodeRect, isCurrent || isHovered ? fill.Lightened(0.24f) : fill, filled: true);

            Color borderColor = isCurrent
                ? ObsidianGlassTokens.AccentCyan
                : isSelected
                    ? ObsidianGlassTokens.AccentAmber
                    : isBoss
                        ? BossCrimsonColor
                        : hasSecret
                            ? SecretPurpleColor
                            : isHovered
                                ? ObsidianGlassTokens.TextMain
                                : DefaultNodeBorderColor;

            float borderWidth = (isCurrent || isSelected || isBoss) ? 2.0f : 1.2f;
            DrawRect(nodeRect, borderColor, filled: false, width: borderWidth);

            // Current room cyan beacon dot
            if (isCurrent)
            {
                DrawCircle(pos, nodeSize * 0.24f, ObsidianGlassTokens.AccentCyan);
            }

            // Boss crimson diamond marker (top-right)
            if (isBoss)
            {
                DrawDiamondMarker(new Vector2(pos.X + half - 1.5f, pos.Y - half + 1.5f), 3.6f, BossCrimsonColor);
            }
            else if (hasHostile)
            {
                DrawCircle(new Vector2(pos.X + half - 2f, pos.Y - half + 2f), 2.8f, ObsidianGlassTokens.AccentRose);
            }

            // Shop emerald pip (bottom-left)
            if (isShop)
            {
                DrawCircle(new Vector2(pos.X - half + 2f, pos.Y + half - 2f), 2.8f, ObsidianGlassTokens.AccentEmerald);
            }

            // Gang Shop amber/gold badge (bottom-right)
            if (isGangShop)
            {
                var badgeRect = new Rect2(pos.X + half - 5.5f, pos.Y + half - 5.5f, 5f, 5f);
                DrawRect(badgeRect, ObsidianGlassTokens.AccentAmber, filled: true);
            }
            else if (hasDown)
            {
                DrawCircle(new Vector2(pos.X + half - 2f, pos.Y + half - 2f), 2.4f, ObsidianGlassTokens.AccentViolet);
            }

            // Secret exit purple dot / Up stair indicator (top-left)
            if (hasSecret)
            {
                DrawCircle(new Vector2(pos.X - half + 2f, pos.Y - half + 2f), 2.6f, SecretPurpleColor);
            }
            else if (hasUp)
            {
                DrawCircle(new Vector2(pos.X - half + 2f, pos.Y - half + 2f), 2.4f, ObsidianGlassTokens.AccentCyan);
            }

            // Special command / Room spell arcane center pip (when not current room)
            if (hasSpecial && !isCurrent)
            {
                DrawDiamondMarker(pos, 2.5f, SpecialArcaneColor);
            }

            // Recommended Zone Level badge below node when zoomed in enough
            if (zoneLevel > 0 && cell >= MinCellSizeForLevelBadgePx)
            {
                var font = ThemeDB.FallbackFont;
                if (font is not null)
                {
                    string badgeText = $"L{zoneLevel}";
                    var textPos = new Vector2(pos.X - half, pos.Y + half + LevelBadgeFontSizePx);
                    DrawString(
                        font,
                        textPos,
                        badgeText,
                        HorizontalAlignment.Center,
                        width: nodeSize,
                        fontSize: LevelBadgeFontSizePx,
                        modulate: ObsidianGlassTokens.TextDim);
                }
            }
        }

        private void DrawDiamondMarker(Vector2 center, float radius, Color color)
        {
            var points = new Vector2[]
            {
                new(center.X, center.Y - radius),
                new(center.X + radius, center.Y),
                new(center.X, center.Y + radius),
                new(center.X - radius, center.Y),
            };
            DrawColoredPolygon(points, color);
        }

        private static Vector2 Dir2D(string dir) => dir.ToUpperInvariant() switch
        {
            "N" => new Vector2(0, -1),
            "NE" => new Vector2(0.7f, -0.7f),
            "E" => new Vector2(1, 0),
            "SE" => new Vector2(0.7f, 0.7f),
            "S" => new Vector2(0, 1),
            "SW" => new Vector2(-0.7f, 0.7f),
            "W" => new Vector2(-1, 0),
            "NW" => new Vector2(-0.7f, -0.7f),
            _ => Vector2.Zero,
        };

        private static Color BiomeMapColor(string biome) => biome.ToLowerInvariant() switch
        {
            "silvermere" or "newhaven" or "town" => new Color(0.18f, 0.24f, 0.34f),
            "shadowmere" => new Color(0.22f, 0.18f, 0.32f),
            "darkwood" or "jungle" => new Color(0.10f, 0.30f, 0.22f),
            "road" => new Color(0.32f, 0.27f, 0.20f),
            "river" or "ocean" => new Color(0.10f, 0.28f, 0.44f),
            "desert" or "beach" => new Color(0.46f, 0.38f, 0.20f),
            "tundra" => new Color(0.34f, 0.46f, 0.56f),
            "mountain" => new Color(0.30f, 0.30f, 0.32f),
            "swamp" => new Color(0.16f, 0.28f, 0.22f),
            "volcanic" => new Color(0.44f, 0.14f, 0.14f),
            "blue_tower" or "planar" => new Color(0.18f, 0.28f, 0.54f),
            "temple" => new Color(0.38f, 0.32f, 0.24f),
            "sewer" => new Color(0.14f, 0.26f, 0.24f),
            "graveyard" => new Color(0.22f, 0.25f, 0.32f),
            _ => new Color(0.16f, 0.21f, 0.30f),
        };
    }
}
