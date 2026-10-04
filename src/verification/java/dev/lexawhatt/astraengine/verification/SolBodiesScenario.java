package dev.lexawhatt.astraengine.verification;

import dev.lexawhatt.astraengine.client.compat.RenderCompatibility;
import dev.lexawhatt.astraengine.client.flight.CosmosMapScreen;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.RenderOptions;
import dev.lexawhatt.astraengine.client.sky.SkyStateClient;
import dev.lexawhatt.astraengine.client.solar.SolarVisual;
import dev.lexawhatt.astraengine.cosmos.CelestialBody;
import dev.lexawhatt.astraengine.cosmos.CosmosGenerator;
import dev.lexawhatt.astraengine.cosmos.CosmosSystem;
import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.server.RocketService;
import dev.lexawhatt.astraengine.server.SkyService;
import dev.lexawhatt.astraengine.surface.ContinentalTerrain;
import dev.lexawhatt.astraengine.surface.SurfaceDefinition;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

/** Private Sol-only program A/B with three timed Earth poses and four additional material identities. */
final class SolBodiesScenario {
    private enum Mode { REGISTERED, REFERENCE, NARROW }
    private static final Mode[] ORDER = {Mode.REGISTERED, Mode.REFERENCE, Mode.NARROW,
            Mode.NARROW, Mode.REFERENCE, Mode.REGISTERED};
    private static final String[] POSES = {"disc-day", "100km-day-horizon", "100km-front",
            "moon-day", "saturn-rings-oblique", "sun-close-12r", "sun-far-1au"};
    private static final String[] BODIES = {"earth", "earth", "earth", "moon", "saturn", "sun", "sun"};
    private final Minecraft game = Minecraft.getInstance();
    private final CosmosSystem system = CosmosGenerator.sol();
    private final CloudStatus previousClouds = game.options.cloudStatus().get();
    private final int previousFrameCap = game.options.framerateLimit().get();
    private final Consumer<ViewportEvent.ComputeCameraAngles> camera = event -> {
        if (this.orientation != null) {
            event.setYaw(this.orientation.yaw()); event.setPitch(this.orientation.pitch()); event.setRoll(this.orientation.roll());
        }
    };
    private final Consumer<RenderLevelStageEvent> rendering = this::render;
    private final Consumer<RenderFrameEvent.Post> frames = event -> frame();
    private final ArrayDeque<Integer> queries = new ArrayDeque<>();
    private final List<Double> gpuMillis = new ArrayList<>(), frameMillis = new ArrayList<>();
    private final StringBuilder evidence = new StringBuilder("Canonical Sol compact-body branch A/B.\n"
            + "Private controlled render inputs, normal production extraction/material/HDR path; no navigation mutation.\n"
            + "Three timed Earth poses, four untimed identity poses; source/time/weather frozen; Clouds OFF.\n"
            + "Registered healthy/reference healthy/narrow healthy in forward and reverse order; exact full RGBA images.\n"
            + "Fixed60fps A/B is not uncapped in-world performance-floor acceptance or hardware occupancy evidence.\n");
    private final StringBuilder samples = new StringBuilder("pose,window,mode,metric,index,milliseconds\n");
    private final long started = System.nanoTime();
    private CompletableFuture<?> pending = CompletableFuture.completedFuture(null);
    private CompletableFuture<FrozenClock> frozenClock;
    private CosmosRenderer renderer;
    private RenderOptions options;
    private SolBodiesShader reference, narrow;
    private SolarVisual previousSolar;
    private SpaceVector observer, expectedSun;
    private FlightOrientation orientation;
    private RuntimeException failure;
    private int stage, ticks, pose, mode, warmFrames, windowFrames;
    private long settledAt, measuringAt, previousFrame;
    private boolean measuring, collecting, restored, previousAutomatic;
    private float previousExposure;
    private float[] heldWeather;
    private int[] registeredPixels;

    SolBodiesScenario() {
        game.options.pauseOnLostFocus = false;
        game.options.hideGui = true; game.options.fov().set(70); game.options.bobView().set(false);
        game.options.renderDistance().set(6); game.options.simulationDistance().set(5);
        game.options.framerateLimit().set(60); game.options.broadcastOptions();
        GLFW.glfwSetWindowSize(game.getWindow().getWindow(), 1920, 1080);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, camera);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, rendering);
        NeoForge.EVENT_BUS.addListener(frames);
    }

    boolean tick() throws Exception {
        try { return tickOwned(); }
        catch (Exception exception) {
            evidence.append("failure=").append(exception).append('\n');
            try { retain(); } finally { restore(); }
            throw exception;
        }
    }

    private boolean tickOwned() throws Exception {
        require(System.nanoTime() - started < 780_000_000_000L,
                "Sol branch comparison timed out at " + stage + "/" + pose + "/" + mode);
        if (failure != null) { throw failure; }
        if (!pending.isDone()) { return false; }
        pending.join(); ticks++;
        if (stage == 0) {
            if (game.screen != null) { return false; }
            game.player.connection.sendCommand("astra-flight map"); next(); return false;
        }
        if (stage == 1) {
            if (!(game.screen instanceof CosmosMapScreen map)) { return false; }
            renderer = (CosmosRenderer) field(map.controller(), "renderer");
            options = (RenderOptions) field(map.controller(), "options"); map.onClose();
            previousAutomatic = options.autoExposure(); previousExposure = options.exposure();
            previousSolar = (SolarVisual) field(renderer, "solar");
            options.setAutoExposure(false); options.setExposure(1); game.options.cloudStatus().set(CloudStatus.OFF);
            renderer.setSolarVisual(SolarVisual.HEALTHY);
            long compilingAt = System.nanoTime();
            reference = new SolBodiesShader(false); narrow = new SolBodiesShader(true);
            evidence.append("privateCompileWallMs=").append((System.nanoTime() - compilingAt) / 1e6).append('\n');
            evidence.append(reference.sourceHashes()).append('\n').append(narrow.sourceHashes()).append('\n');
            var server = game.getSingleplayerServer();
            pending = server.submit(() -> {
                server.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
                var player = server.getPlayerList().getPlayers().getFirst(); player.setGameMode(GameType.SPECTATOR);
                player.teleportTo(server.getLevel(RocketService.FLIGHT), 0, 200, 0, 0, 0);
            });
            next(); return false;
        }
        if (stage == 2) {
            if (ticks < 40 || !game.level.dimension().equals(RocketService.FLIGHT) || game.screen != null) { return false; }
            if (frozenClock == null) {
                var server = game.getSingleplayerServer();
                frozenClock = server.submit(() -> {
                    boolean previous = server.tickRateManager().isFrozen(); server.tickRateManager().setFrozen(true);
                    var weather = SkyService.weather(server); SkyService.sendWeather(server.getPlayerList().getPlayers().getFirst());
                    return new FrozenClock(previous, weather.gameTime(), weather.dayTime());
                });
                pending = frozenClock; return false;
            }
            var sky = (SkyStateClient) field(renderer, "skyState"); var clock = frozenClock.join();
            if (!game.level.tickRateManager().isFrozen() || sky.earthGameTime(game.level) != clock.gameTime()
                    || sky.earthDayTime() != clock.dayTime()) { return false; }
            evidence.append("frozenClock=").append(clock).append('\n');
            renderer.setContinentalEarth(ContinentalTerrain.CURRENT_VERSION);
            setPose(); next(); return false;
        }
        if (stage == 3) {
            long minimum = timedPose() ? 5_000_000_000L : 2_000_000_000L;
            int minimumFrames = timedPose() ? 40 : 16;
            if (System.nanoTime() - settledAt < minimum || warmFrames < minimumFrames || !ready()) { return false; }
            clearQueries(); gpuMillis.clear(); frameMillis.clear(); previousFrame = 0; windowFrames = 0;
            measuringAt = System.nanoTime();
            evidence.append("windowStart=").append(java.time.Instant.now()).append(" pose=").append(POSES[pose])
                    .append(" mode=").append(ORDER[mode]).append(" warmWallMs=").append((measuringAt - settledAt) / 1e6)
                    .append(" warmCompletedFrames=").append(warmFrames).append(" timed=").append(timedPose()).append('\n');
            measuring = timedPose(); collecting = true; next(); return false;
        }
        if (stage == 4) {
            if (timedPose() ? System.nanoTime() - measuringAt < 4_000_000_000L : windowFrames < 4) { return false; }
            measuring = false; collecting = false;
            evidence.append("windowEnd=").append(java.time.Instant.now()).append('\n');
            capture();
            if (++mode == ORDER.length) {
                mode = 0;
                if (++pose == POSES.length) {
                    evidence.append("PASS42imageWindows;18timedEarthWindows;24additionalMaterialIdentityWindows\n");
                    retain(); restore(); return true;
                }
                setPose();
            } else { beginSettling(); }
            stage = 3; ticks = 0; return false;
        }
        return false;
    }

    private void setPose() {
        CelestialBody target = body(BODIES[pose]); SpaceVector center = system.positionAt(target, 0);
        expectedSun = null;
        SpaceVector forward;
        if (pose < 3) {
            var sun = center.multiply(-1).normalized();
            var fixed = SurfaceDefinition.find("sol", "earth").orElseThrow().frame(system, 0, 0);
            expectedSun = fixed.toBodyDirection(sun); SpaceVector normal = sun;
            if (pose == 2) {
                double latitude = Math.toRadians(48), azimuth = Math.toRadians(-28);
                normal = fixed.toSystemDirection(new SpaceVector(Math.cos(latitude) * Math.cos(azimuth),
                        Math.sin(latitude), Math.cos(latitude) * Math.sin(azimuth)));
            }
            double altitude = pose == 0 ? target.radiusMeters() * 1.5 : 100_000;
            observer = center.add(normal.multiply(target.radiusMeters() + altitude)); forward = normal.multiply(-1);
            if (pose == 1) {
                double horizontal = target.radiusMeters() / (target.radiusMeters() + altitude);
                forward = perpendicular(normal).multiply(horizontal).subtract(normal.multiply(Math.sqrt(1 - horizontal * horizontal)));
            } else if (pose == 2) {
                forward = sun.subtract(normal.multiply(normal.dot(sun))).normalized().multiply(.96).subtract(normal.multiply(.28));
            }
            orientation = aim(forward);
            if (pose != 0) {
                var up = normal.subtract(forward.multiply(normal.dot(forward))).normalized();
                orientation = orientation.rotateLocal(0, 0,
                        Math.toDegrees(Math.atan2(-up.dot(orientation.left()), up.dot(orientation.up()))));
            }
        } else {
            SpaceVector offset;
            if (pose == 3) {
                var towardSun = center.multiply(-1).normalized();
                offset = towardSun.multiply(.8).add(perpendicular(towardSun).multiply(.6)).multiply(4 * target.radiusMeters());
            } else if (pose == 4) {
                var normal = new SpaceVector(0, Math.cos(target.axialTiltRadians()), Math.sin(target.axialTiltRadians()));
                var towardSun = center.multiply(-1).normalized();
                var inPlane = towardSun.subtract(normal.multiply(normal.dot(towardSun))).normalized();
                offset = inPlane.multiply(.85).add(normal.multiply(Math.sqrt(1 - .85 * .85))).multiply(8 * target.radiusMeters());
            } else { offset = new SpaceVector(0, 0, pose == 5 ? 12 * target.radiusMeters() : CosmosGenerator.AU); }
            observer = center.add(offset); forward = offset.normalized().multiply(-1); orientation = aim(forward);
        }
        if (pose >= 3) {
            require(system.positionAt(target, 0).subtract(observer).normalized().dot(orientation.forward())
                    > Math.cos(Math.toRadians(35)), "The intended identity body is outside its controlled field of view");
        }
        evidence.append("pose=").append(POSES[pose]).append(" target=").append(target.id()).append(" observer=")
                .append(observer).append(" orientation=").append(orientation).append(" terrainVersion=")
                .append(ContinentalTerrain.CURRENT_VERSION).append('\n');
        heldWeather = null; registeredPixels = null; beginSettling();
    }

    private boolean ready() throws Exception {
        var shader = activeShader();
        if (targetIndex(shader) < 0) { return false; }
        var planets = field(renderer, "planets");
        require(!(boolean) field(planets, "failed"), "Canonical Sol planet data preparation failed");
        if (field(planets, "pending") != null) { return false; }
        if (pose < 3) {
            var optics = field(renderer, "atmosphereOptics"); var continental = field(renderer, "continental");
            if ((int) field(optics, "texture") == 0 || field(optics, "pending") != null
                    || (int) field(continental, "globe") == 0 || field(continental, "pending") != null) { return false; }
            if (pose != 0 && (field(continental, "grid") == null
                    || Arrays.stream((int[]) field(continental, "tiles")).anyMatch(texture -> texture == 0))) { return false; }
            var sun = shader.getUniform("EarthCloudSun").getFloatBuffer();
            return new SpaceVector(sun.get(0), sun.get(1), sun.get(2)).distance(expectedSun) < .000002;
        }
        if (pose == 3) {
            return shader.getUniform("PlanetSlots[" + targetIndex(shader) + "]").getIntBuffer().get(0) >= 0;
        }
        return true;
    }

    private int targetIndex(ShaderInstance shader) {
        CelestialBody target = body(BODIES[pose]);
        var relative = system.positionAt(target, 0).subtract(observer);
        var direction = relative.normalized(); double radius = target.radiusMeters() / relative.length();
        int count = shader.getUniform("BodyCount").getIntBuffer().get(0);
        for (int i = 0; i < count; i++) {
            var descriptor = shader.getUniform("BodyDirectionRadius[" + i + "]").getFloatBuffer();
            var kind = shader.getUniform("BodyColorKind[" + i + "]").getFloatBuffer().get(3);
            if (Math.round(kind) == target.kind().ordinal()
                    && new SpaceVector(descriptor.get(0), descriptor.get(1), descriptor.get(2)).distance(direction) < .00001
                    && Math.abs(descriptor.get(3) - radius) <= radius * .01) { return i; }
        }
        return -1;
    }

    private void render(RenderLevelStageEvent event) {
        if (renderer == null || observer == null || orientation == null || reference == null || narrow == null) { return; }
        var targetStage = RenderCompatibility.lateWorldPasses() ? RenderLevelStageEvent.Stage.AFTER_LEVEL
                : RenderLevelStageEvent.Stage.AFTER_SKY;
        if (event.getStage() != targetStage || RenderCompatibility.shadowPass()) { return; }
        int query = 0;
        try {
            collectQueries();
            if (measuring && queries.size() < 64 && gpuMillis.size() + queries.size() < 2048) {
                require(GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) == 0,
                        "Sol comparison cannot nest GPU elapsed queries");
                query = GL15.glGenQueries(); GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, query);
            }
            renderer.setSolarVisual(SolarVisual.HEALTHY);
            Runnable draw = () -> renderer.render(event, system, observer, 0, 0, null, 0, 1);
            if (ORDER[mode] == Mode.REGISTERED) { draw.run(); }
            else { (ORDER[mode] == Mode.REFERENCE ? reference : narrow).render(renderer, system, draw); }
            if (stage == 3) { warmFrames++; }
            if (collecting) { windowFrames++; }
        } catch (Exception exception) { failure = new IllegalStateException("Sol branch comparison render failed", exception); }
        finally { if (query != 0) { GL15.glEndQuery(GL33.GL_TIME_ELAPSED); queries.addLast(query); } }
    }

    private void capture() throws Exception {
        collectQueries();
        String name = POSES[pose] + "-" + mode + "-" + ORDER[mode].name().toLowerCase(Locale.ROOT);
        if (timedPose()) { summarize(name, "presentedFrames", frameMillis); summarize(name, "cosmosGpu", gpuMillis); }
        evidence.append(name).append(" pendingDiscarded=").append(queries.size()).append(" viewport=")
                .append(game.getWindow().getWidth()).append('x').append(game.getWindow().getHeight())
                .append(" vsync=").append(game.options.enableVsync().get()).append(" frameCap=")
                .append(game.options.framerateLimit().get()).append(" quality=").append(options.quality())
                .append(" timed=").append(timedPose()).append(" scope=actual-Cosmos-HDR-bloom-fixed-composition\n");
        clearQueries();
        var shader = activeShader();
        if (ORDER[mode] == Mode.REGISTERED) {
            require(shader == field(renderer, "healthyShader"), "Registered anchor did not select the healthy Sol program");
        }
        var cloud = shader.getUniform("EarthCloudParams").getFloatBuffer();
        var wind = shader.getUniform("CloudWind").getFloatBuffer();
        float[] weather = {cloud.get(1), cloud.get(2), cloud.get(3), wind.get(0), wind.get(1)};
        if (heldWeather == null) { heldWeather = weather; }
        require(Arrays.equals(heldWeather, weather), "Frozen weather uniforms changed within a Sol comparison pose");
        require(cloud.get(0) == 0 && !options.autoExposure() && options.exposure() == 1,
                "Sol comparison requires Clouds OFF and fixed exposure1");
        require(shader.getUniform("LensIndex").getIntBuffer().get(0) < 0
                && shader.getUniform("SurfaceHorizon").getFloatBuffer().get(3) == 0,
                "Sol branch comparison unexpectedly received a lens or surface overlay");
        int target = targetIndex(shader); require(target >= 0, "The intended Sol body was absent from the actual upload");
        if (pose == 4) {
            var ring = shader.getUniform("BodySurface[" + target + "]").getFloatBuffer();
            require(ring.get(2) > 1 && ring.get(3) > ring.get(2), "Saturn identity view lacks real ring parameters");
        }
        try (var image = Screenshot.takeScreenshot(game.getMainRenderTarget())) {
            image.writeToFile(output().resolve("sol-bodies-" + name + ".png"));
            int[] pixels = new int[image.getWidth() * image.getHeight()];
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) { pixels[y * image.getWidth() + x] = image.getPixelRGBA(x, y); }
            }
            if (mode == 0) { registeredPixels = pixels; }
            int different = 0;
            for (int i = 0; i < pixels.length; i++) { if (pixels[i] != registeredPixels[i]) { different++; } }
            evidence.append(name).append(" exactRgbaDifferentPixels=").append(different)
                    .append(" targetUploadIndex=").append(target).append('\n');
            retain();
            require(different == 0, "Sol branch candidate changed the full registered image: " + name + " pixels=" + different);
        }
        require(GL11.glGetError() == GL11.GL_NO_ERROR, "Sol branch comparison left a GL error");
        retain();
    }

    private void summarize(String name, String metric, List<Double> data) {
        var sorted = data.stream().sorted().toList(); require(sorted.size() >= 20, "Insufficient " + metric + " samples");
        evidence.append(String.format(Locale.ROOT, "%s %s n=%d p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms%n",
                name, metric, sorted.size(), sorted.get(sorted.size() / 2),
                sorted.get((int) Math.ceil(sorted.size() * .95) - 1), sorted.get((int) Math.ceil(sorted.size() * .99) - 1),
                sorted.getLast()));
        for (int i = 0; i < data.size(); i++) {
            samples.append(String.format(Locale.ROOT, "%s,%d,%s,%s,%d,%.6f%n", POSES[pose], mode, ORDER[mode], metric, i, data.get(i)));
        }
    }

    private void frame() {
        long now = System.nanoTime();
        if (measuring && previousFrame != 0 && game.screen == null && game.getOverlay() == null) {
            frameMillis.add((now - previousFrame) / 1e6);
        }
        previousFrame = now;
    }
    private void collectQueries() {
        while (!queries.isEmpty() && GL15.glGetQueryObjecti(queries.getFirst(), GL15.GL_QUERY_RESULT_AVAILABLE) != 0) {
            int query = queries.removeFirst(); gpuMillis.add(GL33.glGetQueryObjectui64(query, GL15.GL_QUERY_RESULT) / 1e6);
            GL15.glDeleteQueries(query);
        }
    }
    private void clearQueries() { while (!queries.isEmpty()) { GL15.glDeleteQueries(queries.removeFirst()); } }
    private void beginSettling() { settledAt = System.nanoTime(); warmFrames = 0; collecting = false; measuring = false; }
    private boolean timedPose() { return pose < 3; }
    private ShaderInstance activeShader() throws ReflectiveOperationException {
        return ORDER[mode] == Mode.REGISTERED ? (ShaderInstance) field(renderer, "shader")
                : ORDER[mode] == Mode.REFERENCE ? reference : narrow;
    }
    private CelestialBody body(String id) {
        return system.bodies().stream().filter(body -> body.id().equals(id)).findFirst().orElseThrow();
    }
    private void restore() {
        if (restored) { return; }
        restored = true; measuring = false; collecting = false; observer = null; orientation = null; clearQueries();
        if (options != null) { options.setAutoExposure(previousAutomatic); options.setExposure(previousExposure); }
        if (renderer != null && previousSolar != null) { renderer.setSolarVisual(previousSolar); }
        game.options.cloudStatus().set(previousClouds); game.options.framerateLimit().set(previousFrameCap);
        if (reference != null) { reference.close(); reference = null; }
        if (narrow != null) { narrow.close(); narrow = null; }
        if (frozenClock != null && frozenClock.isDone() && !frozenClock.isCompletedExceptionally()) {
            var server = game.getSingleplayerServer();
            if (server != null) { server.execute(() -> server.tickRateManager().setFrozen(frozenClock.join().previous())); }
        }
        NeoForge.EVENT_BUS.unregister(camera); NeoForge.EVENT_BUS.unregister(rendering); NeoForge.EVENT_BUS.unregister(frames);
    }
    private void retain() throws java.io.IOException {
        Files.writeString(output().resolve("sol-bodies-results.txt"), evidence);
        Files.writeString(output().resolve("sol-bodies-samples.csv"), samples);
    }
    private Path output() throws java.io.IOException {
        var path = game.gameDirectory.toPath().resolve("evidence"); Files.createDirectories(path); return path;
    }
    private void next() { stage++; ticks = 0; }
    private static FlightOrientation aim(SpaceVector direction) {
        return FlightOrientation.fromAngles(Math.toDegrees(Math.atan2(-direction.x(), direction.z())),
                Math.toDegrees(Math.asin(-direction.y())), 0);
    }
    private static SpaceVector perpendicular(SpaceVector unit) {
        var axis = Math.abs(unit.z()) < .9 ? new SpaceVector(0, 0, 1) : new SpaceVector(1, 0, 0);
        return axis.subtract(unit.multiply(axis.dot(unit))).normalized();
    }
    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void require(boolean valid, String message) { if (!valid) { throw new IllegalStateException(message); } }
    private record FrozenClock(boolean previous, long gameTime, long dayTime) { }
}
