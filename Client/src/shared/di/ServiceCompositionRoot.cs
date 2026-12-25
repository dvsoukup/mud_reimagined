using Microsoft.Extensions.DependencyInjection;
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

        // World navigation & 2.5D diorama services
        services.AddSingleton<IArtAssetRegistry, ArtAssetRegistry>();
        services.AddSingleton<IWorldNavigationClient, WorldNavigationClient>();

        return services.BuildServiceProvider();
    }
}
