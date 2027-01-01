using MudReimagined.Features.UI;
using MudReimagined.Protocol;
using Xunit;

namespace MudReimagined.Client.Tests.Features.UI;

public sealed class PartyRankPositionerTests
{
    [Fact]
    public void FrontRankStandsStrictlyCloserToMonstersThanMidAndBackRanks()
    {
        var members = new[]
        {
            new PartyMemberProto { SessionId = "s-back", Name = "Lyra", Rank = "BACK" },
            new PartyMemberProto { SessionId = "s-front", Name = "Garrick", Rank = "FRONT", IsLeader = true },
            new PartyMemberProto { SessionId = "s-mid", Name = "Vex", Rank = "MID" },
        };

        var positions = PartyRankPositioner.ComputePositions(members);

        var front = Assert.Single(positions, p => p.Rank == PartyFormationRank.Front);
        var mid = Assert.Single(positions, p => p.Rank == PartyFormationRank.Mid);
        var back = Assert.Single(positions, p => p.Rank == PartyFormationRank.Back);

        Assert.True(front.Z < mid.Z, $"Expected Front Z ({front.Z}) < Mid Z ({mid.Z})");
        Assert.True(mid.Z < back.Z, $"Expected Mid Z ({mid.Z}) < Back Z ({back.Z})");
    }

    [Fact]
    public void FullTenMemberPartyHasNoOverlappingPositionsAndMaintainsRankDepthOrdering()
    {
        var members = new List<PartyMemberProto>
        {
            new() { SessionId = "s1", Name = "TankA", Rank = "FRONT", IsLeader = true },
            new() { SessionId = "s2", Name = "TankB", Rank = "FRONT" },
            new() { SessionId = "s3", Name = "TankC", Rank = "FRONT" },
            new() { SessionId = "s4", Name = "MidA", Rank = "MID" },
            new() { SessionId = "s5", Name = "MidB", Rank = "MID" },
            new() { SessionId = "s6", Name = "MidC", Rank = "MID" },
            new() { SessionId = "s7", Name = "MidD", Rank = "MID" },
            new() { SessionId = "s8", Name = "BackA", Rank = "BACK" },
            new() { SessionId = "s9", Name = "BackB", Rank = "BACK" },
            new() { SessionId = "s10", Name = "BackC", Rank = "BACK" },
        };

        var positions = PartyRankPositioner.ComputePositions(members);

        Assert.Equal(PartyRankPositioner.MaxPartySize, positions.Count);

        // Verify strict pairwise separation (no overlapping coordinates)
        const float minSeparation = 0.5f;
        for (int i = 0; i < positions.Count; i++)
        {
            for (int j = i + 1; j < positions.Count; j++)
            {
                float dx = positions[i].X - positions[j].X;
                float dz = positions[i].Z - positions[j].Z;
                float dist = MathF.Sqrt((dx * dx) + (dz * dz));
                Assert.True(dist >= minSeparation,
                    $"Members {positions[i].Name} and {positions[j].Name} overlapped (distance {dist:F2}).");
            }
        }

        // Verify max(Front.Z) < min(Mid.Z) and max(Mid.Z) < min(Back.Z)
        float maxFrontZ = positions.Where(p => p.Rank == PartyFormationRank.Front).Max(p => p.Z);
        float minMidZ = positions.Where(p => p.Rank == PartyFormationRank.Mid).Min(p => p.Z);
        float maxMidZ = positions.Where(p => p.Rank == PartyFormationRank.Mid).Max(p => p.Z);
        float minBackZ = positions.Where(p => p.Rank == PartyFormationRank.Back).Min(p => p.Z);

        Assert.True(maxFrontZ < minMidZ);
        Assert.True(maxMidZ < minBackZ);
    }

    [Fact]
    public void TenMembersInSameRankStaggerIntoTwoNonOverlappingSubRowsWithoutInvadingNextRank()
    {
        var members = Enumerable.Range(1, PartyRankPositioner.MaxPartySize)
            .Select(i => new PartyMemberProto
            {
                SessionId = $"front-{i}",
                Name = $"Knight{i:D2}",
                Rank = "FRONT",
            })
            .ToList();

        var positions = PartyRankPositioner.ComputePositions(members);

        Assert.Equal(PartyRankPositioner.MaxPartySize, positions.Count);

        for (int i = 0; i < positions.Count; i++)
        {
            Assert.True(positions[i].Z < PartyRankPositioner.MidRankBaseZ,
                $"Staggered Front member {positions[i].Name} Z ({positions[i].Z}) must remain strictly ahead of Mid rank ({PartyRankPositioner.MidRankBaseZ}).");

            for (int j = i + 1; j < positions.Count; j++)
            {
                float dx = positions[i].X - positions[j].X;
                float dz = positions[i].Z - positions[j].Z;
                float dist = MathF.Sqrt((dx * dx) + (dz * dz));
                Assert.True(dist >= 0.5f);
            }
        }
    }

    [Fact]
    public void ComputePositionsIsDeterministicRegardlessOfInputOrder()
    {
        var membersA = new[]
        {
            new PartyMemberProto { SessionId = "s2", Name = "Bram", Rank = "FRONT" },
            new PartyMemberProto { SessionId = "s1", Name = "Aeliana", Rank = "FRONT", IsLeader = true },
            new PartyMemberProto { SessionId = "s3", Name = "Cyrus", Rank = "BACK" },
        };

        var membersB = membersA.Reverse().ToArray();

        var posA = PartyRankPositioner.ComputePositions(membersA);
        var posB = PartyRankPositioner.ComputePositions(membersB);

        Assert.Equal(posA, posB);
    }

    [Fact]
    public void ParseRankAndTagHelpersHandleAllVariants()
    {
        Assert.Equal(PartyFormationRank.Front, PartyRankPositioner.ParseRank("front"));
        Assert.Equal(PartyFormationRank.Front, PartyRankPositioner.ParseRank("F"));
        Assert.Equal(PartyFormationRank.Mid, PartyRankPositioner.ParseRank("MID"));
        Assert.Equal(PartyFormationRank.Mid, PartyRankPositioner.ParseRank(""));
        Assert.Equal(PartyFormationRank.Back, PartyRankPositioner.ParseRank("back"));
        Assert.Equal(PartyFormationRank.Back, PartyRankPositioner.ParseRank("b"));

        Assert.Equal("F", PartyRankPositioner.ToShortTag(PartyFormationRank.Front));
        Assert.Equal("M", PartyRankPositioner.ToShortTag(PartyFormationRank.Mid));
        Assert.Equal("B", PartyRankPositioner.ToShortTag(PartyFormationRank.Back));
    }

    [Fact]
    public void SingleFrontRankerStandsAtRoomCenterAndMidBackShiftDownLeft()
    {
        var members = new[]
        {
            new PartyMemberProto { SessionId = "s-front", Name = "Aldric", Rank = "FRONT", IsLeader = true },
            new PartyMemberProto { SessionId = "s-mid", Name = "Lyra", Rank = "MID" },
            new PartyMemberProto { SessionId = "s-back", Name = "Bram", Rank = "BACK" },
        };

        var positions = PartyRankPositioner.ComputePositions(members);

        var front = Assert.Single(positions, p => p.Rank == PartyFormationRank.Front);
        var mid = Assert.Single(positions, p => p.Rank == PartyFormationRank.Mid);
        var back = Assert.Single(positions, p => p.Rank == PartyFormationRank.Back);

        // Single front ranker sits right at room center (0, 0)
        Assert.Equal(0f, front.X, precision: 3);
        Assert.Equal(0f, front.Z, precision: 3);

        // Mid and Back ranks extend down-left (-X, +Z) behind Front rank
        Assert.True(mid.X < front.X && mid.Z > front.Z, $"Expected Mid ({mid.X}, {mid.Z}) down-left of Front ({front.X}, {front.Z})");
        Assert.True(back.X < mid.X && back.Z > mid.Z, $"Expected Back ({back.X}, {back.Z}) down-left of Mid ({mid.X}, {mid.Z})");
    }
}
