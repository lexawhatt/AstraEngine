#version 150
uniform vec3 LightColor;
uniform vec3 HazeColor;
uniform float EyeAltitude;
uniform float AtmosphereDensity;
uniform float Flash;
uniform float NearCoverage;
uniform vec2 CoverageOffset;
uniform vec4 CoverageRowsLow;
uniform vec4 CoverageRowsHigh;
uniform float HostFarPlane;
uniform vec2 BandAltitude;
uniform vec2 CloudWind;
uniform sampler2D ExposureState;
uniform int AutoExposure;
uniform float Exposure;
in vec3 localPosition;
in vec3 localNormal;
in vec3 materialColor;
in float liquidWater;
in vec2 materialPosition;
out vec4 fragColor;
#moj_import <astraengine:cloud_density.glsl>
#moj_import <astraengine:earth_optics.glsl>
#moj_import <astraengine:earth_clouds.glsl>
#moj_import <astraengine:earth_surface_lighting.glsl>
#moj_import <astraengine:celestial_display.glsl>
float materialHash(ivec2 p) {
    uvec2 cell = uvec2(p) & uvec2(255u);
    uint value = cell.x * 1664525u ^ cell.y * 1013904223u;
    value ^= value >> 16u; value *= 2246822519u; value ^= value >> 13u;
    return float(value & 65535u) / 65535.0;
}
float materialNoise(vec2 p) {
    ivec2 cell = ivec2(floor(p));
    vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(materialHash(cell), materialHash(cell + ivec2(1, 0)), f.x),
               mix(materialHash(cell + ivec2(0, 1)), materialHash(cell + ivec2(1, 1)), f.x), f.y);
}
void main() {
    float surfaceAltitude = localPosition.y + EyeAltitude;
    // The host cannot cover terrain beyond its far plane even directly below the camera.
    // Water also needs a background beneath the host's translucent surface.
    if (liquidWater < 0.5 && length(localPosition) < HostFarPlane * 0.9
            && max(abs(localPosition.x), abs(localPosition.z)) < NearCoverage
            && surfaceAltitude > BandAltitude.x && surfaceAltitude <= BandAltitude.y) {
        ivec2 chunk = ivec2(floor((localPosition.xz + CoverageOffset) / 16.0));
        if (all(greaterThanEqual(chunk, ivec2(0))) && all(lessThan(chunk, ivec2(7)))) {
            int row = int(chunk.y < 4 ? CoverageRowsLow[chunk.y] : CoverageRowsHigh[chunk.y - 4]);
            if ((row & (1 << chunk.x)) != 0) { discard; }
        }
    }
    vec3 normal = normalize(localNormal);
    // The native block renderer shades an upward face at full skylight. Match its face weights
    // so a flat beach does not suddenly become dark where the voxel view ends.
    float hostShade = normal.x * normal.x * 0.6 + normal.z * normal.z * 0.8
                    + normal.y * normal.y * (normal.y >= 0.0 ? 1.0 : 0.5);
    float pixelMeters = max(length(dFdx(materialPosition)), length(dFdy(materialPosition)));
    float broad = (materialNoise(materialPosition / 128.0) - 0.5) * (1.0 - smoothstep(64.0, 384.0, pixelMeters));
    float fine = (materialNoise(materialPosition / 16.0) - 0.5) * (1.0 - smoothstep(8.0, 48.0, pixelMeters));
    float land = 1.0 - clamp(liquidWater, 0.0, 1.0);
    float snow = smoothstep(0.65, 0.82, min(materialColor.r, min(materialColor.g, materialColor.b)));
    vec3 albedo = materialColor * (1.0 + land * (1.0 - snow * 0.8) * (broad * 0.25 + fine * 0.12));
    float cloudShadow = 1.0;
    if (CloudPlanet.w > 0.0) {
        vec3 bodyPointKm = CloudPlanet.xyz + CloudLocalToBody * (localPosition * 0.001);
        cloudShadow = earthCloudShadowFiltered(bodyPointKm, EarthCloudSun, 6,
                max(length(dFdx(bodyPointKm)), length(dFdy(bodyPointKm))));
    }
    // Only owned geographic sunlight is shadowed. Host block emission is never post-darkened.
    vec3 color = albedo * LightColor * hostShade * (0.22 + 0.78 * cloudShadow);
    // A smooth water surface reflects the sky most strongly at grazing angles. Keep illumination tied
    // to the same stellar light as land; this is neither emissive water nor a second exposure clock.
    float fresnel = pow(1.0 - clamp(dot(normal, normalize(-localPosition)), 0.0, 1.0), 5.0);
    color = mix(color, mix(color, HazeColor * 0.8, 0.04 + fresnel * 0.15), 1.0 - land);
    float distance = length(localPosition);
    if (CloudPlanet.w > 0.0) {
        // Only nearby voxel joins retain the host's cardinal-face display lighting. Beyond
        // its actual far-plane neighborhood, owned Earth terrain consumes the same linear
        // source and reflectance as the orbital surface and cloud transport.
        vec3 bodyPointKm = CloudPlanet.xyz + CloudLocalToBody * (localPosition * 0.001);
        vec3 bodyNormal = normalize(CloudLocalToBody * normal);
        vec3 bodyUp = normalize(bodyPointKm);
        vec3 bodyView = normalize(CloudLocalToBody * (-localPosition));
        vec3 direct = earthSunTransmission(bodyPointKm, CloudPlanet.w, EarthCloudSun, 0.00465);
        vec3 sky = earthDiffuseSkyIrradiance(bodyPointKm, CloudPlanet.w, EarthCloudSun);
        float incident = earthIncidentIrradiance(EarthCloudParams.w);
        float cosine = max(0.0, dot(bodyNormal, EarthCloudSun));
        vec3 radiance = earthMaterialResponse(albedo) * (incident / EARTH_PI)
                * (direct * cosine * cloudShadow + sky * earthSkyHemisphereFraction(bodyNormal, bodyUp));
        float reflected = earthWaterPointBrdf(bodyUp, bodyView, EarthCloudSun)
                * max(0.0, dot(bodyUp, EarthCloudSun));
        radiance += direct * incident * reflected * (1.0 - land) * cloudShadow;
        float gain = AutoExposure != 0 ? exp2(texture(ExposureState, vec2(0.5)).r) : 1.0;
        vec3 ownedDisplay = celestialDisplay(radiance, Exposure * gain);
        float ownedWeight = smoothstep(max(1.0, HostFarPlane * 0.9),
                max(2.0, HostFarPlane * 1.8), distance);
        color = mix(color, ownedDisplay, ownedWeight);
        // The shared incident source already contains the diagnostic flash. Do not add it twice.
    } else { color += materialColor * Flash * 0.25; }
    // Retained host-compatible display haze is an explicit remaining approximation, not a
    // finite-air radiance solution. It must be qualified separately from the linear material.
    float haze = 1.0 - exp(-distance * AtmosphereDensity / 22000.0);
    fragColor = vec4(mix(color, HazeColor, haze), 1.0);
}
