#version 150

uniform mat4 InverseViewProjection;
uniform mat3 CloudSystemToBody;
uniform vec2 ScreenSize;
uniform vec2 OrbitalScenePixels;
#define ASTRA_ORBITAL_PIXELS (OrbitalScenePixels.x > 0.0 ? OrbitalScenePixels : ScreenSize)
uniform int Detail;
uniform vec4 AtmosphereObserver;
uniform vec3 SunDirection;
uniform float SunRadius;
uniform vec2 CloudWind;
in vec2 clipPosition;
out vec4 fragColor;

#moj_import <astraengine:celestial_display.glsl>
#moj_import <astraengine:earth_optics.glsl>
#moj_import <astraengine:cloud_density.glsl>
#define ASTRA_ORBITAL_CLOUD_DETAIL
#moj_import <astraengine:earth_clouds.glsl>
#moj_import <astraengine:earth_endpoint_transport.glsl>

void main() {
    // Match the original full-pixel resolver's interpolation and derivative order.
    // Derivatives remain outside endpoint validity branches, including sky/terrain edges.
    vec4 projected = InverseViewProjection * vec4(clipPosition, 1.0, 1.0);
    vec3 unnormalized = projected.xyz / projected.w;
    float projectiveLength = length(unnormalized);
    vec3 ray = unnormalized / projectiveLength;
    float pixelAngle = max(max(length(dFdx(ray)), length(dFdy(ray))) * 0.65,
            1.0 / max(ASTRA_ORBITAL_PIXELS.x, ASTRA_ORBITAL_PIXELS.y) * 0.25);
    ivec2 fullPixel = ivec2(gl_FragCoord.xy);
    float encoded = texelFetch(EarthEndpointDepth, fullPixel, 0).r;
    gl_FragDepth = 0.0;
    fragColor = vec4(0, 0, 0, 1);
    if (!earthEndpointFinite(encoded) || encoded <= 0.0 || encoded > 1.0) { return; }
    gl_FragDepth = encoded;
    fragColor = earthEndpointTransport(ray, encoded, pixelAngle);
}
