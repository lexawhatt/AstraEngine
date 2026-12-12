package dev.lexawhatt.astraengine.client.performance;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonWriter;
import com.mojang.blaze3d.platform.GlUtil;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.lexawhatt.astraengine.AstraEngine;
import dev.lexawhatt.astraengine.client.render.RenderOptions;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

/** User-initiated client frame recorder. A finished capture is transferred to an IO worker for local export. */
public final class PerformanceCheck {
    private static final Gson JSON = new Gson();
    private final RenderOptions options;
    private Capture active;
    private boolean saving;

    private record Segment(int firstInterval, String dimension, String preset, int width, int height, String state) { }
    private record JvmStats(long usedHeapBytes, long collections, long collectionMillis) {
        static JvmStats snapshot() {
            long collections = 0, millis = 0;
            for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
                collections += Math.max(0, gc.getCollectionCount());
                millis += Math.max(0, gc.getCollectionTime());
            }
            Runtime runtime = Runtime.getRuntime();
            return new JvmStats(runtime.totalMemory() - runtime.freeMemory(), collections, millis);
        }
    }

    private static final class Capture {
        final FramePacing frames = new FramePacing();
        final ArrayList<Segment> segments = new ArrayList<>();
        final JsonObject metadata;
        final JvmStats initialJvm;
        final int requestedSeconds;
        final long started;
        long previous;
        Segment last;

        Capture(JsonObject metadata, int seconds) {
            this.metadata = metadata;
            initialJvm = JvmStats.snapshot();
            requestedSeconds = seconds;
            started = System.nanoTime();
        }
    }

    public PerformanceCheck(RenderOptions options) { this.options = options; }
    public boolean recording() { return active != null; }
    public boolean saving() { return saving; }

    /** Starts a 5-300 second capture in a loaded world. Repeated requests preserve the ongoing capture. */
    public boolean start(int seconds) {
        var game = Minecraft.getInstance();
        if (seconds < 5 || seconds > 300) { throw new IllegalArgumentException("Recording duration must be 5..300 seconds"); }
        if (game.level == null || game.player == null || saving || active != null) { status(); return false; }
        active = new Capture(metadata(game), seconds);
        message("started", seconds);
        return true;
    }

    private static JsonObject metadata(Minecraft game) {
        var data = new JsonObject();
        data.addProperty("formatVersion", 1);
        data.addProperty("startedUtc", Instant.now().toString());
        data.addProperty("os", System.getProperty("os.name"));
        data.addProperty("osVersion", System.getProperty("os.version"));
        data.addProperty("architecture", System.getProperty("os.arch"));
        data.addProperty("java", System.getProperty("java.runtime.version"));
        data.addProperty("jvm", System.getProperty("java.vm.name"));
        data.addProperty("cpu", GlUtil.getCpuInfo());
        data.addProperty("logicalProcessors", Runtime.getRuntime().availableProcessors());
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean system) {
            data.addProperty("physicalMemoryBytes", system.getTotalMemorySize());
        }
        data.addProperty("maxHeapBytes", Runtime.getRuntime().maxMemory());
        data.addProperty("gpuVendor", GlUtil.getVendor());
        data.addProperty("gpuRenderer", GlUtil.getRenderer());
        data.addProperty("openGL", GlUtil.getOpenGLVersion());
        data.addProperty("minecraft", net.minecraft.SharedConstants.getCurrentVersion().getName());
        data.addProperty("graphicsMode", game.options.graphicsMode().get().name());
        data.addProperty("renderDistance", game.options.renderDistance().get());
        data.addProperty("simulationDistance", game.options.simulationDistance().get());
        data.addProperty("vsync", game.options.enableVsync().get());
        data.addProperty("fpsLimit", game.options.framerateLimit().get());
        data.addProperty("singleplayer", game.hasSingleplayerServer());
        var mods = new JsonObject();
        ModList.get().getMods().forEach(mod -> mods.addProperty(mod.getModId(), mod.getVersion().toString()));
        data.add("mods", mods);
        data.add("collectors", JSON.toJsonTree(ManagementFactory.getGarbageCollectorMXBeans().stream()
                .map(gc -> gc.getName()).toList()));
        return data;
    }

    /** Samples presented frame intervals, including loading, menus and pauses encountered during the run. */
    public void frame(RenderFrameEvent.Post event) {
        Capture capture = active;
        if (capture == null) { return; }
        long now = System.nanoTime();
        var game = Minecraft.getInstance();
        if (capture.previous != 0 && now > capture.previous) {
            String world = game.level == null ? "" : game.level.dimension().location().toString();
            String state = game.screen instanceof ReceivingLevelScreen ? "receiving_level"
                    : game.getOverlay() != null ? "overlay" : game.isPaused() ? "paused" : game.screen != null ? "screen" : "world";
            var window = game.getWindow();
            String preset = options.quality().name();
            Segment last = capture.last;
            if (last == null || !world.equals(last.dimension) || !state.equals(last.state) || !preset.equals(last.preset)
                    || last.width != window.getWidth() || last.height != window.getHeight()) {
                capture.last = new Segment(capture.frames.count(), world, preset, window.getWidth(), window.getHeight(), state);
                capture.segments.add(capture.last);
            }
            capture.frames.add(now - capture.previous);
        }
        capture.previous = now;
        if (capture.frames.full()) { finish("sample_limit"); }
        else if (now - capture.started >= capture.requestedSeconds * 1_000_000_000L) { finish("duration"); }
    }

    /** Stops a recording immediately and saves all complete frame intervals. */
    public boolean stop() {
        if (active == null) { status(); return false; }
        finish("manual");
        return true;
    }

    /** Finishes the current world's report when its client connection closes. */
    public void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        if (active != null) { finish("disconnect"); }
    }

    private void status() {
        if (active != null) { message("active", (System.nanoTime() - active.started) / 1_000_000_000L, active.requestedSeconds); }
        else { message(saving ? "saving" : "idle"); }
    }

    private void finish(String reason) {
        Capture completed = active;
        active = null;
        saving = true;
        var game = Minecraft.getInstance();
        var connection = game.getConnection();
        var directory = game.gameDirectory.toPath().resolve("astraengine/performance");
        var endStats = JvmStats.snapshot();
        CompletableFuture.supplyAsync(() -> {
            try { return write(directory, completed, endStats, reason); }
            catch (IOException failure) { throw new CompletionException(failure); }
        }, Util.ioPool()).whenCompleteAsync((file, failure) -> {
            saving = false;
            if (failure != null) {
                AstraEngine.LOGGER.error("Could not save AstraGraphics performance report", failure);
            } else {
                AstraEngine.LOGGER.info("Saved AstraGraphics performance report to {}", file);
            }
            if (connection == game.getConnection()) {
                if (failure != null) { message("failed"); }
                else { message("saved", "astraengine/performance/" + file.getFileName()); }
            }
        }, game);
    }

    private static Path write(Path directory, Capture capture, JvmStats end, String reason) throws IOException {
        Files.createDirectories(directory);
        Path temp = Files.createTempFile(directory, ".capture-", ".tmp");
        Path target = directory.resolve("flight-" + capture.metadata.get("startedUtc").getAsString().replace(':', '-')
                + "-" + UUID.randomUUID().toString().substring(0, 8) + ".json");
        try {
            try (var writer = new JsonWriter(Files.newBufferedWriter(temp))) {
                writer.beginObject().name("environment");
                JSON.toJson(capture.metadata, writer);
                writer.name("requestedSeconds").value(capture.requestedSeconds).name("finishReason").value(reason);
                writer.name("summary"); JSON.toJson(JSON.toJsonTree(capture.frames.summary()), writer);
                writer.name("jvmStart"); JSON.toJson(JSON.toJsonTree(capture.initialJvm), writer);
                writer.name("jvmEnd"); JSON.toJson(JSON.toJsonTree(end), writer);
                writer.name("segments"); JSON.toJson(JSON.toJsonTree(capture.segments), writer);
                writer.name("frameIntervalsUs").beginArray();
                for (int i = 0; i < capture.frames.count(); i++) { writer.value(Math.round(capture.frames.interval(i) / 1000.0)); }
                writer.endArray().endObject();
            }
            try { Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temp, target); }
            return target;
        } finally { Files.deleteIfExists(temp); }
    }

    private static void message(String key, Object... args) {
        var player = Minecraft.getInstance().player;
        if (player != null) { player.displayClientMessage(Component.translatable("astraengine.performance." + key, args), false); }
    }

    /** Registers client commands; no server permissions or network transfer are involved. */
    public void registerCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("astra-performance").executes(ctx -> start(60) ? 1 : 0)
                .then(Commands.literal("start").executes(ctx -> start(60) ? 1 : 0)
                        .then(Commands.argument("seconds", IntegerArgumentType.integer(5, 300))
                                .executes(ctx -> start(IntegerArgumentType.getInteger(ctx, "seconds")) ? 1 : 0)))
                .then(Commands.literal("stop").executes(ctx -> stop() ? 1 : 0))
                .then(Commands.literal("status").executes(ctx -> { status(); return 1; })));
    }
}
