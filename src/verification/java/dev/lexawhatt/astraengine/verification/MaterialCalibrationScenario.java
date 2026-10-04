package dev.lexawhatt.astraengine.verification;

import dev.lexawhatt.astraengine.client.compat.RenderCompatibility;
import dev.lexawhatt.astraengine.client.flight.CosmosMapScreen;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.client.render.RenderOptions;
import dev.lexawhatt.astraengine.client.sky.SkyStateClient;
import dev.lexawhatt.astraengine.cosmos.CosmosGenerator;
import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.server.RocketService;
import dev.lexawhatt.astraengine.server.SkyService;
import dev.lexawhatt.astraengine.surface.ContinentalTerrain;
import dev.lexawhatt.astraengine.surface.EarthSurfacePalette;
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
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryStack;

/** Three frozen real poses, paired source-linear material models, manual/automatic exposure and cloud white. */
final class MaterialCalibrationScenario {
    private static final String[] POSES = {"disc-day", "20km-front", "100km-front"};
    private final Minecraft game = Minecraft.getInstance();
    private final dev.lexawhatt.astraengine.cosmos.CosmosSystem system = CosmosGenerator.sol();
    private final List<Window> windows = new ArrayList<>();
    private final ArrayDeque<Integer> queries = new ArrayDeque<>();
    private final List<Double> gpuMillis = new ArrayList<>(), frameMillis = new ArrayList<>();
    private final CloudStatus previousClouds = game.options.cloudStatus().get();
    private final StringBuilder evidence = new StringBuilder("Material calibration, shared gain=1; semantics/geography unchanged; point display may change\n");
    private final Consumer<RenderLevelStageEvent> rendering = this::render;
    private final Consumer<RenderFrameEvent.Post> frames = event -> frame();
    private final Consumer<ViewportEvent.ComputeCameraAngles> camera = event -> {
        if (this.orientation != null) { event.setYaw(this.orientation.yaw()); event.setPitch(this.orientation.pitch()); event.setRoll(this.orientation.roll()); }
    };
    private final long started = System.nanoTime();
    private CosmosRenderer renderer;
    private RenderOptions options;
    private MaterialCalibrationShader shader;
    private SpaceVector observer, expectedSun;
    private FlightOrientation orientation;
    private CompletableFuture<?> pending = CompletableFuture.completedFuture(null);
    private CompletableFuture<FrozenClock> frozenClock;
    private RuntimeException failure;
    private int stage, ticks, window;
    private long settledAt, measuringAt, previousFrame;
    private boolean measuring, restored, previousAutomatic, numericalVerified;
    private float previousExposure, previousCover;
    private float[] heldWeather;
    private int[] registeredPixels;
    private final java.util.EnumMap<MaterialCalibrationShader.Mode, float[]> unitScenes =
            new java.util.EnumMap<>(MaterialCalibrationShader.Mode.class);
    private float[] zeroScene;

    MaterialCalibrationScenario() { this(false); }

    MaterialCalibrationScenario(boolean sourceControlsOnly) {
        this(sourceControlsOnly, false);
    }

    MaterialCalibrationScenario(boolean sourceControlsOnly, boolean cameraOnly) {
        for (int pose = 0; pose < 3; pose++) {
            for (var mode : MaterialCalibrationShader.Mode.values()) {
                windows.add(new Window(pose, true, false, mode));
            }
            for (boolean clouds : new boolean[] {false, true}) {
                for (var mode : new MaterialCalibrationShader.Mode[] {MaterialCalibrationShader.Mode.CURRENT_PRODUCTION,
                        MaterialCalibrationShader.Mode.BOUNDED_LINEAR, MaterialCalibrationShader.Mode.LINEAR_PBR_NEUTRAL}) {
                    windows.add(new Window(pose, clouds, clouds, mode));
                }
            }
        }
        for (var mode : new MaterialCalibrationShader.Mode[] {MaterialCalibrationShader.Mode.CURRENT_PRODUCTION,
                MaterialCalibrationShader.Mode.BOUNDED_LINEAR, MaterialCalibrationShader.Mode.LINEAR_PBR_NEUTRAL}) {
            windows.add(new Window(2, true, false, mode, 0, false));
            windows.add(new Window(2, true, false, mode, 1, false));
            windows.add(new Window(2, true, false, mode, 2, false));
        }
        if (sourceControlsOnly) { windows.removeIf(Window::timed); }
        if (cameraOnly) {
            windows.removeIf(view -> !view.timed() || !view.clouds()
                    || (view.mode() != MaterialCalibrationShader.Mode.REGISTERED
                    && view.mode() != MaterialCalibrationShader.Mode.CURRENT_PRODUCTION));
        }
        evidence.append("timedWindows=").append(windows.stream().filter(Window::timed).count())
                .append(" untimedDirectSourceControls=").append(windows.stream().filter(view -> !view.timed()).count())
                .append(" gain=1 commonMeterTarget=.18 noPerMaterialExposure=true\n")
                .append("Source controls change only client presentation luminosity, retaining canonical radius and server authority; direct0/1/2 tests transport affinity on the same procedural-only surface, not reconstruction affinity; connection observations are retained.\n")
                .append("PBRNeutral is a whole-scene curve; host LDR is untouched and no physical palette reflectance measurement is claimed.\n");
        game.options.hideGui = true; game.options.fov().set(70); game.options.bobView().set(false);
        game.options.renderDistance().set(6); game.options.simulationDistance().set(5); game.options.broadcastOptions();
        game.options.framerateLimit().set(60); GLFW.glfwSetWindowSize(game.getWindow().getWindow(), 1920, 1080);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, camera);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, rendering); NeoForge.EVENT_BUS.addListener(frames);
    }

    boolean tick() throws Exception {
        try { return tickOwned(); }
        catch (Exception exception) {
            try { evidence.append("FAIL ").append(exception).append('\n'); writeProgress(); }
            catch (Exception writing) { exception.addSuppressed(writing); }
            try { restore(); } catch (Exception cleanup) { exception.addSuppressed(cleanup); }
            throw exception;
        }
    }

    private boolean tickOwned() throws Exception {
        require(System.nanoTime()-started < 900_000_000_000L, "Material comparison timed out at " + stage + "/" + window);
        if (failure != null) { throw failure; }
        if (!pending.isDone()) { return false; } pending.join(); ticks++;
        if (stage == 0) {
            if (game.screen != null) { return false; }
            game.player.connection.sendCommand("astra-flight map"); next(); return false;
        }
        if (stage == 1) {
            if (!(game.screen instanceof CosmosMapScreen map)) { return false; }
            renderer = (CosmosRenderer) field(map.controller(), "renderer"); options = (RenderOptions) field(map.controller(), "options");
            map.onClose(); previousAutomatic = options.autoExposure(); previousExposure = options.exposure(); previousCover = options.cloudCoverSetting();
            shader = new MaterialCalibrationShader(); evidence.append(shader.sourceHashes()).append('\n');
            var server = game.getSingleplayerServer();
            pending = server.submit(() -> {
                server.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
                var player = server.getPlayerList().getPlayers().getFirst(); player.setGameMode(GameType.SPECTATOR);
                player.teleportTo(server.getLevel(RocketService.FLIGHT), 0, 200, 0, 0, 0);
            });
            next(); return false;
        }
        if (stage == 2) {
            if (ticks < 40 || !game.level.dimension().equals(RocketService.FLIGHT)) { return false; }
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
            if (!game.level.tickRateManager().isFrozen() || sky.earthGameTime(game.level) != clock.gameTime() || sky.earthDayTime() != clock.dayTime()) { return false; }
            evidence.append("frozenSource ").append(clock).append('\n'); renderer.setContinentalEarth(ContinentalTerrain.CURRENT_VERSION);
            selectWindow(); next(); return false;
        }
        if (stage == 3) {
            if (ticks < 80 || System.nanoTime()-settledAt < 5_000_000_000L || !ready()) { return false; }
            if (!numericalVerified) {
                evidence.append(MaterialCalibrationGpuVerification.verify((EarthSurfacePalette) field(renderer, "earthPalette"), output()));
                numericalVerified = true; ticks = 0; settledAt = System.nanoTime(); return false;
            }
            float[] exposure = readExposure();
            if (windows.get(window).automatic() && Math.abs(exposure[0]-exposure[1]) > .02) { return false; }
            if (!windows.get(window).timed()) { capture(); return advance(); }
            clearQueries(); gpuMillis.clear(); frameMillis.clear(); previousFrame = 0; measuringAt = System.nanoTime();
            evidence.append("windowStart=").append(java.time.Instant.now()).append(' ').append(windows.get(window)).append('\n');
            measuring = true; next(); return false;
        }
        if (stage == 4) {
            long elapsed = System.nanoTime() - measuringAt;
            collectQueries();
            if (elapsed < 4_000_000_000L || (elapsed < 12_000_000_000L
                    && (gpuMillis.size() < 20 || frameMillis.size() < 20))) { return false; }
            measuring = false; evidence.append("windowEnd=").append(java.time.Instant.now()).append('\n'); capture();
            return advance();
        }
        return false;
    }

    private boolean advance() throws Exception {
        if (++window == windows.size()) {
            Files.writeString(output().resolve("material-calibration-results.txt"), "NUMERICAL/HARNESS PASS; VISUAL REVIEW REQUIRED\n" + evidence);
            restore(); return true;
        }
        selectWindow(); stage = 3; ticks = 0; return false;
    }

    private void selectWindow() throws Exception {
        var view = windows.get(window);
        options.setAutoExposure(view.automatic()); options.setExposure(1);
        setField(options, "cloudCover", view.clouds() ? .55f : 0f);
        game.options.cloudStatus().set(view.clouds() ? CloudStatus.FANCY : CloudStatus.OFF);
        ((AutoCloseable) field(field(renderer, "bloom"), "exposureMeter")).close();
        var earth = system.bodies().stream().filter(body -> body.id().equals("earth")).findFirst().orElseThrow();
        var center = system.positionAt(earth, 0); var sun = center.multiply(-1).normalized();
        var bodyFrame = SurfaceDefinition.find("sol", "earth").orElseThrow().frame(system, 0, 0); expectedSun = bodyFrame.toBodyDirection(sun);
        var normal = sun;
        if (view.pose() != 0) {
            double latitude = Math.toRadians(48), azimuth = Math.toRadians(-28);
            normal = bodyFrame.toSystemDirection(new SpaceVector(Math.cos(latitude)*Math.cos(azimuth), Math.sin(latitude), Math.cos(latitude)*Math.sin(azimuth)));
        }
        double altitude = view.pose() == 0 ? earth.radiusMeters()*1.5 : view.pose() == 1 ? 20_000 : 100_000;
        observer = center.add(normal.multiply(earth.radiusMeters()+altitude)); var forward = normal.multiply(-1);
        if (view.pose() != 0) { forward = sun.subtract(normal.multiply(normal.dot(sun))).normalized().multiply(.96).subtract(normal.multiply(.28)); }
        orientation = FlightOrientation.fromAngles(Math.toDegrees(Math.atan2(-forward.x(), forward.z())), Math.toDegrees(Math.asin(-forward.y())), 0);
        if (view.pose() != 0) {
            var up = normal.subtract(forward.multiply(normal.dot(forward))).normalized();
            orientation = orientation.rotateLocal(0, 0, Math.toDegrees(Math.atan2(-up.dot(orientation.left()), up.dot(orientation.up()))));
        }
        evidence.append("selected ").append(view).append(" observer=").append(observer).append(" orientation=").append(orientation)
                .append(" altitude=").append(altitude).append(" normalSunCosine=").append(normal.dot(sun)).append('\n');
        settledAt = System.nanoTime();
    }

    private boolean ready() throws Exception {
        var optics = field(renderer, "atmosphereOptics"); var continental = field(renderer, "continental");
        if ((int) field(optics, "texture") == 0 || field(optics, "pending") != null || (int) field(continental, "globe") == 0 || field(continental, "pending") != null) { return false; }
        if (windows.get(window).pose() != 0 && (field(continental, "grid") == null || Arrays.stream((int[]) field(continental, "tiles")).anyMatch(value -> value == 0))) { return false; }
        var sun = activeShader().getUniform("EarthCloudSun").getFloatBuffer();
        return new SpaceVector(sun.get(0),sun.get(1),sun.get(2)).distance(expectedSun) < .000002;
    }

    private void render(RenderLevelStageEvent event) {
        if (renderer == null || shader == null || observer == null || orientation == null) { return; }
        var stage = RenderCompatibility.lateWorldPasses() ? RenderLevelStageEvent.Stage.AFTER_LEVEL : RenderLevelStageEvent.Stage.AFTER_SKY;
        if (event.getStage() != stage || RenderCompatibility.shadowPass()) { return; }
        int query = 0;
        try {
            collectQueries();
            if (measuring && queries.size() < 64 && gpuMillis.size()+queries.size() < 2048 && GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) == 0) {
                query = GL15.glGenQueries(); GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, query);
            }
            shader.render(renderer, windows.get(window).mode(), windows.get(window).source(), !windows.get(window).timed(), () -> renderer.render(event, system, observer, 0, 0, null, 0, 1));
        } catch (Exception exception) { failure = new IllegalStateException("Material comparison render failed", exception); }
        finally { if (query != 0) { GL15.glEndQuery(GL33.GL_TIME_ELAPSED); queries.addLast(query); } }
    }
    private void collectQueries() {
        while (!queries.isEmpty() && GL15.glGetQueryObjecti(queries.getFirst(),GL15.GL_QUERY_RESULT_AVAILABLE) != 0) {
            int query = queries.removeFirst(); gpuMillis.add(GL33.glGetQueryObjectui64(query,GL15.GL_QUERY_RESULT)/1e6); GL15.glDeleteQueries(query);
        }
    }
    private void clearQueries() { while (!queries.isEmpty()) { GL15.glDeleteQueries(queries.removeFirst()); } }

    private void capture() throws Exception {
        collectQueries(); var view = windows.get(window); var program = activeShader();
        String name = POSES[view.pose()] + "-" + (view.clouds()?"clouds":"clear") + "-" + (view.automatic()?"auto":"fixed") + "-" + view.mode().name().toLowerCase(Locale.ROOT) + "-source" + (int) view.source() + (view.timed() ? "" : "-direct-control");
        if (view.timed()) { summarize(name,"frames",frameMillis); summarize(name,"cosmosGpu",gpuMillis); }
        else { evidence.append(name).append(" untimedSourceControl=true\n"); }
        clearQueries();
        var cloud = program.getUniform("EarthCloudParams").getFloatBuffer(); var wind = program.getUniform("CloudWind").getFloatBuffer();
        float[] actual = {cloud.get(1),cloud.get(2),wind.get(0),wind.get(1)};
        if (heldWeather == null) { heldWeather = actual; }
        require(Arrays.equals(actual,heldWeather), "Frozen source/weather drift across material modes");
        require(cloud.get(0) == (view.clouds()?.55f:0f) && options.autoExposure() == view.automatic() && options.exposure() == 1, "Material view options differ from requested controls");
        var solar = program.getUniform("SolarLight").getFloatBuffer();
        require(solar.get(0)==view.source() && solar.get(1)==0 && solar.get(2)==1 && cloud.get(3)==view.source(), "Material comparison changed source or canonical source radius");
        if (view.mode() != MaterialCalibrationShader.Mode.REGISTERED) {
            require(program.getUniform("VerificationMaterialCalibration").getIntBuffer().get(0) == (view.mode()==MaterialCalibrationShader.Mode.CURRENT_PRODUCTION?0:1), "Private material mode is wrong");
            require(program.getUniform("VerificationRadiometricGain").getFloatBuffer().get(0)==1, "Material gain changed");
            evidence.append(name).append(" toneMapper=").append(view.mode()==MaterialCalibrationShader.Mode.LINEAR_PBR_NEUTRAL ? "FilamentPBRNeutral" : "retainedReinhard").append('\n');
        }
        require(program.getUniform("HdrOutput").getIntBuffer().get(0) == 1,
                "Material comparison did not render the actual HDR scene");
        require(program.getUniform("SurfaceHorizon").getFloatBuffer().get(3) == 0,
                "This orbital diagnostic does not qualify old host-fog inverse under a new tone mapper");
        shader.verifyDisplayControl(view.mode());
        float[] exposure = readExposure();
        require(!view.automatic() || Math.abs(exposure[0]-exposure[1]) <= .02, "Automatic material comparison is not settled");
        evidence.append(name).append(" meterEv=").append(exposure[0]).append(" targetEv=").append(exposure[1]).append(" meterLuminance=").append(exposure[2])
                .append(" sharedGain=1 sameSourceWeather=true\n");
        if (!view.timed()) {
            require(program.getUniform("OrbitalCloudReady").getIntBuffer().get(0) == 0
                    && program.getUniform("EarthEndpointCapture").getIntBuffer().get(0) == 0,
                    "Source-affinity controls must use the direct cloud material");
            require(program.getUniform("OrbitalEditsReady").getIntBuffer().get(0) == 0,
                    "Source-affinity scene must not contain night-switched observed block emission");
            float[] linear = readScene();
            writeLinear(output().resolve("material-calibration-" + name + "-linear.rgba32f.gz"), linear);
            if (view.source() == 1) { unitScenes.put(view.mode(), linear); }
            else if (view.source() == 0) { zeroScene = linear; }
            else {
                float[] unit = unitScenes.remove(view.mode());
                require(unit != null && zeroScene != null && unit.length == linear.length,
                        "Missing same-mode frozen source0/1 controls");
                double maximum = 0, normalizedMaximum = 0;
                for (int i = 0; i < linear.length; i++) {
                    require(Float.isFinite(linear[i]) && Float.isFinite(unit[i]) && Float.isFinite(zeroScene[i]), "Nonfinite source control");
                    if (i % 4 == 3) { continue; }
                    double expected = 2.0 * unit[i] - zeroScene[i];
                    double error = Math.abs(linear[i] - expected);
                    double allowance = .00002 + .00002 * Math.max(Math.abs(linear[i]), Math.abs(expected));
                    maximum = Math.max(maximum, error); normalizedMaximum = Math.max(normalizedMaximum, error / allowance);
                }
                evidence.append(name).append(" sourceAffinityMax=").append(maximum)
                        .append(" allowanceFraction=").append(normalizedMaximum).append('\n');
                writeProgress();
                require(normalizedMaximum <= 1, "Full-frame source0/1/2 is not affine in scene-linear radiance");
                zeroScene = null;
            }
        }
        try (var image = Screenshot.takeScreenshot(game.getMainRenderTarget())) {
            image.writeToFile(output().resolve("material-calibration-"+name+".png"));
            if (view.mode()==MaterialCalibrationShader.Mode.REGISTERED) {
                registeredPixels = new int[image.getWidth()*image.getHeight()];
                for(int y=0;y<image.getHeight();y++) { for(int x=0;x<image.getWidth();x++) { registeredPixels[y*image.getWidth()+x]=image.getPixelRGBA(x,y); } }
            } else if (view.mode()==MaterialCalibrationShader.Mode.CURRENT_PRODUCTION && view.clouds() && !view.automatic() && view.source()==1 && view.timed()) {
                long total=0; int maximum=0,aboveOne=0,count=registeredPixels.length*3;
                for(int y=0;y<image.getHeight();y++) { for(int x=0;x<image.getWidth();x++) {
                    int current=image.getPixelRGBA(x,y), original=registeredPixels[y*image.getWidth()+x];
                    for(int shift=0;shift<24;shift+=8) { int difference=Math.abs((current>>>shift&255)-(original>>>shift&255)); total+=difference; maximum=Math.max(maximum,difference); if(difference>1){aboveOne++;} }
                } }
                double mean=(double)total/count, fraction=(double)aboveOne/count;
                evidence.append(name).append(" registeredError mean255=").append(mean).append(" max255=").append(maximum).append(" above1Fraction=").append(fraction).append('\n');
                require(mean<=.05 && maximum<=4 && fraction<=.01,"Private unchanged material reference changed the registered image");
            }
        }
        require(GL11.glGetError()==GL11.GL_NO_ERROR,"Material native capture left a GL error"); writeProgress();
    }

    private float[] readScene() throws Exception {
        Object scene = field(field(renderer, "bloom"), "scene");
        require(scene != null, "Material scene requires the current HDR pipeline");
        int width = (int) field(scene, "width"), height = (int) field(scene, "height");
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] values = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { values[i] = GL11.glGetInteger(parameters[i]); }
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        var pixels = org.lwjgl.system.MemoryUtil.memAllocFloat(width * height * 4);
        try (var state = new FullscreenPass(1)) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int parameter : parameters) { GL11.glPixelStorei(parameter, parameter == GL11.GL_PACK_ALIGNMENT ? 4 : 0); }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, (int) field(scene, "framebuffer"));
            GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_FLOAT, pixels);
            float[] copy = new float[pixels.remaining()]; pixels.get(copy); return copy;
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(pixels);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], values[i]); }
        }
    }

    private static void writeLinear(Path path, float[] values) throws java.io.IOException {
        var block = java.nio.ByteBuffer.allocate(65536).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        try (var output = new java.util.zip.GZIPOutputStream(Files.newOutputStream(path), 65536)) {
            for (float value : values) {
                if (block.remaining() < 4) { output.write(block.array(), 0, block.position()); block.clear(); }
                block.putFloat(value);
            }
            output.write(block.array(), 0, block.position());
        }
    }

    private float[] readExposure() throws Exception {
        if (!windows.get(window).automatic()) { return new float[] {0,0,0}; }
        Object meter=field(field(renderer,"bloom"),"exposureMeter");
        require((boolean)field(meter,"initialized"),"Automatic material comparison has no meter history");
        Object[] history=(Object[])field(meter,"history"); Object current=history[(int)field(meter,"previous")];
        if (field(meter,"frameOptions") != null) {
            // The frame owner already adapted the next gain at Post. Evidence belongs
            // to the texture actually sampled while drawing the captured image.
            int presented=(int)field(meter,"frameState"); current=null;
            for (Object candidate:history) {
                if ((int)field(candidate,"texture")==presented) { current=candidate; break; }
            }
            require(current!=null,"Captured automatic material frame has no presented camera history");
        }
        int[] parameters={GL11.GL_PACK_ALIGNMENT,GL11.GL_PACK_ROW_LENGTH,GL11.GL_PACK_SKIP_ROWS,GL11.GL_PACK_SKIP_PIXELS,GL12.GL_PACK_IMAGE_HEIGHT,GL12.GL_PACK_SKIP_IMAGES,GL11.GL_PACK_SWAP_BYTES,GL11.GL_PACK_LSB_FIRST};
        int[] values=new int[parameters.length]; for(int i=0;i<parameters.length;i++){values[i]=GL11.glGetInteger(parameters[i]);}
        int pack=GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        try(var state=new FullscreenPass(1);var stack=MemoryStack.stackPush()) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,0);
            for(int parameter:parameters){GL11.glPixelStorei(parameter,parameter==GL11.GL_PACK_ALIGNMENT?4:0);}
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER,(int)field(current,"framebuffer")); var pixel=stack.mallocFloat(4);
            GL11.glReadPixels(0,0,1,1,GL11.GL_RGBA,GL11.GL_FLOAT,pixel);
            require(Float.isFinite(pixel.get(0))&&Float.isFinite(pixel.get(1))&&Float.isFinite(pixel.get(2)),"Meter evidence is nonfinite");
            return new float[]{pixel.get(0),pixel.get(1),pixel.get(2)};
        } finally {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,pack);for(int i=0;i<parameters.length;i++){GL11.glPixelStorei(parameters[i],values[i]);}
        }
    }
    private ShaderInstance activeShader() { return shader.sceneShader(); }
    private void summarize(String name,String metric,List<Double> input) {
        var values=input.stream().sorted().toList(); require(values.size()>=20,"Insufficient material timing samples");
        evidence.append(String.format(Locale.ROOT,"%s %s n=%d p50=%.3f p95=%.3f max=%.3fms diagnosticOnlyNoFpsClaim=true%n",name,metric,values.size(),values.get(values.size()/2),values.get((int)Math.ceil(values.size()*.95)-1),values.getLast()));
    }
    private void frame() { long now=System.nanoTime();if(measuring&&previousFrame!=0&&game.screen==null&&game.getOverlay()==null){frameMillis.add((now-previousFrame)/1e6);}previousFrame=now; }
    private void restore() throws Exception {
        if(restored){return;} restored=true;measuring=false;observer=null;orientation=null;clearQueries();
        if(options!=null){options.setAutoExposure(previousAutomatic);options.setExposure(previousExposure);setField(options,"cloudCover",previousCover);}
        game.options.cloudStatus().set(previousClouds);if(shader!=null){shader.close();shader=null;}
        if(frozenClock!=null&&frozenClock.isDone()&&!frozenClock.isCompletedExceptionally()) {var server=game.getSingleplayerServer();if(server!=null){server.execute(()->server.tickRateManager().setFrozen(frozenClock.join().previous()));}}
        NeoForge.EVENT_BUS.unregister(camera);NeoForge.EVENT_BUS.unregister(rendering);NeoForge.EVENT_BUS.unregister(frames);
    }
    private Path output() throws java.io.IOException {var path=game.gameDirectory.toPath().resolve("evidence");Files.createDirectories(path);return path;}
    private void writeProgress() throws java.io.IOException {Files.writeString(output().resolve("material-calibration-progress.txt"),evidence);}
    private void next(){stage++;ticks=0;}
    private static Object field(Object owner,String name) throws Exception {Field field=owner.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(owner);}
    private static void setField(Object owner,String name,float value) throws Exception {Field field=owner.getClass().getDeclaredField(name);field.setAccessible(true);field.setFloat(owner,value);}
    private static void require(boolean value,String message){if(!value){throw new IllegalStateException(message);}}
    private record Window(int pose, boolean clouds, boolean automatic, MaterialCalibrationShader.Mode mode,
                          float source, boolean timed) {
        Window(int pose, boolean clouds, boolean automatic, MaterialCalibrationShader.Mode mode) {
            this(pose, clouds, automatic, mode, 1, true);
        }
    }
    private record FrozenClock(boolean previous,long gameTime,long dayTime) { }
}
