package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;

/** Private healthy-source specialization for matched-image occupancy attribution; never an event renderer. */
final class HealthySolarShader extends ShaderInstance {
    private final Field rendererShader;
    private final String sourceHashes;

    HealthySolarShader(boolean quiet) throws IOException, ReflectiveOperationException {
        this(rendererField(), provider(quiet), quiet);
    }

    private HealthySolarShader(Field field, Generated source, boolean quiet) throws IOException {
        super(source.provider(), id(quiet ? "healthy_solar_cost" : "full_solar_cost"), DefaultVertexFormat.POSITION);
        rendererShader = field; sourceHashes = source.hashes();
    }

    String sourceHashes() { return sourceHashes; }

    /** Borrows only for the supplied normal production renderer call, restoring even on failure. */
    void render(CosmosRenderer renderer, Runnable draw) throws IllegalAccessException {
        Object borrowed = rendererShader.get(renderer); rendererShader.set(renderer, this);
        try { draw.run(); } finally { rendererShader.set(renderer, borrowed); }
    }

    @Override public void apply() {
        var evolution = getUniform("Evolution").getFloatBuffer();
        var source = getUniform("SolarLight").getFloatBuffer();
        require(getUniform("EvolutionIndex").getIntBuffer().get(0) >= 0
                && evolution.get(0) == 0 && evolution.get(1) == 0 && evolution.get(2) < 0 && evolution.get(3) == 0
                && source.get(0) == 1 && source.get(1) == 0 && source.get(2) == 1,
                "Healthy specialization requires the Sol primary and no diagnostic event or depleted source");
        super.apply();
    }

    private static Generated provider(boolean quiet) throws IOException {
        String name = quiet ? "healthy_solar_cost" : "full_solar_cost";
        var host = Minecraft.getInstance().getResourceManager();
        var fragmentId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/cosmos.fsh");
        var metadataId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/cosmos.json");
        var solarId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/include/solar.glsl");
        var fragment = host.getResourceOrThrow(fragmentId);
        var metadata = host.getResourceOrThrow(metadataId);
        var solar = host.getResourceOrThrow(solarId);
        String cosmosSource = read(fragment), metadataSource = read(metadata), original = read(solar);
        require(original.contains("#ifndef ASTRA_QUIET_SOLAR"), "Shared solar source must provide the quiet specialization");
        String quietCosmos = quiet ? replaceOne(cosmosSource, "#version 150",
                "#version 150\n#define ASTRA_QUIET_SOLAR") : cosmosSource;
        var json = JsonParser.parseString(metadataSource).getAsJsonObject();
        var vertexName = ResourceLocation.parse(json.get("vertex").getAsString());
        var vertex = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(vertexName.getNamespace(),
                "shaders/core/" + vertexName.getPath() + ".vsh"));
        byte[] vertexBytes;
        try (var input = vertex.open()) { vertexBytes = input.readAllBytes(); }
        json.addProperty("vertex", "astraengine_verify:" + name);
        json.addProperty("fragment", "astraengine_verify:" + name);
        byte[] fragmentBytes = quietCosmos.getBytes(StandardCharsets.UTF_8);
        byte[] metadataBytes = json.toString().getBytes(StandardCharsets.UTF_8);
        ResourceProvider provider = location -> {
            if (location.equals(id("shaders/core/" + name + ".vsh"))) {
                return Optional.of(new Resource(vertex.source(), () -> new ByteArrayInputStream(vertexBytes)));
            }
            if (location.equals(id("shaders/core/" + name + ".fsh"))) {
                return Optional.of(new Resource(fragment.source(), () -> new ByteArrayInputStream(fragmentBytes)));
            }
            if (location.equals(id("shaders/core/" + name + ".json"))) {
                return Optional.of(new Resource(metadata.source(), () -> new ByteArrayInputStream(metadataBytes)));
            }
            return host.getResource(location);
        };
        return new Generated(provider, "cosmos=" + hash(cosmosSource) + " cosmosHealthy=" + hash(quietCosmos)
                + " solarFull=" + hash(original)
                + " quiet=" + quiet + " exactSharedHealthyBranch=true");
    }

    private static String replaceOne(String text, String old, String replacement) {
        int index = text.indexOf(old);
        require(index >= 0 && text.indexOf(old, index + old.length()) < 0, "Expected unique healthy specialization token");
        return text.substring(0, index) + replacement + text.substring(index + old.length());
    }
    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("astraengine_verify", path); }
    private static String read(Resource resource) throws IOException {
        try (var input = resource.open()) { return new String(input.readAllBytes(), StandardCharsets.UTF_8); }
    }
    private static Field rendererField() throws ReflectiveOperationException {
        var field = CosmosRenderer.class.getDeclaredField("shader"); field.setAccessible(true); return field;
    }
    private static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException exception) { throw new IllegalStateException("SHA-256 is required", exception); }
    }
    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalStateException(message); }
    }
    private record Generated(ResourceProvider provider, String hashes) { }
}
