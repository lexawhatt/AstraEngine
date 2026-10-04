// Palette colors are display-encoded material proxies, not already shaded camera pixels.
// Decode their bounded reflectance without undoing the display shoulder. The .90 ceiling
// leaves bright snow reflective rather than emissive; this is not measured spectral albedo.
vec3 earthMaterialResponse(vec3 displayColor) {
    return min(pow(clamp(displayColor, vec3(0.0), vec3(1.0)), vec3(2.2)), vec3(0.90));
}

// Neutral water/ice particles use bounded single-scattering reflectance. This coefficient
// belongs to transport before shared incident irradiance, not to a cloud exposure or white boost.
// The existing approximate multiple-scattering closure remains separate from this material bound.
vec3 earthCloudMaterialResponse() { return vec3(0.95); }
