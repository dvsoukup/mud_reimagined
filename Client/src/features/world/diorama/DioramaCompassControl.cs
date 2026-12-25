using Godot;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// 3D-styled brass North compass HUD control (F-008.6).
/// </summary>
public partial class DioramaCompassControl : Control
{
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
        float radius = Mathf.Min(Size.X, Size.Y) * 0.45f;

        DrawCircle(center + new Vector2(2, 3), radius + 3, new Color(0, 0, 0, 0.55f));
        DrawCircle(center, radius + 2, new Color(0.58f, 0.46f, 0.22f));
        DrawCircle(center, radius - 1, new Color(0.08f, 0.11f, 0.16f, 0.94f));
        DrawArc(center, radius - 4, 0, Mathf.Tau, 48, new Color(0.9f, 0.76f, 0.44f, 0.48f), 1.5f, true);

        float northAngle = -Mathf.Pi * 0.5f + _cameraYawRad;
        Vector2 nTip = center + new Vector2(Mathf.Cos(northAngle), Mathf.Sin(northAngle)) * (radius * 0.72f);
        Vector2 sTip = center - new Vector2(Mathf.Cos(northAngle), Mathf.Sin(northAngle)) * (radius * 0.52f);
        Vector2 perp = new Vector2(-Mathf.Sin(northAngle), Mathf.Cos(northAngle)) * (radius * 0.16f);

        DrawColoredPolygon(new[] { nTip, center + perp, center - perp }, new Color(0.92f, 0.3f, 0.24f));
        DrawColoredPolygon(new[] { sTip, center + perp, center - perp }, new Color(0.45f, 0.52f, 0.62f));
        DrawCircle(center, 5.0f, new Color(0.92f, 0.78f, 0.44f));

        var font = ThemeDB.FallbackFont;
        Vector2 nText = center + new Vector2(Mathf.Cos(northAngle), Mathf.Sin(northAngle)) * (radius * 0.85f) + new Vector2(-5, 4);
        DrawString(font, nText, "N", HorizontalAlignment.Center, -1, 13, new Color(1.0f, 0.86f, 0.46f));
        DrawString(font, center + new Vector2(-12, radius + 16), _headingLabel, HorizontalAlignment.Center, 24, 13, new Color(0.92f, 0.82f, 0.55f));
    }
}
