package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.shaders.Program;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;

import java.lang.reflect.Field;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryUtil;

/** Native verification of the shipped GPU meter, adaptation and display composition on known HDR inputs. */
public final class ExposureGpuVerification {
    private ExposureGpuVerification() { }

    /** Runs on the render thread after Cosmos shaders register; uses only independently owned attachments. */
    public static String verify(CosmosRenderer renderer) throws Exception {
        var hostShader = (ShaderInstance) field(renderer, "shader");
        verifyHostPrograms(hostShader);
        var pipeline = field(renderer, "bloom");
        var registered = field(pipeline, "exposureMeter");
        var meterShader = (ShaderInstance) field(registered, "meter");
        var adaptShader = (ShaderInstance) field(registered, "adapt");
        require(meterShader != null && adaptShader != null, "Exposure shaders are unavailable");
        var compose = (ShaderInstance) field(pipeline, "composite");
        try (var saved = new FullscreenPass(); var masks = create("CelestialBloomPipeline$ColorState");
             var foreignUnpack = new ForeignUnpack();
             var source = createTarget(); var result = createTarget();
             var meter = create("CelestialExposure")) {
            set(meter, "meter", meterShader);
            set(meter, "adapt", adaptShader);
            fill(source, 0.18f);
            int state = render(meter, source);
            require(state != 0, "Exposure meter allocation failed");
            foreignUnpack.verifyRestored();
            float[] neutral = read();
            near(neutral[0], 0, .015f, "Neutral18% radiance changed exposure");
            fill(source, .72f);
            tick(meter, source);
            float[] brighter = read();
            near(brighter[1], -2, .015f, "Fourfold radiance must request minus two stops");
            require(brighter[0] < 0 && brighter[0] > -2, "Adaptation snapped or moved in the wrong direction");
            for (int i = 0; i < 40; i++) { tick(meter, source); }
            near(read()[0], -2, .015f, "Exposure did not converge");
            state = render(meter, source);
            float automatic = compose(compose, source, result, state, 1, true);
            near(automatic, display(.72f / 4), .006f, "Metered display does not use one global exposure");
            float compensated = compose(compose, source, result, state, 2, true);
            near(compensated, display(.72f / 2), .006f, "Manual compensation was lost or applied twice");
            float manual = compose(compose, source, result, state, 1, false);
            near(manual, display(.72f), .006f, "Fixed-exposure mode still applied the meter");
            fill(source, 0);
            tick(meter, source);
            float[] dark = read();
            near(dark[1], 20, .001f, "Black frame must retain the bounded night-camera gain");
            require(dark[0] > -2 && dark[0] < 0, "Dark adaptation was unbounded or instant");
            meter.close();
            fill(source, 0.18f);
            render(meter, source);
            near(read()[0], 0, .015f, "Disposed history contaminated the next camera lifetime");
            meter.close();
            fillSplit(source);
            render(meter, source);
            // sqrt weights are 1:2; the weighted mean is .18 * 4^(2/3), hence -4/3 stops.
            near(read()[0], -4f / 3f, .025f, "Weighted equal-area metering changed");
            meter.close();
            fill(source, 1e-9f);
            near(read()[0], 1e-9f, 1e-15f, "Faint stellar radiance underflowed before exposure");
            render(meter, source);
            near(read()[1], 20, .001f, "Faint stellar field cannot request the night range");
            state = render(meter, source);
            near(compose(compose, source, result, state, 1, true), display(1e-9f * (1 << 20)), .0001f,
                    "Faint auto-exposed radiance was lost or gained exposure twice");
            near(compose(compose, source, result, state, 1, false), display(1e-9f), 1e-7f,
                    "Fixed daytime exposure amplified the faint stellar field");
            verifyBloomThreshold(pipeline, source, result, state);
            meter.close();
            fill(source, 1_000_000);
            near(read()[0], 1_000_000, 1, "Hot photosphere overflowed its scene attachment");
            render(meter, source);
            float[] hot = read();
            near(hot[1], -20, .001f, "Hot frame must retain the bounded daylight-camera attenuation");
            near(hot[2], 1_000_000, 2, "Meter clipped hot photosphere energy before averaging");
            state = render(meter, source);
            near(compose(compose, source, result, state, 1, true), display(1_000_000f / (1 << 20)), .0001f,
                    "Hot scene composition was non-finite or clipped before exposure");
            invoke(source, "bind");
            GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {.05f, .2f, 2, 1});
            compose(compose, source, result, state, 1, false);
            float[] colored = read();
            near(colored[0], display(.05f), .0001f, "Colored emission lost its red response");
            near(colored[1], display(.2f), .0001f, "Colored emission lost its green response");
            near(colored[2], display(2), .0001f, "Colored emission lost its blue response");
            verifySpatialMeter(meter, foreignUnpack);
            verifyBlendedMeter(meter, foreignUnpack);
            verifySparsePolicy(meter, foreignUnpack);
            verifySlowFrame(meter, source, adaptShader);
            verifyPausedFrames(meter, source, adaptShader);
            verifyPointFlux();
            foreignUnpack.verifyRestored();
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Exposure allocation or drawing left a GL error");
            String resultSummary = "GPU exposure: neutral=0EV; fourfold=-2EV; bounded adaptation; single composition; "
                    + "manual bypass; -20..+20EV; 1e-9 faint/1e6 hot finite; exposed-linear bloom threshold; "
                    + "colored channel response; normalized PSF/resolution/phase; history disposal; "
                    + "every-pixel/odd-edge/bright-point-phase and two-source linear metering; sparse subject/source-scale policy; active5FPS adaptation; paused/resumed clock and retained history; foreign unpack PBO PASS\n"
                    + verifyMeterCost(meter) + BloomEnergyGpuVerification.verify(renderer);
            foreignUnpack.verifyRestored();
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Meter cost or bloom probes left a GL error");
            verifyHostPrograms(hostShader);
            return resultSummary;
        }
    }

    private static String verifyMeterCost(Object meter) throws Exception {
        require(GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) == 0,
                "Meter cost probe cannot nest elapsed-time queries");
        int[] queries = new int[24];
        var directory = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence");
        var rows = new StringBuilder("sample,gpu_milliseconds\n");
        try (var source = createTarget(1920, 1080)) {
            fill(source, .18f);
            // Allocate/resize outside timing, then warm the actual all-pixel reduction and adaptation.
            for (int i = 0; i < 8; i++) { render(meter, source); }
            for (int i = 0; i < queries.length; i++) {
                queries[i] = GL15.glGenQueries();
                GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, queries[i]);
                try { render(meter, source); }
                finally { GL15.glEndQuery(GL33.GL_TIME_ELAPSED); }
            }
            double[] times = new double[queries.length];
            for (int i = 0; i < queries.length; i++) {
                times[i] = GL33.glGetQueryObjectui64(queries[i], GL15.GL_QUERY_RESULT) / 1_000_000.0;
                rows.append(String.format(Locale.ROOT, "%d,%.6f%n", i, times[i]));
            }
            Arrays.sort(times);
            return String.format(Locale.ROOT,
                    "GPU full-frame meter:1920x1080 RGBA32F neutral field,8warmup/24samples; "
                            + "median=%.4fms p95=%.4fms; reduction+adaptation only, no scene/readback/resize cost.%n",
                    (times[11] + times[12]) * .5, times[22]);
        } finally {
            for (int query : queries) { if (query != 0) { GL15.glDeleteQueries(query); } }
            Files.createDirectories(directory);
            Files.writeString(directory.resolve("exposure-meter-gpu-cost.csv"), rows);
        }
    }

    private static void verifySpatialMeter(Object meter, ForeignUnpack foreignUnpack) throws Exception {
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        int[] box = new int[4]; GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, box);
        float point = 1_000_000;
        try {
            for (int[] size : new int[][] {{511, 257}, {1919, 1079}, {17, 1}, {1, 1}}) {
                int width = size[0], height = size[1];
                try (var source = createTarget(width, height)) {
                    int[][] positions = {{0, 0}, {width - 1, height - 1}, {width / 2, height / 2},
                            {Math.min(width - 1, width / 2 + 1), Math.min(height - 1, height / 2 + 7)}};
                    for (float background : new float[] {0, .001f}) {
                        for (int[] pixel : positions) {
                            GL11.glDisable(GL11.GL_SCISSOR_TEST);
                            fill(source, background);
                            GL11.glEnable(GL11.GL_SCISSOR_TEST);
                            GL11.glScissor(pixel[0], pixel[1], 1, 1);
                            GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {point, point, point, 1});
                            GL11.glDisable(GL11.GL_SCISSOR_TEST);
                            render(meter, source);
                            float[] actual = read();
                            double count = (double) width * height;
                            var expected = ExposurePolicyOracle.of(new double[] {count - 1, 1}, new double[] {background, point});
                            float target = (float) expected.targetEv();
                            String context = "size=" + width + "x" + height + " point=" + java.util.Arrays.toString(pixel);
                            near(actual[1], target, .0001f, "Bright-point metering depends on grid phase: " + context);
                            Object[] levels = (Object[]) field(meter, "levels");
                            invoke(levels[levels.length - 1], "bind");
                            float[] reduced = read();
                            verifyStatistics(reduced, expected, context);
                            foreignUnpack.verifyRestored();
                        }
                    }
                }
            }
        } finally {
            GL11.glScissor(box[0], box[1], box[2], box[3]);
            if (scissor) { GL11.glEnable(GL11.GL_SCISSOR_TEST); }
            else { GL11.glDisable(GL11.GL_SCISSOR_TEST); }
        }
    }

    private static void verifyBlendedMeter(Object meter, ForeignUnpack foreignUnpack) throws Exception {
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        int[] box = new int[4]; GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, box);
        StringBuilder report = new StringBuilder("width,height,opacity,point_x,point_y,target_ev,weighted_log_sum,flux_sum,weight_sum,pixels\n");
        try {
            for (int[] size : new int[][] {{17, 9}, {511, 257}, {1, 1}}) {
                int width = size[0], height = size[1];
                try (var background = createTarget(width, height); var foreground = createTarget(width, height)) {
                    for (float opacity : new float[] {0, .04296875f, .5f, 1}) {
                        for (int[] point : new int[][] {{0, 0}, {width - 1, height - 1}}) {
                            GL11.glDisable(GL11.GL_SCISSOR_TEST);
                            fill(background, .18f);
                            fill(foreground, .004f);
                            GL11.glEnable(GL11.GL_SCISSOR_TEST);
                            GL11.glScissor(point[0], point[1], 1, 1);
                            GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {1000, 1000, 1000, 1});
                            GL11.glDisable(GL11.GL_SCISSOR_TEST);
                            var method = meter.getClass().getDeclaredMethod("render", foreground.getClass(), background.getClass(), float.class);
                            method.setAccessible(true);
                            method.invoke(meter, foreground, background, opacity);
                            float[] adaptation = read();
                            double base = .18f * (1 - opacity) + .004f * opacity;
                            double bright = .18f * (1 - opacity) + 1000 * opacity;
                            double count = (double) width * height;
                            var expected = ExposurePolicyOracle.of(new double[] {count - 1, 1}, new double[] {base, bright});
                            near(adaptation[1], (float) expected.targetEv(), .0001f, "Blended scene exposure does not meter mixed linear pixels");
                            Object[] levels = (Object[]) field(meter, "levels");
                            invoke(levels[levels.length - 1], "bind");
                            float[] actual = read();
                            verifyStatistics(actual, expected, "Two-source linear blend");
                            report.append(String.format(Locale.ROOT, "%d,%d,%.8f,%d,%d,%.8f,%.8f,%.8f,%.8f,%.0f%n",
                                    width, height, opacity, point[0], point[1], adaptation[1], actual[0], actual[1], actual[2], actual[3]));
                            foreignUnpack.verifyRestored();
                        }
                    }
                }
            }
        } finally {
            GL11.glScissor(box[0], box[1], box[2], box[3]);
            if (scissor) { GL11.glEnable(GL11.GL_SCISSOR_TEST); }
            else { GL11.glDisable(GL11.GL_SCISSOR_TEST); }
            var directory = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence");
            Files.createDirectories(directory);
            Files.writeString(directory.resolve("exposure-blended-meter.csv"), report);
        }
    }

    private static void verifyStatistics(float[] actual, ExposurePolicyOracle.Statistics expected, String context) {
        if (expected.weights() > 0) {
            near(actual[0] / actual[2], (float) (expected.logSum() / expected.weights()), .0001f,
                    "Weighted log statistic changed: " + context);
        } else {
            near(actual[0], 0, 0, "Black frame contributed logarithmic weight");
        }
        near(actual[1] / actual[3], (float) (expected.flux() / expected.pixels()),
                (float) Math.max(1e-15, expected.flux() / expected.pixels() * .00001),
                "Every-pixel arithmetic flux changed: " + context);
        near(actual[2], (float) expected.weights(), (float) Math.max(1e-15, expected.weights() * .00001),
                "Subject weights changed: " + context);
        near(actual[3], (float) expected.pixels(), 0, "Meter omitted or duplicated pixels: " + context);
    }

    private static void verifySparsePolicy(Object meter, ForeignUnpack foreignUnpack) throws Exception {
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        int[] box = new int[4]; GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, box);
        StringBuilder report = new StringBuilder("case,scale,target_ev,metered_luminance,flux_sum,pixels\n");
        double[][] scenes = {{0, .08, .18, .7}, {1e-7, .08, .18, .7},
                {1e-9, 1e-9, 1e-9, 1e-9}, {.18, .18, .18, .18}, {1e6, 1e6, 1e6, 1e6}};
        int[] widths = {86, 7, 5, 2};
        try (var source = createTarget(100, 17)) {
            for (int scene = 0; scene < scenes.length; scene++) {
                float baseTarget = 0;
                for (float scale : new float[] {1, 0, .01f, .1f, .5f, 2, 10, 100}) {
                    double[] values = new double[4], counts = new double[4];
                    GL11.glDisable(GL11.GL_SCISSOR_TEST); fill(source, 0);
                    GL11.glEnable(GL11.GL_SCISSOR_TEST);
                    int x = 0;
                    for (int i = 0; i < 4; i++) {
                        float value = (float) scenes[scene][i] * scale;
                        values[i] = value; counts[i] = widths[i] * 17;
                        GL11.glScissor(x, 0, widths[i], 17); x += widths[i];
                        GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {value, value, value, 1});
                    }
                    GL11.glDisable(GL11.GL_SCISSOR_TEST);
                    render(meter, source); float[] actual = read();
                    var expected = ExposurePolicyOracle.of(counts, values);
                    near(actual[1], (float) expected.targetEv(), .0001f, "Sparse scene target changed");
                    if (scale == 1) { baseTarget = actual[1]; }
                    // Independent scale law, away from the explicitly bounded EV range.
                    if (scale > 0 && Math.abs(baseTarget) < 19 && Math.abs(actual[1]) < 19) {
                        near(actual[1], (float) (baseTarget - Math.log(scale) / Math.log(2)), .0001f,
                                "Fixed-shape source scaling changed camera policy");
                    }
                    Object[] levels = (Object[]) field(meter, "levels");
                    invoke(levels[levels.length - 1], "bind"); float[] reduced = read();
                    verifyStatistics(reduced, expected, "sparse=" + scene + " scale=" + scale);
                    report.append(String.format(Locale.ROOT, "%d,%.8f,%.8f,%.9f,%.9f,%.0f%n",
                            scene, scale, actual[1], actual[2], reduced[1], reduced[3]));
                    foreignUnpack.verifyRestored();
                }
            }
        } finally {
            GL11.glScissor(box[0], box[1], box[2], box[3]);
            if (scissor) { GL11.glEnable(GL11.GL_SCISSOR_TEST); } else { GL11.glDisable(GL11.GL_SCISSOR_TEST); }
            var directory = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence");
            Files.createDirectories(directory); Files.writeString(directory.resolve("exposure-sparse-policy.csv"), report);
        }
    }

    private static void verifySlowFrame(Object meter, Object source, ShaderInstance adapt) throws Exception {
        ((AutoCloseable) meter).close();
        fill(source, .18f); render(meter, source);
        float previous = read()[0];
        fill(source, .72f);
        set(meter, "lastFrame", System.nanoTime() - 200_000_000L);
        render(meter, source);
        float seconds = adapt.getUniform("FrameSeconds").getFloatBuffer().get(0);
        require(seconds >= .199f && seconds <= 1, "A slow active frame lost wall-clock exposure time");
        float[] actual = read();
        float expected = actual[1] + (previous - actual[1]) * (float) Math.exp(-seconds / .35);
        near(actual[0], expected, .0001f, "Slow-frame camera does not follow its exponential response");
    }

    private static void verifyPausedFrames(Object meter, Object source, ShaderInstance adapt) throws Exception {
        // Minecraft1.21.1 isPaused() reads its volatile pause field directly. Inject
        // that input synchronously and restore it without opening UI or yielding.
        Minecraft game = Minecraft.getInstance();
        Field paused = Minecraft.class.getDeclaredField("pause");
        paused.setAccessible(true);
        boolean previousPause = paused.getBoolean(game);
        try {
            paused.setBoolean(game, false);
            ((AutoCloseable) meter).close();
            fill(source, .18f); render(meter, source);
            float previousEv = read()[0];
            Object[] histories = (Object[]) field(meter, "history");
            paused.setBoolean(game, true);
            fill(source, .72f);
            set(meter, "lastFrame", System.nanoTime() - 20_000_000_000L);
            render(meter, source);
            near(adapt.getUniform("FrameSeconds").getFloatBuffer().get(0), 0, 0,
                    "Paused camera accumulated an adaptation interval");
            near(read()[0], previousEv, .00001f, "Paused camera changed its presented gain");
            require((long) field(meter, "lastFrame") == 0, "Paused camera retained a wall-clock timestamp");
            require(field(meter, "history") == histories && (boolean) field(meter, "initialized"),
                    "Pause reset the existing camera history");
            paused.setBoolean(game, false);
            render(meter, source);
            near(adapt.getUniform("FrameSeconds").getFloatBuffer().get(0), 0, 0,
                    "First resumed camera sample included paused wall time");
            near(read()[0], previousEv, .00001f, "First resumed camera sample jumped exposure");
            require((long) field(meter, "lastFrame") > 0, "Resumed camera did not establish its next active clock");
            set(meter, "lastFrame", System.nanoTime() - 200_000_000L);
            render(meter, source);
            float seconds = adapt.getUniform("FrameSeconds").getFloatBuffer().get(0);
            float[] active = read();
            require(seconds >= .199f && seconds <= 1 && active[0] < previousEv,
                    "Camera stayed frozen after resuming active frames");
            float expected = active[1] + (previousEv - active[1]) * (float) Math.exp(-seconds / .35);
            near(active[0], expected, .0001f, "Resumed active camera response lost its normal time scale");
            require(field(meter, "history") == histories, "Resume replaced an otherwise valid camera history");
        } finally { paused.setBoolean(game, previousPause); }
    }

    private static void verifyHostPrograms(ShaderInstance shader) {
        Program vertex = shader.getVertexProgram(), fragment = shader.getFragmentProgram();
        require(Program.Type.VERTEX.getPrograms().get(vertex.getName()) == vertex
                && Program.Type.FRAGMENT.getPrograms().get(fragment.getName()) == fragment,
                "Owned exposure probe closed or replaced a registered Cosmos program");
    }

    private static void tick(Object meter, Object source) throws Exception {
        // Feed a deterministic100ms presentation interval. Simulation and the actual camera clock stay untouched.
        set(meter, "lastFrame", System.nanoTime() - 100_000_000L);
        render(meter, source);
    }

    private static float compose(ShaderInstance shader, Object source, Object output,
                                 int meter, float compensation, boolean automatic) throws Exception {
        invoke(output, "bind");
        shader.setSampler("SceneColor", (int) invoke(source, "texture"));
        shader.setSampler("BloomColor", (int) invoke(source, "texture"));
        shader.setSampler("ExposureState", meter);
        shader.safeGetUniform("BloomStrength").set(0.0f);
        shader.safeGetUniform("Exposure").set(compensation);
        shader.safeGetUniform("AutoExposure").set(automatic ? 1 : 0);
        FullscreenPass.draw(shader);
        return read()[0];
    }

    private static void fill(Object source, float value) throws Exception {
        invoke(source, "bind");
        GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {value, value, value, 1});
    }

    private static void verifyBloomThreshold(Object pipeline, Object source, Object result, int state) throws Exception {
        var shader = (ShaderInstance) field(pipeline, "downsample");
        // A point's peak can be tiny in scene units yet bright at a night exposure.
        fill(source, 1e-5f);
        invoke(result, "bind");
        shader.setSampler("Source", (int) invoke(source, "texture"));
        shader.setSampler("ExposureState", state);
        shader.safeGetUniform("TargetSize").set(32f, 32f);
        shader.safeGetUniform("Extract").set(1);
        shader.safeGetUniform("Threshold").set(1f);
        shader.safeGetUniform("Exposure").set(1f);
        shader.safeGetUniform("AutoExposure").set(0);
        FullscreenPass.draw(shader);
        near(read()[0], 0, 1e-12f, "Daytime bloom extracted a sub-threshold faint source");
        shader.safeGetUniform("AutoExposure").set(1);
        FullscreenPass.draw(shader);
        near(read()[0], 1e-5f - 1f / (1 << 20), 1e-10f,
                "Night bloom did not use the effective exposure threshold in scene units");
        invoke(source, "bind");
        GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {1e-5f, 1e-5f, 1e-5f, 0});
        invoke(result, "bind");
        FullscreenPass.draw(shader);
        near(read()[0], 0, 1e-12f, "Exposure threshold bypassed host-terrain bloom exclusion");
    }

    private static void verifyPointFlux() throws Exception {
        try (var shader = new ShaderInstance(Minecraft.getInstance().getResourceManager(),
                ResourceLocation.fromNamespaceAndPath("astraengine_verify", "stellar_radiance"),
                DefaultVertexFormat.POSITION)) {
            for (int size : new int[] {32, 64, 128}) {
                try (var target = createTarget(size)) {
                    float pixel = .032f / size;
                    shader.safeGetUniform("PixelAngle").set(pixel * .65f);
                    shader.safeGetUniform("AngularExtent").set(.032f);
                    shader.safeGetUniform("Irradiance").set(1e-9f);
                    for (float phase : new float[] {0, .23f, .49f}) {
                        shader.safeGetUniform("PointOffset").set(pixel * phase, -pixel * phase);
                        invoke(target, "bind");
                        FullscreenPass.draw(shader);
                        float[] pixels = read(size, size);
                        double integral = 0;
                        for (int i = 0; i < pixels.length; i += 4) {
                            require(Float.isFinite(pixels[i]) && pixels[i] >= 0, "Point reconstruction is non-finite");
                            integral += pixels[i] * pixel * pixel;
                        }
                        near((float) integral, 1e-9f, 1e-12f,
                                "Stellar flux changed with resolution or subpixel phase size=" + size + " phase=" + phase);
                    }
                }
            }
        }
    }

    private static void fillSplit(Object source) throws Exception {
        boolean enabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        int[] box = new int[4];
        GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, box);
        try {
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            fill(source, .18f);
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            GL11.glScissor(16, 0, 16, 32);
            GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {.72f, .72f, .72f, 1});
        } finally {
            GL11.glScissor(box[0], box[1], box[2], box[3]);
            if (enabled) { GL11.glEnable(GL11.GL_SCISSOR_TEST); }
            else { GL11.glDisable(GL11.GL_SCISSOR_TEST); }
        }
    }

    private static float[] read() { return read(1, 1); }

    private static float[] read(int width, int height) {
        int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] previous = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { previous[i] = GL11.glGetInteger(parameters[i]); }
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
        FloatBuffer pixel = MemoryUtil.memAllocFloat(width * height * 4);
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], i == 0 ? 1 : 0); }
            GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_FLOAT, pixel);
            float[] result = new float[width * height * 4];
            pixel.get(result);
            return result;
        } finally {
            MemoryUtil.memFree(pixel);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
        }
    }

    /** A short foreign transfer buffer must not become an implicit texture-data source during allocation. */
    private static final class ForeignUnpack implements AutoCloseable {
        private final int previous = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        private final int buffer = GL15.glGenBuffers();

        ForeignUnpack() {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, buffer);
            GL15.glBufferData(GL21.GL_PIXEL_UNPACK_BUFFER, 16L, GL15.GL_STREAM_DRAW);
        }

        void verifyRestored() {
            require(GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) == buffer,
                    "Exposure allocation did not restore the foreign unpack PBO");
        }

        @Override public void close() {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, previous);
            GL15.glDeleteBuffers(buffer);
        }
    }

    private static AutoCloseable create(String name) throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render." + name).getDeclaredConstructor();
        constructor.setAccessible(true);
        return (AutoCloseable) constructor.newInstance();
    }
    private static AutoCloseable createTarget() throws Exception {
        return createTarget(32);
    }
    private static AutoCloseable createTarget(int size) throws Exception {
        return createTarget(size, size);
    }
    private static AutoCloseable createTarget(int width, int height) throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.HdrColorTarget")
                .getDeclaredConstructor(int.class, int.class, int.class);
        constructor.setAccessible(true);
        return (AutoCloseable) constructor.newInstance(width, height, GL30.GL_RGBA32F);
    }
    private static int render(Object meter, Object source) throws Exception {
        var method = meter.getClass().getDeclaredMethod("render", source.getClass());
        method.setAccessible(true);
        return (int) method.invoke(meter, source);
    }
    private static Object invoke(Object owner, String name) throws Exception {
        var method = owner.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(owner);
    }

    private static float display(float radiance) { return (float) Math.pow(radiance / (1 + radiance), 1 / 2.2); }
    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static void near(float actual, float expected, float tolerance, String message) {
        require(Float.isFinite(actual) && Math.abs(actual - expected) <= tolerance, message + ": " + actual);
    }
    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalStateException(message); }
    }
}
