using System.Net.Http.Headers;
using System.Text.Json;
using MudReimagined.Protocol;
using MudReimagined.Shared.Bus;
using MudReimagined.Shared.Network;

namespace MudReimagined.Features.Authentication;

/// <summary>
/// Lifecycle status of a mobile QR code sign-in challenge returned by the server.
/// </summary>
public enum QrChallengeStatus
{
    Pending,
    Approved,
    Consumed,
    Expired,
    Error,
}

/// <summary>
/// Snapshot of a mobile QR sign-in challenge from <c>/api/auth/qr/create</c> or <c>/api/auth/qr/status</c>.
/// </summary>
public sealed record QrChallengeInfo(
    string Token,
    QrChallengeStatus Status,
    string ExpiresAt,
    string? SessionToken = null,
    string? AccountId = null,
    string? ErrorMessage = null);

/// <summary>
/// Client transport contract for F-004 Account Authentication (email/password, TOTP 2FA, mobile QR sign-in)
/// and F-005 Character Creation &amp; Selection over WebSocket Protobuf envelopes and HTTP REST endpoints.
/// </summary>
public interface IAuthClient : IDisposable
{
    event Action<AuthLoginResponse>? RegisterResponseReceived;
    event Action<AuthLoginResponse>? LoginResponseReceived;
    event Action<AuthLoginResponse>? LeftRealmReceived;
    event Action<CharacterCreationCatalogResponse>? CatalogReceived;
    event Action<AuthLoginResponse>? AuthErrorReceived;
    event Action<CharacterStateEvent>? CharacterEnteredRealm;
    event Action<QrChallengeInfo>? QrStatusUpdated;

    /// <summary>Sends an <c>auth.register</c> Protobuf envelope over the WebSocket bus.</summary>
    Task RegisterAsync(string email, string password, string displayName = "", string phoneNumber = "", CancellationToken ct = default);

    /// <summary>Sends an <c>auth.login</c> Protobuf envelope over the WebSocket bus.</summary>
    Task LoginAsync(string email, string password, string totpCode = "", string phoneCode = "", CancellationToken ct = default);

    /// <summary>
    /// Creates an additional concurrent server session on this WebSocket for the same account
    /// as an already-authenticated <paramref name="parentSessionToken"/>.
    /// </summary>
    Task ResumeSessionAsync(string parentSessionToken, CancellationToken ct = default);

    /// <summary>
    /// Requests local development auto-login via <c>auth.dev_login</c>. Honored only when the server
    /// explicitly enables <c>server.devAutoLoginEmail</c> / <c>DEV_AUTO_LOGIN_EMAIL</c>; ignored otherwise.
    /// </summary>
    Task DevLoginAsync(CancellationToken ct = default);

    /// <summary>Requests the playable race and class catalog via <c>auth.catalog</c>.</summary>
    Task RequestCatalogAsync(CancellationToken ct = default);

    /// <summary>Sends an <c>auth.select_character</c> Protobuf envelope to create or enter with a character.</summary>
    Task SelectCharacterAsync(SelectCharacterRequest request, CancellationToken ct = default);

    /// <summary>Enters the realm with an existing character from the account roster.</summary>
    Task SelectExistingCharacterAsync(AccountCharacterSummaryProto character, CancellationToken ct = default);

    /// <summary>Leaves the active realm character and returns to the account's character selection screen.</summary>
    Task LeaveRealmAsync(CancellationToken ct = default);

    /// <summary>Creates a new short-lived mobile QR sign-in challenge via <c>POST /api/auth/qr/create</c>.</summary>
    Task<QrChallengeInfo> CreateQrChallengeAsync(CancellationToken ct = default);

    /// <summary>Polls an active mobile QR sign-in challenge via <c>GET /api/auth/qr/status</c>.</summary>
    Task<QrChallengeInfo> PollQrChallengeAsync(string token, CancellationToken ct = default);

    /// <summary>Fetches the account's character roster via <c>GET /api/auth/characters</c> using a session token.</summary>
    Task<IReadOnlyList<AccountCharacterSummaryProto>> FetchAccountCharactersAsync(string sessionToken, CancellationToken ct = default);
}

/// <summary>
/// Default implementation of <see cref="IAuthClient"/> wrapping <see cref="IClientEventBus"/>
/// (backed by <see cref="IWebSocketClient"/>) for Protobuf auth envelopes and <see cref="HttpClient"/>
/// for mobile QR sign-in polling.
/// </summary>
public sealed class AuthClient : IAuthClient
{
    public const string EventAuthRegister = "auth.register";
    public const string EventAuthRegisterResponse = "auth.register_response";
    public const string EventAuthLogin = "auth.login";
    public const string EventAuthResumeSession = "auth.resume_session";
    public const string EventAuthDevLogin = "auth.dev_login";
    public const string EventAuthLoginResponse = "auth.login_response";
    public const string EventAuthSelectCharacter = "auth.select_character";
    public const string EventAuthLeaveRealm = "auth.leave_realm";
    public const string EventAuthLeaveRealmResponse = "auth.leave_realm_response";
    public const string EventAuthCatalog = "auth.catalog";
    public const string EventAuthCatalogResponse = "auth.catalog_response";
    public const string EventAuthError = "auth.error";
    public const string EventCharacterState = "character.state";

    private const string QrCreatePath = "/api/auth/qr/create";
    private const string QrStatusPathPrefix = "/api/auth/qr/status?token=";
    private const string CharactersPath = "/api/auth/characters";
    private const string DefaultHttpBaseUrl = "http://localhost:8085";

    private readonly IClientEventBus _eventBus;
    private readonly HttpClient _httpClient;
    private readonly Uri _httpBaseUri;

    private readonly IDisposable _registerSub;
    private readonly IDisposable _loginSub;
    private readonly IDisposable _leaveRealmSub;
    private readonly IDisposable _catalogSub;
    private readonly IDisposable _errorSub;
    private readonly IDisposable _characterStateSub;

    public event Action<AuthLoginResponse>? RegisterResponseReceived;
    public event Action<AuthLoginResponse>? LoginResponseReceived;
    public event Action<AuthLoginResponse>? LeftRealmReceived;
    public event Action<CharacterCreationCatalogResponse>? CatalogReceived;
    public event Action<AuthLoginResponse>? AuthErrorReceived;
    public event Action<CharacterStateEvent>? CharacterEnteredRealm;
    public event Action<QrChallengeInfo>? QrStatusUpdated;

    /// <summary>
    /// Creates an <see cref="AuthClient"/> with constructor-injected event bus and HTTP client collaborators.
    /// </summary>
    public AuthClient(IClientEventBus eventBus, HttpClient httpClient, Uri? httpBaseUri = null)
    {
        _eventBus = eventBus ?? throw new ArgumentNullException(nameof(eventBus));
        _httpClient = httpClient ?? throw new ArgumentNullException(nameof(httpClient));
        _httpBaseUri = httpBaseUri ?? DeriveHttpBaseUri(
            ServerEndpointResolver.ResolveFromEnvironment(ServerEndpointResolver.DefaultBuildWebSocketUrl, isDebugBuild: true));

        _registerSub = _eventBus.Subscribe(EventAuthRegisterResponse, OnRegisterResponse);
        _loginSub = _eventBus.Subscribe(EventAuthLoginResponse, OnLoginResponse);
        _leaveRealmSub = _eventBus.Subscribe(EventAuthLeaveRealmResponse, OnLeaveRealmResponse);
        _catalogSub = _eventBus.Subscribe(EventAuthCatalogResponse, OnCatalogResponse);
        _errorSub = _eventBus.Subscribe(EventAuthError, OnAuthError);
        _characterStateSub = _eventBus.Subscribe(EventCharacterState, OnCharacterState);
    }

    /// <summary>
    /// Derives the HTTP/HTTPS REST base <see cref="Uri"/> from a WebSocket endpoint URL
    /// (e.g. <c>ws://localhost:8085/ws</c> -&gt; <c>http://localhost:8085</c>).
    /// </summary>
    public static Uri DeriveHttpBaseUri(string? webSocketUrl)
    {
        if (string.IsNullOrWhiteSpace(webSocketUrl) || !Uri.TryCreate(webSocketUrl.Trim(), UriKind.Absolute, out var wsUri))
        {
            return new Uri(DefaultHttpBaseUrl);
        }

        string scheme = wsUri.Scheme.Equals("wss", StringComparison.OrdinalIgnoreCase) ? "https" : "http";
        var builder = new UriBuilder(scheme, wsUri.Host, wsUri.Port);
        return builder.Uri;
    }

    /// <inheritdoc />
    public Task RegisterAsync(string email, string password, string displayName = "", string phoneNumber = "", CancellationToken ct = default)
    {
        var req = new AuthRegisterRequest
        {
            Email = (email ?? string.Empty).Trim(),
            Password = password ?? string.Empty,
            DisplayName = (displayName ?? string.Empty).Trim(),
            PhoneNumber = (phoneNumber ?? string.Empty).Trim(),
        };
        return _eventBus.PublishAsync(EventAuthRegister, req, cancellationToken: ct);
    }

    /// <inheritdoc />
    public Task LoginAsync(string email, string password, string totpCode = "", string phoneCode = "", CancellationToken ct = default)
    {
        var req = new AuthLoginRequest
        {
            Email = (email ?? string.Empty).Trim(),
            Password = password ?? string.Empty,
            TotpCode = (totpCode ?? string.Empty).Trim(),
            PhoneCode = (phoneCode ?? string.Empty).Trim(),
        };
        return _eventBus.PublishAsync(EventAuthLogin, req, cancellationToken: ct);
    }

    /// <inheritdoc />
    public Task ResumeSessionAsync(string parentSessionToken, CancellationToken ct = default)
    {
        var req = new AuthLoginResponse
        {
            SessionToken = parentSessionToken?.Trim() ?? string.Empty,
        };
        return _eventBus.PublishAsync(EventAuthResumeSession, req, cancellationToken: ct);
    }

    /// <inheritdoc />
    public Task DevLoginAsync(CancellationToken ct = default)
    {
        return _eventBus.PublishAsync(EventAuthDevLogin, new CommandRequest(), cancellationToken: ct);
    }

    /// <inheritdoc />
    public Task RequestCatalogAsync(CancellationToken ct = default)
    {
        // Empty CommandRequest serializes to zero bytes for the payload-less auth.catalog request.
        return _eventBus.PublishAsync(EventAuthCatalog, new CommandRequest(), cancellationToken: ct);
    }

    /// <inheritdoc />
    public Task SelectCharacterAsync(SelectCharacterRequest request, CancellationToken ct = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        return _eventBus.PublishAsync(EventAuthSelectCharacter, request, cancellationToken: ct);
    }

    /// <inheritdoc />
    public Task SelectExistingCharacterAsync(AccountCharacterSummaryProto character, CancellationToken ct = default)
    {
        ArgumentNullException.ThrowIfNull(character);
        var req = new SelectCharacterRequest
        {
            Name = character.FullName,
            RaceId = character.RaceId,
            ClassId = character.ClassId,
            Lawful = true,
            ExistingPlayerId = character.PlayerId,
        };
        return _eventBus.PublishAsync(EventAuthSelectCharacter, req, cancellationToken: ct);
    }

    /// <inheritdoc />
    public Task LeaveRealmAsync(CancellationToken ct = default)
    {
        return _eventBus.PublishAsync(EventAuthLeaveRealm, new CommandRequest(), cancellationToken: ct);
    }

    /// <inheritdoc />
    public async Task<QrChallengeInfo> CreateQrChallengeAsync(CancellationToken ct = default)
    {
        try
        {
            var endpoint = new Uri(_httpBaseUri, QrCreatePath);
            using var response = await _httpClient.PostAsync(endpoint, content: null, ct);
            string body = await response.Content.ReadAsStringAsync(ct);

            if (!response.IsSuccessStatusCode)
            {
                var err = new QrChallengeInfo(string.Empty, QrChallengeStatus.Error, string.Empty, ErrorMessage: ExtractJsonError(body, "Failed to create QR challenge."));
                QrStatusUpdated?.Invoke(err);
                return err;
            }

            var info = ParseQrChallengeJson(body);
            QrStatusUpdated?.Invoke(info);
            return info;
        }
        catch (Exception ex)
        {
            var err = new QrChallengeInfo(string.Empty, QrChallengeStatus.Error, string.Empty, ErrorMessage: ex.Message);
            QrStatusUpdated?.Invoke(err);
            return err;
        }
    }

    /// <inheritdoc />
    public async Task<QrChallengeInfo> PollQrChallengeAsync(string token, CancellationToken ct = default)
    {
        try
        {
            string encodedToken = Uri.EscapeDataString(token ?? string.Empty);
            var endpoint = new Uri(_httpBaseUri, QrStatusPathPrefix + encodedToken);
            using var response = await _httpClient.GetAsync(endpoint, ct);
            string body = await response.Content.ReadAsStringAsync(ct);

            if (!response.IsSuccessStatusCode)
            {
                var err = new QrChallengeInfo(token ?? string.Empty, QrChallengeStatus.Error, string.Empty, ErrorMessage: ExtractJsonError(body, "QR challenge status check failed."));
                QrStatusUpdated?.Invoke(err);
                return err;
            }

            var info = ParseQrChallengeJson(body);
            QrStatusUpdated?.Invoke(info);
            return info;
        }
        catch (Exception ex)
        {
            var err = new QrChallengeInfo(token ?? string.Empty, QrChallengeStatus.Error, string.Empty, ErrorMessage: ex.Message);
            QrStatusUpdated?.Invoke(err);
            return err;
        }
    }

    /// <inheritdoc />
    public async Task<IReadOnlyList<AccountCharacterSummaryProto>> FetchAccountCharactersAsync(string sessionToken, CancellationToken ct = default)
    {
        var list = new List<AccountCharacterSummaryProto>();
        if (string.IsNullOrWhiteSpace(sessionToken))
        {
            return list;
        }

        var endpoint = new Uri(_httpBaseUri, CharactersPath);
        using var request = new HttpRequestMessage(HttpMethod.Get, endpoint);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", sessionToken.Trim());

        using var response = await _httpClient.SendAsync(request, ct);
        if (!response.IsSuccessStatusCode)
        {
            return list;
        }

        string body = await response.Content.ReadAsStringAsync(ct);
        using var doc = JsonDocument.Parse(body);
        if (!doc.RootElement.TryGetProperty("characters", out var charsArray) || charsArray.ValueKind != JsonValueKind.Array)
        {
            return list;
        }

        foreach (var item in charsArray.EnumerateArray())
        {
            list.Add(new AccountCharacterSummaryProto
            {
                PlayerId = item.TryGetProperty("playerId", out var pid) ? pid.GetString() ?? string.Empty : string.Empty,
                FullName = item.TryGetProperty("fullName", out var name) ? name.GetString() ?? string.Empty : string.Empty,
                RaceId = item.TryGetProperty("raceId", out var rid) ? rid.GetInt32() : CharacterCreationLogic.RaceIdHuman,
                ClassId = item.TryGetProperty("classId", out var cid) ? cid.GetInt32() : 1,
                Level = item.TryGetProperty("level", out var lvl) ? lvl.GetInt32() : 1,
                MapId = item.TryGetProperty("mapId", out var mid) ? mid.GetInt32() : 1,
                RoomId = item.TryGetProperty("roomId", out var rm) ? rm.GetInt32() : 2140,
                RealmId = item.TryGetProperty("realmId", out var rlmId) ? rlmId.GetInt32() : CharacterCreationLogic.RealmIdSilvermere,
                RealmName = item.TryGetProperty("realmName", out var rlmName) ? rlmName.GetString() ?? "Silvermere" : "Silvermere",
            });
        }

        return list;
    }

    private void OnRegisterResponse(EventEnvelope envelope)
    {
        var resp = AuthLoginResponse.Parser.ParseFrom(envelope.Payload);
        RegisterResponseReceived?.Invoke(resp);
    }

    private void OnLoginResponse(EventEnvelope envelope)
    {
        var resp = AuthLoginResponse.Parser.ParseFrom(envelope.Payload);
        LoginResponseReceived?.Invoke(resp);
    }

    private void OnLeaveRealmResponse(EventEnvelope envelope)
    {
        var resp = AuthLoginResponse.Parser.ParseFrom(envelope.Payload);
        LeftRealmReceived?.Invoke(resp);
    }

    private void OnCatalogResponse(EventEnvelope envelope)
    {
        var resp = CharacterCreationCatalogResponse.Parser.ParseFrom(envelope.Payload);
        CatalogReceived?.Invoke(resp);
    }

    private void OnAuthError(EventEnvelope envelope)
    {
        var resp = AuthLoginResponse.Parser.ParseFrom(envelope.Payload);
        AuthErrorReceived?.Invoke(resp);
    }

    private void OnCharacterState(EventEnvelope envelope)
    {
        var evt = CharacterStateEvent.Parser.ParseFrom(envelope.Payload);
        CharacterEnteredRealm?.Invoke(evt);
    }

    private static QrChallengeInfo ParseQrChallengeJson(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;

        string token = root.TryGetProperty("token", out var tokProp) ? tokProp.GetString() ?? string.Empty : string.Empty;
        string statusStr = root.TryGetProperty("status", out var statusProp) ? statusProp.GetString() ?? string.Empty : string.Empty;
        string expiresAt = root.TryGetProperty("expiresAt", out var expProp) ? expProp.GetString() ?? string.Empty : string.Empty;
        string? sessionToken = root.TryGetProperty("sessionToken", out var sessProp) ? sessProp.GetString() : null;
        string? accountId = root.TryGetProperty("accountId", out var accProp) && accProp.ValueKind == JsonValueKind.String
            ? accProp.GetString()
            : null;

        var status = statusStr.ToUpperInvariant() switch
        {
            "PENDING" => QrChallengeStatus.Pending,
            "APPROVED" => QrChallengeStatus.Approved,
            "CONSUMED" => QrChallengeStatus.Consumed,
            "EXPIRED" => QrChallengeStatus.Expired,
            _ => QrChallengeStatus.Error,
        };

        return new QrChallengeInfo(token, status, expiresAt, sessionToken, accountId);
    }

    private static string ExtractJsonError(string json, string fallback)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            if (doc.RootElement.TryGetProperty("error", out var errProp))
            {
                string? msg = errProp.GetString();
                if (!string.IsNullOrWhiteSpace(msg))
                {
                    return msg;
                }
            }
        }
        catch
        {
            // Fall back to default message if response body is not JSON.
        }

        return fallback;
    }

    /// <inheritdoc />
    public void Dispose()
    {
        _registerSub.Dispose();
        _loginSub.Dispose();
        _leaveRealmSub.Dispose();
        _catalogSub.Dispose();
        _errorSub.Dispose();
        _characterStateSub.Dispose();
    }
}
