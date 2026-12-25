using System.Collections.Concurrent;
using Google.Protobuf;
using MudReimagined.Protocol;
using MudReimagined.Shared.Network;

namespace MudReimagined.Shared.Bus;

/// <summary>
/// Abstract, feature-agnostic event bus for the Godot client.
/// Features subscribe to incoming EventEnvelope types and publish outgoing Protobuf commands.
/// </summary>
public interface IClientEventBus : IDisposable
{
    IDisposable Subscribe(string eventType, Action<EventEnvelope> handler);
    Task PublishAsync(string eventType, IMessage payload, string scope = "", string correlationId = "", CancellationToken cancellationToken = default);
}

public sealed class ClientEventBus : IClientEventBus
{
    private readonly IWebSocketClient _webSocketClient;
    private readonly ConcurrentDictionary<string, List<Action<EventEnvelope>>> _subscribers = new();
    private readonly object _lock = new();

    public ClientEventBus(IWebSocketClient webSocketClient)
    {
        _webSocketClient = webSocketClient;
        _webSocketClient.BinaryMessageReceived += OnBinaryMessageReceived;
    }

    public IDisposable Subscribe(string eventType, Action<EventEnvelope> handler)
    {
        lock (_lock)
        {
            var list = _subscribers.GetOrAdd(eventType, _ => new List<Action<EventEnvelope>>());
            list.Add(handler);
        }

        return new Subscription(() =>
        {
            lock (_lock)
            {
                if (_subscribers.TryGetValue(eventType, out var list))
                {
                    list.Remove(handler);
                }
            }
        });
    }

    public async Task PublishAsync(
        string eventType,
        IMessage payload,
        string scope = "",
        string correlationId = "",
        CancellationToken cancellationToken = default)
    {
        var envelope = new EventEnvelope
        {
            Type = eventType,
            Payload = payload.ToByteString(),
            TimestampEpochMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
            Scope = scope,
            CorrelationId = string.IsNullOrEmpty(correlationId) ? Guid.NewGuid().ToString() : correlationId,
        };

        await _webSocketClient.SendBinaryAsync(envelope.ToByteArray(), cancellationToken);
    }

    private void OnBinaryMessageReceived(byte[] bytes)
    {
        EventEnvelope envelope;
        try
        {
            envelope = EventEnvelope.Parser.ParseFrom(bytes);
        }
        catch
        {
            return;
        }

        List<Action<EventEnvelope>>? snapshot = null;
        lock (_lock)
        {
            if (_subscribers.TryGetValue(envelope.Type, out var list))
            {
                snapshot = new List<Action<EventEnvelope>>(list);
            }
        }

        if (snapshot is null) return;

        foreach (var handler in snapshot)
        {
            handler(envelope);
        }
    }

    public void Dispose()
    {
        _webSocketClient.BinaryMessageReceived -= OnBinaryMessageReceived;
    }

    private sealed class Subscription(Action onDispose) : IDisposable
    {
        public void Dispose() => onDispose();
    }
}
