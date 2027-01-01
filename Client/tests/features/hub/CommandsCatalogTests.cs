using MudReimagined.Features.Hub;
using Xunit;

namespace MudReimagined.Tests.Features.Hub;

public sealed class CommandsCatalogTests
{
    [Fact]
    public void All_ContainsEveryCategoryAndValidEntries()
    {
        Assert.NotEmpty(CommandsCatalog.All);

        foreach (var entry in CommandsCatalog.All)
        {
            Assert.False(string.IsNullOrWhiteSpace(entry.Command));
            Assert.False(string.IsNullOrWhiteSpace(entry.Syntax));
            Assert.False(string.IsNullOrWhiteSpace(entry.Category));
            Assert.False(string.IsNullOrWhiteSpace(entry.Description));
            Assert.Contains(entry.Category, CommandsCatalog.Categories);
        }

        // Every non-"All" category must have at least one documented command
        foreach (string category in CommandsCatalog.Categories)
        {
            if (category == CommandsCatalog.CategoryAll) continue;
            Assert.NotEmpty(CommandsCatalog.Filter(category, null));
        }
    }

    [Fact]
    public void Filter_ByCategoryAndSearchQuery_ReturnsMatchingCommands()
    {
        var combatOnly = CommandsCatalog.Filter(CommandsCatalog.CategoryCombat, null);
        Assert.All(combatOnly, e => Assert.Equal(CommandsCatalog.CategoryCombat, e.Category));
        Assert.Contains(combatOnly, e => e.Command == "jumpkick");
        Assert.Contains(combatOnly, e => e.Command == "punch");
        Assert.Contains(combatOnly, e => e.Command == "kick");

        var searchFollow = CommandsCatalog.Filter(CommandsCatalog.CategoryAll, "follow");
        Assert.Contains(searchFollow, e => e.Command == "follow");

        var searchAlias = CommandsCatalog.Filter(CommandsCatalog.CategoryAll, "broadgang");
        Assert.Contains(searchAlias, e => e.Command == "gangpath");

        var searchNone = CommandsCatalog.Filter(CommandsCatalog.CategoryMagic, "nonexistent_xyz_999");
        Assert.Empty(searchNone);
    }

    [Theory]
    [InlineData("follow")]
    [InlineData("drag")]
    [InlineData("home")]
    [InlineData("room")]
    [InlineData("guard")]
    [InlineData("rob")]
    [InlineData("share")]
    [InlineData("purge")]
    [InlineData("set")]
    [InlineData("version")]
    [InlineData("ask")]
    [InlineData("action")]
    [InlineData("forgive")]
    [InlineData("picklock")]
    [InlineData("disarm")]
    [InlineData("lock")]
    public void All_DocumentsNewlyAddedReferenceCommands(string commandName)
    {
        var matches = CommandsCatalog.Filter(CommandsCatalog.CategoryAll, commandName);
        Assert.Contains(matches, e => e.Command.Contains(commandName, StringComparison.OrdinalIgnoreCase));
    }
}
