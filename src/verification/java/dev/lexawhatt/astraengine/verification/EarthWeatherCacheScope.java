package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.lwjgl.opengl.GL11;

/** Scoped retained-source/private-cache comparison. No cache branch is compiled into normal consumer programs. */
final class EarthWeatherCacheScope implements AutoCloseable {
    enum Mode { ORIGINAL, BRANCH_OFF, BUILD, CACHED }
    private final ShaderInstance main, transport, resolve, nominal;
    private final ShaderInstance cachedMain, cachedTransport, cachedResolve, cachedNominal;
    private final String hashes;
    private ShaderInstance extracted;
    private CosmosRenderer renderer;
    private final Map<Mode, float[]> first = new java.util.EnumMap<>(Mode.class);
    private boolean closed;
    private Mode mode;
    private int bakeFrames, advancedFrames;
    private long bakeStarted, bakeCompleted;
    private long imageFailures;
    private Object initialReady;

    EarthWeatherCacheScope() throws IOException {
        var host = Minecraft.getInstance().getResourceManager();
        var resources = new LinkedHashMap<ResourceLocation, Resource>();
        var report = new StringBuilder();
        for (String name : new String[] {"cosmos_healthy", "earth_endpoint_clouds", "earth_endpoint_resolve", "earth_orbital_clouds"}) {
            Resource metadata = host.getResourceOrThrow(snapshot(name + ".json"));
            String original = read(metadata); var json = JsonParser.parseString(original).getAsJsonObject();
            var vertex = ResourceLocation.parse(json.get("vertex").getAsString());
            Resource vertexResource = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(vertex.getNamespace(), "shaders/core/" + vertex.getPath() + ".vsh"));
            String unique = "weather_original_" + name;
            json.addProperty("vertex", "astraengine_verify:" + unique); json.addProperty("fragment", "astraengine_verify:" + unique);
            resources.put(id(unique, ".json"), replacement(metadata, json.toString()));
            resources.put(id(unique, ".vsh"), vertexResource);
            Resource fragment = host.getResourceOrThrow(snapshot(name + ".fsh"));
            resources.put(id(unique, ".fsh"), fragment);
            report.append(name).append(" originalMetadataSHA=").append(hash(original)).append(" fragmentSHA=").append(hash(read(fragment))).append('\n');
        }
        Resource oldMain = host.getResourceOrThrow(snapshot("cosmos.fsh"));
        resources.put(ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/cosmos.fsh"), oldMain);
        report.append("originalSharedCosmosSHA=").append(hash(read(oldMain))).append('\n');
        for (String include : new String[] {"earth_clouds.glsl", "earth_cloud_weather.glsl", "cloud_density.glsl"}) {
            Resource retained = host.getResourceOrThrow(snapshot("includes/" + include));
            resources.put(ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/include/" + include), retained);
            report.append(include).append(" originalIncludeSHA=").append(hash(read(retained))).append('\n');
        }
        ResourceProvider provider = location -> resources.containsKey(location) ? Optional.of(resources.get(location)) : host.getResource(location);
        ResourceProvider cachedProvider = cacheProvider(host, report);
        ShaderInstance a = null, b = null, c = null, e = null;
        ShaderInstance f = null, g = null, h = null, i = null;
        try {
            a = load(provider, "cosmos_healthy"); b = load(provider, "earth_endpoint_clouds");
            c = load(provider, "earth_endpoint_resolve"); e = load(provider, "earth_orbital_clouds");
            f = loadCached(cachedProvider, "cosmos_healthy"); g = loadCached(cachedProvider, "earth_endpoint_clouds");
            h = loadCached(cachedProvider, "earth_endpoint_resolve"); i = loadCached(cachedProvider, "earth_orbital_clouds");
        } catch (IOException | RuntimeException failure) {
            if (a != null) { a.close(); } if (b != null) { b.close(); }
            if (c != null) { c.close(); } if (e != null) { e.close(); }
            if (f != null) { f.close(); } if (g != null) { g.close(); }
            if (h != null) { h.close(); } if (i != null) { i.close(); } throw failure;
        }
        main = a; transport = b; resolve = c; nominal = e;
        cachedMain = f; cachedTransport = g; cachedResolve = h; cachedNominal = i;
        hashes = report.toString();
    }
    long imageFailures() { return imageFailures; }
    String sourceHashes() { return hashes; }
    ShaderInstance extractedShader() { return extracted; }
    String disposeCache() throws ReflectiveOperationException {
        Object cache = field(renderer, "weatherSystems"), ready = field(cache, "ready"), pending = field(cache, "pending");
        int readyTexture = ready == null ? 0 : (int) field(field(ready, "target"), "texture");
        int pendingTexture = pending == null ? 0 : (int) field(field(pending, "target"), "texture");
        var close = cache.getClass().getDeclaredMethod("close"); close.setAccessible(true); close.invoke(cache);
        require(field(cache, "ready") == null && field(cache, "pending") == null, "Cache disposal retained a patch");
        require((readyTexture == 0 || !GL11.glIsTexture(readyTexture)) && (pendingTexture == 0 || !GL11.glIsTexture(pendingTexture)), "Cache disposal retained GL storage");
        return "Actual owner disposal PASS: ready/pending cleared and owned texture storage retired.\n";
    }
    void resetPose() { first.clear(); bakeFrames = 0; advancedFrames = 0; initialReady = null; bakeStarted = 0; bakeCompleted = 0; }

    void render(CosmosRenderer owner, Mode requested, Runnable draw) throws ReflectiveOperationException {
        require(!closed, "Weather cache scope is closed");
        require(dev.lexawhatt.astraengine.client.solar.SolarVisual.HEALTHY.equals(field(owner, "solar")), "Cache comparison requires the unchanged healthy source");
        renderer = owner; mode = requested;
        Object endpoint = field(owner, "endpointClouds"), legacy = field(owner, "orbitalClouds"), cache = field(owner, "weatherSystems");
        Field enabled = declared(owner.getClass(), "weatherSystemsEnabled");
        require(!enabled.getBoolean(owner), "Ordinary weather cache must remain disabled outside the scoped fixture draw");
        Field mainField = declared(owner.getClass(), "shader"), transportField = declared(endpoint.getClass(), "transport"), resolveField = declared(endpoint.getClass(), "resolve"), nominalField = declared(legacy.getClass(), "shader");
        Object a = mainField.get(owner), b = transportField.get(endpoint), c = resolveField.get(endpoint), e = nominalField.get(legacy);
        Object pendingBefore = field(cache, "pending"), readyBefore = field(cache, "ready");
        int before = pendingBefore == null ? 0 : (int) field(pendingBefore, "tile");
        if (requested == Mode.BUILD && bakeFrames == 0) { initialReady = readyBefore; bakeStarted = System.nanoTime(); }
        try {
            enabled.setBoolean(owner, requested == Mode.BUILD || requested == Mode.CACHED);
            if (requested == Mode.ORIGINAL) {
                mainField.set(owner, main); transportField.set(endpoint, transport); resolveField.set(endpoint, resolve); nominalField.set(legacy, nominal);
            } else {
                // Rejected cache code is reachable only through these privately owned verification programs.
                mainField.set(owner, cachedMain); transportField.set(endpoint, cachedTransport);
                resolveField.set(endpoint, cachedResolve); nominalField.set(legacy, cachedNominal);
            }
            draw.run(); extracted = (ShaderInstance) mainField.get(owner);
            require(extracted != null && extracted.getUniform("SolarLight") != null, "Missing completed source extraction");
            Object afterPending = field(cache, "pending"), afterReady = field(cache, "ready");
            if (requested == Mode.BUILD || requested == Mode.CACHED) {
                int after = afterPending != null ? (int) field(afterPending, "tile")
                        : afterReady != null && afterReady != readyBefore ? 45 : before;
                require(after - before >= 0 && after - before <= 1, "More than one weather tile advanced during one draw");
                if (after != before) { advancedFrames++; }
                if (afterReady != readyBefore && afterPending == null) { bakeCompleted = System.nanoTime(); }
                if (requested == Mode.BUILD) { bakeFrames++; }
                if (afterPending != null && initialReady != null) { require(afterReady == initialReady, "Recenter discarded complete old patch"); }
            }
        } finally {
            enabled.setBoolean(owner, false);
            try { mainField.set(owner, a); } finally {
                try { transportField.set(endpoint, b); } finally {
                    try { resolveField.set(endpoint, c); } finally { nominalField.set(legacy, e); }
                }
            }
        }
    }
    boolean ready() throws ReflectiveOperationException {
        if (renderer == null || extracted == null) { return false; }
        if (mode != Mode.CACHED) { return true; }
        Object cache = field(renderer, "weatherSystems"); return field(cache, "ready") != null && field(cache, "pending") == null;
    }
    boolean bakeComplete() throws ReflectiveOperationException {
        Object cache = field(renderer, "weatherSystems"); return field(cache, "pending") == null && field(cache, "ready") != null;
    }
    String capture(Path directory, String name) throws Exception {
        Object scene = field(field(renderer, "bloom"), "scene");
        int width = (int) field(scene, "width"), height = (int) field(scene, "height");
        var method = EarthEndpointVerification.class.getDeclaredMethod("readTexture", int.class, int.class, int.class, int.class, int.class); method.setAccessible(true);
        float[] pixels = (float[]) method.invoke(null, (int) field(scene, "texture"), width, height, GL11.GL_RGBA, 4);
        for (float value : pixels) { require(Float.isFinite(value), "Nonfinite cached scene"); }
        float[] old = mode == Mode.BUILD ? null : first.putIfAbsent(mode, pixels);
        if (old != null) { require(Arrays.equals(old, pixels), "Forward/reverse cache image changed"); }
        var report = new StringBuilder(name).append(" buildFrames=").append(bakeFrames).append(" advancedFrames=").append(advancedFrames).append(" reverseExact=").append(old != null).append('\n');
        if (mode == Mode.BUILD) { require(advancedFrames == 45 && bakeCompleted > bakeStarted, "Expected exactly45 new/recenter cache tiles");
            report.append("bakeLatencyMs=").append((bakeCompleted - bakeStarted) / 1e6).append(" recenter=").append(initialReady != null).append('\n'); }
        float[] original = first.get(Mode.ORIGINAL);
        if (original != null) {
            double max = 0, sum = 0;
            for (int i = 0; i < pixels.length; i++) { double error = Math.abs(pixels[i] - original[i]); max = Math.max(max, error); sum += error; }
            report.append(name).append(" originalLinearMeanAbs=").append(sum / pixels.length).append(" max=").append(max).append('\n');
            if (mode == Mode.CACHED) {
                int failedPixels = 0;
                for (int i = 0; i < pixels.length; i++) {
                    double tolerance = i % 4 == 3 ? 0.0 : .03 * Math.max(.03, Math.abs(original[i]));
                    if (Math.abs(pixels[i] - original[i]) > tolerance) { failedPixels++; }
                }
                report.append("cachedSceneChannelsOutside3percentWithPoint0009Floor=").append(failedPixels).append('\n');
                // Preserve the count before the scenario evaluates the aggregate acceptance.
                imageFailures += failedPixels;
            }
        }
        if (mode == Mode.CACHED) {
            Object cache = field(renderer, "weatherSystems"), patch = field(cache, "ready");
            int texture = (int) field(field(patch, "target"), "texture");
            require(texture > 0 && (int) field(cache, "resolution") == 512, "Production comparison must use actual512 cache");
            report.append(name).append(" cacheTexture=").append(texture).append(" bytesReady=8454272\n");
            for (String pass : new String[] {"transport", "resolve"}) {
                ShaderInstance program = pass.equals("transport") ? cachedTransport : cachedResolve;
                require(program.getUniform("EarthWeatherReady").getIntBuffer().get(0) == 1, "Endpoint consumer is missing the ready cache: " + pass);
                var samplers = declared(ShaderInstance.class, "samplerMap");
                require(((java.util.Map<?, ?>) samplers.get(program)).get("EarthWeatherSystems").equals(texture), "Endpoint consumer borrowed a different cache");
            }
        }
        return report.toString();
    }
    private static ResourceProvider cacheProvider(ResourceProvider host, StringBuilder report) throws IOException {
        var resources = new LinkedHashMap<ResourceLocation, Resource>();
        var cacheMetadata = JsonParser.parseString(read(host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(
                "astraengine", "shaders/core/earth_weather_cache.json")))).getAsJsonObject();
        for (String name : new String[] {"cosmos_healthy", "earth_endpoint_clouds", "earth_endpoint_resolve", "earth_orbital_clouds"}) {
            ResourceLocation originalId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/" + name + ".json");
            Resource metadata = host.getResourceOrThrow(originalId);
            var json = JsonParser.parseString(read(metadata)).getAsJsonObject();
            String unique = "weather_cached_" + name;
            var vertex = ResourceLocation.parse(json.get("vertex").getAsString());
            Resource vertexResource = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(
                    vertex.getNamespace(), "shaders/core/" + vertex.getPath() + ".vsh"));
            var fragmentId = ResourceLocation.parse(json.get("fragment").getAsString());
            Resource fragment = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(
                    fragmentId.getNamespace(), "shaders/core/" + fragmentId.getPath() + ".fsh"));
            String code = read(fragment);
            require(!code.contains("#define EARTH_WEATHER_CACHE"), "Normal consumer must exclude cache at compile time");
            String macros = "#define EARTH_WEATHER_CACHE\n";
            if (name.equals("cosmos_healthy")) {
                macros += "#define EARTH_WEATHER_EXTERNAL_SAMPLER\n#define EarthWeatherSystems EarthHeightTile1\n";
            } else {
                var sampler = new com.google.gson.JsonObject(); sampler.addProperty("name", "EarthWeatherSystems");
                json.getAsJsonArray("samplers").add(sampler);
            }
            code = code.replace("#version 150", "#version 150\n" + macros);
            for (var entry : cacheMetadata.getAsJsonArray("uniforms")) {
                if (entry.getAsJsonObject().get("name").getAsString().startsWith("EarthWeather")) {
                    json.getAsJsonArray("uniforms").add(entry.deepCopy());
                }
            }
            var ready = new com.google.gson.JsonObject();
            ready.addProperty("name", "EarthWeatherReady"); ready.addProperty("type", "int"); ready.addProperty("count", 1);
            ready.add("values", JsonParser.parseString("[0]")); json.getAsJsonArray("uniforms").add(ready);
            json.addProperty("vertex", "astraengine_verify:" + unique); json.addProperty("fragment", "astraengine_verify:" + unique);
            resources.put(id(unique, ".json"), replacement(metadata, json.toString()));
            resources.put(id(unique, ".vsh"), vertexResource);
            resources.put(id(unique, ".fsh"), replacement(fragment, code));
            report.append(name).append(" privateCacheMetadataSHA=").append(hash(json.toString()))
                    .append(" fragmentSHA=").append(hash(code)).append('\n');
        }
        return location -> resources.containsKey(location) ? Optional.of(resources.get(location)) : host.getResource(location);
    }

    private static ShaderInstance loadCached(ResourceProvider provider, String name) throws IOException {
        return new ShaderInstance(provider, ResourceLocation.fromNamespaceAndPath("astraengine_verify", "weather_cached_" + name),
                DefaultVertexFormat.POSITION);
    }
    private static ShaderInstance load(ResourceProvider provider, String name) throws IOException { return new ShaderInstance(provider, ResourceLocation.fromNamespaceAndPath("astraengine_verify", "weather_original_" + name), DefaultVertexFormat.POSITION); }
    private static ResourceLocation id(String name, String extension) { return ResourceLocation.fromNamespaceAndPath("astraengine_verify", "shaders/core/" + name + extension); }
    private static ResourceLocation snapshot(String name) { return ResourceLocation.fromNamespaceAndPath("astraengine_verify", "weather_cache_original/" + name); }
    private static Resource replacement(Resource original, String text) { return new Resource(original.source(), () -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))); }
    private static String read(Resource r) throws IOException { try (var input = r.open()) { return new String(input.readAllBytes(), StandardCharsets.UTF_8); } }
    private static String hash(String value) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); } }
    private static Field declared(Class<?> type, String name) throws ReflectiveOperationException { var f = type.getDeclaredField(name); f.setAccessible(true); return f; }
    private static Object field(Object owner, String name) throws ReflectiveOperationException { return declared(owner.getClass(), name).get(owner); }
    private static void require(boolean condition, String message) { if (!condition) { throw new IllegalStateException(message); } }
    @Override public void close() { if (closed) { return; } closed = true; main.close(); transport.close(); resolve.close(); nominal.close();
        cachedMain.close(); cachedTransport.close(); cachedResolve.close(); cachedNominal.close(); first.clear(); }
}
