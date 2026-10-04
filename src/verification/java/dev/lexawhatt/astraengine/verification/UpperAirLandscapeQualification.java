package dev.lexawhatt.astraengine.verification;

import dev.lexawhatt.astraengine.client.flight.RocketController;
import dev.lexawhatt.astraengine.client.render.OverworldSkyRenderer;
import dev.lexawhatt.astraengine.client.surface.SurfaceStateClient;
import dev.lexawhatt.astraengine.network.SurfacePayload;
import dev.lexawhatt.astraengine.server.RocketService;
import dev.lexawhatt.astraengine.surface.EarthChart;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.ShaderInstance;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.opengl.GL11;

/** Paired oracle attached to the existing actual-chart ground fixture; never draws a replacement scene. */
final class UpperAirLandscapeQualification implements AutoCloseable {
    private final Minecraft game = Minecraft.getInstance();
    private final Object cosmos;
    private final SurfaceStateClient surface;
    private final Field surfaceSnapshot;
    private final Field previousSurfaceClock;
    private SurfacePayload savedSurface, frameSurface;
    private double savedPreviousSurfaceClock;
    private long frozenSurfaceClock = -1;
    private boolean completedClockPinned;
    private final OverworldSkyRenderer sky;
    private final Object landscape;
    private final Field activeProgram;
    private final Field flicker;
    private final Field lightDirty;
    private final float previousFlicker;
    private final Predicate<RenderLevelStageEvent> originalReadiness;
    private final StringBuilder evidence;
    private final Consumer<RenderFrameEvent.Pre> before = event -> beforeFrame();
    private final Consumer<RenderFrameEvent.Post> after = event -> afterFrame();
    private ShaderInstance savedProgram;
    private boolean candidate, unavailable, readyObserved, completedReady, closed;
    private String pose;
    private long drawStart, drawDelta, stableSince;
    private Object retainedVertices, retainedTarget;
    private float[] referenceColor, referenceDepth;
    private String referenceInputs;
    private Exception failure;

    @SuppressWarnings("unchecked")
    UpperAirLandscapeQualification(RocketController controller, StringBuilder evidence) throws Exception {
        this.evidence = evidence;
        cosmos = field(controller, "renderer");
        surface = controller.surfaceState();
        surfaceSnapshot = accessible(surface, "snapshot");
        previousSurfaceClock = accessible(surface, "previousClock");
        sky = (OverworldSkyRenderer) field(game.level.effects(), "renderer");
        landscape = field(sky, "landscape");
        activeProgram = accessible(cosmos, "shader");
        flicker = accessible(game.gameRenderer.lightTexture(), "blockLightRedFlicker");
        lightDirty = accessible(game.gameRenderer.lightTexture(), "updateLightTexture");
        previousFlicker = flicker.getFloat(game.gameRenderer.lightTexture());
        originalReadiness = (Predicate<RenderLevelStageEvent>) field(sky, "opaqueEarthSurface");
        sky.setOpaqueEarthSurface(event -> {
            boolean ready = originalReadiness.test(event);
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) { readyObserved = ready; }
            return candidate && ready;
        });
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, before);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, after);
        evidence.append("Upper-air oracle: actual Earth chart, reference forces only suppression predicate false; ")
                .append("candidate uses the original production predicate. Fixed source/manual exposure, clouds off.\n")
                .append("Host light flicker is pinned before its ordinary update, then restored; no FPS samples.\n")
                .append("Host tick freeze does not stop the occupied exploration clock. Each render borrows one received ")
                .append("surface clock and restores the live snapshot/clock afterward; no catalog or shader is replaced.\n");
    }

    void beginPose(String name) throws Exception {
        restoreProgram();
        pose = name;
        candidate = false;
        unavailable = name.endsWith("unavailable");
        readyObserved = false;
        referenceColor = null;
        referenceDepth = null;
        referenceInputs = null;
        stableSince = 0;
        if (unavailable) {
            savedProgram = (ShaderInstance) activeProgram.get(cosmos);
            require(savedProgram != null, "Unavailable-program control has no registered program to restore");
            activeProgram.set(cosmos, null);
        }
    }

    /** Returns true after the reference and candidate captures at this pose have both passed. */
    boolean capture(EarthChart chart, double requestedAltitude) throws Exception {
        if (failure != null) { throw failure; }
        if (!completedClockPinned) { stableSince = 0; return false; }
        require(!game.level.dimension().equals(RocketService.FLIGHT), "Upper-air fixture entered the flight staging world");
        double altitude = game.gameRenderer.getMainCamera().getPosition().y + chart.altitudeOriginMeters();
        require(Math.abs(altitude - requestedAltitude) < .001, "Upper-air camera is not at the exact requested altitude: " + altitude);
        if (field(landscape, "vertices") == null || field(landscape, "pending") != null) { stableSince = 0; return false; }
        Object cache = field(cosmos, "continental");
        if (!unavailable && ((int) field(cache, "globe") == 0 || field(cache, "grid") == null
                || field(cache, "pending") != null)) { stableSince = 0; return false; }
        if (stableSince == 0) { stableSince = System.nanoTime(); return false; }
        if (System.nanoTime() - stableSince < 2_000_000_000L) { return false; }
        // Chart projection can put a nominal 48 km pose a fraction of a micrometer below
        // the boundary. The production predicate consumes this rendered altitude, not the request.
        boolean expectedReady = !unavailable && altitude >= 48_000;
        boolean expectedSuppression = candidate && expectedReady;
        require(completedReady == expectedReady, "Same-event readiness disagrees with actual program/altitude: "
                + "actual=" + altitude + " requested=" + requestedAltitude + " unavailable=" + unavailable
                + " observed=" + completedReady + " expected=" + expectedReady);
        require(drawDelta == (expectedSuppression ? 0 : 1), "Geographic draw count disagrees with suppression ownership: " + drawDelta);
        require((field(landscape, "frameDepth") == null) == expectedSuppression,
                "Borrowed distant depth survived suppression or was lost on fallback/descent");
        Object vertices = field(landscape, "vertices"), target = field(landscape, "target");
        if (retainedVertices == null) { retainedVertices = vertices; retainedTarget = target; }
        require(vertices == retainedVertices && target == retainedTarget,
                "Stationary ascent/descent replaced the retained geographic VBO or target");
        var main = game.getMainRenderTarget();
        float[] color = EarthCloudGroundScenario.readAttachment(main, GL11.GL_RGBA);
        float[] depth = EarthCloudGroundScenario.readAttachment(main, GL11.GL_DEPTH_COMPONENT);
        String inputs = inputs();
        String mode = candidate ? "candidate" : "reference";
        var directory = game.gameDirectory.toPath().resolve("evidence"); Files.createDirectories(directory);
        try (var image = Screenshot.takeScreenshot(main)) {
            image.writeToFile(directory.resolve("earth-upper-air-" + pose + "-" + mode + ".png"));
        }
        evidence.append(pose).append('/').append(mode).append(" actualAltitude=").append(altitude)
                .append(" dimension=").append(game.level.dimension().location()).append(" ready=").append(completedReady)
                .append(" geographicDraws=").append(drawDelta).append(" retainedVbo=true retainedTarget=true inputs=")
                .append(inputs).append('\n');
        if (!candidate) {
            referenceColor = color; referenceDepth = depth; referenceInputs = inputs;
            candidate = true; stableSince = 0;
            Files.writeString(directory.resolve("earth-upper-air.txt"), evidence);
            return false;
        }
        int changedColor = changed(referenceColor, color), changedDepth = changed(referenceDepth, depth);
        evidence.append(pose).append(" changedColorChannels=").append(changedColor)
                .append(" changedMainDepth=").append(changedDepth).append('\n');
        Files.writeString(directory.resolve("earth-upper-air.txt"), evidence);
        require(inputs.equals(referenceInputs), "Scene input/program changed across the upper-air pair");
        require(changedColor == 0 && changedDepth == 0, "Suppressed hidden landscape changed final color/depth");
        require(GL11.glGetError() == GL11.GL_NO_ERROR, "Upper-air capture left an OpenGL error");
        referenceColor = null; referenceDepth = null;
        restoreProgram();
        return true;
    }

    private String inputs() throws Exception {
        var program = (ShaderInstance) activeProgram.get(cosmos);
        if (program == null) { return "active-program-unavailable"; }
        float expectedTime = (float) ((frozenSurfaceClock / 20.0) % 65536.0);
        require(program.getUniform("Time").getFloatBuffer().get(0) == expectedTime,
                "Actual Cosmos Time did not consume the pinned surface clock");
        var result = new StringBuilder(program.getName());
        for (String name : new String[] {"Time", "Exposure", "SolarLight", "InverseViewProjection", "EarthInverseRotation"}) {
            var uniform = program.getUniform(name);
            if (uniform == null) { continue; }
            var buffer = uniform.getFloatBuffer();
            float[] values = new float[buffer.limit()];
            for (int i = 0; i < values.length; i++) { values[i] = buffer.get(i); }
            result.append(' ').append(name).append('=').append(Arrays.toString(values));
        }
        return result.toString();
    }

    private void beforeFrame() {
        if (closed || game.level == null || game.player == null) { return; }
        try {
            pinFrameClock();
            drawStart = (long) field(landscape, "draws");
            readyObserved = false;
            flicker.setFloat(game.gameRenderer.lightTexture(), 0);
            lightDirty.setBoolean(game.gameRenderer.lightTexture(), true);
        } catch (Exception exception) { failure = exception; }
    }

    private void afterFrame() {
        if (closed || game.level == null || game.player == null) { return; }
        try {
            drawDelta = (long) field(landscape, "draws") - drawStart;
            completedReady = readyObserved;
            completedClockPinned = frameSurface != null;
        }
        catch (Exception exception) { failure = exception; }
        finally {
            try { restoreFrameClock(); }
            catch (Exception exception) { failure = exception; }
        }
    }

    private void pinFrameClock() throws Exception {
        require(savedSurface == null, "Previous upper-air frame retained a borrowed clock");
        SurfacePayload live = surface.snapshot();
        if (live == null || !live.bodyId().equals("earth") || live.phase() != SurfacePayload.Phase.SURFACE) { return; }
        if (frozenSurfaceClock < 0) {
            frozenSurfaceClock = live.clockTicks();
            evidence.append("frozenSurfaceClockTicks=").append(frozenSurfaceClock).append('\n');
        }
        // Preserve authoritative context/rotation and its interpolation. Only the animation clock
        // is pinned to an actual received value, for this synchronous render event scope.
        savedSurface = live;
        savedPreviousSurfaceClock = previousSurfaceClock.getDouble(surface);
        frameSurface = new SurfacePayload(live.bodyId(), frozenSurfaceClock, live.phase(), live.remainingTicks(),
                live.orbitalSeconds(), live.earthOrientation(), live.calendarEpoch());
        surfaceSnapshot.set(surface, frameSurface);
        previousSurfaceClock.setDouble(surface, frozenSurfaceClock);
    }

    private void restoreFrameClock() throws Exception {
        if (savedSurface == null) { return; }
        SurfacePayload original = savedSurface, pinned = frameSurface;
        savedSurface = null; frameSurface = null;
        // A packet should not be applied in the middle of this synchronous render. If an external
        // listener does so, preserve the new accepted snapshot and reject the comparison.
        require(surface.snapshot() == pinned, "Surface snapshot changed inside the upper-air render scope");
        surfaceSnapshot.set(surface, original);
        previousSurfaceClock.setDouble(surface, savedPreviousSurfaceClock);
    }

    private void restoreProgram() throws IllegalAccessException {
        if (savedProgram != null) { activeProgram.set(cosmos, savedProgram); savedProgram = null; }
    }

    private static int changed(float[] first, float[] second) {
        require(first != null && first.length == second.length, "Upper-air attachment dimensions changed");
        int changed = 0;
        for (int i = 0; i < first.length; i++) {
            if (Float.floatToIntBits(first[i]) != Float.floatToIntBits(second[i])) { changed++; }
        }
        return changed;
    }

    private static Field accessible(Object owner, String name) throws ReflectiveOperationException {
        Field value = owner.getClass().getDeclaredField(name); value.setAccessible(true); return value;
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        return accessible(owner, name).get(owner);
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalStateException(message); }
    }

    @Override
    public void close() throws Exception {
        if (closed) { return; }
        closed = true;
        NeoForge.EVENT_BUS.unregister(before); NeoForge.EVENT_BUS.unregister(after);
        sky.setOpaqueEarthSurface(originalReadiness);
        restoreProgram();
        restoreFrameClock();
        flicker.setFloat(game.gameRenderer.lightTexture(), previousFlicker);
        lightDirty.setBoolean(game.gameRenderer.lightTexture(), true);
        referenceColor = null; referenceDepth = null;
    }
}
