using MudReimagined.Protocol;
using MudReimagined.Shared.Bus;

namespace MudReimagined.Features.World.Navigation;

public interface IWorldNavigationClient : IDisposable
{
    event Action<WorldSnapshotPayload>? SnapshotReceived;
    event Action<MoveDeniedPayload>? MoveDenied;
    event Action<SearchRoomsResponse>? SearchResultsReceived;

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

    public event Action<WorldSnapshotPayload>? SnapshotReceived;
    public event Action<MoveDeniedPayload>? MoveDenied;
    public event Action<SearchRoomsResponse>? SearchResultsReceived;

    public WorldNavigationClient(IClientEventBus eventBus)
    {
        _eventBus = eventBus;
        _snapshotSub = _eventBus.Subscribe("world.snapshot", OnSnapshotEnvelope);
        _deniedSub = _eventBus.Subscribe("world.move_denied", OnMoveDeniedEnvelope);
        _searchSub = _eventBus.Subscribe("world.search_results", OnSearchResultsEnvelope);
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

    public void Dispose()
    {
        _snapshotSub.Dispose();
        _deniedSub.Dispose();
        _searchSub.Dispose();
    }
}
