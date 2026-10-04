#version 150

uniform mat4 InverseViewProjection;
uniform mat3 CloudSystemToBody;
uniform vec2 ScreenSize;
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
#moj_import <astraengine:earth_clouds.glsl>
#moj_import <astraengine:earth_endpoint_transport.glsl>

void main() {
    ivec2 fullPixel = min(ivec2(gl_FragCoord.xy) * 2, ivec2(ScreenSize) - 1);
    float encoded = texelFetch(EarthEndpointDepth, fullPixel, 0).r;
    gl_FragDepth = 0.0;
    fragColor = vec4(0, 0, 0, 1);
    if (!earthEndpointFinite(encoded) || encoded <= 0.0 || encoded > 1.0) { return; }
    vec2 center = vec2(fullPixel) + 0.5;
    float unused;
    vec3 ray = earthEndpointRay(center, unused);
    gl_FragDepth = encoded;
    fragColor = earthEndpointTransport(ray, encoded, earthEndpointPixelAngle(center));
}
