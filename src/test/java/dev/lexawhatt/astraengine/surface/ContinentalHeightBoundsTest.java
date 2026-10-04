package dev.lexawhatt.astraengine.surface;

import java.nio.FloatBuffer;
import java.util.Random;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Independent cell/vertex enumeration; these tests do not use the hierarchy to derive expected heights. */
class ContinentalHeightBoundsTest {
    @Test
    void finalOddVertexAndNarrowInteriorPeaksSurviveEveryReduction() {
        int width = 17, height = 9;
        float[] values = new float[width * height * 4];
        values[((height - 1) * width + width - 1) * 4] = 8123;
        values[(3 * width + 7) * 4] = -6123;
        var bounds = ContinentalHeightBounds.fromRgba(width, height, values, () -> false);
        assertEquals(4, bounds.levelCount());
        assertTrue(bounds.whole().maximum() >= 8123);
        assertTrue(bounds.whole().minimum() <= -6123);
        var corner = bounds.query(width - 2, height - 2, width - 2, height - 2);
        assertTrue(corner.maximum() >= 8123);
        var upload = FloatBuffer.allocate(bounds.width(1) * bounds.height(1) * 4);
        bounds.writeRgba(1, upload);
        assertTrue(upload.get(upload.capacity() - 3) >= 8123);
        for (int i = 2; i < upload.capacity(); i += 4) {
            assertEquals(0, upload.get(i)); assertEquals(0, upload.get(i + 1));
        }
    }

    @Test
    void rectangleBoundsEncloseIndependentDoubleAndBinary32BilinearPaths() {
        int width = 33, height = 17;
        float[] values = new float[width * height * 4];
        var random = new Random(0x424F554E44L);
        for (int i = 0; i < width * height; i++) { values[i * 4] = random.nextFloat(-7000, 9000); }
        var bounds = ContinentalHeightBounds.fromRgba(width, height, values, () -> false);
        for (int query = 0; query < 1000; query++) {
            int x0 = random.nextInt(width - 1), x1 = random.nextInt(x0, width - 1);
            int y0 = random.nextInt(height - 1), y1 = random.nextInt(y0, height - 1);
            var interval = bounds.query(x0, y0, x1, y1);
            // Enumerate every actual contributing vertex, including all four rectangle edges.
            for (int y = y0; y <= y1 + 1; y++) {
                for (int x = x0; x <= x1 + 1; x++) { inside(values[(y * width + x) * 4], interval); }
            }
            for (int sample = 0; sample < 64; sample++) {
                int x = random.nextInt(x0, x1 + 1), y = random.nextInt(y0, y1 + 1);
                float a = values[(y * width + x) * 4], b = values[(y * width + x + 1) * 4];
                float c = values[((y + 1) * width + x) * 4], d = values[((y + 1) * width + x + 1) * 4];
                float u = sample % 4 == 0 ? 0 : sample % 4 == 1 ? 1 : random.nextFloat();
                float v = random.nextFloat();
                inside((1.0 - v) * ((1.0 - u) * a + u * b) + v * ((1.0 - u) * c + u * d), interval);
                inside(blend(blend(a, b, u), blend(c, d, u), v), interval);
                inside(Math.fma(v, Math.fma(u, d - c, c) - Math.fma(u, b - a, a), Math.fma(u, b - a, a)), interval);
            }
        }
    }

    @Test
    void sourceMutationCannotChangePublishedBoundsAndCancellationRejectsPublication() {
        float[] values = new float[9 * 5 * 4];
        values[0] = 7;
        var bounds = ContinentalHeightBounds.fromRgba(9, 5, values, () -> false);
        float old = bounds.whole().maximum();
        values[0] = 9000;
        assertEquals(old, bounds.whole().maximum());
        assertThrows(CancellationException.class, () -> ContinentalHeightBounds.fromRgba(9, 5, values, () -> true));
        values[0] = Float.MAX_VALUE;
        assertThrows(IllegalArgumentException.class, () -> ContinentalHeightBounds.fromRgba(9, 5, values, () -> false));
        values[0] = Float.NaN;
        assertThrows(IllegalArgumentException.class, () -> ContinentalHeightBounds.fromRgba(9, 5, values, () -> false));
        assertThrows(IllegalArgumentException.class, () -> bounds.query(0, 0, 8, 3));
    }

    @Test
    void maximumPublicGlobeWidthAndIndependentMapContractRemainSupported() {
        int width = 2049, height = 3;
        float[] values = new float[width * height * 4];
        values[(width - 1) * 4] = 9001;
        var hierarchy = ContinentalHeightBounds.fromRgba(width, height, values, () -> false);
        assertEquals(11, hierarchy.levelCount());
        assertTrue(hierarchy.query(width - 2, 0, width - 2, 1).maximum() >= 9001);
        var terrain = new ContinentalTerrain(1, ContinentalTerrain.SEED);
        var unsupported = ContinentalMap.globe(terrain, 7, () -> false);
        assertEquals(13, unsupported.width());
        assertTrue(unsupported.bounds().isEmpty(), "A previously valid odd map must retain its ordinary fallback");
    }

    @Test
    void fullMaximumGridRetainsOppositeCornersAndRejectsCancelledWork() {
        int width = 2049, height = 1025;
        float[] values = new float[width * height * 4];
        values[(width - 1) * 4] = -6999;
        values[((height - 1) * width) * 4] = 8999;
        var bounds = ContinentalHeightBounds.fromRgba(width, height, values, () -> false);
        assertEquals(11, bounds.levelCount());
        assertTrue(bounds.query(width - 2, 0, width - 2, 0).minimum() <= -6999);
        assertTrue(bounds.query(0, height - 2, 0, height - 2).maximum() >= 8999);
        assertEquals(1, bounds.width(11)); assertEquals(1, bounds.height(11));
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(CancellationException.class, () -> ContinentalHeightBounds.fromRgba(width, height, values,
                () -> calls.incrementAndGet() > 20));
        assertThrows(IllegalArgumentException.class, () -> bounds.writeRgba(1, FloatBuffer.allocate(1)));
        assertThrows(IllegalArgumentException.class, () -> ContinentalHeightBounds.fromRgba(4, 3, new float[48], () -> false));
        assertThrows(IllegalArgumentException.class, () -> ContinentalHeightBounds.fromRgba(3, 3, null, () -> false));
    }

    private static float blend(float a, float b, float weight) { return a + (b - a) * weight; }

    private static void inside(double sample, ContinentalHeightBounds.Bounds bounds) {
        assertTrue(Double.isFinite(sample) && sample >= bounds.minimum() && sample <= bounds.maximum(),
                () -> "Original bilinear sample " + sample + " escapes " + bounds);
    }
}
