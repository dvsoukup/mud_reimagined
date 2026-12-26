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
    private const float ScrimAlpha = 0.72f;
    private const float ModalMinWidthPx = 720f;
    private const float ModalMinHeightPx = 580f;
    private const int SectionSeparationPx = 10;
    private const int RowSeparationPx = 8;
    private const int CompactSeparationPx = 6;
    private const int FieldLabelWidthPx = 136;
    private const int StatButtonSizePx = 28;
    private const int StatValueWidthPx = 42;
    private const int StatBoundsWidthPx = 86;
    private const int FontSizeHeadingPx = 14;
    private const int FontSizeBodyPx = 13;
    private const int FontSizeCaptionPx = 11;
    private const int FontSizeQrTokenPx = 15;
    private const double QrPollIntervalSeconds = 2.0;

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
    private Label _statusBanner = null!;
    private bool _awaitingRealmEntry;

    // Login tab controls
    private LineEdit _loginEmailInput = null!;
    private LineEdit _loginPasswordInput = null!;
    private LineEdit _loginTotpInput = null!;
    private Button _loginSubmitButton = null!;
    private bool _totpRequired;

    // Register tab controls
    private LineEdit _registerEmailInput = null!;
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
    private LineEdit _charNameInput = null!;
    private OptionButton _racePicker = null!;
    private OptionButton _classPicker = null!;
    private Label _raceTraitsLabel = null!;
    private Label _classTraitsLabel = null!;
    private Label _remainingCpLabel = null!;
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
    private PrimaryStatAllocation _allocatedStats;
    private string _sessionToken = string.Empty;

    /// <summary>Emitted when the player successfully enters the realm with a character.</summary>
    public event Action<string>? OnCharacterEnteredRealm;

    /// <summary>Emitted when the user dismisses the authentication overlay.</summary>
    public event Action? OnDismissed;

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
        _authClient.CatalogReceived += HandleCatalogReceived;
        _authClient.AuthErrorReceived += HandleAuthError;
        _authClient.CharacterEnteredRealm += HandleCharacterEnteredRealm;
    }

    /// <summary>
    /// Displays the overlay on the requested <paramref name="initialTab"/> and requests the live race/class catalog.
    /// </summary>
    public void Open(AuthOverlayTab initialTab = AuthOverlayTab.Login)
    {
        Visible = true;
        SwitchTab(initialTab);
        if (_authClient is not null)
        {
            _ = _authClient.RequestCatalogAsync();
        }
    }

    /// <summary>
    /// Closes the overlay, stops any active QR polling, and emits <see cref="OnDismissed"/>.
    /// </summary>
    public void Close()
    {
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
        RefreshStatAllocatorUi();
    }

    public override void _Ready()
    {
        SetAnchorsPreset(LayoutPreset.FullRect);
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
        scrim.SetAnchorsPreset(LayoutPreset.FullRect);
        AddChild(scrim);

        var center = new CenterContainer
        {
            MouseFilter = MouseFilterEnum.Ignore,
        };
        center.SetAnchorsPreset(LayoutPreset.FullRect);
        AddChild(center);

        var modalPanel = new PanelContainer
        {
            CustomMinimumSize = new Vector2(ModalMinWidthPx, ModalMinHeightPx),
        };
        center.AddChild(modalPanel);

        var contentHost = _theme.ApplyFloatingPane(
            modalPanel,
            accent: ObsidianSpecularAccent.Cyan,
            headerHeightPx: ObsidianGlassTokens.PaneHeaderHeightPx + CompactSeparationPx);

        var rootVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        rootVBox.AddThemeConstantOverride("separation", SectionSeparationPx);
        contentHost.AddChild(rootVBox);

        // Header bar with dismiss button
        var headerRow = _theme.CreatePaneHeader(
            "ACCOUNT & CHARACTER GATE",
            out _headerBadge,
            "Obsidian Glass Auth",
            ObsidianSpecularAccent.Cyan);

        var closeBtn = new Button
        {
            Text = "X",
            CustomMinimumSize = new Vector2(StatButtonSizePx, StatButtonSizePx),
        };
        closeBtn.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _theme.StyleButton(closeBtn, primary: false);
        closeBtn.Pressed += Close;
        headerRow.AddChild(closeBtn);
        rootVBox.AddChild(headerRow);

        // Navigation tab bar
        var tabBar = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        tabBar.AddThemeConstantOverride("separation", CompactSeparationPx);
        AddTabButton(tabBar, AuthOverlayTab.Login, "Login");
        AddTabButton(tabBar, AuthOverlayTab.Register, "Register");
        AddTabButton(tabBar, AuthOverlayTab.QrSignIn, "Mobile QR Sign-In");
        AddTabButton(tabBar, AuthOverlayTab.CharacterSelect, "Character Select");
        AddTabButton(tabBar, AuthOverlayTab.CharacterCreation, "Character Creation");
        rootVBox.AddChild(tabBar);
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
            Text = "Sign in, register, or scan a mobile QR code to enter Newhaven.",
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

        PopulateRaceAndClassPickers();
        RebuildCharacterRosterUi();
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
        _loginTotpInput = CreateLabeledLineEdit(vbox, "2FA Code (Optional)", "6-digit authenticator code", secret: false);
        _loginTotpInput.MaxLength = CharacterCreationLogic.TotpCodeLength;

        _loginSubmitButton = new Button { Text = "Login to Account" };
        _loginSubmitButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_loginSubmitButton, primary: true);
        _loginSubmitButton.Pressed += () => _ = SubmitLoginAsync();
        vbox.AddChild(_loginSubmitButton);

        return vbox;
    }

    private Control BuildRegisterTab()
    {
        var vbox = new VBoxContainer();
        vbox.AddThemeConstantOverride("separation", SectionSeparationPx);

        vbox.AddChild(CreateSectionTitle("Create a New MUD: Reimagined Account"));

        _registerEmailInput = CreateLabeledLineEdit(vbox, "Email Address", "adventurer@realm.com", secret: false);
        _registerDisplayNameInput = CreateLabeledLineEdit(vbox, "Display Name", "Optional display name", secret: false);
        _registerDisplayNameInput.MaxLength = CharacterCreationLogic.MaxDisplayNameLength;
        _registerPasswordInput = CreateLabeledLineEdit(vbox, "Password", $"At least {CharacterCreationLogic.MinPasswordLength} characters", secret: true);
        _registerConfirmPasswordInput = CreateLabeledLineEdit(vbox, "Confirm Password", "Re-enter password", secret: true);

        _registerSubmitButton = new Button { Text = "Register Account" };
        _registerSubmitButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_registerSubmitButton, primary: true);
        _registerSubmitButton.Pressed += () => _ = SubmitRegistrationAsync();
        vbox.AddChild(_registerSubmitButton);

        return vbox;
    }

    private Control BuildQrSignInTab()
    {
        var vbox = new VBoxContainer();
        vbox.AddThemeConstantOverride("separation", SectionSeparationPx);

        vbox.AddChild(CreateSectionTitle("Mobile Companion QR Sign-In"));

        var card = new PanelContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        card.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 14, padV: 12));
        vbox.AddChild(card);

        var cardVBox = new VBoxContainer();
        cardVBox.AddThemeConstantOverride("separation", RowSeparationPx);
        card.AddChild(cardVBox);

        var instructions = new Label
        {
            Text = "Scan or approve this short-lived challenge token in your signed-in mobile companion app:",
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
        };
        instructions.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        instructions.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        cardVBox.AddChild(instructions);

        _qrCodeLabel = new Label
        {
            Text = "Generating QR challenge...",
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.Arbitrary,
        };
        _qrCodeLabel.AddThemeFontSizeOverride("font_size", FontSizeQrTokenPx);
        _qrCodeLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        cardVBox.AddChild(_qrCodeLabel);

        _qrUriLabel = new Label
        {
            Text = string.Empty,
            HorizontalAlignment = HorizontalAlignment.Center,
            AutowrapMode = TextServer.AutowrapMode.Arbitrary,
        };
        _qrUriLabel.AddThemeFontSizeOverride("font_size", FontSizeCaptionPx);
        _qrUriLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        cardVBox.AddChild(_qrUriLabel);

        _qrStatusLabel = new Label
        {
            Text = "Status: Waiting for challenge...",
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        _qrStatusLabel.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _qrStatusLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        cardVBox.AddChild(_qrStatusLabel);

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
        topRow.AddChild(CreateSectionTitle("Account Characters"));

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
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };

        var vbox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        vbox.AddThemeConstantOverride("separation", RowSeparationPx);
        scroll.AddChild(vbox);

        // Name & Alignment
        _charNameInput = CreateLabeledLineEdit(vbox, "Character Name", "e.g. Aldric", secret: false);
        _charNameInput.MaxLength = CharacterCreationLogic.MaxCharacterNameLength;

        var identityGrid = new HBoxContainer();
        identityGrid.AddThemeConstantOverride("separation", RowSeparationPx);
        vbox.AddChild(identityGrid);

        // Race picker
        var raceCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        raceCol.AddChild(CreateFieldCaption("Playable Race (11 Races)"));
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
        statHeader.AddChild(CreateSectionTitle("Primary Stat Allocation"));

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

        _createEnterButton = new Button { Text = "Create & Enter Realm" };
        _createEnterButton.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
        _theme.StyleButton(_createEnterButton, primary: true);
        _createEnterButton.Pressed += () => _ = SubmitCharacterCreationAsync();
        vbox.AddChild(_createEnterButton);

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

        if (_authClient is null)
        {
            SetStatus("Authentication client is not connected.", isError: true);
            return;
        }

        SetStatus("Signing in...", isError: false);
        try
        {
            await _authClient.LoginAsync(email, password, totp);
        }
        catch (Exception ex)
        {
            SetStatus($"Login failed: {ex.Message}", isError: true);
        }
    }

    private async Task SubmitRegistrationAsync()
    {
        var check = CharacterCreationLogic.ValidateRegistration(
            _registerEmailInput.Text,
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

        SetStatus("Registering account...", isError: false);
        try
        {
            await _authClient.RegisterAsync(
                _registerEmailInput.Text,
                _registerPasswordInput.Text,
                _registerDisplayNameInput.Text);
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
        _awaitingRealmEntry = true;
        SetStatus($"Entering realm as {chosen.FullName}...", isError: false);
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
        var check = _logic.ValidateCreation(_charNameInput.Text, _selectedRaceId, _selectedClassId, _allocatedStats);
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

        var request = new SelectCharacterRequest
        {
            Name = _charNameInput.Text.Trim(),
            RaceId = _selectedRaceId,
            ClassId = _selectedClassId,
            Lawful = _lawfulToggle.ButtonPressed,
            CustomStats = _allocatedStats.ToProto(),
            Appearance = appearance.ToProto(),
        };

        _awaitingRealmEntry = true;
        SetStatus($"Creating {request.Name} and entering Newhaven...", isError: false);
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
            OnCharacterEnteredRealm?.Invoke(evt.Name);
        }).CallDeferred();
    }

    private void OnAuthResponseMainThread(AuthLoginResponse response, bool isRegister)
    {
        if (!response.Success)
        {
            if (response.TotpRequired)
            {
                _totpRequired = true;
                _loginTotpInput.GrabFocus();
            }

            SetStatus(response.ErrorMessage, isError: true);
            return;
        }

        _totpRequired = false;
        _sessionToken = response.SessionToken;
        if (_headerBadge is not null)
        {
            _headerBadge.Text = $"Account #{response.AccountId}";
        }

        SetCharacters(response.Characters);
        SetStatus(
            isRegister
                ? "Account registered! Create your first character to enter the realm."
                : "Signed in! Choose a character or create a new hero.",
            isError: false,
            isSuccess: true);

        SwitchTab(_characters.Count > 0 ? AuthOverlayTab.CharacterSelect : AuthOverlayTab.CharacterCreation);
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
            string magic = cls.MageryLevel > 0 ? $"{cls.MagerySchool} L{cls.MageryLevel}" : "No Magic";
            _classTraitsLabel.Text = $"Combat {cls.CombatLevel} | {magic} | HP {cls.MinHits}-{cls.MinHits + cls.HitDelta}";
        }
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
    }

    private void RebuildCharacterRosterUi()
    {
        if (_characterListContainer is null || _rosterCountLabel is null) return;

        foreach (Node child in _characterListContainer.GetChildren())
        {
            child.QueueFree();
        }

        _rosterCountLabel.Text = $"{_characters.Count} / {CharacterCreationLogic.MaxCharactersPerAccount} Characters";
        _createNewCharButton.Disabled = _characters.Count >= CharacterCreationLogic.MaxCharactersPerAccount;
        _enterRealmButton.Disabled = _characters.Count == 0;

        if (_characters.Count == 0)
        {
            var emptyLbl = new Label
            {
                Text = "No characters on this account yet. Click 'Create New Character' to forge your hero.",
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
            };
            emptyLbl.AddThemeFontSizeOverride("font_size", FontSizeBodyPx);
            emptyLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            _characterListContainer.AddChild(emptyLbl);
            return;
        }

        for (int i = 0; i < _characters.Count; i++)
        {
            int idx = i;
            var ch = _characters[i];
            string raceName = _logic.GetRace(ch.RaceId)?.Name ?? $"Race #{ch.RaceId}";
            string className = _logic.GetClass(ch.ClassId)?.Name ?? $"Class #{ch.ClassId}";

            var rowBtn = new Button
            {
                Text = $"{ch.FullName}   —   Level {ch.Level} {raceName} {className}",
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
            _characterListContainer.AddChild(rowBtn);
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
        _authClient.CatalogReceived -= HandleCatalogReceived;
        _authClient.AuthErrorReceived -= HandleAuthError;
        _authClient.CharacterEnteredRealm -= HandleCharacterEnteredRealm;
    }
}
