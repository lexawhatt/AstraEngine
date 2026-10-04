// Optional caller-owned cache for fixed system coefficients only. No source, season, rain or wind is baked.
// Direction n already includes the caller's actual current wind; background/final activity remain direct.
#ifndef EARTH_WEATHER_EXTERNAL_SAMPLER
uniform sampler2D EarthWeatherSystems;
#endif
uniform int EarthWeatherReady;
uniform vec4 EarthWeatherCenter; // body-fixed unit center; positive gnomonic half extent
uniform vec3 EarthWeatherEast;
uniform vec3 EarthWeatherNorth;
uniform vec4 EarthWeatherFootprints; // x/y endpoint kilometers, z/w repeat the upper bound; no generated mips
uniform float EarthWeatherResolution; // interior texels per square layer, excluding one-texel gutters

vec3 earthCloudSystemCacheLayer(vec2 unit, int layer) {
    float edge = EarthWeatherResolution + 2.0;
    vec2 offset = vec2(float(layer), 0.0) * edge;
    vec2 pixel = offset + vec2(1.0) + unit * EarthWeatherResolution;
    return textureLod(EarthWeatherSystems, pixel / vec2(textureSize(EarthWeatherSystems, 0)), 0.0).rgb;
}

// Zero weight means the exact procedural field; no clamped patch edge is ever used as weather.
float earthCloudSystemCache(vec3 n, float footprintKm, out vec3 value) {
    value = vec3(0.0);
    if (EarthWeatherReady == 0 || EarthWeatherResolution < 2.0 || EarthWeatherCenter.w <= 0.0
            || abs(CloudPlanet.w - 6371.0) >= 0.01 || any(isnan(n)) || any(isinf(n))
            || isnan(footprintKm) || isinf(footprintKm) || footprintKm < EarthWeatherFootprints.x
            || footprintKm > EarthWeatherFootprints.y) { return 0.0; }
    float facing = dot(n, EarthWeatherCenter.xyz);
    if (facing <= 0.0) { return 0.0; }
    vec2 q = vec2(dot(n, EarthWeatherEast), dot(n, EarthWeatherNorth)) / (facing * EarthWeatherCenter.w);
    float edge = max(abs(q.x), abs(q.y));
    if (edge >= 1.0) { return 0.0; }
    // The filtered coverage function is strongly nonlinear at larger footprints. Its broad levels
    // cannot be linearly blended as if they were ordinary texture mips; keep those queries procedural.
    float a = EarthWeatherFootprints.x, b = EarthWeatherFootprints.y;
    float factor = clamp((footprintKm - a) / (b - a), 0.0, 1.0);
    vec2 unit = q * 0.5 + 0.5;
    value = mix(earthCloudSystemCacheLayer(unit, 0), earthCloudSystemCacheLayer(unit, 1), factor);
    if (any(isnan(value)) || any(isinf(value)) || any(lessThan(value, vec3(0.0)))) { return 0.0; }
    return 1.0 - smoothstep(0.88, 1.0, edge);
}
