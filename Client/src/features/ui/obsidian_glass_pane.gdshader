shader_type canvas_item;

// Obsidian Glass floating pane surface shader (F-048.1 & F-048.2):
// Renders an anti-aliased rounded rectangle with a translucent 165-degree frosted-glass
// vertical gradient, subtle upper glass sheen, crisp 1px outer border, and a 1px specular
// top-edge rim highlight fading gracefully from center to edges.

uniform vec2 panel_size = vec2(400.0, 300.0);
uniform float corner_radius_px = 14.0;
uniform float border_width_px = 1.0;
uniform float header_height_px = 0.0;

uniform vec4 top_color : source_color = vec4(0.0863, 0.1216, 0.1882, 0.90);
uniform vec4 bottom_color : source_color = vec4(0.0471, 0.0706, 0.1176, 0.95);
uniform vec4 border_color : source_color = vec4(0.4902, 0.8275, 0.9882, 0.22);
uniform vec4 specular_rim_color : source_color = vec4(0.7294, 0.9020, 0.9922, 0.32);
uniform vec4 header_tint : source_color = vec4(1.0, 1.0, 1.0, 0.06);

float rounded_box_sdf(vec2 p, vec2 half_size, float radius) {
    vec2 q = abs(p) - (half_size - vec2(radius));
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - radius;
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

    // 165-degree frosted vertical gradient (subtle diagonal lift)
    float grad_t = clamp(UV.y * 0.94 + UV.x * 0.10, 0.0, 1.0);
    vec4 glass = mix(top_color, bottom_color, grad_t);

    // Subtle frosted ambient sheen across upper third
    float upper_sheen = smoothstep(0.38, 0.0, UV.y) * 0.045;
    glass.rgb += vec3(0.75, 0.88, 1.0) * upper_sheen;

    // Optional frosted pane header strip tint + bottom hairline divider
    if (header_height_px > 0.5) {
        float in_header = 1.0 - smoothstep(header_height_px - 0.75, header_height_px + 0.75, px.y);
        float header_fade = mix(1.0, 0.2, clamp(px.y / max(1.0, header_height_px), 0.0, 1.0));
        glass.rgb = mix(glass.rgb, glass.rgb + header_tint.rgb * header_tint.a * header_fade, in_header);

        float divider_band = 1.0 - smoothstep(0.0, 1.25, abs(px.y - header_height_px));
        glass.rgb = mix(glass.rgb, border_color.rgb, divider_band * border_color.a * 0.85);
    }

    // Crisp 1px outer border
    float inner_mask = 1.0 - smoothstep(-0.75, 0.75, dist + border_width_px);
    float border_mask = clamp(outer_alpha - inner_mask, 0.0, 1.0);
    vec3 col = mix(glass.rgb, border_color.rgb, border_mask * border_color.a * 1.45);
    float alpha = max(glass.a, border_mask * min(1.0, border_color.a * 1.8)) * outer_alpha;

    // 1px specular top-edge rim highlight (brightest along center top edge, fading toward corners)
    float center_falloff = smoothstep(0.02, 0.28, UV.x) * smoothstep(0.98, 0.72, UV.x);
    float top_rim_band = (1.0 - smoothstep(0.0, 1.6, abs(px.y - 1.0))) * center_falloff * inner_mask;
    col += specular_rim_color.rgb * (specular_rim_color.a * top_rim_band * 1.35);

    COLOR = vec4(col, alpha);
}
