using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Top-left pane on the right side of the game window.
/// Displays Character identity, glassy rounded HP bar (with trailing yellow damage slide),
/// glassy rounded Mana/Kai bar, XP bar, core stats, and all active Status Effects
/// (buffs, spells like Barkskin, poison, stuns, etc.) with their source in parentheses.
/// </summary>
public partial class CharacterStatsPanel : PanelContainer
{
    private Label _nameLabel = null!;
    private Label _subLabel = null!;
    private Label _statusBadge = null!;

    private GlassyVitalBar _hpBar = null!;
    private GlassyVitalBar _manaBar = null!;
    private GlassyVitalBar _xpBar = null!;

    private VBoxContainer _statusEffectsList = null!;
    private Label _wealthEncumLabel = null!;

    public override void _Ready()
    {
        var panelStyle = new StyleBoxFlat
        {
            BgColor = new Color(0.055f, 0.072f, 0.105f, 0.98f),
            BorderColor = new Color(0.22f, 0.30f, 0.42f, 0.9f),
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            BorderWidthLeft = 2,
            BorderWidthRight = 1,
            ContentMarginLeft = 10,
            ContentMarginRight = 10,
            ContentMarginTop = 8,
            ContentMarginBottom = 8,
        };
        AddThemeStyleboxOverride("panel", panelStyle);

        var scroll = new ScrollContainer
        {
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            SizeFlagsVertical = SizeFlags.ExpandFill,
            HorizontalScrollMode = ScrollContainer.ScrollMode.Disabled,
        };
        AddChild(scroll);

        var vbox = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        vbox.AddThemeConstantOverride("separation", 6);
        scroll.AddChild(vbox);

        // Header
        var header = new Label { Text = "CHARACTER" };
        header.AddThemeFontSizeOverride("font_size", 11);
        header.AddThemeColorOverride("font_color", new Color(0.58f, 0.68f, 0.80f));
        vbox.AddChild(header);

        _nameLabel = new Label { Text = "Connecting..." };
        _nameLabel.AddThemeFontSizeOverride("font_size", 15);
        _nameLabel.AddThemeColorOverride("font_color", new Color(0.95f, 0.82f, 0.48f));
        vbox.AddChild(_nameLabel);

        _subLabel = new Label { Text = "Level 1 • Neutral • Lives: 9", AutowrapMode = TextServer.AutowrapMode.WordSmart };
        _subLabel.AddThemeFontSizeOverride("font_size", 11);
        _subLabel.AddThemeColorOverride("font_color", new Color(0.74f, 0.82f, 0.90f));
        vbox.AddChild(_subLabel);

        _statusBadge = new Label { Text = "Standing Ready" };
        _statusBadge.AddThemeFontSizeOverride("font_size", 12);
        _statusBadge.AddThemeColorOverride("font_color", new Color(0.29f, 0.87f, 0.50f));
        vbox.AddChild(_statusBadge);

        vbox.AddChild(new HSeparator());

        // Glassy Pill-Rounded HP Bar (with 0.5s yellow damage trail)
        _hpBar = new GlassyVitalBar
        {
            CustomMinimumSize = new Vector2(0, 22),
            EnableDamageTrail = true,
            TopColor = new Color(0.32f, 0.94f, 0.50f),
            BottomColor = new Color(0.08f, 0.54f, 0.24f),
        };
        vbox.AddChild(_hpBar);

        // Glassy Pill-Rounded Mana / Kai Bar
        _manaBar = new GlassyVitalBar
        {
            CustomMinimumSize = new Vector2(0, 22),
            EnableDamageTrail = false,
            TopColor = new Color(0.38f, 0.76f, 1.0f),
            BottomColor = new Color(0.10f, 0.32f, 0.78f),
        };
        vbox.AddChild(_manaBar);

        // Glassy Pill-Rounded XP Bar
        _xpBar = new GlassyVitalBar
        {
            CustomMinimumSize = new Vector2(0, 14),
            EnableDamageTrail = false,
            TopColor = new Color(1.0f, 0.84f, 0.34f),
            BottomColor = new Color(0.68f, 0.44f, 0.08f),
        };
        vbox.AddChild(_xpBar);

        vbox.AddChild(new HSeparator());

        // Dedicated STATUS EFFECTS section (spells, buffs, poison, stuns + source in parentheses)
        var fxHeader = new Label { Text = "STATUS EFFECTS" };
        fxHeader.AddThemeFontSizeOverride("font_size", 11);
        fxHeader.AddThemeColorOverride("font_color", new Color(0.58f, 0.68f, 0.80f));
        vbox.AddChild(fxHeader);

        _statusEffectsList = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _statusEffectsList.AddThemeConstantOverride("separation", 4);
        vbox.AddChild(_statusEffectsList);
        RenderStatusEffects(Array.Empty<ActiveBuffProto>());

        vbox.AddChild(new HSeparator());

        _wealthEncumLabel = new Label { Text = "Wealth: --", AutowrapMode = TextServer.AutowrapMode.WordSmart };
        _wealthEncumLabel.AddThemeFontSizeOverride("font_size", 11);
        _wealthEncumLabel.AddThemeColorOverride("font_color", new Color(0.84f, 0.86f, 0.72f));
        vbox.AddChild(_wealthEncumLabel);
    }

    public void ApplyState(CharacterStateEvent s)
    {
        _nameLabel.Text = $"{s.Name}  (Lv {s.Level})";
        _subLabel.Text = $"{s.RaceName} {s.ClassName} • {s.Title} • {s.AlignmentName} • Lives: {s.Lives}";

        // Status Badge
        if (s.IsUnconscious)
        {
            _statusBadge.Text = "UNCONSCIOUS (Bleeding)";
            _statusBadge.AddThemeColorOverride("font_color", new Color(0.98f, 0.28f, 0.28f));
        }
        else if (s.InCombat)
        {
            _statusBadge.Text = $"⚔ Fighting: {s.CombatTargetName}";
            _statusBadge.AddThemeColorOverride("font_color", new Color(0.98f, 0.78f, 0.20f));
        }
        else if (s.IsResting)
        {
            _statusBadge.Text = "Resting (3x HP Regen)";
            _statusBadge.AddThemeColorOverride("font_color", new Color(0.29f, 0.87f, 0.50f));
        }
        else if (s.IsMeditating)
        {
            _statusBadge.Text = "Meditating (Mana Regen)";
            _statusBadge.AddThemeColorOverride("font_color", new Color(0.45f, 0.75f, 1.0f));
        }
        else if (s.IsSneaking)
        {
            _statusBadge.Text = "Sneaking in Shadows";
            _statusBadge.AddThemeColorOverride("font_color", new Color(0.75f, 0.65f, 0.98f));
        }
        else
        {
            _statusBadge.Text = "Standing Ready";
            _statusBadge.AddThemeColorOverride("font_color", new Color(0.55f, 0.78f, 0.65f));
        }

        // Glassy HP Bar with health-banded gradient + trailing yellow damage slide
        float hpRatio = s.MaxHp > 0 ? (float)s.CurrentHp / s.MaxHp : 0f;
        if (hpRatio > 0.5f)
            _hpBar.SetColors(new Color(0.32f, 0.94f, 0.50f), new Color(0.08f, 0.54f, 0.24f));
        else if (hpRatio > 0.25f)
            _hpBar.SetColors(new Color(1.0f, 0.82f, 0.24f), new Color(0.76f, 0.40f, 0.06f));
        else
            _hpBar.SetColors(new Color(1.0f, 0.36f, 0.36f), new Color(0.64f, 0.08f, 0.12f));
        _hpBar.SetProgress(hpRatio, $"HP  {s.CurrentHp} / {s.MaxHp}", animateTrail: true);

        // Glassy Mana / Kai Bar
        string resLabel = string.IsNullOrEmpty(s.ResourceLabel) ? "MA" : s.ResourceLabel;
        if (s.MaxMana > 0)
        {
            float maRatio = (float)s.CurrentMana / s.MaxMana;
            _manaBar.SetProgress(maRatio, $"{resLabel}  {s.CurrentMana} / {s.MaxMana}", animateTrail: false);
        }
        else
        {
            _manaBar.SetProgress(0f, "MA  0 / 0 (Non-Caster)", animateTrail: false);
        }

        // Glassy XP Bar
        float xpRatio = s.NextLevelExperience > 0 ? (float)s.Experience / s.NextLevelExperience : 0f;
        _xpBar.SetProgress(xpRatio, $"XP {s.Experience:N0} / {s.NextLevelExperience:N0}", animateTrail: false);

        // Status Effects with source in parentheses
        RenderStatusEffects(s.ActiveBuffs);

        _wealthEncumLabel.Text =
            $"Wealth: {FormatCopper(s.TotalCopper)}  •  Encum: {s.Encumbrance}/{s.MaxEncumbrance} ({s.EncumbranceTier})";
    }

    private void RenderStatusEffects(IEnumerable<ActiveBuffProto> effects)
    {
        foreach (Node child in _statusEffectsList.GetChildren()) child.QueueFree();

        var list = effects.ToList();
        if (list.Count == 0)
        {
            var noneLbl = new Label { Text = "None active" };
            noneLbl.AddThemeFontSizeOverride("font_size", 11);
            noneLbl.AddThemeColorOverride("font_color", new Color(0.45f, 0.52f, 0.62f));
            _statusEffectsList.AddChild(noneLbl);
            return;
        }

        foreach (var fx in list)
        {
            bool isPoison = fx.Category.Equals("poison", StringComparison.OrdinalIgnoreCase);
            bool isStun = fx.Category.Equals("stun", StringComparison.OrdinalIgnoreCase);

            var bgCol = fx.Beneficial
                ? new Color(0.08f, 0.22f, 0.34f, 0.90f)
                : isPoison
                    ? new Color(0.14f, 0.28f, 0.10f, 0.92f)
                    : new Color(0.32f, 0.10f, 0.12f, 0.92f);

            var borderCol = fx.Beneficial
                ? new Color(0.32f, 0.72f, 0.98f, 0.85f)
                : isPoison
                    ? new Color(0.56f, 0.92f, 0.24f, 0.90f)
                    : new Color(0.96f, 0.34f, 0.34f, 0.90f);

            var textCol = fx.Beneficial
                ? new Color(0.84f, 0.95f, 1.0f)
                : isPoison
                    ? new Color(0.82f, 1.0f, 0.62f)
                    : new Color(1.0f, 0.80f, 0.80f);

            var badge = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
            badge.AddThemeStyleboxOverride("panel", new StyleBoxFlat
            {
                BgColor = bgCol,
                BorderColor = borderCol,
                BorderWidthLeft = 3,
                BorderWidthTop = 1,
                BorderWidthRight = 1,
                BorderWidthBottom = 1,
                CornerRadiusTopLeft = 6,
                CornerRadiusTopRight = 6,
                CornerRadiusBottomLeft = 6,
                CornerRadiusBottomRight = 6,
                ContentMarginLeft = 7,
                ContentMarginRight = 7,
                ContentMarginTop = 3,
                ContentMarginBottom = 3,
            });

            string sourceText = string.IsNullOrWhiteSpace(fx.SourceName) ? "" : $" ({fx.SourceName})";
            string durationText = fx.RemainingSeconds > 0 ? $"  •  {fx.RemainingSeconds}s" : "";
            string icon = fx.Beneficial ? "✦" : isPoison ? "☠" : isStun ? "⚡" : "▼";

            var lbl = new Label
            {
                Text = $"{icon} {fx.Name}{sourceText}{durationText}",
                AutowrapMode = TextServer.AutowrapMode.WordSmart,
            };
            lbl.AddThemeFontSizeOverride("font_size", 11);
            lbl.AddThemeColorOverride("font_color", textCol);
            badge.AddChild(lbl);

            _statusEffectsList.AddChild(badge);
        }
    }

    private static string FormatCopper(long totalCopper)
    {
        long rem = Math.Max(0, totalCopper);
        long plat = rem / 10_000; rem %= 10_000;
        long gold = rem / 100; rem %= 100;
        long silver = rem / 10; rem %= 10;
        var parts = new List<string>();
        if (plat > 0) parts.Add($"{plat}p");
        if (gold > 0) parts.Add($"{gold}g");
        if (silver > 0) parts.Add($"{silver}s");
        if (rem > 0 || parts.Count == 0) parts.Add($"{rem}c");
        return string.Join(" ", parts);
    }
}
