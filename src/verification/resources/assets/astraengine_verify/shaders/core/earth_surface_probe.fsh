#version 150
// DRAFT native probe. Never used by the production renderer.
uniform sampler2D ProbeSamples;
uniform vec3 ProbeNormal;
uniform vec3 ProbeView;
uniform vec3 ProbeLight;
uniform vec3 ProbeAlbedo;
uniform vec3 ProbeSunTransmission;
uniform vec3 ProbeSkyIrradiance;
uniform float ProbeSource;
uniform float ProbeWater;
uniform int ProbeMode;
#moj_import <astraengine:earth_surface_lighting.glsl>
#moj_import <astraengine:earth_material.glsl>
const float PROBE_REFERENCE_IRRADIANCE = 3.141592653589793 * (1.35 / 1.354);
out vec4 fragColor;

void main() {
    vec3 n = normalize(ProbeNormal), v = normalize(ProbeView), l = normalize(ProbeLight);
    float noL = max(0.0, dot(n, l)), noV = max(0.0, dot(n, v));
    float point = earthWaterPointBrdf(n, v, l);
    if (ProbeMode == 0) {
        vec3 halfVector = (v + l) / max(1e-20, length(v + l));
        fragColor = vec4(point, earthWaterFresnel(dot(v, halfVector)),
            earthWaterSmithRatio(noV, EARTH_WATER_SLOPE_VARIANCE), point * noL);
    } else if (ProbeMode == 1) {
        float disk = point * noL;
        fragColor = vec4(disk, point * noL, ProbeWater * ProbeSource * disk, 1.0);
    } else if (ProbeMode == 2) {
        // CPU supplies independently generated outgoing directions and quadrature weights.
        // Read back each contribution; the host reduces in double, not a shader reduction.
        vec4 sampleValue = texelFetch(ProbeSamples, ivec2(gl_FragCoord.xy), 0);
        vec3 outgoing = normalize(sampleValue.xyz);
        float value = earthWaterPointBrdf(n, outgoing, l);
        fragColor = vec4(value * max(0.0, dot(n, outgoing)) * sampleValue.w, value, sampleValue.w, 1.0);
    } else if (ProbeMode == 3) {
        vec4 sampleValue = texelFetch(ProbeSamples, ivec2(gl_FragCoord.xy), 0);
        fragColor = vec4(max(0.0, dot(n, normalize(sampleValue.xyz))) * sampleValue.w,
            earthSkyHemisphereFraction(n, vec3(0, 0, 1)), 0.0, 1.0);
    } else {
        // Synthetic normalized direct/sky fields isolate source accounting; actual-table
        // integration must additionally run the existing EarthOptics GPU oracle.
        vec3 sky = ProbeSkyIrradiance * earthSkyHemisphereFraction(n, vec3(0, 0, 1));
        vec3 diffuse = earthMaterialResponse(ProbeAlbedo) * (PROBE_REFERENCE_IRRADIANCE / EARTH_WATER_PI)
            * (ProbeSunTransmission * noL + sky);
        vec3 specular = ProbeSunTransmission * (PROBE_REFERENCE_IRRADIANCE * ProbeWater * point * noL);
        fragColor = vec4((diffuse + specular) * max(0.0, ProbeSource), ProbeWater);
    }
}
