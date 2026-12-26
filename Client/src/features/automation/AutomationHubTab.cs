using Godot;
using MudReimagined.Features.Hub;
using MudReimagined.Features.UI;

namespace MudReimagined.Features.Automation;

/// <summary>
/// Full MegaMUD-style Automation Suite configuration tab (F-038.3 &amp; F-037.1):
/// profile selector, master On/Off toggle, and sub-sections for Combat, Spells, Recovery,
/// Loot, and Auto-Looping.
/// </summary>
public partial class AutomationHubTab : VBoxContainer, IHubTab
{
    public const string Id = "automation";

    private const int SectionGapPx = 7;
    private const int RowGapPx = 6;
    private const string SectionCombat = "combat";
    private const string SectionSpells = "spells";
    private const string SectionRecovery = "recovery";
    private const string SectionLoot = "loot";
    private const string SectionLoop = "loop";

    private static readonly string[] AttackCommandOptions =
    {
        "attack",
        "bs",
        "smash",
        "bash",
        "kick",
        "punch",
    };

    private readonly IObsidianGlassTheme _theme;
    private readonly IAutomationProfileStore _profileStore;
    private readonly Dictionary<string, Button> _sectionButtons = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, VBoxContainer> _sectionPanes = new(StringComparer.OrdinalIgnoreCase);

    private AutomationProfile _activeProfile = new();
    private string _activeSection = SectionCombat;
    private bool _uiBuilt;
    private bool _suppressUiSync;

    // Header / Profile controls
    private OptionButton _profileOption = null!;
    private LineEdit _profileNameInput = null!;
    private CheckButton _masterToggle = null!;
    private Label _masterStatusBadge = null!;
    private Label _lastDecisionLabel = null!;

    // Combat controls
    private CheckButton _combatEnabled = null!;
    private OptionButton _attackCmdOption = null!;
    private LineEdit _targetPriorityInput = null!;
    private LineEdit _ignoreTargetInput = null!;
    private SpinBox _fleeHpSpin = null!;
    private LineEdit _fleeDirInput = null!;

    // Spells controls
    private CheckButton _spellsEnabled = null!;
    private CheckButton _autoCombatSpellToggle = null!;
    private LineEdit _combatSpellInput = null!;
    private SpinBox _combatSpellMinManaSpin = null!;
    private CheckButton _autoHealToggle = null!;
    private LineEdit _healSpellInput = null!;
    private SpinBox _healHpSpin = null!;
    private CheckButton _autoCurePoisonToggle = null!;
    private LineEdit _curePoisonSpellInput = null!;
    private LineEdit _requiredBuffsInput = null!;

    // Recovery controls
    private CheckButton _recoveryEnabled = null!;
    private CheckButton _autoRestToggle = null!;
    private SpinBox _restHpSpin = null!;
    private CheckButton _autoMeditateToggle = null!;
    private SpinBox _meditateManaSpin = null!;
    private CheckButton _autoHealthPotionToggle = null!;
    private SpinBox _healthPotionHpSpin = null!;
    private CheckButton _autoManaPotionToggle = null!;
    private SpinBox _manaPotionManaSpin = null!;
    private CheckButton _retreatSafeRoomToggle = null!;
    private LineEdit _safeRoomDirInput = null!;

    // Loot controls
    private CheckButton _lootEnabled = null!;
    private CheckButton _autoCoinsToggle = null!;
    private LineEdit _keepListInput = null!;
    private LineEdit _ignoreLootInput = null!;
    private LineEdit _junkListInput = null!;
    private CheckButton _autoSearchToggle = null!;
    private CheckButton _autoPickLocksToggle = null!;

    // Loop controls
    private CheckButton _loopEnabled = null!;
    private CheckButton _pauseOnDangerToggle = null!;
    private CheckButton _restBetweenRoomsToggle = null!;
    private SpinBox _restUntilHpSpin = null!;
    private SpinBox _restUntilManaSpin = null!;
    private CheckButton _townRunEncumToggle = null!;
    private SpinBox _townRunEncumSpin = null!;
    private LineEdit _loopDirectionsInput = null!;
    private Button _pauseResumeLoopBtn = null!;

    /// <summary>Emitted whenever the active automation profile is edited, toggled, or switched.</summary>
    public event Action<AutomationProfile>? ProfileChanged;

    /// <summary>Emitted when the user triggers an immediate command shortcut (e.g., Sell All Junk).</summary>
    public event Action<string>? CommandRequested;

    /// <inheritdoc />
    public string TabId => Id;

    /// <inheritdoc />
    public string DisplayTitle => "Automation";

    /// <inheritdoc />
    public string IconGlyph => "⚙";

    /// <inheritdoc />
    public int SortOrder => 20;

    /// <inheritdoc />
    public Control View => this;

    /// <summary>Gets the current live <see cref="AutomationProfile"/>.</summary>
    public AutomationProfile ActiveProfile => _activeProfile;

    /// <summary>Parameterless constructor required by Godot.</summary>
    public AutomationHubTab() : this(ObsidianGlassStyleFactory.Default, new InMemoryAutomationProfileStore()) { }

    /// <summary>Creates the Automation configuration tab with injected theme and profile store.</summary>
    public AutomationHubTab(IObsidianGlassTheme theme, IAutomationProfileStore profileStore)
    {
        _theme = theme;
        _profileStore = profileStore;
        Name = "AutomationHubTab";
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        SizeFlagsVertical = SizeFlags.ExpandFill;
        _profileStore.SaveProfile(_activeProfile);
    }

    public override void _Ready()
    {
        if (_uiBuilt) return;
        _uiBuilt = true;

        AddThemeConstantOverride("separation", SectionGapPx);

        BuildProfileAndMasterHeader();
        BuildSectionTabBar();

        var scroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        AddChild(scroll);

        var pad = new MarginContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        pad.AddThemeConstantOverride("margin_left", 8);
        pad.AddThemeConstantOverride("margin_right", 10);
        pad.AddThemeConstantOverride("margin_top", 6);
        pad.AddThemeConstantOverride("margin_bottom", 8);
        scroll.AddChild(pad);

        var body = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        body.AddThemeConstantOverride("separation", SectionGapPx);
        pad.AddChild(body);

        BuildCombatSection(body);
        BuildSpellsSection(body);
        BuildRecoverySection(body);
        BuildLootSection(body);
        BuildLoopSection(body);

        _lastDecisionLabel = new Label
        {
            Text = "Status: Idle (Master toggle OFF)",
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
        };
        _lastDecisionLabel.AddThemeFontSizeOverride("font_size", 11);
        _lastDecisionLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        AddChild(_lastDecisionLabel);

        SyncUiFromProfile();
        ShowSection(SectionCombat);
    }

    /// <inheritdoc />
    public void OnTabActivated()
    {
        if (_uiBuilt)
        {
            SyncUiFromProfile();
        }
    }

    /// <summary>Binds the active character name and loads its saved profiles if present.</summary>
    public void SetCharacterContext(string characterName)
    {
        if (string.IsNullOrWhiteSpace(characterName)) return;
        _activeProfile.CharacterName = characterName.Trim();
        var existing = _profileStore.ListProfiles(_activeProfile.CharacterName);
        if (existing.Count == 0)
        {
            _profileStore.SaveProfile(_activeProfile);
        }
        else
        {
            _activeProfile = existing[0];
        }

        if (_uiBuilt)
        {
            RefreshProfileDropdown();
            SyncUiFromProfile();
        }
    }

    /// <summary>Displays the most recent <see cref="AutomationDecision"/> in the footer status strip.</summary>
    public void ApplyLastDecision(AutomationDecision decision)
    {
        if (!_uiBuilt) return;
        _lastDecisionLabel.Text = decision.HasAction
            ? $"Last Tick [{decision.ActionKind}]: `{decision.Command}` — {decision.Reason}"
            : $"Status: {decision.Reason}";
    }

    private void BuildProfileAndMasterHeader()
    {
        var masterCard = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        masterCard.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: true, padH: 10, padV: 7));
        AddChild(masterCard);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 6);
        masterCard.AddChild(vbox);

        var topRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        topRow.AddThemeConstantOverride("separation", RowGapPx);
        vbox.AddChild(topRow);

        _masterToggle = new CheckButton { Text = "Master Automation" };
        _masterToggle.Toggled += enabled =>
        {
            if (_suppressUiSync) return;
            _activeProfile.MasterEnabled = enabled;
            UpdateMasterBadge();
            NotifyProfileChanged();
        };
        topRow.AddChild(_masterToggle);

        _masterStatusBadge = new Label
        {
            Text = "OFF",
            HorizontalAlignment = HorizontalAlignment.Right,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            VerticalAlignment = VerticalAlignment.Center,
        };
        _masterStatusBadge.AddThemeFontSizeOverride("font_size", 11);
        topRow.AddChild(_masterStatusBadge);

        var profileRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        profileRow.AddThemeConstantOverride("separation", RowGapPx);
        vbox.AddChild(profileRow);

        _profileOption = new OptionButton { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _theme.StyleOptionButton(_profileOption);
        _profileOption.ItemSelected += idx =>
        {
            if (_suppressUiSync) return;
            string selectedName = _profileOption.GetItemText((int)idx);
            var loaded = _profileStore.LoadProfile(_activeProfile.CharacterName, selectedName);
            if (loaded is not null)
            {
                _activeProfile = loaded;
                SyncUiFromProfile();
                NotifyProfileChanged();
            }
        };
        profileRow.AddChild(_profileOption);

        _profileNameInput = new LineEdit
        {
            PlaceholderText = "Profile name",
            Text = _activeProfile.ProfileName,
            CustomMinimumSize = new Vector2(110, 0),
        };
        _theme.StyleLineEdit(_profileNameInput);
        profileRow.AddChild(_profileNameInput);

        var saveBtn = new Button { Text = "Save" };
        _theme.StyleButton(saveBtn, primary: true);
        saveBtn.Pressed += () =>
        {
            string name = _profileNameInput.Text.Trim();
            if (!string.IsNullOrEmpty(name))
            {
                _activeProfile.ProfileName = name;
            }
            _profileStore.SaveProfile(_activeProfile);
            RefreshProfileDropdown();
            NotifyProfileChanged();
        };
        profileRow.AddChild(saveBtn);

        RefreshProfileDropdown();
    }

    private void BuildSectionTabBar()
    {
        var bar = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        bar.AddThemeConstantOverride("separation", 4);
        AddChild(bar);

        (string Key, string Label)[] sections =
        {
            (SectionCombat, "Combat"),
            (SectionSpells, "Spells"),
            (SectionRecovery, "Recovery"),
            (SectionLoot, "Loot"),
            (SectionLoop, "Loop"),
        };

        foreach (var (key, label) in sections)
        {
            var btn = new Button { Text = label, SizeFlagsHorizontal = SizeFlags.ExpandFill };
            string captured = key;
            btn.Pressed += () => ShowSection(captured);
            _sectionButtons[key] = btn;
            bar.AddChild(btn);
        }
    }

    private void BuildCombatSection(VBoxContainer parent)
    {
        var pane = CreateSectionPane(parent, SectionCombat);
        _combatEnabled = AddToggle(pane, "Enable Auto-Combat", v => _activeProfile.Combat.Enabled = v);

        _attackCmdOption = new OptionButton { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        for (int i = 0; i < AttackCommandOptions.Length; i++)
        {
            _attackCmdOption.AddItem(AttackCommandOptions[i], i);
        }
        _theme.StyleOptionButton(_attackCmdOption);
        _attackCmdOption.ItemSelected += idx =>
        {
            if (_suppressUiSync) return;
            _activeProfile.Combat.AttackCommand = AttackCommandOptions[(int)idx];
            NotifyProfileChanged();
        };
        AddLabeledRow(pane, "Attack Command", _attackCmdOption);

        _targetPriorityInput = AddTextField(pane, "Target Priority (comma-separated)", "orc, goblin, wolf",
            text => _activeProfile.Combat.TargetPriorityList = ParseCsv(text));
        _ignoreTargetInput = AddTextField(pane, "Ignore Targets (comma-separated)", "guard, merchant",
            text => _activeProfile.Combat.IgnoreTargetList = ParseCsv(text));
        _fleeHpSpin = AddThresholdSpin(pane, "Flee Below HP %", 1, 95,
            v => _activeProfile.Combat.FleeHpPercent = v);
        _fleeDirInput = AddTextField(pane, "Flee Direction ('random' or n/s/e/w)", "random",
            text => _activeProfile.Combat.FleeDirection = string.IsNullOrWhiteSpace(text) ? "random" : text.Trim());
    }

    private void BuildSpellsSection(VBoxContainer parent)
    {
        var pane = CreateSectionPane(parent, SectionSpells);
        _spellsEnabled = AddToggle(pane, "Enable Auto-Spells & Buff Maintenance", v => _activeProfile.Spells.Enabled = v);
        _autoCombatSpellToggle = AddToggle(pane, "Auto-Cast Combat Spell", v => _activeProfile.Spells.AutoCombatSpellEnabled = v);
        _combatSpellInput = AddTextField(pane, "Combat Spell Short Name", "mmis",
            text => _activeProfile.Spells.CombatSpellName = text.Trim());
        _combatSpellMinManaSpin = AddThresholdSpin(pane, "Combat Spell Min Mana %", 0, 100,
            v => _activeProfile.Spells.CombatSpellMinManaPercent = v);

        _autoHealToggle = AddToggle(pane, "Auto-Heal Below HP %", v => _activeProfile.Spells.AutoHealEnabled = v);
        _healSpellInput = AddTextField(pane, "Heal Spell Short Name", "cure",
            text => _activeProfile.Spells.HealSpellName = text.Trim());
        _healHpSpin = AddThresholdSpin(pane, "Heal Threshold HP %", 5, 95,
            v => _activeProfile.Spells.HealHpPercent = v);

        _autoCurePoisonToggle = AddToggle(pane, "Auto-Cure Poison", v => _activeProfile.Spells.AutoCurePoisonEnabled = v);
        _curePoisonSpellInput = AddTextField(pane, "Cure Poison Spell", "cpoi",
            text => _activeProfile.Spells.CurePoisonSpellName = text.Trim());
        _requiredBuffsInput = AddTextField(pane, "Required Buffs (comma-separated)", "shield, bless, haste",
            text => _activeProfile.Spells.RequiredBuffs = ParseCsv(text));
    }

    private void BuildRecoverySection(VBoxContainer parent)
    {
        var pane = CreateSectionPane(parent, SectionRecovery);
        _recoveryEnabled = AddToggle(pane, "Enable Auto-Recovery", v => _activeProfile.Recovery.Enabled = v);
        _autoRestToggle = AddToggle(pane, "Auto-Rest Below HP %", v => _activeProfile.Recovery.AutoRestEnabled = v);
        _restHpSpin = AddThresholdSpin(pane, "Rest Below HP %", 5, 100,
            v => _activeProfile.Recovery.RestBelowHpPercent = v);

        _autoMeditateToggle = AddToggle(pane, "Auto-Meditate Below Mana %", v => _activeProfile.Recovery.AutoMeditateEnabled = v);
        _meditateManaSpin = AddThresholdSpin(pane, "Meditate Below Mana %", 5, 100,
            v => _activeProfile.Recovery.MeditateBelowManaPercent = v);

        _autoHealthPotionToggle = AddToggle(pane, "Auto-Drink Health Potion", v => _activeProfile.Recovery.AutoDrinkHealthPotionEnabled = v);
        _healthPotionHpSpin = AddThresholdSpin(pane, "Drink Health Potion HP %", 5, 95,
            v => _activeProfile.Recovery.DrinkHealthPotionHpPercent = v);

        _autoManaPotionToggle = AddToggle(pane, "Auto-Drink Mana Potion", v => _activeProfile.Recovery.AutoDrinkManaPotionEnabled = v);
        _manaPotionManaSpin = AddThresholdSpin(pane, "Drink Mana Potion Mana %", 5, 95,
            v => _activeProfile.Recovery.DrinkManaPotionManaPercent = v);

        _retreatSafeRoomToggle = AddToggle(pane, "Retreat to Safe Room on Danger", v => _activeProfile.Recovery.RetreatToSafeRoomOnDanger = v);
        _safeRoomDirInput = AddTextField(pane, "Safe Room Direction", "out",
            text => _activeProfile.Recovery.SafeRoomDirection = text.Trim());
    }

    private void BuildLootSection(VBoxContainer parent)
    {
        var pane = CreateSectionPane(parent, SectionLoot);
        _lootEnabled = AddToggle(pane, "Enable Auto-Loot & Room Utility", v => _activeProfile.Loot.Enabled = v);
        _autoCoinsToggle = AddToggle(pane, "Auto-Get Coins", v => _activeProfile.Loot.AutoGetCoins = v);
        _keepListInput = AddTextField(pane, "Keep List (comma-separated)", "ruby, runic, sword",
            text => _activeProfile.Loot.KeepList = ParseCsv(text));
        _ignoreLootInput = AddTextField(pane, "Ignore List (comma-separated)", "rock, pebble",
            text => _activeProfile.Loot.IgnoreList = ParseCsv(text));
        _junkListInput = AddTextField(pane, "Junk List (for Sell All Junk)", "rusty dagger, torn cloak",
            text => _activeProfile.Loot.JunkList = ParseCsv(text));
        _autoSearchToggle = AddToggle(pane, "Auto-Search Hidden Exits", v => _activeProfile.Loot.AutoSearchEnabled = v);
        _autoPickLocksToggle = AddToggle(pane, "Auto-Pick Locked Doors", v => _activeProfile.Loot.AutoPickLocksEnabled = v);

        var sellJunkBtn = new Button { Text = "Sell All Junk (In Shop)" };
        _theme.StyleButton(sellJunkBtn, primary: false);
        sellJunkBtn.Pressed += () => CommandRequested?.Invoke("sell junk");
        pane.AddChild(sellJunkBtn);
    }

    private void BuildLoopSection(VBoxContainer parent)
    {
        var pane = CreateSectionPane(parent, SectionLoop);
        _loopEnabled = AddToggle(pane, "Enable Integrated Auto-Looping", v => _activeProfile.Loop.Enabled = v);
        _pauseOnDangerToggle = AddToggle(pane, "Pause Loop on Danger", v => _activeProfile.Loop.PauseOnDanger = v);
        _restBetweenRoomsToggle = AddToggle(pane, "Rest Between Rooms", v => _activeProfile.Loop.RestBetweenRooms = v);
        _restUntilHpSpin = AddThresholdSpin(pane, "Resume Loop at HP %", 10, 100,
            v => _activeProfile.Loop.RestUntilHpPercent = v);
        _restUntilManaSpin = AddThresholdSpin(pane, "Resume Loop at Mana %", 10, 100,
            v => _activeProfile.Loop.RestUntilManaPercent = v);

        _townRunEncumToggle = AddToggle(pane, "Town-Run on Encumbrance %", v => _activeProfile.Loop.TownRunOnEncumbrance = v);
        _townRunEncumSpin = AddThresholdSpin(pane, "Town-Run Encumbrance %", 20, 100,
            v => _activeProfile.Loop.TownRunEncumbrancePercent = v);
        _loopDirectionsInput = AddTextField(pane, "Loop Route (comma-separated dirs)", "n, e, s, w",
            text => _activeProfile.Loop.LoopDirections = ParseCsv(text));

        _pauseResumeLoopBtn = new Button { Text = "Pause Loop" };
        _theme.StyleButton(_pauseResumeLoopBtn, primary: false);
        _pauseResumeLoopBtn.Pressed += () =>
        {
            _activeProfile.Loop.IsLoopPaused = !_activeProfile.Loop.IsLoopPaused;
            UpdateLoopPauseButton();
            NotifyProfileChanged();
        };
        pane.AddChild(_pauseResumeLoopBtn);
    }

    private VBoxContainer CreateSectionPane(VBoxContainer parent, string sectionKey)
    {
        var pane = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        pane.AddThemeConstantOverride("separation", RowGapPx);
        _sectionPanes[sectionKey] = pane;
        parent.AddChild(pane);
        return pane;
    }

    private void ShowSection(string sectionKey)
    {
        _activeSection = sectionKey;
        foreach (var (key, pane) in _sectionPanes)
        {
            pane.Visible = string.Equals(key, sectionKey, StringComparison.OrdinalIgnoreCase);
        }
        foreach (var (key, btn) in _sectionButtons)
        {
            _theme.StyleButton(btn, primary: string.Equals(key, sectionKey, StringComparison.OrdinalIgnoreCase));
        }
    }

    private void SyncUiFromProfile()
    {
        _suppressUiSync = true;
        try
        {
            _masterToggle.ButtonPressed = _activeProfile.MasterEnabled;
            _profileNameInput.Text = _activeProfile.ProfileName;
            UpdateMasterBadge();

            _combatEnabled.ButtonPressed = _activeProfile.Combat.Enabled;
            int cmdIdx = Array.FindIndex(AttackCommandOptions, c =>
                string.Equals(c, _activeProfile.Combat.AttackCommand, StringComparison.OrdinalIgnoreCase));
            _attackCmdOption.Selected = cmdIdx >= 0 ? cmdIdx : 0;
            _targetPriorityInput.Text = string.Join(", ", _activeProfile.Combat.TargetPriorityList);
            _ignoreTargetInput.Text = string.Join(", ", _activeProfile.Combat.IgnoreTargetList);
            _fleeHpSpin.Value = _activeProfile.Combat.FleeHpPercent;
            _fleeDirInput.Text = _activeProfile.Combat.FleeDirection;

            _spellsEnabled.ButtonPressed = _activeProfile.Spells.Enabled;
            _autoCombatSpellToggle.ButtonPressed = _activeProfile.Spells.AutoCombatSpellEnabled;
            _combatSpellInput.Text = _activeProfile.Spells.CombatSpellName;
            _combatSpellMinManaSpin.Value = _activeProfile.Spells.CombatSpellMinManaPercent;
            _autoHealToggle.ButtonPressed = _activeProfile.Spells.AutoHealEnabled;
            _healSpellInput.Text = _activeProfile.Spells.HealSpellName;
            _healHpSpin.Value = _activeProfile.Spells.HealHpPercent;
            _autoCurePoisonToggle.ButtonPressed = _activeProfile.Spells.AutoCurePoisonEnabled;
            _curePoisonSpellInput.Text = _activeProfile.Spells.CurePoisonSpellName;
            _requiredBuffsInput.Text = string.Join(", ", _activeProfile.Spells.RequiredBuffs);

            _recoveryEnabled.ButtonPressed = _activeProfile.Recovery.Enabled;
            _autoRestToggle.ButtonPressed = _activeProfile.Recovery.AutoRestEnabled;
            _restHpSpin.Value = _activeProfile.Recovery.RestBelowHpPercent;
            _autoMeditateToggle.ButtonPressed = _activeProfile.Recovery.AutoMeditateEnabled;
            _meditateManaSpin.Value = _activeProfile.Recovery.MeditateBelowManaPercent;
            _autoHealthPotionToggle.ButtonPressed = _activeProfile.Recovery.AutoDrinkHealthPotionEnabled;
            _healthPotionHpSpin.Value = _activeProfile.Recovery.DrinkHealthPotionHpPercent;
            _autoManaPotionToggle.ButtonPressed = _activeProfile.Recovery.AutoDrinkManaPotionEnabled;
            _manaPotionManaSpin.Value = _activeProfile.Recovery.DrinkManaPotionManaPercent;
            _retreatSafeRoomToggle.ButtonPressed = _activeProfile.Recovery.RetreatToSafeRoomOnDanger;
            _safeRoomDirInput.Text = _activeProfile.Recovery.SafeRoomDirection;

            _lootEnabled.ButtonPressed = _activeProfile.Loot.Enabled;
            _autoCoinsToggle.ButtonPressed = _activeProfile.Loot.AutoGetCoins;
            _keepListInput.Text = string.Join(", ", _activeProfile.Loot.KeepList);
            _ignoreLootInput.Text = string.Join(", ", _activeProfile.Loot.IgnoreList);
            _junkListInput.Text = string.Join(", ", _activeProfile.Loot.JunkList);
            _autoSearchToggle.ButtonPressed = _activeProfile.Loot.AutoSearchEnabled;
            _autoPickLocksToggle.ButtonPressed = _activeProfile.Loot.AutoPickLocksEnabled;

            _loopEnabled.ButtonPressed = _activeProfile.Loop.Enabled;
            _pauseOnDangerToggle.ButtonPressed = _activeProfile.Loop.PauseOnDanger;
            _restBetweenRoomsToggle.ButtonPressed = _activeProfile.Loop.RestBetweenRooms;
            _restUntilHpSpin.Value = _activeProfile.Loop.RestUntilHpPercent;
            _restUntilManaSpin.Value = _activeProfile.Loop.RestUntilManaPercent;
            _townRunEncumToggle.ButtonPressed = _activeProfile.Loop.TownRunOnEncumbrance;
            _townRunEncumSpin.Value = _activeProfile.Loop.TownRunEncumbrancePercent;
            _loopDirectionsInput.Text = string.Join(", ", _activeProfile.Loop.LoopDirections);
            UpdateLoopPauseButton();
        }
        finally
        {
            _suppressUiSync = false;
        }
    }

    private void RefreshProfileDropdown()
    {
        _suppressUiSync = true;
        try
        {
            _profileOption.Clear();
            var profiles = _profileStore.ListProfiles(_activeProfile.CharacterName);
            if (profiles.Count == 0)
            {
                _profileOption.AddItem(_activeProfile.ProfileName, 0);
                _profileOption.Selected = 0;
                return;
            }

            int selectedIndex = 0;
            for (int i = 0; i < profiles.Count; i++)
            {
                _profileOption.AddItem(profiles[i].ProfileName, i);
                if (string.Equals(profiles[i].ProfileName, _activeProfile.ProfileName, StringComparison.OrdinalIgnoreCase))
                {
                    selectedIndex = i;
                }
            }
            _profileOption.Selected = selectedIndex;
        }
        finally
        {
            _suppressUiSync = false;
        }
    }

    private void UpdateMasterBadge()
    {
        _masterStatusBadge.Text = _activeProfile.MasterEnabled ? "ACTIVE" : "OFF";
        _masterStatusBadge.AddThemeColorOverride(
            "font_color",
            _activeProfile.MasterEnabled ? ObsidianGlassTokens.AccentEmerald : ObsidianGlassTokens.AccentRose);
    }

    private void UpdateLoopPauseButton()
    {
        _pauseResumeLoopBtn.Text = _activeProfile.Loop.IsLoopPaused ? "Resume Loop" : "Pause Loop";
    }

    private void NotifyProfileChanged()
    {
        ProfileChanged?.Invoke(_activeProfile);
    }

    private CheckButton AddToggle(VBoxContainer parent, string text, Action<bool> setter)
    {
        var toggle = new CheckButton { Text = text };
        toggle.AddThemeFontSizeOverride("font_size", 12);
        toggle.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        toggle.Toggled += val =>
        {
            if (_suppressUiSync) return;
            setter(val);
            NotifyProfileChanged();
        };
        parent.AddChild(toggle);
        return toggle;
    }

    private LineEdit AddTextField(VBoxContainer parent, string label, string placeholder, Action<string> setter)
    {
        var input = new LineEdit
        {
            PlaceholderText = placeholder,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _theme.StyleLineEdit(input);
        input.TextChanged += txt =>
        {
            if (_suppressUiSync) return;
            setter(txt);
            NotifyProfileChanged();
        };
        AddLabeledRow(parent, label, input);
        return input;
    }

    private SpinBox AddThresholdSpin(VBoxContainer parent, string label, int min, int max, Action<int> setter)
    {
        var spin = new SpinBox
        {
            MinValue = min,
            MaxValue = max,
            Step = 1,
            Suffix = "%",
            CustomMinimumSize = new Vector2(96, 0),
        };
        spin.ValueChanged += val =>
        {
            if (_suppressUiSync) return;
            setter((int)val);
            NotifyProfileChanged();
        };
        AddLabeledRow(parent, label, spin);
        return spin;
    }

    private static void AddLabeledRow(VBoxContainer parent, string labelText, Control control)
    {
        var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddThemeConstantOverride("separation", RowGapPx);

        var lbl = new Label
        {
            Text = labelText,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            VerticalAlignment = VerticalAlignment.Center,
        };
        lbl.AddThemeFontSizeOverride("font_size", 11);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        row.AddChild(lbl);
        row.AddChild(control);
        parent.AddChild(row);
    }

    private static List<string> ParseCsv(string raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return new List<string>();
        return raw.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .Where(s => !string.IsNullOrWhiteSpace(s))
            .ToList();
    }
}
