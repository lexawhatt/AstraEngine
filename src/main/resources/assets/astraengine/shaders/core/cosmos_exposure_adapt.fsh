#version 150
uniform sampler2D Meter;
uniform sampler2D Previous;
uniform int Initialized;
uniform float FrameSeconds;
in vec2 clipPosition;
out vec4 fragColor;
void main() {
    vec4 measured = texture(Meter, vec2(0.5));
    float arithmeticMean = measured.y / max(measured.w, 1.0);
    float weightedGeometric = measured.z > 0.0 ? exp2(measured.x / measured.z) : 0.0;
    // Heuristic subject meter: black background must not turn a resolved scene white.
    // sqrt weights retain global source-scale equivariance without an absolute brightness knee.
    // Effective coverage suppresses spot-metering of an isolated bright source. Its entire
    // arithmetic flux still sets the existing floor. No object identity or exposure feedback.
    float effectiveCoverage = arithmeticMean / max(weightedGeometric, 1e-12);
    float confidence = smoothstep(0.001, 0.05, effectiveCoverage);
    float luminance = max(weightedGeometric * confidence, arithmeticMean * 0.25);
    float targetEv = clamp(log2(0.18 / max(luminance, 1e-12)), -20.0, 20.0);
    float previousEv = Initialized != 0 ? texture(Previous, vec2(0.5)).r : targetEv;
    float responseSeconds = targetEv < previousEv ? 0.35 : 1.5;
    float weight = 1.0 - exp(-max(FrameSeconds, 0.0) / responseSeconds);
    fragColor = vec4(mix(previousEv, targetEv, weight), targetEv, luminance, 1.0);
}
