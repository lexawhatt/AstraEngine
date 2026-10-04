package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.shaders.Program;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.environment.EnvironmentProfiles;
import dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.client.render.RenderOptions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
import org.lwjgl.system.MemoryUtil;

/** Full-bright native halo isophotes, separate from integrated-energy and final visual acceptance. */
final class BloomShapeGpuVerification {
    private static final String[] PROGRAMS = {"downsample", "coarse", "upsample", "wing", "composite"};
    private static final double[] ISOPHOTES = {.01, .02, .05, .1, .25, .5};

    private BloomShapeGpuVerification() { }

    static String verify(CosmosRenderer renderer) throws Exception {
        Object host = field(renderer, "bloom");
        verifyHostPrograms(host);
        var options = new RenderOptions(new EnvironmentProfiles());
        options.setExposure(1); options.setAutoExposure(false);
        set(options, "bloom", true); set(options, "bloomStrength", .65f);
        set(options, "bloomThreshold", 1f); set(options, "bloomRadius", .65f);
        Path directory = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence/bloom-shape");
        Files.createDirectories(directory);
        StringBuilder rows = new StringBuilder("quality\twidth\theight\tphase\tpoint_x\tpoint_y\tisophote"
                + "\tminimum_radius\tmaximum_radius\tmean_radius\trelative_span\tlimit\n");
        List<String> failures = new ArrayList<>();
        double worstOuter = 0, worstInner = 0, worstKernel = 0, worstOutside = 0;
        StringBuilder fullFrame = new StringBuilder("case\tkernel_error\toutside_support_max\tmax_x\tmax_y\tsupport_half_width\n");
        int count = 0;
        try (var saved = new FullscreenPass(); var masks = colorState();
                var pipeline = new CelestialBloomPipeline("cosmos"); var source = shader("bloom_shape_source");
                var transfer = shader("bloom_transfer")) {
            for (String name : PROGRAMS) { set(pipeline, name, field(host, name)); }
            for (RenderOptions.Quality quality : RenderOptions.Quality.values()) {
                while (options.quality() != quality) { options.cycleQuality(); }
                int levels = quality == RenderOptions.Quality.LOW ? 4 : quality == RenderOptions.Quality.HIGH ? 6 : 5;
                for (int odd = 0; odd < 2; odd++) {
                    int width = 1920 + odd, height = 1080 + odd;
                    try (var output = target(width, height)) {
                        for (int phase = 0; phase < 3; phase++) {
                            float sourceX = width * .5f + (phase == 1 ? 13.23f : phase == 2 ? .49f : 0f);
                            float sourceY = phase == 2 ? height * .61f + .23f
                                    : height * .5f + (phase == 1 ? 5.49f : 0f);
                            source.safeGetUniform("ProbePoint").set(sourceX, sourceY);
                            invoke(output, "bind");
                            require(pipeline.render(source, options, 1), "Full-scale halo pipeline did not render");
                            float[] pixels = read(output, 0, 0, width, height);
                            // gl_FragCoord refers to pixel centers, while the array coordinates refer to indices.
                            double centerX = sourceX - .5, centerY = sourceY - .5;
                            String name = quality.name().toLowerCase(Locale.ROOT) + "-" + width + "x" + height
                                    + "-phase-" + phase;
                            capture(output, width, height, directory.resolve(name + ".png"));
                            int coarseWidth = width, coarseHeight = height;
                            for (int i = 0; i < levels; i++) { coarseWidth /= 2; coarseHeight /= 2; }
                            // Sum of finite reduction/reconstruction supports is below twelve coarse
                            // pixels per axis. Test the full frame, including the formerly unchecked
                            // left edge: signed negative modulo aliased the source there at width30.
                            double support = 12 * Math.max((double) width / coarseWidth, (double) height / coarseHeight) + 16;
                            double outside = 0; int outsideX = 0, outsideY = 0;
                            for (int y = 0; y < height; y++) {
                                for (int x = 0; x < width; x++) {
                                    if (Math.abs(x - centerX) <= support && Math.abs(y - centerY) <= support) { continue; }
                                    double value = pixels[(y * width + x) * 4];
                                    if (value > outside) { outside = value; outsideX = x; outsideY = y; }
                                }
                            }
                            double kernel = kernelError(pipeline, output, transfer, width, height, sourceX, sourceY);
                            fullFrame.append(String.format(Locale.ROOT, "%s\t%.10f\t%.10f\t%d\t%d\t%.6f%n",
                                    name, kernel, outside, outsideX, outsideY, support));
                            worstKernel = Math.max(worstKernel, kernel); worstOutside = Math.max(worstOutside, outside);
                            if (kernel > .002) { failures.add(name + " full-frame kernel error=" + kernel + " limit=.002"); }
                            if (outside > 1e-6) { failures.add(name + " secondary source outside support=" + outside
                                    + " at=" + outsideX + "," + outsideY); }
                            for (double threshold : ISOPHOTES) {
                                Contour contour = contour(pixels, width, height, centerX, centerY, threshold);
                                double limit = threshold < .5 ? .035 : .07;
                                rows.append(String.format(Locale.ROOT,
                                        "%s\t%d\t%d\t%d\t%.6f\t%.6f\t%.3f\t%.8f\t%.8f\t%.8f\t%.8f\t%.3f%n",
                                        quality, width, height, phase, sourceX, sourceY, threshold,
                                        contour.minimum(), contour.maximum(), contour.mean(), contour.span(), limit));
                                if (threshold < .5) { worstOuter = Math.max(worstOuter, contour.span()); }
                                else { worstInner = Math.max(worstInner, contour.span()); }
                                if (contour.span() > limit) {
                                    failures.add(name + " isophote=" + threshold + " span=" + contour.span()
                                            + " limit=" + limit);
                                }
                            }
                            count++;
                            Files.writeString(directory.resolve("isophotes.tsv"), rows);
                        }
                    }
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Full-scale bloom shape probe left a GL error");
        } finally {
            Files.writeString(directory.resolve("isophotes.tsv"), rows);
            Files.writeString(directory.resolve("failures.txt"), String.join("\n", failures));
            Files.writeString(directory.resolve("full-frame.tsv"), fullFrame);
        }
        verifyHostPrograms(host);
        String report = String.format(Locale.ROOT,
                "GPU bloom shape: %d full-bright13px discs;1920x1080/1921x1081;3 subpixel/coarse-grid phases;"
                + "LOW/BALANCED/HIGH;fixed exposure1,strength.65,radius.65,threshold1. "
                + "64-azimuth display isophotes .01/.02/.05/.1/.25 outer max span=%.8f (limit.035);"
                + ".5 inner max span=%.8f (limit.07);full-frame kernel error=%.8f (limit.002);"
                + "outside-support max=%.8f (limit1e-6). Numeric gates do not replace native visual review.%n",
                count, worstOuter, worstInner, worstKernel, worstOutside);
        Files.writeString(directory.resolve("summary.txt"), report);
        require(failures.isEmpty(), "Full-scale bloom shape failed: " + String.join("; ", failures));
        return report;
    }

    private static double kernelError(Object pipeline, Object output, ShaderInstance transfer,
                                      int width, int height, float sourceX, float sourceY) throws Exception {
        Object scene = field(pipeline, "scene"), blurred = ((Object[]) field(pipeline, "up"))[0];
        int bloomWidth = (int) field(blurred, "width"), bloomHeight = (int) field(blurred, "height");
        float[] blurredPixels = read(blurred, 0, 0, bloomWidth, bloomHeight);
        double spread = 0;
        for (int i = 0; i < blurredPixels.length; i += 4) { spread += blurredPixels[i]; }
        spread *= ((double) width * height) / ((double) bloomWidth * bloomHeight);
        transfer.setSampler("SceneColor", (int) invoke(scene, "texture"));
        transfer.setSampler("BloomColor", (int) invoke(blurred, "texture"));
        transfer.safeGetUniform("Threshold").set(1f); transfer.safeGetUniform("BloomStrength").set(.65f);
        transfer.safeGetUniform("Mode").set(1); invoke(output, "bind"); FullscreenPass.draw(transfer);
        // The source shader is exactly zero outside this16x16 box. Read the actual shared
        // extraction before the display transform, rather than reconstructing clipped HDR.
        float[] source = read(output, (int) sourceX - 8, (int) sourceY - 8, 16, 16);
        double extracted = 0;
        for (int i = 0; i < source.length; i += 4) { extracted += source[i]; }
        require(extracted > 0, "Full-frame halo has no extracted source");
        return Math.abs(spread / extracted - 1);
    }

    private static Contour contour(float[] pixels, int width, int height, double x, double y, double threshold) {
        double maximumRadius = Math.min(Math.min(x, y), Math.min(width - 1 - x, height - 1 - y)) - 2;
        double lowRadius = Double.POSITIVE_INFINITY, highRadius = 0, sum = 0;
        for (int angle = 0; angle < 64; angle++) {
            double radians = angle * Math.PI / 32, dx = Math.cos(radians), dy = Math.sin(radians);
            double low = 0, high = maximumRadius;
            require(sample(pixels, width, x, y) > threshold,
                    "Bloom shape source is below measured isophote " + threshold);
            require(sample(pixels, width, x + high * dx, y + high * dy) < threshold,
                    "Bloom isophote is cropped; threshold=" + threshold + " searchRadius=" + maximumRadius);
            for (int iteration = 0; iteration < 24; iteration++) {
                double radius = (low + high) * .5;
                if (sample(pixels, width, x + radius * dx, y + radius * dy) >= threshold) { low = radius; }
                else { high = radius; }
            }
            double radius = (low + high) * .5;
            lowRadius = Math.min(lowRadius, radius); highRadius = Math.max(highRadius, radius); sum += radius;
        }
        return new Contour(lowRadius, highRadius, sum / 64);
    }

    private static double sample(float[] pixels, int size, double x, double y) {
        int ix = (int) Math.floor(x), iy = (int) Math.floor(y);
        double fx = x - ix, fy = y - iy;
        return ((1 - fx) * pixels[(iy * size + ix) * 4] + fx * pixels[(iy * size + ix + 1) * 4]) * (1 - fy)
                + ((1 - fx) * pixels[((iy + 1) * size + ix) * 4]
                + fx * pixels[((iy + 1) * size + ix + 1) * 4]) * fy;
    }

    private static float[] read(Object target, int x, int y, int width, int height) throws Exception {
        int framebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        var pixels = MemoryUtil.memAllocFloat(width * height * 4);
        try (var pack = new PackState()) {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, (int) field(target, "framebuffer"));
            GL11.glReadPixels(x, y, width, height, GL11.GL_RGBA, GL11.GL_FLOAT, pixels);
            float[] result = new float[width * height * 4]; pixels.get(result);
            for (float value : result) { require(Float.isFinite(value) && value >= 0, "Invalid bloom shape output"); }
            return result;
        } finally {
            MemoryUtil.memFree(pixels); GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
        }
    }

    private static void capture(Object target, int width, int height, Path path) throws Exception {
        try (var pack = new PackState(); var image = new NativeImage(width, height, false)) {
            RenderSystem.activeTexture(GL13.GL_TEXTURE0); RenderSystem.bindTexture((int) invoke(target, "texture"));
            image.downloadTexture(0, false); image.flipY(); image.writeToFile(path);
        }
    }

    private static void verifyHostPrograms(Object pipeline) throws Exception {
        for (String name : PROGRAMS) {
            var shader = (ShaderInstance) field(pipeline, name);
            Program vertex = shader.getVertexProgram(), fragment = shader.getFragmentProgram();
            require(Program.Type.VERTEX.getPrograms().get(vertex.getName()) == vertex
                    && Program.Type.FRAGMENT.getPrograms().get(fragment.getName()) == fragment,
                    "Bloom shape probe closed a registered " + name + " program");
        }
    }

    private static ShaderInstance shader(String name) throws Exception {
        return new ShaderInstance(Minecraft.getInstance().getResourceManager(),
                ResourceLocation.fromNamespaceAndPath("astraengine_verify", name),
                DefaultVertexFormat.POSITION);
    }
    private static AutoCloseable target(int width, int height) throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.HdrColorTarget")
                .getDeclaredConstructor(int.class, int.class, int.class);
        constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance(width, height, GL30.GL_RGBA32F);
    }
    private static AutoCloseable colorState() throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline$ColorState")
                .getDeclaredConstructor(); constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance();
    }
    private static Object invoke(Object owner, String name) throws Exception {
        var method = owner.getClass().getDeclaredMethod(name); method.setAccessible(true); return method.invoke(owner);
    }
    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalStateException(message); }
    }

    private record Contour(double minimum, double maximum, double mean) {
        double span() { return (maximum - minimum) / mean; }
    }

    private static final class PackState implements AutoCloseable {
        private final int buffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        private final int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        private final int[] values = new int[parameters.length];
        PackState() {
            for (int i = 0; i < parameters.length; i++) { values[i] = GL11.glGetInteger(parameters[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], i == 0 ? 1 : 0); }
        }
        @Override public void close() {
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], values[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, buffer);
        }
    }
}
