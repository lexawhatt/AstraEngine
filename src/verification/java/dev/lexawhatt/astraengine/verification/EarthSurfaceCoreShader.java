package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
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

/** Owned surface-path oracle. The only runtime switch changes eligibility for an already opaque core. */
final class EarthSurfaceCoreShader extends ShaderInstance {
    enum Mode { HOST_ONLY, REGISTERED, DISABLED, ENABLED, PREDICATE }
    private static final String NAME = "earth_surface_core_context_probe";
    private final Field rendererShader;
    private final String hashes;
    private Mode mode;
    private boolean capturedEndpoint;
    private int appliedContext = -1;

    EarthSurfaceCoreShader() throws IOException, ReflectiveOperationException {
        this(shaderField(), provider());
    }

    private EarthSurfaceCoreShader(Field field, Generated generated) throws IOException {
        super(generated.provider(), id(NAME), DefaultVertexFormat.POSITION);
        rendererShader = field; hashes = generated.hashes();
    }

    String sourceHashes() { return hashes; }
    boolean capturedEndpoint() { return capturedEndpoint; }
    int appliedContext() { return appliedContext; }

    void render(CosmosRenderer renderer, Mode mode, Runnable draw) throws IllegalAccessException {
        capturedEndpoint = false;
        appliedContext = -1;
        if (mode == Mode.HOST_ONLY) { return; }
        if (mode == Mode.REGISTERED) {
            draw.run();
            appliedContext = EarthCoreShader.appliedNativeContext((ShaderInstance) rendererShader.get(renderer));
            return;
        }
        Object borrowed = rendererShader.get(renderer);
        this.mode = mode; rendererShader.set(renderer, this);
        try { draw.run(); } finally { rendererShader.set(renderer, borrowed); }
    }

    @Override public void apply() {
        var capture = getUniform("EarthEndpointCapture");
        capturedEndpoint |= capture != null && capture.getIntBuffer().get(0) == 1;
        safeGetUniform("EarthCoreNativeContext").set(mode == Mode.ENABLED || mode == Mode.PREDICATE ? 1 : 0);
        appliedContext = EarthCoreShader.appliedNativeContext(this);
        safeGetUniform("VerificationPredicate").set(mode == Mode.PREDICATE ? 1 : 0);
        super.apply();
    }

    private static Generated provider() throws IOException {
        var host = Minecraft.getInstance().getResourceManager();
        var fragmentId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/cosmos.fsh");
        var metadataId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/cosmos.json");
        String current = read(host, fragmentId);
        String retained = EarthCoreShader.retainedCoreSource(current);
        int start = retained.indexOf("// Conservative opaque Earth core:"), end = retained.indexOf("void main()", start);
        require(start >= 0 && end > start, "Expected existing opaque-core block");
        require(hash(retained.substring(start, end)).equals("d077cfaa898b4df15d63a32cc3e81b300b1e96303a38feb87f80595510533fbe"),
                "Surface qualification must retain the exact original100km geometry predicate");
        require(current.contains("if (discCoverage == 1.0) {\n            color = surface;\n            bloomWeight = surfaceBloom;"),
                "Surface qualification requires explicit fully opaque source assignment");
        require(current.contains("uniform int EarthEndpointCapture;") && current.contains("gl_FragDepth = earthEndpointDepth;"),
                "Surface qualifier must be explicitly rebased if the endpoint main output changes");
        String source = replace(current, "#version 150", "#version 150\n#define ASTRA_QUIET_SOLAR\n#define ASTRA_CANONICAL_SOL\n"
                + "uniform int VerificationPredicate;\n"
                + "vec2 VerificationEarthGeometry = vec2(-1.0);\nbool VerificationCore = false;\n"
                + "bool VerificationBackgroundEvaluated = false;");
        // Execute the actual production clauses; apply() selects only their context0/1 input.
        // The retained reversal above independently pins every underlying geometric margin.
        source = replace(source, "    return galacticSky(ray, pixelAngle, derivativeStars);",
                "    VerificationBackgroundEvaluated = true;\n    return galacticSky(ray, pixelAngle, derivativeStars);");
        source = replace(source, "vec3 color = earthOpaqueCore(ray, pixelAngle) ?",
                "VerificationCore = earthOpaqueCore(ray, pixelAngle);\n    vec3 color = VerificationCore ?");
        String marker = "    float atmosphereRadius = radius * (1.0 + parameters.y * 0.035);";
        source = replace(source, marker,
                "    if (BodyGeography[index].x > 1.5 && BodyGeography[index].x < 2.5 && kind == 3) {\n"
                        + "        VerificationEarthGeometry = vec2(hit, discCoverage);\n    }\n" + marker);
        int close = source.lastIndexOf('}');
        source = source.substring(0, close)
                + "    if (VerificationPredicate != 0) { fragColor = vec4(VerificationCore ? 1.0 : 0.0,\n"
                + "            VerificationEarthGeometry.x > 0.0 ? 1.0 : 0.0,\n"
                + "            VerificationEarthGeometry.y == 1.0 ? 1.0 : 0.0,\n"
                + "            VerificationBackgroundEvaluated ? 1.0 : 0.0); }\n" + source.substring(close);
        var json = JsonParser.parseString(read(host, metadataId)).getAsJsonObject();
        var vertexId = ResourceLocation.parse(json.get("vertex").getAsString());
        var vertex = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(vertexId.getNamespace(),
                "shaders/core/" + vertexId.getPath() + ".vsh"));
        byte[] vertexCode;
        try (var input = vertex.open()) { vertexCode = input.readAllBytes(); }
        json.addProperty("fragment", "astraengine_verify:" + NAME);
        json.addProperty("vertex", "astraengine_verify:" + NAME);
        addUniform(json, "VerificationPredicate");
        var fragment = host.getResourceOrThrow(fragmentId); var metadata = host.getResourceOrThrow(metadataId);
        byte[] code = source.getBytes(StandardCharsets.UTF_8), definition = json.toString().getBytes(StandardCharsets.UTF_8);
        ResourceProvider provider = location -> {
            if (location.equals(id("shaders/core/" + NAME + ".vsh"))) {
                return Optional.of(new Resource(vertex.source(), () -> new ByteArrayInputStream(vertexCode)));
            }
            if (location.equals(id("shaders/core/" + NAME + ".fsh"))) {
                return Optional.of(new Resource(fragment.source(), () -> new ByteArrayInputStream(code)));
            }
            if (location.equals(id("shaders/core/" + NAME + ".json"))) {
                return Optional.of(new Resource(metadata.source(), () -> new ByteArrayInputStream(definition)));
            }
            return host.getResource(location);
        };
        return new Generated(provider, "currentCosmos=" + hash(current) + " retainedCoreSource=" + hash(retained)
                + " actualProgram=" + hash(source)
                + " eligibility=production-native-context disabledRetainsOriginal100kmAndSurfaceExclusions=true");
    }

    private static Field shaderField() throws ReflectiveOperationException {
        var field = CosmosRenderer.class.getDeclaredField("shader"); field.setAccessible(true); return field;
    }

    private static String read(ResourceProvider provider, ResourceLocation id) throws IOException {
        try (var input = provider.getResourceOrThrow(id).open()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void addUniform(JsonObject json, String name) {
        var uniform = new JsonObject(); uniform.addProperty("name", name); uniform.addProperty("type", "int");
        uniform.addProperty("count", 1); var values = new JsonArray(); values.add(0); uniform.add("values", values);
        json.getAsJsonArray("uniforms").add(uniform);
    }

    private static String replace(String source, String token, String replacement) {
        int at = source.indexOf(token);
        require(at >= 0 && source.indexOf(token, at + token.length()) < 0, "Expected unique token: " + token);
        return source.substring(0, at) + replacement + source.substring(at + token.length());
    }

    private static String hash(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }

    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("astraengine_verify", path); }
    private static void require(boolean valid, String message) { if (!valid) { throw new IllegalStateException(message); } }
    private record Generated(ResourceProvider provider, String hashes) { }
}
