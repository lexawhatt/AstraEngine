// Independent sensor-channel shoulder, then the host framebuffer's display encoding.
// Bright broadband sources approach display white; dim colored emission retains its channel ratios.
vec3 celestialDisplay(vec3 radiance, float exposure) {
    vec3 value = max(radiance * exposure, vec3(0.0));
    return pow(value / (vec3(1.0) + value), vec3(1.0 / 2.2));
}

// The atmosphere/fog inputs are host display colors. Decode the same shoulder so
// exposure=1 reproduces their colors and blends the horizon before final composition.
vec3 celestialRadiance(vec3 displayColor) {
    vec3 value = pow(clamp(displayColor, vec3(0.0), vec3(0.995)), vec3(2.2));
    return value / max(vec3(0.001), vec3(1.0) - value);
}
