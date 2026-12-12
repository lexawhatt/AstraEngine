package dev.lexawhatt.astraengine.surface;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FloodplainLakeTest {
    @Test
    void standingWaterFollowsAbandonedChannelAndPreservesActiveRiverAndDryNeck() {
        var previous = new ContinentalTerrain(4, ContinentalTerrain.SEED);
        var current = new ContinentalTerrain(5, ContinentalTerrain.SEED);
        var lake = FloodplainLake.prepare(previous.rivers().orElseThrow(), ContinentalTerrain.SEED)[21257];
        assertNotNull(lake);
        for (double angle : new double[]{0, .4, 1, Math.PI / 2, 2.7, Math.PI}) {
            var normal = lake.arcPoint(angle);
            var sample = current.sample(normal);
            assertFalse(previous.sample(normal).water());
            assertTrue(sample.lake() && sample.freshwater() && !sample.river());
            assertEquals(lake.head(), sample.waterMeters(), 1e-6);
            assertTrue(sample.waterMeters() - sample.heightMeters() >= 1.99);
        }
        var neck = lake.origin().add(lake.across().multiply(lake.offset() / ContinentalTerrain.RADIUS_METERS));
        assertFalse(current.sample(neck.normalized()).water());
        assertTrue(current.sample(lake.origin()).river());
        assertEquals(previous.sample(lake.origin()), current.sample(lake.origin()));
    }
}
