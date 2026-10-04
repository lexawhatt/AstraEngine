#version 150
uniform sampler2D SceneColor;
uniform sampler2D BloomColor;
uniform float BloomStrength;
uniform float Threshold;
uniform float Exposure;
uniform sampler2D ExposureState;
uniform int AutoExposure;
in vec2 clipPosition;
out vec4 fragColor;
#moj_import <astraengine:celestial_display.glsl>
#moj_import <astraengine:celestial_bloom.glsl>
void main() {
    vec2 uv = clipPosition * 0.5 + 0.5;
    vec4 source = texture(SceneColor, uv);
    float metered = AutoExposure != 0 ? exp2(texture(ExposureState, vec2(0.5)).r) : 1.0;
    float effectiveExposure = Exposure * metered;
    vec3 radiance = source.rgb;
    if (BloomStrength > 0.0) {
        radiance = celestialBloomTransfer(source, texture(BloomColor, uv).rgb,
                Threshold / max(effectiveExposure, 1e-12), BloomStrength);
    }
    fragColor = vec4(celestialDisplay(radiance, effectiveExposure), 1.0);
}
