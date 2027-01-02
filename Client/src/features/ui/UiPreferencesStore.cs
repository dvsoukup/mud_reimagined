using Godot;
using MudReimagined.Features.Automation;
using System.Text.Json;

namespace MudReimagined.Features.UI;

/// <summary>
/// Serializable user UI preferences (selected theme, card layout lock, and custom grid coordinates).
/// </summary>
public sealed class UiPreferencesData
{
    public string Theme { get; set; } = UiThemePreset.ObsidianGlass.ToString();
    public bool LayoutLocked { get; set; }
    public List<DashboardCardRectDto>? Cards { get; set; }
    public PartyAutomationSettings? PartyAutomation { get; set; }
}

/// <summary>
/// Configurable display options for the Realm &amp; Character tab bar.
/// Supports Condensed (no HP/MP bars) vs Expanded (HP/MP bars visible) presets
/// plus granular toggles for Name, Level, Class, HP/MP bars, and HP/MP numbers.
/// </summary>
public sealed class CharacterTabDisplayOptions
{
    public bool ExpandedMode { get; set; } = true;
    public bool ShowName { get; set; } = true;
    public bool ShowLevel { get; set; } = true;
    public bool ShowClass { get; set; } = false;
    public bool ShowHpMpBars { get; set; } = true;
    public bool ShowHpMpNumbers { get; set; } = true;

    public CharacterTabDisplayOptions Clone() => new()
    {
        ExpandedMode = ExpandedMode,
        ShowName = ShowName,
        ShowLevel = ShowLevel,
        ShowClass = ShowClass,
        ShowHpMpBars = ShowHpMpBars,
        ShowHpMpNumbers = ShowHpMpNumbers,
    };

    public void ApplyPreset(bool expanded)
    {
        ExpandedMode = expanded;
        ShowHpMpBars = expanded;
        ShowHpMpNumbers = expanded;
        if (!ShowName && !ShowLevel && !ShowClass)
        {
            ShowName = true;
        }
    }

    public static CharacterTabDisplayOptions CreateExpanded() => new()
    {
        ExpandedMode = true,
        ShowName = true,
        ShowLevel = true,
        ShowClass = false,
        ShowHpMpBars = true,
        ShowHpMpNumbers = true,
    };

    public static CharacterTabDisplayOptions CreateCondensed() => new()
    {
        ExpandedMode = false,
        ShowName = true,
        ShowLevel = false,
        ShowClass = false,
        ShowHpMpBars = false,
        ShowHpMpNumbers = false,
    };
}

/// <summary>
/// Client-wide / global UI preferences shared across all characters
/// (character tab bar style, dashboard card grid layout, layout lock, and character stat pill order).
/// </summary>
public sealed class GlobalUiPreferencesData
{
    public CharacterTabDisplayOptions CharacterTabs { get; set; } = CharacterTabDisplayOptions.CreateExpanded();
    public bool LayoutLocked { get; set; }
    public List<DashboardCardRectDto>? Cards { get; set; }
    public List<string>? CharacterPillOrder { get; set; }
}

/// <summary>
/// Root container storing global UI preferences and per-character UI preferences keyed by character name.
/// </summary>
public sealed class UiPreferencesFile
{
    public GlobalUiPreferencesData Global { get; set; } = new();
    public Dictionary<string, UiPreferencesData> Characters { get; set; } = new(StringComparer.OrdinalIgnoreCase);
}

public sealed class DashboardCardRectDto
{
    public string CardId { get; set; } = "";
    public int Col { get; set; }
    public int Row { get; set; }
    public int ColSpan { get; set; }
    public int RowSpan { get; set; }
}

/// <summary>
/// Persists and restores per-character UI theme and customizable card grid layout preferences as JSON.
/// </summary>
public static class UiPreferencesStore
{
    private const string DefaultGodotPath = "user://ui_preferences.json";

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        WriteIndented = true,
        PropertyNameCaseInsensitive = true,
    };

    public static string ResolveDefaultFilePath() => ProjectSettings.GlobalizePath(DefaultGodotPath);

    /// <summary>Loads account-wide / global UI preferences (such as character tab display options).</summary>
    public static GlobalUiPreferencesData LoadGlobal(string? filePath = null)
    {
        var file = LoadAll(filePath);
        return file.Global ?? new GlobalUiPreferencesData();
    }

    /// <summary>Saves account-wide / global UI preferences without altering per-character settings.</summary>
    public static void SaveGlobal(GlobalUiPreferencesData data, string? filePath = null)
    {
        var file = LoadAll(filePath);
        file.Global = data ?? new GlobalUiPreferencesData();
        SaveAll(file, filePath);
    }

    /// <summary>Loads the saved UI preferences for a specific character (defaulting to Obsidian Glass &amp; default layout).</summary>
    public static UiPreferencesData LoadForCharacter(string characterKey, string? filePath = null)
    {
        string normalizedKey = NormalizeKey(characterKey);
        if (string.IsNullOrEmpty(normalizedKey)) return new UiPreferencesData();

        var file = LoadAll(filePath);
        if (file.Characters.TryGetValue(normalizedKey, out var prefs) && prefs is not null)
        {
            return prefs;
        }
        return new UiPreferencesData();
    }

    /// <summary>Saves the UI preferences for a specific character without altering other characters' settings.</summary>
    public static void SaveForCharacter(string characterKey, UiPreferencesData data, string? filePath = null)
    {
        string normalizedKey = NormalizeKey(characterKey);
        if (string.IsNullOrEmpty(normalizedKey)) return;

        var file = LoadAll(filePath);
        file.Characters[normalizedKey] = data;
        SaveAll(file, filePath);
    }

    public static UiPreferencesData Load(string? filePath = null)
    {
        string path = filePath ?? ResolveDefaultFilePath();
        try
        {
            if (File.Exists(path))
            {
                string json = File.ReadAllText(path);
                var parsed = JsonSerializer.Deserialize<UiPreferencesData>(json, JsonOptions);
                if (parsed is not null) return parsed;
            }
        }
        catch
        {
            // Fall back to defaults on corrupted/unreadable file.
        }
        return new UiPreferencesData();
    }

    public static void Save(UiPreferencesData data, string? filePath = null)
    {
        string path = filePath ?? ResolveDefaultFilePath();
        try
        {
            string? dir = Path.GetDirectoryName(path);
            if (!string.IsNullOrEmpty(dir))
            {
                Directory.CreateDirectory(dir);
            }
            File.WriteAllText(path, JsonSerializer.Serialize(data, JsonOptions));
        }
        catch
        {
            // Ignore disk errors in sandboxed/read-only environments.
        }
    }

    private static UiPreferencesFile LoadAll(string? filePath)
    {
        string path = filePath ?? ResolveDefaultFilePath();
        try
        {
            if (File.Exists(path))
            {
                string json = File.ReadAllText(path);
                var parsed = JsonSerializer.Deserialize<UiPreferencesFile>(json, JsonOptions);
                if (parsed is not null && (parsed.Characters is not null || parsed.Global is not null))
                {
                    return new UiPreferencesFile
                    {
                        Global = parsed.Global ?? new GlobalUiPreferencesData(),
                        Characters = parsed.Characters is not null
                            ? new Dictionary<string, UiPreferencesData>(parsed.Characters, StringComparer.OrdinalIgnoreCase)
                            : new Dictionary<string, UiPreferencesData>(StringComparer.OrdinalIgnoreCase),
                    };
                }
            }
        }
        catch
        {
            // Ignore malformed or legacy single-profile files; fresh per-character map will be created.
        }
        return new UiPreferencesFile();
    }

    private static void SaveAll(UiPreferencesFile file, string? filePath)
    {
        string path = filePath ?? ResolveDefaultFilePath();
        try
        {
            string? dir = Path.GetDirectoryName(path);
            if (!string.IsNullOrEmpty(dir))
            {
                Directory.CreateDirectory(dir);
            }
            File.WriteAllText(path, JsonSerializer.Serialize(file, JsonOptions));
        }
        catch
        {
            // Ignore disk errors in sandboxed/read-only environments.
        }
    }

    private static string NormalizeKey(string? characterKey) =>
        string.IsNullOrWhiteSpace(characterKey) ? "" : characterKey.Trim();

    public static readonly string[] DefaultCharacterPillOrder = { "bag", "stats", "wealth", "encum", "lives" };

    public static List<string> NormalizeCharacterPillOrder(IReadOnlyList<string>? order)
    {
        var result = new List<string>(DefaultCharacterPillOrder.Length);
        if (order is not null)
        {
            foreach (string raw in order)
            {
                string norm = raw?.Trim().ToLowerInvariant() ?? "";
                if (DefaultCharacterPillOrder.Contains(norm) && !result.Contains(norm))
                {
                    result.Add(norm);
                }
            }
        }
        foreach (string def in DefaultCharacterPillOrder)
        {
            if (!result.Contains(def)) result.Add(def);
        }
        return result;
    }

    public static Dictionary<string, DashboardCardRect> ExtractValidLayoutOrDefault(GlobalUiPreferencesData data) =>
        ExtractValidLayoutFromDtos(data?.Cards);

    public static Dictionary<string, DashboardCardRect> ExtractValidLayoutOrDefault(UiPreferencesData data) =>
        ExtractValidLayoutFromDtos(data?.Cards);

    private static Dictionary<string, DashboardCardRect> ExtractValidLayoutFromDtos(List<DashboardCardRectDto>? cards)
    {
        if (cards is null || cards.Count == 0)
        {
            return DashboardGridLayoutLogic.CreateDefaultLayout();
        }

        var map = new Dictionary<string, DashboardCardRect>(StringComparer.OrdinalIgnoreCase);
        foreach (var dto in cards)
        {
            if (string.IsNullOrWhiteSpace(dto.CardId)) continue;
            map[dto.CardId] = new DashboardCardRect(dto.CardId, dto.Col, dto.Row, dto.ColSpan, dto.RowSpan);
        }

        var defaults = DashboardGridLayoutLogic.CreateDefaultLayout();
        bool hasAllDefaults = defaults.Keys.All(k => map.ContainsKey(k));
        return hasAllDefaults && DashboardGridLayoutLogic.IsValidLayout(map)
            ? map
            : defaults;
    }

    public static List<DashboardCardRectDto> ToDtos(IReadOnlyDictionary<string, DashboardCardRect> layout) =>
        layout.Values
            .Select(r => new DashboardCardRectDto
            {
                CardId = r.CardId,
                Col = r.Col,
                Row = r.Row,
                ColSpan = r.ColSpan,
                RowSpan = r.RowSpan,
            })
            .ToList();
}
