using Godot;
using MudReimagined.Features.UI;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Obsidian Glass 3D North compass HUD control (F-008.6 &amp; F-048.1).
/// Renders a frosted dark-navy circular dial with specular cyan rim highlight,
/// crimson North needle, and subtle ambient drop shadow.
/// </summary>
public partial class DioramaCompassControl : Control
{
    private const float CompassRadiusFactor = 0.44f;
    private const int ArcSegments = 48;

    private float _cameraYawRad;
    private string _headingLabel = "E";

    public void SetHeading(float cameraYawRad, string headingLabel)
    {
        _cameraYawRad = cameraYawRad;
        _headingLabel = headingLabel;
        QueueRedraw();
    }

    public override void _Draw()
    {
        var center = Size * 0.5f;
        float radius = Mathf.Min(Size.X, Size.Y) * CompassRadiusFactor;

        // Ambient drop shadow + Obsidian Glass circular dial + 1px cyan specular rim
        DrawCircle(center + new Vector2(0, 4), radius + 3f, ObsidianGlassTokens.PaneShadowColor);
        DrawCircle(center, radius + 1.5f, ObsidianGlassTokens.PaneBorder);
        DrawCircle(center, radius, ObsidianGlassTokens.PaneBgFallback);
        DrawArc(center, radius - 3f, 0f, Mathf.Tau, ArcSegments, ObsidianGlassTokens.SpecularRimCyan, 1.25f, true);

        float northAngle = -Mathf.Pi * 0.5f + _cameraYawRad;
        Vector2 nTip = center + new Vector2(Mathf.Cos(northAngle), Mathf.Sin(northAngle)) * (radius * 0.72f);
        Vector2 sTip = center - new Vector2(Mathf.Cos(northAngle), Mathf.Sin(northAngle)) * (radius * 0.52f);
        Vector2 perp = new Vector2(-Mathf.Sin(northAngle), Mathf.Cos(northAngle)) * (radius * 0.16f);

        DrawColoredPolygon(new[] { nTip, center + perp, center - perp }, ObsidianGlassTokens.AccentRose);
        DrawColoredPolygon(new[] { sTip, center + perp, center - perp }, ObsidianGlassTokens.TextDim);
        DrawCircle(center, 4.0f, ObsidianGlassTokens.TextMain);

        var font = ThemeDB.FallbackFont;
        Vector2 nText = center + new Vector2(Mathf.Cos(northAngle), Mathf.Sin(northAngle)) * (radius * 0.85f) + new Vector2(-5, 4);
        DrawString(font, nText, "N", HorizontalAlignment.Center, -1, 12, ObsidianGlassTokens.TextMain);
        DrawString(font, center + new Vector2(-12, radius + 16), _headingLabel, HorizontalAlignment.Center, 24, 12, ObsidianGlassTokens.AccentCyan);
    }
}
