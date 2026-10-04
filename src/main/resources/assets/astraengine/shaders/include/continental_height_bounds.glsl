// Conservative acceleration over the original sample lattice; absent metadata retains the full march.
// Mip zero keeps its original climate/height texels; mip1+ RG contain conservative physical-meter extrema.
uniform int ContinentalBoundsReady;
uniform int OrbitalHeightBoundsReady;
uniform vec2 OrbitalHeightBounds[12];
const float CONTINENTAL_BOUND_EPS = 0.000003814697265625; // 64 binary32 unit roundoffs, not a world-space epsilon.

vec2 continentalWholeBounds(sampler2D source) {
    ivec2 size = textureSize(source, 0);
    int level = int(floor(log2(float(max(size.x, size.y)))));
    return texelFetch(source, ivec2(0), level).rg;
}

vec2 continentalBoundsRectangle(sampler2D source, vec4 vertexRectangle) {
    ivec2 size = textureSize(source, 0);
    // Include endpoint-adjacent bilinear cells and two cells of angular/coordinate rounding margin.
    // The finite ray enclosure below and independent GPU sample oracle cover projection rounding.
    ivec2 lo = clamp(ivec2(floor(vertexRectangle.xy)) - ivec2(2), ivec2(0), size - ivec2(2));
    ivec2 hi = clamp(ivec2(floor(vertexRectangle.zw)) + ivec2(2), ivec2(0), size - ivec2(2));
    int span = max(hi.x - lo.x + 1, hi.y - lo.y + 1);
    int level = max(1, int(ceil(log2(float(max(1, span))))));
    level = min(level, int(floor(log2(float(max(size.x, size.y))))));
    ivec2 first = lo >> level, last = hi >> level;
    vec2 bounds = texelFetch(source, first, level).rg;
    for (int y = 0; y < 2; y++) {
        for (int x = 0; x < 2; x++) {
            ivec2 cell = min(first + ivec2(x, y), last);
            vec2 value = texelFetch(source, cell, level).rg;
            bounds = vec2(min(bounds.x, value.x), max(bounds.y, value.y));
        }
    }
    return bounds;
}

vec2 continentalBoundsUnion(vec2 a, vec2 b) { return vec2(min(a.x, b.x), max(a.y, b.y)); }

vec2 continentalRatioBounds(vec2 numerator, vec2 positiveDenominator) {
    vec4 ratios = vec4(numerator.x / positiveDenominator.x, numerator.x / positiveDenominator.y,
                       numerator.y / positiveDenominator.x, numerator.y / positiveDenominator.y);
    return vec2(min(min(ratios.x, ratios.y), min(ratios.z, ratios.w)),
                max(max(ratios.x, ratios.y), max(ratios.z, ratios.w)));
}

vec2 continentalDotBounds(vec3 lo, vec3 hi, vec3 axis) {
    vec3 a = lo * axis, b = hi * axis;
    float padding = CONTINENTAL_BOUND_EPS * dot(max(abs(a), abs(b)), vec3(1));
    return vec2(dot(min(a, b), vec3(1)) - padding, dot(max(a, b), vec3(1)) + padding);
}

vec2 continentalGlobeBounds(vec3 lo, vec3 hi) {
    vec3 minimumMagnitude = max(vec3(0), max(lo, -hi));
    vec3 maximumMagnitude = max(abs(lo), abs(hi));
    float minimumRadius = length(minimumMagnitude) * (1.0 - CONTINENTAL_BOUND_EPS);
    float maximumRadius = length(maximumMagnitude) * (1.0 + CONTINENTAL_BOUND_EPS);
    if (minimumRadius <= 1.0) { return continentalWholeBounds(ContinentalGlobe); }
    vec2 latitudeCosine = continentalRatioBounds(vec2(lo.y, hi.y), vec2(minimumRadius, maximumRadius));
    latitudeCosine += vec2(-CONTINENTAL_BOUND_EPS, CONTINENTAL_BOUND_EPS);
    vec2 latitude = asin(clamp(latitudeCosine, vec2(-1), vec2(1))) / PI + 0.5;
    ivec2 size = textureSize(ContinentalGlobe, 0);
    if (lo.x <= 0.0 && hi.x >= 0.0 && lo.z <= 0.0 && hi.z >= 0.0) {
        // The error-enclosed projection can touch/cross a pole: all longitudes are eligible.
        return continentalBoundsRectangle(ContinentalGlobe,
                vec4(0, latitude.x * float(size.y - 1), float(size.x - 1), latitude.y * float(size.y - 1)));
    }
    vec2 center = vec2((lo.x + hi.x) * 0.5, -(lo.z + hi.z) * 0.5);
    float angle = atan(center.y, center.x);
    float lowAngle = PI, highAngle = -PI;
    for (int z = 0; z < 2; z++) {
        for (int x = 0; x < 2; x++) {
            vec2 corner = vec2(x == 0 ? lo.x : hi.x, z == 0 ? -lo.z : -hi.z);
            float delta = atan(center.x * corner.y - center.y * corner.x, dot(center, corner));
            lowAngle = min(lowAngle, delta); highAngle = max(highAngle, delta);
        }
    }
    vec2 longitude = (vec2(lowAngle, highAngle) + angle) / (2.0 * PI) + 0.5;
    longitude += vec2(-CONTINENTAL_BOUND_EPS, CONTINENTAL_BOUND_EPS);
    vec2 cells = vec2(size - 1);
    if (longitude.y - longitude.x >= 1.0) {
        return continentalBoundsRectangle(ContinentalGlobe, vec4(0, latitude.x * cells.y, cells.x, latitude.y * cells.y));
    }
    if (longitude.x < 0.0) {
        return continentalBoundsUnion(
                continentalBoundsRectangle(ContinentalGlobe, vec4(0, latitude.x * cells.y, longitude.y * cells.x, latitude.y * cells.y)),
                continentalBoundsRectangle(ContinentalGlobe, vec4((longitude.x + 1.0) * cells.x, latitude.x * cells.y, cells.x, latitude.y * cells.y)));
    }
    if (longitude.y > 1.0) {
        return continentalBoundsUnion(
                continentalBoundsRectangle(ContinentalGlobe, vec4(longitude.x * cells.x, latitude.x * cells.y, cells.x, latitude.y * cells.y)),
                continentalBoundsRectangle(ContinentalGlobe, vec4(0, latitude.x * cells.y, (longitude.y - 1.0) * cells.x, latitude.y * cells.y)));
    }
    return continentalBoundsRectangle(ContinentalGlobe,
            vec4(longitude.x * cells.x, latitude.x * cells.y, longitude.y * cells.x, latitude.y * cells.y));
}

vec2 continentalTileBounds(sampler2D data, vec4 meters, float spacing) {
    vec2 size = vec2(textureSize(data, 0));
    vec2 low = continentalUv(meters.xy, spacing) * size - 0.5;
    vec2 high = continentalUv(meters.zw, spacing) * size - 0.5;
    return continentalBoundsRectangle(data, vec4(low, high));
}

bool continentalIntervalBounds(vec3 origin, vec3 ray, float start, float finish, out vec2 result) {
    result = vec2(0);
    if (ContinentalReady == 0 || ContinentalBoundsReady == 0) { return false; }
    float travel = max(abs(start), abs(finish));
    vec3 padding = (abs(origin) + abs(ray) * travel) * CONTINENTAL_BOUND_EPS;
    vec3 a = origin + ray * start, b = origin + ray * finish;
    vec3 lo = min(a, b) - padding, hi = max(a, b) + padding;
    if (any(isnan(lo)) || any(isinf(lo)) || any(isnan(hi)) || any(isinf(hi))) { return false; }
    vec2 forward = continentalDotBounds(lo, hi, ContinentalUp);
    if (ContinentalTilesReady == 0 || forward.y <= 0.0) {
        result = continentalGlobeBounds(lo, hi); return true;
    }
    if (forward.x <= 0.0) {
        // A horizon crossing can select either side. Whole-map union is safe and bounded, if loose.
        result = continentalWholeBounds(ContinentalGlobe);
        result = continentalBoundsUnion(result, continentalWholeBounds(ContinentalTile0));
        result = continentalBoundsUnion(result, continentalWholeBounds(ContinentalTile1));
        result = continentalBoundsUnion(result, continentalWholeBounds(ContinentalTile2));
        result = continentalBoundsUnion(result, continentalWholeBounds(ContinentalTile3));
        return true;
    }
    vec2 x = continentalRatioBounds(continentalDotBounds(lo, hi, ContinentalEast), forward) * 6371000.0;
    vec2 z = continentalRatioBounds(continentalDotBounds(lo, hi, ContinentalSouth), forward) * 6371000.0;
    float xPadding = CONTINENTAL_BOUND_EPS * max(abs(x.x), abs(x.y));
    float zPadding = CONTINENTAL_BOUND_EPS * max(abs(z.x), abs(z.y));
    x += vec2(-xPadding, xPadding); z += vec2(-zPadding, zPadding);
    if (any(isnan(x)) || any(isinf(x)) || any(isnan(z)) || any(isinf(z))) { return false; }
    vec4 meters = vec4(x.x, z.x, x.y, z.y);
    float minimumDistance = max(max(0.0, max(x.x, -x.y)), max(0.0, max(z.x, -z.y)));
    float maximumDistance = max(max(abs(x.x), abs(x.y)), max(abs(z.x), abs(z.y)));
    minimumDistance *= 1.0 - CONTINENTAL_BOUND_EPS;
    maximumDistance *= 1.0 + CONTINENTAL_BOUND_EPS;
    vec4 extent = ContinentalSpacing * 256.0;
    if (minimumDistance >= extent.w * (1.0 + CONTINENTAL_BOUND_EPS)) { result = continentalGlobeBounds(lo, hi); return true; }
    int finestFull = maximumDistance <= extent.x * (0.8 - CONTINENTAL_BOUND_EPS) ? 0
            : maximumDistance <= extent.y * (0.8 - CONTINENTAL_BOUND_EPS) ? 1
            : maximumDistance <= extent.z * (0.8 - CONTINENTAL_BOUND_EPS) ? 2 : 3;
    result = vec2(1e30, -1e30);
    if (maximumDistance > extent.w * (0.8 - CONTINENTAL_BOUND_EPS)) { result = continentalGlobeBounds(lo, hi); }
    if (finestFull >= 3) { result = continentalBoundsUnion(result, continentalTileBounds(ContinentalTile3, meters, ContinentalSpacing.w)); }
    if (finestFull >= 2 && minimumDistance < extent.z * (1.0 + CONTINENTAL_BOUND_EPS)) { result = continentalBoundsUnion(result, continentalTileBounds(ContinentalTile2, meters, ContinentalSpacing.z)); }
    if (finestFull >= 1 && minimumDistance < extent.y * (1.0 + CONTINENTAL_BOUND_EPS)) { result = continentalBoundsUnion(result, continentalTileBounds(ContinentalTile1, meters, ContinentalSpacing.y)); }
    if (minimumDistance < extent.x * (1.0 + CONTINENTAL_BOUND_EPS)) { result = continentalBoundsUnion(result, continentalTileBounds(ContinentalTile0, meters, ContinentalSpacing.x)); }
    float blendPadding = CONTINENTAL_BOUND_EPS * max(abs(result.x), abs(result.y));
    result += vec2(-blendPadding, blendPadding);
    return all(lessThan(abs(result), vec2(1e20))) && result.x <= result.y;
}

// The source residual uses its supplied altitude, not length(point)-radius. Bound that SAME
// polynomial, including its evaluation error, instead of assuming up/ray are exactly normalized.
// A strictly positive numerator uses the largest possible denominator for the lower enclosure.
bool continentalHeightLower(vec3 origin, vec3 ray, float altitude, float radius, float along,
                            float start, float finish, out float lower) {
    lower = 0.0;
    float farthest = max(abs(start), abs(finish));
    float vertex = clamp(-along, start, finish);
    float constant = altitude * (2.0 * radius + altitude);
    float numerator = constant + vertex * (2.0 * along + vertex);
    float scale = abs(altitude) * (2.0 * abs(radius) + abs(altitude))
            + farthest * (2.0 * abs(along) + farthest);
    float numeratorLower = numerator - CONTINENTAL_BOUND_EPS * scale;
    if (!(numeratorLower > 0.0)) { return false; }
    vec3 padding = (abs(origin) + abs(ray) * farthest) * CONTINENTAL_BOUND_EPS;
    vec3 magnitude = max(abs(origin + ray * start), abs(origin + ray * finish)) + padding;
    float denominatorUpper = (length(magnitude) + radius) * (1.0 + CONTINENTAL_BOUND_EPS);
    lower = numeratorLower / denominatorUpper * (1.0 - CONTINENTAL_BOUND_EPS);
    return !isnan(lower) && !isinf(lower) && lower > 0.0;
}

// Empty-cell zero participates in the observed-height bounds: blur can interpolate an empty
// original cell toward a covered page average. Atlas bounds include both resolutions and all faces.
// Metadata readiness is published by the same successful upload/revision/body ordering as pixels.
bool continentalEmptyInterval(int body, vec3 origin, vec3 ray, float altitude, float radius, float along,
                             float start, float finish) {
    vec2 terrain;
    if (!continentalIntervalBounds(origin, ray, start, finish, terrain)) { return false; }
    float upper = max(0.0, terrain.y);
    float magnitude = max(abs(terrain.x), abs(terrain.y));
    if (OrbitalEditsReady != 0) {
        if (OrbitalHeightBoundsReady == 0) { return false; }
        vec2 observed = OrbitalHeightBounds[body];
        if (any(isnan(observed)) || any(isinf(observed)) || observed.x > observed.y) { return false; }
        upper = max(upper, observed.y);
        magnitude = max(magnitude, max(abs(observed.x), abs(observed.y)));
    }
    // 256u conservatively covers up to sixteen weighted observed cells, normalization,
    // blur/coverage mixes and the final visible-height mix. Displacement lies in [0,1];
    // upper is nonnegative, so omitting altitude fade only enlarges the enclosure.
    upper += magnitude * (4.0 * CONTINENTAL_BOUND_EPS);
    float lower;
    if (!continentalHeightLower(origin, ray, altitude, radius, along, start, finish, lower)) { return false; }
    // The final original subtraction cannot round to zero/negative across this positive margin.
    float margin = CONTINENTAL_BOUND_EPS * max(abs(lower), abs(upper)) + 0.000001;
    return lower > upper + margin;
}
