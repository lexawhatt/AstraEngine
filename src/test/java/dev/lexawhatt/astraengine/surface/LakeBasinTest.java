package dev.lexawhatt.astraengine.surface;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LakeBasinTest {
    @Test
    void eachSurveyedBasinKeepsItsStageOrDrainsContinuouslyToTheHistoricalRiver() {
        var previous = new ContinentalTerrain(5, ContinentalTerrain.SEED);
        var current = new ContinentalTerrain(6, ContinentalTerrain.SEED);
        var rivers = previous.rivers().orElseThrow();
        var basins = LakeBasin.prepare(previous.seed(), rivers, FloodplainLake.prepare(rivers, previous.seed()));
        int open = 0, closed = 0;
        for (var basin : basins) {
            if (basin == null) { continue; }
            var bottom = basin.point(basin.bottom);
            var lake = current.sample(bottom);
            assertFalse(previous.sample(bottom).water());
            assertTrue(lake.lake() && lake.waterMeters() > lake.heightMeters() + 1);
            assertEquals(basin.level, lake.waterMeters(), 1e-6);
            assertTrue(lake.moisture() >= previous.sample(bottom).moisture());
            var mouth = basin.point(basin.mouth);
            assertTrue(current.sample(mouth).river());
            assertEquals(previous.sample(mouth), current.sample(mouth));
            if (basin.level < basin.spill) {
                closed++;
                assertFalse(current.sample(basin.point(basin.saddle)).water());
                assertEquals(-1, basin.nextOutletNode(basin.saddle));
                continue;
            }
            open++;
            double head = basin.spill;
            int node = basin.saddle;
            while (node != basin.mouth) {
                int next = basin.nextOutletNode(node);
                assertTrue(next >= 0);
                for (int part = 0; part <= 16; part++) {
                    double t = part / 16.0;
                    var sample = current.sample(basin.outletPoint(node, t));
                    assertTrue(sample.freshwater());
                    assertTrue(sample.waterMeters() <= head + .01);
                    head = sample.waterMeters();
                }
                node = next;
            }
        }
        assertTrue(open > 0 && closed > 0);
    }
}
