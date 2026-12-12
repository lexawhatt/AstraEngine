package dev.lexawhatt.astraengine.verification;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.function.Consumer;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.StackTrace;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

/** Native verification only. Correlates CPU samples with frames and asynchronous GPU timestamp pairs. */
final class FlightFrameProfile {
    private static final int QUERY_PAIRS = 16;
    private final Recording recording = new Recording();
    private final ArrayDeque<Pair> available = new ArrayDeque<>();
    private final ArrayDeque<Pair> pending = new ArrayDeque<>();
    private final Consumer<RenderFrameEvent.Pre> pre = event -> beginDraw();
    private Pair active;
    private long beginNanos;

    FlightFrameProfile() {
        recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(5));
        recording.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(5));
        recording.enable("jdk.GCPhasePause");
        recording.enable("jdk.ObjectAllocationSample").with("throttle", "150/s");
        recording.enable("minecraft.ChunkGeneration");
        recording.enable("minecraft.ChunkRegionRead");
        recording.enable("minecraft.ChunkRegionWrite");
        recording.enable(Frame.class);
        recording.enable(GpuSpan.class);
        recording.start();
        for (int i = 0; i < QUERY_PAIRS; i++) {
            available.add(new Pair());
        }
        NeoForge.EVENT_BUS.addListener(pre);
    }

    private void beginDraw() {
        collect();
        active = available.pollFirst();
        if (active != null) {
            GL33.glQueryCounter(active.start, GL33.GL_TIMESTAMP);
        }
        beginNanos = System.nanoTime();
    }

    void endDraw(int body, int stage, int frameIndex, boolean dimensionChanged, long intervalNanos) {
        if (active != null) {
            GL33.glQueryCounter(active.end, GL33.GL_TIMESTAMP);
            active.body = body;
            active.stage = stage;
            active.frameIndex = frameIndex;
            pending.add(active);
            active = null;
        }
        if (frameIndex >= 0) {
            Frame frame = new Frame();
            frame.body = body;
            frame.stage = stage;
            frame.frameIndex = frameIndex;
            frame.dimensionChanged = dimensionChanged;
            frame.intervalNanos = intervalNanos;
            frame.renderNanos = System.nanoTime() - beginNanos;
            frame.commit();
        }
    }

    private void collect() {
        while (!pending.isEmpty() && GL15.glGetQueryObjecti(pending.element().end, GL15.GL_QUERY_RESULT_AVAILABLE) != 0) {
            Pair pair = pending.remove();
            if (pair.frameIndex >= 0) {
                GpuSpan event = new GpuSpan();
                event.body = pair.body;
                event.stage = pair.stage;
                event.frameIndex = pair.frameIndex;
                event.elapsedNanos = GL33.glGetQueryObjecti64(pair.end, GL15.GL_QUERY_RESULT)
                        - GL33.glGetQueryObjecti64(pair.start, GL15.GL_QUERY_RESULT);
                event.commit();
            }
            available.add(pair);
        }
    }

    void finish(Path path) throws IOException {
        NeoForge.EVENT_BUS.unregister(pre);
        collect();
        available.addAll(pending);
        if (active != null) {
            available.add(active);
        }
        for (Pair pair : available) {
            GL15.glDeleteQueries(pair.start);
            GL15.glDeleteQueries(pair.end);
        }
        recording.stop();
        try (recording) {
            recording.dump(path);
        }
    }

    private static final class Pair {
        final int start = GL15.glGenQueries();
        final int end = GL15.glGenQueries();
        int body;
        int stage;
        int frameIndex;
    }

    @Name("astra.FlightFrame")
    @StackTrace(false)
    static final class Frame extends Event {
        int body;
        int stage;
        int frameIndex;
        boolean dimensionChanged;
        long intervalNanos;
        long renderNanos;
    }

    @Name("astra.FlightGpuSpan")
    @StackTrace(false)
    static final class GpuSpan extends Event {
        int body;
        int stage;
        int frameIndex;
        long elapsedNanos;
    }
}
