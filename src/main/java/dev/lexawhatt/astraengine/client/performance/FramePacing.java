package dev.lexawhatt.astraengine.client.performance;

import java.util.Arrays;

/** Wall-clock intervals between successive completed client frames, with bounded primitive storage. */
final class FramePacing {
    static final int LIMIT = 131_072;
    private final long[] nanos = new long[LIMIT];
    private int count;

    void add(long elapsed) {
        if (elapsed <= 0 || full()) { throw new IllegalArgumentException("Invalid frame sample"); }
        nanos[count++] = elapsed;
    }

    boolean full() { return count == LIMIT; }
    int count() { return count; }
    long interval(int index) { return nanos[index]; }

    record Summary(int frames, double seconds, double averageFps, double p50Ms, double p95Ms,
                   double p99Ms, double longestMs, int over30FpsBudget, int over45FpsBudget) { }

    Summary summary() {
        if (count == 0) { return new Summary(0, 0, 0, 0, 0, 0, 0, 0, 0); }
        long[] sorted = Arrays.copyOf(nanos, count);
        Arrays.sort(sorted);
        double seconds = Arrays.stream(sorted).sum() / 1e9;
        int over30 = 0, over45 = 0;
        for (long frame : sorted) {
            if (frame > 1_000_000_000L / 30) { over30++; }
            if (frame > 1_000_000_000L / 45) { over45++; }
        }
        return new Summary(count, seconds, count / seconds, percentile(sorted, .50), percentile(sorted, .95),
                percentile(sorted, .99), sorted[count - 1] / 1e6, over30, over45);
    }

    private static double percentile(long[] sorted, double fraction) {
        return sorted[(int) Math.ceil(sorted.length * fraction) - 1] / 1e6;
    }
}
