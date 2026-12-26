using System.Text;
using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Obsidian Glass floating pane providing Inventory, Equipped Body Slots, and Room Ground Item
/// management (F-014.2) with live hover Item Comparison Tooltips (F-014.3).
/// Supports click actions and drag-and-drop between Equipped, Bag, and Ground sections,
/// emitting standard MUD commands (<c>equip</c>, <c>unequip</c>, <c>get</c>, <c>drop</c>, <c>use</c>).
/// </summary>
public partial class InventoryEquipmentPanel : PanelContainer
{
    /// <summary>Raised when the player clicks or drags an item to issue a server command.</summary>
    public event Action<string>? CommandRequested;

    private const int SectionSeparationPx = 6;
    private const int RowPaddingHPx = 8;
    private const int RowPaddingVPx = 5;
    private const int ItemFontSizePx = 12;
    private const int SubFontSizePx = 10;
    private const int ButtonFontSizePx = 11;
    private const int EncumbranceBarHeightPx = 16;
    private const int TooltipMinHeightPx = 56;
    private const float EncumbranceWarningRatio = 0.55f;
    private const float EncumbranceHeavyRatio = 0.80f;

    private const string DragSourceEquipped = "equipped";
    private const string DragSourceBag = "bag";
    private const string DragSourceGround = "ground";

    private static readonly string[] CanonicalBodySlots =
    {
        "head",
        "neck",
        "chest",
        "back",
        "arms",
        "hands",
        "waist",
        "legs",
        "feet",
        ItemComparisonFormatter.SlotFingerLeft,
        ItemComparisonFormatter.SlotFingerRight,
        ItemComparisonFormatter.SlotWristLeft,
        ItemComparisonFormatter.SlotWristRight,
        "main_hand",
        "off_hand",
        "held",
    };

    private enum ActiveTab
    {
        Equipped,
        Bag,
        Ground,
    }

    private readonly IObsidianGlassTheme _theme;
    private readonly List<InventoryItemProto> _inventory = new();
    private readonly List<GroundItemProto> _groundItems = new();
    private long _groundCopper;
    private ActiveTab _activeTab = ActiveTab.Bag;

    private Label _wealthBadge = null!;
    private GlassyVitalBar _encumbranceBar = null!;
    private Button _equippedTabBtn = null!;
    private Button _bagTabBtn = null!;
    private Button _groundTabBtn = null!;
    private VBoxContainer _listContainer = null!;
    private RichTextLabel _comparisonTooltipLabel = null!;

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public InventoryEquipmentPanel() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the Inventory &amp; Equipment panel with injected Obsidian Glass theme service.</summary>
    public InventoryEquipmentPanel(IObsidianGlassTheme theme)
    {
        _theme = theme;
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

        var headerRow = _theme.CreatePaneHeader("INVENTORY & GEAR", out var badge, "0c", ObsidianSpecularAccent.Cyan);
        _wealthBadge = badge!;
        _wealthBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        rootVBox.AddChild(headerRow);

        _encumbranceBar = new GlassyVitalBar
        {
            CustomMinimumSize = new Vector2(0, EncumbranceBarHeightPx),
            EnableDamageTrail = false,
        };
        _encumbranceBar.SetGradient(ObsidianGlassTokens.HpHealPreviewGradient);
        _encumbranceBar.SetProgress(0f, "ENCUM  0 / 0 (0%)", animateTrail: false);
        rootVBox.AddChild(_encumbranceBar);

        var tabsRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        tabsRow.AddThemeConstantOverride("separation", 4);
        rootVBox.AddChild(tabsRow);

        _equippedTabBtn = CreateTabButton("Equipped", ActiveTab.Equipped, tabsRow);
        _bagTabBtn = CreateTabButton("Bag", ActiveTab.Bag, tabsRow);
        _groundTabBtn = CreateTabButton("Ground", ActiveTab.Ground, tabsRow);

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

        rootVBox.AddChild(_theme.CreateDivider());

        var tooltipCard = new PanelContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, TooltipMinHeightPx),
        };
        tooltipCard.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 8, padV: 6));
        rootVBox.AddChild(tooltipCard);

        _comparisonTooltipLabel = new RichTextLabel
        {
            BbcodeEnabled = true,
            FitContent = true,
            ScrollActive = false,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _comparisonTooltipLabel.AddThemeFontSizeOverride("normal_font_size", SubFontSizePx + 1);
        _comparisonTooltipLabel.AddThemeFontSizeOverride("bold_font_size", SubFontSizePx + 1);
        _comparisonTooltipLabel.AddThemeColorOverride("default_color", ObsidianGlassTokens.TextDim);
        ResetComparisonTooltip();
        tooltipCard.AddChild(_comparisonTooltipLabel);

        UpdateTabStyles();
        RebuildList();
    }

    /// <summary>Updates equipped items, carried bag items, encumbrance bar, and 6-tier wealth from server state.</summary>
    public void ApplyCharacterState(CharacterStateEvent state)
    {
        if (state is null) return;

        _inventory.Clear();
        _inventory.AddRange(state.Inventory);

        if (_wealthBadge is not null)
        {
            _wealthBadge.Text = ItemComparisonFormatter.FormatCurrency(state.TotalCopper);
        }

        if (_encumbranceBar is not null)
        {
            float ratio = state.MaxEncumbrance > 0
                ? Mathf.Clamp((float)state.Encumbrance / state.MaxEncumbrance, 0f, 1f)
                : 0f;
            int pct = (int)MathF.Round(ratio * 100f);
            var grad = ratio >= EncumbranceHeavyRatio
                ? ObsidianGlassTokens.HpCriticalGradient
                : ratio >= EncumbranceWarningRatio
                    ? ObsidianGlassTokens.HpWarningGradient
                    : ObsidianGlassTokens.HpHealPreviewGradient;
            _encumbranceBar.SetGradient(grad);
            _encumbranceBar.SetProgress(ratio, $"ENCUM  {state.Encumbrance} / {state.MaxEncumbrance} ({pct}%)", animateTrail: false);
        }

        UpdateTabCounts();
        RebuildList();
    }

    /// <summary>Updates the current room's ground items and loose currency pile.</summary>
    public void ApplyGroundItems(IEnumerable<GroundItemProto> groundItems, long groundCopper = 0)
    {
        _groundItems.Clear();
        if (groundItems is not null)
        {
            _groundItems.AddRange(groundItems);
        }
        _groundCopper = Math.Max(0L, groundCopper);

        UpdateTabCounts();
        if (_activeTab == ActiveTab.Ground)
        {
            RebuildList();
        }
    }

    /// <summary>Handles drop targets across the panel for drag-and-drop equip, unequip, pickup, and drop.</summary>
    public override bool _CanDropData(Vector2 atPosition, Variant data)
    {
        if (data.VariantType != Variant.Type.Dictionary) return false;
        var dict = data.AsGodotDictionary();
        return dict.ContainsKey("source") && dict.ContainsKey("name");
    }

    /// <summary>Executes the appropriate MUD command when a dragged item is dropped onto the active tab.</summary>
    public override void _DropData(Vector2 atPosition, Variant data)
    {
        if (data.VariantType != Variant.Type.Dictionary) return;
        var dict = data.AsGodotDictionary();
        string source = dict["source"].AsString();
        string itemName = dict["name"].AsString();
        if (string.IsNullOrWhiteSpace(itemName)) return;

        switch (_activeTab)
        {
            case ActiveTab.Equipped when source == DragSourceBag:
                EmitCommand($"equip {itemName}");
                break;
            case ActiveTab.Bag when source == DragSourceEquipped:
                EmitCommand($"unequip {itemName}");
                break;
            case ActiveTab.Bag when source == DragSourceGround:
                EmitCommand($"get {itemName}");
                break;
            case ActiveTab.Ground when source == DragSourceBag:
                EmitCommand($"drop {itemName}");
                break;
        }
    }

    private Button CreateTabButton(string label, ActiveTab tab, HBoxContainer parent)
    {
        var btn = new Button
        {
            Text = label,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        btn.AddThemeFontSizeOverride("font_size", ButtonFontSizePx);
        btn.Pressed += () =>
        {
            _activeTab = tab;
            UpdateTabStyles();
            RebuildList();
        };
        parent.AddChild(btn);
        return btn;
    }

    private void UpdateTabStyles()
    {
        if (_equippedTabBtn is null) return;
        _theme.StyleButton(_equippedTabBtn, primary: _activeTab == ActiveTab.Equipped);
        _theme.StyleButton(_bagTabBtn, primary: _activeTab == ActiveTab.Bag);
        _theme.StyleButton(_groundTabBtn, primary: _activeTab == ActiveTab.Ground);
    }

    private void UpdateTabCounts()
    {
        if (_equippedTabBtn is null) return;
        int equippedCount = _inventory.Count(i => i.Equipped);
        int bagCount = _inventory.Count(i => !i.Equipped);
        int groundCount = _groundItems.Count + (_groundCopper > 0 ? 1 : 0);

        _equippedTabBtn.Text = $"Equipped ({equippedCount})";
        _bagTabBtn.Text = $"Bag ({bagCount})";
        _groundTabBtn.Text = $"Ground ({groundCount})";
    }

    private void RebuildList()
    {
        if (_listContainer is null) return;
        foreach (Node child in _listContainer.GetChildren()) child.QueueFree();

        switch (_activeTab)
        {
            case ActiveTab.Equipped:
                BuildEquippedSlotsView();
                break;
            case ActiveTab.Bag:
                BuildBagItemsView();
                break;
            case ActiveTab.Ground:
                BuildGroundItemsView();
                break;
        }
    }

    private void BuildEquippedSlotsView()
    {
        var equippedBySlot = new Dictionary<string, InventoryItemProto>(StringComparer.OrdinalIgnoreCase);
        foreach (var item in _inventory.Where(i => i.Equipped))
        {
            string key = ItemComparisonFormatter.NormalizeSlotKey(item.WornSlot);
            if (!string.IsNullOrEmpty(key) && !equippedBySlot.ContainsKey(key))
            {
                equippedBySlot[key] = item;
            }
        }

        foreach (string slot in CanonicalBodySlots)
        {
            equippedBySlot.TryGetValue(slot, out var item);
            var row = CreateSlotRow(slot, item);
            _listContainer.AddChild(row);
        }
    }

    private void BuildBagItemsView()
    {
        var bagItems = _inventory.Where(i => !i.Equipped).ToList();
        if (bagItems.Count == 0)
        {
            AddEmptyNotice("Your pack is empty.");
            return;
        }

        foreach (var item in bagItems)
        {
            _listContainer.AddChild(CreateBagItemRow(item));
        }
    }

    private void BuildGroundItemsView()
    {
        if (_groundCopper > 0)
        {
            var coinCard = CreateGroundActionRow(
                $"Coins ({ItemComparisonFormatter.FormatCurrency(_groundCopper)})",
                "Currency",
                "get coins",
                "Pick Up",
                DragSourceGround,
                "coins");
            _listContainer.AddChild(coinCard);
        }

        if (_groundItems.Count == 0 && _groundCopper <= 0)
        {
            AddEmptyNotice("Nothing lies on the ground here.");
            return;
        }

        foreach (var item in _groundItems)
        {
            string qtySuffix = item.Quantity > 1 ? $" x{item.Quantity}" : "";
            var row = CreateGroundActionRow(
                $"{item.Name}{qtySuffix}",
                string.IsNullOrWhiteSpace(item.ItemType) ? "Item" : item.ItemType,
                $"get {item.Name}",
                "Get",
                DragSourceGround,
                item.Name);
            _listContainer.AddChild(row);
        }
    }

    private Control CreateSlotRow(string slotKey, InventoryItemProto? equippedItem)
    {
        var row = new DraggableItemRow(
            _theme,
            dragSource: equippedItem is not null ? DragSourceEquipped : "",
            itemName: equippedItem?.Name ?? "");

        var hbox = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        hbox.AddThemeConstantOverride("separation", 6);
        row.AddChild(hbox);

        var slotLbl = new Label
        {
            Text = ItemComparisonFormatter.FormatSlotDisplayName(slotKey),
            CustomMinimumSize = new Vector2(88, 0),
        };
        slotLbl.AddThemeFontSizeOverride("font_size", SubFontSizePx);
        slotLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        hbox.AddChild(slotLbl);

        var itemLbl = new Label
        {
            Text = equippedItem?.Name ?? "— Empty —",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            ClipText = true,
        };
        itemLbl.AddThemeFontSizeOverride("font_size", ItemFontSizePx);
        itemLbl.AddThemeColorOverride("font_color", equippedItem is not null
            ? ObsidianGlassTokens.TextMain
            : ObsidianGlassTokens.TextDim);
        hbox.AddChild(itemLbl);

        if (equippedItem is not null)
        {
            var unequipBtn = CreateActionButton("Unequip", primary: false, () => EmitCommand($"unequip {equippedItem.Name}"));
            hbox.AddChild(unequipBtn);

            row.MouseEntered += () => ShowEquippedItemSummary(equippedItem);
            row.MouseExited += ResetComparisonTooltip;
        }

        return row;
    }

    private Control CreateBagItemRow(InventoryItemProto item)
    {
        var row = new DraggableItemRow(_theme, DragSourceBag, item.Name);

        var hbox = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        hbox.AddThemeConstantOverride("separation", 5);
        row.AddChild(hbox);

        var infoCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        infoCol.AddThemeConstantOverride("separation", 1);
        hbox.AddChild(infoCol);

        var nameLbl = new Label
        {
            Text = item.Name,
            ClipText = true,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        nameLbl.AddThemeFontSizeOverride("font_size", ItemFontSizePx);
        nameLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        infoCol.AddChild(nameLbl);

        string slotName = ItemComparisonFormatter.FormatSlotDisplayName(item.WornSlot);
        var metaLbl = new Label
        {
            Text = $"{slotName} • Wt {item.Weight}" + (item.ArmorClass > 0 ? $" • AC {item.ArmorClass}" : "") +
                   (item.MaxDamage > 0 ? $" • DMG {item.MinDamage}-{item.MaxDamage}" : ""),
            ClipText = true,
        };
        metaLbl.AddThemeFontSizeOverride("font_size", SubFontSizePx);
        metaLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        infoCol.AddChild(metaLbl);

        bool equippable = !string.IsNullOrWhiteSpace(item.WornSlot);
        if (equippable)
        {
            hbox.AddChild(CreateActionButton("Equip", primary: true, () => EmitCommand($"equip {item.Name}")));
        }
        else
        {
            hbox.AddChild(CreateActionButton("Use", primary: true, () => EmitCommand($"use {item.Name}")));
        }

        hbox.AddChild(CreateActionButton("Drop", primary: false, () => EmitCommand($"drop {item.Name}")));

        row.MouseEntered += () => ShowComparisonTooltip(item);
        row.MouseExited += ResetComparisonTooltip;
        return row;
    }

    private Control CreateGroundActionRow(
        string displayName,
        string subText,
        string command,
        string actionLabel,
        string dragSource,
        string dragName)
    {
        var row = new DraggableItemRow(_theme, dragSource, dragName);
        var hbox = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        hbox.AddThemeConstantOverride("separation", 6);
        row.AddChild(hbox);

        var infoCol = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        infoCol.AddThemeConstantOverride("separation", 1);
        hbox.AddChild(infoCol);

        var nameLbl = new Label { Text = displayName, ClipText = true };
        nameLbl.AddThemeFontSizeOverride("font_size", ItemFontSizePx);
        nameLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        infoCol.AddChild(nameLbl);

        var typeLbl = new Label { Text = subText };
        typeLbl.AddThemeFontSizeOverride("font_size", SubFontSizePx);
        typeLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        infoCol.AddChild(typeLbl);

        hbox.AddChild(CreateActionButton(actionLabel, primary: true, () => EmitCommand(command)));
        return row;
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

    private void ShowComparisonTooltip(InventoryItemProto candidate)
    {
        if (_comparisonTooltipLabel is null) return;
        var results = ItemComparisonFormatter.CompareAgainstEquipped(candidate, _inventory);
        var sb = new StringBuilder();
        for (int i = 0; i < results.Count; i++)
        {
            sb.Append(ItemComparisonFormatter.FormatComparisonBbcode(results[i]));
            if (i < results.Count - 1) sb.Append('\n');
        }
        _comparisonTooltipLabel.Text = sb.ToString();
    }

    private void ShowEquippedItemSummary(InventoryItemProto item)
    {
        if (_comparisonTooltipLabel is null) return;
        string slot = ItemComparisonFormatter.FormatSlotDisplayName(item.WornSlot);
        _comparisonTooltipLabel.Text =
            $"[color={ObsidianGlassTokens.TextMainHex}][b]{MudColorPalette.EscapeBbcode(item.Name)}[/b][/color] " +
            $"[color={ObsidianGlassTokens.TextDimHex}](Equipped • {MudColorPalette.EscapeBbcode(slot)})[/color]\n" +
            $"[color={ObsidianGlassTokens.AccentCyanHex}]AC {item.ArmorClass}  •  DR {item.DamageResist}  •  DMG {item.MinDamage}-{item.MaxDamage}  •  Wt {item.Weight}[/color]";
    }

    private void ResetComparisonTooltip()
    {
        if (_comparisonTooltipLabel is null) return;
        _comparisonTooltipLabel.Text =
            $"[color={ObsidianGlassTokens.TextDimHex}]Hover any bag item to compare stats against your equipped gear.[/color]";
    }

    private void EmitCommand(string command)
    {
        CommandRequested?.Invoke(command);
    }

    private partial class DraggableItemRow : PanelContainer
    {
        private readonly string _dragSource;
        private readonly string _itemName;

        public DraggableItemRow(IObsidianGlassTheme theme, string dragSource, string itemName)
        {
            _dragSource = dragSource;
            _itemName = itemName;
            SizeFlagsHorizontal = SizeFlags.ExpandFill;
            AddThemeStyleboxOverride("panel", theme.CreateInsetCardStyle(focused: false, padH: RowPaddingHPx, padV: RowPaddingVPx));
        }

        public override Variant _GetDragData(Vector2 atPosition)
        {
            if (string.IsNullOrEmpty(_dragSource) || string.IsNullOrEmpty(_itemName))
            {
                return default;
            }

            var preview = new Label { Text = _itemName };
            preview.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentCyan);
            SetDragPreview(preview);

            return new Godot.Collections.Dictionary
            {
                ["source"] = _dragSource,
                ["name"] = _itemName,
            };
        }
    }
}
