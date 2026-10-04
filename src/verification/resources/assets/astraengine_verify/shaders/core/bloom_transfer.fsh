#version 150
uniform sampler2D SceneColor;
uniform sampler2D BloomColor;
uniform float Threshold;
uniform float BloomStrength;
uniform int Mode;
in vec2 clipPosition;
out vec4 fragColor;
#moj_import <astraengine:celestial_bloom.glsl>
void main() {
    vec2 uv = clipPosition * 0.5 + 0.5;
    vec4 source = texture(SceneColor, uv);
    vec3 blurred = texture(BloomColor, uv).rgb;
    vec3 result = Mode == 1 ? celestialBloomExtract(source, Threshold)
                : Mode == 2 ? blurred : celestialBloomTransfer(source, blurred, Threshold, BloomStrength);
    fragColor = vec4(result, 1.0);
}
