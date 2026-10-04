#version 150
uniform vec2 CloudWind;
uniform vec4 EarthWeatherCenter;
uniform vec3 EarthWeatherEast;
uniform vec3 EarthWeatherNorth;
uniform vec4 EarthWeatherFootprints;
uniform float EarthWeatherResolution;
out vec4 fragColor;
#moj_import <astraengine:celestial_display.glsl>
#moj_import <astraengine:earth_optics.glsl>
#moj_import <astraengine:cloud_density.glsl>
#moj_import <astraengine:earth_clouds.glsl>
void main() {
    float edge = EarthWeatherResolution + 2.0;
    ivec2 tile = ivec2(floor(gl_FragCoord.xy / edge));
    int layer = tile.x; // Two horizontal endpoint planes; no interpolation across broad nonlinear footprints.
    vec2 local = gl_FragCoord.xy - vec2(tile) * edge;
    vec2 q = ((local - vec2(1.0)) / EarthWeatherResolution * 2.0 - 1.0) * EarthWeatherCenter.w;
    vec3 n = normalize(EarthWeatherCenter.xyz + EarthWeatherEast * q.x + EarthWeatherNorth * q.y);
    float footprint = EarthWeatherFootprints[layer];
    float regional = cloudResolvedNoise(n * 7.0 + vec3(17, 3, 29), footprint * 7.0 / CloudPlanet.w);
    float broken = cloudResolvedNoise(n * 19.0 + vec3(41, 13, 7), footprint * 19.0 / CloudPlanet.w);
    fragColor = vec4(earthCloudSystemsDirect(n, regional, broken, footprint, vec3(1.0)), 1.0);
}
