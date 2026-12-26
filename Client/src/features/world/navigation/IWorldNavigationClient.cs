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

    Task EnterWorldAsync(string roomId = "1/1382", CancellationToken cancellationToken = default);
    Task MoveAsync(string direction, CancellationToken cancellationToken = default);
    Task SearchRoomsAsync(string query, int maxResults = 12, CancellationToken cancellationToken = default);
}

public sealed class WorldNavigationClient : IWorldNavigationClient
{
    private readonly IClientEventBus _eventBus;
    private readonly IDisposable _snapshotSub;
    private readonly IDisposable _deniedSub;
    private readonly IDisposable _searchSub;
    private readonly IDisposable _actorSub;
    private readonly IDisposable _exitRevealedSub;

    public event Action<WorldSnapshotPayload>? SnapshotReceived;
    public event Action<MoveDeniedPayload>? MoveDenied;
    public event Action<SearchRoomsResponse>? SearchResultsReceived;
    public event Action<RoomActorEvent>? RoomActorChanged;
    public event Action<ExitRevealedEvent>? ExitRevealed;

    public WorldNavigationClient(IClientEventBus eventBus)
    {
        _eventBus = eventBus;
        _snapshotSub = _eventBus.Subscribe("world.snapshot", OnSnapshotEnvelope);
        _deniedSub = _eventBus.Subscribe("world.move_denied", OnMoveDeniedEnvelope);
        _searchSub = _eventBus.Subscribe("world.search_results", OnSearchResultsEnvelope);
        _actorSub = _eventBus.Subscribe("room.actor", OnRoomActorEnvelope);
        _exitRevealedSub = _eventBus.Subscribe("room.exit_revealed", OnExitRevealedEnvelope);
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

    public void Dispose()
    {
        _snapshotSub.Dispose();
        _deniedSub.Dispose();
        _searchSub.Dispose();
        _actorSub.Dispose();
        _exitRevealedSub.Dispose();
    }
}
