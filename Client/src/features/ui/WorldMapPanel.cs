using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Always-visible Interactive Map pane positioned to the right of the Character/Party pane (F-048.3).
/// Styled with Obsidian Glass framing (F-048.1 &amp; F-048.2): renders a live 2D node-and-edge world map
/// with zoom controls, room hover &amp; click inspection, and click-to-step navigation for adjacent rooms.
/// </summary>
public partial class WorldMapPanel : PanelContainer
{
    /// <summary>Raised when the player clicks an adjacent room node on the map to move in that direction.</summary>
    public event Action<string>? AdjacentExitClicked;

    private const float MinZoomScale = 0.70f;
    private const float MaxZoomScale = 1.65f;
    private const float ZoomStep = 0.20f;
    private const int DetailFooterCornerRadiusPx = 10;

    private readonly IObsidianGlassTheme _theme;

    private MapCanvas _canvas = null!;
    private Label _roomNameLabel = null!;
    private Label _roomMetaLabel = null!;
    private Button _stepButton = null!;

    private WorldSnapshotPayload? _snapshot;
    private string? _selectedRoomId;
    private string? _selectedAdjacentDirection;

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public WorldMapPanel() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the Interactive Map panel with injected Obsidian Glass theme service.</summary>
    public WorldMapPanel(IObsidianGlassTheme theme)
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

        // Frosted Pane Header with zoom controls
        var headerRow = _theme.CreatePaneHeader("INTERACTIVE MAP", out _, null, ObsidianSpecularAccent.Cyan);
        vbox.AddChild(headerRow);

        var zoomOutBtn = CreateMiniButton("−", "Zoom out map");
        zoomOutBtn.Pressed += () => _canvas.AdjustZoom(-ZoomStep);
        headerRow.AddChild(zoomOutBtn);

        var zoomInBtn = CreateMiniButton("+", "Zoom in map");
        zoomInBtn.Pressed += () => _canvas.AdjustZoom(ZoomStep);
        headerRow.AddChild(zoomInBtn);

        // Compact legend strip
        var legendRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        legendRow.AddThemeConstantOverride("separation", 10);
        vbox.AddChild(legendRow);

        AddLegendChip(legendRow, ObsidianGlassTokens.AccentCyan, "You");
        AddLegendChip(legendRow, ObsidianGlassTokens.AccentEmerald, "Shop");
        AddLegendChip(legendRow, ObsidianGlassTokens.AccentRose, "Hostile");
        AddLegendChip(legendRow, ObsidianGlassTokens.AccentViolet, "Stairs");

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

        // Selected Room Detail Footer + Step/Nav action
        var footerCard = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        footerCard.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(
            focused: false,
            cornerRadius: DetailFooterCornerRadiusPx,
            padH: 8,
            padV: 5));
        vbox.AddChild(footerCard);

        var footerRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        footerRow.AddThemeConstantOverride("separation", 6);
        footerCard.AddChild(footerRow);

        var footerTextCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        footerTextCol.AddThemeConstantOverride("separation", 1);
        footerRow.AddChild(footerTextCol);

        _roomNameLabel = new Label
        {
            Text = "Waiting for world...",
            ClipText = true,
        };
        _roomNameLabel.AddThemeFontSizeOverride("font_size", 11);
        _roomNameLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        footerTextCol.AddChild(_roomNameLabel);

        _roomMetaLabel = new Label
        {
            Text = "Click any room node to inspect",
            ClipText = true,
        };
        _roomMetaLabel.AddThemeFontSizeOverride("font_size", 10);
        _roomMetaLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        footerTextCol.AddChild(_roomMetaLabel);

        _stepButton = new Button
        {
            Text = "Step",
            Visible = false,
            CustomMinimumSize = new Vector2(54, 24),
        };
        _stepButton.AddThemeFontSizeOverride("font_size", 11);
        _theme.StyleButton(_stepButton, primary: true);
        _stepButton.Pressed += OnStepButtonPressed;
        footerRow.AddChild(_stepButton);
    }

    /// <summary>Updates the map canvas and footer when a new world snapshot arrives from the server.</summary>
    public void UpdateSnapshot(WorldSnapshotPayload snapshot)
    {
        _snapshot = snapshot;
        _selectedRoomId = snapshot.CurrentRoomId;
        _canvas.SetSnapshot(snapshot, _selectedRoomId);
        RefreshDetailFooter(snapshot.CurrentRoomId);
    }

    private void OnCanvasRoomSelected(string roomId)
    {
        if (_snapshot is null) return;
        _selectedRoomId = roomId;
        _canvas.SetSelectedRoom(roomId);
        RefreshDetailFooter(roomId);
    }

    private void OnStepButtonPressed()
    {
        if (!string.IsNullOrEmpty(_selectedAdjacentDirection))
        {
            AdjacentExitClicked?.Invoke(_selectedAdjacentDirection);
        }
    }

    private void RefreshDetailFooter(string roomId)
    {
        if (_snapshot is null) return;
        var room = _snapshot.VisibleRooms.FirstOrDefault(r => r.RoomId.Equals(roomId, StringComparison.OrdinalIgnoreCase));
        if (room is null) return;

        bool isCurrent = room.RoomId.Equals(_snapshot.CurrentRoomId, StringComparison.OrdinalIgnoreCase);
        _roomNameLabel.Text = isCurrent ? $"{room.Name} (Current)" : room.Name;

        int exitCount = room.Exits.Count(e => !e.IsHidden || e.IsRevealed);
        string shopTag = room.ShopId > 0 ? " • Shop" : "";
        string hostileTag = room.Entities.Any(e => e.Hostile) ? " • Hostile" : "";
        _roomMetaLabel.Text = $"Map {room.MapNumber} [{room.RoomId}] • {exitCount} exits{shopTag}{hostileTag}";

        // Determine if selected room is directly reachable via an exit from current room
        _selectedAdjacentDirection = null;
        if (!isCurrent)
        {
            var currentRoom = _snapshot.VisibleRooms.FirstOrDefault(r =>
                r.RoomId.Equals(_snapshot.CurrentRoomId, StringComparison.OrdinalIgnoreCase));
            var directExit = currentRoom?.Exits.FirstOrDefault(e =>
                (!e.IsHidden || e.IsRevealed) &&
                e.TargetRoomId.Equals(room.RoomId, StringComparison.OrdinalIgnoreCase));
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

    private static void AddLegendChip(HBoxContainer row, Color dotColor, string caption)
    {
        var chip = new HBoxContainer();
        chip.AddThemeConstantOverride("separation", 4);

        var dot = new ColorRect
        {
            CustomMinimumSize = new Vector2(6, 6),
            SizeFlagsVertical = SizeFlags.ShrinkCenter,
            Color = dotColor,
        };
        chip.AddChild(dot);

        var lbl = new Label { Text = caption };
        lbl.AddThemeFontSizeOverride("font_size", 10);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        chip.AddChild(lbl);

        row.AddChild(chip);
    }

    private partial class MapCanvas : Control
    {
        public event Action<string>? RoomSelected;

        private WorldSnapshotPayload? _snapshot;
        private string? _selectedRoomId;
        private string? _hoveredRoomId;
        private float _zoomScale = 1.0f;
        private readonly Dictionary<string, Rect2> _nodeHitRects = new(StringComparer.OrdinalIgnoreCase);

        public void SetSnapshot(WorldSnapshotPayload snapshot, string? selectedRoomId)
        {
            _snapshot = snapshot;
            _selectedRoomId = selectedRoomId;
            QueueRedraw();
        }

        public void SetSelectedRoom(string roomId)
        {
            _selectedRoomId = roomId;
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
                string? hit = HitTestRoom(motion.Position);
                if (!string.Equals(hit, _hoveredRoomId, StringComparison.OrdinalIgnoreCase))
                {
                    _hoveredRoomId = hit;
                    MouseDefaultCursorShape = hit is not null ? CursorShape.PointingHand : CursorShape.Arrow;
                    QueueRedraw();
                }
            }
            else if (@event is InputEventMouseButton btn && btn.Pressed)
            {
                if (btn.ButtonIndex == MouseButton.Left)
                {
                    string? hit = HitTestRoom(btn.Position);
                    if (hit is not null)
                    {
                        RoomSelected?.Invoke(hit);
                    }
                }
                else if (btn.ButtonIndex == MouseButton.WheelUp)
                {
                    AdjustZoom(ZoomStep * 0.5f);
                }
                else if (btn.ButtonIndex == MouseButton.WheelDown)
                {
                    AdjustZoom(-ZoomStep * 0.5f);
                }
            }
        }

        private string? HitTestRoom(Vector2 localPos)
        {
            foreach (var (roomId, rect) in _nodeHitRects)
            {
                if (rect.Grow(3f).HasPoint(localPos))
                {
                    return roomId;
                }
            }
            return null;
        }

        public override void _Draw()
        {
            _nodeHitRects.Clear();
            var rect = new Rect2(Vector2.Zero, Size);
            DrawRect(rect, ObsidianGlassTokens.InputBg);

            // Subtle Obsidian Glass cartographic grid lines
            var gridColor = new Color(0.490f, 0.827f, 0.988f, 0.08f);
            float baseCell = Math.Clamp(MathF.Min(Size.X, Size.Y) / 8.2f, 20f, 38f);
            float cell = baseCell * _zoomScale;
            var center = Size * 0.5f;

            for (int gx = -6; gx <= 6; gx++)
            {
                float x = center.X + gx * cell;
                DrawLine(new Vector2(x, 0), new Vector2(x, Size.Y), gridColor, 1f);
            }
            for (int gy = -6; gy <= 6; gy++)
            {
                float y = center.Y + gy * cell;
                DrawLine(new Vector2(0, y), new Vector2(Size.X, y), gridColor, 1f);
            }

            if (_snapshot is null || _snapshot.VisibleRooms.Count == 0) return;

            var planeRooms = _snapshot.VisibleRooms.Where(r => r.RelY == 0).ToList();
            var posByRoomId = new Dictionary<string, Vector2>(StringComparer.OrdinalIgnoreCase);
            foreach (var r in planeRooms)
            {
                posByRoomId[r.RoomId] = center + new Vector2(r.RelX * cell, r.RelZ * cell);
            }

            // 1. Draw exit corridors
            foreach (var r in planeRooms)
            {
                var p1 = posByRoomId[r.RoomId];
                foreach (var ex in r.Exits)
                {
                    if (ex.Direction is "U" or "D") continue;
                    if (posByRoomId.TryGetValue(ex.TargetRoomId, out var p2))
                    {
                        var lineColor = ex.IsDoor
                            ? new Color(0.961f, 0.620f, 0.043f, 0.85f)
                            : new Color(0.392f, 0.455f, 0.545f, 0.80f);
                        DrawLine(p1, p2, lineColor, 2.2f, antialiased: true);
                    }
                    else
                    {
                        var dirVec = Dir2D(ex.Direction);
                        if (dirVec != Vector2.Zero)
                        {
                            DrawLine(p1, p1 + dirVec * (cell * 0.44f), new Color(0.392f, 0.455f, 0.545f, 0.45f), 1.5f, antialiased: true);
                        }
                    }
                }
            }

            // 2. Draw interactive room nodes
            float nodeSize = Math.Clamp(cell * 0.56f, 12f, 24f);
            float half = nodeSize * 0.5f;

            foreach (var r in planeRooms)
            {
                var p = posByRoomId[r.RoomId];
                bool isCurrent = r.RoomId.Equals(_snapshot.CurrentRoomId, StringComparison.OrdinalIgnoreCase);
                bool isSelected = !string.IsNullOrEmpty(_selectedRoomId) &&
                                  r.RoomId.Equals(_selectedRoomId, StringComparison.OrdinalIgnoreCase);
                bool isHovered = !string.IsNullOrEmpty(_hoveredRoomId) &&
                                 r.RoomId.Equals(_hoveredRoomId, StringComparison.OrdinalIgnoreCase);

                var fill = BiomeMapColor(r.Biome);
                var nodeRect = new Rect2(p.X - half, p.Y - half, nodeSize, nodeSize);
                _nodeHitRects[r.RoomId] = nodeRect;

                // Subtle glow ring behind current or selected room
                if (isCurrent)
                {
                    DrawRect(nodeRect.Grow(2.5f), new Color(0.220f, 0.741f, 0.973f, 0.25f), filled: true);
                }

                DrawRect(nodeRect, isCurrent || isHovered ? fill.Lightened(0.24f) : fill, filled: true);

                Color borderColor = isCurrent
                    ? ObsidianGlassTokens.AccentCyan
                    : isSelected
                        ? ObsidianGlassTokens.AccentAmber
                        : isHovered
                            ? ObsidianGlassTokens.TextMain
                            : new Color(0.490f, 0.827f, 0.988f, 0.35f);

                DrawRect(nodeRect, borderColor, filled: false, width: (isCurrent || isSelected) ? 2.2f : 1.2f);

                // Current room cyan beacon dot
                if (isCurrent)
                {
                    DrawCircle(p, nodeSize * 0.24f, ObsidianGlassTokens.AccentCyan);
                }

                // Hostile monster pip (top-right)
                if (r.Entities.Any(e => e.Hostile))
                {
                    DrawCircle(new Vector2(p.X + half - 2f, p.Y - half + 2f), 3.0f, ObsidianGlassTokens.AccentRose);
                }

                // Shop pip (bottom-left)
                if (r.ShopId > 0)
                {
                    DrawCircle(new Vector2(p.X - half + 2f, p.Y + half - 2f), 2.8f, ObsidianGlassTokens.AccentEmerald);
                }

                // Up / Down stair indicators
                if (r.Exits.Any(e => e.Direction == "U"))
                {
                    DrawCircle(new Vector2(p.X - half + 2f, p.Y - half + 2f), 2.5f, ObsidianGlassTokens.AccentCyan);
                }
                if (r.Exits.Any(e => e.Direction == "D"))
                {
                    DrawCircle(new Vector2(p.X + half - 2f, p.Y + half - 2f), 2.5f, ObsidianGlassTokens.AccentViolet);
                }
            }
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
