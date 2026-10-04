#version 150
uniform float PixelAngle;
uniform float AngularExtent;
uniform float Irradiance;
uniform vec2 PointOffset;
in vec2 clipPosition;
out vec4 fragColor;
#moj_import <astraengine:stellar_radiance.glsl>
void main() {
    vec2 offset = clipPosition * AngularExtent * 0.5 - PointOffset;
    float radiance = stellarPointRadiance(Irradiance, dot(offset, offset), max(0.00004, PixelAngle * 1.5));
    fragColor = vec4(vec3(radiance), 1.0);
}
