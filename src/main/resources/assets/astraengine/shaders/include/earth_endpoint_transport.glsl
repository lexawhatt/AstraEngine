// Current-frame actual endpoint, never a nominal sea-radius guess or a temporal depth history.
uniform sampler2D EarthEndpointDepth;
uniform int CloudCalendar;
uniform vec2 CloudSurfaceAngles;

vec3 earthEndpointBodyRay(vec3 direction) {
    if (CloudCalendar != 0) { return CloudSystemToBody * direction; }
    // Preserve the actual source material's float rotation operation order, not a second
    // mathematically equivalent quaternion evaluation with different rounding.
    float c = cos(CloudSurfaceAngles.x), s = sin(CloudSurfaceAngles.x);
    direction = vec3(direction.x, c * direction.y + s * direction.z,
            -s * direction.y + c * direction.z);
    c = cos(CloudSurfaceAngles.y); s = sin(CloudSurfaceAngles.y);
    return vec3(c * direction.x + s * direction.z, direction.y, -s * direction.x + c * direction.z);
}

bool earthEndpointFinite(float value) { return !isnan(value) && !isinf(value); }

vec3 earthEndpointRay(vec2 pixelCenter, out float projectiveLength) {
    vec2 clip = pixelCenter / ScreenSize * 2.0 - 1.0;
    vec4 point = InverseViewProjection * vec4(clip, 1.0, 1.0);
    vec3 unnormalized = point.xyz / point.w;
    projectiveLength = length(unnormalized);
    return unnormalized / projectiveLength;
}

// Evaluate the same full-resolution 2x2 quad differences at an anchored half sample.
// Density footprints must not grow merely because transport has fewer view rays.
float earthEndpointPixelAngle(vec2 pixelCenter) {
    vec2 quad = floor((pixelCenter - 0.5) * 0.5) * 2.0 + 0.5;
    float unused;
    vec3 x0 = earthEndpointRay(vec2(quad.x, pixelCenter.y), unused);
    vec3 x1 = earthEndpointRay(vec2(quad.x + 1.0, pixelCenter.y), unused);
    vec3 y0 = earthEndpointRay(vec2(pixelCenter.x, quad.y), unused);
    vec3 y1 = earthEndpointRay(vec2(pixelCenter.x, quad.y + 1.0), unused);
    return max(max(length(x1 - x0), length(y1 - y0)) * 0.65,
            1.0 / max(ScreenSize.x, ScreenSize.y) * 0.25);
}

float earthEndpointDistance(float encoded) {
    return CloudPlanet.w * encoded / (1.0 - encoded);
}

vec4 earthEndpointTransport(vec3 ray, float encoded, float pixelAngle) {
    float limitKm = encoded < 1.0 ? earthEndpointDistance(encoded)
            : length(CloudPlanet.xyz) + CloudPlanet.w + CloudLayer.y;
    float cloudDistance;
    vec4 value = earthCloudTransport(CloudPlanet.xyz, earthEndpointBodyRay(ray), limitKm, pixelAngle,
            Detail >= 6 ? 48 : Detail >= 5 ? 32 : Detail >= 4 ? 24 : 16, cloudDistance);
    if (value.a >= 0.99999 || cloudDistance <= 0.0) { return vec4(0, 0, 0, 1); }
    vec3 airTransmission;
    vec3 airScattering = earthAirScattering(AtmosphereObserver.xyz, ray, AtmosphereObserver.w,
            SunDirection, EarthCloudParams.w, SunRadius, cloudDistance,
            Detail >= 5 ? 16 : Detail >= 4 ? 12 : 8, airTransmission);
    value.rgb = value.rgb * airTransmission + airScattering * (1.0 - value.a);
    return value;
}
