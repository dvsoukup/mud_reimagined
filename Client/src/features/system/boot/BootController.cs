using Godot;
using Microsoft.Extensions.DependencyInjection;
using MudReimagined.Protocol;
using MudReimagined.Shared.Bus;
using MudReimagined.Shared.DI;
using MudReimagined.Shared.Network;

namespace MudReimagined.Features.System.Boot;

public partial class BootController : Control
{
    [Export]
    public string ServerWebSocketUrl { get; set; } = "ws://localhost:8080/ws";

    private ServiceProvider? _services;
    private IWebSocketClient? _webSocketClient;
    private IClientEventBus? _eventBus;
    private IDisposable? _pongSubscription;
    private Label? _statusLabel;

    public override void _Ready()
    {
        _statusLabel = GetNode<Label>("CenterContainer/StatusLabel");
        _services = ServiceCompositionRoot.Build();
        _webSocketClient = _services.GetRequiredService<IWebSocketClient>();
        _eventBus = _services.GetRequiredService<IClientEventBus>();

        _pongSubscription = _eventBus.Subscribe("system.pong", OnPongReceived);
        _webSocketClient.Disconnected += reason =>
            CallDeferred(nameof(SetStatus), $"Disconnected: {reason}");

        _ = ConnectAndPingAsync();
    }

    private async Task ConnectAndPingAsync()
    {
        try
        {
            CallDeferred(nameof(SetStatus), $"Connecting to {ServerWebSocketUrl}...");
            await _webSocketClient!.ConnectAsync(new Uri(ServerWebSocketUrl));

            CallDeferred(nameof(SetStatus), "Connected! Sending Protobuf ping...");
            var ping = new PingPayload
            {
                ClientTimeEpochMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
            };
            await _eventBus!.PublishAsync("system.ping", ping);
        }
        catch (Exception ex)
        {
            CallDeferred(nameof(SetStatus), $"Connection failed: {ex.Message}");
        }
    }

    private void OnPongReceived(EventEnvelope envelope)
    {
        var pong = PongPayload.Parser.ParseFrom(envelope.Payload);
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var rttMs = now - pong.ClientTimeEpochMs;
        CallDeferred(nameof(SetStatus), $"Connected to MUD: Reimagined Server! RTT: {rttMs} ms");
    }

    private void SetStatus(string text)
    {
        if (_statusLabel is not null)
        {
            _statusLabel.Text = text;
        }
    }

    public override void _ExitTree()
    {
        _pongSubscription?.Dispose();
        _services?.Dispose();
    }
}
