shader_type spatial;
render_mode unshaded, depth_test_disabled, cull_disabled, blend_mix;

uniform float hp_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float trail_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float aspect = 9.5;
uniform vec4 fill_top_color : source_color = vec4(0.98, 0.34, 0.34, 1.0);
uniform vec4 fill_bottom_color : source_color = vec4(0.62, 0.08, 0.12, 1.0);

float capsule_sdf(vec2 p, vec2 half_size, float r) {
    vec2 q = abs(p) - (half_size - vec2(r));
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

void fragment() {
    // Aspect-corrected centered coordinates: x in [-aspect/2, aspect/2], y in [-0.5, 0.5]
    vec2 p = vec2((UV.x - 0.5) * aspect, UV.y - 0.5);
    vec2 half_ext = vec2(aspect * 0.5, 0.5);
    float outer_r = 0.5;
    float d_outer = capsule_sdf(p, half_ext, outer_r);

    // Anti-aliased pill silhouette mask
    float aa = 0.045;
    float outer_alpha = 1.0 - smoothstep(-aa, aa, d_outer);
    if (outer_alpha <= 0.001) {
        discard;
    }

    // Inner fill area inset by bezel thickness
    float border = 0.11;
    float d_inner = capsule_sdf(p, half_ext - vec2(border), max(0.05, outer_r - border));
    float inner_mask = 1.0 - smoothstep(-aa, aa, d_inner);

    // Metallic dark glass outer bezel
    float bezel_grad = mix(0.24, 0.07, UV.y);
    vec3 bezel_col = vec3(bezel_grad * 0.85, bezel_grad * 0.95, bezel_grad * 1.15);

    // Dark recessed trough background
    vec3 bg_col = mix(vec3(0.10, 0.06, 0.09), vec3(0.04, 0.03, 0.05), UV.y);

    // Fill horizontal UV mapped cleanly inside the inner pill
    float pad_x = border / aspect;
    float fill_u = clamp((UV.x - pad_x) / max(0.001, 1.0 - 2.0 * pad_x), 0.0, 1.0);
    float v = UV.y; // 0 = top, 1 = bottom

    // Rich vertical gradient for current HP & trailing yellow damage chunk
    vec3 hp_col = mix(fill_top_color.rgb, fill_bottom_color.rgb, smoothstep(0.05, 0.95, v));
    vec3 trail_col = mix(vec3(1.0, 0.94, 0.42), vec3(0.92, 0.62, 0.06), smoothstep(0.05, 0.95, v));

    float hp_mask = 1.0 - smoothstep(hp_ratio - 0.008, hp_ratio + 0.008, fill_u);
    float trail_mask = 1.0 - smoothstep(trail_ratio - 0.008, trail_ratio + 0.008, fill_u);

    vec3 inner_col = bg_col;
    inner_col = mix(inner_col, trail_col, trail_mask * step(0.002, trail_ratio));
    inner_col = mix(inner_col, hp_col, hp_mask * step(0.002, hp_ratio));

    // Glassy curved specular highlight along the top 45% + subtle bottom bounce light
    float glass_top = smoothstep(0.50, 0.14, v) * (0.34 + 0.14 * (1.0 - abs(UV.x - 0.5) * 1.4));
    float glass_rim = smoothstep(0.22, 0.04, v) * 0.22;
    float bottom_bounce = smoothstep(0.76, 0.96, v) * 0.12;
    inner_col += vec3(1.0, 0.99, 1.0) * (glass_top + glass_rim);
    inner_col += vec3(0.75, 0.88, 1.0) * bottom_bounce;

    // Subtle crisp glass rim highlight around the inner edge
    float rim = smoothstep(0.10, 0.0, abs(d_inner)) * 0.18;
    vec3 final_col = mix(bezel_col, inner_col, inner_mask) + vec3(0.85, 0.92, 1.0) * rim;

    ALBEDO = final_col;
    ALPHA = outer_alpha * 0.96;
}
