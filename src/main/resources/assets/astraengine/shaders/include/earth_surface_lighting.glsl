// Isotropic dielectric water, independent of pigment and geographic classification.
// Beckmann slope variance is a fixed material parameter, not an authoritative wind measurement.
const float EARTH_WATER_INDEX = 1.34;
const float EARTH_WATER_SLOPE_VARIANCE = 0.04;
const float EARTH_WATER_PI = 3.141592653589793;

float earthWaterFresnel(float viewHalfCosine) {
    float c = clamp(viewHalfCosine, 0.0, 1.0);
    float transmitted = sqrt(max(0.0, 1.0 - (1.0 - c * c) / (EARTH_WATER_INDEX * EARTH_WATER_INDEX)));
    float perpendicular = (c - EARTH_WATER_INDEX * transmitted) / (c + EARTH_WATER_INDEX * transmitted);
    float parallel = (EARTH_WATER_INDEX * c - transmitted) / (EARTH_WATER_INDEX * c + transmitted);
    return 0.5 * (perpendicular * perpendicular + parallel * parallel);
}

// Walter et al. 2007, Smith-Beckmann G1 approximation, relative error below 0.35%.
// Evaluate G1/cos directly so the finite grazing limit does not become 0/0.
float earthWaterSmithRatio(float cosine, float variance) {
    if (cosine <= 0.0) { return 0.0; }
    float tangentScale = sqrt(variance * max(0.0, 1.0 - cosine * cosine));
    if (tangentScale <= 0.0) { return 1.0; }
    float a = cosine / tangentScale;
    if (a >= 1.6) { return 1.0 / cosine; }
    return (3.535 + 2.181 * a) / (tangentScale * (1.0 + 2.276 * a + 2.577 * a * a));
}

float earthWaterDistribution(float normalHalfCosine, float variance) {
    if (normalHalfCosine <= 0.0) { return 0.0; }
    // Below this cosine the exponential has already underflowed for the bounded variances here.
    float squared = max(1e-8, normalHalfCosine * normalHalfCosine);
    return exp((squared - 1.0) / (variance * squared))
            / (EARTH_WATER_PI * variance * squared * squared);
}

// Incoming/outgoing directions point away from the surface and are normalized by the caller.
// Returned BRDF is inverse steradians: the caller still supplies E, NoL, solar T and cloud shadow.
float earthWaterPointBrdf(vec3 normal, vec3 view, vec3 light) {
    float noV = dot(normal, view), noL = dot(normal, light);
    if (noV <= 0.0 || noL <= 0.0) { return 0.0; }
    vec3 sum = view + light;
    float sumSquared = dot(sum, sum);
    if (sumSquared <= 0.0) { return 0.0; }
    vec3 halfVector = sum * inversesqrt(sumSquared);
    float noH = max(0.0, dot(normal, halfVector));
    // For unit V/L, V.H = L.H = 0.5*length(V+L). The symmetric form avoids
    // cancellation in dot(V,H) for opposed grazing directions and preserves reciprocity.
    float voH = clamp(0.5 * sqrt(sumSquared), 0.0, 1.0);
    float variance = EARTH_WATER_SLOPE_VARIANCE;
    return 0.25 * earthWaterFresnel(voH) * earthWaterDistribution(noH, variance)
            * earthWaterSmithRatio(noL, variance) * earthWaterSmithRatio(noV, variance);
}

// The existing sky tile is irradiance on a radial surface. Under an isotropic upper sky,
// the correct projected visibility for a tilted normal is (1+n.up)/2: vertical faces receive half.
// This is an explicitly isotropic tilt approximation, not a replacement for the LUT's spectral source.
float earthSkyHemisphereFraction(vec3 surfaceNormal, vec3 planetUp) {
    return 0.5 * (1.0 + clamp(dot(surfaceNormal, planetUp), -1.0, 1.0));
}
