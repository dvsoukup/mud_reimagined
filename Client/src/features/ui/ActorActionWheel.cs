using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

public enum ActionTargetRelation
{
    Self,
    Friendly,
    Hostile,
}

/// <summary>
/// Context-aware radial hover action wheel for BOTH other actors (mobs/NPCs/allies) AND yourself.
/// Quick Cast strictly filters spells by target compatibility:
/// - Self: SELF and BENEFICIAL_SINGLE spells only
/// - Friendly (party members / peaceful NPCs): BENEFICIAL_SINGLE spells only
/// - Hostile (enemies): OFFENSIVE_SINGLE and OFFENSIVE_ROOM_AOE spells only
/// </summary>
public partial class ActorActionWheel : Control
{
    public event Action<string>? CommandTriggered;

    private Control _wheelRoot = null!;

    // Mob/NPC buttons
    private Button _attackBtn = null!;
    private Button _spellBtn = null!;
    private Button _lookBtn = null!;

    // Self buttons
    private Button _restBtn = null!;
    private Button _meditateBtn = null!;
    private Button _selfSpellBtn = null!;
    private Button _selfExamineBtn = null!;

    // Flyout tooltips
    private PanelContainer _attackFlyout = null!;
    private VBoxContainer _attackStylesBox = null!;
    private PanelContainer _spellFlyout = null!;
    private VBoxContainer _spellSlotsBox = null!;
    private PanelContainer _lookFlyout = null!;
    private PanelContainer _selfExamineFlyout = null!;
    private VBoxContainer _selfActionsBox = null!;

    private string _targetName = "";
    private ActionTargetRelation _targetRelation = ActionTargetRelation.Hostile;
    private bool _isSelfMode => _targetRelation == ActionTargetRelation.Self;
    private float _hideGraceTimer;

    // Learned capabilities synced from CharacterStateEvent
    private readonly List<string> _learnedAbilities = new() { "attack" };
    private readonly List<SpellSummaryProto> _knownSpells = new();
    private bool _hasManaPool;
    private bool _hasStealth;
    private bool _canTrain;
    private bool _isResting;
    private bool _isMeditating;

    public bool IsShowing => Visible;

    public override void _Ready()
    {
        MouseFilter = MouseFilterEnum.Ignore;
        Visible = false;

        _wheelRoot = new Control { MouseFilter = MouseFilterEnum.Ignore };
        AddChild(_wheelRoot);

        // --- Mob / NPC Radial Buttons (3 clean icons) ---
        _attackBtn = CreateCircleButton("⚔", new Color(0.92f, 0.24f, 0.22f), new Vector2(-58, -18), "Attack (hover for learned styles)");
        _attackBtn.Pressed += () => FireAndClose($"attack {_targetName}");
        _attackBtn.MouseEntered += () => ShowFlyout(_attackFlyout);
        _wheelRoot.AddChild(_attackBtn);

        _spellBtn = CreateCircleButton("✦", new Color(0.24f, 0.62f, 0.98f), new Vector2(22, -18), "Quick Cast Spells");
        _spellBtn.Pressed += () => ShowFlyout(_spellFlyout);
        _spellBtn.MouseEntered += () => ShowFlyout(_spellFlyout);
        _wheelRoot.AddChild(_spellBtn);

        _lookBtn = CreateCircleButton("👁", new Color(0.22f, 0.78f, 0.72f), new Vector2(-18, 26), "Look / Examine");
        _lookBtn.Pressed += () => FireAndClose($"look {_targetName}");
        _lookBtn.MouseEntered += () => ShowFlyout(_lookFlyout);
        _wheelRoot.AddChild(_lookBtn);

        // --- Self Radial Buttons ---
        _restBtn = CreateCircleButton("⛺", new Color(0.22f, 0.78f, 0.42f), new Vector2(-58, -18), "Rest (3x HP Regen)");
        _restBtn.Pressed += () => FireAndClose("rest");
        _restBtn.MouseEntered += HideFlyouts;
        _wheelRoot.AddChild(_restBtn);

        _meditateBtn = CreateCircleButton("🧘", new Color(0.36f, 0.64f, 0.98f), new Vector2(22, -18), "Meditate (Mana Regen)");
        _meditateBtn.Pressed += () => FireAndClose("meditate");
        _meditateBtn.MouseEntered += HideFlyouts;
        _wheelRoot.AddChild(_meditateBtn);

        _selfSpellBtn = CreateCircleButton("✦", new Color(0.45f, 0.75f, 1.0f), new Vector2(-18, -60), "Quick Self-Cast Spells");
        _selfSpellBtn.Pressed += () => ShowFlyout(_spellFlyout);
        _selfSpellBtn.MouseEntered += () => ShowFlyout(_spellFlyout);
        _wheelRoot.AddChild(_selfSpellBtn);

        _selfExamineBtn = CreateCircleButton("👁", new Color(0.92f, 0.76f, 0.28f), new Vector2(-18, 26), "Examine / Self Actions");
        _selfExamineBtn.Pressed += () => FireAndClose("look me");
        _selfExamineBtn.MouseEntered += () => ShowFlyout(_selfExamineFlyout);
        _wheelRoot.AddChild(_selfExamineBtn);

        // --- Flyouts ---
        _attackFlyout = CreateFlyoutPanel(new Vector2(-212, -56), 148);
        _attackStylesBox = new VBoxContainer();
        _attackStylesBox.AddThemeConstantOverride("separation", 3);
        _attackFlyout.AddChild(_attackStylesBox);
        _wheelRoot.AddChild(_attackFlyout);

        _spellFlyout = CreateFlyoutPanel(new Vector2(66, -56), 182);
        _spellSlotsBox = new VBoxContainer();
        _spellSlotsBox.AddThemeConstantOverride("separation", 3);
        _spellFlyout.AddChild(_spellSlotsBox);
        _wheelRoot.AddChild(_spellFlyout);

        _lookFlyout = CreateFlyoutPanel(new Vector2(28, 18), 132);
        var lookBox = new VBoxContainer();
        lookBox.AddThemeConstantOverride("separation", 3);
        _lookFlyout.AddChild(lookBox);
        AddFlyoutAction(lookBox, "👁 Examine", () => FireAndClose($"look {_targetName}"));
        AddFlyoutAction(lookBox, "⚖ Consider", () => FireAndClose($"consider {_targetName}"));
        _wheelRoot.AddChild(_lookFlyout);

        _selfExamineFlyout = CreateFlyoutPanel(new Vector2(28, 14), 156);
        _selfActionsBox = new VBoxContainer();
        _selfActionsBox.AddThemeConstantOverride("separation", 3);
        _selfExamineFlyout.AddChild(_selfActionsBox);
        _wheelRoot.AddChild(_selfExamineFlyout);

        RebuildAttackStyles();
        RebuildQuickCastSlots();
        RebuildSelfActions();
    }

    public void UpdateCharacterCapabilities(CharacterStateEvent state)
    {
        _learnedAbilities.Clear();
        if (state.CombatAbilities.Count > 0)
            _learnedAbilities.AddRange(state.CombatAbilities);
        else
            _learnedAbilities.Add("attack");

        _knownSpells.Clear();
        _knownSpells.AddRange(state.KnownSpells);

        _hasManaPool = state.MaxMana > 0;
        _hasStealth = state.Stealth > 0;
        _canTrain = state.NextLevelExperience > 0 && state.Experience >= state.NextLevelExperience;
        _isResting = state.IsResting;
        _isMeditating = state.IsMeditating;

        if (_restBtn is not null)
            _restBtn.TooltipText = _isResting ? "Stop Resting" : "Rest (3x HP Regen)";
        if (_meditateBtn is not null)
            _meditateBtn.TooltipText = _isMeditating ? "Stop Meditating" : "Meditate (Mana Regen)";

        RebuildAttackStyles();
        RebuildQuickCastSlots();
        RebuildSelfActions();
    }

    private void RebuildAttackStyles()
    {
        if (_attackStylesBox is null) return;
        foreach (Node child in _attackStylesBox.GetChildren()) child.QueueFree();

        var title = new Label { Text = "LEARNED ATTACKS" };
        title.AddThemeFontSizeOverride("font_size", 10);
        title.AddThemeColorOverride("font_color", new Color(0.98f, 0.72f, 0.50f));
        _attackStylesBox.AddChild(title);

        foreach (var ab in _learnedAbilities)
        {
            string key = ab.ToLowerInvariant();
            string label = key switch
            {
                "attack" => "⚔ Attack",
                "bash" => "🛡 Bash",
                "smash" => "💥 Smash",
                "backstab" => "🗡 Backstab",
                "punch" => "👊 Punch",
                "kick" => "🦶 Kick",
                "jumpkick" => "⚡ Jumpkick",
                _ => $"⚔ {ab}",
            };
            AddFlyoutAction(_attackStylesBox, label, () => FireAndClose($"{key} {_targetName}"));
        }
    }

    private List<SpellSummaryProto> GetEligibleSpellsForRelation(ActionTargetRelation relation)
    {
        return _knownSpells.Where(s =>
        {
            string tt = s.TargetType.ToUpperInvariant();
            return relation switch
            {
                ActionTargetRelation.Self => tt == "SELF" || tt == "BENEFICIAL_SINGLE",
                ActionTargetRelation.Friendly => tt == "BENEFICIAL_SINGLE",
                ActionTargetRelation.Hostile => tt == "OFFENSIVE_SINGLE" || tt == "OFFENSIVE_ROOM_AOE",
                _ => false,
            };
        }).Take(4).ToList();
    }

    private void RebuildQuickCastSlots()
    {
        if (_spellSlotsBox is null) return;
        foreach (Node child in _spellSlotsBox.GetChildren()) child.QueueFree();

        var filtered = GetEligibleSpellsForRelation(_targetRelation);

        string headerText = _targetRelation switch
        {
            ActionTargetRelation.Self => "SELF SPELLS (4 SLOTS)",
            ActionTargetRelation.Friendly => "ALLY SPELLS (4 SLOTS)",
            _ => "OFFENSIVE SPELLS (4 SLOTS)",
        };
        var title = new Label { Text = headerText };
        title.AddThemeFontSizeOverride("font_size", 10);
        title.AddThemeColorOverride("font_color", new Color(0.55f, 0.85f, 1.0f));
        _spellSlotsBox.AddChild(title);

        if (filtered.Count == 0)
        {
            var empty = new Label { Text = "No valid spells for target" };
            empty.AddThemeFontSizeOverride("font_size", 11);
            empty.AddThemeColorOverride("font_color", new Color(0.55f, 0.62f, 0.72f));
            _spellSlotsBox.AddChild(empty);
            return;
        }

        for (int i = 0; i < 4; i++)
        {
            if (i < filtered.Count)
            {
                var sp = filtered[i];
                string shortName = sp.ShortName;
                string tt = sp.TargetType.ToUpperInvariant();
                string label = $"{i + 1}. {sp.Name} ({sp.ManaCost})";
                AddFlyoutAction(_spellSlotsBox, label, () =>
                {
                    string cmd = (_targetRelation == ActionTargetRelation.Self || tt == "OFFENSIVE_ROOM_AOE" || tt == "SELF")
                        ? $"cast {shortName}"
                        : $"cast {shortName} {_targetName}";
                    FireAndClose(cmd);
                });
            }
            else
            {
                var emptySlot = new Label { Text = $"{i + 1}. [Empty Slot]" };
                emptySlot.AddThemeFontSizeOverride("font_size", 11);
                emptySlot.AddThemeColorOverride("font_color", new Color(0.42f, 0.48f, 0.58f));
                _spellSlotsBox.AddChild(emptySlot);
            }
        }
    }

    private void RebuildSelfActions()
    {
        if (_selfActionsBox is null) return;
        foreach (Node child in _selfActionsBox.GetChildren()) child.QueueFree();

        var title = new Label { Text = "SELF ACTIONS" };
        title.AddThemeFontSizeOverride("font_size", 10);
        title.AddThemeColorOverride("font_color", new Color(0.95f, 0.82f, 0.46f));
        _selfActionsBox.AddChild(title);

        AddFlyoutAction(_selfActionsBox, "👁 Examine Self", () => FireAndClose("look me"));
        AddFlyoutAction(_selfActionsBox, "🎒 Inventory", () => FireAndClose("inv"));
        AddFlyoutAction(_selfActionsBox, "📜 Profile & Abilities", () => { FireAndClose("profile"); });
        AddFlyoutAction(_selfActionsBox, "🔍 Search Room", () => FireAndClose("search"));
        if (_hasStealth)
            AddFlyoutAction(_selfActionsBox, "🥷 Sneak", () => FireAndClose("sneak"));
        if (_canTrain)
            AddFlyoutAction(_selfActionsBox, "⬆ Train Level Up!", () => FireAndClose("train"));
    }

    public void ShowForActor(string actorName, ActionTargetRelation relation, Vector2 screenPosInPane)
    {
        bool modeChanged = _targetRelation != relation || _targetName != actorName;
        _targetName = actorName;
        _targetRelation = relation;
        _hideGraceTimer = 0.25f;

        bool isSelf = relation == ActionTargetRelation.Self;
        bool hasValidSpells = GetEligibleSpellsForRelation(relation).Count > 0;

        // Toggle mob/ally buttons vs self buttons
        _attackBtn.Visible = !isSelf;
        _spellBtn.Visible = !isSelf && hasValidSpells;
        _lookBtn.Visible = !isSelf;

        _restBtn.Visible = isSelf;
        _meditateBtn.Visible = isSelf && _hasManaPool;
        _selfSpellBtn.Visible = isSelf && hasValidSpells;
        _selfExamineBtn.Visible = isSelf;

        if (!Visible || modeChanged)
        {
            HideFlyouts();
            RebuildQuickCastSlots();
            Visible = true;
        }

        var clamped = new Vector2(
            Math.Clamp(screenPosInPane.X, 120f, Math.Max(140f, Size.X - 180f)),
            Math.Clamp(screenPosInPane.Y, 90f, Math.Max(110f, Size.Y - 90f))
        );
        _wheelRoot.Position = clamped;
    }

    public bool IsMouseOverWheel(Vector2 localPosInPane)
    {
        if (!Visible) return false;
        var rel = localPosInPane - _wheelRoot.Position;
        Button[] btns = { _attackBtn, _spellBtn, _lookBtn, _restBtn, _meditateBtn, _selfSpellBtn, _selfExamineBtn };
        foreach (var b in btns)
        {
            if (b.Visible && b.GetRect().Grow(16).HasPoint(rel)) return true;
        }
        PanelContainer[] flyouts = { _attackFlyout, _spellFlyout, _lookFlyout, _selfExamineFlyout };
        foreach (var f in flyouts)
        {
            if (f.Visible && f.GetRect().Grow(12).HasPoint(rel)) return true;
        }
        return false;
    }

    public void TickAutoHide(bool pointerOverActorOrWheel, float dt)
    {
        if (!Visible) return;
        if (pointerOverActorOrWheel)
        {
            _hideGraceTimer = 0.28f;
            return;
        }
        _hideGraceTimer -= dt;
        if (_hideGraceTimer <= 0f)
        {
            Visible = false;
            HideFlyouts();
        }
    }

    private void ShowFlyout(PanelContainer target)
    {
        HideFlyouts();
        target.Visible = true;
    }

    private void HideFlyouts()
    {
        if (_attackFlyout is not null) _attackFlyout.Visible = false;
        if (_spellFlyout is not null) _spellFlyout.Visible = false;
        if (_lookFlyout is not null) _lookFlyout.Visible = false;
        if (_selfExamineFlyout is not null) _selfExamineFlyout.Visible = false;
    }

    private void FireAndClose(string command)
    {
        Visible = false;
        HideFlyouts();
        CommandTriggered?.Invoke(command);
    }

    private static Button CreateCircleButton(string icon, Color accent, Vector2 offset, string tooltip)
    {
        var btn = new Button
        {
            Text = icon,
            Position = offset,
            CustomMinimumSize = new Vector2(36, 36),
            Size = new Vector2(36, 36),
            TooltipText = tooltip,
        };
        btn.AddThemeFontSizeOverride("font_size", 16);

        var normal = new StyleBoxFlat
        {
            BgColor = new Color(0.06f, 0.08f, 0.13f, 0.92f),
            BorderColor = accent,
            BorderWidthTop = 2,
            BorderWidthBottom = 2,
            BorderWidthLeft = 2,
            BorderWidthRight = 2,
            CornerRadiusTopLeft = 18,
            CornerRadiusTopRight = 18,
            CornerRadiusBottomLeft = 18,
            CornerRadiusBottomRight = 18,
        };
        var hover = (StyleBoxFlat)normal.Duplicate();
        hover.BgColor = accent.Darkened(0.55f);
        hover.BorderColor = accent.Lightened(0.35f);

        btn.AddThemeStyleboxOverride("normal", normal);
        btn.AddThemeStyleboxOverride("hover", hover);
        btn.AddThemeStyleboxOverride("pressed", hover);
        btn.AddThemeColorOverride("font_color", Colors.White);
        return btn;
    }

    private static PanelContainer CreateFlyoutPanel(Vector2 pos, float minWidth)
    {
        var panel = new PanelContainer
        {
            Position = pos,
            CustomMinimumSize = new Vector2(minWidth, 0),
            Visible = false,
        };
        panel.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = new Color(0.05f, 0.07f, 0.12f, 0.96f),
            BorderColor = new Color(0.35f, 0.50f, 0.70f, 0.92f),
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            CornerRadiusTopLeft = 8,
            CornerRadiusTopRight = 8,
            CornerRadiusBottomLeft = 8,
            CornerRadiusBottomRight = 8,
            ContentMarginLeft = 8,
            ContentMarginRight = 8,
            ContentMarginTop = 6,
            ContentMarginBottom = 6,
        });
        return panel;
    }

    private static void AddFlyoutAction(VBoxContainer parent, string text, Action onClick)
    {
        var btn = new Button
        {
            Text = text,
            Alignment = HorizontalAlignment.Left,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        btn.AddThemeFontSizeOverride("font_size", 11);
        btn.Pressed += onClick;
        parent.AddChild(btn);
    }
}
