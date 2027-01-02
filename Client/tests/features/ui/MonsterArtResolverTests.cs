using MudReimagined.Features.UI;
using MudReimagined.Protocol;
using Xunit;

namespace MudReimagined.Client.Tests.Features.UI;

public sealed class MonsterArtResolverTests
{
    [Theory]
    [InlineData(6, "orc rogue", "orc_rogue")]
    [InlineData(0, "ORC ROGUE", "orc_rogue")]
    [InlineData(0, "shadow wolf", "shadow_wolf")]
    public void ResolveAssetKeyPreservesBespokeCutouts(int monsterId, string name, string expectedKey)
    {
        var proto = new RoomEntityProto { EntityId = monsterId, Name = name, ArtKey = "orc_rogue" };
        Assert.Equal(expectedKey, MonsterArtResolver.ResolveAssetKey(proto));
        Assert.Equal(expectedKey, MonsterArtResolver.ResolveAssetKey(monsterId, name));
    }

    [Theory]
    [InlineData(1, "giant rat", "monster_1")]
    [InlineData(11, "skeleton", "monster_11")]
    [InlineData(13, "guardsman", "monster_13")]
    [InlineData(23, "Thuluk", "monster_23")]
    public void ResolveAssetKeyMatchesGeneratedPostgresMonstersByIdAndServerArtKey(int monsterId, string name, string expectedKey)
    {
        var entity = new RoomEntityProto { EntityId = monsterId, Name = name, ArtKey = expectedKey };
        Assert.Equal(expectedKey, MonsterArtResolver.ResolveAssetKey(entity));

        var actor = new RoomActorEvent { Name = name, ArtKey = expectedKey };
        Assert.Equal(expectedKey, MonsterArtResolver.ResolveAssetKey(actor));
    }

    [Theory]
    [InlineData(999001, "uncreated test monster")]
    [InlineData(999002, "unknown beast")]
    public void ResolveAssetKeyReturnsNullForUncreatedMonsters(int monsterId, string name)
    {
        var proto = new RoomEntityProto { EntityId = monsterId, Name = name };
        Assert.Null(MonsterArtResolver.ResolveAssetKey(proto));
    }

    [Fact]
    public void ResolveAssetKeyReturnsNullForNullOrEmptyInputs()
    {
        Assert.Null(MonsterArtResolver.ResolveAssetKey((RoomEntityProto?)null));
        Assert.Null(MonsterArtResolver.ResolveAssetKey((RoomActorEvent?)null));
        Assert.Null(MonsterArtResolver.ResolveAssetKey(0, ""));
    }

    [Theory]
    [InlineData("beast", "giant rat", 1.95f)]
    [InlineData("humanoid", "guardsman", 2.55f)]
    [InlineData("humanoid", "half-ogre bodyguard", 2.95f)]
    [InlineData("beast", "ancient red dragon", 3.35f)]
    public void ResolveWorldHeightMetersScalesByArchetypeAndName(string mobType, string name, float expectedHeight)
    {
        Assert.Equal(expectedHeight, MonsterArtResolver.ResolveWorldHeightMeters(mobType, name));
    }
}
