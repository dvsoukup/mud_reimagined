using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Full-featured "Developer Tools" panel hosting categorized Teleport, live searchable Item Picker
/// (add any catalog item to inventory or room ground), Character/Spells/World/Sysop command menus,
/// and an inline parameterized Sysop command runner.
/// </summary>
public partial class DeveloperToolsBar : PanelContainer
{
    public event Action<string>? TeleportRequested;
    public event Action<string>? JumpOrSearchRequested;
    public event Action<string>? CommandRequested;
    public event Action<AlmanacSearchRequest>? AlmanacSearchRequested;

    private const int BarHeightPx = 38;
    private const int BarCornerRadiusPx = 12;
    private const int ItemPickerPageSize = 15;

    private readonly IObsidianGlassTheme _theme;
    private readonly List<MenuButton> _menuButtons = new();

    private LineEdit _quickJumpInput = null!;

    // Inline Sysop Command Runner (for parameterized sysop commands)
    private PanelContainer _commandBarPanel = null!;
    private Label _commandBarHint = null!;
    private LineEdit _commandBarInput = null!;

    // Live Searchable Item Picker (under Items menu)
    private PanelContainer _itemPickerPanel = null!;
    private LineEdit _itemSearchInput = null!;
    private OptionButton _itemTypeFilter = null!;
    private SpinBox _itemQtySpin = null!;
    private Label _itemSummaryLabel = null!;
    private VBoxContainer _itemResultsList = null!;
    private Button _itemPrevBtn = null!;
    private Button _itemNextBtn = null!;
    private Label _itemPageLabel = null!;
    private int _itemPage = 1;
    private int _itemTotalPages = 1;
    private bool _itemPickerLoadedOnce;
    private bool _itemSearchPending;
    private double _itemSearchDebounceSec;
    private const double ItemSearchDebounceDelaySec = 0.12;
    private string _localPlayerName = string.Empty;

    public bool HasInputFocus =>
        (_quickJumpInput is not null && _quickJumpInput.HasFocus()) ||
        (_commandBarInput is not null && _commandBarInput.HasFocus()) ||
        (_itemSearchInput is not null && _itemSearchInput.HasFocus()) ||
        (_itemQtySpin is not null && _itemQtySpin.GetLineEdit().HasFocus());

    public bool IsAnyMenuPopupVisible => _menuButtons.Any(b => IsInstanceValid(b) && b.GetPopup().Visible);

    public void ReleaseInputFocus()
    {
        _quickJumpInput?.ReleaseFocus();
        _commandBarInput?.ReleaseFocus();
        _itemSearchInput?.ReleaseFocus();
        _itemQtySpin?.GetLineEdit().ReleaseFocus();
    }

    public void SetLocalPlayerName(string playerName)
    {
        _localPlayerName = playerName?.Trim() ?? string.Empty;
    }

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public DeveloperToolsBar() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the Developer Tools bar with injected Obsidian Glass theme service.</summary>
    public DeveloperToolsBar(IObsidianGlassTheme theme)
    {
        _theme = theme;
    }

    private sealed record TeleportEntry(string Label, string RoomId);
    private sealed record TeleportCategory(string Name, TeleportEntry[] Entries);

    private static readonly TeleportCategory[] TeleportCategories =
    {
        new("Towns & Cities", new TeleportEntry[]
        {
            new("Silvermere Town Square (Sewer Grate)", "1/224"),
            new("Silvermere East Gate (Outside Wall)", "1/1382"),
            new("Silvermere Inner Bailey (Gatehouse)", "1/1381"),
            new("Silvermere Town Gates (Inside Wall)", "1/1"),
            new("Newhaven Village", "1/2140"),
            new("Shadowmere Town Gates", "5/2"),
            new("Shadowmere Inner Bailey", "5/1"),
            new("Rhudaur Town Centre", "2/2523"),
            new("Rhudaur, Massive Doors", "2/2519"),
            new("Bank of Albion", "14/1"),
        }),
        new("Forests & Roads", new TeleportEntry[]
        {
            new("Darkwood Forest Entry", "1/1396"),
            new("Darkwood Fork", "1/1404"),
            new("Deep Darkwood Forest", "1/109"),
            new("Main Road", "1/1385"),
            new("Blue Tower", "1/2327"),
            new("Dirt Path (Map 17)", "17/1"),
        }),
        new("Mountains & Storm Mountain", new TeleportEntry[]
        {
            new("Storm Mountain Intersection", "16/838"),
            new("Storm Mountain Climb (Up Trail)", "16/847"),
            new("Storm Mountain Ridge (Down / Up)", "16/848"),
            new("Storm Mountain Upper Ascent", "16/849"),
            new("Storm Mountain Upper Ledge (Down)", "16/850"),
            new("Mountain Stair", "2/1"),
            new("Lofty Plateau", "1/141"),
        }),
        new("Scorching Desert", new TeleportEntry[]
        {
            new("Scorching Desert, Outside Village", "12/1"),
            new("Dusty Village", "12/2"),
            new("Deep Scorching Desert", "12/1047"),
        }),
        new("Frozen Tundra", new TeleportEntry[]
        {
            new("Frozen Cavern (Map 10)", "10/35"),
            new("Frozen Tundra Passage", "10/161"),
        }),
        new("Rivers, Bridges & Sea", new TeleportEntry[]
        {
            new("Silvermere Docks", "1/27"),
            new("The Silver River", "1/288"),
            new("River Bridge", "1/177"),
            new("Island Beach Landing", "1/1815"),
            new("Lagoon Reef (Ocean)", "16/570"),
        }),
        new("Swamps & Jungles", new TeleportEntry[]
        {
            new("Tasloi Jungle Village", "16/1"),
            new("Ironwood Mossy Ravine", "3/88"),
            new("Murky Swamp Depths", "1/2170"),
        }),
        new("Dungeons, Caves & Ruins", new TeleportEntry[]
        {
            new("Silvermere Sewers (Town Square Junction)", "1/766"),
            new("Slimy Sewers", "9/1"),
            new("Temple Entrance", "13/1"),
            new("Smoking Volcanic Crater", "6/1"),
            new("Dragon's Teeth Crater Edge", "2/645"),
            new("Black Cave", "8/1"),
            new("Graveyard Entry", "1/816"),
            new("Graveyard Crypt", "1/1377"),
            new("Crimson Planar Chamber", "11/1"),
        }),
    };

    private static readonly int[] LevelPresets = { 1, 5, 10, 15, 20, 30, 50, 75, 100 };

    private static readonly string[] PlayableRaces =
    {
        "Human", "Elf", "Half-Elf", "Orc", "Ogre", "Night-Elf",
        "Gnome", "Dwarf", "Gaunt-One", "Nekojin", "Half-Orc",
    };

    private static readonly string[] PlayableClasses =
    {
        "Warrior", "Mage", "Priest", "Thief", "Ranger",
        "Paladin", "Mystic", "Bard", "Druid",
    };

    private static readonly (string Key, string Label)[] ItemFilterTypes =
    {
        ("", "All Types"),
        ("Weapon", "Weapons"),
        ("Armor", "Armor"),
        ("Shield", "Shields"),
        ("Edged", "Edged"),
        ("Potion", "Potions"),
        ("Scroll", "Scrolls"),
        ("Key", "Keys"),
        ("Light", "Light"),
        ("Container", "Containers"),
        ("Food", "Food"),
        ("Drink", "Drink"),
        ("Ammunition", "Ammo"),
    };

    public override void _Ready()
    {
        CustomMinimumSize = new Vector2(0, BarHeightPx);
        SizeFlagsHorizontal = SizeFlags.ExpandFill;

        var contentHost = _theme.ApplyFloatingPane(
            this,
            accent: ObsidianSpecularAccent.Amber,
            headerHeightPx: 0f,
            contentMarginH: 10,
            contentMarginV: 6,
            cornerRadius: BarCornerRadiusPx);

        var rootVbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        rootVbox.AddThemeConstantOverride("separation", 8);
        contentHost.AddChild(rootVbox);

        // Top menu strip
        var row = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        row.AddThemeConstantOverride("separation", 6);
        rootVbox.AddChild(row);

        // 1. Teleport Menu
        row.AddChild(BuildTeleportMenu());

        // 2. Items Menu (includes Browse & Add Any Item picker!)
        row.AddChild(BuildItemsMenu());

        // 3. Character Menu (Set Level, Race, Class, Heal, Invis, God Self)
        row.AddChild(BuildCharacterMenu());

        // 4. Spells Menu
        row.AddChild(BuildSpellsMenu());

        // 5. World & Mobs Menu
        row.AddChild(BuildWorldMenu());

        // 6. Sysop & Moderation Menu
        row.AddChild(BuildSysopMenu());

        var spacer = new Control { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddChild(spacer);

        _quickJumpInput = new LineEdit
        {
            PlaceholderText = "Room ID (16/847) or search...",
            CustomMinimumSize = new Vector2(185, 26),
        };
        _quickJumpInput.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleLineEdit(_quickJumpInput);
        _quickJumpInput.TextSubmitted += OnQuickJumpSubmitted;
        row.AddChild(_quickJumpInput);

        var goBtn = new Button { Text = "Go", CustomMinimumSize = new Vector2(38, 26) };
        goBtn.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleButton(goBtn, primary: true);
        goBtn.Pressed += () => OnQuickJumpSubmitted(_quickJumpInput.Text);
        row.AddChild(goBtn);

        // Expandable inline Sysop Command Bar (hidden until a parameterized command is selected)
        BuildCommandBar(rootVbox);

        // Expandable Live Searchable Item Picker (hidden until opened from Items menu)
        BuildItemPickerPanel(rootVbox);
    }

    public override void _Process(double delta)
    {
        if (!_itemSearchPending) return;
        _itemSearchDebounceSec -= delta;
        if (_itemSearchDebounceSec <= 0.0)
        {
            _itemSearchPending = false;
            RequestItemSearch(resetPage: true);
        }
    }

    private void ScheduleItemSearch()
    {
        _itemSearchPending = true;
        _itemSearchDebounceSec = ItemSearchDebounceDelaySec;
    }

    // =========================================================================
    // Menus
    // =========================================================================

    private MenuButton BuildTeleportMenu()
    {
        var btn = CreateMenuButton("Teleport ▾");
        var rootPopup = btn.GetPopup();

        for (int c = 0; c < TeleportCategories.Length; c++)
        {
            var cat = TeleportCategories[c];
            var sub = new PopupMenu { Name = $"TeleportCat_{c}" };
            for (int i = 0; i < cat.Entries.Length; i++)
            {
                var entry = cat.Entries[i];
                sub.AddItem($"{entry.Label}  [{entry.RoomId}]", i);
            }

            var capturedEntries = cat.Entries;
            sub.IdPressed += id =>
            {
                int idx = (int)id;
                if (idx >= 0 && idx < capturedEntries.Length)
                {
                    TeleportRequested?.Invoke(capturedEntries[idx].RoomId);
                }
            };

            rootPopup.AddChild(sub);
            rootPopup.AddSubmenuNodeItem(cat.Name, sub, c);
        }

        rootPopup.AddSeparator();
        rootPopup.AddItem("Sysop Goto (Location / Player)...", 100);
        rootPopup.AddItem("Teleport Player to Room...", 101);
        rootPopup.AddItem("Summon Player Here...", 102);
        rootPopup.AddItem("Where (Find Player / Mob)...", 103);
        rootPopup.AddItem("Local ASCII Map (sys map)", 104);

        rootPopup.IdPressed += id =>
        {
            switch (id)
            {
                case 100: OpenCommandBar("sys goto ", "Enter roomId, location (NEWHAVEN/SILVERMERE/BANK...), or player name:"); break;
                case 101: OpenCommandBar("sys teleport ", "Format: sys teleport <player> <roomId|location>"); break;
                case 102: OpenCommandBar("sys summon ", "Enter online player name to summon:"); break;
                case 103: OpenCommandBar("sys where ", "Enter player or monster name to locate:"); break;
                case 104: ExecuteSysopCommand("sys map"); break;
            }
        };

        return btn;
    }

    private MenuButton BuildItemsMenu()
    {
        var btn = CreateMenuButton("Items ▾");
        var popup = btn.GetPopup();
        popup.AddItem("Browse & Add Any Item...", 0);
        popup.AddSeparator();
        popup.AddItem("Give Item to Self (ID / Name)...", 1);
        popup.AddItem("Give Item to Player...", 2);
        popup.AddItem("Create Item on Room Ground...", 3);
        popup.AddItem("Destroy Carried Item (sys destroyitm)...", 4);
        popup.AddSeparator();
        popup.AddItem("List Catalog Items (sys list items)", 5);

        popup.IdPressed += id =>
        {
            switch (id)
            {
                case 0: ToggleItemPicker(); break;
                case 1: OpenCommandBar("sys giveitem ", "Format: sys giveitem <itemId|name> [qty]"); break;
                case 2: OpenCommandBar("sys giveitem ", "Format: sys giveitem <player> <itemId|name> [qty]"); break;
                case 3: OpenCommandBar("sys createitem ", "Format: sys createitem <itemId|name> room"); break;
                case 4: OpenCommandBar("sys destroyitm ", "Enter carried/equipped item ID or name to destroy:"); break;
                case 5: ExecuteSysopCommand("sys list items"); break;
            }
        };
        return btn;
    }

    private MenuButton BuildCharacterMenu()
    {
        var btn = CreateMenuButton("Character ▾");
        var popup = btn.GetPopup();

        // Set Level submenu
        var levelSub = new PopupMenu { Name = "SetLevelSub" };
        for (int i = 0; i < LevelPresets.Length; i++)
        {
            levelSub.AddItem($"Level {LevelPresets[i]}", i);
        }
        levelSub.AddSeparator();
        levelSub.AddItem("Custom Level...", 100);
        levelSub.IdPressed += id =>
        {
            if (id == 100)
            {
                OpenCommandBar("sys setlevel ", "Format: sys setlevel [player] <1..100>");
            }
            else if (id >= 0 && id < LevelPresets.Length)
            {
                ExecuteSysopCommand($"sys setlevel {LevelPresets[id]}");
            }
        };
        popup.AddChild(levelSub);
        popup.AddSubmenuNodeItem("Set Level", levelSub, 0);

        // Set Race submenu
        var raceSub = new PopupMenu { Name = "SetRaceSub" };
        for (int i = 0; i < PlayableRaces.Length; i++)
        {
            raceSub.AddItem(PlayableRaces[i], i);
        }
        raceSub.AddSeparator();
        raceSub.AddItem("Custom Race...", 100);
        raceSub.IdPressed += id =>
        {
            if (id == 100)
            {
                OpenCommandBar("sys setrace ", "Format: sys setrace [player] <raceName|id>");
            }
            else if (id >= 0 && id < PlayableRaces.Length)
            {
                ExecuteSysopCommand($"sys setrace {PlayableRaces[id]}");
            }
        };
        popup.AddChild(raceSub);
        popup.AddSubmenuNodeItem("Set Race", raceSub, 1);

        // Set Class submenu
        var classSub = new PopupMenu { Name = "SetClassSub" };
        for (int i = 0; i < PlayableClasses.Length; i++)
        {
            classSub.AddItem(PlayableClasses[i], i);
        }
        classSub.AddSeparator();
        classSub.AddItem("Custom Class...", 100);
        classSub.IdPressed += id =>
        {
            if (id == 100)
            {
                OpenCommandBar("sys setclass ", "Format: sys setclass [player] <className|id>");
            }
            else if (id >= 0 && id < PlayableClasses.Length)
            {
                ExecuteSysopCommand($"sys setclass {PlayableClasses[id]}");
            }
        };
        popup.AddChild(classSub);
        popup.AddSubmenuNodeItem("Set Class", classSub, 2);

        // Invisibility submenu
        var invisSub = new PopupMenu { Name = "InvisSub" };
        invisSub.AddItem("Full Invisible (Hidden + No Aggro)", 0);
        invisSub.AddItem("No-Aggro Shield (Visible, Mobs Ignore)", 1);
        invisSub.AddItem("Normal Visibility (OFF)", 2);
        invisSub.AddItem("Check Invisibility Status", 3);
        invisSub.IdPressed += id =>
        {
            switch (id)
            {
                case 0: ExecuteSysopCommand("sys invis full"); break;
                case 1: ExecuteSysopCommand("sys invis noaggro"); break;
                case 2: ExecuteSysopCommand("sys invis off"); break;
                case 3: ExecuteSysopCommand("sys invis"); break;
            }
        };
        popup.AddChild(invisSub);
        popup.AddSubmenuNodeItem("Invisibility", invisSub, 3);

        // God Self Shortcuts submenu
        var godSub = new PopupMenu { Name = "GodSelfSub" };
        godSub.AddItem("Add 100 Gold", 0);
        godSub.AddItem("Add 1,000 Gold", 1);
        godSub.AddItem("Add 1,000 XP", 2);
        godSub.AddItem("Add 10,000 XP", 3);
        godSub.AddItem("Add +1 Life", 4);
        godSub.AddSeparator();
        godSub.AddItem("Alignment: Saint", 5);
        godSub.AddItem("Alignment: Good", 6);
        godSub.AddItem("Alignment: Neutral", 7);
        godSub.AddItem("Alignment: Lawful", 8);
        godSub.AddItem("Alignment: Unlawful", 9);
        godSub.AddSeparator();
        godSub.AddItem("Retrain Character Points", 10);
        godSub.IdPressed += id =>
        {
            switch (id)
            {
                case 0: ExecuteSysopCommand("sys god self addcurrency 100 gold"); break;
                case 1: ExecuteSysopCommand("sys god self addcurrency 1000 gold"); break;
                case 2: ExecuteSysopCommand("sys god self add exp 1000"); break;
                case 3: ExecuteSysopCommand("sys god self add exp 10000"); break;
                case 4: ExecuteSysopCommand("sys god self add life"); break;
                case 5: ExecuteSysopCommand("sys god self saint"); break;
                case 6: ExecuteSysopCommand("sys god self good"); break;
                case 7: ExecuteSysopCommand("sys god self neutral"); break;
                case 8: ExecuteSysopCommand("sys god self lawful"); break;
                case 9: ExecuteSysopCommand("sys god self unlawful"); break;
                case 10: ExecuteSysopCommand("sys god self retrain"); break;
            }
        };
        popup.AddChild(godSub);
        popup.AddSubmenuNodeItem("Quick Self Buffs / Gold / Align", godSub, 4);

        popup.AddSeparator();
        popup.AddItem("Restore HP & Mana (sys heal)", 10);
        popup.AddItem("Inspect Self (sys inspect)", 11);
        popup.AddItem("Inspect Another Player...", 12);
        popup.AddItem("Set Stat (sys setstat)...", 13);

        popup.IdPressed += id =>
        {
            switch (id)
            {
                case 10: ExecuteSysopCommand("sys heal"); break;
                case 11: ExecuteSysopCommand("sys inspect"); break;
                case 12: OpenCommandBar("sys inspect ", "Enter player name to inspect:"); break;
                case 13: OpenCommandBar("sys setstat ", "Format: sys setstat <player> <level|hp|maxhp|mana|exp|gold|str|int|wil|agi|hlt|chm> <value>"); break;
            }
        };

        return btn;
    }

    private MenuButton BuildSpellsMenu()
    {
        var btn = CreateMenuButton("Spells ▾");
        var popup = btn.GetPopup();
        popup.AddItem("Learn All Class Spells (sys grantspell all)", 0);
        popup.AddItem("Learn ALL Spells (Any School)", 1);
        popup.AddSeparator();
        popup.AddItem("Grant Specific Spell...", 2);
        popup.AddItem("List Catalog Spells (sys list spells)", 3);

        popup.IdPressed += id =>
        {
            switch (id)
            {
                case 0: ExecuteSysopCommand("sys grantspell all"); break;
                case 1: ExecuteSysopCommand("sys grantspell all!"); break;
                case 2: OpenCommandBar("sys grantspell ", "Format: sys grantspell [player] <spellId|spellName|all>"); break;
                case 3: ExecuteSysopCommand("sys list spells"); break;
            }
        };
        return btn;
    }

    private MenuButton BuildWorldMenu()
    {
        var btn = CreateMenuButton("World ▾");
        var popup = btn.GetPopup();

        popup.AddItem("Room Info (sys roominfo)", 0);
        popup.AddItem("Local ASCII Map (sys map)", 1);
        popup.AddSeparator();
        popup.AddItem("Spawn Monster...", 2);
        popup.AddItem("Despawn Monster...", 3);
        popup.AddItem("Slay Monster (Divine Lightning)...", 4);
        popup.AddSeparator();
        popup.AddItem("Reset Current Room (sys reset room)", 5);
        popup.AddItem("Reset Current Area (sys reset area)", 6);
        popup.AddItem("Run Maintenance Cleanup (sys cleanup)", 7);
        popup.AddItem("Reload Game Content (sys reloaddata)", 8);

        var arenaSub = new PopupMenu { Name = "ArenaSub" };
        arenaSub.AddItem("Arena Status", 0);
        arenaSub.AddItem("Set Normal Mode (Safe)", 1);
        arenaSub.AddItem("Set Combat Mode (Deaths Count)", 2);
        arenaSub.IdPressed += id =>
        {
            switch (id)
            {
                case 0: ExecuteSysopCommand("sys arena status"); break;
                case 1: ExecuteSysopCommand("sys arena normal"); break;
                case 2: ExecuteSysopCommand("sys arena combat"); break;
            }
        };
        popup.AddChild(arenaSub);
        popup.AddSubmenuNodeItem("Arena Mode", arenaSub, 9);

        popup.AddSeparator();
        popup.AddItem("Board Reset (Confirm Required)...", 10);

        popup.IdPressed += id =>
        {
            switch (id)
            {
                case 0: ExecuteSysopCommand("sys roominfo"); break;
                case 1: ExecuteSysopCommand("sys map"); break;
                case 2: OpenCommandBar("sys spawn ", "Format: sys spawn <templateId|name> [name] [hostile|peaceful]"); break;
                case 3: OpenCommandBar("sys despawn ", "Enter monster name or instance ID to despawn:"); break;
                case 4: OpenCommandBar("sys slay ", "Enter monster name or instance ID to slay:"); break;
                case 5: ExecuteSysopCommand("sys reset room"); break;
                case 6: ExecuteSysopCommand("sys reset area"); break;
                case 7: ExecuteSysopCommand("sys cleanup"); break;
                case 8: ExecuteSysopCommand("sys reloaddata"); break;
                case 10: OpenCommandBar("sys board reset ", "Type 'confirm' at the end to reset all rooms & loot:"); break;
            }
        };

        return btn;
    }

    private MenuButton BuildSysopMenu()
    {
        var btn = CreateMenuButton("Sysop ▾");
        var popup = btn.GetPopup();

        popup.AddItem("Sysop Help (sys help)", 0);
        popup.AddItem("List Online Users (sys list users)", 1);
        popup.AddItem("List Evil Rankings (sys list evil)", 2);
        popup.AddItem("Realm Summary Report (sys report summary)", 3);
        popup.AddItem("Buffers Status (sys buffers)", 4);
        popup.AddItem("Save All Online Players (sys buffers save)", 5);
        popup.AddItem("Server Diagnostics (sys diag)", 6);
        popup.AddItem("Runtime Configuration (sys configure)", 7);
        popup.AddItem("Audit Log (sys auditlog 20)", 8);

        popup.AddSeparator();

        var modSub = new PopupMenu { Name = "ModerationSub" };
        modSub.AddItem("Broadcast Announcement...", 0);
        modSub.AddItem("Lightning Strike Player...", 1);
        modSub.AddItem("Jail Player...", 2);
        modSub.AddItem("Pardon Player...", 3);
        modSub.AddSeparator();
        modSub.AddItem("Kick Player...", 4);
        modSub.AddItem("Mute Player...", 5);
        modSub.AddItem("Unmute Player...", 6);
        modSub.AddItem("Ban Player...", 7);
        modSub.AddItem("Unban Player...", 8);
        modSub.IdPressed += id =>
        {
            switch (id)
            {
                case 0: OpenCommandBar("sys broadcast ", "Enter realm-wide announcement message:"); break;
                case 1: OpenCommandBar("sys lightning ", "Enter online player name to strike:"); break;
                case 2: OpenCommandBar("sys jail ", "Enter online player name to jail:"); break;
                case 3: OpenCommandBar("sys pardon ", "Enter online player name to pardon:"); break;
                case 4: OpenCommandBar("sys kick ", "Format: sys kick <player> [reason]"); break;
                case 5: OpenCommandBar("sys mute ", "Format: sys mute <player> [reason]"); break;
                case 6: OpenCommandBar("sys unmute ", "Format: sys unmute <player>"); break;
                case 7: OpenCommandBar("sys ban ", "Format: sys ban <player> [reason]"); break;
                case 8: OpenCommandBar("sys unban ", "Format: sys unban <player>"); break;
            }
        };
        popup.AddChild(modSub);
        popup.AddSubmenuNodeItem("Moderation", modSub, 20);

        popup.AddItem("Sysop God Command...", 21);
        popup.AddItem("Quest Admin (sys quest)...", 22);
        popup.AddItem("Manage Sysop Access...", 23);
        popup.AddItem("Disband Gang...", 24);
        popup.AddSeparator();
        popup.AddItem("Open Custom Sysop Command Bar...", 25);

        popup.IdPressed += id =>
        {
            switch (id)
            {
                case 0: ExecuteSysopCommand("sys help"); break;
                case 1: ExecuteSysopCommand("sys list users"); break;
                case 2: ExecuteSysopCommand("sys list evil"); break;
                case 3: ExecuteSysopCommand("sys report summary"); break;
                case 4: ExecuteSysopCommand("sys buffers"); break;
                case 5: ExecuteSysopCommand("sys buffers save"); break;
                case 6: ExecuteSysopCommand("sys diag"); break;
                case 7: ExecuteSysopCommand("sys configure"); break;
                case 8: ExecuteSysopCommand("sys auditlog 20"); break;
                case 21: OpenCommandBar("sys god ", "Format: sys god <player> <addcurrency|add exp|setlevel|heal|giveitem|...>"); break;
                case 22: OpenCommandBar("sys quest ", "Format: sys quest <player> [<quest> <accept|complete|reset>]"); break;
                case 23: OpenCommandBar("sys access ", "Format: sys access <player> <none|mod|gm|sysop|superadmin>"); break;
                case 24: OpenCommandBar("sys disband ", "Format: sys disband <gangName>"); break;
                case 25: OpenCommandBar("sys ", "Enter any sysop command and press Enter:"); break;
            }
        };

        return btn;
    }

    // =========================================================================
    // Inline Parameterized Sysop Command Bar
    // =========================================================================

    private void BuildCommandBar(VBoxContainer parent)
    {
        _commandBarPanel = new PanelContainer
        {
            Visible = false,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _commandBarPanel.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: true, padH: 10, padV: 6));
        parent.AddChild(_commandBarPanel);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 4);
        _commandBarPanel.AddChild(vbox);

        _commandBarHint = new Label { Text = "Enter sysop command:" };
        _commandBarHint.AddThemeFontSizeOverride("font_size", 11);
        _commandBarHint.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        vbox.AddChild(_commandBarHint);

        var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(row);

        _commandBarInput = new LineEdit
        {
            PlaceholderText = "sys ...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(0, 28),
        };
        _commandBarInput.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleLineEdit(_commandBarInput);
        _commandBarInput.TextSubmitted += OnCommandBarSubmitted;
        row.AddChild(_commandBarInput);

        var runBtn = new Button { Text = "Run", CustomMinimumSize = new Vector2(54, 28) };
        runBtn.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleButton(runBtn, primary: true);
        runBtn.Pressed += () => OnCommandBarSubmitted(_commandBarInput.Text);
        row.AddChild(runBtn);

        var closeBtn = new Button { Text = "✕", CustomMinimumSize = new Vector2(30, 28) };
        closeBtn.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleButton(closeBtn, primary: false);
        closeBtn.Pressed += () =>
        {
            _commandBarInput.ReleaseFocus();
            _commandBarPanel.Visible = false;
        };
        row.AddChild(closeBtn);
    }

    private void OpenCommandBar(string prefix, string hint)
    {
        _commandBarHint.Text = hint;
        _commandBarInput.Text = prefix;
        _commandBarPanel.Visible = true;
        _commandBarInput.GrabFocus();
        _commandBarInput.CaretColumn = prefix.Length;
    }

    private void OnCommandBarSubmitted(string raw)
    {
        string trimmed = raw.Trim();
        if (string.IsNullOrEmpty(trimmed)) return;
        ExecuteSysopCommand(trimmed);
        _commandBarInput.ReleaseFocus();
        _commandBarPanel.Visible = false;
    }

    // =========================================================================
    // Live Searchable Item Picker (under Items menu)
    // =========================================================================

    private void BuildItemPickerPanel(VBoxContainer parent)
    {
        _itemPickerPanel = new PanelContainer
        {
            Visible = false,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _itemPickerPanel.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(focused: false, padH: 10, padV: 8));
        parent.AddChild(_itemPickerPanel);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 6);
        _itemPickerPanel.AddChild(vbox);

        // Header row
        var headerRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        headerRow.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(headerRow);

        var title = new Label
        {
            Text = "ADD ITEM TO INVENTORY",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            VerticalAlignment = VerticalAlignment.Center,
        };
        title.AddThemeFontSizeOverride("font_size", 12);
        title.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        headerRow.AddChild(title);

        var closeBtn = new Button { Text = "✕", CustomMinimumSize = new Vector2(28, 24) };
        closeBtn.AddThemeFontSizeOverride("font_size", 11);
        _theme.StyleButton(closeBtn, primary: false);
        closeBtn.Pressed += () =>
        {
            _itemSearchInput.ReleaseFocus();
            _itemPickerPanel.Visible = false;
        };
        headerRow.AddChild(closeBtn);

        // Search + Filter + Quantity row
        var controlsRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        controlsRow.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(controlsRow);

        _itemSearchInput = new LineEdit
        {
            PlaceholderText = "Type item name to filter...",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            CustomMinimumSize = new Vector2(180, 28),
        };
        _itemSearchInput.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleLineEdit(_itemSearchInput);
        _itemSearchInput.TextChanged += _ => ScheduleItemSearch();
        _itemSearchInput.TextSubmitted += _ =>
        {
            _itemSearchPending = false;
            RequestItemSearch(resetPage: true);
        };
        controlsRow.AddChild(_itemSearchInput);

        _itemTypeFilter = new OptionButton { CustomMinimumSize = new Vector2(115, 28) };
        _itemTypeFilter.AddThemeFontSizeOverride("font_size", 11);
        for (int i = 0; i < ItemFilterTypes.Length; i++)
        {
            _itemTypeFilter.AddItem(ItemFilterTypes[i].Label, i);
        }
        _theme.StyleOptionButton(_itemTypeFilter);
        _itemTypeFilter.ItemSelected += _ => RequestItemSearch(resetPage: true);
        controlsRow.AddChild(_itemTypeFilter);

        var qtyLabel = new Label
        {
            Text = "Qty:",
            VerticalAlignment = VerticalAlignment.Center,
        };
        qtyLabel.AddThemeFontSizeOverride("font_size", 11);
        qtyLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        controlsRow.AddChild(qtyLabel);

        _itemQtySpin = new SpinBox
        {
            MinValue = 1,
            MaxValue = 20,
            Value = 1,
            Step = 1,
            CustomMinimumSize = new Vector2(64, 28),
        };
        controlsRow.AddChild(_itemQtySpin);

        _itemSummaryLabel = new Label { Text = "Start typing an item name to filter the catalog." };
        _itemSummaryLabel.AddThemeFontSizeOverride("font_size", 11);
        _itemSummaryLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        vbox.AddChild(_itemSummaryLabel);

        // Scrollable item list
        var scroll = new ScrollContainer
        {
            CustomMinimumSize = new Vector2(0, 220),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        vbox.AddChild(scroll);

        _itemResultsList = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _itemResultsList.AddThemeConstantOverride("separation", 4);
        scroll.AddChild(_itemResultsList);

        // Pagination row
        var pageRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        pageRow.AddThemeConstantOverride("separation", 6);
        vbox.AddChild(pageRow);

        _itemPrevBtn = new Button { Text = "◀ Prev", Disabled = true };
        _itemPrevBtn.AddThemeFontSizeOverride("font_size", 11);
        _theme.StyleButton(_itemPrevBtn, primary: false);
        _itemPrevBtn.Pressed += () =>
        {
            if (_itemPage > 1)
            {
                _itemPage--;
                RequestItemSearch(resetPage: false);
            }
        };
        pageRow.AddChild(_itemPrevBtn);

        _itemPageLabel = new Label
        {
            Text = "Page 1 / 1",
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        _itemPageLabel.AddThemeFontSizeOverride("font_size", 11);
        _itemPageLabel.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        pageRow.AddChild(_itemPageLabel);

        _itemNextBtn = new Button { Text = "Next ▶", Disabled = true };
        _itemNextBtn.AddThemeFontSizeOverride("font_size", 11);
        _theme.StyleButton(_itemNextBtn, primary: false);
        _itemNextBtn.Pressed += () =>
        {
            if (_itemPage < _itemTotalPages)
            {
                _itemPage++;
                RequestItemSearch(resetPage: false);
            }
        };
        pageRow.AddChild(_itemNextBtn);
    }

    private void ToggleItemPicker()
    {
        _itemPickerPanel.Visible = !_itemPickerPanel.Visible;
        if (_itemPickerPanel.Visible)
        {
            if (!_itemPickerLoadedOnce)
            {
                _itemPickerLoadedOnce = true;
                RequestItemSearch(resetPage: true);
            }
            _itemSearchInput.GrabFocus();
        }
    }

    private void RequestItemSearch(bool resetPage)
    {
        if (resetPage) _itemPage = 1;
        int typeIdx = _itemTypeFilter.Selected;
        string filterType = typeIdx >= 0 && typeIdx < ItemFilterTypes.Length
            ? ItemFilterTypes[typeIdx].Key
            : string.Empty;

        _itemSummaryLabel.Text = "Searching item catalog...";
        AlmanacSearchRequested?.Invoke(new AlmanacSearchRequest
        {
            Category = "ITEMS",
            Query = _itemSearchInput.Text.Trim(),
            FilterType = filterType,
            SortBy = "NAME",
            SortDir = "ASC",
            Page = Math.Max(1, _itemPage),
            PageSize = ItemPickerPageSize,
        });
    }

    /// <summary>Populates the Item Picker list when an <see cref="AlmanacSearchResponse"/> for ITEMS arrives.</summary>
    public void ApplyItemSearchResults(AlmanacSearchResponse response)
    {
        if (!string.Equals(response.Category, "ITEMS", StringComparison.OrdinalIgnoreCase))
            return;
        if (_itemResultsList is null || !IsInstanceValid(_itemResultsList))
            return;

        _itemPage = Math.Max(1, response.Page);
        _itemTotalPages = Math.Max(1, response.TotalPages);

        foreach (Node child in _itemResultsList.GetChildren())
        {
            child.QueueFree();
        }

        _itemSummaryLabel.Text = $"Showing {response.Entries.Count} of {response.TotalItems:N0} item(s) • Page {_itemPage}/{_itemTotalPages}";
        _itemPageLabel.Text = $"Page {_itemPage} / {_itemTotalPages}";
        _itemPrevBtn.Disabled = _itemPage <= 1;
        _itemNextBtn.Disabled = _itemPage >= _itemTotalPages;

        if (response.Entries.Count == 0)
        {
            var empty = new Label { Text = "No matching items found." };
            empty.AddThemeFontSizeOverride("font_size", 12);
            empty.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            _itemResultsList.AddChild(empty);
            return;
        }

        foreach (var entry in response.Entries)
        {
            _itemResultsList.AddChild(CreateItemRow(entry));
        }
    }

    private HBoxContainer CreateItemRow(AlmanacEntryProto entry)
    {
        var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddThemeConstantOverride("separation", 6);

        var idLbl = new Label
        {
            Text = $"#{entry.Id}",
            CustomMinimumSize = new Vector2(54, 0),
            VerticalAlignment = VerticalAlignment.Center,
        };
        idLbl.AddThemeFontSizeOverride("font_size", 11);
        idLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        row.AddChild(idLbl);

        var nameLbl = new Label
        {
            Text = string.IsNullOrWhiteSpace(entry.Subtitle) ? entry.Name : $"{entry.Name}  ({entry.Subtitle})",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            ClipText = true,
            VerticalAlignment = VerticalAlignment.Center,
            TooltipText = string.IsNullOrWhiteSpace(entry.Description) ? entry.Name : entry.Description,
        };
        nameLbl.AddThemeFontSizeOverride("font_size", 12);
        nameLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        row.AddChild(nameLbl);

        string capturedId = entry.Id;

        var addInvBtn = new Button
        {
            Text = "+ Inv",
            CustomMinimumSize = new Vector2(52, 24),
            TooltipText = $"Add {entry.Name} (#{entry.Id}) to your inventory",
        };
        addInvBtn.AddThemeFontSizeOverride("font_size", 11);
        _theme.StyleButton(addInvBtn, primary: true);
        addInvBtn.Pressed += () =>
        {
            int qty = Math.Clamp((int)_itemQtySpin.Value, 1, 50);
            string cmd = qty > 1 ? $"sys giveitem {capturedId} {qty}" : $"sys giveitem {capturedId}";
            ExecuteSysopCommand(cmd);
        };
        row.AddChild(addInvBtn);

        var addGroundBtn = new Button
        {
            Text = "+ Floor",
            CustomMinimumSize = new Vector2(56, 24),
            TooltipText = $"Drop {entry.Name} (#{entry.Id}) on the room ground",
        };
        addGroundBtn.AddThemeFontSizeOverride("font_size", 11);
        _theme.StyleButton(addGroundBtn, primary: false);
        addGroundBtn.Pressed += () => ExecuteSysopCommand($"sys createitem {capturedId} room");
        row.AddChild(addGroundBtn);

        return row;
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private MenuButton CreateMenuButton(string text)
    {
        var btn = new MenuButton
        {
            Text = text,
            Flat = false,
            CustomMinimumSize = new Vector2(0, 26),
        };
        btn.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleMenuButton(btn);
        _menuButtons.Add(btn);
        return btn;
    }

    private void ExecuteSysopCommand(string command)
    {
        if (!string.IsNullOrWhiteSpace(command))
        {
            CommandRequested?.Invoke(command);
        }
    }

    private void OnQuickJumpSubmitted(string raw)
    {
        _quickJumpInput.ReleaseFocus();
        if (!string.IsNullOrWhiteSpace(raw))
        {
            JumpOrSearchRequested?.Invoke(raw);
        }
    }
}
