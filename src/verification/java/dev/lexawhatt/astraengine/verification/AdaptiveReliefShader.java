package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.solar.SolarVisual;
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

/** One private shader selects retained8 or adaptive32->8 bounds groups without changing any original sample. */
final class AdaptiveReliefShader extends ShaderInstance {
    enum Mode { REGISTERED, RETAINED_8, ADAPTIVE_32 }
    private final Field sourceField;
    private final String hashes;
    private Mode mode;
    private ShaderInstance extracted;

    AdaptiveReliefShader() throws IOException, ReflectiveOperationException { this(program(), sourceField()); }
    private AdaptiveReliefShader(Program program, Field field) throws IOException {
        super(program.provider(), id("adaptive_relief"), DefaultVertexFormat.POSITION);
        hashes = program.hashes();
        sourceField = field;
    }

    private static Field sourceField() throws ReflectiveOperationException {
        var field = CosmosRenderer.class.getDeclaredField("shader");
        field.setAccessible(true);
        return field;
    }

    /** Actual frame inputs, excluding only the private grouping selector. Called outside timed windows. */
    String inputFingerprint(CosmosRenderer renderer) throws ReflectiveOperationException {
        ShaderInstance shader = extractedShader();
        var text = new StringBuilder();
        for (String name : new String[] {"InverseViewProjection", "ScreenSize", "EarthInverseRotation",
                "CloudPlanet", "CloudNoiseLayout", "EarthCloudParams", "CloudWind", "CloudLayer", "EarthCloudSun",
                "AtmosphereObserver", "EarthOpticsRadius", "SurfaceHorizon", "Time", "Seed", "GalaxySeed",
                "Exposure", "ReliefBudget", "Evolution", "SolarLight", "ContinentalUp", "ContinentalEast",
                "ContinentalSouth", "ContinentalSpacing"}) {
            appendFloat(text, shader, name);
        }
        for (String name : new String[] {"Detail", "CalendarEarth", "AtmosphereBodyIndex", "EvolutionIndex",
                "LensIndex", "BodyCount", "ContinentalEarth", "EarthOpticsReady", "ContinentalBoundsReady",
                "ContinentalTilesReady", "OrbitalEditsReady", "EarthEndpointCapture", "OrbitalCloudReady"}) {
            var uniform = shader.getUniform(name);
            text.append(name).append('=').append(uniform == null ? "inactive" : uniform.getIntBuffer().get(0)).append(';');
        }
        int count = shader.getUniform("BodyCount").getIntBuffer().get(0);
        for (int i = 0; i < count; i++) {
            for (String name : new String[] {"BodyDirectionRadius", "BodyColorKind", "BodySurface", "BodyLightTilt",
                    "BodySpin", "BodyGeography", "BodyDistanceRatio", "BodyAtmosphereModel"}) {
                appendFloat(text, shader, name + "[" + i + "]");
            }
            text.append("seed").append(i).append('=').append(shader.getUniform("BodyGeographySeed[" + i + "]").getIntBuffer().get(0));
        }
        var terrain = field(renderer, "continental");
        text.append("globe=").append(field(terrain, "globe"))
                .append("tiles=").append(java.util.Arrays.toString((int[]) field(terrain, "tiles")))
                .append("noise=").append(field(field(renderer, "cloudNoise"), "texture"))
                .append("optics=").append(field(field(renderer, "atmosphereOptics"), "texture"));
        return hash(text.toString());
    }

    private static void appendFloat(StringBuilder text, ShaderInstance shader, String name) {
        var uniform = shader.getUniform(name);
        text.append(name).append('=');
        if (uniform == null) { text.append("inactive;"); return; }
        var values = uniform.getFloatBuffer();
        for (int i = 0; i < values.capacity(); i++) { text.append(Float.floatToRawIntBits(values.get(i))).append(','); }
        text.append(';');
    }

    String sourceHashes() { return hashes; }
    ShaderInstance extractedShader() { return extracted; }

    void render(CosmosRenderer renderer, Mode requested, Runnable draw) throws ReflectiveOperationException {
        require(SolarVisual.HEALTHY.equals(field(renderer, "solar")), "Adaptive relief comparison requires actual healthy Sol source");
        Object previous = sourceField.get(renderer);
        require(previous == field(renderer, "fullShader") || previous == field(renderer, "healthyShader"),
                "Adaptive relief cannot replace another private source program");
        mode = requested;
        try {
            if (requested != Mode.REGISTERED) { sourceField.set(renderer, this); }
            draw.run();
            extracted = (ShaderInstance) sourceField.get(renderer);
        } finally { sourceField.set(renderer, previous); }
    }

    @Override public void apply() {
        safeGetUniform("VerificationAdaptiveGroups").set(mode == Mode.ADAPTIVE_32 ? 1 : 0);
        super.apply();
    }

    /** Exact reviewed block substitution; all bounds equations, floors and original march samples remain verbatim. */
    static String adaptive(String source) {
        return once(source, RETAINED, ADAPTIVE);
    }

    private static Program program() throws IOException {
        var host = Minecraft.getInstance().getResourceManager();
        Resource fragment = host.getResourceOrThrow(asset("shaders/core/cosmos.fsh"));
        Resource metadata = host.getResourceOrThrow(asset("shaders/core/cosmos_healthy.json"));
        String original = read(fragment), jsonText = read(metadata);
        String wrapper = read(host.getResourceOrThrow(asset("shaders/core/cosmos_healthy.fsh")));
        require(wrapper.contains("#define ASTRA_QUIET_SOLAR") && wrapper.contains("#define ASTRA_CANONICAL_SOL")
                && wrapper.contains("astraengine:cosmos.fsh"), "Registered healthy source specialization changed");
        String candidate = adaptive(original);
        candidate = once(candidate, "int lastIndex = min(stepIndex + 31, steps);",
                "int lastIndex = min(stepIndex + (VerificationAdaptiveGroups != 0 ? 31 : 7), steps);");
        candidate = once(candidate, "#version 150", "#version 150\n#define ASTRA_QUIET_SOLAR\n#define ASTRA_CANONICAL_SOL\nuniform int VerificationAdaptiveGroups;");
        JsonObject json = JsonParser.parseString(jsonText).getAsJsonObject();
        ResourceLocation vertexId = ResourceLocation.parse(json.get("vertex").getAsString());
        Resource vertex = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(vertexId.getNamespace(),
                "shaders/core/" + vertexId.getPath() + ".vsh"));
        String vertexText = read(vertex);
        json.addProperty("vertex", "astraengine_verify:adaptive_relief");
        json.addProperty("fragment", "astraengine_verify:adaptive_relief");
        var uniform = new JsonObject(); uniform.addProperty("name", "VerificationAdaptiveGroups");
        uniform.addProperty("type", "int"); uniform.addProperty("count", 1);
        var values = new JsonArray(); values.add(0); uniform.add("values", values);
        json.getAsJsonArray("uniforms").add(uniform);
        byte[] shaderBytes = candidate.getBytes(StandardCharsets.UTF_8), jsonBytes = json.toString().getBytes(StandardCharsets.UTF_8);
        byte[] vertexBytes = vertexText.getBytes(StandardCharsets.UTF_8);
        ResourceProvider provider = at -> {
            if (at.equals(id("shaders/core/adaptive_relief.fsh"))) { return Optional.of(replace(fragment, shaderBytes)); }
            if (at.equals(id("shaders/core/adaptive_relief.json"))) { return Optional.of(replace(metadata, jsonBytes)); }
            if (at.equals(id("shaders/core/adaptive_relief.vsh"))) { return Optional.of(replace(vertex, vertexBytes)); }
            return host.getResource(at);
        };
        return new Program(provider, "adaptiveRelief currentCosmosSHA256=" + hash(original)
                + " metadataSHA256=" + hash(jsonText) + " wrapperSHA256=" + hash(wrapper)
                + " privateSHA256=" + hash(candidate) + " retainedBlockSHA256=" + hash(RETAINED)
                + " adaptiveBlockSHA256=" + hash(ADAPTIVE) + "\n");
    }

    private static final String RETAINED = """
                    int lastIndex = min(stepIndex + 7, steps);
                    float firstFraction = float(stepIndex) / float(steps);
                    float lastFraction = float(lastIndex) / float(steps);
                    float firstTravel = mix(start, finish, start < 1.0 ? firstFraction * firstFraction : firstFraction);
                    float lastTravel = mix(start, finish, start < 1.0 ? lastFraction * lastFraction : lastFraction);
                    if (continentalEmptyInterval(bodyIndex, up * distanceMeters, fixedRay, altitude, radiusMeters,
                            along, firstTravel, lastTravel)) {
        """;
    private static final String ADAPTIVE = """
                    int lastIndex = min(stepIndex + 31, steps);
                    float firstFraction = float(stepIndex) / float(steps);
                    float lastFraction = float(lastIndex) / float(steps);
                    float firstTravel = mix(start, finish, start < 1.0 ? firstFraction * firstFraction : firstFraction);
                    float lastTravel = mix(start, finish, start < 1.0 ? lastFraction * lastFraction : lastFraction);
                    bool empty = continentalEmptyInterval(bodyIndex, up * distanceMeters, fixedRay, altitude, radiusMeters,
                            along, firstTravel, lastTravel);
                    if (!empty && lastIndex > stepIndex + 7) {
                        lastIndex = min(stepIndex + 7, steps);
                        lastFraction = float(lastIndex) / float(steps);
                        lastTravel = mix(start, finish, start < 1.0 ? lastFraction * lastFraction : lastFraction);
                        empty = continentalEmptyInterval(bodyIndex, up * distanceMeters, fixedRay, altitude, radiusMeters,
                                along, firstTravel, lastTravel);
                    }
                    if (empty) {
        """;

    private static String once(String source, String old, String replacement) {
        int at = source.indexOf(old);
        require(at >= 0 && source.indexOf(old, at + old.length()) < 0, "Adaptive source anchor changed: " + old);
        return source.substring(0, at) + replacement + source.substring(at + old.length());
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("astraengine_verify", path); }
    private static ResourceLocation asset(String path) { return ResourceLocation.fromNamespaceAndPath("astraengine", path); }
    private static Resource replace(Resource source, byte[] bytes) { return new Resource(source.source(), () -> new ByteArrayInputStream(bytes)); }
    private static String read(Resource resource) throws IOException { try (var in = resource.open()) { return new String(in.readAllBytes(), StandardCharsets.UTF_8); } }
    private static Object field(Object owner, String name) throws ReflectiveOperationException { var f = owner.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(owner); }
    private static void require(boolean value, String message) { if (!value) { throw new IllegalStateException(message); } }
    private record Program(ResourceProvider provider, String hashes) { }
}
