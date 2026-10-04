#version 150
uniform vec4 Evolution;
uniform vec4 SolarLight;
uniform float Time;
uniform int Detail;
uniform float PhysicalRadius;
uniform float PixelAngle;
uniform float AngularExtent;
uniform vec3 Center;
uniform int ComponentIndex;
in vec2 clipPosition;
out vec4 fragColor;
float hash31(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}

vec3 hash33(vec3 p) {
    p = fract(p * vec3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.xxy + p.yxx) * p.zyx);
}

float noise(vec3 p) {
    vec3 cell = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(mix(hash31(cell), hash31(cell + vec3(1, 0, 0)), f.x),
                   mix(hash31(cell + vec3(0, 1, 0)), hash31(cell + vec3(1, 1, 0)), f.x), f.y),
               mix(mix(hash31(cell + vec3(0, 0, 1)), hash31(cell + vec3(1, 0, 1)), f.x),
                   mix(hash31(cell + vec3(0, 1, 1)), hash31(cell + vec3(1, 1, 1)), f.x), f.y), f.z);
}

float fbm(vec3 p) {
    float value = 0.0;
    float weight = 0.52;
    for (int i = 0; i < 5; i++) {
        if (i >= Detail) { break; }
        value += noise(p) * weight;
        p = mat3(0.0, 0.8, 0.6, -0.8, 0.36, -0.48, -0.6, -0.48, 0.64)
          * p * 2.07 + vec3(13.1, 7.7, 19.2);
        weight *= 0.48;
    }
    return value;
}

#moj_import <astraengine:solar.glsl>
void main() {
    vec3 helper = abs(Center.y) < 0.9 ? vec3(0,1,0) : vec3(1,0,0);
    vec3 axisX = normalize(cross(Center, helper));
    vec3 axisY = cross(Center, axisX);
    vec2 plane = clipPosition * AngularExtent;
    float theta = length(plane);
    if (theta >= STELLAR_PI * 0.5) { fragColor = vec4(0,0,0,1); return; }
    vec3 ray = Center * cos(theta) + (axisX * plane.x + axisY * plane.y)
            * (theta < 1e-8 ? 1.0 : sin(theta) / theta);
    vec3 core, gas, flash;
    stellarEruptionComponents(ray, Center, PhysicalRadius, 588.0, PixelAngle, core, gas, flash);
    vec3 selected = ComponentIndex == 0 ? core : ComponentIndex == 1 ? gas : flash;
    // Independent spherical projected-solid-angle measure, before numerical image summation.
    float measure = theta < 1e-8 ? 1.0 : cos(theta) * sin(theta) / theta;
    fragColor = vec4(selected * measure, 1.0);
}
