using Godot;

namespace MudReimagined.Features.World.Diorama;

public enum ArtCategory
{
    Terrain,
    Environment,
    Landmarks,
    Monsters,
    Npcs,
    Items,
}

public interface IArtAssetRegistry
{
    Texture2D Get(ArtCategory category, string assetName);
    Texture2D? TryGet(ArtCategory category, string assetName);
    void Preload(params (ArtCategory Category, string AssetName)[] entries);
}

/// <summary>
/// Centralized, O(1) cached lookup registry for organized art assets under res://assets/art/.
/// Eliminates scattered hardcoded paths and redundant ResourceLoader calls across rooms & entities.
/// </summary>
public sealed class ArtAssetRegistry : IArtAssetRegistry
{
    private const string ArtRoot = "res://assets/art";

    private static readonly Dictionary<ArtCategory, string> CategoryFolders = new()
    {
        [ArtCategory.Terrain] = "terrain",
        [ArtCategory.Environment] = "environment",
        [ArtCategory.Landmarks] = "landmarks",
        [ArtCategory.Monsters] = "monsters",
        [ArtCategory.Npcs] = "npcs",
        [ArtCategory.Items] = "items",
    };

    private readonly Dictionary<string, Texture2D> _cache = new(StringComparer.OrdinalIgnoreCase);

    public Texture2D Get(ArtCategory category, string assetName)
    {
        var tex = TryGet(category, assetName);
        if (tex is null)
        {
            throw new FileNotFoundException($"Art asset not found: {BuildPath(category, assetName)}");
        }
        return tex;
    }

    public Texture2D? TryGet(ArtCategory category, string assetName)
    {
        string key = BuildKey(category, assetName);
        if (_cache.TryGetValue(key, out var cached))
        {
            return cached;
        }

        string resPath = BuildPath(category, assetName);
        Texture2D? loaded = null;

        if (ResourceLoader.Exists(resPath))
        {
            loaded = ResourceLoader.Load<Texture2D>(resPath);
        }

        // Fallback for freshly added .png files that don't have a Godot .import file yet
        if (loaded is null)
        {
            string absPath = ProjectSettings.GlobalizePath(resPath);
            if (File.Exists(absPath))
            {
                var img = new Image();
                if (img.Load(absPath) == Error.Ok)
                {
                    loaded = ImageTexture.CreateFromImage(img);
                }
            }
        }

        if (loaded is null)
        {
            GD.PushWarning($"[ArtAssetRegistry] Missing asset '{resPath}'");
            return null;
        }

        _cache[key] = loaded;
        return loaded;
    }

    public void Preload(params (ArtCategory Category, string AssetName)[] entries)
    {
        foreach (var (category, assetName) in entries)
        {
            TryGet(category, assetName);
        }
    }

    private static string BuildKey(ArtCategory category, string assetName)
        => $"{CategoryFolders[category]}/{assetName}";

    private static string BuildPath(ArtCategory category, string assetName)
        => $"{ArtRoot}/{CategoryFolders[category]}/{assetName}.png";
}
