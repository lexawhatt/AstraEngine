package dev.lexawhatt.astraengine.surface;

import java.nio.FloatBuffer;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Immutable derived height bounds for a power-of-two-cell continental vertex grid.
 * Built on its existing bake worker from the exact RGBA32F mip-zero values; no host data,
 * sampler, authoritative terrain or mutable array escapes. Levels start at one, preserving mip zero.
 * The hierarchy is disposable presentation data; it never changes saved terrain or collision heights.
 */
public final class ContinentalHeightBounds {
    private static final double UNIT_ROUNDOFF = 0x1.0p-24;
    private static final double BILINEAR_ALLOWANCE = 32 * UNIT_ROUNDOFF / (1 - 32 * UNIT_ROUNDOFF);
    private final int width;
    private final int height;
    private final float[][] levels;

    private ContinentalHeightBounds(int width, int height, float[][] levels) {
        this.width = width;
        this.height = height;
        this.levels = levels;
    }

    /** Copies only derived extrema. Input is caller-owned immutable RGBA during this call; heights are meters. */
    public static ContinentalHeightBounds fromRgba(int width, int height, float[] rgba, BooleanSupplier cancelled) {
        if (width < 3 || height < 3 || width > 2049 || height > 1025
                || Integer.bitCount(width - 1) != 1 || Integer.bitCount(height - 1) != 1
                || rgba == null || rgba.length != width * height * 4 || cancelled == null) {
            throw new IllegalArgumentException("Bounds require an odd power-of-two-cell RGBA vertex grid and cancellation owner");
        }
        check(cancelled);
        int count = 31 - Integer.numberOfLeadingZeros(Math.max(width, height));
        float[][] levels = new float[count][];
        int firstWidth = width / 2, firstHeight = height / 2;
        levels[0] = new float[firstWidth * firstHeight * 2];
        for (int y = 0; y < firstHeight; y++) {
            check(cancelled);
            for (int x = 0; x < firstWidth; x++) {
                float minimum = Float.POSITIVE_INFINITY, maximum = Float.NEGATIVE_INFINITY;
                for (int dy = 0; dy <= 2; dy++) {
                    for (int dx = 0; dx <= 2; dx++) {
                        float value = rgba[((y * 2 + dy) * width + x * 2 + dx) * 4];
                        if (!Float.isFinite(value)) { throw new IllegalArgumentException("Non-finite continental height"); }
                        minimum = Math.min(minimum, value); maximum = Math.max(maximum, value);
                    }
                }
                // Bilinear mixing is convex in real arithmetic. Include finite binary32 evaluation
                // allowance before publishing the hierarchy; every reduction afterward is exact selection.
                double padding = BILINEAR_ALLOWANCE * Math.max(Math.abs(minimum), Math.abs(maximum));
                int index = (y * firstWidth + x) * 2;
                levels[0][index] = Math.nextDown((float) (minimum - padding));
                levels[0][index + 1] = Math.nextUp((float) (maximum + padding));
                if (!Float.isFinite(levels[0][index]) || !Float.isFinite(levels[0][index + 1])) {
                    throw new IllegalArgumentException("Continental height enclosure overflows finite storage");
                }
            }
        }
        for (int level = 2; level <= count; level++) {
            int w = Math.max(1, width >> level), h = Math.max(1, height >> level);
            int previousWidth = Math.max(1, width >> (level - 1));
            int previousHeight = Math.max(1, height >> (level - 1));
            float[] previous = levels[level - 2], next = new float[w * h * 2];
            levels[level - 1] = next;
            for (int y = 0; y < h; y++) {
                check(cancelled);
                for (int x = 0; x < w; x++) {
                    float minimum = Float.POSITIVE_INFINITY, maximum = Float.NEGATIVE_INFINITY;
                    for (int dy = 0; dy < 2; dy++) {
                        for (int dx = 0; dx < 2; dx++) {
                            int px = Math.min(previousWidth - 1, x * 2 + dx);
                            int py = Math.min(previousHeight - 1, y * 2 + dy);
                            int index = (py * previousWidth + px) * 2;
                            minimum = Math.min(minimum, previous[index]);
                            maximum = Math.max(maximum, previous[index + 1]);
                        }
                    }
                    int index = (y * w + x) * 2;
                    next[index] = minimum; next[index + 1] = maximum;
                }
            }
        }
        return new ContinentalHeightBounds(width, height, levels);
    }

    /** Number of derived levels, excluding the original material mip zero. */
    public int levelCount() { return levels.length; }

    /** Number of bound columns in a one-based derived mip level; rejects an unknown level. */
    public int width(int level) { requireLevel(level); return Math.max(1, width >> level); }

    /** Number of bound rows in a one-based derived mip level; rejects an unknown level. */
    public int height(int level) { requireLevel(level); return Math.max(1, height >> level); }

    /** Writes RG=min/max and BA=zero to caller-owned upload storage. Does not change mip zero. */
    public void writeRgba(int level, FloatBuffer target) {
        requireLevel(level);
        float[] data = levels[level - 1];
        if (target == null || target.remaining() < data.length * 2) {
            throw new IllegalArgumentException("Height bounds upload buffer is too small");
        }
        for (int index = 0; index < data.length; index += 2) {
            target.put(data[index]).put(data[index + 1]).put(0).put(0);
        }
    }

    /** Conservative inclusive bilinear-cell rectangle, not a texel-center or point-sample rectangle. */
    public Bounds query(int minimumX, int minimumY, int maximumX, int maximumY) {
        if (minimumX < 0 || minimumY < 0 || maximumX < minimumX || maximumY < minimumY
                || maximumX >= width - 1 || maximumY >= height - 1) {
            throw new IllegalArgumentException("Bounds query must lie in the bilinear-cell grid");
        }
        int span = Math.max(maximumX - minimumX + 1, maximumY - minimumY + 1);
        int level = Math.max(1, 32 - Integer.numberOfLeadingZeros(span - 1));
        level = Math.min(level, levels.length);
        int x0 = minimumX >> level, x1 = maximumX >> level;
        int y0 = minimumY >> level, y1 = maximumY >> level;
        float minimum = Float.POSITIVE_INFINITY, maximum = Float.NEGATIVE_INFINITY;
        float[] data = levels[level - 1];
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                int index = (y * width(level) + x) * 2;
                minimum = Math.min(minimum, data[index]); maximum = Math.max(maximum, data[index + 1]);
            }
        }
        return new Bounds(minimum, maximum);
    }

    /** Encloses every original bilinear cell in physical meters. */
    public Bounds whole() { return query(0, 0, width - 2, height - 2); }

    private void requireLevel(int level) {
        if (level < 1 || level > levels.length) { throw new IllegalArgumentException("Unknown bounds mip level"); }
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) { throw new CancellationException("Continental height bounds retired"); }
    }

    /** Physical meter enclosure; no mutable storage is exposed. */
    public record Bounds(float minimum, float maximum) { }
}
