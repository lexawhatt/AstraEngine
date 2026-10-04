package dev.lexawhatt.astraengine.verification;

import dev.lexawhatt.astraengine.client.compat.RenderCompatibility;
import dev.lexawhatt.astraengine.client.flight.CosmosMapScreen;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.RenderOptions;
import dev.lexawhatt.astraengine.client.sky.SkyStateClient;
import dev.lexawhatt.astraengine.cosmos.CosmosGenerator;
import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.server.RocketService;
import dev.lexawhatt.astraengine.server.SkyService;
import dev.lexawhatt.astraengine.surface.ContinentalTerrain;
import dev.lexawhatt.astraengine.surface.SurfaceDefinition;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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

/** Two frozen20km views with actual mapped-depth, linear cloud RGBA and direct/endpoint timing comparisons. */
final class EarthEndpointScenario {
    private static final EarthEndpointVerification.Mode[] ORDER = {
            EarthEndpointVerification.Mode.PREVIOUS_CLEAR,
            EarthEndpointVerification.Mode.CURRENT_CLEAR,
            EarthEndpointVerification.Mode.CURRENT_CLEAR,
            EarthEndpointVerification.Mode.PREVIOUS_CLEAR,
            EarthEndpointVerification.Mode.DIRECT,
            EarthEndpointVerification.Mode.ENDPOINT,
            EarthEndpointVerification.Mode.CLOUD_REFERENCE,
            EarthEndpointVerification.Mode.CLOUD_RECONSTRUCTED,
            EarthEndpointVerification.Mode.DEPTH_ORACLE,
            EarthEndpointVerification.Mode.ENDPOINT,
            EarthEndpointVerification.Mode.DIRECT};
    private static final EarthEndpointVerification.Mode[] SURFACE_ORDER = {
            EarthEndpointVerification.Mode.DIRECT, EarthEndpointVerification.Mode.ENDPOINT,
            EarthEndpointVerification.Mode.CLOUD_REFERENCE, EarthEndpointVerification.Mode.CLOUD_RECONSTRUCTED,
            EarthEndpointVerification.Mode.DEPTH_ORACLE,
            EarthEndpointVerification.Mode.ENDPOINT, EarthEndpointVerification.Mode.DIRECT};
    private static final EarthEndpointVerification.Mode[] CONTROL_ORDER = {
            EarthEndpointVerification.Mode.PREVIOUS_CLEAR, EarthEndpointVerification.Mode.CURRENT_CLEAR,
            EarthEndpointVerification.Mode.CURRENT_CLEAR, EarthEndpointVerification.Mode.PREVIOUS_CLEAR,
            EarthEndpointVerification.Mode.DIRECT, EarthEndpointVerification.Mode.HALF_ENDPOINT,
            EarthEndpointVerification.Mode.ENDPOINT, EarthEndpointVerification.Mode.CLOUD_REFERENCE,
            EarthEndpointVerification.Mode.CLOUD_RECONSTRUCTED, EarthEndpointVerification.Mode.HALF_CLOUD_RECONSTRUCTED,
            EarthEndpointVerification.Mode.DEPTH_ORACLE, EarthEndpointVerification.Mode.ENDPOINT,
            EarthEndpointVerification.Mode.HALF_ENDPOINT, EarthEndpointVerification.Mode.DIRECT};
    private static final EarthEndpointVerification.Mode[] SURFACE_CONTROL_ORDER = {
            EarthEndpointVerification.Mode.DIRECT, EarthEndpointVerification.Mode.HALF_ENDPOINT,
            EarthEndpointVerification.Mode.ENDPOINT, EarthEndpointVerification.Mode.CLOUD_REFERENCE,
            EarthEndpointVerification.Mode.CLOUD_RECONSTRUCTED, EarthEndpointVerification.Mode.HALF_CLOUD_RECONSTRUCTED,
            EarthEndpointVerification.Mode.DEPTH_ORACLE, EarthEndpointVerification.Mode.ENDPOINT,
            EarthEndpointVerification.Mode.HALF_ENDPOINT, EarthEndpointVerification.Mode.DIRECT};
    private static final EarthEndpointVerification.Mode[] INTERVAL_ORDER = {
            EarthEndpointVerification.Mode.DIRECT, EarthEndpointVerification.Mode.ENDPOINT,
            EarthEndpointVerification.Mode.INTERVAL_ENDPOINT, EarthEndpointVerification.Mode.CLOUD_REFERENCE,
            EarthEndpointVerification.Mode.CLOUD_RECONSTRUCTED, EarthEndpointVerification.Mode.INTERVAL_CLOUD_RECONSTRUCTED,
            EarthEndpointVerification.Mode.DEPTH_ORACLE, EarthEndpointVerification.Mode.INTERVAL_ENDPOINT,
            EarthEndpointVerification.Mode.ENDPOINT, EarthEndpointVerification.Mode.DIRECT};
    private static final String[] POSES = {"20km-front", "20km-convective", "20km-surface-api"};
    private final boolean fullResolutionControl, intervalReuseControl, intervalRemainingPoses;
    private final int expectedPoseCount, expectedTimedWindows, endPoseExclusive;
    private final Minecraft game = Minecraft.getInstance();
    private final dev.lexawhatt.astraengine.cosmos.CosmosSystem system = CosmosGenerator.sol();
    private final CloudStatus previousClouds = game.options.cloudStatus().get();
    private final Consumer<ViewportEvent.ComputeCameraAngles> camera = event -> {
        if (this.orientation != null) {
            event.setYaw(this.orientation.yaw()); event.setPitch(this.orientation.pitch()); event.setRoll(this.orientation.roll());
        }
    };
    private final Consumer<RenderLevelStageEvent> rendering = this::render;
    private final Consumer<RenderFrameEvent.Post> frames = event -> frame();
    private final ArrayDeque<Integer> queries = new ArrayDeque<>();
    private final List<Double> gpuMillis = new ArrayList<>(), frameMillis = new ArrayList<>();
    private final StringBuilder evidence = new StringBuilder("Actual20km same-frame mapped endpoint clouds; retained direct anchor and forward/reverse native GPU windows\n");
    private final long started = System.nanoTime();
    private CompletableFuture<?> pending = CompletableFuture.completedFuture(null);
    private CompletableFuture<FrozenClock> frozenClock;
    private CosmosRenderer renderer;
    private RenderOptions options;
    private EarthEndpointVerification diagnostic;
    private SpaceVector observer, expectedSun;
    private FlightOrientation orientation;
    private RuntimeException failure;
    private int stage, ticks, pose, mode;
    private int completedTimedWindows, completedDepthOracles;
    private long settledAt, measuringAt, previousFrame;
    private boolean measuring, restored, previousAutomatic;
    private float previousExposure = 1;
    private float[] heldWeather;
    private int[] registeredPixels;
    private final java.util.EnumMap<EarthEndpointVerification.Mode, int[]> forwardPixels =
            new java.util.EnumMap<>(EarthEndpointVerification.Mode.class);
    private java.time.Instant windowStart;
    private boolean targetVerified;
    private float previousCover;

    EarthEndpointScenario() { this(0); }

    /** Starts at a retained pose for focused diagnosis; the default keeps the complete matrix. */
    EarthEndpointScenario(int startPose) { this(startPose, false); }

    /** Current-source kernel control; does not redefine the historical endpoint reference. */
    EarthEndpointScenario(int startPose, boolean fullResolutionControl) { this(startPose, fullResolutionControl, false); }

    /** One convective A/B/reverse control with unchanged registered production shaders. */
    EarthEndpointScenario(int startPose, boolean fullResolutionControl, boolean intervalReuseControl) {
        this(startPose, fullResolutionControl, intervalReuseControl, false);
    }

    /** The remaining front and actual surface-API controls skip the already retained convective pose. */
    EarthEndpointScenario(int startPose, boolean fullResolutionControl, boolean intervalReuseControl,
                          boolean intervalRemainingPoses) {
        require(!intervalRemainingPoses || intervalReuseControl, "Remaining interval poses require interval control");
        require(!intervalReuseControl || (fullResolutionControl && startPose == (intervalRemainingPoses ? 0 : 1)),
                "Interval control requires its retained FULL pose selection");
        this.fullResolutionControl = fullResolutionControl;
        this.intervalReuseControl = intervalReuseControl;
        this.intervalRemainingPoses = intervalRemainingPoses;
        require(startPose >= 0 && startPose < POSES.length, "Invalid initial endpoint pose");
        pose = startPose;
        endPoseExclusive = intervalReuseControl && !intervalRemainingPoses ? startPose + 1 : POSES.length;
        expectedPoseCount = intervalRemainingPoses ? 2 : endPoseExclusive - startPose;
        expectedTimedWindows = intervalReuseControl ? 6 * expectedPoseCount
                : fullResolutionControl ? (2 - startPose) * 10 + 6 : (2 - startPose) * 8 + 4;
        evidence.append("startPose=").append(startPose).append(" fullResolutionControl=")
                .append(fullResolutionControl).append('\n');
        evidence.append(intervalRemainingPoses
                ? "isolatedMatrixTimedWindows=12 isolatedMatrixDepthOracles=2 isolatedMatrixCloudPairs=4 remainingFrontSurfaceOnly=true\n"
                : intervalReuseControl
                ? "isolatedMatrixTimedWindows=6 isolatedMatrixDepthOracles=1 isolatedMatrixCloudPairs=2 oneConvectivePose=true\n"
                : fullResolutionControl
                ? "fullMatrixTimedWindows=26 fullMatrixDepthOracles=3 fullMatrixCloudPairs=6 phase=0,0 sameRunHalfFull=true\n"
                : "fullMatrixTimedWindows=20 fullMatrixDepthOracles=3 fullMatrixCloudPairs=3 phase=0,0\n")
                .append("Same registered Cosmos source with endpoint callback enabled/disabled; direct controls disable both cloud passes.\n")
                .append("Actual linear RGBA, current mapped endpoints and bloom alpha are retained before display.\n")
                .append(intervalReuseControl
                        ? "Only candidate transport uses interval-reuse includes; original FULL cloud RGBA must remain bit-exact.\n"
                        : "Surface API case uses the exact20km .04296875 display opacity; real chart/controller coverage is a separate required fixture.\n")
                .append("Numerical quality gates are cloudRGB3% with.05radiance floor and maxTerror.005; no geography or step-budget change.\n");
        if (intervalRemainingPoses) {
            evidence.append("Surface API uses the retained convective camera and actual .04296875 display opacity; ")
                    .append("it is a distinct integration route, not a new geography or host foreground qualification.\n");
        }
        if (fullResolutionControl) {
            evidence.append(intervalReuseControl
                    ? "Finite RGB/T and interval exact-comparison failures accumulate until all requested windows finish; "
                    : "Only finite RGB/T quality failures are accumulated until all requested windows finish; ")
                    .append("all identity, depth, source, ownership and nonfinite failures remain immediate.\n");
        }
        game.options.hideGui = true; game.options.fov().set(70); game.options.bobView().set(false);
        game.options.renderDistance().set(6); game.options.simulationDistance().set(5); game.options.broadcastOptions();
        game.options.framerateLimit().set(60);
        GLFW.glfwSetWindowSize(game.getWindow().getWindow(), 1920, 1080);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, camera);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, rendering);
        NeoForge.EVENT_BUS.addListener(frames);
    }

    boolean tick() throws Exception {
        try { return tickOwned(); }
        catch (Exception exception) {
            evidence.append("FAILURE ").append(exception).append('\n');
            try { Files.writeString(output().resolve("earth-endpoint-partial.txt"), evidence); }
            catch (Exception writing) { exception.addSuppressed(writing); }
            try { restore(); } catch (Exception cleanup) { exception.addSuppressed(cleanup); }
            throw exception;
        }
    }

    private boolean tickOwned() throws Exception {
        require(System.nanoTime() - started < 900_000_000_000L, "Endpoint verification timed out at " + stage + "/" + pose + "/" + mode);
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
            options = (RenderOptions) field(map.controller(), "options");
            map.onClose(); previousAutomatic = options.autoExposure(); previousExposure = options.exposure();
            options.setAutoExposure(false); options.setExposure(1); game.options.cloudStatus().set(CloudStatus.FANCY);
            previousCover = options.cloudCoverSetting(); setField(options, "cloudCover", .55f);
            diagnostic = new EarthEndpointVerification(fullResolutionControl, intervalReuseControl);
            evidence.append(diagnostic.sourceHashes());
            var server = game.getSingleplayerServer();
            pending = server.submit(() -> {
                server.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
                var player = server.getPlayerList().getPlayers().getFirst();
                player.setGameMode(GameType.SPECTATOR);
                player.teleportTo(server.getLevel(RocketService.FLIGHT), 0, 200, 0, 0, 0);
            });
            next(); return false;
        }
        if (stage == 2) {
            if (ticks < 40 || !game.level.dimension().equals(RocketService.FLIGHT)) { return false; }
            if (frozenClock == null) {
                var server = game.getSingleplayerServer();
                frozenClock = server.submit(() -> {
                    boolean previous = server.tickRateManager().isFrozen();
                    server.tickRateManager().setFrozen(true);
                    var weather = SkyService.weather(server);
                    SkyService.sendWeather(server.getPlayerList().getPlayers().getFirst());
                    return new FrozenClock(previous, weather.gameTime(), weather.dayTime());
                });
                pending = frozenClock; return false;
            }
            var sky = (SkyStateClient) field(renderer, "skyState");
            var clock = frozenClock.join();
            if (!game.level.tickRateManager().isFrozen() || sky.earthGameTime(game.level) != clock.gameTime()
                    || sky.earthDayTime() != clock.dayTime()) { return false; }
            evidence.append("frozenSource gameTime=").append(clock.gameTime()).append(" dayTime=").append(clock.dayTime()).append('\n');
            renderer.setContinentalEarth(ContinentalTerrain.CURRENT_VERSION);
            setPose(); next(); return false;
        }
        if (stage == 3) {
            if (ticks < 60 || System.nanoTime() - settledAt < 3_000_000_000L || !ready()) { return false; }
            if (!targetVerified) {
                evidence.append(EarthEndpointTargetVerification.verify(fullResolutionControl));
                if (fullResolutionControl && !intervalReuseControl) { evidence.append(EarthEndpointTargetVerification.verify(false)); }
                targetVerified = true;
                settledAt = System.nanoTime(); ticks = 0; return false;
            }
            if (!order()[mode].timed) {
                capture();
                return advance();
            }
            clearQueries(); diagnostic.resetTiming(); gpuMillis.clear(); frameMillis.clear(); previousFrame = 0;
            windowStart = java.time.Instant.now();
            measuringAt = System.nanoTime(); measuring = true; next(); return false;
        }
        if (stage == 4) {
            collectQueries();
            long elapsed = System.nanoTime() - measuringAt;
            if (elapsed < 4_000_000_000L || (elapsed < 12_000_000_000L && (gpuMillis.size() < 20 || frameMillis.size() < 20))) {
                return false;
            }
            measuring = false;
            capture();
            return advance();
        }
        return false;
    }

    private EarthEndpointVerification.Mode[] order() {
        if (intervalReuseControl) { return INTERVAL_ORDER; }
        if (fullResolutionControl) { return pose == 2 ? SURFACE_CONTROL_ORDER : CONTROL_ORDER; }
        return pose == 2 ? SURFACE_ORDER : ORDER;
    }

    private boolean advance() throws Exception {
        if (++mode == order().length) {
            mode = 0;
            forwardPixels.clear();
            diagnostic.resetPose();
            // The continuation deliberately visits only 0 (front) and 2 (actual surface API).
            pose += intervalRemainingPoses && pose == 0 ? 2 : 1;
            if (pose == endPoseExclusive) {
                boolean accepted = true;
                if (fullResolutionControl) {
                    require(completedTimedWindows == expectedTimedWindows && completedDepthOracles == expectedPoseCount,
                            "Incomplete endpoint timing/depth matrix");
                    evidence.append(diagnostic.cloudQualitySummary(expectedPoseCount));
                    accepted = diagnostic.cloudQualityAccepted();
                    evidence.append("matrixComplete=true timedWindows=").append(completedTimedWindows)
                            .append(" depthOracles=").append(completedDepthOracles)
                            .append(" numericalQualification=").append(accepted ? "PASS" : "FAIL")
                            .append(" performanceAcceptance=NOT_EVALUATED\n");
                }
                Files.writeString(output().resolve("earth-endpoint-results.txt"), evidence, StandardOpenOption.CREATE_NEW);
                require(accepted, "Completed endpoint matrix fails cloud numerical acceptance; see retained per-variant results");
                restore();
                return true;
            }
            setPose();
        }
        settledAt = System.nanoTime();
        stage = 3;
        ticks = 0;
        return false;
    }

    private void setPose() {
        var earth = system.bodies().stream().filter(body -> body.id().equals("earth")).findFirst().orElseThrow();
        var center = system.positionAt(earth, 0);
        var sun = center.multiply(-1).normalized();
        var bodyFrame = SurfaceDefinition.find("sol", "earth").orElseThrow().frame(system, 0, 0);
        expectedSun = bodyFrame.toBodyDirection(sun);
        double latitude = Math.toRadians(pose >= 1 ? 35 : 48), azimuth = Math.toRadians(pose >= 1 ? 1 : -28);
        var bodyNormal = new SpaceVector(Math.cos(latitude) * Math.cos(azimuth), Math.sin(latitude),
                Math.cos(latitude) * Math.sin(azimuth));
        var normal = bodyFrame.toSystemDirection(bodyNormal);
        double altitude = 20_000;
        observer = center.add(normal.multiply(earth.radiusMeters() + altitude));
        var horizontal = sun.subtract(normal.multiply(normal.dot(sun))).normalized();
        SpaceVector forward = horizontal.multiply(.96).subtract(normal.multiply(.28));
        orientation = FlightOrientation.fromAngles(Math.toDegrees(Math.atan2(-forward.x(), forward.z())),
                Math.toDegrees(Math.asin(-forward.y())), 0);
        {
            var projectedUp = normal.subtract(forward.multiply(normal.dot(forward)));
            // A nadir view has no projected radial up. Use a deterministic tangent without changing the ray.
            var up = projectedUp.length() > .000001 ? projectedUp.normalized() : perpendicular(forward);
            orientation = orientation.rotateLocal(0, 0,
                    Math.toDegrees(Math.atan2(-up.dot(orientation.left()), up.dot(orientation.up()))));
        }
        evidence.append("pose=").append(POSES[pose]).append(" observer=").append(observer)
                .append(" orientation=").append(orientation).append(" altitudeMeters=").append(altitude)
                .append(" terrainVersion=").append(ContinentalTerrain.CURRENT_VERSION).append('\n');
        settledAt = System.nanoTime();
    }

    private boolean ready() throws Exception {
        var optics = field(renderer, "atmosphereOptics");
        var continental = field(renderer, "continental");
        if ((int) field(optics, "texture") == 0 || field(optics, "pending") != null
                || (int) field(continental, "globe") == 0 || field(continental, "pending") != null) { return false; }
        if (field(continental, "grid") == null
                || Arrays.stream((int[]) field(continental, "tiles")).anyMatch(texture -> texture == 0)) { return false; }
        if (order()[mode] == EarthEndpointVerification.Mode.DEPTH_ORACLE) { return diagnostic.ready(); }
        var sun = activeShader().getUniform("EarthCloudSun").getFloatBuffer();
        return new SpaceVector(sun.get(0), sun.get(1), sun.get(2)).distance(expectedSun) < .000002
                && diagnostic.ready();
    }

    private void render(RenderLevelStageEvent event) {
        if (renderer == null || observer == null || orientation == null || diagnostic == null) { return; }
        var stage = RenderCompatibility.lateWorldPasses() ? RenderLevelStageEvent.Stage.AFTER_LEVEL : RenderLevelStageEvent.Stage.AFTER_SKY;
        if (event.getStage() != stage || RenderCompatibility.shadowPass()) { return; }
        int query = 0;
        try {
            collectQueries();
            if (measuring && queries.size() < 64 && gpuMillis.size() + queries.size() < 2048
                    && GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) == 0) {
                query = GL15.glGenQueries(); GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, query);
            }
            diagnostic.measuring(measuring);
            diagnostic.render(renderer, order()[mode],
                    () -> {
                        if (pose == 2) {
                            // Exercise the real surface API and its final-opacity/horizon ordering with
                            // the same controlled projection. The separate controller fixture owns chart input.
                            renderer.renderSurface(event, system, observer, 0, 0, null, 1,
                                    FlightOrientation.IDENTITY, .04296875f);
                        } else { renderer.render(event, system, observer, 0, 0, null, 0, 1); }
                    });
        } catch (Exception exception) { failure = new IllegalStateException("Endpoint verification render failed", exception); }
        finally { if (query != 0) { GL15.glEndQuery(GL33.GL_TIME_ELAPSED); queries.addLast(query); } }
    }

    private void collectQueries() {
        while (!queries.isEmpty() && GL15.glGetQueryObjecti(queries.getFirst(), GL15.GL_QUERY_RESULT_AVAILABLE) != 0) {
            int query = queries.removeFirst();
            gpuMillis.add(GL33.glGetQueryObjectui64(query, GL15.GL_QUERY_RESULT) / 1_000_000.0);
            GL15.glDeleteQueries(query);
        }
    }

    private void clearQueries() { while (!queries.isEmpty()) { GL15.glDeleteQueries(queries.removeFirst()); } }

    private void capture() throws Exception {
        collectQueries();
        var current = order()[mode];
        String name = POSES[pose] + "-" + mode + "-" + current;
        if (current.timed) {
            summarize(name, "presentedFrames", frameMillis);
            summarize(name, "cosmosGpu", gpuMillis);
            evidence.append(name).append(" windowStart=").append(windowStart)
                    .append(" windowEnd=").append(java.time.Instant.now())
                    .append(" pendingWholeDiscarded=").append(queries.size())
                    .append('\n');
        } else {
            evidence.append(name).append(" untimed=true\n");
        }
        clearQueries();
        evidence.append(name).append(" viewport=")
                .append(game.getWindow().getWidth()).append('x').append(game.getWindow().getHeight())
                .append(" vsync=").append(game.options.enableVsync().get()).append(" frameCap=")
                .append(game.options.framerateLimit().get()).append(" quality=").append(options.quality())
                .append(" scope=actual-Cosmos-HDR-bloom-composition\n");
        var shader = activeShader();
        if (current != EarthEndpointVerification.Mode.DEPTH_ORACLE) {
            var cloud = shader.getUniform("EarthCloudParams").getFloatBuffer();
            var wind = shader.getUniform("CloudWind").getFloatBuffer();
            float[] weather = {cloud.get(1), cloud.get(2), cloud.get(3), wind.get(0), wind.get(1)};
            if (heldWeather == null) { heldWeather = weather; }
            require(Arrays.equals(heldWeather, weather), "Frozen source/weather changed across modes");
            boolean clear = current == EarthEndpointVerification.Mode.PREVIOUS_CLEAR || current == EarthEndpointVerification.Mode.CURRENT_CLEAR;
            require(cloud.get(0) == (clear ? 0.0f : .55f) && !options.autoExposure() && options.exposure() == 1,
                    "Endpoint verification requires actual cover.55 and fixed exposure1");
        }
        require(shader.getUniform("LensIndex") == null || shader.getUniform("LensIndex").getIntBuffer().get(0) < 0, "Unexpected lens context");
        if (current.timed) { evidence.append(diagnostic.timingReport(output(), "earth-endpoint-" + name)); }
        evidence.append(diagnostic.capture(output(), "earth-endpoint-" + name));
        if (current.timed) {
            try (var image = Screenshot.takeScreenshot(game.getMainRenderTarget())) {
                image.writeToFile(output().resolve("earth-endpoint-" + name + ".png"));
                int[] pixels = new int[image.getWidth() * image.getHeight()];
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) { pixels[y * image.getWidth() + x] = image.getPixelRGBA(x, y); }
                }
                if (current == EarthEndpointVerification.Mode.DIRECT || current == EarthEndpointVerification.Mode.PREVIOUS_CLEAR) { registeredPixels = pixels; }
                int[] first = forwardPixels.putIfAbsent(current, pixels);
                imageDifference(name, "registeredDirect", registeredPixels, pixels, current == EarthEndpointVerification.Mode.DIRECT);
                if (first != null) { imageDifference(name, "forwardSameMode", first, pixels, true); }
            }
        }
        require(GL11.glGetError() == GL11.GL_NO_ERROR, "Endpoint verification left a GL error");
        if (current.timed) { completedTimedWindows++; }
        if (current == EarthEndpointVerification.Mode.DEPTH_ORACLE) { completedDepthOracles++; }
        Files.writeString(output().resolve("earth-endpoint-progress.txt"), evidence);
    }

    private void imageDifference(String name, String reference, int[] expected, int[] actual, boolean exact) {
        require(expected != null && expected.length == actual.length, "Missing comparable actual image");
        long total = 0; int maximum = 0, aboveFour = 0, count = actual.length * 3;
        for (int i = 0; i < actual.length; i++) {
            for (int shift = 0; shift < 24; shift += 8) {
                int error = Math.abs((actual[i] >>> shift & 255) - (expected[i] >>> shift & 255));
                total += error; maximum = Math.max(maximum, error); if (error > 4) { aboveFour++; }
            }
        }
        evidence.append(name).append(" imageReference=").append(reference).append(" mean255=")
                .append((double) total / count).append(" max255=").append(maximum)
                .append(" fractionAbove4=").append((double) aboveFour / count).append('\n');
        require(!exact || maximum == 0, "Frozen original/direct or forward/reverse pixels changed");
    }

    private ShaderInstance activeShader() throws ReflectiveOperationException {
        return diagnostic.extractedShader();
    }

    private void summarize(String name, String metric, List<Double> data) {
        var values = data.stream().sorted().toList();
        require(values.size() >= 20, "Insufficient " + metric + " samples for " + name);
        evidence.append(String.format(Locale.ROOT, "%s %s n=%d p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms%n",
                name, metric, values.size(), values.get(values.size() / 2), values.get((int) Math.ceil(values.size() * .95) - 1),
                values.get((int) Math.ceil(values.size() * .99) - 1), values.getLast()));
    }

    private void frame() {
        long now = System.nanoTime();
        if (measuring && previousFrame != 0 && game.screen == null && game.getOverlay() == null) {
            frameMillis.add((now - previousFrame) / 1e6);
        }
        previousFrame = now;
    }

    private void restore() {
        if (restored) { return; }
        restored = true; measuring = false; observer = null; orientation = null; clearQueries();
        if (options != null) {
            options.setAutoExposure(previousAutomatic); options.setExposure(previousExposure);
            try { setField(options, "cloudCover", previousCover); }
            catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
        }
        game.options.cloudStatus().set(previousClouds);
        if (diagnostic != null) { diagnostic.close(); diagnostic = null; }
        if (frozenClock != null && frozenClock.isDone() && !frozenClock.isCompletedExceptionally()) {
            var server = game.getSingleplayerServer();
            if (server != null) { server.execute(() -> server.tickRateManager().setFrozen(frozenClock.join().previous())); }
        }
        NeoForge.EVENT_BUS.unregister(camera); NeoForge.EVENT_BUS.unregister(rendering); NeoForge.EVENT_BUS.unregister(frames);
    }

    private Path output() throws java.io.IOException {
        var path = game.gameDirectory.toPath().resolve("evidence"); Files.createDirectories(path); return path;
    }
    private void next() { stage++; ticks = 0; }
    private static SpaceVector perpendicular(SpaceVector unit) {
        var axis = Math.abs(unit.z()) < .9 ? new SpaceVector(0, 0, 1) : new SpaceVector(1, 0, 0);
        return axis.subtract(unit.multiply(axis.dot(unit))).normalized();
    }
    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void setField(Object owner, String name, Object value) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static void require(boolean value, String message) { if (!value) { throw new IllegalStateException(message); } }
    private record FrozenClock(boolean previous, long gameTime, long dayTime) { }
}
