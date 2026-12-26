using System.Globalization;
using Godot;
using MudReimagined.Features.UI;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Currency Hub Tab (F-038.2): displays 6-tier Copper/Silver/Gold/Platinum/Runic/Iridium
/// balance breakdown, an interactive 100:1 converter widget, and bank balance with
/// Deposit / Withdraw command shortcuts.
/// </summary>
public partial class CurrencyHubTab : VBoxContainer, IHubTab
{
    public const string Id = "currency";

    private const int SectionGapPx = 8;
    private const int CardGridColumns = 3;
    private const int TierValueFontSizePx = 15;
    private const int TierLabelFontSizePx = 11;
    private const int HeaderFontSizePx = 12;
    private const double DefaultConvertAmount = 100.0;
    private const double MaxSpinValue = 1_000_000_000.0;

    private static readonly (CurrencyTier Tier, Color Accent)[] TierVisuals =
    {
        (CurrencyTier.Iridium, Color.FromHtml("#38bdf8")),
        (CurrencyTier.Runic, Color.FromHtml("#c084fc")),
        (CurrencyTier.Platinum, Color.FromHtml("#e2e8f0")),
        (CurrencyTier.Gold, Color.FromHtml("#fbbf24")),
        (CurrencyTier.Silver, Color.FromHtml("#94a3b8")),
        (CurrencyTier.Copper, Color.FromHtml("#fb923c")),
    };

    private readonly IObsidianGlassTheme _theme;
    private readonly Dictionary<CurrencyTier, Label> _tierValueLabels = new();

    private Label _totalCopperLabel = null!;
    private Label _bankBalanceLabel = null!;
    private SpinBox _convertAmountSpin = null!;
    private OptionButton _fromTierOption = null!;
    private OptionButton _toTierOption = null!;
    private Label _convertResultLabel = null!;
    private SpinBox _bankAmountSpin = null!;
    private OptionButton _bankTierOption = null!;

    private long _onHandCopper;
    private long _bankCopper;
    private bool _uiBuilt;

    /// <summary>Emitted when the user clicks a bank shortcut (deposit/withdraw/balance).</summary>
    public event Action<string>? CommandRequested;

    /// <inheritdoc />
    public string TabId => Id;

    /// <inheritdoc />
    public string DisplayTitle => "Currency";

    /// <inheritdoc />
    public string IconGlyph => "◈";

    /// <inheritdoc />
    public int SortOrder => 10;

    /// <inheritdoc />
    public Control View => this;

    /// <summary>Parameterless constructor required by Godot.</summary>
    public CurrencyHubTab() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the Currency tab with an injected Obsidian Glass theme.</summary>
    public CurrencyHubTab(IObsidianGlassTheme theme)
    {
        _theme = theme;
        Name = "CurrencyHubTab";
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        SizeFlagsVertical = SizeFlags.ExpandFill;
    }

    public override void _Ready()
    {
        if (_uiBuilt) return;
        _uiBuilt = true;

        AddThemeConstantOverride("separation", SectionGapPx);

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

        var content = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        content.AddThemeConstantOverride("separation", SectionGapPx);
        pad.AddChild(content);

        BuildCarriedBalanceSection(content);
        content.AddChild(_theme.CreateDivider());
        BuildConverterSection(content);
        content.AddChild(_theme.CreateDivider());
        BuildBankSection(content);

        RefreshBalanceDisplay();
        RecalculateConversion();
    }

    /// <inheritdoc />
    public void OnTabActivated()
    {
        if (_uiBuilt)
        {
            RefreshBalanceDisplay();
        }
    }

    /// <summary>Updates the carried wealth display from the authoritative character copper total.</summary>
    public void ApplyCarriedCopper(long totalCopper)
    {
        _onHandCopper = Math.Max(0L, totalCopper);
        if (_uiBuilt)
        {
            RefreshBalanceDisplay();
        }
    }

    /// <summary>Updates the bank balance readout from a copper total.</summary>
    public void ApplyBankCopper(long bankCopper)
    {
        _bankCopper = Math.Max(0L, bankCopper);
        if (_uiBuilt)
        {
            RefreshBalanceDisplay();
        }
    }

    private void BuildCarriedBalanceSection(VBoxContainer parent)
    {
        var header = CreateSectionTitle("CARRIED WEALTH (6-TIER • 100:1)");
        parent.AddChild(header);

        var grid = new GridContainer
        {
            Columns = CardGridColumns,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        grid.AddThemeConstantOverride("h_separation", 6);
        grid.AddThemeConstantOverride("v_separation", 6);
        parent.AddChild(grid);

        foreach (var (tier, accent) in TierVisuals)
        {
            var card = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            card.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 8, padV: 6));

            var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            vbox.AddThemeConstantOverride("separation", 2);
            card.AddChild(vbox);

            var title = new Label { Text = CurrencyLogic.DisplayNameOf(tier).ToUpperInvariant() };
            title.AddThemeFontSizeOverride("font_size", TierLabelFontSizePx);
            title.AddThemeColorOverride("font_color", accent);
            vbox.AddChild(title);

            var value = new Label { Text = "0" };
            value.AddThemeFontSizeOverride("font_size", TierValueFontSizePx);
            value.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
            vbox.AddChild(value);

            _tierValueLabels[tier] = value;
            grid.AddChild(card);
        }

        _totalCopperLabel = new Label { Text = "Total: 0 copper" };
        _totalCopperLabel.AddThemeFontSizeOverride("font_size", TierLabelFontSizePx);
        _totalCopperLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        parent.AddChild(_totalCopperLabel);
    }

    private void BuildConverterSection(VBoxContainer parent)
    {
        parent.AddChild(CreateSectionTitle("100:1 CURRENCY CONVERTER"));

        var card = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        card.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 10, padV: 8));
        parent.AddChild(card);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 6);
        card.AddChild(vbox);

        var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(row);

        _convertAmountSpin = new SpinBox
        {
            MinValue = 0,
            MaxValue = MaxSpinValue,
            Step = 1,
            Value = DefaultConvertAmount,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _convertAmountSpin.ValueChanged += _ => RecalculateConversion();
        row.AddChild(_convertAmountSpin);

        _fromTierOption = CreateTierOption(CurrencyTier.Silver);
        _fromTierOption.ItemSelected += _ => RecalculateConversion();
        row.AddChild(_fromTierOption);

        var arrow = new Label { Text = "→", VerticalAlignment = VerticalAlignment.Center };
        arrow.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        row.AddChild(arrow);

        _toTierOption = CreateTierOption(CurrencyTier.Gold);
        _toTierOption.ItemSelected += _ => RecalculateConversion();
        row.AddChild(_toTierOption);

        _convertResultLabel = new Label { Text = "= 1 Gold" };
        _convertResultLabel.AddThemeFontSizeOverride("font_size", 13);
        _convertResultLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentEmerald);
        vbox.AddChild(_convertResultLabel);
    }

    private void BuildBankSection(VBoxContainer parent)
    {
        parent.AddChild(CreateSectionTitle("BANK VAULT & SHORTCUTS"));

        var card = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        card.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 10, padV: 8));
        parent.AddChild(card);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 6);
        card.AddChild(vbox);

        _bankBalanceLabel = new Label { Text = "Bank Balance: 0c (0 copper)" };
        _bankBalanceLabel.AddThemeFontSizeOverride("font_size", 12);
        _bankBalanceLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        vbox.AddChild(_bankBalanceLabel);

        var inputRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        inputRow.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(inputRow);

        _bankAmountSpin = new SpinBox
        {
            MinValue = 1,
            MaxValue = MaxSpinValue,
            Step = 1,
            Value = 100,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        inputRow.AddChild(_bankAmountSpin);

        _bankTierOption = CreateTierOption(CurrencyTier.Gold);
        inputRow.AddChild(_bankTierOption);

        var btnRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        btnRow.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(btnRow);

        var depositBtn = CreateActionButton("Deposit", primary: true);
        depositBtn.Pressed += () => EmitBankCommand("deposit");
        btnRow.AddChild(depositBtn);

        var withdrawBtn = CreateActionButton("Withdraw");
        withdrawBtn.Pressed += () => EmitBankCommand("withdraw");
        btnRow.AddChild(withdrawBtn);

        var depositAllBtn = CreateActionButton("Deposit All");
        depositAllBtn.Pressed += () => CommandRequested?.Invoke("deposit all");
        btnRow.AddChild(depositAllBtn);

        var balanceBtn = CreateActionButton("Check Vault");
        balanceBtn.Pressed += () => CommandRequested?.Invoke("balance");
        btnRow.AddChild(balanceBtn);
    }

    private void EmitBankCommand(string verb)
    {
        long amount = Math.Max(1L, (long)_bankAmountSpin.Value);
        var tier = (CurrencyTier)_bankTierOption.Selected;
        string token = CurrencyLogic.CommandTokenOf(tier);
        CommandRequested?.Invoke($"{verb} {amount} {token}");
    }

    private void RefreshBalanceDisplay()
    {
        var breakdown = CurrencyLogic.Decompose(_onHandCopper);
        _tierValueLabels[CurrencyTier.Iridium].Text = breakdown.Iridium.ToString("N0", CultureInfo.InvariantCulture);
        _tierValueLabels[CurrencyTier.Runic].Text = breakdown.Runic.ToString("N0", CultureInfo.InvariantCulture);
        _tierValueLabels[CurrencyTier.Platinum].Text = breakdown.Platinum.ToString("N0", CultureInfo.InvariantCulture);
        _tierValueLabels[CurrencyTier.Gold].Text = breakdown.Gold.ToString("N0", CultureInfo.InvariantCulture);
        _tierValueLabels[CurrencyTier.Silver].Text = breakdown.Silver.ToString("N0", CultureInfo.InvariantCulture);
        _tierValueLabels[CurrencyTier.Copper].Text = breakdown.Copper.ToString("N0", CultureInfo.InvariantCulture);

        _totalCopperLabel.Text = $"Total Carried: {CurrencyLogic.FormatCompact(_onHandCopper)} ({_onHandCopper:N0} copper)";
        _bankBalanceLabel.Text = $"Bank Balance: {CurrencyLogic.FormatCompact(_bankCopper)} ({_bankCopper:N0} copper)";
    }

    private void RecalculateConversion()
    {
        decimal amount = (decimal)_convertAmountSpin.Value;
        var fromTier = (CurrencyTier)_fromTierOption.Selected;
        var toTier = (CurrencyTier)_toTierOption.Selected;
        decimal result = CurrencyLogic.Convert(amount, fromTier, toTier);
        _convertResultLabel.Text =
            $"{amount:0.##} {CurrencyLogic.DisplayNameOf(fromTier)} = {result:0.######} {CurrencyLogic.DisplayNameOf(toTier)}";
    }

    private OptionButton CreateTierOption(CurrencyTier defaultTier)
    {
        var option = new OptionButton();
        foreach (CurrencyTier tier in Enum.GetValues<CurrencyTier>())
        {
            option.AddItem(CurrencyLogic.DisplayNameOf(tier), (int)tier);
        }
        option.Selected = (int)defaultTier;
        _theme.StyleOptionButton(option);
        return option;
    }

    private Button CreateActionButton(string text, bool primary = false)
    {
        var btn = new Button
        {
            Text = text,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _theme.StyleButton(btn, primary);
        return btn;
    }

    private static Label CreateSectionTitle(string text)
    {
        var label = new Label { Text = text };
        label.AddThemeFontSizeOverride("font_size", HeaderFontSizePx);
        label.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
        return label;
    }
}
