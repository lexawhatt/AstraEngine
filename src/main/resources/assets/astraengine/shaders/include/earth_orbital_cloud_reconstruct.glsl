#ifndef ASTRA_ORBITAL_PIXELS
#define ASTRA_ORBITAL_PIXELS ScreenSize
#endif
// Canonical Earth borrows the two otherwise unused legacy height-tile units.
// The color contains premultiplied cloud radiance including its own foreground air, and transmittance.
uniform int OrbitalCloudReady;

bool earthOrbitalCloudLookup(vec3 cloudRay, float actualDistanceKm, float pixelAngle, out vec4 value) {
    value = vec4(0, 0, 0, 1);
    if (OrbitalCloudReady == 0 || LensIndex >= 0 || length(CloudPlanet.xyz) - CloudPlanet.w <= 24.0
            || any(isnan(cloudRay)) || any(isinf(cloudRay))
            || isnan(actualDistanceKm) || isinf(actualDistanceKm)) { return false; }
    vec2 nominal = earthCloudSphere(CloudPlanet.xyz, cloudRay, CloudPlanet.w);
    bool hit = nominal.x > 0.0 && nominal.y > nominal.x;
    if (hit != (actualDistanceKm > 0.0)) { return false; }
    if (hit) {
        float altitude = length(CloudPlanet.xyz + cloudRay * actualDistanceKm) - CloudPlanet.w;
        // gamma(32), u=2^-24: cover float origin/direction conversion, ray-point multiply/add,
        // length and radius subtraction. The guard grows with the actual coordinate magnitudes;
        // a distant observer must not turn cancellation into an apparently below-cloud mountain.
        float altitudeError = 0.0000019073523
                * (length(CloudPlanet.xyz) + abs(actualDistanceKm) + CloudPlanet.w);
        if (altitudeError >= 0.85 || altitude + max(0.01, altitudeError) >= 0.85
                || isnan(altitude) || isinf(altitude)) { return false; }
    }
    ivec2 size = textureSize(EarthHeightTile1, 0);
    vec2 position = gl_FragCoord.xy / ASTRA_ORBITAL_PIXELS * vec2(size) - 0.5;
    ivec2 first = ivec2(floor(position));
    vec2 fraction = fract(position);
    vec4 sum = vec4(0.0);
    for (int j = 0; j < 2; j++) {
        for (int i = 0; i < 2; i++) {
            float weight = (i == 0 ? 1.0 - fraction.x : fraction.x)
                    * (j == 0 ? 1.0 - fraction.y : fraction.y);
            if (weight <= 0.0) { continue; }
            ivec2 at = clamp(first + ivec2(i, j), ivec2(0), size - 1);
            float endpoint = texelFetch(EarthHeightTile2, at, 0).r;
            if (isnan(endpoint) || isinf(endpoint) || endpoint < 0.0 || endpoint > 1.0
                    || (endpoint < 1.0) != hit) { return false; }
            if (hit) {
                float distance = CloudPlanet.w * endpoint / max(1e-7, 1.0 - endpoint);
                float facing = abs(dot(normalize(CloudPlanet.xyz + cloudRay * nominal.x), cloudRay));
                float tolerance = max(0.5, nominal.x * pixelAngle * 16.0 / max(0.01, facing));
                if (distance <= 0.0 || abs(distance - nominal.x) > tolerance) { return false; }
            }
            vec4 sampleValue = texelFetch(EarthHeightTile1, at, 0);
            if (any(isnan(sampleValue)) || any(isinf(sampleValue)) || sampleValue.a < 0.0
                    || sampleValue.a > 1.0) { return false; }
            sum += sampleValue * weight;
        }
    }
    value = sum;
    return true;
}
