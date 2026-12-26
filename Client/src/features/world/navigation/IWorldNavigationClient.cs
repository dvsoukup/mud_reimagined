using MudReimagined.Protocol;
using MudReimagined.Shared.Bus;

namespace MudReimagined.Features.World.Navigation;

public interface IWorldNavigationClient : IDisposable
{
    event Action<WorldSnapshotPayload>? SnapshotReceived;
    event Action<MoveDeniedPayload>? MoveDenied;
    event Action<SearchRoomsResponse>? SearchResultsReceived;
    event Action<RoomActorEvent>? RoomActorChanged;
    event Action<ExitRevealedEvent>? ExitRevealed;
    event Action<GlobalMapResponse>? GlobalMapReceived;
    event Action<FindPathResponse>? PathResultReceived;

    Task EnterWorldAsync(string roomId = "1/1382", CancellationToken cancellationToken = default);
    Task MoveAsync(string direction, CancellationToken cancellationToken = default);
    Task SearchRoomsAsync(string query, int maxResults = 12, CancellationToken cancellationToken = default);
    Task RequestGlobalMapAsync(int mapFilter = 0, bool includeHidden = false, CancellationToken cancellationToken = default);
    Task FindPathAsync(string fromRoomId, string toRoomId, bool allowHidden = false, CancellationToken cancellationToken = default);
}

public sealed class WorldNavigationClient : IWorldNavigationClient
{
    private readonly IClientEventBus _eventBus;
    private readonly IDisposable _snapshotSub;
    private readonly IDisposable _deniedSub;
    private readonly IDisposable _searchSub;
    private readonly IDisposable _actorSub;
    private readonly IDisposable _exitRevealedSub;
    private readonly IDisposable _globalMapSub;
    private readonly IDisposable _pathResultSub;

    public event Action<WorldSnapshotPayload>? SnapshotReceived;
    public event Action<MoveDeniedPayload>? MoveDenied;
    public event Action<SearchRoomsResponse>? SearchResultsReceived;
    public event Action<RoomActorEvent>? RoomActorChanged;
    public event Action<ExitRevealedEvent>? ExitRevealed;
    public event Action<GlobalMapResponse>? GlobalMapReceived;
    public event Action<FindPathResponse>? PathResultReceived;

    public WorldNavigationClient(IClientEventBus eventBus)
    {
        _eventBus = eventBus;
        _snapshotSub = _eventBus.Subscribe("world.snapshot", OnSnapshotEnvelope);
        _deniedSub = _eventBus.Subscribe("world.move_denied", OnMoveDeniedEnvelope);
        _searchSub = _eventBus.Subscribe("world.search_results", OnSearchResultsEnvelope);
        _actorSub = _eventBus.Subscribe("room.actor", OnRoomActorEnvelope);
        _exitRevealedSub = _eventBus.Subscribe("room.exit_revealed", OnExitRevealedEnvelope);
        _globalMapSub = _eventBus.Subscribe("world.map_graph_result", OnGlobalMapEnvelope);
        _pathResultSub = _eventBus.Subscribe("world.path_result", OnPathResultEnvelope);
    }

    public Task EnterWorldAsync(string roomId = "1/1382", CancellationToken cancellationToken = default)
    {
        var req = new EnterWorldRequest { RoomId = roomId };
        return _eventBus.PublishAsync("world.enter", req, cancellationToken: cancellationToken);
    }

    public Task MoveAsync(string direction, CancellationToken cancellationToken = default)
    {
        var req = new MoveRequest { Direction = direction };
        return _eventBus.PublishAsync("world.move", req, cancellationToken: cancellationToken);
    }

    public Task SearchRoomsAsync(string query, int maxResults = 12, CancellationToken cancellationToken = default)
    {
        var req = new SearchRoomsRequest { Query = query, MaxResults = maxResults };
        return _eventBus.PublishAsync("world.search", req, cancellationToken: cancellationToken);
    }

    public Task RequestGlobalMapAsync(int mapFilter = 0, bool includeHidden = false, CancellationToken cancellationToken = default)
    {
        var req = new GlobalMapRequest { MapFilter = mapFilter, IncludeHidden = includeHidden };
        return _eventBus.PublishAsync("world.map_graph", req, cancellationToken: cancellationToken);
    }

    public Task FindPathAsync(string fromRoomId, string toRoomId, bool allowHidden = false, CancellationToken cancellationToken = default)
    {
        var req = new FindPathRequest
        {
            FromRoomId = fromRoomId,
            ToRoomId = toRoomId,
            AllowHidden = allowHidden,
        };
        return _eventBus.PublishAsync("world.find_path", req, cancellationToken: cancellationToken);
    }

    private void OnSnapshotEnvelope(EventEnvelope envelope)
    {
        var snapshot = WorldSnapshotPayload.Parser.ParseFrom(envelope.Payload);
        SnapshotReceived?.Invoke(snapshot);
    }

    private void OnMoveDeniedEnvelope(EventEnvelope envelope)
    {
        var denied = MoveDeniedPayload.Parser.ParseFrom(envelope.Payload);
        MoveDenied?.Invoke(denied);
    }

    private void OnSearchResultsEnvelope(EventEnvelope envelope)
    {
        var results = SearchRoomsResponse.Parser.ParseFrom(envelope.Payload);
        SearchResultsReceived?.Invoke(results);
    }

    private void OnRoomActorEnvelope(EventEnvelope envelope)
    {
        var actor = RoomActorEvent.Parser.ParseFrom(envelope.Payload);
        RoomActorChanged?.Invoke(actor);
    }

    private void OnExitRevealedEnvelope(EventEnvelope envelope)
    {
        var evt = ExitRevealedEvent.Parser.ParseFrom(envelope.Payload);
        ExitRevealed?.Invoke(evt);
    }

    private void OnGlobalMapEnvelope(EventEnvelope envelope)
    {
        var response = GlobalMapResponse.Parser.ParseFrom(envelope.Payload);
        GlobalMapReceived?.Invoke(response);
    }

    private void OnPathResultEnvelope(EventEnvelope envelope)
    {
        var response = FindPathResponse.Parser.ParseFrom(envelope.Payload);
        PathResultReceived?.Invoke(response);
    }

    public void Dispose()
    {
        _snapshotSub.Dispose();
        _deniedSub.Dispose();
        _searchSub.Dispose();
        _actorSub.Dispose();
        _exitRevealedSub.Dispose();
        _globalMapSub.Dispose();
        _pathResultSub.Dispose();
    }
}
