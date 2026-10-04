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
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;

/** Private paired material calibration; borrows both scene and cloud programs for one actual draw. */
final class MaterialCalibrationShader implements AutoCloseable {
    enum Mode { REGISTERED, CURRENT_PRODUCTION, BOUNDED_LINEAR, LINEAR_PBR_NEUTRAL }
    static final float RADIOMETRIC_GAIN = 1.0f;
    private final ControlledShader cosmos;
    private final ControlledShader clouds;
    private final ControlledShader endpointTransport;
    private final ControlledShader endpointResolve;
    private final ControlledShader composite;
    private final Field rendererShader;
    private final Field cloudPass;
    private final String hashes;
    private ShaderInstance extracted;
    private boolean closed;

    MaterialCalibrationShader() throws Exception {
        rendererShader = CosmosRenderer.class.getDeclaredField("shader"); rendererShader.setAccessible(true);
        cloudPass = CosmosRenderer.class.getDeclaredField("orbitalClouds"); cloudPass.setAccessible(true);
        var generated = provider();
        ControlledShader scene = null, cloud = null, transport = null, resolve = null, compose = null;
        try {
            scene = new ControlledShader(generated.provider(), "material_calibration_scene");
            cloud = new ControlledShader(generated.provider(), "material_calibration_cloud");
            transport = new ControlledShader(generated.provider(), "material_calibration_transport");
            resolve = new ControlledShader(generated.provider(), "material_calibration_resolve");
            compose = new ControlledShader(generated.provider(), "material_calibration_compose");
        } catch (Exception failure) {
            for (var program : new ControlledShader[] {compose, resolve, transport, cloud, scene}) {
                if (program != null) { program.close(); }
            }
            throw failure;
        }
        cosmos = scene; clouds = cloud; endpointTransport = transport; endpointResolve = resolve;
        composite = compose; hashes = generated.hashes();
    }

    String sourceHashes() { return hashes; }
    ShaderInstance sceneShader() { return extracted == null ? cosmos : extracted; }

    void verifyDisplayControl(Mode mode) {
        if (mode == Mode.REGISTERED) { return; }
        var selected = composite.getUniform("VerificationToneMapper");
        if (selected == null || selected.getIntBuffer().get(0) != (mode == Mode.LINEAR_PBR_NEUTRAL ? 1 : 0)) {
            throw new IllegalStateException("The actual final compose did not bind the requested whole-scene mapper");
        }
    }

    void render(CosmosRenderer renderer, Mode mode, float source, boolean directSourceControl, Runnable draw) throws Exception {
        if (closed || renderer == null || mode == null || draw == null || !Float.isFinite(source) || source < 0) {
            throw new IllegalArgumentException("An open owner, renderer, mode, finite source and draw are required");
        }
        var solar = declared(CosmosRenderer.class, "solar");
        var originalSolar = (SolarVisual) solar.get(renderer);
        if (!SolarVisual.HEALTHY.equals(originalSolar)) {
            throw new IllegalStateException("Calibration requires healthy canonical source geometry before scoped source controls");
        }
        Object pass = cloudPass.get(renderer), endpoint = field(renderer, "endpointClouds"), bloom = field(renderer, "bloom");
        Field cloudShader = declared(pass.getClass(), "shader");
        Field transport = declared(endpoint.getClass(), "transport"), resolve = declared(endpoint.getClass(), "resolve");
        Field compose = declared(bloom.getClass(), "composite");
        Object previousScene = rendererShader.get(renderer), previousCloud = cloudShader.get(pass);
        Object previousTransport = transport.get(endpoint), previousResolve = resolve.get(endpoint), previousCompose = compose.get(bloom);
        if (mode == Mode.REGISTERED) {
            if (source != 1 || directSourceControl) { throw new IllegalStateException("Registered anchor must retain source1 and production reconstruction"); }
            draw.run(); extracted = (ShaderInstance) rendererShader.get(renderer); return;
        }
        for (var program : new ControlledShader[] {cosmos, clouds, endpointTransport, endpointResolve, composite}) {
            program.mode(mode);
            program.directSourceControl = directSourceControl;
        }
        try {
            // Presentation-only coefficient control. The canonical server state, angular size and geometry are unchanged.
            renderer.setSolarVisual(new SolarVisual(0, 0, -1, 0, source, 0, 1));
            rendererShader.set(renderer, cosmos);
            // Reconstruction admission uses radiance thresholds. Its approximation is not exactly
            // affine when source scale changes; the numerical source oracle uses its own direct0/1/2.
            cloudShader.set(pass, directSourceControl ? null : clouds);
            transport.set(endpoint, directSourceControl ? null : endpointTransport);
            resolve.set(endpoint, endpointResolve); compose.set(bloom, composite);
            draw.run(); extracted = cosmos;
        } finally {
            renderer.setSolarVisual(originalSolar);
            try { compose.set(bloom, previousCompose); }
            finally {
                try { resolve.set(endpoint, previousResolve); }
                finally {
                    try { transport.set(endpoint, previousTransport); }
                    finally {
                        try { cloudShader.set(pass, previousCloud); }
                        finally { rendererShader.set(renderer, previousScene); }
                    }
                }
            }
        }
    }

    @Override public void close() {
        if (closed) { return; }
        closed = true;
        for (var program : new ControlledShader[] {composite, endpointResolve, endpointTransport, clouds, cosmos}) { program.close(); }
    }

    private static Field declared(Class<?> type, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name); field.setAccessible(true); return field;
    }
    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        return declared(owner.getClass(), name).get(owner);
    }

    static ControlledShader probe() throws Exception {
        return new ControlledShader(provider().provider(), "material_calibration_probe");
    }

    static final class ControlledShader extends ShaderInstance {
        private Mode mode = Mode.CURRENT_PRODUCTION;
        private boolean directSourceControl;
        ControlledShader(ResourceProvider provider, String name) throws IOException {
            super(provider, id("astraengine_verify", name), DefaultVertexFormat.POSITION);
        }
        void mode(Mode value) { mode = value; }
        @Override public void apply() {
            safeGetUniform("VerificationMaterialCalibration").set(mode == Mode.BOUNDED_LINEAR || mode == Mode.LINEAR_PBR_NEUTRAL ? 1 : 0);
            safeGetUniform("VerificationRadiometricGain").set(RADIOMETRIC_GAIN);
            safeGetUniform("VerificationToneMapper").set(mode == Mode.LINEAR_PBR_NEUTRAL ? 1 : 0);
            // The isolated source oracle excludes observed night emission and uses the same
            // procedural surface for all three source values. Connection observations stay intact.
            if (directSourceControl) { safeGetUniform("OrbitalEditsReady").set(0); }
            super.apply();
        }
    }

    private static Generated provider() throws IOException {
        var host = Minecraft.getInstance().getResourceManager();
        Map<ResourceLocation, Resource> replacements = new HashMap<>();
        StringBuilder hashes = new StringBuilder();
        var materialId = id("astraengine", "shaders/include/earth_material.glsl");
        var materialResource = host.getResourceOrThrow(materialId);
        String original = read(materialResource);
        String modified = replaceOne(original, "vec3 earthMaterialResponse(vec3 displayColor)",
                "vec3 verificationOriginalMaterialResponse(vec3 displayColor)");
        modified = replaceOne(modified, "vec3 earthCloudMaterialResponse()",
                "vec3 verificationOriginalCloudResponse()");
        modified = replaceOne(modified, "// Neutral water/ice particles", """
                uniform int VerificationMaterialCalibration;
                uniform float VerificationRadiometricGain;
                vec3 earthMaterialResponse(vec3 displayColor) {
                    vec3 response = VerificationMaterialCalibration == 0
                            ? verificationOriginalMaterialResponse(displayColor)
                            : pow(clamp(displayColor, vec3(0.0), vec3(1.0)), vec3(2.2));
                    return response * VerificationRadiometricGain;
                }
                // Neutral water/ice particles""");
        modified += """

                vec3 earthCloudMaterialResponse() {
                    return VerificationMaterialCalibration == 0 ? verificationOriginalCloudResponse()
                            : earthMaterialResponse(vec3(0.90));
                }
                """;
        replacements.put(materialId, resource(materialResource, modified));
        hashes.append("materialOriginalSha256=").append(hash(original)).append(" materialPrivateSha256=").append(hash(modified));
        var displayId = id("astraengine", "shaders/include/celestial_display.glsl");
        var displayResource = host.getResourceOrThrow(displayId);
        String displayOriginal = read(displayResource);
        String displayModified = replaceOne(displayOriginal, "vec3 celestialDisplay(vec3 radiance, float exposure)",
                "vec3 verificationOriginalDisplay(vec3 radiance, float exposure)");
        displayModified += """

                // Private diagnostic GLSL port of Filament PBRNeutralToneMapper, Apache-2.0.
                // Copyright2021 The Android Open Source Project; retained reference/NOTICE accompanies this fixture.
                uniform int VerificationToneMapper;
                vec3 verificationNeutral(vec3 color) {
                    float x = min(color.r, min(color.g, color.b));
                    float offset = x < 0.08 ? x - 6.25 * x * x : 0.04;
                    color -= offset;
                    float peak = max(color.r, max(color.g, color.b));
                    const float startCompression = 0.8 - 0.04;
                    if (peak < startCompression) { return color; }
                    const float d = 1.0 - startCompression;
                    float newPeak = 1.0 - d * d / (peak + d - startCompression);
                    color *= newPeak / peak;
                    float g = 1.0 - 1.0 / (0.15 * (peak - newPeak) + 1.0);
                    return mix(color, vec3(newPeak), g);
                }
                vec3 celestialDisplay(vec3 radiance, float exposure) {
                    if (VerificationToneMapper == 0) { return verificationOriginalDisplay(radiance, exposure); }
                    return pow(clamp(verificationNeutral(max(radiance * exposure, vec3(0.0))),
                            vec3(0.0), vec3(1.0)), vec3(1.0 / 2.2));
                }
                """;
        replacements.put(displayId, resource(displayResource, displayModified));
        hashes.append(" displayOriginalSHA256=").append(hash(displayOriginal))
                .append(" displayPrivateSHA256=").append(hash(displayModified));
        var sharedCosmos = host.getResourceOrThrow(id("astraengine", "shaders/core/cosmos.fsh"));
        var selectedHealthy = host.getResourceOrThrow(id("astraengine", "shaders/core/cosmos_healthy.fsh"));
        String wrapper = read(selectedHealthy);
        if (!wrapper.contains("#define ASTRA_QUIET_SOLAR") || !wrapper.contains("#define ASTRA_CANONICAL_SOL")
                || !wrapper.contains("astraengine:cosmos.fsh")) {
            throw new IllegalStateException("Registered healthy specialization changed");
        }
        hashes.append(" sharedCosmosSHA256=").append(hash(read(sharedCosmos)));
        cloneProgram(host, replacements, "cosmos_healthy", "material_calibration_scene", hashes);
        cloneProgram(host, replacements, "earth_orbital_clouds", "material_calibration_cloud", hashes);
        cloneProgram(host, replacements, "earth_endpoint_clouds", "material_calibration_transport", hashes);
        cloneProgram(host, replacements, "earth_endpoint_resolve", "material_calibration_resolve", hashes);
        cloneProgram(host, replacements, "cosmos_bloom_compose", "material_calibration_compose", hashes);
        var template = host.getResourceOrThrow(id("astraengine", "shaders/core/cosmos.json"));
        JsonObject probe = new JsonObject();
        probe.addProperty("vertex", "astraengine_verify:material_calibration_probe");
        probe.addProperty("fragment", "astraengine_verify:material_calibration_probe");
        JsonArray attributes = new JsonArray(); attributes.add("Position"); probe.add("attributes", attributes);
        probe.add("samplers", new JsonArray()); probe.add("uniforms", new JsonArray());
        controls(probe);
        uniform(probe, "ProbeColor", "float", 3, .5f);
        uniform(probe, "ProbeSource", "float", 1, 1);
        uniform(probe, "ProbeCosine", "float", 1, 1);
        uniform(probe, "ProbeExposure", "float", 1, 1);
        uniform(probe, "ProbeDisplay", "int", 1, 0);
        uniform(probe, "ProbeCloudWhite", "int", 1, 0);
        uniform(probe, "ProbeEmission", "int", 1, 0);
        String probeFragment = """
                #version 150
                uniform vec3 ProbeColor;
                uniform float ProbeSource;
                uniform float ProbeCosine;
                uniform float ProbeExposure;
                uniform int ProbeDisplay;
                uniform int ProbeCloudWhite;
                uniform int ProbeEmission;
                in vec2 clipPosition;
                out vec4 fragColor;
                #moj_import <astraengine:earth_material.glsl>
                #moj_import <astraengine:celestial_display.glsl>
                void main() {
                    vec3 response = ProbeCloudWhite != 0 ? earthCloudMaterialResponse() : earthMaterialResponse(ProbeColor);
                    vec3 radiance = ProbeEmission != 0 ? ProbeColor * ProbeSource
                            : response * ProbeSource * ProbeCosine * (1.35 / 1.354);
                    fragColor = vec4(ProbeDisplay != 0 ? celestialDisplay(radiance, ProbeExposure) : radiance, 1.0);
                }
                """;
        var vertex = host.getResourceOrThrow(id("astraengine", "shaders/core/space.vsh"));
        replacements.put(id("astraengine_verify", "shaders/core/material_calibration_probe.json"), resource(template, probe.toString()));
        replacements.put(id("astraengine_verify", "shaders/core/material_calibration_probe.fsh"), resource(template, probeFragment));
        replacements.put(id("astraengine_verify", "shaders/core/material_calibration_probe.vsh"), resource(vertex, read(vertex)));
        return new Generated(key -> replacements.containsKey(key) ? Optional.of(replacements.get(key)) : host.getResource(key), hashes.toString());
    }

    private static void cloneProgram(ResourceProvider host, Map<ResourceLocation, Resource> replacements,
                                      String sourceName, String targetName, StringBuilder hashes) throws IOException {
        var jsonResource = host.getResourceOrThrow(id("astraengine", "shaders/core/" + sourceName + ".json"));
        String definition = read(jsonResource);
        JsonObject json = JsonParser.parseString(definition).getAsJsonObject();
        var fragmentName = ResourceLocation.parse(json.get("fragment").getAsString());
        var fragment = host.getResourceOrThrow(id(fragmentName.getNamespace(), "shaders/core/" + fragmentName.getPath() + ".fsh"));
        String code = read(fragment);
        var vertexName = ResourceLocation.parse(json.get("vertex").getAsString());
        var vertex = host.getResourceOrThrow(id(vertexName.getNamespace(), "shaders/core/" + vertexName.getPath() + ".vsh"));
        json.addProperty("vertex", "astraengine_verify:" + targetName);
        json.addProperty("fragment", "astraengine_verify:" + targetName);
        controls(json);
        replacements.put(id("astraengine_verify", "shaders/core/" + targetName + ".json"), resource(jsonResource, json.toString()));
        replacements.put(id("astraengine_verify", "shaders/core/" + targetName + ".fsh"), resource(fragment, code));
        replacements.put(id("astraengine_verify", "shaders/core/" + targetName + ".vsh"), resource(vertex, read(vertex)));
        hashes.append(' ').append(sourceName).append("FshSha256=").append(hash(code))
                .append(' ').append(sourceName).append("JsonSha256=").append(hash(definition));
    }

    private static void controls(JsonObject json) {
        uniform(json, "VerificationMaterialCalibration", "int", 1, 0);
        uniform(json, "VerificationRadiometricGain", "float", 1, RADIOMETRIC_GAIN);
        uniform(json, "VerificationToneMapper", "int", 1, 0);
    }
    private static void uniform(JsonObject json, String name, String type, int count, float value) {
        for (var entry : json.getAsJsonArray("uniforms")) {
            if (entry.getAsJsonObject().get("name").getAsString().equals(name)) {
                throw new IllegalStateException("Unexpected pre-existing diagnostic uniform " + name);
            }
        }
        var uniform = new JsonObject(); uniform.addProperty("name", name); uniform.addProperty("type", type);
        uniform.addProperty("count", count); var values = new JsonArray();
        for (int i = 0; i < count; i++) { values.add(value); }
        uniform.add("values", values); json.getAsJsonArray("uniforms").add(uniform);
    }
    private static ResourceLocation id(String namespace, String path) { return ResourceLocation.fromNamespaceAndPath(namespace, path); }
    private static String read(Resource resource) throws IOException {
        try (var input = resource.open()) { return new String(input.readAllBytes(), StandardCharsets.UTF_8); }
    }
    private static Resource resource(Resource template, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        return new Resource(template.source(), () -> new ByteArrayInputStream(bytes));
    }
    private static String replaceOne(String source, String token, String replacement) {
        int at = source.indexOf(token);
        if (at < 0 || source.indexOf(token, at + token.length()) >= 0) {
            throw new IllegalStateException("Material diagnostic needs one exact source token: " + token);
        }
        return source.substring(0, at) + replacement + source.substring(at + token.length());
    }
    private static String hash(String source) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException exception) { throw new IllegalStateException("SHA-256 is required", exception); }
    }
    private record Generated(ResourceProvider provider, String hashes) { }
}
