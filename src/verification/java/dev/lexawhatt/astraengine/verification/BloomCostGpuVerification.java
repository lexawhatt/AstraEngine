package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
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
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;

/** Isolated paired bloom-stage timings; synthetic source cost is not a full-scene performance claim. */
final class BloomCostGpuVerification {
    private static final int WIDTH = 1920, HEIGHT = 1080, SAMPLES = 24;

    private BloomCostGpuVerification() { }

    static String verify(CosmosRenderer renderer) throws Exception {
        StringBuilder combined = new StringBuilder();
        for (int levels = 4; levels <= 6; levels++) { combined.append(verify(renderer, levels)); }
        Path directory = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence/bloom-stage-cost");
        Files.writeString(directory.resolve("summary.txt"), combined);
        return combined.toString();
    }

    private static String verify(CosmosRenderer renderer, int levels) throws Exception {
        if (GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) != 0) {
            throw new IllegalStateException("Bloom stage probe cannot nest another elapsed-time query");
        }
        Object host = field(renderer, "bloom");
        ShaderInstance tent = (ShaderInstance) field(host, "downsample");
        ShaderInstance coarse = (ShaderInstance) field(host, "coarse");
        ShaderInstance upsample = (ShaderInstance) field(host, "upsample");
        ShaderInstance wing = (ShaderInstance) field(host, "wing");
        ShaderInstance compose = (ShaderInstance) field(host, "composite");
        List<Target> targets = new ArrayList<>();
        List<Query> queries = new ArrayList<>();
        Path directory = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence/bloom-stage-cost")
                .resolve(levels == 4 ? "low" : levels == 5 ? "balanced" : "high");
        Files.createDirectories(directory);
        StringBuilder rows = new StringBuilder("variant\titeration\tstage\tmilliseconds\n");
        String warmupCsv = "batch,pairs,variant0_median_ms,variant1_median_ms,elapsed_ms\n";
        try (var saved = new FullscreenPass(); var masks = colorState();
                var source = shader("bloom_cost_source")) {
            Target scene = allocate(targets, WIDTH, HEIGHT), output = allocate(targets, WIDTH, HEIGHT);
            Target[] down = new Target[levels], up = new Target[levels - 1];
            int width = WIDTH, height = HEIGHT;
            for (int i = 0; i < levels; i++) {
                width = Math.max(1, width / 2); height = Math.max(1, height / 2);
                down[i] = allocate(targets, width, height);
                if (i < levels - 1) { up[i] = allocate(targets, width, height); }
            }
            source.safeGetUniform("FrameSize").set((float) WIDTH, (float) HEIGHT);
            var passes = new Passes(source, tent, coarse, upsample, wing, compose, scene, output, down, up);
            String warmupStarted = java.time.Instant.now().toString();
            GpuProbePreconditioner.Result precondition = GpuProbePreconditioner.run(
                    () -> passes.render(0, -1, queries), () -> passes.render(1, -1, queries));
            warmupCsv = precondition.batchCsv();
            long measuredStart = System.nanoTime();
            for (int iteration = 0; iteration < SAMPLES; iteration++) {
                // Alternate pair order without captures or reads between measured variants.
                for (int order = 0; order < 2; order++) {
                    passes.render(Math.floorMod(iteration + order, 2), iteration, queries);
                }
            }
            long submittedAt = System.nanoTime();
            double[][][] values = new double[2][4][SAMPLES];
            String[] stages = {"synthetic-source", "downsample", "upsample", "compose"};
            for (Query query : queries) {
                double millis = GL33.glGetQueryObjectui64(query.id(), GL15.GL_QUERY_RESULT) / 1_000_000.0;
                int stage = Arrays.asList(stages).indexOf(query.stage());
                values[query.variant()][stage][query.iteration()] = millis;
                rows.append(String.format(Locale.ROOT, "%s\t%d\t%s\t%.6f%n",
                        query.variant() == 0 ? "tent" : "radial", query.iteration(), query.stage(), millis));
            }
            long collectedAt = System.nanoTime();
            // Independent untimed draws retain both images without perturbing a measured pair.
            for (int variant = 0; variant < 2; variant++) {
                passes.render(variant, -1, queries);
                capture(output, directory.resolve(variant == 0 ? "tent-reference.png" : "radial-current.png"));
            }
            output.bind(); compose.safeGetUniform("BloomStrength").set(0f); FullscreenPass.draw(compose);
            capture(output, directory.resolve("bloom-off.png"));
            StringBuilder report = new StringBuilder("GPU bloom paired stage diagnostic:1920x1080 RGBA32F, " + levels + " levels, "
                    + "fixed exposure1, threshold1, strength.65, radius.65;duration/stability preconditioning,24measured alternating pairs. "
                    + "Common early reductions; candidate adds constant-moment final reduction and mirrored radial coarsest reconstruction. Synthetic13px solar disc + lower gray field; no scene, atmosphere, cloud or event cost.\n");
            report.append("Renderer=").append(GL11.glGetString(GL11.GL_RENDERER))
                    .append("; OpenGL=").append(GL11.glGetString(GL11.GL_VERSION)).append('\n');
            report.append("Precondition UTC=").append(warmupStarted).append('\n').append(precondition.summary());
            report.append(String.format(Locale.ROOT, "Measured submission wall=%.3fms;with collection=%.3fms%n",
                    (submittedAt - measuredStart) / 1_000_000.0, (collectedAt - measuredStart) / 1_000_000.0));
            boolean settled = precondition.settled();
            for (int variant = 0; variant < 2; variant++) {
                double[] totals = new double[SAMPLES];
                for (int stage = 0; stage < stages.length; stage++) {
                    for (int sample = 0; sample < SAMPLES; sample++) { totals[sample] += values[variant][stage][sample]; }
                    var blocks = GpuProbePreconditioner.measuredBlocks(values[variant][stage]);
                    settled &= blocks.stable();
                    report.append(variant == 0 ? "tent " : "radial ").append(stages[stage]).append(' ')
                            .append(blocks.summary()).append('\n');
                    double[] sorted = values[variant][stage].clone(); Arrays.sort(sorted);
                    report.append(String.format(Locale.ROOT, "%s %s median=%.4fms p95=%.4fms%n",
                            variant == 0 ? "tent" : "radial", stages[stage],
                            (sorted[SAMPLES / 2 - 1] + sorted[SAMPLES / 2]) / 2,
                            sorted[(int) Math.ceil(SAMPLES * .95) - 1]));
                }
                var totalBlocks = GpuProbePreconditioner.measuredBlocks(totals);
                settled &= totalBlocks.stable();
                report.append(variant == 0 ? "tent stage-sum " : "radial stage-sum ")
                        .append(totalBlocks.summary()).append('\n');
            }
            report.append("Timing status=").append(settled ? "SETTLED" : "UNSETTLED")
                    .append(";all measured samples retained;not an in-world FPS result.\n");
            if (GL11.glGetError() != GL11.GL_NO_ERROR) { throw new IllegalStateException("Bloom cost probe left a GL error"); }
            Files.writeString(directory.resolve("summary.txt"), report);
            return report.toString();
        } finally {
            Files.writeString(directory.resolve("samples.tsv"), rows);
            Files.writeString(directory.resolve("warmup.csv"), warmupCsv);
            for (Query query : queries) { GL15.glDeleteQueries(query.id()); }
            for (int i = targets.size() - 1; i >= 0; i--) { targets.get(i).close(); }
        }
    }

    private record Passes(ShaderInstance source, ShaderInstance tent, ShaderInstance coarse,
                          ShaderInstance upsample, ShaderInstance wing, ShaderInstance compose,
                          Target scene, Target output, Target[] down, Target[] up) {
        void render(int variant, int iteration, List<Query> queries) throws Exception {
            measure(queries, variant, iteration, "synthetic-source", () -> {
                scene.bind(); FullscreenPass.draw(source);
            });
            measure(queries, variant, iteration, "downsample", () -> {
                tent.setSampler("ExposureState", scene.texture());
                tent.safeGetUniform("AutoExposure").set(0);
                tent.safeGetUniform("Exposure").set(1f);
                tent.safeGetUniform("Threshold").set(1f);
                Target previous = scene;
                for (int i = 0; i < down.length; i++) {
                    ShaderInstance reduction = variant == 1 && i == down.length - 1 ? coarse : tent;
                    down[i].bind(); reduction.setSampler("Source", previous.texture());
                    reduction.safeGetUniform("TargetSize").set((float) down[i].width(), (float) down[i].height());
                    reduction.safeGetUniform("Extract").set(i == 0 ? 1 : 0);
                    FullscreenPass.draw(reduction); previous = down[i];
                }
            });
            measure(queries, variant, iteration, "upsample", () -> {
                Target previous = down[down.length - 1];
                for (int i = down.length - 2; i >= 0; i--) {
                    ShaderInstance reconstruction = variant == 1 && i == down.length - 2 ? wing : upsample;
                    up[i].bind(); reconstruction.setSampler("Source", previous.texture());
                    reconstruction.setSampler("DetailColor", down[i].texture());
                    reconstruction.safeGetUniform("SourceTexel").set(1f / previous.width(), 1f / previous.height());
                    reconstruction.safeGetUniform("Scatter").set(.35f + .65f * .55f);
                    reconstruction.safeGetUniform("FramePixelSize").set((float) WIDTH, (float) HEIGHT);
                    FullscreenPass.draw(reconstruction); previous = up[i];
                }
            });
            measure(queries, variant, iteration, "compose", () -> {
                output.bind(); compose.setSampler("SceneColor", scene.texture());
                compose.setSampler("BloomColor", up[0].texture());
                compose.setSampler("ExposureState", scene.texture());
                compose.safeGetUniform("AutoExposure").set(0);
                compose.safeGetUniform("Exposure").set(1f);
                compose.safeGetUniform("Threshold").set(1f);
                compose.safeGetUniform("BloomStrength").set(.65f);
                FullscreenPass.draw(compose);
            });
        }
    }

    private static void measure(List<Query> queries, int variant, int iteration, String stage,
                                Work work) throws Exception {
        if (iteration < 0) { work.run(); return; }
        int query = GL15.glGenQueries();
        queries.add(new Query(query, variant, iteration, stage));
        GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, query);
        try { work.run(); } finally { GL15.glEndQuery(GL33.GL_TIME_ELAPSED); }
    }

    private static void capture(Target target, Path path) throws Exception {
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] values = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { values[i] = GL11.glGetInteger(parameters[i]); }
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], i == 0 ? 1 : 0); }
            RenderSystem.activeTexture(GL13.GL_TEXTURE0); RenderSystem.bindTexture(target.texture());
            try (var image = new NativeImage(target.width(), target.height(), false)) {
                image.downloadTexture(0, false); image.flipY(); image.writeToFile(path);
            }
        } finally {
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], values[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
        }
    }

    private static ShaderInstance shader(String name) throws Exception {
        return new ShaderInstance(Minecraft.getInstance().getResourceManager(),
                ResourceLocation.fromNamespaceAndPath("astraengine_verify", name), DefaultVertexFormat.POSITION);
    }
    private static Target allocate(List<Target> targets, int width, int height) throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.HdrColorTarget")
                .getDeclaredConstructor(int.class, int.class, int.class);
        constructor.setAccessible(true);
        var raw = (AutoCloseable) constructor.newInstance(width, height, GL30.GL_RGBA32F);
        var texture = raw.getClass().getDeclaredMethod("texture"); texture.setAccessible(true);
        Target target = new Target(raw, (int) texture.invoke(raw), width, height); targets.add(target); return target;
    }
    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static AutoCloseable colorState() throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline$ColorState")
                .getDeclaredConstructor(); constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance();
    }
    private record Target(AutoCloseable owner, int texture, int width, int height) implements AutoCloseable {
        void bind() throws Exception {
            var method = owner.getClass().getDeclaredMethod("bind"); method.setAccessible(true); method.invoke(owner);
        }
        @Override public void close() throws Exception { owner.close(); }
    }
    private record Query(int id, int variant, int iteration, String stage) { }
    @FunctionalInterface private interface Work { void run() throws Exception; }
}
