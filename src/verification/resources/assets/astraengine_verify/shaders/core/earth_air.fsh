#version 150
uniform vec3 ProbeRay;
uniform vec3 ProbeSun;
#moj_import <astraengine:earth_optics.glsl>
#moj_import <astraengine_verify:earth_air_variants.glsl>
out vec4 fragColor;
void main() {
    int column = int(gl_FragCoord.x);
    int mode = column / 2;
    int steps = mode == 0 || mode == 5 ? 8 : mode == 2 || mode == 7 ? 16 : 12;
    vec3 origin = vec3(0.0, 6471.0, 0.0);
    vec3 ray = normalize(ProbeRay);
    vec3 sun = normalize(ProbeSun);
    vec3 transmission;
    vec3 radiance;
    if (mode == 22) {
        radiance = earthAirReference(origin, ray, 6371.0, sun, 1.0, .00465, 20000.0, 16, transmission);
    } else if (mode >= 17 && mode <= 21) {
        radiance = earthAirSolarGauss2(origin, ray, 6371.0, sun,
                mode == 20 ? 0.0 : mode == 21 ? 2.0 : 1.0, .00465, 20000.0,
                mode == 17 ? 8 : mode == 18 ? 12 : 16, transmission);
    } else if (mode == 10 || mode == 13 || mode == 14) {
        radiance = earthAirCoupledGauss2(origin, ray, 6371.0, sun,
                mode == 13 ? 0.0 : mode == 14 ? 2.0 : 1.0, .00465, 20000.0, 16, transmission);
    } else if (mode == 12 || mode == 15 || mode == 16) {
        radiance = earthAirSolarLevels(origin, ray, 6371.0, sun,
                mode == 15 ? 0.0 : mode == 16 ? 2.0 : 1.0, .00465, 20000.0, 16, transmission);
    } else if (mode == 11) {
        radiance = earthAirDense(origin, ray, 6371.0, sun, 1.0, .00465, 20000.0, 32, transmission);
    } else if (mode == 3 || mode == 4) {
        radiance = earthAirDense(origin, ray, 6371.0, sun, 1.0, .00465,
                20000.0, mode == 3 ? 256 : 512, transmission);
    } else if (mode >= 5 && mode <= 7) {
        radiance = earthAirDensityGauss2(origin, ray, 6371.0, sun, 1.0, .00465,
                20000.0, steps, transmission);
    } else {
        radiance = earthAirScattering(origin, ray, 6371.0, sun,
                mode == 8 ? 0.0 : mode == 9 ? 2.0 : 1.0, .00465, 20000.0, steps, transmission);
    }
    fragColor = vec4(column % 2 == 0 ? radiance : transmission, 1.0);
}
