#version 150
uniform sampler2D Source;
in vec2 clipPosition;
out vec4 fragColor;
float luminanceAt(ivec2 pixel) {
    vec3 value = max(texelFetch(Source, pixel, 0).rgb, vec3(0.0));
    return clamp(dot(value, vec3(0.2126, 0.7152, 0.0722)), 0.0, 1e12);
}
void main() {
    ivec2 origin = ivec2(gl_FragCoord.xy) * 2;
    ivec2 dimensions = textureSize(Source, 0);
    if (all(lessThan(origin + ivec2(1), dimensions))) {
        vec4 luminance = vec4(luminanceAt(origin), luminanceAt(origin + ivec2(1, 0)),
                luminanceAt(origin + ivec2(0, 1)), luminanceAt(origin + ivec2(1, 1)));
        vec4 weights = sqrt(luminance);
        fragColor = vec4(dot(log2(max(luminance, vec4(1e-12))), weights),
                dot(luminance, vec4(1.0)), dot(weights, vec4(1.0)), 4.0);
        return;
    }
    vec4 total = vec4(0.0);
    for (int y = 0; y < 2; y++) {
        for (int x = 0; x < 2; x++) {
            ivec2 pixel = origin + ivec2(x, y);
            if (any(greaterThanEqual(pixel, dimensions))) { continue; }
            float luminance = luminanceAt(pixel);
            float weight = sqrt(luminance);
            total += vec4(weight * log2(max(luminance, 1e-12)), luminance, weight, 1.0);
        }
    }
    fragColor = total;
}
