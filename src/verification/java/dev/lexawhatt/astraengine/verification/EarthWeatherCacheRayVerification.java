package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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

/** Retains the original fourteen rays and dense reference while qualifying the actual ready512 cache. */
final class EarthWeatherCacheRayVerification {
    private EarthWeatherCacheRayVerification() { }

    static String capture(CosmosRenderer renderer, ShaderInstance source, Path directory) throws Exception {
        var rays = EarthCloudRayConvergenceVerification.class.getDeclaredField("CLIPS"); rays.setAccessible(true);
        float[][] clips = (float[][]) rays.get(null);
        int index = source.getUniform("AtmosphereBodyIndex").getIntBuffer().get(0);
        int detail = source.getUniform("Detail").getIntBuffer().get(0);
        int production = detail >= 5 ? 32 : detail >= 4 ? 24 : 16;
        var cloud = source.getUniform("EarthCloudParams").getFloatBuffer();
        float[] parameters = {cloud.get(0), cloud.get(1), cloud.get(2), cloud.get(3)};
        require(parameters[3] > 0, "Cloud transport requires a nonzero baseline stellar source");
        Object cache = field(renderer, "weatherSystems");
        require(field(cache, "ready") != null && (int) field(cache, "resolution") == 512, "Actual ready512 cache required");
        var bind = EarthCloudRayConvergenceVerification.class.getDeclaredMethod("bind", ShaderInstance.class,
                ShaderInstance.class, CosmosRenderer.class, int.class); bind.setAccessible(true);
        var bindCache = cache.getClass().getDeclaredMethod("bind", ShaderInstance.class, String.class); bindCache.setAccessible(true);
        var color = EarthCloudRayConvergenceVerification.class.getDeclaredMethod("colorState"); color.setAccessible(true);
        int[] pack = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] previous = new int[pack.length];
        for (int i = 0; i < pack.length; i++) { previous[i] = GL11.glGetInteger(pack[i]); }
        int packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int unpackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        double[][][] values = new double[4][clips.length][4];
        int texture = 0, framebuffer = 0, failedSource = 0;
        var report = new StringBuilder("mode,ray,steps,sourceScale,clipX,clipY,R,G,B,T\n");
        var admission = new StringBuilder("ray,totalSystemQueries,fullCache,edgeBlend,directFallback\n");
        try (var saved = new FullscreenPass(3); var masks = (AutoCloseable) color.invoke(null);
                var stack = MemoryStack.stackPush()) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0); GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            for (int parameter : pack) { GL11.glPixelStorei(parameter, parameter == GL11.GL_PACK_ALIGNMENT ? 4 : 0); }
            RenderSystem.activeTexture(GL13.GL_TEXTURE0); texture = TextureUtil.generateTextureId(); RenderSystem.bindTexture(texture);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, 1, 1, 0, GL11.GL_RGBA, GL11.GL_FLOAT, 0L);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            framebuffer = GL30.glGenFramebuffers(); GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, texture, 0);
            require(GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE, "Cloud cache ray target incomplete");
            var pixel = stack.mallocFloat(4);
            for (int variant = 0; variant < 5; variant++) {
                boolean cached = variant == 1 || variant == 4;
                boolean counters = variant == 4;
                int steps = variant == 2 ? 128 : variant == 3 ? 256 : production;
                String name = "weather_ray_" + variant;
                try (var shader = new ShaderInstance(provider(name, steps >= 128 ? steps : 12, cached, counters),
                        ResourceLocation.fromNamespaceAndPath("astraengine_verify", name), DefaultVertexFormat.POSITION)) {
                    bind.invoke(null, shader, source, renderer, index);
                    if (cached) { bindCache.invoke(cache, shader, "EarthWeatherSystems"); }
                    shader.safeGetUniform("ProbeSteps").set(steps);
                    shader.safeGetUniform("ProbeMode").set(0);
                    for (int ray = 0; ray < clips.length; ray++) {
                        shader.safeGetUniform("ProbeClip").set(clips[ray][0], clips[ray][1]);
                        float[] scales = variant < 2 ? new float[] {1, 0, 2} : new float[] {1};
                        for (float scale : scales) {
                            shader.safeGetUniform("EarthCloudParams").set(parameters[0], parameters[1], parameters[2], parameters[3] * scale);
                            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer); RenderSystem.viewport(0, 0, 1, 1);
                            FullscreenPass.draw(shader); pixel.clear(); GL11.glReadPixels(0, 0, 1, 1, GL11.GL_RGBA, GL11.GL_FLOAT, pixel);
                            for (int c = 0; c < 4; c++) { require(Float.isFinite(pixel.get(c)), "Nonfinite cloud cache ray"); }
                            if (counters) {
                                admission.append(ray);
                                for (int c = 0; c < 4; c++) { admission.append(',').append(pixel.get(c)); }
                                admission.append('\n'); continue;
                            }
                            report.append(String.format(Locale.ROOT, "%d,%d,%d,%.1f,%.8g,%.8g", variant, ray, steps, scale, clips[ray][0], clips[ray][1]));
                            for (int c = 0; c < 4; c++) {
                                float actual = pixel.get(c); report.append(',').append(actual);
                                if (scale == 1) { values[variant][ray][c] = actual; }
                                else {
                                    double expected = c == 3 ? values[variant][ray][c] : values[variant][ray][c] * scale;
                                    if (Math.abs(actual - expected) > (c == 3 || scale == 0 ? 0 : Math.max(1e-6, Math.abs(expected) * 1e-5))) { failedSource++; }
                                }
                            }
                            report.append('\n');
                        }
                    }
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Cloud cache rays left a GL error");
        } finally {
            if (framebuffer != 0) { GL30.glDeleteFramebuffers(framebuffer); }
            if (texture != 0) { TextureUtil.releaseTextureId(texture); }
            for (int i = 0; i < pack.length; i++) { GL11.glPixelStorei(pack[i], previous[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer); GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
        }
        Files.writeString(directory.resolve("cache-rays.csv"), report);
        Files.writeString(directory.resolve("cache-admission.csv"), admission);
        int failed = 0;
        var acceptance = new StringBuilder("pair,ray,maxRelativeRGB,absoluteT,accepted\n");
        for (int[] pair : new int[][] {{0, 3}, {1, 3}, {2, 3}, {1, 0}}) {
            double rgbLimit = pair[0] == 2 ? .01 : .03;
            for (int ray = 0; ray < clips.length; ray++) {
                double[] actual = values[pair[0]][ray], expected = values[pair[1]][ray];
                double relative = 0, absolute = 0, norm = 0;
                for (int c = 0; c < 3; c++) {
                    double error = Math.abs(actual[c] - expected[c]);
                    relative = Math.max(relative, error / Math.max(Math.abs(expected[c]), 1e-5));
                    absolute = Math.max(absolute, error); norm += expected[c] * expected[c];
                }
                double transmission = Math.abs(actual[3] - expected[3]);
                boolean accepted = (Math.sqrt(norm) >= 1e-5 ? relative <= rgbLimit : absolute <= 1e-5) && transmission <= .005;
                if (!accepted) { failed++; }
                acceptance.append(String.format(Locale.ROOT, "%d-vs-%d,%d,%.9g,%.9g,%s%n", pair[0], pair[1], ray, relative, transmission, accepted));
            }
        }
        acceptance.append("failedSourceChannels=").append(failedSource).append(" failedPairs=").append(failed).append('\n');
        Files.writeString(directory.resolve("cache-ray-acceptance.txt"), acceptance);
        require(failed == 0 && failedSource == 0, "Cache rays rejected: pairs=" + failed + " source channels=" + failedSource);
        return "Fourteen actual camera rays PASS: original/cached production versus original128/256;3% RGB,.005T,1% stable reference; source0/2 and actual-system-query admission retained.\n";
    }

    private static ResourceProvider provider(String name, int steps, boolean cached, boolean counters) throws Exception {
        var method = EarthCloudRayConvergenceVerification.class.getDeclaredMethod("provider", int.class); method.setAccessible(true);
        ResourceProvider original = (ResourceProvider) method.invoke(null, steps);
        Resource metadata = original.getResourceOrThrow(id("shaders/core/earth_cloud_ray_probe_" + steps + ".json"));
        JsonObject json = JsonParser.parseString(read(metadata)).getAsJsonObject();
        json.addProperty("fragment", "astraengine_verify:" + name);
        Resource fragment = original.getResourceOrThrow(id("shaders/core/earth_cloud_ray_probe_" + steps + ".fsh"));
        String code = read(fragment);
        if (cached) {
            code = code.replace("#version 150", "#version 150\n#define EARTH_WEATHER_CACHE");
            var host = Minecraft.getInstance().getResourceManager();
            JsonObject cacheMetadata = JsonParser.parseString(read(host.getResourceOrThrow(
                    ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/earth_weather_cache.json")))).getAsJsonObject();
            JsonObject sampler = new JsonObject(); sampler.addProperty("name", "EarthWeatherSystems"); json.getAsJsonArray("samplers").add(sampler);
            for (var entry : cacheMetadata.getAsJsonArray("uniforms")) {
                if (entry.getAsJsonObject().get("name").getAsString().startsWith("EarthWeather")) { json.getAsJsonArray("uniforms").add(entry.deepCopy()); }
            }
            JsonObject ready = new JsonObject(); ready.addProperty("name", "EarthWeatherReady"); ready.addProperty("type", "int"); ready.addProperty("count", 1);
            ready.add("values", JsonParser.parseString("[0]")); json.getAsJsonArray("uniforms").add(ready);
        }
        ResourceLocation weatherId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/include/earth_cloud_weather.glsl");
        Resource weather = original.getResourceOrThrow(weatherId); String weatherCode = read(weather);
        if (counters) {
            String token = "vec3 earthCloudSystems(vec3 n, float regional, float broken, float footprintKm, vec3 activeTypes) {";
            require(weatherCode.contains(token), "Missing exact system-count anchor");
            weatherCode = weatherCode.replace(token, "vec4 cacheQueryCounts = vec4(0.0);\n" + token
                    + "\n vec3 ignoredCache; float queryWeight = earthCloudSystemCache(n, footprintKm, ignoredCache);"
                    + "\n cacheQueryCounts += vec4(1.0, queryWeight >= 1.0 ? 1.0 : 0.0, queryWeight > 0.0 && queryWeight < 1.0 ? 1.0 : 0.0, queryWeight <= 0.0 ? 1.0 : 0.0);");
            code = code.replace("fragColor = transport; return;", "fragColor = cacheQueryCounts; return;");
        }
        Resource jsonResource = replacement(metadata, json.toString()), fragmentResource = replacement(fragment, code);
        Resource weatherResource = replacement(weather, weatherCode);
        return location -> {
            if (location.equals(id("shaders/core/" + name + ".json"))) { return Optional.of(jsonResource); }
            if (location.equals(id("shaders/core/" + name + ".fsh"))) { return Optional.of(fragmentResource); }
            if (counters && location.equals(weatherId)) { return Optional.of(weatherResource); }
            return original.getResource(location);
        };
    }
    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("astraengine_verify", path); }
    private static Resource replacement(Resource source, String text) { return new Resource(source.source(), () -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))); }
    private static String read(Resource resource) throws java.io.IOException { try (var input = resource.open()) { return new String(input.readAllBytes(), StandardCharsets.UTF_8); } }
    private static Object field(Object owner, String name) throws ReflectiveOperationException { var f = owner.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(owner); }
    private static void require(boolean condition, String message) { if (!condition) { throw new IllegalStateException(message); } }
}
