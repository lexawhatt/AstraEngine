#version 150
uniform sampler2D Source;
uniform sampler2D Backdrop;
uniform float SourceBlend;
uniform int Extract;
in vec2 clipPosition;
out vec4 fragColor;
void main() {
    // Additive statistics: weighted log sum, exact arithmetic flux, weight sum, pixel count.
    // Every pixel contributes flux, including tiny sources and unlit background.
    ivec2 origin = ivec2(gl_FragCoord.xy) * 4;
    ivec2 size = textureSize(Source, 0);
    vec4 total = vec4(0.0);
    for (int y = 0; y < 4; y++) {
        for (int x = 0; x < 4; x++) {
            ivec2 pixel = origin + ivec2(x, y);
            if (any(greaterThanEqual(pixel, size))) { continue; }
            vec4 value = texelFetch(Source, pixel, 0);
            if (Extract != 0) {
                vec3 radiance = value.rgb;
                if (SourceBlend < 1.0) { radiance = mix(texelFetch(Backdrop, pixel, 0).rgb, radiance, SourceBlend); }
                float luminance = clamp(dot(max(radiance, vec3(0.0)), vec3(0.2126, 0.7152, 0.0722)), 0.0, 1e12);
                float weight = sqrt(luminance);
                total += vec4(weight * log2(max(luminance, 1e-12)), luminance, weight, 1.0);
            } else {
                total += value;
            }
        }
    }
    fragColor = total;
}
