shader_type canvas_item;

uniform float fill_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float trail_ratio : hint_range(0.0, 1.0) = 1.0;
uniform float aspect = 8.0;
uniform vec4 fill_top_color : source_color = vec4(0.30, 0.92, 0.48, 1.0);
uniform vec4 fill_bottom_color : source_color = vec4(0.08, 0.54, 0.24, 1.0);
uniform vec4 bg_top_color : source_color = vec4(0.11, 0.12, 0.17, 1.0);
uniform vec4 bg_bottom_color : source_color = vec4(0.05, 0.06, 0.09, 1.0);

float capsule_sdf(vec2 p, vec2 half_size, float r) {
    vec2 q = abs(p) - (half_size - vec2(r));
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;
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

    float border = 0.09;
    float d_inner = capsule_sdf(p, half_ext - vec2(border), max(0.05, outer_r - border));
    float inner_mask = 1.0 - smoothstep(-aa, aa, d_inner);

    // Sleek dark metallic bezel
    float bezel_v = mix(0.32, 0.12, UV.y);
    vec3 bezel_col = vec3(bezel_v * 0.85, bezel_v * 0.95, bezel_v * 1.15);

    // Recessed dark trough
    vec3 bg_col = mix(bg_top_color.rgb, bg_bottom_color.rgb, UV.y);

    float pad_x = border / max(1.0, aspect);
    float u = clamp((UV.x - pad_x) / max(0.001, 1.0 - 2.0 * pad_x), 0.0, 1.0);
    float v = UV.y;

    vec3 main_col = mix(fill_top_color.rgb, fill_bottom_color.rgb, smoothstep(0.05, 0.95, v));
    vec3 trail_col = mix(vec3(1.0, 0.94, 0.42), vec3(0.92, 0.62, 0.06), smoothstep(0.05, 0.95, v));

    float main_mask = 1.0 - smoothstep(fill_ratio - 0.006, fill_ratio + 0.006, u);
    float trail_mask = 1.0 - smoothstep(trail_ratio - 0.006, trail_ratio + 0.006, u);

    vec3 inner_col = bg_col;
    inner_col = mix(inner_col, trail_col, trail_mask * step(0.002, trail_ratio));
    inner_col = mix(inner_col, main_col, main_mask * step(0.002, fill_ratio));

    // Curved glassy specular band across the top half + soft bottom reflection
    float glass_band = smoothstep(0.52, 0.12, v) * (0.32 + 0.12 * (1.0 - abs(UV.x - 0.5) * 1.4));
    float top_sheen = smoothstep(0.20, 0.03, v) * 0.24;
    float bottom_glow = smoothstep(0.75, 0.96, v) * 0.14;
    inner_col += vec3(1.0, 0.99, 1.0) * (glass_band + top_sheen);
    inner_col += vec3(0.75, 0.88, 1.0) * bottom_glow;

    float rim = smoothstep(0.09, 0.0, abs(d_inner)) * 0.20;
    vec3 final_col = mix(bezel_col, inner_col, inner_mask) + vec3(0.85, 0.92, 1.0) * rim;

    COLOR = vec4(final_col, outer_alpha);
}
