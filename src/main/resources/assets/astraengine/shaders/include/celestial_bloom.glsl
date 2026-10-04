#ifndef ASTRA_CELESTIAL_BLOOM
#define ASTRA_CELESTIAL_BLOOM
// Threshold is converted to scene units using the same exposure as final composition.
// Alpha is bloom eligibility, not transparency. The returned energy never exceeds source RGB.
vec3 celestialBloomExtract(vec4 source, float threshold) {
    vec3 value = max(source.rgb, vec3(0.0)) * clamp(source.a, 0.0, 1.0);
    float peak = max(value.r, max(value.g, value.b));
    float knee = max(threshold * 0.5, 1e-12);
    float soft = clamp(peak - threshold + knee, 0.0, 2.0 * knee);
    soft = soft * soft / (4.0 * knee + 1e-20);
    return value * (max(peak - threshold, soft) / max(peak, 1e-20));
}

vec3 celestialBloomTransfer(vec4 source, vec3 blurred, float threshold, float strength) {
    // Existing command strength0..4 is a multiplier of one percent optical scattering.
    // Transfer energy out of the core; do not add a second copy of extracted emission.
    float fraction = strength * 0.01;
    vec3 value = max(source.rgb, vec3(0.0));
    return max(vec3(0.0), value + fraction * (max(blurred, vec3(0.0))
            - celestialBloomExtract(source, threshold)));
}
#endif
