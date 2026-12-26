using Microsoft.Extensions.DependencyInjection;
using MudReimagined.Features.UI;
using MudReimagined.Shared.DI;
using Xunit;

namespace MudReimagined.Client.Tests.Features.UI;

/// <summary>
/// Unit tests verifying Obsidian Glass theme tokens, Floating Glass layout proportions,
/// liquid vital-bar gradient selection, and DI registration (F-048.1, F-048.2, F-048.3).
/// </summary>
public sealed class ObsidianGlassTokensTests
{
    [Fact]
    public void StageBackgroundMatchesObsidianGlassMidnightNavyHex()
    {
        Assert.Equal("#080c14", ObsidianGlassTokens.StageBgHex);
        Assert.InRange(ObsidianGlassTokens.StageBg.R, 0.030f, 0.033f);
        Assert.InRange(ObsidianGlassTokens.StageBg.G, 0.046f, 0.049f);
        Assert.InRange(ObsidianGlassTokens.StageBg.B, 0.077f, 0.080f);
        Assert.Equal(1.0f, ObsidianGlassTokens.StageBg.A);
    }

    [Fact]
    public void FloatingGlassMetricsMeetSpecification()
    {
        Assert.Equal(14, ObsidianGlassTokens.PaneCornerRadiusPx);
        Assert.Equal(12, ObsidianGlassTokens.PaneGutterPx);
        Assert.Equal(1, ObsidianGlassTokens.PaneBorderWidthPx);
        Assert.True(ObsidianGlassTokens.PaneShadowSizePx >= 12);
        Assert.True(ObsidianGlassTokens.PaneShadowOffsetYPx > 0);
    }

    [Fact]
    public void LayoutStretchRatiosSumToOneAcrossAllAxes()
    {
        Assert.Equal(1.0f, ObsidianGlassTokens.LeftColumnStretchRatio + ObsidianGlassTokens.RightColumnStretchRatio, precision: 4);
        Assert.Equal(1.0f, ObsidianGlassTokens.WorldPaneStretchRatio + ObsidianGlassTokens.TerminalPaneStretchRatio, precision: 4);
        Assert.Equal(1.0f, ObsidianGlassTokens.RightTopRowStretchRatio + ObsidianGlassTokens.ConversationPaneStretchRatio, precision: 4);
        Assert.Equal(1.0f, ObsidianGlassTokens.CharacterPaneStretchRatio + ObsidianGlassTokens.MapPaneStretchRatio, precision: 4);
    }

    [Theory]
    [InlineData(1.00f, "#fb7185", "#dc2626", "#991b1b")]
    [InlineData(0.51f, "#fb7185", "#dc2626", "#991b1b")]
    [InlineData(0.50f, "#fcd34d", "#d97706", "#92400e")]
    [InlineData(0.26f, "#fcd34d", "#d97706", "#92400e")]
    [InlineData(0.25f, "#fda4af", "#e11d48", "#881337")]
    [InlineData(0.00f, "#fda4af", "#e11d48", "#881337")]
    public void HpGradientForRatioSelectsExpectedLiquidBand(float ratio, string topHex, string midHex, string bottomHex)
    {
        var grad = ObsidianGlassTokens.HpGradientForRatio(ratio);

        Assert.Equal(Godot.Color.FromHtml(topHex), grad.Top);
        Assert.Equal(Godot.Color.FromHtml(midHex), grad.Mid);
        Assert.Equal(Godot.Color.FromHtml(bottomHex), grad.Bottom);
    }

    [Fact]
    public void SpecularRimAndBorderSelectorsDistinguishCyanAndAmberAccents()
    {
        Assert.Equal(ObsidianGlassTokens.SpecularRimCyan, ObsidianGlassTokens.SpecularRimFor(ObsidianSpecularAccent.Cyan));
        Assert.Equal(ObsidianGlassTokens.SpecularRimAmber, ObsidianGlassTokens.SpecularRimFor(ObsidianSpecularAccent.Amber));
        Assert.Equal(ObsidianGlassTokens.PaneBorder, ObsidianGlassTokens.BorderFor(ObsidianSpecularAccent.Cyan));
        Assert.Equal(ObsidianGlassTokens.PaneBorderAmber, ObsidianGlassTokens.BorderFor(ObsidianSpecularAccent.Amber));
    }

    [Fact]
    public void ServiceCompositionRootRegistersObsidianGlassThemeSingleton()
    {
        using var provider = ServiceCompositionRoot.Build();
        var themeA = provider.GetRequiredService<IObsidianGlassTheme>();
        var themeB = provider.GetRequiredService<IObsidianGlassTheme>();

        Assert.NotNull(themeA);
        Assert.Same(themeA, themeB);
        Assert.IsType<ObsidianGlassStyleFactory>(themeA);
    }
}
