shader_type spatial;
render_mode unshaded, cull_disabled, depth_test_disabled, blend_add;

uniform float progress : hint_range(0.0, 1.0) = 0.35;
uniform float arc_span : hint_range(0.5, 6.28318) = 2.35;
uniform float inner_radius : hint_range(0.05, 0.45) = 0.24;
uniform float outer_radius : hint_range(0.15, 0.50) = 0.47;
uniform float is_ring = 0.0;
uniform vec4 core_color : source_color = vec4(1.0, 0.72, 0.52, 1.0);
uniform vec4 edge_color : source_color = vec4(0.92, 0.08, 0.12, 1.0);

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float noise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

void fragment() {
    vec2 p = UV - vec2(0.5);
    float r = length(p);
    float angle = atan(p.y, p.x); // -PI..PI

    if (is_ring > 0.5) {
        // Expanding glowing shockwave ring (mace / staff / spell)
        float rad = mix(0.10, 0.46, progress);
        float thick = mix(0.10, 0.03, progress);
        float d = abs(r - rad);
        float ring_mask = 1.0 - smoothstep(thick * 0.25, thick, d);
        float n = noise(vec2(angle * 4.0, r * 14.0 - progress * 4.0));
        float alpha = ring_mask * (0.75 + 0.35 * n) * (1.0 - progress * progress);
        if (alpha <= 0.01) discard;
        vec3 col = mix(edge_color.rgb, core_color.rgb, smoothstep(thick, 0.0, d));
        ALBEDO = col * 1.65;
        ALPHA = clamp(alpha, 0.0, 1.0);
    } else {
        // Curved painterly crescent slash arc
        float half_span = arc_span * 0.5;
        // Normalize angular position along the arc [0..1]
        float ang_u = (angle + half_span) / max(0.001, arc_span);
        if (ang_u < 0.0 || ang_u > 1.0) discard;

        // Taper crescent thickness smoothly to sharp tips at ang_u = 0 and 1
        float taper = sin(ang_u * 3.14159265);
        float mid_r = (inner_radius + outer_radius) * 0.5;
        float half_w = (outer_radius - inner_radius) * 0.5 * pow(taper, 0.65);

        // Sweeping wipe along the arc from 0 -> 1 as progress advances
        float head = mix(0.12, 1.18, progress);
        float tail = max(0.0, head - 0.82);
        float sweep_mask = smoothstep(tail, tail + 0.22, ang_u) * (1.0 - smoothstep(head - 0.08, head + 0.02, ang_u));

        // Radial crescent distance with subtle painterly streak noise
        float n = noise(vec2(ang_u * 9.0, r * 22.0));
        float dist_r = abs(r - mid_r);
        float radial_mask = 1.0 - smoothstep(half_w * 0.20, max(0.004, half_w * (0.95 + 0.25 * n)), dist_r);

        float fade_out = 1.0 - smoothstep(0.55, 1.0, progress);
        float alpha = radial_mask * sweep_mask * fade_out;
        if (alpha <= 0.01) discard;

        // Hot leading-edge core transitioning to rich crimson-red wake
        float hot_edge = smoothstep(head - 0.26, head, ang_u) * smoothstep(half_w, 0.0, dist_r);
        vec3 col = mix(edge_color.rgb, core_color.rgb, clamp(hot_edge * 0.85 + (1.0 - dist_r / max(0.005, half_w)) * 0.45, 0.0, 1.0));
        ALBEDO = col * 1.85;
        ALPHA = clamp(alpha, 0.0, 1.0);
    }
}
