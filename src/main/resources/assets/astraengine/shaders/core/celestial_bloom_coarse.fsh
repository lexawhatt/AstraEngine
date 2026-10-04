#version 150
uniform sampler2D Source;
uniform vec2 TargetSize;
in vec2 clipPosition;
out vec4 fragColor;

float cubicWeight(float distance) {
    float t = abs(distance);
    float outer = max(2.0 - t, 0.0);
    return t < 1.0 ? (4.0 - 6.0 * t * t + 3.0 * t * t * t) / 6.0
            : outer * outer * outer / 6.0;
}

float sourceWeight(int source, float center, float scale, int targetCount) {
    float position = (float(source) + 0.5) / scale - 0.5;
    int base = int(floor(position));
    float normalization = 0.0;
    for (int offset = -1; offset <= 2; offset++) {
        int target = base + offset;
        if (target >= 0 && target < targetCount) {
            normalization += cubicWeight(position - float(target));
        }
    }
    return cubicWeight((float(source) - center) / scale) / max(normalization * scale, 1e-12);
}

void main() {
    ivec2 dimensions = textureSize(Source, 0);
    ivec2 targets = ivec2(TargetSize);
    vec2 scale = vec2(dimensions) / TargetSize;
    vec2 center = gl_FragCoord.xy * scale - 0.5;
    ivec2 first = max(ivec2(0), ivec2(ceil(center - 2.0 * scale)));
    vec3 color = vec3(0.0);
    // Only the smallest reduction uses a cubic partition of unity. Besides flux
    // and centroid, its second moment is independent of source-grid phase. A
    // linear tent's p*(1-p) variance can make a later radial wing elliptical.
    // Edge weights normalize per input sample, not per output pixel. Earlier
    // reductions already extracted radiance; this pass never thresholds again.
    for (int y = 0; y < 12; y++) {
        int sourceY = first.y + y;
        if (sourceY >= dimensions.y) { continue; }
        float vertical = sourceWeight(sourceY, center.y, scale.y, targets.y);
        if (vertical <= 0.0) { continue; }
        for (int x = 0; x < 12; x++) {
            int sourceX = first.x + x;
            if (sourceX >= dimensions.x) { continue; }
            float horizontal = sourceWeight(sourceX, center.x, scale.x, targets.x);
            if (horizontal <= 0.0) { continue; }
            color += texelFetch(Source, ivec2(sourceX, sourceY), 0).rgb * horizontal * vertical;
        }
    }
    fragColor = vec4(color, 1.0);
}
