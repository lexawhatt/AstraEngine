#version 150
uniform vec2 ProbePoint;
uniform vec4 ProbeColor;
in vec2 clipPosition;
out vec4 fragColor;
void main() {
    bool hit = all(equal(ivec2(gl_FragCoord.xy), ivec2(ProbePoint)));
    fragColor = vec4(hit ? ProbeColor.rgb : vec3(0.0), ProbeColor.a);
}
