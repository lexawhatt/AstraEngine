// Existing final ground-view presentation, shared so deferred cloud resolve preserves its order.
// This neither creates a new fog layer nor changes the physical air integration.
vec3 earthSurfaceHorizonColor(vec3 color, vec3 ray, vec4 observer, vec4 horizon,
                             vec3 fog, float exposure, vec4 sun) {
    if (horizon.w > 0.5) {
        float elevation = dot(ray, horizon.xyz);
        float heightKm = max(0.0, length(observer.xyz) - observer.w);
        float haze = exp(-pow(elevation / 0.035, 2.0) - heightKm / 8.0) * 0.92;
        float sunlight = sun.w > 0.5 ? dot(ray, sun.xyz) : -1.0;
        haze *= 1.0 - smoothstep(0.9998, 0.99997, sunlight);
        color = mix(color, celestialRadiance(fog) / max(exposure, 0.1), haze);
    }
    return color;
}
