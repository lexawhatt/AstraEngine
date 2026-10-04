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
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    ivec2 low = pixel * dimensions;
    ivec2 high = low + dimensions;
    ivec2 first = low / target;
    vec3 color = vec3(0.0);
    for (int y = 0; y < 3; y++) {
        for (int x = 0; x < 3; x++) {
            ivec2 texel = first + ivec2(x, y);
            ivec2 overlap = max(ivec2(0), min(high, (texel + ivec2(1)) * target) - max(low, texel * target));
            if (overlap.x == 0 || overlap.y == 0) { continue; }
            vec2 weight = vec2(overlap) / vec2(dimensions);
            vec4 source = texelFetch(Source, clamp(texel, ivec2(0), dimensions - ivec2(1)), 0);
            vec3 radiance = Extract != 0 ? celestialBloomExtract(source, threshold) : max(source.rgb, vec3(0.0));
            color += radiance * weight.x * weight.y;
        }
    }
    fragColor = vec4(color, 1.0);
}
