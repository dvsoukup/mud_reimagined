using Godot;
using MudReimagined.Features.UI;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Multi-row connected folder-tab bar that sits flush above a themed content card.
/// When resized narrow enough to wrap across 2+ rows:
/// - The row containing the active tab is always rotated to the bottom row so the active tab
///   remains seamlessly connected to the content card with no border line beneath it.
/// - Upper rows sit layered behind the lower rows with slightly extended top height so they
///   peek cleanly above the active front row.
/// </summary>
public partial class ConnectedTabBar : VBoxContainer
{
    private const float TabGapPx = 3f;
    private const int RowOverlapPx = -2;

    private readonly IObsidianGlassTheme _theme;
    private readonly List<(string TabId, Button Button)> _tabs = new();
    private readonly List<HBoxContainer> _rowContainers = new();

    private string _activeTabId = string.Empty;
    private float _lastLayoutWidth = -1f;
    private bool _relayoutQueued;

    public ConnectedTabBar() : this(ObsidianGlassStyleFactory.Default) { }

    public ConnectedTabBar(IObsidianGlassTheme theme)
    {
        _theme = theme;
        Name = "ConnectedTabBar";
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        ZIndex = 1;
        AddThemeConstantOverride("separation", 0);
    }

    public override void _Ready()
    {
        Resized += OnBarResized;
        QueueRelayout();
    }

    public void ClearTabs()
    {
        foreach (var (_, btn) in _tabs)
        {
            btn.GetParent()?.RemoveChild(btn);
            btn.QueueFree();
        }
        _tabs.Clear();
        ClearRowContainers();
    }

    public void AddTabButton(string tabId, Button button)
    {
        _tabs.Add((tabId, button));
        QueueRelayout();
    }

    public void SetActiveTab(string tabId)
    {
        _activeTabId = tabId;
        RelayoutRows(force: true);
    }

    public void QueueRelayout()
    {
        if (_relayoutQueued) return;
        _relayoutQueued = true;
        CallDeferred(nameof(RunDeferredRelayout));
    }

    private void RunDeferredRelayout()
    {
        _relayoutQueued = false;
        RelayoutRows(force: true);
    }

    private void OnBarResized()
    {
        float w = Size.X;
        if (w <= 1f) return;
        if (MathF.Abs(w - _lastLayoutWidth) >= 2f)
        {
            RelayoutRows(force: false);
        }
    }

    private void RelayoutRows(bool force)
    {
        if (_tabs.Count == 0)
        {
            ClearRowContainers();
            return;
        }

        float availW = Size.X;
        if (availW <= 1f && GetParent() is Control parentCtrl)
        {
            availW = parentCtrl.Size.X;
        }
        if (availW <= 1f)
        {
            availW = 540f;
        }

        if (!force && MathF.Abs(availW - _lastLayoutWidth) < 2f && _rowContainers.Count > 0)
        {
            return;
        }
        _lastLayoutWidth = availW;

        // First apply baseline styling so GetCombinedMinimumSize() reflects real tab widths
        foreach (var (tabId, btn) in _tabs)
        {
            bool active = string.Equals(tabId, _activeTabId, StringComparison.OrdinalIgnoreCase);
            btn.SizeFlagsHorizontal = SizeFlags.ShrinkBegin;
            _theme.StyleTabButton(btn, active: active, isUpperRow: false);
        }

        // Pack tabs greedily into rows based on available width
        var rows = new List<List<(string TabId, Button Button)>>();
        var currentRow = new List<(string TabId, Button Button)>();
        float currentWidth = 0f;

        foreach (var entry in _tabs)
        {
            float btnW = MathF.Max(44f, entry.Button.GetCombinedMinimumSize().X);
            float needed = currentRow.Count == 0 ? btnW : currentWidth + TabGapPx + btnW;

            if (currentRow.Count > 0 && needed > availW)
            {
                rows.Add(currentRow);
                currentRow = new List<(string TabId, Button Button)> { entry };
                currentWidth = btnW;
            }
            else
            {
                currentRow.Add(entry);
                currentWidth = needed;
            }
        }
        if (currentRow.Count > 0)
        {
            rows.Add(currentRow);
        }

        // Rotate the row containing the active tab to the lowest row so it stays directly attached to the card
        if (rows.Count > 1 && !string.IsNullOrEmpty(_activeTabId))
        {
            int activeRowIdx = rows.FindIndex(r =>
                r.Any(t => string.Equals(t.TabId, _activeTabId, StringComparison.OrdinalIgnoreCase)));
            if (activeRowIdx >= 0 && activeRowIdx != rows.Count - 1)
            {
                var activeRow = rows[activeRowIdx];
                rows.RemoveAt(activeRowIdx);
                rows.Add(activeRow);
            }
        }

        // Detach existing buttons before rebuilding row containers
        foreach (var (_, btn) in _tabs)
        {
            btn.GetParent()?.RemoveChild(btn);
        }
        ClearRowContainers();

        bool multiRow = rows.Count > 1;
        AddThemeConstantOverride("separation", multiRow ? RowOverlapPx : 0);

        for (int rowIdx = 0; rowIdx < rows.Count; rowIdx++)
        {
            bool isBottomRow = rowIdx == rows.Count - 1;
            var rowBox = new HBoxContainer
            {
                Name = $"TabRow_{rowIdx}",
                SizeFlagsHorizontal = SizeFlags.ExpandFill,
                ZIndex = rowIdx + 1,
            };
            rowBox.AddThemeConstantOverride("separation", (int)TabGapPx);
            AddChild(rowBox);
            _rowContainers.Add(rowBox);

            foreach (var (tabId, btn) in rows[rowIdx])
            {
                bool active = string.Equals(tabId, _activeTabId, StringComparison.OrdinalIgnoreCase);
                btn.SizeFlagsHorizontal = multiRow ? SizeFlags.ExpandFill : SizeFlags.ShrinkBegin;
                _theme.StyleTabButton(btn, active: active, isUpperRow: !isBottomRow);
                rowBox.AddChild(btn);
            }
        }
    }

    private void ClearRowContainers()
    {
        foreach (var row in _rowContainers)
        {
            if (IsInstanceValid(row))
            {
                RemoveChild(row);
                row.QueueFree();
            }
        }
        _rowContainers.Clear();
    }
}
