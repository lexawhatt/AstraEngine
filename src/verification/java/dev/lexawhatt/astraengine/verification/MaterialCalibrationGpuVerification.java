package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.surface.EarthSurfacePalette;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;

/** Actual captured host colors and cloud white, compared to independent double material/source formulas. */
final class MaterialCalibrationGpuVerification {
    private MaterialCalibrationGpuVerification() { }

    static String verify(EarthSurfacePalette palette, Path output) throws Exception {
        RenderSystem.assertOnRenderThread();
        if (palette == null) { throw new IllegalArgumentException("Captured material palette is required"); }
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST, GL11.GL_UNPACK_ALIGNMENT,
                GL11.GL_UNPACK_ROW_LENGTH, GL11.GL_UNPACK_SKIP_ROWS, GL11.GL_UNPACK_SKIP_PIXELS,
                GL12.GL_UNPACK_IMAGE_HEIGHT, GL12.GL_UNPACK_SKIP_IMAGES,
                GL11.GL_UNPACK_SWAP_BYTES, GL11.GL_UNPACK_LSB_FIRST};
        int[] previous = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { previous[i] = GL11.glGetInteger(parameters[i]); }
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int unpack = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int texture = 0, framebuffer = 0;
        double maxError = 0;
        int comparisons = 0;
        StringBuilder csv = new StringBuilder("sample,mode,source,cosine,display,channel,input,actual,expected,error,allowed\n");
        String report = "Probe incomplete";
        Exception failed = null;
        try (var state = new FullscreenPass(1); var masks = colorState(); var stack = MemoryStack.stackPush();
                var shader = MaterialCalibrationShader.probe()) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0); GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            for (int parameter : parameters) {
                GL11.glPixelStorei(parameter,
                        parameter == GL11.GL_PACK_ALIGNMENT || parameter == GL11.GL_UNPACK_ALIGNMENT ? 4 : 0);
            }
            RenderSystem.activeTexture(GL13.GL_TEXTURE0);
            texture = TextureUtil.generateTextureId(); RenderSystem.bindTexture(texture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, 1, 1, 0, GL11.GL_RGBA, GL11.GL_FLOAT, 0L);
            framebuffer = GL30.glGenFramebuffers(); GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, texture, 0);
            require(GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE, "Material probe framebuffer incomplete");
            RenderSystem.viewport(0, 0, 1, 1);
            var pixel = stack.mallocFloat(4);
            var colors = new ArrayList<>(palette.colors());
            colors.add(new SpaceVector(.90, .90, .90)); // Marker selects the actual cloud helper; its linear coefficient is not this display value.
            colors.add(new SpaceVector(.5, .5, .5)); colors.add(new SpaceVector(.8, .08, .02));
            colors.add(new SpaceVector(0, 0, 0)); colors.add(new SpaceVector(1, 1, 1));
            int emissionStart = colors.size();
            colors.add(new SpaceVector(.18, .18, .18));
            colors.add(new SpaceVector(46000, 46000, 46000));
            colors.add(new SpaceVector(8, .1, .03));
            colors.add(new SpaceVector(.02, 3, .2));
            for (int sample = 0; sample < colors.size(); sample++) {
                var color = colors.get(sample);
                float[] c = {(float) color.x(), (float) color.y(), (float) color.z()};
                shader.safeGetUniform("ProbeColor").set(c[0], c[1], c[2]);
                shader.safeGetUniform("ProbeCloudWhite").set(sample == palette.colors().size() ? 1 : 0);
                shader.safeGetUniform("ProbeEmission").set(sample >= emissionStart ? 1 : 0);
                shader.safeGetUniform("ProbeExposure").set(1.0f);
                for (var mode : new MaterialCalibrationShader.Mode[] {MaterialCalibrationShader.Mode.CURRENT_PRODUCTION,
                        MaterialCalibrationShader.Mode.BOUNDED_LINEAR, MaterialCalibrationShader.Mode.LINEAR_PBR_NEUTRAL}) {
                    shader.mode(mode);
                    for (float cosine : new float[] {1, .4f, .02f}) {
                        shader.safeGetUniform("ProbeCosine").set(cosine);
                        float[] unit = new float[3];
                        for (float source : new float[] {0, 1, 2}) {
                            shader.safeGetUniform("ProbeSource").set(source);
                            for (int display = 0; display < 2; display++) {
                                shader.safeGetUniform("ProbeDisplay").set(display);
                                FullscreenPass.draw(shader);
                                GL11.glReadPixels(0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, pixel);
                                double[] reference = new double[3];
                                for (int channel = 0; channel < 3; channel++) {
                                    reference[channel] = sample >= emissionStart ? c[channel] * (double) source
                                            : (sample == palette.colors().size()
                                                    && mode == MaterialCalibrationShader.Mode.CURRENT_PRODUCTION
                                                    ? .95f : reference(c[channel], mode))
                                                    * source * cosine * (1.35 / 1.354)
                                                    * MaterialCalibrationShader.RADIOMETRIC_GAIN;
                                }
                                if (display != 0) { reference = display(reference, mode); }
                                for (int channel = 0; channel < 3; channel++) {
                                    double expected = reference[channel];
                                    double actual = pixel.get(channel), error = Math.abs(actual - expected);
                                    double allowed = Math.max(.00001, Math.abs(expected) * .000003);
                                    csv.append(String.format(Locale.ROOT, "%d,%s,%.8g,%.8g,%d,%d,%.8g,%.12g,%.12g,%.12g,%.12g%n",
                                            sample, mode, (double) source, (double) cosine, display, channel, (double) c[channel], actual, expected, error, allowed));
                                    require(Double.isFinite(actual) && error <= allowed, "Material GPU formula mismatch; partial CSV retained");
                                    if (source == 0) { require(actual == 0, "Material source0 emitted light"); }
                                    if (display == 0 && source == 1) { unit[channel] = (float) actual; }
                                    if (display == 0 && source == 2) {
                                        require(Math.abs(actual - 2 * unit[channel]) <= Math.max(.000002, Math.abs(actual) * .000002),
                                                "Material response does not scale linearly with source");
                                    }
                                    maxError = Math.max(maxError, error); comparisons++;
                                }
                            }
                        }
                    }
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Material calibration probe left a GL error");
            report = "Material GPU comparisons=" + comparisons + " maxAbsoluteError=" + maxError
                    + " gain=1 source0/2x/neutral/color/cloudWhite/sharedEmission/PBRNeutral=PASS; bounded-linear changes point display intentionally\n";
        } catch (Exception exception) { failed = exception; throw exception; }
        finally {
            if (framebuffer != 0) { GL30.glDeleteFramebuffers(framebuffer); }
            if (texture != 0) { TextureUtil.releaseTextureId(texture); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack); GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpack);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
            try {
                Files.createDirectories(output);
                Files.writeString(output.resolve("material-calibration-gpu.csv"), csv);
                Files.writeString(output.resolve("material-calibration-gpu-result.txt"), (failed == null ? "PASS\n" : "FAIL " + failed + "\n") + report);
            } catch (IOException writeFailure) { if (failed != null) { failed.addSuppressed(writeFailure); } else { throw writeFailure; } }
        }
        return report;
    }

    private static double reference(float display, MaterialCalibrationShader.Mode mode) {
        double value = Math.pow(Math.clamp(display, 0, 1), 2.2);
        return mode == MaterialCalibrationShader.Mode.CURRENT_PRODUCTION ? Math.min(.90f, value) : value;
    }
    private static double[] display(double[] input, MaterialCalibrationShader.Mode mode) {
        double[] value = input.clone();
        if (mode == MaterialCalibrationShader.Mode.LINEAR_PBR_NEUTRAL) {
            double minimum = Math.min(value[0], Math.min(value[1], value[2]));
            double offset = minimum < .08 ? minimum - 6.25 * minimum * minimum : .04;
            for (int i = 0; i < 3; i++) { value[i] -= offset; }
            double peak = Math.max(value[0], Math.max(value[1], value[2]));
            if (peak >= .76) {
                double compressed = 1 - .24 * .24 / (peak - .52);
                double neutralWeight = 1 - 1 / (1 + .15 * (peak - compressed));
                for (int i = 0; i < 3; i++) {
                    value[i] = value[i] * compressed / peak * (1 - neutralWeight) + compressed * neutralWeight;
                }
            }
        } else {
            for (int i = 0; i < 3; i++) { value[i] /= 1 + value[i]; }
        }
        for (int i = 0; i < 3; i++) { value[i] = Math.pow(Math.clamp(value[i], 0, 1), 1 / 2.2); }
        return value;
    }

    private static AutoCloseable colorState() throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline$ColorState").getDeclaredConstructor();
        constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance();
    }
    private static void require(boolean valid, String message) { if (!valid) { throw new IllegalStateException(message); } }
}
