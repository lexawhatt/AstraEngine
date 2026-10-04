#ifndef ASTRA_SOLAR_EJECTA_FLUX
#define ASTRA_SOLAR_EJECTA_FLUX
// RGB volume integrals of the shared diagnostic Sol field, seed588. The original
// ellipsoid is A=I-.26*axis*axisT; these values include inverse determinant1/.74.
// Nine resolved-footprint nodes retain the changing filtered filament mean.
// Hot/cold interpolation follows the existing authoritative age cooling.
// Dense offline quadrature is a calibration; actual6/8/10-step ray integration
// has a separately verified bounded error, not exact physical ejecta transport.
const vec3 SOLAR_EJECTA_HOT_INTEGRAL[9] = vec3[9](
    vec3(1.192978081, 0.421190745, 0.143706430),
    vec3(1.078349134, 0.381304892, 0.130256828),
    vec3(1.000636396, 0.354328420, 0.121178008),
    vec3(0.947357140, 0.335918453, 0.115005696),
    vec3(0.910281036, 0.323213264, 0.110775483),
    vec3(0.884062234, 0.314354549, 0.107861247),
    vec3(0.865261135, 0.308146755, 0.105860196),
    vec3(0.851667717, 0.303821824, 0.104513596),
    vec3(0.841850245, 0.300882378, 0.103653953));
const vec3 SOLAR_EJECTA_COLD_INTEGRAL[9] = vec3[9](
    vec3(0.516762458, 0.435367881, 0.736864560),
    vec3(0.451355409, 0.401316746, 0.681859723),
    vec3(0.407181958, 0.378255645, 0.644558586),
    vec3(0.377052836, 0.362504596, 0.619030963),
    vec3(0.356237826, 0.351636057, 0.601362397),
    vec3(0.341670197, 0.344071880, 0.589006731),
    vec3(0.331379894, 0.338795678, 0.580323430),
    vec3(0.324102841, 0.335153904, 0.574257207),
    vec3(0.319021258, 0.332722995, 0.570123846));

vec3 solarEjectaIntegral(float footprint, float cooling) {
    float resolved = 1.0 / (1.0 + max(footprint, 0.0) * 29.0);
    float position = clamp(resolved * 8.0, 0.0, 8.0);
    int low = min(int(position), 7);
    float blend = position - float(low);
    vec3 hot = mix(SOLAR_EJECTA_HOT_INTEGRAL[low], SOLAR_EJECTA_HOT_INTEGRAL[low + 1], blend);
    vec3 cold = mix(SOLAR_EJECTA_COLD_INTEGRAL[low], SOLAR_EJECTA_COLD_INTEGRAL[low + 1], blend);
    return mix(hot, cold, clamp(cooling, 0.0, 1.0));
}
#endif
