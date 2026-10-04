package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.client.render.OrbitalEditAtlas;
import dev.lexawhatt.astraengine.client.surface.orbit.OrbitalSummaryClient;
import dev.lexawhatt.astraengine.network.OrbitalSummaryPayload;
import dev.lexawhatt.astraengine.network.OrbitalSummaryReceivedEvent;
import dev.lexawhatt.astraengine.surface.CubeFace;
import dev.lexawhatt.astraengine.surface.orbit.OrbitalPatch;
import dev.lexawhatt.astraengine.surface.orbit.OrbitalSurface;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.List;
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
import org.lwjgl.system.MemoryUtil;

/** Existing independent bounds oracle extended to compare adaptive32, retained8 and unaccelerated original samples. */
final class AdaptiveReliefBoundsVerification {
    private static final int WIDTH = 128, HEIGHT = 64;
    private AdaptiveReliefBoundsVerification() { }

    static String verify(ShaderInstance source, Path output, String label) throws Exception {
        return verify(source, output, label, null, List.of(), false);
    }

    /** The first pose retains the original globe-only sweep before the two local-tile sweeps. */
    static String verifyGlobeOnly(ShaderInstance source, Path output, String label) throws Exception {
        return verify(source, output, label, null, List.of(), true);
    }

    static String verifyObserved(ShaderInstance source, Path output) throws Exception {
        int earth = source.getUniform("AtmosphereBodyIndex").getIntBuffer().get(0);
        require(earth >= 0, "Observed bounds require a canonical Earth frame");
        var bodies = new java.util.ArrayList<String>();
        for (int i = 0; i < 12; i++) { bodies.add(i == earth ? "earth" : "other_" + i); }
        var cpu = new OrbitalSummaryClient();
        var evidence = new StringBuilder();
        try (var state = new FullscreenPass(12); var atlas = new OrbitalEditAtlas()) {
            atlas.setSource(cpu);
            long epoch = 1;
            for (float height : new float[] {8900, -5000, 4000}) {
                var patches = new java.util.ArrayList<OrbitalPatch>();
                for (var face : CubeFace.values()) {
                    var surface = new OrbitalSurface("sol", "earth", "astraengine_verify:bounds",
                            face, 6371000, 0);
                    for (int level : new int[] {0, 4}) {
                        for (int z = -1; z <= 0; z++) {
                            for (int x = -1; x <= 0; x++) {
                                var cells = new java.util.ArrayList<OrbitalPatch.Cell>();
                                for (int i = 0; i < 16; i++) {
                                    cells.add(i % 3 == 0 ? OrbitalPatch.Cell.EMPTY
                                            : new OrbitalPatch.Cell(height, 0x62914a, 0, height == 4000 ? .3f : 1));
                                }
                                patches.add(new OrbitalPatch(surface, x, z, level, epoch, cells));
                            }
                        }
                    }
                }
                cpu.receive(new OrbitalSummaryReceivedEvent(new OrbitalSummaryPayload(epoch++, true, true, patches)));
                String label = "observed-" + (int) height;
                evidence.append(verify(source, output, label, atlas, bodies, false));
                // A close/reload must derive identical metadata and pixels from retained connection observations.
                atlas.close();
                evidence.append(verify(source, output, label + "-reload", atlas, bodies, false));
            }
        }
        return evidence.toString();
    }

    private static String verify(ShaderInstance source, Path output, String label,
                                 OrbitalEditAtlas observations, List<String> bodies, boolean globeOnly) throws Exception {
        var host = Minecraft.getInstance().getResourceManager();
        var fragmentId = id("astraengine", "shaders/core/cosmos.fsh");
        var metadataId = id("astraengine", "shaders/core/cosmos.json");
        String original = read(host, fragmentId), originalJson = read(host, metadataId);
        int start = original.indexOf("float mappedEarthHit("), end = original.indexOf("vec4 ringSurface(", start);
        require(start > 0 && end > start, "Relief function boundaries changed");
        String retained = original.substring(start, end).replace("float mappedEarthHit(", "float verificationRetainedHit(");
        String optimized = AdaptiveReliefShader.adaptive(original.substring(start, end));
        String unaccelerated = optimized.replace("float mappedEarthHit(", "float verificationOriginalHit(");
        int skipStart = unaccelerated.indexOf("        // Derived bounds may skip only");
        int skipEnd = unaccelerated.indexOf("        // Concentrate samples", skipStart);
        require(skipStart >= 0 && skipEnd > skipStart, "Original-index skip boundary changed");
        unaccelerated = unaccelerated.substring(0, skipStart) + unaccelerated.substring(skipEnd);
        String trace = "float low = previous;\n            float high = travel;";
        require(optimized.contains(trace), "First crossing trace location changed");
        optimized = optimized.replace(trace, trace + "\n            VerificationBracket = vec3(previous, travel, float(stepIndex));");
        unaccelerated = unaccelerated.replace(trace, trace + "\n            VerificationBracket = vec3(previous, travel, float(stepIndex));");
        retained = retained.replace(trace, trace + "\n            VerificationBracket = vec3(previous, travel, float(stepIndex));");
        String skip = "                previous = lastTravel;";
        require(optimized.contains(skip), "Skip instrumentation location changed");
        optimized = optimized.replace(skip, """
                        VerificationSkipped += float(lastIndex - stepIndex + 1);
                        VerificationWideGroups += lastIndex - stepIndex + 1 > 8 ? 1.0 : 0.0;
                        for (int member = stepIndex; member <= lastIndex; member++) {
                            float f = float(member) / float(steps);
                            float t = mix(start, finish, start < 1.0 ? f * f : f);
                            vec3 actualPoint;
                            float actualResidual = reliefResidual(bodyIndex, up, fixedRay, distanceMeters,
                                    altitude, radiusMeters, along, t, seed, pixelAngle, actualPoint);
                            vec2 enclosure;
                            bool bounded = continentalIntervalBounds(up * distanceMeters, fixedRay,
                                    firstTravel, lastTravel, enclosure);
                            float actualHeight = earthHeight(actualPoint, seed, 0.0);
                            if (!(actualResidual > 0.0) || !bounded
                                    || actualHeight < enclosure.x || actualHeight > enclosure.y) {
                                VerificationViolations += 1.0;
                            }
                        }
        """ + skip);
        String prefix = original.substring(0, start);
        prefix = prefix.replace("#version 150", "#version 150\nvec3 VerificationBracket;\nfloat VerificationSkipped = 0.0;\nfloat VerificationWideGroups = 0.0;\nfloat VerificationViolations = 0.0;");
        String code = prefix + unaccelerated + retained + optimized + main();
        var json = JsonParser.parseString(originalJson).getAsJsonObject();
        json.addProperty("fragment", "astraengine_verify:adaptive_relief_bounds");
        var declaredVertex = ResourceLocation.parse(json.get("vertex").getAsString());
        var vertex = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(declaredVertex.getNamespace(),
                "shaders/core/" + declaredVertex.getPath() + ".vsh"));
        byte[] vertexCode;
        try (var input = vertex.open()) { vertexCode = input.readAllBytes(); }
        json.addProperty("vertex", "astraengine_verify:adaptive_relief_bounds");
        var borrowedVertex = source.getVertexProgram();
        byte[] bytes = code.getBytes(StandardCharsets.UTF_8), metadata = json.toString().getBytes(StandardCharsets.UTF_8);
        var fragmentSource = host.getResourceOrThrow(fragmentId).source();
        var metadataSource = host.getResourceOrThrow(metadataId).source();
        ResourceProvider provider = location -> {
            if (location.equals(id("astraengine_verify", "shaders/core/adaptive_relief_bounds.vsh"))) {
                return Optional.of(new Resource(vertex.source(), () -> new ByteArrayInputStream(vertexCode)));
            }
            if (location.equals(id("astraengine_verify", "shaders/core/adaptive_relief_bounds.fsh"))) {
                return Optional.of(new Resource(fragmentSource, () -> new ByteArrayInputStream(bytes)));
            }
            if (location.equals(id("astraengine_verify", "shaders/core/adaptive_relief_bounds.json"))) {
                return Optional.of(new Resource(metadataSource, () -> new ByteArrayInputStream(metadata)));
            }
            return host.getResource(location);
        };
        int[] parameters = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] previous = new int[parameters.length];
        for (int i = 0; i < previous.length; i++) { previous[i] = GL11.glGetInteger(parameters[i]); }
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int unpack = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int texture = 0, framebuffer = 0;
        var pixels = MemoryUtil.memAllocFloat(WIDTH * HEIGHT * 4);
        long rays = 0, skipped = 0, wideGroups = 0;
        var evidence = new StringBuilder("label,steps,tiles,edits,rays,skippedMembers,wideGroups,maxHitError,maxNormalError\n");
        try (var state = new FullscreenPass(12);
             var shader = new ShaderInstance(provider, id("astraengine_verify", "adaptive_relief_bounds"), DefaultVertexFormat.POSITION)) {
            copy(source, shader, json);
            shader.safeGetUniform("CalendarEarth").set(0);
            shader.safeGetUniform("ContinentalEarth").set(1);
            shader.safeGetUniform("ContinentalBoundsReady").set(1);
            int body = source.getUniform("AtmosphereBodyIndex").getIntBuffer().get(0);
            require(body >= 0, "Bounds probe requires actual Earth body index");
            shader.safeGetUniform("BodyGeography[" + body + "]").set(2.0f, 100000.0f, 6371000.0f, 1.0f);
            shader.safeGetUniform("BodyColorKind[" + body + "]").set(1.0f, 1.0f, 1.0f, 3.0f);
            if (observations != null) { observations.bind(shader, "sol", bodies); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0); GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            for (int value : parameters) { GL11.glPixelStorei(value, value == GL11.GL_PACK_ALIGNMENT ? 4 : 0); }
            texture = TextureUtil.generateTextureId();
            RenderSystem.activeTexture(GL13.GL_TEXTURE0); RenderSystem.bindTexture(texture);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, WIDTH, HEIGHT, 0, GL11.GL_RGBA, GL11.GL_FLOAT, 0L);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            framebuffer = GL30.glGenFramebuffers(); GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, texture, 0);
            require(GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE, "Bounds oracle target allocation failed");
            RenderSystem.viewport(0, 0, WIDTH, HEIGHT);
            int availableTiles = globeOnly ? 0 : source.getUniform("ContinentalTilesReady").getIntBuffer().get(0);
            int availableEdits = shader.getUniform("OrbitalEditsReady").getIntBuffer().get(0);
            for (int steps : observations == null ? new int[] {12, 24, 32, 40} : new int[] {24}) {
                for (int tiles = 0; tiles <= availableTiles; tiles++) {
                    shader.safeGetUniform("ContinentalTilesReady").set(tiles);
                    shader.safeGetUniform("ReliefBudget").set((float) steps, 12.0f, 7.0f);
                    FullscreenPass.draw(shader);
                    GL11.glReadPixels(0, 0, WIDTH, HEIGHT, GL11.GL_RGBA, GL11.GL_FLOAT, pixels);
                    double hitError = 0, normalError = 0; long members = 0, groups = 0;
                    for (int i = 0; i < WIDTH * HEIGHT; i++) {
                        float violations = pixels.get(i * 4), hit = pixels.get(i * 4 + 1);
                        float normal = pixels.get(i * 4 + 2), count = pixels.get(i * 4 + 3);
                        require(Float.isFinite(violations) && Float.isFinite(hit) && Float.isFinite(normal) && Float.isFinite(count), "Non-finite bounds oracle result");
                        if (violations != 0 || hit != 0 || normal != 0) {
                            evidence.append("FAIL pixel=").append(i).append(" steps=").append(steps)
                                    .append(" tiles=").append(tiles).append(" violations=").append(violations)
                                    .append(" hit=").append(hit).append(" normal=").append(normal).append('\n');
                        }
                        require(violations == 0 && hit == 0 && normal == 0,
                                "Adaptive/retained/unaccelerated mismatch " + label + " pixel=" + i + " steps=" + steps + " tiles=" + tiles
                                        + " violations=" + violations + " hit=" + hit + " normal=" + normal);
                        hitError = Math.max(hitError, hit); normalError = Math.max(normalError, normal);
                        require(count == Math.rint(count) && count >= 0, "Invalid exact integer skip counter");
                        members += (long) count % 256; groups += (long) count / 256;
                    }
                    rays += WIDTH * HEIGHT; skipped += members; wideGroups += groups;
                    evidence.append(String.format(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%d,%.9f,%.9f%n",
                            label, steps * 4, tiles, availableEdits, WIDTH * HEIGHT, members, groups, hitError, normalError));
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Bounds GPU oracle left a GL error");
            Files.writeString(output.resolve("adaptive-relief-bounds-" + label + ".csv"), evidence);
        } finally {
            if (framebuffer != 0) { GL30.glDeleteFramebuffers(framebuffer); }
            if (texture != 0) { TextureUtil.releaseTextureId(texture); }
            for (int i = 0; i < previous.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack); GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpack);
            MemoryUtil.memFree(pixels);
            Files.writeString(output.resolve("adaptive-relief-bounds-" + label + "-partial.csv"), evidence);
        }
        require(com.mojang.blaze3d.shaders.Program.Type.VERTEX.getPrograms().get(borrowedVertex.getName()) == borrowedVertex,
                "Bounds probe disposed the borrowed registered vertex program");
        require(skipped > 0 && wideGroups > 0, "Bounds oracle did not exercise accepted groups wider than eight original indices");
        return "Adaptive32/retained8/original bounds " + label + ": " + rays + " rays, " + skipped
                + " independently enumerated skipped members, " + wideGroups + " accepted groups wider than eight; identical32/8/original first bracket, hit and normal PASS\n";
    }

    private static String main() {
        return """
                void main() {
                    int x = int(gl_FragCoord.x), y = int(gl_FragCoord.y);
                    int body = AtmosphereBodyIndex;
                    float latitude = mix(-1.5707961, 1.5707961, float(y % 16) / 15.0);
                    float longitude = mix(-3.1415926, 3.1415926, float(x / 8) / 15.0);
                    vec3 up = vec3(cos(latitude) * cos(longitude), sin(latitude), -cos(latitude) * sin(longitude));
                    if (y >= 32) { up = normalize(ContinentalUp + ContinentalEast * (float(x / 8) - 7.5) * 0.009); }
                    if (y >= 48) { up = normalize(vec3(6371000.0, (float(x / 8) - 7.5) * 8.0, (float(y) - 55.5) * 8.0)); }
                    vec3 tangent = normalize(cross(up, abs(up.y) > 0.9 ? vec3(1,0,0) : vec3(0,1,0)));
                    int a = x % 8;
                    float altitude = a == 0 ? -48.0 : a == 1 ? 0.0 : a == 2 ? 1.0 : a == 3 ? 100.0
                            : a == 4 ? 5000.0 : a == 5 ? 10000.0 : a == 6 ? 100000.0 : 499999.0;
                    float radial = y % 4 == 0 ? -1.0 : y % 4 == 1 ? -0.3 : y % 4 == 2 ? -0.001 : 0.001;
                    vec3 ray = normalize(up * radial + tangent * sqrt(max(0.0, 1.0 - radial * radial)));
                    vec4 geography = vec4(2.0, altitude, 6371000.0, 1.0);
                    float nominal = -1.0;
                    vec2 sea = reliefShell((geography.z + altitude) * dot(up, ray), altitude, geography.z, 0.0);
                    if (sea.x > 0.0 && sea.y >= sea.x) { nominal = sea.x / (geography.z + altitude); }
                    vec3 originalNormal = up, retainedNormal = up, acceleratedNormal = up;
                    VerificationBracket = vec3(-1.0);
                    float originalHit = verificationOriginalHit(body, ray, -up, nominal, geography, 1u, 0.0, 0.0, 0.0001, originalNormal);
                    vec3 originalBracket = VerificationBracket;
                    VerificationBracket = vec3(-1.0);
                    float retainedHit = verificationRetainedHit(body, ray, -up, nominal, geography, 1u, 0.0, 0.0, 0.0001, retainedNormal);
                    vec3 retainedBracket = VerificationBracket;
                    VerificationBracket = vec3(-1.0);
                    float acceleratedHit = mappedEarthHit(body, ray, -up, nominal, geography, 1u, 0.0, 0.0, 0.0001, acceleratedNormal);
                    float bracketError = any(notEqual(originalBracket, VerificationBracket)) || any(notEqual(originalBracket, retainedBracket)) ? 1.0 : 0.0;
                    fragColor = vec4(VerificationViolations + bracketError, max(abs(originalHit - acceleratedHit), abs(originalHit - retainedHit)),
                            max(length(originalNormal - acceleratedNormal), length(originalNormal - retainedNormal)),
                            VerificationSkipped + 256.0 * VerificationWideGroups);
                    // All tested budgets have at most160members, so the two integer counters encode exactly.
                    if (VerificationSkipped >= 256.0) { fragColor.r += 1.0; }
                }
                """;
    }

    private static void copy(ShaderInstance source, ShaderInstance target, JsonObject metadata) throws Exception {
        for (var entry : metadata.getAsJsonArray("uniforms")) {
            var definition = entry.getAsJsonObject(); String name = definition.get("name").getAsString();
            var from = source.getUniform(name); var to = target.getUniform(name);
            if (from == null || to == null) { continue; }
            if (definition.get("type").getAsString().equals("int")) {
                require(definition.get("count").getAsInt() == 1, "Unexpected integer vector uniform");
                to.set(from.getIntBuffer().get(0));
            } else {
                var data = from.getFloatBuffer().duplicate(); data.rewind();
                float[] values = new float[data.remaining()]; data.get(values); to.set(values);
            }
        }
        var field = ShaderInstance.class.getDeclaredField("samplerMap"); field.setAccessible(true);
        var samplers = (java.util.Map<?, ?>) field.get(source);
        for (var entry : samplers.entrySet()) { target.setSampler((String) entry.getKey(), entry.getValue()); }
    }

    private static ResourceLocation id(String namespace, String path) { return ResourceLocation.fromNamespaceAndPath(namespace, path); }
    private static String read(ResourceProvider provider, ResourceLocation id) throws Exception {
        try (var input = provider.getResourceOrThrow(id).open()) { return new String(input.readAllBytes(), StandardCharsets.UTF_8); }
    }
    private static void require(boolean value, String message) { if (!value) { throw new IllegalStateException(message); } }
}
