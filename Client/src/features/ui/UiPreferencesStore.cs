using Godot;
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
/// Persists and restores user UI theme and customizable card grid layout preferences as JSON.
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

    public static Dictionary<string, DashboardCardRect> ExtractValidLayoutOrDefault(UiPreferencesData data)
    {
        if (data.Cards is null || data.Cards.Count == 0)
        {
            return DashboardGridLayoutLogic.CreateDefaultLayout();
        }

        var map = new Dictionary<string, DashboardCardRect>(StringComparer.OrdinalIgnoreCase);
        foreach (var dto in data.Cards)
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
