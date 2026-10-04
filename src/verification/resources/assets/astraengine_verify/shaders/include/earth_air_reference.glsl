// Retained pre-change view integral, basisSHA256=608aeae2214598815422e2b26a0c7518d0849b8d6d1316f7a661406644c1c949
vec3 earthAirScattering(vec3 origin, vec3 ray, float radius, vec3 sunlight,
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
        vec3 position = origin + ray * ((a + b) * 0.5);
        vec3 density = earthAirDensity(max(0.0, length(position) - radius));
        vec3 extinction = EARTH_RAYLEIGH * density.x + EARTH_MIE_EXTINCTION * density.y + EARTH_OZONE * density.z;
        vec3 stepTransmission = exp(-extinction * (b - a));
        vec3 direct = relativeSource > 0.0
                ? earthSunTransmission(position, radius, sunlight, sunRadius) * earthIncidentIrradiance(relativeSource)
                : vec3(0.0);
        // Aerosol single-scattering albedo0.9; normalized phases use the shared source exactly once.
        vec3 source = (EARTH_RAYLEIGH * density.x * rayleighPhase
                + EARTH_MIE_EXTINCTION * (0.9 * density.y * miePhase)) * direct;
        scattering += transmission * source * (vec3(1.0) - stepTransmission) / max(extinction, vec3(1e-7));
        transmission *= stepTransmission;
    }
    return scattering;
}
