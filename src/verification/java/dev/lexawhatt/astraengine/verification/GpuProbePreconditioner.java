package dev.lexawhatt.astraengine.verification;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

/** Staged verification-only workload preconditioning; not a production render-loop service. */
final class GpuProbePreconditioner {
    private static final int PAIRS_PER_BATCH = 8;
    private static final int MAX_BATCHES = 256;
    private static final long MIN_WALL_NANOS = 1_000_000_000L;
    private static final long MAX_WALL_NANOS = 3_000_000_000L;
    private static final long MIN_INTERVAL_NANOS = 500_000_000L;
    private static final double MAX_SPREAD = 1.10;

    private GpuProbePreconditioner() { }

    static Result run(Work first, Work second) throws Exception {
        if (GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) != 0) {
            throw new IllegalStateException("GPU preconditioning cannot nest elapsed queries");
        }
        if (GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_QUERY_COUNTER_BITS) == 0) {
            throw new IllegalStateException("GPU preconditioning requires nonzero elapsed-query counter bits");
        }
        int[][] ids = new int[2][PAIRS_PER_BATCH * 2];
        var pending = new ArrayDeque<Batch>();
        var completed = new ArrayList<Sample>();
        Work[] work = {first, second};
        long started = System.nanoTime();
        long intervalNanos = 0;
        int submitted = 0;
        String reason = "BUDGET_EXHAUSTED";
        try {
            for (int[] pool : ids) {
                for (int i = 0; i < pool.length; i++) { pool[i] = GL15.glGenQueries(); }
            }
            // The next batch is queued before reading the previous one. Reads never poll in a loop.
            pending.add(submit(submitted++, ids[0], work));
            pending.add(submit(submitted++, ids[1], work));
            while (!pending.isEmpty()) {
                Batch batch = pending.removeFirst();
                Sample sample = collect(batch); completed.add(sample); intervalNanos += sample.elapsedNanos();
                long wallNanos = System.nanoTime() - started;
                boolean enough = wallNanos >= MIN_WALL_NANOS && intervalNanos >= MIN_INTERVAL_NANOS;
                if (enough && spread(completed) <= MAX_SPREAD) { reason = "SETTLED"; break; }
                if (wallNanos >= MAX_WALL_NANOS || submitted >= MAX_BATCHES) { break; }
                pending.add(submit(submitted++, batch.ids(), work));
            }
            // Include all already submitted work in the final report and stability assessment.
            while (!pending.isEmpty()) {
                Sample sample = collect(pending.removeFirst());
                completed.add(sample); intervalNanos += sample.elapsedNanos();
            }
            long wallNanos = System.nanoTime() - started;
            double finalSpread = spread(completed);
            boolean settled = wallNanos >= MIN_WALL_NANOS && intervalNanos >= MIN_INTERVAL_NANOS
                    && finalSpread <= MAX_SPREAD;
            if (reason.equals("SETTLED") && !settled) { reason = "UNSETTLED_AFTER_DRAIN"; }
            if (settled) { reason = "SETTLED"; }
            var rows = new StringBuilder("batch,pairs,variant0_median_ms,variant1_median_ms,elapsed_ms\n");
            for (Sample sample : completed) {
                rows.append(String.format(Locale.ROOT, "%d,%d,%.6f,%.6f,%.6f%n", sample.index(),
                        PAIRS_PER_BATCH, sample.firstMedianNanos() / 1_000_000.0,
                        sample.secondMedianNanos() / 1_000_000.0, sample.elapsedNanos() / 1_000_000.0));
            }
            return new Result(settled, reason, wallNanos / 1_000_000.0, intervalNanos / 1_000_000.0,
                    completed.size() * PAIRS_PER_BATCH, finalSpread, rows.toString());
        } finally {
            for (int[] pool : ids) {
                for (int id : pool) { if (id != 0) { GL15.glDeleteQueries(id); } }
            }
        }
    }

    private static Batch submit(int index, int[] ids, Work[] work) throws Exception {
        for (int pair = 0; pair < PAIRS_PER_BATCH; pair++) {
            for (int order = 0; order < 2; order++) {
                int variant = Math.floorMod(index * PAIRS_PER_BATCH + pair + order, 2);
                GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, ids[pair * 2 + variant]);
                try { work[variant].run(); } finally { GL15.glEndQuery(GL33.GL_TIME_ELAPSED); }
            }
        }
        return new Batch(index, ids);
    }

    private static Sample collect(Batch batch) {
        long[][] nanos = new long[2][PAIRS_PER_BATCH];
        long total = 0;
        for (int pair = 0; pair < PAIRS_PER_BATCH; pair++) {
            for (int variant = 0; variant < 2; variant++) {
                long elapsed = GL33.glGetQueryObjectui64(batch.ids()[pair * 2 + variant], GL15.GL_QUERY_RESULT);
                if (elapsed <= 0) { throw new IllegalStateException("GPU preconditioning returned an invalid interval"); }
                nanos[variant][pair] = elapsed; total = Math.addExact(total, elapsed);
            }
        }
        for (long[] values : nanos) { Arrays.sort(values); }
        return new Sample(batch.index(), (nanos[0][3] + nanos[0][4]) * .5,
                (nanos[1][3] + nanos[1][4]) * .5, total);
    }

    private static double spread(List<Sample> completed) {
        if (completed.size() < 3) { return Double.POSITIVE_INFINITY; }
        double firstMin = Double.POSITIVE_INFINITY, secondMin = Double.POSITIVE_INFINITY;
        double firstMax = 0, secondMax = 0;
        for (int i = completed.size() - 3; i < completed.size(); i++) {
            Sample sample = completed.get(i);
            firstMin = Math.min(firstMin, sample.firstMedianNanos());
            firstMax = Math.max(firstMax, sample.firstMedianNanos());
            secondMin = Math.min(secondMin, sample.secondMedianNanos());
            secondMax = Math.max(secondMax, sample.secondMedianNanos());
        }
        return Math.max(firstMax / firstMin, secondMax / secondMin);
    }

    static Blocks measuredBlocks(double[] chronologicalValues) {
        if (chronologicalValues.length != 24) {
            throw new IllegalArgumentException("GPU block summary requires 24 chronological samples");
        }
        double min = Double.POSITIVE_INFINITY, max = 0;
        StringBuilder text = new StringBuilder("six-sample block medians ms=");
        for (int block = 0; block < 4; block++) {
            double[] values = Arrays.copyOfRange(chronologicalValues, block * 6, block * 6 + 6);
            Arrays.sort(values); double median = (values[2] + values[3]) * .5;
            min = Math.min(min, median); max = Math.max(max, median);
            if (block > 0) { text.append(','); }
            text.append(String.format(Locale.ROOT, "%.6f", median));
        }
        double spread = max / min;
        text.append(String.format(Locale.ROOT, ";spread=%.6f;stable=%s", spread, spread <= MAX_SPREAD));
        return new Blocks(spread <= MAX_SPREAD, text.toString());
    }

    record Result(boolean settled, String reason, double wallMilliseconds, double intervalMilliseconds,
                  int pairs, double trailingSpread, String batchCsv) {
        String summary() {
            return String.format(Locale.ROOT,
                    "Precondition status=%s;wall=%.3fms;elapsed-interval-sum=%.3fms;pairs=%d;trailing-spread=%.6f. "
                    + "Minimum wall=1000ms,interval-sum=500ms;three batch max/min<=1.10;wall cap=3000ms "
                    + "checked between batches,plus bounded pending drain. No clock-lock inference.%n",
                    reason, wallMilliseconds, intervalMilliseconds, pairs, trailingSpread);
        }
    }
    record Blocks(boolean stable, String summary) { }
    private record Batch(int index, int[] ids) { }
    private record Sample(int index, double firstMedianNanos, double secondMedianNanos, long elapsedNanos) { }
    @FunctionalInterface interface Work { void run() throws Exception; }
}
