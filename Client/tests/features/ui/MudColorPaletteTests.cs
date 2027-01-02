using MudReimagined.Features.UI;
using MudReimagined.Protocol;
using Xunit;

namespace MudReimagined.Tests.Features.UI;

public sealed class MudColorPaletteTests
{
    [Fact]
    public void HelpTopicRoles_MapToExpectedColorsAndBoldFormatting()
    {
        Assert.Equal("#facc15", MudColorPalette.HexForRole("help_topic"));
        Assert.Equal("#d8b4fe", MudColorPalette.HexForRole("help_badge"));
        Assert.Equal("#00aa00", MudColorPalette.HexForRole("help_label"));
        Assert.Equal("#00aa00", MudColorPalette.HexForRole("help_divider"));
        Assert.Equal("#ffffff", MudColorPalette.HexForRole("help_command"));
        Assert.Equal("#e2e8f0", MudColorPalette.HexForRole("help_text"));

        var headerEvt = new TerminalOutputEvent { Newline = true };
        headerEvt.Segments.Add(new StyledSegmentProto { Text = "Look", Role = "help_topic" });
        headerEvt.Segments.Add(new StyledSegmentProto { Text = "   ", Role = "help_text" });
        headerEvt.Segments.Add(new StyledSegmentProto { Text = "Topic", Role = "help_badge" });

        string formattedHeader = MudColorPalette.FormatTerminalEvent(headerEvt);
        Assert.Contains("[color=#facc15][b]Look[/b][/color]", formattedHeader);
        Assert.Contains("[color=#d8b4fe]Topic[/color]", formattedHeader);

        var cmdEvt = new TerminalOutputEvent { Newline = true };
        cmdEvt.Segments.Add(new StyledSegmentProto { Text = "  look <target>  ", Role = "help_command" });
        cmdEvt.Segments.Add(new StyledSegmentProto { Text = "Inspect target", Role = "help_text" });

        string formattedCmd = MudColorPalette.FormatTerminalEvent(cmdEvt);
        Assert.Contains("[color=#ffffff][b]  look <target>  [/b][/color]", formattedCmd);
        Assert.Contains("[color=#e2e8f0]Inspect target[/color]", formattedCmd);
    }
}
