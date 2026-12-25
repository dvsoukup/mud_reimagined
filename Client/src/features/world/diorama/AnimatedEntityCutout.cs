using Godot;

namespace MudReimagined.Features.World.Diorama;

/// <summary>
/// Reusable living-cutout wrapper for all Monster, NPC, and Player 2.5D sprites going forward.
/// Applies subtle organic breathing (foot-anchored squash/stretch), gentle weight-shift sway,
/// and smooth 1-room-away shadow-to-solid materialization.
/// </summary>
public partial class AnimatedEntityCutout : Node3D
{
    public string RoomId { get; init; } = "";
    public string EntityName { get; init; } = "";
    public bool Hostile { get; init; } = true;

    private Sprite3D _sprite = null!;
    private float _phase;
    private float _breathSpeed;
    private float _swayAmount;
    private float _materialize;
    private Vector3 _baseLocalPos;

    public void Setup(Texture2D texture, float heightMeters, bool flipH, int seed)
    {
        var rng = new Random(seed);
        _phase = (float)(rng.NextDouble() * Mathf.Tau);
        _breathSpeed = 2.1f + (float)rng.NextDouble() * 0.9f;
        _swayAmount = 0.028f + (float)rng.NextDouble() * 0.018f;

        float pixelSize = heightMeters / Math.Max(1, texture.GetHeight());
        _sprite = new Sprite3D
        {
            Texture = texture,
            PixelSize = pixelSize,
            Centered = true,
            Offset = new Vector2(0, texture.GetHeight() * 0.5f), // Foot-anchored pivot at y=0
            FlipH = flipH,
            Shaded = true,
            AlphaCut = SpriteBase3D.AlphaCutMode.OpaquePrepass,
            AlphaScissorThreshold = 0.42f,
            // Entities face the viewer along Y so creatures always confront the player cleanly
            Billboard = BaseMaterial3D.BillboardModeEnum.FixedY,
        };
        _baseLocalPos = Vector3.Zero;
        AddChild(_sprite);
        Visible = false;
    }

    public void UpdatePresenceAndAnimation(bool inRoom, bool isAdjacent, float time, float dt)
    {
        Visible = inRoom || isAdjacent;
        if (!Visible) return;

        // Smooth shadow silhouette (1 room away) -> full painted existence (in room)
        float targetMat = inRoom ? 1f : 0f;
        _materialize = Mathf.Lerp(_materialize, targetMat, Mathf.Min(1f, dt * 3.0f));
        var shadowCol = new Color(0.06f, 0.07f, 0.11f, 0.62f);
        var solidCol = new Color(1f, 1f, 1f, 1f);
        _sprite.Modulate = shadowCol.Lerp(solidCol, _materialize);

        // Organic idle breathing (foot-anchored squash & stretch) + gentle weight shift
        float breath = MathF.Sin(time * _breathSpeed + _phase);
        float sway = MathF.Sin(time * (_breathSpeed * 0.55f) + _phase * 1.3f);

        float scaleY = 1.0f + breath * 0.026f;
        float scaleX = 1.0f - breath * 0.012f;
        _sprite.Scale = new Vector3(scaleX, scaleY, 1.0f);
        _sprite.Position = _baseLocalPos + new Vector3(sway * _swayAmount, MathF.Max(0f, breath) * 0.02f, 0f);
    }
}
