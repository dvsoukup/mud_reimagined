namespace MudReimagined.Shared.Network;

/// <summary>
/// Resolves the server WebSocket endpoint URL from environment configuration and build mode.
/// Supports <c>MUD_SERVER_URL</c> overrides and defaults to <c>ws://</c> in debug builds
/// and <c>wss://</c> in release builds.
/// </summary>
public static class ServerEndpointResolver
{
    public const string ServerUrlEnvVar = "MUD_SERVER_URL";
    public const string DefaultDebugWebSocketUrl = "ws://localhost:8085/ws";
    public const string DefaultReleaseWebSocketUrl = "wss://localhost:8085/ws";
#if DEBUG
    public const string DefaultBuildWebSocketUrl = DefaultDebugWebSocketUrl;
#else
    public const string DefaultBuildWebSocketUrl = DefaultReleaseWebSocketUrl;
#endif
    private const string InsecureSchemePrefix = "ws://";
    private const string SecureSchemePrefix = "wss://";

    /// <summary>
    /// Resolves the WebSocket URL using the current process environment.
    /// </summary>
    /// <param name="configuredUrl">Inspector-exported or default URL.</param>
    /// <param name="isDebugBuild">Whether the client is running as a debug build.</param>
    /// <returns>The resolved WebSocket URL string.</returns>
    public static string ResolveFromEnvironment(string? configuredUrl, bool isDebugBuild)
    {
        string? envUrl = Environment.GetEnvironmentVariable(ServerUrlEnvVar);
        return Resolve(envUrl, configuredUrl, isDebugBuild);
    }

    /// <summary>
    /// Resolves the WebSocket URL deterministically from explicit inputs (testable without mutating process env).
    /// </summary>
    /// <param name="envUrl">Value of <c>MUD_SERVER_URL</c> if present.</param>
    /// <param name="configuredUrl">Inspector-exported URL if present.</param>
    /// <param name="isDebugBuild">Whether the client is running as a debug build.</param>
    /// <returns>The resolved WebSocket URL string.</returns>
    public static string Resolve(string? envUrl, string? configuredUrl, bool isDebugBuild)
    {
        if (!string.IsNullOrWhiteSpace(envUrl))
        {
            return envUrl.Trim();
        }

        string fallback = isDebugBuild ? DefaultDebugWebSocketUrl : DefaultReleaseWebSocketUrl;
        if (string.IsNullOrWhiteSpace(configuredUrl))
        {
            return fallback;
        }

        string trimmed = configuredUrl.Trim();
        if (!isDebugBuild && trimmed.StartsWith(InsecureSchemePrefix, StringComparison.OrdinalIgnoreCase))
        {
            return SecureSchemePrefix + trimmed.Substring(InsecureSchemePrefix.Length);
        }

        return trimmed;
    }
}
