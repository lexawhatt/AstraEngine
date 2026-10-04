package dev.lexawhatt.astraengine.client.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContinentalSurfaceCacheTest {
    @Test
    void keepsGroundResolutionAndExtendsOrbitalCoverageWithinItsFixedBudget() {
        for (double altitude : new double[] {-7000, 0, 1000}) {
            assertEquals(1, ContinentalSurfaceCache.detailScale(altitude, 1));
        }
        assertEquals(8, ContinentalSurfaceCache.detailScale(100200, 1));
        assertEquals(16, ContinentalSurfaceCache.detailScale(519999, 1));
        int previous = 1;
        for (int altitude = 0; altitude <= 520000; altitude += 1000) {
            int scale = ContinentalSurfaceCache.detailScale(altitude, previous);
            assertTrue(scale >= previous && scale <= 16);
            assertEquals(1, Integer.bitCount(scale));
            previous = scale;
        }
    }

    @Test
    void reversalsNearAHeightThresholdRetainTheInstalledScale() {
        assertEquals(1, ContinentalSurfaceCache.detailScale(2000, 1));
        assertEquals(2, ContinentalSurfaceCache.detailScale(3000, 1));
        int previous = 2;
        for (double altitude : new double[] {2000, 2200, 1800, 2100, 1900}) {
            previous = ContinentalSurfaceCache.detailScale(altitude, previous);
            assertEquals(2, previous);
        }
        assertEquals(1, ContinentalSurfaceCache.detailScale(1000, previous));
    }

    @Test
    void rejectsInvalidHistoryOrAltitudeBeforeScheduling() {
        assertThrows(IllegalArgumentException.class, () -> ContinentalSurfaceCache.detailScale(Double.NaN, 1));
        assertThrows(IllegalArgumentException.class, () -> ContinentalSurfaceCache.detailScale(Double.POSITIVE_INFINITY, 1));
        for (int scale : new int[] {0, 3, 32}) {
            assertThrows(IllegalArgumentException.class, () -> ContinentalSurfaceCache.detailScale(0, scale));
        }
    }
}
