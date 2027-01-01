using Godot;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Compact Obsidian Glass Party pane (F-029.5) embedded below character info in
/// <see cref="CharacterStatsPanel"/>. Displays up to 9 teammates cleanly with each teammate's
/// avatar initial/class badge, name, rank tag (<c>F</c>/<c>M</c>/<c>B</c>), live mini HP &amp; MP bars,
/// and a quick formation rank selector (<c>Front</c> / <c>Mid</c> / <c>Back</c>).
/// </summary>
public partial class PartyPanel : VBoxContainer
{
    /// <summary>Raised when the player selects a tactical rank (emits e.g. <c>party rank front</c>).</summary>
    public event Action<string>? CommandRequested;

    /// <summary>Raised when the local player clicks a formation rank button.</summary>
    public event Action<PartyFormationRank>? LocalRankChanged;

    private const int SectionSeparationPx = 4;
    private const int RowPaddingHPx = 6;
    private const int RowPaddingVPx = 3;
    private const int AvatarBadgeSizePx = 22;
    private const int MiniBarHeightPx = 5;
    private const int NameFontSizePx = 11;
    private const int MetaFontSizePx = 9;
    private const int RankButtonFontSizePx = 10;
    private const int BadgeCornerRadiusPx = 5;

    private readonly IObsidianGlassTheme _theme;
    private readonly List<PartyMemberProto> _members = new();

    private string _localPlayerName = "";
    private PartyFormationRank _localRank = PartyFormationRank.Mid;
    private bool _isLocalLeader;

    private Button _frontRankBtn = null!;
    private Button _midRankBtn = null!;
    private Button _backRankBtn = null!;
    private VBoxContainer _teammatesList = null!;

    /// <summary>Parameterless constructor required by Godot node instantiation.</summary>
    public PartyPanel() : this(ObsidianGlassStyleFactory.Default) { }

    /// <summary>Creates the compact Party panel with injected Obsidian Glass theme service.</summary>
    public PartyPanel(IObsidianGlassTheme theme)
    {
        _theme = theme;
    }

    public override void _Ready()
    {
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        AddThemeConstantOverride("separation", SectionSeparationPx);

        // Quick Formation Rank Selector (Front / Mid / Back)
        var rankRow = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        rankRow.AddThemeConstantOverride("separation", 4);
        AddChild(rankRow);

        var rankCaption = new Label { Text = "Rank:" };
        rankCaption.AddThemeFontSizeOverride("font_size", MetaFontSizePx + 1);
        rankCaption.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
        rankRow.AddChild(rankCaption);

        _frontRankBtn = CreateRankButton("Front", PartyFormationRank.Front, rankRow);
        _midRankBtn = CreateRankButton("Mid", PartyFormationRank.Mid, rankRow);
        _backRankBtn = CreateRankButton("Back", PartyFormationRank.Back, rankRow);

        _teammatesList = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        _teammatesList.AddThemeConstantOverride("separation", 3);
        AddChild(_teammatesList);

        UpdateRankButtonStyles();
        RebuildTeammates();
    }

    /// <summary>Sets the local player's name so they can be identified and excluded from the 9-teammate list.</summary>
    public void SetLocalPlayerName(string playerName)
    {
        _localPlayerName = playerName ?? "";
    }

    /// <summary>
    /// Updates the party roster and live mini HP/MP bars from server <see cref="PartyStateEvent"/>.
    /// Returns the total party member count (minimum 1 for solo display).
    /// </summary>
    public int ApplyPartyState(PartyStateEvent? state, string? localPlayerName = null)
    {
        if (!string.IsNullOrWhiteSpace(localPlayerName))
        {
            _localPlayerName = localPlayerName;
        }

        _members.Clear();
        _isLocalLeader = false;
        if (state is not null && state.Members.Count > 0)
        {
            _members.AddRange(state.Members.Take(PartyRankPositioner.MaxPartySize));

            var selfMember = _members.FirstOrDefault(m =>
                !string.IsNullOrEmpty(_localPlayerName) &&
                m.Name.Equals(_localPlayerName, StringComparison.OrdinalIgnoreCase));
            if (selfMember is not null)
            {
                _localRank = PartyRankPositioner.ParseRank(selfMember.Rank);
                _isLocalLeader = selfMember.IsLeader;
            }
        }

        UpdateRankButtonStyles();
        RebuildTeammates();
        return Math.Max(1, _members.Count);
    }

    private Button CreateRankButton(string label, PartyFormationRank rank, HBoxContainer parent)
    {
        var btn = new Button
        {
            Text = label,
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };
        btn.AddThemeFontSizeOverride("font_size", RankButtonFontSizePx);
        btn.Pressed += () =>
        {
            if (_isLocalLeader && rank != PartyFormationRank.Front) return;
            LocalRankChanged?.Invoke(rank);
            CommandRequested?.Invoke($"party rank {PartyRankPositioner.ToProtocolRank(rank).ToLowerInvariant()}");
        };
        parent.AddChild(btn);
        return btn;
    }

    private void UpdateRankButtonStyles()
    {
        if (_frontRankBtn is null) return;
        _frontRankBtn.Disabled = false;
        _midRankBtn.Disabled = _isLocalLeader;
        _backRankBtn.Disabled = _isLocalLeader;
        _midRankBtn.TooltipText = _isLocalLeader ? "Party leader must remain in Front rank." : "";
        _backRankBtn.TooltipText = _isLocalLeader ? "Party leader must remain in Front rank." : "";
        _theme.StyleButton(_frontRankBtn, primary: _localRank == PartyFormationRank.Front);
        _theme.StyleButton(_midRankBtn, primary: _localRank == PartyFormationRank.Mid);
        _theme.StyleButton(_backRankBtn, primary: _localRank == PartyFormationRank.Back);
    }

    private void RebuildTeammates()
    {
        if (_teammatesList is null) return;
        foreach (Node child in _teammatesList.GetChildren()) child.QueueFree();

        var teammates = _members
            .Where(m => string.IsNullOrEmpty(_localPlayerName) ||
                        !m.Name.Equals(_localPlayerName, StringComparison.OrdinalIgnoreCase))
            .Take(PartyRankPositioner.MaxTeammates)
            .ToList();

        if (teammates.Count == 0)
        {
            var soloLbl = new Label { Text = "No teammates in party." };
            soloLbl.AddThemeFontSizeOverride("font_size", MetaFontSizePx + 1);
            soloLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextDim);
            _teammatesList.AddChild(soloLbl);
            return;
        }

        foreach (var member in teammates)
        {
            _teammatesList.AddChild(CreateTeammateCard(member));
        }
    }

    private Control CreateTeammateCard(PartyMemberProto member)
    {
        var card = new PanelContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        card.AddThemeStyleboxOverride("panel", _theme.CreateInsetCardStyle(
            focused: member.IsLeader,
            cornerRadius: BadgeCornerRadiusPx,
            padH: RowPaddingHPx,
            padV: RowPaddingVPx));

        var row = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        row.AddThemeConstantOverride("separation", 6);
        card.AddChild(row);

        // Avatar initial / class badge
        var avatarBadge = CreateAvatarBadge(member);
        row.AddChild(avatarBadge);

        // Name + live mini HP & MP bars
        var body = new VBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        body.AddThemeConstantOverride("separation", 2);
        row.AddChild(body);

        var topLine = new HBoxContainer { SizeFlagsHorizontal = SizeFlags.ExpandFill };
        topLine.AddThemeConstantOverride("separation", 4);
        body.AddChild(topLine);

        string leaderPrefix = member.IsLeader ? "★ " : "";
        var nameLbl = new Label
        {
            Text = $"{leaderPrefix}{member.Name}",
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
            ClipText = true,
        };
        nameLbl.AddThemeFontSizeOverride("font_size", NameFontSizePx);
        nameLbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        topLine.AddChild(nameLbl);

        var rank = PartyRankPositioner.ParseRank(member.Rank);
        var rankTag = new Label { Text = $"[{PartyRankPositioner.ToShortTag(rank)}]" };
        rankTag.AddThemeFontSizeOverride("font_size", MetaFontSizePx + 1);
        rankTag.AddThemeColorOverride("font_color", ColorForRank(rank));
        topLine.AddChild(rankTag);

        float hpRatio = member.MaxHp > 0 ? Mathf.Clamp((float)member.CurrentHp / member.MaxHp, 0f, 1f) : 0f;
        body.AddChild(CreateMiniBar(hpRatio, ObsidianGlassTokens.HpGradientForRatio(hpRatio).Mid));

        if (member.MaxMana > 0)
        {
            float mpRatio = Mathf.Clamp((float)member.CurrentMana / member.MaxMana, 0f, 1f);
            body.AddChild(CreateMiniBar(mpRatio, ObsidianGlassTokens.ManaLiquidGradient.Mid));
        }

        return card;
    }

    private static Control CreateAvatarBadge(PartyMemberProto member)
    {
        string initial = !string.IsNullOrWhiteSpace(member.Name)
            ? char.ToUpperInvariant(member.Name.Trim()[0]).ToString()
            : "?";
        string classInitial = !string.IsNullOrWhiteSpace(member.ClassName)
            ? char.ToUpperInvariant(member.ClassName.Trim()[0]).ToString()
            : "";

        var badge = new PanelContainer
        {
            CustomMinimumSize = new Vector2(AvatarBadgeSizePx, AvatarBadgeSizePx),
            SizeFlagsVertical = SizeFlags.ShrinkCenter,
        };
        badge.AddThemeStyleboxOverride("panel", new StyleBoxFlat
        {
            BgColor = ObsidianGlassTokens.TabActiveBg,
            BorderColor = member.IsLeader ? ObsidianGlassTokens.AccentAmber : ObsidianGlassTokens.TabActiveBorder,
            BorderWidthTop = 1,
            BorderWidthBottom = 1,
            BorderWidthLeft = 1,
            BorderWidthRight = 1,
            CornerRadiusTopLeft = BadgeCornerRadiusPx,
            CornerRadiusTopRight = BadgeCornerRadiusPx,
            CornerRadiusBottomLeft = BadgeCornerRadiusPx,
            CornerRadiusBottomRight = BadgeCornerRadiusPx,
        });

        var lbl = new Label
        {
            Text = string.IsNullOrEmpty(classInitial) ? initial : $"{initial}{classInitial}",
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center,
        };
        lbl.AddThemeFontSizeOverride("font_size", MetaFontSizePx);
        lbl.AddThemeColorOverride("font_color", ObsidianGlassTokens.TextMain);
        badge.AddChild(lbl);

        return badge;
    }

    private static Control CreateMiniBar(float ratio, Color fillColor)
    {
        var bar = new ProgressBar
        {
            MinValue = 0,
            MaxValue = 1,
            Value = Mathf.Clamp(ratio, 0f, 1f),
            ShowPercentage = false,
            CustomMinimumSize = new Vector2(0, MiniBarHeightPx),
            SizeFlagsHorizontal = SizeFlags.ExpandFill,
        };

        bar.AddThemeStyleboxOverride("background", new StyleBoxFlat
        {
            BgColor = ObsidianGlassTokens.InputBg,
            CornerRadiusTopLeft = 2,
            CornerRadiusTopRight = 2,
            CornerRadiusBottomLeft = 2,
            CornerRadiusBottomRight = 2,
        });
        bar.AddThemeStyleboxOverride("fill", new StyleBoxFlat
        {
            BgColor = fillColor,
            CornerRadiusTopLeft = 2,
            CornerRadiusTopRight = 2,
            CornerRadiusBottomLeft = 2,
            CornerRadiusBottomRight = 2,
        });
        return bar;
    }

    private static Color ColorForRank(PartyFormationRank rank) => rank switch
    {
        PartyFormationRank.Front => ObsidianGlassTokens.AccentRose,
        PartyFormationRank.Back => ObsidianGlassTokens.AccentViolet,
        _ => ObsidianGlassTokens.AccentCyan,
    };
}
