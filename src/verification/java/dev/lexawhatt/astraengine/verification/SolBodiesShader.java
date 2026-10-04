package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.cosmos.CelestialBody;
import dev.lexawhatt.astraengine.cosmos.CosmosGenerator;
import dev.lexawhatt.astraengine.cosmos.CosmosSystem;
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

/** Private quiet-only versus canonical-Sol clones, independent of the registered selection. */
final class SolBodiesShader extends ShaderInstance {
    private final Field rendererShader;
    private final String sourceHashes;

    SolBodiesShader(boolean specialized) throws IOException, ReflectiveOperationException {
        this(rendererField(), provider(specialized), specialized);
    }

    private SolBodiesShader(Field field, Generated source, boolean specialized) throws IOException {
        super(source.provider(), id(specialized ? "sol_bodies_narrow" : "sol_bodies_reference"), DefaultVertexFormat.POSITION);
        rendererShader = field; sourceHashes = source.hashes();
    }

    String sourceHashes() { return sourceHashes; }

    /** Borrows only for the supplied normal production renderer call, restoring even on failure. */
    void render(CosmosRenderer renderer, CosmosSystem system, Runnable draw) throws IllegalAccessException {
        require(system.equals(CosmosGenerator.sol()) && system.bodies().stream().noneMatch(body ->
                body.kind() == CelestialBody.Kind.BLACK_HOLE || body.kind() == CelestialBody.Kind.PULSAR),
                "Sol branch candidate requires the exact canonical descriptor without compact bodies");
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
        var lens = getUniform("LensIndex");
        require(lens != null && lens.getIntBuffer().get(0) < 0,
                "Sol branch candidate must not receive a gravitational lens");
        int count = getUniform("BodyCount").getIntBuffer().get(0);
        require(count > 0 && count <= 12, "Sol branch candidate received an invalid body count");
        for (int i = 0; i < count; i++) {
            var material = getUniform("BodyColorKind[" + i + "]");
            require(material != null, "Sol branch candidate lacks an uploaded body material");
            int kind = Math.round(material.getFloatBuffer().get(3));
            require(kind != 1 && kind != 6, "Sol branch candidate received a compact-body material");
        }
        super.apply();
    }

    private static Generated provider(boolean specialized) throws IOException {
        String name = specialized ? "sol_bodies_narrow" : "sol_bodies_reference";
        var host = Minecraft.getInstance().getResourceManager();
        var fragmentId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/cosmos.fsh");
        var metadataId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/cosmos.json");
        var solarId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/include/solar.glsl");
        var fragment = host.getResourceOrThrow(fragmentId);
        var metadata = host.getResourceOrThrow(metadataId);
        var solar = host.getResourceOrThrow(solarId);
        String cosmosSource = read(fragment), metadataSource = read(metadata), original = read(solar);
        require(original.contains("#ifndef ASTRA_QUIET_SOLAR"), "Shared solar source must provide the quiet specialization");
        var hole = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(
                "astraengine", "shaders/include/black_hole.glsl"));
        String holeSource = read(hole);
        require(cosmosSource.contains("#ifndef ASTRA_CANONICAL_SOL")
                && holeSource.contains("#ifndef ASTRA_CANONICAL_SOL"),
                "Shared source must provide the canonical Sol specialization");
        String defines = "#version 150\n#define ASTRA_QUIET_SOLAR"
                + (specialized ? "\n#define ASTRA_CANONICAL_SOL" : "");
        String quietCosmos = replaceOne(cosmosSource, "#version 150", defines);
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
                + " blackHole=" + hash(holeSource) + " specialized=" + specialized
                + " healthySourceBoth=true compactBodyPathsExcluded=" + specialized);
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
