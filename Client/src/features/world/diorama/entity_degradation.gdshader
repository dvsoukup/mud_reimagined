shader_type spatial;
render_mode cull_disabled, depth_draw_opaque;

uniform sampler2D albedo_tex : source_color, filter_linear_mipmap_anisotropic;
uniform float flip_h = 0.0;
uniform float materialize : hint_range(0.0, 1.0) = 1.0;
uniform float hp_ratio : hint_range(0.0, 1.0) = 1.0;
// 0=humanoid, 1=beast, 2=undead, 3=spirit, 4=construct, 5=elemental, 6=demon, 7=insectoid
uniform int mob_type_id = 0;
uniform vec4 tint_color : source_color = vec4(1.0, 1.0, 1.0, 1.0);
uniform float target_highlight : hint_range(0.0, 1.0) = 0.0;
uniform float death_fade : hint_range(0.0, 1.0) = 0.0;
uniform float seed_offset = 0.0;

float hash21(vec2 p) {
    p = fract(p * vec2(234.34, 435.345));
    p += dot(p, p + 34.23);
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

float trickle_streak(vec2 uv, vec2 origin, float width, float len, float wobble_seed) {
    float dy = uv.y - origin.y;
    if (dy < 0.0 || dy > len) return 0.0;
    float t = dy / max(0.001, len);
    float wobble = (noise(vec2(wobble_seed, dy * 38.0)) - 0.5) * width * 1.3;
    float dx = abs((uv.x - origin.x) + wobble);
    float cur_w = width * mix(1.0, 0.35, t);
    float side = 1.0 - smoothstep(cur_w * 0.3, cur_w, dx);
    float cap = smoothstep(0.0, 0.08, t) * (1.0 - smoothstep(0.80, 1.0, t));
    return side * cap;
}

float slash_cut(vec2 uv, vec2 a, vec2 b, float thickness) {
    vec2 pa = uv - a;
    vec2 ba = b - a;
    float h = clamp(dot(pa, ba) / max(0.0001, dot(ba, ba)), 0.0, 1.0);
    float d = length(pa - ba * h);
    float taper = sin(h * 3.14159265);
    float w = thickness * (0.35 + 0.65 * taper);
    return 1.0 - smoothstep(w * 0.35, w, d);
}

void vertex() {
    vec3 right = normalize(cross(vec3(0.0, 1.0, 0.0), INV_VIEW_MATRIX[2].xyz));
    vec3 up = vec3(0.0, 1.0, 0.0);
    vec3 forward = normalize(cross(right, up));

    float sx = length(MODEL_MATRIX[0].xyz);
    float sy = length(MODEL_MATRIX[1].xyz);
    float sz = length(MODEL_MATRIX[2].xyz);

    mat4 billboard_model = mat4(
        vec4(right * sx, 0.0),
        vec4(up * sy, 0.0),
        vec4(forward * sz, 0.0),
        MODEL_MATRIX[3]
    );
    MODELVIEW_MATRIX = VIEW_MATRIX * billboard_model;
}

void fragment() {
    // Opaque alpha-scissor pass guarantees rock-solid rendering and hardware Z-depth
    // so avatars NEVER flicker, disappear, or get overlaid by ground textures.
    ALPHA_SCISSOR_THRESHOLD = 0.42;

    vec2 uv = vec2(flip_h > 0.5 ? 1.0 - UV.x : UV.x, UV.y);
    vec4 tex = texture(albedo_tex, uv);

    if (tex.a < 0.42) {
        // Thin golden-yellow silhouette outline around the targeted actor
        bool drew_outline = false;
        if (target_highlight > 0.01 && materialize > 0.5 && death_fade < 0.05) {
            float o = 0.0075;
            float max_n = 0.0;
            max_n = max(max_n, texture(albedo_tex, uv + vec2( o,  0.0)).a);
            max_n = max(max_n, texture(albedo_tex, uv + vec2(-o,  0.0)).a);
            max_n = max(max_n, texture(albedo_tex, uv + vec2(0.0,  o)).a);
            max_n = max(max_n, texture(albedo_tex, uv + vec2(0.0, -o)).a);
            max_n = max(max_n, texture(albedo_tex, uv + vec2( o * 0.7,  o * 0.7)).a);
            max_n = max(max_n, texture(albedo_tex, uv + vec2(-o * 0.7,  o * 0.7)).a);
            max_n = max(max_n, texture(albedo_tex, uv + vec2( o * 0.7, -o * 0.7)).a);
            max_n = max(max_n, texture(albedo_tex, uv + vec2(-o * 0.7, -o * 0.7)).a);
            if (max_n >= 0.42) {
                ALBEDO = vec3(1.0, 0.88, 0.24);
                EMISSION = vec3(0.65, 0.55, 0.10) * (0.85 + 0.25 * sin(TIME * 4.5));
                ALPHA = 1.0;
                drew_outline = true;
            }
        }
        if (!drew_outline) {
            ALPHA = 0.0;
        }
    } else {
        float wound = clamp(1.0 - hp_ratio, 0.0, 1.0);
        vec3 col = tex.rgb;
        float out_alpha = tex.a;

        // Smooth death dissolve via organic noise scissor (keeps opaque depth pass clean!)
        if (death_fade > 0.01) {
            float dissolve_n = noise(uv * 14.0 + vec2(seed_offset));
            if (dissolve_n < death_fade) {
                out_alpha = 0.0;
            }
        }

        // 1-room-away shadow silhouette -> full painted existence
        vec3 shadow_col = vec3(0.06, 0.07, 0.11);
        col = mix(shadow_col, col, materialize);

        // Subtle, realistic mob-type-specific degradation
        if (materialize > 0.5 && wound > 0.12) {
            float jitter = (fract(seed_offset * 0.37) - 0.5) * 0.04;

            if (mob_type_id == 0 || mob_type_id == 1) {
                float marks = 0.0;
                float arm_cut = slash_cut(uv, vec2(0.36 + jitter, 0.40), vec2(0.43 + jitter, 0.45), 0.009);
                marks = max(marks, arm_cut * smoothstep(0.12, 0.30, wound) * 0.72);

                float mouth_drip = trickle_streak(uv, vec2(0.50 + jitter * 0.5, 0.27), 0.008, mix(0.03, 0.09, wound), seed_offset + 1.1);
                float arm_drip = trickle_streak(uv, vec2(0.39 + jitter, 0.43), 0.009, mix(0.05, 0.15, wound), seed_offset + 3.7);
                marks = max(marks, mouth_drip * smoothstep(0.35, 0.55, wound) * 0.80);
                marks = max(marks, arm_drip * smoothstep(0.40, 0.62, wound) * 0.78);

                float torso_cut = slash_cut(uv, vec2(0.55 - jitter, 0.47), vec2(0.47 - jitter, 0.54), 0.011);
                float torso_drip = trickle_streak(uv, vec2(0.52 - jitter, 0.50), 0.010, 0.14, seed_offset + 7.3);
                marks = max(marks, torso_cut * smoothstep(0.58, 0.80, wound) * 0.82);
                marks = max(marks, torso_drip * smoothstep(0.65, 0.88, wound) * 0.82);

                vec3 blood_col = mix(vec3(0.46, 0.03, 0.04), vec3(0.28, 0.015, 0.02), wound);
                col = mix(col, blood_col, clamp(marks, 0.0, 0.82));

                if (wound > 0.65) {
                    float crit_t = (wound - 0.65) / 0.35;
                    float luma = dot(col, vec3(0.299, 0.587, 0.114));
                    col = mix(col, vec3(luma * 0.96, luma * 0.90, luma * 0.90), crit_t * 0.16);
                }
            } else if (mob_type_id == 2) {
                float f1 = slash_cut(uv, vec2(0.44 + jitter, 0.24), vec2(0.51 + jitter, 0.30), 0.007);
                float f2 = slash_cut(uv, vec2(0.40 - jitter, 0.44), vec2(0.53 - jitter, 0.52), 0.008);
                float f3 = slash_cut(uv, vec2(0.54 + jitter, 0.58), vec2(0.46 + jitter, 0.66), 0.008);
                float cracks = max(f1 * smoothstep(0.20, 0.45, wound),
                               max(f2 * smoothstep(0.42, 0.68, wound),
                                   f3 * smoothstep(0.65, 0.88, wound)));
                float luma = dot(col, vec3(0.299, 0.587, 0.114));
                col = mix(col, vec3(luma * 0.90, luma * 0.94, luma * 0.92), wound * 0.22);
                col = mix(col, vec3(0.12, 0.08, 0.16), cracks * 0.85);
            } else if (mob_type_id == 3) {
                // Spirit: subtle spectral pale-cyan wash + wispy lower-hem dissolve at critical HP
                float wave = sin(uv.y * 22.0 - TIME * 4.2) * 0.5 + 0.5;
                col = mix(col, vec3(0.55, 0.88, 1.0), wound * (0.28 + 0.12 * wave));
                if (wound > 0.55 && uv.y > 0.65) {
                    float wisp_n = noise(vec2(uv.x * 12.0, uv.y * 8.0 - TIME * 1.2));
                    if (wisp_n < (wound - 0.55) * 0.65 * ((uv.y - 0.65) / 0.35)) {
                        out_alpha = 0.0;
                    }
                }
            } else if (mob_type_id == 4) {
                float c1 = slash_cut(uv, vec2(0.42 + jitter, 0.36), vec2(0.52 + jitter, 0.44), 0.008);
                float c2 = slash_cut(uv, vec2(0.54 - jitter, 0.48), vec2(0.45 - jitter, 0.58), 0.009);
                float cracks = max(c1 * smoothstep(0.22, 0.50, wound), c2 * smoothstep(0.52, 0.82, wound));
                col = mix(col, vec3(0.95, 0.64, 0.18), cracks * 0.85);
            } else if (mob_type_id == 5) {
                float flick = 0.88 + 0.12 * sin(TIME * 9.0 + uv.y * 8.0);
                col = mix(col, col * flick, wound * 0.5);
            } else if (mob_type_id == 6) {
                float d1 = slash_cut(uv, vec2(0.40 + jitter, 0.38), vec2(0.49 + jitter, 0.46), 0.008);
                float d2 = slash_cut(uv, vec2(0.54 - jitter, 0.49), vec2(0.46 - jitter, 0.57), 0.009);
                float cracks = max(d1 * smoothstep(0.25, 0.55, wound), d2 * smoothstep(0.55, 0.85, wound));
                col = mix(col, col * 0.82, wound * 0.25);
                col = mix(col, vec3(1.25, 0.36, 0.06), cracks * 0.85);
            } else {
                float i1 = trickle_streak(uv, vec2(0.48 + jitter, 0.34), 0.008, 0.08, seed_offset + 2.1);
                float i2 = trickle_streak(uv, vec2(0.42 - jitter, 0.46), 0.009, 0.12, seed_offset + 5.4);
                float marks = max(i1 * smoothstep(0.25, 0.55, wound), i2 * smoothstep(0.55, 0.85, wound));
                col = mix(col, vec3(0.26, 0.68, 0.10), marks * 0.78);
            }
        }

        // Very faint warm yellow hue fading smoothly inwards from the silhouette edge when targeted
        if (target_highlight > 0.01 && materialize > 0.5) {
            float r1 = 0.014;
            float r2 = 0.032;
            float min_near = 1.0;
            min_near = min(min_near, texture(albedo_tex, uv + vec2( r1,  0.0)).a);
            min_near = min(min_near, texture(albedo_tex, uv + vec2(-r1,  0.0)).a);
            min_near = min(min_near, texture(albedo_tex, uv + vec2(0.0,  r1)).a);
            min_near = min(min_near, texture(albedo_tex, uv + vec2(0.0, -r1)).a);

            float min_far = 1.0;
            min_far = min(min_far, texture(albedo_tex, uv + vec2( r2,  0.0)).a);
            min_far = min(min_far, texture(albedo_tex, uv + vec2(-r2,  0.0)).a);
            min_far = min(min_far, texture(albedo_tex, uv + vec2(0.0,  r2)).a);
            min_far = min(min_far, texture(albedo_tex, uv + vec2(0.0, -r2)).a);

            float edge_fade = clamp((1.0 - min_near) * 0.24 + (1.0 - min_far) * 0.12, 0.0, 0.30);
            col = mix(col, vec3(1.0, 0.90, 0.32), edge_fade * target_highlight);
        }

        col *= tint_color.rgb;
        ALBEDO = col;
        ROUGHNESS = 0.85;
        ALPHA = out_alpha;
    }
}
