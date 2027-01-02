using Godot;
using MudReimagined.Features.UI;
using MudReimagined.Protocol;

namespace MudReimagined.Features.Authentication;

/// <summary>
/// Active tab displayed inside <see cref="AuthOverlayPanel"/>.
/// </summary>
public enum AuthOverlayTab
{
    Login,
    Register,
    QrSignIn,
    CharacterSelect,
    CharacterCreation,
}

/// <summary>
/// Painterly Twilight &amp; Antique Gold modal overlay implementing F-004 (Account Registration,
/// Email/Password + 2FA TOTP/Phone Login, Mobile QR Sign-In) and F-005 (Realm-grouped Account
/// Character Selection up to 20 characters &amp; 11-Race Character Creation with interactive CP
/// stat allocation, rich race/class perk displays, and live dynamic unarmored avatar preview).
/// </summary>
public partial class AuthOverlayPanel : Control
{
    private const float AuthCardWidthPx = 660f;
    private const int SectionSeparationPx = 12;
    private const int RowSeparationPx = 10;
    private const int CompactSeparationPx = 6;
    private const int InputMinHeightPx = 36;
    private const int ButtonMinHeightPx = 38;
    private const int StatButtonSizePx = 26;
    private const int StatValueWidthPx = 36;
    private const int StatBoundsWidthPx = 68;
    private const int FontSizeHeadingPx = 15;
    private const int FontSizeBodyPx = 13;
    private const int FontSizeCaptionPx = 12;
    private const int FontSizeSmallPx = 11;
    private const int FontSizeQrTokenPx = 15;
    private const double QrPollIntervalSeconds = 2.0;
    private const string NewhavenSpawnRoomId = "1/2140";

    private readonly IObsidianGlassTheme _theme;
    private readonly CharacterCreationLogic _logic;
    private IAuthClient? _authClient;

    private readonly Dictionary<AuthOverlayTab, Button> _authModeTabButtons = new();
    private readonly Dictionary<AuthOverlayTab, Control> _tabViews = new();
    private readonly List<AccountCharacterSummaryProto> _characters = new();
    private readonly Dictionary<PrimaryStatKind, LineEdit> _statValueInputs = new();
    private readonly Dictionary<PrimaryStatKind, Label> _statBoundsLabels = new();
    private readonly Dictionary<PrimaryStatKind, Button> _statMinusButtons = new();
    private readonly Dictionary<PrimaryStatKind, Button> _statPlusButtons = new();
    private readonly Dictionary<PrimaryStatKind, PainterlyStatBar> _statBars = new();
    private bool _updatingStatInputs;

    private AuthOverlayTab _activeTab = AuthOverlayTab.Login;
    private PainterlyDungeonBackdrop? _backdrop;
    private Control? _fullScreenOuterFrame;
    private MarginContainer? _outerShellMargin;
    private Control? _topCrestContainer;
    private TextureRect? _titleCrestRect;
    private Label? _fallbackTitleLabel;
    private Control? _authCenteredFrame;
    private PanelContainer? _statusBackdrop;
    private Button? _closeButton;
    private Button? _accountLogoutButton;
    private Label _statusBanner = null!;
    private bool _awaitingRealmEntry;
    private bool _requireAuthentication;
    private bool _isAuthenticated;
    private bool _additionalCharacterMode;
    private readonly HashSet<string> _loggedInCharacterNames = new(StringComparer.OrdinalIgnoreCase);
    private string _pendingEntryRoomId = NewhavenSpawnRoomId;
    private int _pendingRealmId = CharacterCreationLogic.RealmIdSilvermere;
    private string _pendingRealmName = "Silvermere";

    // Login tab controls
    private LineEdit _loginEmailInput = null!;
    private LineEdit _loginPasswordInput = null!;
    private LineEdit _loginTotpInput = null!;
    private VBoxContainer _phone2FaSection = null!;
    private LineEdit _loginPhoneCodeInput = null!;
    private Button _loginVerifyPhoneButton = null!;
    private Button _loginResendPhoneButton = null!;
    private Button _loginSubmitButton = null!;
    private bool _totpRequired;
    private bool _phone2FaRequired;

    // Register tab controls
    private LineEdit _registerEmailInput = null!;
    private LineEdit _registerPhoneInput = null!;
    private LineEdit _registerDisplayNameInput = null!;
    private LineEdit _registerPasswordInput = null!;
    private LineEdit _registerConfirmPasswordInput = null!;
    private Button _registerSubmitButton = null!;

    // Mobile QR Sign-In tab controls
    private Label _qrCodeLabel = null!;
    private Label _qrUriLabel = null!;
    private Label _qrStatusLabel = null!;
    private Button _qrRefreshButton = null!;
    private Godot.Timer _qrPollTimer = null!;
    private string _activeQrToken = string.Empty;
    private bool _qrPollInFlight;

    // Character Select tab controls
    private Label _rosterCountLabel = null!;
    private VBoxContainer _characterListContainer = null!;
    private Button _enterRealmButton = null!;
    private Button _createNewCharButton = null!;
    private DynamicCharacterAvatarControl _selectAvatarPreview = null!;
    private Label _selectHeroNameLabel = null!;
    private Label _selectHeroMetaLabel = null!;
    private Label _selectHeroRealmLocationLabel = null!;
    private int _selectedCharacterIndex = -1;

    // Character Creation tab controls
    private LineEdit _charFirstNameInput = null!;
    private LineEdit _charLastNameInput = null!;
    private OptionButton _racePicker = null!;
    private OptionButton _classPicker = null!;
    private TextureRect? _creationClassEmblem;
    private FlowContainer _racePerksFlow = null!;
    private GridContainer _raceStatsGrid = null!;
    private FlowContainer _classPerksFlow = null!;
    private GridContainer _derivedStatsGrid = null!;
    private PainterlyCpOrbControl _cpOrb = null!;
    private Label _remainingCpLabel = null!;
    private HFlowContainer _realmButtonsRow = null!;
    private readonly Dictionary<int, Button> _realmButtons = new();
    private Label _realmPurposeLabel = null!;
    private Label _realmSettingsLabel = null!;
    private CheckButton _lawfulToggle = null!;
    private DynamicCharacterAvatarControl _creationAvatarPreview = null!;
    private Label _creationHeroPreviewLabel = null!;
    private OptionButton _genderPicker = null!;
    private OptionButton _hairStylePicker = null!;
    private OptionButton _hairColorPicker = null!;
    private OptionButton _eyeColorPicker = null!;
    private OptionButton _skinTonePicker = null!;
    private OptionButton _buildPicker = null!;
    private Button _createEnterButton = null!;

    private int _selectedRaceId = CharacterCreationLogic.RaceIdHuman;
    private int _selectedClassId = 1;
    private int _selectedRealmId = CharacterCreationLogic.RealmIdSilvermere;
    private PrimaryStatAllocation _allocatedStats;
    private string _sessionToken = string.Empty;

    /// <summary>Emitted when the player successfully enters the realm with a character.</summary>
    public event Action<string>? OnCharacterEnteredRealm;

    /// <summary>
    /// Emitted when the player successfully enters the realm, providing both the character name
    /// and target room ID (Newhaven <c>1/1382</c> for newly created characters, or saved room for existing characters).
    /// </summary>
    public event Action<string, string>? OnCharacterEnteredRealmWithRoom;

    /// <summary>
    /// Emitted when the player enters a realm, providing full realm and character session metadata for the Realm/Character Tab Bar.
    /// </summary>
    public event Action<CharacterTabSession>? OnCharacterEnteredRealmSession;

    /// <summary>Finds a character summary from the authenticated account roster by full name.</summary>
    public AccountCharacterSummaryProto? FindAccountCharacterByName(string name) =>
        _characters.FirstOrDefault(c => string.Equals(c.FullName, name, StringComparison.OrdinalIgnoreCase));

    /// <summary>Emitted when the user dismisses the authentication overlay.</summary>
    public event Action? OnDismissed;

    /// <summary>
    /// Emitted when the user selects an existing character while adding an additional character tab
    /// (so the shell opens a dedicated concurrent WebSocket session instead of replacing the primary character).
    /// </summary>
    public event Action<AccountCharacterSummaryProto>? OnAdditionalExistingCharacterRequested;

    /// <summary>
    /// Emitted when the user creates a new character while adding an additional character tab.
    /// </summary>
    public event Action<SelectCharacterRequest, string>? OnAdditionalNewCharacterRequested;

    /// <summary>Active authenticated account session token (used to spawn concurrent character tab sessions).</summary>
    public string SessionToken => _sessionToken;

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public AuthOverlayPanel()
        : this(ObsidianGlassStyleFactory.Default, authClient: null, logic: null)
    {
    }

    /// <summary>
    /// Creates the painterly authentication and character creation overlay with injected dependencies.
    /// </summary>
    public AuthOverlayPanel(
        IObsidianGlassTheme theme,
        IAuthClient? authClient = null,
        CharacterCreationLogic? logic = null)
    {
        _theme = theme ?? throw new ArgumentNullException(nameof(theme));
        _logic = logic ?? new CharacterCreationLogic();
        _allocatedStats = _logic.ResetStats(_selectedRaceId);

        if (authClient is not null)
        {
            BindAuthClient(authClient);
        }
    }

    /// <summary>
    /// Binds (or re-binds) the <see cref="IAuthClient"/> transport service for live server communication.
    /// </summary>
    public void BindAuthClient(IAuthClient authClient)
    {
        UnsubscribeAuthClient();
        _authClient = authClient ?? throw new ArgumentNullException(nameof(authClient));
        _authClient.RegisterResponseReceived += HandleRegisterResponse;
        _authClient.LoginResponseReceived += HandleLoginResponse;
        _authClient.LeftRealmReceived += HandleLeftRealmResponse;
        _authClient.CatalogReceived += HandleCatalogReceived;
        _authClient.AuthErrorReceived += HandleAuthError;
        _authClient.CharacterEnteredRealm += HandleCharacterEnteredRealm;
    }

    /// <summary>
    /// Displays the overlay on the requested <paramref name="initialTab"/> and requests the live race/class/realm catalog.
    /// </summary>
    public void Open(AuthOverlayTab initialTab = AuthOverlayTab.Login, bool requireAuthentication = false)
    {
        _additionalCharacterMode = false;
        _loggedInCharacterNames.Clear();
        _requireAuthentication = requireAuthentication;
        Visible = true;
        UpdateTabAccessState();
        SwitchTab(initialTab);
        if (_authClient is not null)
        {
            _ = _authClient.RequestCatalogAsync();
        }
    }

    /// <summary>
    /// Opens the overlay for adding or creating an additional concurrent character tab while keeping
    /// existing character tabs logged in.
    /// </summary>
    public void OpenForAdditionalCharacter(IReadOnlyCollection<string> loggedInCharacterNames)
    {
        _additionalCharacterMode = true;
        _loggedInCharacterNames.Clear();
        if (loggedInCharacterNames is not null)
        {
            foreach (string name in loggedInCharacterNames)
            {
                if (!string.IsNullOrWhiteSpace(name))
                {
                    _loggedInCharacterNames.Add(name.Trim());
                }
            }
        }

        _requireAuthentication = false;
        _awaitingRealmEntry = false;
        Visible = true;
        UpdateTabAccessState();
        RebuildCharacterRosterUi();

        bool hasOfflineCharacters = _characters.Any(c => !_loggedInCharacterNames.Contains(c.FullName));
        SwitchTab(hasOfflineCharacters ? AuthOverlayTab.CharacterSelect : AuthOverlayTab.CharacterCreation);
        SetStatus(
            hasOfflineCharacters
                ? "Select an offline character to log in, or forge a new hero."
                : "All existing characters are already logged in. Forge a new hero to open another tab.",
            isError: false);

        if (_authClient is not null)
        {
            _ = _authClient.RequestCatalogAsync();
            if (!string.IsNullOrWhiteSpace(_sessionToken))
            {
                _ = RefreshCharactersFromServerAsync(_sessionToken);
            }
        }
    }

    /// <summary>Updates the overlay status banner when opening an additional character tab fails.</summary>
    public void ShowAdditionalCharacterError(string message)
    {
        _awaitingRealmEntry = false;
        SetStatus(message, isError: true);
    }

    /// <summary>Closes the overlay after an additional character tab successfully enters its realm.</summary>
    public void CloseAfterAdditionalCharacterEntered()
    {
        _additionalCharacterMode = false;
        _loggedInCharacterNames.Clear();
        _awaitingRealmEntry = false;
        StopQrPolling();
        Visible = false;
    }

    private async Task RefreshCharactersFromServerAsync(string sessionToken)
    {
        if (_authClient is null) return;
        try
        {
            var chars = await _authClient.FetchAccountCharactersAsync(sessionToken);
            Callable.From(() =>
            {
                SetCharacters(chars);
                if (_additionalCharacterMode && Visible)
                {
                    bool hasOffline = _characters.Any(c => !_loggedInCharacterNames.Contains(c.FullName));
                    if (hasOffline && _activeTab == AuthOverlayTab.CharacterCreation &&
                        string.IsNullOrWhiteSpace(_charFirstNameInput?.Text))
                    {
                        SwitchTab(AuthOverlayTab.CharacterSelect);
                    }
                }
            }).CallDeferred();
        }
        catch
        {
            // Keep existing roster if refresh fails.
        }
    }

    /// <summary>
    /// Returns the authenticated player from the live realm back to the Character Select screen.
    /// </summary>
    public void ReturnToCharacterSelect(bool sendLeaveRealm = true)
    {
        _additionalCharacterMode = false;
        _loggedInCharacterNames.Clear();
        _awaitingRealmEntry = false;
        _requireAuthentication = true;
        _isAuthenticated = true;
        Visible = true;
        UpdateTabAccessState();
        SwitchTab(AuthOverlayTab.CharacterSelect);
        ClearStatus();
        if (sendLeaveRealm && _authClient is not null)
        {
            _ = _authClient.LeaveRealmAsync();
        }
    }

    /// <summary>Closes the overlay, stops any active QR polling, and emits <see cref="OnDismissed"/>.</summary>
    public void Close()
    {
        _additionalCharacterMode = false;
        _loggedInCharacterNames.Clear();
        StopQrPolling();
        Visible = false;
        OnDismissed?.Invoke();
    }

    /// <summary>Switches the active screen inside the painterly overlay.</summary>
    public void SwitchTab(AuthOverlayTab tab)
    {
        _activeTab = tab;
        bool isAuthFlow = tab is AuthOverlayTab.Login or AuthOverlayTab.Register or AuthOverlayTab.QrSignIn;

        if (_authCenteredFrame is not null)
        {
            _authCenteredFrame.Visible = isAuthFlow;
        }

        // On Login/Register/QR, the crest is centered together with the ornate auth card;
        // on Character Select & Creation, the full-screen Dragon+Runic frame wraps the viewport
        // and the crest sits right along the top border rail.
        if (_topCrestContainer is not null)
        {
            _topCrestContainer.Visible = !isAuthFlow;
        }

        if (_fullScreenOuterFrame is not null)
        {
            _fullScreenOuterFrame.Visible = !isAuthFlow;
        }

        if (_outerShellMargin is not null)
        {
            bool isCharSelect = tab == AuthOverlayTab.CharacterSelect;
            _outerShellMargin.AddThemeConstantOverride("margin_top", isAuthFlow ? 14 : 2);
            _outerShellMargin.AddThemeConstantOverride("margin_bottom", isAuthFlow ? 14 : 74);
            _outerShellMargin.AddThemeConstantOverride("margin_left", isAuthFlow ? 24 : (isCharSelect ? 116 : 112));
            _outerShellMargin.AddThemeConstantOverride("margin_right", isAuthFlow ? 24 : (isCharSelect ? 96 : 112));
        }

        if (_backdrop is not null)
        {
            if (tab == AuthOverlayTab.CharacterSelect)
            {
                _backdrop.SetSanctuaryStage(enabled: true, centerXRatio: 0.70f, footYRatio: 0.71f);
            }
            else if (tab == AuthOverlayTab.CharacterCreation)
            {
                _backdrop.SetSanctuaryStage(enabled: true, centerXRatio: 0.50f, footYRatio: 0.64f);
            }
            else
            {
                _backdrop.SetSanctuaryStage(enabled: false);
            }
        }

        foreach (var (tabKey, view) in _tabViews)
        {
            view.Visible = tabKey == tab;
        }

        foreach (var (tabKey, button) in _authModeTabButtons)
        {
            PainterlyAuthTheme.StyleSegmentedTabButton(button, active: tabKey == tab);
        }

        if (_titleCrestRect is not null)
        {
            _titleCrestRect.CustomMinimumSize = tab == AuthOverlayTab.CharacterCreation
                ? new Vector2(440, 118)
                : new Vector2(680, 194);
        }

        if (isAuthFlow)
        {
            ClearStatus();
        }

        if (_accountLogoutButton is not null)
        {
            _accountLogoutButton.Visible = tab == AuthOverlayTab.CharacterSelect;
        }

        if (tab == AuthOverlayTab.QrSignIn)
        {
            if (string.IsNullOrEmpty(_activeQrToken))
            {
                _ = BeginQrChallengeAsync();
            }
            else
            {
                StartQrPolling();
            }
        }
        else
        {
            StopQrPolling();
        }

        if (tab == AuthOverlayTab.CharacterSelect)
        {
            RefreshSelectedCharacterShowcase();
        }
        else if (tab == AuthOverlayTab.CharacterCreation)
        {
            RefreshRaceAndClassSummaries();
            RefreshStatAllocatorUi();
            RefreshCreationAvatarPreview();
        }
    }

    /// <summary>Updates the account character roster displayed in Character Select (up to 20 characters).</summary>
    public void SetCharacters(IEnumerable<AccountCharacterSummaryProto> characters)
    {
        _characters.Clear();
        foreach (var ch in characters.Take(CharacterCreationLogic.MaxCharactersPerAccount))
        {
            _characters.Add(ch);
        }

        _selectedCharacterIndex = _characters.Count > 0 ? 0 : -1;
        RebuildCharacterRosterUi();
    }

    /// <summary>Hydrates the character creation race, class, and realm pickers from a live server catalog payload.</summary>
    public void ApplyCatalog(CharacterCreationCatalogResponse catalog)
    {
        _logic.UpdateCatalog(catalog);
        PopulateRaceAndClassPickers();
        RebuildRealmButtonsUi();
        RefreshStatAllocatorUi();
        RefreshCreationAvatarPreview();
    }

    public override void _Ready()
    {
        SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        MouseFilter = MouseFilterEnum.Stop;

        // 1. Shared painterly horned dungeon behemoth battle watermark + sanctuary dais & light beam
        _backdrop = new PainterlyDungeonBackdrop();
        AddChild(_backdrop);

        // 2. Full-screen outer Dragon & Runic border frame (visible on Character Select & Creation)
        _fullScreenOuterFrame = PainterlyAuthTheme.CreateFullScreenOuterFrame();
        AddChild(_fullScreenOuterFrame);

        // 3. Full-viewport shell with top title crest, expansive screen body, and bottom status line
        var outerMargin = new MarginContainer
        {
            MouseFilter = MouseFilterEnum.Ignore,
        };
        outerMargin.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        outerMargin.AddThemeConstantOverride("margin_left", 24);
        outerMargin.AddThemeConstantOverride("margin_right", 24);
        outerMargin.AddThemeConstantOverride("margin_top", 14);
        outerMargin.AddThemeConstantOverride("margin_bottom", 14);
        AddChild(outerMargin);
        _outerShellMargin = outerMargin;

        var shellVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        shellVBox.AddThemeConstantOverride("separation", 10);
        outerMargin.AddChild(shellVBox);

        // Illuminated MUD: REIMAGINED Crest Header (used on Character Select & Character Creation)
        var crestCenter = new CenterContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        shellVBox.AddChild(crestCenter);
        _topCrestContainer = crestCenter;

        if (PainterlyAuthTheme.TitleCrestTexture is not null)
        {
            _titleCrestRect = new TextureRect
            {
                Texture = PainterlyAuthTheme.TitleCrestTexture,
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                CustomMinimumSize = new Vector2(680, 194),
                MouseFilter = MouseFilterEnum.Ignore,
            };
            crestCenter.AddChild(_titleCrestRect);
        }
        else
        {
            _fallbackTitleLabel = new Label
            {
                Text = "MUD: REIMAGINED",
                HorizontalAlignment = HorizontalAlignment.Center,
            };
            _fallbackTitleLabel.AddThemeFontSizeOverride("font_size", 28);
            _fallbackTitleLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.AntiqueGoldBright);
            crestCenter.AddChild(_fallbackTitleLabel);
        }

        // Body Host (switches between Centered Auth Frame, 2-Column Character Select, and 3-Column Character Creation)
        var bodyHost = new Control
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Pass,
        };
        shellVBox.AddChild(bodyHost);

        // Vertically & horizontally centered Crest + Dragon/Runic Auth Panel for Login / Register / QR Sign-In
        var authCenter = new CenterContainer
        {
            MouseFilter = MouseFilterEnum.Pass,
        };
        authCenter.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        bodyHost.AddChild(authCenter);
        _authCenteredFrame = authCenter;

        var authStack = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
            SizeFlagsVertical = SizeFlags.ShrinkCenter,
            Alignment = BoxContainer.AlignmentMode.Center,
        };
        authStack.AddThemeConstantOverride("separation", 6);
        authCenter.AddChild(authStack);

        if (PainterlyAuthTheme.TitleCrestTexture is not null)
        {
            var loginCrest = new TextureRect
            {
                Texture = PainterlyAuthTheme.TitleCrestTexture,
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                CustomMinimumSize = new Vector2(820, 206),
                SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            authStack.AddChild(loginCrest);
        }

        var authCard = PainterlyAuthTheme.CreateOrnatePanel(
            out var authCardContent,
            includeDragons: true,
            includeRunicFrame: true,
            padH: 82,
            padV: 56,
            padTop: 88,
            padBottom: 66);
        authCard.CustomMinimumSize = new Vector2(AuthCardWidthPx, 0);
        authCard.SizeFlagsHorizontal = SizeFlags.ShrinkCenter;
        authCard.SizeFlagsVertical = SizeFlags.ShrinkCenter;
        authStack.AddChild(authCard);

        var authInnerVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        authInnerVBox.AddThemeConstantOverride("separation", 12);
        authCardContent.AddChild(authInnerVBox);

        // Unified Segmented Tab Bar ("Sign In | Register | QR Sign-In") with soft candlelight glow
        var segmentedBar = PainterlyAuthTheme.CreateSegmentedTabBar(out var authTabsRow);
        AddAuthModeTabButton(authTabsRow, AuthOverlayTab.Login, "Sign In");
        authTabsRow.AddChild(PainterlyAuthTheme.CreateVerticalTabDivider());
        AddAuthModeTabButton(authTabsRow, AuthOverlayTab.Register, "Register");
        authTabsRow.AddChild(PainterlyAuthTheme.CreateVerticalTabDivider());
        AddAuthModeTabButton(authTabsRow, AuthOverlayTab.QrSignIn, "QR Sign-In");
        authInnerVBox.AddChild(segmentedBar);

        var authSubViewHost = new MarginContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        authInnerVBox.AddChild(authSubViewHost);

        RegisterTabView(authSubViewHost, AuthOverlayTab.Login, BuildLoginTab());
        RegisterTabView(authSubViewHost, AuthOverlayTab.Register, BuildRegisterTab());
        RegisterTabView(authSubViewHost, AuthOverlayTab.QrSignIn, BuildQrSignInTab());

        // Full-viewport Character Select & Character Creation views
        RegisterFullRectTabView(bodyHost, AuthOverlayTab.CharacterSelect, BuildCharacterSelectTab());
        RegisterFullRectTabView(bodyHost, AuthOverlayTab.CharacterCreation, BuildCharacterCreationTab());

        // Bottom Painterly Status Banner (hidden when idle so there is no distracting banner on Login/Logout)
        _statusBackdrop = new PanelContainer
        {
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
            MouseFilter = MouseFilterEnum.Ignore,
            Visible = false,
        };
        _statusBackdrop.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = new Color(0.08f, 0.10f, 0.15f, 0.82f),
            BorderColor = new Color(PainterlyAuthTheme.AntiqueGold.R, PainterlyAuthTheme.AntiqueGold.G, PainterlyAuthTheme.AntiqueGold.B, 0.38f),
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 6,
            CornerRadiusTopRight = 6,
            CornerRadiusBottomLeft = 6,
            CornerRadiusBottomRight = 6,
            ContentMarginLeft = 16,
            ContentMarginRight = 16,
            ContentMarginTop = 5,
            ContentMarginBottom = 5,
        });
        shellVBox.AddChild(_statusBackdrop);

        _statusBanner = new Label
        {
            Text = string.Empty,
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.Off,
        };
        _statusBanner.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _statusBanner.AddThemeColorOverride("font_color", PainterlyAuthTheme.MutedSandstone);
        _statusBackdrop.AddChild(_statusBanner);

        // QR status polling timer
        _qrPollTimer = new Godot.Timer
        {
            WaitTime = QrPollIntervalSeconds,
            OneShot = false,
            Autostart = false,
        };
        _qrPollTimer.Timeout += OnQrPollTimerTimeout;
        AddChild(_qrPollTimer);

        // Top-right Close button (shown only when overlay is dismissible)
        _closeButton = new Button
        {
            Text = "✕",
            CustomMinimumSize = new Vector2(34, 34),
            AnchorLeft = 1f,
            AnchorRight = 1f,
            AnchorTop = 0f,
            AnchorBottom = 0f,
            GrowHorizontal = GrowDirection.Begin,
            OffsetLeft = -52,
            OffsetTop = 16,
            OffsetRight = -18,
            OffsetBottom = 50,
            TooltipText = "Close",
        };
        _closeButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        PainterlyAuthTheme.StyleSecondaryButton(_closeButton, active: false);
        _closeButton.Pressed += Close;
        AddChild(_closeButton);

        // Top-right Account Logout button (visible on Character Select screen, tucked cleanly inside the outer dragon frame)
        _accountLogoutButton = new Button
        {
            Name = "AccountLogoutButton",
            Text = "Logout",
            Icon = ObsidianGlassStyleFactory.CreateExitIconTexture(),
            CustomMinimumSize = new Vector2(102, 34),
            AnchorLeft = 1f,
            AnchorRight = 1f,
            AnchorTop = 0f,
            AnchorBottom = 0f,
            GrowHorizontal = GrowDirection.Begin,
            OffsetLeft = -218,
            OffsetTop = 78,
            OffsetRight = -116,
            OffsetBottom = 112,
            TooltipText = "Log out of account and return to Login",
            Visible = false,
        };
        _accountLogoutButton.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        PainterlyAuthTheme.StylePillButton(_accountLogoutButton, active: false);
        _accountLogoutButton.Pressed += LogoutToAccountLogin;
        AddChild(_accountLogoutButton);

        PopulateRaceAndClassPickers();
        RebuildRealmButtonsUi();
        RebuildCharacterRosterUi();
        UpdateTabAccessState();
        SwitchTab(_activeTab);
    }

    public override void _ExitTree()
    {
        StopQrPolling();
        UnsubscribeAuthClient();
    }

    private void AddAuthModeTabButton(HBoxContainer parent, AuthOverlayTab tab, string label)
    {
        var btn = new Button
        {
            Text = label,
            CustomMinimumSize = new Vector2(0, 36),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseDefaultCursorShape = CursorShape.PointingHand,
        };
        btn.AddThemeFontSizeOverride("font_size", 14);
        PainterlyAuthTheme.StyleSegmentedTabButton(btn, active: false);
        btn.Pressed += () => SwitchTab(tab);
        parent.AddChild(btn);
        _authModeTabButtons[tab] = btn;
    }

    private void RegisterTabView(Control host, AuthOverlayTab tab, Control view)
    {
        view.SizeFlagsHorizontal = SizeFlags.ExpandFill;
        view.SizeFlagsVertical = SizeFlags.ExpandFill;
        view.Visible = false;
        host.AddChild(view);
        _tabViews[tab] = view;
    }

    private void RegisterFullRectTabView(Control host, AuthOverlayTab tab, Control view)
    {
        view.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        view.Visible = false;
        host.AddChild(view);
        _tabViews[tab] = view;
    }

    // =========================================================================
    // Tab Builders — Login / Register / QR Sign-In
    // =========================================================================

    private Control BuildLoginTab()
    {
        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", SectionSeparationPx);

        _loginEmailInput = CreateGildedField(vbox, "Email Address", "adventurer@realm.com", secret: false);
        _loginPasswordInput = CreateGildedField(vbox, "Password", "Enter password", secret: true);
        _loginTotpInput = CreateGildedField(vbox, "Authenticator 2FA (Optional)", "6-digit TOTP code", secret: false);
        _loginTotpInput.MaxLength = CharacterCreationLogic.TotpCodeLength;

        _loginEmailInput.TextSubmitted += submitted => _ = SubmitLoginAsync();
        _loginPasswordInput.TextSubmitted += submitted => _ = SubmitLoginAsync();
        _loginTotpInput.TextSubmitted += submitted => _ = SubmitLoginAsync();

        var ctaSpacer = new Control { CustomMinimumSize = new Vector2(0, 4) };
        vbox.AddChild(ctaSpacer);

        _loginSubmitButton = new PainterlyGoldButton
        {
            Text = "Login",
            CustomMinimumSize = new Vector2(246, 66),
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
        };
        _loginSubmitButton.AddThemeFontSizeOverride("font_size", 17);
        _loginSubmitButton.Pressed += () => _ = SubmitLoginAsync();
        vbox.AddChild(_loginSubmitButton);

        // Phone 2FA Verification Step (shown after password check requires phone code)
        _phone2FaSection = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Visible = false,
        };
        _phone2FaSection.AddThemeConstantOverride("separation", RowSeparationPx);
        vbox.AddChild(_phone2FaSection);

        _phone2FaSection.AddChild(PainterlyAuthTheme.CreateGoldDivider());

        _loginPhoneCodeInput = CreateGildedField(_phone2FaSection, "6-Digit Phone Code", "Enter 6-digit SMS code", secret: false);
        _loginPhoneCodeInput.MaxLength = CharacterCreationLogic.PhoneCodeLength;
        _loginPhoneCodeInput.TextSubmitted += submitted => _ = SubmitLoginAsync();

        // Unified segmented button bar matching the top auth tabs
        var phone2FaBar = PainterlyAuthTheme.CreateSegmentedTabBar(out var phone2FaButtons);

        _loginVerifyPhoneButton = new Button
        {
            Text = "Verify Code & Sign In",
            CustomMinimumSize = new Vector2(0, 36),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseDefaultCursorShape = CursorShape.PointingHand,
        };
        _loginVerifyPhoneButton.AddThemeFontSizeOverride("font_size", 14);
        PainterlyAuthTheme.StyleSegmentedTabButton(_loginVerifyPhoneButton, active: true);
        _loginVerifyPhoneButton.Pressed += () => _ = SubmitLoginAsync();
        phone2FaButtons.AddChild(_loginVerifyPhoneButton);

        phone2FaButtons.AddChild(PainterlyAuthTheme.CreateVerticalTabDivider());

        _loginResendPhoneButton = new Button
        {
            Text = "Resend Code",
            CustomMinimumSize = new Vector2(0, 36),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseDefaultCursorShape = CursorShape.PointingHand,
        };
        _loginResendPhoneButton.AddThemeFontSizeOverride("font_size", 14);
        PainterlyAuthTheme.StyleSegmentedTabButton(_loginResendPhoneButton, active: false);
        _loginResendPhoneButton.Pressed += () => _ = ResendPhoneCodeAsync();
        phone2FaButtons.AddChild(_loginResendPhoneButton);

        _phone2FaSection.AddChild(phone2FaBar);
        return vbox;
    }

    private Control BuildRegisterTab()
    {
        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 8);

        _registerEmailInput = CreateGildedField(vbox, "Email Address", "adventurer@realm.com", secret: false);
        _registerPhoneInput = CreateGildedField(vbox, "Phone Number (2FA)", "+1 (555) 123-4567", secret: false);
        _registerDisplayNameInput = CreateGildedField(vbox, "Display Name (Optional)", "Your adventurer handle", secret: false);
        _registerDisplayNameInput.MaxLength = CharacterCreationLogic.MaxDisplayNameLength;
        _registerPasswordInput = CreateGildedField(vbox, "Password", $"At least {CharacterCreationLogic.MinPasswordLength} characters", secret: true);
        _registerConfirmPasswordInput = CreateGildedField(vbox, "Confirm Password", "Re-enter password", secret: true);
        _registerConfirmPasswordInput.TextSubmitted += submitted => _ = SubmitRegistrationAsync();

        var regButtonsRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        regButtonsRow.AddThemeConstantOverride("separation", RowSeparationPx);

        _registerSubmitButton = new PainterlyGoldButton
        {
            Text = "Register",
            CustomMinimumSize = new Vector2(246, 66),
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
        };
        _registerSubmitButton.AddThemeFontSizeOverride("font_size", 17);
        _registerSubmitButton.Pressed += () => _ = SubmitRegistrationAsync();
        regButtonsRow.Alignment = BoxContainer.AlignmentMode.Center;
        regButtonsRow.AddChild(_registerSubmitButton);

        vbox.AddChild(regButtonsRow);
        return vbox;
    }

    private Control BuildQrSignInTab()
    {
        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", SectionSeparationPx);

        vbox.AddChild(CreatePainterlyHeading("Mobile Companion QR Sign-In", HorizontalAlignment.Center));

        var instructions = new Label
        {
            Text = "Scan or approve this short-lived challenge token in your signed-in mobile companion app:",
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
        };
        instructions.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        instructions.AddThemeColorOverride("font_color", PainterlyAuthTheme.MutedSandstone);
        vbox.AddChild(instructions);

        var tokenCard = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        tokenCard.AddThemeStyleboxOverride("panel", PainterlyAuthTheme.CreateInsetCardStyle(highlighted: false, padH: 14, padV: 12));
        vbox.AddChild(tokenCard);

        var tokenVBox = new VBoxContainer();
        tokenVBox.AddThemeConstantOverride("separation", CompactSeparationPx);
        tokenCard.AddChild(tokenVBox);

        _qrCodeLabel = new Label
        {
            Text = "Generating QR challenge...",
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.Arbitrary,
        };
        _qrCodeLabel.AddThemeFontSizeOverride("font_size", FontSizeQrTokenPx);
        _qrCodeLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.AntiqueGoldBright);
        tokenVBox.AddChild(_qrCodeLabel);

        _qrUriLabel = new Label
        {
            Text = string.Empty,
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.Arbitrary,
        };
        _qrUriLabel.AddThemeFontSizeOverride("font_size", FontSizeSmallPx);
        _qrUriLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.MutedSandstone);
        tokenVBox.AddChild(_qrUriLabel);

        _qrStatusLabel = new Label
        {
            Text = "Status: Waiting for challenge...",
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        _qrStatusLabel.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _qrStatusLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.ParchmentIvory);
        vbox.AddChild(_qrStatusLabel);

        _qrRefreshButton = new PainterlyGoldButton
        {
            Text = "Generate QR",
            CustomMinimumSize = new Vector2(256, 66),
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
        };
        _qrRefreshButton.AddThemeFontSizeOverride("font_size", 16);
        _qrRefreshButton.Pressed += () => _ = BeginQrChallengeAsync();
        vbox.AddChild(_qrRefreshButton);

        return vbox;
    }

    // =========================================================================
    // Tab Builder — Two-Column Painterly Character Selection (Realm-Grouped)
    // =========================================================================

    private Control BuildCharacterSelectTab()
    {
        var split = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        split.AddThemeConstantOverride("separation", 28);

        // Left Column (~36% width): Clean Part B "YOUR HEROES" Roster Frame (9-slice filigree corners)
        var rosterFrame = new PainterlyRosterFramePanel(out var rosterHost, padH: 26, padV: 28);
        rosterFrame.CustomMinimumSize = new Vector2(410, 0);
        rosterFrame.SizeFlagsHorizontal = SizeFlags.ExpandFill;
        rosterFrame.SizeFlagsStretchRatio = 0.37f;
        rosterFrame.SizeFlagsVertical = SizeFlags.ExpandFill;
        split.AddChild(rosterFrame);

        var rosterVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        rosterVBox.AddThemeConstantOverride("separation", 10);
        rosterHost.AddChild(rosterVBox);

        // Clean dead-center "YOUR HEROES" heading with delicate centered flourish directly below (matching Part B)
        var titleBlock = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Alignment = BoxContainer.AlignmentMode.Center,
        };
        titleBlock.AddThemeConstantOverride("separation", 2);
        rosterVBox.AddChild(titleBlock);

        var heroesHeading = CreatePainterlyHeading("YOUR HEROES", HorizontalAlignment.Center);
        heroesHeading.AddThemeFontSizeOverride("font_size", 22);
        titleBlock.AddChild(heroesHeading);

        if (PainterlyAuthTheme.HeroesTitleFlourishTexture is not null)
        {
            var titleFlourish = new TextureRect
            {
                Texture = PainterlyAuthTheme.HeroesTitleFlourishTexture,
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                CustomMinimumSize = new Vector2(165, 22),
                SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            titleBlock.AddChild(titleFlourish);
        }

        var scroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        rosterVBox.AddChild(scroll);

        _characterListContainer = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _characterListContainer.AddThemeConstantOverride("separation", 10);
        scroll.AddChild(_characterListContainer);

        // Single thin antique-gold horizontal separator directly above Create New Hero (matching Part B)
        rosterVBox.AddChild(PainterlyAuthTheme.CreateGoldDivider());

        _createNewCharButton = new PainterlyGoldButton
        {
            Text = "Create New Hero",
            CustomMinimumSize = new Vector2(226, 56),
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
        };
        _createNewCharButton.AddThemeFontSizeOverride("font_size", 15);
        _createNewCharButton.Pressed += () => SwitchTab(AuthOverlayTab.CharacterCreation);
        rosterVBox.AddChild(_createNewCharButton);

        // Subtle roster slot count tucked quietly beneath the button so it never offsets "YOUR HEROES"
        _rosterCountLabel = new Label
        {
            Text = $"0 / {CharacterCreationLogic.MaxCharactersPerAccount} Heroes",
            HorizontalAlignment = HorizontalAlignment.Center,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _rosterCountLabel.AddThemeFontSizeOverride("font_size", FontSizeSmallPx);
        _rosterCountLabel.AddThemeColorOverride("font_color", new Color(PainterlyAuthTheme.MutedSandstone.R, PainterlyAuthTheme.MutedSandstone.G, PainterlyAuthTheme.MutedSandstone.B, 0.72f));
        rosterVBox.AddChild(_rosterCountLabel);

        // Right Column (~60% width): Open Atmospheric Hero Showcase standing in the faint beam of light
        var showcaseVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = 0.60f,
            Alignment = BoxContainer.AlignmentMode.End,
        };
        showcaseVBox.AddThemeConstantOverride("separation", 10);
        split.AddChild(showcaseVBox);

        _selectAvatarPreview = new DynamicCharacterAvatarControl
        {
            ShowFloatingDais = false,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        showcaseVBox.AddChild(_selectAvatarPreview);

        // Translucent gilded hero nameplate banner over the floor pedestal
        var heroBanner = new PanelContainer
        {
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
            CustomMinimumSize = new Vector2(360, 0),
        };
        heroBanner.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = new Color(0.06f, 0.08f, 0.12f, 0.72f),
            BorderColor = new Color(PainterlyAuthTheme.AntiqueGold.R, PainterlyAuthTheme.AntiqueGold.G, PainterlyAuthTheme.AntiqueGold.B, 0.42f),
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 8,
            CornerRadiusTopRight = 8,
            CornerRadiusBottomLeft = 8,
            CornerRadiusBottomRight = 8,
            ContentMarginLeft = 24,
            ContentMarginRight = 24,
            ContentMarginTop = 8,
            ContentMarginBottom = 8,
        });
        showcaseVBox.AddChild(heroBanner);

        var bannerVBox = new VBoxContainer { Alignment = BoxContainer.AlignmentMode.Center };
        bannerVBox.AddThemeConstantOverride("separation", 2);
        heroBanner.AddChild(bannerVBox);

        _selectHeroNameLabel = new Label
        {
            Text = "Select a Hero",
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        _selectHeroNameLabel.AddThemeFontSizeOverride("font_size", 22);
        _selectHeroNameLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.ParchmentIvory);
        bannerVBox.AddChild(_selectHeroNameLabel);

        _selectHeroMetaLabel = new Label
        {
            Text = "No character selected",
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        _selectHeroMetaLabel.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _selectHeroMetaLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.AntiqueGoldBright);
        bannerVBox.AddChild(_selectHeroMetaLabel);

        _selectHeroRealmLocationLabel = new Label
        {
            Text = string.Empty,
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        _selectHeroRealmLocationLabel.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _selectHeroRealmLocationLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.MutedSandstone);
        bannerVBox.AddChild(_selectHeroRealmLocationLabel);

        _enterRealmButton = new PainterlyGoldButton
        {
            Text = "Enter Realm",
            CustomMinimumSize = new Vector2(268, 68),
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
        };
        _enterRealmButton.AddThemeFontSizeOverride("font_size", 17);
        _enterRealmButton.Pressed += () => _ = EnterSelectedCharacterAsync();
        showcaseVBox.AddChild(_enterRealmButton);

        return split;
    }

    // =========================================================================
    // Tab Builder — Three-Column Painterly Character Creation Sanctuary
    // =========================================================================

    private Control BuildCharacterCreationTab()
    {
        var cols = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        cols.AddThemeConstantOverride("separation", 18);

        // ---------------------------------------------------------------------
        // LEFT COLUMN (~35%): ORIGIN & IDENTITY + Rich Race & Class Perks
        // ---------------------------------------------------------------------
        var leftFrame = new PainterlyRosterFramePanel(out var leftHost, padH: 26, padV: 26);
        leftFrame.CustomMinimumSize = new Vector2(300, 0);
        leftFrame.SizeFlagsHorizontal = SizeFlags.ExpandFill;
        leftFrame.SizeFlagsStretchRatio = 0.35f;
        leftFrame.SizeFlagsVertical = SizeFlags.ExpandFill;
        cols.AddChild(leftFrame);

        var leftScroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        leftHost.AddChild(leftScroll);

        var leftVBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        leftVBox.AddThemeConstantOverride("separation", 10);
        leftScroll.AddChild(leftVBox);

        // Centered "ORIGIN & IDENTITY" header + concept flourish
        var leftTitleBlock = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill, Alignment = BoxContainer.AlignmentMode.Center };
        leftTitleBlock.AddThemeConstantOverride("separation", 2);
        leftVBox.AddChild(leftTitleBlock);

        var leftHeading = CreatePainterlyHeading("ORIGIN & IDENTITY", HorizontalAlignment.Center);
        leftHeading.AddThemeFontSizeOverride("font_size", 20);
        leftTitleBlock.AddChild(leftHeading);
        if (PainterlyAuthTheme.HeroesTitleFlourishTexture is not null)
        {
            leftTitleBlock.AddChild(new TextureRect
            {
                Texture = PainterlyAuthTheme.HeroesTitleFlourishTexture,
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                CustomMinimumSize = new Vector2(155, 20),
                SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
                MouseFilter = MouseFilterEnum.Ignore,
            });
        }

        // First & Last Name
        var nameRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        nameRow.AddThemeConstantOverride("separation", 10);
        leftVBox.AddChild(nameRow);

        var firstCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        firstCol.AddThemeConstantOverride("separation", 3);
        firstCol.AddChild(CreateFieldCaption("First Name:"));
        _charFirstNameInput = new LineEdit
        {
            PlaceholderText = "e.g. Aldric",
            MaxLength = CharacterCreationLogic.MaxSingleNamePartLength,
            CustomMinimumSize = new Vector2(0, 34),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _charFirstNameInput.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        PainterlyAuthTheme.StyleGildedInput(_charFirstNameInput);
        _charFirstNameInput.TextChanged += _ => RefreshCreationAvatarPreview();
        firstCol.AddChild(_charFirstNameInput);
        nameRow.AddChild(firstCol);

        var lastCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        lastCol.AddThemeConstantOverride("separation", 3);
        lastCol.AddChild(CreateFieldCaption("Last Name:"));
        _charLastNameInput = new LineEdit
        {
            PlaceholderText = "e.g. Thorne",
            MaxLength = CharacterCreationLogic.MaxSingleNamePartLength,
            CustomMinimumSize = new Vector2(0, 34),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _charLastNameInput.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        PainterlyAuthTheme.StyleGildedInput(_charLastNameInput);
        _charLastNameInput.TextChanged += _ => RefreshCreationAvatarPreview();
        lastCol.AddChild(_charLastNameInput);
        nameRow.AddChild(lastCol);

        // Realm Selector (wrapping HFlowContainer so 3, 4, 5+ realms scale gracefully)
        leftVBox.AddChild(PainterlyAuthTheme.CreateSectionBanner("REALM"));
        _realmButtonsRow = new HFlowContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Alignment = FlowContainer.AlignmentMode.Center,
        };
        _realmButtonsRow.AddThemeConstantOverride("h_separation", 8);
        _realmButtonsRow.AddThemeConstantOverride("v_separation", 6);
        leftVBox.AddChild(_realmButtonsRow);

        var realmCard = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        realmCard.AddThemeStyleboxOverride("panel", PainterlyAuthTheme.CreateGildedTrayStyle(padH: 12, padV: 8));
        leftVBox.AddChild(realmCard);

        var realmVBox = new VBoxContainer();
        realmVBox.AddThemeConstantOverride("separation", 4);
        realmCard.AddChild(realmVBox);

        _realmPurposeLabel = new Label
        {
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _realmPurposeLabel.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _realmPurposeLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.AntiqueGoldBright);
        realmVBox.AddChild(_realmPurposeLabel);

        _realmSettingsLabel = new Label
        {
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _realmSettingsLabel.AddThemeFontSizeOverride("font_size", FontSizeSmallPx);
        _realmSettingsLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.ParchmentIvory);
        realmVBox.AddChild(_realmSettingsLabel);

        // Race & Perks Gilded Tray
        leftVBox.AddChild(PainterlyAuthTheme.CreateSectionBanner("RACE & PERKS"));
        var racePerkCard = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        racePerkCard.AddThemeStyleboxOverride("panel", PainterlyAuthTheme.CreateGildedTrayStyle(padH: 12, padV: 10));
        leftVBox.AddChild(racePerkCard);

        var racePerkVBox = new VBoxContainer();
        racePerkVBox.AddThemeConstantOverride("separation", 8);
        racePerkCard.AddChild(racePerkVBox);

        _racePicker = new OptionButton
        {
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
            CustomMinimumSize = new Vector2(180, 34),
        };
        _racePicker.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        PainterlyAuthTheme.StyleOptionButton(_racePicker);
        _racePicker.ItemSelected += OnRaceSelected;
        racePerkVBox.AddChild(_racePicker);

        _racePerksFlow = new FlowContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Alignment = FlowContainer.AlignmentMode.Center,
        };
        _racePerksFlow.AddThemeConstantOverride("h_separation", 6);
        _racePerksFlow.AddThemeConstantOverride("v_separation", 6);
        racePerkVBox.AddChild(_racePerksFlow);

        var raceStatsCenter = new CenterContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        racePerkVBox.AddChild(raceStatsCenter);

        _raceStatsGrid = new GridContainer
        {
            Columns = 2,
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
        };
        _raceStatsGrid.AddThemeConstantOverride("h_separation", 18);
        _raceStatsGrid.AddThemeConstantOverride("v_separation", 3);
        raceStatsCenter.AddChild(_raceStatsGrid);

        // Class & Abilities Gilded Tray with live gilded Class Emblem
        leftVBox.AddChild(PainterlyAuthTheme.CreateSectionBanner("CLASS & ABILITIES"));
        var classPerkCard = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        classPerkCard.AddThemeStyleboxOverride("panel", PainterlyAuthTheme.CreateGildedTrayStyle(padH: 12, padV: 10));
        leftVBox.AddChild(classPerkCard);

        var classPerkVBox = new VBoxContainer();
        classPerkVBox.AddThemeConstantOverride("separation", 8);
        classPerkCard.AddChild(classPerkVBox);

        var classHeaderRow = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Alignment = BoxContainer.AlignmentMode.Center,
        };
        classHeaderRow.AddThemeConstantOverride("separation", 10);
        classPerkVBox.AddChild(classHeaderRow);

        _creationClassEmblem = new TextureRect
        {
            ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
            StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
            CustomMinimumSize = new Vector2(38, 38),
            SizeFlagsVertical = SizeFlags.ShrinkCenter,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        classHeaderRow.AddChild(_creationClassEmblem);

        _classPicker = new OptionButton
        {
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
            CustomMinimumSize = new Vector2(180, 34),
        };
        _classPicker.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        PainterlyAuthTheme.StyleOptionButton(_classPicker);
        _classPicker.ItemSelected += OnClassSelected;
        classHeaderRow.AddChild(_classPicker);

        // Balance spacer matching the 38px emblem on the left so _classPicker stays
        // dead-center and vertically aligned with _racePicker above.
        classHeaderRow.AddChild(new Control
        {
            CustomMinimumSize = new Vector2(38, 1),
            MouseFilter = MouseFilterEnum.Ignore,
        });

        _classPerksFlow = new FlowContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Alignment = FlowContainer.AlignmentMode.Center,
        };
        _classPerksFlow.AddThemeConstantOverride("h_separation", 6);
        _classPerksFlow.AddThemeConstantOverride("v_separation", 6);
        classPerkVBox.AddChild(_classPerksFlow);

        // Gilded Lawful Alignment Seal Plaque
        var alignmentSeal = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        alignmentSeal.AddThemeStyleboxOverride("panel", PainterlyAuthTheme.CreateGildedTrayStyle(padH: 10, padV: 6));
        leftVBox.AddChild(alignmentSeal);

        _lawfulToggle = new CheckButton
        {
            Text = "⚖  Lawful Alignment - Protected in the realm",
            ButtonPressed = true,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _lawfulToggle.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _lawfulToggle.AddThemeColorOverride("font_color", PainterlyAuthTheme.AntiqueGoldBright);
        alignmentSeal.AddChild(_lawfulToggle);

        // ---------------------------------------------------------------------
        // CENTER COLUMN (~28%): Live Dynamic Unarmored Avatar + Appearance
        // ---------------------------------------------------------------------
        var centerVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = 0.28f,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        centerVBox.AddThemeConstantOverride("separation", 8);
        cols.AddChild(centerVBox);

        _creationHeroPreviewLabel = new Label
        {
            Text = "Unarmored Adventurer Preview",
            HorizontalAlignment = HorizontalAlignment.Center,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _creationHeroPreviewLabel.AddThemeFontSizeOverride("font_size", FontSizeHeadingPx);
        _creationHeroPreviewLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.AntiqueGoldBright);
        centerVBox.AddChild(_creationHeroPreviewLabel);

        _creationAvatarPreview = new DynamicCharacterAvatarControl
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        centerVBox.AddChild(_creationAvatarPreview);

        // Compact 2-column appearance selector card below the runic dais
        var appearanceCard = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        appearanceCard.AddThemeStyleboxOverride("panel", PainterlyAuthTheme.CreateInsetCardStyle(highlighted: false, radius: 10, padH: 12, padV: 10));
        centerVBox.AddChild(appearanceCard);

        var appearanceGrid = new GridContainer { Columns = 2, SizeFlagsHorizontal = SizeFlags.ExpandFill };
        appearanceGrid.AddThemeConstantOverride("h_separation", 8);
        appearanceGrid.AddThemeConstantOverride("v_separation", 6);
        appearanceCard.AddChild(appearanceGrid);

        _genderPicker = AddAppearanceDropdown(appearanceGrid, "Gender", CharacterAppearanceOptions.Genders);
        _buildPicker = AddAppearanceDropdown(appearanceGrid, "Build", CharacterAppearanceOptions.Builds);
        _skinTonePicker = AddAppearanceDropdown(appearanceGrid, "Skin Tone", CharacterAppearanceOptions.SkinTones);
        _hairStylePicker = AddAppearanceDropdown(appearanceGrid, "Hair Style", CharacterAppearanceOptions.HairStyles);
        _hairColorPicker = AddAppearanceDropdown(appearanceGrid, "Hair Color", CharacterAppearanceOptions.HairColors);
        _eyeColorPicker = AddAppearanceDropdown(appearanceGrid, "Eye Color", CharacterAppearanceOptions.EyeColors);

        // ---------------------------------------------------------------------
        // RIGHT COLUMN (~37%): ATTRIBUTES & FATE (matching frame, CP Orb, 6 Stats, Derived, CTA)
        // ---------------------------------------------------------------------
        var rightFrame = new PainterlyRosterFramePanel(out var rightHost, padH: 26, padV: 26);
        rightFrame.CustomMinimumSize = new Vector2(330, 0);
        rightFrame.SizeFlagsHorizontal = SizeFlags.ExpandFill;
        rightFrame.SizeFlagsStretchRatio = 0.37f;
        rightFrame.SizeFlagsVertical = SizeFlags.ExpandFill;
        cols.AddChild(rightFrame);

        var rightOuterVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        rightOuterVBox.AddThemeConstantOverride("separation", 8);
        rightHost.AddChild(rightOuterVBox);

        var rightScroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        rightOuterVBox.AddChild(rightScroll);

        var rightVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        rightVBox.AddThemeConstantOverride("separation", 8);
        rightScroll.AddChild(rightVBox);

        // Centered "ATTRIBUTES & FATE" header + concept flourish
        var rightTitleBlock = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill, Alignment = BoxContainer.AlignmentMode.Center };
        rightTitleBlock.AddThemeConstantOverride("separation", 2);
        rightVBox.AddChild(rightTitleBlock);

        var rightHeading = CreatePainterlyHeading("ATTRIBUTES & FATE", HorizontalAlignment.Center);
        rightHeading.AddThemeFontSizeOverride("font_size", 20);
        rightTitleBlock.AddChild(rightHeading);
        if (PainterlyAuthTheme.HeroesTitleFlourishTexture is not null)
        {
            rightTitleBlock.AddChild(new TextureRect
            {
                Texture = PainterlyAuthTheme.HeroesTitleFlourishTexture,
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                CustomMinimumSize = new Vector2(155, 20),
                SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
                MouseFilter = MouseFilterEnum.Ignore,
            });
        }

        // Glowing CP Orb with sleek velvet-and-gold Reset pill (Randomize removed as requested)
        var orbRow = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Alignment = BoxContainer.AlignmentMode.Center,
        };
        orbRow.AddThemeConstantOverride("separation", 18);
        rightVBox.AddChild(orbRow);

        var resetBtn = new Button
        {
            Text = "Reset",
            CustomMinimumSize = new Vector2(90, 32),
            SizeFlagsVertical = SizeFlags.ShrinkCenter,
        };
        resetBtn.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        PainterlyAuthTheme.StylePillButton(resetBtn, active: false);
        resetBtn.Pressed += () =>
        {
            _allocatedStats = _logic.ResetStats(_selectedRaceId);
            RefreshStatAllocatorUi();
        };
        orbRow.AddChild(resetBtn);

        _cpOrb = new PainterlyCpOrbControl();
        orbRow.AddChild(_cpOrb);

        // Balance spacer on right so the CP Orb stays visually dead-center
        orbRow.AddChild(new Control { CustomMinimumSize = new Vector2(90, 1) });

        _remainingCpLabel = new Label
        {
            Visible = false,
        };
        rightVBox.AddChild(_remainingCpLabel);

        // Primary Attributes section banner + 6 rows with circular antique-bronze -/+ and sea-teal->amber->crimson bars
        rightVBox.AddChild(PainterlyAuthTheme.CreateSectionBanner("PRIMARY ATTRIBUTES"));

        var statsList = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        statsList.AddThemeConstantOverride("separation", 7);
        rightVBox.AddChild(statsList);

        foreach (var stat in CharacterCreationLogic.AllStats)
        {
            statsList.AddChild(BuildStatRow(stat));
        }

        // Illuminated 2-Column Level 1 Derived Stats Ledger Plaque
        var derivedCard = new PanelContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        derivedCard.AddThemeStyleboxOverride("panel", PainterlyAuthTheme.CreateGildedTrayStyle(padH: 12, padV: 9));
        rightVBox.AddChild(derivedCard);

        var derivedVBox = new VBoxContainer();
        derivedVBox.AddThemeConstantOverride("separation", 6);
        derivedCard.AddChild(derivedVBox);

        derivedVBox.AddChild(PainterlyAuthTheme.CreateSectionBanner("LEVEL 1 DERIVED STATS"));

        _derivedStatsGrid = new GridContainer
        {
            Columns = 2,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _derivedStatsGrid.AddThemeConstantOverride("h_separation", 14);
        _derivedStatsGrid.AddThemeConstantOverride("v_separation", 4);
        derivedVBox.AddChild(_derivedStatsGrid);

        // Action Row pinned cleanly at bottom of right panel: Back pill + unchanged FORGE & ENTER REALM button
        var createActionsRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        createActionsRow.AddThemeConstantOverride("separation", 10);
        rightOuterVBox.AddChild(createActionsRow);

        var backToSelectBtn = new Button
        {
            Text = "Back",
            CustomMinimumSize = new Vector2(88, 38),
            SizeFlagsVertical = SizeFlags.ShrinkCenter,
        };
        backToSelectBtn.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        PainterlyAuthTheme.StylePillButton(backToSelectBtn, active: false);
        backToSelectBtn.Pressed += () => SwitchTab(AuthOverlayTab.CharacterSelect);
        createActionsRow.AddChild(backToSelectBtn);

        _createEnterButton = new PainterlyGoldButton
        {
            Text = "FORGE & ENTER REALM",
            CustomMinimumSize = new Vector2(240, 48),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _createEnterButton.AddThemeFontSizeOverride("font_size", 15);
        _createEnterButton.Pressed += () => _ = SubmitCharacterCreationAsync();
        createActionsRow.AddChild(_createEnterButton);

        return cols;
    }

    private Control BuildStatRow(PrimaryStatKind stat)
    {
        var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddThemeConstantOverride("separation", 5);

        var nameLbl = new Label
        {
            Text = stat.ToString(),
            CustomMinimumSize = new Vector2(66, 0),
        };
        nameLbl.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        nameLbl.AddThemeColorOverride("font_color", PainterlyAuthTheme.ParchmentIvory);
        row.AddChild(nameLbl);

        var minusBtn = new Button
        {
            Text = "−",
            CustomMinimumSize = new Vector2(26, 26),
        };
        minusBtn.AddThemeFontSizeOverride("font_size", 14);
        PainterlyAuthTheme.StyleCircularStatButton(minusBtn);
        minusBtn.Pressed += () => AdjustStat(stat, increment: false);
        row.AddChild(minusBtn);
        _statMinusButtons[stat] = minusBtn;

        var valInput = new LineEdit
        {
            CustomMinimumSize = new Vector2(44, 26),
            Alignment = HorizontalAlignment.Center,
            MaxLength = 3,
            SelectAllOnFocus = true,
        };
        valInput.AddThemeFontSizeOverride("font_size", 13);
        PainterlyAuthTheme.StyleGildedInput(valInput);
        // Compact inner padding so 3-digit numbers (e.g. 135) fit cleanly
        if (valInput.GetThemeStylebox("normal") is StyleBoxFlat normSb)
        {
            var compactNorm = (StyleBoxFlat)normSb.Duplicate();
            compactNorm.ContentMarginLeft = 4;
            compactNorm.ContentMarginRight = 4;
            compactNorm.ContentMarginTop = 2;
            compactNorm.ContentMarginBottom = 2;
            valInput.AddThemeStyleboxOverride("normal", compactNorm);
        }
        if (valInput.GetThemeStylebox("focus") is StyleBoxFlat focSb)
        {
            var compactFoc = (StyleBoxFlat)focSb.Duplicate();
            compactFoc.ContentMarginLeft = 4;
            compactFoc.ContentMarginRight = 4;
            compactFoc.ContentMarginTop = 2;
            compactFoc.ContentMarginBottom = 2;
            valInput.AddThemeStyleboxOverride("focus", compactFoc);
        }
        valInput.TextSubmitted += _ => CommitStatInput(stat);
        valInput.FocusExited += () => CommitStatInput(stat);
        row.AddChild(valInput);
        _statValueInputs[stat] = valInput;

        var plusBtn = new Button
        {
            Text = "+",
            CustomMinimumSize = new Vector2(26, 26),
        };
        plusBtn.AddThemeFontSizeOverride("font_size", 14);
        PainterlyAuthTheme.StyleCircularStatButton(plusBtn);
        plusBtn.Pressed += () => AdjustStat(stat, increment: true);
        row.AddChild(plusBtn);
        _statPlusButtons[stat] = plusBtn;

        var bar = new PainterlyStatBar
        {
            CustomMinimumSize = new Vector2(84, 18),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        row.AddChild(bar);
        _statBars[stat] = bar;

        var boundsLbl = new Label
        {
            CustomMinimumSize = new Vector2(56, 0),
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        boundsLbl.AddThemeFontSizeOverride("font_size", FontSizeSmallPx);
        boundsLbl.AddThemeColorOverride("font_color", PainterlyAuthTheme.MutedSandstone);
        row.AddChild(boundsLbl);
        _statBoundsLabels[stat] = boundsLbl;

        return row;
    }

    private OptionButton AddAppearanceDropdown(GridContainer grid, string title, IReadOnlyList<string> options)
    {
        var cell = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        cell.AddThemeConstantOverride("separation", 2);
        cell.AddChild(CreateFieldCaption(title));

        var picker = new OptionButton
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, 30),
        };
        picker.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        PainterlyAuthTheme.StyleOptionButton(picker);
        foreach (string option in options)
        {
            picker.AddItem(option);
        }
        picker.ItemSelected += _ => RefreshCreationAvatarPreview();

        cell.AddChild(picker);
        grid.AddChild(cell);
        return picker;
    }

    // =========================================================================
    // User Actions (Preserved Auth, 2FA, QR, Realm Entry & Creation Flows)
    // =========================================================================

    private async Task SubmitLoginAsync()
    {
        string email = _loginEmailInput.Text;
        string password = _loginPasswordInput.Text;
        string totp = _loginTotpInput.Text;
        string phoneCode = _loginPhoneCodeInput.Text;

        var emailCheck = CharacterCreationLogic.ValidateEmail(email);
        if (!emailCheck.IsValid)
        {
            SetStatus(emailCheck.ErrorMessage!, isError: true);
            return;
        }

        var passwordCheck = CharacterCreationLogic.ValidatePassword(password);
        if (!passwordCheck.IsValid)
        {
            SetStatus(passwordCheck.ErrorMessage!, isError: true);
            return;
        }

        var totpCheck = CharacterCreationLogic.ValidateTotpCode(totp, required: _totpRequired);
        if (!totpCheck.IsValid)
        {
            SetStatus(totpCheck.ErrorMessage!, isError: true);
            return;
        }

        var phoneCodeCheck = CharacterCreationLogic.ValidatePhoneCode(phoneCode, required: _phone2FaRequired);
        if (!phoneCodeCheck.IsValid)
        {
            SetStatus(phoneCodeCheck.ErrorMessage!, isError: true);
            return;
        }

        if (_authClient is null)
        {
            SetStatus("Authentication client is not connected.", isError: true);
            return;
        }

        SetStatus(_phone2FaRequired ? "Verifying 2FA code..." : "Signing in...", isError: false);
        try
        {
            await _authClient.LoginAsync(email, password, totp, phoneCode);
        }
        catch (Exception ex)
        {
            SetStatus($"Login failed: {ex.Message}", isError: true);
        }
    }

    private async Task ResendPhoneCodeAsync()
    {
        if (_authClient is null)
        {
            SetStatus("Authentication client is not connected.", isError: true);
            return;
        }

        _loginPhoneCodeInput.Text = string.Empty;
        SetStatus("Requesting a new phone verification code...", isError: false);
        try
        {
            await _authClient.LoginAsync(_loginEmailInput.Text, _loginPasswordInput.Text, _loginTotpInput.Text, phoneCode: string.Empty);
        }
        catch (Exception ex)
        {
            SetStatus($"Failed to resend code: {ex.Message}", isError: true);
        }
    }

    private async Task SubmitRegistrationAsync()
    {
        var check = CharacterCreationLogic.ValidateRegistration(
            _registerEmailInput.Text,
            _registerPhoneInput.Text,
            _registerDisplayNameInput.Text,
            _registerPasswordInput.Text,
            _registerConfirmPasswordInput.Text);

        if (!check.IsValid)
        {
            SetStatus(check.ErrorMessage!, isError: true);
            return;
        }

        if (_authClient is null)
        {
            SetStatus("Authentication client is not connected.", isError: true);
            return;
        }

        SetStatus("Registering account and sending phone 2FA code...", isError: false);
        try
        {
            await _authClient.RegisterAsync(
                _registerEmailInput.Text,
                _registerPasswordInput.Text,
                _registerDisplayNameInput.Text,
                _registerPhoneInput.Text);
        }
        catch (Exception ex)
        {
            SetStatus($"Registration failed: {ex.Message}", isError: true);
        }
    }

    private async Task BeginQrChallengeAsync()
    {
        if (_authClient is null)
        {
            _qrStatusLabel.Text = "Status: Not connected to server.";
            return;
        }

        StopQrPolling();
        _qrCodeLabel.Text = "Requesting challenge...";
        _qrUriLabel.Text = string.Empty;
        _qrStatusLabel.Text = "Status: Creating challenge...";

        var info = await _authClient.CreateQrChallengeAsync();
        Callable.From(() => ApplyQrChallengeUpdate(info)).CallDeferred();
    }

    private void OnQrPollTimerTimeout()
    {
        if (_qrPollInFlight || string.IsNullOrEmpty(_activeQrToken) || _authClient is null)
        {
            return;
        }

        _qrPollInFlight = true;
        _ = PollQrOnceAsync(_activeQrToken);
    }

    private async Task PollQrOnceAsync(string token)
    {
        try
        {
            if (_authClient is null) return;
            var info = await _authClient.PollQrChallengeAsync(token);
            Callable.From(() => ApplyQrChallengeUpdate(info)).CallDeferred();
        }
        finally
        {
            _qrPollInFlight = false;
        }
    }

    private void ApplyQrChallengeUpdate(QrChallengeInfo info)
    {
        if (info.Status == QrChallengeStatus.Error)
        {
            _qrStatusLabel.Text = $"Status: Error — {info.ErrorMessage}";
            SetStatus(info.ErrorMessage ?? "QR login failed.", isError: true);
            StopQrPolling();
            return;
        }

        _activeQrToken = info.Token;
        _qrCodeLabel.Text = info.Token;
        _qrUriLabel.Text = $"mudreimagined://qr-login?token={info.Token}";
        _qrStatusLabel.Text = $"Status: {info.Status} (Expires: {info.ExpiresAt})";

        if (info.Status == QrChallengeStatus.Pending)
        {
            StartQrPolling();
        }
        else if (info.Status == QrChallengeStatus.Approved && !string.IsNullOrEmpty(info.SessionToken))
        {
            StopQrPolling();
            _sessionToken = info.SessionToken;
            SetStatus("Mobile QR sign-in approved! Loading your characters...", isError: false, isSuccess: true);
            _ = LoadCharactersAfterQrApprovalAsync(_sessionToken);
        }
        else
        {
            StopQrPolling();
        }
    }

    private async Task LoadCharactersAfterQrApprovalAsync(string sessionToken)
    {
        if (_authClient is null) return;
        var chars = await _authClient.FetchAccountCharactersAsync(sessionToken);
        Callable.From(() =>
        {
            _isAuthenticated = true;
            UpdateTabAccessState();
            SetCharacters(chars);
            SwitchTab(AuthOverlayTab.CharacterSelect);
        }).CallDeferred();
    }

    private async Task EnterSelectedCharacterAsync()
    {
        if (_selectedCharacterIndex < 0 || _selectedCharacterIndex >= _characters.Count)
        {
            SetStatus("Select a character or forge a new one.", isError: true);
            return;
        }

        if (_authClient is null)
        {
            SetStatus("Authentication client is not connected.", isError: true);
            return;
        }

        var chosen = _characters[_selectedCharacterIndex];
        string realmLabel = string.IsNullOrWhiteSpace(chosen.RealmName) ? "Silvermere" : chosen.RealmName;

        if (_additionalCharacterMode)
        {
            _awaitingRealmEntry = true;
            SetStatus($"Opening {chosen.FullName} on {realmLabel} in a new tab...", isError: false);
            OnAdditionalExistingCharacterRequested?.Invoke(chosen);
            return;
        }

        _pendingEntryRoomId = chosen.MapId > 0 && chosen.RoomId > 0
            ? $"{chosen.MapId}/{chosen.RoomId}"
            : NewhavenSpawnRoomId;
        _pendingRealmId = chosen.RealmId > 0 ? chosen.RealmId : CharacterCreationLogic.RealmIdSilvermere;
        _pendingRealmName = realmLabel;
        _awaitingRealmEntry = true;
        SetStatus($"Entering {realmLabel} as {chosen.FullName}...", isError: false);
        try
        {
            await _authClient.SelectExistingCharacterAsync(chosen);
        }
        catch (Exception ex)
        {
            _awaitingRealmEntry = false;
            SetStatus($"Failed to enter realm: {ex.Message}", isError: true);
        }
    }

    private async Task SubmitCharacterCreationAsync()
    {
        string firstName = _charFirstNameInput.Text.Trim();
        string lastName = _charLastNameInput.Text.Trim();
        var check = _logic.ValidateCreation(
            firstName,
            lastName,
            _selectedRaceId,
            _selectedClassId,
            _selectedRealmId,
            _allocatedStats);
        if (!check.IsValid)
        {
            SetStatus(check.ErrorMessage!, isError: true);
            return;
        }

        if (_authClient is null)
        {
            SetStatus("Authentication client is not connected.", isError: true);
            return;
        }

        var appearance = new CharacterAppearanceSelection(
            Gender: GetSelectedOptionText(_genderPicker, CharacterAppearanceOptions.DefaultGender),
            HairStyle: GetSelectedOptionText(_hairStylePicker, CharacterAppearanceOptions.DefaultHairStyle),
            HairColor: GetSelectedOptionText(_hairColorPicker, CharacterAppearanceOptions.DefaultHairColor),
            EyeColor: GetSelectedOptionText(_eyeColorPicker, CharacterAppearanceOptions.DefaultEyeColor),
            SkinTone: GetSelectedOptionText(_skinTonePicker, CharacterAppearanceOptions.DefaultSkinTone),
            Build: GetSelectedOptionText(_buildPicker, CharacterAppearanceOptions.DefaultBuild));

        string combinedName = string.IsNullOrEmpty(lastName) ? firstName : $"{firstName} {lastName}";
        var request = new SelectCharacterRequest
        {
            Name = combinedName,
            FirstName = firstName,
            LastName = lastName,
            RaceId = _selectedRaceId,
            ClassId = _selectedClassId,
            RealmId = _selectedRealmId,
            Lawful = _lawfulToggle.ButtonPressed,
            CustomStats = _allocatedStats.ToProto(),
            Appearance = appearance.ToProto(),
        };

        string realmName = _logic.GetRealm(_selectedRealmId)?.Name ?? "Silvermere";
        if (_additionalCharacterMode)
        {
            _awaitingRealmEntry = true;
            SetStatus($"Forging {combinedName} on {realmName} in a new tab...", isError: false);
            OnAdditionalNewCharacterRequested?.Invoke(request, realmName);
            return;
        }

        _pendingEntryRoomId = NewhavenSpawnRoomId;
        _pendingRealmId = _selectedRealmId;
        _pendingRealmName = realmName;
        _awaitingRealmEntry = true;
        SetStatus($"Forging {combinedName} on {realmName} and entering Newhaven...", isError: false);
        try
        {
            await _authClient.SelectCharacterAsync(request);
        }
        catch (Exception ex)
        {
            _awaitingRealmEntry = false;
            SetStatus($"Character creation failed: {ex.Message}", isError: true);
        }
    }

    // =========================================================================
    // Transport Event Handlers (Marshalled to Godot Main Thread)
    // =========================================================================

    private void HandleRegisterResponse(AuthLoginResponse response) =>
        Callable.From(() => OnAuthResponseMainThread(response, isRegister: true)).CallDeferred();

    private void HandleLoginResponse(AuthLoginResponse response) =>
        Callable.From(() => OnAuthResponseMainThread(response, isRegister: false)).CallDeferred();

    private void HandleLeftRealmResponse(AuthLoginResponse response)
    {
        Callable.From(() =>
        {
            if (response.Characters.Count > 0 || _characters.Count == 0)
            {
                SetCharacters(response.Characters);
            }
        }).CallDeferred();
    }

    private void HandleCatalogReceived(CharacterCreationCatalogResponse catalog) =>
        Callable.From(() => ApplyCatalog(catalog)).CallDeferred();

    private void HandleAuthError(AuthLoginResponse response)
    {
        Callable.From(() =>
        {
            _awaitingRealmEntry = false;
            SetStatus(response.ErrorMessage, isError: true);
        }).CallDeferred();
    }

    private void HandleCharacterEnteredRealm(CharacterStateEvent evt)
    {
        Callable.From(() =>
        {
            if (!_awaitingRealmEntry && !Visible)
            {
                return;
            }

            _awaitingRealmEntry = false;
            StopQrPolling();
            Visible = false;

            string charName = evt.Name?.Trim() ?? "Hero";
            var session = new CharacterTabSession
            {
                CharacterKey = charName,
                Name = charName,
                RealmId = _pendingRealmId,
                RealmName = string.IsNullOrWhiteSpace(_pendingRealmName) ? "Silvermere" : _pendingRealmName,
                ClassName = evt.ClassName ?? "",
                Level = Math.Max(1, evt.Level),
                CurrentHp = evt.CurrentHp,
                MaxHp = Math.Max(1, evt.MaxHp),
                CurrentMp = evt.CurrentMana,
                MaxMp = Math.Max(0, evt.MaxMana),
                RoomId = _pendingEntryRoomId,
            };

            OnCharacterEnteredRealm?.Invoke(charName);
            OnCharacterEnteredRealmWithRoom?.Invoke(charName, _pendingEntryRoomId);
            OnCharacterEnteredRealmSession?.Invoke(session);
        }).CallDeferred();
    }

    private void OnAuthResponseMainThread(AuthLoginResponse response, bool isRegister)
    {
        if (!response.Success)
        {
            if (response.Phone2FaRequired)
            {
                _phone2FaRequired = true;
                if (isRegister)
                {
                    _loginEmailInput.Text = _registerEmailInput.Text.Trim();
                    _loginPasswordInput.Text = _registerPasswordInput.Text;
                    SwitchTab(AuthOverlayTab.Login);
                }

                string devHint = string.IsNullOrWhiteSpace(response.DevCodeHint)
                    ? "Enter 6-digit SMS code"
                    : $"Enter 6-digit SMS code (Dev: {response.DevCodeHint})";
                _loginPhoneCodeInput.PlaceholderText = devHint;
                _phone2FaSection.Visible = true;
                _loginPhoneCodeInput.Text = string.Empty;
                _loginPhoneCodeInput.GrabFocus();
                ClearStatus();
                return;
            }

            if (response.TotpRequired)
            {
                _totpRequired = true;
                _loginTotpInput.GrabFocus();
            }

            SetStatus(response.ErrorMessage, isError: true);
            return;
        }

        _totpRequired = false;
        _phone2FaRequired = false;
        _phone2FaSection.Visible = false;
        _loginPhoneCodeInput.Text = string.Empty;
        _isAuthenticated = true;
        _sessionToken = response.SessionToken;

        UpdateTabAccessState();
        SetCharacters(response.Characters);
        ClearStatus();

        SwitchTab(AuthOverlayTab.CharacterSelect);
    }

    private void UpdateTabAccessState()
    {
        if (_closeButton is not null)
        {
            _closeButton.Visible = !_requireAuthentication;
        }
    }

    // =========================================================================
    // UI Hydration, Rich Perks & Live Avatar Helpers
    // =========================================================================

    private void PopulateRaceAndClassPickers()
    {
        if (_racePicker is null || _classPicker is null) return;

        _racePicker.Clear();
        int selectedRaceIdx = 0;
        for (int i = 0; i < _logic.Races.Count; i++)
        {
            var race = _logic.Races[i];
            _racePicker.AddItem(race.Name, race.Id);
            if (race.Id == _selectedRaceId) selectedRaceIdx = i;
        }

        if (_logic.Races.Count > 0)
        {
            _racePicker.Selected = selectedRaceIdx;
            _selectedRaceId = _logic.Races[selectedRaceIdx].Id;
            _allocatedStats = _logic.ResetStats(_selectedRaceId);
        }

        _classPicker.Clear();
        int selectedClassIdx = 0;
        for (int i = 0; i < _logic.Classes.Count; i++)
        {
            var cls = _logic.Classes[i];
            _classPicker.AddItem(cls.Name, cls.Id);
            if (cls.Id == _selectedClassId) selectedClassIdx = i;
        }

        if (_logic.Classes.Count > 0)
        {
            _classPicker.Selected = selectedClassIdx;
            _selectedClassId = _logic.Classes[selectedClassIdx].Id;
        }

        RefreshRaceAndClassSummaries();
    }

    private void OnRaceSelected(long index)
    {
        if (index < 0 || index >= _logic.Races.Count) return;
        _selectedRaceId = _logic.Races[(int)index].Id;
        _allocatedStats = _logic.ResetStats(_selectedRaceId);
        RefreshRaceAndClassSummaries();
        RefreshStatAllocatorUi();
        RefreshCreationAvatarPreview();
    }

    private void OnClassSelected(long index)
    {
        if (index < 0 || index >= _logic.Classes.Count) return;
        _selectedClassId = _logic.Classes[(int)index].Id;
        RefreshRaceAndClassSummaries();
        RefreshDerivedStatsPreview();
        RefreshCreationAvatarPreview();
    }

    private void RefreshRaceAndClassSummaries()
    {
        var race = _logic.GetRace(_selectedRaceId);
        if (race is not null && _racePerksFlow is not null)
        {
            foreach (Node child in _racePerksFlow.GetChildren()) child.QueueFree();

            // Rich racial perk pills sourced directly from database / catalog (omit HP/Lvl when 0)
            if (race.HpPerLevel != 0)
            {
                _racePerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                    $"HP/Lvl {race.HpPerLevel:+#;-#;0}",
                    race.HpPerLevel > 0 ? PainterlyAuthTheme.SoftSageSuccess : PainterlyAuthTheme.SoftRoseError));
            }

            _racePerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                race.NightVision > 0 ? $"Night Vision {race.NightVision}" : "No Night Vision",
                race.NightVision > 0 ? PainterlyAuthTheme.MistySeaTeal : PainterlyAuthTheme.PatinatedSilver));

            if (race.NaturalAc > 0)
            {
                _racePerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                    $"Natural AC +{race.NaturalAc}",
                    PainterlyAuthTheme.AntiqueGoldBright));
            }

            if (race.HasRaceStealth)
            {
                _racePerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                    "Innate Stealth",
                    PainterlyAuthTheme.CandlelightGlow));
            }

            _racePerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                $"EXP +{race.ExpTablePercent}%",
                race.ExpTablePercent == 0 ? PainterlyAuthTheme.SoftSageSuccess : PainterlyAuthTheme.PatinatedSilver));

            // 2-column x 3-row racial stat ranges (lowest min highlighted red, greatest max highlighted green)
            if (_raceStatsGrid is not null)
            {
                foreach (Node child in _raceStatsGrid.GetChildren()) child.QueueFree();

                var orderedStats = new[]
                {
                    PrimaryStatKind.Strength, PrimaryStatKind.Agility,
                    PrimaryStatKind.Intellect, PrimaryStatKind.Health,
                    PrimaryStatKind.Willpower, PrimaryStatKind.Charm,
                };

                int globalLowestMin = orderedStats.Min(s => race.MinStats.Get(s));
                int globalHighestMin = orderedStats.Max(s => race.MinStats.Get(s));
                int globalLowestMax = orderedStats.Min(s => race.MaxStats.Get(s));
                int globalHighestMax = orderedStats.Max(s => race.MaxStats.Get(s));

                foreach (var stat in orderedStats)
                {
                    int minV = race.MinStats.Get(stat);
                    int maxV = race.MaxStats.Get(stat);
                    bool isLowestMin = minV == globalLowestMin && globalLowestMin < globalHighestMin;
                    bool isGreatestMax = maxV == globalHighestMax && globalHighestMax > globalLowestMax;

                    string minHtml = isLowestMin ? $"[color=#e86a6a]{minV}[/color]" : minV.ToString();
                    string maxHtml = isGreatestMax ? $"[color=#72d692]{maxV}[/color]" : maxV.ToString();

                    var cellRow = new HBoxContainer();
                    cellRow.AddThemeConstantOverride("separation", 6);

                    var statLbl = new Label
                    {
                        Text = $"{stat}:",
                        CustomMinimumSize = new Vector2(64, 0),
                        HorizontalAlignment = HorizontalAlignment.Left,
                        VerticalAlignment = VerticalAlignment.Center,
                        MouseFilter = MouseFilterEnum.Ignore,
                    };
                    statLbl.AddThemeFontSizeOverride("font_size", FontSizeSmallPx);
                    statLbl.AddThemeColorOverride("font_color", PainterlyAuthTheme.MutedSandstone);
                    cellRow.AddChild(statLbl);

                    var valRtl = new RichTextLabel
                    {
                        BbcodeEnabled = true,
                        FitContent = true,
                        ScrollActive = false,
                        CustomMinimumSize = new Vector2(60, 0),
                        MouseFilter = MouseFilterEnum.Ignore,
                        Text = $"{minHtml} - {maxHtml}",
                    };
                    valRtl.AddThemeFontSizeOverride("normal_font_size", FontSizeSmallPx);
                    valRtl.AddThemeColorOverride("default_color", PainterlyAuthTheme.ParchmentIvory);
                    cellRow.AddChild(valRtl);

                    _raceStatsGrid.AddChild(cellRow);
                }
            }
        }

        var cls = _logic.GetClass(_selectedClassId);
        if (cls is not null && _creationClassEmblem is not null)
        {
            _creationClassEmblem.Texture = PainterlyAuthTheme.GetClassEmblemTexture(cls.Name);
        }

        if (cls is not null && _classPerksFlow is not null)
        {
            foreach (Node child in _classPerksFlow.GetChildren()) child.QueueFree();

            _classPerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                $"Combat Lvl {cls.CombatLevel}/5",
                PainterlyAuthTheme.AntiqueGoldBright));

            string magicText = cls.MageryLevel > 0
                ? $"{cls.MagerySchool} Magic Lvl {cls.MageryLevel}"
                : "No Magic Access";
            _classPerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                magicText,
                cls.MageryLevel > 0 ? PainterlyAuthTheme.MistySeaTeal : PainterlyAuthTheme.PatinatedSilver));

            _classPerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                $"Hit Die {cls.MinHits}–{cls.MinHits + cls.HitDelta}",
                PainterlyAuthTheme.SoftSageSuccess));

            if (cls.HasClassStealth)
            {
                _classPerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                    "Class Stealth",
                    PainterlyAuthTheme.CandlelightGlow));
            }

            if (cls.IsMartialArtist)
            {
                _classPerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                    "Martial Arts (Kai)",
                    PainterlyAuthTheme.CandlelightGlow));
            }

            _classPerksFlow.AddChild(PainterlyAuthTheme.CreatePerkBadge(
                $"EXP +{cls.ExpTablePercent}%",
                cls.ExpTablePercent == 0 ? PainterlyAuthTheme.SoftSageSuccess : PainterlyAuthTheme.PatinatedSilver));
        }

        RefreshDerivedStatsPreview();
    }

    private void RefreshDerivedStatsPreview()
    {
        var race = _logic.GetRace(_selectedRaceId);
        var cls = _logic.GetClass(_selectedClassId);
        if (race is null || cls is null || _derivedStatsGrid is null)
        {
            return;
        }

        foreach (Node child in _derivedStatsGrid.GetChildren()) child.QueueFree();

        var d = CharacterCreationLogic.CalculateDerivedStats(race, cls, _allocatedStats);
        bool isMystic = cls.IsMartialArtist || string.Equals(d.MagerySchool, "KAI", StringComparison.OrdinalIgnoreCase);
        string resourceTitle = isMystic ? "Kai" : "Mana";
        string resourceVal = d.ResourceLabel == "None" ? "None" : d.StartingMana.ToString();
        string hpVal = d.HpPerLevelBonus == 0
            ? d.StartingHp.ToString()
            : $"{d.StartingHp} ({d.HpPerLevelBonus:+#;-#;0}/lvl)";
        string spellInfo = d.SpellLevel > 0 ? $"{d.MagerySchool} {d.SpellLevel}" : "None";

        // Balanced 2-column ledger (no icons; left-aligned labels and left-aligned values)
        AddDerivedStatRow("Starting HP", hpVal);
        AddDerivedStatRow("Perception", d.Perception.ToString());
        AddDerivedStatRow(resourceTitle, resourceVal);
        AddDerivedStatRow("Stealth", d.Stealth.ToString());
        AddDerivedStatRow("Combat Lvl", d.CombatLevel.ToString());
        AddDerivedStatRow("Natural AC", $"+{d.NaturalAc}");
        AddDerivedStatRow("Magic Tier", spellInfo);
        AddDerivedStatRow("Night Vision", d.NightVision.ToString());
        AddDerivedStatRow("Spellcasting", d.Spellcasting.ToString());
        AddDerivedStatRow("Encumbrance", d.MaxEncumbrance.ToString());
        AddDerivedStatRow("Magic Resist", d.MagicResist.ToString());
        AddDerivedStatRow("Total EXP", $"+{d.CombinedExpPercent}%");
    }

    private void AddDerivedStatRow(string label, string value)
    {
        var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddThemeConstantOverride("separation", 6);

        var nameLbl = new Label
        {
            Text = $"{label}:",
            CustomMinimumSize = new Vector2(82, 0),
            HorizontalAlignment = HorizontalAlignment.Left,
            VerticalAlignment = VerticalAlignment.Center,
        };
        nameLbl.AddThemeFontSizeOverride("font_size", FontSizeSmallPx);
        nameLbl.AddThemeColorOverride("font_color", PainterlyAuthTheme.MutedSandstone);
        row.AddChild(nameLbl);

        var valLbl = new Label
        {
            Text = value,
            HorizontalAlignment = HorizontalAlignment.Left,
            VerticalAlignment = VerticalAlignment.Center,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        valLbl.AddThemeFontSizeOverride("font_size", FontSizeSmallPx);
        valLbl.AddThemeColorOverride("font_color", PainterlyAuthTheme.ParchmentIvory);
        row.AddChild(valLbl);

        _derivedStatsGrid.AddChild(row);
    }

    private void RefreshCreationAvatarPreview()
    {
        if (_creationAvatarPreview is null) return;

        var race = _logic.GetRace(_selectedRaceId);
        var cls = _logic.GetClass(_selectedClassId);
        var profile = new CharacterAvatarProfile(
            RaceId: _selectedRaceId,
            RaceName: race?.Name ?? "Human",
            Gender: GetSelectedOptionText(_genderPicker, CharacterAppearanceOptions.DefaultGender),
            Build: GetSelectedOptionText(_buildPicker, CharacterAppearanceOptions.DefaultBuild),
            SkinTone: GetSelectedOptionText(_skinTonePicker, CharacterAppearanceOptions.DefaultSkinTone),
            HairStyle: GetSelectedOptionText(_hairStylePicker, CharacterAppearanceOptions.DefaultHairStyle),
            HairColor: GetSelectedOptionText(_hairColorPicker, CharacterAppearanceOptions.DefaultHairColor),
            EyeColor: GetSelectedOptionText(_eyeColorPicker, CharacterAppearanceOptions.DefaultEyeColor));

        _creationAvatarPreview.SetProfile(profile);

        if (_creationHeroPreviewLabel is not null)
        {
            string first = _charFirstNameInput?.Text.Trim() ?? string.Empty;
            string last = _charLastNameInput?.Text.Trim() ?? string.Empty;
            string name = string.IsNullOrEmpty(first)
                ? "Unnamed Adventurer"
                : (string.IsNullOrEmpty(last) ? first : $"{first} {last}");
            _creationHeroPreviewLabel.Text = $"{name}  •  {race?.Name ?? "Human"} {cls?.Name ?? "Warrior"}";
        }
    }

    private void RefreshSelectedCharacterShowcase()
    {
        if (_selectHeroNameLabel is null || _selectAvatarPreview is null) return;

        if (_selectedCharacterIndex < 0 || _selectedCharacterIndex >= _characters.Count)
        {
            _selectHeroNameLabel.Text = "No Hero Selected";
            _selectHeroMetaLabel.Text = "Forge a new adventurer to begin your journey";
            _selectHeroRealmLocationLabel.Text = string.Empty;
            _selectAvatarPreview.SetProfile(new CharacterAvatarProfile(
                CharacterCreationLogic.RaceIdHuman, "Human",
                "Unspecified", "Average", "Fair", "Short", "Brown", "Hazel"));
            return;
        }

        var ch = _characters[_selectedCharacterIndex];
        string raceName = _logic.GetRace(ch.RaceId)?.Name ?? $"Race #{ch.RaceId}";
        string className = _logic.GetClass(ch.ClassId)?.Name ?? $"Class #{ch.ClassId}";
        string realmName = !string.IsNullOrWhiteSpace(ch.RealmName)
            ? ch.RealmName
            : (_logic.GetRealm(ch.RealmId)?.Name ?? "Silvermere");
        string roomLabel = ch.MapId > 0 && ch.RoomId > 0 ? $"Room {ch.MapId}/{ch.RoomId}" : "Newhaven";

        _selectHeroNameLabel.Text = ch.FullName;
        _selectHeroMetaLabel.Text = $"Level {ch.Level} {raceName} {className}";
        _selectHeroRealmLocationLabel.Text = $"Realm: {realmName}  •  Location: {roomLabel}";

        // Deterministically derive consistent unarmored preview appearance for existing roster characters
        int hash = Math.Abs(StringComparer.OrdinalIgnoreCase.GetHashCode(ch.FullName ?? "Hero"));
        _selectAvatarPreview.SetProfile(new CharacterAvatarProfile(
            RaceId: ch.RaceId > 0 ? ch.RaceId : CharacterCreationLogic.RaceIdHuman,
            RaceName: raceName,
            Gender: CharacterAppearanceOptions.Genders[hash % CharacterAppearanceOptions.Genders.Count],
            Build: CharacterAppearanceOptions.Builds[(hash / 3) % CharacterAppearanceOptions.Builds.Count],
            SkinTone: CharacterAppearanceOptions.SkinTones[(hash / 5) % 5],
            HairStyle: CharacterAppearanceOptions.HairStyles[(hash / 7) % CharacterAppearanceOptions.HairStyles.Count],
            HairColor: CharacterAppearanceOptions.HairColors[(hash / 11) % CharacterAppearanceOptions.HairColors.Count],
            EyeColor: CharacterAppearanceOptions.EyeColors[(hash / 13) % CharacterAppearanceOptions.EyeColors.Count]));
    }

    private void RebuildRealmButtonsUi()
    {
        if (_realmButtonsRow is null) return;

        foreach (Node child in _realmButtonsRow.GetChildren())
        {
            child.QueueFree();
        }
        _realmButtons.Clear();

        if (_logic.GetRealm(_selectedRealmId) is null && _logic.Realms.Count > 0)
        {
            _selectedRealmId = _logic.Realms[0].Id;
        }

        foreach (var realm in _logic.Realms)
        {
            int realmId = realm.Id;
            var btn = new Button
            {
                Text = realm.Name,
                CustomMinimumSize = new Vector2(94, 32),
            };
            btn.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
            PainterlyAuthTheme.StylePillButton(btn, active: realmId == _selectedRealmId);
            btn.Pressed += () =>
            {
                _selectedRealmId = realmId;
                RefreshRealmSelectionUi();
            };
            _realmButtonsRow.AddChild(btn);
            _realmButtons[realmId] = btn;
        }

        RefreshRealmSelectionUi();
    }

    private void RefreshRealmSelectionUi()
    {
        foreach (var (id, btn) in _realmButtons)
        {
            PainterlyAuthTheme.StylePillButton(btn, active: id == _selectedRealmId);
        }

        var realm = _logic.GetRealm(_selectedRealmId);
        if (realm is null || _realmPurposeLabel is null) return;

        _realmPurposeLabel.Text = $"◆  {realm.Name}: {realm.Purpose}";
        var lines = realm.GetActiveSettingsSummary();
        _realmSettingsLabel.Text = "◆  " + string.Join("\n◆  ", lines);
    }

    private void CommitStatInput(PrimaryStatKind stat)
    {
        if (_updatingStatInputs) return;
        var race = _logic.GetRace(_selectedRaceId);
        if (race is null || !_statValueInputs.TryGetValue(stat, out var input)) return;

        int min = race.MinStats.Get(stat);
        int max = race.MaxStats.Get(stat);
        int current = _allocatedStats.Get(stat);

        if (!int.TryParse(input.Text.Trim(), out int requested))
        {
            RefreshStatAllocatorUi();
            return;
        }

        int target = Math.Clamp(requested, min, max);
        if (target < current)
        {
            _allocatedStats = _allocatedStats.With(stat, target);
        }
        else if (target > current)
        {
            // Raise as far toward target as progressive CP budget allows
            int candidate = current;
            while (candidate < target && _logic.TryIncrementStat(_selectedRaceId, _allocatedStats, stat, out var next, 1))
            {
                _allocatedStats = next;
                candidate++;
            }
        }

        RefreshStatAllocatorUi();
    }

    private void AdjustStat(PrimaryStatKind stat, bool increment)
    {
        bool changed = increment
            ? _logic.TryIncrementStat(_selectedRaceId, _allocatedStats, stat, out _allocatedStats)
            : _logic.TryDecrementStat(_selectedRaceId, _allocatedStats, stat, out _allocatedStats);

        if (changed)
        {
            RefreshStatAllocatorUi();
        }
    }

    private void RefreshStatAllocatorUi()
    {
        var race = _logic.GetRace(_selectedRaceId);
        if (race is null || _remainingCpLabel is null) return;

        int remaining = _logic.CalculateRemainingCp(race, _allocatedStats);
        _remainingCpLabel.Text = $"Creation Points Remaining: {remaining} / {race.BaseCp}";
        _cpOrb?.SetCp(remaining, race.BaseCp);

        _updatingStatInputs = true;
        try
        {
            foreach (var stat in CharacterCreationLogic.AllStats)
            {
                int val = _allocatedStats.Get(stat);
                int min = race.MinStats.Get(stat);
                int max = race.MaxStats.Get(stat);

                if (_statValueInputs.TryGetValue(stat, out var valInput))
                {
                    valInput.Text = val.ToString();
                }

                if (_statBoundsLabels.TryGetValue(stat, out var boundsLbl))
                {
                    boundsLbl.Text = $"[{min}–{max}]";
                }

                int nextCost = CharacterCreationLogic.CalculateStatIncrementCpCost(val, min, 1);

                if (_statBars.TryGetValue(stat, out var bar))
                {
                    bar.SetRangeValue(val, min, max, nextCost);
                }

                if (_statMinusButtons.TryGetValue(stat, out var minusBtn))
                {
                    minusBtn.Disabled = val <= min;
                }

                if (_statPlusButtons.TryGetValue(stat, out var plusBtn))
                {
                    plusBtn.Disabled = remaining < nextCost || val >= max;
                    plusBtn.TooltipText = val >= max
                        ? $"{stat} is at racial maximum ({max})"
                        : $"Raise {stat} to {val + 1} (costs {nextCost} CP)";
                }
            }
        }
        finally
        {
            _updatingStatInputs = false;
        }

        RefreshDerivedStatsPreview();
    }

    /// <summary>Logs out of the current account session on the client and returns to Login.</summary>
    public void LogoutToAccountLogin()
    {
        StopQrPolling();
        _activeQrToken = string.Empty;
        _awaitingRealmEntry = false;
        _isAuthenticated = false;
        _sessionToken = string.Empty;
        _totpRequired = false;
        _phone2FaRequired = false;

        if (_phone2FaSection is not null) _phone2FaSection.Visible = false;
        if (_loginPasswordInput is not null) _loginPasswordInput.Text = string.Empty;
        if (_loginTotpInput is not null) _loginTotpInput.Text = string.Empty;
        if (_loginPhoneCodeInput is not null) _loginPhoneCodeInput.Text = string.Empty;

        _characters.Clear();
        _selectedCharacterIndex = -1;
        RebuildCharacterRosterUi();
        UpdateTabAccessState();
        SwitchTab(AuthOverlayTab.Login);
        ClearStatus();
    }

    /// <summary>
    /// Rebuilds the Character Select roster grouped by Realm using <see cref="CharacterCreationLogic.PartitionCharactersByRealm"/>.
    /// </summary>
    private void RebuildCharacterRosterUi()
    {
        if (_characterListContainer is null || _rosterCountLabel is null) return;

        foreach (Node child in _characterListContainer.GetChildren())
        {
            child.QueueFree();
        }

        _rosterCountLabel.Text = $"{_characters.Count} / {CharacterCreationLogic.MaxCharactersPerAccount} Heroes";
        _createNewCharButton.Disabled = _characters.Count >= CharacterCreationLogic.MaxCharactersPerAccount;

        bool filterLoggedIn = _additionalCharacterMode && _loggedInCharacterNames.Count > 0;
        var rawGroups = _logic.PartitionCharactersByRealm(_characters);
        var visibleGroups = new List<(string RealmName, List<CharacterRosterEntry> Characters)>();
        var visibleIndices = new List<int>();

        foreach (var group in rawGroups)
        {
            var filteredEntries = group.Characters
                .Where(e => !filterLoggedIn || !_loggedInCharacterNames.Contains(_characters[e.Index].FullName))
                .ToList();
            if (filteredEntries.Count > 0)
            {
                visibleGroups.Add((group.RealmName, filteredEntries));
                foreach (var entry in filteredEntries)
                {
                    visibleIndices.Add(entry.Index);
                }
            }
        }

        if (visibleIndices.Count == 0)
        {
            _selectedCharacterIndex = -1;
            _enterRealmButton.Disabled = true;
            var emptyLbl = new Label
            {
                Text = _characters.Count == 0
                    ? "No heroes on this account yet. Click 'Create New Hero' to forge your adventurer."
                    : "All existing heroes are already logged in. Click 'Create New Hero' to forge another.",
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
            };
            emptyLbl.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
            emptyLbl.AddThemeColorOverride("font_color", PainterlyAuthTheme.MutedSandstone);
            _characterListContainer.AddChild(emptyLbl);
            RefreshSelectedCharacterShowcase();
            return;
        }

        if (!visibleIndices.Contains(_selectedCharacterIndex))
        {
            _selectedCharacterIndex = visibleIndices[0];
        }
        _enterRealmButton.Disabled = false;

        for (int g = 0; g < visibleGroups.Count; g++)
        {
            var group = visibleGroups[g];

            var groupMargin = new MarginContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            groupMargin.AddThemeConstantOverride("margin_top", g == 0 ? 0 : 10);

            var groupVBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            groupVBox.AddThemeConstantOverride("separation", 6);
            groupMargin.AddChild(groupVBox);

            // Gilded Realm Group Header
            var realmHeader = new Label
            {
                Text = $"✦  {group.RealmName.ToUpperInvariant()}  ({group.Characters.Count})",
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            realmHeader.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
            realmHeader.AddThemeColorOverride("font_color", PainterlyAuthTheme.AntiqueGoldBright);
            groupVBox.AddChild(realmHeader);

            var cardsVBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            cardsVBox.AddThemeConstantOverride("separation", 10);
            groupVBox.AddChild(cardsVBox);

            foreach (var entry in group.Characters)
            {
                int idx = entry.Index;
                bool isSelected = idx == _selectedCharacterIndex;
                var ch = entry.Character;
                string raceName = _logic.GetRace(ch.RaceId)?.Name ?? $"Race #{ch.RaceId}";
                string className = _logic.GetClass(ch.ClassId)?.Name ?? $"Class #{ch.ClassId}";

                var heroCard = new PainterlyHeroRosterCard(
                    heroName: ch.FullName,
                    subtitle: $"Lv {ch.Level} {raceName} {className}  •  {group.RealmName}",
                    emblemTexture: PainterlyAuthTheme.GetClassEmblemTexture(className),
                    selected: isSelected,
                    onPressed: () =>
                    {
                        _selectedCharacterIndex = idx;
                        RebuildCharacterRosterUi();
                    });
                cardsVBox.AddChild(heroCard);
            }

            _characterListContainer.AddChild(groupMargin);
        }

        RefreshSelectedCharacterShowcase();
    }

    private static LineEdit CreateGildedField(VBoxContainer parent, string label, string placeholder, bool secret)
    {
        var fieldBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        fieldBox.AddThemeConstantOverride("separation", 4);

        var lbl = new Label { Text = label };
        lbl.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        lbl.AddThemeColorOverride("font_color", PainterlyAuthTheme.MutedSandstone);
        fieldBox.AddChild(lbl);

        var input = new LineEdit
        {
            PlaceholderText = placeholder,
            Secret = secret,
            CustomMinimumSize = new Vector2(0, InputMinHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        input.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        PainterlyAuthTheme.StyleGildedInput(input);
        fieldBox.AddChild(input);

        parent.AddChild(fieldBox);
        return input;
    }

    private static Label CreatePainterlyHeading(string text, HorizontalAlignment align = HorizontalAlignment.Left)
    {
        var lbl = new Label
        {
            Text = text,
            HorizontalAlignment = align,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        lbl.AddThemeFontSizeOverride("font_size", FontSizeHeadingPx);
        lbl.AddThemeColorOverride("font_color", PainterlyAuthTheme.AntiqueGoldBright);
        return lbl;
    }

    private static Label CreateFieldCaption(string text)
    {
        var lbl = new Label { Text = text };
        lbl.AddThemeFontSizeOverride("font_size", FontSizeSmallPx);
        lbl.AddThemeColorOverride("font_color", PainterlyAuthTheme.MutedSandstone);
        return lbl;
    }

    private static string GetSelectedOptionText(OptionButton? picker, string fallback)
    {
        if (picker is null) return fallback;
        return picker.Selected >= 0 && picker.Selected < picker.ItemCount
            ? picker.GetItemText(picker.Selected)
            : fallback;
    }

    private void ClearStatus()
    {
        if (_statusBanner is not null) _statusBanner.Text = string.Empty;
        if (_statusBackdrop is not null) _statusBackdrop.Visible = false;
    }

    private void SetStatus(string message, bool isError, bool isSuccess = false)
    {
        if (_statusBanner is null) return;
        bool hasText = !string.IsNullOrWhiteSpace(message);
        _statusBanner.Text = message;
        if (_statusBackdrop is not null)
        {
            _statusBackdrop.Visible = hasText;
        }
        if (!hasText) return;
        Color color = isError
            ? PainterlyAuthTheme.SoftRoseError
            : (isSuccess ? PainterlyAuthTheme.SoftSageSuccess : PainterlyAuthTheme.CandlelightGlow);
        _statusBanner.AddThemeColorOverride("font_color", color);
    }

    private void StartQrPolling()
    {
        if (_qrPollTimer is not null && _qrPollTimer.IsStopped())
        {
            _qrPollTimer.Start();
        }
    }

    private void StopQrPolling()
    {
        if (_qrPollTimer is not null && !_qrPollTimer.IsStopped())
        {
            _qrPollTimer.Stop();
        }
    }

    private void UnsubscribeAuthClient()
    {
        if (_authClient is null) return;
        _authClient.RegisterResponseReceived -= HandleRegisterResponse;
        _authClient.LoginResponseReceived -= HandleLoginResponse;
        _authClient.LeftRealmReceived -= HandleLeftRealmResponse;
        _authClient.CatalogReceived -= HandleCatalogReceived;
        _authClient.AuthErrorReceived -= HandleAuthError;
        _authClient.CharacterEnteredRealm -= HandleCharacterEnteredRealm;
    }
}
