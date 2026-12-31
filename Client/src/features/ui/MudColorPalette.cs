using System.Text;
using MudReimagined.Protocol;

namespace MudReimagined.Features.UI;

/// <summary>
/// Maps server-emitted MajorMUD semantic color roles to exact ANSI-inspired BBCode colors
/// matching reference/mmudreborn_open Palette 0 (Stock Default).
/// </summary>
public static class MudColorPalette
{
    public static string HexForRole(string role) => role switch
    {
        "room_name" => "#22d3ee",        // BrightCyan
        "default" => "#e2e8f0",          // White
        "room_notice" => "#06b6d4",      // Cyan ("You notice ... here.")
        "also_here_label" => "#c084fc",  // Magenta ("Also here: ")
        "also_here_player" => "#f0abfc", // BrightMagenta
        "monster_hostile" => "#e879f9",  // BrightMagenta (Hostile Align 1,2,5,6)
        "monster_guard" => "#f8fafc",    // White (Guard Align 4)
        "monster_peaceful" => "#22d3ee", // Cyan (Peaceful Align 0,3)
        "exits" => "#4ade80",            // Green ("Obvious exits:")
        "combat_hit" => "#f87171",       // BrightRed
        "combat_miss" => "#38bdf8",      // Cyan
        "combat_good" => "#4ade80",      // BrightGreen
        "combat_toggle" => "#facc15",    // Yellow (*Combat Engaged* / *Combat Off*)
        "spell_hostile" => "#f87171",    // BrightRed
        "spell_beneficial" => "#60a5fa", // BrightBlue
        "spell_fail" => "#38bdf8",       // Cyan
        "death" => "#ef4444",            // BrightRed
        "unconscious" => "#ffffff",      // White (rendered bold red bg note)
        "movement_name" => "#f87171",    // Red (player name)
        "movement_mob_name" => "#facc15",// Yellow (mob/NPC name)
        "movement_text" => "#22c55e",    // Darker Green
        "who_rep_good" => "#ffffff",     // Bold White
        "who_rep_outlaw" => "#f87171",   // Red
        "who_rep_criminal" => "#facc15", // Yellow
        "who_rep_fiend" => "#ef4444",    // Bold Red
        "who_rep_seedy" => "#94a3b8",    // Gray
        "stat_label" => "#4ade80",       // Green
        "stat_value" => "#38bdf8",       // Cyan
        "stat_modified" => "#f87171",    // BrightRed (*modified stat)
        "hp_healthy" => "#e2e8f0",       // White
        "hp_warning" => "#fef08a",       // BrightWhite/Warm
        "hp_critical" => "#f87171",      // BrightRed
        "encum_none" => "#f8fafc",       // White
        "encum_light" => "#4ade80",      // Green
        "encum_medium" => "#facc15",     // Yellow
        "encum_heavy" => "#f87171",      // Red
        "party" => "#38bdf8",            // BrightSkyCyan (Party channel)
        _ => "#e2e8f0",
    };

    public static string EscapeBbcode(string text) =>
        text.Replace("[", "[lb]").Replace("]", "[rb]");

    public static string FormatTerminalEvent(TerminalOutputEvent evt)
    {
        var sb = new StringBuilder();
        foreach (var seg in evt.Segments)
        {
            string hex = HexForRole(seg.Role);
            string safe = EscapeBbcode(seg.Text);
            if (seg.Role == "room_name" ||
                seg.Role == "combat_toggle" ||
                seg.Role == "death" ||
                seg.Role == "who_rep_good" ||
                seg.Role == "who_rep_fiend")
            {
                sb.Append($"[color={hex}][b]{safe}[/b][/color]");
            }
            else if (seg.Role == "unconscious")
            {
                sb.Append($"[bgcolor=#991b1b][color=#ffffff][b] {safe} [/b][/color][/bgcolor]");
            }
            else
            {
                sb.Append($"[color={hex}]{safe}[/color]");
            }
        }
        if (evt.Newline) sb.Append('\n');
        return sb.ToString();
    }

    public static string FormatChatEvent(ChatMessageEvent evt, string localPlayerName)
    {
        string sender = EscapeBbcode(evt.SenderName);
        string target = EscapeBbcode(evt.TargetName);
        string msg = EscapeBbcode(evt.Message);
        bool isSelf = !string.IsNullOrEmpty(localPlayerName) &&
                      evt.SenderName.Equals(localPlayerName, StringComparison.OrdinalIgnoreCase);

        return evt.Channel.ToLowerInvariant() switch
        {
            "say" => isSelf
                ? $"[color=#4ade80]You say \"{msg}\"[/color]\n"
                : $"[color=#4ade80]{sender} says \"{msg}\"[/color]\n",
            "yell" => isSelf
                ? $"[color=#4ade80]You yell \"{msg}\"[/color]\n"
                : $"[color=#4ade80]{sender} yells \"{msg}\"[/color]\n",
            "gossip" => $"[color=#f8fafc]{sender} gossips: [/color][color=#e879f9]{msg}[/color]\n",
            "auction" => $"[color=#f8fafc]{sender} auctions: [/color][color=#e879f9]{msg}[/color]\n",
            "telepath" => $"[color=#4ade80]{sender} telepaths: [/color][color=#f8fafc]{msg}[/color]\n",
            "telepath_sent" => $"[color=#cbd5e1]--- Telepath Sent to {target} ---[/color]\n",
            "broadcast" => $"[color=#fde047][b]Broadcast from {sender} \"{msg}\"[/b][/color]\n",
            "gangpath" => $"[color=#4ade80]{sender} gangpaths: [/color][color=#facc15]{msg}[/color]\n",
            "party" => $"[color=#38bdf8][b][Party][/b] {sender}: [/color][color=#bae6fd]{msg}[/color]\n",
            "npc" => $"[color=#4ade80]{sender}: {msg}[/color]\n",
            _ => $"[color=#e2e8f0]{sender}: {msg}[/color]\n",
        };
    }
}
