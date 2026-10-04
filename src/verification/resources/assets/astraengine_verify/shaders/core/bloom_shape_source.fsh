#version 150
uniform vec2 ProbePoint;
in vec2 clipPosition;
out vec4 fragColor;
#moj_import <astraengine:stellar_radiance.glsl>
void main() {
    float disk = 1.0 - smoothstep(6.0, 7.0, length(gl_FragCoord.xy - ProbePoint));
    fragColor = vec4(vec3(STELLAR_SOLAR_RADIANCE * disk), 1.0);
}
