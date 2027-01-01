using System.Net.WebSockets;

namespace MudReimagined.Shared.Network;

public interface IWebSocketClient : IAsyncDisposable
{
    bool IsConnected { get; }
    event Action<byte[]>? BinaryMessageReceived;
    event Action<string>? Disconnected;

    Task ConnectAsync(Uri serverUri, CancellationToken cancellationToken = default);
    Task SendBinaryAsync(byte[] payload, CancellationToken cancellationToken = default);
    Task DisconnectAsync(CancellationToken cancellationToken = default);
}

public sealed class NetWebSocketClient : IWebSocketClient
{
    private ClientWebSocket? _socket;
    private CancellationTokenSource? _receiveCts;
    private Task? _receiveLoopTask;

    public bool IsConnected => _socket?.State == WebSocketState.Open;

    public event Action<byte[]>? BinaryMessageReceived;
    public event Action<string>? Disconnected;

    public async Task ConnectAsync(Uri serverUri, CancellationToken cancellationToken = default)
    {
        await DisconnectAsync(cancellationToken);

        _socket = new ClientWebSocket();
        await _socket.ConnectAsync(serverUri, cancellationToken);

        _receiveCts = new CancellationTokenSource();
        _receiveLoopTask = Task.Run(() => ReceiveLoopAsync(_socket, _receiveCts.Token));
    }

    public async Task SendBinaryAsync(byte[] payload, CancellationToken cancellationToken = default)
    {
        if (_socket is null || _socket.State != WebSocketState.Open)
        {
            throw new InvalidOperationException("WebSocket is not connected.");
        }

        await _socket.SendAsync(
            new ArraySegment<byte>(payload),
            WebSocketMessageType.Binary,
            endOfMessage: true,
            cancellationToken
        );
    }

    public async Task DisconnectAsync(CancellationToken cancellationToken = default)
    {
        if (_receiveCts is not null)
        {
            await _receiveCts.CancelAsync();
            _receiveCts.Dispose();
            _receiveCts = null;
        }

        if (_socket is not null)
        {
            if (_socket.State == WebSocketState.Open)
            {
                await _socket.CloseAsync(WebSocketCloseStatus.NormalClosure, "Client disconnect", cancellationToken);
            }
            _socket.Dispose();
            _socket = null;
        }

        if (_receiveLoopTask is not null)
        {
            try
            {
                await _receiveLoopTask;
            }
            catch (OperationCanceledException)
            {
                // Expected on clean shutdown
            }
            _receiveLoopTask = null;
        }
    }

    private async Task ReceiveLoopAsync(ClientWebSocket socket, CancellationToken cancellationToken)
    {
        var buffer = new byte[8192];
        using var messageStream = new MemoryStream();

        try
        {
            while (!cancellationToken.IsCancellationRequested && socket.State == WebSocketState.Open)
            {
                messageStream.SetLength(0);
                WebSocketReceiveResult result;

                do
                {
                    result = await socket.ReceiveAsync(new ArraySegment<byte>(buffer), cancellationToken);
                    if (result.MessageType == WebSocketMessageType.Close)
                    {
                        Disconnected?.Invoke("Lost connection to server");
                        return;
                    }

                    messageStream.Write(buffer, 0, result.Count);
                } while (!result.EndOfMessage);

                if (result.MessageType == WebSocketMessageType.Binary)
                {
                    BinaryMessageReceived?.Invoke(messageStream.ToArray());
                }
            }
        }
        catch (OperationCanceledException)
        {
            // Clean cancellation
        }
        catch (Exception)
        {
            Disconnected?.Invoke("Lost connection to server");
        }
    }

    public async ValueTask DisposeAsync()
    {
        await DisconnectAsync();
    }
}
