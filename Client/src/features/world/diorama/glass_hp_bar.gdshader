shader_type spatial;
render_mode unshaded, depth_test_disabled, cull_disabled, blend_mix;

uniform float hp_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float trail_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float heal_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float critical_intensity : hint_range(0.0, 1.0) = 0.0;
uniform float aspect = 8.6;
uniform vec2 quad_extent = vec2(10.0, 2.4);
uniform vec4 fill_top_color : source_color = vec4(0.984, 0.443, 0.522, 1.0);
uniform vec4 fill_mid_color : source_color = vec4(0.863, 0.149, 0.149, 1.0);
uniform vec4 fill_bottom_color : source_color = vec4(0.600, 0.106, 0.106, 1.0);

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
    // Centered coordinates in pill-height units: pill occupies [-aspect/2, aspect/2] x [-0.5, 0.5]
    vec2 p = (UV - vec2(0.5)) * quad_extent;
    vec2 half_ext = vec2(aspect * 0.5, 0.5);
    float outer_r = 0.5;
    float d_outer = capsule_sdf(p, half_ext, outer_r);

    float pulse = 0.72 + 0.28 * sin(TIME * 5.2);
    float crit = critical_intensity * pulse;

    // Anti-aliased pill silhouette mask + optional critical red outer halo
    float aa = 0.045;
    float outer_alpha = 1.0 - smoothstep(-aa, aa, d_outer);
    float halo_alpha = 0.0;
    if (critical_intensity > 0.001) {
        halo_alpha = exp(-max(d_outer, 0.0) * 3.6) * smoothstep(0.68, 0.0, d_outer) * crit * 0.80;
    }

    float final_alpha = max(outer_alpha * 0.96, halo_alpha);
    if (final_alpha <= 0.001) {
        discard;
    }

    // Inner fill area inset by bezel thickness
    float border = 0.11;
    float d_inner = capsule_sdf(p, half_ext - vec2(border), max(0.05, outer_r - border));
    float inner_mask = 1.0 - smoothstep(-aa, aa, d_inner);

    float pill_u = clamp(p.x / max(0.001, aspect) + 0.5, 0.0, 1.0);
    float v = clamp(p.y + 0.5, 0.0, 1.0);

    // Metallic dark glass outer bezel (shifts to bright glowing crimson outline when critical)
    float bezel_grad = mix(0.28, 0.10, v);
    vec3 bezel_col = vec3(bezel_grad * 0.72, bezel_grad * 0.90, bezel_grad * 1.15);
    vec3 crit_bezel_col = mix(vec3(1.35, 0.24, 0.30), vec3(0.98, 0.08, 0.16), v) * (1.05 + 0.35 * pulse);
    bezel_col = mix(bezel_col, crit_bezel_col, critical_intensity);

    // Dark recessed trough background + faint red hue when critical
    vec3 bg_col = mix(vec3(0.04, 0.05, 0.08), vec3(0.06, 0.08, 0.12), v);
    bg_col += vec3(0.22, 0.02, 0.04) * crit;

    // Fill horizontal UV mapped cleanly inside the inner pill
    float pad_x = border / max(0.001, aspect);
    float fill_u = clamp((pill_u - pad_x) / max(0.001, 1.0 - 2.0 * pad_x), 0.0, 1.0);

    // 3-stop liquid gradients for main HP, amber damage trail, and emerald-green heal preview
    vec3 hp_col = liquid_gradient_3stop(fill_top_color.rgb, fill_mid_color.rgb, fill_bottom_color.rgb, v);
    vec3 trail_col = liquid_gradient_3stop(vec3(0.99, 0.83, 0.30), vec3(0.85, 0.47, 0.02), vec3(0.57, 0.25, 0.05), v);
    vec3 heal_col = liquid_gradient_3stop(vec3(0.431, 0.906, 0.718), vec3(0.063, 0.725, 0.506), vec3(0.016, 0.471, 0.341), v);

    float hp_mask = (1.0 - smoothstep(hp_ratio - 0.008, hp_ratio + 0.008, fill_u)) * step(0.002, hp_ratio);
    float trail_mask = (1.0 - smoothstep(trail_ratio - 0.008, trail_ratio + 0.008, fill_u)) * step(0.002, trail_ratio);
    float heal_mask = (1.0 - smoothstep(heal_ratio - 0.008, heal_ratio + 0.008, fill_u)) * step(0.002, heal_ratio);
    float active_fill = max(hp_mask, max(trail_mask, heal_mask));

    vec3 inner_col = bg_col;
    inner_col = mix(inner_col, trail_col, trail_mask);
    inner_col = mix(inner_col, heal_col, heal_mask);
    inner_col = mix(inner_col, hp_col, hp_mask);

    // Brighter luminous boost when health is critical
    inner_col += vec3(0.50, 0.08, 0.12) * crit * hp_mask;

    // Glassy curved specular highlight along the top 45% + subtle bottom bounce light
    float glass_top = smoothstep(0.52, 0.12, v) * (0.34 + 0.10 * (1.0 - abs(pill_u - 0.5) * 1.4)) * active_fill;
    float glass_rim = smoothstep(0.20, 0.03, v) * 0.22 * active_fill;
    float bottom_bounce = smoothstep(0.76, 0.96, v) * 0.14 * active_fill;
    inner_col += vec3(1.0, 0.99, 1.0) * (glass_top + glass_rim);
    inner_col += vec3(0.75, 0.88, 1.0) * bottom_bounce;

    // Crisp rim highlight around the inner edge (vivid glowing red when critical)
    float rim = smoothstep(0.10, 0.0, abs(d_inner));
    vec3 rim_col = mix(vec3(0.85, 0.92, 1.0) * 0.18, vec3(1.30, 0.24, 0.30) * (0.55 + 0.25 * pulse), critical_intensity);
    vec3 pill_col = mix(bezel_col, inner_col, inner_mask) + rim_col * rim;

    // Blend outer red halo smoothly around the pill
    vec3 halo_col = vec3(1.25, 0.14, 0.20);
    vec3 final_col = mix(halo_col, pill_col, outer_alpha);

    ALBEDO = final_col;
    ALPHA = final_alpha;
}
