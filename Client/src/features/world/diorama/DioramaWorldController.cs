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
    private const string DefaultStartRoomId = "1/2140"; // Newhaven, Village Entrance

    private static readonly float[] OrbitYawsDeg = { 32f, 122f, -148f, -58f };
    private static readonly string[] CardinalDirs = { "N", "E", "S", "W" };

    // DI services
    private ServiceProvider? _services;
    private IWebSocketClient _webSocket = null!;
    private IWorldNavigationClient _navClient = null!;
    private IGameClient _gameClient = null!;
    private IAuthClient _authClient = null!;
    private IArtAssetRegistry _art = null!;
    private IObsidianGlassTheme _shellTheme = null!;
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

    // Multi-character live tab shell & per-session fields
    private bool _isChildTab;
    private bool _isTabActive = true;
    private Control? _externalSessionHost;
    private Control? _externalOverlayHost;
    private VBoxContainer _sessionRoot = null!;
    private Control _sessionStack = null!;
    private Control _overlayThemeRoot = null!;
    private readonly Dictionary<string, DioramaWorldController> _characterTabControllers = new(StringComparer.OrdinalIgnoreCase);
    private DioramaWorldController? _activeTabController;

    private event Action<DioramaWorldController, CharacterTabSession>? ChildEnteredRealm;
    private event Action<DioramaWorldController, string>? ChildEnterFailed;
    private event Action<string, int, int, int, int, int, string>? ChildVitalsUpdated;
    private event Action<DioramaWorldController, string, AuthLoginResponse>? ChildLoggedOut;
    private event Action<AlmanacSearchResponse>? ChildAlmanacResultsReceived;

    private bool _childAwaitingResume;
    private bool _childAwaitingEntry;
    private AccountCharacterSummaryProto? _childPendingExisting;
    private SelectCharacterRequest? _childPendingNewReq;
    private string _childPendingRealmName = "Silvermere";
    private int _childPendingRealmId = CharacterCreationLogic.RealmIdSilvermere;
    private string _childPendingRoomId = DefaultStartRoomId;

    // 4 Dedicated MUD Panels + Top Developer Tools Bar (Debug-only) + P0 Overlays + Actor Hover Wheel
    private Control _workspaceRoot = null!;
    private RealmCharacterTabBar _realmTabBar = null!;
    private GlobalMenuHub _globalMenuHub = null!;
    private GlobalUiPreferencesData _globalUiPrefs = new();
    private DashboardGridWorkspace _dashboardGrid = null!;
    private UiPreferencesData _uiPrefs = new();
    private string _activeCharacterPrefsKey = "";
    private string _uiPrefsLoadedForKey = "";
    private DeveloperToolsBar? _devToolsBar;
    private TopLeftMenuHub _menuHub = null!;
    private InventoryEquipmentPanel _inventoryPanel = null!;
    private CharacterAbilitiesPanel _abilitiesPanel = null!;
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
    private Vector3 _playerRestPos = new(0, AvatarGroundY, 0);
    private PartyStateEvent? _currentPartyState;
    private bool _lowManaPartyAnnounced;
    private string _lastAutoRankPartyId = string.Empty;
    private Vector3 _glideFrom = new(0, AvatarGroundY, 0);
    private Vector3 _glideTo = new(0, AvatarGroundY, 0);
    private float _glideProgress = 1f;

    private bool _isDragging;
    private Vector2 _dragAccum;
    private float _time;
    private readonly ClickToFocusTracker _clickFocusTracker = new();

    /// <summary>Configures this controller as a child character tab mounted inside the primary shell's stack.</summary>
    private void ConfigureAsChildTab(Control sessionHost, Control overlayHost, IObsidianGlassTheme shellTheme, string serverUrl)
    {
        _isChildTab = true;
        _isTabActive = false;
        _externalSessionHost = sessionHost;
        _externalOverlayHost = overlayHost;
        _shellTheme = shellTheme;
        // Dedicated per-tab theme instance so switching between tabs with different themes never restyles cards.
        _uiTheme = new ObsidianGlassStyleFactory();
        ServerWebSocketUrl = serverUrl;
    }

    public override void _Ready()
    {
        if (!_isChildTab)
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
        }

        _services = ServiceCompositionRoot.Build();
        _webSocket = _services.GetRequiredService<IWebSocketClient>();
        _navClient = _services.GetRequiredService<IWorldNavigationClient>();
        _gameClient = _services.GetRequiredService<IGameClient>();
        _authClient = _services.GetRequiredService<IAuthClient>();
        _art = _services.GetRequiredService<IArtAssetRegistry>();
        if (!_isChildTab)
        {
            _shellTheme = _services.GetRequiredService<IObsidianGlassTheme>();
            // Dedicated per-tab theme instance for this tab's 5 cards & overlays; outer shell uses _shellTheme.
            _uiTheme = new ObsidianGlassStyleFactory();
        }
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

        if (!_isChildTab)
        {
            // Show only the Login gate on launch; hide world/terminal/character panes until Enter Realm.
            _authOverlay.Open(AuthOverlayTab.Login, requireAuthentication: true);
            _ = ConnectAndEnterWorldAsync();
        }
        else
        {
            _authClient.LoginResponseReceived += OnChildResumeResponse;
            _authClient.AuthErrorReceived += OnChildAuthError;
            _authClient.CharacterEnteredRealm += OnChildCharacterEnteredRealm;
            SetTabActive(false);
        }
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
        // Only entity actor cutouts are loaded; the 3D world itself uses zero terrain/environment assets.
        _art.Preload(
            (ArtCategory.Monsters, "shadow_wolf"),
            (ArtCategory.Monsters, "orc_rogue"),
            (ArtCategory.Npcs, "player_hero")
        );
        foreach (string itemKey in ItemArtResolver.AllAssetKeys)
        {
            _art.TryGet(ArtCategory.Items, itemKey);
        }
    }

    private void BuildMultiPaneLayout()
    {
        _uiPrefs = new UiPreferencesData();
        _activeCharacterPrefsKey = "";

        if (!_isChildTab)
        {
            // Login, Character Selection, and Character Creation always use the Obsidian Glass theme.
            // Per-character UI preferences are loaded only once a character enters the realm.
            _shellTheme.SetTheme(UiThemePreset.ObsidianGlass);

            var canvas = new CanvasLayer();
            AddChild(canvas);

            // Stage canvas background (tracked on the lightweight outer shell theme)
            var bgRect = new ColorRect
            {
                AnchorRight = 1,
                AnchorBottom = 1,
                Color = _shellTheme.ActivePalette.StageBg,
            };
            _shellTheme.RegisterStageBackground(bgRect);
            canvas.AddChild(bgRect);

            // Floating outer margin container (~12px padding around all panes).
            // Deliberately NOT registered on _shellTheme so switching tabs never triggers a full-tree Theme cascade.
            var outerMargin = new MarginContainer
            {
                AnchorRight = 1,
                AnchorBottom = 1,
                Visible = false,
            };
            _workspaceRoot = outerMargin;
            outerMargin.AddThemeConstantOverride("margin_left", ObsidianGlassTokens.PaneGutterPx);
            outerMargin.AddThemeConstantOverride("margin_right", ObsidianGlassTokens.PaneGutterPx);
            outerMargin.AddThemeConstantOverride("margin_top", ObsidianGlassTokens.PaneGutterPx);
            outerMargin.AddThemeConstantOverride("margin_bottom", ObsidianGlassTokens.PaneGutterPx);
            canvas.AddChild(outerMargin);

            // Root vertical layout: Realm/Character Tab Bar + Active Character Session Stack
            var rootVBox = new VBoxContainer
            {
                SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
                SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            };
            rootVBox.AddThemeConstantOverride("separation", ObsidianGlassTokens.PaneGutterPx);
            outerMargin.AddChild(rootVBox);

            // Two-tier Realm & Character Tab Bar (with top-right Global icon-only menu button)
            _globalUiPrefs = UiPreferencesStore.LoadGlobal();
            _realmTabBar = new RealmCharacterTabBar(_shellTheme);
            _realmTabBar.ApplyDisplayOptions(_globalUiPrefs.CharacterTabs);
            _realmTabBar.CharacterTabSelected += OnCharacterTabSelected;
            _realmTabBar.AddCharacterRequested += OnAddCharacterTabRequested;
            _realmTabBar.GlobalMenuToggled += () =>
            {
                _activeTabController?.CloseMenusForGlobalToggle();
                _globalMenuHub?.ToggleExpanded();
            };
            rootVBox.AddChild(_realmTabBar);

            // Stack hosting one live per-character session view per logged-in tab, mounted inside the Character Card
            _sessionStack = new Control
            {
                Name = "CharacterSessionStack",
                SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
                SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            };
            _sessionStack.SetAnchorsAndOffsetsPreset(Control.LayoutPreset.FullRect);
            _realmTabBar.CharacterContentHost.AddChild(_sessionStack);
        }

        // Per-character root container (Settings/Logout Bar + 10x10 Snap-to-Grid Dashboard)
        _sessionRoot = new VBoxContainer
        {
            Name = _isChildTab ? "ChildCharacterSessionRoot" : "PrimaryCharacterSessionRoot",
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
        };
        _sessionRoot.SetAnchorsAndOffsetsPreset(Control.LayoutPreset.FullRect);
        _sessionRoot.AddThemeConstantOverride("separation", ObsidianGlassTokens.PaneGutterPx);
        _uiTheme.RegisterThemedRoot(_sessionRoot);
        (_isChildTab ? _externalSessionHost! : _sessionStack).AddChild(_sessionRoot);

        // Per-character action strip hosting the expandable Settings, Dev Tools, and Logout buttons
        _topMenuHost = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        _topMenuHost.AddThemeConstantOverride("separation", 6);
        _sessionRoot.AddChild(_topMenuHost);

        // Interactive 10x10 Snap-to-Grid Workspace hosting all 5 resizable & repositionable cards
        // Card placement, layout lock, and character pill order are client-wide (shared across all characters).
        var globalPrefs = UiPreferencesStore.LoadGlobal();
        _globalUiPrefs = globalPrefs;
        _dashboardGrid = new DashboardGridWorkspace(_uiTheme)
        {
            IsLocked = globalPrefs.LayoutLocked,
        };
        _dashboardGrid.SetLayout(UiPreferencesStore.ExtractValidLayoutOrDefault(globalPrefs), notify: false);
        _dashboardGrid.LayoutChanged += OnDashboardLayoutChanged;
        _sessionRoot.AddChild(_dashboardGrid);

        // =====================================================================
        // CARD 1: 2.5D World Scenery Viewport
        // =====================================================================
        _worldFrame = new PanelContainer
        {
            Name = "WorldSceneryCard",
        };

        var worldClip = new PanelContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            ClipChildren = CanvasItem.ClipChildrenMode.AndDraw,
        };
        _worldFrame.AddChild(worldClip);

        var worldVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
        };
        worldVBox.AddThemeConstantOverride("separation", 0);
        worldClip.AddChild(worldVBox);

        // Compact draggable header bar with live theme material texture for moving the World Scenery card
        var worldHeaderPanel = new PanelContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        var worldHeaderHost = _uiTheme.ApplyFloatingPane(
            worldHeaderPanel,
            accent: ObsidianSpecularAccent.Cyan,
            headerHeightPx: 0,
            contentMarginH: 10,
            contentMarginV: 4,
            cornerRadius: 0);
        var worldHeaderRow = _uiTheme.CreatePaneHeader("WORLD SCENERY", out _, "Drag to move", ObsidianSpecularAccent.Cyan);
        worldHeaderHost.AddChild(worldHeaderRow);
        worldVBox.AddChild(worldHeaderPanel);

        var worldPane = new Control
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            ClipContents = true,
        };
        worldVBox.AddChild(worldPane);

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

        // Crisp 1px border overlay above the 3D viewport edges
        var worldBorderOverlay = new Panel
        {
            AnchorRight = 1,
            AnchorBottom = 1,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        _worldFrame.AddChild(worldBorderOverlay);
        _uiTheme.RegisterWorldFrame(_worldFrame, worldClip, worldBorderOverlay);

        _dashboardGrid.RegisterCard(DashboardGridLayoutLogic.WorldCardId, _worldFrame, worldHeaderRow);

        // =====================================================================
        // CARD 2: World Terminal
        // =====================================================================
        _terminalPanel = new MudTerminalPanel(_uiTheme);
        _terminalPanel.CommandSubmitted += OnTerminalCommandSubmitted;
        _terminalPanel.ExitDirectionClicked += dir => TryStep(dir);
        _terminalPanel.ToggleWorldViewRequested += ToggleWorldView;
        _dashboardGrid.RegisterCard(DashboardGridLayoutLogic.TerminalCardId, _terminalPanel, _terminalPanel.DragHandleControl);

        // =====================================================================
        // CARD 3: Character & Party
        // =====================================================================
        _statsPanel = new CharacterStatsPanel(_uiTheme, _art);
        _statsPanel.ApplyPillOrder(_globalUiPrefs.CharacterPillOrder);
        _statsPanel.PillOrderChanged += OnCharacterPillOrderChanged;
        _statsPanel.CommandRequested += OnTerminalCommandSubmitted;
        _statsPanel.InventoryToggleRequested += () =>
        {
            _inventoryPanel.ToggleWindow();
            _statsPanel.SetInventoryOpenState(_inventoryPanel.Visible);
        };
        _statsPanel.StatsToggleRequested += () =>
        {
            _abilitiesPanel.ToggleWindow();
            _statsPanel.SetStatsOpenState(_abilitiesPanel.Visible);
        };
        _statsPanel.OnXpGained += xpGain =>
        {
            CombatVfxOverlay.SpawnFloatingXpPopup(_worldViewport, _playerPos, xpGain);
        };
        _dashboardGrid.RegisterCard(DashboardGridLayoutLogic.CharacterCardId, _statsPanel, _statsPanel.DragHandleControl);

        // =====================================================================
        // CARD 4: Interactive World Map
        // =====================================================================
        _mapPanel = new WorldMapPanel(_uiTheme);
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
        _dashboardGrid.RegisterCard(DashboardGridLayoutLogic.MapCardId, _mapPanel, _mapPanel.DragHandleControl);

        // =====================================================================
        // CARD 5: Conversations
        // =====================================================================
        _conversationPanel = new ConversationPanel(_uiTheme);
        _conversationPanel.ChatSubmitted += OnChatSubmitted;
        _dashboardGrid.RegisterCard(DashboardGridLayoutLogic.ConversationsCardId, _conversationPanel, _conversationPanel.DragHandleControl);

        // P0 Floating Overlay Layer: Expandable Top-Left Settings Hub (F-038) + Expandable Dev Tools,
        // Inventory/Equipment (F-014), Shop Vendor (F-015), Global Menu Hub, and Auth Overlay (F-004/F-005)
        if (!_isChildTab)
        {
            var overlayLayer = new CanvasLayer { Layer = 10 };
            AddChild(overlayLayer);

            _overlayThemeRoot = new Control
            {
                MouseFilter = Control.MouseFilterEnum.Ignore,
            };
            _overlayThemeRoot.SetAnchorsAndOffsetsPreset(Control.LayoutPreset.FullRect);
            overlayLayer.AddChild(_overlayThemeRoot);
        }
        else
        {
            _overlayThemeRoot = _externalOverlayHost!;
        }

        _menuHub = new TopLeftMenuHub(_uiTheme) { Visible = false };
        _uiTheme.RegisterThemedRoot(_menuHub);
        _menuHub.MountTopButtonBarInto(_topMenuHost);
        _menuHub.CustomizeUiTab.SetLayoutLocked(_globalUiPrefs.LayoutLocked);
        _menuHub.CommandRequested += OnTerminalCommandSubmitted;
        _menuHub.AutomationProfileChanged += profile =>
        {
            profile.Party = _menuHub.PartyTab.Settings.Clone();
            _automationProfile = profile;
        };
        _menuHub.PartySettingsChanged += OnPartySettingsChanged;
        _menuHub.LogoutRequested += OnLogoutToCharacterSelectRequested;
        _authClient.LeftRealmReceived += OnLeftRealmCompleted;
        _menuHub.ThemeSelected += OnUiThemeSelected;
        _menuHub.ResetLayoutRequested += () => _dashboardGrid.ResetToDefaultLayout();
        _menuHub.LayoutLockChanged += OnLayoutLockChanged;
        if (!_isChildTab)
        {
            _menuHub.HubExpandedChanged += expanded =>
            {
                if (expanded && _globalMenuHub is not null && _globalMenuHub.IsExpanded)
                    _globalMenuHub.SetExpanded(false);
            };
        }
        _overlayThemeRoot.AddChild(_menuHub);
        _statsPanel.BindXpRateTracker(_menuHub.RealmStatsTab.XpTracker);
        _statsPanel.ResetXpRateRequested += () =>
        {
            if (_webSocket.IsConnected)
                _ = _gameClient.SendCommandAsync("exp reset");
        };

#if DEBUG
        if (OS.IsDebugBuild())
        {
            _devToolsBar = new DeveloperToolsBar(_uiTheme);
            _devToolsBar.TeleportRequested += RequestTeleport;
            _devToolsBar.JumpOrSearchRequested += OnJumpOrSearchSubmitted;
            _devToolsBar.CommandRequested += OnTerminalCommandSubmitted;
            _devToolsBar.AlmanacSearchRequested += req =>
            {
                if (_webSocket.IsConnected)
                    _ = _gameClient.SearchAlmanacAsync(req);
            };
            _menuHub.AttachDevTools(_devToolsBar);
        }
#endif

        _inventoryPanel = new InventoryEquipmentPanel(_uiTheme, _art) { Visible = false };
        _uiTheme.RegisterThemedRoot(_inventoryPanel);
        _inventoryPanel.CommandRequested += OnTerminalCommandSubmitted;
        _inventoryPanel.Closed += () => _statsPanel.SetInventoryOpenState(false);
        _overlayThemeRoot.AddChild(_inventoryPanel);

        _abilitiesPanel = new CharacterAbilitiesPanel(_uiTheme) { Visible = false };
        _uiTheme.RegisterThemedRoot(_abilitiesPanel);
        _abilitiesPanel.Closed += () => _statsPanel.SetStatsOpenState(false);
        _overlayThemeRoot.AddChild(_abilitiesPanel);

        _shopPanel = new ShopVendorPanel(_uiTheme) { Visible = false };
        _uiTheme.RegisterThemedRoot(_shopPanel);
        _shopPanel.CommandRequested += OnTerminalCommandSubmitted;
        _overlayThemeRoot.AddChild(_shopPanel);

        if (!_isChildTab)
        {
            // Top-right account-wide Global Menu Hub (Atlas + UI tab for Character Tabs customization)
            _globalMenuHub = new GlobalMenuHub(_shellTheme, art: _art) { Visible = false };
            _shellTheme.RegisterThemedRoot(_globalMenuHub);
            _globalMenuHub.SetAnchorButton(_realmTabBar.GlobalMenuButton);
            _globalMenuHub.UiTab.SetDisplayOptions(_globalUiPrefs.CharacterTabs);
            _globalMenuHub.OnAlmanacSearchRequested += req =>
            {
                var target = _activeTabController ?? this;
                if (target._webSocket.IsConnected)
                    _ = target._gameClient.SearchAlmanacAsync(req);
            };
            _globalMenuHub.TabDisplayOptionsChanged += OnCharacterTabDisplayOptionsChanged;
            _globalMenuHub.CommandRequested += cmd =>
            {
                var target = _activeTabController ?? this;
                target.OnTerminalCommandSubmitted(cmd);
            };
            _globalMenuHub.ExpandedChanged += expanded => _realmTabBar.SetGlobalMenuOpen(expanded);
            _overlayThemeRoot.AddChild(_globalMenuHub);

            // Auth overlay (Login / Character Select / Creation) stays permanently in Obsidian Glass
            // and is isolated from _shellTheme so cross-theme tab switches never touch its controls.
            var authTheme = new ObsidianGlassStyleFactory();
            _authOverlay = new AuthOverlayPanel(authTheme) { Visible = false };
            authTheme.RegisterThemedRoot(_authOverlay);
            _authOverlay.BindAuthClient(_authClient);
            _authOverlay.OnCharacterEnteredRealmSession += session =>
            {
                _localPlayerName = session.Name.Trim();
                _devToolsBar?.SetLocalPlayerName(_localPlayerName);
                _characterTabControllers[session.CharacterKey] = this;
                _realmTabBar.UpsertCharacterSession(session, activate: true);
                _workspaceRoot.Visible = true;
                _globalMenuHub.Visible = true;
                ActivateCharacterTab(session.CharacterKey);
                _terminalPanel.AppendBbcodeLine($"[color=#00aa00]Entered {MudColorPalette.EscapeBbcode(session.RealmName)} as {MudColorPalette.EscapeBbcode(session.Name)}.[/color]");
                if (_webSocket.IsConnected)
                {
                    _ = _navClient.EnterWorldAsync(string.IsNullOrWhiteSpace(session.RoomId) ? DefaultStartRoomId : session.RoomId);
                }
            };
            _authOverlay.OnAdditionalExistingCharacterRequested += OnAdditionalExistingCharacterRequested;
            _authOverlay.OnAdditionalNewCharacterRequested += OnAdditionalNewCharacterRequested;
            _overlayThemeRoot.AddChild(_authOverlay);
        }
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
            OffsetLeft = -400, OffsetTop = -30, OffsetRight = -12, OffsetBottom = -8,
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
            BackgroundColor = new Color(0.115f, 0.122f, 0.132f),
            AmbientLightSource = Godot.Environment.AmbientSource.Color,
            AmbientLightColor = new Color(0.74f, 0.77f, 0.82f),
            AmbientLightEnergy = 0.95f,
            FogEnabled = true,
            FogMode = Godot.Environment.FogModeEnum.Exponential,
            FogLightColor = new Color(0.115f, 0.122f, 0.132f),
            FogDensity = 0.011f,
            GlowEnabled = true,
            GlowIntensity = 0.35f,
            GlowBloom = 0.12f,
            TonemapMode = Godot.Environment.ToneMapper.Aces,
            TonemapExposure = 1.05f,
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
                _statusQueue.Enqueue("[color=#00aa00]Connected to MUD: Reimagined Server! Please sign in to enter Newhaven.[/color]");
                await _authClient.RequestCatalogAsync();
#if DEBUG
                await _authClient.DevLoginAsync();
#endif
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
        if (!_webSocket.IsConnected) return;
        _autoNavigator.Stop();
        // Request server-authoritative 10-second kneel-to-exit countdown (with 30s combat cooldown check).
        // Do not switch back to Character Select until the server emits auth.leave_realm_response.
        _ = _authClient.LeaveRealmAsync();
    }

    private void OnLeftRealmCompleted(AuthLoginResponse response)
    {
        if (!response.Success) return;
        Callable.From(() =>
        {
            _autoNavigator.Stop();
            _activeTargetInstanceId = "";
            _activeTargetName = "";
            _inventoryPanel.Visible = false;
            _statsPanel.SetInventoryOpenState(false);
            _abilitiesPanel.Visible = false;
            _statsPanel.SetStatsOpenState(false);
            _shopPanel.Visible = false;

            string departingKey = _activeCharacterPrefsKey;
            if (_isChildTab)
            {
                SetTabActive(false);
                ChildLoggedOut?.Invoke(this, departingKey, response);
                return;
            }

            HandleTabLoggedOut(this, departingKey, response);
        }).CallDeferred();
    }

    private void HandleTabLoggedOut(DioramaWorldController controller, string departingKey, AuthLoginResponse response)
    {
        if (!string.IsNullOrEmpty(departingKey))
        {
            _characterTabControllers.Remove(departingKey);
        }

        if (controller._isChildTab)
        {
            controller.DisposeChildTab();
        }
        else
        {
            controller.SetTabActive(false);
            controller._activeCharacterPrefsKey = "";
            controller._uiPrefsLoadedForKey = "";
        }

        var nextSession = !string.IsNullOrEmpty(departingKey)
            ? _realmTabBar.RemoveCharacterSession(departingKey)
            : null;

        if (nextSession is not null && _characterTabControllers.ContainsKey(nextSession.CharacterKey))
        {
            ActivateCharacterTab(nextSession.CharacterKey);
            return;
        }

        _activeTabController = null;
        _workspaceRoot.Visible = false;
        _menuHub.Visible = false;
        _globalMenuHub.SetExpanded(false);
        _globalMenuHub.Visible = false;
        _activeCharacterPrefsKey = "";
        // Always return to Obsidian Glass for Character Select, Creation, and Login screens
        _shellTheme.SetTheme(UiThemePreset.ObsidianGlass);
        _authOverlay.ReturnToCharacterSelect(sendLeaveRealm: false);
    }

    private void CloseMenusForGlobalToggle()
    {
        if (_menuHub is not null && _menuHub.IsExpanded) _menuHub.SetExpanded(false);
        if (_menuHub is not null && _menuHub.IsDevToolsExpanded) _menuHub.SetDevToolsExpanded(false);
    }

    private void SetTabActive(bool active)
    {
        _isTabActive = active;
        if (_sessionRoot is not null && IsInstanceValid(_sessionRoot))
        {
            _sessionRoot.Visible = active;
        }
        if (_menuHub is not null && IsInstanceValid(_menuHub))
        {
            if (!active)
            {
                _menuHub.SetExpanded(false);
                _menuHub.SetDevToolsExpanded(false);
            }
            _menuHub.Visible = active;
        }
        if (!active)
        {
            if (_inventoryPanel is not null && IsInstanceValid(_inventoryPanel)) _inventoryPanel.Visible = false;
            if (_statsPanel is not null && IsInstanceValid(_statsPanel)) _statsPanel.SetInventoryOpenState(false);
            if (_abilitiesPanel is not null && IsInstanceValid(_abilitiesPanel)) _abilitiesPanel.Visible = false;
            if (_statsPanel is not null && IsInstanceValid(_statsPanel)) _statsPanel.SetStatsOpenState(false);
            if (_shopPanel is not null && IsInstanceValid(_shopPanel)) _shopPanel.Visible = false;
        }
        if (_worldViewport is not null && IsInstanceValid(_worldViewport))
        {
            bool shouldRender = active && (_worldFrame?.Visible ?? true);
            _worldViewport.RenderTargetUpdateMode = shouldRender
                ? SubViewport.UpdateMode.Always
                : SubViewport.UpdateMode.Disabled;
        }
    }

    private void ActivateCharacterTab(string characterKey)
    {
        if (!_characterTabControllers.TryGetValue(characterKey, out var target))
        {
            return;
        }

        if (target == _activeTabController && _workspaceRoot.Visible)
        {
            return;
        }

        _activeTabController = target;
        // Hide primary session if it is not the target
        if (target != this)
        {
            SetTabActive(false);
        }

        foreach (var (key, ctrl) in _characterTabControllers)
        {
            bool isTarget = string.Equals(key, characterKey, StringComparison.OrdinalIgnoreCase);
            ctrl.SetTabActive(isTarget);
        }

        target.ApplyCharacterUiPreferences(characterKey);
        _workspaceRoot.Visible = true;
        _globalMenuHub.Visible = true;
    }

    private void OnCharacterTabSelected(CharacterTabSession session)
    {
        if (session is null) return;
        // Pure client-side tab switch — zero reconnecting, zero server round-trips.
        ActivateCharacterTab(session.CharacterKey);
    }

    private void OnAddCharacterTabRequested()
    {
        _activeTabController?.CloseMenusForGlobalToggle();
        _globalMenuHub?.SetExpanded(false);
        if (_characterTabControllers.Count > 0)
        {
            _authOverlay.OpenForAdditionalCharacter(_characterTabControllers.Keys);
        }
        else
        {
            _authOverlay.Open(AuthOverlayTab.CharacterCreation, requireAuthentication: false);
        }
    }

    private void OnAdditionalExistingCharacterRequested(AccountCharacterSummaryProto chosen)
    {
        if (_characterTabControllers.ContainsKey(chosen.FullName))
        {
            _authOverlay.CloseAfterAdditionalCharacterEntered();
            _realmTabBar.Logic.SelectCharacter(chosen.FullName);
            ActivateCharacterTab(chosen.FullName);
            return;
        }

        string token = _authOverlay.SessionToken;
        if (string.IsNullOrWhiteSpace(token))
        {
            _authOverlay.ShowAdditionalCharacterError("Account session token unavailable. Please sign in again.");
            return;
        }

        var child = CreateChildTabController();
        child._childPendingExisting = chosen;
        child._childPendingRealmId = chosen.RealmId > 0 ? chosen.RealmId : CharacterCreationLogic.RealmIdSilvermere;
        child._childPendingRealmName = string.IsNullOrWhiteSpace(chosen.RealmName) ? "Silvermere" : chosen.RealmName;
        child._childPendingRoomId = chosen.MapId > 0 && chosen.RoomId > 0 ? $"{chosen.MapId}/{chosen.RoomId}" : DefaultStartRoomId;
        _ = child.ConnectAndResumeForChildAsync(token);
    }

    private void OnAdditionalNewCharacterRequested(SelectCharacterRequest request, string realmName)
    {
        string token = _authOverlay.SessionToken;
        if (string.IsNullOrWhiteSpace(token))
        {
            _authOverlay.ShowAdditionalCharacterError("Account session token unavailable. Please sign in again.");
            return;
        }

        var child = CreateChildTabController();
        child._childPendingNewReq = request;
        child._childPendingRealmId = request.RealmId > 0 ? request.RealmId : CharacterCreationLogic.RealmIdSilvermere;
        child._childPendingRealmName = string.IsNullOrWhiteSpace(realmName) ? "Silvermere" : realmName;
        child._childPendingRoomId = "1/2140";
        _ = child.ConnectAndResumeForChildAsync(token);
    }

    private DioramaWorldController CreateChildTabController()
    {
        var child = new DioramaWorldController();
        child.ConfigureAsChildTab(_sessionStack, _overlayThemeRoot, _shellTheme, ServerWebSocketUrl);
        child.ChildEnteredRealm += (c, session) =>
        {
            Callable.From(() =>
            {
                _authOverlay.CloseAfterAdditionalCharacterEntered();
                c._localPlayerName = session.Name.Trim();
                _characterTabControllers[session.CharacterKey] = c;
                _realmTabBar.UpsertCharacterSession(session, activate: true);
                ActivateCharacterTab(session.CharacterKey);
                c._terminalPanel.AppendBbcodeLine($"[color=#00aa00]Entered {MudColorPalette.EscapeBbcode(session.RealmName)} as {MudColorPalette.EscapeBbcode(session.Name)}.[/color]");
                if (c._webSocket.IsConnected)
                {
                    _ = c._navClient.EnterWorldAsync(string.IsNullOrWhiteSpace(session.RoomId) ? DefaultStartRoomId : session.RoomId);
                }
            }).CallDeferred();
        };
        child.ChildEnterFailed += (c, err) =>
        {
            Callable.From(() =>
            {
                _authOverlay.ShowAdditionalCharacterError(err);
                c.DisposeChildTab();
            }).CallDeferred();
        };
        child.ChildVitalsUpdated += (key, hp, maxHp, mp, maxMp, level, cls) =>
        {
            _realmTabBar.UpdateCharacterVitals(key, hp, maxHp, mp, maxMp, level, cls);
        };
        child.ChildLoggedOut += HandleTabLoggedOut;
        child.ChildAlmanacResultsReceived += res => _globalMenuHub?.ApplyAlmanacSearchResults(res);

        AddChild(child);
        return child;
    }

    private async Task ConnectAndResumeForChildAsync(string parentSessionToken)
    {
        try
        {
            _childAwaitingResume = true;
            _childAwaitingEntry = false;
            await _webSocket.ConnectAsync(new Uri(ServerWebSocketUrl));
            await _authClient.ResumeSessionAsync(parentSessionToken);
        }
        catch (Exception ex)
        {
            _childAwaitingResume = false;
            ChildEnterFailed?.Invoke(this, $"Could not connect new character tab: {ex.Message}");
        }
    }

    private void OnChildResumeResponse(AuthLoginResponse response)
    {
        if (!_childAwaitingResume) return;
        _childAwaitingResume = false;
        if (!response.Success)
        {
            ChildEnterFailed?.Invoke(this, string.IsNullOrWhiteSpace(response.ErrorMessage) ? "Failed to resume account session." : response.ErrorMessage);
            return;
        }

        _childAwaitingEntry = true;
        if (_childPendingExisting is not null)
        {
            _ = _authClient.SelectExistingCharacterAsync(_childPendingExisting);
        }
        else if (_childPendingNewReq is not null)
        {
            _ = _authClient.SelectCharacterAsync(_childPendingNewReq);
        }
    }

    private void OnChildAuthError(AuthLoginResponse response)
    {
        if (!_childAwaitingResume && !_childAwaitingEntry) return;
        _childAwaitingResume = false;
        _childAwaitingEntry = false;
        ChildEnterFailed?.Invoke(this, string.IsNullOrWhiteSpace(response.ErrorMessage) ? "Failed to enter realm." : response.ErrorMessage);
    }

    private void OnChildCharacterEnteredRealm(CharacterStateEvent evt)
    {
        if (!_childAwaitingEntry) return;
        _childAwaitingEntry = false;

        string charName = evt.Name?.Trim() ?? "Hero";
        _localPlayerName = charName;
        var session = new CharacterTabSession
        {
            CharacterKey = charName,
            Name = charName,
            RealmId = _childPendingRealmId,
            RealmName = _childPendingRealmName,
            ClassName = evt.ClassName ?? "",
            Level = Math.Max(1, evt.Level),
            CurrentHp = evt.CurrentHp,
            MaxHp = Math.Max(1, evt.MaxHp),
            CurrentMp = evt.CurrentMana,
            MaxMp = Math.Max(0, evt.MaxMana),
            RoomId = _childPendingRoomId,
        };
        ChildEnteredRealm?.Invoke(this, session);
    }

    private void DisposeChildTab()
    {
        if (_sessionRoot is not null && IsInstanceValid(_sessionRoot)) _sessionRoot.QueueFree();
        if (_menuHub is not null && IsInstanceValid(_menuHub)) _menuHub.QueueFree();
        if (_inventoryPanel is not null && IsInstanceValid(_inventoryPanel)) _inventoryPanel.QueueFree();
        if (_abilitiesPanel is not null && IsInstanceValid(_abilitiesPanel)) _abilitiesPanel.QueueFree();
        if (_shopPanel is not null && IsInstanceValid(_shopPanel)) _shopPanel.QueueFree();
        QueueFree();
    }

    private void OnCharacterTabDisplayOptionsChanged(CharacterTabDisplayOptions options)
    {
        _globalUiPrefs.CharacterTabs = options.Clone();
        _realmTabBar.ApplyDisplayOptions(_globalUiPrefs.CharacterTabs);
        UiPreferencesStore.SaveGlobal(_globalUiPrefs);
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

        var partySlots = ComputeCurrentRoomPartySlots();
        _playerRestPos = GetLocalPlayerFormationPos(partySlots);
        _playerPos = _playerRestPos;
        _glideProgress = 1f;

        _renderer.RenderSnapshot(_worldRoot, snapshot, center, _localPlayerName, partySlots);
        ApplyBiomeMood(center);
        UpdateHudForRoom(snapshot, center);
        _mapPanel.UpdateSnapshot(snapshot);
        _autoNavigator.SyncFromSnapshot(snapshot);
        _inventoryPanel.ApplyGroundItems(center.GroundItems, center.GroundCopper);
        _directionArrows.SetRoomExits(center.Exits);
        RefreshTargetHighlights();
    }

    private IReadOnlyList<PartySlotPosition> ComputeCurrentRoomPartySlots()
    {
        if (_currentPartyState is null || _currentPartyState.Members.Count <= 1 || _currentRoom is null)
            return Array.Empty<PartySlotPosition>();

        string roomId = _currentRoom.RoomId;
        var presentNames = new HashSet<string>(_currentRoom.PlayerNames, StringComparer.OrdinalIgnoreCase);
        if (!string.IsNullOrWhiteSpace(_localPlayerName))
            presentNames.Add(_localPlayerName);

        var sameRoomMembers = _currentPartyState.Members
            .Where(m =>
                (!string.IsNullOrWhiteSpace(m.RoomId) && m.RoomId.Equals(roomId, StringComparison.OrdinalIgnoreCase)) ||
                (!string.IsNullOrWhiteSpace(m.Name) && presentNames.Contains(m.Name)))
            .ToList();

        if (sameRoomMembers.Count <= 1)
            return Array.Empty<PartySlotPosition>();

        return PartyRankPositioner.ComputePositions(sameRoomMembers);
    }

    private Vector3 GetLocalPlayerFormationPos(IReadOnlyList<PartySlotPosition> partySlots)
    {
        if (partySlots.Count == 0 || string.IsNullOrWhiteSpace(_localPlayerName))
            return new Vector3(0, AvatarGroundY, 0);

        var localSlot = partySlots.FirstOrDefault(s =>
            s.Name.Equals(_localPlayerName, StringComparison.OrdinalIgnoreCase));
        if (string.IsNullOrEmpty(localSlot.Name))
            return new Vector3(0, AvatarGroundY, 0);

        return new Vector3(localSlot.X, AvatarGroundY, localSlot.Z);
    }

    private void RefreshPartyFormationVisuals()
    {
        var partySlots = ComputeCurrentRoomPartySlots();
        _playerRestPos = GetLocalPlayerFormationPos(partySlots);
        if (_glideProgress >= 1f)
        {
            _playerPos = _playerRestPos;
        }
        if (_currentRoom is not null && partySlots.Count > 0)
        {
            _renderer.ApplyPartyFormationPositions(
                _currentRoom.RoomId,
                DioramaRoomRenderer.RelativePos(_currentRoom),
                partySlots);
        }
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
            Vector3? explicitPos = null;
            if (actor.ActorType.Equals("player", StringComparison.OrdinalIgnoreCase))
            {
                if (!string.IsNullOrWhiteSpace(actor.Name) &&
                    !_currentRoom.PlayerNames.Any(n => n.Equals(actor.Name, StringComparison.OrdinalIgnoreCase)))
                {
                    _currentRoom.PlayerNames.Add(actor.Name);
                }

                var partySlots = ComputeCurrentRoomPartySlots();
                var actorSlot = partySlots.FirstOrDefault(s =>
                    s.Name.Equals(actor.Name, StringComparison.OrdinalIgnoreCase));
                if (!string.IsNullOrEmpty(actorSlot.Name))
                {
                    explicitPos = DioramaRoomRenderer.RelativePos(_currentRoom) +
                                  new Vector3(actorSlot.X, 0.04f, actorSlot.Z);
                }
            }
            _renderer.SpawnLiveActor(_worldRoot, _currentRoom, actor, explicitPos);
            if (actor.ActorType.Equals("player", StringComparison.OrdinalIgnoreCase))
            {
                RefreshPartyFormationVisuals();
            }
            else if (actor.ActorType.Equals("monster", StringComparison.OrdinalIgnoreCase) &&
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
            if (actor.ActorType.Equals("player", StringComparison.OrdinalIgnoreCase))
            {
                for (int i = _currentRoom.PlayerNames.Count - 1; i >= 0; i--)
                {
                    if (_currentRoom.PlayerNames[i].Equals(actor.Name, StringComparison.OrdinalIgnoreCase))
                    {
                        _currentRoom.PlayerNames.RemoveAt(i);
                    }
                }
                RefreshPartyFormationVisuals();
            }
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

            // 1. Animate player avatar visible swing lunge toward target (with distinct unarmed punch/kick/jumpkick motion)!
            _playerAvatar.PlaySwingAnimation(targetPos - _playerPos, swing.WeaponStyle, isCrit, swing.SwingVerb);

            // 2. Spawn weapon-specific 3D hit VFX & floating left/right damage numbers (or dramatic CRIT banner)!
            if (swing.IsAoe && !string.IsNullOrEmpty(swing.TargetId))
            {
                CombatVfxOverlay.TriggerAoeHighlight(new[] { swing.TargetId });
                RefreshTargetHighlights();
            }
            CombatVfxOverlay.SpawnWeaponImpactVfx(_worldViewport, _playerPos, targetPos, swing.WeaponStyle, swing.Outcome, isCrit, swing.SwingVerb);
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
            attackerCutout?.PlaySwingAnimation(_playerPos - attackerPos, swing.WeaponStyle, isCrit, swing.SwingVerb);
            _playerAvatar.PlayHitReaction(swing.WeaponStyle, swing.Outcome);
            if (swing.TargetMaxHp > 0 && swing.Damage > 0)
            {
                _playerAvatar.SetHealth(swing.TargetCurrentHp, swing.TargetMaxHp, animateTrail: true);
            }

            CombatVfxOverlay.SpawnWeaponImpactVfx(_worldViewport, attackerPos, _playerPos, swing.WeaponStyle, swing.Outcome, isCrit, swing.SwingVerb);
            CombatVfxOverlay.SpawnFloatingDamageNumber(_worldViewport, _playerPos, swing.Outcome, swing.SwingVerb, swing.Damage, swing.SwingIndex, isPlayerTarget: true, targetKey: "local_player");
        }
    }

    private void UpdateHudForRoom(WorldSnapshotPayload snapshot, RoomNodeProto room)
    {
        _terminalPanel.UpdateExits(snapshot, room);
    }

    private void ApplyBiomeMood(RoomNodeProto room)
    {
        // Uniform faint-grey void atmosphere while rebuilding the world from scratch
        var env = _worldEnv.Environment;
        env.BackgroundColor = new Color(0.115f, 0.122f, 0.132f);
        env.FogLightColor = new Color(0.115f, 0.122f, 0.132f);
        env.FogDensity = 0.011f;
        env.AmbientLightEnergy = 0.95f;

        _sunLight.LightColor = new Color(0.92f, 0.94f, 0.98f);
        _sunLight.LightEnergy = 1.05f;
        _playerLantern.LightEnergy = 1.4f;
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

    private void ApplyCharacterUiPreferences(string characterName)
    {
        string normalizedKey = characterName?.Trim() ?? "";
        _activeCharacterPrefsKey = normalizedKey;

        bool needsDiskLoad = !string.Equals(_uiPrefsLoadedForKey, normalizedKey, StringComparison.OrdinalIgnoreCase);
        if (needsDiskLoad)
        {
            _uiPrefs = UiPreferencesStore.LoadForCharacter(normalizedKey);
            _uiPrefsLoadedForKey = normalizedKey;
        }

        // Sync client-wide dashboard grid layout, layout lock, and character pill order
        var globalPrefs = UiPreferencesStore.LoadGlobal();
        _globalUiPrefs = globalPrefs;
        _dashboardGrid.IsLocked = globalPrefs.LayoutLocked;
        _menuHub.CustomizeUiTab.SetLayoutLocked(globalPrefs.LayoutLocked);
        _dashboardGrid.SetLayout(UiPreferencesStore.ExtractValidLayoutOrDefault(globalPrefs), notify: false);
        _statsPanel.ApplyPillOrder(globalPrefs.CharacterPillOrder);

        var targetPreset = UiThemeCatalog.TryParsePreset(_uiPrefs.Theme, out var parsed)
            ? parsed
            : UiThemePreset.ObsidianGlass;

        var partySettings = _uiPrefs.PartyAutomation?.Clone() ?? new PartyAutomationSettings();
        _automationProfile.Party = partySettings.Clone();
        _menuHub.ApplyPartySettings(partySettings);

        // Per-tab theme is already applied after first load (no-op on subsequent switches);
        // only the lightweight outer shell (stage bg + realm tab bar) syncs on cross-theme switch.
        _uiTheme.SetTheme(targetPreset);
        _shellTheme.SetTheme(targetPreset);
    }

    private void OnUiThemeSelected(UiThemePreset preset)
    {
        _uiPrefs.Theme = preset.ToString();
        _shellTheme.SetTheme(preset);
        if (!string.IsNullOrEmpty(_activeCharacterPrefsKey))
        {
            UiPreferencesStore.SaveForCharacter(_activeCharacterPrefsKey, _uiPrefs);
        }
    }

    private void OnPartySettingsChanged(PartyAutomationSettings settings)
    {
        _automationProfile.Party = settings.Clone();
        _uiPrefs.PartyAutomation = settings.Clone();
        if (!string.IsNullOrEmpty(_activeCharacterPrefsKey))
        {
            UiPreferencesStore.SaveForCharacter(_activeCharacterPrefsKey, _uiPrefs);
        }
    }

    private void OnLayoutLockChanged(bool locked)
    {
        _dashboardGrid.IsLocked = locked;
        var globalPrefs = UiPreferencesStore.LoadGlobal();
        globalPrefs.LayoutLocked = locked;
        _globalUiPrefs = globalPrefs;
        UiPreferencesStore.SaveGlobal(globalPrefs);
    }

    private void OnDashboardLayoutChanged(IReadOnlyDictionary<string, DashboardCardRect> layout)
    {
        var globalPrefs = UiPreferencesStore.LoadGlobal();
        globalPrefs.Cards = UiPreferencesStore.ToDtos(layout);
        _globalUiPrefs = globalPrefs;
        UiPreferencesStore.SaveGlobal(globalPrefs);
    }

    private void OnCharacterPillOrderChanged(List<string> order)
    {
        var globalPrefs = UiPreferencesStore.LoadGlobal();
        globalPrefs.CharacterPillOrder = UiPreferencesStore.NormalizeCharacterPillOrder(order);
        _globalUiPrefs = globalPrefs;
        UiPreferencesStore.SaveGlobal(globalPrefs);
    }

    private void ToggleWorldView()
    {
        if (_worldFrame is null) return;
        bool nowVisible = !_worldFrame.Visible;
        _dashboardGrid.SetWorldCardHidden(!nowVisible);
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
        (_globalMenuHub is not null && _globalMenuHub.IsPointInsideInteractiveUi(globalPos)) ||
        (_inventoryPanel is not null && _inventoryPanel.Visible && _inventoryPanel.GetGlobalRect().HasPoint(globalPos)) ||
        (_abilitiesPanel is not null && _abilitiesPanel.Visible && _abilitiesPanel.GetGlobalRect().HasPoint(globalPos)) ||
        (_shopPanel is not null && _shopPanel.Visible && _shopPanel.GetGlobalRect().HasPoint(globalPos)) ||
        (_authOverlay is not null && _authOverlay.Visible && _authOverlay.GetGlobalRect().HasPoint(globalPos));

    private bool AnyTextInputHasFocus() =>
        (_devToolsBar is not null && _devToolsBar.HasInputFocus) ||
        (_menuHub is not null && _menuHub.HasAnyInputFocus()) ||
        (_globalMenuHub is not null && _globalMenuHub.HasAnyInputFocus()) ||
        (_jumpInput is not null && _jumpInput.HasFocus()) ||
        (_terminalPanel is not null && _terminalPanel.HasInputFocus) ||
        (_conversationPanel is not null && _conversationPanel.HasInputFocus);

    private bool IsAnyPopupMenuVisible() =>
        (_devToolsBar is not null && _devToolsBar.IsAnyMenuPopupVisible) ||
        (_menuHub is not null && _menuHub.IsAnyPopupVisible()) ||
        (_globalMenuHub is not null && _globalMenuHub.IsAnyPopupVisible()) ||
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
        if (!_isTabActive)
        {
            return;
        }

        HandleAutoFocusPointerEvent(@event);

        if (@event is InputEventKey key)
        {
            if (AnyTextInputHasFocus())
            {
                if (key.Pressed && key.Keycode == Key.Escape)
                {
                    _devToolsBar?.ReleaseInputFocus();
                    _menuHub?.ReleaseAllInputFocus();
                    _globalMenuHub?.ReleaseAllInputFocus();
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
                    case Key.X:
                        if (_webSocket.IsConnected && _isTabActive && (_isChildTab || _workspaceRoot.Visible))
                        {
                            _ = _gameClient.SendCommandAsync("x");
                        }
                        break;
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
        {
            _terminalPanel.AppendTerminalEvent(termEvt);
            string plainLine = string.Concat(termEvt.Segments.Select(s => s.Text));
            if (PartyInviteEvaluator.TryExtractInviterName(plainLine, out string inviterName))
            {
                string? inviteCmd = PartyInviteEvaluator.EvaluateInvite(inviterName, _automationProfile.Party);
                if (!string.IsNullOrWhiteSpace(inviteCmd))
                {
                    OnTerminalCommandSubmitted(inviteCmd);
                }
            }
        }

        while (_charStateQueue.TryDequeue(out var charState))
        {
            bool localNameChanged = string.IsNullOrEmpty(_localPlayerName) && !string.IsNullOrWhiteSpace(charState.Name);
            _lastCharState = charState;
            _localPlayerName = charState.Name;
            if (localNameChanged)
            {
                _renderer.RemoveLiveActor("", _localPlayerName);
            }
            _statsPanel.ApplyState(charState);
            _menuHub.ApplyCharacterState(charState);
            _inventoryPanel.ApplyCharacterState(charState);
            _abilitiesPanel.ApplyCharacterState(charState);
            _shopPanel.SetSellableInventory(charState.Inventory, charState.TotalCopper);
            _actorWheel.UpdateCharacterCapabilities(charState);
            _conversationPanel.SetLocalPlayerName(charState.Name);
            _devToolsBar?.SetLocalPlayerName(charState.Name);
            _playerAvatar.UpdateIdentity(charState.Name, charState.Level);
            _playerAvatar.SetHealth(charState.CurrentHp, charState.MaxHp, animateTrail: true);
            if (_isChildTab)
            {
                ChildVitalsUpdated?.Invoke(
                    charState.Name,
                    charState.CurrentHp,
                    charState.MaxHp,
                    charState.CurrentMana,
                    charState.MaxMana,
                    charState.Level,
                    charState.ClassName);
            }
            else
            {
                _realmTabBar.UpdateCharacterVitals(
                    charState.Name,
                    charState.CurrentHp,
                    charState.MaxHp,
                    charState.CurrentMana,
                    charState.MaxMana,
                    charState.Level,
                    charState.ClassName);
            }
            _activeTargetInstanceId = charState.InCombat ? charState.CombatTargetInstanceId : "";
            _activeTargetName = charState.InCombat ? charState.CombatTargetName : "";
            RefreshTargetHighlights();
        }

        while (_partyStateQueue.TryDequeue(out var partyEvt))
        {
            bool wasInParty = _currentPartyState is not null && _currentPartyState.Members.Count > 1;
            _currentPartyState = partyEvt.Members.Count > 0 ? partyEvt : null;
            bool isNowInParty = _currentPartyState is not null && _currentPartyState.Members.Count > 1;
            _statsPanel.ApplyPartyState(partyEvt);
            _menuHub.ApplyPartyState(partyEvt, _localPlayerName);

            if (!isNowInParty)
            {
                _lastAutoRankPartyId = string.Empty;
                _lowManaPartyAnnounced = false;
            }
            else if (_automationProfile.Party.AutoMaintainPreferredRank
                && _currentPartyState is not null
                && !string.Equals(_lastAutoRankPartyId, _currentPartyState.PartyId, StringComparison.OrdinalIgnoreCase))
            {
                var selfMember = _currentPartyState.Members.FirstOrDefault(m =>
                    !string.IsNullOrEmpty(_localPlayerName)
                    && string.Equals(m.Name, _localPlayerName, StringComparison.OrdinalIgnoreCase));
                if (selfMember is not null && !selfMember.IsLeader)
                {
                    var currentRank = PartyRankPositioner.ParseRank(selfMember.Rank);
                    if (currentRank != _automationProfile.Party.PreferredRank)
                    {
                        _lastAutoRankPartyId = _currentPartyState.PartyId;
                        string desiredRank = PartyRankPositioner.ToProtocolRank(_automationProfile.Party.PreferredRank).ToLowerInvariant();
                        OnTerminalCommandSubmitted($"party rank {desiredRank}");
                    }
                    else
                    {
                        _lastAutoRankPartyId = _currentPartyState.PartyId;
                    }
                }
            }

            if (wasInParty && !isNowInParty && _currentSnapshot is not null && _currentRoom is not null && _glideProgress >= 1f)
            {
                _playerRestPos = new Vector3(0, AvatarGroundY, 0);
                _playerPos = _playerRestPos;
                _renderer.RenderSnapshot(_worldRoot, _currentSnapshot, _currentRoom, _localPlayerName);
            }
            else
            {
                RefreshPartyFormationVisuals();
            }
        }

        while (_almanacQueue.TryDequeue(out var almanacRes))
        {
            _devToolsBar?.ApplyItemSearchResults(almanacRes);
            if (_isChildTab)
                ChildAlmanacResultsReceived?.Invoke(almanacRes);
            else
                _globalMenuHub.ApplyAlmanacSearchResults(almanacRes);
        }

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

            if (_automationProfile.Party.AnnounceLowManaInPartyChat
                && _currentPartyState is not null && _currentPartyState.Members.Count > 1
                && _lastCharState is not null && _lastCharState.MaxMana > 0)
            {
                double manaPct = (_lastCharState.CurrentMana * 100.0) / _lastCharState.MaxMana;
                if (manaPct <= _automationProfile.Party.LowManaAnnounceThresholdPercent && !_lowManaPartyAnnounced)
                {
                    _lowManaPartyAnnounced = true;
                    OnTerminalCommandSubmitted($"party say Low mana ({manaPct:0}% - {_lastCharState.CurrentMana}/{_lastCharState.MaxMana})!");
                }
                else if (manaPct > _automationProfile.Party.LowManaAnnounceThresholdPercent + 10)
                {
                    _lowManaPartyAnnounced = false;
                }
            }

            if (_automationProfile.MasterEnabled && _lastCharState is not null)
            {
                var snap = AutomationSnapshot.FromProto(_lastCharState, _currentRoom, _automationProfile, _currentPartyState);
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
            _playerPos = _playerRestPos;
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

            if (_glideProgress >= 1f && _pendingSnapshotAfterGlide is not null)
            {
                var nextSnap = _pendingSnapshotAfterGlide;
                _pendingSnapshotAfterGlide = null;
                ApplySnapshot(nextSnap);
            }
        }

        _playerAvatar.Position = _playerPos + new Vector3(0, stepHopY, 0);
        _playerAvatar.UpdatePresenceAndAnimation(inRoom: true, isAdjacent: false, time: _time, dt: dt);
        _playerLantern.Position = _playerAvatar.Position + new Vector3(0.4f, 2.2f, 0.4f);

        _directionArrows.Position = _glideProgress < 1f ? _playerPos : new Vector3(0, AvatarGroundY, 0);
        _directionArrows.Visible = _glideProgress >= 0.99f && _currentRoom is not null;
        _directionArrows.UpdateAnimation(_time, dt, _currentOrbitRad);

        UpdateActorHoverWheel(dt);

        float elevRad = Mathf.DegToRad(DioramaElevationDeg);
        float horizDist = MathF.Cos(elevRad) * _cameraZoomDist;
        float vertHeight = MathF.Sin(elevRad) * _cameraZoomDist;
        var camOffset = new Vector3(MathF.Sin(_currentOrbitRad) * horizDist, vertHeight, MathF.Cos(_currentOrbitRad) * horizDist);
        var cameraFocusBase = _glideProgress < 1f ? _playerPos : Vector3.Zero;
        var lookTarget = cameraFocusBase + new Vector3(0, 1.35f, 0);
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
        _pitchBadge.Text = $"Void View ({CardinalDirs[_orbitIndex]}-Up) • WASD Move • Space/Shift U/D • Q/E Orbit • Scroll Zoom";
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
