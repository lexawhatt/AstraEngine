#version 150
uniform sampler2D Source;
uniform vec2 TargetSize;
uniform int Extract;
uniform float Threshold;
uniform float Exposure;
uniform sampler2D ExposureState;
uniform int AutoExposure;
in vec2 clipPosition;
out vec4 fragColor;
#moj_import <astraengine:celestial_bloom.glsl>

void main() {
    float metered = AutoExposure != 0 ? exp2(texture(ExposureState, vec2(0.5)).r) : 1.0;
    float threshold = Threshold / max(Exposure * metered, 1e-12);
    ivec2 dimensions = textureSize(Source, 0);
    ivec2 target = ivec2(TargetSize);
    vec2 scale = vec2(dimensions) / vec2(target);
    vec2 center = gl_FragCoord.xy * scale - 0.5;
    // Each input texel distributes its energy between the adjacent output centers.
    // This partition of unity retains both flux and its first moment, unlike a box
    // reduction which moves a point source to a coarse cell center at every level.
    // floor-halving requires at most five valid input centers per axis, including
    // odd dimensions; the degenerate three-to-one reduction has only three inputs.
    ivec2 first = max(ivec2(0), ivec2(ceil(center - scale)));
    vec3 color = vec3(0.0);
    for (int y = 0; y < 5; y++) {
        for (int x = 0; x < 5; x++) {
            ivec2 texel = first + ivec2(x, y);
            if (any(greaterThanEqual(texel, dimensions))) { continue; }
            vec2 weight = max(vec2(0.0), 1.0 - abs(vec2(texel) - center) / scale);
            if (weight.x <= 0.0 || weight.y <= 0.0) { continue; }
            vec2 outputPosition = (vec2(texel) + 0.5) / scale - 0.5;
            // At frame boundaries retain energy in the available output centers.
            // Upsample clamp still has its separately measured bounded edge error.
            vec2 available = 1.0 - max(-outputPosition, vec2(0.0))
                          - max(outputPosition - (vec2(target) - 1.0), vec2(0.0));
            weight /= max(available, vec2(0.5)) * scale;
            vec4 source = texelFetch(Source, texel, 0);
            // Nonlinear extraction occurs before averaging, matching core subtraction.
            vec3 radiance = Extract != 0 ? celestialBloomExtract(source, threshold) : max(source.rgb, vec3(0.0));
            color += radiance * weight.x * weight.y;
        }
    }
    fragColor = vec4(color, 1.0);
}
