uniform sampler2D EarthCloudColor;
uniform sampler2D EarthCloudDepth;

// A half-resolution stencil can cross a cloud-shell tangent even when every endpoint is sky.
// There the original stratum topology and integer cell allocation are discontinuous. Also keep
// anchored samples on the actual full-resolution ray: analytic ray reconstruction can round to
// the other side of a tangent. Bound the entire stencil, not a fixed screen-space horizon band.
bool earthEndpointGrazingStencil(vec2 pixelCenter, vec3 ray) {
    ivec2 size = textureSize(EarthCloudDepth, 0);
    ivec2 first = ivec2(floor((pixelCenter - 0.5) * 0.5));
    ivec2 lower = clamp(first, ivec2(0), size - 1);
    ivec2 upper = clamp(first + ivec2(1), ivec2(0), size - 1);
    vec2 lowPixel = vec2(min(lower * 2, ivec2(ScreenSize) - 1)) + 0.5;
    // Include the original full-resolution derivative quad associated with each half sample.
    // At an odd viewport edge its helper ray can legitimately lie one pixel outside the viewport.
    vec2 highPixel = vec2(min(upper * 2, ivec2(ScreenSize) - 1)) + 1.5;
    vec3 center = normalize(earthEndpointBodyRay(ray));
    float chord = 0.0;
    for (int j = 0; j < 2; j++) {
        for (int i = 0; i < 2; i++) {
            vec2 at = vec2(i == 0 ? lowPixel.x : highPixel.x, j == 0 ? lowPixel.y : highPixel.y);
            float unused;
            vec3 corner = normalize(earthEndpointBodyRay(earthEndpointRay(at, unused)));
            chord = max(chord, length(corner - center));
        }
    }
    // Positive homogeneous camera rays inside this rectangle lie inside its corner cone.
    // Use chord length rather than acos/dot near one; expand for float rotation/normalization.
    chord = min(2.0, chord + 0.00000381471182);
    if (!earthEndpointFinite(chord) || chord >= 1.41421356) { return true; }
    float coneCosine = 1.0 - 0.5 * chord * chord;
    float coneSine = chord * sqrt(max(0.0, 1.0 - 0.25 * chord * chord));
    float observerRadius = length(CloudPlanet.xyz);
    float forward = clamp(-dot(CloudPlanet.xyz / observerRadius, center), -1.0, 1.0);
    float radialSine = sqrt(max(0.0, 1.0 - forward * forward));
    if (forward + coneSine <= 0.0) { return false; }
    float minimumCosine = clamp(forward * coneCosine - radialSine * coneSine, 0.0, 1.0);
    float maximumCosine = clamp(forward * coneCosine + radialSine * coneSine, 0.0, 1.0);
    if (forward >= 0.0 && radialSine <= coneSine) { maximumCosine = 1.0; }
    float minimumRadius = observerRadius * sqrt(max(0.0, 1.0 - maximumCosine * maximumCosine));
    float maximumRadius = observerRadius * sqrt(max(0.0, 1.0 - minimumCosine * minimumCosine));
    float errorKm = 0.00000381471182 * (observerRadius + CloudPlanet.w + maximumRadius);
    return maximumRadius + errorKm >= CloudPlanet.w
            && minimumRadius - errorKm <= CloudPlanet.w + CloudLayer.y;
}

// Reciprocal unnormalized-ray parameter is affine in screen space for a plane.
// This accepts a locally planar actual endpoint, not an arbitrary fixed distance band.
// Curvature, thin edited structures and class boundaries retain full-pixel transport.
bool earthEndpointLookup(vec2 pixelCenter, vec3 ray, float projectiveLength, float encoded, out vec4 value) {
    value = vec4(0, 0, 0, 1);
    if (earthEndpointGrazingStencil(pixelCenter, ray)) { return false; }
    bool hit = encoded < 1.0;
    vec2 position = (pixelCenter - 0.5) * 0.5;
    ivec2 first = ivec2(floor(position));
    vec2 fraction = fract(position);
    ivec2 size = textureSize(EarthCloudDepth, 0);
    vec4 sum = vec4(0.0);
    float reciprocalParameter = 0.0;
    vec4 minimumValue = vec4(1e30), maximumValue = vec4(-1e30);
    for (int j = 0; j < 2; j++) {
        for (int i = 0; i < 2; i++) {
            float weight = (i == 0 ? 1.0 - fraction.x : fraction.x)
                    * (j == 0 ? 1.0 - fraction.y : fraction.y);
            ivec2 at = clamp(first + ivec2(i, j), ivec2(0), size - 1);
            float neighborDepth = texelFetch(EarthCloudDepth, at, 0).r;
            if (!earthEndpointFinite(neighborDepth) || neighborDepth <= 0.0 || neighborDepth > 1.0
                    || (neighborDepth < 1.0) != hit) { return false; }
            if (hit) {
                vec2 neighborPixel = vec2(min(at * 2, ivec2(ScreenSize) - 1)) + 0.5;
                float neighborLength;
                earthEndpointRay(neighborPixel, neighborLength);
                reciprocalParameter += weight * neighborLength / earthEndpointDistance(neighborDepth);
            }
            vec4 sampleValue = texelFetch(EarthCloudColor, at, 0);
            if (any(isnan(sampleValue)) || any(isinf(sampleValue))
                    || sampleValue.a < 0.0 || sampleValue.a > 1.0) { return false; }
            // Include zero-weight neighbors too: a half anchor can itself lie next to a
            // rapidly changing cloud edge, where independent float ray construction is sensitive.
            minimumValue = min(minimumValue, sampleValue);
            maximumValue = max(maximumValue, sampleValue);
            sum += weight * sampleValue;
        }
    }
    if (hit) {
        float actual = earthEndpointDistance(encoded);
        float predicted = projectiveLength / reciprocalParameter;
        // gamma(64) covers positive weighted sums, projection and endpoint encode/decode.
        // This is an arithmetic allowance, not a world-space tolerance for hiding real peaks.
        float errorKm = 0.00000381471182 * (abs(actual) + abs(predicted));
        if (!earthEndpointFinite(predicted) || predicted <= 0.0
                || abs(predicted - actual) > max(0.000001, errorKm)) { return false; }
    }
    vec4 variation = maximumValue - minimumValue;
    float minimumScale = max(0.05, max(minimumValue.r, max(minimumValue.g, minimumValue.b)));
    // This is a bounded reconstruction admission rule, not proof of a band-limited weather field.
    // Reserve half the tested output allowance for unresolved curvature and float evaluation.
    // Sharp radiance/transmission changes retain the original full-pixel transport.
    if (max(variation.r, max(variation.g, variation.b)) > 0.015 * minimumScale
            || variation.a > 0.0025) { return false; }
    if (all(equal(maximumValue.rgb, vec3(0.0))) && minimumValue.a == 1.0) {
        // Four empty samples cannot rule out a thin cloud between them. Only the same geometric
        // support test used by original transport can prove this exact full-pixel ray empty.
        float limitKm = hit ? earthEndpointDistance(encoded)
                : length(CloudPlanet.xyz) + CloudPlanet.w + CloudLayer.y;
        vec2 range = earthCloudViewRange(CloudPlanet.xyz, earthEndpointBodyRay(ray), limitKm);
        if (range.y > range.x) { return false; }
    }
    value = sum;
    return true;
}
