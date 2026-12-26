using Godot;

namespace MudReimagined.Features.UI;

/// <summary>
/// Specular accent tint options for Obsidian Glass floating pane top-edge highlights.
/// </summary>
public enum ObsidianSpecularAccent
{
    /// <summary>Cool cyan specular rim highlight (#bae6fd / #38bdf8).</summary>
    Cyan,

    /// <summary>Warm amber specular rim highlight (#f59e0b).</summary>
    Amber,
}

/// <summary>
/// Three-stop vertical liquid gradient definition for glossy vital bars (HP, Mana/Kai, XP).
/// </summary>
/// <param name="Top">Highlight stop at 0% vertical position.</param>
/// <param name="Mid">Midtone stop at 55% vertical position.</param>
/// <param name="Bottom">Deep liquid shadow stop at 100% vertical position.</param>
public readonly record struct VitalBarGradient(Color Top, Color Mid, Color Bottom);

/// <summary>
/// Centralized design tokens for the Obsidian Glass UI theme and Floating Glass layout (F-048).
/// All colors, spacing gutters, corner radii, shadow depths, and layout ratios are named
/// constants derived from the Obsidian Glass concept specification.
/// </summary>
public static class ObsidianGlassTokens
{
    // =========================================================================
    // Canvas & Frosted-Glass Pane Surfaces
    // =========================================================================

    /// <summary>Deep midnight-navy outer canvas background (#080c14).</summary>
    public const string StageBgHex = "#080c14";
    public static readonly Color StageBg = Color.FromHtml(StageBgHex);

    /// <summary>Top stop of the translucent frosted-glass vertical pane gradient.</summary>
    public static readonly Color PaneBgTop = new(0.0863f, 0.1216f, 0.1882f, 0.90f); // rgba(22, 31, 48, 0.90)

    /// <summary>Bottom stop of the translucent frosted-glass vertical pane gradient.</summary>
    public static readonly Color PaneBgBottom = new(0.0471f, 0.0706f, 0.1176f, 0.95f); // rgba(12, 18, 30, 0.95)

    /// <summary>Solid fallback base tint for StyleBoxFlat panels that sit behind shader glass.</summary>
    public static readonly Color PaneBgFallback = new(0.0627f, 0.0902f, 0.1451f, 0.93f);

    /// <summary>Subtle frosted header band gradient top color.</summary>
    public static readonly Color PaneHeaderBgTop = new(1.0f, 1.0f, 1.0f, 0.08f);

    /// <summary>Subtle frosted header band gradient bottom color.</summary>
    public static readonly Color PaneHeaderBgBottom = new(1.0f, 1.0f, 1.0f, 0.01f);

    /// <summary>Recessed dark-glass fill for inputs, map canvas, and inset cards (rgba(7, 11, 19, 0.78)).</summary>
    public static readonly Color InputBg = new(0.0275f, 0.0431f, 0.0745f, 0.78f);

    /// <summary>Focused input background with slight luminous lift.</summary>
    public static readonly Color InputFocusBg = new(0.0392f, 0.0627f, 0.1098f, 0.90f);

    /// <summary>Translucent overlay pill background used over the 3D world viewport.</summary>
    public static readonly Color WorldOverlayBg = new(0.0314f, 0.0471f, 0.0784f, 0.74f);

    // =========================================================================
    // Borders, Specular Rim Highlights & Ambient Drop Shadows
    // =========================================================================

    /// <summary>Primary 1px translucent cyan-tinted pane border (rgba(125, 211, 252, 0.22)).</summary>
    public static readonly Color PaneBorder = new(0.4902f, 0.8275f, 0.9882f, 0.22f);

    /// <summary>Subtle amber-tinted border for developer/accent panes.</summary>
    public static readonly Color PaneBorderAmber = new(0.9608f, 0.6196f, 0.0431f, 0.30f);

    /// <summary>1px specular top-edge cyan rim highlight (rgba(186, 230, 253, 0.32)).</summary>
    public static readonly Color SpecularRimCyan = new(0.7294f, 0.9020f, 0.9922f, 0.32f);

    /// <summary>1px specular top-edge warm amber rim highlight (rgba(245, 158, 11, 0.42)).</summary>
    public static readonly Color SpecularRimAmber = new(0.9608f, 0.6196f, 0.0431f, 0.42f);

    /// <summary>Soft ambient drop shadow under floating glass panes.</summary>
    public static readonly Color PaneShadowColor = new(0.0f, 0.0f, 0.0f, 0.55f);

    /// <summary>Divider line color between pane sections.</summary>
    public static readonly Color DividerColor = new(0.4902f, 0.8275f, 0.9882f, 0.16f);

    // =========================================================================
    // Typography & Semantic Accents
    // =========================================================================

    /// <summary>Primary readable light text (#e6edf7).</summary>
    public const string TextMainHex = "#e6edf7";
    public static readonly Color TextMain = Color.FromHtml(TextMainHex);

    /// <summary>Muted secondary label text (#8da2bf).</summary>
    public const string TextDimHex = "#8da2bf";
    public static readonly Color TextDim = Color.FromHtml(TextDimHex);

    /// <summary>Primary specular cyan accent (#38bdf8).</summary>
    public const string AccentCyanHex = "#38bdf8";
    public static readonly Color AccentCyan = Color.FromHtml(AccentCyanHex);

    /// <summary>Secondary warm amber accent (#f59e0b).</summary>
    public const string AccentAmberHex = "#f59e0b";
    public static readonly Color AccentAmber = Color.FromHtml(AccentAmberHex);

    /// <summary>Emerald positive / shop / active status accent (#34d399).</summary>
    public const string AccentEmeraldHex = "#34d399";
    public static readonly Color AccentEmerald = Color.FromHtml(AccentEmeraldHex);

    /// <summary>Rose hostile / danger accent (#f43f5e).</summary>
    public const string AccentRoseHex = "#f43f5e";
    public static readonly Color AccentRose = Color.FromHtml(AccentRoseHex);

    /// <summary>Violet stairs / arcane accent (#c084fc).</summary>
    public const string AccentVioletHex = "#c084fc";
    public static readonly Color AccentViolet = Color.FromHtml(AccentVioletHex);

    // =========================================================================
    // Interactive Buttons & Active Tabs
    // =========================================================================

    /// <summary>Frosted button default fill.</summary>
    public static readonly Color ButtonBg = new(0.0863f, 0.1294f, 0.2039f, 0.84f);

    /// <summary>Frosted button hover fill.</summary>
    public static readonly Color ButtonHoverBg = new(0.1412f, 0.2353f, 0.3608f, 0.92f);

    /// <summary>Frosted button pressed fill.</summary>
    public static readonly Color ButtonPressedBg = new(0.2196f, 0.7412f, 0.9725f, 0.26f);

    /// <summary>Active tab / primary action button fill (rgba(56, 189, 248, 0.22)).</summary>
    public static readonly Color TabActiveBg = new(0.2196f, 0.7412f, 0.9725f, 0.22f);

    /// <summary>Active tab / focused control border (rgba(56, 189, 248, 0.55)).</summary>
    public static readonly Color TabActiveBorder = new(0.2196f, 0.7412f, 0.9725f, 0.55f);

    // =========================================================================
    // Glossy Liquid-Gradient Vital Bars (3-Stop Vertical Gradients)
    // =========================================================================

    /// <summary>Obsidian Glass crimson-rose liquid HP gradient (#fb7185 -> #dc2626 -> #991b1b).</summary>
    public static readonly VitalBarGradient HpLiquidGradient = new(
        Color.FromHtml("#fb7185"),
        Color.FromHtml("#dc2626"),
        Color.FromHtml("#991b1b")
    );

    /// <summary>Warning amber HP gradient when health drops below 50%.</summary>
    public static readonly VitalBarGradient HpWarningGradient = new(
        Color.FromHtml("#fcd34d"),
        Color.FromHtml("#d97706"),
        Color.FromHtml("#92400e")
    );

    /// <summary>Critical deep-crimson HP gradient when health drops below 25%.</summary>
    public static readonly VitalBarGradient HpCriticalGradient = new(
        Color.FromHtml("#fda4af"),
        Color.FromHtml("#e11d48"),
        Color.FromHtml("#881337")
    );

    /// <summary>Vibrant emerald-green liquid gradient for the animated heal preview.</summary>
    public static readonly VitalBarGradient HpHealPreviewGradient = new(
        Color.FromHtml("#6ee7b7"),
        Color.FromHtml("#10b981"),
        Color.FromHtml("#047857")
    );

    /// <summary>Health ratio threshold at or below which the HP bar enters warning (amber) state.</summary>
    public const float HpWarningThreshold = 0.50f;

    /// <summary>Health ratio threshold at or below which the HP bar enters critical (pulsing crimson) state.</summary>
    public const float HpCriticalThreshold = 0.25f;

    /// <summary>Obsidian Glass azure liquid Mana/Kai gradient (#60a5fa -> #2563eb -> #1e40af).</summary>
    public static readonly VitalBarGradient ManaLiquidGradient = new(
        Color.FromHtml("#60a5fa"),
        Color.FromHtml("#2563eb"),
        Color.FromHtml("#1e40af")
    );

    /// <summary>Obsidian Glass amber-gold liquid XP gradient (#fcd34d -> #d97706 -> #92400e).</summary>
    public static readonly VitalBarGradient XpLiquidGradient = new(
        Color.FromHtml("#fcd34d"),
        Color.FromHtml("#d97706"),
        Color.FromHtml("#92400e")
    );

    // =========================================================================
    // Floating Glass Framing Metrics (F-048.2)
    // =========================================================================

    /// <summary>Rounded corner radius for all floating glass panes (~14px).</summary>
    public const int PaneCornerRadiusPx = 14;

    /// <summary>Generous spacing gutter between floating panes and outer edges (~12px).</summary>
    public const int PaneGutterPx = 12;

    /// <summary>Crisp 1px specular border width on floating panes.</summary>
    public const int PaneBorderWidthPx = 1;

    /// <summary>Ambient drop shadow blur radius in pixels.</summary>
    public const int PaneShadowSizePx = 16;

    /// <summary>Vertical drop shadow offset for floating elevation.</summary>
    public const int PaneShadowOffsetYPx = 6;

    /// <summary>Corner radius for inner controls (inputs, buttons, inset cards).</summary>
    public const int ControlCornerRadiusPx = 8;

    /// <summary>Corner radius for floating overlay pills inside the 3D viewport.</summary>
    public const int PillCornerRadiusPx = 12;

    /// <summary>Default pane inner horizontal padding.</summary>
    public const int PanePaddingHorizontalPx = 12;

    /// <summary>Default pane inner vertical padding.</summary>
    public const int PanePaddingVerticalPx = 10;

    /// <summary>Standard header height in pixels for floating glass panes.</summary>
    public const int PaneHeaderHeightPx = 30;

    // =========================================================================
    // Balanced 5-Pane Layout Proportions (F-048.3)
    // =========================================================================

    /// <summary>Left column share (World Scenery + Terminal).</summary>
    public const float LeftColumnStretchRatio = 0.60f;

    /// <summary>Right column share (Character/Party + Always-Visible Interactive Map + Conversations).</summary>
    public const float RightColumnStretchRatio = 0.40f;

    /// <summary>World scenery vertical share inside left column.</summary>
    public const float WorldPaneStretchRatio = 0.70f;

    /// <summary>World terminal vertical share inside left column.</summary>
    public const float TerminalPaneStretchRatio = 0.30f;

    /// <summary>Top row vertical share inside right column (Character/Party + Interactive Map).</summary>
    public const float RightTopRowStretchRatio = 0.54f;

    /// <summary>Conversations vertical share inside right column.</summary>
    public const float ConversationPaneStretchRatio = 0.46f;

    /// <summary>Character &amp; Party horizontal share inside top-right row.</summary>
    public const float CharacterPaneStretchRatio = 0.52f;

    /// <summary>Always-visible Interactive Map horizontal share to the right of Character/Party.</summary>
    public const float MapPaneStretchRatio = 0.48f;

    /// <summary>
    /// Selects the appropriate 3-stop HP liquid gradient for a normalized health ratio [0..1].
    /// </summary>
    public static VitalBarGradient HpGradientForRatio(float ratio)
    {
        if (ratio <= HpCriticalThreshold) return HpCriticalGradient;
        if (ratio <= HpWarningThreshold) return HpWarningGradient;
        return HpLiquidGradient;
    }

    /// <summary>Returns true when a normalized health ratio [0..1] is at or below the critical threshold.</summary>
    public static bool IsCriticalHp(float ratio) => ratio <= HpCriticalThreshold;

    /// <summary>
    /// Returns the specular top-edge rim highlight color for the requested accent style.
    /// </summary>
    public static Color SpecularRimFor(ObsidianSpecularAccent accent) => accent switch
    {
        ObsidianSpecularAccent.Amber => SpecularRimAmber,
        _ => SpecularRimCyan,
    };

    /// <summary>
    /// Returns the 1px outer border color for the requested accent style.
    /// </summary>
    public static Color BorderFor(ObsidianSpecularAccent accent) => accent switch
    {
        ObsidianSpecularAccent.Amber => PaneBorderAmber,
        _ => PaneBorder,
    };
}
