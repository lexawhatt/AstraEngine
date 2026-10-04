#ifndef ASTRA_STELLAR_RADIANCE
#define ASTRA_STELLAR_RADIANCE
// Renderer-relative solar irradiance uses the existing earth_optics.glsl material reference.
// E = integral L*cos(theta) dOmega = pi*L*sin(angularRadius)^2 for a uniform disc.
// Authored tints are luminance-normalized; this is not a measured spectral/SI catalog.
const float STELLAR_PI = 3.14159265359;
// Common scene-linear calibration for authored unresolved sky populations. This
// is not an SI measurement or a visibility switch tied to the camera mode.
const float STELLAR_BACKGROUND_SCALE = 1e-6;
const float STELLAR_REFERENCE_IRRADIANCE = STELLAR_PI * (1.35 / 1.354);
const float STELLAR_SOLAR_ANGULAR_SINE = 695700000.0 / 149597870700.0;
const float STELLAR_SOLAR_RADIANCE = STELLAR_REFERENCE_IRRADIANCE
        / (STELLAR_PI * STELLAR_SOLAR_ANGULAR_SINE * STELLAR_SOLAR_ANGULAR_SINE);

vec3 stellarTint(vec3 color) {
    return max(color, vec3(0.0)) / max(dot(max(color, vec3(0.0)), vec3(0.2126, 0.7152, 0.0722)), 1e-6);
}

// Gaussian reconstruction has unit angular integral in the small-angle tangent plane.
// Width is an optical/pixel footprint, never an enlarged celestial geometry radius.
float stellarPointRadiance(float irradiance, float separationSquared, float width) {
    float variance = max(width * width, 1e-20);
    return irradiance * exp(-separationSquared / variance) / (STELLAR_PI * variance);
}

// Smooth cosine-power optical lobe, normalized against projected solid angle on
// the forward hemisphere: integral L*cos(theta)dOmega =2*pi*peak/(power+2).
// Near the axis this approaches the existing Gaussian; unlike a planar Gaussian,
// the broad flash wings retain their assigned flux at large angular width.
float stellarHemisphereRadiance(float irradiance, float angle, float width) {
    if (angle >= STELLAR_PI * 0.5) { return 0.0; }
    float variance = max(width * width, 1e-20);
    float power = 1.0 + 2.0 / variance;
    // Avoid cos(tinyAngle) rounding to1 before multiplication by a large power.
    float squared = angle * angle;
    float logCos = angle < 0.01 ? -0.5 * squared - squared * squared / 12.0
                              : log(max(cos(angle), 1e-30));
    return max(irradiance, 0.0) * (power + 2.0) / (2.0 * STELLAR_PI) * exp(power * logCos);
}

// Limb profile is normalized by its analytic projected-disc average. Granulation/spot
// texture remains a bounded authored variation around this reference, not a new light source.
float stellarLimb(float mu) {
    return (0.28 + 0.72 * pow(max(mu, 0.0), 0.45)) / (0.28 + 0.72 * 2.0 / 2.45);
}
#endif
