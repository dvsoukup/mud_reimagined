using Godot;
using MudReimagined.Features.UI;
using Xunit;

namespace MudReimagined.Client.Tests.Features.UI;

public sealed class ClickToFocusTrackerTests
{
    [Fact]
    public void QuickClickWithinThresholdsCompletes()
    {
        var tracker = new ClickToFocusTracker();
        tracker.BeginPress(new Vector2(100, 200), 1000);
        tracker.UpdateMotion(new Vector2(102, 201));

        Assert.True(tracker.TryCompleteClick(new Vector2(103, 202), 1120));
        Assert.False(tracker.IsTracking);
    }

    [Fact]
    public void ClickAndHoldExceedingDurationIsRejected()
    {
        var tracker = new ClickToFocusTracker();
        tracker.BeginPress(new Vector2(100, 200), 1000);

        Assert.False(tracker.TryCompleteClick(new Vector2(100, 200), 1300));
        Assert.False(tracker.IsTracking);
    }

    [Fact]
    public void ClickAndDragExceedingDistanceIsRejected()
    {
        var tracker = new ClickToFocusTracker();
        tracker.BeginPress(new Vector2(100, 200), 1000);
        tracker.UpdateMotion(new Vector2(120, 200));

        // Even if released back near the start point, the drag excursion rejects it
        Assert.False(tracker.TryCompleteClick(new Vector2(101, 200), 1100));
    }

    [Fact]
    public void DoubleClickIsRejectedSoWordSelectionIsPreserved()
    {
        var tracker = new ClickToFocusTracker();
        tracker.BeginPress(new Vector2(100, 200), 1000);

        Assert.False(tracker.TryCompleteClick(new Vector2(100, 200), 1080, isDoubleClick: true));
    }

    [Fact]
    public void CancelledPressDoesNotComplete()
    {
        var tracker = new ClickToFocusTracker();
        tracker.BeginPress(new Vector2(100, 200), 1000);
        tracker.Cancel();

        Assert.False(tracker.TryCompleteClick(new Vector2(100, 200), 1050));
    }

    [Fact]
    public void ResolveTargetRoutesVisualUiAndTerminalToTerminalAndGossipsToChat()
    {
        var worldRect = new Rect2(12, 60, 700, 500);
        var terminalRect = new Rect2(12, 572, 700, 220);
        var statsRect = new Rect2(724, 60, 240, 380);
        var mapRect = new Rect2(976, 60, 280, 380);
        var conversationRect = new Rect2(724, 452, 532, 340);

        Assert.Equal(
            AutoFocusTarget.TerminalInput,
            ClickToFocusTracker.ResolveTarget(new Vector2(300, 300), conversationRect, terminalRect, worldRect, statsRect, mapRect));
        Assert.Equal(
            AutoFocusTarget.TerminalInput,
            ClickToFocusTracker.ResolveTarget(new Vector2(300, 650), conversationRect, terminalRect, worldRect, statsRect, mapRect));
        Assert.Equal(
            AutoFocusTarget.TerminalInput,
            ClickToFocusTracker.ResolveTarget(new Vector2(800, 200), conversationRect, terminalRect, worldRect, statsRect, mapRect));
        Assert.Equal(
            AutoFocusTarget.TerminalInput,
            ClickToFocusTracker.ResolveTarget(new Vector2(1100, 200), conversationRect, terminalRect, worldRect, statsRect, mapRect));
        Assert.Equal(
            AutoFocusTarget.ChatInput,
            ClickToFocusTracker.ResolveTarget(new Vector2(900, 600), conversationRect, terminalRect, worldRect, statsRect, mapRect));
        Assert.Equal(
            AutoFocusTarget.None,
            ClickToFocusTracker.ResolveTarget(new Vector2(300, 20), conversationRect, terminalRect, worldRect, statsRect, mapRect));
    }
}
