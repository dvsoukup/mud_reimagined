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
/// Obsidian Glass modal overlay implementing F-004 (Account Registration, Email/Password + 2FA TOTP Login,
/// Mobile QR Sign-In) and F-005 (Account Character Select up to 20 characters &amp; 11-Race Character Creation
/// with interactive CP stat allocation and 2.5D appearance customization).
/// </summary>
public partial class AuthOverlayPanel : Control
{
    private const float ScrimAlpha = 1.0f;
    private const float ContentWidthPx = 760f;
    private const float CharacterListMinHeightPx = 280f;
    private const float CharacterCreationScrollHeightPx = 540f;
    private const int SectionSeparationPx = 12;
    private const int RowSeparationPx = 10;
    private const int CompactSeparationPx = 6;
    private const int FieldLabelWidthPx = 156;
    private const int InputMinHeightPx = 34;
    private const int ButtonMinHeightPx = 36;
    private const int StatButtonSizePx = 28;
    private const int StatValueWidthPx = 42;
    private const int StatBoundsWidthPx = 86;
    private const int FontSizeTitlePx = 24;
    private const int FontSizeHeadingPx = 15;
    private const int FontSizeBodyPx = 13;
    private const int FontSizeCaptionPx = 12;
    private const int FontSizeQrTokenPx = 15;
    private const double QrPollIntervalSeconds = 2.0;
    private const string NewhavenSpawnRoomId = "1/2140";

    private readonly IObsidianGlassTheme _theme;
    private readonly CharacterCreationLogic _logic;
    private IAuthClient? _authClient;

    private readonly Dictionary<AuthOverlayTab, Button> _tabButtons = new();
    private readonly Dictionary<AuthOverlayTab, Control> _tabViews = new();
    private readonly List<AccountCharacterSummaryProto> _characters = new();
    private readonly Dictionary<PrimaryStatKind, Label> _statValueLabels = new();
    private readonly Dictionary<PrimaryStatKind, Label> _statBoundsLabels = new();
    private readonly Dictionary<PrimaryStatKind, Button> _statMinusButtons = new();
    private readonly Dictionary<PrimaryStatKind, Button> _statPlusButtons = new();

    private AuthOverlayTab _activeTab = AuthOverlayTab.Login;
    private Label? _headerBadge;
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
    private Label _phone2FaPromptLabel = null!;
    private LineEdit _loginPhoneCodeInput = null!;
    private Button _loginVerifyPhoneButton = null!;
    private Button _loginResendPhoneButton = null!;
    private Button _loginSubmitButton = null!;
    private Button _loginGoToRegisterButton = null!;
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
    private int _selectedCharacterIndex = -1;

    // Character Creation tab controls
    private LineEdit _charFirstNameInput = null!;
    private LineEdit _charLastNameInput = null!;
    private OptionButton _racePicker = null!;
    private OptionButton _classPicker = null!;
    private Label _raceTraitsLabel = null!;
    private Label _classTraitsLabel = null!;
    private Label _derivedStatsLeftLabel = null!;
    private Label _derivedStatsRightLabel = null!;
    private Label _remainingCpLabel = null!;
    private HBoxContainer _realmButtonsRow = null!;
    private readonly Dictionary<int, Button> _realmButtons = new();
    private Label _realmPurposeLabel = null!;
    private Label _realmDescriptionLabel = null!;
    private Label _realmSettingsLabel = null!;
    private CheckButton _lawfulToggle = null!;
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
    /// Creates the Obsidian Glass authentication and character creation overlay with injected dependencies.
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
    /// When <paramref name="requireAuthentication"/> is <c>true</c>, dismissing the gate is blocked until
    /// the user signs in and enters the world with a character.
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
    /// existing character tabs logged in. Lists only existing characters that are not currently logged in,
    /// defaulting to Character Select when offline characters exist (or Character Creation if all are logged in).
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
                ? "Select an offline character to log in, or click 'Create New Character'."
                : "All existing characters are already logged in. Create a new character to open another tab.",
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
    /// Returns the authenticated player from the live realm back to the Character Select screen,
    /// notifying the server to release the active character lock and refresh the roster.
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
        SetStatus("Returned to character selection. Choose a hero or create a new character.", isError: false);
        if (sendLeaveRealm && _authClient is not null)
        {
            _ = _authClient.LeaveRealmAsync();
        }
    }

    /// <summary>
    /// Closes the overlay, stops any active QR polling, and emits <see cref="OnDismissed"/>.
    /// </summary>
    public void Close()
    {
        _additionalCharacterMode = false;
        _loggedInCharacterNames.Clear();
        StopQrPolling();
        Visible = false;
        OnDismissed?.Invoke();
    }

    /// <summary>
    /// Switches the active tab inside the modal overlay.
    /// </summary>
    public void SwitchTab(AuthOverlayTab tab)
    {
        _activeTab = tab;
        foreach (var (tabKey, view) in _tabViews)
        {
            view.Visible = tabKey == tab;
        }

        foreach (var (tabKey, button) in _tabButtons)
        {
            _theme.StyleButton(button, primary: tabKey == tab);
        }

        if (_headerBadge is not null)
        {
            _headerBadge.Visible = tab != AuthOverlayTab.CharacterSelect;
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

        if (tab == AuthOverlayTab.CharacterCreation)
        {
            RefreshStatAllocatorUi();
        }
    }

    /// <summary>
    /// Updates the account character roster displayed in the Character Select tab (up to 20 characters).
    /// </summary>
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

    /// <summary>
    /// Hydrates the character creation race and class pickers from a live server catalog payload.
    /// </summary>
    public void ApplyCatalog(CharacterCreationCatalogResponse catalog)
    {
        _logic.UpdateCatalog(catalog);
        PopulateRaceAndClassPickers();
        RebuildRealmButtonsUi();
        RefreshStatAllocatorUi();
    }

    public override void _Ready()
    {
        SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        MouseFilter = MouseFilterEnum.Stop;

        var scrim = new ColorRect
        {
            Color = new Color(
                ObsidianGlassTokens.StageBg.R,
                ObsidianGlassTokens.StageBg.G,
                ObsidianGlassTokens.StageBg.B,
                ScrimAlpha),
            MouseFilter = MouseFilterEnum.Stop,
        };
        scrim.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        AddChild(scrim);

        var center = new CenterContainer
        {
            MouseFilter = MouseFilterEnum.Ignore,
        };
        center.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        AddChild(center);

        // Borderless, card-free centered layout aligned uniformly in the game client window
        var rootVBox = new VBoxContainer
        {
            CustomMinimumSize = new Vector2(ContentWidthPx, 0),
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
            SizeFlagsVertical = SizeFlags.ShrinkCenter,
        };
        rootVBox.AddThemeConstantOverride("separation", SectionSeparationPx);
        center.AddChild(rootVBox);

        // Clean centered title row
        var titleRow = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Alignment = BoxContainer.AlignmentMode.Center,
        };
        titleRow.AddThemeConstantOverride("separation", RowSeparationPx);

        var titleLabel = new Label
        {
            Text = "MUD: REIMAGINED",
            HorizontalAlignment = HorizontalAlignment.Center,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        titleLabel.AddThemeFontSizeOverride("font_size", FontSizeTitlePx);
        titleLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        titleRow.AddChild(titleLabel);

        _closeButton = new Button
        {
            Text = "X",
            CustomMinimumSize = new Vector2(StatButtonSizePx, StatButtonSizePx),
        };
        _closeButton.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _theme.StyleButton(_closeButton, primary: false);
        _closeButton.Pressed += Close;
        titleRow.AddChild(_closeButton);
        rootVBox.AddChild(titleRow);

        _headerBadge = new Label
        {
            Text = "Account & Character Gate",
            HorizontalAlignment = HorizontalAlignment.Center,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _headerBadge.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _headerBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        rootVBox.AddChild(_headerBadge);
        rootVBox.AddChild(_theme.CreateDivider());

        // Tab content stack
        var bodyHost = new MarginContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        rootVBox.AddChild(bodyHost);

        RegisterTabView(bodyHost, AuthOverlayTab.Login, BuildLoginTab());
        RegisterTabView(bodyHost, AuthOverlayTab.Register, BuildRegisterTab());
        RegisterTabView(bodyHost, AuthOverlayTab.QrSignIn, BuildQrSignInTab());
        RegisterTabView(bodyHost, AuthOverlayTab.CharacterSelect, BuildCharacterSelectTab());
        RegisterTabView(bodyHost, AuthOverlayTab.CharacterCreation, BuildCharacterCreationTab());

        rootVBox.AddChild(_theme.CreateDivider());

        // Status / error feedback banner
        _statusBanner = new Label
        {
            Text = "Sign in or register an account to enter Newhaven.",
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _statusBanner.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _statusBanner.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        rootVBox.AddChild(_statusBanner);

        // QR status polling timer
        _qrPollTimer = new Godot.Timer
        {
            WaitTime = QrPollIntervalSeconds,
            OneShot = false,
            Autostart = false,
        };
        _qrPollTimer.Timeout += OnQrPollTimerTimeout;
        AddChild(_qrPollTimer);

        // Top-right Account Logout button (visible on Character Select screen)
        _accountLogoutButton = new Button
        {
            Name = "AccountLogoutButton",
            Text = "Logout",
            Icon = ObsidianGlassStyleFactory.CreateExitIconTexture(),
            CustomMinimumSize = new Vector2(96, 34),
            AnchorLeft = 1f,
            AnchorRight = 1f,
            AnchorTop = 0f,
            AnchorBottom = 0f,
            GrowHorizontal = GrowDirection.Begin,
            OffsetLeft = -112,
            OffsetTop = 16,
            OffsetRight = -16,
            OffsetBottom = 50,
            TooltipText = "Log out of account and return to Login",
            Visible = false,
        };
        _accountLogoutButton.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _theme.StyleButton(_accountLogoutButton, primary: false);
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

    private void AddTabButton(HBoxContainer parent, AuthOverlayTab tab, string label)
    {
        var btn = new Button
        {
            Text = label,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        btn.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _theme.StyleButton(btn, primary: false);
        btn.Pressed += () => SwitchTab(tab);
        parent.AddChild(btn);
        _tabButtons[tab] = btn;
    }

    private void RegisterTabView(MarginContainer host, AuthOverlayTab tab, Control view)
    {
        view.SizeFlagsHorizontal = SizeFlags.ExpandFill;
        view.SizeFlagsVertical = SizeFlags.ExpandFill;
        view.Visible = false;
        host.AddChild(view);
        _tabViews[tab] = view;
    }

    // =========================================================================
    // Tab Builders
    // =========================================================================

    private Control BuildLoginTab()
    {
        var vbox = new VBoxContainer();
        vbox.AddThemeConstantOverride("separation", SectionSeparationPx);

        var title = CreateSectionTitle("Sign In to Your Account");
        vbox.AddChild(title);

        _loginEmailInput = CreateLabeledLineEdit(vbox, "Email Address", "adventurer@realm.com", secret: false);
        _loginPasswordInput = CreateLabeledLineEdit(vbox, "Password", "Enter password", secret: true);
        _loginTotpInput = CreateLabeledLineEdit(vbox, "Authenticator 2FA", "Optional 6-digit TOTP code", secret: false);
        _loginTotpInput.MaxLength = CharacterCreationLogic.TotpCodeLength;

        _loginEmailInput.TextSubmitted += submitted => _ = SubmitLoginAsync();
        _loginPasswordInput.TextSubmitted += submitted => _ = SubmitLoginAsync();
        _loginTotpInput.TextSubmitted += submitted => _ = SubmitLoginAsync();

        var loginActionRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        loginActionRow.AddThemeConstantOverride("separation", RowSeparationPx);

        _loginSubmitButton = new Button
        {
            Text = "Login",
            CustomMinimumSize = new Vector2(0, ButtonMinHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _loginSubmitButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_loginSubmitButton, primary: true);
        _loginSubmitButton.Pressed += () => _ = SubmitLoginAsync();
        loginActionRow.AddChild(_loginSubmitButton);

        _loginGoToRegisterButton = new Button
        {
            Text = "Register",
            CustomMinimumSize = new Vector2(0, ButtonMinHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _loginGoToRegisterButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_loginGoToRegisterButton, primary: false);
        _loginGoToRegisterButton.Pressed += () => SwitchTab(AuthOverlayTab.Register);
        loginActionRow.AddChild(_loginGoToRegisterButton);

        vbox.AddChild(loginActionRow);

        // Phone 2FA Verification Step (shown after password check requires phone code)
        _phone2FaSection = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Visible = false,
        };
        _phone2FaSection.AddThemeConstantOverride("separation", RowSeparationPx);
        vbox.AddChild(_phone2FaSection);

        _phone2FaSection.AddChild(_theme.CreateDivider());
        _phone2FaSection.AddChild(CreateSectionTitle("Phone 2FA Verification Required"));

        _phone2FaPromptLabel = new Label
        {
            Text = "Enter the 6-digit verification code sent to your registered phone number.",
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _phone2FaPromptLabel.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _phone2FaPromptLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        _phone2FaSection.AddChild(_phone2FaPromptLabel);

        _loginPhoneCodeInput = CreateLabeledLineEdit(_phone2FaSection, "6-Digit Phone Code", "Enter 6-digit SMS code", secret: false);
        _loginPhoneCodeInput.MaxLength = CharacterCreationLogic.PhoneCodeLength;
        _loginPhoneCodeInput.TextSubmitted += submitted => _ = SubmitLoginAsync();

        var phone2FaButtons = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        phone2FaButtons.AddThemeConstantOverride("separation", RowSeparationPx);

        _loginVerifyPhoneButton = new Button
        {
            Text = "Verify Code & Sign In",
            CustomMinimumSize = new Vector2(0, ButtonMinHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _loginVerifyPhoneButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_loginVerifyPhoneButton, primary: true);
        _loginVerifyPhoneButton.Pressed += () => _ = SubmitLoginAsync();
        phone2FaButtons.AddChild(_loginVerifyPhoneButton);

        _loginResendPhoneButton = new Button
        {
            Text = "Resend Code",
            CustomMinimumSize = new Vector2(0, ButtonMinHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _loginResendPhoneButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_loginResendPhoneButton, primary: false);
        _loginResendPhoneButton.Pressed += () => _ = ResendPhoneCodeAsync();
        phone2FaButtons.AddChild(_loginResendPhoneButton);

        _phone2FaSection.AddChild(phone2FaButtons);

        return vbox;
    }

    private Control BuildRegisterTab()
    {
        var vbox = new VBoxContainer();
        vbox.AddThemeConstantOverride("separation", SectionSeparationPx);

        vbox.AddChild(CreateSectionTitle("Create a New MUD: Reimagined Account"));

        _registerEmailInput = CreateLabeledLineEdit(vbox, "Email Address", "adventurer@realm.com", secret: false);
        _registerPhoneInput = CreateLabeledLineEdit(vbox, "Phone Number (2FA)", "+1 (555) 123-4567", secret: false);
        _registerDisplayNameInput = CreateLabeledLineEdit(vbox, "Display Name", "Optional display name", secret: false);
        _registerDisplayNameInput.MaxLength = CharacterCreationLogic.MaxDisplayNameLength;
        _registerPasswordInput = CreateLabeledLineEdit(vbox, "Password", $"At least {CharacterCreationLogic.MinPasswordLength} characters", secret: true);
        _registerConfirmPasswordInput = CreateLabeledLineEdit(vbox, "Confirm Password", "Re-enter password", secret: true);
        _registerConfirmPasswordInput.TextSubmitted += submitted => _ = SubmitRegistrationAsync();

        var regButtonsRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        regButtonsRow.AddThemeConstantOverride("separation", RowSeparationPx);

        _registerSubmitButton = new Button
        {
            Text = "Register Account",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _registerSubmitButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_registerSubmitButton, primary: true);
        _registerSubmitButton.Pressed += () => _ = SubmitRegistrationAsync();
        regButtonsRow.AddChild(_registerSubmitButton);

        var backToLoginBtn = new Button
        {
            Text = "Back to Login",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        backToLoginBtn.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(backToLoginBtn, primary: false);
        backToLoginBtn.Pressed += () => SwitchTab(AuthOverlayTab.Login);
        regButtonsRow.AddChild(backToLoginBtn);

        vbox.AddChild(regButtonsRow);

        return vbox;
    }

    private Control BuildQrSignInTab()
    {
        var vbox = new VBoxContainer();
        vbox.AddThemeConstantOverride("separation", SectionSeparationPx);

        vbox.AddChild(CreateSectionTitle("Mobile Companion QR Sign-In"));

        var instructions = new Label
        {
            Text = "Scan or approve this short-lived challenge token in your signed-in mobile companion app:",
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
        };
        instructions.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        instructions.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        vbox.AddChild(instructions);

        _qrCodeLabel = new Label
        {
            Text = "Generating QR challenge...",
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.Arbitrary,
        };
        _qrCodeLabel.AddThemeFontSizeOverride("font_size", FontSizeQrTokenPx);
        _qrCodeLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        vbox.AddChild(_qrCodeLabel);

        _qrUriLabel = new Label
        {
            Text = string.Empty,
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.Arbitrary,
        };
        _qrUriLabel.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _qrUriLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        vbox.AddChild(_qrUriLabel);

        _qrStatusLabel = new Label
        {
            Text = "Status: Waiting for challenge...",
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        _qrStatusLabel.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _qrStatusLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        vbox.AddChild(_qrStatusLabel);

        _qrRefreshButton = new Button { Text = "Generate New QR Challenge" };
        _qrRefreshButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_qrRefreshButton, primary: false);
        _qrRefreshButton.Pressed += () => _ = BeginQrChallengeAsync();
        vbox.AddChild(_qrRefreshButton);

        return vbox;
    }

    private Control BuildCharacterSelectTab()
    {
        var vbox = new VBoxContainer();
        vbox.AddThemeConstantOverride("separation", SectionSeparationPx);

        var topRow = new HBoxContainer();
        topRow.AddChild(CreateSectionTitle("Characters"));

        _rosterCountLabel = new Label
        {
            Text = $"0 / {CharacterCreationLogic.MaxCharactersPerAccount}",
            HorizontalAlignment = HorizontalAlignment.Right,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _rosterCountLabel.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _rosterCountLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        topRow.AddChild(_rosterCountLabel);
        vbox.AddChild(topRow);

        var scroll = new ScrollContainer
        {
            CustomMinimumSize = new Vector2(0, CharacterListMinHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        vbox.AddChild(scroll);

        _characterListContainer = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _characterListContainer.AddThemeConstantOverride("separation", CompactSeparationPx);
        scroll.AddChild(_characterListContainer);

        var actionsRow = new HBoxContainer();
        actionsRow.AddThemeConstantOverride("separation", RowSeparationPx);

        _enterRealmButton = new Button
        {
            Text = "Enter Realm",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _enterRealmButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_enterRealmButton, primary: true);
        _enterRealmButton.Pressed += () => _ = EnterSelectedCharacterAsync();
        actionsRow.AddChild(_enterRealmButton);

        _createNewCharButton = new Button
        {
            Text = "Create New Character",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _createNewCharButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_createNewCharButton, primary: false);
        _createNewCharButton.Pressed += () => SwitchTab(AuthOverlayTab.CharacterCreation);
        actionsRow.AddChild(_createNewCharButton);

        vbox.AddChild(actionsRow);
        return vbox;
    }

    private Control BuildCharacterCreationTab()
    {
        var scroll = new ScrollContainer
        {
            CustomMinimumSize = new Vector2(0, CharacterCreationScrollHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };

        var vbox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        vbox.AddThemeConstantOverride("separation", RowSeparationPx);
        scroll.AddChild(vbox);

        // First & Last Name inputs
        var nameRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        nameRow.AddThemeConstantOverride("separation", RowSeparationPx);
        vbox.AddChild(nameRow);

        var firstCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        firstCol.AddChild(CreateFieldCaption("First Name (Required)"));
        _charFirstNameInput = new LineEdit
        {
            PlaceholderText = "e.g. Aldric",
            MaxLength = CharacterCreationLogic.MaxSingleNamePartLength,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _charFirstNameInput.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleLineEdit(_charFirstNameInput);
        firstCol.AddChild(_charFirstNameInput);
        nameRow.AddChild(firstCol);

        var lastCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        lastCol.AddChild(CreateFieldCaption("Last Name (Optional)"));
        _charLastNameInput = new LineEdit
        {
            PlaceholderText = "e.g. Ironforge",
            MaxLength = CharacterCreationLogic.MaxSingleNamePartLength,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _charLastNameInput.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleLineEdit(_charLastNameInput);
        lastCol.AddChild(_charLastNameInput);
        nameRow.AddChild(lastCol);

        var identityGrid = new HBoxContainer();
        identityGrid.AddThemeConstantOverride("separation", RowSeparationPx);
        vbox.AddChild(identityGrid);

        // Race picker
        var raceCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        raceCol.AddChild(CreateFieldCaption("Playable Race"));
        _racePicker = new OptionButton { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _theme.StyleOptionButton(_racePicker);
        _racePicker.ItemSelected += OnRaceSelected;
        raceCol.AddChild(_racePicker);
        _raceTraitsLabel = CreateFieldCaption(string.Empty);
        raceCol.AddChild(_raceTraitsLabel);
        identityGrid.AddChild(raceCol);

        // Class picker
        var classCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        classCol.AddChild(CreateFieldCaption("Class"));
        _classPicker = new OptionButton { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _theme.StyleOptionButton(_classPicker);
        _classPicker.ItemSelected += OnClassSelected;
        classCol.AddChild(_classPicker);
        _classTraitsLabel = CreateFieldCaption(string.Empty);
        classCol.AddChild(_classTraitsLabel);
        identityGrid.AddChild(classCol);

        // Derived Starting Stats & Combat/Spell Level Preview (clean flat layout, no card wrapper)
        vbox.AddChild(_theme.CreateDivider());
        vbox.AddChild(CreateFieldCaption("STARTING STATS & CLASS/RACE PREVIEW (LEVEL 1)"));

        var previewCols = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        previewCols.AddThemeConstantOverride("separation", SectionSeparationPx);
        vbox.AddChild(previewCols);

        _derivedStatsLeftLabel = new Label
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
        };
        _derivedStatsLeftLabel.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _derivedStatsLeftLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        previewCols.AddChild(_derivedStatsLeftLabel);

        _derivedStatsRightLabel = new Label
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
        };
        _derivedStatsRightLabel.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _derivedStatsRightLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        previewCols.AddChild(_derivedStatsRightLabel);

        // Alignment toggle
        var alignRow = new HBoxContainer();
        alignRow.AddThemeConstantOverride("separation", RowSeparationPx);
        alignRow.AddChild(CreateFieldCaption("Alignment:"));
        _lawfulToggle = new CheckButton
        {
            Text = "Lawful (Protected in Newhaven)",
            ButtonPressed = true,
        };
        _lawfulToggle.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _lawfulToggle.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        alignRow.AddChild(_lawfulToggle);
        vbox.AddChild(alignRow);

        vbox.AddChild(_theme.CreateDivider());

        // Interactive Stat Allocator header
        var statHeader = new HBoxContainer();
        statHeader.AddThemeConstantOverride("separation", RowSeparationPx);
        statHeader.AddChild(CreateSectionTitle("Starting 100 CP Stat Allocation"));

        _remainingCpLabel = new Label
        {
            Text = "Remaining CP: 0",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        _remainingCpLabel.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _remainingCpLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        statHeader.AddChild(_remainingCpLabel);

        var resetBtn = new Button { Text = "Reset" };
        resetBtn.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _theme.StyleButton(resetBtn, primary: false);
        resetBtn.Pressed += () =>
        {
            _allocatedStats = _logic.ResetStats(_selectedRaceId);
            RefreshStatAllocatorUi();
        };
        statHeader.AddChild(resetBtn);

        var randomizeBtn = new Button { Text = "Randomize" };
        randomizeBtn.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _theme.StyleButton(randomizeBtn, primary: false);
        randomizeBtn.Pressed += () =>
        {
            _allocatedStats = _logic.RandomizeStats(_selectedRaceId);
            RefreshStatAllocatorUi();
        };
        statHeader.AddChild(randomizeBtn);
        vbox.AddChild(statHeader);

        // 6 stat rows in a 2-column grid
        var statGrid = new GridContainer { Columns = 2 };
        statGrid.AddThemeConstantOverride("h_separation", SectionSeparationPx);
        statGrid.AddThemeConstantOverride("v_separation", CompactSeparationPx);
        vbox.AddChild(statGrid);

        foreach (var stat in CharacterCreationLogic.AllStats)
        {
            statGrid.AddChild(BuildStatRow(stat));
        }

        vbox.AddChild(_theme.CreateDivider());

        // Realm Selection (F-049.4)
        vbox.AddChild(CreateSectionTitle("Select Realm (Permanent Assignment)"));

        _realmButtonsRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _realmButtonsRow.AddThemeConstantOverride("separation", RowSeparationPx);
        vbox.AddChild(_realmButtonsRow);

        var realmInfoVBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        realmInfoVBox.AddThemeConstantOverride("separation", CompactSeparationPx);
        vbox.AddChild(realmInfoVBox);

        _realmPurposeLabel = new Label
        {
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _realmPurposeLabel.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _realmPurposeLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        realmInfoVBox.AddChild(_realmPurposeLabel);

        _realmDescriptionLabel = new Label
        {
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _realmDescriptionLabel.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _realmDescriptionLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        realmInfoVBox.AddChild(_realmDescriptionLabel);

        _realmSettingsLabel = new Label
        {
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _realmSettingsLabel.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _realmSettingsLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        realmInfoVBox.AddChild(_realmSettingsLabel);

        vbox.AddChild(_theme.CreateDivider());
        vbox.AddChild(CreateSectionTitle("2.5D Appearance Customization"));

        var appearanceGrid = new GridContainer { Columns = 3 };
        appearanceGrid.AddThemeConstantOverride("h_separation", RowSeparationPx);
        appearanceGrid.AddThemeConstantOverride("v_separation", CompactSeparationPx);
        vbox.AddChild(appearanceGrid);

        _genderPicker = AddAppearanceDropdown(appearanceGrid, "Gender", CharacterAppearanceOptions.Genders);
        _hairStylePicker = AddAppearanceDropdown(appearanceGrid, "Hair Style", CharacterAppearanceOptions.HairStyles);
        _hairColorPicker = AddAppearanceDropdown(appearanceGrid, "Hair Color", CharacterAppearanceOptions.HairColors);
        _eyeColorPicker = AddAppearanceDropdown(appearanceGrid, "Eye Color", CharacterAppearanceOptions.EyeColors);
        _skinTonePicker = AddAppearanceDropdown(appearanceGrid, "Skin Tone", CharacterAppearanceOptions.SkinTones);
        _buildPicker = AddAppearanceDropdown(appearanceGrid, "Build", CharacterAppearanceOptions.Builds);

        var createActionsRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        createActionsRow.AddThemeConstantOverride("separation", RowSeparationPx);

        var backToSelectBtn = new Button
        {
            Text = "Back to Character Select",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        backToSelectBtn.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(backToSelectBtn, primary: false);
        backToSelectBtn.Pressed += () => SwitchTab(AuthOverlayTab.CharacterSelect);
        createActionsRow.AddChild(backToSelectBtn);

        _createEnterButton = new Button
        {
            Text = "Create",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _createEnterButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_createEnterButton, primary: true);
        _createEnterButton.Pressed += () => _ = SubmitCharacterCreationAsync();
        createActionsRow.AddChild(_createEnterButton);

        vbox.AddChild(createActionsRow);

        return scroll;
    }

    private Control BuildStatRow(PrimaryStatKind stat)
    {
        var row = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        row.AddThemeConstantOverride("separation", CompactSeparationPx);

        var nameLbl = new Label
        {
            Text = stat.ToString(),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        nameLbl.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        nameLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        row.AddChild(nameLbl);

        var boundsLbl = new Label
        {
            CustomMinimumSize = new Vector2(StatBoundsWidthPx, 0),
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        boundsLbl.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        boundsLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        row.AddChild(boundsLbl);
        _statBoundsLabels[stat] = boundsLbl;

        var minusBtn = new Button
        {
            Text = "-",
            CustomMinimumSize = new Vector2(StatButtonSizePx, StatButtonSizePx),
        };
        _theme.StyleButton(minusBtn, primary: false);
        minusBtn.Pressed += () => AdjustStat(stat, increment: false);
        row.AddChild(minusBtn);
        _statMinusButtons[stat] = minusBtn;

        var valLbl = new Label
        {
            CustomMinimumSize = new Vector2(StatValueWidthPx, 0),
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        valLbl.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        valLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        row.AddChild(valLbl);
        _statValueLabels[stat] = valLbl;

        var plusBtn = new Button
        {
            Text = "+",
            CustomMinimumSize = new Vector2(StatButtonSizePx, StatButtonSizePx),
        };
        _theme.StyleButton(plusBtn, primary: false);
        plusBtn.Pressed += () => AdjustStat(stat, increment: true);
        row.AddChild(plusBtn);
        _statPlusButtons[stat] = plusBtn;

        return row;
    }

    private OptionButton AddAppearanceDropdown(GridContainer grid, string title, IReadOnlyList<string> options)
    {
        var cell = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        cell.AddChild(CreateFieldCaption(title));

        var picker = new OptionButton { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        picker.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _theme.StyleOptionButton(picker);
        foreach (string option in options)
        {
            picker.AddItem(option);
        }

        cell.AddChild(picker);
        grid.AddChild(cell);
        return picker;
    }

    // =========================================================================
    // User Actions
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
            SetStatus("Select a character or create a new one.", isError: true);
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
            SetStatus($"Creating {combinedName} on {realmName} in a new tab...", isError: false);
            OnAdditionalNewCharacterRequested?.Invoke(request, realmName);
            return;
        }

        _pendingEntryRoomId = NewhavenSpawnRoomId;
        _pendingRealmId = _selectedRealmId;
        _pendingRealmName = realmName;
        _awaitingRealmEntry = true;
        SetStatus($"Creating {combinedName} on {realmName} and dropping into Newhaven...", isError: false);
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

    private void HandleRegisterResponse(AuthLoginResponse response)
    {
        Callable.From(() => OnAuthResponseMainThread(response, isRegister: true)).CallDeferred();
    }

    private void HandleLoginResponse(AuthLoginResponse response)
    {
        Callable.From(() => OnAuthResponseMainThread(response, isRegister: false)).CallDeferred();
    }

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

    private void HandleCatalogReceived(CharacterCreationCatalogResponse catalog)
    {
        Callable.From(() => ApplyCatalog(catalog)).CallDeferred();
    }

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

                string masked = string.IsNullOrWhiteSpace(response.MaskedPhone) ? "your phone" : response.MaskedPhone;
                string devHint = string.IsNullOrWhiteSpace(response.DevCodeHint)
                    ? string.Empty
                    : $"   [Local Dev SMS Code: {response.DevCodeHint}]";
                _phone2FaPromptLabel.Text = $"Enter the 6-digit verification code sent to {masked}.{devHint}";
                _phone2FaSection.Visible = true;
                _loginPhoneCodeInput.Text = string.Empty;
                _loginPhoneCodeInput.GrabFocus();
                SetStatus(
                    isRegister
                        ? $"Account registered! Enter the 6-digit 2FA code sent to {masked}."
                        : response.ErrorMessage,
                    isError: false,
                    isSuccess: isRegister);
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
        SetStatus(
            isRegister
                ? "Account registered! Click 'Create New Character' to forge your first hero."
                : "Signed in! Select an existing character or click 'Create New Character'.",
            isError: false,
            isSuccess: true);

        SwitchTab(AuthOverlayTab.CharacterSelect);
    }

    private void UpdateTabAccessState()
    {
        if (_closeButton is not null)
        {
            _closeButton.Visible = !_requireAuthentication;
        }

        bool showAuthTabs = !_isAuthenticated || !_requireAuthentication;
        bool showCharTabs = _isAuthenticated || !_requireAuthentication;

        if (_tabButtons.TryGetValue(AuthOverlayTab.Login, out var loginBtn)) loginBtn.Visible = showAuthTabs;
        if (_tabButtons.TryGetValue(AuthOverlayTab.Register, out var regBtn)) regBtn.Visible = showAuthTabs;
        if (_tabButtons.TryGetValue(AuthOverlayTab.QrSignIn, out var qrBtn)) qrBtn.Visible = showAuthTabs;
        if (_tabButtons.TryGetValue(AuthOverlayTab.CharacterSelect, out var selBtn)) selBtn.Visible = showCharTabs;
        if (_tabButtons.TryGetValue(AuthOverlayTab.CharacterCreation, out var creBtn)) creBtn.Visible = showCharTabs;
    }

    // =========================================================================
    // UI Helpers
    // =========================================================================

    private void PopulateRaceAndClassPickers()
    {
        if (_racePicker is null || _classPicker is null) return;

        _racePicker.Clear();
        int selectedRaceIdx = 0;
        for (int i = 0; i < _logic.Races.Count; i++)
        {
            var race = _logic.Races[i];
            _racePicker.AddItem($"{race.Name} ({race.BaseCp} CP)", race.Id);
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
    }

    private void OnClassSelected(long index)
    {
        if (index < 0 || index >= _logic.Classes.Count) return;
        _selectedClassId = _logic.Classes[(int)index].Id;
        RefreshRaceAndClassSummaries();
        RefreshDerivedStatsPreview();
    }

    private void RefreshRaceAndClassSummaries()
    {
        var race = _logic.GetRace(_selectedRaceId);
        if (race is not null && _raceTraitsLabel is not null)
        {
            string stealth = race.HasRaceStealth ? " | Stealth" : string.Empty;
            string ac = race.NaturalAc > 0 ? $" | AC +{race.NaturalAc}" : string.Empty;
            string nv = race.NightVision > 0 ? $" | NV {race.NightVision}" : string.Empty;
            _raceTraitsLabel.Text = $"HP/Lvl {race.HpPerLevel:+#;-#;0} | EXP +{race.ExpTablePercent}%{ac}{nv}{stealth}";
        }

        var cls = _logic.GetClass(_selectedClassId);
        if (cls is not null && _classTraitsLabel is not null)
        {
            string magic = cls.MageryLevel > 0 ? $"{cls.MagerySchool} Spell Lvl {cls.MageryLevel}" : "No Magic";
            _classTraitsLabel.Text = $"Combat Lvl {cls.CombatLevel} | {magic} | Hit Die {cls.MinHits}-{cls.MinHits + cls.HitDelta}";
        }

        RefreshDerivedStatsPreview();
    }

    private void RefreshDerivedStatsPreview()
    {
        var race = _logic.GetRace(_selectedRaceId);
        var cls = _logic.GetClass(_selectedClassId);
        if (race is null || cls is null || _derivedStatsLeftLabel is null || _derivedStatsRightLabel is null)
        {
            return;
        }

        var d = CharacterCreationLogic.CalculateDerivedStats(race, cls, _allocatedStats);
        string spellInfo = d.SpellLevel > 0 ? $"{d.MagerySchool} (Level {d.SpellLevel})" : "None (Level 0)";
        string manaInfo = d.ResourceLabel == "None" ? "None" : $"{d.StartingMana} {d.ResourceLabel}";

        _derivedStatsLeftLabel.Text =
            $"Starting HP: {d.StartingHp}   (HP/Lvl Mod: {d.HpPerLevelBonus:+#;-#;0})\n" +
            $"Starting Mana/Kai: {manaInfo}\n" +
            $"Combat Level: {d.CombatLevel}   |   Spell Level: {spellInfo}\n" +
            $"Combined EXP Table: +{d.CombinedExpPercent}%";

        _derivedStatsRightLabel.Text =
            $"Spellcasting: {d.Spellcasting}   |   Magic Resist: {d.MagicResist}\n" +
            $"Perception: {d.Perception}   |   Stealth: {d.Stealth}\n" +
            $"Natural AC: +{d.NaturalAc}   |   Night Vision: {d.NightVision}\n" +
            $"Max Encumbrance: {d.MaxEncumbrance} lbs";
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
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            btn.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
            _theme.StyleButton(btn, primary: realmId == _selectedRealmId);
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
            _theme.StyleButton(btn, primary: id == _selectedRealmId);
        }

        var realm = _logic.GetRealm(_selectedRealmId);
        if (realm is null || _realmPurposeLabel is null) return;

        _realmPurposeLabel.Text = $"{realm.Name}: {realm.Purpose}";
        _realmDescriptionLabel.Text = realm.Description;
        var lines = realm.GetActiveSettingsSummary();
        _realmSettingsLabel.Text =
            "Active Settings:\n  • " + string.Join("\n  • ", lines) +
            "\n  • Permanent: Your character cannot change realms after creation.";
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
        _remainingCpLabel.Text = $"Remaining CP: {remaining} / {race.BaseCp}";

        foreach (var stat in CharacterCreationLogic.AllStats)
        {
            int val = _allocatedStats.Get(stat);
            int min = race.MinStats.Get(stat);
            int max = race.MaxStats.Get(stat);

            if (_statValueLabels.TryGetValue(stat, out var valLbl))
            {
                valLbl.Text = val.ToString();
            }

            if (_statBoundsLabels.TryGetValue(stat, out var boundsLbl))
            {
                boundsLbl.Text = $"[{min}..{max}]";
            }

            if (_statMinusButtons.TryGetValue(stat, out var minusBtn))
            {
                minusBtn.Disabled = val <= min;
            }

            if (_statPlusButtons.TryGetValue(stat, out var plusBtn))
            {
                plusBtn.Disabled = remaining <= 0 || val >= max;
            }
        }

        RefreshDerivedStatsPreview();
    }

    /// <summary>
    /// Logs out of the current account session on the client and returns to the account Login screen.
    /// </summary>
    public void LogoutToAccountLogin()
    {
        StopQrPolling();
        _activeQrToken = string.Empty;
        _awaitingRealmEntry = false;
        _isAuthenticated = false;
        _sessionToken = string.Empty;
        _totpRequired = false;
        _phone2FaRequired = false;

        if (_phone2FaSection is not null)
        {
            _phone2FaSection.Visible = false;
        }

        if (_loginPasswordInput is not null) _loginPasswordInput.Text = string.Empty;
        if (_loginTotpInput is not null) _loginTotpInput.Text = string.Empty;
        if (_loginPhoneCodeInput is not null) _loginPhoneCodeInput.Text = string.Empty;

        _characters.Clear();
        _selectedCharacterIndex = -1;
        RebuildCharacterRosterUi();

        if (_headerBadge is not null)
        {
            _headerBadge.Text = "Account & Character Gate";
        }

        UpdateTabAccessState();
        SwitchTab(AuthOverlayTab.Login);
        SetStatus("Logged out. Sign in to your account to continue.", isError: false);
    }

    private void RebuildCharacterRosterUi()
    {
        if (_characterListContainer is null || _rosterCountLabel is null) return;

        foreach (Node child in _characterListContainer.GetChildren())
        {
            child.QueueFree();
        }

        _rosterCountLabel.Text = $"{_characters.Count} / {CharacterCreationLogic.MaxCharactersPerAccount}";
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
                    ? "No characters on this account yet. Click 'Create New Character' to forge your hero."
                    : "All existing characters on this account are already logged in. Click 'Create New Character' to forge another hero.",
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
            };
            emptyLbl.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
            emptyLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            _characterListContainer.AddChild(emptyLbl);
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

            var groupMargin = new MarginContainer
            {
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            groupMargin.AddThemeConstantOverride("margin_top", g == 0 ? 0 : RowSeparationPx);

            var groupVBox = new VBoxContainer
            {
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            groupVBox.AddThemeConstantOverride("separation", CompactSeparationPx);
            groupMargin.AddChild(groupVBox);

            var realmHeader = new Label
            {
                Text = $"{group.RealmName}:",
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            realmHeader.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
            realmHeader.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
            groupVBox.AddChild(realmHeader);

            var indentedListMargin = new MarginContainer
            {
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            indentedListMargin.AddThemeConstantOverride("margin_left", 18);

            var indentedVBox = new VBoxContainer
            {
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            indentedVBox.AddThemeConstantOverride("separation", CompactSeparationPx);
            indentedListMargin.AddChild(indentedVBox);
            groupVBox.AddChild(indentedListMargin);

            foreach (var entry in group.Characters)
            {
                int idx = entry.Index;
                var rowBtn = new Button
                {
                    Text = entry.DisplayText,
                    Alignment = HorizontalAlignment.Left,
                    SizeFlagsHorizontal = SizeFlags.ExpandFill,
                };
                rowBtn.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
                _theme.StyleButton(rowBtn, primary: idx == _selectedCharacterIndex);
                rowBtn.Pressed += () =>
                {
                    _selectedCharacterIndex = idx;
                    RebuildCharacterRosterUi();
                };
                indentedVBox.AddChild(rowBtn);
            }

            _characterListContainer.AddChild(groupMargin);
        }
    }

    private LineEdit CreateLabeledLineEdit(VBoxContainer parent, string label, string placeholder, bool secret)
    {
        var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddThemeConstantOverride("separation", RowSeparationPx);

        var lbl = new Label
        {
            Text = label,
            CustomMinimumSize = new Vector2(FieldLabelWidthPx, 0),
            VerticalAlignment = VerticalAlignment.Center,
        };
        lbl.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        row.AddChild(lbl);

        var input = new LineEdit
        {
            PlaceholderText = placeholder,
            Secret = secret,
            CustomMinimumSize = new Vector2(0, InputMinHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        input.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleLineEdit(input);
        row.AddChild(input);

        parent.AddChild(row);
        return input;
    }

    private static Label CreateSectionTitle(string text)
    {
        var lbl = new Label { Text = text };
        lbl.AddThemeFontSizeOverride("font_size", FontSizeHeadingPx);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        return lbl;
    }

    private static Label CreateFieldCaption(string text)
    {
        var lbl = new Label { Text = text };
        lbl.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        return lbl;
    }

    private static string GetSelectedOptionText(OptionButton picker, string fallback)
    {
        return picker.Selected >= 0 && picker.Selected < picker.ItemCount
            ? picker.GetItemText(picker.Selected)
            : fallback;
    }

    private void SetStatus(string message, bool isError, bool isSuccess = false)
    {
        if (_statusBanner is null) return;
        _statusBanner.Text = message;
        Color color = isError
            ? ObsidianGlassTokens.AccentRose
            : (isSuccess ? ObsidianGlassTokens.AccentEmerald : ObsidianGlassTokens.AccentCyan);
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
