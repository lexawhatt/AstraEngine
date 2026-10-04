package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.client.solar.SolarVisual;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryUtil;

/** Private cost attribution and actual reconstruction-return mask; owns no registered program. */
final class CloudCostAttributionShader extends ShaderInstance {
    enum Mode {
        REGISTERED_DIRECT(false, true, true, false),
        FULL_DIRECT(false, true, true, true),
        SURFACE_SHADOW_OFF(false, false, true, true),
        TRANSPORT_OFF(false, true, false, true),
        BOTH_OFF(false, false, false, true),
        HALF(true, true, true, true),
        MASK(true, true, true, false);

        final boolean half;
        final boolean shadow;
        final boolean transport;
        final boolean timed;
        final float footprint = 1;

        Mode(boolean half, boolean shadow, boolean transport, boolean timed) {
            this.half = half;
            this.shadow = shadow;
            this.transport = transport;
            this.timed = timed;
        }
    }

    private static final String[] FLOATS = {"InverseViewProjection", "ScreenSize", "EarthInverseRotation",
            "CloudPlanet", "CloudNoiseLayout", "EarthCloudParams", "CloudWind", "CloudLayer", "EarthCloudSun",
            "AtmosphereObserver", "EarthOpticsRadius", "SurfaceHorizon"};
    private static final String[] INTS = {"Detail", "CalendarEarth", "AtmosphereBodyIndex", "EvolutionIndex",
            "LensIndex", "BodyCount", "ContinentalEarth", "EarthOpticsReady"};
    private final ShaderInstance cloud;
    private final String hashes;
    private CosmosRenderer renderer;
    private Object registeredFull, registeredHealthy;
    private String systemId;
    private ShaderInstance extracted;
    private boolean closed;
    private Mode mode;
    private Snapshot previous, prepared;
    private AutoCloseable target;
    private int width, height;
    private float phaseX, phaseY;
    private boolean sampled;
    private boolean measuring;
    private final ArrayDeque<int[]> timestamps = new ArrayDeque<>();
    private final List<Double> prepassMillis = new ArrayList<>();
    private final List<Double> sceneMillis = new ArrayList<>();

    void startTiming() {
        clearTiming();
        measuring = true;
    }

    void stopTiming() { measuring = false; collectTiming(); }
    List<Double> prepassMillis() { collectTiming(); return List.copyOf(prepassMillis); }
    List<Double> sceneMillis() { collectTiming(); return List.copyOf(sceneMillis); }
    int pendingTiming() { return timestamps.size(); }

    void clearTiming() {
        measuring = false;
        while (!timestamps.isEmpty()) {
            for (int query : timestamps.removeFirst()) { GL15.glDeleteQueries(query); }
        }
        prepassMillis.clear();
        sceneMillis.clear();
    }

    private void collectTiming() {
        while (!timestamps.isEmpty()
                && GL15.glGetQueryObjecti(timestamps.getFirst()[3], GL15.GL_QUERY_RESULT_AVAILABLE) != 0) {
            int[] query = timestamps.removeFirst();
            long start = GL33.glGetQueryObjectui64(query[0], GL15.GL_QUERY_RESULT);
            long prepared = GL33.glGetQueryObjectui64(query[1], GL15.GL_QUERY_RESULT);
            long scene = GL33.glGetQueryObjectui64(query[2], GL15.GL_QUERY_RESULT);
            long end = GL33.glGetQueryObjectui64(query[3], GL15.GL_QUERY_RESULT);
            for (int id : query) { GL15.glDeleteQueries(id); }
            if (prepared < start || end < scene) {
                throw new IllegalStateException("GPU timestamp order reversed");
            }
            prepassMillis.add((prepared - start) / 1_000_000.0);
            sceneMillis.add((end - scene) / 1_000_000.0);
        }
    }


    CloudCostAttributionShader() throws IOException {
        this(programs());
    }

    private CloudCostAttributionShader(Programs programs) throws IOException {
        super(programs.provider, id("shaders/core/cloud_cost_attribution.json", false), DefaultVertexFormat.POSITION);
        try {
            cloud = new ShaderInstance(programs.provider, id("shaders/core/cloud_cost_attribution_transport.json", false),
                    DefaultVertexFormat.POSITION);
        } catch (IOException | RuntimeException failure) {
            super.close(); throw failure;
        }
        hashes = programs.hashes;
    }

    String sourceHashes() { return hashes; }
    boolean sampled() { return sampled; }
    ShaderInstance extractedShader() { return extracted == null ? this : extracted; }

    /** The actual uploaded inputs, excluding only private mode controls and their borrowed output textures. */
    String inputFingerprint() throws ReflectiveOperationException {
        var shader = extractedShader();
        var text = new StringBuilder();
        for (String name : FLOATS) { appendFloat(text, shader, name); }
        for (String name : new String[] {"Time", "Seed", "GalaxySeed", "Exposure", "ReliefBudget",
                "Evolution", "SolarLight", "ContinentalUp", "ContinentalEast", "ContinentalSouth", "ContinentalSpacing"}) {
            appendFloat(text, shader, name);
        }
        for (String name : INTS) { text.append(name).append('=').append(shader.getUniform(name).getIntBuffer().get(0)); }
        int count = shader.getUniform("BodyCount").getIntBuffer().get(0);
        for (int i = 0; i < count; i++) {
            for (String name : new String[] {"BodyDirectionRadius", "BodyColorKind", "BodySurface",
                    "BodyLightTilt", "BodySpin", "BodyGeography", "BodyDistanceRatio", "BodyAtmosphereModel"}) {
                appendFloat(text, shader, name + "[" + i + "]");
            }
            text.append("seed").append(i).append('=').append(shader.getUniform("BodyGeographySeed[" + i + "]").getIntBuffer().get(0));
        }
        var terrain = field(renderer, "continental");
        text.append("globe=").append(field(terrain, "globe"))
                .append("tiles=").append(Arrays.toString((int[]) field(terrain, "tiles")))
                .append("noise=").append(field(field(renderer, "cloudNoise"), "texture"))
                .append("optics=").append(field(field(renderer, "atmosphereOptics"), "texture"));
        return hash(text.toString());
    }

    private static void appendFloat(StringBuilder text, ShaderInstance shader, String name) {
        var uniform = shader.getUniform(name);
        if (uniform == null) { text.append(name).append("=inactive;"); return; }
        var values = uniform.getFloatBuffer();
        text.append(name).append('=');
        for (int i = 0; i < values.capacity(); i++) { text.append(Float.floatToRawIntBits(values.get(i))).append(','); }
    }

    void render(CosmosRenderer owner, String actualSystemId, Mode requested, float pixelX, float pixelY, Runnable draw) throws Exception {
        if (owner == null || !"sol".equals(actualSystemId) || requested == null || draw == null || !Float.isFinite(pixelX) || !Float.isFinite(pixelY)) {
            throw new IllegalArgumentException("Cost attribution requires a renderer, mode, finite phase and draw");
        }
        if (closed) { throw new IllegalStateException("Attribution shader is already closed"); }
        renderer = owner; systemId = actualSystemId; mode = requested; phaseX = pixelX; phaseY = pixelY; prepared = null; sampled = false;
        Field rendererShader = declared(CosmosRenderer.class, "shader");
        Object original = rendererShader.get(owner);
        Object full = field(owner, "fullShader"), healthy = field(owner, "healthyShader");
        if (full == null || healthy == null || (original != full && original != healthy)) {
            throw new IllegalStateException("Attribution requires both registered programs and no other borrowed shader");
        }
        if (registeredFull == null) { registeredFull = full; registeredHealthy = healthy; }
        else if (registeredFull != full || registeredHealthy != healthy) {
            throw new IllegalStateException("Resource reload changed the frozen sampling source programs");
        }
        requireHealthySource();
        Object pass = field(owner, "orbitalClouds"); Field passShader = declared(pass.getClass(), "shader");
        Object registeredCloud = passShader.get(pass);
        // Disable only the registered prepass during this verification draw. Its owner remains otherwise unchanged.
        extracted = requested == Mode.REGISTERED_DIRECT ? (ShaderInstance) original : this;
        if (requested == Mode.REGISTERED_DIRECT && (pixelX != 0 || pixelY != 0)) {
            throw new IllegalArgumentException("Registered source baseline requires zero pixel phase");
        }
        collectTiming();
        int[] query = null;
        if (measuring && requested.timed && timestamps.size() < 64
                && sceneMillis.size() + timestamps.size() < 2048) {
            query = new int[4];
            for (int i = 0; i < query.length; i++) { query[i] = GL15.glGenQueries(); }
        }
        boolean submitted = false;
        try (var endpointScope = new EndpointCloudScope(owner)) {
            rendererShader.set(owner, extracted);
            passShader.set(pass, null);
            if (query != null) { GL33.glQueryCounter(query[0], GL33.GL_TIMESTAMP); }
            if (requested.half && previous != null && eligible(previous)) { prepare(previous, 2); }
            if (query != null) {
                GL33.glQueryCounter(query[1], GL33.GL_TIMESTAMP);
                GL33.glQueryCounter(query[2], GL33.GL_TIMESTAMP);
            }
            draw.run();
            if (query != null) {
                GL33.glQueryCounter(query[3], GL33.GL_TIMESTAMP);
                timestamps.addLast(query);
                submitted = true;
            }
            if (requested == Mode.REGISTERED_DIRECT) {
                // Production may select healthy after entering renderFrame. Inspect that completed draw,
                // rather than reading uniforms from the pre-selection field we borrowed above.
                extracted = (ShaderInstance) rendererShader.get(owner);
                if (extracted != healthy) {
                    throw new IllegalStateException("Registered healthy Sol draw did not select the healthy program");
                }
            }
        } finally {
            if (query != null && !submitted) {
                for (int id : query) { GL15.glDeleteQueries(id); }
            }
            try { passShader.set(pass, registeredCloud); }
            finally { rendererShader.set(owner, original); }
        }
    }

    @Override public void apply() {
        try {
            requireHealthySource();
            var evolution = getUniform("Evolution").getFloatBuffer();
            var light = getUniform("SolarLight").getFloatBuffer();
            if (getUniform("EvolutionIndex").getIntBuffer().get(0) < 0 || evolution.get(0) != 0
                    || evolution.get(1) != 0 || evolution.get(2) >= 0 || evolution.get(3) != 0
                    || light.get(0) != 1 || light.get(1) != 0 || light.get(2) != 1) {
                throw new IllegalStateException("Attribution healthy specialization received an actual non-healthy Sol extraction");
            }
            Snapshot current = snapshot();
            Matrix4f view = jitter(current);
            safeGetUniform("InverseViewProjection").set(view);
            safeGetUniform("VerificationCloudFootprint").set(mode.footprint);
            safeGetUniform("VerificationSurfaceShadow").set(mode.shadow ? 1 : 0);
            safeGetUniform("VerificationCloudTransport").set(mode.transport ? 1 : 0);
            safeGetUniform("VerificationCloudMask").set(mode == Mode.MASK ? 1 : 0);
            // The previous extraction authorizes reuse only if this actual frame is bit-for-bit identical.
            // A pose/weather/atlas/source/budget change never samples an older frame's transport.
            sampled = prepared != null && prepared.same(current);
            safeGetUniform("OrbitalCloudReady").set(sampled ? 1 : 0);
            if (sampled) {
                setSampler("EarthHeightTile1", (int) field(target, "color"));
                setSampler("EarthHeightTile2", (int) field(target, "depth"));
            }
            previous = current;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not validate the actual frozen cloud frame", failure);
        }
        super.apply();
    }

    private void requireHealthySource() throws ReflectiveOperationException {
        if (!"sol".equals(systemId) || !SolarVisual.HEALTHY.equals(field(renderer, "solar"))) {
            throw new IllegalStateException("Frozen sampling comparison requires the actual healthy Sol snapshot");
        }
    }

    private void prepare(Snapshot frame, int divisor) throws Exception {
        int w = (int) frame.floats.get("ScreenSize")[0], h = (int) frame.floats.get("ScreenSize")[1];
        int tw = (w + divisor - 1) / divisor, th = (h + divisor - 1) / divisor;
        try (var saved = new FullscreenPass(12); var masks = newColorState()) {
            if (target == null || width != tw || height != th) {
                if (target != null) { target.close(); target = null; }
                var ctor = Class.forName("dev.lexawhatt.astraengine.client.render.EarthCloudTarget")
                        .getDeclaredConstructor(int.class, int.class);
                ctor.setAccessible(true); target = (AutoCloseable) ctor.newInstance(tw, th); width = tw; height = th;
            }
            for (String name : new String[] {"ScreenSize", "CloudPlanet", "CloudNoiseLayout", "EarthCloudParams",
                    "CloudWind", "CloudLayer", "EarthCloudSun", "AtmosphereObserver"}) {
                put(cloud, name, frame.floats.get(name));
            }
            cloud.safeGetUniform("InverseViewProjection").set(jitter(frame));
            cloud.safeGetUniform("TransportSize").set((float) tw, (float) th);
            cloud.safeGetUniform("Detail").set(frame.ints.get("Detail"));
            cloud.safeGetUniform("CloudForegroundAir").set(frame.earth == frame.ints.get("AtmosphereBodyIndex") ? 1 : 0);
            cloud.safeGetUniform("VerificationCalendar").set(frame.ints.get("CalendarEarth"));
            cloud.safeGetUniform("VerificationRotation").set(new Matrix3f().set(frame.floats.get("EarthInverseRotation")));
            cloud.safeGetUniform("VerificationAngles").set(frame.floats.get("EarthLight")[3], frame.floats.get("EarthSpin")[0]);
            float[] light = frame.floats.get("EarthLight");
            cloud.safeGetUniform("SunDirection").set(light[0], light[1], light[2]);
            cloud.safeGetUniform("SunRadius").set(frame.floats.get("SunRadius")[0]);
            cloud.safeGetUniform("VerificationCloudFootprint").set(mode.footprint);
            cloud.safeGetUniform("EarthOpticsReady").set(frame.ints.get("EarthOpticsReady"));
            cloud.safeGetUniform("EarthOpticsRadius").set(frame.floats.get("EarthOpticsRadius")[0]);
            cloud.setSampler("CloudNoise", frame.noise); cloud.setSampler("EarthOpticalColumns", frame.optics);
            var bind = target.getClass().getDeclaredMethod("bind"); bind.setAccessible(true); bind.invoke(target);
            FullscreenPass.draw(cloud, true);
            prepared = frame;
        }
    }

    /** Actual lookup reasons from the scene attachment, not the display-encoded screen. Untimed. */
    String captureMask(Path directory, String name) throws Exception {
        if (mode != Mode.MASK || !sampled || measuring) {
            throw new IllegalStateException("Mask readback requires an untimed qualified half-resolution draw");
        }
        Object scene = field(field(renderer, "bloom"), "scene");
        int w = (int) field(scene, "width"), h = (int) field(scene, "height");
        int[] pack = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] savedPack = new int[pack.length];
        for (int i = 0; i < pack.length; i++) { savedPack[i] = GL11.glGetInteger(pack[i]); }
        int pbo = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int readFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int readBuffer = GL11.glGetInteger(GL11.GL_READ_BUFFER);
        long[] counts = new long[13], opaque = new long[13];
        var buffer = MemoryUtil.memAlloc(w * h * 2 * Float.BYTES);
        StringBuilder csv = new StringBuilder("reason,label,pixels,screenFraction,lookupFraction,mappedHitPixels\n");
        try (var saved = new FullscreenPass(12)) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int value : pack) { GL11.glPixelStorei(value, value == GL11.GL_PACK_ALIGNMENT ? 4 : 0); }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, (int) field(scene, "framebuffer"));
            GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GL11.glReadPixels(0, 0, w, h, GL30.GL_RG, GL11.GL_FLOAT, buffer);
            try (var channel = FileChannel.open(directory.resolve(name + "-lookup-mask.rg32f"),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                while (buffer.hasRemaining()) { channel.write(buffer); }
            }
            buffer.rewind();
            var values = buffer.asFloatBuffer();
            for (int i = 0; i < w * h; i++) {
                float reason = values.get(2 * i), hit = values.get(2 * i + 1);
                if (!Float.isFinite(reason) || reason < 0 || reason > 12 || reason != (int) reason
                        || (hit != 0 && hit != 1)) {
                    throw new IllegalStateException("Invalid scene mask at pixel " + i + ": " + reason + "," + hit);
                }
                counts[(int) reason]++;
                if (hit == 1) { opaque[(int) reason]++; }
            }
            long lookup = (long) w * h - counts[0];
            if (lookup == 0) { throw new IllegalStateException("No canonical Earth lookup pixels in mask"); }
            String[] labels = {"lookup_not_called", "unready_lens_observer_guard", "nonfinite_input",
                    "nominal_actual_hit_mismatch", "endpoint_at_or_above_cloud_base", "large_altitude_roundoff",
                    "nonfinite_altitude", "invalid_reconstruction_depth", "neighbor_hit_class_mismatch",
                    "depth_distance_mismatch", "invalid_transport", "accepted_clear", "accepted_cloudy"};
            for (int i = 0; i < counts.length; i++) {
                csv.append(i).append(',').append(labels[i]).append(',').append(counts[i]).append(',')
                        .append((double) counts[i] / ((long) w * h)).append(',')
                        .append(i == 0 ? 0 : (double) counts[i] / lookup).append(',').append(opaque[i]).append('\n');
            }
            String metadata = "mask=" + name + " size=" + w + "x" + h + " lookupPixels=" + lookup
                    + " acceptedPixels=" + (counts[11] + counts[12]) + " fallbackPixels="
                    + (lookup - counts[11] - counts[12]) + " terrainGuardPixels=" + counts[4]
                    + " mappedHitPixels=" + Arrays.stream(opaque).sum()
                    + " RG32F native-endian bottom-left; R=actual-return-reason G=actual-mapped-hit\n";
            Files.writeString(directory.resolve(name + "-lookup-mask-metadata.txt"), metadata);
            return metadata;
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
            GL11.glReadBuffer(readBuffer);
            for (int i = 0; i < pack.length; i++) { GL11.glPixelStorei(pack[i], savedPack[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbo);
            MemoryUtil.memFree(buffer);
            Files.writeString(directory.resolve(name + "-lookup-mask.csv"), csv);
        }
    }

    private Matrix4f jitter(Snapshot frame) {
        float[] size = frame.floats.get("ScreenSize");
        var view = new Matrix4f().set(frame.floats.get("InverseViewProjection"));
        // Avoid even signed-zero arithmetic changes in the registered/clone input identity check.
        if (phaseX == 0 && phaseY == 0) { return view; }
        return view.translate(2 * phaseX / size[0], 2 * phaseY / size[1], 0);
    }

    private static boolean eligible(Snapshot frame) {
        float[] p = frame.floats.get("CloudPlanet");
        double length = Math.sqrt((double) p[0] * p[0] + (double) p[1] * p[1] + (double) p[2] * p[2]);
        double margin = .0000019073523 * (length + p[3]);
        return frame.earth >= 0 && frame.ints.get("LensIndex") < 0 && frame.ints.get("ContinentalEarth") != 0
                && frame.noise != 0 && frame.optics != 0 && p[3] > 0 && Double.isFinite(length)
                && frame.floats.get("CloudLayer")[1] == 8.5f && frame.floats.get("SurfaceHorizon")[3] == 0
                && length - p[3] > 8.5 + margin && frame.floats.get("EarthCloudParams")[0] != 0;
    }

    private Snapshot snapshot() throws ReflectiveOperationException {
        Map<String, float[]> floats = new LinkedHashMap<>(); Map<String, Integer> ints = new LinkedHashMap<>();
        for (String name : FLOATS) {
            var values = getUniform(name).getFloatBuffer().duplicate(); values.rewind();
            float[] copy = new float[values.remaining()]; values.get(copy); floats.put(name, copy);
        }
        for (String name : INTS) { ints.put(name, getUniform(name).getIntBuffer().get(0)); }
        int earth = -1;
        for (int i = 0; i < ints.get("BodyCount"); i++) {
            float kind = getUniform("BodyGeography[" + i + "]").getFloatBuffer().get(0);
            if (kind > 1.5 && kind < 2.5) { earth = i; break; }
        }
        if (earth >= 0) {
            floats.put("EarthLight", vector("BodyLightTilt[" + earth + "]", 4));
            floats.put("EarthSpin", vector("BodySpin[" + earth + "]", 1));
        }
        int sun = ints.get("EvolutionIndex");
        floats.put("SunRadius", new float[] {sun < 0 ? .00465f : getUniform("BodyDirectionRadius[" + sun + "]").getFloatBuffer().get(3)});
        return new Snapshot(floats, ints, earth, (int) field(field(renderer, "cloudNoise"), "texture"),
                (int) field(field(renderer, "atmosphereOptics"), "texture"));
    }

    private float[] vector(String name, int size) {
        float[] result = new float[size]; var buffer = getUniform(name).getFloatBuffer();
        for (int i = 0; i < size; i++) { result[i] = buffer.get(i); } return result;
    }

    private record Snapshot(Map<String, float[]> floats, Map<String, Integer> ints, int earth, int noise, int optics) {
        boolean same(Snapshot other) {
            if (earth != other.earth || noise != other.noise || optics != other.optics || !ints.equals(other.ints)
                    || !floats.keySet().equals(other.floats.keySet())) { return false; }
            for (String key : floats.keySet()) { if (!Arrays.equals(floats.get(key), other.floats.get(key))) { return false; } }
            return true;
        }
    }

    private static void put(ShaderInstance shader, String name, float[] values) {
        switch (values.length) {
            case 1 -> shader.safeGetUniform(name).set(values[0]);
            case 2 -> shader.safeGetUniform(name).set(values[0], values[1]);
            case 3 -> shader.safeGetUniform(name).set(values[0], values[1], values[2]);
            case 4 -> shader.safeGetUniform(name).set(values[0], values[1], values[2], values[3]);
            default -> throw new IllegalArgumentException("Unsupported scalar/vector binding: " + name);
        }
    }

    private static Programs programs() throws IOException {
        var host = Minecraft.getInstance().getResourceManager(); Map<ResourceLocation, Resource> overrides = new LinkedHashMap<>();
        var hashes = new StringBuilder();
        Resource cosmos = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/cosmos.fsh"));
        String original = read(cosmos);
        hashes.append("sharedCosmosBase=").append(hash(original)).append('\n');
        String basis = original.substring(original.indexOf("vec3 surfaceCoordinates("), original.indexOf("\n}", original.indexOf("vec3 surfaceCoordinates(")) + 2);
        String main = once(original, "#version 150", "#version 150\n#define ASTRA_QUIET_SOLAR\n#define ASTRA_CANONICAL_SOL\n"
                + "uniform float VerificationCloudFootprint;\nuniform int VerificationSurfaceShadow;\n"
                + "uniform int VerificationCloudTransport;\nuniform int VerificationCloudMask;\n"
                + "float verificationCloudReason = 0.0;\nfloat verificationCloudHit = 0.0;");
        main = once(main, "float cloudShadow = canonicalClouds ?", "float cloudShadow = canonicalClouds && VerificationSurfaceShadow != 0 ?");
        main = once(main, "if (canonicalEarth && CloudPlanet.w > 0.0) {",
                "if (canonicalEarth && CloudPlanet.w > 0.0 && VerificationCloudTransport != 0) {\n"
                        + "        if (VerificationCloudMask != 0) { verificationCloudHit = hit > 0.0 ? 1.0 : 0.0; }");
        main = once(main, "if (!reconstructedClouds) {", "if (!reconstructedClouds && VerificationCloudMask == 0) {");
        main = once(main, "    fragColor = vec4(HdrOutput == 1 ?",
                "    if (VerificationCloudMask != 0) {\n"
                        + "        fragColor = vec4(verificationCloudReason, verificationCloudHit, 0.0, 0.0); return;\n    }\n"
                        + "    fragColor = vec4(HdrOutput == 1 ?");
        main = once(main, "earthCloudTransport(CloudPlanet.xyz, cloudRay, limitKm, pixelAngle,",
                "earthCloudTransport(CloudPlanet.xyz, cloudRay, limitKm, pixelAngle * VerificationCloudFootprint,");
        Resource selectedWrapper = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/cosmos_healthy.fsh"));
        String wrapper = read(selectedWrapper);
        if (!wrapper.contains("#define ASTRA_QUIET_SOLAR") || !wrapper.contains("#define ASTRA_CANONICAL_SOL")
                || !wrapper.contains("astraengine:cosmos.fsh")) {
            throw new IllegalStateException("Selected healthy program no longer uses the reviewed shared specialization");
        }
        hashes.append("selectedHealthyWrapper=").append(hash(wrapper)).append(" privateQuietSpecialization=true privateCanonicalSol=true\n");
        cloneProgram(host, overrides, "cosmos_healthy", "cloud_cost_attribution", main, false, hashes);
        Resource transport = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/earth_orbital_clouds.fsh"));
        String code = read(transport);
        code = once(code, "void main() {", "uniform float VerificationCloudFootprint;\nuniform int VerificationCalendar;\nuniform mat3 VerificationRotation;\nuniform vec2 VerificationAngles;\n" + basis + "\nvoid main() {");
        code = once(code, "vec3 cloudRay = CloudSystemToBody * ray;", "pixelAngle *= VerificationCloudFootprint;\n    vec3 cloudRay = VerificationCalendar != 0 ? VerificationRotation * ray : surfaceCoordinates(ray, VerificationAngles.x, VerificationAngles.y);");
        cloneProgram(host, overrides, "earth_orbital_clouds", "cloud_cost_attribution_transport", code, true, hashes);
        var lookupId = ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/include/earth_orbital_cloud_reconstruct.glsl");
        Resource lookup = host.getResourceOrThrow(lookupId); String base = read(lookup);
        String near = once(base, "length(CloudPlanet.xyz) - CloudPlanet.w <= 24.0",
                "length(CloudPlanet.xyz) - CloudPlanet.w <= 8.5 + 0.0000019073523 * (length(CloudPlanet.xyz) + CloudPlanet.w)");
        near = instrumentLookup(near);
        overrides.put(lookupId, replacement(lookup, near)); hashes.append("lookupBase=").append(hash(base)).append(" lookupCandidate=").append(hash(near)).append('\n');
        for (String include : new String[] {"earth_clouds", "earth_cloud_weather", "cloud_noise", "cloud_density", "earth_optics", "earth_material",
                "earth_surface_lighting", "continental_surface", "continental_height_bounds", "galaxy", "solar"}) {
            Resource input = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/include/" + include + ".glsl"));
            hashes.append(include).append(" actualSHA256=").append(hash(read(input))).append('\n');
        }
        return new Programs(location -> Optional.ofNullable(overrides.get(location)).or(() -> host.getResource(location)), hashes.toString());
    }

    private static void cloneProgram(ResourceProvider host, Map<ResourceLocation, Resource> out, String source,
                                     String name, String fragment, boolean transport, StringBuilder hashes) throws IOException {
        Resource metadata = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath("astraengine", "shaders/core/" + source + ".json"));
        String text = read(metadata); JsonObject json = JsonParser.parseString(text).getAsJsonObject();
        ResourceLocation vertexId = ResourceLocation.parse(json.get("vertex").getAsString());
        Resource vertex = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(vertexId.getNamespace(), "shaders/core/" + vertexId.getPath() + ".vsh"));
        json.addProperty("vertex", "astraengine_verify:" + name); json.addProperty("fragment", "astraengine_verify:" + name);
        uniform(json, "VerificationCloudFootprint", "float", 1, 1);
        if (!transport) {
            uniform(json, "VerificationSurfaceShadow", "int", 1, 1);
            uniform(json, "VerificationCloudTransport", "int", 1, 1);
            uniform(json, "VerificationCloudMask", "int", 1, 0);
        }
        if (transport) {
            uniform(json, "VerificationCalendar", "int", 1, 0); uniform(json, "VerificationAngles", "float", 2, 0);
            uniform(json, "VerificationRotation", "matrix3x3", 9, 0);
        }
        out.put(id("shaders/core/" + name + ".json", true), replacement(metadata, json.toString()));
        out.put(id("shaders/core/" + name + ".fsh", true), replacement(metadata, fragment));
        out.put(id("shaders/core/" + name + ".vsh", true), replacement(vertex, read(vertex)));
        hashes.append(source).append(" metadataBase=").append(hash(text)).append(" candidateFragment=").append(hash(fragment)).append('\n');
    }

    private static String instrumentLookup(String source) {
        String[] replacements = {
                "if (VerificationCloudMask != 0) { verificationCloudReason = any(isnan(cloudRay)) || any(isinf(cloudRay)) || isnan(actualDistanceKm) || isinf(actualDistanceKm) ? 2.0 : 1.0; } return false;",
                "if (VerificationCloudMask != 0) { verificationCloudReason = 3.0; } return false;",
                "if (VerificationCloudMask != 0) { verificationCloudReason = isnan(altitude) || isinf(altitude) ? 6.0 : altitudeError >= 0.85 ? 5.0 : 4.0; } return false;",
                "if (VerificationCloudMask != 0) { verificationCloudReason = isnan(endpoint) || isinf(endpoint) || endpoint < 0.0 || endpoint > 1.0 ? 7.0 : 8.0; } return false;",
                "if (VerificationCloudMask != 0) { verificationCloudReason = 9.0; } return false;",
                "if (VerificationCloudMask != 0) { verificationCloudReason = 10.0; } return false;"
        };
        String[] parts = source.split("return false;", -1);
        if (parts.length != replacements.length + 1) {
            throw new IllegalStateException("Original reconstruction return count changed");
        }
        var result = new StringBuilder(parts[0]);
        for (int i = 0; i < replacements.length; i++) { result.append(replacements[i]).append(parts[i + 1]); }
        return once(result.toString(), "return true;",
                "if (VerificationCloudMask != 0) { verificationCloudReason = value.a >= 0.99999 ? 11.0 : 12.0; } return true;");
    }

    private static void uniform(JsonObject json, String name, String type, int count, int value) {
        var entry = new JsonObject(); entry.addProperty("name", name); entry.addProperty("type", type); entry.addProperty("count", count);
        var values = new JsonArray(); for (int i = 0; i < count; i++) { values.add(value); } entry.add("values", values);
        json.getAsJsonArray("uniforms").add(entry);
    }
    private static ResourceLocation id(String path, boolean resource) {
        return ResourceLocation.fromNamespaceAndPath("astraengine_verify", resource ? path : path.substring("shaders/core/".length(), path.length() - ".json".length()));
    }
    private static Resource replacement(Resource source, String text) { return new Resource(source.source(), () -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))); }
    private static String read(Resource resource) throws IOException { try (var stream = resource.open()) { return new String(stream.readAllBytes(), StandardCharsets.UTF_8); } }
    private static String once(String source, String from, String to) {
        int at = source.indexOf(from); if (at < 0 || source.indexOf(from, at + from.length()) >= 0) { throw new IllegalStateException("Attribution probe anchor changed: " + from); }
        return source.substring(0, at) + to + source.substring(at + from.length());
    }
    private static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
    private record Programs(ResourceProvider provider, String hashes) { }
    private static Field declared(Class<?> owner, String name) throws ReflectiveOperationException { var field = owner.getDeclaredField(name); field.setAccessible(true); return field; }
    private static Object field(Object owner, String name) throws ReflectiveOperationException { return declared(owner.getClass(), name).get(owner); }
    private static AutoCloseable newColorState() throws ReflectiveOperationException {
        var ctor = Class.forName("dev.lexawhatt.astraengine.client.render.CelestialBloomPipeline$ColorState").getDeclaredConstructor();
        ctor.setAccessible(true); return (AutoCloseable) ctor.newInstance();
    }
    @Override public void close() {
        if (closed) { return; }
        closed = true;
        clearTiming();
        try { if (target != null) { target.close(); target = null; } }
        catch (Exception failure) { throw new IllegalStateException("Attribution target disposal failed", failure); }
        finally { try { cloud.close(); } finally { super.close(); } }
    }
}
