using Godot;
using Microsoft.Extensions.DependencyInjection;
using MudReimagined.Features.Authentication;
using MudReimagined.Features.Automation;
using MudReimagined.Features.Game;
using MudReimagined.Features.Hub;
using MudReimagined.Features.UI;
using MudReimagined.Features.World.Navigation;
using MudReimagined.Protocol;
using MudReimagined.Shared.DI;
using MudReimagined.Shared.Network;
using System.Collections.Concurrent;
using System.Runtime.InteropServices;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Main MUD: Reimagined Game Window Controller.
/// Hosts the server-authoritative 5-pane layout:
/// - Left (64% width):
///   - Top 80%: 2.5D Painterly Diorama World View (SubViewport)
///   - Bottom 20%: Traditional MajorMUD colored Terminal + Command Prompt
/// - Right (36% width):
///   - Top 50% split horizontally: Character Stats (left) | Graphical World Map (right)
///   - Bottom 50%: Conversation Window (Gossips, Telepaths, Say, Yell, Auction, Broadcast)
/// </summary>
public partial class DioramaWorldController : Node3D
{
    [Export]
    public string ServerWebSocketUrl { get; set; } = ServerEndpointResolver.DefaultBuildWebSocketUrl;

    private const float AvatarGroundY = 0.05f;
    private const string DefaultStartRoomId = "1/1382"; // Silvermere East Gate

    private static readonly float[] OrbitYawsDeg = { 32f, 122f, -148f, -58f };
    private static readonly string[] CardinalDirs = { "N", "E", "S", "W" };

    // DI services
    private ServiceProvider? _services;
    private IWebSocketClient _webSocket = null!;
    private IWorldNavigationClient _navClient = null!;
    private IGameClient _gameClient = null!;
    private IAuthClient _authClient = null!;
    private IArtAssetRegistry _art = null!;
    private IObsidianGlassTheme _uiTheme = null!;
    private DioramaRoomRenderer _renderer = null!;
    private readonly AutoNavigator _autoNavigator = new();
    private readonly AutomationEngine _automationEngine = new();
    private AutomationProfile _automationProfile = new();
    private CharacterStateEvent? _lastCharState;
    private readonly List<string> _grindLoopWaypoints = new();
    private float _autoTickAccum;
    private const float AutomationTickIntervalSec = 1.0f;

    // Thread-safe queues for WebSocket callbacks -> Godot main thread
    private readonly ConcurrentQueue<WorldSnapshotPayload> _snapshotQueue = new();
    private readonly ConcurrentQueue<GlobalMapResponse> _globalMapQueue = new();
    private readonly ConcurrentQueue<MoveDeniedPayload> _deniedQueue = new();
    private readonly ConcurrentQueue<SearchRoomsResponse> _searchQueue = new();
    private readonly ConcurrentQueue<AlmanacSearchResponse> _almanacQueue = new();
    private readonly ConcurrentQueue<TerminalOutputEvent> _terminalQueue = new();
    private readonly ConcurrentQueue<CharacterStateEvent> _charStateQueue = new();
    private readonly ConcurrentQueue<PartyStateEvent> _partyStateQueue = new();
    private readonly ConcurrentQueue<ChatMessageEvent> _chatQueue = new();
    private readonly ConcurrentQueue<CombatSwingEvent> _swingQueue = new();
    private readonly ConcurrentQueue<RoomActorEvent> _roomActorQueue = new();
    private readonly ConcurrentQueue<ExitRevealedEvent> _exitRevealedQueue = new();
    private readonly ConcurrentQueue<string> _statusQueue = new();
    private readonly List<(float DelayRemaining, CombatSwingEvent Swing)> _pendingSwings = new();
    private string _localPlayerName = "";
    private string _activeTargetInstanceId = "";
    private string _activeTargetName = "";

    // 3D World SubViewport nodes
    private PanelContainer _worldFrame = null!;
    private SubViewportContainer _worldViewportContainer = null!;
    private SubViewport _worldViewport = null!;
    private Node3D _worldRoot = null!;
    private Camera3D _camera = null!;
    private AnimatedEntityCutout _playerAvatar = null!;
    private DirectionArrowsRing _directionArrows = null!;
    private OmniLight3D _playerLantern = null!;
    private WorldEnvironment _worldEnv = null!;
    private DirectionalLight3D _sunLight = null!;

    // World View HUD overlays
    private Label _pitchBadge = null!;
    private HBoxContainer _searchResultsBar = null!;
    private LineEdit? _jumpInput;
    private DioramaCompassControl _compass = null!;
    private HBoxContainer _topMenuHost = null!;

    // 4 Dedicated MUD Panels + Top Developer Tools Bar (Debug-only) + P0 Overlays + Actor Hover Wheel
    private Control _workspaceRoot = null!;
    private DeveloperToolsBar? _devToolsBar;
    private TopLeftMenuHub _menuHub = null!;
    private InventoryEquipmentPanel _inventoryPanel = null!;
    private ShopVendorPanel _shopPanel = null!;
    private AuthOverlayPanel _authOverlay = null!;
    private MudTerminalPanel _terminalPanel = null!;
    private CharacterStatsPanel _statsPanel = null!;
    private WorldMapPanel _mapPanel = null!;
    private ConversationPanel _conversationPanel = null!;
    private ActorActionWheel _actorWheel = null!;
    private AnimatedEntityCutout? _hoveredActor;

    // Navigation & 3/4 Diorama Camera state
    private WorldSnapshotPayload? _currentSnapshot;
    private RoomNodeProto? _currentRoom;
    private WorldSnapshotPayload? _pendingSnapshotAfterGlide;
    private bool _moveInFlight;

    private int _orbitIndex = 0;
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
    private readonly ClickToFocusTracker _clickFocusTracker = new();

    public override void _Ready()
    {
        ConfigureInitialWindowSize();
        ApplyWindowIcon();

        bool isDebugBuild =
#if DEBUG
            OS.IsDebugBuild();
#else
            false;
#endif
        ServerWebSocketUrl = ServerEndpointResolver.ResolveFromEnvironment(ServerWebSocketUrl, isDebugBuild);

        _services = ServiceCompositionRoot.Build();
        _webSocket = _services.GetRequiredService<IWebSocketClient>();
        _navClient = _services.GetRequiredService<IWorldNavigationClient>();
        _gameClient = _services.GetRequiredService<IGameClient>();
        _authClient = _services.GetRequiredService<IAuthClient>();
        _art = _services.GetRequiredService<IArtAssetRegistry>();
        _uiTheme = _services.GetRequiredService<IObsidianGlassTheme>();
        _renderer = new DioramaRoomRenderer(_art);

        PreloadArt();
        BuildMultiPaneLayout();
        BuildEnvironmentAndRig(_worldViewport);

        _currentOrbitRad = Mathf.DegToRad(OrbitYawsDeg[_orbitIndex]);

        _navClient.SnapshotReceived += snapshot => _snapshotQueue.Enqueue(snapshot);
        _navClient.GlobalMapReceived += globalMap => _globalMapQueue.Enqueue(globalMap);
        _navClient.MoveDenied += denied => _deniedQueue.Enqueue(denied);
        _navClient.SearchResultsReceived += res => _searchQueue.Enqueue(res);
        _navClient.RoomActorChanged += actor => _roomActorQueue.Enqueue(actor);
        _navClient.ExitRevealed += revealed => _exitRevealedQueue.Enqueue(revealed);
        _gameClient.TerminalOutputReceived += evt => _terminalQueue.Enqueue(evt);
        _gameClient.CharacterStateReceived += state => _charStateQueue.Enqueue(state);
        _gameClient.PartyStateReceived += party => _partyStateQueue.Enqueue(party);
        _gameClient.AlmanacSearchResultsReceived += res => _almanacQueue.Enqueue(res);
        _gameClient.ChatMessageReceived += chat => _chatQueue.Enqueue(chat);
        _gameClient.CombatSwingReceived += swing => _swingQueue.Enqueue(swing);
        _webSocket.Disconnected += reason => _statusQueue.Enqueue($"[color=#f87171]Disconnected: {reason}[/color]");

        // Show only the Login gate on launch; hide world/terminal/character panes until Enter Realm.
        _authOverlay.Open(AuthOverlayTab.Login, requireAuthentication: true);

        _ = ConnectAndEnterWorldAsync();
    }

    private static void ConfigureInitialWindowSize()
    {
        int screen = DisplayServer.WindowGetCurrentScreen();
        Rect2I usable = DisplayServer.ScreenGetUsableRect(screen);
        if (usable.Size.X <= 0 || usable.Size.Y <= 0) return;

        int targetW = (int)(usable.Size.X * 0.82f);
        int targetH = (int)(usable.Size.Y * 0.82f);
        var winSize = new Vector2I(Math.Max(1280, targetW), Math.Max(760, targetH));
        var winPos = usable.Position + (usable.Size - winSize) / 2;

        DisplayServer.WindowSetSize(winSize);
        DisplayServer.WindowSetPosition(winPos);
    }

    [DllImport("user32.dll", EntryPoint = "SendMessageW")]
    private static extern IntPtr Win32SendMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll", EntryPoint = "SetClassLongPtrW")]
    private static extern IntPtr Win32SetClassLongPtr(IntPtr hWnd, int nIndex, IntPtr dwNewLong);

    private const uint WmGetIcon = 0x007F;
    private const uint WmSetIcon = 0x0080;
    private const int GclpHIcon = -14;
    private const int GclpHIconSm = -34;

    private static void ApplyWindowIcon()
    {
        if (OS.GetName().Equals("Windows", StringComparison.OrdinalIgnoreCase))
        {
            DisplayServer.SetNativeIcon("res://assets/icon.ico");

            // Godot 4.3 registers its Win32 WNDCLASS with IDI_APPLICATION (the blank white window icon)
            // and only updates WM_SETICON, not GCLP_HICON / GCLP_HICONSM. Mirroring the loaded native
            // HICON handles onto the window class ensures the Windows 11 taskbar displays our custom icon.
            try
            {
                IntPtr hwnd = new(DisplayServer.WindowGetNativeHandle(DisplayServer.HandleType.WindowHandle));
                if (hwnd != IntPtr.Zero)
                {
                    IntPtr hBig = Win32SendMessage(hwnd, WmGetIcon, new IntPtr(1), IntPtr.Zero);
                    IntPtr hSmall = Win32SendMessage(hwnd, WmGetIcon, IntPtr.Zero, IntPtr.Zero);
                    if (hBig != IntPtr.Zero)
                    {
                        Win32SetClassLongPtr(hwnd, GclpHIcon, hBig);
                        Win32SendMessage(hwnd, WmSetIcon, new IntPtr(1), hBig);
                    }
                    if (hSmall != IntPtr.Zero)
                    {
                        Win32SetClassLongPtr(hwnd, GclpHIconSm, hSmall);
                        Win32SendMessage(hwnd, WmSetIcon, IntPtr.Zero, hSmall);
                    }
                }
            }
            catch
            {
                // Ignore Win32 interop failures on non-standard hosts.
            }
            return;
        }

        var tex = ResourceLoader.Load<Texture2D>("res://assets/icon.png");
        var img = tex?.GetImage();
        if (img is not null && !img.IsEmpty())
        {
            img.Resize(128, 128, Image.Interpolation.Lanczos);
            DisplayServer.SetIcon(img);
        }
    }

    private void PreloadArt()
    {
        _art.Preload(
            (ArtCategory.Terrain, "ground_floor"),
            (ArtCategory.Terrain, "ground_floor_normal"),
            (ArtCategory.Terrain, "dirt_trail"),
            (ArtCategory.Terrain, "dirt_trail_normal"),
            (ArtCategory.Terrain, "diorama_earth_edge"),
            (ArtCategory.Terrain, "sand_floor"),
            (ArtCategory.Terrain, "snow_floor"),
            (ArtCategory.Terrain, "stone_cobble_floor"),
            (ArtCategory.Terrain, "rocky_mountain_floor"),
            (ArtCategory.Terrain, "cave_stone_floor"),
            (ArtCategory.Terrain, "water_surface"),
            (ArtCategory.Terrain, "swamp_mud_floor"),
            (ArtCategory.Terrain, "volcanic_basalt_floor"),
            (ArtCategory.Terrain, "desert_footprints_trail"),
            (ArtCategory.Terrain, "desert_footprints_trail_normal"),
            (ArtCategory.Terrain, "tundra_sled_tracks"),
            (ArtCategory.Terrain, "tundra_sled_tracks_normal"),
            (ArtCategory.Terrain, "mountain_hiking_trail"),
            (ArtCategory.Terrain, "mountain_hiking_trail_normal"),
            (ArtCategory.Terrain, "town_cobble_walkway"),
            (ArtCategory.Terrain, "town_cobble_walkway_normal"),
            (ArtCategory.Terrain, "rhuduar_grungy_road"),
            (ArtCategory.Terrain, "rhuduar_grungy_road_normal"),
            (ArtCategory.Terrain, "swamp_boardwalk_trail"),
            (ArtCategory.Terrain, "swamp_boardwalk_trail_normal"),
            (ArtCategory.Terrain, "cave_worn_flagstones"),
            (ArtCategory.Terrain, "cave_worn_flagstones_normal"),
            (ArtCategory.Terrain, "volcanic_ash_trail"),
            (ArtCategory.Terrain, "volcanic_ash_trail_normal"),
            (ArtCategory.Terrain, "planar_runic_path"),
            (ArtCategory.Terrain, "planar_runic_path_normal"),
            (ArtCategory.Environment, "oak_1"),
            (ArtCategory.Environment, "undergrowth"),
            (ArtCategory.Environment, "grass_tuft"),
            (ArtCategory.Environment, "ground_mist"),
            (ArtCategory.Environment, "god_ray"),
            (ArtCategory.Environment, "desert_cactus"),
            (ArtCategory.Environment, "desert_rock_spire"),
            (ArtCategory.Environment, "tundra_pine"),
            (ArtCategory.Environment, "mountain_pine"),
            (ArtCategory.Environment, "mountain_cliff_wall"),
            (ArtCategory.Landmarks, "silvermere_gate"),
            (ArtCategory.Landmarks, "ruin_arch"),
            (ArtCategory.Landmarks, "blue_tower"),
            (ArtCategory.Monsters, "shadow_wolf"),
            (ArtCategory.Monsters, "orc_rogue"),
            (ArtCategory.Npcs, "player_hero")
        );
    }

    private void BuildMultiPaneLayout()
    {
        var canvas = new CanvasLayer();
        AddChild(canvas);

        // Obsidian Glass deep midnight-navy canvas (#080c14)
        var bgRect = new ColorRect
        {
            AnchorRight = 1,
            AnchorBottom = 1,
            Color = ObsidianGlassTokens.StageBg,
        };
        canvas.AddChild(bgRect);

        // Floating Glass outer margin container (~12px padding around all panes)
        var globalTheme = _uiTheme.CreateGlobalTheme();
        var outerMargin = new MarginContainer
        {
            AnchorRight = 1,
            AnchorBottom = 1,
            Theme = globalTheme,
            Visible = false,
        };
        _workspaceRoot = outerMargin;
        outerMargin.AddThemeConstantOverride("margin_left", ObsidianGlassTokens.PaneGutterPx);
        outerMargin.AddThemeConstantOverride("margin_right", ObsidianGlassTokens.PaneGutterPx);
        outerMargin.AddThemeConstantOverride("margin_top", ObsidianGlassTokens.PaneGutterPx);
        outerMargin.AddThemeConstantOverride("margin_bottom", ObsidianGlassTokens.PaneGutterPx);
        canvas.AddChild(outerMargin);

        // Root vertical layout: 5-pane Floating Glass Workspace (Dev Tools lives as an expandable button next to Menu)
        var rootVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
        };
        rootVBox.AddThemeConstantOverride("separation", ObsidianGlassTokens.PaneGutterPx);
        outerMargin.AddChild(rootVBox);

        // Main horizontal split with 12px Floating Glass gutter:
        // Left (60%): World Scenery + Terminal | Right (40%): (Character/Party | Always-Visible Map) + Conversations
        var mainRow = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
        };
        mainRow.AddThemeConstantOverride("separation", ObsidianGlassTokens.PaneGutterPx);
        rootVBox.AddChild(mainRow);

        // =====================================================================
        // LEFT COLUMN (60% width): Top Menu Bar + World View + MUD Terminal
        // =====================================================================
        var leftCol = new VBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = ObsidianGlassTokens.LeftColumnStretchRatio,
        };
        leftCol.AddThemeConstantOverride("separation", ObsidianGlassTokens.PaneGutterPx);
        mainRow.AddChild(leftCol);

        // Top action strip above the world view hosting the expandable Menu & Dev Tools buttons
        _topMenuHost = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        _topMenuHost.AddThemeConstantOverride("separation", 6);
        leftCol.AddChild(_topMenuHost);

        // Floating Glass frame for the 3D World Scenery pane (14px rounded corners + ambient drop shadow)
        _worldFrame = new PanelContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = ObsidianGlassTokens.WorldPaneStretchRatio,
        };
        _worldFrame.AddThemeStyleboxOverride("panel", _uiTheme.CreateFloatingPaneStyle(
            accent: ObsidianSpecularAccent.Cyan,
            contentMarginH: 0,
            contentMarginV: 0,
            cornerRadius: ObsidianGlassTokens.PaneCornerRadiusPx,
            transparentFillForShader: false));
        leftCol.AddChild(_worldFrame);

        // Rounded clip mask so the 3D SubViewport respects the 14px Floating Glass corner radius
        var worldClip = new PanelContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            ClipChildren = CanvasItem.ClipChildrenMode.AndDraw,
        };
        worldClip.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = ObsidianGlassTokens.StageBg,
            CornerRadiusTopLeft = ObsidianGlassTokens.PaneCornerRadiusPx,
            CornerRadiusTopRight = ObsidianGlassTokens.PaneCornerRadiusPx,
            CornerRadiusBottomLeft = ObsidianGlassTokens.PaneCornerRadiusPx,
            CornerRadiusBottomRight = ObsidianGlassTokens.PaneCornerRadiusPx,
            AntiAliasing = true,
        });
        _worldFrame.AddChild(worldClip);

        var worldPane = new Control
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            ClipContents = true,
        };
        worldClip.AddChild(worldPane);

        _worldViewportContainer = new SubViewportContainer
        {
            AnchorRight = 1,
            AnchorBottom = 1,
            Stretch = true,
        };
        worldPane.AddChild(_worldViewportContainer);

        _worldViewport = new SubViewport
        {
            OwnWorld3D = true,
            HandleInputLocally = false,
            RenderTargetUpdateMode = SubViewport.UpdateMode.Always,
        };
        _worldViewportContainer.AddChild(_worldViewport);

        BuildWorldOverlayHud(worldPane);

        // Hover radial action wheel over 3D actors
        _actorWheel = new ActorActionWheel
        {
            AnchorRight = 1,
            AnchorBottom = 1,
        };
        _actorWheel.CommandTriggered += OnTerminalCommandSubmitted;
        worldPane.AddChild(_actorWheel);

        // Crisp 1px specular border overlay above the 3D viewport edges
        var worldBorderOverlay = new Panel
        {
            AnchorRight = 1,
            AnchorBottom = 1,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        worldBorderOverlay.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            DrawCenter = false,
            BorderColor = ObsidianGlassTokens.PaneBorder,
            BorderWidthTop = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthBottom = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthLeft = ObsidianGlassTokens.PaneBorderWidthPx,
            BorderWidthRight = ObsidianGlassTokens.PaneBorderWidthPx,
            CornerRadiusTopLeft = ObsidianGlassTokens.PaneCornerRadiusPx,
            CornerRadiusTopRight = ObsidianGlassTokens.PaneCornerRadiusPx,
            CornerRadiusBottomLeft = ObsidianGlassTokens.PaneCornerRadiusPx,
            CornerRadiusBottomRight = ObsidianGlassTokens.PaneCornerRadiusPx,
            AntiAliasing = true,
        });
        _worldFrame.AddChild(worldBorderOverlay);

        // Bottom 30%: Traditional Colored MUD Terminal (Floating Glass pane)
        _terminalPanel = new MudTerminalPanel(_uiTheme)
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = ObsidianGlassTokens.TerminalPaneStretchRatio,
        };
        _terminalPanel.CommandSubmitted += OnTerminalCommandSubmitted;
        _terminalPanel.ExitDirectionClicked += dir => TryStep(dir);
        _terminalPanel.ToggleWorldViewRequested += ToggleWorldView;
        leftCol.AddChild(_terminalPanel);

        // =====================================================================
        // RIGHT COLUMN (40% width): Top (Character/Party | Always-Visible Map) + Bottom (Conversations)
        // =====================================================================
        var rightCol = new VBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = ObsidianGlassTokens.RightColumnStretchRatio,
        };
        rightCol.AddThemeConstantOverride("separation", ObsidianGlassTokens.PaneGutterPx);
        mainRow.AddChild(rightCol);

        // Top 54%: Character & Party (left) + Always-Visible Interactive Map (right, F-048.3)
        var rightTopRow = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = ObsidianGlassTokens.RightTopRowStretchRatio,
        };
        rightTopRow.AddThemeConstantOverride("separation", ObsidianGlassTokens.PaneGutterPx);
        rightCol.AddChild(rightTopRow);

        _statsPanel = new CharacterStatsPanel(_uiTheme)
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = ObsidianGlassTokens.CharacterPaneStretchRatio,
        };
        _statsPanel.CommandRequested += OnTerminalCommandSubmitted;
        _statsPanel.OnXpGained += xpGain =>
        {
            CombatVfxOverlay.SpawnFloatingXpPopup(_worldViewport, _playerPos, xpGain);
        };
        rightTopRow.AddChild(_statsPanel);

        _mapPanel = new WorldMapPanel(_uiTheme)
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = ObsidianGlassTokens.MapPaneStretchRatio,
        };
        _mapPanel.AdjacentExitClicked += dir => TryStep(dir);
        _mapPanel.OnAutoNavigateRequested += targetRoomId =>
        {
            if (_currentRoom is null) return;
            _autoNavigator.StartNavigateTo(targetRoomId);
            if (_autoNavigator.State == AutoNavState.Blocked)
                _terminalPanel.AppendBbcodeLine($"[color=#fbbf24]No known path to room {targetRoomId}. Toggle Global Map to load all realm connections.[/color]");
            else
                _terminalPanel.AppendBbcodeLine($"[color=#38bdf8]Auto-navigating to room {targetRoomId}...[/color]");
        };
        _mapPanel.OnLoopWaypointAdded += roomId =>
        {
            if (!_grindLoopWaypoints.Contains(roomId, StringComparer.OrdinalIgnoreCase))
                _grindLoopWaypoints.Add(roomId);
            _terminalPanel.AppendBbcodeLine($"[color=#38bdf8]Added {roomId} to grind loop ({_grindLoopWaypoints.Count} waypoints).[/color]");
            if (_grindLoopWaypoints.Count >= 2 && _currentRoom is not null)
                _autoNavigator.StartLoop(_grindLoopWaypoints);
        };
        _mapPanel.OnViewModeChanged += isGlobal =>
        {
            if (isGlobal && _webSocket.IsConnected)
                _ = _navClient.RequestGlobalMapAsync();
        };
        rightTopRow.AddChild(_mapPanel);

        // Bottom 46%: Conversation Window (Floating Glass pane)
        _conversationPanel = new ConversationPanel(_uiTheme)
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = ObsidianGlassTokens.ConversationPaneStretchRatio,
        };
        _conversationPanel.ChatSubmitted += OnChatSubmitted;
        rightCol.AddChild(_conversationPanel);

        // P0 Floating Overlay Layer: Expandable Top-Left Menu Hub (F-038) + Expandable Dev Tools,
        // Inventory/Equipment (F-014), Shop Vendor (F-015), and Account/Character Creation Overlay (F-004/F-005)
        var overlayLayer = new CanvasLayer { Layer = 10 };
        AddChild(overlayLayer);

        var overlayThemeRoot = new Control
        {
            MouseFilter = Control.MouseFilterEnum.Ignore,
            Theme = globalTheme,
        };
        overlayThemeRoot.SetAnchorsAndOffsetsPreset(Control.LayoutPreset.FullRect);
        overlayLayer.AddChild(overlayThemeRoot);

        _menuHub = new TopLeftMenuHub { Visible = false };
        _menuHub.MountTopButtonBarInto(_topMenuHost);
        _menuHub.CommandRequested += OnTerminalCommandSubmitted;
        _menuHub.OnAlmanacSearchRequested += req =>
        {
            if (_webSocket.IsConnected)
                _ = _gameClient.SearchAlmanacAsync(req);
        };
        _menuHub.AutomationProfileChanged += profile => _automationProfile = profile;
        _menuHub.LogoutRequested += OnLogoutToCharacterSelectRequested;
        overlayThemeRoot.AddChild(_menuHub);

#if DEBUG
        if (OS.IsDebugBuild())
        {
            _devToolsBar = new DeveloperToolsBar(_uiTheme);
            _devToolsBar.TeleportRequested += RequestTeleport;
            _devToolsBar.JumpOrSearchRequested += OnJumpOrSearchSubmitted;
            _menuHub.AttachDevTools(_devToolsBar);
        }
#endif

        _inventoryPanel = new InventoryEquipmentPanel(_uiTheme) { Visible = false };
        _inventoryPanel.CommandRequested += OnTerminalCommandSubmitted;
        overlayThemeRoot.AddChild(_inventoryPanel);

        _shopPanel = new ShopVendorPanel(_uiTheme) { Visible = false };
        _shopPanel.CommandRequested += OnTerminalCommandSubmitted;
        overlayThemeRoot.AddChild(_shopPanel);

        _authOverlay = new AuthOverlayPanel(_uiTheme) { Visible = false };
        _authOverlay.BindAuthClient(_authClient);
        _authOverlay.OnCharacterEnteredRealmWithRoom += (charName, targetRoomId) =>
        {
            _workspaceRoot.Visible = true;
            _menuHub.Visible = true;
            _terminalPanel.AppendBbcodeLine($"[color=#4ade80]Entered realm as {MudColorPalette.EscapeBbcode(charName)}.[/color]");
            if (_webSocket.IsConnected)
            {
                _ = _navClient.EnterWorldAsync(string.IsNullOrWhiteSpace(targetRoomId) ? DefaultStartRoomId : targetRoomId);
            }
        };
        overlayThemeRoot.AddChild(_authOverlay);
    }

    private void BuildWorldOverlayHud(Control worldPane)
    {
        _searchResultsBar = new HBoxContainer
        {
            AnchorRight = 1,
            OffsetLeft = 12,
            OffsetTop = 12,
            OffsetRight = -110,
            OffsetBottom = 42,
            Visible = false,
        };
        _searchResultsBar.AddThemeConstantOverride("separation", 6);
        worldPane.AddChild(_searchResultsBar);

        _compass = new DioramaCompassControl
        {
            AnchorLeft = 1, AnchorRight = 1,
            OffsetLeft = -96, OffsetTop = 12, OffsetRight = -12, OffsetBottom = 98,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        worldPane.AddChild(_compass);

        _pitchBadge = new Label
        {
            AnchorLeft = 1, AnchorRight = 1, AnchorTop = 1, AnchorBottom = 1,
            OffsetLeft = -320, OffsetTop = -30, OffsetRight = -12, OffsetBottom = -8,
            HorizontalAlignment = HorizontalAlignment.Right,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        _pitchBadge.AddThemeFontSizeOverride("font_size", 11);
        _pitchBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        worldPane.AddChild(_pitchBadge);
    }

    private void BuildEnvironmentAndRig(Node parentViewport)
    {
        _worldRoot = new Node3D { Name = "StreamedWorldRoot" };
        parentViewport.AddChild(_worldRoot);

        var env = new Godot.Environment
        {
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
        parentViewport.AddChild(_worldEnv);

        _sunLight = new DirectionalLight3D
        {
            LightColor = new Color(0.98f, 0.88f, 0.72f),
            LightEnergy = 1.25f,
            RotationDegrees = new Vector3(-52, 32, 0),
        };
        parentViewport.AddChild(_sunLight);

        _camera = new Camera3D { Fov = 36f, Near = 0.2f, Far = 260f };
        parentViewport.AddChild(_camera);
        _camera.MakeCurrent();

        var heroTex = _art.TryGet(ArtCategory.Npcs, "player_hero") ?? _art.Get(ArtCategory.Monsters, "orc_rogue");
        _playerAvatar = new AnimatedEntityCutout
        {
            RoomId = DefaultStartRoomId,
            EntityName = "Hero",
            Hostile = false,
            IsPlayer = true,
            Alignment = 4,
            Level = 1,
            Position = _playerPos,
        };
        _playerAvatar.Setup(heroTex, heightMeters: 2.65f, flipH: false, seed: 1, currentHp: 40, maxHp: 40);
        parentViewport.AddChild(_playerAvatar);

        _directionArrows = new DirectionArrowsRing { Position = _playerPos };
        parentViewport.AddChild(_directionArrows);

        _playerLantern = new OmniLight3D
        {
            LightColor = new Color(1.0f, 0.82f, 0.48f),
            LightEnergy = 2.4f,
            OmniRange = 16.0f,
        };
        parentViewport.AddChild(_playerLantern);
    }

    private async Task ConnectAndEnterWorldAsync()
    {
        for (int attempt = 1; attempt <= 6; attempt++)
        {
            try
            {
                _statusQueue.Enqueue($"[color=#94a3b8]Connecting to {ServerWebSocketUrl} (attempt {attempt})...[/color]");
                await _webSocket.ConnectAsync(new Uri(ServerWebSocketUrl));
                _statusQueue.Enqueue("[color=#4ade80]Connected to MUD: Reimagined Server! Please sign in to enter Newhaven.[/color]");
                await _authClient.RequestCatalogAsync();
                return;
            }
            catch (Exception ex)
            {
                _statusQueue.Enqueue($"[color=#fbbf24]Server not ready ({ex.Message}); retrying...[/color]");
                await Task.Delay(1500);
            }
        }
        _statusQueue.Enqueue($"[color=#f87171]Could not connect to server at {ServerWebSocketUrl}. Start the server and relaunch.[/color]");
    }

    private void OnLogoutToCharacterSelectRequested()
    {
        _autoNavigator.Stop();
        _activeTargetInstanceId = "";
        _activeTargetName = "";
        _inventoryPanel.Visible = false;
        _shopPanel.Visible = false;
        _workspaceRoot.Visible = false;
        _menuHub.Visible = false;
        _authOverlay.ReturnToCharacterSelect();
    }

    private void OnTerminalCommandSubmitted(string rawCommand)
    {
        if (!_webSocket.IsConnected) return;
        _ = _gameClient.SendCommandAsync(rawCommand);
    }

    private void OnChatSubmitted(string channel, string target, string message)
    {
        if (!_webSocket.IsConnected) return;
        _ = _gameClient.SendChatAsync(channel, target, message);
    }

    private void OnJumpOrSearchSubmitted(string rawText)
    {
        _jumpInput?.ReleaseFocus();
        string q = rawText.Trim();
        if (string.IsNullOrEmpty(q)) return;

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
        if (_currentRoom is null || !_webSocket.IsConnected) return;

        // Always forward moves to the server so rapid taps queue cleanly (up to 15 commands)
        // even while gliding or waiting on movement cooldown.
        if (_glideProgress < 1f || _moveInFlight)
        {
            _ = _navClient.MoveAsync(dir);
            return;
        }

        var exit = _currentRoom.Exits.FirstOrDefault(e =>
            e.Direction.Equals(dir, StringComparison.OrdinalIgnoreCase) && (!e.IsHidden || e.IsRevealed));
        if (exit is null)
        {
            if (!silentIfNoExit)
                _terminalPanel.AppendBbcodeLine($"[color=#94a3b8]There is no path leading {dir}.[/color]");
            return;
        }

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

        _playerPos = new Vector3(0, AvatarGroundY, 0);
        _glideProgress = 1f;

        _renderer.RenderSnapshot(_worldRoot, snapshot, center);
        ApplyBiomeMood(center);
        UpdateHudForRoom(snapshot, center);
        _mapPanel.UpdateSnapshot(snapshot);
        _autoNavigator.SyncFromSnapshot(snapshot);
        _inventoryPanel.ApplyGroundItems(center.GroundItems, center.GroundCopper);
        _directionArrows.SetRoomExits(center.Exits);
        RefreshTargetHighlights();
    }

    private void RefreshTargetHighlights()
    {
        if (_currentRoom is null) return;
        foreach (var ent in _renderer.Entities)
        {
            if (!IsInstanceValid(ent) || ent.IsDying || ent.IsDeadRemoved) continue;
            bool isTarget = ent.RoomId == _currentRoom.RoomId && (
                CombatVfxOverlay.IsTargetAoeHighlighted(ent.InstanceId) ||
                (!string.IsNullOrEmpty(_activeTargetInstanceId) && ent.InstanceId.Equals(_activeTargetInstanceId, StringComparison.OrdinalIgnoreCase)) ||
                (string.IsNullOrEmpty(_activeTargetInstanceId) && !string.IsNullOrEmpty(_activeTargetName) && ent.EntityName.Equals(_activeTargetName, StringComparison.OrdinalIgnoreCase))
            );
            ent.SetTargeted(isTarget);
        }
    }

    private void HandleRoomActorEvent(RoomActorEvent actor)
    {
        if (_currentRoom is null || !actor.RoomId.Equals(_currentRoom.RoomId, StringComparison.OrdinalIgnoreCase))
            return;

        // Ignore our own player actor events (we already render _playerAvatar)
        if (actor.ActorType.Equals("player", StringComparison.OrdinalIgnoreCase) &&
            !string.IsNullOrEmpty(_localPlayerName) &&
            actor.Name.Equals(_localPlayerName, StringComparison.OrdinalIgnoreCase))
        {
            return;
        }

        if (actor.Action.Equals("appeared", StringComparison.OrdinalIgnoreCase))
        {
            _renderer.SpawnLiveActor(_worldRoot, _currentRoom, actor);
            if (actor.ActorType.Equals("monster", StringComparison.OrdinalIgnoreCase) &&
                !_currentRoom.Entities.Any(e => e.InstanceId.Equals(actor.InstanceId, StringComparison.OrdinalIgnoreCase)))
            {
                _currentRoom.Entities.Add(new RoomEntityProto
                {
                    InstanceId = actor.InstanceId,
                    Name = actor.Name,
                    Hostile = actor.Hostile,
                    ArtKey = actor.ArtKey,
                    CurrentHp = actor.CurrentHp,
                    MaxHp = actor.MaxHp,
                    Alignment = actor.Alignment,
                    Level = actor.Level,
                });
                if (_currentSnapshot is not null) _mapPanel.UpdateSnapshot(_currentSnapshot);
            }
        }
        else if (actor.Action.Equals("departed", StringComparison.OrdinalIgnoreCase) ||
                 actor.Action.Equals("died", StringComparison.OrdinalIgnoreCase))
        {
            _renderer.RemoveLiveActor(actor.InstanceId, actor.Name);
            var removedProto = _currentRoom.Entities.FirstOrDefault(e =>
                (!string.IsNullOrEmpty(actor.InstanceId) && e.InstanceId.Equals(actor.InstanceId, StringComparison.OrdinalIgnoreCase)) ||
                e.Name.Equals(actor.Name, StringComparison.OrdinalIgnoreCase));
            if (removedProto is not null)
            {
                _currentRoom.Entities.Remove(removedProto);
                if (_currentSnapshot is not null) _mapPanel.UpdateSnapshot(_currentSnapshot);
            }
        }
    }

    private void ExecuteCombatSwingVisual(CombatSwingEvent swing)
    {
        if (_currentRoom is null || !swing.RoomId.Equals(_currentRoom.RoomId, StringComparison.OrdinalIgnoreCase))
            return;

        bool isCrit = swing.Outcome.Equals("critical", StringComparison.OrdinalIgnoreCase);

        if (swing.AttackerType.Equals("player", StringComparison.OrdinalIgnoreCase))
        {
            // Find the target mob cutout in the current room
            var targetCutout = _renderer.Entities.FirstOrDefault(e =>
                IsInstanceValid(e) && !e.IsDeadRemoved && e.RoomId == _currentRoom.RoomId &&
                ((!string.IsNullOrEmpty(swing.TargetId) && e.InstanceId.Equals(swing.TargetId, StringComparison.OrdinalIgnoreCase)) ||
                 e.EntityName.Equals(swing.TargetName, StringComparison.OrdinalIgnoreCase)));

            var targetPos = targetCutout?.Position ?? (_playerPos + new Vector3(2.2f, 0f, -2.2f));

            // 1. Animate player avatar visible swing lunge toward target!
            _playerAvatar.PlaySwingAnimation(targetPos - _playerPos, swing.WeaponStyle, isCrit);

            // 2. Spawn weapon-specific 3D hit VFX & floating left/right damage numbers (or dramatic CRIT banner)!
            if (swing.IsAoe && !string.IsNullOrEmpty(swing.TargetId))
            {
                CombatVfxOverlay.TriggerAoeHighlight(new[] { swing.TargetId });
                RefreshTargetHighlights();
            }
            CombatVfxOverlay.SpawnWeaponImpactVfx(_worldViewport, _playerPos, targetPos, swing.WeaponStyle, swing.Outcome, isCrit);
            CombatVfxOverlay.SpawnFloatingDamageNumber(_worldViewport, targetPos, swing.Outcome, swing.SwingVerb, swing.Damage, swing.SwingIndex, isPlayerTarget: false, targetKey: swing.TargetId);

            // 3. Target recoil, immediate HP bar drop + 0.5s yellow trail slide, and death removal when killed!
            var matchedProto = _currentRoom.Entities.FirstOrDefault(e =>
                (!string.IsNullOrEmpty(swing.TargetId) && e.InstanceId.Equals(swing.TargetId, StringComparison.OrdinalIgnoreCase)) ||
                e.Name.Equals(swing.TargetName, StringComparison.OrdinalIgnoreCase));
            if (matchedProto is not null)
            {
                if (swing.TargetMaxHp > 0) matchedProto.CurrentHp = Math.Max(0, swing.TargetCurrentHp);
                if (swing.TargetKilled || (swing.TargetMaxHp > 0 && swing.TargetCurrentHp <= 0))
                {
                    _currentRoom.Entities.Remove(matchedProto);
                    if (_currentSnapshot is not null) _mapPanel.UpdateSnapshot(_currentSnapshot);
                }
            }

            if (targetCutout is not null)
            {
                targetCutout.PlayHitReaction(swing.WeaponStyle, swing.Outcome);
                if (swing.TargetMaxHp > 0 && swing.Damage > 0)
                {
                    targetCutout.SetHealth(swing.TargetCurrentHp, swing.TargetMaxHp, animateTrail: true);
                }
                if (swing.TargetKilled || (swing.TargetMaxHp > 0 && swing.TargetCurrentHp <= 0))
                {
                    targetCutout.PlayDeathAndRemove();
                }
            }
        }
        else if (swing.AttackerType.Equals("monster", StringComparison.OrdinalIgnoreCase))
        {
            var attackerCutout = _renderer.Entities.FirstOrDefault(e =>
                IsInstanceValid(e) && !e.IsDeadRemoved && e.RoomId == _currentRoom.RoomId &&
                ((!string.IsNullOrEmpty(swing.AttackerId) && e.InstanceId.Equals(swing.AttackerId, StringComparison.OrdinalIgnoreCase)) ||
                 e.EntityName.Equals(swing.AttackerName, StringComparison.OrdinalIgnoreCase)));

            var attackerPos = attackerCutout?.Position ?? (_playerPos + new Vector3(2.2f, 0f, -2.2f));
            attackerCutout?.PlaySwingAnimation(_playerPos - attackerPos, swing.WeaponStyle, isCrit);
            _playerAvatar.PlayHitReaction(swing.WeaponStyle, swing.Outcome);
            if (swing.TargetMaxHp > 0 && swing.Damage > 0)
            {
                _playerAvatar.SetHealth(swing.TargetCurrentHp, swing.TargetMaxHp, animateTrail: true);
            }

            CombatVfxOverlay.SpawnWeaponImpactVfx(_worldViewport, attackerPos, _playerPos, swing.WeaponStyle, swing.Outcome, isCrit);
            CombatVfxOverlay.SpawnFloatingDamageNumber(_worldViewport, _playerPos, swing.Outcome, swing.SwingVerb, swing.Damage, swing.SwingIndex, isPlayerTarget: true, targetKey: "local_player");
        }
    }

    private void UpdateHudForRoom(WorldSnapshotPayload snapshot, RoomNodeProto room)
    {
        _terminalPanel.UpdateExits(snapshot, room);
    }

    private void ApplyBiomeMood(RoomNodeProto room)
    {
        var profile = BiomeVisualProfile.ForRoom(room);
        var env = _worldEnv.Environment;
        float darkFactor = room.Light < -100 ? 0.68f : room.Light < 0 ? 0.85f : 1.0f;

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
            _terminalPanel.AppendBbcodeLine($"[color=#94a3b8]No rooms found matching '{response.Query}'.[/color]");
            return;
        }

        _searchResultsBar.Visible = true;
        var label = new Label { Text = $"Matches ({response.Results.Count}):" };
        label.AddThemeColorOverride("font_color", new Color(0.85f, 0.9f, 0.98f));
        _searchResultsBar.AddChild(label);

        foreach (var r in response.Results.Take(5))
        {
            var btn = new Button { Text = $"{r.Name} [{r.RoomId}]" };
            btn.AddThemeFontSizeOverride("font_size", 11);
            _uiTheme.StyleButton(btn, primary: false);
            string targetId = r.RoomId;
            btn.Pressed += () =>
            {
                _searchResultsBar.Visible = false;
                RequestTeleport(targetId);
            };
            _searchResultsBar.AddChild(btn);
        }

        var closeBtn = new Button { Text = "✕" };
        _uiTheme.StyleButton(closeBtn, primary: false);
        closeBtn.Pressed += () => _searchResultsBar.Visible = false;
        _searchResultsBar.AddChild(closeBtn);
    }

    private void ToggleWorldView()
    {
        if (_worldFrame is null) return;
        bool nowVisible = !_worldFrame.Visible;
        _worldFrame.Visible = nowVisible;
        if (_worldViewport is not null)
        {
            _worldViewport.RenderTargetUpdateMode = nowVisible
                ? SubViewport.UpdateMode.Always
                : SubViewport.UpdateMode.Disabled;
        }
        _terminalPanel.SetWorldViewVisible(nowVisible);
    }

    private bool IsPointerOverOverlayUi(Vector2 globalPos) =>
        (_menuHub is not null && _menuHub.IsPointInsideInteractiveUi(globalPos)) ||
        (_inventoryPanel is not null && _inventoryPanel.Visible && _inventoryPanel.GetGlobalRect().HasPoint(globalPos)) ||
        (_shopPanel is not null && _shopPanel.Visible && _shopPanel.GetGlobalRect().HasPoint(globalPos)) ||
        (_authOverlay is not null && _authOverlay.Visible && _authOverlay.GetGlobalRect().HasPoint(globalPos));

    private bool AnyTextInputHasFocus() =>
        (_devToolsBar is not null && _devToolsBar.HasInputFocus) ||
        (_menuHub is not null && _menuHub.HasAnyInputFocus()) ||
        (_jumpInput is not null && _jumpInput.HasFocus()) ||
        (_terminalPanel is not null && _terminalPanel.HasInputFocus) ||
        (_conversationPanel is not null && _conversationPanel.HasInputFocus);

    private bool IsAnyPopupMenuVisible() =>
        (_devToolsBar is not null && _devToolsBar.IsAnyMenuPopupVisible) ||
        (_menuHub is not null && _menuHub.IsAnyPopupVisible()) ||
        (_conversationPanel is not null && _conversationPanel.IsChannelPopupVisible);

    private void HandleAutoFocusPointerEvent(InputEvent @event)
    {
        if (@event is InputEventMouseButton mb)
        {
            if (mb.ButtonIndex != MouseButton.Left)
                return;

            if (mb.Pressed)
            {
                if (mb.DoubleClick || IsAnyPopupMenuVisible())
                {
                    _clickFocusTracker.Cancel();
                    return;
                }

                _clickFocusTracker.BeginPress(mb.Position, Time.GetTicksMsec());
            }
            else if (_clickFocusTracker.TryCompleteClick(mb.Position, Time.GetTicksMsec(), mb.DoubleClick))
            {
                var clickPos = mb.Position;
                Callable.From(() => ApplyAutoFocusForClick(clickPos)).CallDeferred();
            }
        }
        else if (@event is InputEventMouseMotion mm && _clickFocusTracker.IsTracking)
        {
            _clickFocusTracker.UpdateMotion(mm.Position);
        }
    }

    private void ApplyAutoFocusForClick(Vector2 clickPos)
    {
        if (IsAnyPopupMenuVisible() || IsPointerOverOverlayUi(clickPos))
            return;

        var target = ClickToFocusTracker.ResolveTarget(
            clickPos,
            _conversationPanel.GetGlobalRect(),
            _terminalPanel.GetGlobalRect(),
            _worldFrame.Visible ? _worldFrame.GetGlobalRect() : new Rect2(),
            _statsPanel.GetGlobalRect(),
            _mapPanel.GetGlobalRect());

        switch (target)
        {
            case AutoFocusTarget.ChatInput:
                if (_conversationPanel.HasSelectedChatText || _conversationPanel.IsInteractiveComposerControlAt(clickPos))
                    return;
                _conversationPanel.FocusMessageInput();
                break;

            case AutoFocusTarget.TerminalInput:
                if (_jumpInput is not null && _jumpInput.GetGlobalRect().HasPoint(clickPos))
                    return;
                if (_terminalPanel.GetGlobalRect().HasPoint(clickPos) && _terminalPanel.HasSelectedLogText)
                    return;
                _terminalPanel.FocusInput();
                break;
        }
    }

    public override void _Input(InputEvent @event)
    {
        HandleAutoFocusPointerEvent(@event);

        if (@event is InputEventKey key)
        {
            if (AnyTextInputHasFocus())
            {
                if (key.Pressed && key.Keycode == Key.Escape)
                {
                    _devToolsBar?.ReleaseInputFocus();
                    _menuHub?.ReleaseAllInputFocus();
                    _jumpInput?.ReleaseFocus();
                    _terminalPanel?.ReleaseInputFocus();
                    _conversationPanel?.ReleaseInputFocus();
                }
                return;
            }

            if (key.Pressed && !key.Echo)
            {
                switch (key.Keycode)
                {
                    case Key.Q: _orbitIndex = (_orbitIndex + 3) % 4; break;
                    case Key.E: _orbitIndex = (_orbitIndex + 1) % 4; break;

                    case Key.W: case Key.Up:    TryStep(CardinalDirs[_orbitIndex], silentIfNoExit: true); break;
                    case Key.D: case Key.Right: TryStep(CardinalDirs[(_orbitIndex + 1) % 4], silentIfNoExit: true); break;
                    case Key.S: case Key.Down:  TryStep(CardinalDirs[(_orbitIndex + 2) % 4], silentIfNoExit: true); break;
                    case Key.A: case Key.Left:  TryStep(CardinalDirs[(_orbitIndex + 3) % 4], silentIfNoExit: true); break;

                    case Key.Space:  TryStep("U", silentIfNoExit: false); break;
                    case Key.Shift:  TryStep("D", silentIfNoExit: false); break;
                }
            }
            return;
        }

        if (@event is InputEventMouseButton mb)
        {
            // Never zoom/drag/pick the 3D world when the world view is collapsed or the cursor is over a floating menu/overlay
            if (_worldFrame.Visible && !IsPointerOverOverlayUi(mb.Position) && !IsAnyPopupMenuVisible())
            {
                var vpRect = _worldViewportContainer.GetGlobalRect();
                if (vpRect.HasPoint(mb.Position))
                {
                    if (mb.Pressed && mb.ButtonIndex == MouseButton.Left && _glideProgress >= 1f)
                    {
                        var localPos = mb.Position - vpRect.Position;
                        var pickedDir = _directionArrows.TryPickDirection(_camera, localPos);
                        if (!string.IsNullOrEmpty(pickedDir))
                        {
                            TryStep(pickedDir);
                            return;
                        }
                    }
                    else if (mb.ButtonIndex == MouseButton.Right || mb.ButtonIndex == MouseButton.Middle)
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
                else if (!mb.Pressed && (mb.ButtonIndex == MouseButton.Right || mb.ButtonIndex == MouseButton.Middle))
                {
                    _isDragging = false;
                }
            }
            else if (!mb.Pressed && (mb.ButtonIndex == MouseButton.Right || mb.ButtonIndex == MouseButton.Middle))
            {
                _isDragging = false;
            }
        }
        else if (@event is InputEventMouseMotion mm)
        {
            if (_isDragging)
            {
                _dragAccum += mm.Relative;
                if (_dragAccum.X > 65f) { _orbitIndex = (_orbitIndex + 1) % 4; _dragAccum.X = 0; }
                else if (_dragAccum.X < -65f) { _orbitIndex = (_orbitIndex + 3) % 4; _dragAccum.X = 0; }
            }
            else
            {
                var vpRect = _worldViewportContainer.GetGlobalRect();
                if (vpRect.HasPoint(mm.Position))
                {
                    _directionArrows.UpdateHover(_camera, mm.Position - vpRect.Position);
                }
            }
        }
    }

    public override void _Process(double delta)
    {
        float dt = (float)delta;
        _time += dt;

        // Drain server events on Godot main thread
        while (_statusQueue.TryDequeue(out var msg))
            _terminalPanel.AppendBbcodeLine(msg);

        while (_terminalQueue.TryDequeue(out var termEvt))
            _terminalPanel.AppendTerminalEvent(termEvt);

        while (_charStateQueue.TryDequeue(out var charState))
        {
            _lastCharState = charState;
            _localPlayerName = charState.Name;
            _statsPanel.ApplyState(charState);
            _menuHub.ApplyCharacterState(charState);
            _inventoryPanel.ApplyCharacterState(charState);
            _shopPanel.SetSellableInventory(charState.Inventory, charState.TotalCopper);
            _actorWheel.UpdateCharacterCapabilities(charState);
            _conversationPanel.SetLocalPlayerName(charState.Name);
            _playerAvatar.UpdateIdentity(charState.Name, charState.Level);
            _playerAvatar.SetHealth(charState.CurrentHp, charState.MaxHp, animateTrail: true);
            _activeTargetInstanceId = charState.InCombat ? charState.CombatTargetInstanceId : "";
            _activeTargetName = charState.InCombat ? charState.CombatTargetName : "";
            RefreshTargetHighlights();
        }

        while (_partyStateQueue.TryDequeue(out var partyEvt))
            _statsPanel.ApplyPartyState(partyEvt);

        while (_almanacQueue.TryDequeue(out var almanacRes))
            _menuHub.ApplyAlmanacSearchResults(almanacRes);

        while (_globalMapQueue.TryDequeue(out var globalMap))
        {
            _mapPanel.ApplyGlobalMap(globalMap);
            _autoNavigator.SyncFromGlobalMap(globalMap);
        }

        // Periodic Auto-Navigator & MegaMUD Automation Engine tick (1.0s cadence)
        _autoTickAccum += dt;
        if (_autoTickAccum >= AutomationTickIntervalSec && _webSocket.IsConnected && _currentRoom is not null)
        {
            _autoTickAccum = 0f;
            float hpPct = _lastCharState is not null && _lastCharState.MaxHp > 0
                ? (_lastCharState.CurrentHp * 100f) / _lastCharState.MaxHp
                : 100f;
            bool inCombat = _lastCharState?.InCombat ?? false;

            if (_automationProfile.MasterEnabled && _lastCharState is not null)
            {
                var snap = AutomationSnapshot.FromProto(_lastCharState, _currentRoom);
                var decision = _automationEngine.EvaluateTick(snap, _automationProfile);
                _menuHub.ApplyAutomationDecision(decision);
                if (!string.IsNullOrWhiteSpace(decision.Command))
                    OnTerminalCommandSubmitted(decision.Command);
            }
            else if (_autoNavigator.IsActive && !_moveInFlight && _glideProgress >= 1f)
            {
                string? nextDir = _autoNavigator.StepNext(_currentRoom.RoomId, inCombat, hpPct);
                if (!string.IsNullOrEmpty(nextDir))
                    TryStep(nextDir, silentIfNoExit: true);
            }
        }

        while (_roomActorQueue.TryDequeue(out var actorEvt))
        {
            HandleRoomActorEvent(actorEvt);
        }

        while (_exitRevealedQueue.TryDequeue(out var revealed))
        {
            if (_currentRoom is not null && revealed.RoomId.Equals(_currentRoom.RoomId, StringComparison.OrdinalIgnoreCase) && revealed.Exit is not null)
            {
                var existing = _currentRoom.Exits.FirstOrDefault(e => e.Direction.Equals(revealed.Exit.Direction, StringComparison.OrdinalIgnoreCase));
                if (existing is not null)
                {
                    existing.IsRevealed = true;
                }
                else
                {
                    _currentRoom.Exits.Add(revealed.Exit);
                }
                _directionArrows.RevealNewExit(revealed.Exit);
                if (_currentSnapshot is not null)
                {
                    _terminalPanel.UpdateExits(_currentSnapshot, _currentRoom);
                    _mapPanel.UpdateSnapshot(_currentSnapshot);
                }
            }
        }

        while (_chatQueue.TryDequeue(out var chatEvt))
            _conversationPanel.AppendChatEvent(chatEvt);

        int incomingMonsterIdx = 0;
        while (_swingQueue.TryDequeue(out var swingEvt))
        {
            // Stagger both multi-swing player rounds AND simultaneous attacks from multiple enemies
            float stagger;
            if (swingEvt.AttackerType.Equals("monster", StringComparison.OrdinalIgnoreCase))
            {
                stagger = incomingMonsterIdx * 0.18f;
                incomingMonsterIdx++;
            }
            else
            {
                stagger = Math.Clamp(swingEvt.SwingIndex, 0, 5) * 0.20f;
            }

            if (stagger <= 0.001f)
                ExecuteCombatSwingVisual(swingEvt);
            else
                _pendingSwings.Add((stagger, swingEvt));
        }

        for (int i = _pendingSwings.Count - 1; i >= 0; i--)
        {
            var item = _pendingSwings[i];
            float rem = item.DelayRemaining - dt;
            if (rem <= 0f)
            {
                _pendingSwings.RemoveAt(i);
                ExecuteCombatSwingVisual(item.Swing);
            }
            else
            {
                _pendingSwings[i] = (rem, item.Swing);
            }
        }

        while (_deniedQueue.TryDequeue(out var denied))
        {
            _moveInFlight = false;
            _glideProgress = 1f;
            _playerPos = new Vector3(0, AvatarGroundY, 0);
            _terminalPanel.AppendBbcodeLine($"[color=#f87171]{MudColorPalette.EscapeBbcode(denied.Reason)}[/color]");
        }

        while (_searchQueue.TryDequeue(out var searchRes))
            RenderSearchResults(searchRes);

        while (_snapshotQueue.TryDequeue(out var snap))
        {
            if (_glideProgress < 1f)
                _pendingSnapshotAfterGlide = snap;
            else
                ApplySnapshot(snap);
        }

        // Smooth 3/4 isometric diorama orbit & zoom
        float targetOrbit = Mathf.DegToRad(OrbitYawsDeg[_orbitIndex]);
        _currentOrbitRad = Mathf.LerpAngle(_currentOrbitRad, targetOrbit, Mathf.Min(1f, dt * 8.5f));
        _cameraZoomDist = Mathf.Lerp(_cameraZoomDist, _targetZoomDist, Mathf.Min(1f, dt * 9f));

        // Smooth hero walk glide across diorama bridge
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

        _playerAvatar.Position = _playerPos + new Vector3(0, stepHopY, 0);
        _playerAvatar.UpdatePresenceAndAnimation(inRoom: true, isAdjacent: false, time: _time, dt: dt);
        _playerLantern.Position = _playerAvatar.Position + new Vector3(0.4f, 2.2f, 0.4f);

        _directionArrows.Position = _playerPos;
        _directionArrows.Visible = _glideProgress >= 0.99f && _currentRoom is not null;
        _directionArrows.UpdateAnimation(_time, dt);

        UpdateActorHoverWheel(dt);

        float elevRad = Mathf.DegToRad(DioramaElevationDeg);
        float horizDist = MathF.Cos(elevRad) * _cameraZoomDist;
        float vertHeight = MathF.Sin(elevRad) * _cameraZoomDist;
        var camOffset = new Vector3(MathF.Sin(_currentOrbitRad) * horizDist, vertHeight, MathF.Cos(_currentOrbitRad) * horizDist);
        var lookTarget = _playerPos + new Vector3(0, 1.35f, 0);
        _camera.LookAtFromPosition(lookTarget + camOffset, lookTarget, Vector3.Up);

        foreach (var (sprite, baseX, phase) in _renderer.MistPuffs)
        {
            if (!IsInstanceValid(sprite)) continue;
            var p = sprite.Position;
            p.X = baseX + MathF.Sin(_time * 0.35f + phase) * 1.4f;
            sprite.Position = p;
        }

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

        _renderer.UpdateCameraOcclusion(_camera.GlobalPosition);
        _compass.SetHeading(_currentOrbitRad, CardinalDirs[_orbitIndex]);
        _pitchBadge.Text = $"3/4 Diorama ({CardinalDirs[_orbitIndex]}-Up) • WASD Move • Q/E Orbit • Scroll Zoom";
    }

    private void UpdateActorHoverWheel(float dt)
    {
        if (_currentRoom is null || _glideProgress < 0.99f || _isDragging)
        {
            _actorWheel.TickAutoHide(false, dt);
            return;
        }

        var vpRect = _worldViewportContainer.GetGlobalRect();
        var mouseGlobal = GetViewport().GetMousePosition();
        if (!vpRect.HasPoint(mouseGlobal))
        {
            _actorWheel.TickAutoHide(false, dt);
            return;
        }

        var localMouse = mouseGlobal - vpRect.Position;

        // If cursor is already over the open wheel or its flyout tooltip, keep it anchored & open
        if (_actorWheel.IsMouseOverWheel(localMouse))
        {
            _actorWheel.TickAutoHide(true, dt);
            return;
        }

        // Ray-pick any living actor in the current room OR the player's own avatar
        var (picked, isSelf) = TryPickCurrentRoomActor(localMouse);
        if (picked is not null)
        {
            _hoveredActor = picked;
            var screenPos = _camera.UnprojectPosition(picked.GlobalPosition + new Vector3(0f, 1.35f, 0f));
            var relation = isSelf
                ? ActionTargetRelation.Self
                : (picked.IsPlayer || !picked.Hostile)
                    ? ActionTargetRelation.Friendly
                    : ActionTargetRelation.Hostile;
            _actorWheel.ShowForActor(isSelf ? _localPlayerName : picked.EntityName, relation, screenPos);
            _actorWheel.TickAutoHide(true, dt);
        }
        else
        {
            _hoveredActor = null;
            _actorWheel.TickAutoHide(false, dt);
        }
    }

    private (AnimatedEntityCutout? Actor, bool IsSelf) TryPickCurrentRoomActor(Vector2 viewportMousePos)
    {
        if (_currentRoom is null) return (null, false);
        var rayOrigin = _camera.ProjectRayOrigin(viewportMousePos);
        var rayDir = _camera.ProjectRayNormal(viewportMousePos);

        AnimatedEntityCutout? best = null;
        bool bestIsSelf = false;
        float bestDist = 1.25f;

        // Check player's own avatar first
        if (IsInstanceValid(_playerAvatar))
        {
            var selfCenter = _playerAvatar.GlobalPosition + new Vector3(0f, 1.25f, 0f);
            var toSelf = selfCenter - rayOrigin;
            float along = toSelf.Dot(rayDir);
            if (along >= 0f)
            {
                float dist = (rayOrigin + rayDir * along).DistanceTo(selfCenter);
                if (dist < bestDist)
                {
                    bestDist = dist;
                    best = _playerAvatar;
                    bestIsSelf = true;
                }
            }
        }

        foreach (var ent in _renderer.Entities)
        {
            if (!IsInstanceValid(ent) || ent.IsDying || ent.IsDeadRemoved) continue;
            if (!ent.RoomId.Equals(_currentRoom.RoomId, StringComparison.OrdinalIgnoreCase)) continue;

            var center = ent.GlobalPosition + new Vector3(0f, 1.25f, 0f);
            var toCenter = center - rayOrigin;
            float along = toCenter.Dot(rayDir);
            if (along < 0f) continue;

            var closest = rayOrigin + rayDir * along;
            float dist = closest.DistanceTo(center);
            if (dist < bestDist)
            {
                bestDist = dist;
                best = ent;
                bestIsSelf = false;
            }
        }
        return (best, bestIsSelf);
    }

    public override void _ExitTree()
    {
        _services?.Dispose();
    }
}
