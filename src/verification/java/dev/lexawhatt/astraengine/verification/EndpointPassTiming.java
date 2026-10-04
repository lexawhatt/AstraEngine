package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

/** Verification-owned, disjoint draw timestamps. Never blocks waiting for a GPU result. */
final class EndpointPassTiming implements AutoCloseable {
    enum Pass { BASE, CLOUD, RESOLVE }
    private record Pending(long frame, int[] ids) { }
    private record Sample(long frame, double base, double cloud, double resolve, double gaps, double span) { }

    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private final List<Sample> samples = new ArrayList<>();
    private Pending active;
    private int nextPoint;
    private long frameSequence;
    private int discarded;
    private int budgetSkipped;
    private boolean closed;

    EndpointPassTiming() {
        require(GL15.glGetQueryi(GL33.GL_TIMESTAMP, GL15.GL_QUERY_COUNTER_BITS) > 0,
                "GPU timestamp queries are unavailable");
    }

    ShaderInstance shader(ResourceProvider provider, String name, Pass pass) throws IOException {
        return new TimedShader(provider, name, pass);
    }

    void beginFrame(boolean enabled, boolean endpoint) {
        require(!closed && active == null, "Endpoint timing frame overlapped or used a closed owner");
        collect();
        frameSequence++;
        if (!enabled) { return; }
        if (pending.size() >= 64 || samples.size() + pending.size() >= 2048) { budgetSkipped++; return; }
        int[] ids = new int[endpoint ? 6 : 2];
        try {
            for (int i = 0; i < ids.length; i++) {
                ids[i] = GL15.glGenQueries();
                require(ids[i] != 0, "Could not allocate endpoint timestamp query");
            }
        } catch (RuntimeException failure) {
            for (int id : ids) { if (id != 0) { GL15.glDeleteQueries(id); } }
            throw failure;
        }
        active = new Pending(frameSequence, ids);
        nextPoint = 0;
    }

    private void point(Pass pass, boolean finish) {
        if (active == null) { return; }
        int index = pass.ordinal() * 2 + (finish ? 1 : 0);
        require(index == nextPoint && index < active.ids.length,
                "Endpoint draw stages overlapped, repeated or arrived out of order");
        GL33.glQueryCounter(active.ids[index], GL33.GL_TIMESTAMP);
        nextPoint++;
    }

    void endFrame() {
        if (active == null) { return; }
        require(nextPoint == active.ids.length, "Endpoint timing missed an expected draw stage");
        pending.addLast(active);
        active = null;
    }

    void abortFrame() {
        if (active == null) { return; }
        delete(active);
        active = null;
        discarded++;
    }

    private void collect() {
        while (!pending.isEmpty()) {
            Pending frame = pending.getFirst();
            if (GL15.glGetQueryObjecti(frame.ids[frame.ids.length - 1], GL15.GL_QUERY_RESULT_AVAILABLE) == 0) { break; }
            pending.removeFirst();
            try {
                long[] t = new long[frame.ids.length];
                for (int i = 0; i < t.length; i++) {
                    t[i] = GL33.glGetQueryObjectui64(frame.ids[i], GL15.GL_QUERY_RESULT);
                    require(i == 0 || t[i] >= t[i - 1], "Endpoint GPU timestamps are not ordered");
                }
                double base = (t[1] - t[0]) / 1e6;
                double cloud = t.length == 6 ? (t[3] - t[2]) / 1e6 : 0;
                double resolve = t.length == 6 ? (t[5] - t[4]) / 1e6 : 0;
                double gaps = t.length == 6 ? ((t[2] - t[1]) + (t[4] - t[3])) / 1e6 : 0;
                samples.add(new Sample(frame.frame, base, cloud, resolve, gaps, (t[t.length - 1] - t[0]) / 1e6));
            } finally { delete(frame); }
        }
    }

    String report(Path directory, String name, boolean required) throws IOException {
        collect();
        StringBuilder result = new StringBuilder();
        result.append(name).append(" disjointTimestampFrames=").append(samples.size())
                .append(" pendingDiscardedAtWindowEnd=").append(pending.size())
                .append(" aborted=").append(discarded).append(" budgetSkippedFrames=").append(budgetSkipped)
                .append(" scope=draw-after-apply-before-clear noBlockingReads=true\n");
        StringBuilder csv = new StringBuilder("frame,base_ms,cloud_ms,resolve_ms,interpass_ms,span_ms\n");
        for (Sample sample : samples) {
            csv.append(String.format(Locale.ROOT, "%d,%.9f,%.9f,%.9f,%.9f,%.9f%n", sample.frame,
                    sample.base, sample.cloud, sample.resolve, sample.gaps, sample.span));
        }
        Files.writeString(directory.resolve(name + "-pass-timing.csv"), csv, StandardOpenOption.CREATE_NEW);
        if (!samples.isEmpty()) {
            result.append(summary(name, "baseGpu", samples.stream().mapToDouble(Sample::base).toArray()));
            result.append(summary(name, "cloudGpu", samples.stream().mapToDouble(Sample::cloud).toArray()));
            result.append(summary(name, "resolveGpu", samples.stream().mapToDouble(Sample::resolve).toArray()));
            result.append(summary(name, "interpassGpu", samples.stream().mapToDouble(Sample::gaps).toArray()));
            result.append(summary(name, "endpointSpanGpu", samples.stream().mapToDouble(Sample::span).toArray()));
        }
        String report = result.toString();
        Files.writeString(directory.resolve(name + "-pass-timing.txt"), report, StandardOpenOption.CREATE_NEW);
        try {
            require(!required || samples.size() >= 20, "Insufficient actual endpoint pass timing samples");
            return report;
        } finally { reset(); }
    }

    private static String summary(String name, String metric, double[] values) {
        Arrays.sort(values);
        return String.format(Locale.ROOT, "%s %s n=%d p50=%.6fms p95=%.6fms p99=%.6fms max=%.6fms%n", name,
                metric, values.length, values[values.length / 2], values[(int) Math.ceil(values.length * .95) - 1],
                values[(int) Math.ceil(values.length * .99) - 1], values[values.length - 1]);
    }

    void reset() {
        require(active == null, "Cannot reset during an endpoint draw");
        while (!pending.isEmpty()) { delete(pending.removeFirst()); }
        samples.clear();
        discarded = 0;
        budgetSkipped = 0;
    }

    private static void delete(Pending frame) { for (int id : frame.ids) { GL15.glDeleteQueries(id); } }
    private static void require(boolean value, String message) { if (!value) { throw new IllegalStateException(message); } }

    @Override public void close() {
        if (closed) { return; }
        abortFrame();
        reset();
        closed = true;
    }

    private final class TimedShader extends ShaderInstance {
        private final Pass pass;
        TimedShader(ResourceProvider provider, String name, Pass pass) throws IOException {
            super(provider, ResourceLocation.fromNamespaceAndPath("astraengine_verify", name), DefaultVertexFormat.POSITION);
            this.pass = pass;
        }
        @Override public void apply() { super.apply(); point(pass, false); }
        @Override public void clear() {
            try { point(pass, true); } finally { super.clear(); }
        }
    }
}
