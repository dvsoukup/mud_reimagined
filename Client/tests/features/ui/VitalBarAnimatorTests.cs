using MudReimagined.Features.UI;
using Xunit;

namespace MudReimagined.Client.Tests.Features.UI;

public sealed class VitalBarAnimatorTests
{
    [Fact]
    public void DamageDropsMainFillImmediatelyAndSlidesTrailDown()
    {
        var anim = new VitalBarAnimator(holdSeconds: 0.10f, slideSeconds: 0.50f);
        anim.SetValue(1.0f, animate: false);

        anim.SetValue(0.60f, animate: true);

        Assert.True(anim.IsDamaging);
        Assert.Equal(0.60f, anim.TargetRatio, precision: 4);
        Assert.Equal(0.60f, anim.FillRatio, precision: 4);
        Assert.Equal(1.00f, anim.DamageTrailRatio, precision: 4);
        Assert.Equal(0.60f, anim.HealPreviewRatio, precision: 4);

        // Hold phase keeps trail at 1.0
        anim.Tick(0.10f);
        Assert.Equal(1.00f, anim.DamageTrailRatio, precision: 4);

        // Mid-slide moves trail toward 0.60
        Assert.True(anim.Tick(0.25f));
        Assert.InRange(anim.DamageTrailRatio, 0.61f, 0.99f);

        // Finishing slide snaps cleanly to target
        Assert.True(anim.Tick(0.30f));
        Assert.False(anim.IsAnimating);
        Assert.Equal(0.60f, anim.DamageTrailRatio, precision: 4);
    }

    [Fact]
    public void HealJumpsGreenPreviewImmediatelyAndAnimatesMainFillUp()
    {
        var anim = new VitalBarAnimator(holdSeconds: 0.10f, slideSeconds: 0.50f);
        anim.SetValue(0.40f, animate: false);

        anim.SetValue(0.80f, animate: true);

        Assert.True(anim.IsHealing);
        Assert.Equal(0.80f, anim.TargetRatio, precision: 4);
        Assert.Equal(0.80f, anim.HealPreviewRatio, precision: 4);
        Assert.Equal(0.40f, anim.FillRatio, precision: 4);
        Assert.Equal(0.40f, anim.DamageTrailRatio, precision: 4);

        // Hold phase keeps main fill at 0.40 while green preview stays at 0.80
        anim.Tick(0.10f);
        Assert.Equal(0.40f, anim.FillRatio, precision: 4);
        Assert.Equal(0.80f, anim.HealPreviewRatio, precision: 4);

        // Mid-slide fills main bar up toward green target
        Assert.True(anim.Tick(0.25f));
        Assert.InRange(anim.FillRatio, 0.41f, 0.79f);
        Assert.Equal(0.80f, anim.HealPreviewRatio, precision: 4);

        // Finish snaps all ratios cleanly to 0.80
        Assert.True(anim.Tick(0.30f));
        Assert.False(anim.IsAnimating);
        Assert.Equal(0.80f, anim.FillRatio, precision: 4);
        Assert.Equal(0.80f, anim.HealPreviewRatio, precision: 4);
    }

    [Fact]
    public void DuplicateServerStateUpdateDoesNotRestartHealAnimation()
    {
        var anim = new VitalBarAnimator(holdSeconds: 0.10f, slideSeconds: 0.50f);
        anim.SetValue(0.50f, animate: false);
        anim.SetValue(0.80f, animate: true);

        anim.Tick(0.10f); // finish hold
        anim.Tick(0.20f); // advance partway
        float midFill = anim.FillRatio;
        Assert.True(midFill > 0.50f);

        // Duplicate update with same logical HP must not reset progress or hold timer
        anim.SetValue(0.80f, animate: true);
        Assert.Equal(midFill, anim.FillRatio, precision: 4);
        Assert.True(anim.Tick(0.10f));
        Assert.True(anim.FillRatio > midFill);
    }

    [Fact]
    public void DamageDuringHealCancelsGreenPreviewAndStartsDamageTrail()
    {
        var anim = new VitalBarAnimator(holdSeconds: 0.10f, slideSeconds: 0.50f);
        anim.SetValue(0.50f, animate: false);
        anim.SetValue(0.90f, animate: true);
        anim.Tick(0.10f);
        anim.Tick(0.20f);
        float visibleFillBeforeHit = anim.FillRatio;

        anim.SetValue(0.30f, animate: true);

        Assert.True(anim.IsDamaging);
        Assert.Equal(0.30f, anim.FillRatio, precision: 4);
        Assert.Equal(0.30f, anim.HealPreviewRatio, precision: 4);
        Assert.Equal(visibleFillBeforeHit, anim.DamageTrailRatio, precision: 4);
    }

    [Theory]
    [InlineData(0.25f, true)]
    [InlineData(0.10f, true)]
    [InlineData(0.00f, true)]
    [InlineData(0.26f, false)]
    [InlineData(0.50f, false)]
    [InlineData(1.00f, false)]
    public void CriticalHpThresholdMatchesObsidianGlassSpec(float ratio, bool expectedCritical)
    {
        Assert.Equal(expectedCritical, ObsidianGlassTokens.IsCriticalHp(ratio));
    }
}
