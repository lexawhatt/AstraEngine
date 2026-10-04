package dev.lexawhatt.astraengine.verification;

import dev.lexawhatt.astraengine.api.AstraSky;
import dev.lexawhatt.astraengine.client.flight.CosmosMapScreen;
import dev.lexawhatt.astraengine.client.flight.FlightCamera;
import dev.lexawhatt.astraengine.client.flight.RocketController;
import dev.lexawhatt.astraengine.client.render.RenderOptions;
import dev.lexawhatt.astraengine.client.sky.SkyStateClient;
import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.network.FlightActionPayload;
import dev.lexawhatt.astraengine.server.EarthWorlds;
import dev.lexawhatt.astraengine.server.ExplorationCatalog;
import dev.lexawhatt.astraengine.server.PlanetSurfaceWorlds;
import dev.lexawhatt.astraengine.server.PreparedPlayerReturn;
import dev.lexawhatt.astraengine.server.RocketService;
import dev.lexawhatt.astraengine.server.SkyService;
import dev.lexawhatt.astraengine.surface.ContinentalTerrain;
import dev.lexawhatt.astraengine.surface.EarthChart;
import dev.lexawhatt.astraengine.surface.EarthEphemeris;
import dev.lexawhatt.astraengine.surface.SurfaceDefinition;
import dev.lexawhatt.astraengine.surface.GeographicPosition;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

/** Actual production flight, including the real geographic/space boundary. No private render draws or shader modes. */
final class ProductionFlightPerformanceScenario {
    private record Workload(String name, double latitude, double longitude, double altitude, boolean route) { }
    private static final Workload[] WORKLOADS = {
            new Workload("20km-convective", 35, -1, 20_000, false),
            new Workload("20km-stratus-front", 48, 28, 20_000, false),
            new Workload("100km-front", 48, 28, 100_200, false),
            new Workload("route-first-measured", 35, -1, 20_000, true),
            new Workload("route-repeated", 35, -1, 20_000, true)
    };
    private static final long WINDOW_NANOS = 120_000_000_000L;
    private final Minecraft game = Minecraft.getInstance();
    private final FlightPerformanceRecorder recorder = new FlightPerformanceRecorder();
    private final Consumer<RenderFrameEvent.Pre> pre = event -> recorder.beforeFrame();
    private final Consumer<RenderFrameEvent.Post> post = event -> recorder.afterFrame(flags());
    private final Consumer<ServerTickEvent.Pre> serverPre = event -> serverTickStarted = System.nanoTime();
    private final Consumer<ServerTickEvent.Post> serverPost = event -> recorder.serverTick(this.serverTickStarted, System.nanoTime());
    private final long started = System.nanoTime();
    private final StringBuilder evidence = new StringBuilder("Actual production flight performance; verification-only measurements, no private shader or replacement renderer.\n");
    private final StringBuilder clientSamples = new StringBuilder();
    private final StringBuilder serverSamples = new StringBuilder();
    private CompletableFuture<?> pending = CompletableFuture.completedFuture(null);
    private CompletableFuture<Boolean> sourceReady;
    private CompletableFuture<String> serverSample;
    private RocketController controller;
    private FlightCamera camera;
    private RenderOptions options;
    private SkyStateClient sky;
    private java.lang.reflect.Method effectiveFrameLimit;
    private java.lang.reflect.Field windowVsync;
    private long serverTickStarted, stageStarted = System.nanoTime(), nextSample;
    private int stage, ticks, workload;
    private double requestedSpeed = -1, minimumAltitude, maximumAltitude;
    private String sourceDimension;
    private boolean capturedStart, restored, sampledGround, sampledSpace, previousAutoExposure;
    private int previousLimit;
    private boolean previousVsync;
    private float previousExposure, previousCover;

    ProductionFlightPerformanceScenario() {
        require(!net.neoforged.fml.ModList.get().isLoaded("distanthorizons"), "Performance pack must exclude Distant Horizons");
        require(game.getSingleplayerServer() != null && game.player != null, "Performance fixture requires its isolated integrated world");
        previousLimit = game.options.framerateLimit().get(); previousVsync = game.options.enableVsync().get();
        game.options.pauseOnLostFocus = false;
        game.options.hideGui = false; game.options.bobView().set(false); game.options.fov().set(70);
        game.options.cloudStatus().set(CloudStatus.FANCY);
        game.options.renderDistance().set(12); game.options.simulationDistance().set(12);
        game.options.broadcastOptions();
        GLFW.glfwSetWindowSize(game.getWindow().getWindow(), 1920, 1080);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, pre);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, post);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, serverPre);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, serverPost);
    }

    boolean tick() throws Exception {
        try { return tickOwned(); }
        catch (Exception failure) {
            evidence.append("FAILURE ").append(failure).append(" stage=").append(stage).append(" workload=").append(workload).append('\n');
            releaseKeys();
            if (recorder.measuring()) { recorder.stop(); }
            try { retain(false); } catch (Exception retaining) { failure.addSuppressed(retaining); }
            try { restore(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private boolean tickOwned() throws Exception {
        require(System.nanoTime() - started < 1_800_000_000_000L, "Production flight performance exceeded its 1800s bound");
        require(System.nanoTime() - stageStarted < 300_000_000_000L, "Performance setup/window stage exceeded 300s");
        if (recorder.failure() != null) { throw recorder.failure(); }
        if (!pending.isDone()) { return false; }
        pending.join(); ticks++;
        if (stage == 0) {
            if (game.screen != null || game.getOverlay() != null) { return false; }
            command("astra-flight map"); next(1); return false;
        }
        if (stage == 1) {
            if (!(game.screen instanceof CosmosMapScreen map)) { return false; }
            controller = map.controller(); map.onClose();
            camera = (FlightCamera) field(controller, "flightCamera");
            options = (RenderOptions) field(controller, "options");
            sky = (SkyStateClient) field(field(controller, "renderer"), "skyState");
            effectiveFrameLimit = Minecraft.class.getDeclaredMethod("getFramerateLimit"); effectiveFrameLimit.setAccessible(true);
            windowVsync = game.getWindow().getClass().getDeclaredField("vsync"); windowVsync.setAccessible(true);
            previousAutoExposure = options.autoExposure(); previousExposure = options.exposure(); previousCover = options.cloudCoverSetting();
            options.setAutoExposure(Boolean.getBoolean("astraengine.verify.performance.auto")); options.setExposure(1);
            command("astra-render cloud-cover 0.55"); command("astra sun reset");
            // ClientScenario initialized the host at60. Override only now, on the actual in-world window.
            game.options.framerateLimit().set(260); game.getWindow().setFramerateLimit(260);
            game.options.enableVsync().set(false); game.getWindow().updateVsync(false);
            metadata(); next(2); return false;
        }
        if (stage == 2) {
            releaseKeys();
            if (controller.active()) {
                controller.action(FlightActionPayload.Action.TOGGLE, ""); next(3); return false;
            }
            next(3); return false;
        }
        if (stage == 3) {
            if (controller.active() || ticks < 20 || game.screen != null || game.getOverlay() != null) { return false; }
            setupSource(); next(4); return false;
        }
        if (stage == 4) {
            if (ticks < 40 || game.screen != null || !game.level.dimension().location().toString().equals(sourceDimension)) { return false; }
            if (sourceReady == null || !sourceReady.join()) {
                var server = game.getSingleplayerServer();
                sourceReady = server.submit(() -> PreparedPlayerReturn.acceptsSource(server, server.getPlayerList().getPlayers().getFirst()));
                pending = sourceReady; return false;
            }
            command("astra-flight orbit"); next(5); return false;
        }
        if (stage == 5) {
            if (!controller.active() || ticks < 30 || automaticCamera() || game.screen != null || game.getOverlay() != null) { return false; }
            requestedSpeed = -1; next(6); return false;
        }
        if (stage == 6) {
            if (positionNormally(WORKLOADS[workload].altitude())) { releaseKeys(); next(7); }
            return false;
        }
        if (stage == 7) {
            releaseKeys();
            if (ticks < 40 || automaticCamera() || controller.snapshot().velocity().length() > .1) { return false; }
            aimScene(WORKLOADS[workload].route());
            capturedStart = false;
            minimumAltitude = Double.POSITIVE_INFINITY; maximumAltitude = Double.NEGATIVE_INFINITY;
            sampledGround = false; sampledSpace = false;
            next(8); return false;
        }
        if (stage == 8) {
            verifyHost();
            require(Math.abs(altitude() - WORKLOADS[workload].altitude()) < 1_000, "Stationary settle changed altitude");
            if (!capturedStart && System.nanoTime() - stageStarted >= 20_000_000_000L) {
                capture("before"); capturedStart = true;
            }
            if (!capturedStart || System.nanoTime() - stageStarted < 30_000_000_000L) { return false; }
            if (WORKLOADS[workload].route()) {
                require(controller.setSpeed(2_000), "Normal route speed request rejected");
                if (Math.abs(controller.snapshot().speedMetersPerSecond() - 2_000) > .01) { return false; }
            }
            clientSamples.setLength(0); serverSamples.setLength(0);
            clientSamples.append("wall_seconds,dimension,altitude_m,virtual_x,virtual_y,virtual_z,qx,qy,qz,qw,physical_x,physical_y,physical_z,known_chunks,expected_chunks,requested_radius,effective_radius,rendered_sections,game_time,day_time,gc_ms,allocated_bytes,used_heap,window_limit,vsync,flags,forward,up,down,selected_speed,navigation_epoch,effective_limit,registered_program\n");
            serverSamples.append("wall_seconds,dimension,physical_x,physical_y,physical_z,virtual_x,virtual_y,virtual_z,velocity_mps,revision,clock_ticks,known_chunks,expected_chunks,requested_radius,tracking_radius,qx,qy,qz,qw,monitor_wall_ms\n");
            recorder.begin(WORKLOADS[workload].name()); nextSample = recorder.startedNanos();
            if (WORKLOADS[workload].route()) { game.options.keyJump.setDown(true); }
            next(9); return false;
        }
        if (stage == 9) {
            // Dimension handoff may temporarily remove the local player/level. The independent
            // frame recorder retains those receiving frames and their stalls without reading a stale pose.
            if (routeReceiving() && (game.player == null || game.level == null || !controller.active())) { return false; }
            verifyHost();
            require(controller.active(), "Measured route lost server-owned inspection controls");
            sample();
            double altitude = altitude();
            minimumAltitude = Math.min(minimumAltitude, altitude); maximumAltitude = Math.max(maximumAltitude, altitude);
            if (WORKLOADS[workload].route()) {
                // Camera faces the tangent horizon; Space/Shift are its ordinary local-up/down controls.
                // The same heading and input schedule repeat. Server handoff/streaming stalls remain measured.
                boolean ascending = recorder.elapsedNanos() < WINDOW_NANOS / 2;
                game.options.keyJump.setDown(ascending && altitude < 145_000);
                game.options.keyShift.setDown(!ascending && altitude > 18_000);
            } else {
                require(Math.abs(altitude - WORKLOADS[workload].altitude()) < 1_000, "Measured stationary pose drifted");
            }
            if (!recorder.completedFrameSpan(WINDOW_NANOS)) { return false; }
            releaseKeys(); recorder.stop(); next(10); return false;
        }
        if (stage == 10) {
            recorder.collectQueries();
            if (serverSample != null) {
                if (!serverSample.isDone()) { return false; }
                serverSamples.append(serverSample.join()); serverSample = null;
            }
            if (recorder.pendingQueries() && System.nanoTime() - stageStarted < 10_000_000_000L) { return false; }
            require(!recorder.pendingQueries(), "GPU timestamps did not retire within 10s after the measured window");
            double finalAltitude = altitude();
            boolean routeComplete = !WORKLOADS[workload].route()
                    || minimumAltitude < 30_000 && maximumAltitude > 110_000 && finalAltitude < 30_000
                    && sampledGround && sampledSpace && !game.level.dimension().equals(RocketService.FLIGHT);
            evidence.append("workload=").append(WORKLOADS[workload]).append(" minimumAltitude=").append(minimumAltitude)
                    .append(" maximumAltitude=").append(maximumAltitude).append(" sampledGround=").append(sampledGround)
                    .append(" sampledSpace=").append(sampledSpace).append(" finalAltitude=").append(finalAltitude)
                    .append(" routeComplete=").append(routeComplete).append('\n');
            retain(routeComplete); capture("after");
            require(routeComplete, "120s route did not exercise both real sides of the 100km boundary; partial evidence retained");
            if (++workload == WORKLOADS.length) { restore(); return true; }
            // Repeated route uses the reached state. No teleport or catalog mutation resets it.
            requestedSpeed = -1;
            next(workload == 4 ? 6 : 2); return false;
        }
        throw new IllegalStateException("Unknown production performance stage " + stage);
    }

    private void setupSource() {
        var workload = WORKLOADS[this.workload];
        sourceReady = null;
        var server = game.getSingleplayerServer();
        pending = server.submit(() -> {
            server.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
            server.getGameRules().getRule(GameRules.RULE_WEATHER_CYCLE).set(false, server);
            server.overworld().setWeatherParameters(100000, 0, false, false);
            var normalAddress = new GeographicPosition(Math.toRadians(workload.latitude()), Math.toRadians(workload.longitude()), 0);
            long selectedDay = 0; double bestError = Double.POSITIVE_INFINITY;
            for (long candidate = 0; candidate < 24000; candidate += 100) {
                var ephemeris = EarthEphemeris.sample(AstraSky.profile(server), candidate, 0);
                var sun = ephemeris.frame().centerMeters().multiply(-1).normalized();
                double cosine = ephemeris.frame().toSystemDirection(normalAddress.normal()).dot(sun);
                double error = Math.abs(cosine - Math.sin(Math.toRadians(20)));
                if (error < bestError) { bestError = error; selectedDay = candidate; }
            }
            server.overworld().setDayTime(selectedDay);
            int version = EarthWorlds.terrainVersion(server);
            var terrain = new ContinentalTerrain(version, ContinentalTerrain.SEED).sample(normalAddress.normal());
            var address = new GeographicPosition(normalAddress.latitudeRadians(), normalAddress.longitudeRadians(), terrain.waterMeters() + 30);
            var chart = EarthChart.owner(address, version).orElseThrow();
            var level = PlanetSurfaceWorlds.ensure(server, chart); var feet = chart.resolve(address).orElseThrow();
            var player = server.getPlayerList().getPlayers().getFirst();
            player.setGameMode(GameType.SPECTATOR);
            player.teleportTo(level, feet.x(), feet.y(), feet.z(), 0, -90);
            player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            SkyService.sendWeather(player); sourceDimension = chart.dimensionId();
        });
    }

    private boolean positionNormally(double target) throws Exception {
        require(controller.active(), "Normal positioning lost flight controls");
        if (automaticCamera() || game.screen != null || game.getOverlay() != null) { releaseKeys(); return false; }
        var view = controller.view(); var frame = view.surfaceFrame(controller.currentSystem(), SurfaceDefinition.byBody("earth"));
        var radial = view.position().subtract(frame.centerMeters());
        double error = target - (radial.length() - frame.radiusMeters());
        if (Math.abs(error) < 180) { releaseKeys(); return true; }
        camera.reset(aim(radial.normalized().multiply(Math.signum(error))));
        double speed = Math.clamp(Math.abs(error) * .45, 100, 20_000);
        if (ticks % 10 == 1 && (requestedSpeed < 0 || Math.abs(requestedSpeed - speed) > 20)) {
            require(controller.setSpeed(speed), "Normal positioning speed request rejected"); requestedSpeed = speed;
        }
        game.mouseHandler.grabMouse(); game.options.keyUp.setDown(true);
        return false;
    }

    private void aimScene(boolean route) {
        var view = controller.view(); var frame = view.surfaceFrame(controller.currentSystem(), SurfaceDefinition.byBody("earth"));
        var up = view.position().subtract(frame.centerMeters()).normalized();
        var sun = view.position().multiply(-1).normalized();
        var tangent = sun.subtract(up.multiply(up.dot(sun))).normalized();
        var forward = route ? tangent : tangent.multiply(.96).subtract(up.multiply(.28)).normalized();
        var orientation = aim(forward);
        var screenUp = up.subtract(forward.multiply(up.dot(forward))).normalized();
        camera.reset(orientation.rotateLocal(0, 0,
                Math.toDegrees(Math.atan2(-screenUp.dot(orientation.left()), screenUp.dot(orientation.up())))));
        game.mouseHandler.grabMouse();
    }

    private double altitude() {
        var view = controller.view(); var frame = view.surfaceFrame(controller.currentSystem(), SurfaceDefinition.byBody("earth"));
        return view.position().distance(frame.centerMeters()) - frame.radiusMeters();
    }

    private void sample() throws Exception {
        if (serverSample != null && serverSample.isDone()) { serverSamples.append(serverSample.join()); serverSample = null; }
        long now = System.nanoTime();
        if (now < nextSample) { return; }
        long monitoringStarted = System.nanoTime();
        nextSample = now + 1_000_000_000L;
        var view = controller.view(); var q = controller.orientation(); var p = view.position();
        var physical = game.player.position();
        boolean space = game.level.dimension().equals(RocketService.FLIGHT);
        sampledSpace |= space; sampledGround |= !space;
        if (space) { require(Math.abs(physical.x) < 1024 && Math.abs(physical.y) < 1024 && Math.abs(physical.z) < 1024,
                "Actual staging-world player escaped bounded physical coordinates"); }
        int radius = game.options.renderDistance().get();
        var renderer = field(controller, "renderer");
        Object program = field(renderer, "shader");
        require(program instanceof net.minecraft.client.renderer.ShaderInstance
                && (program == field(renderer, "fullShader") || program == field(renderer, "healthyShader")),
                "Performance fixture observed a private replacement Cosmos program");
        int[] coverage = coverage(game.player.getBlockX(), game.player.getBlockZ(), radius,
                (x, z) -> game.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) != null);
        clientSamples.append((now - recorder.startedNanos()) / 1e9).append(',').append(game.level.dimension().location()).append(',')
                .append(altitude()).append(',').append(p.x()).append(',').append(p.y()).append(',').append(p.z()).append(',')
                .append(q.x()).append(',').append(q.y()).append(',').append(q.z()).append(',').append(q.w()).append(',')
                .append(physical.x).append(',').append(physical.y).append(',').append(physical.z).append(',')
                .append(coverage[0]).append(',').append(coverage[1]).append(',').append(radius).append(',')
                .append(game.options.getEffectiveRenderDistance()).append(',').append(game.levelRenderer.countRenderedSections()).append(',')
                .append(sky.earthGameTime(game.level)).append(',').append(sky.earthDayTime()).append(',')
                .append(FlightPerformanceRecorder.gcMillis()).append(',').append(FlightPerformanceRecorder.allocatedBytes()).append(',')
                .append(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()).append(',')
                .append(game.getWindow().getFramerateLimit()).append(',').append(game.options.enableVsync().get()).append(',').append(flags()).append(',')
                .append(game.options.keyUp.isDown()).append(',').append(game.options.keyJump.isDown()).append(',').append(game.options.keyShift.isDown()).append(',')
                .append(controller.snapshot().speedMetersPerSecond()).append(',').append(controller.snapshot().navigationEpoch()).append(',')
                .append(effectiveFrameLimit.invoke(game)).append(',')
                .append(((net.minecraft.client.renderer.ShaderInstance) program).getName()).append('\n');
        if (serverSample == null) {
            var server = game.getSingleplayerServer(); long start = recorder.startedNanos();
            serverSample = server.submit(() -> {
                long monitoringStart = System.nanoTime();
                var player = server.getPlayerList().getPlayers().getFirst();
                var catalog = ExplorationCatalog.get(server); var pilot = catalog.player(player.getUUID());
                var position = pilot.position(); int requested = player.requestedViewDistance();
                int actual = player.getChunkTrackingView() instanceof ChunkTrackingView.Positioned tracked ? tracked.viewDistance() : -1;
                int[] resident = coverage(player.getBlockX(), player.getBlockZ(), Math.max(0, actual),
                        (x, z) -> player.serverLevel().getChunkSource().getChunkNow(x, z) != null);
                String row = (System.nanoTime() - start) / 1e9 + "," + player.serverLevel().dimension().location() + ","
                        + player.getX() + "," + player.getY() + "," + player.getZ() + "," + position.x() + "," + position.y() + "," + position.z()
                        + "," + pilot.velocity().length() + "," + pilot.revision() + "," + catalog.clockTicks() + "," + resident[0] + "," + resident[1]
                        + "," + requested + "," + actual + "," + pilot.orientation().x() + "," + pilot.orientation().y()
                        + "," + pilot.orientation().z() + "," + pilot.orientation().w();
                return row + "," + (System.nanoTime() - monitoringStart) / 1e6 + "\n";
            });
        }
        recorder.monitoringCost(System.nanoTime() - monitoringStarted);
    }

    private static int[] coverage(int blockX, int blockZ, int radius, java.util.function.BiPredicate<Integer, Integer> loaded) {
        int centerX = Math.floorDiv(blockX, 16), centerZ = Math.floorDiv(blockZ, 16), present = 0, expected = 0;
        for (int x = centerX - radius - 1; x <= centerX + radius + 1; x++) {
            for (int z = centerZ - radius - 1; z <= centerZ + radius + 1; z++) {
                if (!ChunkTrackingView.isInViewDistance(centerX, centerZ, radius, x, z)) { continue; }
                expected++; if (loaded.test(x, z)) { present++; }
            }
        }
        return new int[] {present, expected};
    }

    private void verifyHost() throws ReflectiveOperationException {
        require(game.getWindow().getWidth() == 1920 && game.getWindow().getHeight() == 1080, "Performance viewport changed");
        require(game.getMainRenderTarget().width == 1920 && game.getMainRenderTarget().height == 1080,
                "Performance main render target is not the full requested viewport");
        require(game.options.framerateLimit().get() == 260 && game.getWindow().getFramerateLimit() == 260
                && (int) effectiveFrameLimit.invoke(game) == 260
                && !game.options.enableVsync().get() && !windowVsync.getBoolean(game.getWindow()),
                "Actual window is not configured uncapped/VSync-off");
        require(game.isWindowActive() && !game.isPaused(), "Performance window lost focus or paused; samples retained");
        require((flags() & 32) == 0, "Unexpected UI interrupted the performance window; samples retained");
    }

    private void metadata() throws ReflectiveOperationException {
        evidence.append("UTC=").append(Instant.now()).append(" java=").append(System.getProperty("java.version"))
                .append(" heapMax=").append(Runtime.getRuntime().maxMemory()).append(" GPU=").append(GL11.glGetString(GL11.GL_RENDERER))
                .append(" driver=").append(GL11.glGetString(GL11.GL_VERSION)).append(" quality=").append(options.quality())
                .append(" autoExposure=").append(options.autoExposure()).append(" exposure=").append(options.exposure())
                .append(" bloom=").append(options.bloom()).append(" bloomStrength=").append(options.bloomStrength())
                .append(" bloomThreshold=").append(options.bloomThreshold()).append(" bloomRadius=").append(options.bloomRadius())
                .append(" shafts=").append(options.shafts()).append(" graphics=").append(game.options.graphicsMode().get())
                .append(" clouds=").append(game.options.getCloudsType()).append(" cover=0.55 renderDistance=12 simulationDistance=12")
                .append(" requestedFPS=").append(game.options.framerateLimit().get()).append(" actualWindowLimit=")
                .append(game.getWindow().getFramerateLimit()).append(" optionVsync=").append(game.options.enableVsync().get())
                .append(" actualWindowVsync=").append(windowVsync.getBoolean(game.getWindow()))
                .append(" effectiveHostLimit=").append(effectiveFrameLimit.invoke(game))
                .append(" nativeHudVisible=").append(!game.options.hideGui).append('\n')
                .append("Each window is 120s after 30s settle; captures occur at 20s settle and after measurement only.\n")
                .append("Setup: isolated actual geographic source -> public ORBIT -> ordinary W/speed requests. Below 100km is the real native chart.\n")
                .append("Routes: local-up Space for 60s then local-down Shift for 60s at 2000m/s; ordinary server collision/handoff owns movement.\n")
                .append("First measured route is setup-visited, not a cold-cache claim. Repeated route uses reached state without teleport.\n")
                .append("Cloud/occupied clocks continue. Frozen host daylight and clear weather are explicit repeatable settings, not a paused server.\n")
                .append("Runner must retain source/mod hashes and 1Hz clocks/power/temperature; desktop presentation and ground new-terrain acceptance are separate.\n");
    }

    private void retain(boolean complete) throws Exception {
        Path path = output();
        if (stage >= 9) {
            evidence.append(recorder.write(path, complete));
            Files.writeString(path.resolve(WORKLOADS[workload].name() + "-client.csv"), clientSamples);
            Files.writeString(path.resolve(WORKLOADS[workload].name() + "-server.csv"), serverSamples);
        }
        Files.writeString(path.resolve("production-flight-performance.txt"), evidence);
    }

    private void capture(String suffix) throws Exception {
        require(!recorder.measuring(), "Screenshot requested inside the performance window");
        try (var image = Screenshot.takeScreenshot(game.getMainRenderTarget())) {
            image.writeToFile(output().resolve(WORKLOADS[workload].name() + "-" + suffix + ".png"));
        }
        require(GL11.glGetError() == GL11.GL_NO_ERROR, "Production performance capture found a GL error");
    }

    private void restore() {
        if (restored) { return; }
        restored = true; releaseKeys(); recorder.close();
        NeoForge.EVENT_BUS.unregister(pre); NeoForge.EVENT_BUS.unregister(post);
        NeoForge.EVENT_BUS.unregister(serverPre); NeoForge.EVENT_BUS.unregister(serverPost);
        game.options.framerateLimit().set(previousLimit); game.getWindow().setFramerateLimit(previousLimit);
        game.options.enableVsync().set(previousVsync); game.getWindow().updateVsync(previousVsync);
        if (options != null) {
            options.setAutoExposure(previousAutoExposure); options.setExposure(previousExposure);
            command(previousCover < 0 ? "astra-render cloud-cover auto" : "astra-render cloud-cover " + previousCover);
        }
    }

    private void releaseKeys() {
        game.options.keyUp.setDown(false); game.options.keyDown.setDown(false);
        game.options.keyLeft.setDown(false); game.options.keyRight.setDown(false);
        game.options.keyJump.setDown(false); game.options.keyShift.setDown(false);
    }

    private int flags() {
        boolean routeReceiving = routeReceiving();
        boolean unexpectedUi = game.getOverlay() != null || game.screen != null && !routeReceiving;
        return (game.screen == null ? 0 : 1) | (game.getOverlay() == null ? 0 : 2)
                | (game.isWindowActive() ? 0 : 4) | (game.isPaused() ? 8 : 0)
                | (routeReceiving ? 16 : 0) | (unexpectedUi ? 32 : 0);
    }

    private boolean routeReceiving() {
        return stage == 9 && WORKLOADS[workload].route() && game.screen instanceof ReceivingLevelScreen;
    }

    private boolean automaticCamera() throws ReflectiveOperationException {
        var method = RocketController.class.getDeclaredMethod("automaticCamera"); method.setAccessible(true);
        return (boolean) method.invoke(controller);
    }

    private void next(int stage) { this.stage = stage; ticks = 0; stageStarted = System.nanoTime(); }
    private void command(String command) { game.player.connection.sendCommand(command); }
    private Path output() throws java.io.IOException {
        var path = game.gameDirectory.toPath().resolve("evidence"); Files.createDirectories(path); return path;
    }
    private static FlightOrientation aim(SpaceVector direction) {
        return FlightOrientation.fromAngles(Math.toDegrees(Math.atan2(-direction.x(), direction.z())),
                -Math.toDegrees(Math.asin(Math.clamp(direction.y(), -1, 1))), 0);
    }
    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void require(boolean valid, String message) { if (!valid) { throw new IllegalStateException(message); } }
}
