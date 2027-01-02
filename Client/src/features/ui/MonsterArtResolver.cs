using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Strictly maps each catalog monster/NPC 1-to-1 to its own unique painterly cutout art asset
/// under <c>res://assets/art/monsters/&lt;key&gt;.png</c>. Preserves bespoke hand-crafted cutouts
/// (such as <c>orc_rogue</c> and <c>shadow_wolf</c>) and maps every generated PostgreSQL
/// <c>content.monsters.id</c> via <see cref="ByPostgresMonsterId"/>.
/// </summary>
public static partial class MonsterArtResolver
{
    private const string GeneratedPrefix = "monster_";

    /// <summary>
    /// Exact-name mapping for the initial bespoke hand-crafted monster cutouts.
    /// </summary>
    private static readonly Dictionary<string, string> ByExactName = new(StringComparer.OrdinalIgnoreCase)
    {
        ["orc rogue"] = "orc_rogue",
        ["shadow wolf"] = "shadow_wolf",
    };

    /// <summary>
    /// Resolves the unique painterly monster/NPC art key for a <see cref="RoomEntityProto"/>,
    /// or <c>null</c> when no dedicated art asset exists yet.
    /// </summary>
    public static string? ResolveAssetKey(RoomEntityProto? entity)
    {
        if (entity is null) return null;
        return ResolveAssetKey(entity.EntityId, entity.Name, entity.ArtKey);
    }

    /// <summary>
    /// Resolves the unique painterly monster/NPC art key for a <see cref="RoomActorEvent"/>,
    /// or <c>null</c> when no dedicated art asset exists yet.
    /// </summary>
    public static string? ResolveAssetKey(RoomActorEvent? actor)
    {
        if (actor is null) return null;
        return ResolveAssetKey(0, actor.Name, actor.ArtKey);
    }

    /// <summary>
    /// Resolves the unique painterly monster/NPC art key by exact bespoke name, PostgreSQL
    /// <c>content.monsters.id</c>, server <c>monster_&lt;id&gt;</c> art key, or normalized name.
    /// Returns <c>null</c> when no dedicated asset exists yet.
    /// </summary>
    public static string? ResolveAssetKey(int monsterId, string? monsterName, string? serverArtKey = null)
    {
        string normalizedName = NormalizeName(monsterName);
        if (!string.IsNullOrEmpty(normalizedName) && ByExactName.TryGetValue(normalizedName, out string? byExact))
        {
            return byExact;
        }

        if (monsterId > 0 && ByPostgresMonsterId.TryGetValue(monsterId, out string? byId))
        {
            return byId;
        }

        if (!string.IsNullOrWhiteSpace(serverArtKey))
        {
            string trimmedKey = serverArtKey.Trim();
            if (trimmedKey.StartsWith(GeneratedPrefix, StringComparison.OrdinalIgnoreCase) &&
                int.TryParse(trimmedKey.AsSpan(GeneratedPrefix.Length), out int parsedId) &&
                ByPostgresMonsterId.TryGetValue(parsedId, out string? byServerId))
            {
                return byServerId;
            }
        }

        if (!string.IsNullOrEmpty(normalizedName) && ByNormalizedName.TryGetValue(normalizedName, out string? byNormName))
        {
            return byNormName;
        }

        return null;
    }

    /// <summary>
    /// Returns a natural 3D world cutout height in meters based on mob archetype and name
    /// so small critters, humanoids, beasts, and towering bosses scale believably in the diorama.
    /// </summary>
    public static float ResolveWorldHeightMeters(string? mobType, string? name, string? artKey = null)
    {
        string lower = (name ?? string.Empty).Trim().ToLowerInvariant();
        if (lower.Contains("dragon") || lower.Contains("titan") || lower.Contains("colossus") || lower.Contains("behemoth"))
            return 3.35f;
        if (lower.Contains("rat") || lower.Contains("bug") || lower.Contains("beetle") || lower.Contains("slime") || lower.Contains("ooze") || lower.Contains("spider") || lower.Contains("kobold") || lower.Contains("goblin") || lower.Contains("imp") || lower.Contains("worm"))
            return 1.95f;
        if (lower.Contains("giant") || lower.Contains("ogre") || lower.Contains("troll") || lower.Contains("golem") || lower.Contains("demon") || lower.Contains("minotaur"))
            return 2.95f;

        if (string.Equals(artKey, "orc_rogue", StringComparison.OrdinalIgnoreCase))
            return 2.55f;

        return (mobType ?? string.Empty).Trim().ToLowerInvariant() switch
        {
            "beast" => 2.25f,
            "insectoid" => 1.95f,
            "demon" => 2.85f,
            "construct" => 2.75f,
            _ => 2.55f,
        };
    }

    private static string NormalizeName(string? name)
    {
        if (string.IsNullOrWhiteSpace(name)) return string.Empty;
        return string.Join(' ', name.Trim().Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));
    }
}
