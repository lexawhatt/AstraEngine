package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;

/** Actual optical LUT/view GLSL convergence diagnostic; candidate code exists only in this private program. */
final class EarthAirGpuVerification {
    private static final int MODES = 23;
    private static final int WIDTH = MODES * 2;
    private static final String[] NAMES = {"actual8", "actual12", "actual16", "dense256", "dense512",
            "densityGauss2_8", "densityGauss2_12", "densityGauss2_16", "zeroSource12", "doubleSource12", "coupledGauss2_16", "midpoint32", "solarLevels16",
            "zeroCoupled16", "doubleCoupled16", "zeroSolarLevels16", "doubleSolarLevels16",
            "solarGauss2_8", "solarGauss2_12", "solarGauss2_16", "zeroSolarGauss16", "doubleSolarGauss16", "retainedMidpoint16"};

    private EarthAirGpuVerification() { }

    /** Borrows the actual uploaded radius-only texture; does not own its lifetime or perform another bake. */
    static String verify(int opticalTexture) throws Exception {
        RenderSystem.assertOnRenderThread();
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST, GL11.GL_UNPACK_ALIGNMENT,
                GL11.GL_UNPACK_ROW_LENGTH, GL11.GL_UNPACK_SKIP_ROWS, GL11.GL_UNPACK_SKIP_PIXELS,
                GL12.GL_UNPACK_IMAGE_HEIGHT, GL12.GL_UNPACK_SKIP_IMAGES,
                GL11.GL_UNPACK_SWAP_BYTES, GL11.GL_UNPACK_LSB_FIRST};
        int[] previous = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { previous[i] = GL11.glGetInteger(parameters[i]); }
        int packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int unpackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int texture = 0, framebuffer = 0;
        var generated = provider();
        var csv = new StringBuilder("# ").append(generated.hash()).append('\n')
                .append("# Fixed radius6371km/observer100km. Independent 256/512 convergence; same actual solar LUT.\n")
                .append("sunMu,tangentKm,direction,mode,r,g,b,tr,tg,tb,rgbRelativeVs512,transmissionAbsVs512,rgbAbsoluteVs512,referenceMaxChannel\n");
        double[][] rgbErrors = new double[MODES][42], transmissionErrors = new double[MODES][42];
        double[][] absoluteErrors = new double[MODES][42];
        int rays = 0, unsettledReferences = 0;
        double linearError = 0, sourceZeroTransmissionError = 0;
        try (var state = new FullscreenPass(1); var color = colorState(); var stack = MemoryStack.stackPush();
                var shader = new ShaderInstance(generated.resources(),
                        ResourceLocation.fromNamespaceAndPath("astraengine_verify", "earth_air"), DefaultVertexFormat.POSITION)) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            for (int parameter : parameters) {
                GL11.glPixelStorei(parameter,
                        parameter == GL11.GL_PACK_ALIGNMENT || parameter == GL11.GL_UNPACK_ALIGNMENT ? 4 : 0);
            }
            RenderSystem.activeTexture(GL13.GL_TEXTURE0);
            texture = TextureUtil.generateTextureId(); RenderSystem.bindTexture(texture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, WIDTH, 1, 0, GL11.GL_RGBA, GL11.GL_FLOAT, 0L);
            framebuffer = GL30.glGenFramebuffers(); GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, texture, 0);
            require(GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE,
                    "Air numerical framebuffer is incomplete");
            RenderSystem.viewport(0, 0, WIDTH, 1);
            shader.setSampler("EarthOpticalColumns", opticalTexture);
            var pixels = stack.mallocFloat(WIDTH * 4);
            for (double solarMu : new double[] {.4, .02, -.05}) {
                shader.safeGetUniform("ProbeSun").set((float) Math.sqrt(1 - solarMu * solarMu), (float) solarMu, 0.0f);
                for (double height : new double[] {.05, 1, 3, 5, 10, 20, 40}) {
                    for (int sign : new int[] {-1, 1}) {
                        double tangent = (6371 + height) / 6471;
                        shader.safeGetUniform("ProbeRay").set((float) (sign * tangent),
                                (float) -Math.sqrt(1 - tangent * tangent), 0.0f);
                        FullscreenPass.draw(shader);
                        GL11.glReadPixels(0, 0, WIDTH, 1, GL11.GL_RGBA, GL11.GL_FLOAT, pixels);
                        double scale = Math.max(.00001, Math.max(pixels.get(32), Math.max(pixels.get(33), pixels.get(34))));
                        for (int mode = 0; mode < MODES; mode++) {
                            double rgb = 0, trans = 0;
                            for (int channel = 0; channel < 3; channel++) {
                                float value = pixels.get(mode * 8 + channel), transmission = pixels.get(mode * 8 + 4 + channel);
                                require(Float.isFinite(value) && value >= 0 && Float.isFinite(transmission)
                                                && transmission >= 0 && transmission <= 1,
                                        "Non-finite/negative air transport at mode=" + NAMES[mode] + " height=" + height);
                                rgb = Math.max(rgb, Math.abs(value - pixels.get(32 + channel)) / scale);
                                trans = Math.max(trans, Math.abs(transmission - pixels.get(36 + channel)));
                            }
                            rgbErrors[mode][rays] = rgb; transmissionErrors[mode][rays] = trans;
                            absoluteErrors[mode][rays] = rgb * scale;
                            csv.append(String.format(Locale.ROOT, "%.3f,%.3f,%d,%s,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g%n",
                                    solarMu, height, sign, NAMES[mode], pixels.get(mode * 8), pixels.get(mode * 8 + 1),
                                    pixels.get(mode * 8 + 2), pixels.get(mode * 8 + 4), pixels.get(mode * 8 + 5),
                                    pixels.get(mode * 8 + 6), rgb, trans, rgb * scale, scale));
                        }
                        if (rgbErrors[3][rays] > .01 || transmissionErrors[3][rays] > .001) { unsettledReferences++; }
                        for (int channel = 0; channel < 3; channel++) {
                            require(pixels.get(64 + channel) == 0, "A zero stellar source emitted atmospheric radiance");
                            sourceZeroTransmissionError = Math.max(sourceZeroTransmissionError,
                                    Math.abs(pixels.get(68 + channel) - pixels.get(12 + channel)));
                            linearError = Math.max(linearError,
                                    Math.abs(pixels.get(72 + channel) - 2 * pixels.get(8 + channel)) / Math.max(scale, .00001));
                        }
                        for (int[] family : new int[][] {{10, 13, 14}, {12, 15, 16}, {19, 20, 21}}) {
                            for (int channel = 0; channel < 3; channel++) {
                                require(pixels.get(family[1] * 8 + channel) == 0,
                                        "A private air candidate emitted light at zero source");
                                sourceZeroTransmissionError = Math.max(sourceZeroTransmissionError,
                                        Math.abs(pixels.get(family[1] * 8 + 4 + channel)
                                                - pixels.get(family[0] * 8 + 4 + channel)));
                                linearError = Math.max(linearError,
                                        Math.abs(pixels.get(family[2] * 8 + channel)
                                                - 2 * pixels.get(family[0] * 8 + channel)) / scale);
                            }
                        }
                        for (int[] pair : new int[][] {{0, 17}, {1, 18}, {2, 19}}) {
                            for (int channel = 0; channel < 7; channel++) {
                                require(Math.abs(pixels.get(pair[0] * 8 + channel)
                                                - pixels.get(pair[1] * 8 + channel)) < .000002,
                                        "Production air differs from the GPU-qualified private formula");
                            }
                        }
                        rays++;
                    }
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Air numerical diagnostic left a GL error");
        } finally {
            if (framebuffer != 0) { GL30.glDeleteFramebuffers(framebuffer); }
            if (texture != 0) { TextureUtil.releaseTextureId(texture); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer);
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
        }
        var directory = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence");
        Files.createDirectories(directory);
        var file = directory.resolve("earth-air-quadrature-" + System.currentTimeMillis() + ".csv");
        Files.writeString(file, csv);
        var report = new StringBuilder("GPU tangent air: ").append(rays)
                .append(" rays; relative RGB error uses largest reference channel (floor1e-5), not dim-channel division;");
        for (int mode : new int[] {0, 1, 2, 3, 5, 6, 7, 10, 11, 12, 17, 18, 19, 22}) {
            Arrays.sort(rgbErrors[mode]); Arrays.sort(transmissionErrors[mode]); Arrays.sort(absoluteErrors[mode]);
            report.append(String.format(Locale.ROOT, "%n  %s RGB p50/p95/max=%.6f/%.6f/%.6f; T p95/max=%.6f/%.6f; absolute RGB p95/max=%.9f/%.9f",
                    NAMES[mode], rgbErrors[mode][20], rgbErrors[mode][39], rgbErrors[mode][41],
                    transmissionErrors[mode][39], transmissionErrors[mode][41], absoluteErrors[mode][39], absoluteErrors[mode][41]));
        }
        report.append(String.format(Locale.ROOT,
                "%n  Dense reference unsettled=%d; source linearity max=%.9f, zero-source T difference=%.9f; %s",
                unsettledReferences, linearError, sourceZeroTransmissionError, file));
        Files.writeString(directory.resolve(file.getFileName() + ".txt"), report);
        require(unsettledReferences == 0, "Air numerical reference not converged; retained " + file);
        require(linearError < .00001 && sourceZeroTransmissionError < .000002,
                "Air stellar source changed extinction or linearity; retained " + file);
        return report.toString();
    }

    private static Generated provider() throws IOException {
        var host = Minecraft.getInstance().getResourceManager();
        var original = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/include/earth_optics.glsl"));
        String optics;
        try (var input = original.open()) { optics = new String(input.readAllBytes(), StandardCharsets.UTF_8); }
        String signature = "vec3 earthAirScattering(";
        int start = optics.indexOf(signature);
        require(start >= 0 && optics.indexOf(signature, start + 1) < 0, "Expected one original atmospheric view integral");
        var baselineResource = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(
                "astraengine_verify", "shaders/include/earth_air_reference.glsl"));
        String retained;
        try (var input = baselineResource.open()) { retained = new String(input.readAllBytes(), StandardCharsets.UTF_8); }
        require(retained.startsWith("// Retained pre-change view integral, basisSHA256=608aeae2214598815422e2b26a0c7518d0849b8d6d1316f7a661406644c1c949"),
                "Air dense reference is not the retained pre-change midpoint implementation");
        String body = retained.substring(retained.indexOf(signature));
        String dense = replaceOne(body, signature, "vec3 earthAirDense(");
        dense = replaceOne(dense, "clamp(requestedSteps, 1, 16)", "clamp(requestedSteps, 1, 512)");
        dense = replaceOne(dense, "i < 16;", "i < 512;");
        String gauss = replaceOne(body, signature, "vec3 earthAirDensityGauss2(");
        gauss = replaceOne(gauss, "vec3 density = earthAirDensity(max(0.0, length(position) - radius));",
                "float offset = (b - a) * 0.28867513459481287;\n"
                        + "        vec3 density = 0.5 * (earthAirDensity(max(0.0, length(position - ray * offset) - radius))\n"
                        + "                + earthAirDensity(max(0.0, length(position + ray * offset) - radius)));" );
        String expectedBasis = "18a021b12b21167e1418ab6015c6ddeedab7bbabbf4cb216f3783479f4f18a36";
        String actualBasis;
        try {
            actualBasis = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(optics.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) { throw new IllegalStateException("SHA-256 is required", exception); }
        require(actualBasis.equals(expectedBasis), "Private air variants do not match current production optics");
        var candidateResource = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(
                "astraengine_verify", "shaders/include/earth_air_source_variants.glsl"));
        String candidate;
        try (var input = candidateResource.open()) { candidate = new String(input.readAllBytes(), StandardCharsets.UTF_8); }
        String reference = replaceOne(body, signature, "vec3 earthAirReference(");
        byte[] code = (dense + "\n" + gauss + "\n" + candidate + "\n" + reference).getBytes(StandardCharsets.UTF_8);
        ResourceLocation variant = ResourceLocation.fromNamespaceAndPath("astraengine_verify", "shaders/include/earth_air_variants.glsl");
        ResourceProvider resources = id -> id.equals(variant)
                ? Optional.of(new Resource(original.source(), () -> new ByteArrayInputStream(code))) : host.getResource(id);
        try {
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(optics.getBytes(StandardCharsets.UTF_8)));
            String candidateSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(candidate.getBytes(StandardCharsets.UTF_8)));
            return new Generated(resources, "earth_optics.glsl SHA256=" + sha + "; privateSource SHA256=" + candidateSha);
        } catch (NoSuchAlgorithmException exception) { throw new IllegalStateException("SHA-256 is required", exception); }
    }

    private static String replaceOne(String source, String old, String replacement) {
        int start = source.indexOf(old);
        require(start >= 0 && source.indexOf(old, start + old.length()) < 0,
                "Numerical private variant requires one source anchor: " + old);
        return source.substring(0, start) + replacement + source.substring(start + old.length());
    }

    private static AutoCloseable colorState() throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline$ColorState")
                .getDeclaredConstructor();
        constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance();
    }

    private record Generated(ResourceProvider resources, String hash) { }
    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalStateException(message); }
    }
}
