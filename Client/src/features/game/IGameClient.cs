using Google.Protobuf;
using MudReimagined.Protocol;
using MudReimagined.Shared.Bus;

namespace MudReimagined.Features.Game;

public interface IGameClient
{
    event Action<TerminalOutputEvent>? TerminalOutputReceived;
    event Action<CharacterStateEvent>? CharacterStateReceived;
    event Action<ChatMessageEvent>? ChatMessageReceived;
    event Action<CombatSwingEvent>? CombatSwingReceived;
    event Action<PartyStateEvent>? PartyStateReceived;
    event Action<AlmanacSearchResponse>? AlmanacSearchResultsReceived;

    Task SendCommandAsync(string rawCommand, CancellationToken ct = default);
    Task SelectCharacterAsync(string name, int raceId, int classId, bool lawful = true, CancellationToken ct = default);
    Task SendChatAsync(string channel, string target, string message, CancellationToken ct = default);
    Task SearchAlmanacAsync(AlmanacSearchRequest request, CancellationToken ct = default);
}

public sealed class GameClient : IGameClient
{
    private readonly IClientEventBus _eventBus;

    public event Action<TerminalOutputEvent>? TerminalOutputReceived;
    public event Action<CharacterStateEvent>? CharacterStateReceived;
    public event Action<ChatMessageEvent>? ChatMessageReceived;
    public event Action<CombatSwingEvent>? CombatSwingReceived;
    public event Action<PartyStateEvent>? PartyStateReceived;
    public event Action<AlmanacSearchResponse>? AlmanacSearchResultsReceived;

    public GameClient(IClientEventBus eventBus)
    {
        _eventBus = eventBus;

        _eventBus.Subscribe("terminal.output", envelope =>
        {
            var evt = TerminalOutputEvent.Parser.ParseFrom(envelope.Payload);
            TerminalOutputReceived?.Invoke(evt);
        });

        _eventBus.Subscribe("character.state", envelope =>
        {
            var evt = CharacterStateEvent.Parser.ParseFrom(envelope.Payload);
            CharacterStateReceived?.Invoke(evt);
        });

        _eventBus.Subscribe("chat.message", envelope =>
        {
            var evt = ChatMessageEvent.Parser.ParseFrom(envelope.Payload);
            ChatMessageReceived?.Invoke(evt);
        });

        _eventBus.Subscribe("combat.swing", envelope =>
        {
            var evt = CombatSwingEvent.Parser.ParseFrom(envelope.Payload);
            CombatSwingReceived?.Invoke(evt);
        });

        _eventBus.Subscribe("party.state", envelope =>
        {
            var evt = PartyStateEvent.Parser.ParseFrom(envelope.Payload);
            PartyStateReceived?.Invoke(evt);
        });

        _eventBus.Subscribe("almanac.search_results", envelope =>
        {
            var evt = AlmanacSearchResponse.Parser.ParseFrom(envelope.Payload);
            AlmanacSearchResultsReceived?.Invoke(evt);
        });
    }

    public Task SendCommandAsync(string rawCommand, CancellationToken ct = default)
    {
        var req = new CommandRequest { RawCommand = rawCommand };
        return _eventBus.PublishAsync("game.command", req, cancellationToken: ct);
    }

    public Task SelectCharacterAsync(string name, int raceId, int classId, bool lawful = true, CancellationToken ct = default)
    {
        var req = new SelectCharacterRequest
        {
            Name = name,
            RaceId = raceId,
            ClassId = classId,
            Lawful = lawful,
        };
        return _eventBus.PublishAsync("game.select_character", req, cancellationToken: ct);
    }

    public Task SendChatAsync(string channel, string target, string message, CancellationToken ct = default)
    {
        var req = new ChatSendRequest
        {
            Channel = channel,
            Target = target,
            Message = message,
        };
        return _eventBus.PublishAsync("chat.send", req, cancellationToken: ct);
    }

    public Task SearchAlmanacAsync(AlmanacSearchRequest request, CancellationToken ct = default)
    {
        return _eventBus.PublishAsync("almanac.search", request, cancellationToken: ct);
    }
}
