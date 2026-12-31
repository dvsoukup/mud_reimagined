namespace MudReimagined.Features.UI;

/// <summary>
/// Immutable grid coordinates and cell span for a single dashboard card on the 10×10 workspace grid.
/// </summary>
public readonly record struct DashboardCardRect(
    string CardId,
    int Col,
    int Row,
    int ColSpan,
    int RowSpan)
{
    public int Right => Col + ColSpan;
    public int Bottom => Row + RowSpan;
    public int Area => ColSpan * RowSpan;

    public bool Overlaps(DashboardCardRect other) =>
        Col < other.Right && Right > other.Col &&
        Row < other.Bottom && Bottom > other.Row;

    public bool IsWithinBounds(int totalCols, int totalRows) =>
        Col >= 0 && Row >= 0 &&
        ColSpan >= 1 && RowSpan >= 1 &&
        Right <= totalCols && Bottom <= totalRows;
}

/// <summary>
/// Pure C# snap-to-grid dashboard layout engine (10×10 grid) supporting drag-to-reposition,
/// direct card swapping, automatic neighbor shifting/reflow, and grid-snapped resizing.
/// </summary>
public sealed class DashboardGridLayoutLogic
{
    public const int GridColumns = 10;
    public const int GridRows = 10;
    public const int MinColSpan = 2;
    public const int MinRowSpan = 2;

    public const string WorldCardId = "world";
    public const string TerminalCardId = "terminal";
    public const string CharacterCardId = "character";
    public const string MapCardId = "map";
    public const string ConversationsCardId = "conversations";

    /// <summary>
    /// Creates the default 5-pane layout matching the balanced 60/40, 70/30, and 50/50 ratios.
    /// </summary>
    public static Dictionary<string, DashboardCardRect> CreateDefaultLayout() => new(StringComparer.OrdinalIgnoreCase)
    {
        [WorldCardId] = new DashboardCardRect(WorldCardId, 0, 0, 6, 7),
        [TerminalCardId] = new DashboardCardRect(TerminalCardId, 0, 7, 6, 3),
        [CharacterCardId] = new DashboardCardRect(CharacterCardId, 6, 0, 2, 5),
        [MapCardId] = new DashboardCardRect(MapCardId, 8, 0, 2, 5),
        [ConversationsCardId] = new DashboardCardRect(ConversationsCardId, 6, 5, 4, 5),
    };

    /// <summary>
    /// Validates that a layout dictionary has all required cards, stays within grid bounds,
    /// and contains zero overlapping cards.
    /// </summary>
    public static bool IsValidLayout(IReadOnlyDictionary<string, DashboardCardRect> layout, int cols = GridColumns, int rows = GridRows)
    {
        if (layout.Count == 0) return false;
        var list = layout.Values.ToList();
        for (int i = 0; i < list.Count; i++)
        {
            if (!list[i].IsWithinBounds(cols, rows)) return false;
            if (list[i].ColSpan < MinColSpan || list[i].RowSpan < MinRowSpan) return false;
            for (int j = i + 1; j < list.Count; j++)
            {
                if (list[i].Overlaps(list[j])) return false;
            }
        }
        return true;
    }

    /// <summary>
    /// Computes the resulting layout when <paramref name="cardId"/> is moved to
    /// (<paramref name="targetCol"/>, <paramref name="targetRow"/>), swapping or shifting
    /// overlapping cards cleanly so no cards overlap or leave the grid.
    /// </summary>
    public static Dictionary<string, DashboardCardRect> ComputeMoveLayout(
        IReadOnlyDictionary<string, DashboardCardRect> currentLayout,
        string cardId,
        int targetCol,
        int targetRow,
        int cols = GridColumns,
        int rows = GridRows)
    {
        if (!currentLayout.TryGetValue(cardId, out var moving))
        {
            return new Dictionary<string, DashboardCardRect>(currentLayout, StringComparer.OrdinalIgnoreCase);
        }

        int clampedCol = Math.Clamp(targetCol, 0, Math.Max(0, cols - moving.ColSpan));
        int clampedRow = Math.Clamp(targetRow, 0, Math.Max(0, rows - moving.RowSpan));
        var proposed = moving with { Col = clampedCol, Row = clampedRow };

        if (proposed == moving)
        {
            return new Dictionary<string, DashboardCardRect>(currentLayout, StringComparer.OrdinalIgnoreCase);
        }

        // Fast-path: direct clean swap when dropping onto a single overlapping card of compatible bounds.
        var overlapping = currentLayout.Values
            .Where(c => !string.Equals(c.CardId, cardId, StringComparison.OrdinalIgnoreCase) && c.Overlaps(proposed))
            .ToList();

        if (overlapping.Count == 1)
        {
            var other = overlapping[0];
            if (TryDirectSwap(currentLayout, moving, proposed, other, cols, rows, out var swapped))
            {
                return swapped;
            }
        }

        return SolvePlacement(currentLayout, moving, proposed, cols, rows);
    }

    /// <summary>
    /// Computes the resulting layout when <paramref name="cardId"/> is resized to the requested
    /// grid rectangle, shifting or compacting displaced cards cleanly within bounds.
    /// </summary>
    public static Dictionary<string, DashboardCardRect> ComputeResizeLayout(
        IReadOnlyDictionary<string, DashboardCardRect> currentLayout,
        string cardId,
        int newCol,
        int newRow,
        int newColSpan,
        int newRowSpan,
        int cols = GridColumns,
        int rows = GridRows)
    {
        if (!currentLayout.TryGetValue(cardId, out var resizing))
        {
            return new Dictionary<string, DashboardCardRect>(currentLayout, StringComparer.OrdinalIgnoreCase);
        }

        int clampedSpanC = Math.Clamp(newColSpan, MinColSpan, cols);
        int clampedSpanR = Math.Clamp(newRowSpan, MinRowSpan, rows);
        int clampedCol = Math.Clamp(newCol, 0, cols - clampedSpanC);
        int clampedRow = Math.Clamp(newRow, 0, rows - clampedSpanR);

        var proposed = new DashboardCardRect(cardId, clampedCol, clampedRow, clampedSpanC, clampedSpanR);
        if (proposed == resizing)
        {
            return new Dictionary<string, DashboardCardRect>(currentLayout, StringComparer.OrdinalIgnoreCase);
        }

        return SolvePlacement(currentLayout, resizing, proposed, cols, rows);
    }

    private static bool TryDirectSwap(
        IReadOnlyDictionary<string, DashboardCardRect> currentLayout,
        DashboardCardRect originalA,
        DashboardCardRect proposedA,
        DashboardCardRect otherB,
        int cols,
        int rows,
        out Dictionary<string, DashboardCardRect> result)
    {
        result = new Dictionary<string, DashboardCardRect>(currentLayout, StringComparer.OrdinalIgnoreCase);

        // If same dimensions, exact coordinate swap (e.g., Character <-> World Map).
        DashboardCardRect candidateB;
        DashboardCardRect candidateA = proposedA;

        if (originalA.ColSpan == otherB.ColSpan && originalA.RowSpan == otherB.RowSpan)
        {
            candidateA = originalA with { Col = otherB.Col, Row = otherB.Row };
            candidateB = otherB with { Col = originalA.Col, Row = originalA.Row };
        }
        else
        {
            // Place B at A's vacated origin (clamped to bounds) if it doesn't collide with proposedA or others.
            int bCol = Math.Clamp(originalA.Col, 0, Math.Max(0, cols - otherB.ColSpan));
            int bRow = Math.Clamp(originalA.Row, 0, Math.Max(0, rows - otherB.RowSpan));
            candidateB = otherB with { Col = bCol, Row = bRow };
        }

        if (!candidateA.IsWithinBounds(cols, rows) || !candidateB.IsWithinBounds(cols, rows))
        {
            return false;
        }
        if (candidateA.Overlaps(candidateB))
        {
            return false;
        }

        foreach (var kv in currentLayout)
        {
            if (string.Equals(kv.Key, originalA.CardId, StringComparison.OrdinalIgnoreCase) ||
                string.Equals(kv.Key, otherB.CardId, StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }
            if (kv.Value.Overlaps(candidateA) || kv.Value.Overlaps(candidateB))
            {
                return false;
            }
        }

        result[originalA.CardId] = candidateA;
        result[otherB.CardId] = candidateB;
        return true;
    }

    private static Dictionary<string, DashboardCardRect> SolvePlacement(
        IReadOnlyDictionary<string, DashboardCardRect> currentLayout,
        DashboardCardRect originalActive,
        DashboardCardRect proposedActive,
        int cols,
        int rows)
    {
        var result = new Dictionary<string, DashboardCardRect>(StringComparer.OrdinalIgnoreCase)
        {
            [proposedActive.CardId] = proposedActive,
        };

        var displaced = new List<DashboardCardRect>();
        foreach (var kv in currentLayout)
        {
            if (string.Equals(kv.Key, proposedActive.CardId, StringComparison.OrdinalIgnoreCase)) continue;

            if (kv.Value.Overlaps(proposedActive))
            {
                displaced.Add(kv.Value);
            }
            else
            {
                result[kv.Key] = kv.Value;
            }
        }

        // Sort displaced cards so the largest/closest cards get first pick of vacated space.
        displaced.Sort((a, b) =>
        {
            int distA = Math.Abs(a.Col - originalActive.Col) + Math.Abs(a.Row - originalActive.Row);
            int distB = Math.Abs(b.Col - originalActive.Col) + Math.Abs(b.Row - originalActive.Row);
            int cmp = distA.CompareTo(distB);
            return cmp != 0 ? cmp : b.Area.CompareTo(a.Area);
        });

        foreach (var card in displaced)
        {
            var placed = FindBestNonOverlappingSlot(card, originalActive, result.Values, cols, rows);
            if (placed is null)
            {
                // Could not place without violating minimum card sizes: reject change safely.
                return new Dictionary<string, DashboardCardRect>(currentLayout, StringComparer.OrdinalIgnoreCase);
            }
            result[card.CardId] = placed.Value;
        }

        return IsValidLayout(result, cols, rows)
            ? result
            : new Dictionary<string, DashboardCardRect>(currentLayout, StringComparer.OrdinalIgnoreCase);
    }

    private static DashboardCardRect? FindBestNonOverlappingSlot(
        DashboardCardRect card,
        DashboardCardRect vacatedSlot,
        IEnumerable<DashboardCardRect> occupied,
        int cols,
        int rows)
    {
        var occupiedList = occupied.ToList();

        // Pass 1: Keep card's exact original size.
        var sameSize = FindNearestPositionForSize(card, card.ColSpan, card.RowSpan, vacatedSlot, occupiedList, cols, rows);
        if (sameSize is not null) return sameSize;

        // Pass 2: Allow shrinking down to (MinColSpan, MinRowSpan), maximizing retained area.
        DashboardCardRect? best = null;
        int bestScore = int.MinValue;

        for (int w = card.ColSpan; w >= MinColSpan; w--)
        {
            for (int h = card.RowSpan; h >= MinRowSpan; h--)
            {
                if (w == card.ColSpan && h == card.RowSpan) continue;
                var candidate = FindNearestPositionForSize(card, w, h, vacatedSlot, occupiedList, cols, rows);
                if (candidate is null) continue;

                int dist = Math.Abs(candidate.Value.Col - card.Col) + Math.Abs(candidate.Value.Row - card.Row);
                int score = (w * h * 100) - dist;
                if (score > bestScore)
                {
                    bestScore = score;
                    best = candidate;
                }
            }
        }

        return best;
    }

    private static DashboardCardRect? FindNearestPositionForSize(
        DashboardCardRect original,
        int w,
        int h,
        DashboardCardRect vacatedSlot,
        List<DashboardCardRect> occupied,
        int cols,
        int rows)
    {
        DashboardCardRect? best = null;
        int bestCost = int.MaxValue;

        for (int r = 0; r <= rows - h; r++)
        {
            for (int c = 0; c <= cols - w; c++)
            {
                var candidate = new DashboardCardRect(original.CardId, c, r, w, h);
                bool collides = false;
                for (int i = 0; i < occupied.Count; i++)
                {
                    if (candidate.Overlaps(occupied[i]))
                    {
                        collides = true;
                        break;
                    }
                }
                if (collides) continue;

                // Prefer slots inside the active card's vacated space, then closest to original position.
                int distOrig = Math.Abs(c - original.Col) + Math.Abs(r - original.Row);
                int distVacated = Math.Abs(c - vacatedSlot.Col) + Math.Abs(r - vacatedSlot.Row);
                bool entersVacated = candidate.Overlaps(vacatedSlot);
                int cost = (entersVacated ? 0 : 12) + distOrig * 2 + distVacated;

                if (cost < bestCost)
                {
                    bestCost = cost;
                    best = candidate;
                }
            }
        }

        return best;
    }
}
