package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.client.sky.CloudNoiseField;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

/** Isolated actual-atlas cache interpolation/ownership oracle; no production renderer field is replaced. */
final class EarthWeatherCacheGpuVerification {
    private EarthWeatherCacheGpuVerification() { }

    static String verify(CosmosRenderer renderer, Path output) throws Exception {
        RenderSystem.assertOnRenderThread();
        var noise = field(renderer, "cloudNoise");
        require((int) field(noise, "texture") != 0, "Weather cache probe requires the actual uploaded atlas");
        var csv = new StringBuilder("resolution,latitude,azimuth,index,footprint,weight,directR,directG,directB,cachedR,cachedG,cachedB,maxSystemError,maxRegionError\n");
        var failures = new ArrayList<String>();
        var spatial = new StringBuilder("resolution,latitude,azimuth,caseIndex,footprint,texelX,texelY,weight,cachedR,cachedG,cachedB,directTexelR,directTexelG,directTexelB,maxBakeVsDirectError,queryR,queryG,queryB,cacheR,cacheG,cacheB\n");
        int[] pack = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] previous = new int[pack.length];
        for (int i = 0; i < pack.length; i++) { previous[i] = GL11.glGetInteger(pack[i]); }
        int packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int unpackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int dirtyUnpack = GL15.glGenBuffers();
        double worstSystems = 0, worstRegion = 0;
        int cases = 0;
        try (var state = new FullscreenPass(2); var masks = create("CelestialBloomPipeline$ColorState")) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int parameter : pack) { GL11.glPixelStorei(parameter, parameter == GL11.GL_PACK_ALIGNMENT ? 4 : 0); }
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, dirtyUnpack);
            GL15.glBufferData(GL21.GL_PIXEL_UNPACK_BUFFER, 1, GL15.GL_STATIC_DRAW);
            for (int resolution : new int[] {512, 1024}) {
                for (double[] pose : new double[][] {{48, -28}, {35, 1}}) {
                    double latitude = Math.toRadians(pose[0]), azimuth = Math.toRadians(pose[1]);
                    var center = new SpaceVector(Math.cos(latitude) * Math.cos(azimuth), Math.sin(latitude),
                            Math.cos(latitude) * Math.sin(azimuth));
                    String suffix = resolution + "_" + (int) pose[0];
                    var cacheType = Class.forName("dev.lexawhatt.astraengine.client.render.EarthWeatherSystemCache");
                    var constructor = cacheType.getDeclaredConstructor(int.class); constructor.setAccessible(true);
                    try (var bake = new ShaderInstance(program("astraengine", "earth_weather_cache", "weather_bake_" + suffix),
                                 id("weather_bake_" + suffix), DefaultVertexFormat.POSITION);
                         var probe = new ShaderInstance(program("astraengine_verify", "earth_weather_cache_probe", "weather_probe_" + suffix),
                                 id("weather_probe_" + suffix), DefaultVertexFormat.POSITION);
                         var cache = (AutoCloseable) constructor.newInstance(resolution);
                         var target = target()) {
                        set(cache, "shader", bake);
                        Method update = cacheType.getDeclaredMethod("update", SpaceVector.class, double.class, noise.getClass());
                        update.setAccessible(true);
                        Method bind = cacheType.getDeclaredMethod("bind", ShaderInstance.class, String.class); bind.setAccessible(true);
                        Method targetBind = target.getClass().getDeclaredMethod("bind"); targetBind.setAccessible(true);
                        int tiles = 0;
                        do {
                            update.invoke(cache, center.multiply(6374), 6371.0, noise); tiles++;
                            require(GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) == dirtyUnpack,
                                    "Weather cache allocation changed the foreign short unpack buffer");
                            bind.invoke(cache, probe, "EarthWeatherSystems");
                            if (field(cache, "ready") == null) {
                                require(probe.getUniform("EarthWeatherReady").getIntBuffer().get(0) == 0,
                                        "A partially baked patch became visible");
                            }
                            require(tiles <= 153, "Weather cache exceeded its bounded tile count");
                        } while (field(cache, "ready") == null);
                        require(tiles == (resolution == 512 ? 45 : 153), "Unexpected fixed cache bake budget");
                        var patch = field(cache, "ready");
                        var east = (SpaceVector) field(patch, "east");
                        var north = (SpaceVector) field(patch, "north");
                        float extent = probe.getUniform("EarthWeatherCenter").getFloatBuffer().get(3);
                        probe.setSampler("CloudNoise", (int) field(noise, "texture"));
                        probe.safeGetUniform("CloudNoiseLayout").set((float) CloudNoiseField.PERIOD, (float) CloudNoiseField.TILE_SIZE,
                                (float) CloudNoiseField.ATLAS_SIZE, (float) CloudNoiseField.TILES_PER_ROW);
                        probe.safeGetUniform("CloudPlanet").set(0.0f, 0.0f, 0.0f, 6371.0f);
                        int index = 0;
                        // Keep every original direction and0/1/4/8/16/32/64/80 case; add interior/edge and
                        // BETWEEN-plane footprints so narrowing the domain cannot hide its interpolation error.
                        var directions = new ArrayList<double[]>();
                        for (double y : new double[] {-1.02, -.94, -.47, 0, .47, .94, 1.02}) {
                            for (double x : new double[] {-1.02, -.94, -.47, 0, .47, .94, 1.02}) {
                                directions.add(new double[] {x, y});
                            }
                        }
                        for (int extra = 0; extra < 24; extra++) {
                            double x = -0.87 + 1.74 * ((extra * 11 % 29) + .37) / 29.0;
                            double y = -0.87 + 1.74 * ((extra * 17 % 31) + .61) / 31.0;
                            if (extra >= 16) { x = (extra % 2 == 0 ? -.985 : .985); }
                            directions.add(new double[] {x, y});
                        }
                        for (float footprint : new float[] {0, .125f, .5f, 1, 1.25f, 2, 2.75f, 3.5f,
                                3.875f, 4, 4.001f, 8, 16, 32, 64, 80}) {
                            int legacyFootprint = -1;
                            float[] legacyFootprints = {0, 1, 4, 8, 16, 32, 64, 80};
                            for (int old = 0; old < legacyFootprints.length; old++) {
                                if (footprint == legacyFootprints[old]) { legacyFootprint = old; }
                            }
                            for (int directionIndex = 0; directionIndex < directions.size(); directionIndex++) {
                                double[] coordinates = directions.get(directionIndex);
                                double qx = coordinates[0], qy = coordinates[1];
                                int stateIndex = legacyFootprint >= 0 && directionIndex < 49
                                        ? legacyFootprint * 49 + directionIndex : index;
                                var direction = center.add(east.multiply(qx * extent)).add(north.multiply(qy * extent)).normalized();
                                float windX = stateIndex % 2 == 0 ? 0 : 12, windZ = stateIndex % 3 == 0 ? -7.2f : 0;
                                // The cache sees an advected direction; retain actual radial/background coordinates separately.
                                var point = direction.multiply(stateIndex % 2 == 0 ? 6372.2 : 6378.4)
                                        .subtract(new SpaceVector(windX * 10, 0, windZ * 10));
                                probe.safeGetUniform("ProbePoint").set((float) point.x(), (float) point.y(), (float) point.z());
                                probe.safeGetUniform("CloudWind").set(windX, windZ);
                                probe.safeGetUniform("EarthCloudParams").set(stateIndex % 2 == 0 ? .55f : -1.0f,
                                        stateIndex % 2 == 0 ? 0.0f : .7f, stateIndex % 3 == 0 ? .4f : 0.0f, 1.0f);
                                probe.safeGetUniform("ProbeFootprint").set(footprint);
                                probe.safeGetUniform("ProbeMode").set(0);
                                float[] direct = pixel(probe, target, targetBind);
                                probe.safeGetUniform("ProbeMode").set(1);
                                float[] cached = pixel(probe, target, targetBind);
                                double systemError = 0;
                                if (cached[3] > 0) {
                                    for (int channel = 0; channel < 3; channel++) {
                                        systemError = Math.max(systemError, Math.abs(direct[channel] - cached[channel]));
                                    }
                                }
                                if (footprint > 4 || Math.max(Math.abs(qx), Math.abs(qy)) > 1) {
                                    require(cached[3] == 0, "An out-of-domain weather query used a clamped cache edge");
                                }
                                probe.safeGetUniform("ProbeMode").set(2);
                                probe.safeGetUniform("EarthWeatherReady").set(0);
                                float[] fullDirect = pixel(probe, target, targetBind);
                                probe.safeGetUniform("ProbeMode").set(3);
                                float[] original = pixel(probe, target, targetBind);
                                for (int channel = 0; channel < 4; channel++) {
                                    require(fullDirect[channel] == original[channel], "System factorization changed original procedural weather");
                                }
                                probe.safeGetUniform("ProbeMode").set(2);
                                probe.safeGetUniform("EarthWeatherReady").set(1);
                                float[] fullCached = pixel(probe, target, targetBind);
                                double regionError = 0;
                                for (int channel = 0; channel < 3; channel++) {
                                    regionError = Math.max(regionError, Math.abs(fullDirect[channel] - fullCached[channel]));
                                    if (cached[3] == 0) { require(fullDirect[channel] == fullCached[channel], "Procedural fallback changed"); }
                                }
                                if (index % 37 == 0) {
                                    var parameters = probe.getUniform("EarthCloudParams").getFloatBuffer();
                                    float cover = parameters.get(0), season = parameters.get(1), rain = parameters.get(2);
                                    for (float source : new float[] {0, .25f, 2}) {
                                        probe.safeGetUniform("EarthCloudParams").set(cover, season, rain, source);
                                        float[] changedSource = pixel(probe, target, targetBind);
                                        for (int channel = 0; channel < 4; channel++) {
                                            require(changedSource[channel] == fullCached[channel], "Stellar source changed cached weather geometry");
                                        }
                                    }
                                }
                                worstSystems = Math.max(worstSystems, systemError); worstRegion = Math.max(worstRegion, regionError);
                                csv.append(String.format(Locale.ROOT, "%d,%.0f,%.0f,%d,%.3f,%.8g,%.8g,%.8g,%.8g,%.8g,%.8g,%.8g,%.8g,%.8g%n",
                                        resolution, pose[0], pose[1], index, footprint, cached[3], direct[0], direct[1], direct[2],
                                        cached[0], cached[1], cached[2], systemError, regionError));
                                if (systemError > .005 || regionError > .005) {
                                    failures.add(resolution + "/" + pose[0] + "/" + index + ": systems=" + systemError + ",region=" + regionError);
                                }
                                // Preserve the original1024 failure point and diagnose it in the actual GPU
                                // program. Also capture any newly exposed spatial failure at footprint0.
                                if (footprint == 0 && ((qx == .94 && qy == .94) || systemError > .005)) {
                                    spatialNeighbors(probe, target, targetBind, patch, resolution, pose, index,
                                            point, direct, cached, spatial);
                                }
                                cases++; index++;
                            }
                        }
                        // Build a replacement while retaining the old complete patch, then dispose BOTH owned textures.
                        int readyTexture = (int) field(field(patch, "target"), "texture");
                        update.invoke(cache, center.multiply(-6374), 6371.0, noise);
                        var replacement = field(cache, "pending"); require(replacement != null, "Replacement patch was not staged");
                        int pendingTexture = (int) field(field(replacement, "target"), "texture");
                        require(field(cache, "ready") == patch, "Unfinished replacement discarded the last complete patch");
                        cache.close(); cache.close();
                        require(!GL11.glIsTexture(readyTexture) && !GL11.glIsTexture(pendingTexture), "Weather cache leaked owned attachments");
                        bind.invoke(cache, probe, "EarthWeatherSystems");
                        require(probe.getUniform("EarthWeatherReady").getIntBuffer().get(0) == 0, "Closed weather cache remained ready");
                    }
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Weather cache probe left a GL error");
        } finally {
            for (int i = 0; i < pack.length; i++) { GL11.glPixelStorei(pack[i], previous[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer);
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            GL15.glDeleteBuffers(dirtyUnpack);
            Files.createDirectories(output);
            Files.writeString(output.resolve("weather-system-cache.csv"), csv);
            Files.writeString(output.resolve("weather-system-cache-spatial-neighbors.csv"), spatial);
            Files.writeString(output.resolve("weather-system-cache-failures.txt"), String.join("\n", failures));
        }
        require(failures.isEmpty(), "Weather cache interpolation exceeded0.005 raw/full-region bound; retained" + failures.size() + " cases");
        return String.format(Locale.ROOT, "Weather cache %d actual GPU cases: max systems=%.8g, full region=%.8g; bounded bake/partial readiness/outside direct/dirty PBO/dual-target disposal PASS%n",
                cases, worstSystems, worstRegion);
    }

    private static void spatialNeighbors(ShaderInstance probe, AutoCloseable target, Method targetBind,
                                         Object patch, int resolution, double[] pose, int index, SpaceVector point,
                                         float[] direct, float[] cached, StringBuilder csv) throws Exception {
        probe.safeGetUniform("ProbeMode").set(4);
        float[] coordinates = pixel(probe, target, targetBind);
        Object patchTarget = field(patch, "target");
        Method patchBind = patchTarget.getClass().getDeclaredMethod("bind"); patchBind.setAccessible(true);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                int tx = (int) coordinates[0] + x, ty = (int) coordinates[1] + y;
                patchBind.invoke(patchTarget);
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
                float[] stored;
                try (var stack = MemoryStack.stackPush()) {
                    var buffer = stack.mallocFloat(4);
                    GL11.glReadPixels(tx, ty, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, buffer);
                    stored = new float[] {buffer.get(0), buffer.get(1), buffer.get(2)};
                }
                probe.safeGetUniform("ProbePoint").set((float) tx, (float) ty, 0.0f);
                probe.safeGetUniform("ProbeMode").set(5);
                float[] exact = pixel(probe, target, targetBind);
                double error = 0;
                for (int c = 0; c < 3; c++) { error = Math.max(error, Math.abs(stored[c] - exact[c])); }
                double weight = (x == 0 ? 1 - coordinates[2] : coordinates[2])
                        * (y == 0 ? 1 - coordinates[3] : coordinates[3]);
                csv.append(String.format(Locale.ROOT,
                        "%d,%.0f,%.0f,%d,0,%d,%d,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g,%.9g%n",
                        resolution, pose[0], pose[1], index, tx, ty, weight, stored[0], stored[1], stored[2],
                        exact[0], exact[1], exact[2], error, direct[0], direct[1], direct[2], cached[0], cached[1], cached[2]));
            }
        }
        probe.safeGetUniform("ProbePoint").set((float) point.x(), (float) point.y(), (float) point.z());
        probe.safeGetUniform("ProbeMode").set(2);
    }

    private static float[] pixel(ShaderInstance shader, AutoCloseable target, Method bind) throws Exception {
        bind.invoke(target); FullscreenPass.draw(shader);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
        try (var stack = MemoryStack.stackPush()) {
            var buffer = stack.mallocFloat(4); GL11.glReadPixels(0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, buffer);
            float[] value = {buffer.get(0), buffer.get(1), buffer.get(2), buffer.get(3)};
            for (float channel : value) { require(Float.isFinite(channel), "Weather cache produced a nonfinite coefficient"); }
            return value;
        }
    }

    private static ResourceProvider program(String namespace, String original, String unique) throws Exception {
        var host = Minecraft.getInstance().getResourceManager();
        var metadata = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(namespace, "shaders/core/" + original + ".json"));
        String text; try (var stream = metadata.open()) { text = new String(stream.readAllBytes(), StandardCharsets.UTF_8); }
        var json = JsonParser.parseString(text).getAsJsonObject();
        var vertexId = ResourceLocation.parse(json.get("vertex").getAsString());
        var fragmentId = ResourceLocation.parse(json.get("fragment").getAsString());
        Resource vertex = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(vertexId.getNamespace(), "shaders/core/" + vertexId.getPath() + ".vsh"));
        Resource fragment = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(fragmentId.getNamespace(), "shaders/core/" + fragmentId.getPath() + ".fsh"));
        json.addProperty("vertex", "astraengine_verify:" + unique); json.addProperty("fragment", "astraengine_verify:" + unique);
        byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        return location -> {
            if (location.equals(resource(unique, ".json"))) { return Optional.of(new Resource(metadata.source(), () -> new ByteArrayInputStream(bytes))); }
            if (location.equals(resource(unique, ".vsh"))) { return Optional.of(vertex); }
            if (location.equals(resource(unique, ".fsh"))) { return Optional.of(fragment); }
            return host.getResource(location);
        };
    }
    private static ResourceLocation id(String name) { return ResourceLocation.fromNamespaceAndPath("astraengine_verify", name); }
    private static ResourceLocation resource(String name, String extension) {
        return ResourceLocation.fromNamespaceAndPath("astraengine_verify", "shaders/core/" + name + extension);
    }
    private static AutoCloseable target() throws Exception {
        var type = Class.forName("dev.lexawhatt.astraengine.client.render.HdrColorTarget");
        var constructor = type.getDeclaredConstructor(int.class, int.class, int.class); constructor.setAccessible(true);
        return (AutoCloseable) constructor.newInstance(1, 1, GL30.GL_RGBA32F);
    }
    private static AutoCloseable create(String name) throws Exception {
        var constructor = Class.forName("dev.lexawhatt.astraengine.client.render." + name).getDeclaredConstructor();
        constructor.setAccessible(true); return (AutoCloseable) constructor.newInstance();
    }
    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static void require(boolean condition, String message) { if (!condition) { throw new IllegalStateException(message); } }
}
