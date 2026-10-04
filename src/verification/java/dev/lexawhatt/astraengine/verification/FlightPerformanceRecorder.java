package dev.lexawhatt.astraengine.verification;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

/** Bounded native recorder. It never renders, reads pixels, waits for a GPU query, or writes during a window. */
final class FlightPerformanceRecorder implements AutoCloseable {
    private static final int MAX_FRAMES = 524_288;
    private static final int MAX_TICKS = 8_192;
    private static final int QUERY_PAIRS = 64;
    private final long[] frameAt = new long[MAX_FRAMES];
    private final long[] frameDelta = new long[MAX_FRAMES];
    private final long[] renderWall = new long[MAX_FRAMES];
    private final int[] frameFlags = new int[MAX_FRAMES];
    private final long[] tickAt = new long[MAX_TICKS];
    private final long[] tickDelta = new long[MAX_TICKS];
    private final int[] queryStart = new int[QUERY_PAIRS];
    private final int[] queryEnd = new int[QUERY_PAIRS];
    private final int[] queryFrame = new int[QUERY_PAIRS];
    private final boolean[] queryPending = new boolean[QUERY_PAIRS];
    private final long[] gpuAt = new long[MAX_FRAMES / 8 + QUERY_PAIRS];
    private final long[] gpuNanos = new long[gpuAt.length];
    private final int[] gpuFrame = new int[gpuAt.length];
    private volatile boolean measuring;
    private volatile long started;
    private volatile RuntimeException failure;
    private long previousFrame, finished, gcStart, allocationStart, renderStarted;
    private long monitorTotal, monitorMax;
    private int monitorSamples;
    private long gcEnd, allocationEnd;
    private int frameCount, tickCount, gpuCount, activeQuery = -1, droppedQueries;
    private String name;
    private Instant utc;

    FlightPerformanceRecorder() {
        for (int i = 0; i < QUERY_PAIRS; i++) {
            queryStart[i] = GL15.glGenQueries();
            queryEnd[i] = GL15.glGenQueries();
        }
    }

    synchronized void begin(String name) {
        if (measuring || pendingQueries()) { throw new IllegalStateException("Previous performance window has not retired"); }
        this.name = name;
        utc = Instant.now();
        frameCount = 0; tickCount = 0; gpuCount = 0; droppedQueries = 0;
        previousFrame = 0; failure = null;
        renderStarted = 0; monitorTotal = 0; monitorMax = 0; monitorSamples = 0;
        gcStart = gcMillis(); allocationStart = allocatedBytes();
        started = System.nanoTime();
        measuring = true;
    }

    void beforeFrame() {
        renderStarted = measuring ? System.nanoTime() : 0;
        if (!measuring || activeQuery >= 0 || frameCount % 8 != 0) { return; }
        for (int i = 0; i < QUERY_PAIRS; i++) {
            if (!queryPending[i]) {
                queryFrame[i] = frameCount;
                GL33.glQueryCounter(queryStart[i], GL33.GL_TIMESTAMP);
                activeQuery = i;
                return;
            }
        }
        droppedQueries++;
    }

    void afterFrame(int flags) {
        long now = System.nanoTime();
        if (activeQuery >= 0) {
            GL33.glQueryCounter(queryEnd[activeQuery], GL33.GL_TIMESTAMP);
            queryPending[activeQuery] = true;
            activeQuery = -1;
        }
        if (measuring) {
            if (frameCount == MAX_FRAMES) {
                failure = new IllegalStateException("Performance frame capacity exceeded");
            } else {
                frameAt[frameCount] = now - started;
                // First row remains in raw evidence, but is not a complete post-to-post interval.
                frameDelta[frameCount] = previousFrame == 0 ? -1 : now - previousFrame;
                renderWall[frameCount] = renderStarted == 0 ? -1 : now - renderStarted;
                frameFlags[frameCount++] = flags;
                previousFrame = now;
            }
        }
        collectQueries();
    }

    synchronized void serverTick(long tickStarted, long ended) {
        if (!measuring || tickStarted < started) { return; }
        if (tickCount == MAX_TICKS) {
            failure = new IllegalStateException("Performance server-tick capacity exceeded");
            return;
        }
        tickAt[tickCount] = ended - started;
        tickDelta[tickCount++] = ended - tickStarted;
    }

    synchronized void stop() {
        measuring = false;
        finished = System.nanoTime();
        gcEnd = gcMillis(); allocationEnd = allocatedBytes();
    }

    boolean measuring() { return measuring; }
    long elapsedNanos() { return System.nanoTime() - started; }
    long startedNanos() { return started; }
    RuntimeException failure() { return failure; }

    /** Require a complete frame span, including the closing slow frame, before the client tick stops recording. */
    boolean completedFrameSpan(long requiredNanos) {
        return frameCount >= 2 && frameAt[frameCount - 1] - frameAt[0] >= requiredNanos;
    }

    /** Reports one-Hz monitoring cost without subtracting it from observed frame/tick durations. */
    void monitoringCost(long nanos) {
        monitorSamples++; monitorTotal += nanos; monitorMax = Math.max(monitorMax, nanos);
    }

    void collectQueries() {
        for (int i = 0; i < QUERY_PAIRS; i++) {
            if (!queryPending[i] || GL15.glGetQueryObjecti(queryEnd[i], GL15.GL_QUERY_RESULT_AVAILABLE) == 0) { continue; }
            long begin = GL33.glGetQueryObjectui64(queryStart[i], GL15.GL_QUERY_RESULT);
            long end = GL33.glGetQueryObjectui64(queryEnd[i], GL15.GL_QUERY_RESULT);
            if (gpuCount == gpuNanos.length) {
                failure = new IllegalStateException("Performance GPU sample capacity exceeded");
            } else {
                gpuFrame[gpuCount] = queryFrame[i];
                gpuAt[gpuCount] = System.nanoTime() - started;
                gpuNanos[gpuCount++] = end - begin;
            }
            queryPending[i] = false;
        }
    }

    boolean pendingQueries() {
        if (activeQuery >= 0) { return true; }
        for (boolean pending : queryPending) { if (pending) { return true; } }
        return false;
    }

    synchronized String write(Path directory, boolean complete) throws IOException {
        if (measuring) { throw new IllegalStateException("Performance evidence write attempted inside measured window"); }
        var rows = new StringBuilder("frame,post_seconds,post_delta_ms,cpu_render_wall_ms,flags\n");
        for (int i = 0; i < frameCount; i++) {
            rows.append(i).append(',').append(frameAt[i] / 1e9).append(',')
                    .append(frameDelta[i] < 0 ? -1 : frameDelta[i] / 1e6).append(',')
                    .append(renderWall[i] < 0 ? -1 : renderWall[i] / 1e6).append(',').append(frameFlags[i]).append('\n');
        }
        Files.writeString(directory.resolve(name + "-frames.csv"), rows);
        rows = new StringBuilder("sample,end_seconds,duration_ms\n");
        for (int i = 0; i < tickCount; i++) {
            rows.append(i).append(',').append(tickAt[i] / 1e9).append(',').append(tickDelta[i] / 1e6).append('\n');
        }
        Files.writeString(directory.resolve(name + "-server-ticks.csv"), rows);
        rows = new StringBuilder("frame,query_collected_seconds,gpu_render_scope_ms\n");
        for (int i = 0; i < gpuCount; i++) {
            rows.append(gpuFrame[i]).append(',').append(gpuAt[i] / 1e9).append(',').append(gpuNanos[i] / 1e6).append('\n');
        }
        Files.writeString(directory.resolve(name + "-gpu.csv"), rows);
        long[] frames = Arrays.stream(Arrays.copyOf(frameDelta, frameCount)).filter(value -> value >= 0).toArray();
        long[] render = Arrays.stream(Arrays.copyOf(renderWall, frameCount)).filter(value -> value >= 0).toArray();
        long span = frameCount < 2 ? 0 : frameAt[frameCount - 1] - frameAt[0];
        int invalidHostFrames = 0, unresolvedQueries = 0;
        for (int i = 0; i < frameCount; i++) { if ((frameFlags[i] & (4 | 8 | 32)) != 0) { invalidHostFrames++; } }
        for (boolean pending : queryPending) { if (pending) { unresolvedQueries++; } }
        var report = new StringBuilder("window=").append(name).append(" utc=").append(utc)
                .append(" monotonicStart=").append(started).append(" seconds=").append((finished - started) / 1e9)
                .append(" complete=").append(complete).append('\n')
                .append("completedFrameDelta ").append(summary(frames)).append('\n')
                .append("completedFrameSpanSeconds=").append(span / 1e9)
                .append(" initialPartialSeconds=").append(frameCount == 0 ? -1 : frameAt[0] / 1e9)
                .append(" finalPartialSeconds=").append(frameCount == 0 ? -1 : (finished - started - frameAt[frameCount - 1]) / 1e9).append('\n')
                .append("cpuGameRendererWall ").append(summary(render)).append('\n')
                .append("clientMonitoring samples=").append(monitorSamples).append(" totalMs=").append(monitorTotal / 1e6)
                .append(" maxMs=").append(monitorMax / 1e6).append('\n')
                .append("serverTick ").append(summary(Arrays.copyOf(tickDelta, tickCount))).append('\n')
                .append("gpuGameRendererScope ").append(summary(Arrays.copyOf(gpuNanos, gpuCount)))
                .append(" droppedQueries=").append(droppedQueries).append(" unresolvedQueries=").append(unresolvedQueries)
                .append(" invalidHostFrames=").append(invalidHostFrames).append('\n')
                .append("GC_ms=").append(gcEnd - gcStart).append(" allocatedBytes=")
                .append(allocationStart < 0 || allocationEnd < 0 ? -1 : allocationEnd - allocationStart).append('\n');
        for (double threshold : new double[] {22.22, 33.33, 50}) {
            report.append(clusters(frames, threshold)).append('\n');
        }
        boolean gate = complete && span >= 120_000_000_000L && invalidHostFrames == 0 && frames.length >= 120 && percentile(frames, .95) <= 16.67
                && percentile(frames, .99) <= 22.22;
        report.append("steadyFrameGate_p95_16.67_p99_22.22=").append(gate).append('\n')
                .append("GPU scope is RenderFrameEvent.Pre..Post around GameRenderer.render; it excludes swap/presentation.\n")
                .append("CPU render wall time includes driver waits and timestamp submission; it is not CPU busy time.\n")
                .append("GPU timestamp spans may include submission gaps. Monitoring stays in frame samples and is never subtracted.\n")
                .append("Frame deltas are adjacent Post events and retain intervening host ticks, swap, waits and stalls.\n")
                .append("Flags: 1=screen,2=overlay,4=unfocused,8=paused,16=route ReceivingLevelScreen,32=unexpected UI.\n")
                .append("All frames remain in results. Expected route receiving screens retain stalls; focus/pause/unexpected UI invalidate the gate.\n")
                .append("Timestamp queries sample every eighth frame; polling is availability-only and has no blocking GPU wait.\n");
        Files.writeString(directory.resolve(name + "-summary.txt"), report);
        return report.toString();
    }

    private static String clusters(long[] values, double thresholdMs) {
        int clusters = 0, count = 0, longest = 0, current = 0;
        double duration = 0, longestDuration = 0, currentDuration = 0;
        for (long value : values) {
            if (value / 1e6 > thresholdMs) {
                if (current == 0) { clusters++; }
                current++; count++; currentDuration += value / 1e6; duration += value / 1e6;
                longest = Math.max(longest, current); longestDuration = Math.max(longestDuration, currentDuration);
            } else { current = 0; currentDuration = 0; }
        }
        return "longFramesAboveMs=" + thresholdMs + " count=" + count + " clusters=" + clusters
                + " longestConsecutive=" + longest + " longestClusterMs=" + longestDuration + " totalMs=" + duration;
    }

    private static String summary(long[] values) {
        if (values.length == 0) { return "n=0 UNAVAILABLE"; }
        return String.format(Locale.ROOT, "n=%d median=%.4fms p95=%.4fms p99=%.4fms max=%.4fms",
                values.length, percentile(values, .5), percentile(values, .95), percentile(values, .99), percentile(values, 1));
    }

    private static double percentile(long[] values, double fraction) {
        if (values.length == 0) { return Double.POSITIVE_INFINITY; }
        long[] sorted = values.clone(); Arrays.sort(sorted);
        return sorted[Math.max(0, (int) Math.ceil(sorted.length * fraction) - 1)] / 1e6;
    }

    static long gcMillis() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(bean -> Math.max(0, bean.getCollectionTime())).sum();
    }

    static long allocatedBytes() {
        var bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof com.sun.management.ThreadMXBean allocation)
                || !allocation.isThreadAllocatedMemorySupported() || !allocation.isThreadAllocatedMemoryEnabled()) { return -1; }
        return allocation.getTotalThreadAllocatedBytes();
    }

    @Override public synchronized void close() {
        measuring = false;
        for (int i = 0; i < QUERY_PAIRS; i++) {
            GL15.glDeleteQueries(queryStart[i]); GL15.glDeleteQueries(queryEnd[i]);
        }
    }
}
