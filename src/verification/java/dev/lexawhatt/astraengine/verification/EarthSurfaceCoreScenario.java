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
import java.lang.reflect.Field;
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
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryUtil;

/** Private surface-path qualification; controlled observer, production renderSurface and real foreground blocks. */
final class EarthSurfaceCoreScenario {
    private record Pose(String name, double altitude, boolean foreground, boolean clouds) { }
    private static final Pose[] POSES = {
            new Pose("20km", 20_000, false, false), new Pose("32km", 32_000, false, false),
            new Pose("48km", 48_000, false, false), new Pose("32km-clouds", 32_000, false, true),
            new Pose("32km-foreground", 32_000, true, false)
    };
    private static final EarthSurfaceCoreShader.Mode[] ORDER = {
            EarthSurfaceCoreShader.Mode.HOST_ONLY, EarthSurfaceCoreShader.Mode.REGISTERED,
            EarthSurfaceCoreShader.Mode.DISABLED, EarthSurfaceCoreShader.Mode.ENABLED,
            EarthSurfaceCoreShader.Mode.PREDICATE, EarthSurfaceCoreShader.Mode.ENABLED,
            EarthSurfaceCoreShader.Mode.DISABLED, EarthSurfaceCoreShader.Mode.REGISTERED
    };
    private final Minecraft game = Minecraft.getInstance();
    private final dev.lexawhatt.astraengine.cosmos.CosmosSystem system = CosmosGenerator.sol();
    private final CloudStatus previousClouds = game.options.cloudStatus().get();
    private final Consumer<ViewportEvent.ComputeCameraAngles> camera = event -> {
        if (this.observer != null) { event.setYaw(0); event.setPitch(16.260205f); event.setRoll(0); }
    };
    private final Consumer<RenderLevelStageEvent> rendering = this::render;
    private final Consumer<RenderFrameEvent.Pre> hostLighting = this::prepareHostLighting;
    private final Field hostFlicker = lightField("blockLightRedFlicker");
    private final Field hostLightDirty = lightField("updateLightTexture");
    private final ArrayDeque<Integer> queries = new ArrayDeque<>();
    private final List<Double> gpuMillis = new ArrayList<>();
    private final StringBuilder evidence = new StringBuilder("Private surface opaque-core qualification; no whole-flight performance claim.\n");
    private final long started = System.nanoTime();
    private CompletableFuture<?> pending = CompletableFuture.completedFuture(null);
    private CompletableFuture<FrozenClock> frozenClock;
    private CosmosRenderer renderer;
    private RenderOptions options;
    private RenderOptions.Quality previousQuality;
    private EarthSurfaceCoreShader diagnostic;
    private SpaceVector observer, expectedSun;
    private FlightOrientation localToSystem;
    private RuntimeException failure, identityFailure;
    private int stage, ticks, pose, mode;
    private long pinnedLightFrames;
    private boolean hostLightPinned;
    private float previousFlicker;
    private int[] baselineLightPixels;
    private long settledAt, measuringAt;
    private boolean measuring, restored, previousAutomatic, depthRequested;
    private float previousExposure = 1, previousCover;
    private float[] capturedDepth, baselineLinear, disabledLinear, enabledLinear, hostDepth, baselineEndpointDepth;
    private int[] baselinePixels, disabledPixels, enabledPixels, hostPixels;
    private final List<Integer> differences = new ArrayList<>();

    EarthSurfaceCoreScenario() { this(0); }

    /** Starts at a retained matrix pose; index 4 runs the complete foreground forward/reverse sequence. */
    EarthSurfaceCoreScenario(int firstPose) {
        require(firstPose >= 0 && firstPose < POSES.length, "Unknown first surface-core pose " + firstPose);
        pose = firstPose;
        require(!RenderCompatibility.lateWorldPasses(), "Surface horizon qualifier requires the native non-pack path");
        game.options.hideGui = true; game.options.fov().set(70); game.options.bobView().set(false);
        game.options.renderDistance().set(6); game.options.simulationDistance().set(5); game.options.broadcastOptions();
        game.options.framerateLimit().set(60);
        GLFW.glfwSetWindowSize(game.getWindow().getWindow(), 1920, 1080);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, camera);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, rendering);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, hostLighting);
    }

    boolean tick() throws Exception {
        try { return tickOwned(); }
        catch (Exception exception) {
            evidence.append("FAILURE ").append(exception).append(" stage=").append(stage)
                    .append(" pose=").append(pose).append(" mode=").append(mode).append('\n');
            try { Files.writeString(output().resolve("earth-surface-core-failure.txt"), evidence); }
            catch (java.io.IOException writeFailure) { exception.addSuppressed(writeFailure); }
            restore(); throw exception;
        }
    }

    private boolean tickOwned() throws Exception {
        require(System.nanoTime() - started < 900_000_000_000L, "Surface-core qualifier exceeded 900s");
        if (failure != null) { throw failure; }
        if (!pending.isDone()) { return false; }
        pending.join(); ticks++;
        if (stage == 0) {
            if (game.screen != null || game.getOverlay() != null) { return false; }
            game.player.connection.sendCommand("astra-flight map"); next(1); return false;
        }
        if (stage == 1) {
            if (!(game.screen instanceof CosmosMapScreen map)) { return false; }
            renderer = (CosmosRenderer) field(map.controller(), "renderer");
            options = (RenderOptions) field(map.controller(), "options"); map.onClose();
            previousAutomatic = options.autoExposure(); previousExposure = options.exposure(); previousCover = options.cloudCoverSetting();
            previousQuality = options.quality();
            while (options.quality() != RenderOptions.Quality.BALANCED) { options.cycleQuality(); }
            options.setAutoExposure(false); options.setExposure(1); game.player.connection.sendCommand("astra-render cloud-cover 0.55");
            diagnostic = new EarthSurfaceCoreShader(); evidence.append(diagnostic.sourceHashes()).append('\n');
            evidence.append("quality=").append(options.quality()).append(" exposure=1 autoExposure=false viewport=1920x1080 hostCap=60")
                    .append(" bloom=").append(options.bloom()).append(" strength=").append(options.bloomStrength())
                    .append(" threshold=").append(options.bloomThreshold()).append(" radius=").append(options.bloomRadius())
                    .append(" GPU=").append(GL11.glGetString(GL11.GL_RENDERER)).append(" driver=").append(GL11.glGetString(GL11.GL_VERSION))
                    .append('\n');
            var server = game.getSingleplayerServer();
            pending = server.submit(() -> {
                server.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
                var player = server.getPlayerList().getPlayers().getFirst(); player.setGameMode(GameType.SPECTATOR);
                player.teleportTo(server.getLevel(RocketService.FLIGHT), 0, 200, 0, 0, 16.260205f);
            });
            next(2); return false;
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
            evidence.append("frozenGameTime=").append(clock.gameTime()).append(" frozenDayTime=").append(clock.dayTime()).append('\n');
        renderer.setContinentalEarth(ContinentalTerrain.CURRENT_VERSION); setPose(); next(3); return false;
        }
        if (stage == 3) {
            boolean hostOnly = ORDER[mode] == EarthSurfaceCoreShader.Mode.HOST_ONLY;
            if (ticks < 50 || System.nanoTime() - settledAt < 3_000_000_000L || !hostOnly && !ready()) { return false; }
            if (POSES[pose].foreground() && !game.level.getBlockState(new BlockPos(0, 201, 4)).is(Blocks.WHITE_CONCRETE)) { return false; }
            clearQueries(); gpuMillis.clear(); measuringAt = System.nanoTime();
            measuring = !hostOnly && ORDER[mode] != EarthSurfaceCoreShader.Mode.PREDICATE;
            next(4); return false;
        }
        if (stage == 4) {
            if (System.nanoTime() - measuringAt < (measuring ? 4_000_000_000L : 250_000_000L)) { return false; }
            measuring = false; capturedDepth = null; depthRequested = true; next(5); return false;
        }
        if (stage == 5) {
            if (capturedDepth == null) { return false; }
            capture();
            if (++mode == ORDER.length) {
                mode = 0;
                if (++pose == POSES.length) {
                    Files.writeString(output().resolve("earth-surface-core-results.txt"), evidence);
                    restore(); return true;
                }
                setPose();
            } else { settledAt = System.nanoTime(); }
            next(3); return false;
        }
        throw new IllegalStateException("Unknown surface-core stage " + stage);
    }

    private void setPose() {
        baselineLinear = disabledLinear = enabledLinear = hostDepth = baselineEndpointDepth = null;
        baselinePixels = disabledPixels = enabledPixels = hostPixels = null;
        identityFailure = null; differences.clear(); baselineLightPixels = null;
        var earth = system.bodies().stream().filter(body -> body.id().equals("earth")).findFirst().orElseThrow();
        var fixed = SurfaceDefinition.byBody("earth").frame(system, 0, 0);
        var center = system.positionAt(earth, 0); var sun = center.multiply(-1).normalized();
        double latitude = Math.toRadians(48), longitude = Math.toRadians(-28);
        var normal = fixed.toSystemDirection(new SpaceVector(Math.cos(latitude) * Math.cos(longitude),
                Math.sin(latitude), Math.cos(latitude) * Math.sin(longitude)));
        observer = center.add(normal.multiply(earth.radiusMeters() + POSES[pose].altitude()));
        var tangent = sun.subtract(normal.multiply(sun.dot(normal))).normalized();
        localToSystem = FlightOrientation.fromAngles(Math.toDegrees(Math.atan2(-tangent.x(), tangent.z())),
                -Math.toDegrees(Math.asin(tangent.y())), 0);
        localToSystem = localToSystem.rotateLocal(0, 0,
                Math.toDegrees(Math.atan2(-normal.dot(localToSystem.left()), normal.dot(localToSystem.up()))));
        require(localToSystem.up().distance(normal) < 1e-10, "Surface frame must map physical up to radial up");
        expectedSun = fixed.toBodyDirection(sun);
        game.options.cloudStatus().set(POSES[pose].clouds() ? CloudStatus.FANCY : CloudStatus.OFF);
        renderer.setQuality(options.quality().ordinal());
        if (POSES[pose].foreground()) {
            var server = game.getSingleplayerServer();
            pending = server.submit(() -> {
                var level = server.getLevel(RocketService.FLIGHT);
                for (int x = -2; x <= 2; x++) {
                    for (int y = 198; y <= 204; y++) { level.setBlock(new BlockPos(x, y, 4), Blocks.WHITE_CONCRETE.defaultBlockState(), 3); }
                }
            });
        }
        evidence.append("pose=").append(POSES[pose]).append(" observer=").append(observer)
                .append(" localToSystem=").append(localToSystem).append(" opacity=").append(opacity())
                .append(" controlledObserver=true physicalPlayer=0,200,0 normalRenderSurface=true\n");
        settledAt = System.nanoTime();
    }

    private float opacity() {
        float amount = (float) Math.clamp((POSES[pose].altitude() - 16_000) / 32_000, 0, 1);
        return amount * amount * (3 - 2 * amount);
    }

    private boolean ready() throws Exception {
        var optics = field(renderer, "atmosphereOptics"); var continental = field(renderer, "continental");
        if ((int) field(optics, "texture") == 0 || field(optics, "pending") != null
                || (int) field(continental, "globe") == 0 || field(continental, "pending") != null
                || field(continental, "grid") == null
                || Arrays.stream((int[]) field(continental, "tiles")).anyMatch(texture -> texture == 0)) { return false; }
        assertFixedCamera();
        var shader = activeShader(); var horizon = shader.getUniform("SurfaceHorizon").getFloatBuffer();
        require(horizon.get(3) == 1, "Actual renderSurface did not set SurfaceHorizon.w=1");
        var endpoint = field(renderer, "endpointClouds");
        require(field(endpoint, "preparedCosmos") == null, "Surface endpoint retained a frame-owned program");
        if (POSES[pose].clouds()) {
            require(field(endpoint, "base") != null && field(endpoint, "clouds") != null,
                    "Cloud surface case did not execute the actual endpoint path");
            if (ORDER[mode] != EarthSurfaceCoreShader.Mode.REGISTERED) {
                require(diagnostic.capturedEndpoint(), "Private surface shader did not receive actual endpoint capture");
            }
        } else {
            require(field(endpoint, "base") == null && field(endpoint, "clouds") == null,
                    "Clouds-off surface case retained endpoint targets");
        }
        var sun = shader.getUniform("EarthCloudSun").getFloatBuffer();
        return new SpaceVector(sun.get(0), sun.get(1), sun.get(2)).distance(expectedSun) < .000002;
    }

    private void render(RenderLevelStageEvent event) {
        if (renderer == null || observer == null || diagnostic == null) { return; }
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL && depthRequested) {
            try {
                var target = game.getMainRenderTarget();
                capturedDepth = readAttachment(target.frameBufferId, target.width, target.height, true); depthRequested = false;
            } catch (Exception exception) { failure = new IllegalStateException("Surface-core foreground depth read failed", exception); }
        }
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY || RenderCompatibility.shadowPass()) { return; }
        int query = 0;
        try {
            collectQueries();
            if (measuring && queries.size() < 64 && gpuMillis.size() + queries.size() < 2048
                    && GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) == 0) {
                query = GL15.glGenQueries(); GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, query);
            }
            diagnostic.render(renderer, ORDER[mode], () -> renderer.renderSurface(event, system, observer,
                    0, 0, null, 1, localToSystem, opacity()));
        } catch (Exception exception) { failure = new IllegalStateException("Surface-core draw failed", exception); }
        finally { if (query != 0) { GL15.glEndQuery(GL33.GL_TIME_ELAPSED); queries.addLast(query); } }
    }

    private void prepareHostLighting(RenderFrameEvent.Pre event) {
        if (restored || observer == null || !POSES[pose].foreground()) { return; }
        try {
            var light = game.gameRenderer.lightTexture();
            if (!hostLightPinned) {
                previousFlicker = hostFlicker.getFloat(light); hostLightPinned = true;
                evidence.append("foregroundHostLight controlledInput=blockLightRedFlicker fixedValue=0")
                        .append(" original=").append(previousFlicker)
                        .append(" ambientLight=").append(game.level.dimensionType().ambientLight())
                        .append(" vanillaLightmapCalculation=true restoredOnExit=true\n");
            }
            // Server freeze does not freeze GameRenderer.tick/LightTexture.tick. In the flight
            // dimension ambientLight=0.2 makes even block-light level 0 depend on random flicker.
            // Pin only that independent fixture input before the normal host lightmap calculation.
            hostFlicker.setFloat(light, 0); hostLightDirty.setBoolean(light, true); pinnedLightFrames++;
        } catch (ReflectiveOperationException exception) {
            failure = new IllegalStateException("Cannot hold the foreground oracle's host light input", exception);
        }
    }

    private void captureHostLighting(String name) throws Exception {
        var light = game.gameRenderer.lightTexture();
        var image = (com.mojang.blaze3d.platform.NativeImage) field(light, "lightPixels");
        int[] pixels = new int[image.getWidth() * image.getHeight()];
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) { pixels[y * image.getWidth() + x] = image.getPixelRGBA(x, y); }
        }
        image.writeToFile(output().resolve("earth-surface-core-" + name + "-host-lightmap.png"));
        if (baselineLightPixels == null) { baselineLightPixels = pixels; }
        int changed = 0;
        for (int i = 0; i < pixels.length; i++) { if (pixels[i] != baselineLightPixels[i]) { changed++; } }
        evidence.append(name).append(" hostLightmapChanged=").append(changed)
                .append(" hostLightmapHash=").append(Integer.toUnsignedString(Arrays.hashCode(pixels), 16))
                .append(" pinnedFrames=").append(pinnedLightFrames).append(" currentFlicker=")
                .append(hostFlicker.getFloat(light)).append('\n');
        require(hostLightPinned && pinnedLightFrames > 0 && changed == 0,
                "Foreground oracle host lighting was absent or changed independently of the celestial shader");
    }

    private void capture() throws Exception {
        String name = POSES[pose].name() + "-" + mode + "-" + ORDER[mode].name().toLowerCase(Locale.ROOT);
        collectQueries();
        if (!gpuMillis.isEmpty()) {
            var samples = gpuMillis.stream().sorted().toList();
            evidence.append(name).append(" GPU_scope=controlled-renderSurface-HDR-bloom n=").append(samples.size())
                    .append(" medianMs=").append(samples.get(samples.size() / 2))
                    .append(" p95Ms=").append(samples.get((int) Math.ceil(samples.size() * .95) - 1))
                    .append(" pendingDiscarded=").append(queries.size()).append('\n');
        }
        clearQueries();
        if (POSES[pose].foreground()) { captureHostLighting(name); }
        int[] pixels;
        try (var image = Screenshot.takeScreenshot(game.getMainRenderTarget())) {
            image.writeToFile(output().resolve("earth-surface-core-" + name + ".png"));
            pixels = new int[image.getWidth() * image.getHeight()];
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) { pixels[y * image.getWidth() + x] = image.getPixelRGBA(x, y); }
            }
        }
        if (ORDER[mode] == EarthSurfaceCoreShader.Mode.HOST_ONLY) {
            hostPixels = pixels; hostDepth = capturedDepth;
        } else {
            assertFixedCamera();
            require(!RenderCompatibility.lateWorldPasses(), "Render context changed during the native surface oracle");
            int expectedContext = ORDER[mode] == EarthSurfaceCoreShader.Mode.DISABLED ? 0 : 1;
            evidence.append(name).append(" appliedNativeContext=").append(diagnostic.appliedContext())
                    .append(" expectedContext=").append(expectedContext).append('\n');
            require(diagnostic.appliedContext() == expectedContext,
                    "Surface draw did not consume its native or forced-legacy context");
            evidence.append(name).append(" cameraOwner=shared fixedExposure=1 autoExposureUniform=0\n");
            captureEndpointDepth(name);
            boolean endpointMask = ORDER[mode] == EarthSurfaceCoreShader.Mode.PREDICATE && diagnostic.capturedEndpoint();
            float[] linear = readLinear(endpointMask);
            evidence.append(name).append(" predicateFromRawEndpointBase=").append(endpointMask)
                    .append(" finalHorizon=1 opacity=").append(opacity()).append('\n');
            if (mode == 1) { baselinePixels = pixels; baselineLinear = linear; }
            if (mode == 2) { disabledPixels = pixels; disabledLinear = linear; }
            if (mode == 3) { enabledPixels = pixels; enabledLinear = linear; }
            if (ORDER[mode] != EarthSurfaceCoreShader.Mode.PREDICATE) {
                compare(name, baselineLinear, linear, baselinePixels, pixels);
            } else {
                int guarded = 0;
                for (int p = 0; p < linear.length / 4; p++) {
                    int at = p * 4;
                    require(Float.isFinite(linear[at]) && Float.isFinite(linear[at + 3]), "Nonfinite surface predicate");
                    if (linear[at] == 1) {
                        guarded++;
                        require(linear[at + 1] == 1 && linear[at + 2] == 1, "False surface opaque guard pixel=" + p);
                    }
                    require(linear[at + 3] == (linear[at] == 1 ? 0 : 1), "Surface background call mask mismatch pixel=" + p);
                }
                evidence.append(name).append(" guarded=").append(guarded).append(" falseGuards=0\n");
                require(guarded > 1000, "Surface exclusion was not removed at the real renderSurface call");
                for (int component : differences) {
                    int at = component / 4 * 4;
                    evidence.append(name).append(" differenceComponent=").append(component).append(" mask=")
                            .append(linear[at]).append(',').append(linear[at + 1]).append(',')
                            .append(linear[at + 2]).append(',').append(linear[at + 3]).append('\n');
                }
                compare(name + "-same-program", disabledLinear, enabledLinear, disabledPixels, enabledPixels);
            }
        }
        if (POSES[pose].foreground()) {
            int covered = 0, altered = 0, depthAltered = 0;
            int width = game.getMainRenderTarget().width, height = game.getMainRenderTarget().height;
            for (int pixel = 0; pixel < hostDepth.length; pixel++) {
                require(Float.isFinite(capturedDepth[pixel]), "Nonfinite foreground depth");
                if (hostDepth[pixel] < .99999f) {
                    covered++;
                    int screenPixel = (height - 1 - pixel / width) * width + pixel % width;
                    if (hostPixels[screenPixel] != pixels[screenPixel]) { altered++; }
                    if (Float.floatToRawIntBits(hostDepth[pixel]) != Float.floatToRawIntBits(capturedDepth[pixel])) { depthAltered++; }
                }
            }
            evidence.append(name).append(" realForegroundPixels=").append(covered)
                    .append(" changedColor=").append(altered).append(" changedDepth=").append(depthAltered).append('\n');
            require(covered > 1000 && altered == 0 && depthAltered == 0, "Real opaque foreground was changed or absent");
        }
        if (identityFailure != null && mode >= 4) { throw identityFailure; }
        require(GL11.glGetError() == GL11.GL_NO_ERROR, "Surface-core capture found a GL error");
        Files.writeString(output().resolve("earth-surface-core-progress.txt"), evidence);
    }

    private void compare(String name, float[] reference, float[] actual, int[] referencePixels, int[] pixels) {
        int count = 0, display = 0; double maximum = 0;
        require(reference.length == actual.length && referencePixels.length == pixels.length, "Surface oracle dimensions changed");
        for (int i = 0; i < actual.length; i++) {
            require(Float.isFinite(reference[i]) && Float.isFinite(actual[i]), "Nonfinite surface RGBA32F");
            if (Float.floatToRawIntBits(reference[i]) != Float.floatToRawIntBits(actual[i])) {
                if (count < 8) {
                    evidence.append(name).append(" component=").append(i).append(" before=").append(reference[i])
                            .append(" after=").append(actual[i]).append('\n');
                    if (differences.size() < 8 && !differences.contains(i)) { differences.add(i); }
                }
                count++; maximum = Math.max(maximum, Math.abs((double) reference[i] - actual[i]));
            }
        }
        for (int i = 0; i < pixels.length; i++) { if (referencePixels[i] != pixels[i]) { display++; } }
        evidence.append(name).append(" rawRgbaDifferent=").append(count).append(" displayDifferent=").append(display)
                .append(" maxLinearError=").append(maximum).append('\n');
        if (count != 0 || display != 0) {
            var mismatch = new IllegalStateException("Surface-core strict identity failed " + name + ": " + count + "/" + display);
            // Keep the first strict failure, but finish foreground/depth diagnostics before throwing.
            if (identityFailure == null) { identityFailure = mismatch; }
        }
    }

    private void assertFixedCamera() throws ReflectiveOperationException {
        require(!options.autoExposure() && options.exposure() == 1.0f,
                "Surface identity requires the unchanged fixed exposure setting");
        var bloom = field(renderer, "bloom");
        var meter = field(bloom, "exposureMeter");
        require(!(boolean) field(bloom, "ownsExposure") && field(meter, "frameOptions") == options,
                "Surface oracle must borrow the production frame camera and its options");
        var composite = (ShaderInstance) field(bloom, "composite");
        require(composite.getUniform("AutoExposure").getIntBuffer().get(0) == 0
                        && composite.getUniform("Exposure").getFloatBuffer().get(0) == 1.0f,
                "Surface display did not consume the fixed shared camera");
    }

    private void captureEndpointDepth(String name) throws Exception {
        if (!POSES[pose].clouds()) { return; }
        var base = field(field(renderer, "endpointClouds"), "base");
        require(base != null, "Cloud identity requires this frame's actual terrain endpoints");
        int width = (int) field(base, "width"), height = (int) field(base, "height");
        require(width == game.getMainRenderTarget().width && height == game.getMainRenderTarget().height,
                "Actual endpoint extent differs from the current scene");
        float[] depth = readAttachment((int) field(base, "framebuffer"), width, height, true);
        if (baselineEndpointDepth == null) { baselineEndpointDepth = depth; }
        require(depth.length == baselineEndpointDepth.length, "Actual endpoint dimensions changed between modes");
        int changed = 0, mapped = 0;
        for (int pixel = 0; pixel < depth.length; pixel++) {
            require(Float.isFinite(depth[pixel]) && depth[pixel] >= 0 && depth[pixel] <= 1,
                    "Nonfinite or invalid actual endpoint depth pixel=" + pixel);
            if (depth[pixel] > 0 && depth[pixel] < 1) { mapped++; }
            if (Float.floatToRawIntBits(depth[pixel]) != Float.floatToRawIntBits(baselineEndpointDepth[pixel])) {
                changed++;
            }
        }
        evidence.append(name).append(" actualEndpointDepthChanged=").append(changed)
                .append(" mappedEndpoints=").append(mapped).append(" endpointPixels=").append(depth.length).append('\n');
        require(mapped > 1000 && changed == 0, "Actual mapped terrain endpoints changed or were absent");
    }

    private float[] readLinear(boolean endpointBase) throws Exception {
        // The resolver transforms captured colors. Read truth flags from the actual main draw,
        // while all ordinary identity comparisons still observe the final resolved HDR scene.
        Object scene = endpointBase ? field(field(renderer, "endpointClouds"), "base")
                : field(field(renderer, "bloom"), "scene");
        require(scene != null, "Current predicate endpoint attachment is missing");
        int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, (int) field(scene, endpointBase ? "color" : "texture"));
            require(GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT) == GL30.GL_RGBA32F,
                    "Surface oracle requires actual RGBA32F scene");
        } finally { GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture); }
        return readAttachment((int) field(scene, "framebuffer"), (int) field(scene, "width"), (int) field(scene, "height"), false);
    }

    private static float[] readAttachment(int framebuffer, int width, int height, boolean depth) {
        int oldFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int oldBuffer = GL11.glGetInteger(GL11.GL_READ_BUFFER), oldPack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int[] names = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_PIXELS, GL11.GL_PACK_SKIP_ROWS};
        int[] old = Arrays.stream(names).map(GL11::glGetInteger).toArray();
        var data = MemoryUtil.memAllocFloat(width * height * (depth ? 1 : 4));
        try {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
            GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0); GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int name : names) { GL11.glPixelStorei(name, name == GL11.GL_PACK_ALIGNMENT ? 1 : 0); }
            GL11.glReadPixels(0, 0, width, height, depth ? GL11.GL_DEPTH_COMPONENT : GL11.GL_RGBA, GL11.GL_FLOAT, data);
            float[] result = new float[data.remaining()]; data.get(result); return result;
        } finally {
            MemoryUtil.memFree(data); GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldFramebuffer); GL11.glReadBuffer(oldBuffer);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, oldPack);
            for (int i = 0; i < names.length; i++) { GL11.glPixelStorei(names[i], old[i]); }
        }
    }

    private void collectQueries() {
        while (!queries.isEmpty() && GL15.glGetQueryObjecti(queries.getFirst(), GL15.GL_QUERY_RESULT_AVAILABLE) != 0) {
            int query = queries.removeFirst(); gpuMillis.add(GL33.glGetQueryObjectui64(query, GL15.GL_QUERY_RESULT) / 1e6);
            GL15.glDeleteQueries(query);
        }
    }

    private void clearQueries() { while (!queries.isEmpty()) { GL15.glDeleteQueries(queries.removeFirst()); } }
    private ShaderInstance activeShader() throws ReflectiveOperationException {
        return ORDER[mode] == EarthSurfaceCoreShader.Mode.REGISTERED ? (ShaderInstance) field(renderer, "shader") : diagnostic;
    }
    private void restore() {
        if (restored) { return; }
        restored = true; measuring = false; observer = null; clearQueries();
        if (options != null) {
            options.setAutoExposure(previousAutomatic); options.setExposure(previousExposure);
            while (options.quality() != previousQuality) { options.cycleQuality(); }
            game.player.connection.sendCommand(previousCover < 0 ? "astra-render cloud-cover auto" : "astra-render cloud-cover " + previousCover);
        }
        game.options.cloudStatus().set(previousClouds);
        if (diagnostic != null) { diagnostic.close(); diagnostic = null; }
        if (frozenClock != null && frozenClock.isDone() && !frozenClock.isCompletedExceptionally()) {
            var server = game.getSingleplayerServer();
            if (server != null) { server.execute(() -> server.tickRateManager().setFrozen(frozenClock.join().previous())); }
        }
        NeoForge.EVENT_BUS.unregister(camera); NeoForge.EVENT_BUS.unregister(rendering);
        NeoForge.EVENT_BUS.unregister(hostLighting);
        if (hostLightPinned) {
            try {
                var light = game.gameRenderer.lightTexture();
                hostFlicker.setFloat(light, previousFlicker); hostLightDirty.setBoolean(light, true);
            } catch (ReflectiveOperationException exception) {
                throw new IllegalStateException("Cannot restore the foreground oracle's host light input", exception);
            }
        }
    }
    private Path output() throws java.io.IOException {
        var path = game.gameDirectory.toPath().resolve("evidence"); Files.createDirectories(path); return path;
    }
    private void next(int next) { stage = next; ticks = 0; }
    private static Field lightField(String name) {
        try {
            var field = net.minecraft.client.renderer.LightTexture.class.getDeclaredField(name);
            field.setAccessible(true); return field;
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Pinned host lightmap input is unavailable: " + name, exception);
        }
    }
    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void require(boolean valid, String message) { if (!valid) { throw new IllegalStateException(message); } }
    private record FrozenClock(boolean previous, long gameTime, long dayTime) { }
}
