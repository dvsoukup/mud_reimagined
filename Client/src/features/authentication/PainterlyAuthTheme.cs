using Godot;

namespace MudReimagined.Features.Authentication;

/// <summary>
/// Painterly Twilight &amp; Antique Gold design tokens, ornate Dragon &amp; Runic frame builders,
/// atmospheric dungeon backdrop with drifting torchlight embers, and custom gilded controls
/// for the MUD: Reimagined authentication, character selection, and character creation screens.
/// </summary>
public static class PainterlyAuthTheme
{
    public const string BackdropTexturePath = "res://assets/art/ui/auth/dungeon_behemoth_backdrop.png";
    public const string TitleCrestTexturePath = "res://assets/art/ui/auth/title_crest.png";
    public const string RunicDaisTexturePath = "res://assets/art/ui/auth/runic_dais.png";
    public const string DragonFrameTexturePath = "res://assets/art/ui/auth/dragon_filigree_frame.png";
    public const string RunicFrameTexturePath = "res://assets/art/ui/auth/runic_inscription_frame.png";
    public const string GoldCtaButtonTexturePath = "res://assets/art/ui/auth/gold_cta_button.png";
    public const string RosterPanelFrameTexturePath = "res://assets/art/ui/auth/roster_border_9slice.png";
    public const string HeroCardSelectedTexturePath = "res://assets/art/ui/auth/hero_card_selected.png";
    public const string HeroCardNormalTexturePath = "res://assets/art/ui/auth/hero_card_normal.png";
    public const string HeroesTitleFlourishTexturePath = "res://assets/art/ui/auth/heroes_title_flourish.png";

    // Core Painterly Twilight & Antique Gold Palette
    public static readonly Color TwilightBg = Color.FromHtml("#141926");
    public static readonly Color VelvetSurfaceTop = new(0.141f, 0.173f, 0.239f, 0.90f);      // #242c3d
    public static readonly Color VelvetSurfaceBottom = new(0.090f, 0.110f, 0.157f, 0.95f);   // #171c28
    public static readonly Color VelvetCardBg = new(0.118f, 0.149f, 0.212f, 0.86f);          // #1e2636
    public static readonly Color VelvetCardHoverBg = new(0.165f, 0.204f, 0.282f, 0.92f);     // #2a3448
    public static readonly Color VelvetCardSelectedBg = new(0.243f, 0.204f, 0.141f, 0.94f);  // warm candlelit gold tint
    public static readonly Color InputBg = new(0.082f, 0.106f, 0.157f, 0.92f);
    public static readonly Color InputFocusBg = new(0.118f, 0.149f, 0.216f, 0.97f);

    public static readonly Color AntiqueGold = Color.FromHtml("#c9a466");
    public static readonly Color AntiqueGoldBright = Color.FromHtml("#e8c882");
    public static readonly Color AntiqueGoldMuted = new(0.788f, 0.643f, 0.400f, 0.58f);
    public static readonly Color PatinatedSilver = Color.FromHtml("#8e95a8");
    public static readonly Color CandlelightGlow = Color.FromHtml("#e8b872");
    public static readonly Color ParchmentIvory = Color.FromHtml("#f2eadc");
    public static readonly Color MutedSandstone = Color.FromHtml("#b8ad9c");
    public static readonly Color MistySeaTeal = Color.FromHtml("#6ba8a9");
    public static readonly Color SoftRoseError = Color.FromHtml("#e07a7a");
    public static readonly Color SoftSageSuccess = Color.FromHtml("#7ec49b");
    public static readonly Color BurnishedGoldTop = Color.FromHtml("#cfa052");
    public static readonly Color BurnishedGoldMid = Color.FromHtml("#a87832");
    public static readonly Color BurnishedGoldHover = Color.FromHtml("#dfb366");
    public static readonly Color BurnishedGoldPressed = Color.FromHtml("#8d6124");
    public static readonly Color ShadowSoft = new(0.03f, 0.04f, 0.07f, 0.72f);

    private static Texture2D? _backdropTex;
    private static Texture2D? _titleCrestTex;
    private static Texture2D? _runicDaisTex;
    private static Texture2D? _dragonFrameTex;
    private static Texture2D? _runicFrameTex;
    private static Texture2D? _goldCtaButtonTex;
    private static Texture2D? _rosterPanelFrameTex;
    private static Texture2D? _heroCardSelectedTex;
    private static Texture2D? _heroCardNormalTex;
    private static Texture2D? _heroesTitleFlourishTex;
    private static readonly Dictionary<string, Texture2D?> ClassEmblemCache = new(StringComparer.OrdinalIgnoreCase);

    public static Texture2D? GetClassEmblemTexture(string? className)
    {
        string key = string.IsNullOrWhiteSpace(className) ? "default" : className.Trim().ToLowerInvariant();
        if (ClassEmblemCache.TryGetValue(key, out var cached))
        {
            return cached;
        }

        string path = $"res://assets/art/ui/classes/class_{key}.png";
        var tex = LoadTexture(path) ?? LoadTexture("res://assets/art/ui/classes/class_default.png");
        ClassEmblemCache[key] = tex;
        return tex;
    }

    public static Texture2D? LoadTexture(string path)
    {
        if (ResourceLoader.Exists(path))
        {
            var loaded = GD.Load<Texture2D>(path);
            if (loaded is not null)
            {
                return loaded;
            }
        }

        // Fallback for freshly added PNGs before Godot generates .import sidecars
        string globalPath = ProjectSettings.GlobalizePath(path);
        if (File.Exists(globalPath))
        {
            var img = new Image();
            if (img.Load(globalPath) == Error.Ok)
            {
                return ImageTexture.CreateFromImage(img);
            }
        }

        return null;
    }

    public static Texture2D? BackdropTexture => _backdropTex ??= LoadTexture(BackdropTexturePath);
    public static Texture2D? TitleCrestTexture => _titleCrestTex ??= LoadTexture(TitleCrestTexturePath);
    public static Texture2D? RunicDaisTexture => _runicDaisTex ??= LoadTexture(RunicDaisTexturePath);
    public static Texture2D? DragonFrameTexture => _dragonFrameTex ??= LoadTexture(DragonFrameTexturePath);
    public static Texture2D? RunicFrameTexture => _runicFrameTex ??= LoadTexture(RunicFrameTexturePath);
    public static Texture2D? GoldCtaButtonTexture => _goldCtaButtonTex ??= LoadTexture(GoldCtaButtonTexturePath);
    public static Texture2D? RosterPanelFrameTexture => _rosterPanelFrameTex ??= LoadTexture(RosterPanelFrameTexturePath);
    public static Texture2D? HeroCardSelectedTexture => _heroCardSelectedTex ??= LoadTexture(HeroCardSelectedTexturePath);
    public static Texture2D? HeroCardNormalTexture => _heroCardNormalTex ??= LoadTexture(HeroCardNormalTexturePath);
    public static Texture2D? HeroesTitleFlourishTexture => _heroesTitleFlourishTex ??= LoadTexture(HeroesTitleFlourishTexturePath);

    /// <summary>
    /// Creates an auto-sizing ornate painterly twilight-velvet <see cref="PanelContainer"/> wrapped with our
    /// blended Runic Inscription and/or Dragon &amp; Tail Filigree border frame.
    /// Automatically expands and shrinks to tightly enclose its inner content (e.g. Login, Register, QR Sign-In)
    /// while keeping all decorative frame overlays aligned to the outer bounds.
    /// </summary>
    public static PanelContainer CreateOrnatePanel(
        out MarginContainer contentHost,
        bool includeDragons = true,
        bool includeRunicFrame = true,
        int padH = 38,
        int padV = 30,
        int? padTop = null,
        int? padBottom = null)
    {
        var root = new PanelContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Pass,
        };

        var velvetStyle = CreateVelvetPanelStyle();
        velvetStyle.ContentMarginLeft = 0;
        velvetStyle.ContentMarginRight = 0;
        velvetStyle.ContentMarginTop = 0;
        velvetStyle.ContentMarginBottom = 0;
        root.AddThemeStyleboxOverride("panel", velvetStyle);

        // Zero-minimum-size overlay host stretched by PanelContainer to match exact dynamic bounds
        var frameOverlay = new Control
        {
            CustomMinimumSize = Vector2.Zero,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        root.AddChild(frameOverlay);

        // Runic inscription 9-slice border rail
        if (includeRunicFrame && RunicFrameTexture is not null)
        {
            var runicPatch = new NinePatchRect
            {
                Texture = RunicFrameTexture,
                DrawCenter = false,
                PatchMarginLeft = 62,
                PatchMarginRight = 62,
                PatchMarginTop = 62,
                PatchMarginBottom = 62,
                AxisStretchHorizontal = NinePatchRect.AxisStretchMode.TileFit,
                AxisStretchVertical = NinePatchRect.AxisStretchMode.TileFit,
                Modulate = new Color(1f, 0.96f, 0.90f, 0.88f),
                MouseFilter = Control.MouseFilterEnum.Ignore,
            };
            runicPatch.SetAnchorsAndOffsetsPreset(Control.LayoutPreset.FullRect);
            runicPatch.OffsetLeft = -4;
            runicPatch.OffsetTop = -4;
            runicPatch.OffsetRight = 4;
            runicPatch.OffsetBottom = 4;
            frameOverlay.AddChild(runicPatch);
        }

        // Sculpted Dragon & Tail Filigree corner/edge overlay
        if (includeDragons && DragonFrameTexture is not null)
        {
            var dragonPatch = new NinePatchRect
            {
                Texture = DragonFrameTexture,
                DrawCenter = false,
                PatchMarginLeft = 120,
                PatchMarginRight = 120,
                PatchMarginTop = 186,
                PatchMarginBottom = 94,
                AxisStretchHorizontal = NinePatchRect.AxisStretchMode.Stretch,
                AxisStretchVertical = NinePatchRect.AxisStretchMode.Stretch,
                Modulate = new Color(1f, 0.98f, 0.94f, 0.98f),
                MouseFilter = Control.MouseFilterEnum.Ignore,
            };
            dragonPatch.SetAnchorsAndOffsetsPreset(Control.LayoutPreset.FullRect);
            dragonPatch.OffsetLeft = -22;
            dragonPatch.OffsetTop = -20;
            dragonPatch.OffsetRight = 22;
            dragonPatch.OffsetBottom = 14;
            frameOverlay.AddChild(dragonPatch);
        }

        contentHost = new MarginContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Pass,
        };
        contentHost.AddThemeConstantOverride("margin_left", padH);
        contentHost.AddThemeConstantOverride("margin_right", padH);
        contentHost.AddThemeConstantOverride("margin_top", padTop ?? padV);
        contentHost.AddThemeConstantOverride("margin_bottom", padBottom ?? padV);
        root.AddChild(contentHost);

        return root;
    }

    /// <summary>
    /// Creates the sleek dark velvet-slate panel with thin double antique-gold filigree border
    /// used for the Part B Character Selection "YOUR HEROES" left pane (harmonizing cleanly inside
    /// the full-screen outer Dragon &amp; Runic border without visual clutter).
    /// </summary>
    public static PanelContainer CreateSleekGoldPanel(
        out MarginContainer contentHost,
        int padH = 22,
        int padV = 20)
    {
        var root = new PanelContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Pass,
        };

        var outerStyle = new StyleBoxFlat
        {
            BgColor = new Color(0.086f, 0.114f, 0.165f, 0.90f),
            BorderColor = AntiqueGold,
            BorderWidthLeft = 2,
            BorderWidthRight = 2,
            BorderWidthTop = 2,
            BorderWidthBottom = 2,
            CornerRadiusTopLeft = 6,
            CornerRadiusTopRight = 6,
            CornerRadiusBottomLeft = 6,
            CornerRadiusBottomRight = 6,
            ContentMarginLeft = 0,
            ContentMarginRight = 0,
            ContentMarginTop = 0,
            ContentMarginBottom = 0,
            ShadowColor = new Color(0.02f, 0.03f, 0.06f, 0.78f),
            ShadowSize = 24,
            ShadowOffset = new Vector2(0, 8),
        };
        root.AddThemeStyleboxOverride("panel", outerStyle);

        // Subtle recessed inner filigree hairline border
        var innerTrimHost = new MarginContainer
        {
            CustomMinimumSize = Vector2.Zero,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        innerTrimHost.AddThemeConstantOverride("margin_left", 6);
        innerTrimHost.AddThemeConstantOverride("margin_right", 6);
        innerTrimHost.AddThemeConstantOverride("margin_top", 6);
        innerTrimHost.AddThemeConstantOverride("margin_bottom", 6);
        root.AddChild(innerTrimHost);

        var innerTrim = new Panel { MouseFilter = Control.MouseFilterEnum.Ignore };
        innerTrim.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = new Color(0, 0, 0, 0),
            BorderColor = new Color(AntiqueGoldBright.R, AntiqueGoldBright.G, AntiqueGoldBright.B, 0.36f),
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 4,
            CornerRadiusTopRight = 4,
            CornerRadiusBottomLeft = 4,
            CornerRadiusBottomRight = 4,
        });
        innerTrimHost.AddChild(innerTrim);

        contentHost = new MarginContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Pass,
        };
        contentHost.AddThemeConstantOverride("margin_left", padH);
        contentHost.AddThemeConstantOverride("margin_right", padH);
        contentHost.AddThemeConstantOverride("margin_top", padV);
        contentHost.AddThemeConstantOverride("margin_bottom", padV);
        root.AddChild(contentHost);

        return root;
    }

    /// <summary>
    /// Builds a full-viewport outer Dragon &amp; Tail Filigree + Runic Inscription border frame
    /// that wraps the entire screen on Character Selection and Character Creation.
    /// </summary>
    public static Control CreateFullScreenOuterFrame()
    {
        var frameHost = new Control
        {
            MouseFilter = Control.MouseFilterEnum.Ignore,
            Visible = false,
        };
        frameHost.SetAnchorsAndOffsetsPreset(Control.LayoutPreset.FullRect);

        if (RunicFrameTexture is not null)
        {
            var runic = new NinePatchRect
            {
                Texture = RunicFrameTexture,
                DrawCenter = false,
                PatchMarginLeft = 62,
                PatchMarginRight = 62,
                PatchMarginTop = 62,
                PatchMarginBottom = 62,
                AxisStretchHorizontal = NinePatchRect.AxisStretchMode.TileFit,
                AxisStretchVertical = NinePatchRect.AxisStretchMode.TileFit,
                Modulate = new Color(1f, 0.96f, 0.88f, 0.82f),
                MouseFilter = Control.MouseFilterEnum.Ignore,
            };
            runic.SetAnchorsAndOffsetsPreset(Control.LayoutPreset.FullRect);
            runic.OffsetLeft = 4;
            runic.OffsetTop = 4;
            runic.OffsetRight = -4;
            runic.OffsetBottom = -4;
            frameHost.AddChild(runic);
        }

        if (DragonFrameTexture is not null)
        {
            var dragon = new NinePatchRect
            {
                Texture = DragonFrameTexture,
                DrawCenter = false,
                PatchMarginLeft = 120,
                PatchMarginRight = 120,
                PatchMarginTop = 186,
                PatchMarginBottom = 94,
                AxisStretchHorizontal = NinePatchRect.AxisStretchMode.Stretch,
                AxisStretchVertical = NinePatchRect.AxisStretchMode.Stretch,
                Modulate = new Color(1f, 0.98f, 0.94f, 0.96f),
                MouseFilter = Control.MouseFilterEnum.Ignore,
            };
            dragon.SetAnchorsAndOffsetsPreset(Control.LayoutPreset.FullRect);
            dragon.OffsetLeft = 0;
            dragon.OffsetTop = 0;
            dragon.OffsetRight = 0;
            dragon.OffsetBottom = 0;
            frameHost.AddChild(dragon);
        }

        return frameHost;
    }

    public static StyleBoxFlat CreateVelvetPanelStyle(int radius = 10)
    {
        return new StyleBoxFlat
        {
            BgColor = VelvetSurfaceTop,
            BorderColor = AntiqueGoldMuted,
            BorderWidthLeft = 2,
            BorderWidthRight = 2,
            BorderWidthTop = 2,
            BorderWidthBottom = 2,
            CornerRadiusTopLeft = radius,
            CornerRadiusTopRight = radius,
            CornerRadiusBottomLeft = radius,
            CornerRadiusBottomRight = radius,
            ShadowColor = ShadowSoft,
            ShadowSize = 22,
            ShadowOffset = new Vector2(0, 8),
        };
    }

    public static StyleBoxFlat CreateInsetCardStyle(bool highlighted = false, int radius = 8, int padH = 12, int padV = 8)
    {
        return new StyleBoxFlat
        {
            BgColor = highlighted ? VelvetCardSelectedBg : VelvetCardBg,
            BorderColor = highlighted ? AntiqueGoldBright : new Color(AntiqueGold.R, AntiqueGold.G, AntiqueGold.B, 0.36f),
            BorderWidthLeft = highlighted ? 2 : 1,
            BorderWidthRight = highlighted ? 2 : 1,
            BorderWidthTop = highlighted ? 2 : 1,
            BorderWidthBottom = highlighted ? 2 : 1,
            CornerRadiusTopLeft = radius,
            CornerRadiusTopRight = radius,
            CornerRadiusBottomLeft = radius,
            CornerRadiusBottomRight = radius,
            ContentMarginLeft = padH,
            ContentMarginRight = padH,
            ContentMarginTop = padV,
            ContentMarginBottom = padV,
            ShadowColor = highlighted ? new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, 0.28f) : new Color(0, 0, 0, 0.35f),
            ShadowSize = highlighted ? 12 : 4,
            ShadowOffset = new Vector2(0, 2),
        };
    }

    public static void StyleGildedInput(LineEdit input)
    {
        var normal = new StyleBoxFlat
        {
            BgColor = InputBg,
            BorderColor = new Color(AntiqueGold.R, AntiqueGold.G, AntiqueGold.B, 0.48f),
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 6,
            CornerRadiusTopRight = 6,
            CornerRadiusBottomLeft = 6,
            CornerRadiusBottomRight = 6,
            ContentMarginLeft = 12,
            ContentMarginRight = 12,
            ContentMarginTop = 7,
            ContentMarginBottom = 7,
        };

        var focus = (StyleBoxFlat)normal.Duplicate();
        focus.BgColor = InputFocusBg;
        focus.BorderColor = AntiqueGoldBright;
        focus.BorderWidthLeft = 2;
        focus.BorderWidthRight = 2;
        focus.BorderWidthTop = 2;
        focus.BorderWidthBottom = 2;
        focus.ShadowColor = new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, 0.24f);
        focus.ShadowSize = 8;

        input.AddThemeStyleboxOverride("normal", normal);
        input.AddThemeStyleboxOverride("focus", focus);
        input.AddThemeStyleboxOverride("read_only", normal);
        input.AddThemeColorOverride("font_color", ParchmentIvory);
        input.AddThemeColorOverride("font_placeholder_color", new Color(MutedSandstone.R, MutedSandstone.G, MutedSandstone.B, 0.65f));
        input.AddThemeColorOverride("caret_color", AntiqueGoldBright);
        input.AddThemeColorOverride("selection_color", new Color(AntiqueGold.R, AntiqueGold.G, AntiqueGold.B, 0.35f));
    }

    public static void StylePrimaryCtaButton(Button btn)
    {
        var normal = new StyleBoxFlat
        {
            BgColor = Color.FromHtml("#9e6f28"),
            BorderColor = Color.FromHtml("#f0cf88"),
            BorderWidthLeft = 3,
            BorderWidthRight = 3,
            BorderWidthTop = 2,
            BorderWidthBottom = 3,
            BorderBlend = true,
            CornerRadiusTopLeft = 6,
            CornerRadiusTopRight = 6,
            CornerRadiusBottomLeft = 6,
            CornerRadiusBottomRight = 6,
            ContentMarginLeft = 24,
            ContentMarginRight = 24,
            ContentMarginTop = 10,
            ContentMarginBottom = 10,
            ShadowColor = new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, 0.44f),
            ShadowSize = 16,
            ShadowOffset = new Vector2(0, 3),
        };

        var hover = (StyleBoxFlat)normal.Duplicate();
        hover.BgColor = Color.FromHtml("#be8a36");
        hover.BorderColor = Color.FromHtml("#fff1cc");
        hover.ShadowColor = new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, 0.62f);
        hover.ShadowSize = 20;

        var pressed = (StyleBoxFlat)normal.Duplicate();
        pressed.BgColor = Color.FromHtml("#7d541c");
        pressed.BorderColor = AntiqueGold;
        pressed.ShadowSize = 6;

        var disabled = (StyleBoxFlat)normal.Duplicate();
        disabled.BgColor = new Color(0.24f, 0.22f, 0.20f, 0.70f);
        disabled.BorderColor = new Color(0.45f, 0.40f, 0.34f, 0.45f);
        disabled.ShadowSize = 0;

        btn.AddThemeStyleboxOverride("normal", normal);
        btn.AddThemeStyleboxOverride("hover", hover);
        btn.AddThemeStyleboxOverride("pressed", pressed);
        btn.AddThemeStyleboxOverride("focus", hover);
        btn.AddThemeStyleboxOverride("disabled", disabled);
        btn.AddThemeColorOverride("font_color", Color.FromHtml("#fff6e3"));
        btn.AddThemeColorOverride("font_hover_color", Colors.White);
        btn.AddThemeColorOverride("font_pressed_color", AntiqueGoldBright);
        btn.AddThemeColorOverride("font_disabled_color", new Color(MutedSandstone.R, MutedSandstone.G, MutedSandstone.B, 0.5f));
        btn.AddThemeColorOverride("font_outline_color", new Color(0.18f, 0.11f, 0.04f, 0.85f));
        btn.AddThemeConstantOverride("outline_size", 2);
    }

    /// <summary>
    /// Creates a unified dark-velvet segmented tab bar container matching the Section 3 Login concept,
    /// with seamless inner segments, subtle vertical dividers, and a soft candlelight glow on active/hover.
    /// </summary>
    public static PanelContainer CreateSegmentedTabBar(out HBoxContainer tabsRow)
    {
        var bar = new PanelContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        bar.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = new Color(0.086f, 0.110f, 0.165f, 0.88f),
            BorderColor = new Color(PatinatedSilver.R, PatinatedSilver.G, PatinatedSilver.B, 0.42f),
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 7,
            CornerRadiusTopRight = 7,
            CornerRadiusBottomLeft = 7,
            CornerRadiusBottomRight = 7,
            ContentMarginLeft = 3,
            ContentMarginRight = 3,
            ContentMarginTop = 3,
            ContentMarginBottom = 3,
        });

        tabsRow = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        tabsRow.AddThemeConstantOverride("separation", 0);
        bar.AddChild(tabsRow);
        return bar;
    }

    /// <summary>
    /// Styles a button inside <see cref="CreateSegmentedTabBar"/> with seamless inactive appearance,
    /// soft warm hover glow, and luminous antique-gold candlelight pill when active.
    /// </summary>
    public static void StyleSegmentedTabButton(Button btn, bool active)
    {
        var activeStyle = new StyleBoxFlat
        {
            BgColor = new Color(0.32f, 0.25f, 0.15f, 0.92f),
            BorderColor = Color.FromHtml("#f0cf88"),
            BorderWidthLeft = 2,
            BorderWidthRight = 2,
            BorderWidthTop = 2,
            BorderWidthBottom = 2,
            BorderBlend = true,
            CornerRadiusTopLeft = 5,
            CornerRadiusTopRight = 5,
            CornerRadiusBottomLeft = 5,
            CornerRadiusBottomRight = 5,
            ContentMarginLeft = 12,
            ContentMarginRight = 12,
            ContentMarginTop = 7,
            ContentMarginBottom = 7,
            ShadowColor = new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, 0.55f),
            ShadowSize = 12,
        };

        var inactiveNormal = new StyleBoxFlat
        {
            BgColor = new Color(0, 0, 0, 0),
            CornerRadiusTopLeft = 5,
            CornerRadiusTopRight = 5,
            CornerRadiusBottomLeft = 5,
            CornerRadiusBottomRight = 5,
            ContentMarginLeft = 12,
            ContentMarginRight = 12,
            ContentMarginTop = 7,
            ContentMarginBottom = 7,
        };

        var inactiveHover = new StyleBoxFlat
        {
            BgColor = new Color(0.82f, 0.64f, 0.36f, 0.16f),
            BorderColor = new Color(AntiqueGoldBright.R, AntiqueGoldBright.G, AntiqueGoldBright.B, 0.45f),
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 5,
            CornerRadiusTopRight = 5,
            CornerRadiusBottomLeft = 5,
            CornerRadiusBottomRight = 5,
            ContentMarginLeft = 12,
            ContentMarginRight = 12,
            ContentMarginTop = 7,
            ContentMarginBottom = 7,
            ShadowColor = new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, 0.34f),
            ShadowSize = 10,
        };

        var emptyFocus = new StyleBoxEmpty();

        btn.AddThemeStyleboxOverride("normal", active ? activeStyle : inactiveNormal);
        btn.AddThemeStyleboxOverride("hover", active ? activeStyle : inactiveHover);
        btn.AddThemeStyleboxOverride("pressed", activeStyle);
        btn.AddThemeStyleboxOverride("focus", emptyFocus);
        btn.AddThemeColorOverride("font_color", active ? Color.FromHtml("#fff6e3") : MutedSandstone);
        btn.AddThemeColorOverride("font_hover_color", Color.FromHtml("#fff6e3"));
        btn.AddThemeColorOverride("font_pressed_color", AntiqueGoldBright);
    }

    public static Control CreateVerticalTabDivider()
    {
        var sep = new VSeparator
        {
            SizeFlagsVertical = Control.SizeFlags.ExpandFill,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        sep.AddThemeStyleboxOverride("separator", new StyleBoxLine
        {
            Color = new Color(PatinatedSilver.R, PatinatedSilver.G, PatinatedSilver.B, 0.28f),
            Thickness = 1,
            Vertical = true,
            GrowBegin = -6,
            GrowEnd = -6,
        });
        return sep;
    }

    public static void StyleSecondaryButton(Button btn, bool active = false)
    {
        var normal = new StyleBoxFlat
        {
            BgColor = active ? VelvetCardSelectedBg : VelvetCardBg,
            BorderColor = active ? AntiqueGoldBright : new Color(AntiqueGold.R, AntiqueGold.G, AntiqueGold.B, 0.48f),
            BorderWidthLeft = active ? 2 : 1,
            BorderWidthRight = active ? 2 : 1,
            BorderWidthTop = active ? 2 : 1,
            BorderWidthBottom = active ? 2 : 1,
            CornerRadiusTopLeft = 6,
            CornerRadiusTopRight = 6,
            CornerRadiusBottomLeft = 6,
            CornerRadiusBottomRight = 6,
            ContentMarginLeft = 12,
            ContentMarginRight = 12,
            ContentMarginTop = 7,
            ContentMarginBottom = 7,
            ShadowColor = active ? new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, 0.25f) : new Color(0, 0, 0, 0.3f),
            ShadowSize = active ? 10 : 3,
        };

        var hover = (StyleBoxFlat)normal.Duplicate();
        hover.BgColor = active ? VelvetCardSelectedBg : VelvetCardHoverBg;
        hover.BorderColor = AntiqueGoldBright;

        var pressed = (StyleBoxFlat)normal.Duplicate();
        pressed.BgColor = new Color(0.28f, 0.23f, 0.16f, 0.96f);

        var disabled = (StyleBoxFlat)normal.Duplicate();
        disabled.BgColor = new Color(0.10f, 0.12f, 0.17f, 0.55f);
        disabled.BorderColor = new Color(PatinatedSilver.R, PatinatedSilver.G, PatinatedSilver.B, 0.22f);
        disabled.ShadowSize = 0;

        btn.AddThemeStyleboxOverride("normal", normal);
        btn.AddThemeStyleboxOverride("hover", hover);
        btn.AddThemeStyleboxOverride("pressed", pressed);
        btn.AddThemeStyleboxOverride("focus", hover);
        btn.AddThemeStyleboxOverride("disabled", disabled);
        btn.AddThemeColorOverride("font_color", active ? AntiqueGoldBright : ParchmentIvory);
        btn.AddThemeColorOverride("font_hover_color", Colors.White);
        btn.AddThemeColorOverride("font_pressed_color", AntiqueGoldBright);
        btn.AddThemeColorOverride("font_disabled_color", new Color(MutedSandstone.R, MutedSandstone.G, MutedSandstone.B, 0.4f));
    }

    public static void StyleOptionButton(OptionButton option)
    {
        var normal = new StyleBoxFlat
        {
            BgColor = Color.FromHtml("#3d301d"),
            BorderColor = Color.FromHtml("#dfb970"),
            BorderWidthLeft = 2,
            BorderWidthRight = 2,
            BorderWidthTop = 2,
            BorderWidthBottom = 2,
            BorderBlend = true,
            CornerRadiusTopLeft = 6,
            CornerRadiusTopRight = 6,
            CornerRadiusBottomLeft = 6,
            CornerRadiusBottomRight = 6,
            ContentMarginLeft = 12,
            ContentMarginRight = 12,
            ContentMarginTop = 6,
            ContentMarginBottom = 6,
            ShadowColor = new Color(0.02f, 0.02f, 0.03f, 0.45f),
            ShadowSize = 6,
            ShadowOffset = new Vector2(0, 2),
        };

        var hover = (StyleBoxFlat)normal.Duplicate();
        hover.BgColor = Color.FromHtml("#524026");
        hover.BorderColor = Color.FromHtml("#fff0c4");
        hover.ShadowColor = new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, 0.36f);
        hover.ShadowSize = 10;

        var pressed = (StyleBoxFlat)normal.Duplicate();
        pressed.BgColor = Color.FromHtml("#2e2314");

        option.MouseDefaultCursorShape = Control.CursorShape.PointingHand;
        option.AddThemeStyleboxOverride("normal", normal);
        option.AddThemeStyleboxOverride("hover", hover);
        option.AddThemeStyleboxOverride("pressed", pressed);
        option.AddThemeStyleboxOverride("focus", hover);
        option.AddThemeColorOverride("font_color", Color.FromHtml("#fff5df"));
        option.AddThemeColorOverride("font_hover_color", Colors.White);
        option.AddThemeColorOverride("font_pressed_color", AntiqueGoldBright);

        var popup = option.GetPopup();
        if (popup is not null)
        {
            var popupStyle = new StyleBoxFlat
            {
                BgColor = new Color(0.088f, 0.114f, 0.165f, 0.98f),
                BorderColor = AntiqueGoldBright,
                BorderWidthLeft = 2,
                BorderWidthRight = 2,
                BorderWidthTop = 2,
                BorderWidthBottom = 2,
                CornerRadiusTopLeft = 6,
                CornerRadiusTopRight = 6,
                CornerRadiusBottomLeft = 6,
                CornerRadiusBottomRight = 6,
                ContentMarginLeft = 6,
                ContentMarginRight = 6,
                ContentMarginTop = 6,
                ContentMarginBottom = 6,
            };
            var hoverStyle = new StyleBoxFlat
            {
                BgColor = Color.FromHtml("#4b3920"),
                CornerRadiusTopLeft = 4,
                CornerRadiusTopRight = 4,
                CornerRadiusBottomLeft = 4,
                CornerRadiusBottomRight = 4,
            };
            popup.AddThemeStyleboxOverride("panel", popupStyle);
            popup.AddThemeStyleboxOverride("hover", hoverStyle);
            popup.AddThemeColorOverride("font_color", ParchmentIvory);
            popup.AddThemeColorOverride("font_hover_color", Color.FromHtml("#fff5df"));
        }
    }

    public static Control CreateGoldDivider()
    {
        var sep = new HSeparator
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
        };
        sep.AddThemeStyleboxOverride("separator", new StyleBoxLine
        {
            Color = new Color(AntiqueGold.R, AntiqueGold.G, AntiqueGold.B, 0.34f),
            Thickness = 1,
            GrowBegin = -4,
            GrowEnd = -4,
        });
        return sep;
    }

    public static PanelContainer CreatePerkBadge(string text, Color accentColor)
    {
        var panel = new PanelContainer
        {
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        panel.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = new Color(accentColor.R * 0.34f, accentColor.G * 0.34f, accentColor.B * 0.34f, 0.88f),
            BorderColor = new Color(
                Mathf.Lerp(accentColor.R, AntiqueGoldBright.R, 0.45f),
                Mathf.Lerp(accentColor.G, AntiqueGoldBright.G, 0.45f),
                Mathf.Lerp(accentColor.B, AntiqueGoldBright.B, 0.45f),
                0.82f),
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 4,
            CornerRadiusTopRight = 4,
            CornerRadiusBottomLeft = 4,
            CornerRadiusBottomRight = 4,
            ContentMarginLeft = 9,
            ContentMarginRight = 9,
            ContentMarginTop = 3,
            ContentMarginBottom = 3,
            ShadowColor = new Color(0, 0, 0, 0.38f),
            ShadowSize = 3,
        });

        var lbl = new Label
        {
            Text = text,
            MouseFilter = Control.MouseFilterEnum.Ignore,
        };
        lbl.AddThemeFontSizeOverride("font_size", 11);
        lbl.AddThemeColorOverride("font_color", ParchmentIvory);
        panel.AddChild(lbl);
        return panel;
    }

    /// <summary>
    /// Creates a centered antique-gold section divider header (e.g. "── ◆ REALM ◆ ──") matching the concept art.
    /// </summary>
    public static HBoxContainer CreateSectionBanner(string title)
    {
        var row = new HBoxContainer
        {
            SizeFlagsHorizontal = Control.SizeFlags.ExpandFill,
            Alignment = BoxContainer.AlignmentMode.Center,
        };
        row.AddThemeConstantOverride("separation", 8);

        row.AddChild(CreateGoldDivider());

        var lbl = new Label
        {
            Text = $"◆  {title}  ◆",
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        lbl.AddThemeFontSizeOverride("font_size", 12);
        lbl.AddThemeColorOverride("font_color", AntiqueGoldBright);
        row.AddChild(lbl);

        row.AddChild(CreateGoldDivider());
        return row;
    }

    /// <summary>
    /// Styles a sculpted rounded velvet-and-gold pill button for Realm selectors, Reset, and Back buttons
    /// matching the concept art (radiant honeyed-amber with golden bloom when active; deep plum-velvet
    /// with antique-gold beveled rim when inactive).
    /// </summary>
    public static void StylePillButton(Button btn, bool active)
    {
        var normal = new StyleBoxFlat
        {
            BgColor = active ? Color.FromHtml("#b07b29") : Color.FromHtml("#22243a"),
            BorderColor = active ? Color.FromHtml("#ffe8a6") : Color.FromHtml("#cfa962"),
            BorderWidthLeft = 2,
            BorderWidthRight = 2,
            BorderWidthTop = 2,
            BorderWidthBottom = 2,
            BorderBlend = true,
            CornerRadiusTopLeft = 16,
            CornerRadiusTopRight = 16,
            CornerRadiusBottomLeft = 16,
            CornerRadiusBottomRight = 16,
            ContentMarginLeft = 16,
            ContentMarginRight = 16,
            ContentMarginTop = 6,
            ContentMarginBottom = 6,
            ShadowColor = active
                ? new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, 0.56f)
                : new Color(0.02f, 0.02f, 0.05f, 0.55f),
            ShadowSize = active ? 14 : 6,
            ShadowOffset = new Vector2(0, 2),
        };

        var hover = (StyleBoxFlat)normal.Duplicate();
        hover.BgColor = active ? Color.FromHtml("#c78e34") : Color.FromHtml("#2e314d");
        hover.BorderColor = Color.FromHtml("#fff3cc");
        hover.ShadowColor = new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, active ? 0.68f : 0.34f);
        hover.ShadowSize = active ? 18 : 10;

        var pressed = (StyleBoxFlat)normal.Duplicate();
        pressed.BgColor = active ? Color.FromHtml("#8a5d1c") : Color.FromHtml("#1a1c2e");

        btn.MouseDefaultCursorShape = Control.CursorShape.PointingHand;
        btn.AddThemeStyleboxOverride("normal", normal);
        btn.AddThemeStyleboxOverride("hover", hover);
        btn.AddThemeStyleboxOverride("pressed", pressed);
        btn.AddThemeStyleboxOverride("focus", hover);
        btn.AddThemeColorOverride("font_color", active ? Colors.White : Color.FromHtml("#f5ecd9"));
        btn.AddThemeColorOverride("font_hover_color", Colors.White);
        btn.AddThemeColorOverride("font_pressed_color", AntiqueGoldBright);
        btn.AddThemeColorOverride("font_outline_color", new Color(0.10f, 0.07f, 0.04f, 0.85f));
        btn.AddThemeConstantOverride("outline_size", 1);
    }

    /// <summary>
    /// Styles a circular antique-bronze "-" / "+" stat button matching the Right Panel concept art.
    /// </summary>
    public static void StyleCircularStatButton(Button btn)
    {
        var normal = new StyleBoxFlat
        {
            BgColor = new Color(0.24f, 0.19f, 0.13f, 0.95f),
            BorderColor = AntiqueGold,
            BorderWidthLeft = 2,
            BorderWidthRight = 2,
            BorderWidthTop = 2,
            BorderWidthBottom = 2,
            CornerRadiusTopLeft = 14,
            CornerRadiusTopRight = 14,
            CornerRadiusBottomLeft = 14,
            CornerRadiusBottomRight = 14,
            ContentMarginLeft = 0,
            ContentMarginRight = 0,
            ContentMarginTop = 0,
            ContentMarginBottom = 0,
        };

        var hover = (StyleBoxFlat)normal.Duplicate();
        hover.BgColor = new Color(0.38f, 0.29f, 0.17f, 0.98f);
        hover.BorderColor = Color.FromHtml("#fff0c4");
        hover.ShadowColor = new Color(CandlelightGlow.R, CandlelightGlow.G, CandlelightGlow.B, 0.42f);
        hover.ShadowSize = 8;

        var pressed = (StyleBoxFlat)normal.Duplicate();
        pressed.BgColor = new Color(0.18f, 0.14f, 0.09f, 0.98f);

        var disabled = (StyleBoxFlat)normal.Duplicate();
        disabled.BgColor = new Color(0.11f, 0.13f, 0.18f, 0.60f);
        disabled.BorderColor = new Color(PatinatedSilver.R, PatinatedSilver.G, PatinatedSilver.B, 0.25f);

        btn.MouseDefaultCursorShape = Control.CursorShape.PointingHand;
        btn.AddThemeStyleboxOverride("normal", normal);
        btn.AddThemeStyleboxOverride("hover", hover);
        btn.AddThemeStyleboxOverride("pressed", pressed);
        btn.AddThemeStyleboxOverride("focus", hover);
        btn.AddThemeStyleboxOverride("disabled", disabled);
        btn.AddThemeColorOverride("font_color", AntiqueGoldBright);
        btn.AddThemeColorOverride("font_hover_color", Colors.White);
        btn.AddThemeColorOverride("font_disabled_color", new Color(MutedSandstone.R, MutedSandstone.G, MutedSandstone.B, 0.35f));
    }

    /// <summary>
    /// Creates an ornate gold-trimmed recessed tray for Race Perks, Class Abilities, or Level 1 Derived Stats.
    /// </summary>
    public static StyleBoxFlat CreateGildedTrayStyle(int padH = 12, int padV = 10)
    {
        return new StyleBoxFlat
        {
            BgColor = new Color(0.082f, 0.118f, 0.165f, 0.92f),
            BorderColor = new Color(AntiqueGold.R, AntiqueGold.G, AntiqueGold.B, 0.62f),
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            CornerRadiusTopLeft = 7,
            CornerRadiusTopRight = 7,
            CornerRadiusBottomLeft = 7,
            CornerRadiusBottomRight = 7,
            ContentMarginLeft = padH,
            ContentMarginRight = padH,
            ContentMarginTop = padV,
            ContentMarginBottom = padV,
            ShadowColor = new Color(0, 0, 0, 0.42f),
            ShadowSize = 6,
            ShadowOffset = new Vector2(0, 2),
        };
    }
}

/// <summary>
/// Full-viewport painterly dungeon behemoth battle watermark with soft twilight scrim,
/// subtle radial vignette, gentle mouse parallax, and drifting torchlight ember motes.
/// </summary>
public partial class PainterlyDungeonBackdrop : Control
{
    private TextureRect? _bgRect;
    private float _time;
    private Vector2 _parallaxOffset;
    private bool _sanctuaryStageEnabled;
    private float _stageCenterXRatio = 0.70f;
    private float _stageFootYRatio = 0.78f;
    private readonly EmberMote[] _embers = new EmberMote[34];

    /// <summary>
    /// Enables or disables the baked-in floor runic sanctuary pedestal and faint descending beam of light
    /// used on Character Selection and Character Creation.
    /// </summary>
    public void SetSanctuaryStage(bool enabled, float centerXRatio = 0.70f, float footYRatio = 0.78f)
    {
        _sanctuaryStageEnabled = enabled;
        _stageCenterXRatio = centerXRatio;
        _stageFootYRatio = footYRatio;
        QueueRedraw();
    }

    private struct EmberMote
    {
        public float X;
        public float Y;
        public float SpeedY;
        public float DriftPhase;
        public float Radius;
        public float Alpha;
    }

    public override void _Ready()
    {
        SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        MouseFilter = MouseFilterEnum.Stop;
        ClipContents = true;

        var solidFallback = new ColorRect
        {
            Color = PainterlyAuthTheme.TwilightBg,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        solidFallback.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        AddChild(solidFallback);

        if (PainterlyAuthTheme.BackdropTexture is not null)
        {
            _bgRect = new TextureRect
            {
                Texture = PainterlyAuthTheme.BackdropTexture,
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCovered,
                Modulate = new Color(0.92f, 0.90f, 0.95f, 0.96f),
                MouseFilter = MouseFilterEnum.Ignore,
            };
            _bgRect.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
            _bgRect.OffsetLeft = -14;
            _bgRect.OffsetTop = -14;
            _bgRect.OffsetRight = 14;
            _bgRect.OffsetBottom = 14;
            AddChild(_bgRect);
        }

        // Soft twilight atmospheric watermark wash so overlaid UI reads effortlessly
        var scrim = new ColorRect
        {
            Color = new Color(0.075f, 0.095f, 0.145f, 0.34f),
            MouseFilter = MouseFilterEnum.Ignore,
        };
        scrim.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        AddChild(scrim);

        var rng = new Random(4049);
        for (int i = 0; i < _embers.Length; i++)
        {
            _embers[i] = new EmberMote
            {
                X = (float)rng.NextDouble(),
                Y = (float)rng.NextDouble(),
                SpeedY = 0.012f + (float)rng.NextDouble() * 0.024f,
                DriftPhase = (float)(rng.NextDouble() * Mathf.Tau),
                Radius = 1.4f + (float)rng.NextDouble() * 2.2f,
                Alpha = 0.25f + (float)rng.NextDouble() * 0.45f,
            };
        }
    }

    public override void _Process(double delta)
    {
        if (!IsVisibleInTree()) return;
        float dt = (float)delta;
        _time += dt;

        // Gentle cursor parallax on the dungeon backdrop
        if (_bgRect is not null && Size.X > 1 && Size.Y > 1)
        {
            Vector2 mouse = GetLocalMousePosition();
            Vector2 norm = new Vector2((mouse.X / Size.X) - 0.5f, (mouse.Y / Size.Y) - 0.5f);
            Vector2 target = new Vector2(-norm.X * 14f, -norm.Y * 10f);
            _parallaxOffset = _parallaxOffset.Lerp(target, Math.Min(1f, dt * 3.5f));
            _bgRect.OffsetLeft = -14 + _parallaxOffset.X;
            _bgRect.OffsetRight = 14 + _parallaxOffset.X;
            _bgRect.OffsetTop = -14 + _parallaxOffset.Y;
            _bgRect.OffsetBottom = 14 + _parallaxOffset.Y;
        }

        for (int i = 0; i < _embers.Length; i++)
        {
            _embers[i].Y -= _embers[i].SpeedY * dt;
            if (_embers[i].Y < -0.04f)
            {
                _embers[i].Y = 1.04f;
                _embers[i].X = (_embers[i].X + 0.37f) % 1.0f;
            }
        }

        QueueRedraw();
    }

    public override void _Draw()
    {
        Vector2 sz = Size;
        if (sz.X <= 1 || sz.Y <= 1) return;

        // Soft top and bottom painterly vignette bands
        DrawRect(new Rect2(0, 0, sz.X, sz.Y * 0.16f), new Color(0.05f, 0.06f, 0.10f, 0.42f));
        DrawRect(new Rect2(0, sz.Y * 0.84f, sz.X, sz.Y * 0.16f), new Color(0.05f, 0.06f, 0.10f, 0.48f));

        // Grounded floor runic pedestal + faint descending beam of light (Character Select & Creation)
        if (_sanctuaryStageEnabled)
        {
            DrawSanctuaryFloorPedestalAndBeam(sz);
        }

        // Drifting warm torchlight embers
        for (int i = 0; i < _embers.Length; i++)
        {
            var e = _embers[i];
            float sway = Mathf.Sin(_time * 1.15f + e.DriftPhase) * 14f;
            float flicker = 0.65f + 0.35f * Mathf.Sin(_time * 3.1f + e.DriftPhase * 2f);
            Vector2 pos = new(e.X * sz.X + sway, e.Y * sz.Y);
            float a = e.Alpha * flicker;

            DrawCircle(pos, e.Radius * 2.6f, new Color(0.95f, 0.68f, 0.34f, a * 0.22f));
            DrawCircle(pos, e.Radius, new Color(1.0f, 0.86f, 0.58f, a));
        }
    }

    private void DrawSanctuaryFloorPedestalAndBeam(Vector2 sz)
    {
        float cx = sz.X * _stageCenterXRatio;
        float footY = sz.Y * _stageFootYRatio;
        float daisW = Math.Clamp(sz.X * 0.34f, 320f, 520f);
        float daisH = daisW * 0.40f;
        float pulse = 0.86f + 0.14f * Mathf.Sin(_time * 1.6f);

        // 1. Faint ethereal volumetric beam of light descending from the upper dungeon vault onto the avatar
        float topW = daisW * 0.44f;
        float botW = daisW * 0.82f;
        var outerBeam = new Vector2[]
        {
            new(cx - topW * 0.65f, 0f),
            new(cx + topW * 0.65f, 0f),
            new(cx + botW * 0.62f, footY + daisH * 0.12f),
            new(cx - botW * 0.62f, footY + daisH * 0.12f),
        };
        DrawColoredPolygon(outerBeam, new Color(0.92f, 0.84f, 0.66f, 0.055f * pulse));

        var innerBeam = new Vector2[]
        {
            new(cx - topW * 0.34f, 0f),
            new(cx + topW * 0.34f, 0f),
            new(cx + botW * 0.36f, footY + daisH * 0.08f),
            new(cx - botW * 0.36f, footY + daisH * 0.08f),
        };
        DrawColoredPolygon(innerBeam, new Color(0.98f, 0.90f, 0.72f, 0.075f * pulse));

        // 2. Ground ambient occlusion & warm torchlight floor bounce around the stone dais
        DrawSoftEllipse(new Vector2(cx, footY + daisH * 0.12f), daisW * 0.62f, daisH * 0.52f, new Color(0.03f, 0.04f, 0.07f, 0.54f));
        DrawSoftEllipse(new Vector2(cx, footY + daisH * 0.02f), daisW * 0.54f, daisH * 0.44f, new Color(0.94f, 0.72f, 0.38f, 0.16f * pulse));

        // 3. Baked-in perspective stone runic pedestal recessed into the dungeon flagstones
        var daisTex = PainterlyAuthTheme.RunicDaisTexture;
        if (daisTex is not null)
        {
            var daisRect = new Rect2(cx - daisW * 0.5f, footY - daisH * 0.44f, daisW, daisH);
            DrawTextureRect(daisTex, daisRect, false, new Color(0.92f, 0.88f, 0.82f, 0.90f));
        }

        // 4. Soft radiant rune ring glow on top surface of the dais
        DrawSoftEllipse(new Vector2(cx, footY - daisH * 0.02f), daisW * 0.34f, daisH * 0.22f, new Color(1.0f, 0.85f, 0.52f, 0.14f * pulse));
    }

    private void DrawSoftEllipse(Vector2 center, float rx, float ry, Color color)
    {
        const int segs = 32;
        var pts = new Vector2[segs];
        for (int i = 0; i < segs; i++)
        {
            float a = (i / (float)segs) * Mathf.Tau;
            pts[i] = new Vector2(center.X + Mathf.Cos(a) * rx, center.Y + Mathf.Sin(a) * ry);
        }
        DrawColoredPolygon(pts, color);
    }
}

/// <summary>
/// Glowing honeyed-amber Creation Points (CP) orb drawn with antique-gold filigree bezel.
/// </summary>
public partial class PainterlyCpOrbControl : Control
{
    private int _remainingCp = 100;
    private int _maxCp = 100;
    private float _pulseTime;
    private Label _valueLabel = null!;
    private Label _captionLabel = null!;

    public PainterlyCpOrbControl()
    {
        CustomMinimumSize = new Vector2(104, 104);
        SizeFlagsHorizontal = SizeFlags.ShrinkCenter;
    }

    public override void _Ready()
    {
        var center = new CenterContainer();
        center.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        AddChild(center);

        var stack = new VBoxContainer { Alignment = BoxContainer.AlignmentMode.Center };
        stack.AddThemeConstantOverride("separation", -2);
        center.AddChild(stack);

        _valueLabel = new Label
        {
            Text = _remainingCp.ToString(),
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        _valueLabel.AddThemeFontSizeOverride("font_size", 26);
        _valueLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.ParchmentIvory);
        stack.AddChild(_valueLabel);

        _captionLabel = new Label
        {
            Text = "CP LEFT",
            HorizontalAlignment = HorizontalAlignment.Center,
        };
        _captionLabel.AddThemeFontSizeOverride("font_size", 10);
        _captionLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.AntiqueGoldBright);
        stack.AddChild(_captionLabel);
    }

    public void SetCp(int remaining, int max)
    {
        _remainingCp = remaining;
        _maxCp = Math.Max(1, max);
        if (_valueLabel is not null)
        {
            _valueLabel.Text = remaining.ToString();
            _valueLabel.AddThemeColorOverride("font_color",
                remaining == 0 ? PainterlyAuthTheme.SoftSageSuccess : PainterlyAuthTheme.ParchmentIvory);
        }
        if (_captionLabel is not null)
        {
            _captionLabel.Text = remaining == 0 ? "READY" : "CP LEFT";
        }
        QueueRedraw();
    }

    public override void _Process(double delta)
    {
        if (!IsVisibleInTree()) return;
        _pulseTime += (float)delta;
        QueueRedraw();
    }

    public override void _Draw()
    {
        Vector2 c = Size * 0.5f;
        float r = Math.Min(Size.X, Size.Y) * 0.42f;
        float pulse = 0.85f + 0.15f * Mathf.Sin(_pulseTime * 2.2f);
        float fillRatio = Mathf.Clamp((float)_remainingCp / _maxCp, 0f, 1f);

        // Outer ambient bloom
        Color glowColor = _remainingCp == 0
            ? new Color(0.49f, 0.77f, 0.61f, 0.24f * pulse)
            : new Color(0.91f, 0.72f, 0.44f, 0.30f * pulse);
        DrawCircle(c, r + 9f, glowColor);
        DrawCircle(c, r + 4f, new Color(glowColor.R, glowColor.G, glowColor.B, glowColor.A * 1.4f));

        // Orb interior
        Color coreColor = _remainingCp == 0
            ? new Color(0.18f, 0.34f, 0.28f, 0.95f)
            : new Color(0.55f + 0.25f * fillRatio, 0.38f + 0.20f * fillRatio, 0.16f, 0.96f);
        DrawCircle(c, r, coreColor);

        // Inner painterly highlight crescent
        DrawCircle(c + new Vector2(-r * 0.24f, -r * 0.28f), r * 0.36f, new Color(1f, 0.94f, 0.78f, 0.22f));

        // Antique gold filigree ring
        DrawArc(c, r, 0f, Mathf.Tau, 48, PainterlyAuthTheme.AntiqueGoldBright, 2.6f, antialiased: true);
        DrawArc(c, r + 3.5f, 0f, Mathf.Tau, 48, new Color(PainterlyAuthTheme.AntiqueGold.R, PainterlyAuthTheme.AntiqueGold.G, PainterlyAuthTheme.AntiqueGold.B, 0.55f), 1.2f, antialiased: true);
    }
}

/// <summary>
/// Painterly stat progress bar showing allocated attribute within its racial [min..max] range,
/// shifting smoothly from misty sea-teal → honeyed amber-gold → warm crimson as the stat climbs,
/// with a glowing slider bead and an inline progressive CP tier cost tag ("1 CP" / "2 CP" / "3 CP").
/// </summary>
public partial class PainterlyStatBar : Control
{
    private float _ratio = 0.2f;
    private int _nextCpCost = 1;
    private bool _atMax;
    private Label? _costLabel;

    public PainterlyStatBar()
    {
        CustomMinimumSize = new Vector2(96, 18);
        SizeFlagsVertical = SizeFlags.ShrinkCenter;
    }

    public override void _Ready()
    {
        _costLabel = new Label
        {
            Text = "1 CP",
            HorizontalAlignment = HorizontalAlignment.Right,
            VerticalAlignment = VerticalAlignment.Center,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        _costLabel.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        _costLabel.OffsetRight = -5;
        _costLabel.AddThemeFontSizeOverride("font_size", 10);
        _costLabel.AddThemeColorOverride("font_color", PainterlyAuthTheme.AntiqueGoldBright);
        AddChild(_costLabel);
    }

    public void SetRangeValue(int value, int min, int max, int nextCpCost = 1)
    {
        float span = Math.Max(1, max - min);
        _ratio = Mathf.Clamp((value - min) / span, 0.04f, 1f);
        _nextCpCost = nextCpCost;
        _atMax = value >= max;
        if (_costLabel is not null)
        {
            _costLabel.Text = _atMax ? "MAX" : $"{_nextCpCost} CP";
            _costLabel.AddThemeColorOverride("font_color",
                _atMax ? PainterlyAuthTheme.SoftSageSuccess
                : (_nextCpCost >= 3 ? Color.FromHtml("#f08070")
                : (_nextCpCost == 2 ? PainterlyAuthTheme.CandlelightGlow : PainterlyAuthTheme.AntiqueGoldBright)));
        }
        QueueRedraw();
    }

    public override void _Draw()
    {
        float w = Size.X;
        float h = Size.Y;
        if (w < 30 || h < 8) return;

        // Recessed dark bar track with gilded antique-bronze border
        var trackRect = new Rect2(0, 2, w, h - 4);
        DrawRect(trackRect, new Color(0.06f, 0.085f, 0.13f, 0.94f));
        DrawRect(trackRect, new Color(PainterlyAuthTheme.AntiqueGold.R, PainterlyAuthTheme.AntiqueGold.G, PainterlyAuthTheme.AntiqueGold.B, 0.55f), filled: false, width: 1.2f);

        // Reserve right 34px inside bar for the crisp "1 CP" / "2 CP" label
        float barAreaW = Math.Max(14f, w - 36f);
        float fillW = Math.Max(4f, barAreaW * _ratio);
        float fillY = 4f;
        float fillH = Math.Max(4f, h - 8f);

        // Multi-segment smooth color progression: Sea-Teal -> Honeyed Amber -> Warm Crimson
        Color teal = Color.FromHtml("#56a5a6");
        Color amber = Color.FromHtml("#e6b04c");
        Color crimson = Color.FromHtml("#d94e45");

        const int slices = 16;
        float sliceW = fillW / slices;
        for (int i = 0; i < slices; i++)
        {
            float t = ((i + 0.5f) / slices) * _ratio;
            Color c = t < 0.55f
                ? teal.Lerp(amber, t / 0.55f)
                : amber.Lerp(crimson, (t - 0.55f) / 0.45f);
            DrawRect(new Rect2(2f + i * sliceW, fillY, sliceW + 0.6f, fillH), c);
        }

        // Upper liquid sheen highlight
        DrawRect(new Rect2(2f, fillY, fillW, Math.Max(1.5f, fillH * 0.34f)), new Color(1f, 0.98f, 0.90f, 0.34f));

        // Glowing golden slider bead at the tip of the filled bar
        float beadX = Math.Min(2f + fillW, w - 36f);
        float beadY = h * 0.5f;
        Color tipColor = _ratio < 0.55f
            ? teal.Lerp(amber, _ratio / 0.55f)
            : amber.Lerp(crimson, (_ratio - 0.55f) / 0.45f);
        DrawCircle(new Vector2(beadX, beadY), 5.2f, new Color(tipColor.R, tipColor.G, tipColor.B, 0.35f));
        DrawCircle(new Vector2(beadX, beadY), 3.3f, Color.FromHtml("#ffe8ad"));
    }
}

/// <summary>
/// Custom-drawn ornate burnished-gold plaque button with pointed diamond endcaps,
/// intricate woven gold wire filigree mesh on both ends, inner beveled antique-gold trim,
/// and warm candlelight hover bloom matching the Section 3 Login concept artwork.
/// Uses a behind-parent backdrop canvas so Godot's native Button text always renders crisply on top.
/// </summary>
public partial class PainterlyGoldButton : Button
{
    private float _hoverBlend;
    private GoldPlaqueBackdrop _backdrop = null!;

    public PainterlyGoldButton()
    {
        CustomMinimumSize = new Vector2(268, 50);
        MouseDefaultCursorShape = CursorShape.PointingHand;

        var empty = new StyleBoxEmpty
        {
            ContentMarginLeft = 36,
            ContentMarginRight = 36,
            ContentMarginTop = 8,
            ContentMarginBottom = 8,
        };
        AddThemeStyleboxOverride("normal", empty);
        AddThemeStyleboxOverride("hover", empty);
        AddThemeStyleboxOverride("pressed", empty);
        AddThemeStyleboxOverride("focus", empty);
        AddThemeStyleboxOverride("disabled", empty);

        AddThemeColorOverride("font_color", Color.FromHtml("#fff7e6"));
        AddThemeColorOverride("font_hover_color", Colors.White);
        AddThemeColorOverride("font_pressed_color", PainterlyAuthTheme.AntiqueGoldBright);
        AddThemeColorOverride("font_disabled_color", new Color(0.72f, 0.68f, 0.62f, 0.55f));
        AddThemeColorOverride("font_outline_color", new Color(0.18f, 0.10f, 0.03f, 0.94f));
        AddThemeConstantOverride("outline_size", 3);

        _backdrop = new GoldPlaqueBackdrop(this)
        {
            ShowBehindParent = true,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        _backdrop.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
        AddChild(_backdrop);
        ButtonDown += () => _backdrop.QueueRedraw();
        ButtonUp += () => _backdrop.QueueRedraw();
    }

    public override void _Process(double delta)
    {
        if (!IsVisibleInTree()) return;
        float target = (!Disabled && (IsHovered() || HasFocus())) ? 1f : 0f;
        if (Math.Abs(_hoverBlend - target) > 0.005f)
        {
            _hoverBlend = Mathf.Lerp(_hoverBlend, target, Math.Min(1f, (float)delta * 10f));
            _backdrop.QueueRedraw();
        }
    }

    public override void _Notification(int what)
    {
        base._Notification(what);
        if (what == NotificationResized || what == NotificationThemeChanged || what == NotificationVisibilityChanged)
        {
            _backdrop?.QueueRedraw();
        }
    }

    private partial class GoldPlaqueBackdrop : Control
    {
        private readonly PainterlyGoldButton _owner;

        public GoldPlaqueBackdrop(PainterlyGoldButton owner)
        {
            _owner = owner;
        }

        public override void _Draw()
        {
            Vector2 sz = Size;
            if (sz.X < 40 || sz.Y < 20) return;

            bool disabled = _owner.Disabled;
            bool pressed = _owner.ButtonPressed;
            float hover = _owner._hoverBlend;

            var tex = PainterlyAuthTheme.GoldCtaButtonTexture;
            if (tex is not null)
            {
                // Soft warm candlelight halo behind the authentic Section 3 painted gold plaque
                if (!disabled)
                {
                    float glowA = 0.18f + hover * 0.30f;
                    DrawTextureRect(tex, new Rect2(-4f, -4f, sz.X + 8f, sz.Y + 8f), false,
                        new Color(1.0f, 0.85f, 0.52f, glowA));
                }

                Color tint = disabled
                    ? new Color(0.55f, 0.52f, 0.48f, 0.68f)
                    : (pressed
                        ? new Color(0.84f, 0.78f, 0.70f, 1f)
                        : new Color(1.0f + hover * 0.16f, 0.98f + hover * 0.14f, 0.94f + hover * 0.10f, 1f));

                DrawTextureRect(tex, new Rect2(Vector2.Zero, sz), false, tint);
                return;
            }

            DrawRect(new Rect2(Vector2.Zero, sz), PainterlyAuthTheme.BurnishedGoldMid);
        }
    }
}

/// <summary>
/// Clean Part B "YOUR HEROES" roster panel built with a smooth dark twilight-teal canvas
/// and a crisp non-stretching 9-slice hand-painted antique-gold filigree border (<c>roster_border_9slice.png</c>).
/// </summary>
public partial class PainterlyRosterFramePanel : PanelContainer
{
    public PainterlyRosterFramePanel(out MarginContainer contentHost, int padH = 28, int padV = 28)
    {
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        SizeFlagsVertical = SizeFlags.ExpandFill;
        MouseFilter = MouseFilterEnum.Pass;

        AddThemeStyleboxOverride("panel", new StyleBoxEmpty());

        // Smooth dark twilight-teal backdrop inset cleanly inside the gold filigree rail
        var bgMargin = new MarginContainer
        {
            CustomMinimumSize = Vector2.Zero,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        bgMargin.AddThemeConstantOverride("margin_left", 9);
        bgMargin.AddThemeConstantOverride("margin_right", 9);
        bgMargin.AddThemeConstantOverride("margin_top", 16);
        bgMargin.AddThemeConstantOverride("margin_bottom", 8);
        AddChild(bgMargin);

        var bgPanel = new Panel { MouseFilter = MouseFilterEnum.Ignore };
        bgPanel.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = new Color(0.068f, 0.114f, 0.158f, 0.93f),
            CornerRadiusTopLeft = 4,
            CornerRadiusTopRight = 4,
            CornerRadiusBottomLeft = 4,
            CornerRadiusBottomRight = 4,
            ShadowColor = new Color(0.01f, 0.02f, 0.04f, 0.72f),
            ShadowSize = 24,
            ShadowOffset = new Vector2(0, 8),
        });
        bgMargin.AddChild(bgPanel);

        // Crisp 9-slice hand-painted antique-gold corner scrolls + thin gold rails (never stretches corners!)
        if (PainterlyAuthTheme.RosterPanelFrameTexture is not null)
        {
            var borderOverlay = new Control
            {
                CustomMinimumSize = Vector2.Zero,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            AddChild(borderOverlay);

            var ninePatch = new NinePatchRect
            {
                Texture = PainterlyAuthTheme.RosterPanelFrameTexture,
                DrawCenter = false,
                PatchMarginLeft = 64,
                PatchMarginRight = 64,
                PatchMarginTop = 64,
                PatchMarginBottom = 64,
                AxisStretchHorizontal = NinePatchRect.AxisStretchMode.Stretch,
                AxisStretchVertical = NinePatchRect.AxisStretchMode.Stretch,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            ninePatch.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
            borderOverlay.AddChild(ninePatch);
        }

        contentHost = new MarginContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Pass,
        };
        contentHost.AddThemeConstantOverride("margin_left", padH);
        contentHost.AddThemeConstantOverride("margin_right", padH);
        contentHost.AddThemeConstantOverride("margin_top", padV);
        contentHost.AddThemeConstantOverride("margin_bottom", padV);
        AddChild(contentHost);
    }
}

/// <summary>
/// Ornate antique-gold horizontal flourish divider with center diamond &amp; symmetrical curls (matching Part B).
/// </summary>
public partial class PainterlyFiligreeDivider : Control
{
    public PainterlyFiligreeDivider()
    {
        CustomMinimumSize = new Vector2(0, 14);
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        MouseFilter = MouseFilterEnum.Ignore;
    }

    public override void _Draw()
    {
        float w = Size.X;
        float cy = Size.Y * 0.5f;
        float cx = w * 0.5f;
        if (w < 40f) return;

        Color lineCol = new(PainterlyAuthTheme.AntiqueGold.R, PainterlyAuthTheme.AntiqueGold.G, PainterlyAuthTheme.AntiqueGold.B, 0.55f);
        Color bright = PainterlyAuthTheme.AntiqueGoldBright;

        DrawLine(new Vector2(8f, cy), new Vector2(cx - 20f, cy), lineCol, 1.2f, antialiased: true);
        DrawLine(new Vector2(cx + 20f, cy), new Vector2(w - 8f, cy), lineCol, 1.2f, antialiased: true);

        // Symmetrical delicate curls flanking center diamond
        DrawArc(new Vector2(cx - 13f, cy), 4.5f, Mathf.Pi * 0.2f, Mathf.Pi * 1.4f, 12, bright, 1.3f, antialiased: true);
        DrawArc(new Vector2(cx + 13f, cy), 4.5f, -Mathf.Pi * 0.4f, Mathf.Pi * 0.8f, 12, bright, 1.3f, antialiased: true);

        var d = new Vector2[]
        {
            new(cx, cy - 4.5f),
            new(cx + 6f, cy),
            new(cx, cy + 4.5f),
            new(cx - 6f, cy),
        };
        DrawColoredPolygon(d, bright);
    }
}

/// <summary>
/// Part B painterly hero roster card using crisp 9-slice hand-painted textures
/// (<c>hero_card_selected.png</c> / <c>hero_card_normal.png</c>) so notched gold corners stay razor-sharp
/// at every width, paired with the circular painted class emblem and warm candlelight selection glow.
/// </summary>
public partial class PainterlyHeroRosterCard : PanelContainer
{
    private readonly bool _selected;
    private readonly Action _onPressed;
    private readonly NinePatchRect? _cardPatch;
    private readonly NinePatchRect? _glowPatch;

    public PainterlyHeroRosterCard(
        string heroName,
        string subtitle,
        Texture2D? emblemTexture,
        bool selected,
        Action onPressed)
    {
        _selected = selected;
        _onPressed = onPressed;

        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        CustomMinimumSize = new Vector2(0, 74);
        AddThemeStyleboxOverride("panel", new StyleBoxEmpty());

        var tex = selected ? PainterlyAuthTheme.HeroCardSelectedTexture : PainterlyAuthTheme.HeroCardNormalTexture;
        if (tex is not null)
        {
            var bgHost = new Control
            {
                CustomMinimumSize = Vector2.Zero,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            AddChild(bgHost);

            if (selected)
            {
                _glowPatch = new NinePatchRect
                {
                    Texture = tex,
                    PatchMarginLeft = 24,
                    PatchMarginRight = 24,
                    PatchMarginTop = 18,
                    PatchMarginBottom = 18,
                    Modulate = new Color(1.0f, 0.85f, 0.50f, 0.28f),
                    MouseFilter = MouseFilterEnum.Ignore,
                };
                _glowPatch.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
                _glowPatch.OffsetLeft = -3;
                _glowPatch.OffsetTop = -3;
                _glowPatch.OffsetRight = 3;
                _glowPatch.OffsetBottom = 3;
                bgHost.AddChild(_glowPatch);
            }

            _cardPatch = new NinePatchRect
            {
                Texture = tex,
                PatchMarginLeft = 24,
                PatchMarginRight = 24,
                PatchMarginTop = 18,
                PatchMarginBottom = 18,
                Modulate = Colors.White,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            _cardPatch.SetAnchorsAndOffsetsPreset(LayoutPreset.FullRect);
            bgHost.AddChild(_cardPatch);
        }

        var pad = new MarginContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        pad.AddThemeConstantOverride("margin_left", 14);
        pad.AddThemeConstantOverride("margin_right", 14);
        pad.AddThemeConstantOverride("margin_top", 10);
        pad.AddThemeConstantOverride("margin_bottom", 10);
        AddChild(pad);

        var row = new HBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        row.AddThemeConstantOverride("separation", 14);
        pad.AddChild(row);

        if (emblemTexture is not null)
        {
            var emblem = new TextureRect
            {
                Texture = emblemTexture,
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                CustomMinimumSize = new Vector2(52, 52),
                SizeFlagsVertical = SizeFlags.ShrinkCenter,
                MouseFilter = MouseFilterEnum.Ignore,
            };
            row.AddChild(emblem);
        }

        var textVBox = new VBoxContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ShrinkCenter,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        textVBox.AddThemeConstantOverride("separation", 2);
        row.AddChild(textVBox);

        var nameLbl = new Label
        {
            Text = heroName,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        nameLbl.AddThemeFontSizeOverride("font_size", 17);
        nameLbl.AddThemeColorOverride("font_color", selected ? Colors.White : PainterlyAuthTheme.ParchmentIvory);
        nameLbl.AddThemeColorOverride("font_outline_color", new Color(0.06f, 0.05f, 0.03f, 0.80f));
        nameLbl.AddThemeConstantOverride("outline_size", 1);
        textVBox.AddChild(nameLbl);

        var subLbl = new Label
        {
            Text = subtitle,
            MouseFilter = MouseFilterEnum.Ignore,
        };
        subLbl.AddThemeFontSizeOverride("font_size", 12);
        subLbl.AddThemeColorOverride("font_color", selected ? PainterlyAuthTheme.AntiqueGoldBright : PainterlyAuthTheme.MutedSandstone);
        textVBox.AddChild(subLbl);

        var emptyBox = new StyleBoxEmpty();
        var hitBtn = new Button
        {
            Flat = true,
            FocusMode = FocusModeEnum.None,
            MouseDefaultCursorShape = CursorShape.PointingHand,
        };
        hitBtn.AddThemeStyleboxOverride("normal", emptyBox);
        hitBtn.AddThemeStyleboxOverride("hover", emptyBox);
        hitBtn.AddThemeStyleboxOverride("pressed", emptyBox);
        hitBtn.AddThemeStyleboxOverride("hover_pressed", emptyBox);
        hitBtn.AddThemeStyleboxOverride("focus", emptyBox);
        hitBtn.AddThemeStyleboxOverride("disabled", emptyBox);
        hitBtn.MouseEntered += () =>
        {
            if (_cardPatch is not null) _cardPatch.Modulate = new Color(1.14f, 1.11f, 1.06f, 1f);
        };
        hitBtn.MouseExited += () =>
        {
            if (_cardPatch is not null) _cardPatch.Modulate = Colors.White;
        };
        hitBtn.Pressed += () => _onPressed();
        AddChild(hitBtn);
    }
}
