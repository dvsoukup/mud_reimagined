using Godot;
using MudReimagined.Features.UI;
using MudReimagined.Protocol;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Interactive Swing Calculator and Spells/Casting Calculator tab (F-038.4),
/// powered by <see cref="CombatCalculatorLogic"/>.
/// </summary>
public partial class CalculatorsHubTab : VBoxContainer, IHubTab
{
    public const string Id = "calculators";

    private const int SectionGapPx = 8;
    private const int RowGapPx = 6;
    private const int DefaultLevel = 10;
    private const int DefaultStatValue = 60;
    private const int DefaultWeaponWeight = 12;
    private const int DefaultWeaponMinDmg = 8;
    private const int DefaultWeaponMaxDmg = 18;
    private const int DefaultManaCost = 14;
    private const int DefaultSpellMinPower = 18;
    private const int DefaultSpellMaxPower = 32;
    private const int DefaultSpellDifficulty = 15;
    private const int DefaultManaPool = 140;

    private readonly IObsidianGlassTheme _theme;

    private Button _swingModeBtn = null!;
    private Button _castingModeBtn = null!;
    private VBoxContainer _swingPane = null!;
    private VBoxContainer _castingPane = null!;

    // Swing inputs
    private SpinBox _swingWeightSpin = null!;
    private SpinBox _swingMinDmgSpin = null!;
    private SpinBox _swingMaxDmgSpin = null!;
    private SpinBox _swingLevelSpin = null!;
    private SpinBox _swingStrSpin = null!;
    private SpinBox _swingAgiSpin = null!;
    private SpinBox _swingEncumSpin = null!;
    private SpinBox _swingTargetAcSpin = null!;
    private Label _swingResultLabel = null!;

    // Casting inputs
    private SpinBox _castIntSpin = null!;
    private SpinBox _castWilSpin = null!;
    private SpinBox _castLevelSpin = null!;
    private SpinBox _castManaCostSpin = null!;
    private SpinBox _castMinPowerSpin = null!;
    private SpinBox _castMaxPowerSpin = null!;
    private SpinBox _castDifficultySpin = null!;
    private SpinBox _castCurrentManaSpin = null!;
    private SpinBox _castRegenSpin = null!;
    private Label _castResultLabel = null!;

    private CharacterStateEvent? _lastCharacterState;
    private bool _uiBuilt;

    /// <inheritdoc />
    public string TabId => Id;

    /// <inheritdoc />
    public string DisplayTitle => "Calculators";

    /// <inheritdoc />
    public string IconGlyph => "⚔";

    /// <inheritdoc />
    public int SortOrder => 30;

    /// <inheritdoc />
    public Control View => this;

    /// <summary>Parameterless constructor required by Godot.</summary>
    public CalculatorsHubTab() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the Calculators tab with injected Obsidian Glass theme.</summary>
    public CalculatorsHubTab(IObsidianGlassTheme theme)
    {
        _theme = theme;
        Name = "CalculatorsHubTab";
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        SizeFlagsVertical = SizeFlags.ExpandFill;
    }

    public override void _Ready()
    {
        if (_uiBuilt) return;
        _uiBuilt = true;

        AddThemeConstantOverride("separation", SectionGapPx);

        var modeRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        modeRow.AddThemeConstantOverride("separation", RowGapPx);
        AddChild(modeRow);

        _swingModeBtn = new Button { Text = "Swing Calculator", SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _swingModeBtn.Pressed += () => ShowMode(isSwing: true);
        modeRow.AddChild(_swingModeBtn);

        _castingModeBtn = new Button { Text = "Casting Calculator", SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _castingModeBtn.Pressed += () => ShowMode(isSwing: false);
        modeRow.AddChild(_castingModeBtn);

        var syncBtn = new Button { Text = "Sync Stats" };
        _theme.StyleButton(syncBtn, primary: false);
        syncBtn.Pressed += SyncFromLastCharacter;
        modeRow.AddChild(syncBtn);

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

        var host = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        host.AddThemeConstantOverride("separation", SectionGapPx);
        pad.AddChild(host);

        BuildSwingPane(host);
        BuildCastingPane(host);

        ShowMode(isSwing: true);
        RecalculateSwing();
        RecalculateCasting();
    }

    /// <inheritdoc />
    public void OnTabActivated()
    {
        if (_uiBuilt)
        {
            RecalculateSwing();
            RecalculateCasting();
        }
    }

    /// <summary>Stores the latest character state for one-click stat syncing.</summary>
    public void ApplyCharacterState(CharacterStateEvent state)
    {
        bool firstSync = _lastCharacterState is null;
        _lastCharacterState = state;
        if (firstSync && _uiBuilt)
        {
            SyncFromLastCharacter();
        }
    }

    private void SyncFromLastCharacter()
    {
        if (_lastCharacterState is null || !_uiBuilt) return;

        var c = _lastCharacterState;
        double encumPct = c.MaxEncumbrance > 0 ? Math.Round((c.Encumbrance * 100.0) / c.MaxEncumbrance, 1) : 0.0;

        _swingLevelSpin.Value = Math.Max(1, c.Level);
        _swingStrSpin.Value = c.Strength;
        _swingAgiSpin.Value = c.Agility;
        _swingEncumSpin.Value = encumPct;

        _castLevelSpin.Value = Math.Max(1, c.Level);
        _castIntSpin.Value = c.Intellect;
        _castWilSpin.Value = c.Willpower;
        _castCurrentManaSpin.Value = Math.Max(1, c.MaxMana);

        RecalculateSwing();
        RecalculateCasting();
    }

    private void ShowMode(bool isSwing)
    {
        _swingPane.Visible = isSwing;
        _castingPane.Visible = !isSwing;
        _theme.StyleButton(_swingModeBtn, primary: isSwing);
        _theme.StyleButton(_castingModeBtn, primary: !isSwing);
    }

    private void BuildSwingPane(VBoxContainer parent)
    {
        _swingPane = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _swingPane.AddThemeConstantOverride("separation", RowGapPx);
        parent.AddChild(_swingPane);

        var grid = new GridContainer { Columns = 2, SizeFlagsHorizontal = SizeFlags.ExpandFill };
        grid.AddThemeConstantOverride("h_separation", 8);
        grid.AddThemeConstantOverride("v_separation", 6);
        _swingPane.AddChild(grid);

        _swingWeightSpin = AddLabeledSpin(grid, "Weapon Weight", 0, 200, DefaultWeaponWeight, RecalculateSwing);
        _swingLevelSpin = AddLabeledSpin(grid, "Character Level", 1, 200, DefaultLevel, RecalculateSwing);
        _swingMinDmgSpin = AddLabeledSpin(grid, "Weapon Min Dmg", 0, 500, DefaultWeaponMinDmg, RecalculateSwing);
        _swingMaxDmgSpin = AddLabeledSpin(grid, "Weapon Max Dmg", 0, 500, DefaultWeaponMaxDmg, RecalculateSwing);
        _swingStrSpin = AddLabeledSpin(grid, "Strength", 1, 250, DefaultStatValue, RecalculateSwing);
        _swingAgiSpin = AddLabeledSpin(grid, "Agility", 1, 250, DefaultStatValue, RecalculateSwing);
        _swingEncumSpin = AddLabeledSpin(grid, "Encumbrance %", 0, 200, 15, RecalculateSwing);
        _swingTargetAcSpin = AddLabeledSpin(grid, "Target AC", 0, 200, 10, RecalculateSwing);

        _swingResultLabel = AddResultCard(_swingPane);
    }

    private void BuildCastingPane(VBoxContainer parent)
    {
        _castingPane = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _castingPane.AddThemeConstantOverride("separation", RowGapPx);
        parent.AddChild(_castingPane);

        var grid = new GridContainer { Columns = 2, SizeFlagsHorizontal = SizeFlags.ExpandFill };
        grid.AddThemeConstantOverride("h_separation", 8);
        grid.AddThemeConstantOverride("v_separation", 6);
        _castingPane.AddChild(grid);

        _castIntSpin = AddLabeledSpin(grid, "Intellect", 1, 250, DefaultStatValue, RecalculateCasting);
        _castWilSpin = AddLabeledSpin(grid, "Willpower", 1, 250, DefaultStatValue, RecalculateCasting);
        _castLevelSpin = AddLabeledSpin(grid, "Character Level", 1, 200, DefaultLevel, RecalculateCasting);
        _castManaCostSpin = AddLabeledSpin(grid, "Base Mana Cost", 1, 500, DefaultManaCost, RecalculateCasting);
        _castMinPowerSpin = AddLabeledSpin(grid, "Spell Min Power", 0, 2000, DefaultSpellMinPower, RecalculateCasting);
        _castMaxPowerSpin = AddLabeledSpin(grid, "Spell Max Power", 0, 2000, DefaultSpellMaxPower, RecalculateCasting);
        _castDifficultySpin = AddLabeledSpin(grid, "Spell Difficulty", 0, 150, DefaultSpellDifficulty, RecalculateCasting);
        _castCurrentManaSpin = AddLabeledSpin(grid, "Mana Pool", 0, 10000, DefaultManaPool, RecalculateCasting);
        _castRegenSpin = AddLabeledSpin(grid, "Mana Regen / Rd", 0, 200, CombatCalculatorLogic.DefaultManaRegenPerRound, RecalculateCasting);

        _castResultLabel = AddResultCard(_castingPane);
    }

    private void RecalculateSwing()
    {
        var input = new SwingCalculationInput(
            WeaponWeight: (int)_swingWeightSpin.Value,
            WeaponMinDamage: (int)_swingMinDmgSpin.Value,
            WeaponMaxDamage: (int)_swingMaxDmgSpin.Value,
            Level: (int)_swingLevelSpin.Value,
            Strength: (int)_swingStrSpin.Value,
            Agility: (int)_swingAgiSpin.Value,
            EncumbrancePercent: _swingEncumSpin.Value,
            TargetArmorClass: (int)_swingTargetAcSpin.Value);

        var result = CombatCalculatorLogic.CalculateSwing(input);
        _swingResultLabel.Text =
            $"Energy / Swing: {result.EnergyPerSwing}  (Budget: {CombatCalculatorLogic.RoundEnergyBudget})\n" +
            $"Swings / 4s Round: {result.SwingsPerRound}\n" +
            $"Estimated Hit Chance: {result.EstimatedHitChancePercent:0.0}%\n" +
            $"Avg Damage / Hit: {result.AverageDamagePerHit:0.00}\n" +
            $"Expected Damage / Round: {result.ExpectedDamagePerRound:0.00}\n" +
            $"Expected DPS: {result.ExpectedDps:0.00}";
    }

    private void RecalculateCasting()
    {
        var input = new CastingCalculationInput(
            Intellect: (int)_castIntSpin.Value,
            Willpower: (int)_castWilSpin.Value,
            Level: (int)_castLevelSpin.Value,
            BaseManaCost: (int)_castManaCostSpin.Value,
            SpellMinPower: (int)_castMinPowerSpin.Value,
            SpellMaxPower: (int)_castMaxPowerSpin.Value,
            SpellDifficulty: (int)_castDifficultySpin.Value,
            CurrentMana: (int)_castCurrentManaSpin.Value,
            MaxMana: (int)_castCurrentManaSpin.Value,
            ManaRegenPerRound: _castRegenSpin.Value);

        var result = CombatCalculatorLogic.CalculateCasting(input);
        string sustainText = result.IsManaSelfSustaining
            ? "Self-Sustaining (Regen ≥ Cost)"
            : $"{result.SustainabilityDurationSeconds:0.0}s continuous ({result.SustainableCastsFromPool} raw casts)";

        _castResultLabel.Text =
            $"Effective Mana Cost: {result.EffectiveManaCost}\n" +
            $"Cast Success: {result.CastSuccessPercent:0.0}%  |  Fizzle: {result.FizzleChancePercent:0.0}%\n" +
            $"Estimated Effect Range: {result.EstimatedMinEffect} – {result.EstimatedMaxEffect}\n" +
            $"Expected Effect / Cast: {result.ExpectedEffectPerCast:0.00}\n" +
            $"Mana Sustainability: {sustainText}";
    }

    private SpinBox AddLabeledSpin(
        GridContainer grid,
        string labelText,
        double min,
        double max,
        double value,
        Action onChanged)
    {
        var box = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        box.AddThemeConstantOverride("separation", 2);

        var lbl = new Label { Text = labelText };
        lbl.AddThemeFontSizeOverride("font_size", 11);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        box.AddChild(lbl);

        var spin = new SpinBox
        {
            MinValue = min,
            MaxValue = max,
            Step = 1,
            Value = value,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        spin.ValueChanged += _ => onChanged();
        box.AddChild(spin);

        grid.AddChild(box);
        return spin;
    }

    private Label AddResultCard(VBoxContainer parent)
    {
        var card = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        card.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: true, padH: 10, padV: 8));
        parent.AddChild(card);

        var resultLabel = new Label
        {
            AutowrapMode = TextServer.AutowrapMode.WordSmart,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        resultLabel.AddThemeFontSizeOverride("font_size", 12);
        resultLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        card.AddChild(resultLabel);
        return resultLabel;
    }
}
