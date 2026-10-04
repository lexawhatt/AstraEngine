#version 150
uniform vec2 FrameSize;
in vec2 clipPosition;
out vec4 fragColor;
#moj_import <astraengine:stellar_radiance.glsl>
void main() {
    vec2 uv = clipPosition * 0.5 + 0.5;
    vec2 center = vec2(FrameSize.x * 0.5, FrameSize.y * 0.61);
    float disk = 1.0 - smoothstep(6.0, 7.0, length(gl_FragCoord.xy - center));
    // Controlled calibration workload only:13px solar disc and a broad gray lower field.
    vec3 scene = vec3(0.18) * (1.0 - smoothstep(0.43, 0.48, uv.y));
    fragColor = vec4(mix(scene, vec3(STELLAR_SOLAR_RADIANCE), disk), 1.0);
}
