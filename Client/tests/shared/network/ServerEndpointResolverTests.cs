using MudReimagined.Shared.Network;
using Xunit;

namespace MudReimagined.Client.Tests.Shared.Network;

/// <summary>
/// Unit tests for <see cref="ServerEndpointResolver"/>.
/// </summary>
public sealed class ServerEndpointResolverTests
{
    [Fact]
    public void Resolve_UsesEnvironmentOverride_WhenProvided()
    {
        const string customUrl = "wss://realm.mudreimagined.com/ws";

        Assert.Equal(customUrl, ServerEndpointResolver.Resolve(customUrl, "ws://localhost:8085/ws", isDebugBuild: true));
        Assert.Equal(customUrl, ServerEndpointResolver.Resolve(customUrl, "ws://localhost:8085/ws", isDebugBuild: false));
    }

    [Fact]
    public void Resolve_DefaultsToLocalWs_InDebugBuild()
    {
        string resolved = ServerEndpointResolver.Resolve(envUrl: null, configuredUrl: null, isDebugBuild: true);

        Assert.Equal(ServerEndpointResolver.DefaultDebugWebSocketUrl, resolved);
    }

    [Fact]
    public void Resolve_DefaultsToWssAndUpgradesInsecureConfiguredUrl_InReleaseBuild()
    {
        string fallback = ServerEndpointResolver.Resolve(envUrl: null, configuredUrl: null, isDebugBuild: false);
        Assert.Equal(ServerEndpointResolver.DefaultReleaseWebSocketUrl, fallback);

        string upgraded = ServerEndpointResolver.Resolve(
            envUrl: null,
            configuredUrl: "ws://play.mudreimagined.com:8085/ws",
            isDebugBuild: false);
        Assert.Equal("wss://play.mudreimagined.com:8085/ws", upgraded);
    }
}
