package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.client.sky.CloudNoiseField;
import dev.lexawhatt.astraengine.client.sky.EarthCloudState;
import dev.lexawhatt.astraengine.client.sky.EarthCloudWeather;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;

/** Requires an actual synchronized atlas/body column to contain convective weather before geometry acceptance. */
final class EarthCloudColumnGpuVerification {
    private EarthCloudColumnGpuVerification() { }

    static String verify(CosmosRenderer renderer, SpaceVector bodyNormal) throws Exception {
        return verify(renderer, (ShaderInstance) field(renderer, "shader"), bodyNormal);
    }

    /** Borrowed-program callers supply the actual completed extraction, not the restored renderer field. */
    static String verify(CosmosRenderer renderer, ShaderInstance source, SpaceVector bodyNormal) throws Exception {
        return verify(renderer, source, bodyNormal, false);
    }

    static String verifyShadows(CosmosRenderer renderer, SpaceVector bodyNormal) throws Exception {
        return verify(renderer, (ShaderInstance) field(renderer, "shader"), bodyNormal, true);
    }

    private static String verify(CosmosRenderer renderer, ShaderInstance source, SpaceVector bodyNormal,
                                 boolean shadows) throws Exception {
        if (renderer == null || source == null || bodyNormal == null) {
            throw new IllegalArgumentException("Actual cloud renderer, completed shader and body column are required");
        }
        var planet = source.getUniform("CloudPlanet").getFloatBuffer();
        require(Float.isFinite(planet.get(0)) && Float.isFinite(planet.get(1)) && Float.isFinite(planet.get(2))
                        && Float.isFinite(planet.get(3)) && planet.get(3) > 0,
                "Convective field probe received an uninitialized or nonfinite completed cloud extraction");
        var renderedPoint = new SpaceVector(planet.get(0), planet.get(1), planet.get(2));
        require(renderedPoint.length() > 0, "Completed cloud extraction has no Earth observer position");
        var renderedNormal = renderedPoint.normalized();
        require(Math.abs(planet.get(3) - 6371) < .001 && renderedNormal.distance(bodyNormal.normalized()) < .00002,
                "Convective field probe does not match the actual rendered Earth body column");
        var params = source.getUniform("EarthCloudParams").getFloatBuffer();
        var wind = source.getUniform("CloudWind").getFloatBuffer();
        var state = new EarthCloudState(params.get(0), params.get(1), params.get(2), 0, params.get(3), wind.get(0), wind.get(1));
        require(state.cover() > 0, "Convective target qualification requires actual enabled clouds");
        var atlas = field(renderer, "cloudNoise");
        var noise = (CloudNoiseField) field(atlas, "field");
        var point = bodyNormal.normalized().multiply(6374);
        point = new SpaceVector((float) point.x(), (float) point.y(), (float) point.z());
        var expected = EarthCloudWeather.sample(noise, state, point);
        double[] values = {expected.stratus(), expected.cumulus(), expected.convection()};
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] previous = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { previous[i] = GL11.glGetInteger(parameters[i]); }
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        float[] actual = new float[4];
        var shadowEvidence = new StringBuilder();
        try (var saved = new FullscreenPass(); var masks = create("CelestialBloomPipeline$ColorState");
             var shader = new ShaderInstance(privateProgram(),
                     ResourceLocation.fromNamespaceAndPath("astraengine_verify", "earth_cloud_column"), DefaultVertexFormat.POSITION);
             var stack = MemoryStack.stackPush()) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int parameter : parameters) { GL11.glPixelStorei(parameter, parameter == GL11.GL_PACK_ALIGNMENT ? 4 : 0); }
            var constructor = Class.forName("dev.lexawhatt.astraengine.client.render.HdrColorTarget")
                    .getDeclaredConstructor(int.class, int.class, int.class);
            constructor.setAccessible(true);
            try (var target = (AutoCloseable) constructor.newInstance(1, 1, GL30.GL_RGBA32F)) {
                shader.setSampler("CloudNoise", (int) field(atlas, "texture"));
                var layout = source.getUniform("CloudNoiseLayout").getFloatBuffer();
                shader.safeGetUniform("CloudNoiseLayout").set(layout.get(0), layout.get(1), layout.get(2), layout.get(3));
                shader.safeGetUniform("EarthCloudParams").set(state.cover(), state.season(), state.rain(), state.incident());
                shader.safeGetUniform("CloudWind").set(state.windX(), state.windZ());
                shader.safeGetUniform("CloudPlanet").set(0.0f, 0.0f, 0.0f, 6371.0f);
                shader.safeGetUniform("ProbePoint").set((float) point.x(), (float) point.y(), (float) point.z());
                shader.safeGetUniform("ProbeMode").set(0);
                var bind = target.getClass().getDeclaredMethod("bind"); bind.setAccessible(true); bind.invoke(target);
                FullscreenPass.draw(shader);
                var pixel = stack.mallocFloat(4); GL11.glReadPixels(0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, pixel);
                for (int i = 0; i < 4; i++) { actual[i] = pixel.get(i); }
                if (shadows) {
                    shader.setSampler("EarthOpticalColumns", (int) field(field(renderer, "atmosphereOptics"), "texture"));
                    shader.safeGetUniform("EarthOpticsReady").set(source.getUniform("EarthOpticsReady").getIntBuffer().get(0));
                    shader.safeGetUniform("EarthOpticsRadius").set(source.getUniform("EarthOpticsRadius").getFloatBuffer().get(0));
                    var layer = source.getUniform("CloudLayer").getFloatBuffer();
                    shader.safeGetUniform("CloudLayer").set(layer.get(0), layer.get(1));
                    var sun = source.getUniform("EarthCloudSun").getFloatBuffer();
                    shader.safeGetUniform("EarthCloudSun").set(sun.get(0), sun.get(1), sun.get(2));
                    shadowEvidence.append("Actual convective-column shadow checks: production2/3/6 counts; density independent of source; no dense-shadow convergence claim\n");
                    for (float altitude : new float[] {1.2f, 3, 6.5f}) {
                        var shadowPoint = bodyNormal.normalized().multiply(6371 + altitude);
                        shader.safeGetUniform("ProbePoint").set((float) shadowPoint.x(), (float) shadowPoint.y(), (float) shadowPoint.z());
                        shader.safeGetUniform("ProbeMode").set(20);
                        for (int count : new int[] {2, 3, 6}) {
                            shader.safeGetUniform("ProbeSteps").set(count);
                            for (float footprint : new float[] {0, .1f, 5}) {
                                shader.safeGetUniform("ProbeFootprints").set(footprint, footprint);
                                float[] reference = null;
                                for (float incident : new float[] {0, .25f, 1, 2}) {
                                    shader.safeGetUniform("EarthCloudParams").set(state.cover(), state.season(), state.rain(), incident);
                                    bind.invoke(target); FullscreenPass.draw(shader); pixel.clear();
                                    GL11.glReadPixels(0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, pixel);
                                    if (reference == null) {
                                        reference = new float[] {pixel.get(0), pixel.get(1), pixel.get(2), pixel.get(3)};
                                    }
                                    for (int channel = 0; channel < 4; channel++) {
                                        require(Float.isFinite(pixel.get(channel)) && pixel.get(channel) >= 0 && pixel.get(channel) <= 1
                                                        && pixel.get(channel) == reference[channel],
                                                "Actual convective shadow/air attenuation changed with source or became invalid");
                                    }
                                }
                                shadowEvidence.append(String.format(Locale.ROOT,
                                        "shadow altitude=%.3f count=%d footprint=%.6g T=%.9g air=(%.9g,%.9g,%.9g) mu=%.9g source0/.25/1/2Exact=true\n",
                                        altitude, count, footprint, reference[0], reference[1], reference[2], reference[3],
                                        bodyNormal.normalized().dot(new SpaceVector(sun.get(0), sun.get(1), sun.get(2)))));
                            }
                        }
                    }
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Actual convective column probe left a GL error");
        } finally {
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
        }
        for (int i = 0; i < 3; i++) {
            require(Float.isFinite(actual[i]) && Math.abs(actual[i] - values[i]) < .015,
                    "Actual convective target atlas/body coordinate disagrees with CPU field: channel=" + i
                            + ", gpu=" + actual[i] + ", cpu=" + values[i]);
        }
        require(Math.max(actual[1], actual[2]) > .05,
                "Chosen body column has no meaningful cumulus/convection in actual synchronized weather: "
                        + java.util.Arrays.toString(actual) + ", state=" + state);
        return String.format(Locale.ROOT, "Actual convective target bodyPoint=%s state=%s rawGPU=(%.9g,%.9g,%.9g) rawCPU=%s; atlas/body parity PASS%n",
                point, state, actual[0], actual[1], actual[2], expected) + shadowEvidence;
    }

    private static ResourceProvider privateProgram() throws Exception {
        var host = Minecraft.getInstance().getResourceManager();
        var metadata = host.getResourceOrThrow(id("earth_cloud_field", ".json"));
        String definition;
        try (var input = metadata.open()) { definition = new String(input.readAllBytes(), StandardCharsets.UTF_8); }
        var json = JsonParser.parseString(definition).getAsJsonObject();
        var originalVertex = ResourceLocation.parse(json.get("vertex").getAsString());
        var originalFragment = ResourceLocation.parse(json.get("fragment").getAsString());
        Resource vertex = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(originalVertex.getNamespace(),
                "shaders/core/" + originalVertex.getPath() + ".vsh"));
        Resource fragment = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(originalFragment.getNamespace(),
                "shaders/core/" + originalFragment.getPath() + ".fsh"));
        // Both stage names are private: closing this diagnostic cannot invalidate another live field/ray Program.
        json.addProperty("vertex", "astraengine_verify:earth_cloud_column");
        json.addProperty("fragment", "astraengine_verify:earth_cloud_column");
        byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        return location -> {
            if (location.equals(id("earth_cloud_column", ".json"))) {
                return Optional.of(new Resource(metadata.source(), () -> new ByteArrayInputStream(bytes)));
            }
            if (location.equals(id("earth_cloud_column", ".vsh"))) { return Optional.of(vertex); }
            if (location.equals(id("earth_cloud_column", ".fsh"))) { return Optional.of(fragment); }
            return host.getResource(location);
        };
    }

    private static ResourceLocation id(String name, String suffix) {
        return ResourceLocation.fromNamespaceAndPath("astraengine_verify", "shaders/core/" + name + suffix);
    }

    private static AutoCloseable create(String name) throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render." + name).getDeclaredConstructor();
        constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance();
    }
    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void require(boolean condition, String message) { if (!condition) { throw new IllegalStateException(message); } }
}
