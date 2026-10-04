// Verification only. Source basis SHA256=608aeae2214598815422e2b26a0c7518d0849b8d6d1316f7a661406644c1c949
vec3 earthAirCoupledGauss2(vec3 origin, vec3 ray, float radius, vec3 sunlight,
                       float relativeSource, float sunRadius, float limitKm, int requestedSteps,
                       out vec3 transmission) {
    transmission = vec3(1.0);
    if (limitKm <= 0.0) { return vec3(0.0); }
    if (length(origin) - radius < 0.002) { origin = normalize(origin) * (radius + 0.002); }
    float along = dot(origin, ray);
    vec3 perpendicular = origin - ray * along;
    float perpendicularSquared = dot(perpendicular, perpendicular);
    float top = radius + EARTH_SHELL_KM;
    float outerSquared = top * top - perpendicularSquared;
    if (outerSquared <= 0.0) { return vec3(0.0); }
    float outerRoot = sqrt(outerSquared);
    float start = max(0.0, -along - outerRoot);
    float finish = min(limitKm, -along + outerRoot);
    float solidSquared = radius * radius - perpendicularSquared;
    if (solidSquared > 0.0) {
        float entry = -along - sqrt(solidSquared);
        if (entry > 0.0) { finish = min(finish, entry); }
    }
    if (finish <= start) { return vec3(0.0); }
    float closest = clamp(-along, start, finish);
    int steps = clamp(requestedSteps, 1, 16);
    float mu = clamp(dot(ray, sunlight), -1.0, 1.0);
    float rayleighPhase = 0.0596831 * (1.0 + mu * mu);
    float g = 0.76;
    float miePhase = 0.07957747 * (1.0 - g * g) / pow(max(0.001, 1.0 + g * g - 2.0 * g * mu), 1.5);
    vec3 scattering = vec3(0.0);
    for (int i = 0; i < 16; i++) {
        if (i >= steps) { break; }
        float a = earthRaySample(float(i) / float(steps), start, finish, closest);
        float b = earthRaySample(float(i + 1) / float(steps), start, finish, closest);
        for (int sampleIndex = 0; sampleIndex < 2; sampleIndex++) {
            float node = sampleIndex == 0 ? 0.21132486540518713 : 0.7886751345948129;
            vec3 position = origin + ray * (a + (b - a) * node);
            vec3 density = earthAirDensity(max(0.0, length(position) - radius));
            vec3 extinction = EARTH_RAYLEIGH * density.x + EARTH_MIE_EXTINCTION * density.y + EARTH_OZONE * density.z;
            vec3 stepTransmission = exp(-extinction * ((b - a) * 0.5));
            vec3 direct = relativeSource > 0.0
                    ? earthSunTransmission(position, radius, sunlight, sunRadius) * earthIncidentIrradiance(relativeSource)
                    : vec3(0.0);
            // Aerosol single-scattering albedo0.9; normalized phases use the shared source exactly once.
            vec3 source = (EARTH_RAYLEIGH * density.x * rayleighPhase
                    + EARTH_MIE_EXTINCTION * (0.9 * density.y * miePhase)) * direct;
            scattering += transmission * source * (vec3(1.0) - stepTransmission) / max(extinction, vec3(1e-7));
            transmission *= stepTransmission;
        }
    }
    return scattering;
}

vec3 earthAirSolarLevels(vec3 origin, vec3 ray, float radius, vec3 sunlight,
                       float relativeSource, float sunRadius, float limitKm, int requestedSteps,
                       out vec3 transmission) {
    transmission = vec3(1.0);
    if (limitKm <= 0.0) { return vec3(0.0); }
    if (length(origin) - radius < 0.002) { origin = normalize(origin) * (radius + 0.002); }
    float along = dot(origin, ray);
    vec3 perpendicular = origin - ray * along;
    float perpendicularSquared = dot(perpendicular, perpendicular);
    float top = radius + EARTH_SHELL_KM;
    float outerSquared = top * top - perpendicularSquared;
    if (outerSquared <= 0.0) { return vec3(0.0); }
    float outerRoot = sqrt(outerSquared);
    float start = max(0.0, -along - outerRoot);
    float finish = min(limitKm, -along + outerRoot);
    float solidSquared = radius * radius - perpendicularSquared;
    if (solidSquared > 0.0) {
        float entry = -along - sqrt(solidSquared);
        if (entry > 0.0) { finish = min(finish, entry); }
    }
    if (finish <= start) { return vec3(0.0); }
    float closest = clamp(-along, start, finish);
    int steps = clamp(requestedSteps, 1, 16);
    float mu = clamp(dot(ray, sunlight), -1.0, 1.0);
    float rayleighPhase = 0.0596831 * (1.0 + mu * mu);
    float g = 0.76;
    float miePhase = 0.07957747 * (1.0 - g * g) / pow(max(0.001, 1.0 + g * g - 2.0 * g * mu), 1.5);
    // PRIVATE numerical partition: actual Sun tangent-height landmarks, not optical clipping.
    // These are the surface, aerosol/Rayleigh scale heights, and ozone peak/top.
    float sourceHeights[5] = float[5](0.0, 1.2, 8.0, 25.0, 40.0);
    float sourceCuts[10];
    int sourceCount = 0;
    float solarOrigin = dot(origin, sunlight), solarDirection = dot(ray, sunlight);
    vec3 sourcePerpendicular = origin - sunlight * solarOrigin;
    vec3 rayPerpendicular = ray - sunlight * solarDirection;
    float qa = dot(rayPerpendicular, rayPerpendicular);
    float qb = dot(sourcePerpendicular, rayPerpendicular);
    float sourceDistance = length(sourcePerpendicular);
    if (qa > 1e-12) {
        for (int heightIndex = 0; heightIndex < 5; heightIndex++) {
            float levelRadius = radius + sourceHeights[heightIndex];
            float qc = (sourceDistance - levelRadius) * (sourceDistance + levelRadius);
            float determinant = qb * qb - qa * qc;
            if (determinant > 0.0) {
                float root = sqrt(determinant);
                for (int side = 0; side < 2; side++) {
                    float cut = (-qb + (side == 0 ? -root : root)) / qa;
                    if (cut > start && cut < finish && solarOrigin + cut * solarDirection < 0.0) {
                        sourceCuts[sourceCount++] = cut;
                    }
                }
            }
        }
    }
    vec3 scattering = vec3(0.0);
    for (int i = 0; i < 16; i++) {
        if (i >= steps) { break; }
        float a = earthRaySample(float(i) / float(steps), start, finish, closest);
        float b = earthRaySample(float(i + 1) / float(steps), start, finish, closest);
        float segmentStart = a;
        for (int segment = 0; segment < 11; segment++) {
            float segmentEnd = b;
            for (int cutIndex = 0; cutIndex < 10; cutIndex++) {
                if (cutIndex >= sourceCount) { break; }
                float cut = sourceCuts[cutIndex];
                if (cut > segmentStart && cut < segmentEnd) { segmentEnd = cut; }
            }
            vec3 position = origin + ray * ((segmentStart + segmentEnd) * 0.5);
            vec3 density = earthAirDensity(max(0.0, length(position) - radius));
            vec3 extinction = EARTH_RAYLEIGH * density.x + EARTH_MIE_EXTINCTION * density.y + EARTH_OZONE * density.z;
            vec3 stepTransmission = exp(-extinction * (segmentEnd - segmentStart));
            vec3 direct = relativeSource > 0.0
                    ? earthSunTransmission(position, radius, sunlight, sunRadius) * earthIncidentIrradiance(relativeSource)
                    : vec3(0.0);
            // Aerosol single-scattering albedo0.9; normalized phases use the shared source exactly once.
            vec3 source = (EARTH_RAYLEIGH * density.x * rayleighPhase
                    + EARTH_MIE_EXTINCTION * (0.9 * density.y * miePhase)) * direct;
            scattering += transmission * source * (vec3(1.0) - stepTransmission) / max(extinction, vec3(1e-7));
            transmission *= stepTransmission;
            if (segmentEnd >= b) { break; }
            segmentStart = segmentEnd;
        }
    }
    return scattering;
}

vec3 earthAirSolarGauss2(vec3 origin, vec3 ray, float radius, vec3 sunlight,
                       float relativeSource, float sunRadius, float limitKm, int requestedSteps,
                       out vec3 transmission) {
    transmission = vec3(1.0);
    if (limitKm <= 0.0) { return vec3(0.0); }
    if (length(origin) - radius < 0.002) { origin = normalize(origin) * (radius + 0.002); }
    float along = dot(origin, ray);
    vec3 perpendicular = origin - ray * along;
    float perpendicularSquared = dot(perpendicular, perpendicular);
    float top = radius + EARTH_SHELL_KM;
    float outerSquared = top * top - perpendicularSquared;
    if (outerSquared <= 0.0) { return vec3(0.0); }
    float outerRoot = sqrt(outerSquared);
    float start = max(0.0, -along - outerRoot);
    float finish = min(limitKm, -along + outerRoot);
    float solidSquared = radius * radius - perpendicularSquared;
    if (solidSquared > 0.0) {
        float entry = -along - sqrt(solidSquared);
        if (entry > 0.0) { finish = min(finish, entry); }
    }
    if (finish <= start) { return vec3(0.0); }
    float closest = clamp(-along, start, finish);
    int steps = clamp(requestedSteps, 1, 16);
    float mu = clamp(dot(ray, sunlight), -1.0, 1.0);
    float rayleighPhase = 0.0596831 * (1.0 + mu * mu);
    float g = 0.76;
    float miePhase = 0.07957747 * (1.0 - g * g) / pow(max(0.001, 1.0 + g * g - 2.0 * g * mu), 1.5);
    // PRIVATE numerical partition: actual Sun tangent-height landmarks, not optical clipping.
    // These are the surface, aerosol/Rayleigh scale heights, and ozone peak/top.
    float sourceHeights[5] = float[5](0.0, 1.2, 8.0, 25.0, 40.0);
    float sourceCuts[10];
    int sourceCount = 0;
    float solarOrigin = dot(origin, sunlight), solarDirection = dot(ray, sunlight);
    vec3 sourcePerpendicular = origin - sunlight * solarOrigin;
    vec3 rayPerpendicular = ray - sunlight * solarDirection;
    float qa = dot(rayPerpendicular, rayPerpendicular);
    float qb = dot(sourcePerpendicular, rayPerpendicular);
    float sourceDistance = length(sourcePerpendicular);
    if (qa > 1e-12) {
        for (int heightIndex = 0; heightIndex < 5; heightIndex++) {
            float levelRadius = radius + sourceHeights[heightIndex];
            float qc = (sourceDistance - levelRadius) * (sourceDistance + levelRadius);
            float determinant = qb * qb - qa * qc;
            if (determinant > 0.0) {
                float root = sqrt(determinant);
                for (int side = 0; side < 2; side++) {
                    float cut = (-qb + (side == 0 ? -root : root)) / qa;
                    if (cut > start && cut < finish && solarOrigin + cut * solarDirection < 0.0) {
                        sourceCuts[sourceCount++] = cut;
                    }
                }
            }
        }
    }
    vec3 scattering = vec3(0.0);
    for (int i = 0; i < 16; i++) {
        if (i >= steps) { break; }
        float a = earthRaySample(float(i) / float(steps), start, finish, closest);
        float b = earthRaySample(float(i + 1) / float(steps), start, finish, closest);
        float segmentStart = a;
        for (int segment = 0; segment < 11; segment++) {
            float segmentEnd = b;
            for (int cutIndex = 0; cutIndex < 10; cutIndex++) {
                if (cutIndex >= sourceCount) { break; }
                float cut = sourceCuts[cutIndex];
                if (cut > segmentStart && cut < segmentEnd) { segmentEnd = cut; }
            }
            for (int sampleIndex = 0; sampleIndex < 2; sampleIndex++) {
                float node = sampleIndex == 0 ? 0.21132486540518713 : 0.7886751345948129;
                vec3 position = origin + ray * (segmentStart + (segmentEnd - segmentStart) * node);
                vec3 density = earthAirDensity(max(0.0, length(position) - radius));
                vec3 extinction = EARTH_RAYLEIGH * density.x + EARTH_MIE_EXTINCTION * density.y + EARTH_OZONE * density.z;
                vec3 stepTransmission = exp(-extinction * ((segmentEnd - segmentStart) * 0.5));
                vec3 direct = relativeSource > 0.0
                        ? earthSunTransmission(position, radius, sunlight, sunRadius) * earthIncidentIrradiance(relativeSource)
                        : vec3(0.0);
                // Aerosol single-scattering albedo0.9; normalized phases use the shared source exactly once.
                vec3 source = (EARTH_RAYLEIGH * density.x * rayleighPhase
                        + EARTH_MIE_EXTINCTION * (0.9 * density.y * miePhase)) * direct;
                scattering += transmission * source * (vec3(1.0) - stepTransmission) / max(extinction, vec3(1e-7));
                transmission *= stepTransmission;
            }
            if (segmentEnd >= b) { break; }
            segmentStart = segmentEnd;
        }
    }
    return scattering;
}
