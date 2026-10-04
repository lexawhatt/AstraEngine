#version 150
#define EARTH_WEATHER_CACHE
uniform vec2 CloudWind;
uniform vec3 ProbePoint;
uniform float ProbeFootprint;
uniform int ProbeMode;
out vec4 fragColor;
#moj_import <astraengine:celestial_display.glsl>
#moj_import <astraengine:earth_optics.glsl>
#moj_import <astraengine:cloud_density.glsl>
#moj_import <astraengine:earth_clouds.glsl>
#moj_import <astraengine_verify:earth_weather_direct_reference.glsl>
void main() {
    // Diagnostic-only direct evaluation at the exact bake texel center, using the current program/atlas.
    if (ProbeMode == 5) {
        vec2 local = ProbePoint.xy + vec2(0.5);
        vec2 q = ((local - vec2(1.0)) / EarthWeatherResolution * 2.0 - 1.0) * EarthWeatherCenter.w;
        vec3 at = normalize(EarthWeatherCenter.xyz + EarthWeatherEast * q.x + EarthWeatherNorth * q.y);
        float regional = cloudResolvedNoise(at * 7.0 + vec3(17, 3, 29), ProbeFootprint * 7.0 / CloudPlanet.w);
        float broken = cloudResolvedNoise(at * 19.0 + vec3(41, 13, 7), ProbeFootprint * 19.0 / CloudPlanet.w);
        fragColor = vec4(earthCloudSystemsDirect(at, regional, broken, ProbeFootprint, vec3(1.0)), 1.0);
        return;
    }
    vec3 n = normalize(ProbePoint + vec3(CloudWind.x, 0, CloudWind.y) * 10.0);
    float regional = cloudResolvedNoise(n * 7.0 + vec3(17, 3, 29), ProbeFootprint * 7.0 / CloudPlanet.w);
    float broken = cloudResolvedNoise(n * 19.0 + vec3(41, 13, 7), ProbeFootprint * 19.0 / CloudPlanet.w);
    if (ProbeMode == 4) {
        float facing = dot(n, EarthWeatherCenter.xyz);
        vec2 q = vec2(dot(n, EarthWeatherEast), dot(n, EarthWeatherNorth)) / (facing * EarthWeatherCenter.w);
        vec2 samplePixel = vec2(0.5) + (q * 0.5 + 0.5) * EarthWeatherResolution;
        fragColor = vec4(floor(samplePixel), fract(samplePixel));
    } else if (ProbeMode == 0) {
        fragColor = vec4(earthCloudSystemsDirect(n, regional, broken, ProbeFootprint, vec3(1.0)), 1.0);
    } else if (ProbeMode == 1) {
        vec3 cached;
        float weight = earthCloudSystemCache(n, ProbeFootprint, cached);
        fragColor = vec4(cached, weight);
    } else if (ProbeMode == 3) {
        fragColor = vec4(earthCloudRegionReference(ProbePoint, ProbeFootprint, vec3(1.0)), 1.0);
    } else {
        fragColor = vec4(earthCloudRegion(ProbePoint, ProbeFootprint, vec3(1.0)), 1.0);
    }
}
