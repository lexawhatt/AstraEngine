package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.surface.EarthSurfacePalette;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.io.IOException;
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

/** Actual production point-water GLSL versus independent dielectric/energy and source contracts. */
final class EarthSurfaceGpuVerification {
    private static final double VARIANCE = .04;
    private static final int WIDTH = 512;
    private static final int HEIGHT = 128;
    // Independent256x1024 half-vector quadrature with erf-Smith, retained Python reference.
    private static final double[] ANGLES = {0, 30, 60, 80, 89, 89.9};
    private static final double[] ENERGY = {.021146036194458286, .022985854530382772,
            .061100066500172086, .1998529553143258, .3556464117140795, .3744222836551071};

    private EarthSurfaceGpuVerification() { }

    static String verify() throws Exception {
        RenderSystem.assertOnRenderThread();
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
        int source = 0, target = 0, framebuffer = 0;
        FloatBuffer samples = MemoryUtil.memAllocFloat(WIDTH * HEIGHT * 4);
        FloatBuffer result = MemoryUtil.memAllocFloat(WIDTH * HEIGHT * 4);
        String report = "Numerical surface probe did not reach its success report.";
        Exception failed = null;
        var checks = new StringBuilder("category,case,actual,expected,tolerance\n");
        var raw = new StringBuilder("incomingDegrees,outgoingDegrees,azimuthDegrees,case,viewX,viewY,viewZ,lightX,lightY,lightZ,pointBrdf,fresnel,smithRatioView,pointTimesNoL,independentReference\n");
        try (var saved = new FullscreenPass(1); var color = colorState();
                var shader = new ShaderInstance(Minecraft.getInstance().getResourceManager(),
                        ResourceLocation.fromNamespaceAndPath("astraengine_verify", "earth_surface_probe"),
                        DefaultVertexFormat.POSITION)) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0); GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            for (int parameter : parameters) {
                GL11.glPixelStorei(parameter,
                        parameter == GL11.GL_PACK_ALIGNMENT || parameter == GL11.GL_UNPACK_ALIGNMENT ? 4 : 0);
            }
            RenderSystem.activeTexture(GL13.GL_TEXTURE0);
            source = texture();
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, 1, 1, 0,
                    GL11.GL_RGBA, GL11.GL_FLOAT, 0L);
            target = texture();
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, WIDTH, HEIGHT, 0,
                    GL11.GL_RGBA, GL11.GL_FLOAT, 0L);
            framebuffer = GL30.glGenFramebuffers(); GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, target, 0);
            require(GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE,
                    "Surface material probe target is incomplete");
            shader.setSampler("ProbeSamples", source);
            vector(shader, "ProbeNormal", new SpaceVector(0, 0, 1));
            double maximumPointError = pointCases(shader, result, raw);
            double maximumEnergyError = energyCases(shader, source, samples, result, checks);
            double maximumTiltError = tiltCases(shader, source, samples, result, checks);
            sourceCases(shader, result, checks);
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Surface numerical probe left a GL error");
            report = String.format(Locale.ROOT,
                    "GPU Earth point-water: independent dielectric/Smith coefficient max relative=%.8f; "
                            + "six actual hemisphere energies finite<=1, max reference difference=%.8f; "
                            + "isotropic sky projection max difference=%.8f; canonical palette/water0/source0/2x PASS. "
                            + "Point-source model only: no finite-Sun/grazing area-source accuracy claim.%n",
                    maximumPointError, maximumEnergyError, maximumTiltError);
        } catch (Exception exception) {
            failed = exception;
            throw exception;
        } finally {
            if (framebuffer != 0) { GL30.glDeleteFramebuffers(framebuffer); }
            if (source != 0) { TextureUtil.releaseTextureId(source); }
            if (target != 0) { TextureUtil.releaseTextureId(target); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack); GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpack);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
            MemoryUtil.memFree(samples); MemoryUtil.memFree(result);
            try {
                var evidence = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence");
                Files.createDirectories(evidence);
                Files.writeString(evidence.resolve("earth-surface-gpu-cases.csv"), raw);
                Files.writeString(evidence.resolve("earth-surface-gpu-checks.csv"), checks);
                Files.writeString(evidence.resolve("earth-surface-gpu-result.txt"),
                        failed == null ? "PASS\n" + report : "FAIL\n" + failed + "\n" + report);
            } catch (IOException writeFailure) {
                if (failed != null) { failed.addSuppressed(writeFailure); }
                else { throw writeFailure; }
            }
        }
        return report;
    }

    private static double pointCases(ShaderInstance shader, FloatBuffer result, StringBuilder raw) {
        double maximum = 0;
        RenderSystem.viewport(0, 0, 1, 1); shader.safeGetUniform("ProbeMode").set(0);
        for (double incoming : ANGLES) {
            SpaceVector light = direction(incoming, 0);
            vector(shader, "ProbeLight", light);
            for (double outgoing : ANGLES) {
                for (double azimuth : new double[] {0, 45, 90, 180}) {
                    SpaceVector view = direction(outgoing, azimuth);
                    vector(shader, "ProbeView", view); draw(shader, result, 1, 1);
                    double expected = exactBrdf(view, light), actual = result.get(0);
                    recordPoint(raw, incoming, outgoing, azimuth, "original", view, light, result, expected);
                    require(Double.isFinite(actual) && actual >= 0, "Point-water BRDF is non-finite or negative");
                    double difference = Math.abs(actual - expected);
                    // Two independent Smith fits, each <.35%, plus float input/shader roundoff.
                    require(difference <= Math.max(.000002, Math.abs(expected) * .0072),
                            "Point-water coefficient differs from independent dielectric/erf-Smith reference");
                    maximum = Math.max(maximum, difference / Math.max(.00001, expected));
                    vector(shader, "ProbeView", light); vector(shader, "ProbeLight", view);
                    draw(shader, result, 1, 1);
                    recordPoint(raw, incoming, outgoing, azimuth, "swapped", light, view, result, expected);
                    require(Math.abs(result.get(0) - actual) <= Math.max(.000002, Math.abs(actual) * .00002),
                            String.format(Locale.ROOT,
                                    "Point-water reciprocity failed incoming=%.9g outgoing=%.9g azimuth=%.9g original=%.9g swapped=%.9g absolute=%.9g limit=%.9g",
                                    incoming, outgoing, azimuth, actual, (double) result.get(0),
                                    Math.abs(result.get(0) - actual), Math.max(.000002, Math.abs(actual) * .00002)));
                    vector(shader, "ProbeNormal", new SpaceVector(0, 1, 0));
                    vector(shader, "ProbeView", new SpaceVector(view.x(), view.z(), -view.y()));
                    vector(shader, "ProbeLight", new SpaceVector(light.x(), light.z(), -light.y()));
                    draw(shader, result, 1, 1);
                    recordPoint(raw, incoming, outgoing, azimuth, "rotated",
                            new SpaceVector(view.x(), view.z(), -view.y()),
                            new SpaceVector(light.x(), light.z(), -light.y()), result, expected);
                    require(Math.abs(result.get(0) - actual) <= Math.max(.000002, Math.abs(actual) * .00002),
                            "Point-water response changed under a common rigid frame rotation");
                    vector(shader, "ProbeNormal", new SpaceVector(0, 0, 1));
                    vector(shader, "ProbeLight", light);
                }
            }
        }
        vector(shader, "ProbeView", new SpaceVector(0, 0, 1));
        for (SpaceVector light : new SpaceVector[] {new SpaceVector(0, 0, -1), new SpaceVector(1, 0, 0)}) {
            vector(shader, "ProbeLight", light); draw(shader, result, 1, 1);
            require(result.get(0) == 0, "A point source at/below the water plane produced a specular BRDF");
        }
        return maximum;
    }

    private static void recordPoint(StringBuilder raw, double incoming, double outgoing, double azimuth,
                                    String kind, SpaceVector view, SpaceVector light, FloatBuffer result, double expected) {
        raw.append(String.format(Locale.ROOT,
                "%.9g,%.9g,%.9g,%s,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.12g%n",
                incoming, outgoing, azimuth, kind, (double) (float) view.x(), (double) (float) view.y(),
                (double) (float) view.z(), (double) (float) light.x(), (double) (float) light.y(),
                (double) (float) light.z(), (double) result.get(0), (double) result.get(1),
                (double) result.get(2), (double) result.get(3), expected));
    }

    private static double energyCases(ShaderInstance shader, int source, FloatBuffer samples, FloatBuffer result, StringBuilder checks) {
        double[][] rule = gauss(HEIGHT); double maximum = 0;
        shader.safeGetUniform("ProbeMode").set(2); RenderSystem.viewport(0, 0, WIDTH, HEIGHT);
        for (int angle = 0; angle < ANGLES.length; angle++) {
            SpaceVector light = direction(ANGLES[angle], 0); vector(shader, "ProbeLight", light); samples.clear();
            for (int row = 0; row < HEIGHT; row++) {
                double cosine = 1 / Math.sqrt(1 - VARIANCE * Math.log1p(-rule[0][row]));
                double sine = Math.sqrt(1 - cosine * cosine);
                double distribution = Math.exp((cosine * cosine - 1) / (VARIANCE * cosine * cosine))
                        / (Math.PI * VARIANCE * Math.pow(cosine, 4));
                for (int column = 0; column < WIDTH; column++) {
                    double azimuth = (column + .5) * 2 * Math.PI / WIDTH;
                    SpaceVector half = new SpaceVector(sine * Math.cos(azimuth), sine * Math.sin(azimuth), cosine);
                    double lh = light.dot(half);
                    SpaceVector view = half.multiply(2 * lh).subtract(light);
                    // Change of variables from projected Beckmann normals to outgoing solid angle.
                    double weight = lh > 0 && view.z() > 0
                            ? 4 * lh / (distribution * cosine) * rule[1][row] / WIDTH : 0;
                    samples.put((float) view.x()).put((float) view.y()).put((float) view.z()).put((float) weight);
                }
            }
            upload(source, samples); draw(shader, result, WIDTH, HEIGHT);
            double energy = sumRed(result);
            checks.append(String.format(Locale.ROOT, "energy,%.9g,%.12g,%.12g,%.12g%n",
                    ANGLES[angle], energy, ENERGY[angle], Math.max(.00002, ENERGY[angle] * .0075)));
            require(Double.isFinite(energy) && energy >= 0 && energy <= 1,
                    "Actual GPU single-scattering water reflects more energy than it receives");
            maximum = Math.max(maximum, Math.abs(energy - ENERGY[angle]));
            require(Math.abs(energy - ENERGY[angle]) < Math.max(.00002, ENERGY[angle] * .0075),
                    "Actual GPU water energy differs from converged independent half-vector integral");
        }
        return maximum;
    }

    private static double tiltCases(ShaderInstance shader, int source, FloatBuffer samples, FloatBuffer result, StringBuilder checks) {
        double[][] rule = gauss(HEIGHT); samples.clear();
        for (int row = 0; row < HEIGHT; row++) {
            double cosine = rule[0][row], sine = Math.sqrt(1 - cosine * cosine);
            for (int column = 0; column < WIDTH; column++) {
                double azimuth = (column + .5) * 2 * Math.PI / WIDTH;
                samples.put((float) (sine * Math.cos(azimuth))).put((float) (sine * Math.sin(azimuth)))
                        .put((float) cosine).put((float) (2 * Math.PI * rule[1][row] / WIDTH));
            }
        }
        upload(source, samples); shader.safeGetUniform("ProbeMode").set(3); double maximum = 0;
        for (double cosine : new double[] {-1, 0, .25, .5, .75, 1}) {
            vector(shader, "ProbeNormal", new SpaceVector(Math.sqrt(1 - cosine * cosine), 0, cosine));
            draw(shader, result, WIDTH, HEIGHT);
            double expected = .5 * (1 + cosine), error = Math.abs(sumRed(result) / Math.PI - expected);
            maximum = Math.max(maximum, error);
            checks.append(String.format(Locale.ROOT, "skyProjection,%.9g,%.12g,%.12g,%.12g%n",
                    cosine, sumRed(result) / Math.PI, expected, .00002));
            require(error < .00002 && Math.abs(result.get(1) - expected) < .000002,
                    "Sky tilt did not match independent projected-hemisphere integration");
        }
        return maximum;
    }

    private static void sourceCases(ShaderInstance shader, FloatBuffer result, StringBuilder checks) {
        RenderSystem.viewport(0, 0, 1, 1); shader.safeGetUniform("ProbeMode").set(4);
        vector(shader, "ProbeNormal", new SpaceVector(0, 0, 1)); vector(shader, "ProbeView", new SpaceVector(0, 0, 1));
        vector(shader, "ProbeLight", new SpaceVector(0, 0, 1));
        vector(shader, "ProbeSunTransmission", new SpaceVector(.9, .77, .63));
        vector(shader, "ProbeSkyIrradiance", new SpaceVector(.05, .08, .12));
        for (SpaceVector color : EarthSurfacePalette.DEFAULT.colors()) {
            vector(shader, "ProbeAlbedo", color);
            for (float water : new float[] {0, .5f, 1}) {
                shader.safeGetUniform("ProbeWater").set(water);
                shader.safeGetUniform("ProbeSource").set(1.0f); draw(shader, result, 1, 1);
                float[] original = {result.get(0), result.get(1), result.get(2)};
                double[] palette = {(float) color.x(), (float) color.y(), (float) color.z()};
                double[] direct = {.9f, .77f, .63f}, sky = {.05f, .08f, .12f};
                double incident = Math.PI * (1.35 / 1.354), fresnel = Math.pow((1.34 - 1) / (1.34 + 1), 2);
                for (int channel = 0; channel < 3; channel++) {
                    double linear = Math.pow(Math.clamp(palette[channel], 0, 1), 2.2);
                    double response = Math.min(.90f, linear);
                    double expected = response * (incident / Math.PI) * (direct[channel] + sky[channel])
                            + direct[channel] * incident * water * fresnel / (4 * Math.PI * VARIANCE);
                    checks.append(String.format(Locale.ROOT, "material,%d-water%.1f,%.12g,%.12g,%.12g%n",
                            channel, water, (double) original[channel], expected, .00015));
                    require(Math.abs(original[channel] - expected) < .00015,
                            "Canonical material or liquid coverage changed the independent unit-source response");
                }
                for (float source : new float[] {0, 2}) {
                    shader.safeGetUniform("ProbeSource").set(source); draw(shader, result, 1, 1);
                    for (int channel = 0; channel < 3; channel++) {
                        require(Float.isFinite(result.get(channel)) && Math.abs(result.get(channel) - source * original[channel]) < .00001,
                                "Earth surface source did not remain zero/linear with the canonical palette");
                    }
                }
            }
        }
    }

    private static double exactBrdf(SpaceVector view, SpaceVector light) {
        SpaceVector half = view.add(light).normalized(); double cosine = Math.clamp(view.dot(half), 0, 1);
        double eta = 1.34, transmitted = Math.sqrt(1 - (1 - cosine * cosine) / (eta * eta));
        double rs = (cosine - eta * transmitted) / (cosine + eta * transmitted);
        double rp = (eta * cosine - transmitted) / (eta * cosine + transmitted);
        double h = half.z() * half.z();
        double distribution = Math.exp((h - 1) / (VARIANCE * h)) / (Math.PI * VARIANCE * h * h);
        return .5 * (rs * rs + rp * rp) * distribution * exactSmith(view.z()) * exactSmith(light.z())
                / (4 * view.z() * light.z());
    }

    private static double exactSmith(double cosine) {
        double a = cosine / Math.sqrt(VARIANCE * (1 - cosine * cosine));
        if (!Double.isFinite(a) || a > 6) { return 1; }
        double t = 1 / (1 + .3275911 * a);
        // Abramowitz-Stegun erf approximation, absolute error<1.5e-7; independent of the GPU G1 fit.
        double erf = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - .284496736) * t
                + .254829592) * t * Math.exp(-a * a);
        return 2 / (1 + erf + Math.exp(-a * a) / (a * Math.sqrt(Math.PI)));
    }

    private static double[][] gauss(int count) {
        double[][] result = new double[2][count];
        for (int index = 0; index < count; index++) {
            double root = Math.cos(Math.PI * (index + .75) / (count + .5)), derivative = 0;
            for (int iteration = 0; iteration < 16; iteration++) {
                double first = 1, second = 0;
                for (int order = 1; order <= count; order++) {
                    double previous = second; second = first;
                    first = ((2 * order - 1) * root * second - (order - 1) * previous) / order;
                }
                derivative = count * (root * first - second) / (root * root - 1);
                double next = root - first / derivative;
                if (Math.abs(next - root) < 1e-14) { root = next; break; }
                root = next;
            }
            result[0][index] = (root + 1) * .5;
            result[1][index] = 1 / ((1 - root * root) * derivative * derivative);
        }
        return result;
    }

    private static SpaceVector direction(double angle, double azimuth) {
        double theta = Math.toRadians(angle), phi = Math.toRadians(azimuth);
        // The reference uses precisely the uploaded float direction, then normalizes as the GLSL does.
        return new SpaceVector((float) (Math.sin(theta) * Math.cos(phi)), (float) (Math.sin(theta) * Math.sin(phi)),
                (float) Math.cos(theta)).normalized();
    }

    private static void vector(ShaderInstance shader, String name, SpaceVector vector) {
        shader.safeGetUniform(name).set((float) vector.x(), (float) vector.y(), (float) vector.z());
    }
    private static int texture() {
        int value = TextureUtil.generateTextureId(); RenderSystem.bindTexture(value);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        return value;
    }
    private static void upload(int texture, FloatBuffer samples) {
        samples.flip(); RenderSystem.activeTexture(GL13.GL_TEXTURE0); RenderSystem.bindTexture(texture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, WIDTH, HEIGHT, 0,
                GL11.GL_RGBA, GL11.GL_FLOAT, samples);
    }
    private static void draw(ShaderInstance shader, FloatBuffer output, int width, int height) {
        FullscreenPass.draw(shader); output.clear();
        GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_FLOAT, output);
    }
    private static double sumRed(FloatBuffer output) {
        double sum = 0;
        for (int i = 0; i < WIDTH * HEIGHT; i++) { sum += output.get(i * 4); }
        return sum;
    }
    private static AutoCloseable colorState() throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline$ColorState")
                .getDeclaredConstructor();
        constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance();
    }
    private static void require(boolean valid, String message) { if (!valid) { throw new IllegalStateException(message); } }
}
