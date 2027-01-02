using Godot;

namespace MudReimagined.Features.Authentication;

/// <summary>
/// Immutable visual profile describing an unarmored adventurer avatar for live modular composition.
/// Shared between Character Creation, Character Selection, and future in-game diorama avatar rendering.
/// </summary>
public sealed record CharacterAvatarProfile(
    int RaceId,
    string RaceName,
    string Gender,
    string Build,
    string SkinTone,
    string HairStyle,
    string HairColor,
    string EyeColor);

/// <summary>
/// Dynamic, modular painterly 2D character avatar preview rendered sans armor/weapon
/// (rustic linen traveler's tunic, leather belt, trousers &amp; boots) standing atop the glowing
/// runic stone dais. Reacts immediately to all 11 races, 4 genders, 5 builds, 8 skin tones,
/// 6 hair styles, 8 hair colors, and 7 eye colors without pre-rendering ~739k combinations.
/// </summary>
public partial class DynamicCharacterAvatarControl : Control
{
    private CharacterAvatarProfile _profile = new(
        RaceId: CharacterCreationLogic.RaceIdHuman,
        RaceName: "Human",
        Gender: CharacterAppearanceOptions.DefaultGender,
        Build: CharacterAppearanceOptions.DefaultBuild,
        SkinTone: CharacterAppearanceOptions.DefaultSkinTone,
        HairStyle: CharacterAppearanceOptions.DefaultHairStyle,
        HairColor: CharacterAppearanceOptions.DefaultHairColor,
        EyeColor: CharacterAppearanceOptions.DefaultEyeColor);

    private float _animTime;
    private TextureRect? _daisRect;

    /// <summary>
    /// When <c>false</c> (default), the avatar stands directly on the backdrop's grounded sanctuary
    /// floor pedestal inside the descending beam of light rather than drawing a separate floating dais.
    /// </summary>
    public bool ShowFloatingDais { get; set; } = false;

    public DynamicCharacterAvatarControl()
    {
        CustomMinimumSize = new Vector2(260, 340);
        SizeFlagsHorizontal = SizeFlags.ExpandFill;
        SizeFlagsVertical = SizeFlags.ExpandFill;
        MouseFilter = MouseFilterEnum.Ignore;
    }

    public override void _Ready()
    {
        if (ShowFloatingDais && PainterlyAuthTheme.RunicDaisTexture is not null)
        {
            _daisRect = new TextureRect
            {
                Texture = PainterlyAuthTheme.RunicDaisTexture,
                ExpandMode = TextureRect.ExpandModeEnum.IgnoreSize,
                StretchMode = TextureRect.StretchModeEnum.KeepAspectCentered,
                AnchorLeft = 0.08f,
                AnchorRight = 0.92f,
                AnchorTop = 0.64f,
                AnchorBottom = 0.99f,
                MouseFilter = MouseFilterEnum.Ignore,
                ShowBehindParent = true,
            };
            AddChild(_daisRect);
        }
    }

    public void SetProfile(CharacterAvatarProfile profile)
    {
        _profile = profile;
        QueueRedraw();
    }

    public override void _Process(double delta)
    {
        if (!IsVisibleInTree()) return;
        _animTime += (float)delta;
        QueueRedraw();
    }

    public override void _Draw()
    {
        Vector2 sz = Size;
        if (sz.X < 40 || sz.Y < 80) return;

        float cx = sz.X * 0.5f;
        float footY = sz.Y * 0.80f;
        float breath = Mathf.Sin(_animTime * 2.1f) * 2.2f;

        // Resolve racial + gender + build proportions
        (float heightScale, float widthScale, bool pointedEars, bool catEarsAndTail, bool tusks, bool etherealGlow) =
            ResolveRaceBodyMetrics(_profile.RaceId);

        float buildMult = _profile.Build switch
        {
            "Slender" => 0.86f,
            "Athletic" => 1.06f,
            "Broad" => 1.18f,
            "Stout" => 1.24f,
            _ => 1.00f,
        };

        bool isFemale = string.Equals(_profile.Gender, "Female", StringComparison.OrdinalIgnoreCase);
        bool isMale = string.Equals(_profile.Gender, "Male", StringComparison.OrdinalIgnoreCase);

        float shoulderFactor = widthScale * buildMult * (isMale ? 1.09f : (isFemale ? 0.89f : 0.98f));
        float waistFactor = widthScale * buildMult * (isFemale ? 0.78f : (isMale ? 0.96f : 0.88f));
        float hipFactor = widthScale * buildMult * (isFemale ? 1.04f : 0.94f);

        float unit = Math.Min(sz.X / 240f, sz.Y / 330f) * heightScale;
        float headR = 23f * unit;
        float neckH = 9f * unit;
        float torsoH = 68f * unit;
        float legH = 82f * unit;
        float shoulderW = 34f * unit * shoulderFactor;
        float waistW = 24f * unit * waistFactor;
        float hipW = 28f * unit * hipFactor;

        float hipY = footY - legH;
        float shoulderY = hipY - torsoH + breath * 0.6f;
        float headY = shoulderY - neckH - headR + breath * 0.8f;

        // Resolve painterly palettes
        Color skinBase = ResolveSkinColor(_profile.SkinTone, _profile.RaceId);
        Color skinShadow = skinBase.Darkened(0.24f);
        Color skinHighlight = skinBase.Lightened(0.16f);
        Color hairBase = ResolveHairColor(_profile.HairColor);
        Color hairShadow = hairBase.Darkened(0.32f);
        Color hairHighlight = hairBase.Lightened(0.26f);
        Color eyeColor = ResolveEyeColor(_profile.EyeColor);

        // Plain traveler's tunic & trousers (sans armor & weapon)
        Color tunicBase = Color.FromHtml("#5c4e3f");       // warm rustic linen-brown
        Color tunicHighlight = Color.FromHtml("#7a6854");
        Color tunicShadow = Color.FromHtml("#3c3228");
        Color shirtCollar = Color.FromHtml("#c8bea8");     // soft off-white undershirt
        Color beltLeather = Color.FromHtml("#473021");
        Color beltBuckle = PainterlyAuthTheme.AntiqueGold;
        Color trouserBase = Color.FromHtml("#343a46");     // slate-indigo travel trousers
        Color trouserShadow = Color.FromHtml("#222630");
        Color bootLeather = Color.FromHtml("#3a281e");

        // Soft warm aura behind avatar
        DrawCircle(new Vector2(cx, shoulderY + torsoH * 0.25f), 84f * unit,
            etherealGlow
                ? new Color(0.55f, 0.72f, 0.88f, 0.14f)
                : new Color(0.91f, 0.72f, 0.44f, 0.10f));

        // Ground contact shadow on the runic dais
        DrawScaledEllipse(new Vector2(cx, footY + 4f * unit), 44f * unit * widthScale, 11f * unit,
            new Color(0.03f, 0.04f, 0.07f, 0.56f));

        // Nekojin curved tail (behind body)
        if (catEarsAndTail)
        {
            float tailSway = Mathf.Sin(_animTime * 2.6f) * 8f * unit;
            var tailPts = new Vector2[]
            {
                new(cx + hipW * 0.4f, hipY + 4f * unit),
                new(cx + hipW * 1.45f + tailSway * 0.4f, hipY + 10f * unit),
                new(cx + hipW * 1.85f + tailSway, hipY - 16f * unit),
                new(cx + hipW * 1.55f + tailSway * 1.1f, hipY - 34f * unit),
            };
            DrawPolyline(tailPts, hairShadow, 8.5f * unit, antialiased: true);
            DrawPolyline(tailPts, hairBase, 5.5f * unit, antialiased: true);
        }

        // Back hair layer (for Long / Wavy / Ponytail / Braided)
        DrawBackHair(cx, headY, headR, shoulderY, unit, _profile.HairStyle, hairBase, hairShadow);

        // Legs & traveler boots
        float legSpread = 11f * unit * hipFactor;
        float legW = 11f * unit * buildMult;
        DrawCapsuleLimb(new Vector2(cx - legSpread, hipY), new Vector2(cx - legSpread - 3f * unit, footY - 12f * unit), legW, trouserBase, trouserShadow);
        DrawCapsuleLimb(new Vector2(cx + legSpread, hipY), new Vector2(cx + legSpread + 3f * unit, footY - 12f * unit), legW, trouserBase, trouserShadow);

        // Boots
        DrawScaledEllipse(new Vector2(cx - legSpread - 5f * unit, footY - 3f * unit), 11f * unit, 6f * unit, bootLeather);
        DrawScaledEllipse(new Vector2(cx + legSpread + 5f * unit, footY - 3f * unit), 11f * unit, 6f * unit, bootLeather);
        DrawCapsuleLimb(new Vector2(cx - legSpread - 2f * unit, footY - 26f * unit), new Vector2(cx - legSpread - 3f * unit, footY - 4f * unit), legW * 0.92f, bootLeather, bootLeather.Darkened(0.28f));
        DrawCapsuleLimb(new Vector2(cx + legSpread + 2f * unit, footY - 26f * unit), new Vector2(cx + legSpread + 3f * unit, footY - 4f * unit), legW * 0.92f, bootLeather, bootLeather.Darkened(0.28f));

        // Arms (sleeves + bare forearms/hands)
        float armW = 8.5f * unit * buildMult;
        Vector2 lShoulder = new(cx - shoulderW, shoulderY + 7f * unit);
        Vector2 rShoulder = new(cx + shoulderW, shoulderY + 7f * unit);
        Vector2 lElbow = new(cx - shoulderW - 9f * unit, shoulderY + torsoH * 0.56f);
        Vector2 rElbow = new(cx + shoulderW + 9f * unit, shoulderY + torsoH * 0.56f);
        Vector2 lHand = new(cx - shoulderW - 6f * unit, hipY + 18f * unit);
        Vector2 rHand = new(cx + shoulderW + 6f * unit, hipY + 18f * unit);

        // Upper tunic sleeves
        DrawCapsuleLimb(lShoulder, lElbow, armW * 1.15f, tunicBase, tunicShadow);
        DrawCapsuleLimb(rShoulder, rElbow, armW * 1.15f, tunicBase, tunicShadow);
        // Bare forearms & hands
        DrawCapsuleLimb(lElbow, lHand, armW * 0.85f, skinBase, skinShadow);
        DrawCapsuleLimb(rElbow, rHand, armW * 0.85f, skinBase, skinShadow);
        DrawCircle(lHand, armW * 0.82f, skinBase);
        DrawCircle(rHand, armW * 0.82f, skinBase);

        // Torso (rustic traveler tunic, no armor)
        var torsoPoly = new Vector2[]
        {
            new(cx - shoulderW, shoulderY + 4f * unit),
            new(cx + shoulderW, shoulderY + 4f * unit),
            new(cx + waistW, hipY - 10f * unit),
            new(cx + hipW, hipY + 14f * unit),
            new(cx - hipW, hipY + 14f * unit),
            new(cx - waistW, hipY - 10f * unit),
        };
        DrawColoredPolygon(torsoPoly, tunicBase);
        // Left-side warm painterly rim highlight on tunic
        var tunicRim = new Vector2[]
        {
            new(cx - shoulderW, shoulderY + 4f * unit),
            new(cx - shoulderW * 0.15f, shoulderY + 4f * unit),
            new(cx - waistW * 0.2f, hipY - 10f * unit),
            new(cx - hipW * 0.25f, hipY + 14f * unit),
            new(cx - hipW, hipY + 14f * unit),
            new(cx - waistW, hipY - 10f * unit),
        };
        DrawColoredPolygon(tunicRim, new Color(tunicHighlight.R, tunicHighlight.G, tunicHighlight.B, 0.48f));
        DrawPolyline(AppendFirst(torsoPoly), tunicShadow, 1.8f, antialiased: true);

        // Soft linen undershirt V-collar
        var collarPoly = new Vector2[]
        {
            new(cx - 12f * unit, shoulderY + 3f * unit),
            new(cx + 12f * unit, shoulderY + 3f * unit),
            new(cx, shoulderY + 23f * unit),
        };
        DrawColoredPolygon(collarPoly, shirtCollar);

        // Leather travel belt + antique gold buckle
        float beltY = hipY - 11f * unit;
        DrawRect(new Rect2(cx - waistW - 1f, beltY, (waistW * 2f) + 2f, 9f * unit), beltLeather);
        DrawRect(new Rect2(cx - 6f * unit, beltY - 1f, 12f * unit, 11f * unit), beltBuckle, filled: false, width: 2.2f);

        // Neck
        DrawRect(new Rect2(cx - 7.5f * unit, shoulderY - neckH - 2f, 15f * unit, neckH + 7f), skinShadow);
        DrawRect(new Rect2(cx - 6.0f * unit, shoulderY - neckH - 2f, 11f * unit, neckH + 6f), skinBase);

        // Ears (normal, pointed Elf/Gnome, or Nekojin feline)
        if (pointedEars)
        {
            DrawColoredPolygon(new Vector2[]
            {
                new(cx - headR * 0.85f, headY - 2f * unit),
                new(cx - headR * 1.62f, headY - 11f * unit),
                new(cx - headR * 0.78f, headY + 8f * unit),
            }, skinBase);
            DrawColoredPolygon(new Vector2[]
            {
                new(cx + headR * 0.85f, headY - 2f * unit),
                new(cx + headR * 1.62f, headY - 11f * unit),
                new(cx + headR * 0.78f, headY + 8f * unit),
            }, skinShadow);
        }
        else if (catEarsAndTail)
        {
            DrawColoredPolygon(new Vector2[]
            {
                new(cx - headR * 0.78f, headY - headR * 0.55f),
                new(cx - headR * 0.95f, headY - headR * 1.45f),
                new(cx - headR * 0.18f, headY - headR * 0.88f),
            }, hairBase);
            DrawColoredPolygon(new Vector2[]
            {
                new(cx + headR * 0.78f, headY - headR * 0.55f),
                new(cx + headR * 0.95f, headY - headR * 1.45f),
                new(cx + headR * 0.18f, headY - headR * 0.88f),
            }, hairBase);
        }
        else
        {
            DrawCircle(new Vector2(cx - headR * 0.95f, headY + 2f * unit), 4.8f * unit, skinBase);
            DrawCircle(new Vector2(cx + headR * 0.95f, headY + 2f * unit), 4.8f * unit, skinShadow);
        }

        // Head with painterly shading
        DrawScaledEllipse(new Vector2(cx, headY), headR * 0.92f, headR * 1.06f, skinBase);
        DrawScaledEllipse(new Vector2(cx - headR * 0.22f, headY - headR * 0.18f), headR * 0.52f, headR * 0.58f,
            new Color(skinHighlight.R, skinHighlight.G, skinHighlight.B, 0.36f));

        // Facial features: Eyebrows, Eyes (colored by EyeColor), Nose, Mouth, Tusks
        float eyeY = headY - 1.5f * unit;
        float eyeOffset = headR * 0.36f;
        float eyeR = 3.5f * unit;

        // Eyebrows
        DrawLine(new Vector2(cx - eyeOffset - 4.5f * unit, eyeY - 6f * unit), new Vector2(cx - eyeOffset + 4f * unit, eyeY - 5f * unit), hairShadow, 2.0f * unit, antialiased: true);
        DrawLine(new Vector2(cx + eyeOffset - 4f * unit, eyeY - 5f * unit), new Vector2(cx + eyeOffset + 4.5f * unit, eyeY - 6f * unit), hairShadow, 2.0f * unit, antialiased: true);

        // Sclera + Iris + Pupil + Catchlight
        foreach (float dir in new[] { -1f, 1f })
        {
            Vector2 ePos = new(cx + dir * eyeOffset, eyeY);
            DrawScaledEllipse(ePos, eyeR * 1.25f, eyeR * 0.85f, new Color(0.95f, 0.94f, 0.92f, 0.95f));
            DrawCircle(ePos, eyeR * 0.72f, eyeColor);
            DrawCircle(ePos, eyeR * 0.36f, new Color(0.08f, 0.08f, 0.12f));
            DrawCircle(ePos + new Vector2(-eyeR * 0.22f, -eyeR * 0.22f), eyeR * 0.22f, Colors.White);
        }

        // Subtle nose & mouth
        DrawLine(new Vector2(cx, eyeY + 2f * unit), new Vector2(cx - 1.5f * unit, headY + 7f * unit), skinShadow, 1.4f, antialiased: true);
        DrawLine(new Vector2(cx - 5.5f * unit, headY + 12f * unit), new Vector2(cx + 5.5f * unit, headY + 12f * unit), skinShadow.Darkened(0.2f), 1.6f, antialiased: true);

        // Orc / Half-Orc / Ogre lower tusks
        if (tusks)
        {
            Color ivory = Color.FromHtml("#efe5ce");
            DrawColoredPolygon(new Vector2[] { new(cx - 6f * unit, headY + 13f * unit), new(cx - 3.5f * unit, headY + 12.5f * unit), new(cx - 5f * unit, headY + 7.5f * unit) }, ivory);
            DrawColoredPolygon(new Vector2[] { new(cx + 6f * unit, headY + 13f * unit), new(cx + 3.5f * unit, headY + 12.5f * unit), new(cx + 5f * unit, headY + 7.5f * unit) }, ivory);
        }

        // Front hair layer (all 6 hairstyles)
        DrawFrontHair(cx, headY, headR, unit, _profile.HairStyle, hairBase, hairShadow, hairHighlight);

        // Floating golden dust motes around dais
        for (int i = 0; i < 6; i++)
        {
            float p = (_animTime * 0.38f + i * 0.17f) % 1.0f;
            float mx = cx + Mathf.Sin(_animTime * 1.2f + i * 1.9f) * 58f * unit;
            float my = footY - p * 110f * unit;
            float ma = Mathf.Sin(p * Mathf.Pi) * 0.65f;
            DrawCircle(new Vector2(mx, my), 2.2f, new Color(1f, 0.86f, 0.56f, ma));
        }
    }

    private void DrawBackHair(float cx, float headY, float headR, float shoulderY, float unit, string style, Color hairBase, Color hairShadow)
    {
        switch (style)
        {
            case "Long":
                DrawScaledEllipse(new Vector2(cx, headY + headR * 1.05f), headR * 1.25f, headR * 1.85f, hairShadow);
                DrawScaledEllipse(new Vector2(cx, headY + headR * 0.95f), headR * 1.12f, headR * 1.72f, hairBase);
                break;
            case "Wavy":
                DrawScaledEllipse(new Vector2(cx - 5f * unit, headY + headR * 0.95f), headR * 1.22f, headR * 1.55f, hairShadow);
                DrawScaledEllipse(new Vector2(cx + 5f * unit, headY + headR * 1.05f), headR * 1.18f, headR * 1.50f, hairBase);
                break;
            case "Ponytail":
                var tailPts = new Vector2[]
                {
                    new(cx + headR * 0.55f, headY - headR * 0.25f),
                    new(cx + headR * 1.25f, headY + headR * 0.45f),
                    new(cx + headR * 1.05f, shoulderY + 34f * unit),
                };
                DrawPolyline(tailPts, hairShadow, 13f * unit, antialiased: true);
                DrawPolyline(tailPts, hairBase, 9f * unit, antialiased: true);
                break;
            case "Braided":
                for (int i = 0; i < 5; i++)
                {
                    float by = headY + headR * 0.75f + i * 10f * unit;
                    float bx = cx + headR * 0.85f + (i % 2 == 0 ? 2f : -2f) * unit;
                    DrawCircle(new Vector2(bx, by), 6.5f * unit, hairShadow);
                    DrawCircle(new Vector2(bx, by), 5.0f * unit, hairBase);
                }
                break;
        }
    }

    private void DrawFrontHair(float cx, float headY, float headR, float unit, string style, Color hairBase, Color hairShadow, Color hairHighlight)
    {
        if (string.Equals(style, "Shaved", StringComparison.OrdinalIgnoreCase))
        {
            DrawArc(new Vector2(cx, headY - headR * 0.1f), headR * 0.92f, Mathf.Pi * 1.12f, Mathf.Pi * 1.88f, 20,
                new Color(hairShadow.R, hairShadow.G, hairShadow.B, 0.35f), 4f * unit, antialiased: true);
            return;
        }

        // Hair crown cap
        DrawScaledEllipse(new Vector2(cx, headY - headR * 0.58f), headR * 1.04f, headR * 0.64f, hairBase);
        DrawScaledEllipse(new Vector2(cx - headR * 0.22f, headY - headR * 0.72f), headR * 0.48f, headR * 0.26f,
            new Color(hairHighlight.R, hairHighlight.G, hairHighlight.B, 0.52f));

        // Side framing strands
        float sideLen = style is "Long" or "Wavy" or "Braided" ? headR * 1.05f : headR * 0.55f;
        DrawCapsuleLimb(new Vector2(cx - headR * 0.86f, headY - headR * 0.5f), new Vector2(cx - headR * 0.94f, headY + sideLen * 0.35f), 5.5f * unit, hairBase, hairShadow);
        DrawCapsuleLimb(new Vector2(cx + headR * 0.86f, headY - headR * 0.5f), new Vector2(cx + headR * 0.94f, headY + sideLen * 0.35f), 5.5f * unit, hairBase, hairShadow);

        // Swept painterly bangs
        var bangs = new Vector2[]
        {
            new(cx - headR * 0.85f, headY - headR * 0.48f),
            new(cx - headR * 0.25f, headY - headR * 0.36f),
            new(cx + headR * 0.15f, headY - headR * 0.52f),
            new(cx + headR * 0.85f, headY - headR * 0.45f),
            new(cx + headR * 0.55f, headY - headR * 0.88f),
            new(cx - headR * 0.55f, headY - headR * 0.88f),
        };
        DrawColoredPolygon(bangs, hairBase);
    }

    private void DrawCapsuleLimb(Vector2 a, Vector2 b, float radius, Color fill, Color outline)
    {
        DrawLine(a, b, outline, radius * 2f + 2.2f, antialiased: true);
        DrawCircle(a, radius + 1f, outline);
        DrawCircle(b, radius + 1f, outline);
        DrawLine(a, b, fill, radius * 2f, antialiased: true);
        DrawCircle(a, radius, fill);
        DrawCircle(b, radius, fill);
    }

    private void DrawScaledEllipse(Vector2 center, float rx, float ry, Color color)
    {
        const int segs = 28;
        var pts = new Vector2[segs];
        for (int i = 0; i < segs; i++)
        {
            float a = (i / (float)segs) * Mathf.Tau;
            pts[i] = new Vector2(center.X + Mathf.Cos(a) * rx, center.Y + Mathf.Sin(a) * ry);
        }
        DrawColoredPolygon(pts, color);
    }

    private static Vector2[] AppendFirst(Vector2[] poly)
    {
        var closed = new Vector2[poly.Length + 1];
        Array.Copy(poly, closed, poly.Length);
        closed[^1] = poly[0];
        return closed;
    }

    private static (float heightScale, float widthScale, bool pointedEars, bool catEarsAndTail, bool tusks, bool etherealGlow)
        ResolveRaceBodyMetrics(int raceId) => raceId switch
        {
            CharacterCreationLogic.RaceIdElf => (1.04f, 0.90f, true, false, false, false),
            CharacterCreationLogic.RaceIdHalfElf => (1.02f, 0.95f, true, false, false, false),
            CharacterCreationLogic.RaceIdNightElf => (1.05f, 0.90f, true, false, false, true),
            CharacterCreationLogic.RaceIdDwarf => (0.82f, 1.24f, false, false, false, false),
            CharacterCreationLogic.RaceIdGnome => (0.74f, 0.94f, true, false, false, false),
            CharacterCreationLogic.RaceIdOrc => (1.08f, 1.22f, false, false, true, false),
            CharacterCreationLogic.RaceIdHalfOrc => (1.06f, 1.15f, false, false, true, false),
            CharacterCreationLogic.RaceIdOgre => (1.14f, 1.38f, false, false, true, false),
            CharacterCreationLogic.RaceIdGauntOne => (1.10f, 0.80f, false, false, false, true),
            CharacterCreationLogic.RaceIdNekojin => (0.96f, 0.90f, false, true, false, false),
            _ => (1.00f, 1.00f, false, false, false, false),
        };

    private static Color ResolveSkinColor(string skinTone, int raceId)
    {
        Color baseColor = skinTone switch
        {
            "Fair" => Color.FromHtml("#e7c4a8"),
            "Warm" => Color.FromHtml("#d9a982"),
            "Olive" => Color.FromHtml("#c2a178"),
            "Tan" => Color.FromHtml("#b6865e"),
            "Deep" => Color.FromHtml("#6f4733"),
            "Pale" => Color.FromHtml("#d9d2d8"),
            "Ashen" => Color.FromHtml("#9896a3"),
            "Emerald" => Color.FromHtml("#7ba082"),
            _ => Color.FromHtml("#e7c4a8"),
        };

        // Subtle racial undertone blend when using default Fair tone
        if (string.Equals(skinTone, "Fair", StringComparison.OrdinalIgnoreCase))
        {
            return raceId switch
            {
                CharacterCreationLogic.RaceIdNightElf => baseColor.Lerp(Color.FromHtml("#958cb2"), 0.45f),
                CharacterCreationLogic.RaceIdOrc => baseColor.Lerp(Color.FromHtml("#7c9973"), 0.50f),
                CharacterCreationLogic.RaceIdHalfOrc => baseColor.Lerp(Color.FromHtml("#92a384"), 0.35f),
                CharacterCreationLogic.RaceIdOgre => baseColor.Lerp(Color.FromHtml("#a5937e"), 0.40f),
                CharacterCreationLogic.RaceIdGauntOne => baseColor.Lerp(Color.FromHtml("#cfd4de"), 0.55f),
                _ => baseColor,
            };
        }

        return baseColor;
    }

    private static Color ResolveHairColor(string hairColor) => hairColor switch
    {
        "Brown" => Color.FromHtml("#6a4630"),
        "Black" => Color.FromHtml("#25232b"),
        "Blonde" => Color.FromHtml("#d9b86c"),
        "Auburn" => Color.FromHtml("#9b482e"),
        "Silver" => Color.FromHtml("#b9c0cf"),
        "White" => Color.FromHtml("#e6e3dc"),
        "Emerald" => Color.FromHtml("#3f7e63"),
        "Obsidian" => Color.FromHtml("#1b1f30"),
        _ => Color.FromHtml("#6a4630"),
    };

    private static Color ResolveEyeColor(string eyeColor) => eyeColor switch
    {
        "Hazel" => Color.FromHtml("#8d7b46"),
        "Blue" => Color.FromHtml("#5a96c7"),
        "Green" => Color.FromHtml("#5aa372"),
        "Brown" => Color.FromHtml("#63422b"),
        "Amber" => Color.FromHtml("#d99a38"),
        "Violet" => Color.FromHtml("#9672c4"),
        "Silver" => Color.FromHtml("#c2cbd9"),
        _ => Color.FromHtml("#8d7b46"),
    };
}
