#version 150
uniform sampler2D Source;
uniform sampler2D DetailColor;
uniform vec2 SourceTexel;
uniform float Scatter;
uniform vec2 FramePixelSize;
in vec2 clipPosition;
out vec4 fragColor;
ivec2 mirroredPixel(ivec2 pixel, ivec2 dimensions) {
    ivec2 period = 2 * dimensions;
    // GLSL integer remainder is undefined for negative operands. Fold about the
    // half-pixel boundary first; every remainder operand is now nonnegative.
    ivec2 positive = max(pixel, -pixel - ivec2(1));
    ivec2 wrapped = positive % period;
    return min(wrapped, period - ivec2(1) - wrapped);
}
void main() {
    vec2 uv = clipPosition * 0.5 + 0.5;
    ivec2 dimensions = textureSize(Source, 0);
    vec2 center = uv / SourceTexel - 0.5;
    vec2 screenPixels = FramePixelSize * SourceTexel;
    float sigmaPixels = sqrt(screenPixels.x * screenPixels.y);
    vec2 sigma = sigmaPixels / screenPixels;
    ivec2 first = ivec2(floor(center)) - ivec2(5);
    vec3 color = vec3(0.0);
    // Only the coarsest reconstruction uses this smooth radial optical wing.
    // At1920x1080/HIGH it shades60x33 pixels; no extra pass or target is introduced.
    // The screen-space sigma is the geometric mean source-pixel extent. Its source
    // axis sigmas have product1, preserving1/(2*pi) normalization without stretching
    // the optical wing when odd-height reductions yield rectangular source pixels.
    // Half-pixel mirrored boundaries preserve a constant field and reflected kernel
    // mass; clamp would replicate the edge source through the entire Gaussian tail.
    // Fine levels retain their inexpensive tent. A bright Sun can reveal the hard
    // square support of an all-tent pyramid even when total energy/centroid pass.
    for (int y = 0; y < 12; y++) {
        float dy = float(first.y + y) - center.y;
        float vertical = exp(-0.5 * dy * dy / (sigma.y * sigma.y));
        for (int x = 0; x < 12; x++) {
            float dx = float(first.x + x) - center.x;
            float weight = vertical * exp(-0.5 * dx * dx / (sigma.x * sigma.x)) * 0.15915494309;
            vec3 sampleColor = texelFetch(Source,
                    mirroredPixel(first + ivec2(x, y), dimensions), 0).rgb;
            color += sampleColor * weight;
        }
    }
    fragColor = vec4(mix(texture(DetailColor, uv).rgb, color, Scatter), 1.0);
}
