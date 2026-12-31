shader_type canvas_item;

// Multi-Theme Procedural Material Pane Shader:
// Renders rich, high-craft GPU-procedural surface textures, specular effects, and crafted frame trim
// for all 5 UI themes at any panel size with zero external texture dependencies.
//
// material_style:
//   0 = Obsidian Glass   (glossy frosted dark glass, diagonal specular light sweeps, inner bevel)
//   1 = Ironwood & Bronze (carved dark walnut wood-grain planks, hammered bronze bezel, 4 corner rivets)
//   2 = Gilded Parchment  (aged vellum paper fibers, foxing vignette, double-rule antique gold filigree)
//   3 = Arcane Astral     (chiseled indigo slate, cosmic nebula swirl, starlight dust, gold brackets)
//   4 = Phosphor Noir     (carbon-fiber micro-weave, crisp CRT scanlines, emerald tactical brackets)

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
    for (int i = 0; i < 4; i++) {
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

float nearest_corner_dist(vec2 px, vec2 size, float inset) {
    vec2 c_tl = vec2(inset, inset);
    vec2 c_tr = vec2(size.x - inset, inset);
    vec2 c_bl = vec2(inset, size.y - inset);
    vec2 c_br = vec2(size.x - inset, size.y - inset);
    return min(min(distance(px, c_tl), distance(px, c_tr)),
               min(distance(px, c_bl), distance(px, c_br)));
}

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

    float eff_border = (material_style == 1) ? max(3.0, border_width_px + 1.0) : border_width_px;
    float dist = rounded_box_sdf(px - half_size, half_size, r);
    float outer_alpha = 1.0 - smoothstep(-0.75, 0.75, dist);
    if (outer_alpha <= 0.001) {
        discard;
    }

    float grad_t = clamp(UV.y * 0.90 + UV.x * 0.14, 0.0, 1.0);
    vec4 surface = mix(top_color, bottom_color, grad_t);
    float inner_mask = 1.0 - smoothstep(-0.75, 0.75, dist + eff_border);
    float border_mask = clamp(outer_alpha - inner_mask, 0.0, 1.0);

    vec3 col = surface.rgb;
    float alpha = surface.a;

    // =========================================================================
    // 0: OBSIDIAN GLASS — Glossy smoked glass, specular sweeps & inner bevel
    // =========================================================================
    if (material_style == 0) {
        // Frosted glass micro-grain
        float frost = (vnoise(px * 0.45) - 0.5) * 0.045;
        col += vec3(0.68, 0.86, 1.0) * frost;

        // Pronounced glossy glass horizon reflection across top 36% of card
        float glass_horizon = smoothstep(0.38, 0.0, UV.y);
        col += vec3(0.62, 0.84, 1.0) * (glass_horizon * 0.14);

        // Dual angled specular glass reflection streaks
        float diag = UV.x * 0.65 + UV.y * 0.55;
        float sweep1 = exp(-pow((diag - 0.27) * 6.8, 2.0)) * 0.17;
        float sweep2 = exp(-pow((diag - 0.41) * 16.0, 2.0)) * 0.10;
        col += vec3(0.76, 0.92, 1.0) * (sweep1 + sweep2);

        // Crisp inner glass bevel refraction near edges
        float inner_bevel = smoothstep(-12.0, -1.0, dist) * inner_mask;
        col += specular_rim_color.rgb * (inner_bevel * 0.18);

        // Soft bottom caustic reflection
        float bottom_caustic = smoothstep(0.84, 1.0, UV.y) * 0.07;
        col += vec3(0.32, 0.74, 0.98) * bottom_caustic;
    }
    // =========================================================================
    // 1: IRONWOOD & FORGED BRONZE — Wood-grain planks, hammered bronze & rivets
    // =========================================================================
    else if (material_style == 1) {
        // Rich anisotropic dark walnut / ironwood grain fibers
        float warp = fbm(px * vec2(0.011, 0.042)) * 5.8;
        float rings = sin((px.y * 0.20 + warp) * 3.14159) * 0.5 + 0.5;
        float fine_grain = vnoise(px * vec2(0.035, 0.55));
        float knot = smoothstep(0.72, 0.95, fbm(px * 0.018 + vec2(4.2, 9.1)));
        float wood_tex = mix(rings, fine_grain, 0.38);

        // Apply rich warm-brown / deep-espresso wood grain contrast
        vec3 dark_wood = col * 0.58;
        vec3 warm_wood = col * vec3(1.48, 1.32, 1.12);
        col = mix(dark_wood, warm_wood, wood_tex);
        col *= mix(1.0, 0.72, knot * 0.65);

        // Subtle horizontal timber plank seams every ~64px
        float plank_seam = 1.0 - smoothstep(0.0, 1.3, abs(mod(px.y, 64.0) - 32.0));
        col *= mix(1.0, 0.62, plank_seam * 0.55);

        // Warm hearthlight top-center glow + oiled timber edge vignette
        float vig = smoothstep(0.18, 0.96, length((UV - vec2(0.5, 0.32)) * vec2(1.12, 1.28)));
        col *= mix(1.14, 0.70, vig);

        // Deep recessed bevel groove just inside the forged bronze bezel
        float groove = (1.0 - smoothstep(0.0, 1.5, abs(dist + eff_border + 2.5))) * inner_mask;
        col = mix(col, col * 0.30, groove * 0.92);
    }
    // =========================================================================
    // 2: GILDED PARCHMENT — Aged vellum fibers, tea mottling & gold filigree
    // =========================================================================
    else if (material_style == 2) {
        // Multi-scale aged parchment mottling + organic paper fiber grain
        float mottle = fbm(px * 0.016);
        float fiber_h = vnoise(px * vec2(0.12, 0.65));
        float fiber_v = vnoise(px * vec2(0.65, 0.12));
        float fibers = (fiber_h + fiber_v) * 0.5;

        col *= mix(0.86, 1.06, mottle);
        col += vec3(0.045, 0.032, 0.014) * (fibers - 0.5);

        // Warm tea-stained antique vignette along card edges
        float edge_age = smoothstep(-34.0, 0.0, dist) * inner_mask;
        col = mix(col, col * vec3(0.84, 0.73, 0.56), edge_age * 0.85);

        // Inner antique-gold double-rule filigree border
        float inner_rule = (1.0 - smoothstep(0.0, 1.05, abs(dist + eff_border + 5.0))) * inner_mask;
        col = mix(col, border_color.rgb * 0.88, inner_rule * 0.72);

        // Corner diamond flourishes on the inner filigree frame
        float corner_d = nearest_corner_dist(px, size, eff_border + 6.5);
        float flourish = 1.0 - smoothstep(2.2, 3.4, corner_d);
        col = mix(col, border_color.rgb * 0.75, flourish * 0.88 * inner_mask);
    }
    // =========================================================================
    // 3: ARCANE ASTRAL SLATE — Chiseled slate, cosmic nebula & starlight dust
    // =========================================================================
    else if (material_style == 3) {
        // Chiseled dark indigo stone texture
        float slate = fbm(px * 0.055);
        col *= mix(0.76, 1.24, slate);

        // Luminous amethyst / royal-indigo cosmic nebula wash
        float neb = fbm(px * 0.012 + vec2(3.4, 7.1));
        float neb_band = smoothstep(0.42, 0.80, neb);
        col += vec3(0.40, 0.18, 0.68) * (neb_band * 0.28);

        // Crisp scattered pinpoint starlight dust
        vec2 star_cell = floor(px / 16.0);
        vec2 star_local = fract(px / 16.0) - 0.5;
        float star_rnd = hash21(star_cell);
        if (star_rnd > 0.86) {
            float star_dot = 1.0 - smoothstep(0.03, 0.15, length(star_local));
            vec3 star_col = (star_rnd > 0.93) ? vec3(1.0, 0.90, 0.60) : vec3(0.84, 0.76, 1.0);
            col += star_col * (star_dot * 0.65);
        }

        // Geometric celestial gold corner L-brackets
        float bracket = corner_bracket_mask(px, size, eff_border + 4.5, 13.0, 1.0) * inner_mask;
        col = mix(col, specular_rim_color.rgb, bracket * 0.85);
    }
    // =========================================================================
    // 4: PHOSPHOR NOIR — Carbon-fiber micro-weave, CRT scanlines & HUD ticks
    // =========================================================================
    else if (material_style == 4) {
        // Carbon-fiber diagonal micro-weave
        float weave_a = sin((px.x + px.y) * 0.9) * 0.5 + 0.5;
        float weave_b = sin((px.x - px.y) * 0.9) * 0.5 + 0.5;
        float carbon = mix(weave_a, weave_b, 0.5);
        col += vec3(0.04, 0.14, 0.10) * (carbon * 0.28);

        // Crisp retro-modern CRT horizontal scanlines every 3px
        float scan = 0.5 + 0.5 * sin(px.y * 2.0944);
        col *= mix(0.76, 1.10, scan);

        // Bright tactical emerald corner L-brackets
        float bracket = corner_bracket_mask(px, size, eff_border + 3.0, 11.0, 1.0) * inner_mask;
        col = mix(col, specular_rim_color.rgb, bracket * 0.92);
    }

    // Optional pane header strip tint + bottom hairline divider
    if (header_height_px > 0.5) {
        float in_header = 1.0 - smoothstep(header_height_px - 0.75, header_height_px + 0.75, px.y);
        float header_fade = mix(1.0, 0.25, clamp(px.y / max(1.0, header_height_px), 0.0, 1.0));
        col = mix(col, col + header_tint.rgb * header_tint.a * header_fade, in_header);

        float divider_band = 1.0 - smoothstep(0.0, 1.25, abs(px.y - header_height_px));
        col = mix(col, border_color.rgb, divider_band * border_color.a * 0.85);
    }

    // Outer border (hammered metallic bronze sheen for Ironwood & Bronze)
    vec3 border_rgb = border_color.rgb;
    if (material_style == 1) {
        float hammer = fbm(px * 0.25);
        float bevel_hi = smoothstep(eff_border, 0.0, -dist);
        border_rgb *= mix(0.68, 1.48, hammer);
        border_rgb += vec3(0.24, 0.16, 0.06) * bevel_hi;
    }
    col = mix(col, border_rgb, border_mask * clamp(border_color.a * 1.6, 0.0, 1.0));
    alpha = max(alpha, border_mask * min(1.0, border_color.a * 1.85)) * outer_alpha;

    // 4 Forged Bronze Corner Rivets for Ironwood & Bronze
    if (material_style == 1) {
        float rivet_inset = eff_border + 7.0;
        vec2 c_tl = vec2(rivet_inset, rivet_inset);
        vec2 c_tr = vec2(size.x - rivet_inset, rivet_inset);
        vec2 c_bl = vec2(rivet_inset, size.y - rivet_inset);
        vec2 c_br = vec2(size.x - rivet_inset, size.y - rivet_inset);

        vec2 nearest_c = c_tl;
        float min_d = distance(px, c_tl);
        float d_tr = distance(px, c_tr); if (d_tr < min_d) { min_d = d_tr; nearest_c = c_tr; }
        float d_bl = distance(px, c_bl); if (d_bl < min_d) { min_d = d_bl; nearest_c = c_bl; }
        float d_br = distance(px, c_br); if (d_br < min_d) { min_d = d_br; nearest_c = c_br; }

        // Cast shadow under metallic rivet
        float shadow_d = distance(px - vec2(1.2, 1.5), nearest_c);
        float rivet_shadow = (1.0 - smoothstep(2.6, 4.8, shadow_d)) * inner_mask;
        col *= mix(1.0, 0.25, rivet_shadow * 0.85);

        // 3D metallic bronze rivet dome with specular highlight
        float rivet_body = (1.0 - smoothstep(3.0, 3.8, min_d)) * inner_mask;
        vec2 rel = (px - nearest_c) / 3.4;
        float dome_light = clamp(dot(normalize(vec3(rel, 0.80)), normalize(vec3(-0.55, -0.65, 0.68))), 0.0, 1.0);
        vec3 rivet_col = mix(border_color.rgb * 0.45, specular_rim_color.rgb * 1.45, dome_light);
        col = mix(col, rivet_col, rivet_body);
    }

    // Specular top-edge rim highlight
    float rim_strength = (material_style == 0) ? 1.75 : (material_style == 3 ? 1.35 : 0.90);
    float center_falloff = smoothstep(0.02, 0.26, UV.x) * smoothstep(0.98, 0.74, UV.x);
    float top_rim_band = (1.0 - smoothstep(0.0, 1.8, abs(px.y - 1.0))) * center_falloff * inner_mask;
    col += specular_rim_color.rgb * (specular_rim_color.a * top_rim_band * rim_strength);

    COLOR = vec4(col, alpha);
}
