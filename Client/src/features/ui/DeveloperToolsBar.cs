using Godot;

namespace MudReimagined.Features.UI;

/// <summary>
/// Full-width top "Developer Tools" menu bar hosting expandable dev menus.
/// Currently includes categorized Teleport across all world biomes/areas plus
/// quick Room ID jump, and extensible menu slots for Set Level, Change Class, and Spells.
/// </summary>
public partial class DeveloperToolsBar : PanelContainer
{
    public event Action<string>? TeleportRequested;
    public event Action<string>? JumpOrSearchRequested;

    private const int BarHeightPx = 38;
    private const int BarCornerRadiusPx = 12;

    private readonly IObsidianGlassTheme _theme;
    private readonly List<MenuButton> _menuButtons = new();
    private LineEdit _quickJumpInput = null!;

    public bool HasInputFocus => _quickJumpInput is not null && _quickJumpInput.HasFocus();
    public bool IsAnyMenuPopupVisible => _menuButtons.Any(b => IsInstanceValid(b) && b.GetPopup().Visible);
    public void ReleaseInputFocus() => _quickJumpInput?.ReleaseFocus();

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

    public override void _Ready()
    {
        CustomMinimumSize = new Vector2(0, BarHeightPx);
        SizeFlagsHorizontal = SizeFlags.ExpandFill;

        var contentHost = _theme.ApplyFloatingPane(
            this,
            accent: ObsidianSpecularAccent.Amber,
            headerHeightPx: 0f,
            contentMarginH: 12,
            contentMarginV: 4,
            cornerRadius: BarCornerRadiusPx);

        var row = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
        };
        row.AddThemeConstantOverride("separation", 8);
        contentHost.AddChild(row);

        // Developer Tools title badge
        var titleBadge = new Label
        {
            Text = "DEVELOPER TOOLS",
            VerticalAlignment = VerticalAlignment.Center,
        };
        titleBadge.AddThemeFontSizeOverride("font_size", 11);
        titleBadge.AddThemeColorOverride("font_color", ObsidianGlassTokens.AccentAmber);
        row.AddChild(titleBadge);

        var sep = new VSeparator();
        sep.AddThemeStyleboxOverride("separator", new StyleBoxLine
        {
            Color = ObsidianGlassTokens.DividerColor,
            Thickness = 1,
            Vertical = true,
        });
        row.AddChild(sep);

        // 1. Teleport Menu (expandable by region/biome)
        row.AddChild(BuildTeleportMenu());

        // 2. Character Menu (extensible placeholder for Set Level, Change Class)
        row.AddChild(BuildCharacterMenu());

        // 3. Spells Menu (extensible placeholder for Toggle Spells)
        row.AddChild(BuildSpellsMenu());

        // Spacer pushing quick jump to the right
        var spacer = new Control { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddChild(spacer);

        _quickJumpInput = new LineEdit
        {
            PlaceholderText = "Room ID (16/847) or search...",
            CustomMinimumSize = new Vector2(210, 26),
        };
        _quickJumpInput.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleLineEdit(_quickJumpInput);
        _quickJumpInput.TextSubmitted += OnQuickJumpSubmitted;
        row.AddChild(_quickJumpInput);

        var goBtn = new Button { Text = "Go", CustomMinimumSize = new Vector2(40, 26) };
        goBtn.AddThemeFontSizeOverride("font_size", 12);
        _theme.StyleButton(goBtn, primary: true);
        goBtn.Pressed += () => OnQuickJumpSubmitted(_quickJumpInput.Text);
        row.AddChild(goBtn);
    }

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

        return btn;
    }

    private MenuButton BuildCharacterMenu()
    {
        var btn = CreateMenuButton("Character ▾");
        var popup = btn.GetPopup();
        popup.AddItem("Set Level... (Coming Soon)", 0);
        popup.SetItemDisabled(0, true);
        popup.AddItem("Change Class... (Coming Soon)", 1);
        popup.SetItemDisabled(1, true);
        popup.AddItem("Restore HP / Mana (Coming Soon)", 2);
        popup.SetItemDisabled(2, true);
        return btn;
    }

    private MenuButton BuildSpellsMenu()
    {
        var btn = CreateMenuButton("Spells ▾");
        var popup = btn.GetPopup();
        popup.AddItem("Toggle Spells On/Off... (Coming Soon)", 0);
        popup.SetItemDisabled(0, true);
        popup.AddItem("Learn All Class Spells (Coming Soon)", 1);
        popup.SetItemDisabled(1, true);
        return btn;
    }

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

    private void OnQuickJumpSubmitted(string raw)
    {
        _quickJumpInput.ReleaseFocus();
        if (!string.IsNullOrWhiteSpace(raw))
        {
            JumpOrSearchRequested?.Invoke(raw);
        }
    }
}
