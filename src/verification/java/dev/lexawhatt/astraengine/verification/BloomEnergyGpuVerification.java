package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.shaders.Program;
import dev.lexawhatt.astraengine.client.environment.EnvironmentProfiles;
import dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.client.render.RenderOptions;
import java.lang.reflect.Field;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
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

/** Actual production pyramid and shared transfer on isolated impulses; no world, clock or user-option mutation. */
final class BloomEnergyGpuVerification {
    private BloomEnergyGpuVerification() { }

    static String verify(CosmosRenderer renderer) throws Exception {
        var host = field(renderer, "bloom");
        verifyHostPrograms(host);
        var options = new RenderOptions(new EnvironmentProfiles());
        set(options, "bloomStrength", 4f); // The maximum supported transfer fraction is the strongest conservation test.
        double worstCenter = 0, worstEdge = 0, worstTransfer = 0, worstDisplay = 0;
        double worstCentroid = 0, worstRadialSpan = 0;
        int count = 0;
        Path directory = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence/bloom-energy");
        Files.createDirectories(directory);
        StringBuilder rows = new StringBuilder("quality\tsize\tphase\tchannel\tkernel_error\ttransfer_error\n");
        try (var state = new FullscreenPass(); var masks = colorState();
                var pipeline = new CelestialBloomPipeline("cosmos");
                var sourceShader = shader("bloom_impulse"); var transfer = shader("bloom_transfer")) {
            for (String name : new String[] {"downsample", "coarse", "upsample", "wing", "composite"}) {
                set(pipeline, name, field(host, name));
            }
            for (RenderOptions.Quality quality : RenderOptions.Quality.values()) {
                while (options.quality() != quality) { options.cycleQuality(); }
                for (int size : new int[] {512, 513}) {
                    try (var output = target(size); var raw = target(size)) {
                        for (int phase = 0; phase < 3; phase++) {
                            int x = phase == 2 ? 1 : size / 2 + (phase == 1 ? 13 : 0);
                            int y = phase == 2 ? 1 : size / 2 + (phase == 1 ? 5 : 0);
                            // A near-threshold pixel exposed the old interpolate-then-extract loss.
                            float peak = phase == 2 ? 46_017f : 1.5f;
                            sourceShader.safeGetUniform("ProbePoint").set((float) x, (float) y);
                            sourceShader.safeGetUniform("ProbeColor").set(peak, peak * .4f, peak * .1f, 1f);
                            invoke(output, "bind");
                            require(pipeline.render(sourceShader, options, 1), "Impulse production pipeline did not render");
                            float[] actualDisplay = read(output, size);
                            capture(output, size, directory.resolve(quality.name().toLowerCase(Locale.ROOT)
                                    + "-" + size + "-phase-" + phase + ".png"));
                            var scene = field(pipeline, "scene");
                            var blurred = ((Object[]) field(pipeline, "up"))[0];
                            transfer.setSampler("SceneColor", texture(scene));
                            transfer.setSampler("BloomColor", texture(blurred));
                            transfer.safeGetUniform("Threshold").set(1f);
                            transfer.safeGetUniform("BloomStrength").set(4f);
                            double[] sceneSum = sum(read(scene, size));
                            transfer.safeGetUniform("Mode").set(1);
                            invoke(raw, "bind"); FullscreenPass.draw(transfer);
                            double[] extracted = sum(read(raw, size));
                            transfer.safeGetUniform("Mode").set(2);
                            invoke(raw, "bind"); FullscreenPass.draw(transfer);
                            float[] spreadPixels = read(raw, size);
                            double[] spread = sum(spreadPixels);
                            if (phase != 2) {
                                double centroid = centroidError(spreadPixels, size, x, y, spread[0]);
                                worstCentroid = Math.max(worstCentroid, centroid);
                                require(centroid < .05, "Bloom source moved under pyramid reduction "
                                        + quality + " size=" + size + " phase=" + phase + " pixels=" + centroid);
                                int levels = quality == RenderOptions.Quality.LOW ? 4
                                        : quality == RenderOptions.Quality.HIGH ? 6 : 5;
                                for (int radius : new int[] {1 << (levels - 1), 1 << levels}) {
                                    double span = radialSpan(spreadPixels, size, x, y, radius);
                                    worstRadialSpan = Math.max(worstRadialSpan, span);
                                    require(span < .25, "Bloom impulse has a square or displaced halo "
                                            + quality + " size=" + size + " phase=" + phase
                                            + " radius=" + radius + " relativeSpan=" + span);
                                }
                            }
                            transfer.safeGetUniform("Mode").set(0);
                            invoke(raw, "bind"); FullscreenPass.draw(transfer);
                            float[] transferred = read(raw, size);
                            double[] transferredSum = sum(transferred);
                            for (int channel = 0; channel < 3; channel++) {
                                require(extracted[channel] > 0, "Near-threshold impulse lost all extracted energy");
                                double kernelError = Math.abs(spread[channel] / extracted[channel] - 1);
                                double totalError = Math.abs(transferredSum[channel] / sceneSum[channel] - 1);
                                rows.append(String.format(Locale.ROOT, "%s\t%d\t%d\t%d\t%.10f\t%.10f%n",
                                        quality, size, phase, channel, kernelError, totalError));
                                if (phase == 2) { worstEdge = Math.max(worstEdge, kernelError); }
                                else { worstCenter = Math.max(worstCenter, kernelError); }
                                worstTransfer = Math.max(worstTransfer, totalError);
                                require(kernelError < (phase == 2 ? .07 : .002), "Bloom integrated kernel changed with size/phase "
                                        + quality + " size=" + size + " phase=" + phase + " channel=" + channel
                                        + " relativeError=" + kernelError);
                                require(totalError < (phase == 2 ? .003 : .0001), "Bloom transfer added or discarded energy "
                                        + quality + " size=" + size + " phase=" + phase + " relativeError=" + totalError);
                            }
                            for (int i = 0; i < transferred.length; i += 4) {
                                for (int channel = 0; channel < 3; channel++) {
                                    float radiance = transferred[i + channel];
                                    require(Float.isFinite(radiance) && radiance >= 0, "Bloom transfer produced invalid radiance");
                                    double expected = Math.pow(radiance / (1.0 + radiance), 1 / 2.2);
                                    double error = Math.abs(actualDisplay[i + channel] - expected);
                                    worstDisplay = Math.max(worstDisplay, error);
                                    require(error < 3e-5, "Production bloom composition diverged from shared linear transfer");
                                }
                            }
                            count++;
                        }
                        // Alpha exclusion and disabled bloom both retain the original source exactly.
                        sourceShader.safeGetUniform("ProbePoint").set((float) (size / 2), (float) (size / 2));
                        sourceShader.safeGetUniform("ProbeColor").set(1.5f, .6f, .15f, 0f);
                        invoke(output, "bind");
                        require(pipeline.render(sourceShader, options, 1), "Excluded impulse did not render");
                        float[] excluded = read(output, size);
                        set(options, "bloom", false);
                        invoke(output, "bind");
                        require(pipeline.render(sourceShader, options, 1), "Disabled bloom did not render");
                        float[] disabled = read(output, size);
                        set(options, "bloom", true);
                        for (int i = 0; i < excluded.length; i++) {
                            require(Float.floatToIntBits(excluded[i]) == Float.floatToIntBits(disabled[i]),
                                    "Zero bloom eligibility differs from bloom disabled");
                        }
                    }
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Bloom energy probe left a GL error");
        } catch (Exception failure) {
            rows.append("# failure: ").append(failure.getMessage()).append('\n');
            throw failure;
        } finally {
            Files.writeString(directory.resolve("impulses.tsv"), rows);
        }
        verifyHostPrograms(host);
        return String.format(Locale.ROOT,
                "GPU bloom transfer: %d impulses; 512/513px LOW/BALANCED/HIGH; max kernel center=%.8f edge=%.8f "
                + "total transfer=%.8f display=%.8f centroid=%.6fpx radial span=%.6f; "
                + "exclusion/off bit-exact. Boundary clamp is bounded, not globally conservative.%n",
                count, worstCenter, worstEdge, worstTransfer, worstDisplay, worstCentroid, worstRadialSpan);
    }

    private static double centroidError(float[] pixels, int size, int sourceX, int sourceY, double energy) {
        double xMoment = 0, yMoment = 0;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                double value = pixels[(y * size + x) * 4];
                xMoment += x * value; yMoment += y * value;
            }
        }
        return Math.hypot(xMoment / energy - sourceX, yMoment / energy - sourceY);
    }

    private static double radialSpan(float[] pixels, int size, int centerX, int centerY, int radius) {
        double low = Double.POSITIVE_INFINITY, high = 0, sum = 0;
        for (int i = 0; i < 32; i++) {
            double angle = i * Math.PI / 16;
            double x = centerX + radius * Math.cos(angle), y = centerY + radius * Math.sin(angle);
            int ix = (int) Math.floor(x), iy = (int) Math.floor(y);
            double fx = x - ix, fy = y - iy;
            double value = ((1 - fx) * pixels[(iy * size + ix) * 4]
                    + fx * pixels[(iy * size + ix + 1) * 4]) * (1 - fy)
                    + ((1 - fx) * pixels[((iy + 1) * size + ix) * 4]
                    + fx * pixels[((iy + 1) * size + ix + 1) * 4]) * fy;
            low = Math.min(low, value); high = Math.max(high, value); sum += value;
        }
        require(sum > 0, "Bloom radial acceptance ring has no energy");
        return (high - low) / (sum / 32);
    }

    private static void verifyHostPrograms(Object pipeline) throws Exception {
        for (String name : new String[] {"downsample", "coarse", "upsample", "wing", "composite"}) {
            var shader = (ShaderInstance) field(pipeline, name);
            Program vertex = shader.getVertexProgram(), fragment = shader.getFragmentProgram();
            require(Program.Type.VERTEX.getPrograms().get(vertex.getName()) == vertex
                    && Program.Type.FRAGMENT.getPrograms().get(fragment.getName()) == fragment,
                    "Owned bloom probe closed or replaced a registered " + name + " program");
        }
    }

    private static ShaderInstance shader(String name) throws Exception {
        return new ShaderInstance(Minecraft.getInstance().getResourceManager(),
                ResourceLocation.fromNamespaceAndPath("astraengine_verify", name), DefaultVertexFormat.POSITION);
    }

    private static double[] sum(float[] pixels) {
        double[] result = new double[3];
        for (int i = 0; i < pixels.length; i += 4) {
            for (int c = 0; c < 3; c++) {
                require(Float.isFinite(pixels[i + c]) && pixels[i + c] >= 0, "Non-finite/negative bloom probe input");
                result[c] += pixels[i + c];
            }
        }
        return result;
    }

    private static float[] read(Object target, int size) throws Exception {
        int previousFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] previous = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { previous[i] = GL11.glGetInteger(parameters[i]); }
        FloatBuffer pixels = MemoryUtil.memAllocFloat(size * size * 4);
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], i == 0 ? 1 : 0); }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, (int) field(target, "framebuffer"));
            GL11.glReadPixels(0, 0, size, size, GL11.GL_RGBA, GL11.GL_FLOAT, pixels);
            float[] result = new float[size * size * 4]; pixels.get(result); return result;
        } finally {
            MemoryUtil.memFree(pixels);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousFramebuffer);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
        }
    }

    private static void capture(Object target, int size, Path path) throws Exception {
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] previous = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { previous[i] = GL11.glGetInteger(parameters[i]); }
        try (var image = new NativeImage(size, size, false)) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], i == 0 ? 1 : 0); }
            RenderSystem.activeTexture(GL13.GL_TEXTURE0); RenderSystem.bindTexture(texture(target));
            image.downloadTexture(0, false); image.flipY(); image.writeToFile(path);
        } finally {
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
        }
    }

    private static AutoCloseable target(int size) throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.HdrColorTarget")
                .getDeclaredConstructor(int.class, int.class, int.class);
        constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance(size, size, GL30.GL_RGBA32F);
    }
    private static AutoCloseable colorState() throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline$ColorState")
                .getDeclaredConstructor(); constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance();
    }
    private static int texture(Object target) throws Exception { return (int) invoke(target, "texture"); }
    private static Object invoke(Object owner, String name) throws Exception {
        var method = owner.getClass().getDeclaredMethod(name); method.setAccessible(true); return method.invoke(owner);
    }
    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalStateException(message); }
    }
}
