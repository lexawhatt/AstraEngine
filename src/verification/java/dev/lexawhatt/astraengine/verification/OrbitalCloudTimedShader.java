package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

/** Exact-source verification clone; timestamp pairs may surround the cloud draw inside whole-Cosmos elapsed queries. */
final class OrbitalCloudTimedShader extends ShaderInstance {
    private final Field passField;
    private final ArrayDeque<int[]> pending = new ArrayDeque<>();
    private final List<Double> samples = new ArrayList<>();
    private boolean measuring;
    private int[] active;

    OrbitalCloudTimedShader() throws IOException, ReflectiveOperationException {
        super(provider(), ResourceLocation.fromNamespaceAndPath("astraengine_verify", "orbital_cloud_timed"),
                DefaultVertexFormat.POSITION);
        passField = CosmosRenderer.class.getDeclaredField("orbitalClouds");
        passField.setAccessible(true);
    }

    private static ResourceProvider provider() throws IOException {
        var host = Minecraft.getInstance().getResourceManager();
        var fragment = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/earth_orbital_clouds.fsh"));
        var metadata = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/earth_orbital_clouds.json"));
        byte[] code;
        try (var input = fragment.open()) { code = input.readAllBytes(); }
        com.google.gson.JsonObject json;
        try (var input = metadata.openAsReader()) { json = JsonParser.parseReader(input).getAsJsonObject(); }
        // ShaderInstance.close releases cached Program objects: both stages must be probe-owned.
        var vertexName = ResourceLocation.parse(json.get("vertex").getAsString());
        var vertex = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(vertexName.getNamespace(),
                "shaders/core/" + vertexName.getPath() + ".vsh"));
        byte[] vertexCode;
        try (var input = vertex.open()) { vertexCode = input.readAllBytes(); }
        json.addProperty("vertex", "astraengine_verify:orbital_cloud_timed");
        json.addProperty("fragment", "astraengine_verify:orbital_cloud_timed");
        byte[] definition = json.toString().getBytes(StandardCharsets.UTF_8);
        return id -> {
            if (id.equals(ResourceLocation.fromNamespaceAndPath("astraengine_verify", "shaders/core/orbital_cloud_timed.json"))) {
                return Optional.of(new Resource(metadata.source(), () -> new ByteArrayInputStream(definition)));
            }
            if (id.equals(ResourceLocation.fromNamespaceAndPath("astraengine_verify", "shaders/core/orbital_cloud_timed.fsh"))) {
                return Optional.of(new Resource(fragment.source(), () -> new ByteArrayInputStream(code)));
            }
            if (id.equals(ResourceLocation.fromNamespaceAndPath("astraengine_verify", "shaders/core/orbital_cloud_timed.vsh"))) {
                return Optional.of(new Resource(vertex.source(), () -> new ByteArrayInputStream(vertexCode)));
            }
            return host.getResource(id);
        };
    }

    void render(CosmosRenderer renderer, boolean separated, Runnable draw) throws ReflectiveOperationException {
        Object pass = passField.get(renderer);
        Field shader = pass.getClass().getDeclaredField("shader"); shader.setAccessible(true);
        Object original = shader.get(pass);
        shader.set(pass, separated ? this : null);
        try (var endpointScope = new EndpointCloudScope(renderer)) { draw.run(); }
        finally { shader.set(pass, original); }
    }

    void measuring(boolean value) { measuring = value; }

    @Override public void apply() {
        super.apply();
        collect();
        if (measuring && pending.size() < 64 && samples.size() + pending.size() < 2048) {
            active = new int[] {GL15.glGenQueries(), GL15.glGenQueries()};
            GL33.glQueryCounter(active[0], GL33.GL_TIMESTAMP);
        }
    }

    @Override public void clear() {
        if (active != null) {
            GL33.glQueryCounter(active[1], GL33.GL_TIMESTAMP);
            pending.addLast(active); active = null;
        }
        super.clear();
    }

    List<Double> samples() { collect(); return List.copyOf(samples); }

    private void collect() {
        while (!pending.isEmpty() && GL15.glGetQueryObjecti(pending.getFirst()[1], GL15.GL_QUERY_RESULT_AVAILABLE) != 0) {
            int[] pair = pending.removeFirst();
            long first = GL33.glGetQueryObjectui64(pair[0], GL15.GL_QUERY_RESULT);
            long last = GL33.glGetQueryObjectui64(pair[1], GL15.GL_QUERY_RESULT);
            samples.add((last - first) / 1e6);
            GL15.glDeleteQueries(pair[0]); GL15.glDeleteQueries(pair[1]);
        }
    }

    void resetSamples() {
        while (!pending.isEmpty()) {
            int[] pair = pending.removeFirst(); GL15.glDeleteQueries(pair[0]); GL15.glDeleteQueries(pair[1]);
        }
        samples.clear();
    }

    @Override public void close() {
        if (active != null) {
            GL15.glDeleteQueries(active[0]); GL15.glDeleteQueries(active[1]); active = null;
        }
        resetSamples();
        super.close();
    }
}
