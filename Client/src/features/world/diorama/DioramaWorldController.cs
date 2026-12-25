using Godot;
using Microsoft.Extensions.DependencyInjection;
using MudReimagined.Features.World.Navigation;
using MudReimagined.Protocol;
using MudReimagined.Shared.DI;
using MudReimagined.Shared.Network;
using System.Collections.Concurrent;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Approach A 2.5D Painterly Diorama Controller — streams all 55,808 rooms across Maps 1–17
/// live from the Kotlin server via Protobuf over WebSocket.
/// </summary>
public partial class DioramaWorldController : Node3D
{
    [Export]
    public string ServerWebSocketUrl { get; set; } = "ws://localhost:8080/ws";

    private const float AvatarGroundY = 0.05f;
    private const string DefaultStartRoomId = "1/1382"; // Silvermere East Gate

    // 4-way 90-degree isometric diorama orbit angles (default 32° three-quarter angle like Example 1!)
    private static readonly float[] OrbitYawsDeg = { 32f, 122f, -148f, -58f };
    private static readonly string[] CardinalDirs = { "N", "E", "S", "W" };

    // DI services
    private ServiceProvider? _services;
    private IWebSocketClient _webSocket = null!;
    private IWorldNavigationClient _navClient = null!;
    private IArtAssetRegistry _art = null!;
    private DioramaRoomRenderer _renderer = null!;

    // Thread-safe queues for WebSocket callbacks -> Godot main thread
    private readonly ConcurrentQueue<WorldSnapshotPayload> _snapshotQueue = new();
    private readonly ConcurrentQueue<MoveDeniedPayload> _deniedQueue = new();
    private readonly ConcurrentQueue<SearchRoomsResponse> _searchQueue = new();
    private readonly ConcurrentQueue<string> _statusQueue = new();

    // Scene nodes
    private Node3D _worldRoot = null!;
    private Camera3D _camera = null!;
    private AnimatedEntityCutout _playerAvatar = null!;
    private OmniLight3D _playerLantern = null!;
    private WorldEnvironment _worldEnv = null!;
    private DirectionalLight3D _sunLight = null!;

    // HUD
    private Label _roomTitleLabel = null!;
    private Label _roomMetaLabel = null!;
    private Label _pitchBadge = null!;
    private RichTextLabel _mudLog = null!;
    private HBoxContainer _exitsBar = null!;
    private HBoxContainer _searchResultsBar = null!;
    private LineEdit _jumpInput = null!;
    private DioramaCompassControl _compass = null!;

    // Navigation & 3/4 Diorama Camera state
    private WorldSnapshotPayload? _currentSnapshot;
    private RoomNodeProto? _currentRoom;
    private WorldSnapshotPayload? _pendingSnapshotAfterGlide;
    private bool _moveInFlight;

    private int _orbitIndex = 0; // 0 = classic North-up 3/4 isometric angle
    private float _currentOrbitRad;
    private float _cameraZoomDist = 27.5f;
    private float _targetZoomDist = 27.5f;
    private const float DioramaElevationDeg = 37f;

    private Vector3 _playerPos = new(0, AvatarGroundY, 0);
    private Vector3 _glideFrom = new(0, AvatarGroundY, 0);
    private Vector3 _glideTo = new(0, AvatarGroundY, 0);
    private float _glideProgress = 1f;
    private string? _glideTargetRoomId;
    private HashSet<string> _glideFromAdjIds = new(StringComparer.OrdinalIgnoreCase);
    private HashSet<string> _glideToAdjIds = new(StringComparer.OrdinalIgnoreCase);

    private bool _isDragging;
    private Vector2 _dragAccum;
    private float _time;

    public override void _Ready()
    {
        _services = ServiceCompositionRoot.Build();
        _webSocket = _services.GetRequiredService<IWebSocketClient>();
        _navClient = _services.GetRequiredService<IWorldNavigationClient>();
        _art = _services.GetRequiredService<IArtAssetRegistry>();
        _renderer = new DioramaRoomRenderer(_art);

        PreloadArt();
        BuildEnvironmentAndRig();
        BuildHud();

        _currentOrbitRad = Mathf.DegToRad(OrbitYawsDeg[_orbitIndex]);

        _navClient.SnapshotReceived += snapshot => _snapshotQueue.Enqueue(snapshot);
        _navClient.MoveDenied += denied => _deniedQueue.Enqueue(denied);
        _navClient.SearchResultsReceived += res => _searchQueue.Enqueue(res);
        _webSocket.Disconnected += reason => _statusQueue.Enqueue($"[color=#f87171]Disconnected: {reason}[/color]");

        _ = ConnectAndEnterWorldAsync();
    }

    private void PreloadArt()
    {
        _art.Preload(
            (ArtCategory.Terrain, "ground_floor"),
            (ArtCategory.Terrain, "ground_floor_normal"),
            (ArtCategory.Terrain, "dirt_trail"),
            (ArtCategory.Terrain, "dirt_trail_normal"),
            (ArtCategory.Terrain, "diorama_earth_edge"),
            (ArtCategory.Environment, "oak_1"),
            (ArtCategory.Environment, "undergrowth"),
            (ArtCategory.Environment, "grass_tuft"),
            (ArtCategory.Environment, "ground_mist"),
            (ArtCategory.Environment, "god_ray"),
            (ArtCategory.Landmarks, "silvermere_gate"),
            (ArtCategory.Landmarks, "ruin_arch"),
            (ArtCategory.Landmarks, "blue_tower"),
            (ArtCategory.Monsters, "shadow_wolf"),
            (ArtCategory.Monsters, "orc_rogue"),
            (ArtCategory.Npcs, "player_hero")
        );
    }

    private async Task ConnectAndEnterWorldAsync()
    {
        for (int attempt = 1; attempt <= 6; attempt++)
        {
            try
            {
                _statusQueue.Enqueue($"[color=#94a3b8]Connecting to {ServerWebSocketUrl} (attempt {attempt})...[/color]");
                await _webSocket.ConnectAsync(new Uri(ServerWebSocketUrl));
                _statusQueue.Enqueue("[color=#4ade80]Connected! Streaming 55,808-room world...[/color]");
                await _navClient.EnterWorldAsync(DefaultStartRoomId);
                return;
            }
            catch (Exception ex)
            {
                _statusQueue.Enqueue($"[color=#fbbf24]Server not ready ({ex.Message}); retrying...[/color]");
                await Task.Delay(1500);
            }
        }
        _statusQueue.Enqueue("[color=#f87171]Could not connect to server at ws://localhost:8080/ws. Start the server and relaunch.[/color]");
    }

    private void BuildEnvironmentAndRig()
    {
        _worldRoot = new Node3D { Name = "StreamedWorldRoot" };
        AddChild(_worldRoot);

        var env = new Godot.Environment
        {
            // Dark moody slate diorama void backdrop (matches Example 1 floating cutaway tiles!)
            BackgroundMode = Godot.Environment.BGMode.Color,
            BackgroundColor = new Color(0.055f, 0.08f, 0.115f),
            AmbientLightSource = Godot.Environment.AmbientSource.Color,
            AmbientLightColor = new Color(0.56f, 0.68f, 0.78f),
            AmbientLightEnergy = 0.88f,
            FogEnabled = true,
            FogMode = Godot.Environment.FogModeEnum.Exponential,
            FogLightColor = new Color(0.065f, 0.095f, 0.135f),
            FogDensity = 0.0085f,
            GlowEnabled = true,
            GlowIntensity = 0.52f,
            GlowBloom = 0.16f,
            TonemapMode = Godot.Environment.ToneMapper.Aces,
            TonemapExposure = 1.1f,
        };
        _worldEnv = new WorldEnvironment { Environment = env };
        AddChild(_worldEnv);

        _sunLight = new DirectionalLight3D
        {
            LightColor = new Color(0.98f, 0.88f, 0.72f),
            LightEnergy = 1.25f,
            RotationDegrees = new Vector3(-52, 32, 0),
        };
        AddChild(_sunLight);

        // Telephoto-style 3/4 isometric diorama camera (Fov 36° gives crisp tabletop diorama proportions!)
        _camera = new Camera3D { Fov = 36f, Near = 0.2f, Far = 260f };
        AddChild(_camera);
        _camera.MakeCurrent();

        // Visible animated Player Adventurer cutout standing on the current diorama tile!
        var heroTex = _art.TryGet(ArtCategory.Npcs, "player_hero") ?? _art.Get(ArtCategory.Monsters, "orc_rogue");
        _playerAvatar = new AnimatedEntityCutout
        {
            RoomId = DefaultStartRoomId,
            EntityName = "You",
            Hostile = false,
            Position = _playerPos,
        };
        _playerAvatar.Setup(heroTex, heightMeters: 2.65f, flipH: false, seed: 1);
        AddChild(_playerAvatar);

        _playerLantern = new OmniLight3D
        {
            LightColor = new Color(1.0f, 0.82f, 0.48f),
            LightEnergy = 2.4f,
            OmniRange = 16.0f,
        };
        AddChild(_playerLantern);
    }

    private void BuildHud()
    {
        var canvas = new CanvasLayer();
        AddChild(canvas);

        var root = new Control { AnchorRight = 1, AnchorBottom = 1, MouseFilter = Control.MouseFilterEnum.Ignore };
        canvas.AddChild(root);

        // Top Bar: Room Title + Landmark Jumps + Search/Jump input
        var topPanel = new PanelContainer { AnchorRight = 1, OffsetLeft = 14, OffsetTop = 12, OffsetRight = -14, OffsetBottom = 112 };
        var topVBox = new VBoxContainer();
        topVBox.AddThemeConstantOverride("separation", 6);
        topPanel.AddChild(topVBox);

        var row1 = new HBoxContainer();
        row1.AddThemeConstantOverride("separation", 10);
        topVBox.AddChild(row1);

        var titleCol = new VBoxContainer { SizeFlagsHorizontal = Control.SizeFlags.ExpandFill };
        _roomTitleLabel = new Label { Text = "Connecting to World Server..." };
        _roomTitleLabel.AddThemeFontSizeOverride("font_size", 18);
        _roomTitleLabel.AddThemeColorOverride("font_color", new Color(0.94f, 0.8f, 0.46f));
        titleCol.AddChild(_roomTitleLabel);

        _roomMetaLabel = new Label { Text = "2.5D Painterly World • Streaming 55,808 Rooms" };
        _roomMetaLabel.AddThemeFontSizeOverride("font_size", 12);
        _roomMetaLabel.AddThemeColorOverride("font_color", new Color(0.65f, 0.74f, 0.84f));
        titleCol.AddChild(_roomMetaLabel);
        row1.AddChild(titleCol);

        // Room ID / Keyword Search & Teleport
        _jumpInput = new LineEdit
        {
            PlaceholderText = "Room ID (e.g. 14/1) or search (desert, pyramid...)",
            CustomMinimumSize = new Vector2(280, 0),
        };
        _jumpInput.TextSubmitted += OnJumpOrSearchSubmitted;
        row1.AddChild(_jumpInput);

        var goBtn = new Button { Text = "Go / Search" };
        goBtn.Pressed += () => OnJumpOrSearchSubmitted(_jumpInput.Text);
        row1.AddChild(goBtn);

        // Row 2: Iconic Landmarks across Maps 1–17
        var row2 = new HBoxContainer();
        row2.AddThemeConstantOverride("separation", 6);
        topVBox.AddChild(row2);

        var landmarks = new (string Label, string RoomId)[]
        {
            ("Silvermere Gate", "1/1382"),
            ("Forest Entry", "1/1396"),
            ("Blue Tower", "1/2327"),
            ("Newhaven", "1/2140"),
            ("Shadowmere", "5/1"),
            ("Desert", "12/1"),
            ("Temple", "13/1"),
            ("Albion", "14/1"),
            ("Jungle", "16/1"),
            ("Sewers", "9/1"),
        };
        foreach (var (lbl, roomId) in landmarks)
        {
            var btn = new Button { Text = lbl };
            string targetId = roomId;
            btn.Pressed += () => RequestTeleport(targetId);
            row2.AddChild(btn);
        }

        root.AddChild(topPanel);

        // Dynamic search results strip (appears beneath top bar when searching by keyword)
        _searchResultsBar = new HBoxContainer
        {
            AnchorRight = 1,
            OffsetLeft = 14,
            OffsetTop = 118,
            OffsetRight = -124,
            OffsetBottom = 148,
            Visible = false,
        };
        _searchResultsBar.AddThemeConstantOverride("separation", 6);
        root.AddChild(_searchResultsBar);

        // 3D North Compass
        _compass = new DioramaCompassControl
        {
            AnchorLeft = 1, AnchorRight = 1,
            OffsetLeft = -108, OffsetTop = 122, OffsetRight = -16, OffsetBottom = 222,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        root.AddChild(_compass);

        _pitchBadge = new Label
        {
            AnchorLeft = 1, AnchorRight = 1,
            OffsetLeft = -310, OffsetTop = 228, OffsetRight = -16, OffsetBottom = 276,
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        _pitchBadge.AddThemeFontSizeOverride("font_size", 12);
        _pitchBadge.AddThemeColorOverride("font_color", new Color(0.86f, 0.9f, 0.96f));
        root.AddChild(_pitchBadge);

        // Bottom Panel: Exits + MUD Log
        var bottomPanel = new PanelContainer { AnchorTop = 1, AnchorRight = 1, AnchorBottom = 1, OffsetLeft = 14, OffsetTop = -176, OffsetRight = -14, OffsetBottom = -12 };
        var bottomCol = new VBoxContainer();
        bottomCol.AddThemeConstantOverride("separation", 6);
        bottomPanel.AddChild(bottomCol);

        _exitsBar = new HBoxContainer();
        _exitsBar.AddThemeConstantOverride("separation", 8);
        bottomCol.AddChild(_exitsBar);

        _mudLog = new RichTextLabel { BbcodeEnabled = true, ScrollFollowing = true, SizeFlagsVertical = Control.SizeFlags.ExpandFill, CustomMinimumSize = new Vector2(0, 104) };
        bottomCol.AddChild(_mudLog);
        root.AddChild(bottomPanel);
    }

    private void OnJumpOrSearchSubmitted(string rawText)
    {
        _jumpInput.ReleaseFocus();
        string q = rawText.Trim();
        if (string.IsNullOrEmpty(q)) return;

        // Direct Room ID jump if formatted like "map/room" (e.g. 14/1)
        if (q.Contains('/') && q.Split('/').Length == 2 &&
            int.TryParse(q.Split('/')[0], out _) && int.TryParse(q.Split('/')[1], out _))
        {
            _searchResultsBar.Visible = false;
            RequestTeleport(q);
            return;
        }

        _ = _navClient.SearchRoomsAsync(q, maxResults: 8);
    }

    private void RequestTeleport(string roomId)
    {
        if (!_webSocket.IsConnected) return;
        _glideProgress = 1f;
        _pendingSnapshotAfterGlide = null;
        _moveInFlight = true;
        _ = _navClient.EnterWorldAsync(roomId);
    }

    private void TryStep(string dir, bool silentIfNoExit = false)
    {
        if (_currentRoom is null || _glideProgress < 1f || _moveInFlight || !_webSocket.IsConnected) return;

        var exit = _currentRoom.Exits.FirstOrDefault(e => e.Direction.Equals(dir, StringComparison.OrdinalIgnoreCase));
        if (exit is null)
        {
            if (!silentIfNoExit)
                _mudLog.AppendText($"[color=#94a3b8]There is no path leading {dir}.[/color]\n");
            return;
        }

        // Start smooth walk glide across the diorama bridge AND begin painting incoming depth-2 rooms immediately!
        _glideFrom = _playerPos;
        _glideTo = new Vector3(0, AvatarGroundY, 0) + DioramaRoomRenderer.DirectionStep(dir);
        _glideProgress = 0f;
        _glideTargetRoomId = exit.TargetRoomId;
        _glideFromAdjIds = new HashSet<string>(_currentRoom.Exits.Select(e => e.TargetRoomId), StringComparer.OrdinalIgnoreCase);
        _glideToAdjIds = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var destRoom = _currentSnapshot?.VisibleRooms.FirstOrDefault(r => r.RoomId.Equals(exit.TargetRoomId, StringComparison.OrdinalIgnoreCase));
        if (destRoom is not null)
        {
            foreach (var ex in destRoom.Exits) _glideToAdjIds.Add(ex.TargetRoomId);
        }

        _pendingSnapshotAfterGlide = null;
        _moveInFlight = true;

        _ = _navClient.MoveAsync(dir);
    }

    private void ApplySnapshot(WorldSnapshotPayload snapshot)
    {
        var center = snapshot.VisibleRooms.FirstOrDefault(r => r.RoomId == snapshot.CurrentRoomId)
                     ?? snapshot.VisibleRooms.FirstOrDefault();
        if (center is null) return;

        _currentSnapshot = snapshot;
        _currentRoom = center;
        _moveInFlight = false;

        // Re-center hero avatar cleanly at (0, AvatarGroundY, 0) for the new centered diorama window
        _playerPos = new Vector3(0, AvatarGroundY, 0);
        _glideProgress = 1f;

        _renderer.RenderSnapshot(_worldRoot, snapshot, center);
        ApplyBiomeMood(center);
        UpdateHudForRoom(snapshot, center);
    }

    private void UpdateHudForRoom(WorldSnapshotPayload snapshot, RoomNodeProto room)
    {
        var profile = BiomeVisualProfile.ForBiome(room.Biome);
        _roomTitleLabel.Text = $"{room.Name}  [{room.RoomId}]";
        string lightNote = room.Light < 0 ? $"Dark ({room.Light})" : "Lit";
        string shopNote = room.ShopId > 0 ? $" • Shop #{room.ShopId}" : "";
        _roomMetaLabel.Text = $"Map {room.MapNumber} • {profile.DisplayName} ({room.Biome}) • {lightNote}{shopNote} • {snapshot.VisibleRooms.Count} streamed / {snapshot.TotalWorldRooms:N0} world rooms";

        foreach (Node child in _exitsBar.GetChildren()) child.QueueFree();
        var lbl = new Label { Text = "Exits:" };
        lbl.AddThemeColorOverride("font_color", new Color(0.75f, 0.8f, 0.88f));
        _exitsBar.AddChild(lbl);

        var roomLookup = snapshot.VisibleRooms.ToDictionary(r => r.RoomId, StringComparer.OrdinalIgnoreCase);
        foreach (var ex in room.Exits)
        {
            string destName = roomLookup.TryGetValue(ex.TargetRoomId, out var target)
                ? target.Name
                : $"Room {ex.TargetRoomId}";
            if (ex.TargetMapNumber != room.MapNumber)
                destName = $"[Map {ex.TargetMapNumber}] {destName}";

            var btn = new Button { Text = $"{ex.Direction} → {destName}" };
            btn.AddThemeColorOverride("font_color", ex.Direction is "U" or "D"
                ? new Color(0.55f, 0.86f, 1.0f)
                : new Color(0.94f, 0.8f, 0.46f));
            string d = ex.Direction;
            btn.Pressed += () => TryStep(d);
            _exitsBar.AddChild(btn);
        }

        _mudLog.AppendText($"[color=#e2be6d][b]{room.Name}[/b][/color] [color=#94a3b8]({room.RoomId} • {profile.DisplayName})[/color]\n");

        // Announce monsters/NPCs in this room or 1-room-away shadow figures
        var adjIds = new HashSet<string>(room.Exits.Select(e => e.TargetRoomId), StringComparer.OrdinalIgnoreCase);
        foreach (var e in _renderer.Entities.Where(e => e.RoomId == room.RoomId))
        {
            if (e.Hostile)
                _mudLog.AppendText($"[color=#f87171]A {e.EntityName} lurks near the edge of the room![/color]\n");
            else
                _mudLog.AppendText($"[color=#60a5fa]{e.EntityName} stands nearby.[/color]\n");
        }
        int adjShadows = _renderer.Entities.Count(e => adjIds.Contains(e.RoomId));
        if (adjShadows > 0)
        {
            string plural = adjShadows == 1 ? "A dark shadowy figure stirs" : $"{adjShadows} dark shadowy figures stir";
            _mudLog.AppendText($"[color=#c4b5fd][i]{plural} in an adjacent room...[/i][/color]\n");
        }
    }

    private void ApplyBiomeMood(RoomNodeProto room)
    {
        var profile = BiomeVisualProfile.ForBiome(room.Biome);
        var env = _worldEnv.Environment;
        float darkFactor = room.Light < -100 ? 0.68f : room.Light < 0 ? 0.85f : 1.0f;

        // Keep dark atmospheric diorama backdrop tinted subtly by the current biome
        env.BackgroundColor = profile.SkyTop * 0.85f * darkFactor;
        env.FogLightColor = profile.FogColor * 0.75f * darkFactor;
        env.FogDensity = MathF.Min(0.011f, profile.FogDensity * 0.45f);
        env.AmbientLightEnergy = profile.AmbientEnergy * darkFactor;

        _sunLight.LightColor = profile.SunColor;
        _sunLight.LightEnergy = profile.SunEnergy * darkFactor;
        _playerLantern.LightEnergy = room.Light < 0 ? 3.2f : 2.3f;
    }

    private void RenderSearchResults(SearchRoomsResponse response)
    {
        foreach (Node child in _searchResultsBar.GetChildren()) child.QueueFree();

        if (response.Results.Count == 0)
        {
            _searchResultsBar.Visible = false;
            _mudLog.AppendText($"[color=#94a3b8]No rooms found matching '{response.Query}'.[/color]\n");
            return;
        }

        _searchResultsBar.Visible = true;
        var label = new Label { Text = $"Matches ({response.Results.Count}):" };
        label.AddThemeColorOverride("font_color", new Color(0.85f, 0.9f, 0.98f));
        _searchResultsBar.AddChild(label);

        foreach (var r in response.Results.Take(6))
        {
            var btn = new Button { Text = $"{r.Name} [{r.RoomId}]" };
            string targetId = r.RoomId;
            btn.Pressed += () =>
            {
                _searchResultsBar.Visible = false;
                RequestTeleport(targetId);
            };
            _searchResultsBar.AddChild(btn);
        }

        var closeBtn = new Button { Text = "✕" };
        closeBtn.Pressed += () => _searchResultsBar.Visible = false;
        _searchResultsBar.AddChild(closeBtn);
    }

    public override void _Input(InputEvent @event)
    {
        // Don't hijack keyboard when typing in the jump/search box
        if (_jumpInput is not null && _jumpInput.HasFocus())
        {
            if (@event is InputEventKey esc && esc.Pressed && esc.Keycode == Key.Escape)
            {
                _jumpInput.ReleaseFocus();
            }
            return;
        }

        if (@event is InputEventKey key && key.Pressed && !key.Echo)
        {
            switch (key.Keycode)
            {
                // Q/E: Rotate 3/4 diorama camera 90° around the current room
                case Key.Q: _orbitIndex = (_orbitIndex + 3) % 4; break;
                case Key.E: _orbitIndex = (_orbitIndex + 1) % 4; break;

                // WASD / Arrows: Cardinal movement aligned with current 3/4 diorama orientation
                case Key.W: case Key.Up:    TryStep(CardinalDirs[_orbitIndex], silentIfNoExit: true); break;
                case Key.D: case Key.Right: TryStep(CardinalDirs[(_orbitIndex + 1) % 4], silentIfNoExit: true); break;
                case Key.S: case Key.Down:  TryStep(CardinalDirs[(_orbitIndex + 2) % 4], silentIfNoExit: true); break;
                case Key.A: case Key.Left:  TryStep(CardinalDirs[(_orbitIndex + 3) % 4], silentIfNoExit: true); break;

                // Numpad / Diagonal shortcuts (or click exit buttons)
                case Key.Space:  TryStep("U", silentIfNoExit: false); break;
                case Key.Shift:  TryStep("D", silentIfNoExit: false); break;
            }
        }
        else if (@event is InputEventMouseButton mb)
        {
            if (mb.ButtonIndex == MouseButton.Right || mb.ButtonIndex == MouseButton.Middle)
            {
                _isDragging = mb.Pressed;
                _dragAccum = Vector2.Zero;
            }
            else if (mb.Pressed && mb.ButtonIndex == MouseButton.WheelUp)
            {
                _targetZoomDist = Mathf.Clamp(_targetZoomDist - 2.6f, 17f, 46f);
            }
            else if (mb.Pressed && mb.ButtonIndex == MouseButton.WheelDown)
            {
                _targetZoomDist = Mathf.Clamp(_targetZoomDist + 2.6f, 17f, 46f);
            }
        }
        else if (@event is InputEventMouseMotion mm && _isDragging)
        {
            _dragAccum += mm.Relative;
            if (_dragAccum.X > 65f) { _orbitIndex = (_orbitIndex + 1) % 4; _dragAccum.X = 0; }
            else if (_dragAccum.X < -65f) { _orbitIndex = (_orbitIndex + 3) % 4; _dragAccum.X = 0; }
        }
    }

    public override void _Process(double delta)
    {
        float dt = (float)delta;
        _time += dt;

        // Drain server messages on Godot main thread
        while (_statusQueue.TryDequeue(out var msg))
        {
            _mudLog.AppendText($"{msg}\n");
        }

        while (_deniedQueue.TryDequeue(out var denied))
        {
            _moveInFlight = false;
            _glideProgress = 1f;
            _playerPos = new Vector3(0, AvatarGroundY, 0);
            _mudLog.AppendText($"[color=#f87171]{denied.Reason}[/color]\n");
        }

        while (_searchQueue.TryDequeue(out var searchRes))
        {
            RenderSearchResults(searchRes);
        }

        while (_snapshotQueue.TryDequeue(out var snap))
        {
            if (_glideProgress < 1f)
            {
                // Hold snapshot until the current Underkeep step glide lands!
                _pendingSnapshotAfterGlide = snap;
            }
            else
            {
                ApplySnapshot(snap);
            }
        }

        // Smooth 3/4 isometric diorama orbit & zoom
        float targetOrbit = Mathf.DegToRad(OrbitYawsDeg[_orbitIndex]);
        _currentOrbitRad = Mathf.LerpAngle(_currentOrbitRad, targetOrbit, Mathf.Min(1f, dt * 8.5f));
        _cameraZoomDist = Mathf.Lerp(_cameraZoomDist, _targetZoomDist, Mathf.Min(1f, dt * 9f));

        // Smooth hero walk glide across the connecting diorama bridge + live paint-in of incoming rooms!
        float stepHopY = 0f;
        if (_glideProgress < 1f)
        {
            _glideProgress = Mathf.Min(1f, _glideProgress + dt / 0.46f);
            float t = _glideProgress;
            float eased = t < 0.5f ? 4f * t * t * t : 1f - MathF.Pow(-2f * t + 2f, 3f) / 2f;
            _playerPos = _glideFrom.Lerp(_glideTo, eased);
            stepHopY = MathF.Abs(MathF.Sin(t * MathF.PI * 2f)) * 0.22f;

            if (_currentRoom is not null && _glideTargetRoomId is not null)
            {
                _renderer.AnimateRoomTransitions(_currentRoom.RoomId, _glideTargetRoomId, eased, _glideFromAdjIds, _glideToAdjIds);
            }

            if (_glideProgress >= 1f && _pendingSnapshotAfterGlide is not null)
            {
                var nextSnap = _pendingSnapshotAfterGlide;
                _pendingSnapshotAfterGlide = null;
                _glideTargetRoomId = null;
                ApplySnapshot(nextSnap);
            }
        }

        // Update visible Player Hero Avatar & warm lantern
        _playerAvatar.Position = _playerPos + new Vector3(0, stepHopY, 0);
        _playerAvatar.UpdatePresenceAndAnimation(inRoom: true, isAdjacent: false, time: _time, dt: dt);
        _playerLantern.Position = _playerAvatar.Position + new Vector3(0.4f, 2.2f, 0.4f);

        // Position elevated 3/4 isometric diorama camera looking down at the hero & room slab!
        float elevRad = Mathf.DegToRad(DioramaElevationDeg);
        float horizDist = MathF.Cos(elevRad) * _cameraZoomDist;
        float vertHeight = MathF.Sin(elevRad) * _cameraZoomDist;
        var camOffset = new Vector3(MathF.Sin(_currentOrbitRad) * horizDist, vertHeight, MathF.Cos(_currentOrbitRad) * horizDist);
        var lookTarget = _playerPos + new Vector3(0, 1.35f, 0);
        _camera.LookAtFromPosition(lookTarget + camOffset, lookTarget, Vector3.Up);

        // Animate drifting ground mist
        foreach (var (sprite, baseX, phase) in _renderer.MistPuffs)
        {
            if (!IsInstanceValid(sprite)) continue;
            var p = sprite.Position;
            p.X = baseX + MathF.Sin(_time * 0.35f + phase) * 1.4f;
            sprite.Position = p;
        }

        // Update 1-Room-Away Shadow Figures + organic idle breathing/sway animation
        if (_currentRoom is not null)
        {
            var adjSet = new HashSet<string>(_currentRoom.Exits.Select(e => e.TargetRoomId), StringComparer.OrdinalIgnoreCase);
            foreach (var e in _renderer.Entities)
            {
                if (!IsInstanceValid(e)) continue;
                e.UpdatePresenceAndAnimation(
                    inRoom: e.RoomId == _currentRoom.RoomId,
                    isAdjacent: adjSet.Contains(e.RoomId),
                    time: _time,
                    dt: dt
                );
            }
        }

        _compass.SetHeading(_currentOrbitRad, CardinalDirs[_orbitIndex]);
        _pitchBadge.Text = $"3/4 Diorama View ({CardinalDirs[_orbitIndex]}-Up)\nWASD Move • Q/E Orbit 90° • Scroll Zoom • Click Exits";
    }

    public override void _ExitTree()
    {
        _services?.Dispose();
    }
}
