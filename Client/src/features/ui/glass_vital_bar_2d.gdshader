shader_type canvas_item;

// Obsidian Glass glossy 3-stop liquid-gradient vital bar shader (F-048.1).
// Supports top -> mid (55%) -> bottom vertical liquid gradients, recessed dark-glass trough,
// specular top-50% liquid highlight, crisp 1px rim, damage trail slide, inverse green heal
// preview fill-in, and pulsing critical-HP red outline + bright glow.

uniform float fill_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float trail_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float heal_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float critical_intensity : hint_range(0.0, 1.0) = 0.0;
uniform float aspect = 8.0;
uniform vec4 fill_top_color : source_color = vec4(0.984, 0.443, 0.522, 1.0);
uniform vec4 fill_mid_color : source_color = vec4(0.863, 0.149, 0.149, 1.0);
uniform vec4 fill_bottom_color : source_color = vec4(0.600, 0.106, 0.106, 1.0);
uniform vec4 bg_top_color : source_color = vec4(0.025, 0.036, 0.062, 1.0);
uniform vec4 bg_bottom_color : source_color = vec4(0.055, 0.075, 0.118, 1.0);

float capsule_sdf(vec2 p, vec2 half_size, float r) {
    vec2 q = abs(p) - (half_size - vec2(r));
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

vec3 liquid_gradient_3stop(vec3 top_c, vec3 mid_c, vec3 bot_c, float v) {
    float upper_t = clamp(v / 0.55, 0.0, 1.0);
    float lower_t = clamp((v - 0.55) / 0.45, 0.0, 1.0);
    vec3 upper = mix(top_c, mid_c, upper_t);
    return mix(upper, bot_c, step(0.55, v) * lower_t);
}

void fragment() {
    vec2 p = vec2((UV.x - 0.5) * aspect, UV.y - 0.5);
    vec2 half_ext = vec2(aspect * 0.5, 0.5);
    float outer_r = 0.5;
    float d_outer = capsule_sdf(p, half_ext, outer_r);

    float aa = 0.04;
    float outer_alpha = 1.0 - smoothstep(-aa, aa, d_outer);
    if (outer_alpha <= 0.001) {
        discard;
    }

    float border = 0.085;
    float d_inner = capsule_sdf(p, half_ext - vec2(border), max(0.05, outer_r - border));
    float inner_mask = 1.0 - smoothstep(-aa, aa, d_inner);

    float pulse = 0.72 + 0.28 * sin(TIME * 5.2);
    float crit = critical_intensity * pulse;

    // Obsidian Glass cyan-tinted frosted bezel (shifts to vivid glowing red when critical)
    float bezel_v = mix(0.36, 0.14, UV.y);
    vec3 bezel_col = vec3(bezel_v * 0.65, bezel_v * 0.88, bezel_v * 1.15);
    vec3 crit_bezel_col = mix(vec3(1.0, 0.28, 0.34), vec3(0.85, 0.08, 0.16), UV.y) * (1.05 + 0.35 * pulse);
    bezel_col = mix(bezel_col, crit_bezel_col, critical_intensity);

    // Recessed dark glass trough with subtle top inner shadow + faint crimson hue when critical
    float inset_shadow = smoothstep(0.35, 0.0, UV.y) * 0.35;
    vec3 bg_col = mix(bg_top_color.rgb, bg_bottom_color.rgb, UV.y) * (1.0 - inset_shadow);
    bg_col += vec3(0.18, 0.02, 0.04) * crit;

    float pad_x = border / max(1.0, aspect);
    float u = clamp((UV.x - pad_x) / max(0.001, 1.0 - 2.0 * pad_x), 0.0, 1.0);
    float v = UV.y;

    vec3 main_col = liquid_gradient_3stop(fill_top_color.rgb, fill_mid_color.rgb, fill_bottom_color.rgb, v);
    vec3 trail_col = liquid_gradient_3stop(vec3(0.99, 0.83, 0.30), vec3(0.85, 0.47, 0.02), vec3(0.57, 0.25, 0.05), v);
    vec3 heal_col = liquid_gradient_3stop(vec3(0.431, 0.906, 0.718), vec3(0.063, 0.725, 0.506), vec3(0.016, 0.471, 0.341), v);

    float main_mask = (1.0 - smoothstep(fill_ratio - 0.006, fill_ratio + 0.006, u)) * step(0.002, fill_ratio);
    float trail_mask = (1.0 - smoothstep(trail_ratio - 0.006, trail_ratio + 0.006, u)) * step(0.002, trail_ratio);
    float heal_mask = (1.0 - smoothstep(heal_ratio - 0.006, heal_ratio + 0.006, u)) * step(0.002, heal_ratio);
    float active_fill = max(main_mask, max(trail_mask, heal_mask));

    vec3 inner_col = bg_col;
    inner_col = mix(inner_col, trail_col, trail_mask);
    inner_col = mix(inner_col, heal_col, heal_mask);
    inner_col = mix(inner_col, main_col, main_mask);

    // Brighter luminous boost when health is critical
    inner_col += vec3(0.42, 0.08, 0.12) * crit * main_mask;

    // Glossy liquid top-half specular band + soft bottom bounce
    float glass_band = smoothstep(0.54, 0.06, v) * (0.34 + 0.08 * (1.0 - abs(UV.x - 0.5) * 1.3)) * active_fill;
    float top_sheen = smoothstep(0.18, 0.02, v) * 0.22 * active_fill;
    float bottom_glow = smoothstep(0.76, 0.96, v) * 0.14 * active_fill;
    inner_col += vec3(1.0, 0.99, 1.0) * (glass_band + top_sheen);
    inner_col += vec3(0.72, 0.88, 1.0) * bottom_glow;

    // Crisp specular rim along inner capsule edge (vivid crimson when critical)
    float rim = smoothstep(0.085, 0.0, abs(d_inner));
    vec3 rim_col = mix(vec3(0.75, 0.90, 1.0) * 0.22, vec3(1.0, 0.28, 0.34) * (0.55 + 0.25 * pulse), critical_intensity);
    vec3 final_col = mix(bezel_col, inner_col, inner_mask) + rim_col * rim;

    COLOR = vec4(final_col, outer_alpha);
}
