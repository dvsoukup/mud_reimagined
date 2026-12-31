shader_type canvas_item;

// Multi-Theme Procedural Material Pane Shader:
// Renders authentic GPU-procedural surface textures, specular effects, and crafted frame trim
// for all 5 UI themes so cards look and feel distinct at any size without external texture assets.
//
// material_style:
//   0 = Obsidian Glass   (glossy frosted dark glass, diagonal specular light sweeps, bevel rim)
//   1 = Ironwood & Bronze (anisotropic wood grain, hammered bronze trim, 4 forged corner rivets)
//   2 = Gilded Parchment  (aged vellum paper fibers, warm edge vignette, double-rule gold filigree)
//   3 = Arcane Astral     (chiseled cosmic slate, subtle nebula wash, starlight dust, gold brackets)
//   4 = Phosphor Noir     (matte carbon micro-weave, subtle CRT scanlines, emerald tactical corners)

uniform vec2 panel_size = vec2(400.0, 300.0);
uniform float corner_radius_px = 14.0;
uniform float border_width_px = 1.0;
uniform float header_height_px = 0.0;
uniform int material_style = 0;

uniform vec4 top_color : source_color = vec4(0.0863, 0.1216, 0.1882, 0.90);
uniform vec4 bottom_color : source_color = vec4(0.0471, 0.0706, 0.1176, 0.95);
uniform vec4 border_color : source_color = vec4(0.4902, 0.8275, 0.9882, 0.22);
uniform vec4 specular_rim_color : source_color = vec4(0.7294, 0.9020, 0.9922, 0.32);
uniform vec4 header_tint : source_color = vec4(1.0, 1.0, 1.0, 0.06);

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float fbm(vec2 p) {
    float v = 0.0;
    float amp = 0.5;
    for (int i = 0; i < 3; i++) {
        v += amp * vnoise(p);
        p = p * 2.03 + vec2(17.1, 31.7);
        amp *= 0.5;
    }
    return v;
}

float rounded_box_sdf(vec2 p, vec2 half_size, float radius) {
    vec2 q = abs(p) - (half_size - vec2(radius));
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - radius;
}

// Distance to the nearest of the 4 inset corner points
float nearest_corner_dist(vec2 px, vec2 size, float inset) {
    vec2 c_tl = vec2(inset, inset);
    vec2 c_tr = vec2(size.x - inset, inset);
    vec2 c_bl = vec2(inset, size.y - inset);
    vec2 c_br = vec2(size.x - inset, size.y - inset);
    return min(min(distance(px, c_tl), distance(px, c_tr)),
               min(distance(px, c_bl), distance(px, c_br)));
}

// Returns 1.0 on L-shaped corner brackets inset by `inset` with arm length `arm_len` and thickness `thick`
float corner_bracket_mask(vec2 px, vec2 size, float inset, float arm_len, float thick) {
    vec2 mirror_p = min(px, size - px);
    bool in_x_arm = mirror_p.x >= inset && mirror_p.x <= inset + arm_len && abs(mirror_p.y - inset) <= thick;
    bool in_y_arm = mirror_p.y >= inset && mirror_p.y <= inset + arm_len && abs(mirror_p.x - inset) <= thick;
    return (in_x_arm || in_y_arm) ? 1.0 : 0.0;
}

void fragment() {
    vec2 size = max(panel_size, vec2(4.0, 4.0));
    vec2 px = UV * size;
    vec2 half_size = size * 0.5;
    float r = min(corner_radius_px, min(half_size.x, half_size.y));

    float dist = rounded_box_sdf(px - half_size, half_size, r);
    float outer_alpha = 1.0 - smoothstep(-0.75, 0.75, dist);
    if (outer_alpha <= 0.001) {
        discard;
    }

    float grad_t = clamp(UV.y * 0.92 + UV.x * 0.12, 0.0, 1.0);
    vec4 surface = mix(top_color, bottom_color, grad_t);
    float inner_mask = 1.0 - smoothstep(-0.75, 0.75, dist + border_width_px);
    float border_mask = clamp(outer_alpha - inner_mask, 0.0, 1.0);

    vec3 col = surface.rgb;
    float alpha = surface.a;

    // =========================================================================
    // 0: OBSIDIAN GLASS — Glossy dark glass, diagonal reflection sweeps & frost
    // =========================================================================
    if (material_style == 0) {
        // Fine frosted glass micro-grain
        float frost = (vnoise(px * 0.42) - 0.5) * 0.032;
        col += vec3(0.70, 0.86, 1.0) * frost;

        // Glossy diagonal specular reflection bands sweeping across the glass face
        float diag = UV.x * 0.68 + UV.y * 0.52;
        float sweep1 = exp(-pow((diag - 0.28) * 7.5, 2.0)) * 0.11;
        float sweep2 = exp(-pow((diag - 0.40) * 18.0, 2.0)) * 0.065;
        float upper_gloss = smoothstep(0.42, 0.0, UV.y) * 0.085;
        col += vec3(0.72, 0.90, 1.0) * (sweep1 + sweep2 + upper_gloss);

        // Subtle inner edge refraction bevel (brighter near glass rim)
        float inner_bevel = smoothstep(-10.0, -1.0, dist) * inner_mask;
        col += specular_rim_color.rgb * (inner_bevel * 0.11);

        // Delicate caustic lift along bottom edge
        float bottom_caustic = smoothstep(0.88, 1.0, UV.y) * 0.045;
        col += vec3(0.35, 0.75, 0.98) * bottom_caustic;
    }
    // =========================================================================
    // 1: IRONWOOD & FORGED BRONZE — Wood grain planks, hammered bronze & rivets
    // =========================================================================
    else if (material_style == 1) {
        // Anisotropic wood grain fibers (stretched horizontally with organic warp)
        float warp = fbm(px * vec2(0.012, 0.045)) * 4.5;
        float rings = sin((px.y * 0.16 + warp) * 3.14159) * 0.5 + 0.5;
        float fine_grain = vnoise(px * vec2(0.04, 0.48));
        float wood_tex = mix(rings, fine_grain, 0.45);
        col *= mix(0.80, 1.20, wood_tex);

        // Warm candlelit top-center glow + oiled timber edge vignette
        float vig = smoothstep(0.15, 0.95, length((UV - vec2(0.5, 0.35)) * vec2(1.15, 1.3)));
        col *= mix(1.08, 0.76, vig);

        // Recessed inner groove line just inside the bronze border
        float groove = (1.0 - smoothstep(0.0, 1.2, abs(dist + border_width_px + 2.5))) * inner_mask;
        col = mix(col, col * 0.42, groove * 0.85);
    }
    // =========================================================================
    // 2: GILDED PARCHMENT — Aged vellum fibers, foxing, double-rule gold trim
    // =========================================================================
    else if (material_style == 2) {
        // Multi-scale vellum paper fibers + organic tea-stained mottling
        float mottle = fbm(px * 0.018);
        float fiber = vnoise(px * 0.48);
        col *= mix(0.93, 1.04, mottle);
        col += vec3(0.025, 0.018, 0.008) * (fiber - 0.5);

        // Warm aged parchment perimeter darkening (subtle antique vignette)
        float edge_age = smoothstep(-28.0, 0.0, dist) * inner_mask;
        col = mix(col, col * vec3(0.89, 0.81, 0.68), edge_age * 0.72);

        // Inner antique gold double-rule filigree hairline
        float inner_rule = (1.0 - smoothstep(0.0, 0.95, abs(dist + border_width_px + 4.5))) * inner_mask;
        col = mix(col, border_color.rgb, inner_rule * 0.52);

        // Tiny corner flourish diamonds on the inner rule
        float corner_d = nearest_corner_dist(px, size, border_width_px + 6.0);
        float flourish = 1.0 - smoothstep(1.8, 2.8, corner_d);
        col = mix(col, border_color.rgb * 0.9, flourish * 0.75 * inner_mask);
    }
    // =========================================================================
    // 3: ARCANE ASTRAL SLATE — Chiseled slate, cosmic nebula & starlight dust
    // =========================================================================
    else if (material_style == 3) {
        // Subtle chiseled stone micro-texture
        float slate = fbm(px * 0.065);
        col *= mix(0.88, 1.14, slate);

        // Soft violet-amethyst cosmic nebula swirl
        float neb = fbm(px * 0.011 + vec2(3.4, 7.1));
        float neb_band = smoothstep(0.45, 0.82, neb);
        col += vec3(0.32, 0.14, 0.52) * (neb_band * 0.18);

        // Pinpoint starlight dust (sparse, crisp stars)
        vec2 star_cell = floor(px / 18.0);
        vec2 star_local = fract(px / 18.0) - 0.5;
        float star_rnd = hash21(star_cell);
        if (star_rnd > 0.90) {
            float star_dot = 1.0 - smoothstep(0.04, 0.14, length(star_local));
            vec3 star_col = (star_rnd > 0.95) ? vec3(0.98, 0.88, 0.58) : vec3(0.84, 0.76, 1.0);
            col += star_col * (star_dot * 0.42);
        }

        // Geometric celestial gold corner L-brackets
        float bracket = corner_bracket_mask(px, size, border_width_px + 4.5, 11.0, 0.85) * inner_mask;
        col = mix(col, specular_rim_color.rgb, bracket * 0.65);
    }
    // =========================================================================
    // 4: PHOSPHOR NOIR — Matte carbon micro-weave, CRT scanlines & HUD ticks
    // =========================================================================
    else if (material_style == 4) {
        // Subtle carbon micro-weave grid
        float gx = step(0.88, fract(px.x / 6.0));
        float gy = step(0.88, fract(px.y / 6.0));
        col += vec3(0.12, 0.42, 0.30) * ((gx + gy) * 0.018);

        // Crisp low-contrast horizontal phosphor scanlines (every 3px)
        float scan = 0.5 + 0.5 * sin(px.y * 2.0944);
        col *= mix(0.93, 1.02, scan);

        // Tactical emerald corner L-brackets
        float bracket = corner_bracket_mask(px, size, border_width_px + 3.0, 9.0, 0.85) * inner_mask;
        col = mix(col, specular_rim_color.rgb, bracket * 0.78);
    }

    // Optional pane header strip tint + bottom hairline divider
    if (header_height_px > 0.5) {
        float in_header = 1.0 - smoothstep(header_height_px - 0.75, header_height_px + 0.75, px.y);
        float header_fade = mix(1.0, 0.25, clamp(px.y / max(1.0, header_height_px), 0.0, 1.0));
        col = mix(col, col + header_tint.rgb * header_tint.a * header_fade, in_header);

        float divider_band = 1.0 - smoothstep(0.0, 1.25, abs(px.y - header_height_px));
        col = mix(col, border_color.rgb, divider_band * border_color.a * 0.85);
    }

    // Outer border (with hammered metallic patina on Ironwood & Bronze)
    vec3 border_rgb = border_color.rgb;
    if (material_style == 1) {
        float hammer = fbm(px * 0.22);
        border_rgb *= mix(0.75, 1.32, hammer);
    }
    col = mix(col, border_rgb, border_mask * clamp(border_color.a * 1.45, 0.0, 1.0));
    alpha = max(alpha, border_mask * min(1.0, border_color.a * 1.8)) * outer_alpha;

    // 4 Forged Bronze Corner Rivets for Ironwood & Bronze
    if (material_style == 1) {
        float rivet_inset = border_width_px + 5.5;
        vec2 c_tl = vec2(rivet_inset, rivet_inset);
        vec2 c_tr = vec2(size.x - rivet_inset, rivet_inset);
        vec2 c_bl = vec2(rivet_inset, size.y - rivet_inset);
        vec2 c_br = vec2(size.x - rivet_inset, size.y - rivet_inset);

        vec2 nearest_c = c_tl;
        float min_d = distance(px, c_tl);
        float d_tr = distance(px, c_tr); if (d_tr < min_d) { min_d = d_tr; nearest_c = c_tr; }
        float d_bl = distance(px, c_bl); if (d_bl < min_d) { min_d = d_bl; nearest_c = c_bl; }
        float d_br = distance(px, c_br); if (d_br < min_d) { min_d = d_br; nearest_c = c_br; }

        // Cast shadow under rivet
        float shadow_d = distance(px - vec2(1.0, 1.2), nearest_c);
        float rivet_shadow = (1.0 - smoothstep(2.0, 3.6, shadow_d)) * inner_mask;
        col *= mix(1.0, 0.35, rivet_shadow * 0.75);

        // Metallic bronze rivet dome with upper-left specular highlight
        float rivet_body = (1.0 - smoothstep(2.2, 2.9, min_d)) * inner_mask;
        vec2 rel = (px - nearest_c) / 2.6;
        float dome_light = clamp(dot(normalize(vec3(rel, 0.85)), normalize(vec3(-0.55, -0.65, 0.65))), 0.0, 1.0);
        vec3 rivet_col = mix(border_color.rgb * 0.55, specular_rim_color.rgb * 1.25, dome_light);
        col = mix(col, rivet_col, rivet_body);
    }

    // Specular top-edge rim highlight (strongest on Obsidian Glass & Astral, subtle on others)
    float rim_strength = (material_style == 0) ? 1.55 : (material_style == 3 ? 1.25 : 0.85);
    float center_falloff = smoothstep(0.02, 0.28, UV.x) * smoothstep(0.98, 0.72, UV.x);
    float top_rim_band = (1.0 - smoothstep(0.0, 1.6, abs(px.y - 1.0))) * center_falloff * inner_mask;
    col += specular_rim_color.rgb * (specular_rim_color.a * top_rim_band * rim_strength);

    COLOR = vec4(col, alpha);
}
