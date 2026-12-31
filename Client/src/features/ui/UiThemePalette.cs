using Godot;

namespace MudReimagined.Features.UI;

/// <summary>
/// User-selectable visual styling themes available in Menu → Customize UI.
/// </summary>
public enum UiThemePreset
{
    /// <summary>Original frosted midnight-navy glass panes with cyan specular rims.</summary>
    ObsidianGlass = 0,

    /// <summary>Dark medieval CRPG charred ironwood &amp; hammered bronze trim with warm ivory ink.</summary>
    IronwoodBronze = 1,

    /// <summary>Illuminated tome aged parchment panels with antique gold borders and sepia ink.</summary>
    GildedParchment = 2,

    /// <summary>Celestial indigo-violet slate with etched astral gold and amethyst highlights.</summary>
    ArcaneAstral = 3,

    /// <summary>Zero-gloss matte carbon terminal aesthetic with crisp 1px emerald-phosphor lines.</summary>
    PhosphorNoir = 4,
}

/// <summary>
/// Complete color, surface, geometry, and vital-bar token set for a <see cref="UiThemePreset"/>.
/// </summary>
public sealed record UiThemePalette(
    UiThemePreset Preset,
    string DisplayName,
    string Badge,
    string Tagline,
    bool IsLightSurface,
    Color StageBg,
    Color PaneBgTop,
    Color PaneBgBottom,
    Color PaneBgFallback,
    Color PaneHeaderBgTop,
    Color InputBg,
    Color InputFocusBg,
    Color TerminalInsetBg,
    Color WorldOverlayBg,
    Color PaneBorder,
    Color PaneBorderAmber,
    Color SpecularRimCyan,
    Color SpecularRimAmber,
    Color PaneShadowColor,
    Color DividerColor,
    Color TextMain,
    Color TextDim,
    Color TextOnActive,
    Color AccentPrimary,
    Color AccentSecondary,
    Color AccentEmerald,
    Color AccentRose,
    Color AccentViolet,
    Color ButtonBg,
    Color ButtonHoverBg,
    Color ButtonPressedBg,
    Color TabInactiveBg,
    Color TabActiveBg,
    Color TabActiveBorder,
    Color TabActiveTopAccent,
    Color PopupBg,
    VitalBarGradient HpGradient,
    VitalBarGradient ManaGradient,
    VitalBarGradient XpGradient,
    int PaneCornerRadiusPx,
    int ControlCornerRadiusPx,
    int PaneBorderWidthPx,
    int PaneShadowSizePx,
    int PaneShadowOffsetYPx,
    Color[] Swatches)
{
    public Color BorderFor(ObsidianSpecularAccent accent) =>
        accent == ObsidianSpecularAccent.Amber ? PaneBorderAmber : PaneBorder;

    public Color SpecularRimFor(ObsidianSpecularAccent accent) =>
        accent == ObsidianSpecularAccent.Amber ? SpecularRimAmber : SpecularRimCyan;

    public Color AccentDotFor(ObsidianSpecularAccent accent) =>
        accent == ObsidianSpecularAccent.Amber ? AccentSecondary : AccentPrimary;
}

/// <summary>
/// Registry of all built-in <see cref="UiThemePalette"/> definitions.
/// </summary>
public static class UiThemeCatalog
{
    public static readonly IReadOnlyList<UiThemePreset> AllPresets =
    [
        UiThemePreset.ObsidianGlass,
        UiThemePreset.IronwoodBronze,
        UiThemePreset.GildedParchment,
        UiThemePreset.ArcaneAstral,
        UiThemePreset.PhosphorNoir,
    ];

    public static readonly UiThemePalette ObsidianGlass = new(
        Preset: UiThemePreset.ObsidianGlass,
        DisplayName: "Obsidian Glass",
        Badge: "Default",
        Tagline: "Frosted midnight glass & cyan specular rims",
        IsLightSurface: false,
        StageBg: ObsidianGlassTokens.StageBg,
        PaneBgTop: ObsidianGlassTokens.PaneBgTop,
        PaneBgBottom: ObsidianGlassTokens.PaneBgBottom,
        PaneBgFallback: ObsidianGlassTokens.PaneBgFallback,
        PaneHeaderBgTop: ObsidianGlassTokens.PaneHeaderBgTop,
        InputBg: ObsidianGlassTokens.InputBg,
        InputFocusBg: ObsidianGlassTokens.InputFocusBg,
        TerminalInsetBg: ObsidianGlassTokens.InputBg,
        WorldOverlayBg: ObsidianGlassTokens.WorldOverlayBg,
        PaneBorder: ObsidianGlassTokens.PaneBorder,
        PaneBorderAmber: ObsidianGlassTokens.PaneBorderAmber,
        SpecularRimCyan: ObsidianGlassTokens.SpecularRimCyan,
        SpecularRimAmber: ObsidianGlassTokens.SpecularRimAmber,
        PaneShadowColor: ObsidianGlassTokens.PaneShadowColor,
        DividerColor: ObsidianGlassTokens.DividerColor,
        TextMain: ObsidianGlassTokens.TextMain,
        TextDim: ObsidianGlassTokens.TextDim,
        TextOnActive: Colors.White,
        AccentPrimary: ObsidianGlassTokens.AccentCyan,
        AccentSecondary: ObsidianGlassTokens.AccentAmber,
        AccentEmerald: ObsidianGlassTokens.AccentEmerald,
        AccentRose: ObsidianGlassTokens.AccentRose,
        AccentViolet: ObsidianGlassTokens.AccentViolet,
        ButtonBg: ObsidianGlassTokens.ButtonBg,
        ButtonHoverBg: ObsidianGlassTokens.ButtonHoverBg,
        ButtonPressedBg: ObsidianGlassTokens.ButtonPressedBg,
        TabInactiveBg: new Color(0.0471f, 0.0706f, 0.1176f, 0.65f),
        TabActiveBg: ObsidianGlassTokens.TabActiveBg,
        TabActiveBorder: ObsidianGlassTokens.TabActiveBorder,
        TabActiveTopAccent: ObsidianGlassTokens.AccentCyan,
        PopupBg: new Color(0.055f, 0.082f, 0.145f, 0.97f),
        HpGradient: ObsidianGlassTokens.HpLiquidGradient,
        ManaGradient: ObsidianGlassTokens.ManaLiquidGradient,
        XpGradient: ObsidianGlassTokens.XpLiquidGradient,
        PaneCornerRadiusPx: 14,
        ControlCornerRadiusPx: 8,
        PaneBorderWidthPx: 1,
        PaneShadowSizePx: 16,
        PaneShadowOffsetYPx: 6,
        Swatches:
        [
            Color.FromHtml("#080c14"),
            Color.FromHtml("#161f30"),
            Color.FromHtml("#38bdf8"),
            Color.FromHtml("#f59e0b"),
        ]);

    public static readonly UiThemePalette IronwoodBronze = new(
        Preset: UiThemePreset.IronwoodBronze,
        DisplayName: "Ironwood & Bronze",
        Badge: "Dark CRPG",
        Tagline: "Charred oak, forged bronze trim & warm amber",
        IsLightSurface: false,
        StageBg: Color.FromHtml("#14100d"),
        PaneBgTop: new Color(0.165f, 0.125f, 0.094f, 0.96f),
        PaneBgBottom: new Color(0.106f, 0.078f, 0.059f, 0.98f),
        PaneBgFallback: new Color(0.125f, 0.094f, 0.071f, 0.97f),
        PaneHeaderBgTop: new Color(0.722f, 0.545f, 0.329f, 0.16f),
        InputBg: new Color(0.071f, 0.055f, 0.043f, 0.92f),
        InputFocusBg: new Color(0.114f, 0.086f, 0.063f, 0.96f),
        TerminalInsetBg: new Color(0.071f, 0.055f, 0.043f, 0.94f),
        WorldOverlayBg: new Color(0.094f, 0.067f, 0.047f, 0.88f),
        PaneBorder: new Color(0.588f, 0.427f, 0.255f, 0.72f),
        PaneBorderAmber: new Color(0.878f, 0.624f, 0.243f, 0.82f),
        SpecularRimCyan: new Color(0.878f, 0.686f, 0.412f, 0.55f),
        SpecularRimAmber: new Color(0.957f, 0.722f, 0.333f, 0.65f),
        PaneShadowColor: new Color(0f, 0f, 0f, 0.72f),
        DividerColor: new Color(0.722f, 0.545f, 0.329f, 0.32f),
        TextMain: Color.FromHtml("#f2e6d5"),
        TextDim: Color.FromHtml("#b59d82"),
        TextOnActive: Color.FromHtml("#fff5e6"),
        AccentPrimary: Color.FromHtml("#eab668"),
        AccentSecondary: Color.FromHtml("#e09f3e"),
        AccentEmerald: Color.FromHtml("#6bbf59"),
        AccentRose: Color.FromHtml("#d94848"),
        AccentViolet: Color.FromHtml("#b589d6"),
        ButtonBg: new Color(0.200f, 0.145f, 0.102f, 0.94f),
        ButtonHoverBg: new Color(0.290f, 0.208f, 0.137f, 0.96f),
        ButtonPressedBg: new Color(0.392f, 0.275f, 0.161f, 0.98f),
        TabInactiveBg: new Color(0.118f, 0.086f, 0.063f, 0.88f),
        TabActiveBg: new Color(0.278f, 0.200f, 0.129f, 0.98f),
        TabActiveBorder: new Color(0.831f, 0.631f, 0.369f, 0.85f),
        TabActiveTopAccent: Color.FromHtml("#eab668"),
        PopupBg: new Color(0.125f, 0.094f, 0.071f, 0.98f),
        HpGradient: new VitalBarGradient(Color.FromHtml("#e05a5a"), Color.FromHtml("#9b1c1c"), Color.FromHtml("#5c1010")),
        ManaGradient: new VitalBarGradient(Color.FromHtml("#5b96d6"), Color.FromHtml("#1e4e8c"), Color.FromHtml("#122e57")),
        XpGradient: new VitalBarGradient(Color.FromHtml("#f0c167"), Color.FromHtml("#b37b22"), Color.FromHtml("#6e480f")),
        PaneCornerRadiusPx: 6,
        ControlCornerRadiusPx: 4,
        PaneBorderWidthPx: 2,
        PaneShadowSizePx: 14,
        PaneShadowOffsetYPx: 5,
        Swatches:
        [
            Color.FromHtml("#14100d"),
            Color.FromHtml("#2a2018"),
            Color.FromHtml("#b88b54"),
            Color.FromHtml("#d94848"),
        ]);

    public static readonly UiThemePalette GildedParchment = new(
        Preset: UiThemePreset.GildedParchment,
        DisplayName: "Gilded Parchment",
        Badge: "Light Tome",
        Tagline: "Aged vellum, antique gold & crimson wax seals",
        IsLightSurface: true,
        StageBg: Color.FromHtml("#2b2119"),
        PaneBgTop: new Color(0.965f, 0.929f, 0.851f, 0.97f),
        PaneBgBottom: new Color(0.918f, 0.859f, 0.749f, 0.98f),
        PaneBgFallback: new Color(0.941f, 0.894f, 0.800f, 0.98f),
        PaneHeaderBgTop: new Color(0.639f, 0.478f, 0.243f, 0.16f),
        InputBg: new Color(0.992f, 0.973f, 0.925f, 0.96f),
        InputFocusBg: new Color(1.000f, 0.988f, 0.957f, 1.00f),
        TerminalInsetBg: new Color(0.137f, 0.102f, 0.078f, 0.96f), // Keep MUD ANSI log crisp & legible
        WorldOverlayBg: new Color(0.965f, 0.929f, 0.851f, 0.92f),
        PaneBorder: new Color(0.549f, 0.416f, 0.231f, 0.82f),
        PaneBorderAmber: new Color(0.620f, 0.165f, 0.169f, 0.85f),
        SpecularRimCyan: new Color(1.000f, 0.980f, 0.920f, 0.65f),
        SpecularRimAmber: new Color(0.761f, 0.569f, 0.263f, 0.70f),
        PaneShadowColor: new Color(0.08f, 0.05f, 0.02f, 0.48f),
        DividerColor: new Color(0.549f, 0.416f, 0.231f, 0.35f),
        TextMain: Color.FromHtml("#2c1e14"),
        TextDim: Color.FromHtml("#6e553b"),
        TextOnActive: Color.FromHtml("#fdf6e7"),
        AccentPrimary: Color.FromHtml("#9e2a2b"),
        AccentSecondary: Color.FromHtml("#996912"),
        AccentEmerald: Color.FromHtml("#2d6a4f"),
        AccentRose: Color.FromHtml("#9e2a2b"),
        AccentViolet: Color.FromHtml("#6b3fa0"),
        ButtonBg: new Color(0.918f, 0.851f, 0.729f, 0.96f),
        ButtonHoverBg: new Color(0.867f, 0.776f, 0.620f, 0.98f),
        ButtonPressedBg: new Color(0.620f, 0.165f, 0.169f, 0.96f),
        TabInactiveBg: new Color(0.875f, 0.812f, 0.663f, 0.95f),
        TabActiveBg: new Color(0.965f, 0.929f, 0.851f, 1.00f),
        TabActiveBorder: new Color(0.549f, 0.416f, 0.231f, 0.90f),
        TabActiveTopAccent: Color.FromHtml("#9e2a2b"),
        PopupBg: new Color(0.957f, 0.918f, 0.835f, 0.99f),
        HpGradient: new VitalBarGradient(Color.FromHtml("#c93b3b"), Color.FromHtml("#8f1d1d"), Color.FromHtml("#5c1111")),
        ManaGradient: new VitalBarGradient(Color.FromHtml("#3b6fb6"), Color.FromHtml("#1d4278"), Color.FromHtml("#10294d")),
        XpGradient: new VitalBarGradient(Color.FromHtml("#d49b2a"), Color.FromHtml("#996912"), Color.FromHtml("#634209")),
        PaneCornerRadiusPx: 8,
        ControlCornerRadiusPx: 5,
        PaneBorderWidthPx: 2,
        PaneShadowSizePx: 12,
        PaneShadowOffsetYPx: 4,
        Swatches:
        [
            Color.FromHtml("#f6edd9"),
            Color.FromHtml("#eadbbf"),
            Color.FromHtml("#8c6a3b"),
            Color.FromHtml("#9e2a2b"),
        ]);

    public static readonly UiThemePalette ArcaneAstral = new(
        Preset: UiThemePreset.ArcaneAstral,
        DisplayName: "Arcane Astral",
        Badge: "Celestial",
        Tagline: "Indigo slate, etched celestial gold & amethyst",
        IsLightSurface: false,
        StageBg: Color.FromHtml("#0b0816"),
        PaneBgTop: new Color(0.118f, 0.086f, 0.216f, 0.94f),
        PaneBgBottom: new Color(0.059f, 0.043f, 0.118f, 0.97f),
        PaneBgFallback: new Color(0.082f, 0.059f, 0.157f, 0.96f),
        PaneHeaderBgTop: new Color(0.753f, 0.518f, 0.988f, 0.12f),
        InputBg: new Color(0.039f, 0.027f, 0.086f, 0.88f),
        InputFocusBg: new Color(0.071f, 0.047f, 0.149f, 0.94f),
        TerminalInsetBg: new Color(0.039f, 0.027f, 0.086f, 0.90f),
        WorldOverlayBg: new Color(0.063f, 0.043f, 0.133f, 0.86f),
        PaneBorder: new Color(0.753f, 0.518f, 0.988f, 0.36f),
        PaneBorderAmber: new Color(0.961f, 0.816f, 0.463f, 0.55f),
        SpecularRimCyan: new Color(0.961f, 0.816f, 0.463f, 0.58f),
        SpecularRimAmber: new Color(0.988f, 0.875f, 0.569f, 0.65f),
        PaneShadowColor: new Color(0.02f, 0.01f, 0.07f, 0.70f),
        DividerColor: new Color(0.753f, 0.518f, 0.988f, 0.24f),
        TextMain: Color.FromHtml("#ede9fe"),
        TextDim: Color.FromHtml("#a799c9"),
        TextOnActive: Color.FromHtml("#fef3c7"),
        AccentPrimary: Color.FromHtml("#f5d076"),
        AccentSecondary: Color.FromHtml("#c084fc"),
        AccentEmerald: Color.FromHtml("#34d399"),
        AccentRose: Color.FromHtml("#f43f5e"),
        AccentViolet: Color.FromHtml("#c084fc"),
        ButtonBg: new Color(0.145f, 0.102f, 0.267f, 0.90f),
        ButtonHoverBg: new Color(0.220f, 0.149f, 0.380f, 0.94f),
        ButtonPressedBg: new Color(0.455f, 0.184f, 0.678f, 0.62f),
        TabInactiveBg: new Color(0.078f, 0.055f, 0.153f, 0.82f),
        TabActiveBg: new Color(0.259f, 0.149f, 0.431f, 0.92f),
        TabActiveBorder: new Color(0.961f, 0.816f, 0.463f, 0.65f),
        TabActiveTopAccent: Color.FromHtml("#f5d076"),
        PopupBg: new Color(0.078f, 0.055f, 0.157f, 0.98f),
        HpGradient: new VitalBarGradient(Color.FromHtml("#f472b6"), Color.FromHtml("#e11d48"), Color.FromHtml("#881337")),
        ManaGradient: new VitalBarGradient(Color.FromHtml("#d8b4fe"), Color.FromHtml("#7c3aed"), Color.FromHtml("#4c1d95")),
        XpGradient: new VitalBarGradient(Color.FromHtml("#fef08a"), Color.FromHtml("#d97706"), Color.FromHtml("#78350f")),
        PaneCornerRadiusPx: 10,
        ControlCornerRadiusPx: 6,
        PaneBorderWidthPx: 1,
        PaneShadowSizePx: 16,
        PaneShadowOffsetYPx: 6,
        Swatches:
        [
            Color.FromHtml("#0b0816"),
            Color.FromHtml("#1c1434"),
            Color.FromHtml("#f5d076"),
            Color.FromHtml("#c084fc"),
        ]);

    public static readonly UiThemePalette PhosphorNoir = new(
        Preset: UiThemePreset.PhosphorNoir,
        DisplayName: "Phosphor Noir",
        Badge: "Retro MUD",
        Tagline: "Matte carbon, crisp 1px emerald & high contrast",
        IsLightSurface: false,
        StageBg: Color.FromHtml("#050706"),
        PaneBgTop: new Color(0.043f, 0.059f, 0.051f, 0.98f),
        PaneBgBottom: new Color(0.031f, 0.043f, 0.037f, 0.99f),
        PaneBgFallback: new Color(0.035f, 0.051f, 0.043f, 0.99f),
        PaneHeaderBgTop: new Color(0.204f, 0.827f, 0.600f, 0.08f),
        InputBg: new Color(0.016f, 0.024f, 0.020f, 0.98f),
        InputFocusBg: new Color(0.027f, 0.047f, 0.039f, 1.00f),
        TerminalInsetBg: new Color(0.016f, 0.024f, 0.020f, 0.99f),
        WorldOverlayBg: new Color(0.020f, 0.031f, 0.027f, 0.92f),
        PaneBorder: new Color(0.204f, 0.827f, 0.600f, 0.42f),
        PaneBorderAmber: new Color(0.961f, 0.620f, 0.043f, 0.55f),
        SpecularRimCyan: new Color(0.204f, 0.827f, 0.600f, 0.50f),
        SpecularRimAmber: new Color(0.961f, 0.620f, 0.043f, 0.55f),
        PaneShadowColor: new Color(0f, 0f, 0f, 0.25f),
        DividerColor: new Color(0.204f, 0.827f, 0.600f, 0.28f),
        TextMain: Color.FromHtml("#d1fae5"),
        TextDim: Color.FromHtml("#6ee7b7"),
        TextOnActive: Color.FromHtml("#ffffff"),
        AccentPrimary: Color.FromHtml("#34d399"),
        AccentSecondary: Color.FromHtml("#f59e0b"),
        AccentEmerald: Color.FromHtml("#34d399"),
        AccentRose: Color.FromHtml("#f43f5e"),
        AccentViolet: Color.FromHtml("#a78bfa"),
        ButtonBg: new Color(0.051f, 0.078f, 0.067f, 0.96f),
        ButtonHoverBg: new Color(0.078f, 0.145f, 0.118f, 0.98f),
        ButtonPressedBg: new Color(0.204f, 0.827f, 0.600f, 0.28f),
        TabInactiveBg: new Color(0.024f, 0.035f, 0.031f, 0.95f),
        TabActiveBg: new Color(0.043f, 0.067f, 0.055f, 1.00f),
        TabActiveBorder: new Color(0.204f, 0.827f, 0.600f, 0.82f),
        TabActiveTopAccent: Color.FromHtml("#34d399"),
        PopupBg: new Color(0.031f, 0.047f, 0.039f, 0.99f),
        HpGradient: new VitalBarGradient(Color.FromHtml("#fb7185"), Color.FromHtml("#e11d48"), Color.FromHtml("#9f1239")),
        ManaGradient: new VitalBarGradient(Color.FromHtml("#38bdf8"), Color.FromHtml("#0284c7"), Color.FromHtml("#075985")),
        XpGradient: new VitalBarGradient(Color.FromHtml("#fbbf24"), Color.FromHtml("#d97706"), Color.FromHtml("#92400e")),
        PaneCornerRadiusPx: 2,
        ControlCornerRadiusPx: 2,
        PaneBorderWidthPx: 1,
        PaneShadowSizePx: 4,
        PaneShadowOffsetYPx: 2,
        Swatches:
        [
            Color.FromHtml("#050706"),
            Color.FromHtml("#0a0e0c"),
            Color.FromHtml("#34d399"),
            Color.FromHtml("#f59e0b"),
        ]);

    public static UiThemePalette Get(UiThemePreset preset) => preset switch
    {
        UiThemePreset.IronwoodBronze => IronwoodBronze,
        UiThemePreset.GildedParchment => GildedParchment,
        UiThemePreset.ArcaneAstral => ArcaneAstral,
        UiThemePreset.PhosphorNoir => PhosphorNoir,
        _ => ObsidianGlass,
    };

    public static bool TryParsePreset(string? value, out UiThemePreset preset)
    {
        if (!string.IsNullOrWhiteSpace(value) && Enum.TryParse(value.Trim(), ignoreCase: true, out preset) && Enum.IsDefined(preset))
        {
            return true;
        }
        preset = UiThemePreset.ObsidianGlass;
        return false;
    }
}
