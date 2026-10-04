package dev.lexawhatt.astraengine.verification;

import dev.lexawhatt.astraengine.api.AstraSky;
import dev.lexawhatt.astraengine.client.compat.RenderCompatibility;
import dev.lexawhatt.astraengine.client.flight.CosmosMapScreen;
import dev.lexawhatt.astraengine.client.flight.FlightCamera;
import dev.lexawhatt.astraengine.client.flight.RocketController;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.client.render.RenderOptions;
import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.server.EarthWorlds;
import dev.lexawhatt.astraengine.server.PlanetSurfaceWorlds;
import dev.lexawhatt.astraengine.server.PreparedPlayerReturn;
import dev.lexawhatt.astraengine.server.SkyService;
import dev.lexawhatt.astraengine.surface.ContinentalTerrain;
import dev.lexawhatt.astraengine.surface.EarthChart;
import dev.lexawhatt.astraengine.surface.EarthEphemeris;
import dev.lexawhatt.astraengine.surface.GeographicPosition;
import dev.lexawhatt.astraengine.surface.SurfaceDefinition;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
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
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;

/** Real production camera and handoff qualification. Readbacks are functional evidence, never FPS measurements. */
final class SharedCameraScenario {
    private record Window(String name, double altitude, boolean automatic, boolean night,
                          boolean clouds, int width, int height, boolean reload) { }
    private static final Window[] WINDOWS = {
            new Window("20km-day-auto", 20_000, true, false, true, 1920, 1080, false),
            new Window("32km-day-auto", 32_000, true, false, true, 1920, 1080, false),
            new Window("47km-day-auto", 47_500, true, false, true, 1920, 1080, false),
            new Window("48km-day-auto", 48_500, true, false, true, 1920, 1080, false),
            new Window("100km-day-auto", 100_200, true, false, true, 1920, 1080, false),
            new Window("100km-day-clear", 100_200, true, false, false, 1920, 1080, false),
            new Window("32km-return-auto", 32_000, true, false, true, 1920, 1080, false),
            new Window("32km-night-auto", 32_000, true, true, true, 1920, 1080, false),
            new Window("32km-night-clear", 32_000, true, true, false, 1920, 1080, false),
            new Window("32km-day-resized", 32_000, true, false, true, 1279, 719, false),
            new Window("32km-day-fixed", 32_000, false, false, true, 1920, 1080, false),
            new Window("32km-day-auto-restored", 32_000, true, false, true, 1920, 1080, false),
            new Window("32km-day-reloaded", 32_000, true, false, true, 1920, 1080, true)
    };
    private final Minecraft game = Minecraft.getInstance();
    private final Consumer<RenderFrameEvent.Post> before = event -> beforeMeter();
    private final Consumer<RenderFrameEvent.Post> after = event -> afterMeter();
    private final Consumer<RenderLevelStageEvent> navigation = this::verifyDisplayedNavigation;
    private final long started = System.nanoTime();
    private final StringBuilder rows = new StringBuilder("window,seconds,dimension,altitude,automatic,width,height,blend,submitted_scenes,presented_texture,presented_ev,next_ev,target_ev,meter_luminance,adapt_seconds,expected_next_ev\n");
    private final StringBuilder report = new StringBuilder("Actual production shared camera. Public ORBIT and ordinary movement; registered renderers only. Readbacks and screenshots invalidate FPS claims.\n");
    private CompletableFuture<?> pending = CompletableFuture.completedFuture(null);
    private CompletableFuture<Boolean> sourceReady;
    private CompletableFuture<String> positionProbe;
    private long positionProbeAt;
    private int positionProbeSequence;
    private final StringBuilder positioning = new StringBuilder(
            "Read-only 1 Hz client/server positioning diagnostics. Rows are retained before stage timeouts.\n");
    private RocketController controller;
    private FlightCamera flightCamera;
    private RenderOptions options;
    private Object ground, orbital, meter;
    private RuntimeException failure;
    private String sourceDimension;
    private long selectedDay, stageStarted = System.nanoTime(), sampleAt;
    private int stage, ticks, window, samples, navigationFrames;
    private double maximumHudDistanceError, maximumMarkerProjectionError;
    private double requestedSpeed = -1;
    private float[] presented;
    private int presentedTexture, sourceCount;
    private float blend;
    private boolean restored, previousAutomatic;
    private float previousExposure, previousCover;
    private final CloudStatus previousClouds = game.options.getCloudsType();
    private final int previousWidth = game.getWindow().getWidth(), previousHeight = game.getWindow().getHeight();

    SharedCameraScenario() {
        require(game.getSingleplayerServer() != null && game.player != null, "Camera fixture requires its disposable integrated world");
        game.options.pauseOnLostFocus = false;
        game.options.bobView().set(false); game.options.fov().set(70);
        game.options.renderDistance().set(12); game.options.simulationDistance().set(12);
        game.options.broadcastOptions();
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, before);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, after);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, navigation);
    }

    boolean tick() throws Exception {
        try { return advance(); }
        catch (Exception exception) {
            report.append("FAILURE stage=").append(stage).append(" window=").append(window).append(' ').append(exception).append('\n');
            try { retain(); } catch (Exception retaining) { exception.addSuppressed(retaining); }
            restore(); throw exception;
        }
    }

    private boolean advance() throws Exception {
        positionTelemetry();
        require(System.nanoTime() - started < 900_000_000_000L, "Shared camera qualification exceeded 900s");
        require(System.nanoTime() - stageStarted < 150_000_000_000L, "Shared camera stage exceeded 150s");
        if (failure != null) { throw failure; }
        if (!pending.isDone()) { return false; }
        pending.join(); ticks++;
        if (stage == 0) {
            if (!ready()) { return false; }
            command("astra-flight map"); next(1); return false;
        }
        if (stage == 1) {
            if (!(game.screen instanceof CosmosMapScreen map)) { return false; }
            controller = map.controller(); map.onClose();
            flightCamera = (FlightCamera) field(controller, "flightCamera");
            options = (RenderOptions) field(controller, "options");
            orbital = field(controller, "renderer");
            ground = field(game.level.effects(), "renderer");
            meter = field(field(orbital, "bloom"), "exposureMeter");
            require(meter != null && field(meter, "frameOptions") == options, "Production Cosmos does not borrow the shared camera");
            require(field(field(ground, "bloom"), "exposureMeter") == meter
                    && field(field(ground, "volumes"), "exposure") == meter, "Ground sky/clouds use a different camera owner");
            previousAutomatic = options.autoExposure(); previousExposure = options.exposure(); previousCover = options.cloudCoverSetting();
            command("astra sun reset"); command("astra-render cloud-cover 0.55");
            setupSource(); next(2); return false;
        }
        if (stage == 2) {
            if (!ready() || ticks < 40 || !game.level.dimension().location().toString().equals(sourceDimension)) { return false; }
            var server = game.getSingleplayerServer();
            if (sourceReady == null || !sourceReady.join()) {
                sourceReady = server.submit(() -> PreparedPlayerReturn.acceptsSource(server, server.getPlayerList().getPlayers().getFirst()));
                pending = sourceReady; return false;
            }
            command("astra-flight orbit"); next(3); return false;
        }
        if (stage == 3) {
            if (!ready() || ticks < 30 || !controller.active() || automaticCamera()) { return false; }
            verifyBoundaryAcknowledgementNamespaces();
            configure(); next(4); return false;
        }
        if (stage == 4) {
            if (!ready() || automaticCamera()) { releaseKeys(); return false; }
            if (!positionNormally(WINDOWS[window].altitude())) { return false; }
            releaseKeys(); next(5); return false;
        }
        if (stage == 5) {
            releaseKeys();
            if (!ready() || ticks < 25 || automaticCamera() || controller.snapshot().velocity().length() > .1) { return false; }
            aimScene(); samples = 0; sampleAt = 0; navigationFrames = 0;
            maximumHudDistanceError = 0; maximumMarkerProjectionError = 0; next(6); return false;
        }
        if (stage == 6) {
            require(ready(), "UI or loading interrupted a settled camera window");
            require(Math.abs(altitude() - WINDOWS[window].altitude()) < 600, "Settled camera altitude changed");
            if (System.nanoTime() - stageStarted < 10_000_000_000L || samples < 24) { return false; }
            if (!terrainCoverageReady()) { return false; }
            require(navigationFrames > 0, "No actual navigation camera frame was checked");
            report.append("Navigation frames=").append(navigationFrames).append(" maximumHudDistanceErrorMeters=")
                    .append(maximumHudDistanceError).append(" maximumMarkerNdcError=")
                    .append(maximumMarkerProjectionError).append('\n');
            try (var image = Screenshot.takeScreenshot(game.getMainRenderTarget())) {
                image.writeToFile(output().resolve(WINDOWS[window].name() + ".png"));
            }
            report.append(WINDOWS[window]).append(" samples=").append(samples).append(" PASS\n");
            terrainCoverageReport(); retain();
            if (++window == WINDOWS.length) { report.append("PASS all actual production camera windows\n"); retain(); restore(); return true; }
            configure(); next(4); return false;
        }
        throw new IllegalStateException("Unknown shared camera stage " + stage);
    }

    private void setupSource() {
        var server = game.getSingleplayerServer();
        pending = server.submit(() -> {
            server.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
            server.getGameRules().getRule(GameRules.RULE_WEATHER_CYCLE).set(false, server);
            server.overworld().setWeatherParameters(100000, 0, false, false);
            var location = new GeographicPosition(Math.toRadians(35), Math.toRadians(-1), 0);
            double best = Double.POSITIVE_INFINITY;
            for (long day = 0; day < 24000; day += 100) {
                var ephemeris = EarthEphemeris.sample(AstraSky.profile(server), day, 0);
                var sun = ephemeris.frame().centerMeters().multiply(-1).normalized();
                double error = Math.abs(ephemeris.frame().toSystemDirection(location.normal()).dot(sun) - Math.sin(Math.toRadians(20)));
                if (error < best) { best = error; selectedDay = day; }
            }
            server.overworld().setDayTime(selectedDay);
            int version = EarthWorlds.terrainVersion(server);
            var terrain = new ContinentalTerrain(version, ContinentalTerrain.SEED).sample(location.normal());
            var address = new GeographicPosition(location.latitudeRadians(), location.longitudeRadians(), terrain.waterMeters() + 30);
            var chart = EarthChart.owner(address, version).orElseThrow();
            var level = PlanetSurfaceWorlds.ensure(server, chart); var feet = chart.resolve(address).orElseThrow();
            var player = server.getPlayerList().getPlayers().getFirst();
            player.setGameMode(GameType.SPECTATOR);
            player.teleportTo(level, feet.x(), feet.y(), feet.z(), 0, -90);
            player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            SkyService.sendWeather(player); sourceDimension = chart.dimensionId();
        });
    }

    private void configure() {
        var current = WINDOWS[window];
        options.setAutoExposure(current.automatic()); options.setExposure(1);
        game.options.cloudStatus().set(current.clouds() ? CloudStatus.FANCY : CloudStatus.OFF);
        GLFW.glfwSetWindowSize(game.getWindow().getWindow(), current.width(), current.height());
        requestedSpeed = -1;
        var server = game.getSingleplayerServer();
        CompletableFuture<?> clock = server.submit(() -> {
            server.overworld().setDayTime(selectedDay + (current.night() ? 12000 : 0));
            SkyService.sendWeather(server.getPlayerList().getPlayers().getFirst());
        });
        pending = current.reload() ? CompletableFuture.allOf(clock, game.reloadResourcePacks()) : clock;
    }

    private boolean positionNormally(double target) throws Exception {
        require(controller.active(), "Production positioning lost flight controls");
        var view = controller.view(); var frame = view.surfaceFrame(controller.currentSystem(), SurfaceDefinition.byBody("earth"));
        var radial = view.position().subtract(frame.centerMeters());
        double error = target - (radial.length() - frame.radiusMeters());
        if (Math.abs(error) < 120) { return true; }
        flightCamera.reset(aim(radial.normalized().multiply(Math.signum(error))));
        double speed = Math.clamp(Math.abs(error) * .45, 100, 20000);
        if (ticks % 10 == 1 && (requestedSpeed < 0 || Math.abs(requestedSpeed - speed) > 20)) {
            require(controller.setSpeed(speed), "Ordinary speed request rejected"); requestedSpeed = speed;
        }
        game.mouseHandler.grabMouse(); game.options.keyUp.setDown(true); return false;
    }

    private void positionTelemetry() throws Exception {
        if (positionProbe != null && positionProbe.isDone()) {
            positioning.append(positionProbe.join()).append('\n'); positionProbe = null;
            Files.writeString(output().resolve("shared-camera-positioning.txt"), positioning);
        }
        long now = System.nanoTime();
        if (controller == null || stage < 3 || window >= WINDOWS.length || now < positionProbeAt) { return; }
        positionProbeAt = now + 1_000_000_000L;
        int probe = ++positionProbeSequence;
        var snapshot = controller.snapshot();
        var view = controller.view();
        var frame = view.surfaceFrame(controller.currentSystem(), SurfaceDefinition.byBody("earth"));
        var radial = view.position().subtract(frame.centerMeters());
        var renderer = listenerOwner(dev.lexawhatt.astraengine.client.surface.EarthBoundaryRenderer.class);
        var boundary = field(renderer, "boundary");
        var current = (dev.lexawhatt.astraengine.surface.EarthBoundarySnapshot) field(boundary, "current");
        positioning.append("CLIENT probe=").append(probe).append(" seconds=").append((now - started) / 1e9)
                .append(" stage=").append(stage).append(" window=").append(window)
                .append(" pending=").append(!pending.isDone()).append(" ready=").append(ready())
                .append(" dimension=").append(game.level == null ? "none" : game.level.dimension().location())
                .append(" target=").append(WINDOWS[window].altitude()).append(" altitude=").append(radial.length() - frame.radiusMeters())
                .append(" error=").append(WINDOWS[window].altitude() - radial.length() + frame.radiusMeters())
                .append(" selected=").append(snapshot.speedMetersPerSecond()).append(" velocity=").append(snapshot.velocity())
                .append(" position=").append(snapshot.position()).append(" epoch=").append(snapshot.navigationEpoch())
                .append(" revision=").append(snapshot.revision()).append(" orientation=").append(controller.orientation())
                .append(" radialDot=").append(controller.orientation().forward().dot(radial.normalized()))
                .append(" automatic=").append(automaticCamera()).append(" controls=").append(invoke(controller, "controlsAvailable"))
                .append(" input=").append(field(controller, "forward")).append('/').append(field(controller, "strafe"))
                .append('/').append(field(controller, "vertical")).append(" keys=").append(game.options.keyUp.isDown())
                .append('/').append(game.options.keyDown.isDown()).append('/').append(game.options.keyJump.isDown())
                .append('/').append(game.options.keyShift.isDown()).append(" activeWindow=").append(game.isWindowActive())
                .append(" mouse=").append(game.mouseHandler.isMouseGrabbed()).append(" paused=").append(game.isPaused())
                .append(" screen=").append(game.screen == null ? "none" : game.screen.getClass().getSimpleName())
                .append(" overlay=").append(game.getOverlay() == null ? "none" : game.getOverlay().getClass().getSimpleName())
                .append(" boundary=").append(boundarySummary(current)).append(" clientReady=").append(field(renderer, "readyRevision"))
                .append(" installed=").append(boundarySummary((dev.lexawhatt.astraengine.surface.EarthBoundarySnapshot) field(renderer, "installed")))
                .append(" meshPending=").append(field(renderer, "pending") != null)
                .append(" failedRevision=").append(field(renderer, "failedRevision"))
                .append(" traversalRevision=").append(invoke(boundary, "traversalRevision"));
        if (game.player != null) { positioning.append(" hostFeet=").append(game.player.position()); }
        positioning.append('\n');
        Files.writeString(output().resolve("shared-camera-positioning.txt"), positioning);
        if (positionProbe == null && game.getSingleplayerServer() != null) {
            var server = game.getSingleplayerServer();
            positionProbe = server.submit(() -> {
                try {
                    var player = server.getPlayerList().getPlayers().getFirst();
                    var runtime = listenerOwner(dev.lexawhatt.astraengine.server.EngineRuntime.class);
                    var boundaries = (dev.lexawhatt.astraengine.server.EarthBoundaryService) field(runtime, "boundaries");
                    var observed = ((Map<?, ?>) field(boundaries, "observations")).get(player.getUUID());
                    var observedView = boundaries.snapshot(player).orElse(null);
                    var rocket = field(runtime, "rocket");
                    var session = ((Map<?, ?>) field(rocket, "sessions")).get(player.getUUID());
                    var pilot = dev.lexawhatt.astraengine.server.ExplorationCatalog.get(server).player(player.getUUID());
                    var chart = PlanetSurfaceWorlds.getCube(player.serverLevel()).orElse(null);
                    var feet = new SpaceVector(player.getX(), player.getY(), player.getZ());
                    var row = new StringBuilder("SERVER probe=").append(probe).append(" tick=").append(server.getTickCount())
                            .append(" dimension=").append(player.serverLevel().dimension().location()).append(" feet=").append(feet)
                            .append(" hostMotion=").append(player.getDeltaMovement()).append(" selected=").append(pilot.speedMetersPerSecond())
                            .append(" velocity=").append(pilot.velocity()).append(" revision=").append(pilot.revision())
                            .append(" boundary=").append(boundarySummary(observedView)).append(" ready=").append(boundaries.ready(player))
                            .append(" readyRevision=").append(observed == null ? -1 : field(observed, "readyRevision"));
                    if (session != null) {
                        var controls = field(session, "controls");
                        row.append(" input=").append(field(session, "input")).append(" bodyFixed=").append(field(session, "bodyFixedInput"))
                                .append(" epoch=").append(field(controls, "navigationEpoch")).append(" sequence=").append(field(controls, "sequence"))
                                .append(" inputTick=").append(field(controls, "inputTick")).append(" received=").append(field(controls, "received"));
                    }
                    if (chart != null) {
                        row.append(" chartMinY=").append(chart.minY()).append(" contains=").append(chart.contains(feet))
                                .append(" altitude=").append(feet.y() + chart.altitudeOriginMeters());
                        // Read-only candidate across the currently approached lower seam; never moves or prepares anything.
                        var target = dev.lexawhatt.astraengine.surface.CubeChartRebase.resolve(chart,
                                feet.add(new SpaceVector(0, -8, 0)), new SpaceVector(0, -8, 0),
                                FlightOrientation.fromAngles(player.getYRot(), player.getXRot(), 0)).orElse(null);
                        if (target != null) {
                            row.append(" lowerCandidate=").append(target.chart().dimensionId()).append(" at=").append(target.feet())
                                    .append(" candidateVisible=").append(observedView != null && observedView.visibleFrom(target.chart(), target.feet()));
                        }
                    }
                    return row.toString();
                } catch (ReflectiveOperationException error) { throw new IllegalStateException("Position probe could not inspect existing owners", error); }
            });
        }
    }

    private static String boundarySummary(dev.lexawhatt.astraengine.surface.EarthBoundarySnapshot view) {
        return view == null ? "none" : view.revision() + "/complete=" + view.complete() + "/sections=" + view.sections().size()
                + "/source=" + view.source().dimensionId() + "/anchor=" + view.anchorFeet();
    }

    /** Verification-only lookup of direct method-reference owners, without adding production service accessors. */
    private static <T> T listenerOwner(Class<T> type) throws ReflectiveOperationException {
        for (Object listener : ((Map<?, ?>) field(NeoForge.EVENT_BUS, "listeners")).keySet()) {
            if (type.isInstance(listener)) { return type.cast(listener); }
            for (var captured : listener.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(captured.getModifiers()) || !type.isAssignableFrom(captured.getType())) { continue; }
                captured.setAccessible(true);
                Object owner = captured.get(listener);
                if (type.isInstance(owner)) { return type.cast(owner); }
            }
        }
        throw new IllegalStateException("Missing registered verification owner " + type.getName());
    }

    /** Deterministic preview2 -> ordinary2 collision through the real client packet handlers, without rendering or movement. */
    private void verifyBoundaryAcknowledgementNamespaces() throws Exception {
        var renderer = listenerOwner(dev.lexawhatt.astraengine.client.surface.EarthBoundaryRenderer.class);
        var earth = (dev.lexawhatt.astraengine.client.surface.EarthStateClient) field(renderer, "earth");
        var isolated = new dev.lexawhatt.astraengine.client.surface.EarthBoundaryClient(earth);
        var chart = earth.cubeChart(sourceDimension).orElseThrow();
        var feet = new SpaceVector(0, chart.minY() + 32.01, 0);
        var section = new dev.lexawhatt.astraengine.surface.EarthBoundarySection(chart,
                net.minecraft.core.SectionPos.of(0, Math.floorDiv((int) Math.floor(feet.y()), 16), 0), new int[4096], new byte[4096], new int[64]);
        var preview = new dev.lexawhatt.astraengine.surface.EarthBoundarySnapshot(2, chart, feet, true, java.util.List.of(section));
        var isolatedRenderer = new dev.lexawhatt.astraengine.client.surface.EarthBoundaryRenderer(earth, isolated);
        var installedField = isolatedRenderer.getClass().getDeclaredField("installed"); installedField.setAccessible(true);
        installedField.set(isolatedRenderer, preview);
        var gate = isolatedRenderer.getClass().getDeclaredMethod("traversalReady",
                dev.lexawhatt.astraengine.surface.EarthBoundarySnapshot.class); gate.setAccessible(true);
        var source = game.level.dimension().location();
        require(!source.toString().equals(chart.dimensionId()), "Namespace regression requires the actual pre-descent flight stage");
        isolated.preview(new dev.lexawhatt.astraengine.network.SpaceBoundaryPreviewReceivedEvent(
                new dev.lexawhatt.astraengine.network.SpaceBoundaryPreviewPayload(source, preview)));
        require(isolated.preparation().orElseThrow() == preview && isolated.traversalRevision() == 0,
                "Space preview entered the ordinary acknowledgement namespace before transfer");
        var bridge = ((dev.lexawhatt.astraengine.client.surface.BoundaryHandoffAccess) game.getConnection()).astra$handoff();
        String[] fields = {"pending", "snapshot", "expiresAt", "installed"};
        Object[] saved = new Object[fields.length];
        for (int i = 0; i < fields.length; i++) { saved[i] = field(bridge, fields[i]); }
        // Handler preparation touches four connection fields only. Restore synchronously, before any event/render can observe it.
        try {
            isolated.spaceHandoff(new dev.lexawhatt.astraengine.network.SpaceBoundaryHandoffReceivedEvent(
                    new dev.lexawhatt.astraengine.network.SpaceBoundaryHandoffPayload(2, source,
                            net.minecraft.resources.ResourceLocation.parse(chart.dimensionId()), chart, feet,
                            SpaceVector.ZERO, FlightOrientation.IDENTITY, false)));
            require(field(isolated, "current") == preview && isolated.traversalRevision() == 0
                    && !(boolean) gate.invoke(isolatedRenderer, preview),
                    "Transferred space preview would consume an ordinary revision2 acknowledgement");
            var ordinary = new dev.lexawhatt.astraengine.surface.EarthBoundarySnapshot(2, chart, feet, true, java.util.List.of(section));
            isolated.receive(new dev.lexawhatt.astraengine.network.EarthBoundaryReceivedEvent(
                    new dev.lexawhatt.astraengine.network.EarthBoundaryPayload(ordinary)));
            require(field(isolated, "current") == ordinary && isolated.traversalRevision() == 2
                    && (boolean) gate.invoke(isolatedRenderer, ordinary),
                    "Complete ordinary revision2 was suppressed by the earlier space preview2");
            isolated.receive(new dev.lexawhatt.astraengine.network.EarthBoundaryReceivedEvent(
                    new dev.lexawhatt.astraengine.network.EarthBoundaryPayload(
                            new dev.lexawhatt.astraengine.surface.EarthBoundarySnapshot(1, chart, feet, true, java.util.List.of(section)))));
            require(field(isolated, "current") == ordinary && isolated.traversalRevision() == 2,
                    "Stale ordinary data replaced the acknowledged revision");
            isolated.receive(new dev.lexawhatt.astraengine.network.EarthBoundaryReceivedEvent(
                    new dev.lexawhatt.astraengine.network.EarthBoundaryPayload(
                            new dev.lexawhatt.astraengine.surface.EarthBoundarySnapshot(3, chart, feet, false, java.util.List.of()))));
            require(isolated.traversalRevision() == 0, "Retired ordinary observation remained acknowledgeable");
        } finally {
            for (int i = 0; i < fields.length; i++) {
                var field = bridge.getClass().getDeclaredField(fields[i]); field.setAccessible(true); field.set(bridge, saved[i]);
            }
            isolatedRenderer.close();
        }
        report.append("PASS preview2 -> ordinary complete2 acknowledgement namespaces; stale/retired observations; connection bridge restored\n");
        retain();
    }

    private void aimScene() {
        var view = controller.view(); var frame = view.surfaceFrame(controller.currentSystem(), SurfaceDefinition.byBody("earth"));
        var up = view.position().subtract(frame.centerMeters()).normalized();
        var sun = view.position().multiply(-1).normalized();
        var tangent = sun.subtract(up.multiply(up.dot(sun))).normalized();
        var forward = tangent.multiply(.96).subtract(up.multiply(.28)).normalized();
        var orientation = aim(forward);
        var screenUp = up.subtract(forward.multiply(up.dot(forward))).normalized();
        flightCamera.reset(orientation.rotateLocal(0, 0,
                Math.toDegrees(Math.atan2(-screenUp.dot(orientation.left()), screenUp.dot(orientation.up())))));
        game.mouseHandler.grabMouse();
    }

    private void verifyDisplayedNavigation(RenderLevelStageEvent event) {
        if (stage != 6 || failure != null || !ready() || RenderCompatibility.shadowPass()) { return; }
        var expectedStage = RenderCompatibility.lateWorldPasses()
                ? RenderLevelStageEvent.Stage.AFTER_LEVEL : RenderLevelStageEvent.Stage.AFTER_SKY;
        if (event.getStage() != expectedStage) { return; }
        try {
            var displayed = controller.renderedView();
            require(displayed != null, "Actual navigation frame did not capture its observer");
            var actualProjection = (Matrix4f) field(controller, "viewProjection");
            require(actualProjection != null, "Actual navigation frame did not capture its projection");
            require(controller.targetBody().equals("earth"), "Camera fixture lost its Earth HUD target");
            double actualDistance = (double) invoke(invoke(controller, "hudTarget"), "distanceMeters");
            var frame = displayed.surfaceFrame(controller.currentSystem(), SurfaceDefinition.byBody("earth"));
            var camera = event.getCamera().getPosition();
            Object chart = invoke(controller, "groundChart");
            dev.lexawhatt.astraengine.surface.PlanetaryFrame tangent = null;
            double expectedDistance;
            if (chart instanceof EarthChart earth) {
                double altitude = camera.y + earth.altitudeOriginMeters();
                expectedDistance = earth.radiusMeters() + altitude;
                tangent = earth.tangentFrame(camera.x, camera.z, altitude);
                require(displayed.position().distance(frame.toSystemPoint(tangent.originMeters())) < .01,
                        "Displayed ground observer differs from the actual chart camera");
            } else {
                expectedDistance = displayed.position().distance(frame.centerMeters());
            }
            double distanceError = Math.abs(actualDistance - expectedDistance);
            require(distanceError < .01, "Earth center distance disagrees with actual camera radius: " + distanceError);
            maximumHudDistanceError = Math.max(maximumHudDistanceError, distanceError);
            Matrix4f hostInverse = new Matrix4f(event.getProjectionMatrix())
                    .mul(new Matrix4f(event.getModelViewMatrix()).setTranslation(0, 0, 0)).invert();
            float[][] offAxis = {{.23f, -.17f}, {-.31f, .21f}, {.07f, .33f}};
            for (float[] point : offAxis) {
                var unprojected = hostInverse.transform(new Vector4f(point[0], point[1], 1, 1));
                var direction = new SpaceVector(unprojected.x / unprojected.w,
                        unprojected.y / unprojected.w, unprojected.z / unprojected.w).normalized();
                if (tangent != null) { direction = frame.toSystemDirection(tangent.toBodyDirection(direction)); }
                var projected = actualProjection.transform(new Vector4f((float) direction.x(),
                        (float) direction.y(), (float) direction.z(), 1));
                require(projected.w > 0, "Known in-front target projected behind the camera");
                double error = Math.max(Math.abs(projected.x / projected.w - point[0]),
                        Math.abs(projected.y / projected.w - point[1]));
                require(error < .00002, "Ground target projection lost its actual tangent frame: " + error);
                maximumMarkerProjectionError = Math.max(maximumMarkerProjectionError, error);
            }
            navigationFrames++;
        } catch (Exception exception) {
            failure = new IllegalStateException("Actual HUD pose/projection evidence failed", exception);
        }
    }

    private void beforeMeter() {
        presented = null;
        if (stage != 6 || failure != null || !ready() || System.nanoTime() < sampleAt) { return; }
        sampleAt = System.nanoTime() + 125_000_000L;
        try {
            var current = WINDOWS[window];
            require(game.getMainRenderTarget().width == current.width() && game.getMainRenderTarget().height == current.height(), "Actual camera target size differs from requested window");
            require((boolean) field(meter, "frameOpen") && !(boolean) field(meter, "frameRejected"), "Shared camera frame unavailable or rejected");
            presentedTexture = (int) field(meter, "frameState");
            Object groundScene = field(field(ground, "bloom"), "scene"), orbitalScene = field(field(orbital, "bloom"), "scene");
            Object backdrop = field(meter, "backdrop"), foreground = field(meter, "foreground");
            Object chart = invoke(controller, "groundChart");
            double cameraAltitude = chart instanceof EarthChart earth
                    ? game.gameRenderer.getMainCamera().getPosition().y + earth.altitudeOriginMeters() : 100000;
            blend = (float) Math.clamp((cameraAltitude - 16000) / 32000, 0, 1);
            blend = blend * blend * (3 - 2 * blend);
            sourceCount = foreground == null ? (backdrop == null ? 0 : 1) : 2;
            if (current.automatic()) {
                require(presentedTexture != 0, "Settled automatic frame has no presented exposure history");
                if (blend < 1) {
                    require(backdrop == groundScene && foreground == orbitalScene, "Actual surface frame did not submit its two production radiance sources");
                    require(Math.abs((float) field(meter, "foregroundOpacity") - blend) < 0.000001, "Meter transition weight differs from production draw opacity");
                } else { require(backdrop == orbitalScene && foreground == null, "Opaque orbit did not replace the hidden ground meter input"); }
            } else {
                require(presentedTexture == 0 && backdrop == null && foreground == null, "Fixed exposure retains automatic camera inputs");
            }
            verifyGain((ShaderInstance) field(field(orbital, "bloom"), "composite"));
            var actual = (ShaderInstance) field(orbital, "shader");
            require(actual == field(orbital, "fullShader") || actual == field(orbital, "healthyShader"), "Actual camera used a private Cosmos shader");
            verifyTerrainCoverage(actual);
            if (blend < 1) {
                verifyGain((ShaderInstance) field(field(ground, "bloom"), "composite"));
                if (field(field(ground, "landscape"), "frameDepth") != null) {
                    verifyGain((ShaderInstance) field(field(ground, "landscape"), "terrain"));
                }
                if (current.clouds()) { verifyGain((ShaderInstance) field(field(ground, "volumes"), "compose")); }
                var sky = (ShaderInstance) field(ground, "shader");
                verifySolarDisplaySource(sky, actual);
                require(Math.abs(sky.getUniform("CloudPlanet").getFloatBuffer().get(3) - 6371) < .01,
                        "Actual geographic sky is not using canonical Earth optics, including clouds-off");
            }
            presented = current.automatic() ? readHistory(presentedTexture) : new float[] {0,0,0};
        } catch (Exception exception) { failure = new IllegalStateException("Actual shared camera pre-meter evidence failed", exception); }
    }

    private void afterMeter() {
        if (presented == null || failure != null) { return; }
        try {
            boolean automatic = WINDOWS[window].automatic();
            float[] next = automatic ? readHistory(0) : new float[] {0,0,0};
            float seconds = automatic ? ((ShaderInstance) field(meter, "adapt")).getUniform("FrameSeconds").getFloatBuffer().get(0) : 0;
            double response = next[1] < presented[0] ? .35 : 1.5;
            double expected = presented[0] + (next[1] - presented[0]) * (1 - Math.exp(-seconds / response));
            require(!automatic || Math.abs(next[0] - expected) < 0.0002, "Camera did not advance exactly once from the gain shown in this frame");
            require(automatic || ((Object[]) field(meter, "history")).length == 0, "Fixed mode retained live automatic history");
            rows.append(String.format(Locale.ROOT, "%s,%.5f,%s,%.3f,%s,%d,%d,%.7f,%d,%d,%.7f,%.7f,%.7f,%.9f,%.7f,%.7f%n",
                    WINDOWS[window].name(), (System.nanoTime() - started) / 1e9, game.level.dimension().location(), altitude(), automatic,
                    game.getMainRenderTarget().width, game.getMainRenderTarget().height, blend, sourceCount, presentedTexture,
                    presented[0], next[0], next[1], next[2], seconds, expected));
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Shared camera evidence observed a GL error");
            samples++;
        } catch (Exception exception) { failure = new IllegalStateException("Actual shared camera post-meter evidence failed", exception); }
        finally { presented = null; }
    }

    private void verifyTerrainCoverage(ShaderInstance shader) throws Exception {
        Object cache = field(orbital, "continental");
        var grid = (dev.lexawhatt.astraengine.surface.SurfaceHeightTile.Grid) field(cache, "grid");
        int scale = (int) field(cache, "tileScale");
        require(shader.getUniform("ContinentalTilesReady").getIntBuffer().get(0) == (grid == null ? 0 : 1),
                "Actual continental map readiness differs from its owned installed set");
        if (grid == null) { return; }
        require(grid.spacingMeters() == 4.0 * scale, "Installed grid does not describe its tile scale");
        double[] baseline = {4, 32, 256, 1024};
        var spacing = shader.getUniform("ContinentalSpacing").getFloatBuffer();
        for (int index = 0; index < baseline.length; index++) {
            require(spacing.get(index) == baseline[index] * scale,
                    "Actual continental sampler mixes pending spacing with installed maps");
        }
    }

    private boolean terrainCoverageReady() throws Exception {
        Object cache = field(orbital, "continental");
        require(!(boolean) field(cache, "failed"), "Coverage qualification cannot accept a failed terrain bake");
        if (field(cache, "pending") != null || field(cache, "grid") == null) { return false; }
        int scale = (int) field(cache, "tileScale");
        var desired = cache.getClass().getDeclaredMethod("detailScale", double.class, int.class);
        desired.setAccessible(true);
        if ((int) desired.invoke(null, altitude(), scale) != scale) { return false; }
        require((long) field(cache, "installedBakeSequence") > 0,
                "Ready terrain has no installed bake provenance");
        verifyTerrainCoverage((ShaderInstance) field(orbital, "shader"));
        return true;
    }

    private void terrainCoverageReport() throws Exception {
        Object cache = field(orbital, "continental");
        var memory = java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long collections = 0, collectionMillis = 0;
        for (var collector : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            if (collector.getCollectionCount() >= 0) { collections += collector.getCollectionCount(); }
            if (collector.getCollectionTime() >= 0) { collectionMillis += collector.getCollectionTime(); }
        }
        report.append("TERRAIN ").append(WINDOWS[window].name())
                .append(" installedScale=").append(field(cache, "tileScale"))
                .append(" ready=").append(field(cache, "grid") != null)
                .append(" pending=").append(field(cache, "pending") != null)
                .append(" completedBakes=").append(field(cache, "completedBakes"))
                .append(" lastBakeNanos=").append(field(cache, "lastBakeNanos"))
                .append(" lastBakeTexels=").append(field(cache, "lastBakeTexels"))
                .append(" installedBakeSequence=").append(field(cache, "installedBakeSequence"))
                .append(" installedBakeNanos=").append(field(cache, "installedBakeNanos"))
                .append(" installedBakeTexels=").append(field(cache, "installedBakeTexels"))
                .append(" heapUsed=").append(memory.getUsed()).append(" heapMax=").append(memory.getMax())
                .append(" gcCollections=").append(collections).append(" gcMillis=").append(collectionMillis)
                .append("; whole-process context, not per-bake allocations or FPS\n");
    }

    private void verifySolarDisplaySource(ShaderInstance sky, ShaderInstance cosmos) throws Exception {
        float physical = uploadedFloat(sky, "SunPhysicalRadius");
        float displayed = uploadedFloat(sky, "SunRadius");
        var seasons = (dev.lexawhatt.astraengine.client.sky.SkyStateClient) field(ground, "seasons");
        double multiplier = seasons.localProfile(game.level).sunSizeMultiplier();
        require(physical > 0 && Double.isFinite(multiplier) && multiplier > 1,
                "Solar source qualification requires the actual enlarged Overworld disc");
        require(Math.abs(displayed / physical - multiplier) < .000002,
                "Flux correction changed the requested apparent solar size");
        int sun = cosmos.getUniform("EvolutionIndex").getIntBuffer().get(0);
        require(sun >= 0, "The actual orbital source does not contain Sol");
        float orbitalRadius = cosmos.getUniform("BodyDirectionRadius[" + sun + "]").getFloatBuffer().get(3);
        // Ground uses geocentric seasonal distance; Cosmos uses the actual chart camera.
        // The Earth-radius parallax is below 0.005% at 1 AU. This 0.02% bound rejects display scaling.
        require(orbitalRadius > 0 && Math.abs(physical / orbitalRadius - 1) < .0002,
                "Overworld source radius disagrees with the physical orbital Sun");
        if (samples == 0) {
            report.append("SOLAR ").append(WINDOWS[window].name()).append(" physicalRadius=").append(physical)
                    .append(" displayedRadius=").append(displayed).append(" orbitalRadius=").append(orbitalRadius)
                    .append(" displayMultiplier=").append(multiplier).append(" radianceScale=")
                    .append(Math.pow(physical / displayed, 2)).append("; actual linked/uploaded source uniforms PASS\n");
        }
    }

    private static float uploadedFloat(ShaderInstance shader, String name) {
        int location = org.lwjgl.opengl.GL20.glGetUniformLocation(shader.getId(), name);
        require(location >= 0, "Actual linked sky does not consume " + name);
        try (var stack = MemoryStack.stackPush()) {
            var value = stack.mallocFloat(1);
            org.lwjgl.opengl.GL20.glGetUniformfv(shader.getId(), location, value);
            require(Float.isFinite(value.get(0)), "Actual sky source uniform is not finite: " + name);
            return value.get(0);
        }
    }

    private void verifyGain(ShaderInstance shader) throws Exception {
        require(shader != null && shader.getUniform("AutoExposure").getIntBuffer().get(0) == (presentedTexture == 0 ? 0 : 1), "Actual composition exposure mode differs from the shared frame");
        if (presentedTexture != 0) {
            require(Integer.valueOf(presentedTexture).equals(((Map<?, ?>) field(shader, "samplerMap")).get("ExposureState")), "Actual composition uses a different exposure history texture");
        }
    }

    private float[] readHistory(int texture) throws Exception {
        Object[] histories = (Object[]) field(meter, "history");
        require(histories.length == 2 && (boolean) field(meter, "initialized"), "Shared camera history is not live");
        Object target = texture == 0 ? histories[(int) field(meter, "previous")] : null;
        for (Object candidate : histories) { if ((int) field(candidate, "texture") == texture) { target = candidate; } }
        require(target != null, "Presented exposure is not an owned live history");
        int[] names = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS, GL11.GL_PACK_SKIP_PIXELS,
                GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES, GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] saved = new int[names.length];
        for (int i = 0; i < names.length; i++) { saved[i] = GL11.glGetInteger(names[i]); }
        int buffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        try (var state = new FullscreenPass(1); var stack = MemoryStack.stackPush()) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int name : names) { GL11.glPixelStorei(name, name == GL11.GL_PACK_ALIGNMENT ? 4 : 0); }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, (int) field(target, "framebuffer"));
            var pixel = stack.mallocFloat(4); GL11.glReadPixels(0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, pixel);
            require(Float.isFinite(pixel.get(0)) && Math.abs(pixel.get(0)) <= 20.01 && Float.isFinite(pixel.get(1))
                    && Math.abs(pixel.get(1)) <= 20.01 && Float.isFinite(pixel.get(2)) && pixel.get(2) >= 0, "Shared camera state is nonfinite or outside its EV bound");
            return new float[] {pixel.get(0),pixel.get(1),pixel.get(2)};
        } finally {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, buffer);
            for (int i = 0; i < names.length; i++) { GL11.glPixelStorei(names[i], saved[i]); }
        }
    }

    private double altitude() {
        var view = controller.view(); var frame = view.surfaceFrame(controller.currentSystem(), SurfaceDefinition.byBody("earth"));
        return view.position().distance(frame.centerMeters()) - frame.radiusMeters();
    }
    private boolean automaticCamera() throws Exception { return (boolean) invoke(controller, "automaticCamera"); }
    private boolean ready() { return game.player != null && game.level != null && game.screen == null && game.getOverlay() == null; }
    private void next(int stage) { this.stage = stage; ticks = 0; stageStarted = System.nanoTime(); }
    private void command(String command) { game.player.connection.sendCommand(command); }
    private void releaseKeys() { game.options.keyUp.setDown(false); game.options.keyDown.setDown(false); game.options.keyJump.setDown(false); game.options.keyShift.setDown(false); }
    private Path output() throws java.io.IOException { var path = game.gameDirectory.toPath().resolve("evidence"); Files.createDirectories(path); return path; }
    private void retain() throws java.io.IOException { Files.writeString(output().resolve("shared-camera-positioning.txt"), positioning); Files.writeString(output().resolve("shared-camera-results.txt"), report); Files.writeString(output().resolve("shared-camera-frames.csv"), rows); }
    private void restore() {
        if (restored) { return; } restored = true; releaseKeys();
        NeoForge.EVENT_BUS.unregister(before); NeoForge.EVENT_BUS.unregister(after);
        NeoForge.EVENT_BUS.unregister(navigation);
        if (options != null) { options.setAutoExposure(previousAutomatic); options.setExposure(previousExposure);
            if (game.player != null) { command(previousCover < 0 ? "astra-render cloud-cover auto" : "astra-render cloud-cover " + previousCover); } }
        game.options.cloudStatus().set(previousClouds);
        GLFW.glfwSetWindowSize(game.getWindow().getWindow(), previousWidth, previousHeight);
    }
    private static FlightOrientation aim(SpaceVector direction) { return FlightOrientation.fromAngles(Math.toDegrees(Math.atan2(-direction.x(), direction.z())), -Math.toDegrees(Math.asin(Math.clamp(direction.y(), -1, 1))), 0); }
    private static Object field(Object owner, String name) throws ReflectiveOperationException { var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner); }
    private static Object invoke(Object owner, String name) throws ReflectiveOperationException { var method = owner.getClass().getDeclaredMethod(name); method.setAccessible(true); return method.invoke(owner); }
    private static void require(boolean valid, String message) { if (!valid) { throw new IllegalStateException(message); } }
}
