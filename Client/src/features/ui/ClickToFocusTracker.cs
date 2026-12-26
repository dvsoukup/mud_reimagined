using Godot;

namespace MudReimagined.Features.UI;

public enum AutoFocusTarget
{
    None,
    TerminalInput,
    ChatInput,
}

/// <summary>
/// Distinguishes a quick left-click from a click-and-hold, drag, or double-click so
/// clicking in the visual UI, terminal, or conversation pane can auto-focus the appropriate
/// text input without interfering with camera dragging or text selection.
/// </summary>
public sealed class ClickToFocusTracker
{
    public const ulong DefaultMaxHoldDurationMs = 250;
    public const float DefaultMaxDragDistancePx = 6.0f;

    private readonly ulong _maxHoldDurationMs;
    private readonly float _maxDragDistancePx;

    private bool _isTracking;
    private Vector2 _pressPosition;
    private ulong _pressTimeMs;
    private float _maxObservedDragPx;

    public ClickToFocusTracker(
        ulong maxHoldDurationMs = DefaultMaxHoldDurationMs,
        float maxDragDistancePx = DefaultMaxDragDistancePx)
    {
        _maxHoldDurationMs = maxHoldDurationMs;
        _maxDragDistancePx = maxDragDistancePx;
    }

    public bool IsTracking => _isTracking;

    public void BeginPress(Vector2 position, ulong timestampMs)
    {
        _isTracking = true;
        _pressPosition = position;
        _pressTimeMs = timestampMs;
        _maxObservedDragPx = 0f;
    }

    public void UpdateMotion(Vector2 position)
    {
        if (!_isTracking) return;
        float dist = position.DistanceTo(_pressPosition);
        if (dist > _maxObservedDragPx)
            _maxObservedDragPx = dist;
    }

    public void Cancel()
    {
        _isTracking = false;
        _maxObservedDragPx = 0f;
    }

    public bool TryCompleteClick(Vector2 releasePosition, ulong releaseTimestampMs, bool isDoubleClick = false)
    {
        if (!_isTracking)
            return false;

        _isTracking = false;

        if (isDoubleClick)
            return false;

        ulong holdMs = releaseTimestampMs >= _pressTimeMs
            ? releaseTimestampMs - _pressTimeMs
            : ulong.MaxValue;
        if (holdMs > _maxHoldDurationMs)
            return false;

        float totalDrag = MathF.Max(_maxObservedDragPx, releasePosition.DistanceTo(_pressPosition));
        return totalDrag <= _maxDragDistancePx;
    }

    public static AutoFocusTarget ResolveTarget(
        Vector2 point,
        Rect2 conversationRect,
        Rect2 terminalRect,
        Rect2 worldRect,
        Rect2 statsRect,
        Rect2 mapRect)
    {
        if (conversationRect.HasPoint(point))
            return AutoFocusTarget.ChatInput;

        if (terminalRect.HasPoint(point) ||
            worldRect.HasPoint(point) ||
            statsRect.HasPoint(point) ||
            mapRect.HasPoint(point))
        {
            return AutoFocusTarget.TerminalInput;
        }

        return AutoFocusTarget.None;
    }
}
