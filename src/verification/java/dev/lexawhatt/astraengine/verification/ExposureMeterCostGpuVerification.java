package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.shaders.Program;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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

/** Private exact-pixel extraction A/B; does not replace the production meter or mutate its history. */
final class ExposureMeterCostGpuVerification {
    private ExposureMeterCostGpuVerification() { }

    static String verify(CosmosRenderer renderer) throws Exception {
        require(GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) == 0,
                "Meter A/B cannot nest GPU elapsed queries");
        Object host = field(field(renderer, "bloom"), "exposureMeter");
        ShaderInstance meter = (ShaderInstance) field(host, "meter");
        ShaderInstance adapt = (ShaderInstance) field(host, "adapt");
        verifyProgram(meter); verifyProgram(adapt);
        Path directory = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence/exposure-meter-pair");
        Files.createDirectories(directory);
        StringBuilder correctness = new StringBuilder("width,height,point_x,point_y,first_step,weighted_log_sum,flux_sum,weight_sum,pixels,ev\n");
        StringBuilder timings = new StringBuilder("first_step,sample,gpu_milliseconds\n");
        String warmupCsv = "batch,pairs,variant0_median_ms,variant1_median_ms,elapsed_ms\n";
        List<Query> queries = new ArrayList<>();
        int checks = 0;
        int[] previousScissorBox = new int[4]; GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, previousScissorBox);
        try (var saved = new FullscreenPass(); var masks = colorState(); var extraction = new ShaderInstance(
                Minecraft.getInstance().getResourceManager(), ResourceLocation.fromNamespaceAndPath(
                        "astraengine_verify", "exposure_extract_pair"), DefaultVertexFormat.POSITION)) {
            for (int[] size : new int[][] {{1, 1}, {17, 1}, {511, 257}, {1919, 1079}}) {
                int width = size[0], height = size[1];
                try (var source = target(width, height); var four = new Reduction(width, height, 4);
                        var two = new Reduction(width, height, 2)) {
                    int[][] points = {{0, 0}, {width - 1, height - 1}, {width / 2, height / 2},
                            {Math.min(width - 1, width / 2 + 1), Math.min(height - 1, height / 2 + 7)}};
                    for (int[] point : points) {
                        fill(source, .001f); GL11.glEnable(GL11.GL_SCISSOR_TEST);
                        GL11.glScissor(point[0], point[1], 1, 1);
                        GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {1_000_000, 1_000_000, 1_000_000, 1});
                        GL11.glDisable(GL11.GL_SCISSOR_TEST);
                        double count = (double) width * height;
                        double mean = .001 + (1_000_000 - .001) / count;
                        var expected = ExposurePolicyOracle.of(new double[] {count - 1, 1},
                                new double[] {.001f, 1_000_000});
                        for (Reduction reduction : new Reduction[] {four, two}) {
                            reduction.render(source, meter, extraction, adapt);
                            float[] actual = read(reduction.levels.getLast());
                            float[] exposure = read(reduction.result);
                            double target = expected.targetEv();
                            correctness.append(String.format(Locale.ROOT, "%d,%d,%d,%d,%d,%.9f,%.9f,%.9f,%.0f,%.9f%n",
                                    width, height, point[0], point[1], reduction.firstStep,
                                    actual[0], actual[1], actual[2], actual[3], exposure[0]));
                            near(actual[0] / actual[2], expected.logSum() / expected.weights(), .0001, "Meter A/B lost weighted log statistic");
                            near(actual[1] / actual[3], mean, Math.max(.00001, mean * .00001), "Meter A/B lost bright-point flux");
                            near(actual[2], expected.weights(), expected.weights() * .00001, "Meter A/B lost subject weights");
                            near(actual[3], count, 0, "Meter A/B omitted or duplicated source pixels");
                            near(exposure[0], target, .0001, "Meter A/B changed exposure target");
                            checks++;
                        }
                    }
                }
            }
            try (var source = target(1920, 1080); var four = new Reduction(1920, 1080, 4);
                    var two = new Reduction(1920, 1080, 2)) {
                fill(source, .18f);
                String warmupStarted = java.time.Instant.now().toString();
                GpuProbePreconditioner.Result precondition = GpuProbePreconditioner.run(
                        () -> four.render(source, meter, extraction, adapt),
                        () -> two.render(source, meter, extraction, adapt));
                warmupCsv = precondition.batchCsv();
                long measuredStart = System.nanoTime();
                for (int iteration = 0; iteration < 24; iteration++) {
                    for (int order = 0; order < 2; order++) {
                        Reduction reduction = Math.floorMod(iteration + order, 2) == 0 ? four : two;
                        int query = GL15.glGenQueries(); queries.add(new Query(query, reduction.firstStep, iteration));
                        GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, query);
                        try { reduction.render(source, meter, extraction, adapt); }
                        finally { GL15.glEndQuery(GL33.GL_TIME_ELAPSED); }
                    }
                }
                long submittedAt = System.nanoTime();
                double[][] values = new double[2][24];
                for (Query query : queries) {
                    double millis = GL33.glGetQueryObjectui64(query.id(), GL15.GL_QUERY_RESULT) / 1_000_000.0;
                    values[query.firstStep() == 4 ? 0 : 1][query.sample()] = millis;
                    timings.append(String.format(Locale.ROOT, "%d,%d,%.6f%n", query.firstStep(), query.sample(), millis));
                }
                long collectedAt = System.nanoTime();
                StringBuilder report = new StringBuilder("GPU exact-pixel meter A/B: " + checks
                        + " bright-point/odd-size cases passed;1920x1080 RGBA32F timing;duration/stability preconditioning,24 alternating pairs. "
                        + "Both use registered4x4 reductions/adaptation after extraction, same6-level count;"
                        + "first4x4 registered versus private2x2. Adaptation initialized=false in both, no host history "
                        + "or timed readback. This isolates private extraction/allocation shapes, not production frame time.\n");
                report.append("Renderer=").append(GL11.glGetString(GL11.GL_RENDERER))
                        .append(" OpenGL=").append(GL11.glGetString(GL11.GL_VERSION)).append('\n');
                report.append("Precondition UTC=").append(warmupStarted).append('\n').append(precondition.summary());
                report.append(String.format(Locale.ROOT, "Measured submission wall=%.3fms;with collection=%.3fms%n",
                        (submittedAt - measuredStart) / 1_000_000.0, (collectedAt - measuredStart) / 1_000_000.0));
                boolean settled = precondition.settled();
                for (int variant = 0; variant < 2; variant++) {
                    var blocks = GpuProbePreconditioner.measuredBlocks(values[variant]);
                    settled &= blocks.stable();
                    report.append("first").append(variant == 0 ? 4 : 2).append(' ').append(blocks.summary()).append('\n');
                    Arrays.sort(values[variant]);
                    report.append(String.format(Locale.ROOT, "first%d median=%.5fms p95=%.5fms%n", variant == 0 ? 4 : 2,
                            (values[variant][11] + values[variant][12]) * .5, values[variant][22]));
                }
                report.append("Timing status=").append(settled ? "SETTLED" : "UNSETTLED")
                        .append(";all measured samples retained;not an in-world FPS result.\n");
                require(GL11.glGetError() == GL11.GL_NO_ERROR, "Meter A/B left a GL error");
                verifyProgram(meter); verifyProgram(adapt);
                Files.writeString(directory.resolve("summary.txt"), report);
                return report.toString();
            }
        } catch (Exception failure) {
            correctness.append("# failure: ").append(failure.getMessage()).append('\n'); throw failure;
        } finally {
            GL11.glScissor(previousScissorBox[0], previousScissorBox[1], previousScissorBox[2], previousScissorBox[3]);
            verifyProgram(meter); verifyProgram(adapt);
            for (Query query : queries) { GL15.glDeleteQueries(query.id()); }
            Files.writeString(directory.resolve("correctness.csv"), correctness);
            Files.writeString(directory.resolve("timings.csv"), timings);
            Files.writeString(directory.resolve("warmup.csv"), warmupCsv);
        }
    }

    private static final class Reduction implements AutoCloseable {
        private final int firstStep;
        private final List<Target> levels = new ArrayList<>();
        private Target result;
        Reduction(int width, int height, int firstStep) throws Exception {
            this.firstStep = firstStep;
            try {
                int factor = firstStep;
                do {
                    width = Math.ceilDiv(width, factor); height = Math.ceilDiv(height, factor);
                    levels.add(target(width, height)); factor = 4;
                } while (width > 1 || height > 1);
                result = target(1, 1);
            } catch (Exception failure) { close(); throw failure; }
        }
        void render(Target source, ShaderInstance meter, ShaderInstance extraction, ShaderInstance adapt) throws Exception {
            Target previous = source;
            for (int i = 0; i < levels.size(); i++) {
                ShaderInstance shader = firstStep == 2 && i == 0 ? extraction : meter;
                Target output = levels.get(i); output.bind(); shader.setSampler("Source", previous.texture());
                shader.safeGetUniform("Extract").set(i == 0 ? 1 : 0);
                shader.safeGetUniform("SourceBlend").set(1f);
                shader.setSampler("Backdrop", previous.texture());
                FullscreenPass.draw(shader); previous = output;
            }
            result.bind(); adapt.setSampler("Meter", previous.texture());
            adapt.setSampler("Previous", previous.texture());
            adapt.safeGetUniform("Initialized").set(0); adapt.safeGetUniform("FrameSeconds").set(0f);
            FullscreenPass.draw(adapt);
        }
        @Override public void close() throws Exception {
            if (result != null) { result.close(); result = null; }
            for (int i = levels.size() - 1; i >= 0; i--) { levels.get(i).close(); }
            levels.clear();
        }
    }

    private static void fill(Target target, float luminance) throws Exception {
        target.bind(); GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[] {luminance, luminance, luminance, 1});
    }
    private static float[] read(Target target) throws Exception {
        int framebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] previous = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { previous[i] = GL11.glGetInteger(parameters[i]); }
        var pixels = MemoryUtil.memAllocFloat(4);
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], i == 0 ? 1 : 0); }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, (int) field(target.raw(), "framebuffer"));
            GL11.glReadPixels(0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, pixels);
            return new float[] {pixels.get(0), pixels.get(1), pixels.get(2), pixels.get(3)};
        } finally {
            MemoryUtil.memFree(pixels); GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
        }
    }
    private static Target target(int width, int height) throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.HdrColorTarget")
                .getDeclaredConstructor(int.class, int.class, int.class);
        constructor.setAccessible(true); var raw = (AutoCloseable) constructor.newInstance(width, height, GL30.GL_RGBA32F);
        var texture = raw.getClass().getDeclaredMethod("texture"); texture.setAccessible(true);
        return new Target(raw, (int) texture.invoke(raw));
    }
    private static AutoCloseable colorState() throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline$ColorState")
                .getDeclaredConstructor(); constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance();
    }
    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void verifyProgram(ShaderInstance shader) {
        require(Program.Type.VERTEX.getPrograms().get(shader.getVertexProgram().getName()) == shader.getVertexProgram()
                && Program.Type.FRAGMENT.getPrograms().get(shader.getFragmentProgram().getName()) == shader.getFragmentProgram(),
                "Meter probe replaced or closed a registered shader");
    }
    private static void near(double actual, double expected, double tolerance, String message) {
        require(Double.isFinite(actual) && Math.abs(actual - expected) <= tolerance,
                message + ": actual=" + actual + " expected=" + expected);
    }
    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalStateException(message); }
    }
    private record Query(int id, int firstStep, int sample) { }
    private record Target(AutoCloseable raw, int texture) implements AutoCloseable {
        void bind() throws Exception {
            var method = raw.getClass().getDeclaredMethod("bind"); method.setAccessible(true); method.invoke(raw);
        }
        @Override public void close() throws Exception { raw.close(); }
    }
}
