#version 150

uniform mat4 InverseViewProjection;
uniform vec4 AtmosphereObserver;
uniform sampler2D EarthBaseColor;
uniform sampler2D EarthEndpointDepth;
uniform sampler2D EarthCloudColor;
uniform vec4 SurfaceHorizon;
uniform vec3 SurfaceFog;
uniform vec4 SurfaceSun;
uniform float Exposure;
in vec2 clipPosition;
out vec4 fragColor;

#moj_import <astraengine:celestial_display.glsl>
#moj_import <astraengine:earth_surface_horizon.glsl>

void main() {
    vec4 projected = InverseViewProjection * vec4(clipPosition, 1.0, 1.0);
    vec3 unnormalized = projected.xyz / projected.w;
    float projectiveLength = length(unnormalized);
    vec3 ray = unnormalized / projectiveLength;
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec4 base = texelFetch(EarthBaseColor, pixel, 0);
    float encoded = texelFetch(EarthEndpointDepth, pixel, 0).r;
    if ((isnan(encoded) || isinf(encoded)) || encoded <= 0.0 || encoded > 1.0) {
        // The capture source retained original inline clouds for this invalid endpoint.
        fragColor = base;
        return;
    }
    // One transport evaluation per current full-resolution endpoint. No reconstruction
    // rejection can repeat cloud/shadow/foreground-air integration in this composition pass.
    vec4 cloud = texelFetch(EarthCloudColor, pixel, 0);
    // Base already includes clear air. Cloud RGB contains its own foreground air once.
    // Alpha is the original bloom eligibility, not cloud opacity or scene coverage.
    vec3 color = base.rgb * cloud.a + cloud.rgb;
    color = earthSurfaceHorizonColor(color, ray, AtmosphereObserver, SurfaceHorizon, SurfaceFog, Exposure, SurfaceSun);
    fragColor = vec4(color, base.a);
}
