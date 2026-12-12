package dev.lexawhatt.astraengine.client.performance;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FramePacingTest {
    @Test
    void emptyCaptureAndRareStallsUseActualElapsedTime() {
        var capture = new FramePacing();
        assertEquals(0, capture.summary().frames());
        for (int i = 0; i < 95; i++) { capture.add(20_000_000); }
        for (int i = 0; i < 4; i++) { capture.add(33_333_333); }
        capture.add(100_000_000);
        var summary = capture.summary();
        assertEquals(20, summary.p95Ms());
        assertEquals(33.333333, summary.p99Ms(), .000001);
        assertEquals(100, summary.longestMs());
        assertEquals(1, summary.over30FpsBudget());
        assertEquals(5, summary.over45FpsBudget());
        assertEquals(100 / 2.133333332, summary.averageFps(), 1e-9);
        assertFalse(capture.full());
    }
}
