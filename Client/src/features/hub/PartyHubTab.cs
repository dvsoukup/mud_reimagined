using Godot;
using MudReimagined.Features.Automation;
using MudReimagined.Features.UI;
using MudReimagined.Protocol;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Per-character "Party" settings tab registered in <see cref="TopLeftMenuHub"/>.
/// Configures tactical formation preference, party combat targeting rules, party buff upkeep
/// with live mana regen sustainability analytics, party healing &amp; critical healing, and
/// auto-join invitation rules.
/// </summary>
public partial class PartyHubTab : VBoxContainer, IHubTab
{
    public const string Id = "party";

    private const int SectionGapPx = 8;
    private const int RowGapPx = 5;

    private readonly IObsidianGlassTheme _theme;

    private PartyAutomationSettings _settings = new();
    private List<SpellSummaryProto> _knownPartyBuffs = new();
    private List<SpellSummaryProto> _knownPartyHeals = new();
    private List<SpellSummaryProto> _knownCurePoisons = new();

    private int _characterLevel = 1;
    private int _manaRegenPerTick;
    private int _livePartySize;
    private bool _isLocalLeader;
    private bool _uiBuilt;
    private bool _suppressUiSync;

    // Formation controls (mutually exclusive radio buttons via ButtonGroup)
    private ButtonGroup _rankRadioGroup = null!;
    private CheckBox _frontRankRadio = null!;
    private CheckBox _midRankRadio = null!;
    private CheckBox _backRankRadio = null!;
    private CheckBox _autoMaintainRankCheck = null!;
    private Button _applyRankNowBtn = null!;

    // Combat controls
    private CheckBox _attackLeaderCheck = null!;
    private CheckBox _attackLastInPartyCheck = null!;
    private CheckBox _attackLastListedCheck = null!;
    private CheckBox _attackDifferentCheck = null!;
    private CheckBox _attackReverseOrderCheck = null!;
    private CheckBox _waitForLeaderCheck = null!;
    private CheckBox _onlyInLeaderRoomCheck = null!;

    // Buffs controls
    private OptionButton _buffSpellOption = null!;
    private Button _addBuffBtn = null!;
    private VBoxContainer _activeBuffsList = null!;
    private SpinBox _partySizePreviewSpin = null!;
    private Label _regenCurrentLabel = null!;
    private Label _regenRequiredLabel = null!;
    private Label _regenStatusLabel = null!;
    private SpinBox _buffMinManaSpin = null!;
    private CheckBox _includeSelfBuffCheck = null!;
    private CheckBox _skipBuffsInCombatCheck = null!;

    // Healing controls
    private CheckBox _autoHealPartyCheck = null!;
    private OptionButton _partyHealSpellOption = null!;
    private SpinBox _partyHealHpSpin = null!;
    private CheckBox _critHealPartyCheck = null!;
    private OptionButton _critHealSpellOption = null!;
    private SpinBox _critHealHpSpin = null!;
    private CheckBox _autoCurePoisonCheck = null!;
    private OptionButton _curePoisonSpellOption = null!;
    private CheckBox _prioritizeLeaderHealCheck = null!;

    // Other / Invites controls
    private CheckBox _autoJoinInviteCheck = null!;
    private CheckBox _allowJoinAnyoneCheck = null!;
    private CheckBox _autoDeclineUnlistedCheck = null!;
    private LineEdit _allowListInput = null!;
    private Button _addAllowListBtn = null!;
    private VBoxContainer _allowListContainer = null!;
    private Label _allowListOverrideHint = null!;
    private CheckBox _announceLowManaCheck = null!;
    private SpinBox _lowManaAnnounceSpin = null!;

    /// <summary>Emitted whenever the user changes any party setting.</summary>
    public event Action<PartyAutomationSettings>? SettingsChanged;

    /// <summary>Emitted when the user triggers an immediate command (e.g. applying preferred rank).</summary>
    public event Action<string>? CommandRequested;

    /// <inheritdoc />
    public string TabId => Id;

    /// <inheritdoc />
    public string DisplayTitle => "Party";

    /// <inheritdoc />
    public string IconGlyph => "⚑";

    /// <inheritdoc />
    public int SortOrder => 25;

    /// <inheritdoc />
    public Control View => this;

    /// <summary>Gets the current live <see cref="PartyAutomationSettings"/>.</summary>
    public PartyAutomationSettings Settings => _settings;

    /// <summary>Parameterless constructor required by Godot.</summary>
    public PartyHubTab() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the Party settings tab with injected Obsidian Glass theme.</summary>
    public PartyHubTab(IObsidianGlassTheme theme)
    {
        _theme = theme;
        Name = "PartyHubTab";
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        SizeFlagsVertical = SizeFlags.ExpandFill;
    }

    public override void _Ready()
    {
        if (_uiBuilt) return;
        _uiBuilt = true;

        AddThemeConstantOverride("separation", 0);

        var scroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        AddChild(scroll);

        var pad = new MarginContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        pad.AddThemeConstantOverride("margin_left", 6);
        pad.AddThemeConstantOverride("margin_right", 10);
        pad.AddThemeConstantOverride("margin_top", 4);
        pad.AddThemeConstantOverride("margin_bottom", 8);
        scroll.AddChild(pad);

        var body = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        body.AddThemeConstantOverride("separation", SectionGapPx);
        pad.AddChild(body);

        BuildFormationSection(body);
        BuildCombatSection(body);
        BuildBuffsSection(body);
        BuildHealingSection(body);
        BuildOtherSection(body);

        RefreshSpellDropdowns();
        SyncUiFromSettings();
    }

    /// <inheritdoc />
    public void OnTabActivated()
    {
        if (_uiBuilt)
        {
            RefreshSpellDropdowns();
            SyncUiFromSettings();
        }
    }

    /// <summary>Loads saved per-character party settings without re-emitting <see cref="SettingsChanged"/>.</summary>
    public void ApplySettings(PartyAutomationSettings? settings)
    {
        _settings = settings?.Clone() ?? new PartyAutomationSettings();
        if (_uiBuilt)
        {
            SyncUiFromSettings();
        }
    }

    /// <summary>Updates level, mana regen tick rate, and castable spell dropdowns from authoritative character state.</summary>
    public void ApplyCharacterState(CharacterStateEvent state)
    {
        _characterLevel = Math.Max(1, state.Level);
        _manaRegenPerTick = Math.Max(0, state.ManaRegenPerTick);

        _knownPartyBuffs = state.KnownSpells
            .Where(PartySpellClassifier.IsPartyBuffSpell)
            .OrderBy(s => s.MinLevel)
            .ThenBy(s => s.Name, StringComparer.OrdinalIgnoreCase)
            .ToList();

        _knownPartyHeals = state.KnownSpells
            .Where(PartySpellClassifier.IsPartyHealSpell)
            .OrderBy(s => s.MinLevel)
            .ThenBy(s => s.ManaCost)
            .ToList();

        _knownCurePoisons = state.KnownSpells
            .Where(PartySpellClassifier.IsPartyCurePoisonSpell)
            .OrderBy(s => s.Name, StringComparer.OrdinalIgnoreCase)
            .ToList();

        if (_uiBuilt)
        {
            RefreshSpellDropdowns();
            RefreshActiveBuffsAndSustainability();
        }
    }

    /// <summary>Updates live party size and leader status from authoritative party state.</summary>
    public void ApplyPartyState(PartyStateEvent? state, string? localPlayerName)
    {
        _livePartySize = state?.Members.Count ?? 0;
        _isLocalLeader = false;
        if (state is not null && !string.IsNullOrWhiteSpace(localPlayerName))
        {
            var self = state.Members.FirstOrDefault(m =>
                string.Equals(m.Name, localPlayerName, StringComparison.OrdinalIgnoreCase));
            _isLocalLeader = self?.IsLeader ?? false;
        }

        if (_uiBuilt)
        {
            if (_livePartySize > 1)
            {
                _suppressUiSync = true;
                _partySizePreviewSpin.Value = Math.Clamp(_livePartySize, 2, 10);
                _suppressUiSync = false;
            }
            UpdateApplyRankButtonState();
            RefreshActiveBuffsAndSustainability();
        }
    }

    // =========================================================================
    // Section Builders
    // =========================================================================

    private void BuildFormationSection(VBoxContainer parent)
    {
        var card = CreateSectionCard(parent, "FORMATION", "Tactical Rank");

        var rankRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        rankRow.AddThemeConstantOverride("separation", 10);
        card.AddChild(rankRow);

        var rankLbl = CreateDimLabel("Preferred Rank:");
        rankRow.AddChild(rankLbl);

        _rankRadioGroup = new ButtonGroup();
        _frontRankRadio = CreateRankRadio("Front", PartyFormationRank.Front, rankRow);
        _midRankRadio = CreateRankRadio("Middle", PartyFormationRank.Mid, rankRow);
        _backRankRadio = CreateRankRadio("Back", PartyFormationRank.Back, rankRow);

        _applyRankNowBtn = new Button { Text = "Apply Now" };
        _applyRankNowBtn.AddThemeFontSizeOverride("font_size", 11);
        _theme.StyleButton(_applyRankNowBtn, primary: false);
        _applyRankNowBtn.Pressed += () =>
        {
            if (_isLocalLeader && _settings.PreferredRank != PartyFormationRank.Front) return;
            string protoRank = PartyRankPositioner.ToProtocolRank(_settings.PreferredRank).ToLowerInvariant();
            CommandRequested?.Invoke($"party rank {protoRank}");
        };
        rankRow.AddChild(_applyRankNowBtn);

        _autoMaintainRankCheck = AddCheckBox(
            card,
            "Auto-set preferred rank when joining or rebalanced in a party",
            v => _settings.AutoMaintainPreferredRank = v);
    }

    private void BuildCombatSection(VBoxContainer parent)
    {
        var card = CreateSectionCard(parent, "COMBAT", "Party Targeting");

        _attackLeaderCheck = AddCheckBox(card, "Attack what party leader attacks", v => _settings.AttackLeaderTarget = v);
        _attackLastInPartyCheck = AddCheckBox(card, "Attack last in party (wait for teammates to engage)", v => _settings.AttackLastInParty = v);
        _attackLastListedCheck = AddCheckBox(card, "Attack last listed enemy", v => _settings.AttackLastListedEnemy = v);
        _attackDifferentCheck = AddCheckBox(card, "Attack different enemy (avoid overlapping party targets)", v => _settings.AttackDifferentEnemy = v);
        _attackReverseOrderCheck = AddCheckBox(card, "Attack in reverse order", v => _settings.AttackInReverseOrder = v);

        card.AddChild(_theme.CreateDivider());

        _waitForLeaderCheck = AddCheckBox(card, "Wait for party leader to engage before attacking", v => _settings.WaitForLeaderToEngage = v);
        _onlyInLeaderRoomCheck = AddCheckBox(card, "Only attack when in the party leader's room", v => _settings.OnlyAttackInLeaderRoom = v);
    }

    private void BuildBuffsSection(VBoxContainer parent)
    {
        var card = CreateSectionCard(parent, "PARTY BUFFS", "Upkeep & Regen Calculator");

        // Dropdown + Add button
        var addRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        addRow.AddThemeConstantOverride("separation", 6);
        card.AddChild(addRow);

        _buffSpellOption = new OptionButton { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _theme.StyleOptionButton(_buffSpellOption);
        addRow.AddChild(_buffSpellOption);

        _addBuffBtn = new Button { Text = "+ Add Buff" };
        _theme.StyleButton(_addBuffBtn, primary: true);
        _addBuffBtn.Pressed += OnAddPartyBuffPressed;
        addRow.AddChild(_addBuffBtn);

        // Configured party buffs list
        _activeBuffsList = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _activeBuffsList.AddThemeConstantOverride("separation", 4);
        card.AddChild(_activeBuffsList);

        // Live mana sustainability readout panel
        var sustainPanel = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        sustainPanel.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 8, padV: 6));
        card.AddChild(sustainPanel);

        var sustainVBox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        sustainVBox.AddThemeConstantOverride("separation", 3);
        sustainPanel.AddChild(sustainVBox);

        var partySizeRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        partySizeRow.AddThemeConstantOverride("separation", 6);
        sustainVBox.AddChild(partySizeRow);

        var sizeLbl = CreateDimLabel("Party Size for Regen Calc:");
        sizeLbl.SizeFlagsHorizontal = SizeFlags.ExpandFill;
        partySizeRow.AddChild(sizeLbl);

        _partySizePreviewSpin = new SpinBox
        {
            MinValue = 2,
            MaxValue = 10,
            Step = 1,
            Suffix = " members",
            CustomMinimumSize = new Vector2(118, 0),
        };
        _partySizePreviewSpin.ValueChanged += val =>
        {
            if (_suppressUiSync) return;
            _settings.PlannedPartySize = (int)val;
            RefreshActiveBuffsAndSustainability();
            NotifySettingsChanged();
        };
        partySizeRow.AddChild(_partySizePreviewSpin);

        _regenCurrentLabel = CreateInfoLabel("Your Regen Rate: 0 MP / 30s tick (Lvl 1)");
        sustainVBox.AddChild(_regenCurrentLabel);

        _regenRequiredLabel = CreateInfoLabel("Required Min Regen: 0.0 MP / 30s tick");
        sustainVBox.AddChild(_regenRequiredLabel);

        _regenStatusLabel = CreateInfoLabel("Add party buffs above to calculate minimum regen tick rate.");
        _regenStatusLabel.AutowrapMode = TextServer.AutowrapMode.WordSmart;
        sustainVBox.AddChild(_regenStatusLabel);

        _buffMinManaSpin = AddPercentSpin(card, "Min Mana % Reserve to Cast Party Buffs", 0, 95,
            v => _settings.BuffMinManaPercent = v);
        _includeSelfBuffCheck = AddCheckBox(card, "Include self in single-target party buff rotation",
            v =>
            {
                _settings.IncludeSelfInPartyBuffs = v;
                RefreshActiveBuffsAndSustainability();
            });
        _skipBuffsInCombatCheck = AddCheckBox(card, "Skip party buffs during active combat (preserves melee auto-combat)",
            v => _settings.SkipBuffsInCombat = v);
    }

    private void BuildHealingSection(VBoxContainer parent)
    {
        var card = CreateSectionCard(parent, "PARTY HEALING", "Standard & Critical");

        _autoHealPartyCheck = AddCheckBox(card, "Heal party with spell", v => _settings.AutoHealPartyEnabled = v);

        _partyHealSpellOption = new OptionButton { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _theme.StyleOptionButton(_partyHealSpellOption);
        _partyHealSpellOption.ItemSelected += idx =>
        {
            if (_suppressUiSync) return;
            _settings.PartyHealSpellName = GetSpellShortNameFromOption(_partyHealSpellOption, (int)idx);
            NotifySettingsChanged();
        };
        AddLabeledRow(card, "Party Heal Spell", _partyHealSpellOption);

        _partyHealHpSpin = AddPercentSpin(card, "Heal Party Member Below HP %", 10, 95,
            v => _settings.PartyHealThresholdPercent = v);

        card.AddChild(_theme.CreateDivider());

        _critHealPartyCheck = AddCheckBox(card, "Critical party heal spell if below % threshold",
            v => _settings.CriticalPartyHealEnabled = v);

        _critHealSpellOption = new OptionButton { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _theme.StyleOptionButton(_critHealSpellOption);
        _critHealSpellOption.ItemSelected += idx =>
        {
            if (_suppressUiSync) return;
            _settings.CriticalPartyHealSpellName = GetSpellShortNameFromOption(_critHealSpellOption, (int)idx);
            NotifySettingsChanged();
        };
        AddLabeledRow(card, "Critical Heal Spell", _critHealSpellOption);

        _critHealHpSpin = AddPercentSpin(card, "Critical Heal Threshold HP %", 5, 80,
            v => _settings.CriticalPartyHealThresholdPercent = v);

        card.AddChild(_theme.CreateDivider());

        _autoCurePoisonCheck = AddCheckBox(card, "Auto-cure poisoned party members",
            v => _settings.AutoCurePartyPoisonEnabled = v);

        _curePoisonSpellOption = new OptionButton { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _theme.StyleOptionButton(_curePoisonSpellOption);
        _curePoisonSpellOption.ItemSelected += idx =>
        {
            if (_suppressUiSync) return;
            _settings.PartyCurePoisonSpellName = GetSpellShortNameFromOption(_curePoisonSpellOption, (int)idx);
            NotifySettingsChanged();
        };
        AddLabeledRow(card, "Cure Poison Spell", _curePoisonSpellOption);

        _prioritizeLeaderHealCheck = AddCheckBox(card, "Prioritize party leader & Front-rank tanks when healing",
            v => _settings.PrioritizeLeaderHealing = v);
    }

    private void BuildOtherSection(VBoxContainer parent)
    {
        var card = CreateSectionCard(parent, "OTHER & INVITES", "Auto-Join & Alerts");

        _autoJoinInviteCheck = AddCheckBox(card, "Join party if invited", v =>
        {
            _settings.AutoJoinOnInvite = v;
            UpdateAllowListVisualState();
        });

        _allowJoinAnyoneCheck = AddCheckBox(card, "Allow joining anyone if invited (overrides allowlist)", v =>
        {
            _settings.AllowJoinAnyone = v;
            UpdateAllowListVisualState();
        });

        _allowListOverrideHint = CreateDimLabel("Allowlist is overridden while 'Allow joining anyone' is checked.");
        _allowListOverrideHint.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        card.AddChild(_allowListOverrideHint);

        // Allow list add row
        var allowRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        allowRow.AddThemeConstantOverride("separation", 6);
        card.AddChild(allowRow);

        _allowListInput = new LineEdit
        {
            PlaceholderText = "Character name to auto-join...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _theme.StyleLineEdit(_allowListInput);
        _allowListInput.TextSubmitted += _ => OnAddAllowListNamePressed();
        allowRow.AddChild(_allowListInput);

        _addAllowListBtn = new Button { Text = "+ Allow" };
        _theme.StyleButton(_addAllowListBtn, primary: false);
        _addAllowListBtn.Pressed += OnAddAllowListNamePressed;
        allowRow.AddChild(_addAllowListBtn);

        _allowListContainer = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _allowListContainer.AddThemeConstantOverride("separation", 3);
        card.AddChild(_allowListContainer);

        _autoDeclineUnlistedCheck = AddCheckBox(card, "Auto-decline invites from players not on allowlist",
            v => _settings.AutoDeclineUnlistedInvites = v);

        card.AddChild(_theme.CreateDivider());

        _announceLowManaCheck = AddCheckBox(card, "Announce low mana warning in party chat",
            v => _settings.AnnounceLowManaInPartyChat = v);
        _lowManaAnnounceSpin = AddPercentSpin(card, "Low Mana Warning Threshold %", 5, 50,
            v => _settings.LowManaAnnounceThresholdPercent = v);
    }

    // =========================================================================
    // Event Handlers & Dynamic Refresh
    // =========================================================================

    private void OnAddPartyBuffPressed()
    {
        if (_buffSpellOption.ItemCount == 0) return;
        int idx = _buffSpellOption.Selected;
        if (idx < 0) return;

        string shortName = GetSpellShortNameFromOption(_buffSpellOption, idx);
        if (string.IsNullOrWhiteSpace(shortName)) return;

        bool alreadyAdded = _settings.PartyBuffSpells.Any(b =>
            string.Equals(b, shortName, StringComparison.OrdinalIgnoreCase));
        if (!alreadyAdded)
        {
            _settings.PartyBuffSpells.Add(shortName);
            RefreshActiveBuffsAndSustainability();
            NotifySettingsChanged();
        }
    }

    private void OnAddAllowListNamePressed()
    {
        string name = _allowListInput.Text.Trim();
        if (string.IsNullOrWhiteSpace(name)) return;

        bool exists = _settings.AutoJoinAllowList.Any(existing =>
            string.Equals(existing, name, StringComparison.OrdinalIgnoreCase));
        if (!exists)
        {
            _settings.AutoJoinAllowList.Add(name);
            RebuildAllowListUi();
            NotifySettingsChanged();
        }
        _allowListInput.Text = string.Empty;
    }

    private void RefreshSpellDropdowns()
    {
        if (!_uiBuilt) return;
        _suppressUiSync = true;
        try
        {
            PopulateSpellOption(_buffSpellOption, _knownPartyBuffs, includeNoneOption: false,
                emptyLabel: "No castable party buff spells known", selectedShortName: null);
            _addBuffBtn.Disabled = _knownPartyBuffs.Count == 0;

            PopulateSpellOption(_partyHealSpellOption, _knownPartyHeals, includeNoneOption: true,
                emptyLabel: "None (no party heal spells known)", selectedShortName: _settings.PartyHealSpellName);
            PopulateSpellOption(_critHealSpellOption, _knownPartyHeals, includeNoneOption: true,
                emptyLabel: "None (no party heal spells known)", selectedShortName: _settings.CriticalPartyHealSpellName);
            PopulateSpellOption(_curePoisonSpellOption, _knownCurePoisons, includeNoneOption: true,
                emptyLabel: "None (no cure poison spells known)", selectedShortName: _settings.PartyCurePoisonSpellName);
        }
        finally
        {
            _suppressUiSync = false;
        }
    }

    private void PopulateSpellOption(
        OptionButton option,
        IReadOnlyList<SpellSummaryProto> spells,
        bool includeNoneOption,
        string emptyLabel,
        string? selectedShortName)
    {
        option.Clear();

        if (spells.Count == 0)
        {
            option.AddItem(emptyLabel, 0);
            option.SetItemMetadata(0, string.Empty);
            option.Selected = 0;
            option.Disabled = true;
            return;
        }

        option.Disabled = false;
        int itemIdx = 0;
        if (includeNoneOption)
        {
            option.AddItem("-- Select Spell --", itemIdx);
            option.SetItemMetadata(itemIdx, string.Empty);
            itemIdx++;
        }

        int selectedIdx = 0;
        foreach (var spell in spells)
        {
            string scopeTag = spell.IsPartyWide ? "Party-Wide" : "Single";
            string durPart = spell.DurationSeconds > 0
                ? $", {PartyBuffSustainabilityCalculator.FormatDuration(spell.DurationSeconds)}"
                : string.Empty;
            string label = $"{spell.Name} ({spell.ShortName}) — {spell.ManaCost} MP{durPart} [{scopeTag}]";
            option.AddItem(label, itemIdx);
            option.SetItemMetadata(itemIdx, spell.ShortName);

            if (!string.IsNullOrWhiteSpace(selectedShortName)
                && string.Equals(spell.ShortName, selectedShortName, StringComparison.OrdinalIgnoreCase))
            {
                selectedIdx = itemIdx;
            }
            itemIdx++;
        }

        option.Selected = selectedIdx;
    }

    private void RefreshActiveBuffsAndSustainability()
    {
        if (!_uiBuilt) return;

        foreach (Node child in _activeBuffsList.GetChildren())
        {
            child.QueueFree();
        }

        int effectivePartySize = _livePartySize > 1
            ? Math.Clamp(_livePartySize, 2, 10)
            : Math.Clamp(_settings.PlannedPartySize, 2, 10);

        var selectedInfos = new List<PartyBuffSpellInfo>();
        foreach (string shortName in _settings.PartyBuffSpells)
        {
            var matched = _knownPartyBuffs.FirstOrDefault(s =>
                string.Equals(s.ShortName, shortName, StringComparison.OrdinalIgnoreCase)
                || string.Equals(s.Name, shortName, StringComparison.OrdinalIgnoreCase));

            if (matched is not null)
            {
                selectedInfos.Add(PartyBuffSpellInfo.FromProto(matched));
            }
            else
            {
                selectedInfos.Add(new PartyBuffSpellInfo(
                    ShortName: shortName,
                    Name: shortName,
                    ManaCost: 5,
                    BaseDurationSeconds: PartyBuffSustainabilityCalculator.FallbackBuffDurationSeconds,
                    IsPartyWide: false,
                    MinLevel: 1));
            }
        }

        var report = PartyBuffSustainabilityCalculator.Evaluate(
            selectedInfos,
            casterLevel: _characterLevel,
            currentRegenPerTick: _manaRegenPerTick,
            partySize: effectivePartySize,
            includeSelf: _settings.IncludeSelfInPartyBuffs);

        if (report.SpellBreakdowns.Count == 0)
        {
            var emptyLbl = CreateDimLabel("No party buffs selected. Pick a spell above and click '+ Add Buff'.");
            _activeBuffsList.AddChild(emptyLbl);
        }
        else
        {
            foreach (var item in report.SpellBreakdowns)
            {
                var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
                row.AddThemeConstantOverride("separation", 6);

                string scopeText = item.IsPartyWide ? "Party-Wide" : $"×{item.TargetsPerCycle}";
                string durText = PartyBuffSustainabilityCalculator.FormatDuration(item.EffectiveDurationSeconds);
                string lvlWarn = item.MeetsLevelRequirement ? string.Empty : " [Lvl!]";
                var lbl = new Label
                {
                    Text = $"{item.Name} ({item.ShortName}) [{scopeText}] — {item.ManaCost} MP, {durText} → {item.ManaPerRegenTick:0.0} MP/tick{lvlWarn}",
                    SizeFlagsHorizontal = SizeFlags.ExpandFill,
                    ClipText = true,
                };
                lbl.AddThemeFontSizeOverride("font_size", 11);
                lbl.AddThemeColorOverride("font_color",
                    item.MeetsLevelRequirement ? ObsidianGlassTokens.TextMain : ObsidianGlassTokens.AccentAmber);
                row.AddChild(lbl);

                string capturedShort = item.ShortName;
                var removeBtn = new Button
                {
                    Text = "✕",
                    CustomMinimumSize = new Vector2(24, 22),
                    TooltipText = $"Remove {item.Name}",
                };
                removeBtn.AddThemeFontSizeOverride("font_size", 10);
                _theme.StyleButton(removeBtn, primary: false);
                removeBtn.Pressed += () =>
                {
                    _settings.PartyBuffSpells.RemoveAll(b =>
                        string.Equals(b, capturedShort, StringComparison.OrdinalIgnoreCase));
                    RefreshActiveBuffsAndSustainability();
                    NotifySettingsChanged();
                };
                row.AddChild(removeBtn);

                _activeBuffsList.AddChild(row);
            }
        }

        string partySource = _livePartySize > 1 ? $"Live party: {effectivePartySize}" : $"Planned: {effectivePartySize}";
        _regenCurrentLabel.Text = $"Your Regen Rate: {report.CurrentRegenPerTick} MP / 30s tick (Lvl {report.CasterLevel}, {partySource})";
        _regenRequiredLabel.Text = report.SpellBreakdowns.Count == 0
            ? "Required Min Regen: 0.0 MP / 30s tick"
            : $"Required Min Regen: {report.ExactRequiredRegenPerTick:0.0} MP/tick (Min Reliable: {report.MinimumReliableRegenPerTick}/tick • {report.TotalManaPerMinute:0.0} MP/min)";

        switch (report.Status)
        {
            case BuffSustainabilityStatus.None:
                _regenStatusLabel.Text = "Add party buffs above to calculate minimum regen tick rate.";
                _regenStatusLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
                break;
            case BuffSustainabilityStatus.Sustainable:
                _regenStatusLabel.Text = $"SUSTAINABLE (+{report.SurplusOrDeficitPerTick:0.0} MP/tick surplus — supports up to {report.MaxSustainablePartySize} members)";
                _regenStatusLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentEmerald);
                break;
            case BuffSustainabilityStatus.Tight:
                _regenStatusLabel.Text = $"TIGHT (+{report.SurplusOrDeficitPerTick:0.0} MP/tick margin — little room for heals/fizzles)";
                _regenStatusLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
                break;
            case BuffSustainabilityStatus.Unsustainable:
                double deficit = Math.Abs(report.SurplusOrDeficitPerTick);
                _regenStatusLabel.Text = $"UNSUSTAINABLE (Need +{deficit:0.0} MP/tick more — current regen sustains max {report.MaxSustainablePartySize} members)";
                _regenStatusLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentRose);
                break;
        }
    }

    private void RebuildAllowListUi()
    {
        if (!_uiBuilt) return;
        foreach (Node child in _allowListContainer.GetChildren())
        {
            child.QueueFree();
        }

        if (_settings.AutoJoinAllowList.Count == 0)
        {
            _allowListContainer.AddChild(CreateDimLabel("Allowlist is empty. Add player names above to auto-accept their invites."));
            return;
        }

        foreach (string allowedName in _settings.AutoJoinAllowList)
        {
            var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            row.AddThemeConstantOverride("separation", 6);

            var lbl = new Label
            {
                Text = $"• {allowedName}",
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
            };
            lbl.AddThemeFontSizeOverride("font_size", 11);
            lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
            row.AddChild(lbl);

            string captured = allowedName;
            var removeBtn = new Button
            {
                Text = "✕",
                CustomMinimumSize = new Vector2(24, 22),
                TooltipText = $"Remove {allowedName} from allowlist",
            };
            removeBtn.AddThemeFontSizeOverride("font_size", 10);
            _theme.StyleButton(removeBtn, primary: false);
            removeBtn.Pressed += () =>
            {
                _settings.AutoJoinAllowList.RemoveAll(n =>
                    string.Equals(n, captured, StringComparison.OrdinalIgnoreCase));
                RebuildAllowListUi();
                NotifySettingsChanged();
            };
            row.AddChild(removeBtn);

            _allowListContainer.AddChild(row);
        }
    }

    private void UpdateAllowListVisualState()
    {
        if (!_uiBuilt) return;
        bool overrideActive = _settings.AllowJoinAnyone;
        _allowListOverrideHint.Visible = overrideActive;
        _allowListInput.Editable = !overrideActive;
        _addAllowListBtn.Disabled = overrideActive;
        _allowListContainer.Modulate = overrideActive ? new Color(1f, 1f, 1f, 0.45f) : Colors.White;
        _autoDeclineUnlistedCheck.Disabled = !_settings.AutoJoinOnInvite || overrideActive;
    }

    private void UpdateApplyRankButtonState()
    {
        if (!_uiBuilt) return;
        bool blockedByLeader = _isLocalLeader && _settings.PreferredRank != PartyFormationRank.Front;
        _applyRankNowBtn.Disabled = blockedByLeader;
        _applyRankNowBtn.TooltipText = blockedByLeader
            ? "Party leader must remain in Front rank."
            : $"Send 'party rank {PartyRankPositioner.ToProtocolRank(_settings.PreferredRank).ToLowerInvariant()}'";
    }

    private void SyncUiFromSettings()
    {
        if (!_uiBuilt) return;
        _suppressUiSync = true;
        try
        {
            _frontRankRadio.ButtonPressed = _settings.PreferredRank == PartyFormationRank.Front;
            _midRankRadio.ButtonPressed = _settings.PreferredRank == PartyFormationRank.Mid;
            _backRankRadio.ButtonPressed = _settings.PreferredRank == PartyFormationRank.Back;
            _autoMaintainRankCheck.ButtonPressed = _settings.AutoMaintainPreferredRank;
            UpdateApplyRankButtonState();

            _attackLeaderCheck.ButtonPressed = _settings.AttackLeaderTarget;
            _attackLastInPartyCheck.ButtonPressed = _settings.AttackLastInParty;
            _attackLastListedCheck.ButtonPressed = _settings.AttackLastListedEnemy;
            _attackDifferentCheck.ButtonPressed = _settings.AttackDifferentEnemy;
            _attackReverseOrderCheck.ButtonPressed = _settings.AttackInReverseOrder;
            _waitForLeaderCheck.ButtonPressed = _settings.WaitForLeaderToEngage;
            _onlyInLeaderRoomCheck.ButtonPressed = _settings.OnlyAttackInLeaderRoom;

            _partySizePreviewSpin.Value = _livePartySize > 1
                ? Math.Clamp(_livePartySize, 2, 10)
                : Math.Clamp(_settings.PlannedPartySize, 2, 10);
            _buffMinManaSpin.Value = _settings.BuffMinManaPercent;
            _includeSelfBuffCheck.ButtonPressed = _settings.IncludeSelfInPartyBuffs;
            _skipBuffsInCombatCheck.ButtonPressed = _settings.SkipBuffsInCombat;

            _autoHealPartyCheck.ButtonPressed = _settings.AutoHealPartyEnabled;
            SelectOptionByShortName(_partyHealSpellOption, _settings.PartyHealSpellName);
            _partyHealHpSpin.Value = _settings.PartyHealThresholdPercent;

            _critHealPartyCheck.ButtonPressed = _settings.CriticalPartyHealEnabled;
            SelectOptionByShortName(_critHealSpellOption, _settings.CriticalPartyHealSpellName);
            _critHealHpSpin.Value = _settings.CriticalPartyHealThresholdPercent;

            _autoCurePoisonCheck.ButtonPressed = _settings.AutoCurePartyPoisonEnabled;
            SelectOptionByShortName(_curePoisonSpellOption, _settings.PartyCurePoisonSpellName);
            _prioritizeLeaderHealCheck.ButtonPressed = _settings.PrioritizeLeaderHealing;

            _autoJoinInviteCheck.ButtonPressed = _settings.AutoJoinOnInvite;
            _allowJoinAnyoneCheck.ButtonPressed = _settings.AllowJoinAnyone;
            _autoDeclineUnlistedCheck.ButtonPressed = _settings.AutoDeclineUnlistedInvites;
            _announceLowManaCheck.ButtonPressed = _settings.AnnounceLowManaInPartyChat;
            _lowManaAnnounceSpin.Value = _settings.LowManaAnnounceThresholdPercent;

            RebuildAllowListUi();
            UpdateAllowListVisualState();
            RefreshActiveBuffsAndSustainability();
        }
        finally
        {
            _suppressUiSync = false;
        }
    }

    private void NotifySettingsChanged()
    {
        SettingsChanged?.Invoke(_settings.Clone());
    }

    // =========================================================================
    // UI Helpers
    // =========================================================================

    private VBoxContainer CreateSectionCard(VBoxContainer parent, string title, string badge)
    {
        var panel = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        panel.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 10, padV: 8));
        parent.AddChild(panel);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", RowGapPx);
        panel.AddChild(vbox);

        var header = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        var titleLbl = new Label
        {
            Text = title,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        titleLbl.AddThemeFontSizeOverride("font_size", 11);
        titleLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        header.AddChild(titleLbl);

        var badgeLbl = new Label { Text = badge };
        badgeLbl.AddThemeFontSizeOverride("font_size", 10);
        badgeLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        header.AddChild(badgeLbl);
        vbox.AddChild(header);

        vbox.AddChild(_theme.CreateDivider());
        return vbox;
    }

    private CheckBox CreateRankRadio(string label, PartyFormationRank rank, HBoxContainer parent)
    {
        var radio = new CheckBox
        {
            Text = label,
            ButtonGroup = _rankRadioGroup,
        };
        radio.AddThemeFontSizeOverride("font_size", 12);
        radio.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        radio.Toggled += pressed =>
        {
            if (_suppressUiSync || !pressed) return;
            _settings.PreferredRank = rank;
            UpdateApplyRankButtonState();
            NotifySettingsChanged();
        };
        parent.AddChild(radio);
        return radio;
    }

    private CheckBox AddCheckBox(VBoxContainer parent, string text, Action<bool> setter)
    {
        var check = new CheckBox { Text = text };
        check.AddThemeFontSizeOverride("font_size", 12);
        check.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        check.Toggled += val =>
        {
            if (_suppressUiSync) return;
            setter(val);
            NotifySettingsChanged();
        };
        parent.AddChild(check);
        return check;
    }

    private SpinBox AddPercentSpin(VBoxContainer parent, string label, int min, int max, Action<int> setter)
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
            NotifySettingsChanged();
        };
        AddLabeledRow(parent, label, spin);
        return spin;
    }

    private static void AddLabeledRow(VBoxContainer parent, string labelText, Control control)
    {
        var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddThemeConstantOverride("separation", RowGapPx);

        var lbl = CreateDimLabel(labelText);
        lbl.SizeFlagsHorizontal = SizeFlags.ExpandFill;
        row.AddChild(lbl);
        row.AddChild(control);
        parent.AddChild(row);
    }

    private static Label CreateDimLabel(string text)
    {
        var lbl = new Label
        {
            Text = text,
            VerticalAlignment = VerticalAlignment.Center,
        };
        lbl.AddThemeFontSizeOverride("font_size", 11);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        return lbl;
    }

    private static Label CreateInfoLabel(string text)
    {
        var lbl = new Label
        {
            Text = text,
            VerticalAlignment = VerticalAlignment.Center,
        };
        lbl.AddThemeFontSizeOverride("font_size", 11);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        return lbl;
    }

    private static string GetSpellShortNameFromOption(OptionButton option, int idx)
    {
        if (idx < 0 || idx >= option.ItemCount) return string.Empty;
        Variant meta = option.GetItemMetadata(idx);
        return meta.VariantType == Variant.Type.String ? meta.AsString() : string.Empty;
    }

    private static void SelectOptionByShortName(OptionButton option, string? shortName)
    {
        if (option.ItemCount == 0) return;
        if (string.IsNullOrWhiteSpace(shortName))
        {
            option.Selected = 0;
            return;
        }

        for (int i = 0; i < option.ItemCount; i++)
        {
            if (string.Equals(GetSpellShortNameFromOption(option, i), shortName, StringComparison.OrdinalIgnoreCase))
            {
                option.Selected = i;
                return;
            }
        }
        option.Selected = 0;
    }
}
