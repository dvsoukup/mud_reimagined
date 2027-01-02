using Godot;
using MudReimagined.Features.Hub;
using MudReimagined.Features.World.Diorama;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Top-left pane on the right side of the game window (left of the always-visible Interactive Map).
/// Styled with the Obsidian Glass floating pane theme (F-048.1 &amp; F-048.2): displays Character
/// identity, glossy 3-stop liquid-gradient HP/Mana/XP bars, compact stat pills, active Status
/// Effects with sources, and a compact Party summary header ready for F-029.5.
/// </summary>
public partial class CharacterStatsPanel : PanelContainer, IDashboardCardControl
{
    /// <summary>Raised whenever <see cref="CharacterStateEvent.Experience"/> increases (F-016.2).</summary>
    public event Action<long>? OnXpGained;

    /// <summary>Raised when a child control (such as the embedded Party rank selector) emits a command.</summary>
    public event Action<string>? CommandRequested;

    /// <summary>Raised when the player clicks the bag button to open or close the Inventory &amp; Equipment window.</summary>
    public event Action? InventoryToggleRequested;

    /// <summary>Raised when the player clicks the stats button to open or close the Character Stats &amp; Abilities window.</summary>
    public event Action? StatsToggleRequested;

    /// <summary>Raised whenever the player drags and drops to reorder the character stat pills (Bag/Stats/Wealth/Encum/Lives).</summary>
    public event Action<List<string>>? PillOrderChanged;

    /// <summary>Raised when the player clicks the reset-rate icon button next to the XP bar.</summary>
    public event Action? ResetXpRateRequested;

    private const int SectionSeparationPx = 7;
    private const int VitalBarHeightPx = 20;
    private const int XpBarHeightPx = 15;
    private const int MovementBarHeightPx = 8;
    private const float MovementBarWidthRatio = 0.34f;
    private const float MovementBarSpacerRatio = 0.66f;
    private const float MovementWithLogoutSpacerRatio = 0.32f;
    private const int HeaderFontSizePx = 14;
    private const int SubFontSizePx = 11;
    private const int BadgeCornerRadiusPx = 7;

    private readonly IObsidianGlassTheme _theme;
    private readonly IArtAssetRegistry? _art;

    private Label _levelBadge = null!;
    private Label _nameLabel = null!;
    private Label _subLabel = null!;
    private Label _statusBadge = null!;

    private GlassyVitalBar _hpBar = null!;
    private GlassyVitalBar _manaBar = null!;
    private GlassyVitalBar _xpBar = null!;
    private Button _resetXpRateBtn = null!;
    private XpRateTracker _xpRateTracker = new();
    private long _lastNextLevelExperience;
    private double _xpRateRefreshAccum;
    private Label _movementLabel = null!;
    private Label _movementTimeLabel = null!;
    private GlassyVitalBar _movementBar = null!;
    private long _lastMovementReadyAtEpochMs;
    private double _movementChargeDurationSec = 2.00;
    private double _movementElapsedSec;
    private bool _movementRecharging;

    private VBoxContainer _logoutCol = null!;
    private Label _logoutLabel = null!;
    private Label _logoutTimeLabel = null!;
    private GlassyVitalBar _logoutBar = null!;
    private Control _moveSpacer = null!;
    private long _lastLogoutReadyAtEpochMs;
    private double _logoutDurationSec = 10.0;
    private double _logoutElapsedSec;
    private bool _logoutActive;

    private HBoxContainer _pillsRow = null!;
    private readonly Dictionary<string, DraggableStatPill> _pillsById = new(StringComparer.OrdinalIgnoreCase);
    private List<string> _pillOrder = new(UiPreferencesStore.DefaultCharacterPillOrder);
    private Label _wealthValueLabel = null!;
    private RichTextLabel _encumValueLabel = null!;
    private Label _livesValueLabel = null!;
    private bool _inventoryOpen;
    private bool _statsOpen;

    private VBoxContainer _statusEffectsList = null!;
    private VBoxContainer _partySection = null!;
    private Label _partySummaryLabel = null!;
    private PartyPanel _partyPanel = null!;
    private long? _lastExperience;
    private string _localPlayerName = "";
    public Control? DragHandleControl { get; private set; }

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public CharacterStatsPanel() : this(ObsidianGlassStyleFactory.Default, null) { }

    /// <summary>Creates the Character &amp; Party panel with injected Obsidian Glass theme service.</summary>
    public CharacterStatsPanel(IObsidianGlassTheme theme, IArtAssetRegistry? art = null)
    {
        _theme = theme;
        _art = art;
    }

    public override void _Ready()
    {
        var contentHost = _theme.ApplyFloatingPane(
            this,
            accent: ObsidianSpecularAccent.Cyan,
            headerHeightPx: ObsidianGlassTokens.PaneHeaderHeightPx + 4);

        var rootVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        rootVBox.AddThemeConstantOverride("separation", SectionSeparationPx);
        contentHost.AddChild(rootVBox);

        // Frosted Pane Header
        var headerRow = _theme.CreatePaneHeader("CHARACTER & PARTY", out var badge, "Lvl 1", ObsidianSpecularAccent.Cyan);
        DragHandleControl = headerRow;
        _levelBadge = badge!;
        rootVBox.AddChild(headerRow);

        var scroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        rootVBox.AddChild(scroll);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", SectionSeparationPx);
        scroll.AddChild(vbox);

        // Identity block
        var identityRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        identityRow.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(identityRow);

        _nameLabel = new Label
        {
            Text = "Connecting...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            ClipText = true,
        };
        _nameLabel.AddThemeFontSizeOverride("font_size", HeaderFontSizePx);
        _nameLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        identityRow.AddChild(_nameLabel);

        _statusBadge = new Label { Text = "Ready" };
        _statusBadge.AddThemeFontSizeOverride("font_size", SubFontSizePx);
        _statusBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentEmerald);
        identityRow.AddChild(_statusBadge);

        _subLabel = new Label
        {
            Text = "Neutral • Standing Ready",
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
        };
        _subLabel.AddThemeFontSizeOverride("font_size", SubFontSizePx);
        _subLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        vbox.AddChild(_subLabel);

        // Glossy 3-Stop Liquid-Gradient Vital Bars
        var barsBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        barsBox.AddThemeConstantOverride("separation", 5);
        vbox.AddChild(barsBox);

        _hpBar = new GlassyVitalBar
        {
            CustomMinimumSize = new Vector2(0, VitalBarHeightPx),
            EnableDamageTrail = true,
            EnableCriticalGlow = true,
        };
        _hpBar.SetGradient(_theme.ActivePalette.HpGradient);
        barsBox.AddChild(_hpBar);

        _manaBar = new GlassyVitalBar
        {
            CustomMinimumSize = new Vector2(0, VitalBarHeightPx),
            EnableDamageTrail = false,
        };
        _manaBar.SetGradient(_theme.ActivePalette.ManaGradient);
        barsBox.AddChild(_manaBar);

        var xpRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        xpRow.AddThemeConstantOverride("separation", 4);
        barsBox.AddChild(xpRow);

        _xpBar = new GlassyVitalBar
        {
            CustomMinimumSize = new Vector2(0, XpBarHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            EnableDamageTrail = false,
        };
        _xpBar.SetGradient(_theme.ActivePalette.XpGradient);
        xpRow.AddChild(_xpBar);

        _resetXpRateBtn = new Button
        {
            Text = "↺",
            TooltipText = "Reset XP/hr rate",
            CustomMinimumSize = new Vector2(20, XpBarHeightPx),
            FocusMode = FocusModeEnum.None,
        };
        _resetXpRateBtn.AddThemeFontSizeOverride("font_size", 10);
        _theme.StyleButton(_resetXpRateBtn, primary: false);
        _resetXpRateBtn.Pressed += OnResetXpRatePressed;
        xpRow.AddChild(_resetXpRateBtn);

        _theme.ThemeChanged += ApplyActiveTheme;

        // Thin 1/3-width Movement cooldown bar + adjacent Logout countdown bar directly below the XP bar
        var moveOuterRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        moveOuterRow.AddThemeConstantOverride("separation", 8);
        barsBox.AddChild(moveOuterRow);

        var moveCol = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = MovementBarWidthRatio,
        };
        moveCol.AddThemeConstantOverride("separation", 2);
        moveOuterRow.AddChild(moveCol);

        var moveHeaderRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        moveCol.AddChild(moveHeaderRow);

        _movementLabel = new Label
        {
            Text = "Movement",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _movementLabel.AddThemeFontSizeOverride("font_size", 9);
        _movementLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        moveHeaderRow.AddChild(_movementLabel);

        _movementTimeLabel = new Label
        {
            Text = $"{_movementChargeDurationSec:0.00}s",
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        _movementTimeLabel.AddThemeFontSizeOverride("font_size", 9);
        _movementTimeLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentEmerald);
        moveHeaderRow.AddChild(_movementTimeLabel);

        _movementBar = new GlassyVitalBar
        {
            CustomMinimumSize = new Vector2(0, MovementBarHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            EnableDamageTrail = false,
        };
        _movementBar.SetGradient(ObsidianGlassTokens.HpHealPreviewGradient);
        _movementBar.SetProgress(1f, "", animateTrail: false);
        moveCol.AddChild(_movementBar);

        // Adjacent 10-second Logout progress bar (shown while kneeling to exit the realm)
        _logoutCol = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = MovementBarWidthRatio,
            Visible = false,
        };
        _logoutCol.AddThemeConstantOverride("separation", 2);
        moveOuterRow.AddChild(_logoutCol);

        var logoutHeaderRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _logoutCol.AddChild(logoutHeaderRow);

        _logoutLabel = new Label
        {
            Text = "Logout",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _logoutLabel.AddThemeFontSizeOverride("font_size", 9);
        _logoutLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        logoutHeaderRow.AddChild(_logoutLabel);

        _logoutTimeLabel = new Label
        {
            Text = "10.0s",
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        _logoutTimeLabel.AddThemeFontSizeOverride("font_size", 9);
        _logoutTimeLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        logoutHeaderRow.AddChild(_logoutTimeLabel);

        _logoutBar = new GlassyVitalBar
        {
            CustomMinimumSize = new Vector2(0, MovementBarHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            EnableDamageTrail = false,
        };
        _logoutBar.SetGradient(ObsidianGlassTokens.HpWarningGradient);
        _logoutBar.SetProgress(0f, "", animateTrail: false);
        _logoutCol.AddChild(_logoutBar);

        _moveSpacer = new Control
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsStretchRatio = MovementBarSpacerRatio,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        moveOuterRow.AddChild(_moveSpacer);

        // Compact Drag-and-Drop Reorderable Stat Pills (default: Bag on far left, then Wealth / Encum / Lives)
        _pillsRow = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _pillsRow.AddThemeConstantOverride("separation", 5);
        vbox.AddChild(_pillsRow);

        _pillsById["bag"] = CreateBagPill();
        _pillsById["stats"] = CreateStatsPill();
        _pillsById["wealth"] = CreateStatPill("wealth", "WEALTH", "--", ObsidianGlassTokens.AccentAmber, stretchRatio: 1.0f, out _wealthValueLabel);
        _pillsById["encum"] = CreateEncumPill(stretchRatio: 1.1f, out _encumValueLabel);
        _pillsById["lives"] = CreateStatPill("lives", "LIVES", "9", ObsidianGlassTokens.AccentCyan, stretchRatio: 0.62f, out _livesValueLabel);

        RebuildPillsOrder();

        vbox.AddChild(_theme.CreateDivider());

        // Dedicated STATUS EFFECTS section
        var fxHeader = new Label { Text = "STATUS EFFECTS" };
        fxHeader.AddThemeFontSizeOverride("font_size", 10);
        fxHeader.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        vbox.AddChild(fxHeader);

        _statusEffectsList = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _statusEffectsList.AddThemeConstantOverride("separation", 4);
        vbox.AddChild(_statusEffectsList);
        RenderStatusEffects(Array.Empty<ActiveBuffProto>());

        // Compact Party Section (F-029.5) — hidden completely when player is not in a party
        _partySection = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Visible = false,
        };
        _partySection.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(_partySection);

        _partySection.AddChild(_theme.CreateDivider());

        var partyHeaderRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        var partyTitle = new Label
        {
            Text = "PARTY",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        partyTitle.AddThemeFontSizeOverride("font_size", 10);
        partyTitle.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        partyHeaderRow.AddChild(partyTitle);

        _partySummaryLabel = new Label { Text = "" };
        _partySummaryLabel.AddThemeFontSizeOverride("font_size", 10);
        _partySummaryLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        partyHeaderRow.AddChild(_partySummaryLabel);
        _partySection.AddChild(partyHeaderRow);

        _partyPanel = new PartyPanel(_theme);
        _partyPanel.CommandRequested += cmd => CommandRequested?.Invoke(cmd);
        _partySection.AddChild(_partyPanel);
    }

    /// <summary>Updates the embedded compact Party pane (F-029.5) from server party state; hidden when solo.</summary>
    public void ApplyPartyState(PartyStateEvent? state)
    {
        if (_partyPanel is null) return;
        int memberCount = _partyPanel.ApplyPartyState(state, _localPlayerName);
        bool inParty = memberCount > 1;
        if (_partySection is not null)
        {
            _partySection.Visible = inParty;
        }
        if (_partySummaryLabel is not null && inParty)
        {
            _partySummaryLabel.Text = $"Party ({memberCount}/{PartyRankPositioner.MaxPartySize})";
        }
    }

    public override void _Process(double delta)
    {
        if (_movementRecharging && _movementBar is not null)
        {
            _movementElapsedSec += delta;
            double progress = _movementChargeDurationSec > 0.001
                ? Math.Clamp(_movementElapsedSec / _movementChargeDurationSec, 0.0, 1.0)
                : 1.0;
            _movementBar.SetProgress((float)progress, "", animateTrail: false);

            double remainingSec = Math.Max(0.0, _movementChargeDurationSec - _movementElapsedSec);
            if (_movementTimeLabel is not null)
            {
                _movementTimeLabel.Text = progress >= 1.0
                    ? $"{_movementChargeDurationSec:0.00}s"
                    : $"{remainingSec:0.00}s";
            }

            if (progress >= 1.0)
            {
                _movementRecharging = false;
                _movementBar.SetGradient(ObsidianGlassTokens.HpHealPreviewGradient);
                _movementLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
                _movementTimeLabel?.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentEmerald);
            }
        }

        if (_logoutActive && _logoutBar is not null)
        {
            _logoutElapsedSec += delta;
            double progress = _logoutDurationSec > 0.001
                ? Math.Clamp(_logoutElapsedSec / _logoutDurationSec, 0.0, 1.0)
                : 1.0;
            _logoutBar.SetProgress((float)progress, "", animateTrail: false);

            double remainingSec = Math.Max(0.0, _logoutDurationSec - _logoutElapsedSec);
            if (_logoutTimeLabel is not null)
            {
                _logoutTimeLabel.Text = $"{remainingSec:0.0}s";
            }
        }

        if (_lastExperience.HasValue && _xpBar is not null)
        {
            _xpRateRefreshAccum += delta;
            if (_xpRateRefreshAccum >= 1.0)
            {
                _xpRateRefreshAccum = 0.0;
                RefreshXpBarDisplay();
            }
        }
    }

    /// <summary>Binds a shared <see cref="XpRateTracker"/> instance so resets stay synchronized with Realm Stats.</summary>
    public void BindXpRateTracker(XpRateTracker tracker)
    {
        _xpRateTracker = tracker ?? new XpRateTracker();
        if (_lastExperience.HasValue)
        {
            RefreshXpBarDisplay();
        }
    }

    private void OnResetXpRatePressed()
    {
        _xpRateTracker.Reset(_lastExperience ?? 0L);
        RefreshXpBarDisplay();
        ResetXpRateRequested?.Invoke();
    }

    private void RefreshXpBarDisplay()
    {
        if (_xpBar is null || !_lastExperience.HasValue) return;
        long exp = _lastExperience.Value;
        long nextExp = _lastNextLevelExperience;
        float xpRatio = nextExp > 0 ? (float)exp / nextExp : 0f;
        var snap = _xpRateTracker.GetSnapshot(exp, nextExp);
        double rate = snap.SessionXpPerHour > 0.0 ? snap.SessionXpPerHour : snap.RollingXpPerHour;
        _xpBar.SetProgress(xpRatio, $"XP  {exp:N0} / {nextExp:N0}  ({FormatXpRate(rate)})", animateTrail: false);
    }

    /// <summary>Formats an XP/hr value compactly (e.g., <c>0/hr</c>, <c>850/hr</c>, <c>5k/hr</c>, <c>1.2M/hr</c>).</summary>
    public static string FormatXpRate(double xpPerHour)
    {
        if (xpPerHour <= 0.0) return "0/hr";
        if (xpPerHour < 1_000.0) return $"{Math.Round(xpPerHour):0}/hr";
        if (xpPerHour < 1_000_000.0)
        {
            double k = xpPerHour / 1_000.0;
            return xpPerHour >= 10_000.0 || Math.Abs(k - Math.Round(k)) < 0.05
                ? $"{Math.Round(k):0}k/hr"
                : $"{k:0.0}k/hr";
        }
        double m = xpPerHour / 1_000_000.0;
        return Math.Abs(m - Math.Round(m)) < 0.05
            ? $"{Math.Round(m):0}M/hr"
            : $"{m:0.0}M/hr";
    }

    /// <summary>Syncs the visual state of the bag pill when the inventory window opens or closes.</summary>
    public void SetInventoryOpenState(bool isOpen)
    {
        _inventoryOpen = isOpen;
    }

    /// <summary>Syncs the visual state of the stats pill when the character stats &amp; abilities window opens or closes.</summary>
    public void SetStatsOpenState(bool isOpen)
    {
        _statsOpen = isOpen;
    }

    /// <summary>Applies a saved client-wide order for the character stat pills (Bag, Wealth, Encum, Lives).</summary>
    public void ApplyPillOrder(IReadOnlyList<string>? order)
    {
        _pillOrder = UiPreferencesStore.NormalizeCharacterPillOrder(order);
        RebuildPillsOrder();
    }

    /// <summary>Updates all character vitals, identity, pills, and status effects from server state.</summary>
    public void ApplyState(CharacterStateEvent s)
    {
        if (_lastExperience.HasValue && s.Experience > _lastExperience.Value)
        {
            OnXpGained?.Invoke(s.Experience - _lastExperience.Value);
        }
        _lastExperience = s.Experience;
        _localPlayerName = s.Name;
        _partyPanel?.SetLocalPlayerName(s.Name);

        // Always keep displayed charge duration (double in seconds) synced with server movement math
        if (s.MovementCooldownMs > 0)
        {
            _movementChargeDurationSec = s.MovementCooldownMs / 1000.0;
            if (!_movementRecharging && _movementTimeLabel is not null)
            {
                _movementTimeLabel.Text = $"{_movementChargeDurationSec:0.00}s";
            }
        }

        // Sync thin Movement cooldown bar whenever the server starts a new movement cooldown
        if (s.MovementReadyAtEpochMs > _lastMovementReadyAtEpochMs && s.MovementCooldownMs > 0)
        {
            _lastMovementReadyAtEpochMs = s.MovementReadyAtEpochMs;
            long nowEpochMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            long remainingMs = Math.Clamp(s.MovementReadyAtEpochMs - nowEpochMs, 0L, s.MovementCooldownMs);
            _movementChargeDurationSec = s.MovementCooldownMs / 1000.0;
            _movementElapsedSec = Math.Max(0.0, (s.MovementCooldownMs - remainingMs) / 1000.0);
            _movementRecharging = remainingMs > 0L;
            if (_movementBar is not null)
            {
                float moveProgress = _movementRecharging
                    ? (float)Math.Clamp(_movementElapsedSec / _movementChargeDurationSec, 0.0, 1.0)
                    : 1.0f;
                _movementBar.SetGradient(_movementRecharging
                    ? _theme.ActivePalette.ManaGradient
                    : ObsidianGlassTokens.HpHealPreviewGradient);
                _movementBar.SetProgress(moveProgress, "", animateTrail: false);
                _movementLabel.AddThemeColorOverride(
                    "font_color",
                    _movementRecharging ? ObsidianGlassTokens.AccentCyan : ObsidianGlassTokens.TextDim);
                if (_movementTimeLabel is not null)
                {
                    _movementTimeLabel.Text = _movementRecharging
                        ? $"{remainingMs / 1000.0:0.00}s"
                        : $"{_movementChargeDurationSec:0.00}s";
                    _movementTimeLabel.AddThemeColorOverride(
                        "font_color",
                        _movementRecharging ? ObsidianGlassTokens.AccentCyan : ObsidianGlassTokens.AccentEmerald);
                }
            }
        }

        // Sync 10-second Logout progress bar next to Movement bar
        if (s.IsLoggingOut && s.LogoutDurationMs > 0)
        {
            if (!_logoutActive || s.LogoutReadyAtEpochMs != _lastLogoutReadyAtEpochMs)
            {
                _lastLogoutReadyAtEpochMs = s.LogoutReadyAtEpochMs;
                long nowEpochMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                long remainingMs = Math.Clamp(s.LogoutReadyAtEpochMs - nowEpochMs, 0L, s.LogoutDurationMs);
                _logoutDurationSec = s.LogoutDurationMs / 1000.0;
                _logoutElapsedSec = Math.Max(0.0, (s.LogoutDurationMs - remainingMs) / 1000.0);
                _logoutActive = true;
                if (_logoutBar is not null)
                {
                    _logoutBar.SetProgress((float)Math.Clamp(_logoutElapsedSec / _logoutDurationSec, 0.0, 1.0), "", animateTrail: false);
                }
                if (_logoutTimeLabel is not null)
                {
                    _logoutTimeLabel.Text = $"{remainingMs / 1000.0:0.0}s";
                }
            }
            if (_logoutCol is not null) _logoutCol.Visible = true;
            if (_moveSpacer is not null) _moveSpacer.SizeFlagsStretchRatio = MovementWithLogoutSpacerRatio;
        }
        else
        {
            _logoutActive = false;
            _lastLogoutReadyAtEpochMs = 0L;
            if (_logoutCol is not null) _logoutCol.Visible = false;
            if (_moveSpacer is not null) _moveSpacer.SizeFlagsStretchRatio = MovementBarSpacerRatio;
        }

        _levelBadge.Text = $"Lvl {s.Level}";
        _nameLabel.Text = s.Name;
        _subLabel.Text = $"{s.RaceName} {s.ClassName} • {s.Title} • {s.AlignmentName}";

        // Status Badge
        if (s.IsUnconscious)
        {
            _statusBadge.Text = "UNCONSCIOUS";
            _statusBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentRose);
        }
        else if (s.InCombat)
        {
            _statusBadge.Text = $"⚔ {s.CombatTargetName}";
            _statusBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        }
        else if (s.IsLoggingOut)
        {
            _statusBadge.Text = "Kneeling (Exiting)";
            _statusBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        }
        else if (s.IsResting)
        {
            _statusBadge.Text = "Resting";
            _statusBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentEmerald);
        }
        else if (s.IsMeditating)
        {
            _statusBadge.Text = "Meditating";
            _statusBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        }
        else if (s.IsSneaking)
        {
            _statusBadge.Text = "Sneaking";
            _statusBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentViolet);
        }
        else
        {
            _statusBadge.Text = "Ready";
            _statusBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentEmerald);
        }

        // Glossy 3-Stop Liquid HP Bar
        float hpRatio = s.MaxHp > 0 ? (float)s.CurrentHp / s.MaxHp : 0f;
        _hpBar.SetGradient(ObsidianGlassTokens.HpGradientForRatio(hpRatio));
        _hpBar.SetProgress(hpRatio, $"HP  {s.CurrentHp} / {s.MaxHp}", animateTrail: true);

        // Glossy 3-Stop Liquid Mana / Kai Bar
        string resLabel = string.IsNullOrEmpty(s.ResourceLabel) ? "MA" : s.ResourceLabel;
        if (s.MaxMana > 0)
        {
            float maRatio = (float)s.CurrentMana / s.MaxMana;
            _manaBar.SetProgress(maRatio, $"{resLabel}  {s.CurrentMana} / {s.MaxMana}", animateTrail: false);
        }
        else
        {
            _manaBar.SetProgress(0f, "MA  0 / 0 (Non-Caster)", animateTrail: false);
        }

        // Glossy 3-Stop Liquid XP Bar with live XP/hr rate
        _lastNextLevelExperience = s.NextLevelExperience;
        _xpRateTracker.RecordXp(s.Experience, s.NextLevelExperience);
        RefreshXpBarDisplay();

        // Compact recessed stat pills
        _wealthValueLabel.Text = ItemComparisonFormatter.FormatCurrency(s.TotalCopper);
        int encumPct = s.MaxEncumbrance > 0 ? (int)MathF.Round((float)s.Encumbrance / s.MaxEncumbrance * 100f) : 0;
        string encumTier = ResolveEncumbranceTier(encumPct, s.EncumbranceTier);
        string tierHex = EncumbranceTierColorHex(encumTier);
        _encumValueLabel.Text = $"[center][color=#0891b2]{encumPct}%[/color] [color={tierHex}]{encumTier}[/color][/center]";
        _livesValueLabel.Text = s.Lives.ToString();

        // Status Effects
        RenderStatusEffects(s.ActiveBuffs);
    }

    public static string ResolveEncumbranceTier(int encumPct, string? serverTier = null)
    {
        if (!string.IsNullOrWhiteSpace(serverTier)) return serverTier;
        if (encumPct < 15) return "None";
        if (encumPct < 33) return "Light";
        if (encumPct < 67) return "Medium";
        return "Heavy";
    }

    public static string EncumbranceTierColorHex(string tier) => tier.Trim().ToLowerInvariant() switch
    {
        "none" => "#e6edf7",   // White
        "light" => "#34d399",  // Green
        "medium" => "#fbbf24", // Yellow
        _ => "#f43f5e",        // Red (Heavy)
    };

    private void RebuildPillsOrder()
    {
        if (_pillsRow is null || _pillsById.Count == 0) return;
        foreach (Node child in _pillsRow.GetChildren())
        {
            _pillsRow.RemoveChild(child);
        }
        foreach (string id in _pillOrder)
        {
            if (_pillsById.TryGetValue(id, out var pill))
            {
                _pillsRow.AddChild(pill);
            }
        }
    }

    private void OnPillReordered(string draggedId, string targetId)
    {
        int fromIdx = _pillOrder.IndexOf(draggedId);
        int toIdx = _pillOrder.IndexOf(targetId);
        if (fromIdx < 0 || toIdx < 0 || fromIdx == toIdx) return;

        _pillOrder.RemoveAt(fromIdx);
        _pillOrder.Insert(toIdx, draggedId);
        RebuildPillsOrder();
        PillOrderChanged?.Invoke(new List<string>(_pillOrder));
    }

    private DraggableStatPill CreateStatPill(
        string pillId,
        string caption,
        string initialValue,
        Color valueColor,
        float stretchRatio,
        out Label valLbl)
    {
        var pill = new DraggableStatPill(pillId, caption, _theme, stretchRatio);
        pill.PillDroppedOnMe += OnPillReordered;

        var box = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        box.AddThemeConstantOverride("separation", 1);
        pill.AddChild(box);

        var capLbl = new Label
        {
            Text = caption,
            HorizontalAlignment = HorizontalAlignment.Center,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        capLbl.AddThemeFontSizeOverride("font_size", 8);
        capLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        box.AddChild(capLbl);

        valLbl = new Label
        {
            Text = initialValue,
            HorizontalAlignment = HorizontalAlignment.Center,
            ClipText = true,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        valLbl.AddThemeFontSizeOverride("font_size", 11);
        valLbl.AddThemeColorOverride("font_color", valueColor);
        box.AddChild(valLbl);

        return pill;
    }

    private DraggableStatPill CreateEncumPill(float stretchRatio, out RichTextLabel valLbl)
    {
        var pill = new DraggableStatPill("encum", "ENCUM", _theme, stretchRatio);
        pill.PillDroppedOnMe += OnPillReordered;

        var box = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        box.AddThemeConstantOverride("separation", 1);
        pill.AddChild(box);

        var capLbl = new Label
        {
            Text = "ENCUM",
            HorizontalAlignment = HorizontalAlignment.Center,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        capLbl.AddThemeFontSizeOverride("font_size", 8);
        capLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        box.AddChild(capLbl);

        valLbl = new RichTextLabel
        {
            BbcodeEnabled = true,
            FitContent = true,
            ScrollActive = false,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            Text = "[center][color=#0891b2]0%[/color] [color=#e6edf7]None[/color][/center]",
            MouseFilter = MouseFilterEnum.Ignore,
        };
        valLbl.AddThemeFontSizeOverride("normal_font_size", 10);
        box.AddChild(valLbl);

        return pill;
    }

    private DraggableStatPill CreateBagPill()
    {
        var pill = new DraggableStatPill("bag", "BAG", _theme, stretchRatio: 0f)
        {
            CustomMinimumSize = new Vector2(44, 40),
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
            TooltipText = "Open Inventory & Equipment (Drag to reorder)",
            MouseDefaultCursorShape = CursorShape.PointingHand,
        };
        pill.PillDroppedOnMe += OnPillReordered;
        pill.Clicked += () => InventoryToggleRequested?.Invoke();

        var center = new CenterContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        pill.AddChild(center);

        var bagTex = _art?.TryGet(ArtCategory.Items, ItemArtResolver.ShiningBagAssetKey);
        if (bagTex is not null)
        {
            center.AddChild(new TextureRect
            {
                Texture = bagTex,
                CustomMinimumSize = new Vector2(28, 28),
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                MouseFilter = MouseFilterEnum.Ignore,
            });
        }
        else
        {
            var lbl = new Label
            {
                Text = "BAG",
                HorizontalAlignment = HorizontalAlignment.Center,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            lbl.AddThemeFontSizeOverride("font_size", 10);
            lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
            center.AddChild(lbl);
        }

        return pill;
    }

    private DraggableStatPill CreateStatsPill()
    {
        var pill = new DraggableStatPill("stats", "STATS", _theme, stretchRatio: 0f)
        {
            CustomMinimumSize = new Vector2(44, 40),
            SizeFlagsHorizontal = SizeFlags.ShrinkCenter,
            TooltipText = "Open Character Stats & Abilities (Drag to reorder)",
            MouseDefaultCursorShape = CursorShape.PointingHand,
        };
        pill.PillDroppedOnMe += OnPillReordered;
        pill.Clicked += () => StatsToggleRequested?.Invoke();

        var center = new CenterContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        pill.AddChild(center);

        var statsTex = _art?.TryGet(ArtCategory.Items, ItemArtResolver.StatsIconAssetKey);
        if (statsTex is not null)
        {
            center.AddChild(new TextureRect
            {
                Texture = statsTex,
                CustomMinimumSize = new Vector2(28, 28),
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                MouseFilter = MouseFilterEnum.Ignore,
            });
        }
        else
        {
            var lbl = new Label
            {
                Text = "STAT",
                HorizontalAlignment = HorizontalAlignment.Center,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            lbl.AddThemeFontSizeOverride("font_size", 10);
            lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
            center.AddChild(lbl);
        }

        return pill;
    }

    private partial class DraggableStatPill : PanelContainer
    {
        public event Action<string, string>? PillDroppedOnMe;
        public event Action? Clicked;

        private readonly string _pillId;
        private readonly string _displayTitle;

        public DraggableStatPill(string pillId, string displayTitle, IObsidianGlassTheme theme, float stretchRatio)
        {
            _pillId = pillId;
            _displayTitle = displayTitle;
            if (stretchRatio > 0f)
            {
                SizeFlagsHorizontal = SizeFlags.ExpandFill;
                SizeFlagsStretchRatio = stretchRatio;
            }
            AddThemeStyleboxOverride("panel", theme.CreateInsetCardStyle(focused: false, cornerRadius: 8, padH: 4, padV: 4));
            TooltipText = $"{displayTitle} (Drag to reorder)";
        }

        public override void _GuiInput(InputEvent @event)
        {
            if (@event is InputEventMouseButton mb && mb.ButtonIndex == MouseButton.Left && !mb.Pressed)
            {
                Clicked?.Invoke();
            }
        }

        public override Variant _GetDragData(Vector2 atPosition)
        {
            var preview = new Label { Text = _displayTitle };
            preview.AddThemeFontSizeOverride("font_size", 11);
            preview.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
            SetDragPreview(preview);
            return new Godot.Collections.Dictionary { ["stat_pill_id"] = _pillId };
        }

        public override bool _CanDropData(Vector2 atPosition, Variant data)
        {
            if (data.VariantType != Variant.Type.Dictionary) return false;
            var dict = data.AsGodotDictionary();
            return dict.ContainsKey("stat_pill_id") && dict["stat_pill_id"].AsString() != _pillId;
        }

        public override void _DropData(Vector2 atPosition, Variant data)
        {
            if (data.VariantType != Variant.Type.Dictionary) return;
            var dict = data.AsGodotDictionary();
            string sourceId = dict["stat_pill_id"].AsString();
            if (!string.IsNullOrEmpty(sourceId) && sourceId != _pillId)
            {
                PillDroppedOnMe?.Invoke(sourceId, _pillId);
            }
        }
    }

    private void RenderStatusEffects(IEnumerable<ActiveBuffProto> effects)
    {
        foreach (Node child in _statusEffectsList.GetChildren()) child.QueueFree();

        var list = effects.ToList();
        if (list.Count == 0)
        {
            var noneLbl = new Label { Text = "None active" };
            noneLbl.AddThemeFontSizeOverride("font_size", SubFontSizePx);
            noneLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            _statusEffectsList.AddChild(noneLbl);
            return;
        }

        foreach (var fx in list)
        {
            bool isPoison = fx.Category.Equals("poison", StringComparison.OrdinalIgnoreCase);
            bool isStun = fx.Category.Equals("stun", StringComparison.OrdinalIgnoreCase);

            var bgCol = fx.Beneficial
                ? new Color(0.06f, 0.16f, 0.28f, 0.85f)
                : isPoison
                    ? new Color(0.10f, 0.22f, 0.12f, 0.88f)
                    : new Color(0.28f, 0.08f, 0.12f, 0.88f);

            var borderCol = fx.Beneficial
                ? ObsidianGlassTokens.TabActiveBorder
                : isPoison
                    ? new Color(0.204f, 0.827f, 0.600f, 0.72f)
                    : new Color(0.957f, 0.247f, 0.369f, 0.75f);

            var textCol = fx.Beneficial
                ? ObsidianGlassTokens.TextMain
                : isPoison
                    ? new Color(0.75f, 0.98f, 0.82f)
                    : new Color(1.0f, 0.82f, 0.85f);

            var badge = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            badge.AddThemeStyleboxOverride("panel", new StyleBoxFlat
            {
                BgColor = bgCol,
                BorderColor = borderCol,
                BorderWidthLeft = 3,
                BorderWidthTop = 1,
                BorderWidthRight = 1,
                BorderWidthBottom = 1,
                CornerRadiusTopLeft = BadgeCornerRadiusPx,
                CornerRadiusTopRight = BadgeCornerRadiusPx,
                CornerRadiusBottomLeft = BadgeCornerRadiusPx,
                CornerRadiusBottomRight = BadgeCornerRadiusPx,
                ContentMarginLeft = 8,
                ContentMarginRight = 8,
                ContentMarginTop = 4,
                ContentMarginBottom = 4,
            });

            string sourceText = string.IsNullOrWhiteSpace(fx.SourceName) ? "" : $" ({fx.SourceName})";
            string durationText = fx.RemainingSeconds > 0 ? $"  •  {fx.RemainingSeconds}s" : "";
            string icon = fx.Beneficial ? "✦" : isPoison ? "☠" : isStun ? "⚡" : "▼";

            var lbl = new Label
            {
                Text = $"{icon} {fx.Name}{sourceText}{durationText}",
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
            };
            lbl.AddThemeFontSizeOverride("font_size", SubFontSizePx);
            lbl.AddThemeColorOverride("font_color", textCol);
            badge.AddChild(lbl);

            _statusEffectsList.AddChild(badge);
        }
    }

    public override void _ExitTree()
    {
        _theme.ThemeChanged -= ApplyActiveTheme;
    }

    private void ApplyActiveTheme(UiThemePreset _)
    {
        if (!IsInstanceValid(this)) return;
        var p = _theme.ActivePalette;
        if (_nameLabel is not null && IsInstanceValid(_nameLabel))
            _nameLabel.AddThemeColorOverride("font_color", p.TextMain);
        if (_subLabel is not null && IsInstanceValid(_subLabel))
            _subLabel.AddThemeColorOverride("font_color", p.TextDim);
        if (_movementLabel is not null && IsInstanceValid(_movementLabel))
            _movementLabel.AddThemeColorOverride("font_color", p.TextDim);
        if (_hpBar is not null && IsInstanceValid(_hpBar))
            _hpBar.SetGradient(p.HpGradient);
        if (_manaBar is not null && IsInstanceValid(_manaBar))
            _manaBar.SetGradient(p.ManaGradient);
        if (_xpBar is not null && IsInstanceValid(_xpBar))
            _xpBar.SetGradient(p.XpGradient);
    }
}
