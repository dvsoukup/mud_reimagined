using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Tactical formation rank for a party member inside a 2.5D diorama room (F-029.4).
/// </summary>
public enum PartyFormationRank
{
    /// <summary>Closest to monsters (frontline melee / tank).</summary>
    Front = 0,

    /// <summary>Middle line behind the front rank.</summary>
    Mid = 1,

    /// <summary>Furthest back from monsters (ranged / casters / healers).</summary>
    Back = 2,
}

/// <summary>
/// Deterministic 2.5D diorama room placement coordinates for a party member.
/// Lower <see cref="Z"/> values stand closer to monsters (negative Z), while higher <see cref="Z"/>
/// values stand further back (<c>Front.Z &lt; Mid.Z &lt; Back.Z</c>).
/// </summary>
public readonly record struct PartySlotPosition(
    string SessionId,
    string Name,
    PartyFormationRank Rank,
    float X,
    float Z);

/// <summary>
/// Pure C# tactical rank layout engine (F-029.4) that computes deterministic, non-overlapping
/// 2.5D diorama room <c>(x, z)</c> coordinates for up to 10 party members grouped by
/// <c>FRONT</c>, <c>MID</c>, and <c>BACK</c> formation ranks.
/// </summary>
public static class PartyRankPositioner
{
    /// <summary>Maximum number of members in a MajorMUD party (player + up to 9 teammates).</summary>
    public const int MaxPartySize = 10;

    /// <summary>Maximum number of teammates displayed alongside the local player.</summary>
    public const int MaxTeammates = MaxPartySize - 1;

    /// <summary>Base Z depth for Front-rank characters (closest to monsters at negative Z).</summary>
    public const float FrontRankBaseZ = -0.80f;

    /// <summary>Base Z depth for Mid-rank characters (standing behind Front rank).</summary>
    public const float MidRankBaseZ = 0.70f;

    /// <summary>Base Z depth for Back-rank characters (standing furthest from monsters).</summary>
    public const float BackRankBaseZ = 2.20f;

    /// <summary>Horizontal spacing in world units between adjacent members in the same rank row.</summary>
    public const float MemberHorizontalSpacing = 1.40f;

    /// <summary>Maximum members placed on a single horizontal sub-row before staggering into a second sub-row.</summary>
    public const int MaxMembersPerSubRow = 5;

    /// <summary>
    /// Subtle depth offset for a second sub-row within the same rank when more than 5 members share a rank.
    /// Strictly smaller than the 1.50f gap between ranks so <c>max(Front.Z) &lt; min(Mid.Z) &lt; max(Mid.Z) &lt; min(Back.Z)</c>.
    /// </summary>
    public const float SubRowDepthOffsetZ = 0.55f;

    /// <summary>Parses a protocol rank string ("FRONT", "MID", "BACK", or shorthand "F"/"M"/"B").</summary>
    public static PartyFormationRank ParseRank(string? rank)
    {
        if (string.IsNullOrWhiteSpace(rank)) return PartyFormationRank.Mid;
        return rank.Trim().ToUpperInvariant() switch
        {
            "FRONT" or "F" => PartyFormationRank.Front,
            "BACK" or "B" => PartyFormationRank.Back,
            _ => PartyFormationRank.Mid,
        };
    }

    /// <summary>Returns the compact single-letter rank tag ("F", "M", or "B") for UI badges.</summary>
    public static string ToShortTag(PartyFormationRank rank) => rank switch
    {
        PartyFormationRank.Front => "F",
        PartyFormationRank.Back => "B",
        _ => "M",
    };

    /// <summary>Returns the uppercase protocol rank string ("FRONT", "MID", or "BACK").</summary>
    public static string ToProtocolRank(PartyFormationRank rank) => rank switch
    {
        PartyFormationRank.Front => "FRONT",
        PartyFormationRank.Back => "BACK",
        _ => "MID",
    };

    /// <summary>Returns the base Z depth coordinate for a formation rank.</summary>
    public static float BaseZForRank(PartyFormationRank rank) => rank switch
    {
        PartyFormationRank.Front => FrontRankBaseZ,
        PartyFormationRank.Back => BackRankBaseZ,
        _ => MidRankBaseZ,
    };

    /// <summary>
    /// Computes deterministic, non-overlapping 2.5D diorama <c>(x, z)</c> positions for all party members.
    /// Members are sorted deterministically within each rank (leader first, then by name and session ID)
    /// and centered symmetrically along X so formations look balanced regardless of party size (1..10).
    /// </summary>
    public static IReadOnlyList<PartySlotPosition> ComputePositions(IEnumerable<PartyMemberProto> members)
    {
        if (members is null) return Array.Empty<PartySlotPosition>();

        var validMembers = members
            .Where(m => m is not null)
            .Take(MaxPartySize)
            .ToList();

        if (validMembers.Count == 0) return Array.Empty<PartySlotPosition>();

        var result = new List<PartySlotPosition>(validMembers.Count);

        foreach (PartyFormationRank rank in new[] { PartyFormationRank.Front, PartyFormationRank.Mid, PartyFormationRank.Back })
        {
            var rankMembers = validMembers
                .Where(m => ParseRank(m.Rank) == rank)
                .OrderByDescending(m => m.IsLeader)
                .ThenBy(m => m.Name, StringComparer.OrdinalIgnoreCase)
                .ThenBy(m => m.SessionId, StringComparer.OrdinalIgnoreCase)
                .ToList();

            if (rankMembers.Count == 0) continue;

            float baseZ = BaseZForRank(rank);
            int totalInRank = rankMembers.Count;

            for (int index = 0; index < totalInRank; index++)
            {
                int subRow = index / MaxMembersPerSubRow;
                int indexInSubRow = index % MaxMembersPerSubRow;
                int remaining = totalInRank - (subRow * MaxMembersPerSubRow);
                int countInSubRow = Math.Min(MaxMembersPerSubRow, remaining);

                float centerOffset = (countInSubRow - 1) * 0.5f;
                float x = (indexInSubRow - centerOffset) * MemberHorizontalSpacing;
                float z = baseZ + (subRow * SubRowDepthOffsetZ);

                var member = rankMembers[index];
                result.Add(new PartySlotPosition(
                    SessionId: member.SessionId,
                    Name: member.Name,
                    Rank: rank,
                    X: x,
                    Z: z));
            }
        }

        return result;
    }
}
