using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Represents a single purchasable item offered by a shop or vendor (F-015).
/// </summary>
public sealed record ShopStockEntry(
    string Name,
    string ItemType,
    long PriceCopper,
    int StockCount = -1,
    string Description = "");

/// <summary>
/// Represents a carried player item that can be sold or appraised at a vendor (F-015).
/// </summary>
public sealed record VendorSellableEntry(
    string Name,
    string ItemType,
    long SellValueCopper,
    bool IsJunk = false);

/// <summary>
/// Obsidian Glass Shop / Vendor panel (F-015) displaying merchant stock with 6-tier 100:1 currency prices,
/// Buy / Sell / Appraise actions, and a prominent "Sell All Junk" QoL button.
/// Emits standard server commands: <c>buy &lt;item&gt;</c>, <c>sell &lt;item&gt;</c>,
/// <c>appraise &lt;item&gt;</c>, and <c>sell all junk</c>.
/// </summary>
public partial class ShopVendorPanel : PanelContainer
{
    /// <summary>Raised when the player triggers a buy, sell, appraise, or sell-all-junk vendor action.</summary>
    public event Action<string>? CommandRequested;

    private const int SectionSeparationPx = 6;
    private const int RowPaddingHPx = 8;
    private const int RowPaddingVPx = 5;
    private const int ItemFontSizePx = 12;
    private const int SubFontSizePx = 10;
    private const int ButtonFontSizePx = 11;
    private const string SellAllJunkCommand = "sell all junk";

    private enum VendorMode
    {
        Buy,
        Sell,
    }

    private readonly IObsidianGlassTheme _theme;
    private readonly List<ShopStockEntry> _stock = new();
    private readonly List<VendorSellableEntry> _sellables = new();

    private string _shopName = "Merchant Shop";
    private long _playerCopper;
    private VendorMode _mode = VendorMode.Buy;

    private Label _shopTitleLabel = null!;
    private Label _purseBadge = null!;
    private Button _buyTabBtn = null!;
    private Button _sellTabBtn = null!;
    private Button _sellAllJunkBtn = null!;
    private VBoxContainer _listContainer = null!;

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public ShopVendorPanel() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the Shop / Vendor panel with injected Obsidian Glass theme service.</summary>
    public ShopVendorPanel(IObsidianGlassTheme theme)
    {
        _theme = theme;
    }

    public override void _Ready()
    {
        var contentHost = _theme.ApplyFloatingPane(
            this,
            accent: ObsidianSpecularAccent.Amber,
            headerHeightPx: ObsidianGlassTokens.PaneHeaderHeightPx + 4);

        var rootVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        rootVBox.AddThemeConstantOverride("separation", SectionSeparationPx);
        contentHost.AddChild(rootVBox);

        var headerRow = _theme.CreatePaneHeader("SHOP & VENDOR", out var badge, "0c", ObsidianSpecularAccent.Amber);
        _purseBadge = badge!;
        _purseBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        rootVBox.AddChild(headerRow);

        var shopMetaRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        shopMetaRow.AddThemeConstantOverride("separation", 6);
        rootVBox.AddChild(shopMetaRow);

        _shopTitleLabel = new Label
        {
            Text = _shopName,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            ClipText = true,
        };
        _shopTitleLabel.AddThemeFontSizeOverride("font_size", ItemFontSizePx + 1);
        _shopTitleLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        shopMetaRow.AddChild(_shopTitleLabel);

        _sellAllJunkBtn = new Button { Text = "Sell All Junk" };
        _sellAllJunkBtn.AddThemeFontSizeOverride("font_size", ButtonFontSizePx);
        _theme.StyleButton(_sellAllJunkBtn, primary: true);
        _sellAllJunkBtn.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        _sellAllJunkBtn.Pressed += () => EmitCommand(SellAllJunkCommand);
        shopMetaRow.AddChild(_sellAllJunkBtn);

        var modeRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        modeRow.AddThemeConstantOverride("separation", 4);
        rootVBox.AddChild(modeRow);

        _buyTabBtn = CreateModeTab("Buy Stock", VendorMode.Buy, modeRow);
        _sellTabBtn = CreateModeTab("Sell Bag", VendorMode.Sell, modeRow);

        var scroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        rootVBox.AddChild(scroll);

        _listContainer = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _listContainer.AddThemeConstantOverride("separation", 4);
        scroll.AddChild(_listContainer);

        UpdateModeStyles();
        RebuildList();
    }

    /// <summary>Populates the merchant's name, stock list, and player's current copper balance.</summary>
    public void SetShopState(string shopName, IEnumerable<ShopStockEntry> stock, long playerTotalCopper)
    {
        _shopName = string.IsNullOrWhiteSpace(shopName) ? "Merchant Shop" : shopName;
        _playerCopper = Math.Max(0L, playerTotalCopper);

        _stock.Clear();
        if (stock is not null)
        {
            _stock.AddRange(stock);
        }

        if (_shopTitleLabel is not null) _shopTitleLabel.Text = _shopName;
        if (_purseBadge is not null) _purseBadge.Text = ItemComparisonFormatter.FormatCurrency(_playerCopper);

        UpdateTabLabels();
        RebuildList();
    }

    /// <summary>Updates the sellable bag items from the character's unequipped inventory.</summary>
    public void SetSellableInventory(IEnumerable<InventoryItemProto> inventory, long? playerTotalCopper = null)
    {
        _sellables.Clear();
        if (inventory is not null)
        {
            foreach (var item in inventory.Where(i => i is not null && !i.Equipped))
            {
                bool isJunk = item.ItemType.Equals("junk", StringComparison.OrdinalIgnoreCase) ||
                              item.ItemType.Equals("trash", StringComparison.OrdinalIgnoreCase) ||
                              item.ItemType.Equals("loot", StringComparison.OrdinalIgnoreCase);
                _sellables.Add(new VendorSellableEntry(item.Name, item.ItemType, SellValueCopper: 0, IsJunk: isJunk));
            }
        }

        if (playerTotalCopper.HasValue)
        {
            _playerCopper = Math.Max(0L, playerTotalCopper.Value);
            if (_purseBadge is not null) _purseBadge.Text = ItemComparisonFormatter.FormatCurrency(_playerCopper);
        }

        UpdateTabLabels();
        if (_mode == VendorMode.Sell)
        {
            RebuildList();
        }
    }

    /// <summary>Updates the sellable bag items with explicit vendor appraisal prices.</summary>
    public void SetSellableEntries(IEnumerable<VendorSellableEntry> entries)
    {
        _sellables.Clear();
        if (entries is not null)
        {
            _sellables.AddRange(entries);
        }

        UpdateTabLabels();
        if (_mode == VendorMode.Sell)
        {
            RebuildList();
        }
    }

    private Button CreateModeTab(string label, VendorMode mode, HBoxContainer parent)
    {
        var btn = new Button
        {
            Text = label,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        btn.AddThemeFontSizeOverride("font_size", ButtonFontSizePx);
        btn.Pressed += () =>
        {
            _mode = mode;
            UpdateModeStyles();
            RebuildList();
        };
        parent.AddChild(btn);
        return btn;
    }

    private void UpdateModeStyles()
    {
        if (_buyTabBtn is null) return;
        _theme.StyleButton(_buyTabBtn, primary: _mode == VendorMode.Buy);
        _theme.StyleButton(_sellTabBtn, primary: _mode == VendorMode.Sell);
    }

    private void UpdateTabLabels()
    {
        if (_buyTabBtn is null) return;
        _buyTabBtn.Text = $"Buy Stock ({_stock.Count})";
        _sellTabBtn.Text = $"Sell Bag ({_sellables.Count})";
    }

    private void RebuildList()
    {
        if (_listContainer is null) return;
        foreach (Node child in _listContainer.GetChildren()) child.QueueFree();

        if (_mode == VendorMode.Buy)
        {
            BuildBuyList();
        }
        else
        {
            BuildSellList();
        }
    }

    private void BuildBuyList()
    {
        if (_stock.Count == 0)
        {
            AddEmptyNotice("This merchant has no wares listed.");
            return;
        }

        foreach (var entry in _stock)
        {
            var card = CreateCardContainer();
            var hbox = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            hbox.AddThemeConstantOverride("separation", 6);
            card.AddChild(hbox);

            var infoCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            infoCol.AddThemeConstantOverride("separation", 1);
            hbox.AddChild(infoCol);

            var nameLbl = new Label { Text = entry.Name, ClipText = true };
            nameLbl.AddThemeFontSizeOverride("font_size", ItemFontSizePx);
            nameLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
            infoCol.AddChild(nameLbl);

            string stockText = entry.StockCount >= 0 ? $" • Qty {entry.StockCount}" : "";
            string priceText = ItemComparisonFormatter.FormatCurrency(entry.PriceCopper);
            var priceLbl = new Label { Text = $"{priceText}{stockText}", ClipText = true };
            priceLbl.AddThemeFontSizeOverride("font_size", SubFontSizePx);
            priceLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
            infoCol.AddChild(priceLbl);

            hbox.AddChild(CreateActionButton("Appraise", primary: false, () => EmitCommand($"appraise {entry.Name}")));
            hbox.AddChild(CreateActionButton("Buy", primary: true, () => EmitCommand($"buy {entry.Name}")));

            _listContainer.AddChild(card);
        }
    }

    private void BuildSellList()
    {
        if (_sellables.Count == 0)
        {
            AddEmptyNotice("No unequipped items available to sell.");
            return;
        }

        foreach (var entry in _sellables)
        {
            var card = CreateCardContainer();
            var hbox = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            hbox.AddThemeConstantOverride("separation", 6);
            card.AddChild(hbox);

            var infoCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            infoCol.AddThemeConstantOverride("separation", 1);
            hbox.AddChild(infoCol);

            string junkTag = entry.IsJunk ? " [Junk]" : "";
            var nameLbl = new Label { Text = $"{entry.Name}{junkTag}", ClipText = true };
            nameLbl.AddThemeFontSizeOverride("font_size", ItemFontSizePx);
            nameLbl.AddThemeColorOverride("font_color", entry.IsJunk
                ? ObsidianGlassTokens.TextDim
                : ObsidianGlassTokens.TextMain);
            infoCol.AddChild(nameLbl);

            string sub = entry.SellValueCopper > 0
                ? ItemComparisonFormatter.FormatCurrency(entry.SellValueCopper)
                : (string.IsNullOrWhiteSpace(entry.ItemType) ? "Carried Item" : entry.ItemType);
            var subLbl = new Label { Text = sub, ClipText = true };
            subLbl.AddThemeFontSizeOverride("font_size", SubFontSizePx);
            subLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
            infoCol.AddChild(subLbl);

            hbox.AddChild(CreateActionButton("Appraise", primary: false, () => EmitCommand($"appraise {entry.Name}")));
            hbox.AddChild(CreateActionButton("Sell", primary: true, () => EmitCommand($"sell {entry.Name}")));

            _listContainer.AddChild(card);
        }
    }

    private PanelContainer CreateCardContainer()
    {
        var card = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        card.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: RowPaddingHPx, padV: RowPaddingVPx));
        return card;
    }

    private Button CreateActionButton(string text, bool primary, Action onPressed)
    {
        var btn = new Button { Text = text };
        btn.AddThemeFontSizeOverride("font_size", ButtonFontSizePx);
        _theme.StyleButton(btn, primary: primary);
        btn.Pressed += onPressed;
        return btn;
    }

    private void AddEmptyNotice(string text)
    {
        var lbl = new Label
        {
            Text = text,
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        lbl.AddThemeFontSizeOverride("font_size", ItemFontSizePx);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        _listContainer.AddChild(lbl);
    }

    private void EmitCommand(string command)
    {
        CommandRequested?.Invoke(command);
    }
}
