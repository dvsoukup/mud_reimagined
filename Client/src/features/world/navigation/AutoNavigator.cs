using MudReimagined.Protocol;

namespace MudReimagined.Features.World.Navigation;

/// <summary>
/// Represents a single directed movement step along a computed navigation path.
/// </summary>
/// <param name="Direction">Cardinal, diagonal, vertical, or portal direction command (e.g., "N", "SE", "U").</param>
/// <param name="TargetRoomId">Destination room ID reached by taking this step.</param>
public sealed record NavStep(string Direction, string TargetRoomId);

/// <summary>
/// Lightweight directed edge in the client-side room navigation graph.
/// </summary>
/// <param name="Direction">Direction label for traversing this edge.</param>
/// <param name="TargetRoomId">Target room ID.</param>
/// <param name="IsDoor">True if this exit passes through a door.</param>
/// <param name="IsHidden">True if this exit is concealed/secret.</param>
/// <param name="IsTeleportLink">True if this edge is a non-adjacent or portal teleport transition.</param>
/// <param name="IsCrossMap">True if this edge transitions between different map numbers.</param>
public sealed record RoomGraphEdge(
    string Direction,
    string TargetRoomId,
    bool IsDoor = false,
    bool IsHidden = false,
    bool IsTeleportLink = false,
    bool IsCrossMap = false);

/// <summary>
/// Lightweight room node stored in the client-side navigation graph.
/// </summary>
public sealed class RoomGraphNode
{
    private readonly List<RoomGraphEdge> _edges = new();

    /// <summary>Unique room identifier (e.g., "1/1382").</summary>
    public string RoomId { get; }

    /// <summary>Display name of the room.</summary>
    public string Name { get; set; }

    /// <summary>Map/zone number containing this room.</summary>
    public int MapNumber { get; set; }

    /// <summary>Biome key used for visual rendering and inspection.</summary>
    public string Biome { get; set; }

    /// <summary>Global 2D/3D map X grid coordinate.</summary>
    public int GridX { get; set; }

    /// <summary>Global 2D/3D map Y (elevation) grid coordinate.</summary>
    public int GridY { get; set; }

    /// <summary>Global 2D/3D map Z grid coordinate.</summary>
    public int GridZ { get; set; }

    /// <summary>Outgoing directed edges from this room.</summary>
    public IReadOnlyList<RoomGraphEdge> Edges => _edges;

    /// <summary>Creates a new room graph node with optional metadata and coordinates.</summary>
    public RoomGraphNode(
        string roomId,
        string name = "",
        int mapNumber = 0,
        string biome = "",
        int gridX = 0,
        int gridY = 0,
        int gridZ = 0)
    {
        RoomId = roomId;
        Name = name;
        MapNumber = mapNumber;
        Biome = biome;
        GridX = gridX;
        GridY = gridY;
        GridZ = gridZ;
    }

    /// <summary>
    /// Adds or replaces an outgoing edge matching the same direction and target room ID.
    /// </summary>
    public void AddOrUpdateEdge(RoomGraphEdge edge)
    {
        int existingIndex = _edges.FindIndex(e =>
            e.Direction.Equals(edge.Direction, StringComparison.OrdinalIgnoreCase) &&
            e.TargetRoomId.Equals(edge.TargetRoomId, StringComparison.OrdinalIgnoreCase));

        if (existingIndex >= 0)
        {
            _edges[existingIndex] = edge;
        }
        else
        {
            _edges.Add(edge);
        }
    }
}

/// <summary>
/// Active operational mode for <see cref="AutoNavigator"/>.
/// </summary>
public enum AutoNavMode
{
    /// <summary>No navigation or grinding loop is active.</summary>
    Idle,

    /// <summary>Point-to-point navigation toward a single destination room.</summary>
    NavigateToRoom,

    /// <summary>Continuous cyclic/back-and-forth traversal across ordered waypoints.</summary>
    GrindLoop,
}

/// <summary>
/// Runtime state of the <see cref="AutoNavigator"/> state machine.
/// </summary>
public enum AutoNavState
{
    /// <summary>Navigator is stopped and inactive.</summary>
    Idle,

    /// <summary>Navigator is actively stepping toward its current destination.</summary>
    Running,

    /// <summary>Paused manually by the player via <see cref="AutoNavigator.Pause"/>.</summary>
    PausedByUser,

    /// <summary>Automatically paused because the player is currently in combat.</summary>
    PausedForCombat,

    /// <summary>Automatically paused because the player's HP fell below the safety threshold.</summary>
    PausedForLowHp,

    /// <summary>Point-to-point navigation reached its destination room.</summary>
    Completed,

    /// <summary>No valid path exists from the player's current room to the active target.</summary>
    Blocked,
}

/// <summary>
/// Pure C# client-side pathfinder and auto-navigation / XP grinding loop state machine (F-027).
/// Maintains a lightweight room graph synchronized from <see cref="WorldSnapshotPayload"/> and
/// <see cref="GlobalMapResponse"/>, computes shortest paths via BFS, enforces movement cooldowns,
/// and automatically pauses when the player enters combat or drops below a safe HP percentage.
/// </summary>
public sealed class AutoNavigator
{
    /// <summary>Default minimum delay between emitted movement steps in seconds.</summary>
    public const double DefaultMoveCooldownSeconds = 0.65;

    /// <summary>Default minimum HP percentage (0..100) required to keep moving safely.</summary>
    public const double DefaultMinSafeHpPercent = 30.0;

    /// <summary>Lower bound for valid HP percentage values.</summary>
    public const double MinValidHpPercent = 0.0;

    /// <summary>Upper bound for valid HP percentage values.</summary>
    public const double MaxValidHpPercent = 100.0;

    private readonly Func<DateTimeOffset> _clock;
    private readonly Dictionary<string, RoomGraphNode> _nodes = new(StringComparer.OrdinalIgnoreCase);
    private readonly List<string> _waypoints = new();

    private List<NavStep> _currentPath = new();
    private int _pathIndex;
    private int _currentWaypointIndex;
    private bool _allowHidden;
    private string? _expectedOriginRoomId;
    private DateTimeOffset? _lastStepTimestamp;

    /// <summary>Raised whenever <see cref="State"/> transitions to a new value.</summary>
    public event Action<AutoNavState>? StateChanged;

    /// <summary>Current high-level navigation mode.</summary>
    public AutoNavMode Mode { get; private set; } = AutoNavMode.Idle;

    /// <summary>Current execution state of the navigator.</summary>
    public AutoNavState State { get; private set; } = AutoNavState.Idle;

    /// <summary>Active target room ID (single destination or current loop waypoint).</summary>
    public string? TargetRoomId { get; private set; }

    /// <summary>Ordered list of waypoint room IDs when running a grinding loop.</summary>
    public IReadOnlyList<string> Waypoints => _waypoints;

    /// <summary>Index of the active waypoint inside <see cref="Waypoints"/>.</summary>
    public int CurrentWaypointIndex => _currentWaypointIndex;

    /// <summary>Most recently computed path steps toward <see cref="TargetRoomId"/>.</summary>
    public IReadOnlyList<NavStep> CurrentPath => _currentPath;

    /// <summary>Number of remaining steps in <see cref="CurrentPath"/>.</summary>
    public int RemainingSteps => Math.Max(0, _currentPath.Count - _pathIndex);

    /// <summary>Minimum elapsed interval enforced between emitted movement directions.</summary>
    public TimeSpan MoveCooldown { get; }

    /// <summary>Minimum HP percentage (0..100) below which auto-navigation pauses for safety.</summary>
    public double MinSafeHpPercent { get; }

    /// <summary>Total number of room nodes currently indexed in the local navigation graph.</summary>
    public int NodeCount => _nodes.Count;

    /// <summary>True while navigating or auto-paused for combat/low HP.</summary>
    public bool IsActive => State is AutoNavState.Running
        or AutoNavState.PausedForCombat
        or AutoNavState.PausedForLowHp;

    /// <summary>True when paused manually or automatically for combat/low HP.</summary>
    public bool IsPaused => State is AutoNavState.PausedByUser
        or AutoNavState.PausedForCombat
        or AutoNavState.PausedForLowHp;

    /// <summary>
    /// Creates an <see cref="AutoNavigator"/> with configurable cooldown, HP safety threshold, and clock.
    /// </summary>
    /// <param name="moveCooldown">Minimum interval between steps. Defaults to <see cref="DefaultMoveCooldownSeconds"/>s.</param>
    /// <param name="minSafeHpPercent">HP percentage (0..100) below which movement auto-pauses. Defaults to 30%.</param>
    /// <param name="clock">Optional time provider for deterministic unit testing.</param>
    public AutoNavigator(
        TimeSpan? moveCooldown = null,
        double minSafeHpPercent = DefaultMinSafeHpPercent,
        Func<DateTimeOffset>? clock = null)
    {
        var resolvedCooldown = moveCooldown ?? TimeSpan.FromSeconds(DefaultMoveCooldownSeconds);
        if (resolvedCooldown < TimeSpan.Zero)
        {
            throw new ArgumentOutOfRangeException(nameof(moveCooldown), "Move cooldown cannot be negative.");
        }

        MoveCooldown = resolvedCooldown;
        MinSafeHpPercent = Math.Clamp(minSafeHpPercent, MinValidHpPercent, MaxValidHpPercent);
        _clock = clock ?? (() => DateTimeOffset.UtcNow);
    }

    /// <summary>Returns the indexed <see cref="RoomGraphNode"/> for <paramref name="roomId"/>, or null if unknown.</summary>
    public RoomGraphNode? GetNode(string roomId)
    {
        if (string.IsNullOrWhiteSpace(roomId))
        {
            return null;
        }

        return _nodes.TryGetValue(roomId.Trim(), out var node) ? node : null;
    }

    /// <summary>Clears all indexed nodes and edges from the client-side navigation graph.</summary>
    public void ClearGraph()
    {
        _nodes.Clear();
    }

    /// <summary>Adds or updates a room node in the client-side navigation graph.</summary>
    public RoomGraphNode AddOrUpdateNode(
        string roomId,
        string name = "",
        int mapNumber = 0,
        string biome = "",
        int gridX = 0,
        int gridY = 0,
        int gridZ = 0)
    {
        string normalizedId = roomId.Trim();
        if (_nodes.TryGetValue(normalizedId, out var existing))
        {
            if (!string.IsNullOrEmpty(name)) existing.Name = name;
            if (mapNumber != 0) existing.MapNumber = mapNumber;
            if (!string.IsNullOrEmpty(biome)) existing.Biome = biome;
            if (gridX != 0 || gridY != 0 || gridZ != 0)
            {
                existing.GridX = gridX;
                existing.GridY = gridY;
                existing.GridZ = gridZ;
            }
            return existing;
        }

        var created = new RoomGraphNode(normalizedId, name, mapNumber, biome, gridX, gridY, gridZ);
        _nodes[normalizedId] = created;
        return created;
    }

    /// <summary>Adds or updates a directed edge between two rooms, creating stub nodes if needed.</summary>
    public void AddEdge(string fromRoomId, RoomGraphEdge edge)
    {
        if (string.IsNullOrWhiteSpace(fromRoomId) || string.IsNullOrWhiteSpace(edge.TargetRoomId))
        {
            return;
        }

        var fromNode = AddOrUpdateNode(fromRoomId);
        AddOrUpdateNode(edge.TargetRoomId);
        fromNode.AddOrUpdateEdge(edge);
    }

    /// <summary>
    /// Merges visible rooms and exits from a sliding-window <see cref="WorldSnapshotPayload"/>
    /// into the client-side navigation graph.
    /// </summary>
    public void SyncFromSnapshot(WorldSnapshotPayload snapshot)
    {
        ArgumentNullException.ThrowIfNull(snapshot);

        foreach (var room in snapshot.VisibleRooms)
        {
            if (string.IsNullOrWhiteSpace(room.RoomId)) continue;

            var node = AddOrUpdateNode(
                roomId: room.RoomId,
                name: room.Name,
                mapNumber: room.MapNumber,
                biome: room.Biome);

            foreach (var exit in room.Exits)
            {
                if (exit.IsRoadblocked || string.IsNullOrWhiteSpace(exit.TargetRoomId))
                {
                    continue;
                }

                bool stillHidden = exit.IsHidden && !exit.IsRevealed;
                bool isCrossMap = exit.TargetMapNumber != 0 && exit.TargetMapNumber != room.MapNumber;

                AddOrUpdateNode(exit.TargetRoomId, mapNumber: exit.TargetMapNumber);
                node.AddOrUpdateEdge(new RoomGraphEdge(
                    Direction: exit.Direction,
                    TargetRoomId: exit.TargetRoomId,
                    IsDoor: exit.IsDoor,
                    IsHidden: stillHidden,
                    IsTeleportLink: isCrossMap,
                    IsCrossMap: isCrossMap));
            }
        }
    }

    /// <summary>
    /// Merges all rooms and edges from a <see cref="GlobalMapResponse"/> into the client-side navigation graph.
    /// </summary>
    public void SyncFromGlobalMap(GlobalMapResponse response)
    {
        ArgumentNullException.ThrowIfNull(response);

        foreach (var room in response.Rooms)
        {
            if (string.IsNullOrWhiteSpace(room.RoomId)) continue;

            AddOrUpdateNode(
                roomId: room.RoomId,
                name: room.Name,
                mapNumber: room.MapNumber,
                biome: room.Biome,
                gridX: room.GridX,
                gridY: room.GridY,
                gridZ: room.GridZ);
        }

        foreach (var edge in response.Edges)
        {
            if (string.IsNullOrWhiteSpace(edge.FromRoomId) || string.IsNullOrWhiteSpace(edge.ToRoomId))
            {
                continue;
            }

            AddEdge(
                edge.FromRoomId,
                new RoomGraphEdge(
                    Direction: edge.Direction,
                    TargetRoomId: edge.ToRoomId,
                    IsDoor: edge.IsDoor,
                    IsHidden: edge.IsHidden,
                    IsTeleportLink: edge.IsTeleportLink,
                    IsCrossMap: edge.IsCrossMap));
        }
    }

    /// <summary>
    /// Computes the shortest path from <paramref name="fromRoomId"/> to <paramref name="toRoomId"/>
    /// using Breadth-First Search (BFS). Returns an empty list if already at the destination or unreachable.
    /// </summary>
    /// <param name="fromRoomId">Origin room ID.</param>
    /// <param name="toRoomId">Destination room ID.</param>
    /// <param name="allowHidden">When true, hidden/secret edges may be traversed.</param>
    /// <returns>Ordered list of <see cref="NavStep"/> entries leading from origin to destination.</returns>
    public List<NavStep> FindPath(string fromRoomId, string toRoomId, bool allowHidden = false)
    {
        TryFindPath(fromRoomId, toRoomId, out var path, allowHidden);
        return path;
    }

    /// <summary>
    /// Attempts to compute the shortest BFS path between two rooms.
    /// Returns true if a valid route exists (including zero steps when origin equals destination).
    /// </summary>
    public bool TryFindPath(
        string fromRoomId,
        string toRoomId,
        out List<NavStep> path,
        bool allowHidden = false)
    {
        path = new List<NavStep>();
        if (string.IsNullOrWhiteSpace(fromRoomId) || string.IsNullOrWhiteSpace(toRoomId))
        {
            return false;
        }

        string start = fromRoomId.Trim();
        string goal = toRoomId.Trim();

        if (RoomIdsEqual(start, goal))
        {
            return true;
        }

        if (!_nodes.ContainsKey(start) || !_nodes.ContainsKey(goal))
        {
            return false;
        }

        var queue = new Queue<string>();
        var visited = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { start };
        var parentByRoom = new Dictionary<string, (string PreviousRoomId, string Direction)>(StringComparer.OrdinalIgnoreCase);

        queue.Enqueue(start);

        while (queue.Count > 0)
        {
            string current = queue.Dequeue();
            if (!_nodes.TryGetValue(current, out var node))
            {
                continue;
            }

            foreach (var edge in node.Edges)
            {
                if (edge.IsHidden && !allowHidden)
                {
                    continue;
                }

                if (!visited.Add(edge.TargetRoomId))
                {
                    continue;
                }

                parentByRoom[edge.TargetRoomId] = (current, edge.Direction);

                if (RoomIdsEqual(edge.TargetRoomId, goal))
                {
                    path = ReconstructPath(start, edge.TargetRoomId, parentByRoom);
                    return true;
                }

                queue.Enqueue(edge.TargetRoomId);
            }
        }

        return false;
    }

    /// <summary>
    /// Starts room-to-room auto-navigation toward <paramref name="targetRoomId"/>.
    /// </summary>
    /// <param name="targetRoomId">Destination room ID to navigate toward.</param>
    /// <param name="allowHidden">When true, secret/hidden edges may be used in pathfinding.</param>
    public void StartNavigateTo(string targetRoomId, bool allowHidden = false)
    {
        if (string.IsNullOrWhiteSpace(targetRoomId))
        {
            throw new ArgumentException("Target room ID cannot be empty.", nameof(targetRoomId));
        }

        _waypoints.Clear();
        _currentWaypointIndex = 0;
        _currentPath.Clear();
        _pathIndex = 0;
        _expectedOriginRoomId = null;
        _lastStepTimestamp = null;
        _allowHidden = allowHidden;

        Mode = AutoNavMode.NavigateToRoom;
        TargetRoomId = targetRoomId.Trim();
        SetState(AutoNavState.Running);
    }

    /// <summary>
    /// Starts an automatic XP-grinding loop repeating across the given ordered waypoints.
    /// </summary>
    /// <param name="waypointRoomIds">Ordered list of room IDs to visit cyclically.</param>
    /// <param name="allowHidden">When true, secret/hidden edges may be used in pathfinding.</param>
    public void StartLoop(IReadOnlyList<string> waypointRoomIds, bool allowHidden = false)
    {
        ArgumentNullException.ThrowIfNull(waypointRoomIds);

        _waypoints.Clear();
        foreach (string id in waypointRoomIds)
        {
            if (!string.IsNullOrWhiteSpace(id))
            {
                _waypoints.Add(id.Trim());
            }
        }

        if (_waypoints.Count == 0)
        {
            Stop();
            return;
        }

        _currentWaypointIndex = 0;
        _currentPath.Clear();
        _pathIndex = 0;
        _expectedOriginRoomId = null;
        _lastStepTimestamp = null;
        _allowHidden = allowHidden;

        Mode = AutoNavMode.GrindLoop;
        TargetRoomId = _waypoints[0];
        SetState(AutoNavState.Running);
    }

    /// <summary>Manually pauses active navigation or loop traversal until <see cref="Resume"/> is called.</summary>
    public void Pause()
    {
        if (Mode == AutoNavMode.Idle) return;

        if (State is AutoNavState.Running or AutoNavState.PausedForCombat or AutoNavState.PausedForLowHp)
        {
            SetState(AutoNavState.PausedByUser);
        }
    }

    /// <summary>Resumes paused navigation or loop traversal.</summary>
    public void Resume()
    {
        if (Mode == AutoNavMode.Idle) return;

        if (State is AutoNavState.PausedByUser or AutoNavState.PausedForCombat or AutoNavState.PausedForLowHp)
        {
            SetState(AutoNavState.Running);
        }
    }

    /// <summary>Stops all active navigation or grinding loops and resets state to <see cref="AutoNavState.Idle"/>.</summary>
    public void Stop()
    {
        Mode = AutoNavMode.Idle;
        TargetRoomId = null;
        _waypoints.Clear();
        _currentWaypointIndex = 0;
        _currentPath.Clear();
        _pathIndex = 0;
        _expectedOriginRoomId = null;
        _lastStepTimestamp = null;
        SetState(AutoNavState.Idle);
    }

    /// <summary>
    /// Advances the auto-navigation state machine for the player's current room and combat/health status.
    /// </summary>
    /// <param name="currentRoomId">Player's current room ID.</param>
    /// <param name="inCombat">True if the player is currently engaged in combat.</param>
    /// <param name="hpPercent">Player's current HP percentage on a 0..100 scale.</param>
    /// <returns>Next movement direction command (e.g., "N", "E"), or null if waiting, paused, blocked, or finished.</returns>
    public string? StepNext(string currentRoomId, bool inCombat, double hpPercent)
    {
        if (Mode == AutoNavMode.Idle ||
            State is AutoNavState.Idle or AutoNavState.Completed or AutoNavState.Blocked or AutoNavState.PausedByUser)
        {
            return null;
        }

        // Enforce combat & low-HP safety pauses before computing or emitting steps.
        if (inCombat)
        {
            SetState(AutoNavState.PausedForCombat);
            return null;
        }

        if (hpPercent < MinSafeHpPercent)
        {
            SetState(AutoNavState.PausedForLowHp);
            return null;
        }

        // Auto-resume once combat ends and HP recovers above the safety threshold.
        if (State is AutoNavState.PausedForCombat or AutoNavState.PausedForLowHp)
        {
            SetState(AutoNavState.Running);
        }

        if (string.IsNullOrWhiteSpace(currentRoomId) || string.IsNullOrWhiteSpace(TargetRoomId))
        {
            return null;
        }

        string normalizedCurrent = currentRoomId.Trim();

        // Handle arrival at the active target room (either completing navigation or advancing the loop waypoint).
        if (RoomIdsEqual(normalizedCurrent, TargetRoomId))
        {
            if (Mode == AutoNavMode.NavigateToRoom)
            {
                _currentPath.Clear();
                _pathIndex = 0;
                _expectedOriginRoomId = null;
                Mode = AutoNavMode.Idle;
                SetState(AutoNavState.Completed);
                return null;
            }

            if (Mode == AutoNavMode.GrindLoop)
            {
                if (_waypoints.Count == 0)
                {
                    Stop();
                    return null;
                }

                _currentWaypointIndex = (_currentWaypointIndex + 1) % _waypoints.Count;
                TargetRoomId = _waypoints[_currentWaypointIndex];
                _currentPath.Clear();
                _pathIndex = 0;
                _expectedOriginRoomId = null;

                // Single-waypoint loop already at its only waypoint has nowhere else to step.
                if (RoomIdsEqual(normalizedCurrent, TargetRoomId))
                {
                    return null;
                }
            }
        }

        // Respect movement cooldown interval between emitted movement commands.
        var now = _clock();
        if (_lastStepTimestamp.HasValue && (now - _lastStepTimestamp.Value) < MoveCooldown)
        {
            return null;
        }

        // Synchronize current path index with the player's actual room position.
        if (_currentPath.Count > 0 && _pathIndex < _currentPath.Count)
        {
            if (RoomIdsEqual(normalizedCurrent, _currentPath[_pathIndex].TargetRoomId))
            {
                _pathIndex++;
            }
            else if (_expectedOriginRoomId is not null && !RoomIdsEqual(normalizedCurrent, _expectedOriginRoomId))
            {
                // Player drifted or teleported off the planned route; recompute from current position.
                _currentPath.Clear();
                _pathIndex = 0;
            }
        }

        if (_currentPath.Count == 0 || _pathIndex >= _currentPath.Count)
        {
            if (!TryFindPath(normalizedCurrent, TargetRoomId!, out var computedPath, _allowHidden) ||
                computedPath.Count == 0)
            {
                _currentPath.Clear();
                _pathIndex = 0;
                SetState(AutoNavState.Blocked);
                return null;
            }

            _currentPath = computedPath;
            _pathIndex = 0;
        }

        var step = _currentPath[_pathIndex];
        _expectedOriginRoomId = normalizedCurrent;
        _lastStepTimestamp = now;
        return step.Direction;
    }

    private void SetState(AutoNavState nextState)
    {
        if (State == nextState) return;
        State = nextState;
        StateChanged?.Invoke(nextState);
    }

    private static List<NavStep> ReconstructPath(
        string start,
        string goal,
        Dictionary<string, (string PreviousRoomId, string Direction)> parentByRoom)
    {
        var steps = new List<NavStep>();
        string cursor = goal;

        while (!RoomIdsEqual(cursor, start) && parentByRoom.TryGetValue(cursor, out var parent))
        {
            steps.Add(new NavStep(parent.Direction, cursor));
            cursor = parent.PreviousRoomId;
        }

        steps.Reverse();
        return steps;
    }

    private static bool RoomIdsEqual(string? left, string? right) =>
        string.Equals(left, right, StringComparison.OrdinalIgnoreCase);
}
