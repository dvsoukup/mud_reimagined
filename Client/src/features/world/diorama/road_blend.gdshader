shader_type spatial;
render_mode blend_mix, depth_draw_never, cull_disabled, diffuse_burley, specular_schlick_ggx;

uniform sampler2D albedo_tex : source_color, filter_linear_mipmap_anisotropic, repeat_enable;
uniform sampler2D normal_tex : hint_normal, filter_linear_mipmap_anisotropic, repeat_enable;
uniform vec4 tint_color : source_color = vec4(1.0);
uniform float normal_strength = 1.25;
uniform float trail_roughness = 0.92;
uniform float uv_repeat_v = 2.0;
uniform float fade_start_v = 0.0; // > 0 feathers the start cap smoothly
uniform float fade_end_v = 0.0;   // > 0 feathers the end cap smoothly
uniform bool radial_mode = false; // true = circular crossroads hub with organic feathered edge

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float vnoise(vec2 p) {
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
    vec2 uv = UV;
    float organic = (vnoise(uv * vec2(7.0, 7.0 * max(1.0, uv_repeat_v))) - 0.5) * 0.14;

    float alpha = 1.0;
    vec2 sample_uv;

    if (radial_mode) {
        // Circular feathered crossroads clearing (samples center dirt/cobble portion of road texture)
        float dist = length((uv - vec2(0.5)) * 2.0) + organic * 1.4;
        alpha = 1.0 - smoothstep(0.55, 0.98, dist);
        sample_uv = vec2(0.25 + uv.x * 0.5, uv.y * 1.2);
    } else {
        // Organic horizontal edge feathering (left & right borders of road)
        float edge_x = abs(uv.x - 0.5) * 2.0 + organic;
        float alpha_x = 1.0 - smoothstep(0.58, 0.98, edge_x);

        // Optional smooth end-cap feathering so stubs & junction entrances melt invisibly
        float alpha_v = 1.0;
        if (fade_start_v > 0.001) {
            alpha_v *= smoothstep(0.0, fade_start_v, uv.y + organic * 0.5);
        }
        if (fade_end_v > 0.001) {
            alpha_v *= smoothstep(0.0, fade_end_v, (1.0 - uv.y) + organic * 0.5);
        }

        alpha = alpha_x * alpha_v;
        sample_uv = vec2(uv.x, uv.y * uv_repeat_v);
    }

    vec4 col = texture(albedo_tex, sample_uv);
    ALBEDO = col.rgb * tint_color.rgb;
    ALPHA = clamp(col.a * alpha, 0.0, 1.0);
    ROUGHNESS = trail_roughness;
    METALLIC = 0.02;
    NORMAL_MAP = texture(normal_tex, sample_uv).rgb;
    NORMAL_MAP_DEPTH = normal_strength;
}
