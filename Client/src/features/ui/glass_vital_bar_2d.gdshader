shader_type canvas_item;

// Obsidian Glass beveled glossy liquid-gradient vital bar shader.
// Rounded-rectangle dark-glass recessed trough with crisp metallic-cyan bezel,
// luminous 3-stop fill, bright top specular highlight, subtle vertical glass ticks,
// leading-edge glow, damage trail, inverse green heal preview, and critical-HP pulse.

uniform float fill_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float trail_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float heal_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float critical_intensity : hint_range(0.0, 1.0) = 0.0;
uniform float aspect = 8.0;
uniform vec4 fill_top_color : source_color = vec4(0.984, 0.443, 0.522, 1.0);
uniform vec4 fill_mid_color : source_color = vec4(0.863, 0.149, 0.149, 1.0);
uniform vec4 fill_bottom_color : source_color = vec4(0.600, 0.106, 0.106, 1.0);
uniform vec4 bg_top_color : source_color = vec4(0.028, 0.042, 0.072, 1.0);
uniform vec4 bg_bottom_color : source_color = vec4(0.060, 0.086, 0.135, 1.0);

float rounded_box_sdf(vec2 p, vec2 half_size, float r) {
    vec2 q = abs(p) - (half_size - vec2(r));
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

vec3 liquid_gradient_3stop(vec3 top_c, vec3 mid_c, vec3 bot_c, float v) {
    float upper_t = clamp(v / 0.52, 0.0, 1.0);
    float lower_t = clamp((v - 0.52) / 0.48, 0.0, 1.0);
    vec3 upper = mix(top_c, mid_c, upper_t);
    return mix(upper, bot_c, step(0.52, v) * lower_t);
}

void fragment() {
    vec2 p = vec2((UV.x - 0.5) * aspect, UV.y - 0.5);
    vec2 half_ext = vec2(aspect * 0.5, 0.5);
    // Sleek rounded-rectangle silhouette (~4-5px corners instead of full pill)
    float outer_r = 0.24;
    float d_outer = rounded_box_sdf(p, half_ext, outer_r);

    float aa = 0.035;
    float outer_alpha = 1.0 - smoothstep(-aa, aa, d_outer);
    if (outer_alpha <= 0.001) {
        discard;
    }

    float border = 0.078;
    float d_inner = rounded_box_sdf(p, half_ext - vec2(border), max(0.06, outer_r - border));
    float inner_mask = 1.0 - smoothstep(-aa, aa, d_inner);

    float pulse = 0.72 + 0.28 * sin(TIME * 5.2);
    float crit = critical_intensity * pulse;

    // Crisp metallic-cyan frosted bezel (top-lit bevel, shifts to glowing crimson when critical)
    float bezel_v = mix(0.46, 0.16, UV.y);
    vec3 bezel_col = vec3(bezel_v * 0.58, bezel_v * 0.86, bezel_v * 1.18);
    vec3 crit_bezel_col = mix(vec3(1.0, 0.28, 0.34), vec3(0.85, 0.08, 0.16), UV.y) * (1.05 + 0.35 * pulse);
    bezel_col = mix(bezel_col, crit_bezel_col, critical_intensity);

    // Deep recessed dark-glass trough with crisp top inner shadow
    float inset_shadow = smoothstep(0.42, 0.0, UV.y) * 0.42;
    vec3 bg_col = mix(bg_top_color.rgb, bg_bottom_color.rgb, UV.y) * (1.0 - inset_shadow);
    bg_col += vec3(0.18, 0.02, 0.04) * crit;

    float pad_x = border / max(1.0, aspect);
    float u = clamp((UV.x - pad_x) / max(0.001, 1.0 - 2.0 * pad_x), 0.0, 1.0);
    float v = UV.y;

    // Subtle horizontal luminous ramp across the bar so the fill feels backlit and alive
    float horiz_boost = 0.92 + 0.14 * smoothstep(0.0, 0.85, u);
    vec3 main_col = liquid_gradient_3stop(fill_top_color.rgb, fill_mid_color.rgb, fill_bottom_color.rgb, v) * horiz_boost;
    vec3 trail_col = liquid_gradient_3stop(vec3(0.99, 0.83, 0.30), vec3(0.85, 0.47, 0.02), vec3(0.57, 0.25, 0.05), v);
    vec3 heal_col = liquid_gradient_3stop(vec3(0.431, 0.906, 0.718), vec3(0.063, 0.725, 0.506), vec3(0.016, 0.471, 0.341), v);

    float main_mask = (1.0 - smoothstep(fill_ratio - 0.005, fill_ratio + 0.005, u)) * step(0.002, fill_ratio);
    float trail_mask = (1.0 - smoothstep(trail_ratio - 0.005, trail_ratio + 0.005, u)) * step(0.002, trail_ratio);
    float heal_mask = (1.0 - smoothstep(heal_ratio - 0.005, heal_ratio + 0.005, u)) * step(0.002, heal_ratio);
    float active_fill = max(main_mask, max(trail_mask, heal_mask));

    vec3 inner_col = bg_col;
    inner_col = mix(inner_col, trail_col, trail_mask);
    inner_col = mix(inner_col, heal_col, heal_mask);
    inner_col = mix(inner_col, main_col, main_mask);

    // Brighter luminous boost when health is critical
    inner_col += vec3(0.42, 0.08, 0.12) * crit * main_mask;

    // Sharp glossy top-half glass sheen + crisp upper highlight line + soft bottom bounce
    float glass_band = smoothstep(0.48, 0.04, v) * 0.26 * active_fill;
    float top_highlight = smoothstep(0.16, 0.04, v) * 0.34 * active_fill;
    float bottom_bounce = smoothstep(0.78, 0.96, v) * 0.14 * active_fill;
    inner_col += vec3(1.0, 0.99, 1.0) * (glass_band + top_highlight);
    inner_col += vec3(0.74, 0.90, 1.0) * bottom_bounce;

    // Subtle luminous leading-edge flare right at fill_ratio when partially filled
    float edge_dist = abs(u - fill_ratio);
    float leading_edge = smoothstep(0.022, 0.0, edge_dist) * step(0.02, fill_ratio) * step(fill_ratio, 0.985) * main_mask;
    inner_col += vec3(1.0, 0.98, 0.96) * leading_edge * 0.42;

    // Faint vertical glass micro-ticks (every 20%) for crisp instrumentation polish
    float tick_phase = fract(u * 5.0);
    float tick_line = (1.0 - smoothstep(0.0, 0.025, min(tick_phase, 1.0 - tick_phase))) * step(0.05, u) * step(u, 0.95);
    inner_col = mix(inner_col, inner_col * 0.84, tick_line * 0.38);

    // Crisp specular rim along inner rounded-box edge
    float rim = smoothstep(0.075, 0.0, abs(d_inner));
    vec3 rim_col = mix(vec3(0.68, 0.90, 1.0) * 0.26, vec3(1.0, 0.28, 0.34) * (0.55 + 0.25 * pulse), critical_intensity);
    vec3 final_col = mix(bezel_col, inner_col, inner_mask) + rim_col * rim;

    COLOR = vec4(final_col, outer_alpha);
}
