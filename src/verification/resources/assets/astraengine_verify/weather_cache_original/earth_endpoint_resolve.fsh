#version 150

uniform mat4 InverseViewProjection;
uniform mat3 CloudSystemToBody;
uniform vec2 ScreenSize;
uniform int Detail;
uniform vec4 AtmosphereObserver;
uniform vec3 SunDirection;
uniform float SunRadius;
uniform vec2 CloudWind;
uniform sampler2D EarthBaseColor;
uniform vec4 SurfaceHorizon;
uniform vec3 SurfaceFog;
uniform vec4 SurfaceSun;
uniform float Exposure;
in vec2 clipPosition;
out vec4 fragColor;

#moj_import <astraengine:celestial_display.glsl>
#moj_import <astraengine:earth_optics.glsl>
#moj_import <astraengine:cloud_density.glsl>
#moj_import <astraengine:earth_clouds.glsl>
#moj_import <astraengine:earth_endpoint_transport.glsl>
#moj_import <astraengine:earth_endpoint_reconstruct.glsl>
#moj_import <astraengine:earth_surface_horizon.glsl>

void main() {
    // Keep derivatives outside the validity and reconstruction branches.
    vec4 projected = InverseViewProjection * vec4(clipPosition, 1.0, 1.0);
    vec3 unnormalized = projected.xyz / projected.w;
    float projectiveLength = length(unnormalized);
    vec3 ray = unnormalized / projectiveLength;
    float pixelAngle = max(max(length(dFdx(ray)), length(dFdy(ray))) * 0.65,
            1.0 / max(ScreenSize.x, ScreenSize.y) * 0.25);
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec4 base = texelFetch(EarthBaseColor, pixel, 0);
    float encoded = texelFetch(EarthEndpointDepth, pixel, 0).r;
    if (!earthEndpointFinite(encoded) || encoded <= 0.0 || encoded > 1.0) {
        // The capture source retained original inline clouds for this invalid endpoint.
        fragColor = base;
        return;
    }
    vec4 cloud;
    if (!earthEndpointLookup(gl_FragCoord.xy, ray, projectiveLength, encoded, cloud)) {
        cloud = earthEndpointTransport(ray, encoded, pixelAngle);
    }
    // Base already includes clear air. Cloud RGB contains its own foreground air once.
    // Alpha is the original bloom eligibility, not cloud opacity or scene coverage.
    vec3 color = base.rgb * cloud.a + cloud.rgb;
    color = earthSurfaceHorizonColor(color, ray, AtmosphereObserver, SurfaceHorizon, SurfaceFog, Exposure, SurfaceSun);
    fragColor = vec4(color, base.a);
}
