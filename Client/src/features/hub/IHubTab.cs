using Godot;

namespace MudReimagined.Features.Hub;

/// <summary>
/// Extensible contract for modular tabs registered inside <see cref="TopLeftMenuHub"/> (F-038.1).
/// Future systems can implement <see cref="IHubTab"/> and call <see cref="TopLeftMenuHub.RegisterTab"/>
/// without modifying hub internals.
/// </summary>
public interface IHubTab
{
    /// <summary>Unique identifier for programmatic tab selection.</summary>
    string TabId { get; }

    /// <summary>Human-readable label shown on the tab button.</summary>
    string DisplayTitle { get; }

    /// <summary>Short glyph or icon prefix shown beside the tab label.</summary>
    string IconGlyph { get; }

    /// <summary>Ascending display order in the hub tab bar.</summary>
    int SortOrder { get; }

    /// <summary>Root Godot <see cref="Control"/> mounted in the hub's content region.</summary>
    Control View { get; }

    /// <summary>Invoked when the user switches to this tab.</summary>
    void OnTabActivated();
}
