using MudReimagined.Features.UI;
using Xunit;

namespace MudReimagined.Client.Tests.Features.UI;

public sealed class DashboardGridLayoutLogicTests
{
    [Fact]
    public void DefaultLayout_HasAllFiveCards_NonOverlapping_AndFullCoverage()
    {
        var layout = DashboardGridLayoutLogic.CreateDefaultLayout();

        Assert.Equal(5, layout.Count);
        Assert.True(DashboardGridLayoutLogic.IsValidLayout(layout));

        int totalArea = layout.Values.Sum(c => c.Area);
        Assert.Equal(DashboardGridLayoutLogic.GridColumns * DashboardGridLayoutLogic.GridRows, totalArea);
    }

    [Fact]
    public void MoveCharacterCardOntoMapCard_SwapsTheirGridPositionsCleanly()
    {
        var initial = DashboardGridLayoutLogic.CreateDefaultLayout();
        var origChar = initial[DashboardGridLayoutLogic.CharacterCardId];
        var origMap = initial[DashboardGridLayoutLogic.MapCardId];

        var updated = DashboardGridLayoutLogic.ComputeMoveLayout(
            initial,
            DashboardGridLayoutLogic.CharacterCardId,
            targetCol: origMap.Col,
            targetRow: origMap.Row);

        Assert.True(DashboardGridLayoutLogic.IsValidLayout(updated));
        Assert.Equal(origMap.Col, updated[DashboardGridLayoutLogic.CharacterCardId].Col);
        Assert.Equal(origMap.Row, updated[DashboardGridLayoutLogic.CharacterCardId].Row);
        Assert.Equal(origChar.Col, updated[DashboardGridLayoutLogic.MapCardId].Col);
        Assert.Equal(origChar.Row, updated[DashboardGridLayoutLogic.MapCardId].Row);

        // Unrelated cards remain untouched
        Assert.Equal(initial[DashboardGridLayoutLogic.WorldCardId], updated[DashboardGridLayoutLogic.WorldCardId]);
        Assert.Equal(initial[DashboardGridLayoutLogic.TerminalCardId], updated[DashboardGridLayoutLogic.TerminalCardId]);
        Assert.Equal(initial[DashboardGridLayoutLogic.ConversationsCardId], updated[DashboardGridLayoutLogic.ConversationsCardId]);
    }

    [Fact]
    public void MoveCardOntoLargerNeighbor_ReflowsWithoutOverlaps()
    {
        var initial = DashboardGridLayoutLogic.CreateDefaultLayout();

        // Drag Character (6,0,2,5) down onto Conversations (6,5,4,5)
        var updated = DashboardGridLayoutLogic.ComputeMoveLayout(
            initial,
            DashboardGridLayoutLogic.CharacterCardId,
            targetCol: 6,
            targetRow: 5);

        Assert.True(DashboardGridLayoutLogic.IsValidLayout(updated));
        Assert.Equal(6, updated[DashboardGridLayoutLogic.CharacterCardId].Col);
        Assert.Equal(5, updated[DashboardGridLayoutLogic.CharacterCardId].Row);
    }

    [Fact]
    public void ResizeTerminalTaller_PushesOrCompactsWorldCardWithoutOverlaps()
    {
        var initial = DashboardGridLayoutLogic.CreateDefaultLayout();

        // Grow Terminal from row 7..10 (rowSpan 3) to row 5..10 (rowSpan 5)
        var updated = DashboardGridLayoutLogic.ComputeResizeLayout(
            initial,
            DashboardGridLayoutLogic.TerminalCardId,
            newCol: 0,
            newRow: 5,
            newColSpan: 6,
            newRowSpan: 5);

        Assert.True(DashboardGridLayoutLogic.IsValidLayout(updated));
        Assert.Equal(5, updated[DashboardGridLayoutLogic.TerminalCardId].Row);
        Assert.Equal(5, updated[DashboardGridLayoutLogic.TerminalCardId].RowSpan);
        Assert.False(updated[DashboardGridLayoutLogic.WorldCardId].Overlaps(updated[DashboardGridLayoutLogic.TerminalCardId]));
    }

    [Fact]
    public void MoveOutOfBounds_ClampsWithinGrid()
    {
        var initial = DashboardGridLayoutLogic.CreateDefaultLayout();

        var updated = DashboardGridLayoutLogic.ComputeMoveLayout(
            initial,
            DashboardGridLayoutLogic.MapCardId,
            targetCol: 99,
            targetRow: -10);

        Assert.True(DashboardGridLayoutLogic.IsValidLayout(updated));
        var map = updated[DashboardGridLayoutLogic.MapCardId];
        Assert.True(map.IsWithinBounds(DashboardGridLayoutLogic.GridColumns, DashboardGridLayoutLogic.GridRows));
    }

    [Fact]
    public void UiPreferencesStore_RoundTripsThemeLockAndCustomLayout()
    {
        string tempPath = Path.Combine(Path.GetTempPath(), $"mud_ui_prefs_test_{Guid.NewGuid():N}.json");
        try
        {
            var initial = DashboardGridLayoutLogic.CreateDefaultLayout();
            var swapped = DashboardGridLayoutLogic.ComputeMoveLayout(
                initial,
                DashboardGridLayoutLogic.CharacterCardId,
                targetCol: 8,
                targetRow: 0);

            var data = new UiPreferencesData
            {
                Theme = UiThemePreset.ArcaneAstral.ToString(),
                LayoutLocked = true,
                Cards = UiPreferencesStore.ToDtos(swapped),
            };

            UiPreferencesStore.Save(data, tempPath);
            var loaded = UiPreferencesStore.Load(tempPath);

            Assert.True(UiThemeCatalog.TryParsePreset(loaded.Theme, out var parsedPreset));
            Assert.Equal(UiThemePreset.ArcaneAstral, parsedPreset);
            Assert.True(loaded.LayoutLocked);

            var restoredLayout = UiPreferencesStore.ExtractValidLayoutOrDefault(loaded);
            Assert.Equal(8, restoredLayout[DashboardGridLayoutLogic.CharacterCardId].Col);
            Assert.Equal(6, restoredLayout[DashboardGridLayoutLogic.MapCardId].Col);
        }
        finally
        {
            if (File.Exists(tempPath)) File.Delete(tempPath);
        }
    }

    [Fact]
    public void UiPreferencesStore_SavesAndLoadsPerCharacterIndependently()
    {
        string tempPath = Path.Combine(Path.GetTempPath(), $"mud_ui_char_prefs_{Guid.NewGuid():N}.json");
        try
        {
            var swapped = DashboardGridLayoutLogic.ComputeMoveLayout(
                DashboardGridLayoutLogic.CreateDefaultLayout(),
                DashboardGridLayoutLogic.CharacterCardId,
                targetCol: 8,
                targetRow: 0);

            UiPreferencesStore.SaveForCharacter("Aldric", new UiPreferencesData
            {
                Theme = UiThemePreset.IronwoodBronze.ToString(),
                LayoutLocked = false,
                Cards = UiPreferencesStore.ToDtos(swapped),
            }, tempPath);

            UiPreferencesStore.SaveForCharacter("Lyra", new UiPreferencesData
            {
                Theme = UiThemePreset.GildedParchment.ToString(),
                LayoutLocked = true,
            }, tempPath);

            var aldric = UiPreferencesStore.LoadForCharacter("aldric", tempPath);
            Assert.Equal(UiThemePreset.IronwoodBronze.ToString(), aldric.Theme);
            Assert.False(aldric.LayoutLocked);
            Assert.Equal(8, UiPreferencesStore.ExtractValidLayoutOrDefault(aldric)[DashboardGridLayoutLogic.CharacterCardId].Col);

            var lyra = UiPreferencesStore.LoadForCharacter("Lyra", tempPath);
            Assert.Equal(UiThemePreset.GildedParchment.ToString(), lyra.Theme);
            Assert.True(lyra.LayoutLocked);

            var fresh = UiPreferencesStore.LoadForCharacter("BrandNewHero", tempPath);
            Assert.Equal(UiThemePreset.ObsidianGlass.ToString(), fresh.Theme);
            Assert.False(fresh.LayoutLocked);
        }
        finally
        {
            if (File.Exists(tempPath)) File.Delete(tempPath);
        }
    }
}
