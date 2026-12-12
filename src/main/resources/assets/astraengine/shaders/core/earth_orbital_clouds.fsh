#version 150

uniform mat4 InverseViewProjection;
uniform mat3 CloudSystemToBody;
uniform vec2 ScreenSize;
uniform vec2 OrbitalScenePixels;
#define ASTRA_ORBITAL_PIXELS (OrbitalScenePixels.x > 0.0 ? OrbitalScenePixels : ScreenSize)
uniform vec2 TransportSize;
uniform int Detail;
uniform int CloudForegroundAir;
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

void main() {
    vec4 reconstructed = InverseViewProjection * vec4(clipPosition, 1.0, 1.0);
    vec3 ray = normalize(reconstructed.xyz / reconstructed.w);
    // Keep the retained direct path's field footprint. Spatial reconstruction filters the fewer view rays;
    // changing the density footprint as well would change the medium at fallback boundaries.
    float pixelAngle = max(length(dFdx(ray)) * TransportSize.x / ASTRA_ORBITAL_PIXELS.x,
                           length(dFdy(ray)) * TransportSize.y / ASTRA_ORBITAL_PIXELS.y) * 0.65;
    pixelAngle = max(pixelAngle, 1.0 / max(ASTRA_ORBITAL_PIXELS.x, ASTRA_ORBITAL_PIXELS.y) * 0.25);
    vec3 cloudRay = CloudSystemToBody * ray;
    vec2 ground = earthCloudSphere(CloudPlanet.xyz, cloudRay, CloudPlanet.w);
    bool hit = ground.x > 0.0 && ground.y > ground.x;
    float limitKm = hit ? ground.x : length(CloudPlanet.xyz) + CloudPlanet.w + CloudLayer.y;
    // One is an explicit miss sentinel; finite positive hits map strictly below one.
    gl_FragDepth = hit ? ground.x / (ground.x + CloudPlanet.w) : 1.0;
    float cloudDistance;
    vec4 value = earthCloudTransport(CloudPlanet.xyz, cloudRay, limitKm, pixelAngle,
            Detail >= 6 ? 48 : Detail >= 5 ? 32 : Detail >= 4 ? 24 : 16, cloudDistance);
    // The retained direct compositor rejects these negligible/invalid-interface contributions.
    // Preserve that identity before the result is quantized into the owned attachment.
    if (value.a >= 0.99999 || (CloudForegroundAir != 0 && cloudDistance <= 0.0)) {
        fragColor = vec4(0, 0, 0, 1);
        return;
    }
    if (CloudForegroundAir != 0 && value.a < 0.99999 && cloudDistance > 0.0) {
        vec3 airTransmission;
        vec3 airScattering = earthAirScattering(AtmosphereObserver.xyz, ray, AtmosphereObserver.w,
                SunDirection, EarthCloudParams.w, SunRadius, cloudDistance,
                Detail >= 5 ? 16 : Detail >= 4 ? 12 : 8, airTransmission);
        value.rgb = value.rgb * airTransmission + airScattering * (1.0 - value.a);
    }
    fragColor = value;
}
