using MudReimagined.Features.UI;
using Xunit;

namespace MudReimagined.Client.Tests.Features.UI;

public sealed class UiThemeCatalogTests
{
    [Fact]
    public void AllPresets_ContainsAllFiveBuiltInThemesWithDistinctNamesAndSwatches()
    {
        Assert.Equal(5, UiThemeCatalog.AllPresets.Count);

        var names = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var preset in UiThemeCatalog.AllPresets)
        {
            var palette = UiThemeCatalog.Get(preset);
            Assert.Equal(preset, palette.Preset);
            Assert.False(string.IsNullOrWhiteSpace(palette.DisplayName));
            Assert.True(names.Add(palette.DisplayName));
            Assert.Equal(4, palette.Swatches.Length);
        }
    }

    [Fact]
    public void GildedParchment_IsMarkedAsLightSurface_WhileOthersAreDark()
    {
        Assert.True(UiThemeCatalog.Get(UiThemePreset.GildedParchment).IsLightSurface);
        Assert.False(UiThemeCatalog.Get(UiThemePreset.ObsidianGlass).IsLightSurface);
        Assert.False(UiThemeCatalog.Get(UiThemePreset.IronwoodBronze).IsLightSurface);
        Assert.False(UiThemeCatalog.Get(UiThemePreset.ArcaneAstral).IsLightSurface);
        Assert.False(UiThemeCatalog.Get(UiThemePreset.PhosphorNoir).IsLightSurface);
    }

    [Fact]
    public void TryParsePreset_HandlesCaseInsensitiveNamesAndInvalidFallback()
    {
        Assert.True(UiThemeCatalog.TryParsePreset("ironwoodbronze", out var parsed));
        Assert.Equal(UiThemePreset.IronwoodBronze, parsed);

        Assert.False(UiThemeCatalog.TryParsePreset("nonexistent_theme", out var fallback));
        Assert.Equal(UiThemePreset.ObsidianGlass, fallback);
    }
}
