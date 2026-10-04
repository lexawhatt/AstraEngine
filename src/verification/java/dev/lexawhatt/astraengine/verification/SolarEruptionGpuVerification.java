package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.client.solar.SolarVisual;
import dev.lexawhatt.astraengine.cosmos.CosmosGenerator;
import dev.lexawhatt.astraengine.cosmos.StellarEvolutionSnapshot.Phase;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

/** Integrates the actual shared eruption components on owned targets; no simulation or camera mutation. */
final class SolarEruptionGpuVerification {
    private static final int SIZE = 128;
    private static final double[] LUMA = {.2126, .7152, .0722};
    private static final float PIXEL_ANGLE = .001f;
    private static final float[] AGES = {0, .04f, .2f, .65f, 2, 8, 16};
    // Independent64^3 volume quadrature of seed588, including inverse ellipsoid determinant1/.74.
    // This is reference RGB integral before the production line-of-sight approximation.
    private static final double[][] HOT = {
        {1.192978080901, 0.421190744809, 0.143706429708},
        {1.078349134303, 0.381304892314, 0.130256828426},
        {1.000636396256, 0.354328420282, 0.121178007589},
        {0.947357139648, 0.335918452905, 0.115005695823},
        {0.910281035749, 0.323213263723, 0.110775483001},
        {0.884062233871, 0.314354549387, 0.107861246881},
        {0.865261134792, 0.308146755051, 0.105860195529},
        {0.851667717417, 0.303821823840, 0.104513596097},
        {0.841850244901, 0.300882377654, 0.103653953344}
    };
    private static final double[][] COLD = {
        {0.516762457506, 0.435367881382, 0.736864560472},
        {0.451355409089, 0.401316746293, 0.681859723011},
        {0.407181958039, 0.378255644550, 0.644558585759},
        {0.377052836208, 0.362504596109, 0.619030963461},
        {0.356237825805, 0.351636057263, 0.601362396943},
        {0.341670197432, 0.344071879808, 0.589006730684},
        {0.331379893910, 0.338795678298, 0.580323429950},
        {0.324102841449, 0.335153904498, 0.574257206932},
        {0.319021257968, 0.332722994880, 0.570123846434}
    };

    private SolarEruptionGpuVerification() { }

    static String verify() throws Exception {
        StringBuilder evidence = new StringBuilder("Shared eruption projected-flux oracle:128x128 integration; seed588; "
                + "actual6/8/10-step gas, X/Y/Z views, resolved and unresolved angular scales.\n");
        int count = 0;
        double worstGas = 0, worstRgb = 0, worstOptical = 0, worstTotal = 0;
        var path = Minecraft.getInstance().gameDirectory.toPath().resolve("evidence/stellar-eruption-results.txt");
        try (var saved = new FullscreenPass(); var masks = colorState(); var target = target();
                var shader = new ShaderInstance(Minecraft.getInstance().getResourceManager(),
                        ResourceLocation.fromNamespaceAndPath("astraengine_verify", "solar_eruption"),
                        DefaultVertexFormat.POSITION)) {
            for (float radius : new float[] {1e-6f, (float) (695_700_000.0 / CosmosGenerator.AU), .08f}) {
                double reference = Math.PI * meanSolarRadiance() * radius * radius;
                for (float age : AGES) {
                    SolarVisual source = SolarVisual.from(1, Phase.SUPERNOVA, age * 20);
                    Allocation allocation = allocation(source);
                    double[] opticalFlux = new double[3];
                    for (int component : new int[] {0, 2}) {
                        double[] actual = integrate(shader, target, source, radius, 5, 2, component, 1);
                        double[] expected = component == 0
                                ? tinted(reference * allocation.core(), new double[] {.42, .72, 1})
                                : tinted(reference * allocation.flash(), new double[] {1, .86, .68});
                        double error = error(actual, expected, reference);
                        worstOptical = Math.max(worstOptical, error);
                        evidence.append(String.format(Locale.ROOT,
                                "optical radius=%.8g age=%.4f component=%d relativeRgbError=%.8f%n", radius, age, component, error));
                        require(error < .001, "Normalized core/flash changed flux: " + evidence.substring(evidence.lastIndexOf("optical")));
                        for (int c = 0; c < 3; c++) { opticalFlux[c] += actual[c]; }
                        count++;
                    }
                    for (int detail : new int[] {3, 4, 5}) {
                        for (int axis = 0; axis < 3; axis++) {
                            double[] actual = integrate(shader, target, source, radius, detail, axis, 1, 1);
                            double[] expected = tinted(reference * allocation.gas(), gasIntegral(radius, source.explosionSeconds()));
                            double rgbError = error(actual, expected, reference);
                            double lumaError = scalarError(dot(actual), dot(expected), reference);
                            worstRgb = Math.max(worstRgb, rgbError); worstGas = Math.max(worstGas, lumaError);
                            double total = dot(actual) + dot(opticalFlux);
                            double totalError = Math.abs(total / (reference * source.luminosity()) - 1);
                            worstTotal = Math.max(worstTotal, totalError);
                            evidence.append(String.format(Locale.ROOT,
                                    "gas radius=%.8g age=%.4f detail=%d axis=%d rgbError=%.8f lumaError=%.8f totalError=%.8f%n",
                                    radius, age, detail, axis, rgbError, lumaError, totalError));
                            require(rgbError < .10 && lumaError < .08 && totalError < .06,
                                    "Bounded eruption integration diverged: " + evidence.substring(evidence.lastIndexOf("gas radius=")));
                            count++;
                        }
                    }
                }
            }
            // The actual component path must be dark at source0 and exactly linear at source2,
            // including the flash already contained in luminosity and the residual allocation.
            SolarVisual flash = SolarVisual.from(1, Phase.SUPERNOVA, 4);
            for (int component = 0; component < 3; component++) {
                double[] normal = integrate(shader, target, flash, .00465f, 5, 2, component, 1);
                double[] doubled = integrate(shader, target, flash, .00465f, 5, 2, component, 2);
                double[] zero = integrate(shader, target, flash, .00465f, 5, 2, component, 0);
                for (int c = 0; c < 3; c++) {
                    require(zero[c] == 0, "Zero stellar source retained eruption emission");
                    require(Math.abs(doubled[c] / normal[c] - 2) < .0001,
                            "Stellar source applied twice to eruption component=" + component + " channel=" + c);
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Eruption oracle left a GL error");
            String summary = String.format(Locale.ROOT,
                    "GPU eruption: %d component integrals; seed588; ages0/.04/.2/.65/2/8/16; angular scales1e-6/Sol1AU/.08; "
                    + "6/8/10-step X/Y/Z gas; max gasLuma=%.6f RGB=%.6f optical=%.6f total=%.6f; source0/2x PASS%n",
                    count, worstGas, worstRgb, worstOptical, worstTotal);
            evidence.append(summary); return summary;
        } finally {
            Files.createDirectories(path.getParent()); Files.writeString(path, evidence);
        }
    }

    private static double[] integrate(ShaderInstance shader, AutoCloseable target, SolarVisual source,
            float radius, int detail, int axis, int component, float sourceScale) throws Exception {
        float age = source.explosionSeconds();
        float shell = Math.min(radius * (1 + 102 * (float) Math.sqrt(age / 16)), .85f);
        float coreWidth = Math.max(radius * .35f, PIXEL_ANGLE);
        float flashWidth = Math.min(Math.max(radius * 12, .045f), .65f);
        float extent = Math.min((float) (Math.PI / 2), component == 0 ? coreWidth * 6
                : component == 1 ? Math.max(shell * 1.66f, PIXEL_ANGLE * 9) : flashWidth * 24);
        shader.safeGetUniform("Evolution").set(1f, 1f, age, source.remnant());
        shader.safeGetUniform("SolarLight").set(source.luminosity() * sourceScale,
                source.flash() * sourceScale, source.radiusScale(), 0f);
        shader.safeGetUniform("Time").set(0f);
        shader.safeGetUniform("Detail").set(detail);
        shader.safeGetUniform("PhysicalRadius").set(radius);
        shader.safeGetUniform("PixelAngle").set(PIXEL_ANGLE);
        shader.safeGetUniform("AngularExtent").set(extent);
        shader.safeGetUniform("Center").set(axis == 0 ? 1f : 0f, axis == 1 ? 1f : 0f, axis == 2 ? 1f : 0f);
        shader.safeGetUniform("ComponentIndex").set(component);
        var bind = target.getClass().getDeclaredMethod("bind"); bind.setAccessible(true); bind.invoke(target);
        FullscreenPass.draw(shader);
        double[] sum = readSum();
        double area = Math.pow(extent * 2.0 / SIZE, 2);
        for (int c = 0; c < 3; c++) { sum[c] *= area; }
        return sum;
    }

    private static Allocation allocation(SolarVisual source) {
        double age = source.explosionSeconds();
        double flash = Math.min(source.luminosity(), 1.5 * source.flash());
        double residual = Math.max(source.luminosity() - flash, 0);
        double gasWeight = smooth(.04, .65, age) * (.30 + 4 * Math.exp(-age * .18)) * 1.22;
        double coreWeight = .35 + 8 * Math.exp(-age * .9);
        double gas = residual * gasWeight / (coreWeight + gasWeight);
        return new Allocation(residual - gas, gas, flash);
    }

    private static double[] gasIntegral(float radius, float age) {
        double shell = Math.min(radius * (1 + 102 * Math.sqrt(age / 16)), .85);
        double position = 8 / (1 + PIXEL_ANGLE / shell * 29);
        int low = Math.min((int) position, 7); double blend = position - low;
        double cooling = smooth(.8, 11, age); double[] result = new double[3];
        for (int c = 0; c < 3; c++) {
            double hot = HOT[low][c] * (1 - blend) + HOT[low + 1][c] * blend;
            double cold = COLD[low][c] * (1 - blend) + COLD[low + 1][c] * blend;
            result[c] = hot * (1 - cooling) + cold * cooling;
        }
        return result;
    }

    private static double meanSolarRadiance() {
        return (1.35 / 1.354) / Math.pow(695_700_000.0 / CosmosGenerator.AU, 2);
    }
    private static double[] tinted(double flux, double[] tint) {
        double luma = dot(tint); return new double[] {flux * tint[0] / luma, flux * tint[1] / luma, flux * tint[2] / luma};
    }
    private static double dot(double[] value) { return value[0] * LUMA[0] + value[1] * LUMA[1] + value[2] * LUMA[2]; }
    private static double error(double[] actual, double[] expected, double reference) {
        double worst = 0;
        for (int c = 0; c < 3; c++) { worst = Math.max(worst, scalarError(actual[c], expected[c], reference)); }
        return worst;
    }
    private static double scalarError(double actual, double expected, double reference) {
        return Math.abs(actual - expected) / Math.max(expected, reference * 1e-8);
    }
    private static double smooth(double low, double high, double value) {
        double t = Math.clamp((value - low) / (high - low), 0, 1); return t * t * (3 - 2 * t);
    }
    private record Allocation(double core, double gas, double flash) { }

    private static double[] readSum() {
        int previous = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] values = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { values[i] = GL11.glGetInteger(parameters[i]); }
        FloatBuffer pixels = MemoryUtil.memAllocFloat(SIZE * SIZE * 4);
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], i == 0 ? 1 : 0); }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
            GL11.glReadPixels(0, 0, SIZE, SIZE, GL11.GL_RGBA, GL11.GL_FLOAT, pixels);
            double[] sum = new double[3];
            for (int i = 0; i < SIZE * SIZE; i++) {
                for (int c = 0; c < 3; c++) {
                    float value = pixels.get(i * 4 + c);
                    require(Float.isFinite(value) && value >= 0, "Non-finite/negative actual eruption radiance");
                    sum[c] += value;
                }
            }
            return sum;
        } finally {
            MemoryUtil.memFree(pixels);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previous);
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], values[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
        }
    }
    private static AutoCloseable target() throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.HdrColorTarget")
                .getDeclaredConstructor(int.class, int.class, int.class);
        constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance(SIZE, SIZE, GL30.GL_RGBA32F);
    }
    private static AutoCloseable colorState() throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline$ColorState")
                .getDeclaredConstructor(); constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance();
    }
    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalStateException(message); }
    }
}
