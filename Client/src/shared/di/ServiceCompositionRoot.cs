using Microsoft.Extensions.DependencyInjection;
using MudReimagined.Features.Authentication;
using MudReimagined.Features.Game;
using MudReimagined.Features.UI;
using MudReimagined.Features.World.Diorama;
using MudReimagined.Features.World.Navigation;
using MudReimagined.Shared.Bus;
using MudReimagined.Shared.Network;

namespace MudReimagined.Shared.DI;

/// <summary>
/// Central Dependency Injection composition root for the Godot client.
/// Register shared infrastructure and feature services here.
/// </summary>
public static class ServiceCompositionRoot
{
    public static ServiceProvider Build()
    {
        var services = new ServiceCollection();

        // Shared infrastructure
        services.AddSingleton<IWebSocketClient, NetWebSocketClient>();
        services.AddSingleton<IClientEventBus, ClientEventBus>();
        services.AddSingleton<HttpClient>();

        // UI Theme (Multi-Theme Live Restyler — defaults to Obsidian Glass)
        services.AddSingleton<IObsidianGlassTheme>(_ => ObsidianGlassStyleFactory.Default);

        // Authentication & Character Creation (F-004 / F-005)
        services.AddSingleton<CharacterCreationLogic>();
        services.AddSingleton<IAuthClient, AuthClient>();

        // World navigation, game commands/events & 2.5D diorama services
        services.AddSingleton<IArtAssetRegistry, ArtAssetRegistry>();
        services.AddSingleton<IWorldNavigationClient, WorldNavigationClient>();
        services.AddSingleton<IGameClient, GameClient>();

        return services.BuildServiceProvider();
    }
}
