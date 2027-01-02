using MudReimagined.Features.UI;
using MudReimagined.Protocol;

namespace MudReimagined.Features.Automation;

/// <summary>
/// Per-character Party Automation &amp; Formation settings hosted in the "Party" character settings tab.
/// Covers Formation, Combat targeting rules, Party Buff upkeep, Party Healing, and Auto-Invite QoL.
/// </summary>
public sealed class PartyAutomationSettings
{
    public const int DefaultPartyHealThresholdPercent = 75;
    public const int DefaultCriticalPartyHealThresholdPercent = 35;
    public const int DefaultBuffMinManaPercent = 20;
    public const int DefaultLowManaAnnouncePercent = 15;
    public const int DefaultPlannedPartySize = 4;

    // -------------------------------------------------------------------------
    // Formation
    // -------------------------------------------------------------------------

    /// <summary>Preferred tactical formation rank when in a party ("Front", "Mid", or "Back").</summary>
    public PartyFormationRank PreferredRank { get; set; } = PartyFormationRank.Mid;

    /// <summary>Automatically issues <c>party rank &lt;rank&gt;</c> when joining a party or rebalanced (if not leader).</summary>
    public bool AutoMaintainPreferredRank { get; set; } = true;

    // -------------------------------------------------------------------------
    // Combat
    // -------------------------------------------------------------------------

    /// <summary>Target the exact enemy the party leader is currently attacking.</summary>
    public bool AttackLeaderTarget { get; set; } = true;

    /// <summary>Wait to engage until all other same-room party members are already in combat.</summary>
    public bool AttackLastInParty { get; set; }

    /// <summary>Pick the last listed eligible hostile enemy in the room instead of the first.</summary>
    public bool AttackLastListedEnemy { get; set; }

    /// <summary>Prefer an eligible hostile enemy that no other party member is currently attacking.</summary>
    public bool AttackDifferentEnemy { get; set; }

    /// <summary>Evaluate room enemies and priority lists in reverse order.</summary>
    public bool AttackInReverseOrder { get; set; }

    /// <summary>Hold fire until the party leader has engaged in combat.</summary>
    public bool WaitForLeaderToEngage { get; set; }

    /// <summary>Only initiate combat when in the same room as the party leader.</summary>
    public bool OnlyAttackInLeaderRoom { get; set; } = true;

    // -------------------------------------------------------------------------
    // Party Buffs
    // -------------------------------------------------------------------------

    /// <summary>Ordered list of party buff spell short names to keep applied across the party.</summary>
    public List<string> PartyBuffSpells { get; set; } = new();

    /// <summary>Minimum mana percentage required before casting party buffs (reserves mana for heals).</summary>
    public int BuffMinManaPercent { get; set; } = DefaultBuffMinManaPercent;

    /// <summary>Whether to include self when rotating single-target party buffs.</summary>
    public bool IncludeSelfInPartyBuffs { get; set; } = true;

    /// <summary>Skip casting party buffs while in active melee combat (beneficial spells break melee auto-combat).</summary>
    public bool SkipBuffsInCombat { get; set; }

    /// <summary>Planned party size used in the UI sustainability calculator when solo (2..10).</summary>
    public int PlannedPartySize { get; set; } = DefaultPlannedPartySize;

    // -------------------------------------------------------------------------
    // Party Healing
    // -------------------------------------------------------------------------

    /// <summary>Automatically heal injured party members using <see cref="PartyHealSpellName"/>.</summary>
    public bool AutoHealPartyEnabled { get; set; }

    /// <summary>Short name of the standard party healing spell.</summary>
    public string PartyHealSpellName { get; set; } = string.Empty;

    /// <summary>HP percentage at or below which standard party healing triggers.</summary>
    public int PartyHealThresholdPercent { get; set; } = DefaultPartyHealThresholdPercent;

    /// <summary>Automatically cast an emergency critical heal when a party member drops critically low.</summary>
    public bool CriticalPartyHealEnabled { get; set; }

    /// <summary>Short name of the emergency / critical party healing spell.</summary>
    public string CriticalPartyHealSpellName { get; set; } = string.Empty;

    /// <summary>HP percentage at or below which critical party healing triggers (highest priority).</summary>
    public int CriticalPartyHealThresholdPercent { get; set; } = DefaultCriticalPartyHealThresholdPercent;

    /// <summary>Automatically cure poisoned party members using <see cref="PartyCurePoisonSpellName"/>.</summary>
    public bool AutoCurePartyPoisonEnabled { get; set; }

    /// <summary>Short name of the cure-poison spell used on party members.</summary>
    public string PartyCurePoisonSpellName { get; set; } = string.Empty;

    /// <summary>Prioritize the party leader and Front-rank tanks when multiple teammates need healing.</summary>
    public bool PrioritizeLeaderHealing { get; set; } = true;

    // -------------------------------------------------------------------------
    // Invites & Other Party QoL
    // -------------------------------------------------------------------------

    /// <summary>Automatically accept party invitations when permitted by the allowlist or allow-anyone setting.</summary>
    public bool AutoJoinOnInvite { get; set; }

    /// <summary>Case-insensitive list of character names whose party invitations will be auto-accepted.</summary>
    public List<string> AutoJoinAllowList { get; set; } = new();

    /// <summary>When enabled alongside <see cref="AutoJoinOnInvite"/>, auto-accepts invites from any player (overrides allowlist).</summary>
    public bool AllowJoinAnyone { get; set; }

    /// <summary>Automatically decline party invites from players not on the allowlist (when auto-join is on and allow-anyone is off).</summary>
    public bool AutoDeclineUnlistedInvites { get; set; }

    /// <summary>Announce low mana warnings in party chat when mana drops below <see cref="LowManaAnnounceThresholdPercent"/>.</summary>
    public bool AnnounceLowManaInPartyChat { get; set; }

    /// <summary>Mana percentage threshold for low-mana party chat announcements.</summary>
    public int LowManaAnnounceThresholdPercent { get; set; } = DefaultLowManaAnnouncePercent;

    /// <summary>Creates a deep copy of these party settings.</summary>
    public PartyAutomationSettings Clone() => new()
    {
        PreferredRank = PreferredRank,
        AutoMaintainPreferredRank = AutoMaintainPreferredRank,
        AttackLeaderTarget = AttackLeaderTarget,
        AttackLastInParty = AttackLastInParty,
        AttackLastListedEnemy = AttackLastListedEnemy,
        AttackDifferentEnemy = AttackDifferentEnemy,
        AttackInReverseOrder = AttackInReverseOrder,
        WaitForLeaderToEngage = WaitForLeaderToEngage,
        OnlyAttackInLeaderRoom = OnlyAttackInLeaderRoom,
        PartyBuffSpells = new List<string>(PartyBuffSpells),
        BuffMinManaPercent = BuffMinManaPercent,
        IncludeSelfInPartyBuffs = IncludeSelfInPartyBuffs,
        SkipBuffsInCombat = SkipBuffsInCombat,
        PlannedPartySize = PlannedPartySize,
        AutoHealPartyEnabled = AutoHealPartyEnabled,
        PartyHealSpellName = PartyHealSpellName,
        PartyHealThresholdPercent = PartyHealThresholdPercent,
        CriticalPartyHealEnabled = CriticalPartyHealEnabled,
        CriticalPartyHealSpellName = CriticalPartyHealSpellName,
        CriticalPartyHealThresholdPercent = CriticalPartyHealThresholdPercent,
        AutoCurePartyPoisonEnabled = AutoCurePartyPoisonEnabled,
        PartyCurePoisonSpellName = PartyCurePoisonSpellName,
        PrioritizeLeaderHealing = PrioritizeLeaderHealing,
        AutoJoinOnInvite = AutoJoinOnInvite,
        AutoJoinAllowList = new List<string>(AutoJoinAllowList),
        AllowJoinAnyone = AllowJoinAnyone,
        AutoDeclineUnlistedInvites = AutoDeclineUnlistedInvites,
        AnnounceLowManaInPartyChat = AnnounceLowManaInPartyChat,
        LowManaAnnounceThresholdPercent = LowManaAnnounceThresholdPercent,
    };
}

/// <summary>
/// Classifies known spells from <see cref="SpellSummaryProto"/> into party-eligible Buff, Heal, and Cure-Poison categories.
/// </summary>
public static class PartySpellClassifier
{
    /// <summary>
    /// Returns true if the spell can be cast on other party members or affects the entire party/room beneficially.
    /// </summary>
    public static bool CanTargetParty(SpellSummaryProto spell)
    {
        if (spell is null) return false;
        if (spell.IsPartyWide) return true;
        string target = spell.TargetType ?? string.Empty;
        return target.Equals("BENEFICIAL_SINGLE", StringComparison.OrdinalIgnoreCase)
            || target.Contains("PARTY", StringComparison.OrdinalIgnoreCase)
            || (target.Contains("BENEFICIAL", StringComparison.OrdinalIgnoreCase)
                && target.Contains("AOE", StringComparison.OrdinalIgnoreCase));
    }

    /// <summary>
    /// Returns true if the spell is a party-targetable buff (single-target beneficial buff or room-wide party buff).
    /// Excludes pure heals and cure-poison spells.
    /// </summary>
    public static bool IsPartyBuffSpell(SpellSummaryProto spell)
    {
        if (!CanTargetParty(spell)) return false;

        string effect = spell.EffectKind ?? string.Empty;
        if (!string.IsNullOrWhiteSpace(effect))
        {
            return effect.StartsWith("BUFF_", StringComparison.OrdinalIgnoreCase);
        }

        // Fallback when connected to an older server without effect_kind populated:
        string lower = (spell.Name ?? string.Empty).ToLowerInvariant();
        if (lower.Contains("cure") || lower.Contains("heal") || lower.Contains("mend"))
        {
            return false;
        }
        return true;
    }

    /// <summary>
    /// Returns true if the spell is a party-targetable healing spell.
    /// </summary>
    public static bool IsPartyHealSpell(SpellSummaryProto spell)
    {
        if (!CanTargetParty(spell)) return false;

        string effect = spell.EffectKind ?? string.Empty;
        if (!string.IsNullOrWhiteSpace(effect))
        {
            return effect.Equals("HEAL", StringComparison.OrdinalIgnoreCase);
        }

        string lower = (spell.Name ?? string.Empty).ToLowerInvariant();
        return !lower.Contains("poison")
            && (lower.Contains("cure") || lower.Contains("heal") || lower.Contains("mend"));
    }

    /// <summary>
    /// Returns true if the spell is a party-targetable cure-poison spell.
    /// </summary>
    public static bool IsPartyCurePoisonSpell(SpellSummaryProto spell)
    {
        if (!CanTargetParty(spell)) return false;

        string effect = spell.EffectKind ?? string.Empty;
        if (!string.IsNullOrWhiteSpace(effect))
        {
            return effect.Equals("CURE_POISON", StringComparison.OrdinalIgnoreCase);
        }

        string lower = (spell.Name ?? string.Empty).ToLowerInvariant();
        return lower.Contains("cure poison") || (spell.ShortName ?? string.Empty).Equals("cpoi", StringComparison.OrdinalIgnoreCase);
    }
}

/// <summary>
/// Parses server party invitation terminal messages and decides whether to auto-accept or auto-decline.
/// </summary>
public static class PartyInviteEvaluator
{
    private const string InviteMarker = " has invited you to join their party.";

    /// <summary>
    /// Attempts to extract the inviting player's name from a server terminal line.
    /// </summary>
    public static bool TryExtractInviterName(string terminalLine, out string inviterName)
    {
        inviterName = string.Empty;
        if (string.IsNullOrWhiteSpace(terminalLine)) return false;

        int idx = terminalLine.IndexOf(InviteMarker, StringComparison.OrdinalIgnoreCase);
        if (idx <= 0) return false;

        string candidate = terminalLine[..idx].Trim();
        if (string.IsNullOrWhiteSpace(candidate)) return false;

        inviterName = candidate;
        return true;
    }

    /// <summary>
    /// Evaluates a party invitation from <paramref name="inviterName"/> against <paramref name="settings"/>.
    /// Returns <c>"party accept"</c>, <c>"party decline"</c>, or <c>null</c> to leave it for manual action.
    /// </summary>
    public static string? EvaluateInvite(string inviterName, PartyAutomationSettings settings)
    {
        if (settings is null || !settings.AutoJoinOnInvite || string.IsNullOrWhiteSpace(inviterName))
        {
            return null;
        }

        if (settings.AllowJoinAnyone)
        {
            return "party accept";
        }

        string trimmedInviter = inviterName.Trim();
        bool isAllowed = settings.AutoJoinAllowList.Any(allowed =>
            !string.IsNullOrWhiteSpace(allowed)
            && string.Equals(allowed.Trim(), trimmedInviter, StringComparison.OrdinalIgnoreCase));

        if (isAllowed)
        {
            return "party accept";
        }

        return settings.AutoDeclineUnlistedInvites ? "party decline" : null;
    }
}
