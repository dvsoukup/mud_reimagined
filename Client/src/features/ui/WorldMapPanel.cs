using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Top-right pane on the right side of the game window.
/// Renders a live graphical 2D node-and-edge world map centered on the player's current room,
/// showing connected rooms, exits, biome colors, hostile indicators, shops, and up/down levels.
/// </summary>
public partial class WorldMapPanel : PanelContainer
{
    private MapCanvas _canvas = null!;
    private Label _footerLabel = null!;

    public override void _Ready()
    {
        var panelStyle = new StyleBoxFlat
        {
            BgColor = new Color(0.045f, 0.062f, 0.092f, 0.98f),
            BorderColor = new Color(0.22f, 0.30f, 0.42f, 0.9f),
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            ContentMarginLeft = 8,
            ContentMarginRight = 8,
            ContentMarginTop = 6,
            ContentMarginBottom = 6,
        };
        AddThemeStyleboxOverride("panel", panelStyle);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill, SizeFlagsVertical = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 4);
        AddChild(vbox);

        var header = new Label { Text = "WORLD MAP" };
        header.AddThemeFontSizeOverride("font_size", 11);
        header.AddThemeColorOverride("font_color", new Color(0.58f, 0.68f, 0.80f));
        vbox.AddChild(header);

        _canvas = new MapCanvas
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            ClipContents = true,
        };
        vbox.AddChild(_canvas);

        _footerLabel = new Label { Text = "Map 1 • Waiting for world..." };
        _footerLabel.AddThemeFontSizeOverride("font_size", 11);
        _footerLabel.AddThemeColorOverride("font_color", new Color(0.72f, 0.80f, 0.90f));
        vbox.AddChild(_footerLabel);
    }

    public void UpdateSnapshot(WorldSnapshotPayload snapshot)
    {
        _canvas.SetSnapshot(snapshot);
        var cur = snapshot.VisibleRooms.FirstOrDefault(r => r.RoomId == snapshot.CurrentRoomId);
        if (cur is not null)
        {
            _footerLabel.Text = $"Map {cur.MapNumber} • [{cur.RoomId}] {cur.Name}";
        }
    }

    private partial class MapCanvas : Control
    {
        private WorldSnapshotPayload? _snapshot;

        public void SetSnapshot(WorldSnapshotPayload snapshot)
        {
            _snapshot = snapshot;
            QueueRedraw();
        }

        public override void _Draw()
        {
            var rect = new Rect2(Vector2.Zero, Size);
            DrawRect(rect, new Color(0.03f, 0.045f, 0.07f, 1.0f));

            // Subtle cartographic grid lines
            var gridColor = new Color(0.12f, 0.17f, 0.25f, 0.35f);
            float cell = MathF.Min(Size.X, Size.Y) / 9.2f;
            cell = Math.Clamp(cell, 20f, 38f);
            var center = Size * 0.5f;

            for (int gx = -5; gx <= 5; gx++)
            {
                float x = center.X + gx * cell;
                DrawLine(new Vector2(x, 0), new Vector2(x, Size.Y), gridColor, 1f);
            }
            for (int gy = -5; gy <= 5; gy++)
            {
                float y = center.Y + gy * cell;
                DrawLine(new Vector2(0, y), new Vector2(Size.X, y), gridColor, 1f);
            }

            if (_snapshot is null || _snapshot.VisibleRooms.Count == 0) return;

            // Render same-elevation rooms (relY == 0) cleanly on the 2D plane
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
                            ? new Color(0.92f, 0.72f, 0.30f, 0.85f)
                            : new Color(0.38f, 0.52f, 0.68f, 0.75f);
                        DrawLine(p1, p2, lineColor, 2.2f, antialiased: true);
                    }
                    else
                    {
                        // Short stub showing unexplored/off-grid exit direction
                        var dirVec = Dir2D(ex.Direction);
                        if (dirVec != Vector2.Zero)
                        {
                            DrawLine(p1, p1 + dirVec * (cell * 0.45f), new Color(0.30f, 0.40f, 0.52f, 0.5f), 1.5f, antialiased: true);
                        }
                    }
                }
            }

            // 2. Draw room squares
            float nodeSize = Math.Clamp(cell * 0.54f, 11f, 20f);
            float half = nodeSize * 0.5f;

            foreach (var r in planeRooms)
            {
                var p = posByRoomId[r.RoomId];
                bool isCurrent = r.RoomId.Equals(_snapshot.CurrentRoomId, StringComparison.OrdinalIgnoreCase);
                var fill = BiomeMapColor(r.Biome);
                var nodeRect = new Rect2(p.X - half, p.Y - half, nodeSize, nodeSize);

                DrawRect(nodeRect, isCurrent ? fill.Lightened(0.28f) : fill, filled: true);
                DrawRect(
                    nodeRect,
                    isCurrent ? new Color(1.0f, 0.88f, 0.36f, 1.0f) : new Color(0.55f, 0.66f, 0.78f, 0.8f),
                    filled: false,
                    width: isCurrent ? 2.5f : 1.2f
                );

                // Current room glowing player marker
                if (isCurrent)
                {
                    DrawCircle(p, nodeSize * 0.24f, new Color(1.0f, 0.94f, 0.55f, 1.0f));
                }

                // Hostile monster pip (top-right corner)
                if (r.Entities.Any(e => e.Hostile))
                {
                    DrawCircle(new Vector2(p.X + half - 2f, p.Y - half + 2f), 3.0f, new Color(0.96f, 0.28f, 0.34f));
                }

                // Shop pip (bottom-left corner)
                if (r.ShopId > 0)
                {
                    DrawCircle(new Vector2(p.X - half + 2f, p.Y + half - 2f), 2.8f, new Color(0.98f, 0.80f, 0.22f));
                }

                // Up / Down stair indicators
                bool hasUp = r.Exits.Any(e => e.Direction == "U");
                bool hasDown = r.Exits.Any(e => e.Direction == "D");
                if (hasUp)
                {
                    DrawCircle(new Vector2(p.X - half + 2f, p.Y - half + 2f), 2.5f, new Color(0.35f, 0.85f, 1.0f));
                }
                if (hasDown)
                {
                    DrawCircle(new Vector2(p.X + half - 2f, p.Y + half - 2f), 2.5f, new Color(0.68f, 0.45f, 0.98f));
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
            "silvermere" or "newhaven" or "town" => new Color(0.38f, 0.44f, 0.54f),
            "shadowmere" => new Color(0.28f, 0.26f, 0.38f),
            "darkwood" or "jungle" => new Color(0.18f, 0.44f, 0.26f),
            "road" => new Color(0.48f, 0.40f, 0.28f),
            "river" or "ocean" => new Color(0.16f, 0.42f, 0.64f),
            "desert" or "beach" => new Color(0.66f, 0.56f, 0.30f),
            "tundra" => new Color(0.56f, 0.70f, 0.80f),
            "mountain" => new Color(0.44f, 0.42f, 0.40f),
            "swamp" => new Color(0.24f, 0.38f, 0.28f),
            "volcanic" => new Color(0.60f, 0.22f, 0.16f),
            "blue_tower" or "planar" => new Color(0.26f, 0.40f, 0.72f),
            "temple" => new Color(0.56f, 0.46f, 0.34f),
            "sewer" => new Color(0.22f, 0.36f, 0.32f),
            "graveyard" => new Color(0.30f, 0.34f, 0.40f),
            _ => new Color(0.28f, 0.32f, 0.38f),
        };
    }
}
